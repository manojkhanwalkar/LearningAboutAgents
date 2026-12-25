package com.learning.agents.fakes;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;

/**
 * Every fake service of Fernhill Software, started together on free loopback ports with one token
 * authority, one clock and one seeded {@link Company}. Close it to stop them all.
 *
 * <pre>{@code
 * try (var fakes = FakeServices.start(new ManualClock())) {
 *   URI billing = fakes.billing().baseUri();
 * }
 * }</pre>
 */
public final class FakeServices implements AutoCloseable {

  /** How long access tokens live unless a test sets otherwise. */
  public static final Duration ACCESS_TTL = Duration.ofMinutes(15);

  private final ManualClock clock;
  private final Company company;
  private final TokenAuthority authority;
  private final String clientSecret;
  private final OAuthServer oauth;
  private final BillingService billing;
  private final TicketingService ticketing;
  private final CrmService crm;
  private final DirectoryService calendar;
  private final DirectoryService taskTracker;
  private final WarehouseService warehouse;

  private FakeServices(ManualClock clock, Company company, Duration accessTtl) {
    this.clock = clock;
    this.company = company;
    this.authority = new TokenAuthority(clock);
    byte[] secret = new byte[24];
    new SecureRandom().nextBytes(secret);
    this.clientSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    this.oauth = new OAuthServer(authority, clock, clientSecret, accessTtl);
    this.billing = new BillingService(authority, clock, company);
    this.ticketing = new TicketingService(authority, clock, company);
    this.crm = new CrmService(authority, clock, company);
    this.calendar = DirectoryService.calendar(authority, clock);
    this.taskTracker = DirectoryService.taskTracker(authority, clock);
    this.warehouse = new WarehouseService(authority, clock, company);
  }

  /** Starts every service over the default company with {@link #ACCESS_TTL}. */
  public static FakeServices start(ManualClock clock) {
    return new FakeServices(clock, Company.seeded(), ACCESS_TTL);
  }

  /** Starts every service over {@code company} with {@link #ACCESS_TTL}. */
  public static FakeServices start(ManualClock clock, Company company) {
    return new FakeServices(clock, company, ACCESS_TTL);
  }

  /** Starts every service with access tokens that live {@code accessTtl}. */
  public static FakeServices start(ManualClock clock, Duration accessTtl) {
    return new FakeServices(clock, Company.seeded(), accessTtl);
  }

  /**
   * Issues a token pair directly, for examples that are not about consent. A real program gets its
   * tokens through the OAuth flow (chapter 96).
   */
  public TokenAuthority.Issued tokenFor(String subject, Set<String> scopes) {
    return authority.issue(subject, OAuthServer.CLIENT_ID, scopes, oauth.accessTtl());
  }

  /** The shared clock. */
  public ManualClock clock() {
    return clock;
  }

  /** The seeded company. */
  public Company company() {
    return company;
  }

  /** The secret of {@link OAuthServer#CLIENT_ID}, freshly generated for this run. */
  public String clientSecret() {
    return clientSecret;
  }

  /** The OAuth authorization server. */
  public OAuthServer oauth() {
    return oauth;
  }

  /** Billing: orders, refunds, invoices, charges. */
  public BillingService billing() {
    return billing;
  }

  /** Ticketing: tickets, events, webhooks. */
  public TicketingService ticketing() {
    return ticketing;
  }

  /** CRM: customers and messages. */
  public CrmService crm() {
    return crm;
  }

  /** The calendar. */
  public DirectoryService calendar() {
    return calendar;
  }

  /** The task tracker. */
  public DirectoryService taskTracker() {
    return taskTracker;
  }

  /** The warehouse: stock, shipping, equipment. */
  public WarehouseService warehouse() {
    return warehouse;
  }

  /** Stops every service. */
  @Override
  public void close() {
    for (FakeService s :
        List.of(oauth, billing, ticketing, crm, calendar, taskTracker, warehouse)) {
      s.close();
    }
  }
}
