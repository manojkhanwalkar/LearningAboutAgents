import java.util.HashMap;
import java.util.Map;

/** Counts of items by name. */
class Inventory {

  private final Map<String, Integer> counts = new HashMap<>();

  /** Adds n items; n must be positive. */
  void add(String item, int n) {
    if (n <= 0) {
      throw new IllegalArgumentException("n must be positive");
    }
    counts.merge(item, n, Integer::sum);
  }

  /** Removes n items; returns false, and changes nothing, when fewer than n are there. */
  boolean remove(String item, int n) {
    int have = count(item);
    if (n <= 0 || have < n) {
      return false;
    }
    counts.put(item, have - n);
    return true;
  }

  /** How many of the item are there. */
  int count(String item) {
    return counts.getOrDefault(item, 0);
  }
}
