package com.learning.agents.capstone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.learning.agents.capstone.OwnerMatcher.Ambiguous;
import com.learning.agents.capstone.OwnerMatcher.Matched;
import com.learning.agents.capstone.OwnerMatcher.Unknown;
import com.learning.agents.fakes.DirectoryService.User;
import java.util.List;
import org.junit.jupiter.api.Test;

class OwnerMatcherTest {

  private static final User PRIYA = new User("u2", "Priya Nair", "priya@x.example");
  private static final User SAM_R = new User("u3", "Sam Rivera", "sr@x.example");
  private static final User SAM_O = new User("u4", "Sam Okafor", "so@x.example");
  private static final List<User> USERS = List.of(PRIYA, SAM_R, SAM_O);

  @Test
  void fullNameMatchesExactly() {
    assertEquals(new Matched(SAM_R), OwnerMatcher.match("Sam Rivera", USERS));
  }

  @Test
  void uniqueFirstNameMatches() {
    assertEquals(new Matched(PRIYA), OwnerMatcher.match("Priya", USERS));
  }

  @Test
  void caseWhitespaceAndControlCharactersAreNormalised() {
    assertEquals(new Matched(PRIYA), OwnerMatcher.match("  pRiYa \t NAIR\n", USERS));
    assertEquals(new Matched(PRIYA), OwnerMatcher.match("PRIYA", USERS));
    assertEquals(new Matched(SAM_O), OwnerMatcher.match("sam" + (char) 7 + "  okafor", USERS));
  }

  @Test
  void twoSamsAreAmbiguousAndBothAreListed() {
    var match = assertInstanceOf(Ambiguous.class, OwnerMatcher.match("sam", USERS));
    assertEquals(List.of(SAM_R, SAM_O), match.candidates());
  }

  @Test
  void twoUsersWithTheSameFullNameAreAmbiguous() {
    var twin = new User("u9", "Priya Nair", "other@x.example");
    assertInstanceOf(Ambiguous.class, OwnerMatcher.match("Priya Nair", List.of(PRIYA, twin)));
  }

  @Test
  void unknownNamesAreNeverGuessed() {
    assertInstanceOf(Unknown.class, OwnerMatcher.match("Jordan", USERS));
    assertInstanceOf(Unknown.class, OwnerMatcher.match("Priya Shah", USERS), "wrong surname");
    assertInstanceOf(Unknown.class, OwnerMatcher.match("Pri", USERS), "prefix is not a match");
    assertInstanceOf(Unknown.class, OwnerMatcher.match("", USERS));
    assertInstanceOf(Unknown.class, OwnerMatcher.match("  ", USERS));
    assertInstanceOf(Unknown.class, OwnerMatcher.match(null, USERS));
    assertInstanceOf(Unknown.class, OwnerMatcher.match("everyone", List.of()));
  }

  @Test
  void singleNameUserMatchesByThatName() {
    var cher = new User("u7", "Cher", "c@x.example");
    assertEquals(new Matched(cher), OwnerMatcher.match("cher", List.of(cher, PRIYA)));
  }
}
