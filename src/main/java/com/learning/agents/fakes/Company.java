package com.learning.agents.fakes;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

/**
 * Fernhill Software's seeded business data, shared by every fake service: customers, orders,
 * invoices, staff, products and tickets. The same seed gives the same company, so every run and
 * test sees the same numbers. All names and addresses are fictional; emails use {@code
 * example.com}.
 *
 * @param customers customers 1 to 10
 * @param orders orders 1001 to 1050
 * @param invoices invoices; customer 7 has 20, 17 of them unpaid
 * @param staff staff members
 * @param products products in the warehouse, with stock
 * @param tickets open support tickets
 */
public record Company(
    List<Customer> customers,
    List<Order> orders,
    List<Invoice> invoices,
    List<Staff> staff,
    List<Product> products,
    List<Ticket> tickets) {

  /** The seed of the default company. */
  public static final long SEED = 42;

  /** A customer. */
  public record Customer(long id, String name, String email, String plan) {}

  /** A paid order. */
  public record Order(long id, long customerId, long amountCents, String currency, String sku) {}

  /** An invoice; {@code status} is {@code paid} or {@code unpaid}. */
  public record Invoice(
      String id, long customerId, long amountDueCents, String status, LocalDate dueDate) {}

  /** A staff member. */
  public record Staff(String id, String name, String role, String team, String managerId) {}

  /** A product and its stock. */
  public record Product(String sku, String name, int stock) {}

  /** A support ticket. */
  public record Ticket(String id, long customerId, String subject, String status) {}

  private static final List<String> NAMES =
      List.of(
          "Avery Lane",
          "Blake Moor",
          "Casey Fenwick",
          "Devon Hart",
          "Emery Stone",
          "Finley Brook",
          "Gray Holloway",
          "Harper Vale",
          "Indigo Marsh",
          "Jordan Reed");

  /** Copies the lists. */
  public Company {
    customers = List.copyOf(customers);
    orders = List.copyOf(orders);
    invoices = List.copyOf(invoices);
    staff = List.copyOf(staff);
    products = List.copyOf(products);
    tickets = List.copyOf(tickets);
  }

  /** The default company, from {@link #SEED}. */
  public static Company seeded() {
    return seeded(SEED);
  }

  /** A company generated from {@code seed}; the shape (ids and counts) never depends on it. */
  public static Company seeded(long seed) {
    var random = new Random(seed);
    var customers = new ArrayList<Customer>();
    for (int i = 0; i < NAMES.size(); i++) {
      String name = NAMES.get(i);
      customers.add(
          new Customer(
              i + 1L,
              name,
              name.toLowerCase(Locale.ROOT).replace(' ', '.') + "@example.com",
              i % 3 == 0 ? "team" : "starter"));
    }
    List<String> skus = List.of("FS-LEDGER", "FS-SYNC", "FS-AUDIT", "FS-LAPTOP");
    var orders = new ArrayList<Order>();
    for (long id = 1001; id <= 1050; id++) {
      long customer = id == 1042 ? 7 : 1 + (id % 10);
      orders.add(
          new Order(
              id, customer, 1_000 + 100L * random.nextInt(90), "USD", skus.get((int) (id % 3))));
    }
    var invoices = new ArrayList<Invoice>();
    for (long c = 1; c <= 10; c++) {
      int count = c == 7 ? 20 : 3;
      for (int n = 1; n <= count; n++) {
        boolean unpaid = c == 7 ? n > 3 : n == count;
        invoices.add(
            new Invoice(
                String.format(Locale.ROOT, "inv_%d_%02d", c, n),
                c,
                500 + 25L * random.nextInt(40),
                unpaid ? "unpaid" : "paid",
                LocalDate.of(2026, 1, 1).plusDays(7L * n)));
      }
    }
    var staff =
        List.of(
            new Staff("s1", "Morgan Pike", "Engineering manager", "platform", null),
            new Staff("s2", "Riley Shaw", "IT administrator", "it", null),
            new Staff("s3", "Quinn Abbott", "Backend engineer", "platform", "s1"),
            new Staff("s4", "Sam Okafor", "Support lead", "support", null),
            new Staff("s5", "Taylor Nguyen", "Backend engineer", "platform", "s1"));
    var products =
        List.of(
            new Product("FS-LEDGER", "Ledger licence", 100),
            new Product("FS-SYNC", "Sync add-on", 100),
            new Product("FS-AUDIT", "Audit pack", 2),
            new Product("FS-LAPTOP", "Engineer laptop", 5));
    var tickets =
        List.of(
            new Ticket("T-100", 3, "Invoice shows the wrong VAT number", "open"),
            new Ticket("T-101", 7, "Refund for a duplicate charge", "open"),
            new Ticket("T-102", 5, "Sync stopped after the update", "open"),
            new Ticket("T-103", 1, "How do I export my ledger?", "open"));
    return new Company(customers, orders, invoices, staff, products, tickets);
  }

  /** The order with {@code id}. */
  public Optional<Order> order(long id) {
    return orders.stream().filter(o -> o.id() == id).findFirst();
  }

  /** The customer with {@code id}. */
  public Optional<Customer> customer(long id) {
    return customers.stream().filter(c -> c.id() == id).findFirst();
  }

  /** The ticket with {@code id}. */
  public Optional<Ticket> ticket(String id) {
    return tickets.stream().filter(t -> t.id().equals(id)).findFirst();
  }

  /** Team documents the onboarding example retrieves from, keyed by title. */
  public static Map<String, String> teamDocs() {
    return Map.of(
        "platform-handbook",
        "The platform team owns Ledger Sync. Stand-up is at 09:30. New engineers pair with a buddy"
            + " for the first two weeks and ship a small change by Friday.",
        "dev-setup",
        "Clone the ledger repository, run ./mvnw verify, and ask IT for VPN access. The staging"
            + " database is reset every night.",
        "on-call",
        "New engineers join the on-call rota after their first month, shadowing first.");
  }
}
