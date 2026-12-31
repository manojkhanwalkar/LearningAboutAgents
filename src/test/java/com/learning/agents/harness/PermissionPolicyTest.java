package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.PermissionPolicy.Basis;
import com.learning.agents.harness.PermissionPolicy.Decision;
import com.learning.agents.harness.PermissionPolicy.Mode;
import com.learning.agents.harness.PermissionPolicy.Sandbox;
import com.learning.agents.harness.PermissionPolicy.Verdict;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolRegistry;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PermissionPolicyTest {

  private static final ToolRegistry TOOLS = PermissionRulesTest.TOOLS;

  private static PermissionPolicy policy(Mode mode, String rules) {
    return new PermissionPolicy(mode, PermissionRules.parse(rules, TOOLS), TOOLS, () -> true);
  }

  private static Map<String, Object> args(Object... keysAndValues) {
    var map = new LinkedHashMap<String, Object>();
    for (int i = 0; i < keysAndValues.length; i += 2) {
      map.put((String) keysAndValues[i], keysAndValues[i + 1]);
    }
    return map;
  }

  private static Decision write(PermissionPolicy p, String path) {
    return p.decide("write_file", args("path", path, "content", "x"));
  }

  private static Decision read(PermissionPolicy p, String path) {
    return p.decide("read_file", args("path", path));
  }

  private static Decision tests(PermissionPolicy p) {
    return p.decide("run_tests", Map.of());
  }

  // ---- precedence ----------------------------------------------------------------------------

  @Test
  void anAllowRuleWithDoubleStarSlashDoesNotReachOtherFileNames() {
    var policy = policy(Mode.DEFAULT, "allow write_file(docs/**/notes.md)");

    assertEquals(Verdict.ALLOW, write(policy, "docs/a/notes.md").verdict());
    assertEquals(Verdict.ASK, write(policy, "docs/release-notes.md").verdict());
  }

  @Test
  void denyBeatsAskBeatsAllowWhateverTheLineOrder() {
    var lines =
        List.of("deny write_file(src/**)", "ask write_file(src/**)", "allow write_file(src/**)");
    var orders =
        List.of(
            List.of(0, 1, 2),
            List.of(0, 2, 1),
            List.of(1, 0, 2),
            List.of(1, 2, 0),
            List.of(2, 0, 1),
            List.of(2, 1, 0));
    for (var order : orders) {
      String all = String.join("\n", order.stream().map(lines::get).toList());
      assertEquals(Verdict.DENY, write(policy(Mode.DEFAULT, all), "src/a.txt").verdict(), all);
      String noDeny =
          String.join(
              "\n", order.stream().map(lines::get).filter(l -> !l.startsWith("deny")).toList());
      assertEquals(Verdict.ASK, write(policy(Mode.ACCEPT_EDITS, noDeny), "src/a.txt").verdict());
      String onlyAllow =
          String.join(
              "\n", order.stream().map(lines::get).filter(l -> l.startsWith("allow")).toList());
      assertEquals(Verdict.ALLOW, write(policy(Mode.DEFAULT, onlyAllow), "src/a.txt").verdict());
    }
  }

  @Test
  void anAllowRuleCanNeverOverrideTheDenyRule() {
    var p =
        policy(Mode.ACCEPT_EDITS, "allow write_file(**)\ndeny write_file(.agent/**)\nallow *(**)");

    assertEquals(Verdict.DENY, write(p, ".agent/permissions.txt").verdict());
    assertEquals(Verdict.ALLOW, write(p, "src/a.txt").verdict());
    assertEquals(Basis.RULE, write(p, ".agent/x").basis());
    assertEquals(2, write(p, ".agent/x").rule().line());
  }

  @Test
  void theLowestLineNumberNamesTheRuleThatDecided() {
    var p = policy(Mode.DEFAULT, "deny write_file(a/**)\ndeny write_file(**)\n");

    assertEquals(1, write(p, "a/b").rule().line());
    assertEquals(2, write(p, "z").rule().line());
    assertEquals("denied by rule 2", write(p, "z").reason());
  }

  @Test
  void theRuleMatchesTheToolNameExactlyOrWithTheStar() {
    var p = policy(Mode.DEFAULT, "deny write_file(x)\ndeny *(y)\n");

    assertEquals(Verdict.DENY, write(p, "x").verdict());
    assertEquals(Verdict.DENY, write(p, "y").verdict());
    assertEquals(Verdict.DENY, read(p, "y").verdict());
    assertEquals(Verdict.ALLOW, read(p, "x").verdict());
    assertEquals(Verdict.ASK, write(p, "z").verdict());
  }

  @Test
  void theStarToolCoversToolsWithNoArgumentWhenThePatternMatchesEmpty() {
    var p = policy(Mode.DEFAULT, "deny *(*)\n");

    assertEquals(Verdict.DENY, tests(p).verdict());
    var q = policy(Mode.DEFAULT, "deny *(src/**)\n");
    assertEquals(Verdict.ASK, tests(q).verdict());
  }

  // ---- modes ---------------------------------------------------------------------------------

  @Test
  void eachModeHasItsOwnDefaultForReadWriteAndCommand() {
    var none = "";
    var d = policy(Mode.DEFAULT, none);
    var e = policy(Mode.ACCEPT_EDITS, none);

    assertEquals(
        List.of(Verdict.ALLOW, Verdict.ASK, Verdict.ASK),
        List.of(read(d, "a").verdict(), write(d, "a").verdict(), tests(d).verdict()));
    assertEquals(
        List.of(Verdict.ALLOW, Verdict.ALLOW, Verdict.ASK),
        List.of(read(e, "a").verdict(), write(e, "a").verdict(), tests(e).verdict()));
    var pl = policy(Mode.PLAN, none);
    assertEquals(
        List.of(Verdict.ALLOW, Verdict.DENY, Verdict.DENY),
        List.of(read(pl, "a").verdict(), write(pl, "a").verdict(), tests(pl).verdict()));
    var b = policy(Mode.BYPASS, none);
    assertEquals(
        List.of(Verdict.ALLOW, Verdict.ALLOW, Verdict.ALLOW),
        List.of(read(b, "a").verdict(), write(b, "a").verdict(), tests(b).verdict()));
    for (var p : List.of(d, e, pl, b)) {
      assertEquals(Basis.MODE, read(p, "a").basis());
      assertNull(read(p, "a").rule());
    }
  }

  @Test
  void acceptEditsAllowsTheWorkspaceWriteButNotTheCommandOrTheNonPathWrite() {
    var p = policy(Mode.ACCEPT_EDITS, "");

    assertEquals(Verdict.ALLOW, write(p, "src/deep/a.txt").verdict());
    assertEquals(Verdict.ASK, p.decide("run_command", args("command", "ls")).verdict());
    assertEquals(Verdict.ASK, p.decide("send_note", args("count", 1L, "text", "hi")).verdict());
  }

  @Test
  void acceptEditsNeverAllowsTheWriteOutsideTheWorkspace() {
    var p = policy(Mode.ACCEPT_EDITS, "allow write_file(**)");

    for (String path :
        List.of("../x", "a/../../x", "/etc/passwd", "C:/x", "..\\x", "a\\..\\..\\x")) {
      var d = write(p, path);
      assertEquals(Verdict.DENY, d.verdict(), path);
      assertEquals(Basis.OUTSIDE_WORKSPACE, d.basis(), path);
    }
  }

  @Test
  void planDeniesEveryWriteAndCommandEvenWhenTheRuleAllowsOrAsks() {
    var p =
        policy(
            Mode.PLAN,
            "allow write_file(**)\nask run_tests(*)\nallow run_tests(*)\nask read_file(x)");

    var w = write(p, "src/a.txt");
    assertEquals(Verdict.DENY, w.verdict());
    assertEquals(Basis.MODE, w.basis());
    assertTrue(w.reason().contains("plan mode denies"));
    assertEquals(Verdict.DENY, tests(p).verdict());
    assertEquals(Verdict.DENY, p.decide("run_command", args("command", "ls")).verdict());
    assertEquals(Verdict.ALLOW, read(p, "src/a.txt").verdict());
    assertEquals(Verdict.ASK, read(p, "x").verdict(), "an ask rule on a read still asks");
  }

  @Test
  void bypassSkipsAskingButStillObeysDenyRules() {
    var p = policy(Mode.BYPASS, "deny write_file(.agent/**)\nask run_tests(*)\n");

    assertEquals(Verdict.DENY, write(p, ".agent/permissions.txt").verdict());
    assertEquals(Verdict.DENY, write(p, "./.agent/../.agent/permissions.txt").verdict());
    var t = tests(p);
    assertEquals(Verdict.ALLOW, t.verdict());
    assertEquals(Basis.MODE, t.basis());
    assertEquals(2, t.rule().line());
    assertEquals(Verdict.ALLOW, write(p, "src/a").verdict());
  }

  @Test
  void bypassWithoutTheSandboxIsRefusedWhenThePolicyIsBuilt() {
    var loaded = PermissionRules.parse("", TOOLS);

    var error =
        assertThrows(
            IllegalStateException.class,
            () -> new PermissionPolicy(Mode.BYPASS, loaded, TOOLS, Sandbox.none()));
    assertEquals("bypass mode needs a sandbox", error.getMessage());
    for (Mode mode : List.of(Mode.DEFAULT, Mode.ACCEPT_EDITS, Mode.PLAN)) {
      assertEquals(mode, new PermissionPolicy(mode, loaded, TOOLS, Sandbox.none()).mode());
    }
    assertEquals(Mode.BYPASS, new PermissionPolicy(Mode.BYPASS, loaded, TOOLS, () -> true).mode());
    assertFalse(Sandbox.none().isSandboxed());
  }

  @Test
  void modeLabelsAreShortNames() {
    assertEquals("accept-edits", Mode.ACCEPT_EDITS.label());
    assertEquals("plan", Mode.PLAN.label());
  }

  // ---- a rejected file -----------------------------------------------------------------------

  @Test
  void theRejectedFileAppliesNoRulesAndStepsTheWriteAllowingModeDown() {
    String broken = "allow write_file(**)\ndeny wirte_file(secrets/**)\n";

    var edits = policy(Mode.ACCEPT_EDITS, broken);
    assertEquals(Mode.ACCEPT_EDITS, edits.mode());
    assertEquals(Mode.DEFAULT, edits.effectiveMode());
    assertEquals(Verdict.ASK, write(edits, "secrets/key").verdict(), "no allow rule, no widening");
    var bypass = policy(Mode.BYPASS, broken);
    assertEquals(Mode.DEFAULT, bypass.effectiveMode());
    assertEquals(Verdict.ASK, write(bypass, "secrets/key").verdict());
    assertEquals(Mode.PLAN, policy(Mode.PLAN, broken).effectiveMode());
    assertEquals(Verdict.DENY, write(policy(Mode.PLAN, broken), "a").verdict());
    assertEquals(Mode.DEFAULT, policy(Mode.DEFAULT, broken).effectiveMode());
    assertEquals(
        Mode.ACCEPT_EDITS, policy(Mode.ACCEPT_EDITS, "deny write_file(x)").effectiveMode());
  }

  // ---- paths ---------------------------------------------------------------------------------

  @Test
  void thePathIsNormalisedBeforeItIsMatched() {
    var p = policy(Mode.ACCEPT_EDITS, "deny write_file(.agent/**)\nallow read_file(src/*)\n");

    for (String path :
        List.of(
            ".agent/permissions.txt",
            "./.agent/permissions.txt",
            ".agent//permissions.txt",
            "./.agent/../.agent/permissions.txt",
            "src/../.agent/permissions.txt",
            ".agent\\permissions.txt",
            ".\\.agent\\..\\.agent\\permissions.txt",
            ".agent/permissions.txt/",
            ".agent/x/..",
            ".agent")) {
      assertEquals(Verdict.DENY, write(p, path).verdict(), path);
      assertEquals(Basis.RULE, write(p, path).basis(), path);
    }
    assertEquals(Verdict.ALLOW, read(p, "src/./x").verdict());
    assertEquals(Verdict.ALLOW, read(p, "src//x/").verdict());
    assertEquals(Verdict.ALLOW, read(p, "a/../src/x").verdict());
  }

  @Test
  void thePathThatEscapesTheWorkspaceIsDeniedNotMatched() {
    var p = policy(Mode.DEFAULT, "allow read_file(**)\nallow *(**)\n");

    for (String path : List.of("..", "../x", "a/../../x", "./../x", "/x", "//x", "C:\\x", "d:x")) {
      var d = read(p, path);
      assertEquals(Verdict.DENY, d.verdict(), path);
      assertEquals(Basis.OUTSIDE_WORKSPACE, d.basis(), path);
      assertNull(d.rule());
      assertEquals("the path leaves the workspace", d.reason());
    }
    assertEquals(Verdict.ALLOW, read(p, "a/../x").verdict());
  }

  @Test
  void normalizePathHandlesTheEdgeCases() {
    assertEquals(Optional.of(""), PermissionPolicy.normalizePath(""));
    assertEquals(Optional.of(""), PermissionPolicy.normalizePath("."));
    assertEquals(Optional.of(""), PermissionPolicy.normalizePath("a/.."));
    assertEquals(Optional.of("a/b"), PermissionPolicy.normalizePath("a//b/./"));
    assertEquals(Optional.of("a/..."), PermissionPolicy.normalizePath("a/..."));
    assertEquals(Optional.of("a b"), PermissionPolicy.normalizePath("a b"));
    assertEquals(Optional.empty(), PermissionPolicy.normalizePath("a/../.."));
    assertEquals(Optional.of("1:/a"), PermissionPolicy.normalizePath("1:/a"));
    assertEquals(Optional.empty(), PermissionPolicy.normalizePath("z:"));
  }

  @Test
  void denyAndAskRulesIgnoreAsciiCaseButAllowRulesDoNot() {
    var p =
        policy(
            Mode.DEFAULT,
            "deny write_file(.agent/**)\nask write_file(Docs/**)\nallow write_file(src/**)\n");

    for (String path :
        List.of(".AGENT/permissions.txt", ".Agent/Permissions.TXT", "./.agent/../.AGENT/x")) {
      assertEquals(Verdict.DENY, write(p, path).verdict(), path);
    }
    assertEquals(Verdict.ASK, write(p, "docs/a").verdict());
    assertEquals(Verdict.ASK, write(p, "DOCS/a").verdict());
    assertEquals(Verdict.ALLOW, write(p, "src/a").verdict());
    var upper = write(p, "SRC/a");
    assertEquals(Verdict.ASK, upper.verdict(), "an allow rule does not widen to other case");
    assertNull(upper.rule());
    var pattern = policy(Mode.DEFAULT, "deny write_file(.AGENT/**)\n");
    assertEquals(Verdict.DENY, write(pattern, ".agent/x").verdict());
  }

  @Test
  void toolNamesMatchExactly() {
    var p = policy(Mode.DEFAULT, "deny write_file(x)\n");

    assertEquals(Verdict.DENY, p.decide("write_file", args("path", "x", "content", "c")).verdict());
    assertEquals(
        Verdict.DENY,
        p.decide("WRITE_FILE", args("path", "x", "content", "c")).verdict(),
        "an unknown spelling is not a looser match");
  }

  @Test
  void anEmptyArgumentOrTheMissingOneIsTheEmptySubject() {
    var deny = policy(Mode.DEFAULT, "deny write_file()\nallow read_file(**)\n");

    assertEquals(Verdict.DENY, write(deny, "").verdict());
    assertEquals(Verdict.DENY, write(deny, ".").verdict());
    assertEquals(Verdict.ASK, write(deny, "a").verdict());
    assertEquals(Verdict.ALLOW, read(deny, "").verdict());
    assertEquals(Verdict.DENY, deny.decide("write_file", Map.of("content", "x")).verdict());
  }

  @Test
  void theTrailingSlashDoesNotHideTheDeniedName() {
    var p = policy(Mode.DEFAULT, "deny write_file(secrets)\n");

    assertEquals(Verdict.DENY, write(p, "secrets/").verdict());
    assertEquals(Verdict.DENY, write(p, "secrets//").verdict());
    assertEquals(Verdict.DENY, write(p, "./secrets/.").verdict());
  }

  @Test
  void controlAndInvisibleCharactersAreDeniedOutright() {
    var p = policy(Mode.BYPASS, "allow *(**)\n");

    for (int code :
        new int[] {0, 7, 9, 10, 13, 27, 127, 0x85, 0x2028, 0x2029, 0x200B, 0x202E, 0xFEFF}) {
      String path = "a" + Character.toString(code) + "b";
      var d = write(p, path);
      assertEquals(Verdict.DENY, d.verdict(), Integer.toHexString(code));
      assertEquals(Basis.UNUSABLE_ARGUMENT, d.basis(), Integer.toHexString(code));
    }
    assertEquals(Verdict.ALLOW, write(p, "a b").verdict());
    assertEquals(Verdict.ALLOW, write(p, "caf" + Character.toString(0xE9)).verdict());
  }

  @Test
  void theVeryLongArgumentIsDeniedBeforeAnyMatching() {
    var p = policy(Mode.BYPASS, "allow *(**)\n");

    assertEquals(Verdict.ALLOW, write(p, "a".repeat(PermissionPolicy.MAX_ARG_CHARS)).verdict());
    var d = write(p, "a".repeat(PermissionPolicy.MAX_ARG_CHARS + 1));
    assertEquals(Verdict.DENY, d.verdict());
    assertEquals(Basis.UNUSABLE_ARGUMENT, d.basis());
    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> assertEquals(Verdict.DENY, write(p, "a/".repeat(500_000)).verdict()));
  }

  @Test
  void thePathologicalPatternOnTheLongPathIsFast() {
    var p = policy(Mode.DEFAULT, "deny write_file(a*a*a*a*a*a*a*a*b)\n");

    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> assertEquals(Verdict.ASK, write(p, "a".repeat(4_000)).verdict()));
  }

  // ---- arguments and tools -------------------------------------------------------------------

  @Test
  void theMainArgumentIsTheFirstStringParameter() {
    var p = policy(Mode.DEFAULT, "deny send_note(secret*)\n");

    assertEquals(
        Verdict.DENY, p.decide("send_note", args("count", 3L, "text", "secret plan")).verdict());
    assertEquals(Verdict.ASK, p.decide("send_note", args("count", 3L, "text", "hello")).verdict());
    Tool sendNote = TOOLS.find("send_note").orElseThrow();
    assertEquals("text", PermissionPolicy.mainParam(sendNote).orElseThrow().name());
    assertTrue(PermissionPolicy.mainParam(TOOLS.find("run_tests").orElseThrow()).isEmpty());
    assertEquals(
        "path",
        PermissionPolicy.mainParam(TOOLS.find("write_file").orElseThrow()).orElseThrow().name());
  }

  @Test
  void theCommandArgumentIsMatchedAsWrittenNotAsThePath() {
    var p = policy(Mode.DEFAULT, "deny run_command(rm *)\nallow run_command(git status)\n");

    assertEquals(Verdict.DENY, p.decide("run_command", args("command", "rm -rf x")).verdict());
    assertEquals(Verdict.ALLOW, p.decide("run_command", args("command", "git status")).verdict());
    assertEquals(Verdict.ASK, p.decide("run_command", args("command", "../bin/x")).verdict());
    assertEquals(Verdict.ASK, p.decide("run_command", args("command", "git  status")).verdict());
    assertEquals(
        Verdict.DENY,
        p.decide("run_command", args("command", "a\nrm x")).verdict(),
        "a line break is unusable");
  }

  @Test
  void anUnknownToolIsDeniedNeverAllowed() {
    var p = policy(Mode.BYPASS, "allow *(**)\n");

    var d = p.decide("delete_everything", args("path", "x"));
    assertEquals(Verdict.DENY, d.verdict());
    assertEquals(Basis.UNKNOWN_TOOL, d.basis());
    assertEquals(Verdict.DENY, p.decide("", Map.of()).verdict());
  }

  @Test
  void theDecisionReasonNeverEchoesTheArgumentOrThePattern() {
    var p = policy(Mode.DEFAULT, "deny write_file(zzz-pattern*)\n");

    var d = write(p, "zzz-pattern-and-path");
    assertEquals("denied by rule 1", d.reason());
    assertFalse(d.reason().contains("zzz"));
    var escaped = write(p, "../zzz-argument");
    assertFalse(escaped.reason().contains("zzz"));
    assertNotNull(escaped.reason());
  }

  @Test
  void anAskRuleIsReportedWithItsLine() {
    var p = policy(Mode.DEFAULT, "\n\nask read_file(x)\n");

    var d = read(p, "x");
    assertEquals(Verdict.ASK, d.verdict());
    assertEquals(3, d.rule().line());
    assertEquals("rule 3 asks", d.reason());
  }

  @Test
  void foldLowersAsciiLettersOnly() {
    String accented = Character.toString(0xC9);

    assertEquals("abc-1", PermissionPolicy.fold("AbC-1"));
    assertEquals(accented, PermissionPolicy.fold(accented));
    assertEquals("", PermissionPolicy.fold(""));
  }

  @Test
  void denyRulesCatchTheNonAsciiLettersThatFoldToAscii() {
    var p = policy(Mode.DEFAULT, "deny write_file(secrets/**)\ndeny write_file(kit/**)\n");
    String longS = Character.toString(0x17F);
    String kelvin = Character.toString(0x212A);

    assertEquals(Verdict.DENY, write(p, longS + "ecrets/key").verdict());
    assertEquals(Verdict.DENY, write(p, kelvin + "it/x").verdict());
    assertEquals("secrets", PermissionPolicy.fold(longS + "ecrets"));
    var allow = policy(Mode.DEFAULT, "allow write_file(secrets/**)\n");
    assertEquals(
        Verdict.ASK,
        write(allow, longS + "ecrets/key").verdict(),
        "an allow rule still matches exactly");
  }

  @Test
  void theArgumentCapIsFourThousandNinetySixChars() {
    assertEquals(4_096, PermissionPolicy.MAX_ARG_CHARS);
  }
}
