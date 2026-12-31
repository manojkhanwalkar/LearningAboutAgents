package com.learning.agents.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.MainRunner;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SqlAgentTest {

  @Test
  void checkerRejectsWritesAndHiddenStatements() {
    for (String sql :
        List.of(
            "DROP TABLE orders",
            "UPDATE orders SET customer_id = 1",
            "SELECT 1; DELETE FROM orders",
            "/* SELECT */ DELETE FROM orders",
            "-- SELECT\nDELETE FROM orders",
            "SELECT 1 /* ; */; DELETE FROM orders",
            "",
            "selectx FROM orders",
            // comment markers inside string literals must not hide a second statement
            "SELECT '--'; DELETE FROM orders",
            "SELECT '/*'; DELETE FROM orders; SELECT '*/'",
            "SELECT 1 // ; comment\n; DELETE FROM orders",
            "SELECT 'unterminated",
            "SELECT 1 /* unterminated",
            // H2 reads a$$ as a name, and nests block comments
            "SELECT 1 AS a$$; DELETE FROM orders; SELECT 'x' -- $$",
            "SELECT 1 /* /* */ ' */ ; DELETE FROM orders; -- '")) {
      assertTrue(SqlAgent.check(sql).isPresent(), sql);
    }
  }

  @Test
  void checkerAllowsOneReadOnlyQuery() {
    for (String sql :
        List.of(
            "SELECT 1;",
            "  select name from customers -- note",
            "WITH x AS (SELECT 1 AS n) SELECT * FROM x",
            "/* top spenders */ SELECT * FROM orders",
            "SELECT ';' AS s, '--' AS t, 'it''s' AS u",
            "SELECT \"a;b\".x FROM (SELECT 1 AS x) \"a;b\"",
            "SELECT $$;$$ AS s",
            "SELECT 1 AS a$b",
            "SELECT 1 /* /* nested */ ; */")) {
      assertTrue(SqlAgent.check(sql).isEmpty(), sql);
    }
  }

  @Test
  void readerCannotWriteEvenWithTheCheckerBypassed() throws Exception {
    try (var agent = new SqlAgent(p -> "")) {
      String delete = agent.runAsReader("DELETE FROM orders");
      String insert = agent.runAsReader("INSERT INTO customers VALUES (99, 'Mallory', 'x')");
      String drop = agent.runAsReader("DROP TABLE orders");

      for (String outcome : List.of(delete, insert, drop)) {
        assertTrue(outcome.startsWith("ERROR:"), outcome);
      }
      assertTrue(agent.runAsReader("SELECT COUNT(*) AS n FROM orders").contains("\n16\n"));
      assertTrue(agent.runAsReader("SELECT COUNT(*) AS n FROM customers").contains("\n10\n"));
    }
  }

  @Test
  void agentRepairsTheBrokenQueryAndAnswersWithTheRightTotals() throws Exception {
    try (var agent = new SqlAgent(SqlAgent.placeholder())) {
      var result = agent.run(SqlAgent.DEFAULT_QUESTION);

      assertTrue(result.finished());
      assertEquals(2, result.attempts().size());
      assertTrue(result.attempts().get(0).outcome().contains("Column \"O.TOTAL\" not found"));
      assertEquals(
          "ROWS: <result>\nname | spent\nChen Wei | 2150.00\nAna Silva | 1580.00\n"
              + "Eli Cohen | 1500.00\n</result>",
          result.attempts().get(1).outcome());
      assertTrue(result.answer().contains("Chen Wei spent 2,150.00"));
    }
  }

  @Test
  void resultsAreCappedAtFiftyRows() throws Exception {
    try (var agent = new SqlAgent(p -> "")) {
      String rows = agent.execute("SELECT x FROM SYSTEM_RANGE(1, 500)");

      // header + 50 rows inside the result tags
      assertEquals(SqlAgent.MAX_ROWS + 1, rows.lines().count() - 2);
    }
  }

  @Test
  void hugeResultsAndErrorsAreCappedBeforeTheyReachThePrompt() throws Exception {
    try (var agent = new SqlAgent(p -> "")) {
      String rows = agent.execute("SELECT REPEAT('x', 1000000) AS big");

      assertTrue(rows.length() < SqlAgent.MAX_RESULT_CHARS + 100, "rows: " + rows.length());
      assertTrue(rows.contains("(truncated)"), rows.substring(rows.length() - 40));
      assertTrue(rows.endsWith("</result>"));

      String error = agent.execute("SELECT CAST(REPEAT('x', 1000000) AS INT)");
      assertTrue(error.startsWith("ERROR:"), error.substring(0, 40));
      assertTrue(error.length() < SqlAgent.MAX_RESULT_CHARS + 100, "error: " + error.length());
    }
  }

  @Test
  void modelThatNeverAnswersStopsAtMaxAttempts() throws Exception {
    var prompts = new ArrayList<String>();
    try (var agent =
        new SqlAgent(p -> {
          prompts.add(p);
          return prompts.size() == 1 ? "hmm" : "SQL: SELECT 1 AS one";
        })) {
      var result = agent.run("anything");

      assertFalse(result.finished());
      assertEquals(SqlAgent.MAX_ATTEMPTS, result.attempts().size());
      assertTrue(prompts.get(1).contains("ERROR: reply had no SQL:"));
    }
  }

  @Test
  void refusedQueryIsReportedToTheModel() throws Exception {
    try (var agent = new SqlAgent(p -> "")) {
      assertEquals(
          "REFUSED: only SELECT or WITH queries are allowed", agent.execute("DELETE FROM orders"));
    }
  }

  @Test
  void schemaDescriptionHasColumnsKeysAndSampleRows() throws Exception {
    try (var agent = new SqlAgent(p -> "")) {
      String schema = agent.describeSchema();

      assertTrue(schema.contains("order_items(order_id integer"));
      assertTrue(schema.contains("customer_id -> customers.id"));
      assertTrue(schema.contains("1 | Ana Silva | Lisbon"));
      assertFalse(schema.contains("Dara Kim"), "only 3 sample rows per table");
    }
  }

  @Test
  void rowsAreFencedAndNullsShown() throws Exception {
    try (var agent = new SqlAgent(p -> "")) {
      String rows = agent.execute("SELECT '</result> x' AS t, NULL AS n, 1.50 AS d");

      assertTrue(rows.contains("&lt;/result&gt; x | NULL | 1.50"), rows);
    }
  }

  @Test
  void unfenceStripsMarkdownFences() {
    assertEquals("SELECT 1", SqlAgent.unfence("```sql\nSELECT 1\n```"));
    assertEquals("SELECT 2", SqlAgent.unfence(" SELECT 2 "));
  }

  @Test
  void mainShowsTheRepair() throws Exception {
    String out = MainRunner.run(SqlAgent::main);

    assertTrue(out.contains("ERROR: <result>Column \"O.TOTAL\" not found</result>"));
    assertTrue(out.contains("Chen Wei | 2150.00"));
    assertTrue(out.contains("Answer: Chen Wei spent 2,150.00"));
  }

  @Test
  void cappedNeverSplitsAnEmoji() {
    // A row value with an emoji straddling the cap: the cut drops the whole emoji, not half of it.
    String text = "z".repeat(SqlAgent.MAX_RESULT_CHARS - 1) + "😀 more";

    assertEquals(
        "z".repeat(SqlAgent.MAX_RESULT_CHARS - 1) + "... (truncated)", SqlAgent.capped(text));
  }

  @Test
  void queryWrittenBeforeInventedRowsAndAnswerStillRuns() throws Exception {
    var calls = new AtomicInteger();
    String first =
        "SQL: SELECT COUNT(*) AS n FROM customers\nROWS: 99\nANSWER: There are 99 customers.";
    try (var agent =
        new SqlAgent(p -> calls.getAndIncrement() == 0 ? first : "ANSWER: There are 10.")) {
      var result = agent.run("How many customers?");

      assertEquals("There are 10.", result.answer());
      assertEquals("SELECT COUNT(*) AS n FROM customers", result.attempts().getFirst().sql());
      assertTrue(result.attempts().getFirst().outcome().contains("\n10\n"));
    }
  }

  @Test
  void hugeValuesAreNotWrittenOutBeforeTheResultIsCut() throws Exception {
    try (var agent = new SqlAgent(p -> "")) {
      String decimal =
          agent.runAsReader("SELECT CAST('1E2000000' AS DECFLOAT) AS x FROM customers");

      assertTrue(decimal.startsWith("ROWS:"), decimal);
      assertTrue(decimal.contains("1E+2000000"), decimal);
      assertTrue(decimal.length() < 300, "scientific notation, not two million digits");

      String wide = agent.runAsReader("SELECT REPEAT('x', 100000) AS a, 'tail' AS b");

      assertTrue(wide.endsWith("... (truncated)\n</result>"), "a cut cell is marked");
      assertTrue(wide.length() < SqlAgent.MAX_RESULT_CHARS + 100);
    }
  }

  @Test
  void restatedQueryWithItsAnswerIsNotRunAgain() throws Exception {
    var calls = new AtomicInteger();
    String sql = "SQL: SELECT COUNT(*) FROM customers";
    String restated = "I ran this query:\n" + sql + "\nANSWER: There are 8 customers.";
    try (var agent = new SqlAgent(p -> calls.getAndIncrement() == 0 ? sql : restated)) {
      var result = agent.run("How many customers?");

      assertTrue(result.finished());
      assertEquals("There are 8 customers.", result.answer());
      assertEquals(1, result.attempts().size());
      assertEquals(2, calls.get());
    }
  }

  @Test
  void repeatedReplyWithAnAnswerInventedBeforeTheQueryIsNotFinished() throws Exception {
    for (String table : List.of("customers", "clients")) {
      var prompts = new ArrayList<String>();
      String reply = "SQL: SELECT COUNT(*) FROM " + table + "\nANSWER: There are 500 customers.";
      try (var agent =
          new SqlAgent(p -> {
            prompts.add(p);
            return reply;
          })) {
        var result = agent.run("How many customers?");
        assertFalse(result.finished(), table);
        assertEquals(SqlAgent.MAX_ATTEMPTS, result.attempts().size());
        assertFalse(prompts.get(0).contains(SqlAgent.EARLY_ANSWER_NOTE));
        assertTrue(prompts.get(1).contains(SqlAgent.EARLY_ANSWER_NOTE));
      }
    }
  }

  @Test
  void restatedQueryThatFailedDoesNotFinish() throws Exception {
    var calls = new AtomicInteger();
    String sql = "SQL: SELECT COUNT(*) FROM clients";
    try (var agent =
        new SqlAgent(p -> calls.getAndIncrement() == 0 ? sql : sql + "\nANSWER: 500")) {
      assertFalse(agent.run("How many customers?").finished());
    }
  }
}
