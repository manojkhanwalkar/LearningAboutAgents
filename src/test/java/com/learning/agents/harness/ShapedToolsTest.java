package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.ShapedTools.Data;
import com.learning.agents.harness.ShapedTools.Mode;
import com.learning.agents.harness.WorkspaceFiles.ToolFailure;
import com.learning.agents.harness.core.ToolRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShapedToolsTest {

  private static final Pattern HINT = Pattern.compile("call again with offset=(\\d+)");

  @TempDir Path base;
  Path rootDir;
  WorkspaceFiles files;
  ToolRegistry shaped;
  ToolRegistry raw;

  @BeforeEach
  void setUp() throws IOException {
    rootDir = Files.createDirectory(base.resolve("root"));
    files = new WorkspaceFiles(rootDir);
    var logs = new LinkedHashMap<String, byte[]>();
    logs.put("app.log", logText(200).getBytes(StandardCharsets.UTF_8));
    logs.put("bin.dump", new byte[] {0, 1, 2, 3});
    logs.put("empty.log", new byte[0]);
    var api = new LinkedHashMap<String, String>();
    api.put("/orders", ToolResultShaping.sampleOrdersJson());
    var data = new Data(logs, api);
    shaped = registry(Mode.SHAPED, data);
    raw = registry(Mode.RAW, data);
  }

  private ToolRegistry registry(Mode mode, Data data) {
    return ShapedTools.registry(
        mode,
        data,
        files,
        new ResultShaper(ResultShaper.DEFAULT),
        new PageTokens(new AtomicLong(0x20)::incrementAndGet));
  }

  private static String logText(int lines) {
    return String.join(
        "\n",
        IntStream.rangeClosed(1, lines).mapToObj(i -> "L" + i + " entry number " + i).toList());
  }

  private static String call(ToolRegistry registry, String tool, Object... kv) throws Exception {
    var args = new HashMap<String, Object>();
    for (int i = 0; i < kv.length; i += 2) {
      args.put((String) kv[i], kv[i + 1]);
    }
    return registry.find(tool).orElseThrow().handler().run(args);
  }

  private static String failure(ToolRegistry registry, String tool, Object... kv) {
    return assertThrows(ToolFailure.class, () -> call(registry, tool, kv)).getMessage();
  }

  @Test
  void theToolsAreNamedForTheModel() {
    assertEquals(List.of("read_log", "api_get", "list_files"), shaped.names());
    assertTrue(shaped.find("read_log").orElseThrow().description().contains("app.log"));
  }

  @Test
  void rawModeReturnsTheWholeWindow() throws Exception {
    assertEquals(logText(200), call(raw, "read_log", "name", "app.log"));
    assertEquals(
        "L5 entry number 5\nL6 entry number 6",
        call(raw, "read_log", "name", "app.log", "offset", 5L, "limit", 2L));
    assertEquals("", call(raw, "read_log", "name", "empty.log"));
  }

  @Test
  void lastEmptyLineOfWindowIsCountedLikeTheHeaderSays() throws Exception {
    var logs = new LinkedHashMap<String, byte[]>();
    logs.put("gap.log", "a\nb\n\n".getBytes(StandardCharsets.UTF_8));
    var tools = registry(Mode.SHAPED, new Data(logs, Map.of()));

    assertEquals("gap.log lines 1-3 of 3\na\nb\n", call(tools, "read_log", "name", "gap.log"));
    assertEquals(
        "gap.log lines 2-3 of 3\nb\n",
        call(tools, "read_log", "name", "gap.log", "offset", 2L, "limit", 5L));
  }

  @Test
  void shapedModeBoundsTheResultAndNamesTheWindow() throws Exception {
    String out = call(shaped, "read_log", "name", "app.log");

    assertTrue(out.length() <= 900);
    assertTrue(out.startsWith("app.log lines 1-200 of 200\nL1 entry number 1\n"));
    assertTrue(out.endsWith("L200 entry number 200"));
    assertTrue(HINT.matcher(out).find());
  }

  @Test
  void theOffsetHintReadsExactlyTheOmittedRegion() throws Exception {
    var seen = new HashSet<Integer>();
    int offset = 1;
    int calls = 0;
    while (true) {
      String out = call(shaped, "read_log", "name", "app.log", "offset", (long) offset);
      calls++;
      assertTrue(
          out.startsWith("app.log lines " + offset + "-200 of 200\nL" + offset + " entry"), out);
      Pattern.compile("(?m)^L(\\d+) entry")
          .matcher(out)
          .results()
          .forEach(m -> seen.add(Integer.parseInt(m.group(1))));
      var hint = HINT.matcher(out);
      if (!hint.find()) {
        break;
      }
      int next = Integer.parseInt(hint.group(1));
      assertTrue(next > offset);
      assertFalse(seen.contains(next), "the first omitted line was already shown: " + next);
      offset = next;
    }

    assertEquals(200, seen.size());
    assertTrue(calls > 5);
  }

  @Test
  void limitReadsJustThoseLinesWholeWithNoMarker() throws Exception {
    String out = call(shaped, "read_log", "name", "app.log", "offset", 50L, "limit", 3L);

    assertEquals(
        "app.log lines 50-52 of 200\nL50 entry number 50\nL51 entry number 51\nL52 entry number 52",
        out);
  }

  @Test
  void logErrorsSayWhatToDo() {
    assertTrue(
        failure(shaped, "read_log", "name", "nope")
            .contains("The logs are [app.log, bin.dump, empty.log]"));
    assertTrue(
        failure(shaped, "read_log", "name", "app.log", "offset", 0L).contains("numbered from 1"));
    assertTrue(
        failure(shaped, "read_log", "name", "app.log", "limit", 0L).contains("limit must be 1"));
    assertTrue(
        failure(shaped, "read_log", "name", "app.log", "offset", 201L)
            .contains("the log has 200 lines"));
    assertTrue(failure(shaped, "read_log", "name", "x\ny").length() < 200);
  }

  @Test
  void binaryAndEmptyLogsAreDescribedNotShown() throws Exception {
    assertEquals(
        "[... binary content: unknown binary, 4 bytes; not shown ...]",
        call(shaped, "read_log", "name", "bin.dump"));
    assertEquals(
        "empty.log\n[... empty result: 0 lines; this is not an error ...]",
        call(shaped, "read_log", "name", "empty.log"));
  }

  @Test
  void anEmptyResultAndAnErrorLookDifferent() throws Exception {
    String empty = call(shaped, "read_log", "name", "empty.log");
    String error = failure(shaped, "read_log", "name", "missing.log");

    assertTrue(empty.contains("not an error"));
    assertFalse(error.contains("not an error"));
    assertFalse(empty.isEmpty());
  }

  @Test
  void theApiIsSummarisedWhenShapedAndWholeWhenRaw() throws Exception {
    assertEquals(ToolResultShaping.sampleOrdersJson(), call(raw, "api_get", "endpoint", "/orders"));

    String out = call(shaped, "api_get", "endpoint", "/orders");

    assertTrue(out.startsWith("object with 4 keys, "));
    assertTrue(out.contains("(+57 more items)"));
    assertTrue(out.length() <= 900);
    assertTrue(
        failure(shaped, "api_get", "endpoint", "/nope").contains("The endpoints are [/orders]"));
  }

  private void seed(int count) throws IOException {
    Files.createDirectories(rootDir.resolve("d"));
    for (int i = 0; i < count; i++) {
      Files.writeString(rootDir.resolve("d/file%03d.txt".formatted(i)), "x".repeat(i));
    }
  }

  @Test
  void listingPagesWithTokensCoverEveryFileOnce() throws Exception {
    seed(45);
    String dir = rootDir.resolve("d").toRealPath().toString();
    var names = new ArrayList<String>();
    String token = null;
    int pages = 0;
    do {
      String out =
          token == null
              ? call(shaped, "list_files", "dir", dir)
              : call(shaped, "list_files", "dir", dir, "page_token", token);
      pages++;
      assertTrue(out.length() <= 900);
      out.lines().filter(l -> l.startsWith("d/")).forEach(names::add);
      var m = Pattern.compile("page_token=(pg-[0-9a-f]+)").matcher(out);
      token = m.find() ? m.group(1) : null;
    } while (token != null);

    assertEquals(3, pages);
    assertEquals(45, new HashSet<>(names).size());
    assertEquals(45, names.size());
    assertEquals("d/file000.txt (0 bytes)", names.get(0));
  }

  @Test
  void rawListingHasEveryFileAndAnEmptyDirectoryIsAnEmptyString() throws Exception {
    seed(3);
    Files.createDirectories(rootDir.resolve("empty"));

    String all = call(raw, "list_files", "dir", rootDir.resolve("d").toRealPath().toString());

    assertEquals(3, all.lines().count());
    assertEquals(
        "", call(raw, "list_files", "dir", rootDir.resolve("empty").toRealPath().toString()));
    assertEquals(
        "[... 0 files; the list is empty, not an error ...]",
        call(shaped, "list_files", "dir", rootDir.resolve("empty").toRealPath().toString()));
  }

  @Test
  void listingRefusesForgedTokensRelativeDirectoriesAndLinks() throws Exception {
    seed(30);
    String dir = rootDir.resolve("d").toRealPath().toString();

    assertTrue(
        failure(shaped, "list_files", "dir", dir, "page_token", "pg-1234").contains("unknown"));
    assertTrue(failure(shaped, "list_files", "dir", "d").contains("relative"));
    assertTrue(failure(shaped, "list_files", "dir", base.toString()).contains("outside"));
    Path outside = Files.createDirectory(base.resolve("outside"));
    Files.writeString(outside.resolve("secret.txt"), "s");
    try {
      Files.createSymbolicLink(rootDir.resolve("link"), outside);
    } catch (UnsupportedOperationException | IOException e) {
      Assumptions.abort("no symbolic links here");
    }
    assertTrue(
        failure(shaped, "list_files", "dir", rootDir.toRealPath() + "/link")
            .contains("symbolic link"));
  }

  @Test
  void tokenFromAnotherDirectoryIsRefused() throws Exception {
    seed(30);
    Files.createDirectories(rootDir.resolve("e"));
    for (int i = 0; i < 30; i++) {
      Files.writeString(rootDir.resolve("e/f" + i), "y");
    }
    String d = rootDir.resolve("d").toRealPath().toString();
    String e = rootDir.resolve("e").toRealPath().toString();
    var m =
        Pattern.compile("page_token=(pg-[0-9a-f]+)")
            .matcher(call(shaped, "list_files", "dir", d, "page_size", 5L));
    assertTrue(m.find());

    assertTrue(
        failure(shaped, "list_files", "dir", e, "page_token", m.group(1))
            .contains("different tool or query"));
  }

  @Test
  void pageSizeIsHonouredAndCapped() throws Exception {
    seed(45);
    String dir = rootDir.resolve("d").toRealPath().toString();

    assertTrue(
        call(shaped, "list_files", "dir", dir, "page_size", 2L).startsWith("files 1-2 of 45"));
    assertTrue(
        call(shaped, "list_files", "dir", dir, "page_size", 500L).startsWith("files 1-20 of 45"));
    assertTrue(
        call(shaped, "list_files", "dir", dir, "page_size", -4L).startsWith("files 1-1 of 45"));
  }

  @Test
  void dataIsCopiedAndSorted() {
    var logs = new HashMap<String, byte[]>();
    logs.put("b", new byte[0]);
    logs.put("a", new byte[0]);
    var data = new Data(logs, Map.of());
    logs.clear();

    assertEquals(List.of("a", "b"), List.copyOf(data.logs().keySet()));
    Set<String> none = data.api().keySet();
    assertTrue(none.isEmpty());
  }

  @Test
  void listFilesSaysWhenTheWalkStoppedEarly() throws Exception {
    Path many = Files.createDirectory(rootDir.resolve("many"));
    for (int i = 0; i <= WorkspaceFiles.MAX_FILES; i++) {
      Files.writeString(many.resolve("f" + i), "a");
    }
    String dir = many.toRealPath().toString();

    for (var registry : List.of(raw, shaped)) {
      assertTrue(
          call(registry, "list_files", "dir", dir).endsWith(WorkspaceFiles.INCOMPLETE));
    }
  }
}
