package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class GlobTest {

  private static boolean globMatches(String pattern, String text) {
    return Glob.compile(pattern).matches(text);
  }

  @Test
  void exactTextMatchesOnlyItself() {
    assertTrue(globMatches("config/app.cfg", "config/app.cfg"));
    assertFalse(globMatches("config/app.cfg", "config/app.cfg2"));
    assertFalse(globMatches("config/app.cfg", "xconfig/app.cfg"));
    assertFalse(globMatches("config/app.cfg", "config/appXcfg"));
    assertEquals("config/app.cfg", Glob.compile("config/app.cfg").pattern());
  }

  @Test
  void emptyPatternMatchesOnlyEmptyText() {
    assertTrue(globMatches("", ""));
    assertFalse(globMatches("", "a"));
    assertTrue(globMatches("*", ""));
    assertTrue(globMatches("**", ""));
    assertFalse(globMatches("a", ""));
  }

  @Test
  void oneStarStopsAtTheSlash() {
    assertTrue(globMatches("src/*", "src/a.txt"));
    assertTrue(globMatches("src/*", "src/"));
    assertFalse(globMatches("src/*", "src/a/b.txt"));
    assertTrue(globMatches("*.txt", "notes.txt"));
    assertFalse(globMatches("*.txt", "dir/notes.txt"));
    assertTrue(globMatches("a*b*c", "aXXbYYc"));
    assertFalse(globMatches("a*b*c", "aXX/bYYc"));
  }

  @Test
  void twoStarsReachAnyDepth() {
    assertTrue(globMatches("src/**", "src/a/b/c.txt"));
    assertTrue(globMatches("src/**", "src/a.txt"));
    assertFalse(globMatches("src/**", "other/a.txt"));
    assertTrue(globMatches("**", "any/depth/at/all"));
    assertTrue(globMatches("***", "any/depth"));
    assertTrue(globMatches("a**z", "a/b/c/z"));
  }

  @Test
  void theDoubleStarSlashAlsoMatchesNoDirectoryAtAll() {
    assertTrue(globMatches("**/secret.txt", "secret.txt"));
    assertTrue(globMatches("**/secret.txt", "a/b/secret.txt"));
    assertFalse(globMatches("**/secret.txt", "a/b/notsecret.txt2"));
    assertTrue(globMatches("**/", ""));
    assertTrue(globMatches("**/", "a/b/"));
  }

  @Test
  void theDoubleStarSlashNeverMatchesPartOfOneName() {
    assertFalse(globMatches("**/notes.txt", "secretnotes.txt"));
    assertFalse(globMatches("src/**/a.java", "src/xa.java"));
    assertFalse(globMatches("a**/b", "ab"));
    assertFalse(globMatches("**/x", "a/bx"));
    assertTrue(globMatches("**/x", "x"));
    assertTrue(globMatches("**/x", "a/x"));
    assertTrue(globMatches("**/x", "a/b/x"));
    assertTrue(globMatches("src/**/a.java", "src/a.java"));
    assertTrue(globMatches("src/**/a.java", "src/p/q/a.java"));
    assertTrue(globMatches("**/**/x", "x"));
    assertTrue(globMatches("a**/b", "a/q/b"));
  }

  @Test
  void theTrailingSlashDoubleStarAlsoMatchesTheDirectoryItself() {
    assertTrue(globMatches(".agent/**", ".agent"));
    assertTrue(globMatches(".agent/**", ".agent/permissions.txt"));
    assertFalse(globMatches(".agent/**", ".agentx"));
    assertFalse(globMatches(".agent/**", ".agen"));
  }

  @Test
  void theQuestionMarkIsOneCharacterButNotTheSlash() {
    assertTrue(globMatches("file?.txt", "file1.txt"));
    assertFalse(globMatches("file?.txt", "file.txt"));
    assertFalse(globMatches("file?.txt", "file12.txt"));
    assertFalse(globMatches("a?b", "a/b"));
  }

  @Test
  void theSurrogatePairIsOneCharacter() {
    String pair = Character.toString(0x1F600);
    assertTrue(globMatches("a?b", "a" + pair + "b"));
    assertFalse(globMatches("a?b", "a" + pair + pair + "b"));
    assertTrue(globMatches("a" + pair, "a" + pair));
  }

  @Test
  void bracketsAndBracesAreLiteral() {
    assertTrue(globMatches("[ab]", "[ab]"));
    assertFalse(globMatches("[ab]", "a"));
    assertTrue(globMatches("{x}", "{x}"));
  }

  @Test
  void thePathologicalPatternOnTheMegabyteIsFast() {
    String text = "a".repeat(1_000_000);
    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> {
          assertFalse(globMatches("a*a*a*a*a*b", text));
          assertTrue(globMatches("a*a*a*a*a*", text));
          assertTrue(globMatches("**", text));
          assertFalse(globMatches("*/*", text));
        });
  }

  @Test
  void theLongRunOfStarsAndSlashesIsFastToo() {
    String text = "/a".repeat(500_000);
    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> {
          assertTrue(globMatches("**/a", text));
          assertFalse(globMatches("*/a*/b*/c", text));
          assertFalse(globMatches("**/**/**/**/b", text));
        });
  }
}
