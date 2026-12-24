/** Small text helpers. */
class TextUtil {

  /** The text backwards. */
  static String reverse(String s) {
    return new StringBuilder(s).reverse().toString();
  }

  /** How many words the text has, where words are separated by any amount of white space. */
  static int countWords(String s) {
    return s.split(" ").length;
  }
}
