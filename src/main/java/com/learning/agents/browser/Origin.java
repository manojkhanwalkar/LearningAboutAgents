package com.learning.agents.browser;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The one web origin (scheme, host and port) a browser agent may visit. The check is exact: another
 * port, another host spelling ({@code 127.1}, a trailing dot), another scheme, a {@code user@host}
 * address, and the non-web schemes {@code file:}, {@code data:} and {@code javascript:} are all
 * refused. A private-network or link-local address is allowed only when it is the allowed origin
 * itself, which is how the sample reaches its local test site and nothing else.
 *
 * @param scheme {@code http} or {@code https}
 * @param host the lower-case host name or address
 * @param port the port, always explicit
 */
public record Origin(String scheme, String host, int port) {

  /** The longest address accepted. */
  public static final int MAX_URL_CHARS = 2048;

  private static final Pattern PRINTABLE_ASCII = Pattern.compile("[\\x21-\\x7E]+");

  /** Normalises the scheme and host to lower case and checks the parts. */
  public Origin {
    scheme = scheme.toLowerCase(Locale.ROOT);
    host = host.toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https")) {
      throw new IllegalArgumentException("only http and https origins are supported");
    }
    if (host.isBlank() || port < 1 || port > 65_535) {
      throw new IllegalArgumentException("an origin needs a host and a port from 1 to 65535");
    }
  }

  /**
   * Reads the origin of an address such as {@code http://127.0.0.1:8080/}; a missing port means the
   * scheme's default.
   *
   * @throws IllegalArgumentException if the address is not an acceptable web address
   */
  public static Origin parse(String url) {
    URI uri = webUri(url);
    if (uri == null) {
      throw new IllegalArgumentException("not an acceptable web address");
    }
    return new Origin(uri.getScheme(), uri.getHost(), effectivePort(uri));
  }

  /** Returns true if {@code url} is a web address on exactly this origin. */
  public boolean allows(String url) {
    URI uri = webUri(url);
    return uri != null
        && uri.getScheme().equalsIgnoreCase(scheme)
        && uri.getHost().equalsIgnoreCase(host)
        && effectivePort(uri) == port;
  }

  /** The origin as an address without a path, such as {@code http://127.0.0.1:8080}. */
  public String base() {
    boolean defaultPort = port == (scheme.equals("https") ? 443 : 80);
    return scheme + "://" + host + (defaultPort ? "" : ":" + port);
  }

  /**
   * Turns a model's address into a full one: a path such as {@code /orders} is placed on this
   * origin, and a full address must be on it.
   *
   * @throws IllegalArgumentException if the address is on another origin or not a web address
   */
  public String resolve(String target) {
    if (target.startsWith("/") && !target.startsWith("//")) {
      String full = base() + target;
      if (allows(full)) {
        return full;
      }
    } else if (allows(target)) {
      return target;
    }
    throw new IllegalArgumentException("address is not on the allowed origin");
  }

  /** Parses {@code url} as a hierarchical web address without user info, or returns null. */
  private static URI webUri(String url) {
    if (url == null
        || url.length() > MAX_URL_CHARS
        || !PRINTABLE_ASCII.matcher(url).matches()
        || url.indexOf('\\') >= 0) {
      return null;
    }
    try {
      URI uri = new URI(url);
      String scheme = uri.getScheme();
      boolean web =
          scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"));
      if (!web || uri.getHost() == null || uri.getUserInfo() != null || uri.isOpaque()) {
        return null;
      }
      return uri;
    } catch (URISyntaxException e) {
      return null;
    }
  }

  private static int effectivePort(URI uri) {
    if (uri.getPort() >= 0) {
      return uri.getPort();
    }
    return uri.getScheme().equalsIgnoreCase("https") ? 443 : 80;
  }
}
