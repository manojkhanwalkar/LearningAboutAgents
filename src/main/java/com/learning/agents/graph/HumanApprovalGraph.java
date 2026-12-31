package com.learning.agents.graph;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.checkpoint.MemorySaver;

/**
 * Human in the loop: the agent proposes an action, then the graph <em>pauses</em> before anything
 * happens so a person can approve or reject it. Pausing uses two LangGraph4j features: a
 * checkpointer ({@link MemorySaver}) that saves the state after every node, and {@code
 * interruptBefore("human_review")}, which stops the run there. The caller records the decision with
 * {@code updateState} and resumes from the checkpoint with {@link GraphInput#resume()}.
 *
 * <p>Use this for any irreversible or outward-facing action (sending email, spending money,
 * deleting data). The state defaults to "not approved", so a missing decision never triggers the
 * action.
 *
 * <pre>
 *   START → propose → ⏸ human_review ─┬─ approved → execute → END
 *                                     └─ rejected → cancel ──→ END
 * </pre>
 *
 * <p>A reply without exactly one {@code ACTION:} line (read with {@code llm.Replies}) goes from
 * {@code propose} straight to the end, without asking anyone.
 */
public class HumanApprovalGraph {

  static final String REVIEW_NODE = "human_review";

  /** The longest proposal a person is asked about; a longer one is rejected, never shown cut. */
  static final int MAX_PROPOSAL_CHARS = 500;

  /** The result of a run whose reply did not hold one {@code ACTION:} line. */
  static final String NO_PROPOSAL = "No valid proposal: the reply was not one ACTION: line";

  /**
   * Builds the graph around a pluggable LLM. The returned graph pauses before {@value #REVIEW_NODE}
   * when the reply is a valid proposal, and ends without pausing otherwise.
   *
   * @param llm maps a prompt to a model reply
   */
  public static CompiledGraph<ApprovalState> build(Function<String, String> llm)
      throws GraphStateException {
    return new StateGraph<>(ApprovalState.SCHEMA, ApprovalState::new)
        .addNode(
            "propose",
            node_async(state ->
                proposal(
                    llm.apply(
                            """
                            You are an operations agent. Propose exactly one concrete action that fulfils the request.
                            Reply with a single line starting with "ACTION: ".
                            Request: %s\
                            """
                                .formatted(state.request()))
                        .strip())))
        // Does nothing itself; it exists so the graph has a place to pause before the decision is
        // read.
        .addNode(REVIEW_NODE, node_async(state -> Map.of()))
        // Runs the action in code, not by asking the LLM to say it was done; the result is what
        // really happened.
        .addNode(
            "execute",
            node_async(state -> Map.of(ApprovalState.RESULT, performAction(state.proposal()))))
        .addNode(
            "cancel",
            node_async(state ->
                Map.of(ApprovalState.RESULT, "Cancelled by reviewer: " + state.proposal())))
        .addEdge(START, "propose")
        // A reply without one ACTION: line ends the run without asking anyone.
        .addConditionalEdges(
            "propose",
            edge_async(state -> state.result().isPresent() ? "invalid" : "review"),
            Map.of("invalid", END, "review", REVIEW_NODE))
        .addConditionalEdges(
            REVIEW_NODE,
            edge_async(state -> state.approved() ? "execute" : "cancel"),
            Map.of("execute", "execute", "cancel", "cancel"))
        .addEdge("execute", END)
        .addEdge("cancel", END)
        .compile(
            CompileConfig.builder()
                .checkpointSaver(new MemorySaver())
                .interruptBefore(REVIEW_NODE)
                .build());
  }

  /**
   * The one {@code ACTION:} line of the reply, normalised, is the proposal: the person sees exactly
   * what runs, and the text around it is dropped. No such line, two of them or a blank one is not a
   * proposal.
   */
  private static Map<String, Object> proposal(String reply) {
    var lines = reply.lines().filter(line -> Replies.startsWith(line, "ACTION:")).toList();
    Optional<String> action =
        lines.size() == 1 ? Replies.lineAfter(lines.getFirst(), "ACTION:") : Optional.empty();
    return action.isPresent()
        ? Map.of(ApprovalState.PROPOSAL, "ACTION: " + action.get())
        : Map.of(ApprovalState.PROPOSAL, reply, ApprovalState.RESULT, NO_PROPOSAL);
  }

  /**
   * Runs the whole approval flow: start, pause, ask {@code reviewer}, record the answer, resume.
   * For an invalid proposal the reviewer is not asked.
   *
   * @param reviewer shown the proposal; returns {@code true} to approve
   * @return the final state
   */
  static ApprovalState run(Function<String, String> llm, String request, Predicate<String> reviewer)
      throws Exception {
    var graph = build(llm);
    // Each conversation gets its own thread id, so its checkpoints are kept apart from other runs.
    var config = RunnableConfig.builder().threadId(UUID.randomUUID().toString()).build();

    ApprovalState paused =
        graph.invoke(GraphInput.args(Map.of(ApprovalState.REQUEST, request)), config).orElseThrow();
    if (paused.result().isPresent()) {
      return paused;
    }
    boolean approved = reviewer.test(paused.proposal());

    var resumeConfig = graph.updateState(config, Map.of(ApprovalState.APPROVED, approved));
    return graph.invoke(GraphInput.resume(), resumeConfig).orElseThrow();
  }

  /**
   * Asks on the console; anything other than {@code y}/{@code yes}, including end of input, is a
   * rejection. Each test prints the proposal to {@code System.out} and reads one line from {@code
   * in}; an {@link IOException} is a rejection. The proposal is printed with control and format
   * characters replaced, so it cannot redraw the line; one longer than {@link #MAX_PROPOSAL_CHARS}
   * is rejected without asking.
   *
   * @param in where the answers are read from, one line per proposal
   * @return a predicate that is true only when the person typed {@code y} or {@code yes}
   */
  public static Predicate<String> consoleReviewer(BufferedReader in) {
    return proposal -> {
      if (proposal.length() > MAX_PROPOSAL_CHARS) {
        System.out.println("Rejected: the proposal is too long to show in full");
        return false;
      }
      System.out.println(
          "The agent wants to: " + PromptText.printable(proposal, MAX_PROPOSAL_CHARS));
      System.out.print("Approve? [y/N] ");
      System.out.flush();
      try {
        String answer = in.readLine();
        return answer != null
            && Set.of("y", "yes").contains(answer.strip().toLowerCase(Locale.ROOT));
      } catch (IOException _) {
        return false; // no answer is not a yes: an unreadable console rejects the action
      }
    };
  }

  /**
   * Stand-in for the real side effect (an API call, a shell command, a payment). Replace it with a
   * tool that does the work and returns its actual outcome; only this code, never the model, should
   * report that the action ran.
   */
  static String performAction(String proposal) {
    return "Executed (simulated): " + proposal.replaceFirst("^ACTION:\\s*", "");
  }

  /** Canned replies so the sample runs without a model. */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when("operations agent", "ACTION: Restart the staging web server (web-staging-1).");
  }

  /**
   * Runs the sample with an optional prompt from {@code args}; uses the placeholder model unless
   * {@code LLM_BACKEND=ollama}.
   */
  public static void main(String[] args) throws Exception {
    String request = args.length > 0 ? String.join(" ", args) : "The staging site is slow, fix it.";
    var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));

    ApprovalState result = run(LlmProvider.resolve(placeholder()), request, consoleReviewer(in));

    System.out.println(
        PromptText.printable(result.result().orElse("(no result)"), 2 * MAX_PROPOSAL_CHARS));
  }
}
