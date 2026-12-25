package com.learning.agents.fakes;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A fake service that keeps user accounts and items assigned to them: the calendar (items are
 * events, scope {@code calendar:write}) and the task tracker (items are tasks, scope {@code
 * tasks:write}) are both this shape, so one class serves both.
 *
 * <ul>
 *   <li>{@code POST /users} (idempotent): {@code {"name", "email"}}; an email already registered
 *       answers 409 with the existing id
 *   <li>{@code GET /users}: every account as {@code {"data": [{"id", "name", "email"}]}}
 *   <li>{@code POST /{items}} (idempotent): {@code {"user_id", "title"}}
 *   <li>{@code GET /{items}?user_id=}
 * </ul>
 */
public final class DirectoryService extends FakeService {

  /** The most users or items kept. */
  public static final int MAX_ROWS = 1_000;

  /** An account. */
  public record User(String id, String name, String email) {}

  /** An event or task. */
  public record Item(String id, String userId, String title) {}

  private final String itemName;
  private final List<User> users = new ArrayList<>();
  private final List<Item> items = new ArrayList<>();

  /**
   * Starts the service.
   *
   * @param itemName the plural path of the items, {@code events} or {@code tasks}
   * @param scope the scope every route needs
   */
  public DirectoryService(TokenAuthority authority, Clock clock, String itemName, String scope) {
    super(authority, clock);
    this.itemName = itemName;
    route("POST", "/users", scope, true, this::addUser);
    route("GET", "/users", scope, false, this::listUsers);
    route("POST", "/" + itemName, scope, true, this::addItem);
    route("GET", "/" + itemName, scope, false, this::listItems);
  }

  /** The calendar service. */
  public static DirectoryService calendar(TokenAuthority authority, Clock clock) {
    return new DirectoryService(authority, clock, "events", "calendar:write");
  }

  /** The task tracker service. */
  public static DirectoryService taskTracker(TokenAuthority authority, Clock clock) {
    return new DirectoryService(authority, clock, "tasks", "tasks:write");
  }

  /** Accounts, oldest first. */
  public synchronized List<User> users() {
    return List.copyOf(users);
  }

  /** Items, oldest first. */
  public synchronized List<Item> items() {
    return List.copyOf(items);
  }

  private static String text(Map<String, Object> json, String field) {
    if (json.get(field) instanceof String s && !s.isBlank() && s.length() <= 200) {
      return s;
    }
    throw new ApiError(400, "invalid_request", field + " is required (at most 200 chars)");
  }

  private synchronized Response addUser(Request request) {
    Map<String, Object> json = request.json();
    String name = text(json, "name");
    String email = text(json, "email");
    for (User u : users) {
      if (u.email().equals(email)) {
        return Response.json(409, Map.of("error", "exists", "id", u.id()));
      }
    }
    if (users.size() >= MAX_ROWS) {
      throw new ApiError(409, "full", "too many users");
    }
    var user = new User("u" + (users.size() + 1), name, email);
    users.add(user);
    return Response.json(201, Map.of("id", user.id()));
  }

  private synchronized Response addItem(Request request) {
    Map<String, Object> json = request.json();
    String userId = text(json, "user_id");
    String title = text(json, "title");
    if (users.stream().noneMatch(u -> u.id().equals(userId))) {
      throw new ApiError(404, "not_found", "no such user");
    }
    if (items.size() >= MAX_ROWS) {
      throw new ApiError(409, "full", "too many " + itemName);
    }
    var item = new Item(itemName.charAt(0) + Integer.toString(items.size() + 1), userId, title);
    items.add(item);
    return Response.json(201, Map.of("id", item.id()));
  }

  private synchronized Response listUsers(Request request) {
    var rows = new ArrayList<Map<String, Object>>();
    for (User u : users) {
      var row = new LinkedHashMap<String, Object>();
      row.put("id", u.id());
      row.put("name", u.name());
      row.put("email", u.email());
      rows.add(row);
    }
    return Response.json(200, Map.of("data", rows));
  }

  private synchronized Response listItems(Request request) {
    String userId = request.query().get("user_id");
    var rows = new ArrayList<Map<String, Object>>();
    for (Item i : items) {
      if (userId == null || userId.equals(i.userId())) {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", i.id());
        row.put("user_id", i.userId());
        row.put("title", i.title());
        rows.add(row);
      }
    }
    return Response.json(200, Map.of("data", rows));
  }
}
