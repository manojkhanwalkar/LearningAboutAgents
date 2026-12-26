package com.learning.agents.service;

import com.learning.agents.fakes.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A folder of immutable config versions, each in a file named by its content hash. Writes are
 * atomic (a temporary file, then an atomic move), a version is never overwritten, and a load
 * recomputes the hash, so a file edited by hand is detected rather than served. Paths stay under
 * one real root, symlinks are refused, files and the folder are size- and count-capped, and ids are
 * validated before they touch the file system.
 */
public final class ConfigRegistry {

  /** Thrown when a stored file does not hash to its own name, or cannot be read as a config. */
  public static final class TamperedConfigException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    TamperedConfigException(String message) {
      super(message);
    }
  }

  /**
   * Largest config file this registry reads or writes, in bytes: room for the largest valid config
   * even when every character is written as a six-byte JSON escape.
   */
  public static final long MAX_FILE_BYTES = 256 * 1024;

  /** Most versions one registry folder holds. */
  public static final int MAX_VERSIONS = 200;

  private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

  private final Path root;

  /**
   * Opens (and creates, if needed) a registry folder.
   *
   * @param folder the folder; it is resolved to its real path once
   */
  public ConfigRegistry(Path folder) {
    try {
      Files.createDirectories(folder);
      this.root = folder.toRealPath();
    } catch (IOException e) {
      throw new UncheckedIOException("cannot open the config registry", e);
    }
  }

  /**
   * Stores a config under its hash.
   *
   * @param config the config
   * @return its hash; storing the same config again is a no-op
   * @throws IllegalStateException if the registry is full, the file is too large, or a file with
   *     this name already holds different content
   */
  public synchronized String put(AgentConfig config) {
    String hash = config.hash();
    byte[] bytes = Json.write(toMap(config)).getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_FILE_BYTES) {
      throw new IllegalStateException("config file too large");
    }
    Path target = root.resolve(hash + ".json");
    try {
      if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
        if (!Arrays.equals(readCapped(target), bytes)) {
          throw new IllegalStateException("version " + hash + " already exists with other content");
        }
        return hash;
      }
      if (count() >= MAX_VERSIONS) {
        throw new IllegalStateException("registry is full (" + MAX_VERSIONS + " versions)");
      }
      Path temp = Files.createTempFile(root, "put-", ".tmp");
      try {
        Files.write(temp, bytes);
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(temp);
      }
      return hash;
    } catch (IOException e) {
      throw new UncheckedIOException("cannot write the config", e);
    }
  }

  /**
   * Loads a version and verifies it.
   *
   * @param hash the 64-character lowercase hex hash
   * @return the config
   * @throws IllegalArgumentException if the id is not a hash
   * @throws TamperedConfigException if the file is missing, a symlink, too large, unreadable, or
   *     does not hash to its name
   */
  public synchronized AgentConfig load(String hash) {
    if (hash == null || !HASH.matcher(hash).matches()) {
      throw new IllegalArgumentException("not a config hash");
    }
    Path file = root.resolve(hash + ".json");
    try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        throw new TamperedConfigException("no such version (or not a plain file): " + hash);
      }
      AgentConfig config =
          fromMap(Json.readObject(new String(readCapped(file), StandardCharsets.UTF_8)));
      if (!config.hash().equals(hash)) {
        throw new TamperedConfigException("version " + hash + " does not match its content");
      }
      return config;
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read the config", e);
    } catch (RuntimeException e) {
      if (e instanceof TamperedConfigException || e instanceof UncheckedIOException) {
        throw e;
      }
      throw new TamperedConfigException("version " + hash + " cannot be read as a config");
    }
  }

  /**
   * Lists the stored version hashes.
   *
   * @return hashes in name order, at most {@link #MAX_VERSIONS}
   */
  public synchronized List<String> versions() {
    try (Stream<Path> files = Files.list(root)) {
      return files
          .map(p -> p.getFileName().toString())
          .filter(n -> n.endsWith(".json"))
          .map(n -> n.substring(0, n.length() - 5))
          .filter(n -> HASH.matcher(n).matches())
          .sorted()
          .limit(MAX_VERSIONS)
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException("cannot list the registry", e);
    }
  }

  private long count() throws IOException {
    try (Stream<Path> files = Files.list(root)) {
      return files.filter(p -> p.getFileName().toString().endsWith(".json")).count();
    }
  }

  private static byte[] readCapped(Path file) throws IOException {
    if (Files.isSymbolicLink(file) || Files.size(file) > MAX_FILE_BYTES) {
      throw new TamperedConfigException("config file is a symlink or too large");
    }
    return Files.readAllBytes(file);
  }

  private static Map<String, Object> toMap(AgentConfig c) {
    var map = new LinkedHashMap<String, Object>();
    map.put("promptLayers", c.promptLayers());
    map.put("model", c.model());
    map.put("tools", c.tools());
    map.put("temperature", c.temperature());
    map.put("maxOutputTokens", c.maxOutputTokens());
    return map;
  }

  private static AgentConfig fromMap(Map<String, Object> map) {
    return new AgentConfig(
        strings(map.get("promptLayers")),
        (String) map.get("model"),
        strings(map.get("tools")),
        ((Number) map.get("temperature")).doubleValue(),
        ((Number) map.get("maxOutputTokens")).intValue());
  }

  private static List<String> strings(Object value) {
    return ((List<?>) value).stream().map(v -> (String) v).toList();
  }
}
