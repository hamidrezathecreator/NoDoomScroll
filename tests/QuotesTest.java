package org.nodoomscroll;
import java.util.*;
public class QuotesTest {
    static int bad;
    static void is(String name, int want, String json) {
        try { var r = Quotes.parse(json); boolean ok = r.size() == want; if (!ok) bad++;
            System.out.println((ok ? "PASS " : "FAIL ") + name + " -> " + r.size() + (r.isEmpty() ? "" : " first=" + r.get(0))); }
        catch (Exception e) { bad++; System.out.println("FAIL " + name + " " + e); }
    }
    public static void main(String[] a) {
        is("array of strings", 2, "[\"One.\", \"Two.\"]");
        is("array of {quote,author}", 2, "[{\"quote\":\"A\",\"author\":\"X\"},{\"quote\":\"B\",\"author\":\"Y\"}]");
        is("array of {text,by}", 1, "[{\"text\":\"A\",\"by\":\"X\"}]");
        is("array of {content,source}", 1, "[{\"content\":\"A\",\"source\":\"S\"}]");
        is("object with quotes array", 3, "{\"quotes\":[\"a\",\"b\",\"c\"]}");
        is("object with meta + array", 2, "{\"version\":1,\"items\":[{\"q\":\"a\"},{\"q\":\"b\"}]}");
        is("BOM first", 1, "\uFEFF[\"x\"]");
        is("skips blanks and huge", 1, "[\"\", \"   \", \"" + "x".repeat(400) + "\", \"ok\"]");
        is("empty", 0, "[]");
        // Stoic file: work and section become the source line.
        try {
            var r = Quotes.parse("{\"quotes\":[{\"text\":\"A\",\"author\":\"Seneca\",\"work\":\"Meditations\",\"section\":\"2.5\"},"
                    + "{\"text\":\"B\",\"author\":\"X\",\"work\":\"W\"},{\"text\":\"C\",\"author\":\"Y\"}]}");
            boolean ok = r.get(0).source().equals("Meditations \u00B7 2.5") && r.get(1).source().equals("W") && r.get(2).source().isEmpty();
            if (!ok) bad++;
            System.out.println((ok ? "PASS " : "FAIL ") + "source line from work + section");
        } catch (Exception e) { bad++; System.out.println("FAIL source " + e); }
        // The shipped file: every quote parsed, none dropped for length, each with an author and a source.
        try {
            var raw = new String(java.nio.file.Files.readAllBytes(java.nio.file.Path.of("ui/quotes.json")), java.nio.charset.StandardCharsets.UTF_8);
            var r = Quotes.parse(raw);
            boolean ok = r.size() == 25 && r.stream().allMatch(q -> !q.by().isEmpty() && !q.source().isEmpty());
            if (!ok) bad++;
            System.out.println((ok ? "PASS " : "FAIL ") + "ui/quotes.json -> " + r.size() + " Stoic quotes, all with author and source");
        } catch (Exception e) { bad++; System.out.println("FAIL ui/quotes.json " + e); }
        System.exit(bad);
    }
}
