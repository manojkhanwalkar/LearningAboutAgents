package com.learning.agents.chat;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.ScriptedLlm;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Conversation memory with summarisation. An LLM is stateless: it only "remembers" what you resend
 * in the prompt. Resending everything eventually overflows the context window, so this agent keeps
 * the last {@link #RECENT_TURNS} turns word for word and folds older turns into a running summary
 * written by the LLM. Each prompt is then: system instructions + summary + recent turns + the new
 * message.
 *
 * <p>LangChain4j ships ready-made memories ({@code MessageWindowChatMemory}, {@code
 * TokenWindowChatMemory}). This sample builds one by hand so you can see what goes into the prompt
 * on every turn.
 */
public class ConversationMemoryAgent {

  static final int RECENT_TURNS = 4;

  /**
   * The prompt asks for a short summary, but only code can guarantee it; longer summaries are cut
   * to this.
   */
  static final int MAX_SUMMARY_CHARS = 600;

  /** One message in the conversation. */
  record Turn(String role, String text) {
    @Override
    public String toString() {
      return role + ": " + text;
    }
  }

  /** The most turns held while summary calls keep failing; the oldest are then dropped. */
  static final int MAX_HELD_TURNS = 12;

  private static final Logger log = LoggerFactory.getLogger(ConversationMemoryAgent.class);

  private final Function<String, String> llm;
  private final Deque<Turn> recent = new ArrayDeque<>();
  private String summary = "";

  ConversationMemoryAgent(Function<String, String> llm) {
    this.llm = llm;
  }

  /**
   * Sends one user message with the remembered context, stores both sides, and returns the reply.
   */
  public String chat(String userMessage) {
    String reply = llm.apply(prompt(userMessage));
    recent.addLast(new Turn("User", userMessage));
    recent.addLast(new Turn("Assistant", reply));
    summarizeOldTurns();
    return reply;
  }

  /**
   * Builds the prompt for the next turn: instructions, running summary, recent turns verbatim, then
   * the new message.
   */
  String prompt(String userMessage) {
    return String.format(
        Locale.ROOT,
        """
        You are a helpful assistant. Use the conversation so far to answer.
        Summary of earlier conversation: %s
        Recent messages:
        %s
        User: %s
        Assistant:\
        """,
        summary.isBlank() ? "(none)" : summary,
        render(recent),
        userMessage);
  }

  /**
   * Once more than {@link #RECENT_TURNS} turns are held, summarises the oldest ones away. They are
   * removed only when the call returns text: if it fails or returns nothing they stay, to be tried
   * again after the next message, and at most {@link #MAX_HELD_TURNS} are held.
   */
  private void summarizeOldTurns() {
    int excess = recent.size() - RECENT_TURNS;
    if (excess <= 0) {
      return;
    }
    var oldest = recent.stream().limit(excess).toList();
    String updated = "";
    try {
      updated =
          llm.apply(
                  """
                  Update the running summary of a conversation with the new messages.
                  Keep every fact the user stated (names, preferences, numbers). Reply with the summary only, max 60 words.
                  Current summary: %s
                  New messages:
                  %s\
                  """
                      .formatted(summary.isBlank() ? "(none)" : summary, render(oldest)))
              .strip();
    } catch (RuntimeException e) {
      log.warn("Summary call failed: {}", e.getClass().getSimpleName());
    }
    if (!updated.isEmpty()) {
      summary = PromptText.truncate(updated, MAX_SUMMARY_CHARS);
      oldest.forEach(turn -> recent.removeFirst());
    }
    while (recent.size() > MAX_HELD_TURNS) {
      recent.removeFirst();
    }
  }

  String summary() {
    return summary;
  }

  List<Turn> recent() {
    return List.copyOf(recent);
  }

  private static String render(Iterable<Turn> turns) {
    var text = new StringBuilder();
    turns.forEach(turn -> text.append(turn).append('\n'));
    return text.toString().strip();
  }

  /**
   * Canned replies so the sample runs without a model. The last answer only works if the summary
   * kept the name.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            "Update the running summary",
            "The user is Priya, a Java developer who prefers short answers.")
        .when(
            prompt -> prompt.endsWith("What's my name?\nAssistant:") && prompt.contains("Priya"),
            prompt -> "Your name is Priya.")
        .when("What's my name?", "Sorry, I don't remember.")
        .otherwise("Got it.");
  }

  /**
   * Runs a scripted conversation (or the one message in {@code args}) and prints each reply with
   * the memory state after it.
   */
  public static void main(String[] args) {
    var agent = new ConversationMemoryAgent(LlmProvider.resolve(placeholder()));
    var messages =
        args.length > 0
            ? List.of(String.join(" ", args))
            : List.of(
                "Hi, I'm Priya.",
                "I write Java for a living.",
                "Please keep answers short.",
                "Which build tool should I learn?",
                "What's my name?");

    for (String message : messages) {
      System.out.println("User     : " + message);
      System.out.println("Assistant: " + agent.chat(message));
      System.out.println(
          "  memory → summary: "
              + (agent.summary().isBlank() ? "(none)" : agent.summary())
              + " | recent turns: "
              + agent.recent().size());
    }
    System.out.println(
        "\nRecent turns kept verbatim:\n"
            + agent.recent().stream().map(Turn::toString).collect(Collectors.joining("\n")));
  }
}
