package de.firefree.player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Order and visibility of the start-page rows (pref_rows, a String in the "jf" preferences). Pure logic, no Android: the
 * self-test runs on the plain JVM (main).
 *
 * Format: comma list of row keys in the shown order; a key with a leading "-" is hidden ("resume,-fav,sim"). Unset or empty =
 * the built-in order, everything visible. Unknown keys are ignored, keys missing from the list are appended (visible) in their
 * built-in order, repeated keys count once. If every row is hidden the built-in list is used (an empty start page is never wanted).
 */
final class RowPrefs {
    private RowPrefs() {}

    static final String PREF = "pref_rows";

    /** One row of the list: its key and whether it is shown. */
    static final class Entry {
        final String key;
        final boolean visible;
        Entry(String key, boolean visible) { this.key = key; this.visible = visible; }
    }

    /** German names of the start-page row keys (settings pages); an unknown key is returned as it is. */
    private static final Map<String, String> NAMES = new LinkedHashMap<>();
    static {
        NAMES.put("resume", "Weiterschauen");
        NAMES.put("newEps", "Neu in deinen Serien");
        NAMES.put("later", "Merkliste");
        NAMES.put("sim", "Weil du etwas gesehen hast");
        NAMES.put("top10m", "Top 10 Filme dieser Woche");
        NAMES.put("top10s", "Top 10 Serien dieser Woche");
        NAMES.put("newMovies", "Neu bei Filmen");
        NAMES.put("newSeries", "Neu bei Serien");
        NAMES.put("stale", "Liegen geblieben");
        NAMES.put("fav", "Favoriten");
        NAMES.put("default", "Empfohlen für dich");
    }

    static String name(String key) { String n = NAMES.get(key); return n == null ? key : n; }

    /** All rows in the stored order with their visibility; `defaults` = the built-in keys in the built-in order. */
    static List<Entry> parse(String pref, String[] defaults) {
        List<String> known = new ArrayList<>();
        for (String d : defaults) if (!known.contains(d)) known.add(d);
        List<Entry> out = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        if (pref != null) {
            for (String part : pref.split(",")) {
                String k = part.trim();
                boolean vis = true;
                if (k.startsWith("-")) { vis = false; k = k.substring(1).trim(); }
                if (k.isEmpty() || !known.contains(k) || seen.contains(k)) continue;
                seen.add(k);
                out.add(new Entry(k, vis));
            }
        }
        for (String k : known) if (!seen.contains(k)) out.add(new Entry(k, true));
        boolean any = false;
        for (Entry e : out) any |= e.visible;
        if (!any) { out.clear(); for (String k : known) out.add(new Entry(k, true)); }
        return out;
    }

    /** The string to store for `list`. */
    static String serialize(List<Entry> list) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : list) {
            if (sb.length() > 0) sb.append(',');
            if (!e.visible) sb.append('-');
            sb.append(e.key);
        }
        return sb.toString();
    }

    /** The visible keys in the shown order. */
    static List<String> visible(String pref, String[] defaults) {
        List<String> out = new ArrayList<>();
        for (Entry e : parse(pref, defaults)) if (e.visible) out.add(e.key);
        return out;
    }

    /** `defs` (built-in order) reduced and re-ordered by the stored preference; `key` reads the row key of a definition. */
    static <T> List<T> arrange(String pref, T[] defs, Function<T, String> key) {
        String[] keys = new String[defs.length];
        for (int i = 0; i < defs.length; i++) keys[i] = key.apply(defs[i]);
        List<T> out = new ArrayList<>();
        for (String k : visible(pref, keys)) for (T d : defs) if (key.apply(d).equals(k)) { out.add(d); break; }
        return out;
    }

    // ------------------------------------------------------------------ self-test

    private static String s(List<Entry> l) { return serialize(l); }

    public static void main(String[] args) {
        String[] d = {"a", "b", "c", "d"};
        // unset / empty: built-in order, all visible
        assert s(parse(null, d)).equals("a,b,c,d");
        assert s(parse("", d)).equals("a,b,c,d");
        // order is taken from the list
        assert s(parse("c,a,b,d", d)).equals("c,a,b,d");
        // unknown keys are ignored, missing ones are appended in the built-in order
        assert s(parse("x,c,y,a", d)).equals("c,a,b,d");
        // hidden keys keep their place; missing ones come back visible at the end
        assert s(parse("b,-a", d)).equals("b,-a,c,d");
        assert visible("b,-a", d).toString().equals("[b, c, d]");
        // repeated keys count once (first wins), blanks and a bare "-" are skipped
        assert s(parse("b,,-,b,-b,a", d)).equals("b,a,c,d");
        // spaces around the keys
        assert s(parse(" c , -a ", d)).equals("c,-a,b,d");
        // everything hidden: fall back to the built-in list
        assert s(parse("-a,-b,-c,-d", d)).equals("a,b,c,d");
        assert visible("-a,-b,-c,-d,x", d).size() == 4;
        // round trip
        assert s(parse(s(parse("d,-b,a", d)), d)).equals("d,-b,a,c");
        // duplicate default keys count once
        assert s(parse(null, new String[] {"a", "a", "b"})).equals("a,b");
        // arrange keeps the definition objects
        String[] defs = {"a1", "b2", "c3"};
        List<String> r = arrange("c,-a", defs, x -> x.substring(0, 1));
        assert r.toString().equals("[c3, b2]") : r;
        assert arrange(null, defs, x -> x.substring(0, 1)).toString().equals("[a1, b2, c3]");
        assert name("fav").equals("Favoriten") && name("zzz").equals("zzz");
        System.out.println("RowPrefs OK");
    }
}
