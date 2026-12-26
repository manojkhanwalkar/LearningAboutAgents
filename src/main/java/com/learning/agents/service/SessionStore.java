package com.learning.agents.service;

import com.learning.agents.fakes.Json;
import com.learning.agents.llm.PromptText;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Where the HTTP service (chapter 110) keeps its sessions. A session is one conversation owned by
 * one API key. Two implementations: {@link InMemory} (lost on restart) and {@link FileStore} (one
 * small JSON file per session under a fixed folder, so sessions survive a restart).
 *
 * <p>Every store is bounded: at most {@code maxSessions} sessions (a full store refuses {@link
 * #create}, it never evicts quietly), at most {@link Session#MAX_TURNS} turns per session (older
 * turns are dropped and counted in {@link Session#dropped()}), and at most {@link
 * Session#MAX_TURN_CHARS} chars per turn.
 */
public interface SessionStore {

  /** A valid session id: 32 lowercase hex digits (128 random bits). */
  Pattern ID = Pattern.compile("[0-9a-f]{32}");

  /** A session id from {@link SecureRandom}: unguessable, so an id is not a credential by luck. */
  static String newId() {
    byte[] b = new byte[16];
    Holder.RANDOM.nextBytes(b);
    return HexFormat.of().formatHex(b);
  }

  /** Returns the session with this id, or empty (also for an id that is not a valid id). */
  Optional<Session> find(String id);

  /**
   * Creates an empty session for {@code owner}.
   *
   * @return the session, or empty when the store already holds its maximum number of sessions
   * @throws IOException if a file store cannot write
   */
  Optional<Session> create(String owner) throws IOException;

  /**
   * Replaces the stored copy of a session that {@link #create} made.
   *
   * @throws IOException if a file store cannot write
   */
  void save(Session session) throws IOException;

  /**
   * Deletes a session, which frees its place in the store and erases its history.
   *
   * @return true if the session existed (false also for an id that is not a valid id)
   * @throws IOException if a file store cannot delete the file
   */
  boolean delete(String id) throws IOException;

  /** Returns how many sessions are stored. */
  int count();

  /** Returns how many stored sessions were skipped as unreadable or corrupt since the start. */
  int corruptSkipped();

  /** One message of a conversation; the role is {@code user} or {@code assistant}. */
  record Turn(String role, String text) {}

  /**
   * An immutable conversation.
   *
   * @param id the session id
   * @param owner the name of the API key that created it; no other key may read it
   * @param history the newest {@link #MAX_TURNS} turns at most
   * @param dropped how many older turns were dropped to stay under the cap
   */
  record Session(String id, String owner, List<Turn> history, int dropped) {

    /** The most turns kept per session. */
    public static final int MAX_TURNS = 20;

    /** The most chars kept per turn; longer text is cut. */
    public static final int MAX_TURN_CHARS = 2_000;

    /** Copies the history so the record is immutable. */
    public Session {
      history = List.copyOf(history);
    }

    /** Returns a copy with the turns added, the text cut and the oldest turns dropped to fit. */
    public Session with(Turn... added) {
      var all = new ArrayList<>(history);
      for (Turn t : added) {
        all.add(new Turn(t.role(), PromptText.truncate(t.text(), MAX_TURN_CHARS)));
      }
      int over = Math.max(0, all.size() - MAX_TURNS);
      return new Session(id, owner, all.subList(over, all.size()), dropped + over);
    }
  }

  /** Holds the random source. */
  final class Holder {
    static final SecureRandom RANDOM = new SecureRandom();

    private Holder() {}
  }

  /** A store in memory, bounded by {@code maxSessions}. */
  final class InMemory implements SessionStore {
    private final int maxSessions;
    private final Map<String, Session> sessions = new LinkedHashMap<>();

    /** Creates a store that holds at most {@code maxSessions} sessions. */
    public InMemory(int maxSessions) {
      this.maxSessions = maxSessions;
    }

    @Override
    public synchronized Optional<Session> find(String id) {
      return Optional.ofNullable(sessions.get(id));
    }

    @Override
    public synchronized Optional<Session> create(String owner) {
      if (sessions.size() >= maxSessions) {
        return Optional.empty();
      }
      var session = new Session(newId(), owner, List.of(), 0);
      sessions.put(session.id(), session);
      return Optional.of(session);
    }

    @Override
    public synchronized void save(Session session) {
      sessions.replace(session.id(), session);
    }

    @Override
    public synchronized boolean delete(String id) {
      return sessions.remove(id) != null;
    }

    @Override
    public synchronized int count() {
      return sessions.size();
    }

    @Override
    public int corruptSkipped() {
      return 0;
    }
  }

  /**
   * A store of one JSON file per session under a fixed folder. Files are written to a temporary
   * name and moved into place atomically, so a crash leaves the old file or the new one, never half
   * of one. A file is loaded only if it is a regular file (never a symbolic link) of at most {@link
   * #MAX_FILE_BYTES} bytes whose content passes every check; anything else is skipped, counted and
   * treated as absent. The id is checked against {@link SessionStore#ID} before it is used in a
   * path.
   */
  final class FileStore implements SessionStore {
    /** The most bytes of one session file that are read. */
    public static final int MAX_FILE_BYTES = 512 * 1024;

    private static final Pattern OWNER = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern FILE = Pattern.compile("[0-9a-f]{32}\\.json");

    private final Path root;
    private final int maxSessions;
    private int corrupt;

    /**
     * Opens (and creates) the folder.
     *
     * @param dir the folder; it is resolved once, so a link in the path is followed here and never
     *     again
     * @param maxSessions the most sessions kept
     * @throws IOException if the folder cannot be created
     */
    public FileStore(Path dir, int maxSessions) throws IOException {
      Files.createDirectories(dir);
      this.root = dir.toRealPath();
      this.maxSessions = maxSessions;
    }

    @Override
    public synchronized Optional<Session> find(String id) {
      if (id == null || !ID.matcher(id).matches()) {
        return Optional.empty();
      }
      Path file = root.resolve(id + ".json");
      try {
        var attrs =
            Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.size() > MAX_FILE_BYTES) {
          corrupt++;
          return Optional.empty();
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
          byte[] bytes = in.readNBytes(MAX_FILE_BYTES + 1);
          if (bytes.length > MAX_FILE_BYTES) {
            corrupt++;
            return Optional.empty();
          }
          return Optional.of(parse(id, new String(bytes, StandardCharsets.UTF_8)));
        }
      } catch (NoSuchFileException e) {
        return Optional.empty();
      } catch (IOException | RuntimeException e) {
        corrupt++;
        return Optional.empty();
      }
    }

    private static Session parse(String id, String text) {
      Map<String, Object> map = Json.readObject(text);
      if (!id.equals(map.get("id"))
          || !(map.get("owner") instanceof String owner)
          || !OWNER.matcher(owner).matches()
          || !(map.get("dropped") instanceof Integer dropped)
          || dropped < 0
          || !(map.get("history") instanceof List<?> raw)
          || raw.size() > Session.MAX_TURNS) {
        throw new IllegalArgumentException("bad session file");
      }
      var turns = new ArrayList<Turn>();
      for (Object o : raw) {
        if (!(o instanceof Map<?, ?> m)
            || !(m.get("role") instanceof String role)
            || !(role.equals("user") || role.equals("assistant"))
            || !(m.get("text") instanceof String body)
            || body.length() > Session.MAX_TURN_CHARS) {
          throw new IllegalArgumentException("bad session file");
        }
        turns.add(new Turn(role, body));
      }
      return new Session(id, owner, turns, dropped);
    }

    @Override
    public synchronized Optional<Session> create(String owner) throws IOException {
      if (count() >= maxSessions) {
        return Optional.empty();
      }
      var session = new Session(newId(), owner, List.of(), 0);
      save(session);
      return Optional.of(session);
    }

    @Override
    public synchronized void save(Session session) throws IOException {
      if (!ID.matcher(session.id()).matches()) {
        throw new IOException("bad session id");
      }
      var turns = new ArrayList<Map<String, Object>>();
      for (Turn t : session.history()) {
        turns.add(Map.of("role", t.role(), "text", t.text()));
      }
      var map = new LinkedHashMap<String, Object>();
      map.put("id", session.id());
      map.put("owner", session.owner());
      map.put("dropped", session.dropped());
      map.put("history", turns);
      byte[] bytes = Json.write(map).getBytes(StandardCharsets.UTF_8);
      if (bytes.length > MAX_FILE_BYTES) {
        throw new IOException("session too large");
      }
      Path target = root.resolve(session.id() + ".json");
      Path temp = root.resolve(session.id() + ".tmp-" + newId().substring(0, 8));
      try {
        Files.write(temp, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(temp);
      }
    }

    @Override
    public synchronized boolean delete(String id) throws IOException {
      if (id == null || !ID.matcher(id).matches()) {
        return false;
      }
      return Files.deleteIfExists(root.resolve(id + ".json"));
    }

    @Override
    public synchronized int count() {
      try (Stream<Path> files = Files.list(root)) {
        return (int)
            files
                .filter(p -> FILE.matcher(p.getFileName().toString()).matches())
                .limit(maxSessions + 1L)
                .count();
      } catch (IOException e) {
        return maxSessions;
      }
    }

    @Override
    public synchronized int corruptSkipped() {
      return corrupt;
    }
  }
}
