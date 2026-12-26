package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionStoreTest {

  @TempDir Path dir;

  @Test
  void idsAreRandomHexOfTheRightShape() {
    String a = SessionStore.newId();
    assertTrue(SessionStore.ID.matcher(a).matches());
    assertFalse(a.equals(SessionStore.newId()));
  }

  @Test
  void sessionsSurviveNewStoreOnSameFolder() throws IOException {
    var first = new SessionStore.FileStore(dir, 5);
    var session = first.create("KEY_A").orElseThrow();
    first.save(
        session.with(
            new SessionStore.Turn("user", "hi"), new SessionStore.Turn("assistant", "yo")));
    var second = new SessionStore.FileStore(dir, 5);
    var loaded = second.find(session.id()).orElseThrow();
    assertEquals("KEY_A", loaded.owner());
    assertEquals(2, loaded.history().size());
    assertEquals(1, second.count());
    assertEquals(0, second.corruptSkipped());
  }

  @Test
  void fullStoreRefusesToCreate() throws IOException {
    var store = new SessionStore.FileStore(dir, 2);
    assertTrue(store.create("KEY_A").isPresent());
    assertTrue(store.create("KEY_A").isPresent());
    assertTrue(store.create("KEY_A").isEmpty());
    var memory = new SessionStore.InMemory(1);
    assertTrue(memory.create("KEY_A").isPresent());
    assertTrue(memory.create("KEY_A").isEmpty());
    assertEquals(0, memory.corruptSkipped());
  }

  @Test
  void corruptOversizeAndMismatchedFilesAreSkippedAndCounted() throws IOException {
    var store = new SessionStore.FileStore(dir, 50);
    String bad = "1".repeat(32);
    Files.writeString(dir.resolve(bad + ".json"), "{not json");
    assertTrue(store.find(bad).isEmpty());
    String big = "2".repeat(32);
    Files.write(dir.resolve(big + ".json"), new byte[SessionStore.FileStore.MAX_FILE_BYTES + 1]);
    assertTrue(store.find(big).isEmpty());
    String other = "3".repeat(32);
    String wrongId =
        "{\"id\":\"" + "4".repeat(32) + "\",\"owner\":\"K\",\"dropped\":0,\"history\":[]}";
    Files.writeString(dir.resolve(other + ".json"), wrongId);
    assertTrue(store.find(other).isEmpty());
    String role = "5".repeat(32);
    Files.writeString(
        dir.resolve(role + ".json"),
        "{\"id\":\""
            + role
            + "\",\"owner\":\"K\",\"dropped\":0,"
            + "\"history\":[{\"role\":\"system\",\"text\":\"x\"}]}");
    assertTrue(store.find(role).isEmpty());
    String negative = "7".repeat(32);
    Files.writeString(
        dir.resolve(negative + ".json"),
        "{\"id\":\"" + negative + "\",\"owner\":\"K\",\"dropped\":-1,\"history\":[]}");
    assertTrue(store.find(negative).isEmpty());
    String long20 = "8".repeat(32);
    String turn = "{\"role\":\"user\",\"text\":\"x\"}";
    Files.writeString(
        dir.resolve(long20 + ".json"),
        "{\"id\":\""
            + long20
            + "\",\"owner\":\"K\",\"dropped\":0,\"history\":["
            + String.join(
                ",", java.util.Collections.nCopies(SessionStore.Session.MAX_TURNS + 1, turn))
            + "]}");
    assertTrue(store.find(long20).isEmpty());
    assertEquals(6, store.corruptSkipped());
    assertTrue(store.find("6".repeat(32)).isEmpty());
    assertEquals(6, store.corruptSkipped(), "a missing file is not corrupt");
  }

  @Test
  void symbolicLinkIsNeverFollowed() throws IOException {
    var store = new SessionStore.FileStore(dir, 50);
    var session = store.create("KEY_A").orElseThrow();
    Path outside = Files.createTempFile(dir.getParent(), "outside", ".json");
    try {
      Files.copy(
          dir.resolve(session.id() + ".json"),
          outside,
          java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      String linked = "7".repeat(32);
      Files.createSymbolicLink(dir.resolve(linked + ".json"), outside);
      assertTrue(store.find(linked).isEmpty());
      assertEquals(1, store.corruptSkipped());
    } finally {
      Files.deleteIfExists(outside);
    }
  }

  @Test
  void anInvalidIdNeverReachesThePath() throws IOException {
    var store = new SessionStore.FileStore(dir, 50);
    assertTrue(store.find("../" + "a".repeat(29)).isEmpty());
    assertTrue(store.find(null).isEmpty());
    var forged = new SessionStore.Session("../../etc/passwd", "K", List.of(), 0);
    org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> store.save(forged));
    assertEquals(0, store.corruptSkipped());
  }

  @Test
  void deleteRemovesTheFileAndFreesItsPlace() throws IOException {
    var store = new SessionStore.FileStore(dir, 1);
    String id = store.create("KEY_A").orElseThrow().id();
    assertTrue(store.create("KEY_A").isEmpty());
    assertFalse(store.delete("../" + id));
    assertTrue(store.delete(id));
    assertFalse(Files.exists(dir.resolve(id + ".json")));
    assertTrue(store.find(id).isEmpty());
    assertFalse(store.delete(id));
    assertTrue(store.create("KEY_A").isPresent());
    var memory = new SessionStore.InMemory(1);
    String kept = memory.create("KEY_A").orElseThrow().id();
    assertTrue(memory.delete(kept));
    assertFalse(memory.delete(kept));
  }

  @Test
  void anOversizeSessionIsNotWritten() throws IOException {
    var store = new SessionStore.FileStore(dir, 50);
    var session = store.create("KEY_A").orElseThrow();
    // control characters expand to six bytes each in JSON: 20 turns of 2000 chars stay under the
    // cap
    String heavy = Character.toString(1).repeat(SessionStore.Session.MAX_TURN_CHARS);
    var full = session;
    for (int i = 0; i < SessionStore.Session.MAX_TURNS; i++) {
      full = full.with(new SessionStore.Turn("user", heavy));
    }
    store.save(full);
    assertTrue(
        Files.size(dir.resolve(full.id() + ".json")) < SessionStore.FileStore.MAX_FILE_BYTES);
    assertEquals(1, store.count());
    try (var files = Files.list(dir)) {
      assertTrue(files.allMatch(p -> p.getFileName().toString().endsWith(".json")));
    }
    assertTrue(
        new String(Files.readAllBytes(dir.resolve(full.id() + ".json")), StandardCharsets.UTF_8)
                .length()
            > 0);
  }

  @Test
  void vanishedFolderCountsAsFull(@TempDir Path parent) throws IOException {
    Path gone = parent.resolve("gone");
    var store = new SessionStore.FileStore(gone, 3);
    Files.delete(gone);
    assertEquals(3, store.count());
    assertTrue(store.find("8".repeat(32)).isEmpty());
  }
}
