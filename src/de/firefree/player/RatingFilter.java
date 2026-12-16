package de.firefree.player;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Child mode: "Maximale Altersfreigabe" (pref_max_rating: 99 = all, else 0/6/12/16/18) and the 4-digit PIN that guards loosening it
 * (pref_pin_hash = "salt:hash", PBKDF2). Films, series and episodes above the limit (or without any rating while a limit is set) are
 * dropped in Jf.parse, so rows, grids, search, similar titles and the hero all obey it; the disk caches stay unfiltered, which makes a
 * change apply at once. Music and everything that is no video title passes. Episodes without an own rating take their series' age
 * (learned from every series that passes through parse, plus a one-time list of all series in warm()). Self-test: java -ea RatingFilter.
 */
final class RatingFilter {
    private RatingFilter() {}

    static final String PREF = "pref_max_rating", PIN_PREF = "pref_pin_hash", FAIL_PREF = "pref_pin_fail", UNTIL_PREF = "pref_pin_until";
    static final int ALL = 99, UNKNOWN = -1;
    static final int[] LEVELS = {ALL, 0, 6, 12, 16, 18};
    static final String[] NAMES = {"Alle", "FSK 0", "FSK 6", "FSK 12", "FSK 16", "FSK 18"};

    /** Current limit (set from the preferences by init()). */
    static volatile int max = ALL;
    private static final Map<String, Integer> SERIES = new ConcurrentHashMap<>();
    private static volatile long warmedAt;

    // ------------------------------------------------------------------ pure logic

    /** FSK bucket (0, 6, 12, 16, 18) of a Jellyfin OfficialRating ("DE-12", "FSK 16", "PG-13", "TV-MA", "R", "16+" ...), UNKNOWN for none / unreadable. */
    static int age(String official) {
        if (official == null) return UNKNOWN;
        String r = official.trim().toUpperCase(Locale.ROOT);
        if (r.isEmpty()) return UNKNOWN;
        switch (r) {
            case "G": case "TV-Y": case "TV-G": case "ALL": case "U": case "0": return 0;
            case "TV-Y7": case "PG": case "TV-PG": return 6;
            case "PG-13": return 12;
            case "TV-14": return 16;
            case "R": case "TV-MA-": return 16;
            case "NC-17": case "TV-MA": case "X": case "XXX": return 18;
            case "NR": case "UR": case "UNRATED": case "NOT RATED": return UNKNOWN;
            default: break;
        }
        if (r.contains("OHNE") && r.contains("ALTER")) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,2})").matcher(r);
        if (!m.find()) return UNKNOWN;
        int n = Integer.parseInt(m.group(1));
        return n <= 0 ? 0 : n <= 6 ? 6 : n <= 12 ? 12 : n <= 16 ? 16 : 18;
    }

    /** True if a title with this rating may be shown under `limit`; `own` null/unreadable + `fallbackAge` = the series' age for episodes. */
    static boolean allowed(int limit, String official, int fallbackAge) {
        if (limit >= ALL) return true;
        int a = age(official);
        if (a == UNKNOWN) a = fallbackAge;
        return a != UNKNOWN && a <= limit;
    }

    /** Which item types the limit applies to; music, playlists, people, collections ... pass. */
    static boolean governed(String type) {
        return "Movie".equals(type) || "Series".equals(type) || "Episode".equals(type) || "Season".equals(type) || "Video".equals(type) || "Trailer".equals(type)
                || "MusicVideo".equals(type) || "Program".equals(type) || "Recording".equals(type);
    }

    /** `items` without what the limit forbids (same list when there is no limit). */
    static List<Jf.Item> filter(List<Jf.Item> items) {
        int lim = max;
        for (Jf.Item it : items) if ("Series".equals(it.type)) { int a = age(it.rating); if (a != UNKNOWN) SERIES.put(it.id, a); }
        if (lim >= ALL) return items;
        List<Jf.Item> out = new ArrayList<>(items.size());
        for (Jf.Item it : items) {
            if (!governed(it.type)) { out.add(it); continue; }
            int fb = UNKNOWN;
            if (it.seriesId != null) { Integer s = SERIES.get(it.seriesId); if (s != null) fb = s; }
            if (allowed(lim, it.rating, fb)) out.add(it);
        }
        return out;
    }

    /** Label for the stored limit. */
    static String name(int limit) {
        for (int i = 0; i < LEVELS.length; i++) if (LEVELS[i] == limit) return NAMES[i];
        return NAMES[0];
    }

    /** True if moving from `from` to `to` allows more than before (needs the PIN). */
    static boolean loosens(int from, int to) { return to > from; }

    // ------------------------------------------------------------------ PIN

    /** "salt:hash" (hex) of a 4-digit PIN. */
    static String hashPin(String pin, byte[] salt) {
        try {
            byte[] h = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(new PBEKeySpec(pin.toCharArray(), salt, 20000, 160)).getEncoded();
            return hex(salt) + ":" + hex(h);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static String newHash(String pin) { byte[] s = new byte[12]; new SecureRandom().nextBytes(s); return hashPin(pin, s); }

    static boolean checkPin(String pin, String stored) {
        if (pin == null || !pin.matches("\\d{4}") || stored == null) return false;
        int c = stored.indexOf(':');
        if (c <= 0) return false;
        byte[] salt = unhex(stored.substring(0, c));
        return salt != null && MessageDigest.isEqual(hashPin(pin, salt).getBytes(), stored.getBytes());
    }

    static boolean validPin(String pin) { return pin != null && pin.matches("\\d{4}"); }

    /** Wait in seconds after `fails` wrong tries in a row: none for 4, then 60 s from the 5th, doubling every further 5 (max 15 min). */
    static int lockSeconds(int fails) {
        if (fails < 5) return 0;
        int step = Math.min(4, (fails - 5) / 5);
        return Math.min(900, 60 << step);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static byte[] unhex(String s) {
        if (s.length() % 2 != 0) return null;
        try {
            byte[] b = new byte[s.length() / 2];
            for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
            return b;
        } catch (NumberFormatException e) { return null; }
    }

    // ------------------------------------------------------------------ preferences (Android)

    /** Reads the limit from the prefs; with a limit it also learns the age of all series once an hour. Call when a screen starts. */
    static void init(Jf jf) {
        max = jf.prefs.getInt(PREF, ALL);
        if (max < ALL && System.currentTimeMillis() - warmedAt > 3_600_000L) {
            warmedAt = System.currentTimeMillis();
            Thread t = new Thread(() -> {
                try {
                    org.json.JSONArray a = new org.json.JSONObject(jf.http("GET", "/Items?userId=" + jf.user()
                            + "&IncludeItemTypes=Series&Recursive=true&Fields=OfficialRating&EnableImages=false&Limit=3000", null, 20000)).optJSONArray("Items");
                    for (int i = 0; a != null && i < a.length(); i++) {
                        org.json.JSONObject o = a.getJSONObject(i);
                        int ag = age(o.optString("OfficialRating"));
                        if (ag != UNKNOWN) SERIES.put(o.optString("Id"), ag);
                    }
                } catch (Exception ignored) { warmedAt = 0; }
            }, "ff-ratings");
            t.setDaemon(true);
            t.start();
        }
    }

    static void set(Jf jf, int limit) {
        jf.prefs.edit().putInt(PREF, limit).apply();
        max = limit;
        init(jf);
    }

    static boolean hasPin(Jf jf) { return !jf.prefs.getString(PIN_PREF, "").isEmpty(); }

    /** Seconds left of a lock-out (0 = none). */
    static int locked(Jf jf) {
        long left = jf.prefs.getLong(UNTIL_PREF, 0) - System.currentTimeMillis();
        return left > 0 ? (int) ((left + 999) / 1000) : 0;
    }

    /** Checks a typed PIN against the stored one with lock-out bookkeeping. */
    static boolean verify(Jf jf, String pin) {
        if (locked(jf) > 0) return false;
        if (checkPin(pin, jf.prefs.getString(PIN_PREF, ""))) { jf.prefs.edit().putInt(FAIL_PREF, 0).apply(); return true; }
        int f = jf.prefs.getInt(FAIL_PREF, 0) + 1;
        jf.prefs.edit().putInt(FAIL_PREF, f).putLong(UNTIL_PREF, System.currentTimeMillis() + lockSeconds(f) * 1000L).apply();
        return false;
    }

    static void setPin(Jf jf, String pin) { jf.prefs.edit().putString(PIN_PREF, validPin(pin) ? newHash(pin) : "").putInt(FAIL_PREF, 0).apply(); }

    // ------------------------------------------------------------------ self-test

    public static void main(String[] args) {
        assert age("DE-12") == 12 && age("FSK 16") == 16 && age("FSK-0") == 0 && age("6") == 6 && age("ab 18") == 18 && age("16+") == 16;
        assert age("PG-13") == 12 && age("R") == 16 && age("TV-MA") == 18 && age("TV-14") == 16 && age("G") == 0 && age("TV-Y7") == 6 && age("NC-17") == 18;
        assert age("Ohne Altersbeschränkung") == 0 && age("DE-9") == 12 && age("DE-14") == 16 && age("DE-3") == 6;
        assert age(null) == UNKNOWN && age("") == UNKNOWN && age("NR") == UNKNOWN && age("Unrated") == UNKNOWN && age("foo") == UNKNOWN;
        assert allowed(ALL, null, UNKNOWN) && allowed(ALL, "FSK 18", UNKNOWN);
        assert allowed(12, "DE-12", UNKNOWN) && allowed(12, "FSK 6", UNKNOWN) && !allowed(12, "FSK 16", UNKNOWN);
        assert !allowed(12, null, UNKNOWN) && !allowed(12, "NR", UNKNOWN); // unrated is hidden under a limit
        assert allowed(12, null, 6) && !allowed(6, "", 12); // an episode takes its series' age
        assert allowed(12, "FSK 6", 18) : "an own rating wins over the series";
        assert allowed(0, "FSK 0", UNKNOWN) && !allowed(0, "FSK 6", UNKNOWN);
        assert governed("Movie") && governed("Episode") && !governed("Audio") && !governed("MusicAlbum") && !governed("BoxSet") && !governed("Person");
        assert loosens(6, 12) && !loosens(12, 6) && !loosens(12, 12) && loosens(18, ALL);
        assert name(12).equals("FSK 12") && name(ALL).equals("Alle") && name(7).equals("Alle");
        // PIN
        byte[] salt = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        String h = hashPin("1234", salt);
        assert checkPin("1234", h) && !checkPin("1235", h) && !checkPin("12345", h) && !checkPin(null, h) && !checkPin("1234", null) && !checkPin("1234", "zz");
        assert !hashPin("1234", salt).equals(hashPin("1234", new byte[12])) && !h.contains("1234");
        assert validPin("0000") && !validPin("123") && !validPin("12a4") && !validPin(null);
        assert lockSeconds(4) == 0 && lockSeconds(5) == 60 && lockSeconds(9) == 60 && lockSeconds(10) == 120 && lockSeconds(100) == 900;
        // filter keeps music, drops what is too old
        max = 12;
        List<Jf.Item> l = new ArrayList<>();
        l.add(item("a", "Movie", "FSK 12", null)); l.add(item("b", "Movie", "FSK 16", null)); l.add(item("c", "Movie", null, null));
        l.add(item("d", "MusicAlbum", null, null)); l.add(item("s", "Series", "FSK 6", null)); l.add(item("e", "Episode", null, "s"));
        l.add(item("f", "Episode", null, "zz")); l.add(item("g", "Series", "TV-MA", null)); l.add(item("h", "Episode", null, "g"));
        StringBuilder ids = new StringBuilder();
        for (Jf.Item i : filter(l)) ids.append(i.id);
        assert ids.toString().equals("adse") : ids;
        max = ALL;
        assert filter(l).size() == l.size();
        System.out.println("RatingFilter OK");
    }

    private static Jf.Item item(String id, String type, String rating, String seriesId) {
        Jf.Item i = new Jf.Item();
        i.id = id; i.type = type; i.rating = rating; i.seriesId = seriesId;
        return i;
    }
}
