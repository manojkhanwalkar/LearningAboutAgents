void check(String name, boolean ok) {
  System.out.println((ok ? "PASS " : "FAIL ") + name);
}

check("gcd(12, 18) is 6", MathUtil.gcd(12, 18) == 6);
check("gcd(7, 0) is 7", MathUtil.gcd(7, 0) == 7);
check("isPrime(97)", MathUtil.isPrime(97));
check("isPrime(1) is false", !MathUtil.isPrime(1));
check("reverse(\"abc\") is cba", TextUtil.reverse("abc").equals("cba"));
check("countWords(\"one two three\") is 3", TextUtil.countWords("one two three") == 3);
check("countWords with repeated spaces", TextUtil.countWords("one  two   three") == 3);
check("countWords(\"\") is 0", TextUtil.countWords("") == 0);

var inventory = new Inventory();
inventory.add("pen", 3);
check("count after add", inventory.count("pen") == 3);
check("remove too many changes nothing", !inventory.remove("pen", 4) && inventory.count("pen") == 3);
check("remove some", inventory.remove("pen", 2) && inventory.count("pen") == 1);
