package com.learning.agents.tools;

import com.learning.agents.llm.LlmProvider;
import com.learning.agents.llm.PromptText;
import com.learning.agents.llm.Replies;
import com.learning.agents.llm.ScriptedLlm;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Text-to-SQL done safely. The agent reads the schema, writes a query, repairs it from the
 * database's own error message, and answers from the rows. The real safety comes from running every
 * query as a read-only database user; the query check in code is a second layer, not the main one.
 *
 * <pre>
 *   schema (from JDBC metadata) + question -> LLM -> SQL: query --check--> run as reader
 *        ^                                                                  |
 *        +---- ERROR: database message / REFUSED: reason / ROWS: table -----+   (or ANSWER:)
 * </pre>
 */
public class SqlAgent implements AutoCloseable {

  static final int MAX_ATTEMPTS = 4;
  static final int QUERY_TIMEOUT_SECONDS = 5;
  static final int MAX_ROWS = 50;
  static final int SAMPLE_ROWS = 3;

  /** Cap on the text one query sends back: 50 rows can still hold one enormous value. */
  static final int MAX_RESULT_CHARS = 4_000;

  /** A decimal whose scale is further from zero than this is not written out in full. */
  private static final int MAX_PLAIN_SCALE = 100;

  static final String DEFAULT_QUESTION =
      "Which 3 customers spent the most in 2025, and how much did each spend?";

  private static final List<String> TABLES =
      List.of("CUSTOMERS", "PRODUCTS", "ORDERS", "ORDER_ITEMS");

  private static final Pattern READ_ONLY_START =
      Pattern.compile("(?i)(SELECT|WITH)\\b.*", Pattern.DOTALL);

  /** One attempt as printed: the query and what came back. */
  record Attempt(String sql, String outcome) {}

  /** The answer (or a note that it ran out of attempts) and every attempt. */
  record Result(String answer, boolean finished, List<Attempt> attempts) {}

  /** Told to the model when it wrote an answer before the result it depends on. */
  static final String EARLY_ANSWER_NOTE =
      "NOTE: the ANSWER: written before this result was ignored. If you are done, reply with"
          + " ANSWER: only.";

  private final Function<String, String> llm;
  private final Connection admin;
  private final Connection reader;

  /**
   * Creates a fresh in-memory database with seeded data and a {@code READER} user that has only
   * {@code SELECT} rights, and connects to it twice: as the owner (setup only) and as the reader.
   */
  SqlAgent(Function<String, String> llm) throws SQLException {
    this.llm = llm;
    // The owner connection stays open for the agent's lifetime, which keeps the in-memory database
    // alive; the reader connects to the same database by name.
    String url = "jdbc:h2:mem:shop-" + UUID.randomUUID();
    this.admin = DriverManager.getConnection(url, "owner", "");
    try (Statement st = admin.createStatement()) {
      for (String sql : SEED) {
        st.execute(sql);
      }
      // A demo password for an in-memory database that lives only as long as this object.
      st.execute("CREATE USER reader PASSWORD 'reader-demo'");
      for (String table : TABLES) {
        st.execute("GRANT SELECT ON " + table + " TO reader");
      }
    }
    this.reader = DriverManager.getConnection(url, "reader", "reader-demo");
  }

  /**
   * Answers {@code question}, letting the model query and repair until it answers. The model gets
   * at most {@link #MAX_ATTEMPTS} queries and one more reply after the last to answer; a reply with
   * neither an {@code SQL:} nor an {@code ANSWER:} line uses up a turn but not a query.
   *
   * @return the answer, or an unfinished result once the turns run out, with every query run
   * @throws SQLException if the schema can't be read; errors from the model's queries go back to it
   */
  Result run(String question) throws SQLException {
    String schema = describeSchema();
    var history = new ArrayList<String>();
    var attempts = new ArrayList<Attempt>();
    var invented = new HashSet<String>();
    for (int step = 0; step <= MAX_ATTEMPTS; step++) {
      String reply = llm.apply(prompt(schema, question, history));
      // The first label decides (but see below): an ANSWER: written after a query is invented.
      String next = Replies.fromFirstLabel(reply, "SQL:", "ANSWER:");
      if (Replies.startsWith(next, "ANSWER:")) {
        Optional<String> answer = Replies.after(next, "ANSWER:");
        if (answer.isPresent()) {
          return new Result(answer.get(), true, attempts);
        }
      }
      Optional<String> sql =
          Replies.after(next, "SQL:")
              .map(block -> Replies.upToLabel(block, "ROWS:", "OUTPUT:", "ANSWER:"))
              .map(SqlAgent::unfence);
      // A query that already gave rows, restated with an answer, is not an invented answer, unless
      // it is the very answer written before the query had run.
      Optional<String> late = Replies.after(next, "ANSWER:");
      if (late.isPresent()
          && !invented.contains(late.get())
          && attempts.stream()
              .anyMatch(a -> sql.equals(Optional.of(a.sql())) && a.outcome().startsWith("ROWS:"))) {
        return new Result(late.get(), true, attempts);
      }
      if (attempts.size() == MAX_ATTEMPTS) {
        break;
      }
      if (sql.isEmpty()) {
        history.add("ERROR: reply had no SQL: or ANSWER: line; try again");
        continue;
      }
      String outcome = execute(sql.get());
      attempts.add(new Attempt(sql.get(), outcome));
      history.add("SQL: " + PromptText.escape(sql.get()));
      history.add(outcome);
      if (late.isPresent()) {
        invented.add(late.get());
        history.add(EARLY_ANSWER_NOTE);
      }
    }
    return new Result("(no answer after " + MAX_ATTEMPTS + " queries)", false, attempts);
  }

  /**
   * The query check: after stripping comments, exactly one statement that starts with {@code
   * SELECT} or {@code WITH}. Returns why the query is refused, or empty when it may run.
   */
  static Optional<String> check(String sql) {
    Optional<String> stripped = codeOnly(sql);
    if (stripped.isEmpty()) {
      return Optional.of("unterminated quote or comment");
    }
    String code = stripped.get().strip();
    if (code.endsWith(";")) {
      code = code.substring(0, code.length() - 1).strip();
    }
    if (code.contains(";")) {
      return Optional.of("only one statement is allowed");
    }
    if (!READ_ONLY_START.matcher(code).matches()) {
      return Optional.of("only SELECT or WITH queries are allowed");
    }
    return Optional.empty();
  }

  /**
   * The query with comments ({@code --}, {@code //} and nested block comments) turned into spaces
   * and the contents of quoted strings and identifiers ({@code '...'}, {@code "..."}, {@code
   * $$...$$}) removed, read left to right as H2's tokenizer does. Stripping comments with a regex
   * first would treat the {@code --} in {@code '--'} as a comment and hide whatever follows it.
   * Empty when a quote or comment is never closed.
   */
  static Optional<String> codeOnly(String sql) {
    var out = new StringBuilder(sql.length());
    int i = 0;
    while (i < sql.length()) {
      char c = sql.charAt(i);
      int end;
      if (sql.startsWith("--", i) || sql.startsWith("//", i)) {
        int nl = sql.indexOf('\n', i);
        end = nl < 0 ? sql.length() : nl;
        out.append(' ');
      } else if (sql.startsWith("/*", i)) {
        end = blockCommentEnd(sql, i);
        if (end < 0) {
          return Optional.empty();
        }
        out.append(' ');
      } else if (sql.startsWith("$$", i) && (i == 0 || !isNameChar(sql.charAt(i - 1)))) {
        // After a name character, $$ is part of the name (a$$), not the start of a string.
        int at = sql.indexOf("$$", i + 2);
        if (at < 0) {
          return Optional.empty();
        }
        end = at + 2;
        out.append("''");
      } else if (c == '\'' || c == '"') {
        // A doubled quote inside is an escaped quote: it closes and reopens, which ends up the
        // same.
        int at = sql.indexOf(c, i + 1);
        if (at < 0) {
          return Optional.empty();
        }
        end = at + 1;
        out.append(c).append(c);
      } else {
        out.append(c);
        end = i + 1;
      }
      i = end;
    }
    return Optional.of(out.toString());
  }

  /** The index just past the block comment starting at {@code from}; H2 nests them. -1 if open. */
  private static int blockCommentEnd(String sql, int from) {
    int depth = 0;
    int i = from;
    while (i < sql.length() - 1) {
      if (sql.startsWith("/*", i)) {
        depth++;
        i += 2;
      } else if (sql.startsWith("*/", i)) {
        depth--;
        i += 2;
        if (depth == 0) {
          return i;
        }
      } else {
        i++;
      }
    }
    return -1;
  }

  private static boolean isNameChar(char c) {
    return Character.isLetterOrDigit(c) || c == '_' || c == '$';
  }

  /** Checks and runs one query as the reader; returns the fenced feedback for the model. */
  String execute(String sql) {
    var refusal = check(sql);
    if (refusal.isPresent()) {
      return "REFUSED: " + refusal.get();
    }
    return runAsReader(sql);
  }

  /**
   * Runs {@code sql} as the read-only user with a timeout, a row cap and a {@link
   * #MAX_RESULT_CHARS} cap on the text returned; no query check. Database errors come back as
   * {@code ERROR:} feedback, never thrown.
   */
  String runAsReader(String sql) {
    try (Statement st = reader.createStatement()) {
      st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
      st.setMaxRows(MAX_ROWS);
      if (!st.execute(sql)) {
        return "ROWS: <result>(statement ran, no rows)</result>";
      }
      try (ResultSet rs = st.getResultSet()) {
        return "ROWS: <result>\n" + PromptText.escape(capped(table(rs))) + "\n</result>";
      }
    } catch (SQLException e) {
      return "ERROR: <result>" + PromptText.escape(capped(firstLine(e.getMessage()))) + "</result>";
    }
  }

  /**
   * {@code text} cut to {@link #MAX_RESULT_CHARS} (never inside a surrogate pair), with a note when
   * anything was cut.
   */
  static String capped(String text) {
    return text.length() <= MAX_RESULT_CHARS
        ? text
        : PromptText.truncate(text, MAX_RESULT_CHARS) + "... (truncated)";
  }

  /** The first line of a database error, without H2's trailing "; SQL statement:" marker. */
  private static String firstLine(String message) {
    String m = message == null ? "unknown error" : message;
    int nl = m.indexOf('\n');
    String line = nl < 0 ? m : m.substring(0, nl);
    return line.endsWith("; SQL statement:")
        ? line.substring(0, line.length() - "; SQL statement:".length())
        : line;
  }

  /**
   * Renders a result set as {@code col | col} lines, numbers formatted with {@link Locale#ROOT}. A
   * cell is cut to {@link #MAX_RESULT_CHARS}, a decimal with a huge exponent stays in scientific
   * notation (written out, one value can take gigabytes), and no row is read once the text is
   * longer than {@code MAX_RESULT_CHARS}.
   */
  static String table(ResultSet rs) throws SQLException {
    var meta = rs.getMetaData();
    int n = meta.getColumnCount();
    var lines = new ArrayList<String>();
    var header = new ArrayList<String>();
    for (int c = 1; c <= n; c++) {
      header.add(meta.getColumnLabel(c).toLowerCase(Locale.ROOT));
    }
    lines.add(String.join(" | ", header));
    int length = lines.getFirst().length();
    while (length <= MAX_RESULT_CHARS && rs.next()) {
      var cells = new ArrayList<String>();
      int rowLength = 0;
      for (int c = 1; c <= n && rowLength <= MAX_RESULT_CHARS; c++) {
        Object v = rs.getObject(c);
        String cell =
            switch (v) {
              case null -> "NULL";
              case BigDecimal d ->
                  Math.abs(d.scale()) > MAX_PLAIN_SCALE ? d.toString() : d.toPlainString();
              case Number num -> String.format(Locale.ROOT, "%s", num);
              default -> v.toString();
            };
        cells.add(PromptText.truncate(cell, MAX_RESULT_CHARS));
        rowLength += cells.getLast().length() + 3;
      }
      lines.add(String.join(" | ", cells));
      length += rowLength + 1;
    }
    return String.join("\n", lines);
  }

  /**
   * A compact schema from JDBC metadata, as the reader sees it: tables, columns with types, foreign
   * keys, and {@link #SAMPLE_ROWS} sample rows per table.
   */
  String describeSchema() throws SQLException {
    var meta = reader.getMetaData();
    var out = new StringBuilder();
    for (String table : TABLES) {
      var cols = new ArrayList<String>();
      try (ResultSet rs = meta.getColumns(null, "PUBLIC", table, null)) {
        while (rs.next()) {
          cols.add(
              rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT)
                  + " "
                  + rs.getString("TYPE_NAME").toLowerCase(Locale.ROOT));
        }
      }
      out.append(table.toLowerCase(Locale.ROOT))
          .append('(')
          .append(String.join(", ", cols))
          .append(")\n");
      try (ResultSet rs = meta.getImportedKeys(null, "PUBLIC", table)) {
        while (rs.next()) {
          out.append("  ")
              .append(rs.getString("FKCOLUMN_NAME").toLowerCase(Locale.ROOT))
              .append(" -> ")
              .append(rs.getString("PKTABLE_NAME").toLowerCase(Locale.ROOT))
              .append('.')
              .append(rs.getString("PKCOLUMN_NAME").toLowerCase(Locale.ROOT))
              .append('\n');
        }
      }
      try (Statement st = reader.createStatement()) {
        st.setMaxRows(SAMPLE_ROWS);
        try (ResultSet rs = st.executeQuery("SELECT * FROM " + table)) {
          out.append(table(rs).indent(2));
        }
      }
    }
    return out.toString().strip();
  }

  /**
   * The model's prompt: the protocol, the escaped schema and question, and the queries and feedback
   * so far ({@code history} lines are already escaped or fenced).
   */
  static String prompt(String schema, String question, List<String> history) {
    return String.format(
        Locale.ROOT,
        """
        You answer questions by querying a SQL database (H2). Write one SELECT query at a time.
        Schema, with sample rows:
        <schema>
        %s
        </schema>
        Reply with either
        SQL: <one query>
        or, once the rows answer the question:
        ANSWER: <the answer>
        Question: <question>%s</question>
        So far:
        %s
        Your next reply:\
        """,
        PromptText.escape(schema),
        PromptText.escape(question),
        history.isEmpty() ? "(nothing yet)" : String.join("\n", history));
  }

  /** The query inside a Markdown fence, or the text itself. */
  static String unfence(String text) {
    String t = text.strip();
    if (t.startsWith("```")) {
      int firstNewline = t.indexOf('\n');
      int close = t.lastIndexOf("```");
      if (firstNewline > 0 && close > firstNewline) {
        return t.substring(firstNewline + 1, close).strip();
      }
    }
    return t;
  }

  /** Shuts the in-memory database down and closes both connections; its data is gone after. */
  @Override
  public void close() throws SQLException {
    try (admin;
        reader) {
      // Closing the last connection drops the in-memory database.
      try (Statement st = admin.createStatement()) {
        st.execute("SHUTDOWN");
      }
    }
  }

  /** Small shop data: 10 customers, 6 products, 16 orders in 2024 and 2025, 22 order lines. */
  private static final List<String> SEED =
      List.of(
          "CREATE TABLE customers (id INT PRIMARY KEY, name VARCHAR(40) NOT NULL, city"
              + " VARCHAR(40))",
          "CREATE TABLE products (id INT PRIMARY KEY, name VARCHAR(40) NOT NULL,"
              + " price DECIMAL(10,2) NOT NULL)",
          "CREATE TABLE orders (id INT PRIMARY KEY, customer_id INT NOT NULL REFERENCES"
              + " customers(id), ordered_on DATE NOT NULL)",
          "CREATE TABLE order_items (order_id INT NOT NULL REFERENCES orders(id), product_id INT"
              + " NOT NULL REFERENCES products(id), quantity INT NOT NULL, unit_price DECIMAL(10,2)"
              + " NOT NULL)",
          "INSERT INTO customers VALUES (1,'Ana Silva','Lisbon'),(2,'Ben Okafor','Lagos'),"
              + "(3,'Chen Wei','Shanghai'),(4,'Dara Kim','Seoul'),(5,'Eli Cohen','Haifa'),"
              + "(6,'Fay Moreau','Lyon'),(7,'Gus Berg','Oslo'),(8,'Hana Sato','Osaka'),"
              + "(9,'Ivo Novak','Prague'),(10,'Jun Park','Busan')",
          "INSERT INTO products VALUES (1,'Laptop',1200.00),(2,'Monitor',300.00),"
              + "(3,'Keyboard',80.00),(4,'Mouse',40.00),(5,'Desk',450.00),(6,'Chair',250.00)",
          "INSERT INTO orders VALUES (1,1,DATE '2025-01-10'),(2,2,DATE '2025-02-03'),"
              + "(3,3,DATE '2025-02-20'),(4,1,DATE '2025-03-15'),(5,4,DATE '2025-04-01'),"
              + "(6,5,DATE '2025-05-09'),(7,3,DATE '2025-06-30'),(8,6,DATE '2025-07-12'),"
              + "(9,2,DATE '2025-08-08'),(10,7,DATE '2025-09-19'),(11,5,DATE '2025-10-02'),"
              + "(12,8,DATE '2025-11-25'),(13,9,DATE '2024-03-03'),(14,10,DATE '2024-06-06'),"
              + "(15,2,DATE '2024-09-09'),(16,7,DATE '2024-12-31')",
          "INSERT INTO order_items VALUES (1,1,1,1200.00),(1,4,2,40.00),(2,2,2,300.00),"
              + "(3,5,1,450.00),(3,6,2,250.00),(4,2,1,300.00),(5,3,3,80.00),(6,1,1,1200.00),"
              + "(7,1,1,1200.00),(8,6,1,250.00),(8,4,1,40.00),(9,3,1,80.00),(10,5,2,450.00),"
              + "(11,2,1,300.00),(12,4,3,40.00),(13,1,2,1200.00),(14,5,1,450.00),(14,6,1,250.00),"
              + "(15,1,1,1200.00),(16,2,3,300.00),(16,4,1,40.00),(16,3,1,80.00)");

  static final String BROKEN_QUERY =
      "SELECT c.name, SUM(o.total) AS spent FROM customers c JOIN orders o ON o.customer_id = c.id"
          + " WHERE YEAR(o.ordered_on) = 2025 GROUP BY c.name ORDER BY spent DESC LIMIT 3";

  static final String FIXED_QUERY =
      "SELECT c.name, SUM(i.quantity * i.unit_price) AS spent FROM customers c"
          + " JOIN orders o ON o.customer_id = c.id JOIN order_items i ON i.order_id = o.id"
          + " WHERE YEAR(o.ordered_on) = 2025 GROUP BY c.name ORDER BY spent DESC LIMIT 3";

  /**
   * Canned replies: a query with a wrong column (orders has no total), then the corrected join once
   * the error comes back, then the answer once rows arrive.
   */
  static ScriptedLlm placeholder() {
    return ScriptedLlm.create()
        .when(
            "ROWS: <result>",
            "ANSWER: Chen Wei spent 2,150.00, Ana Silva 1,580.00 and Eli Cohen 1,500.00 in 2025.")
        .when("ERROR: <result>", "SQL: " + FIXED_QUERY)
        .otherwise("SQL: " + BROKEN_QUERY);
  }

  /** Runs the question and prints each query and its outcome, then the answer. */
  public static void main(String[] args) throws SQLException {
    String question = args.length > 0 ? String.join(" ", args) : DEFAULT_QUESTION;
    try (var agent = new SqlAgent(LlmProvider.resolve(placeholder()))) {
      var result = agent.run(question);
      System.out.println("Question: " + question);
      for (var attempt : result.attempts()) {
        System.out.println();
        System.out.println("SQL: " + attempt.sql());
        System.out.println(attempt.outcome());
      }
      System.out.println();
      System.out.println("Answer: " + result.answer());
    }
  }
}
