package com.learning.agents.integrations;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Where a program's secrets (client secrets, signing keys) come from. The secret stays in the tool
 * layer: it is never put in a prompt, and everything a store returns is registered with a {@link
 * Redactor} so a trace cannot show it.
 */
public interface SecretStore {

  /** A secret name: letters, digits, {@code _} and {@code -}, at most 64 chars. */
  Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");

  /**
   * The secret called {@code name}.
   *
   * @return empty if the store has no such secret
   * @throws SecurityException if the secret exists but is stored unsafely
   * @throws IllegalArgumentException if the name is not a valid secret name
   */
  Optional<String> get(String name);

  /** A store over environment variables ({@code System.getenv()} in a real program). */
  static SecretStore environment(Map<String, String> env) {
    return name -> {
      checkName(name);
      return Optional.ofNullable(env.get(name)).filter(v -> !v.isBlank());
    };
  }

  /**
   * This store, registering every value it returns with {@code redactor} so traces never show it.
   */
  default SecretStore redactedBy(Redactor redactor) {
    return name -> {
      Optional<String> value = get(name);
      value.ifPresent(redactor::register);
      return value;
    };
  }

  /** The first store that has the secret. */
  default SecretStore orElse(SecretStore next) {
    return name -> {
      Optional<String> value = get(name);
      return value.isPresent() ? value : next.get(name);
    };
  }

  /** Throws unless {@code name} is a valid secret name. */
  static void checkName(String name) {
    if (name == null || !NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("bad secret name");
    }
  }

  /**
   * A store of one file per secret in a directory. It refuses a file that other users can read or
   * write, a symbolic link, and a file on a file system without POSIX permissions (where it cannot
   * check), so a leaked {@code chmod 644} shows up as an error instead of working quietly.
   */
  final class FileStore implements SecretStore {

    /** The largest secret file read. */
    public static final int MAX_BYTES = 4_096;

    private static final Set<PosixFilePermission> UNSAFE =
        Set.of(
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_WRITE,
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_WRITE);

    private final Path dir;

    /** A store over the files in {@code dir}. */
    public FileStore(Path dir) {
      this.dir = dir;
    }

    @Override
    public Optional<String> get(String name) {
      checkName(name);
      Path file = dir.resolve(name);
      if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
        return Optional.empty();
      }
      if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        throw new SecurityException("secret " + name + " is not a regular file");
      }
      var view =
          Files.getFileAttributeView(file, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
      if (view == null) {
        throw new SecurityException(
            "cannot check who can read secret " + name + ": no POSIX permissions here");
      }
      try {
        Set<PosixFilePermission> perms = view.readAttributes().permissions();
        for (PosixFilePermission p : UNSAFE) {
          if (perms.contains(p)) {
            throw new SecurityException(
                "secret " + name + " is readable or writable by other users: chmod 600 it");
          }
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
          byte[] bytes = in.readNBytes(MAX_BYTES + 1);
          if (bytes.length > MAX_BYTES) {
            throw new SecurityException("secret " + name + " is over " + MAX_BYTES + " bytes");
          }
          return Optional.of(new String(bytes, StandardCharsets.UTF_8).strip())
              .filter(v -> !v.isEmpty());
        }
      } catch (IOException e) {
        throw new UncheckedIOException("cannot read secret " + name, e);
      }
    }
  }
}
