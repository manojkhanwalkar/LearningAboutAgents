package com.learning.agents.service;

import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Who a request is for. A service that serves several customers (tenants) must know, at every point
 * that touches data, which tenant is asking. This class holds that answer in a {@link ScopedValue}:
 * it is set once at the start of a request with {@link #callAs}, visible to every call below it on
 * the same thread, and gone when the request ends, so it cannot leak into the next request that
 * reuses the thread. Every store, cache and tool in {@link MultiTenantAgent} calls {@link #require}
 * first, so code that runs without a tenant fails loudly instead of reading "everyone's" data.
 */
public final class TenantContext {

  /** A valid tenant id: a lowercase letter, then 1 to 31 lowercase letters, digits or hyphens. */
  public static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{1,31}");

  private static final ScopedValue<String> CURRENT = ScopedValue.newInstance();

  private TenantContext() {}

  /** Thrown when code that needs a tenant runs without one. */
  public static final class MissingTenantException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /** Creates the exception with a fixed message that names no tenant. */
    public MissingTenantException() {
      super("no tenant context: this call must run inside TenantContext.callAs");
    }
  }

  /**
   * Checks a tenant id against {@link #ID}.
   *
   * @return the same id
   * @throws IllegalArgumentException if the id is null or not valid (the message does not repeat
   *     the id)
   */
  public static String check(String tenantId) {
    if (tenantId == null || !ID.matcher(tenantId).matches()) {
      throw new IllegalArgumentException("invalid tenant id");
    }
    return tenantId;
  }

  /**
   * The current tenant.
   *
   * @throws MissingTenantException if no tenant is set
   */
  public static String require() {
    if (!CURRENT.isBound()) {
      throw new MissingTenantException();
    }
    return CURRENT.get();
  }

  /** True when a tenant is set on this thread. */
  public static boolean isBound() {
    return CURRENT.isBound();
  }

  /**
   * Runs {@code body} as {@code tenantId}.
   *
   * @throws IllegalArgumentException if the id is not valid
   */
  public static <T> T callAs(String tenantId, Supplier<T> body) {
    return ScopedValue.where(CURRENT, check(tenantId)).call(body::get);
  }

  /** Runs {@code body} as {@code tenantId}. */
  public static void runAs(String tenantId, Runnable body) {
    ScopedValue.where(CURRENT, check(tenantId)).run(body);
  }
}
