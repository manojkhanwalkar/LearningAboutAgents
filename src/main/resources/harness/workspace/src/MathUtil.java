/** Small number helpers. */
class MathUtil {

  /** Greatest common divisor of two non-negative numbers. */
  static long gcd(long a, long b) {
    while (b != 0) {
      long t = a % b;
      a = b;
      b = t;
    }
    return a;
  }

  /** Whether n is a prime number. */
  static boolean isPrime(int n) {
    if (n < 2) {
      return false;
    }
    for (int i = 2; (long) i * i <= n; i++) {
      if (n % i == 0) {
        return false;
      }
    }
    return true;
  }
}
