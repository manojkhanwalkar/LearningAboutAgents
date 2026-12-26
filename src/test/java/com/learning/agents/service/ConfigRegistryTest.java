package com.learning.agents.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigRegistryTest {

  @TempDir Path dir;

  private static AgentConfig config(String prompt) {
    return new AgentConfig(List.of(prompt), "llama3.1", List.of("lookup_order"), 0.2, 512);
  }

  @Test
  void storesUnderItsHashAndLoadsItBack() {
    var registry = new ConfigRegistry(dir.resolve("reg"));
    var original = config("p1");
    String hash = registry.put(original);
    assertEquals(original.hash(), hash);
    assertEquals(original, registry.load(hash));
    assertEquals(List.of(hash), registry.versions());
    assertTrue(Files.exists(dir.resolve("reg").resolve(hash + ".json")));
  }

  @Test
  void storingTheSameConfigTwiceChangesNothing() {
    var registry = new ConfigRegistry(dir);
    assertEquals(registry.put(config("p1")), registry.put(config("p1")));
    assertEquals(1, registry.versions().size());
  }

  @Test
  void leavesNoTemporaryFilesBehind() throws IOException {
    new ConfigRegistry(dir).put(config("p1"));
    try (var files = Files.list(dir)) {
      assertEquals(1, files.count());
    }
  }

  @Test
  void refusesToOverwriteDifferentContentUnderTheSameName() throws IOException {
    var registry = new ConfigRegistry(dir);
    String hash = registry.put(config("p1"));
    Files.writeString(dir.resolve(hash + ".json"), "{\"x\":1}");
    assertThrows(IllegalStateException.class, () -> registry.put(config("p1")));
  }

  @Test
  void detectsTamperedFile() throws IOException {
    var registry = new ConfigRegistry(dir);
    String hash = registry.put(config("p1"));
    Path file = dir.resolve(hash + ".json");
    Files.writeString(file, Files.readString(file).replace("p1", "p2"));
    var e = assertThrows(ConfigRegistry.TamperedConfigException.class, () -> registry.load(hash));
    assertTrue(e.getMessage().contains("does not match"));
  }

  @Test
  void corruptOrMissingFileIsReportedNotServed() throws IOException {
    var registry = new ConfigRegistry(dir);
    String hash = registry.put(config("p1"));
    String missing = "a".repeat(64);
    assertThrows(ConfigRegistry.TamperedConfigException.class, () -> registry.load(missing));
    Files.writeString(dir.resolve(hash + ".json"), "not json");
    assertThrows(ConfigRegistry.TamperedConfigException.class, () -> registry.load(hash));
    Files.writeString(dir.resolve(hash + ".json"), "{\"model\":\"m\"}");
    assertThrows(ConfigRegistry.TamperedConfigException.class, () -> registry.load(hash));
  }

  @Test
  void refusesAnOversizedFile() throws IOException {
    var registry = new ConfigRegistry(dir);
    String hash = registry.put(config("p1"));
    Files.write(
        dir.resolve(hash + ".json"),
        "x".repeat((int) ConfigRegistry.MAX_FILE_BYTES + 1).getBytes(StandardCharsets.UTF_8));
    assertThrows(ConfigRegistry.TamperedConfigException.class, () -> registry.load(hash));
    assertThrows(ConfigRegistry.TamperedConfigException.class, () -> registry.put(config("p1")));
  }

  @Test
  void acceptsLargeConfigUnderTheCap() {
    var registry = new ConfigRegistry(dir);
    var big =
        new AgentConfig(
            List.of(
                "a".repeat(4_000),
                "b".repeat(4_000),
                "c".repeat(4_000),
                "d".repeat(4_000),
                "e".repeat(4_000),
                "f".repeat(4_000),
                "g".repeat(4_000),
                "h".repeat(4_000)),
            "m",
            List.of(),
            0,
            1);
    // 32,000 characters fit under the 256 KiB cap, so this is accepted.
    assertEquals(big.hash(), registry.put(big));
  }

  @Test
  void acceptsTheLargestConfigEvenWhenEveryCharacterIsEscaped() {
    var registry = new ConfigRegistry(dir);
    var layers = new java.util.ArrayList<String>();
    for (int i = 0; i < AgentConfig.MAX_LAYERS; i++) {
      layers.add(String.valueOf((char) (i + 1)).repeat(AgentConfig.MAX_LAYER_CHARS));
    }
    // Control characters are written as six-byte JSON escapes: about 192,000 bytes on disk.
    var big = new AgentConfig(layers, "m", List.of(), 0, 1);
    assertEquals(big.hash(), registry.put(big));
    assertEquals(big, registry.load(big.hash()));
  }

  @Test
  void refusesSymlinks() throws IOException {
    var registry = new ConfigRegistry(dir.resolve("reg"));
    String hash = registry.put(config("p1"));
    Path outside = dir.resolve("outside.json");
    Path link = dir.resolve("reg").resolve(hash + ".json");
    Files.move(link, outside);
    Files.createSymbolicLink(link, outside);
    assertThrows(ConfigRegistry.TamperedConfigException.class, () -> registry.load(hash));
    assertThrows(ConfigRegistry.TamperedConfigException.class, () -> registry.put(config("p1")));
  }

  @Test
  void validatesIdsBeforeTouchingTheFileSystem() {
    var registry = new ConfigRegistry(dir);
    assertThrows(IllegalArgumentException.class, () -> registry.load("../../etc/passwd"));
    assertThrows(IllegalArgumentException.class, () -> registry.load(null));
    assertThrows(IllegalArgumentException.class, () -> registry.load("A".repeat(64)));
  }

  @Test
  void capsTheNumberOfVersions() {
    var registry = new ConfigRegistry(dir);
    for (int i = 0; i < ConfigRegistry.MAX_VERSIONS; i++) {
      registry.put(config("p" + i));
    }
    assertThrows(IllegalStateException.class, () -> registry.put(config("one more")));
    assertEquals(ConfigRegistry.MAX_VERSIONS, registry.versions().size());
    registry.put(config("p0"));
  }

  @Test
  void ignoresStrayFilesWhenListing() throws IOException {
    var registry = new ConfigRegistry(dir);
    Files.writeString(dir.resolve("notes.json"), "{}");
    Files.writeString(dir.resolve("readme.txt"), "x");
    assertEquals(List.of(), registry.versions());
  }
}
