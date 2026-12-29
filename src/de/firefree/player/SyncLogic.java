package de.firefree.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The settings that wander between the devices of an account, in the form of the PC app (Sync in desktop/app/extras.js), and what they
 * are called here. Only what stands in this file ever leaves the device. Values are Boolean, Integer, String or List of String.
 * A value this app does not know is neither taken over nor overwritten, unless the user chooses something here later.
 */
final class SyncLogic {
    private SyncLogic() {}

    static final String ROWS = "pref_rows", DEFS = "defs"; // DEFS: the rows this device has, "a,b,c"; put beside the preferences by the caller
    private static final String VOICE = "djSound2";

    /** PC key -> {own key, PC value, own value, PC value, own value ...}; only the own key = the same value on both sides. */
    private static final Map<String, Object[]> KEYS = new LinkedHashMap<>();
    static {
        for (String k : new String[] {"audio", "subLang"}) KEYS.put(k, new Object[] {k.equals("audio") ? "pref_audio_lang" : "pref_sub_lang",
                "", "", "de", "deu", "de", "ger", "en", "eng", "ja", "jpn", "fr", "fra", "fr", "fre", "es", "spa", "it", "ita", "tr", "tur", "ar", "ara"});
        KEYS.put("subs", new Object[] {"pref_subs", "forced", 0, "always", 1, "off", 2}); // "" = as the server says: not here
        KEYS.put("subSize", new Object[] {"pref_sub_size", "s", 0, "", 1, "l", 2, "xl", 3});
        KEYS.put("subColor", new Object[] {"pref_sub_color", "", 0, "yellow", 1});
        KEYS.put("subBack", new Object[] {"pref_sub_bg", "", true, "none", false, "solid", true});
        KEYS.put("subPos", new Object[] {"pref_sub_pos", "", 0, "", -1, "high", 2, "high", 1, "high", 3, "high", 4, "top", 6, "top", 5});
        KEYS.put("echo", new Object[] {"pref_echo_subs"});
        KEYS.put("autoplay", new Object[] {"pref_autoplay_next"});
        KEYS.put("still", new Object[] {"pref_still", 0, 0, 2, 2, 4, 4, 6, 6});
        KEYS.put("jump", new Object[] {"pref_jump", 5, 5, 10, 10, 15, 15, 30, 30});
        KEYS.put("jumpBook", new Object[] {"abBack", 10, 10, 15, 15, 30, 30, 60, 60});
        KEYS.put("intro", new Object[] {"pref_skip_intro", "button", 0, "auto", 1, "off", 2});
        KEYS.put("fade", new Object[] {"pref_crossfade", 0, 0, 2, 2, 4, 4, 6, 6, 8, 8, 12, 12});
        KEYS.put("gain", new Object[] {"pref_replaygain", "", 0, "track", 1, "album", 2});
        KEYS.put("similar", new Object[] {"autoMix"});
        KEYS.put("djVoice", new Object[] {VOICE});
        KEYS.put("spoiler", new Object[] {"pref_spoiler"});
        KEYS.put("theme", new Object[] {"pref_theme_music"});
        KEYS.put("clip", new Object[] {"pref_trailer_bg"});
        KEYS.put("clipSound", new Object[] {"pref_trailer_sound"});
        KEYS.put("slides", new Object[] {"pref_hero_autoplay"});
        KEYS.put("rows", new Object[] {ROWS});
        KEYS.put("hidden", new Object[] {ROWS});
    }

    /** Start-page rows: {PC, here}. */
    private static final String[][] SAME = {{"resume", "resume"}, {"later", "later"}, {"fresh", "newEps"}, {"because", "sim"}, {"topMovie", "top10m"}, {"topShow", "top10s"},
            {"fav", "fav"}, {"movies", "newMovies"}, {"series", "newSeries"}, {"left", "stale"}};

    static Iterable<String> keys() { return KEYS.keySet(); }
    static boolean from(String key, String pref) { return KEYS.get(key)[0].equals(pref); }

    private static String row(String k, int from) { for (String[] s : SAME) if (s[from].equals(k)) return s[1 - from]; return null; }

    /** What is set here, as the PC app writes it; null = nothing chosen, or nothing the PC app knows. */
    static Object toPc(String key, Map<String, ?> p) {
        Object[] m = KEYS.get(key);
        Object v = p.get((String) m[0]);
        if (v == null) return null;
        if (key.equals("djVoice")) return v instanceof Integer ? (Integer) v < 0 ? "own" : "gemini" : null;
        if (key.equals("rows") || key.equals("hidden")) {
            if (v.toString().isEmpty()) return null;
            List<String> l = new ArrayList<>();
            for (RowPrefs.Entry e : entries(p)) if (row(e.key, 1) != null && (key.equals("rows") || !e.visible)) l.add(row(e.key, 1));
            return l;
        }
        if (m.length == 1) return v instanceof Boolean ? v : null;
        for (int i = 1; i < m.length; i += 2) if (m[i + 1].equals(v)) return m[i];
        return null;
    }

    /** What to store here for a value of the PC app; null = not understood. */
    static Map<String, Object> fromPc(String key, Object v, Map<String, ?> p) {
        Object[] m = KEYS.get(key);
        Object mine = null;
        if (key.equals("djVoice")) {
            Object now = p.get(VOICE), old = p.get("djSound");
            if ("own".equals(v)) mine = -1;
            else if ("gemini".equals(v)) mine = now instanceof Integer && (Integer) now >= 0 ? now : old instanceof Integer ? old : (Object) 0;
        } else if (key.equals("rows") || key.equals("hidden")) {
            if (v instanceof List) mine = RowPrefs.serialize(key.equals("rows") ? order(entries(p), (List<?>) v) : hide(entries(p), (List<?>) v));
        } else if (m.length == 1) { if (v instanceof Boolean) mine = v; }
        else for (int i = 1; i < m.length && mine == null; i += 2) if (m[i].equals(v)) mine = m[i + 1];
        return mine == null ? null : Collections.singletonMap((String) m[0], mine);
    }

    private static List<RowPrefs.Entry> entries(Map<String, ?> p) {
        return RowPrefs.parse(p.get(ROWS) == null ? "" : p.get(ROWS).toString(), String.valueOf(p.get(DEFS)).split(","));
    }

    /** Rows both apps have change places among themselves, the others stay where they are. */
    private static List<RowPrefs.Entry> order(List<RowPrefs.Entry> l, List<?> pc) {
        List<RowPrefs.Entry> want = new ArrayList<>();
        for (Object o : pc) for (RowPrefs.Entry e : l) if (e.key.equals(row(String.valueOf(o), 0)) && !want.contains(e)) want.add(e);
        for (RowPrefs.Entry e : l) if (row(e.key, 1) != null && !want.contains(e)) want.add(e); // unknown there: behind the others, as the PC app does it
        List<RowPrefs.Entry> out = new ArrayList<>();
        int n = 0;
        for (RowPrefs.Entry e : l) out.add(row(e.key, 1) == null ? e : want.get(n++));
        return out;
    }

    private static List<RowPrefs.Entry> hide(List<RowPrefs.Entry> l, List<?> pc) {
        List<RowPrefs.Entry> out = new ArrayList<>();
        for (RowPrefs.Entry e : l) out.add(row(e.key, 1) == null ? e : new RowPrefs.Entry(e.key, !pc.contains(row(e.key, 1))));
        return out;
    }

    /** What goes to the account: for the row lists, what is there about rows this device does not have is kept. */
    private static Object send(String key, Object mine, Object there) {
        if (!(mine instanceof List) || !(there instanceof List)) return mine;
        List<Object> own = new ArrayList<>((List<?>) mine), out = new ArrayList<>();
        if (key.equals("hidden")) {
            for (Object o : (List<?>) there) if (row(String.valueOf(o), 0) == null) out.add(o);
            out.addAll(own);
            return out;
        }
        int n = 0;
        for (Object o : (List<?>) there) if (!own.contains(o)) out.add(o); else if (n < own.size()) out.add(own.get(n++));
        while (n < own.size()) out.add(own.get(n++));
        return out;
    }

    static final class Far {
        final long at;
        final Object v;
        Far(long at, Object v) { this.at = at; this.v = v; }
    }

    static final class Result {
        final Map<String, Object> take = new HashMap<>(); // own key -> value to store
        final Map<String, Long> when = new HashMap<>();   // PC key -> time of the choice that counts
        final Map<String, Object> send = new LinkedHashMap<>(); // PC key -> value for the account
    }

    /** For each setting the later choice wins; one from before the exchange has no time and gives way (Logic.synced of the PC app). */
    static Result merge(Map<String, ?> prefs, Map<String, Long> at, Map<String, Far> far, long now) {
        Result r = new Result();
        Map<String, Object> p = new HashMap<>(prefs);
        for (String k : KEYS.keySet()) {
            Far f = far.get(k);
            if (f != null && f.at > now + 86_400_000L) f = null; // a clock that is wrong would win for ever
            long mine = at.containsKey(k) ? at.get(k) : 0;
            Object own = toPc(k, p);
            if (f != null && f.at > mine) {
                Map<String, Object> m = fromPc(k, f.v, p);
                if (m == null) continue;
                r.when.put(k, f.at);
                if (f.v.equals(own)) continue; // several of our values are one there: keep the finer one
                p.putAll(m);
                r.take.putAll(m);
            } else if (own != null && (f == null || mine > f.at)) {
                r.when.put(k, mine > 0 ? mine : now);
                r.send.put(k, send(k, own, f == null ? null : f.v));
            }
        }
        return r;
    }

    // ------------------------------------------------------------------ self test

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    public static void main(String[] a) {
        long now = 1_800_000_000_000L;
        for (String k : KEYS.keySet()) { // every value of the PC app comes back as it was
            Object[] m = KEYS.get(k);
            for (int i = 1; i < m.length; i += 2) {
                Map<String, Object> p = fromPc(k, m[i], map());
                assert p != null && (Objects.equals(toPc(k, p), m[i]) || m[i].equals("solid")) : k + " " + m[i];
            }
            assert toPc(k, map()) == null : k + ": nothing chosen, nothing sent";
            assert fromPc(k, 77, map()) == null && fromPc(k, "?", map()) == null : k;
        }
        assert toPc("audio", map("pref_audio_lang", "ger")).equals("de") && toPc("audio", map("pref_audio_lang", "kor")) == null;
        assert fromPc("audio", "de", map()).equals(map("pref_audio_lang", "deu")) && fromPc("subs", "", map()) == null;
        assert toPc("subPos", map("pref_sub_pos", 3)).equals("high") && fromPc("djVoice", "gemini", map("djSound2", -1, "djSound", 4)).equals(map("djSound2", 4));

        // the later choice wins, one without a time gives way
        Map<String, Far> far = new HashMap<>();
        far.put("jump", new Far(50, 30));
        far.put("still", new Far(50, 6));
        far.put("fade", new Far(50, 9));       // not offered here
        far.put("subs", new Far(50, ""));      // not known here
        far.put("gain", new Far(now * 2, "")); // wrong clock
        far.put("subPos", new Far(50, "high"));
        Map<String, Long> at = new HashMap<>();
        at.put("still", 60L);
        at.put("subs", 40L);
        Result r = merge(map("pref_jump", 10, "pref_still", 2, "pref_crossfade", 4, "pref_subs", 1, "pref_replaygain", 1, "pref_sub_pos", 4, "pref_quality", 720, "pref_max_rating", 12, "token", "x"), at, far, now);
        assert r.take.equals(map("pref_jump", 30)) : r.take;
        assert r.send.equals(map("still", 2, "gain", "track")) : r.send + " and never quality, age limit or sign-in";
        assert r.when.get("jump") == 50 && r.when.get("still") == 60 && r.when.get("gain") == now && !r.when.containsKey("fade");
        at.put("subs", 51L);
        assert merge(map("pref_subs", 1), at, far, now).send.equals(map("subs", "always")) : "chosen here later";

        // rows: the two lists of the PC app are one here
        String defs = "resume,newEps,sim,top10m,fav,default";
        far.clear();
        far.put("rows", new Far(50, Arrays.asList("fav", "best", "resume", "fresh")));
        far.put("hidden", new Far(50, Arrays.asList("topMovie", "drama")));
        r = merge(map(DEFS, defs), new HashMap<>(), far, now);
        assert r.take.equals(map(ROWS, "fav,resume,newEps,sim,-top10m,default")) && r.send.isEmpty() : r.take;
        at.clear();
        at.put("rows", 60L);
        at.put("hidden", 60L);
        r = merge(map(DEFS, defs, ROWS, "newEps,-fav,resume,sim,top10m,default"), at, far, now);
        assert r.send.get("rows").equals(Arrays.asList("fresh", "best", "fav", "resume", "because", "topMovie")) : r.send;
        assert r.send.get("hidden").equals(Arrays.asList("drama", "fav")) : r.send;
        System.out.println("SyncLogic OK");
    }
}
