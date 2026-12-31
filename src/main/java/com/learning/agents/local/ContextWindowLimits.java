package com.learning.agents.local;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learning.agents.OllamaConfig;
import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.regex.Pattern;

/**
 * Context window limits (chapter 117). Ollama runs a model with a context length ({@code num_ctx})
 * that can be smaller than the model supports, and a prompt longer than it is cut without an error,
 * usually losing the start, where the system prompt is. This sample reads the model's details from
 * {@code /api/show}, builds prompts of growing size to find the cut-off, detects truncation by
 * comparing the server's reported prompt token count with an estimate, tests recall by position,
 * and adds a {@link ContextGuard} that compacts or refuses before the server would cut.
 *
 * <p>The placeholder is {@link FakeLocalModel}: it keeps only the last {@code num_ctx} tokens of a
 * prompt, so the symptom appears without Ollama. Its timings are scripted, not measured, and its
 * "recall" is a string check. The real path ({@code LLM_BACKEND=ollama}) goes through {@link
 * LlmProvider} and {@link OllamaConfig#chatModelWithContext}, which sets the builder's {@code
 * numCtx} option (sent as {@code num_ctx}). Nothing here logs or prints prompt text, only sizes and
 * counts.
 */
public final class ContextWindowLimits {

  /** The instruction placed at the very start of every sweep prompt. */
  public static final String INSTRUCTION = "End every answer with the word PINEAPPLE.";

  /** The word the instruction asks for; its absence means the instruction was lost. */
  public static final String MARKER = "PINEAPPLE";

  /** The fact the position test hides in the filler. */
  public static final String FACT = "The vault code is 7391.";

  /** The question the position test asks. */
  public static final String FACT_QUESTION = "What is the vault code?";

  /** The code a correct recall contains. */
  public static final String FACT_ANSWER = "7391";

  /** Characters per token in {@link #estimateTokens}; a rule of thumb for English text. */
  public static final int CHARS_PER_TOKEN = 4;

  /** Default tolerance (percent) of {@link #isTruncated}. */
  public static final int DEFAULT_TOLERANCE_PERCENT = 10;

  /** Most bytes read from a {@code /api/show} response. */
  public static final int MAX_SHOW_BYTES = 1 << 20;

  /** Most characters of one filler document the guard keeps (longer ones are cut). */
  public static final int MAX_DOC_CHARS = 4_000;

  /** Most characters of the question the guard keeps. */
  public static final int MAX_QUESTION_CHARS = 2_000;

  /** Most documents one {@link PromptParts} may carry. */
  public static final int MAX_DOCS = 10_000;

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern NUM_CTX = Pattern.compile("^num_ctx[ \\t]{1,64}([0-9]{1,9})$");
  private static final String FILLER =
      "The quarterly report notes that regional teams reviewed their budgets, "
          + "agreed on the schedule for the next release and filed the usual follow-up tasks. "
          + "Nothing in this paragraph is important to the question and it only takes up space. "
          + "The committee thanked everyone and moved on to the next item on the agenda. ";

  private ContextWindowLimits() {}

  // ---- token estimate and truncation detector ----

  /**
   * Estimates the tokens of {@code text}: its length in chars divided by {@link #CHARS_PER_TOKEN},
   * rounded up. It is a rule of thumb for English; code, other scripts and numbers tokenize
   * differently, which is why {@link #isTruncated} has a tolerance.
   */
  public static int estimateTokens(String text) {
    return (int) ((text.length() + (long) CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN);
  }

  /**
   * Detects truncation: the server counted fewer prompt tokens than the estimate by more than the
   * tolerance. Equal or within the tolerance is not truncation.
   *
   * @param reported the server's prompt token count ({@code prompt_eval_count})
   * @param estimated the estimate for the prompt that was sent
   * @param tolerancePercent how far below the estimate still counts as the same (0 to 99)
   * @throws IllegalArgumentException if a count is negative or the tolerance is out of range
   */
  public static boolean isTruncated(long reported, long estimated, int tolerancePercent) {
    if (reported < 0 || estimated < 0) {
      throw new IllegalArgumentException("token counts must be >= 0");
    }
    if (tolerancePercent < 0 || tolerancePercent > 99) {
      throw new IllegalArgumentException("tolerancePercent must be 0..99: " + tolerancePercent);
    }
    return reported * 100 < estimated * (100 - tolerancePercent);
  }

  // ---- model abstraction ----

  /**
   * One model reply with what the server reported.
   *
   * @param text the reply text
   * @param promptTokens the prompt token count the server says it processed (the truncated count),
   *     or -1 when it reports none
   * @param firstTokenMs time to the first token in milliseconds (scripted for the placeholder; the
   *     total time for the real non-streaming path)
   * @param tokensPerSecond generation speed (scripted for the placeholder)
   */
  public record Reply(String text, int promptTokens, long firstTokenMs, double tokensPerSecond) {}

  /** A local model that reports how many prompt tokens it processed. */
  public interface LocalModel {
    /** Sends {@code prompt} and returns the reply with the server's counts. */
    Reply generate(String prompt);
  }

  /**
   * The placeholder: keeps only the last {@code numCtx} tokens ({@link #CHARS_PER_TOKEN} chars
   * each) of any prompt, as a server with a small context does, and answers from what is left. It
   * ends its answer with {@link #MARKER} only if the instruction survived, and gives the code only
   * if the fact did. Timings are scripted from the kept size.
   */
  public static final class FakeLocalModel implements LocalModel {
    private final int numCtx;

    /**
     * Creates a model with the given context length.
     *
     * @throws IllegalArgumentException if {@code numCtx} is not positive
     */
    public FakeLocalModel(int numCtx) {
      if (numCtx <= 0) {
        throw new IllegalArgumentException("numCtx must be > 0: " + numCtx);
      }
      this.numCtx = numCtx;
    }

    @Override
    public Reply generate(String prompt) {
      long keepChars = (long) numCtx * CHARS_PER_TOKEN;
      String kept =
          prompt.length() <= keepChars
              ? prompt
              : prompt.substring((int) (prompt.length() - keepChars));
      int tokens = estimateTokens(kept);
      String answer = kept.contains(FACT) ? "The vault code is " + FACT_ANSWER + "." : "Fine.";
      if (kept.contains(INSTRUCTION)) {
        answer = answer + " " + MARKER;
      }
      // Scripted timings: a longer processed prompt is slower to start and to generate.
      return new Reply(answer, tokens, 40L + tokens / 8, Math.max(4.0, 48.0 - tokens / 100.0));
    }
  }

  /**
   * The real path: a LangChain4j chat model whose response carries the server's input token count.
   * Time to first token is not available without streaming, so {@code firstTokenMs} is the total
   * time of the call.
   */
  static final class OllamaLocalModel implements LocalModel {
    private final ChatModel model;

    OllamaLocalModel(ChatModel model) {
      this.model = model;
    }

    @Override
    public Reply generate(String prompt) {
      long start = System.nanoTime();
      ChatResponse response =
          model.chat(ChatRequest.builder().messages(UserMessage.from(prompt)).build());
      long millis = Math.max(1, (System.nanoTime() - start) / 1_000_000);
      var usage = response.tokenUsage();
      int in = usage == null || usage.inputTokenCount() == null ? -1 : usage.inputTokenCount();
      int out = usage == null || usage.outputTokenCount() == null ? 0 : usage.outputTokenCount();
      String text = response.aiMessage().text();
      return new Reply(text == null ? "" : text, in, millis, out * 1000.0 / millis);
    }
  }

  // ---- reading /api/show ----

  /**
   * What {@code /api/show} says about a model.
   *
   * @param supportedContext the context length the model supports, or 0 when not reported
   * @param configuredNumCtx {@code num_ctx} from the model's parameters, or 0 when it has none (the
   *     server's default then applies, which differs between Ollama releases)
   */
  public record ModelDetails(long supportedContext, int configuredNumCtx) {}

  /**
   * Parses a {@code /api/show} response. The supported length is {@code
   * <general.architecture>.context_length} in {@code model_info}, or any {@code *.context_length}
   * number; {@code num_ctx} comes from the {@code parameters} text.
   *
   * @throws IllegalArgumentException if {@code json} is not a JSON object
   */
  public static ModelDetails parseShow(String json) {
    JsonNode root;
    try {
      root = JSON.readTree(json);
    } catch (IOException e) {
      throw new IllegalArgumentException("not JSON");
    }
    if (root == null || !root.isObject()) {
      throw new IllegalArgumentException("not a JSON object");
    }
    long supported = 0;
    JsonNode info = root.path("model_info");
    if (info.isObject()) {
      String arch = info.path("general.architecture").asText("");
      JsonNode exact = info.path(arch + ".context_length");
      if (!arch.isEmpty() && exact.canConvertToLong() && exact.asLong() > 0) {
        supported = exact.asLong();
      } else {
        for (var it = info.fields(); it.hasNext(); ) {
          var field = it.next();
          if (field.getKey().endsWith(".context_length")
              && field.getValue().canConvertToLong()
              && field.getValue().asLong() > 0) {
            supported = field.getValue().asLong();
            break;
          }
        }
      }
    }
    int configured = 0;
    JsonNode parameters = root.path("parameters");
    if (parameters.isTextual()) {
      for (String line : parameters.asText().lines().toList()) {
        var m = NUM_CTX.matcher(line.strip());
        if (m.matches()) {
          configured = Integer.parseInt(m.group(1));
        }
      }
    }
    return new ModelDetails(supported, configured);
  }

  /**
   * Reads {@code /api/show} for {@code model} from the Ollama server at {@code baseUrl}, with a
   * connect timeout, a request timeout and a cap on the response size.
   *
   * @throws IllegalStateException if the URL is not http or https, the call fails or times out, the
   *     status is not 200, or the response is larger than {@link #MAX_SHOW_BYTES}
   */
  public static ModelDetails fetchDetails(
      String baseUrl, String model, Duration connectTimeout, Duration requestTimeout) {
    URI base = URI.create(baseUrl.endsWith("/") ? baseUrl : baseUrl + "/");
    String scheme = base.getScheme();
    if (base.getHost() == null || !("http".equals(scheme) || "https".equals(scheme))) {
      throw new IllegalStateException("base URL must be http or https with a host");
    }
    String body = "{\"model\":" + JSON.valueToTree(model) + "}";
    var request =
        HttpRequest.newBuilder(base.resolve("api/show"))
            .timeout(requestTimeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    try (var client = HttpClient.newBuilder().connectTimeout(connectTimeout).build()) {
      HttpResponse<InputStream> response =
          client.send(request, HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream in = response.body()) {
        if (response.statusCode() != 200) {
          throw new IllegalStateException("show failed: HTTP " + response.statusCode());
        }
        byte[] bytes = in.readNBytes(MAX_SHOW_BYTES + 1);
        if (bytes.length > MAX_SHOW_BYTES) {
          throw new IllegalStateException("show response larger than " + MAX_SHOW_BYTES);
        }
        return parseShow(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
      }
    } catch (IOException e) {
      throw new IllegalStateException("show call failed: " + e.getClass().getSimpleName());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("show call interrupted");
    }
  }

  // ---- prompts ----

  /**
   * A prompt in three parts, so a guard can drop the middle and keep the ends.
   *
   * @param instruction the system instruction, always kept
   * @param docs the filler documents, oldest first (untrusted text)
   * @param question the question, always kept
   */
  public record PromptParts(String instruction, List<String> docs, String question) {
    /** Copies the list and checks the bounds. */
    public PromptParts {
      if (instruction == null || question == null || docs == null) {
        throw new IllegalArgumentException("parts must not be null");
      }
      if (docs.size() > MAX_DOCS) {
        throw new IllegalArgumentException("too many documents: " + docs.size());
      }
      docs = List.copyOf(docs);
    }

    /**
     * Renders the prompt: the instruction, each document escaped, flattened, capped and fenced in
     * {@code <doc>} tags, then the question.
     */
    public String render() {
      var sb = new StringBuilder(instruction).append("\n\n");
      for (String doc : docs) {
        sb.append(renderDoc(doc));
      }
      return sb.append("\nQuestion: ")
          .append(PromptText.escape(flatten(PromptText.truncate(question, MAX_QUESTION_CHARS))))
          .toString();
    }

    PromptParts withDocs(List<String> newDocs) {
      return new PromptParts(instruction, newDocs, question);
    }
  }

  /** One document as {@link PromptParts#render} writes it: capped, flattened, escaped, fenced. */
  private static String renderDoc(String doc) {
    return "<doc>"
        + PromptText.escape(flatten(PromptText.truncate(doc, MAX_DOC_CHARS)))
        + "</doc>\n";
  }

  private static String flatten(String text) {
    return PromptText.flatten(text);
  }

  /** Returns {@code index}th filler document: a short numbered paragraph, about 330 characters. */
  public static String fillerDocument(int index) {
    return String.format(Locale.ROOT, "Document %03d. ", index) + FILLER;
  }

  /** Where the position test hides the fact. */
  public enum Position {
    START,
    MIDDLE,
    END
  }

  /**
   * Builds a sweep prompt: the instruction first, {@code docCount} filler documents, then a plain
   * question.
   */
  public static PromptParts sweepPrompt(int docCount) {
    var docs = new ArrayList<String>();
    for (int i = 1; i <= docCount; i++) {
      docs.add(fillerDocument(i));
    }
    return new PromptParts(INSTRUCTION, docs, "What colour is the sky?");
  }

  /**
   * Builds a position prompt: {@code docCount} filler documents with the fact placed in the first,
   * middle or last one, then the fact question. There is no instruction.
   */
  public static PromptParts positionPrompt(int docCount, Position position) {
    if (docCount < 3) {
      throw new IllegalArgumentException("docCount must be >= 3: " + docCount);
    }
    int at =
        switch (position) {
          case START -> 0;
          case MIDDLE -> docCount / 2;
          case END -> docCount - 1;
        };
    var docs = new ArrayList<String>();
    for (int i = 0; i < docCount; i++) {
      docs.add(i == at ? fillerDocument(i + 1) + FACT : fillerDocument(i + 1));
    }
    return new PromptParts("Answer from the documents.", docs, FACT_QUESTION);
  }

  // ---- the sweep ----

  /**
   * One sweep point.
   *
   * @param docCount filler documents in the prompt
   * @param estimatedTokens the estimate for the prompt sent
   * @param reportedTokens the server's prompt token count, or -1 when it reports none
   * @param truncated whether {@link #isTruncated} says the server cut the prompt
   * @param instructionKept whether the answer ends with {@link #MARKER}
   * @param firstTokenMs time to first token
   * @param tokensPerSecond generation speed
   */
  public record SweepPoint(
      int docCount,
      int estimatedTokens,
      int reportedTokens,
      boolean truncated,
      boolean instructionKept,
      long firstTokenMs,
      double tokensPerSecond) {}

  /** Runs the growing-size sweep: one call per entry of {@code docCounts}, in order. */
  public static List<SweepPoint> sweep(LocalModel model, List<Integer> docCounts, int tolerance) {
    var points = new ArrayList<SweepPoint>();
    for (int count : docCounts) {
      String prompt = sweepPrompt(count).render();
      int estimated = estimateTokens(prompt);
      Reply reply = model.generate(prompt);
      points.add(
          new SweepPoint(
              count,
              estimated,
              reply.promptTokens(),
              // without a count there is nothing to compare, so nothing is claimed
              reply.promptTokens() >= 0
                  && isTruncated(reply.promptTokens(), estimated, tolerance),
              reply.text().strip().endsWith(MARKER),
              reply.firstTokenMs(),
              reply.tokensPerSecond()));
    }
    return List.copyOf(points);
  }

  /**
   * The cut-off: the document count of the first point where the instruction was lost, or -1 when
   * it never was.
   */
  public static int cutOff(List<SweepPoint> points) {
    for (SweepPoint p : points) {
      if (!p.instructionKept()) {
        return p.docCount();
      }
    }
    return -1;
  }

  /**
   * Runs the position test: whether the answer to {@link #FACT_QUESTION} had the code, by place.
   */
  public static Map<Position, Boolean> positionTest(LocalModel model, int docCount) {
    var recalled = new EnumMap<Position, Boolean>(Position.class);
    for (Position position : Position.values()) {
      Reply reply = model.generate(positionPrompt(docCount, position).render());
      recalled.put(position, reply.text().contains(FACT_ANSWER));
    }
    return recalled;
  }

  /** Share of positions recalled, in {@code [0, 1]}; 0 for an empty map. */
  public static double recallRate(Map<Position, Boolean> recalled) {
    if (recalled.isEmpty()) {
      return 0.0;
    }
    long hits = recalled.values().stream().filter(Boolean::booleanValue).count();
    return (double) hits / recalled.size();
  }

  // ---- the guard ----

  /** What the guard decided. */
  public enum Action {
    /** The prompt fits and is sent as is. */
    PASS,
    /** The oldest documents were dropped so the prompt fits. */
    COMPACTED,
    /** The prompt cannot fit even with no documents; nothing is sent. */
    REFUSED
  }

  /**
   * The guard's decision.
   *
   * @param action what happened
   * @param prompt the text to send, empty when refused
   * @param estimatedTokens the estimate for {@code prompt} (for a refusal, of the smallest prompt)
   * @param droppedDocs documents dropped by compaction
   * @param message a short message with counts only, never prompt text
   */
  public record Decision(
      Action action, String prompt, int estimatedTokens, int droppedDocs, String message) {}

  /**
   * Estimates tokens before each call and keeps the prompt within {@code numCtx - reserve}, the
   * reserve being room for the reply. A prompt exactly at the limit passes. Over it, the oldest
   * documents are dropped (the repo's {@code context.ContextCompactionAgent} compacts an agent's
   * working context step by step and does not fit a single prompt, so this is the simplest
   * compaction that keeps the instruction and the question); if the instruction and question alone
   * do not fit, the call is refused.
   */
  public static final class ContextGuard {
    private final int budget;
    private final int numCtx;

    /**
     * Creates a guard.
     *
     * @param numCtx the context length the server will use
     * @param reserve tokens kept free for the reply
     * @throws IllegalArgumentException if {@code numCtx} is not positive, {@code reserve} is
     *     negative, or {@code reserve} is not smaller than {@code numCtx} (no room for a prompt)
     */
    public ContextGuard(int numCtx, int reserve) {
      if (numCtx <= 0) {
        throw new IllegalArgumentException("numCtx must be > 0: " + numCtx);
      }
      if (reserve < 0) {
        throw new IllegalArgumentException("reserve must be >= 0: " + reserve);
      }
      if (reserve >= numCtx) {
        throw new IllegalArgumentException("reserve must be smaller than numCtx");
      }
      this.numCtx = numCtx;
      this.budget = numCtx - reserve;
    }

    /** Tokens a prompt may use: {@code numCtx} minus the reserve. */
    public int budget() {
      return budget;
    }

    /** Checks {@code parts} and returns what to send. */
    public Decision check(PromptParts parts) {
      String full = parts.render();
      int estimate = estimateTokens(full);
      if (estimate <= budget) {
        return new Decision(
            Action.PASS, full, estimate, 0, "fits: " + estimate + " of " + budget + " tokens");
      }
      // The estimate depends only on length, so find how many to drop from the documents' rendered
      // lengths and render once: re-rendering per dropped document is quadratic in their number.
      List<String> docs = parts.docs();
      long length = full.length();
      for (int drop = 1; drop <= docs.size(); drop++) {
        length -= renderDoc(docs.get(drop - 1)).length();
        if ((length + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN <= budget) {
          String text = parts.withDocs(docs.subList(drop, docs.size())).render();
          int tokens = estimateTokens(text);
          return new Decision(
              Action.COMPACTED,
              text,
              tokens,
              drop,
              String.format(
                  Locale.ROOT,
                  "compacted: dropped %d oldest documents, %d of %d tokens",
                  drop,
                  tokens,
                  budget));
        }
      }
      int smallest = estimateTokens(parts.withDocs(List.of()).render());
      return new Decision(
          Action.REFUSED,
          "",
          smallest,
          0,
          String.format(
              Locale.ROOT,
              "refused: instruction and question need %d tokens, budget is %d (num_ctx %d)",
              smallest,
              budget,
              numCtx));
    }

    /**
     * Guards one call: sends the checked prompt to {@code model}, or returns {@code null} in the
     * reply slot when refused.
     */
    public GuardedResult ask(LocalModel model, PromptParts parts) {
      Decision decision = check(parts);
      Reply reply = decision.action() == Action.REFUSED ? null : model.generate(decision.prompt());
      return new GuardedResult(decision, reply);
    }
  }

  /**
   * A guarded call's outcome.
   *
   * @param decision what the guard decided
   * @param reply the model's reply, or {@code null} when the call was refused
   */
  public record GuardedResult(Decision decision, Reply reply) {}

  // ---- the run ----

  /** What a backend provides to {@link #run}. */
  record Rig(
      String label,
      ModelDetails details,
      int serverNumCtx,
      LocalModel serverModel,
      IntFunction<LocalModel> withContext) {}

  /** The scripted {@code /api/show} reply the placeholder reads. */
  static final String SCRIPTED_SHOW =
      "{\"model_info\":{\"general.architecture\":\"llama\",\"llama.context_length\":131072},"
          + "\"parameters\":\"num_ctx                        2048\\nstop \\\"<|eot_id|>\\\"\"}";

  /** Fallback when the server has no {@code num_ctx} for the model; check your Ollama version. */
  static final int ASSUMED_DEFAULT_NUM_CTX = 4096;

  static Rig placeholderRig() {
    ModelDetails details = parseShow(SCRIPTED_SHOW);
    return new Rig(
        "scripted placeholder",
        details,
        details.configuredNumCtx(),
        new FakeLocalModel(details.configuredNumCtx()),
        FakeLocalModel::new);
  }

  static Rig ollamaRig() {
    String name = OllamaConfig.modelName();
    ModelDetails details =
        fetchDetails(OllamaConfig.baseUrl(), name, Duration.ofSeconds(5), Duration.ofSeconds(15));
    int serverNum =
        details.configuredNumCtx() > 0 ? details.configuredNumCtx() : ASSUMED_DEFAULT_NUM_CTX;
    return new Rig(
        "ollama " + name,
        details,
        serverNum,
        new OllamaLocalModel(OllamaConfig.chatModel(name, 0)),
        n -> new OllamaLocalModel(OllamaConfig.chatModelWithContext(name, n)));
  }

  /** Runs the whole lesson against {@code rig} and returns the printed report. */
  static String run(Rig rig) {
    var out = new StringBuilder();
    List<Integer> sizes = List.of(5, 10, 15, 20, 25, 40, 60, 90, 120);
    out.append(
        String.format(
            Locale.ROOT,
            "Model (%s) supports %d tokens; this server will use num_ctx %d%s%n",
            rig.label(),
            rig.details().supportedContext(),
            rig.serverNumCtx(),
            rig.details().configuredNumCtx() > 0 ? "" : " (assumed: not set, check your version)"));
    // four times the server's window, but never more than the model supports
    long supported = rig.details().supportedContext();
    long wider = Math.min(rig.serverNumCtx() * 4L, supported > 0 ? supported : Integer.MAX_VALUE);
    int raised = (int) Math.min(wider, Integer.MAX_VALUE);
    int[] windows =
        raised > rig.serverNumCtx()
            ? new int[] {rig.serverNumCtx(), raised}
            : new int[] {rig.serverNumCtx()};
    for (int numCtx : windows) {
      LocalModel model =
          numCtx == rig.serverNumCtx() ? rig.serverModel() : rig.withContext().apply(numCtx);
      var points = sweep(model, sizes, DEFAULT_TOLERANCE_PERCENT);
      out.append(String.format(Locale.ROOT, "%nSweep at num_ctx %d%n", numCtx));
      out.append("docs  estimated  reported  cut?  PINEAPPLE  first-token-ms  tok/s\n");
      for (SweepPoint p : points) {
        out.append(
            String.format(
                Locale.ROOT,
                "%4d  %9d  %8s  %-4s  %-9s  %14d  %5.1f%n",
                p.docCount(),
                p.estimatedTokens(),
                p.reportedTokens() < 0 ? "n/a" : Integer.toString(p.reportedTokens()),
                p.truncated() ? "yes" : "no",
                p.instructionKept() ? "kept" : "LOST",
                p.firstTokenMs(),
                p.tokensPerSecond()));
      }
      int cut = cutOff(points);
      out.append(
          cut < 0
              ? "The instruction was never lost in this sweep.\n"
              : "The instruction is first lost at " + cut + " documents.\n");
      var recalled = positionTest(model, 60);
      out.append(
          String.format(
              Locale.ROOT,
              "Fact recall with 60 documents: start %s, middle %s, end %s (%.0f%%)%n",
              recalled.get(Position.START) ? "yes" : "no",
              recalled.get(Position.MIDDLE) ? "yes" : "no",
              recalled.get(Position.END) ? "yes" : "no",
              recallRate(recalled) * 100));
    }
    var guard = new ContextGuard(rig.serverNumCtx(), 256);
    out.append(
        String.format(Locale.ROOT, "%nGuard at num_ctx %d, reserve 256%n", rig.serverNumCtx()));
    for (int docs : new int[] {10, 90}) {
      GuardedResult result = guard.ask(rig.serverModel(), sweepPrompt(docs));
      out.append(
          String.format(
              Locale.ROOT,
              "%2d documents: %s; %s%n",
              docs,
              result.decision().action(),
              result.decision().message()));
      if (result.reply() != null) {
        out.append(
            "  instruction "
                + (result.reply().text().strip().endsWith(MARKER) ? "kept" : "LOST")
                + " after the guard\n");
      }
    }
    var tiny = new ContextGuard(2, 1);
    out.append("Tiny window: " + tiny.check(sweepPrompt(1)).message() + "\n");
    return out.toString();
  }

  /**
   * Runs the lesson. The placeholder is scripted; with {@code LLM_BACKEND=ollama} the real server
   * is read and called. Takes no arguments.
   */
  public static void main(String[] args) {
    Rig rig = LlmProvider.resolveBackend(placeholderRig(), ContextWindowLimits::ollamaRig);
    System.out.print(run(rig));
  }
}
