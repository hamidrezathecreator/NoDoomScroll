package org.nodoomscroll;

import android.content.Context;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Stoic quotes for the block screen, read from ui/quotes.json (unpacked with the app files). Accepts a list of
 * strings, a list of objects, or an object holding such a list. Falls back to a few built-in lines until the
 * file has been unpacked, or if it cannot be read.
 */
final class Quotes {
    /** {@code source} is the work and section, e.g. "Meditations \u00B7 2.5"; empty when the file has none. */
    record Quote(String text, String by, String source) {
        Quote(String text, String by) { this(text, by, ""); }
    }

    private static final String[] TEXT_KEYS = {"quote", "text", "content", "body", "message", "q"};
    private static final String[] BY_KEYS = {"author", "by", "source", "person", "name", "a"};
    private static final List<Quote> FALLBACK = Collections.unmodifiableList(Arrays.asList(
            new Quote("While we are postponing, life speeds by.", "Seneca", "On the Shortness of Life \u00B7 9"),
            new Quote("Confine yourself to the present.", "Marcus Aurelius", "Meditations \u00B7 8.36"),
            new Quote("Some things are in our control and others not.", "Epictetus", "Enchiridion \u00B7 1")));

    private final Random random = new Random();
    private List<Quote> list = FALLBACK;
    private boolean fromFile;
    private int last = -1;

    private static File file(Context c) { return new File(c.getFilesDir(), "app/ui/quotes.json"); }

    /** Cheap to call often: it reads the file only while the built-in lines are in use. */
    synchronized Quote pick(Context context) {
        if (!fromFile) load(context);
        int i = random.nextInt(list.size());
        if (list.size() > 1 && i == last) i = (i + 1) % list.size();
        last = i;
        return list.get(i);
    }

    private void load(Context context) {
        File f = file(context);
        if (!f.exists()) return;
        try {
            String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            List<Quote> found = parse(raw);
            if (!found.isEmpty()) {
                list = found;
                fromFile = true;
            }
        } catch (Exception x) { // a bad file must never stop the block screen
            android.util.Log.e("NoDoomScroll", "quotes unreadable", x);
        }
    }

    static List<Quote> parse(String raw) throws org.json.JSONException {
        Object root = new JSONTokener(raw.startsWith("\uFEFF") ? raw.substring(1) : raw).nextValue();
        JSONArray array = root instanceof JSONArray ? (JSONArray) root : null;
        if (array == null && root instanceof JSONObject) {
            JSONObject o = (JSONObject) root;
            for (Iterator<String> keys = o.keys(); keys.hasNext() && array == null; ) {
                Object v = o.opt(keys.next());
                if (v instanceof JSONArray) array = (JSONArray) v;
            }
        }
        List<Quote> out = new ArrayList<>();
        if (array == null) return out;
        for (int i = 0; i < array.length(); i++) {
            Object item = array.opt(i);
            String text = null, by = "", source = "";
            if (item instanceof String) {
                text = (String) item;
            } else if (item instanceof JSONObject) {
                JSONObject o = (JSONObject) item;
                for (String k : TEXT_KEYS) if (text == null && o.optString(k, "").length() > 0) text = o.optString(k);
                for (String k : BY_KEYS) if (by.isEmpty() && o.optString(k, "").length() > 0) by = o.optString(k);
                String work = o.optString("work", "").trim(), section = o.optString("section", "").trim();
                source = work.isEmpty() ? "" : section.isEmpty() ? work : work + " \u00B7 " + section;
            }
            if (text != null && !text.trim().isEmpty() && text.length() <= 320) out.add(new Quote(text.trim(), by.trim(), source));
        }
        return out;
    }
}
