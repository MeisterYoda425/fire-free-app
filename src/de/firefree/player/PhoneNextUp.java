package de.firefree.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Weiterschauen" like Jellyfin: started films/episodes (Resume) and the next episode of every series (NextUp) in ONE row,
 * newest first, one entry per series. The merge works on plain fields (no org.json) so it has a desktop self-test.
 */
final class PhoneNextUp {
    private PhoneNextUp() {}

    /** One candidate: a started item (resume) or a next-up episode. date = ISO time it counts as "last played" ("" = unknown). */
    static final class Cand {
        final String id, seriesId, date;
        final boolean resume;
        final Object ref; // whatever the caller wants back (the raw JSON object)
        Cand(String id, String seriesId, String date, boolean resume, Object ref) {
            this.id = id; this.seriesId = seriesId == null || seriesId.isEmpty() ? null : seriesId; this.date = key(date); this.resume = resume; this.ref = ref;
        }
    }

    /** First 19 characters of an ISO time plus the fraction padded to 7 digits, so plain string comparison orders by time. */
    static String key(String iso) {
        if (iso == null || iso.length() < 19) return "";
        StringBuilder b = new StringBuilder(iso.substring(0, 19));
        int dot = iso.indexOf('.', 19);
        if (dot == 19) {
            int e = dot + 1;
            while (e < iso.length() && Character.isDigit(iso.charAt(e))) e++;
            b.append('.').append(iso, dot + 1, Math.min(e, dot + 8));
            for (int i = e - dot - 1; i < 7; i++) b.append('0');
        } else b.append(".0000000");
        return b.toString();
    }

    /**
     * Merge: one entry per series (an episode of a series that is being watched wins over the series' next-up), movies by id,
     * no id twice; newest date first, unknown dates last (stable); at most `limit`.
     */
    static List<Cand> merge(List<Cand> resume, List<Cand> next, int limit) {
        Map<String, Cand> best = new HashMap<>();
        List<Cand> order = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        List<Cand> all = new ArrayList<>(resume);
        all.addAll(next);
        for (Cand c : all) {
            if (c.id == null || !ids.add(c.id)) continue;
            String k = c.seriesId != null ? "s:" + c.seriesId : "i:" + c.id;
            Cand old = best.get(k);
            if (old == null) { best.put(k, c); order.add(c); continue; }
            boolean take = c.resume && !old.resume || c.resume == old.resume && c.date.compareTo(old.date) > 0;
            if (take) { best.put(k, c); order.set(order.indexOf(old), c); }
        }
        List<Cand> out = new ArrayList<>(order);
        Collections.sort(out, (x, y) -> y.date.compareTo(x.date)); // stable: equal dates keep the server order
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    /** Fetches both lists, merges them, caches the row as `row_phresume.json` and returns it. Resume failing = error; NextUp failing = resume only. */
    static String fetch(Jf jf) throws Exception {
        JSONArray rs = new JSONObject(jf.http("GET", jf.rowPath("resume"), null)).optJSONArray("Items");
        List<Cand> resume = new ArrayList<>(), next = new ArrayList<>();
        for (int i = 0; rs != null && i < rs.length(); i++) {
            JSONObject o = rs.getJSONObject(i);
            JSONObject ud = o.optJSONObject("UserData");
            resume.add(new Cand(o.optString("Id", null), o.optString("SeriesId", null), ud == null ? "" : ud.optString("LastPlayedDate", ""), true, o));
        }
        try {
            JSONArray ns = new JSONObject(jf.http("GET", jf.rowPath("next"), null)).optJSONArray("Items");
            if (ns != null && ns.length() > 0) {
                Map<String, String> played = new HashMap<>(); // series -> when an episode of it was last watched
                try {
                    JSONArray ps = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&IncludeItemTypes=Episode&Recursive=true&Filters=IsPlayed"
                            + "&SortBy=DatePlayed&SortOrder=Descending&Limit=60&EnableImages=false&Fields=DateLastSaved", null)).optJSONArray("Items");
                    for (int i = 0; ps != null && i < ps.length(); i++) {
                        JSONObject o = ps.getJSONObject(i), ud = o.optJSONObject("UserData");
                        String s = o.optString("SeriesId", ""), d = ud == null ? "" : ud.optString("LastPlayedDate", "");
                        if (!s.isEmpty() && !played.containsKey(s)) played.put(s, d);
                    }
                } catch (Exception ignored) {}
                for (int i = 0; i < ns.length(); i++) {
                    JSONObject o = ns.getJSONObject(i);
                    String s = o.optString("SeriesId", null);
                    next.add(new Cand(o.optString("Id", null), s, s == null ? "" : played.containsKey(s) ? played.get(s) : "", false, o));
                }
            }
        } catch (Exception ignored) {}
        JSONArray out = new JSONArray();
        for (Cand c : merge(resume, next, 16)) out.put(c.ref);
        String json = Jf.withoutMusicVideos(new JSONObject().put("Items", out).toString());
        Jf.write(jf.cacheFile("phresume"), json);
        return json;
    }

    // ---------------------------------------------------------------- self-test: java -ea (needs only this class' plain methods)

    private static Cand c(String id, String series, String date, boolean resume) { return new Cand(id, series, date, resume, id); }

    public static void main(String[] args) {
        assert key("2026-12-09T10:11:12.5Z").equals("2026-12-09T10:11:12.5000000");
        assert key("2026-12-09T10:11:12Z").equals("2026-12-09T10:11:12.0000000");
        assert key("2026-12-09T10:11:12.1234567891Z").equals("2026-12-09T10:11:12.1234567");
        assert key("2026-12-09T10:11:12.5Z").compareTo(key("2026-12-09T10:11:12Z")) > 0;
        assert key(null).isEmpty() && key("x").isEmpty();

        List<Cand> resume = new ArrayList<>(), next = new ArrayList<>();
        resume.add(c("m1", null, "2026-12-09T08:00:00Z", true));        // film
        resume.add(c("e1", "A", "2026-12-09T09:00:00Z", true));         // series A in progress
        resume.add(c("e1b", "A", "2026-12-08T09:00:00Z", true));        // older in-progress episode of A: dropped
        next.add(c("n1", "A", "2026-12-09T09:00:00Z", false));          // next of A: dropped (A is in progress)
        next.add(c("n2", "B", "2026-12-09T10:00:00Z", false));          // next of B: newest overall
        next.add(c("n3", "C", "", false));                              // next of C, never dated: last
        next.add(c("n2b", "B", "2026-12-01T10:00:00Z", false));         // second next-up of B: dropped
        next.add(c("m1", null, "", false));                             // same id again: dropped
        List<Cand> m = merge(resume, next, 16);
        StringBuilder ids = new StringBuilder();
        for (Cand x : m) ids.append(x.id).append(' ');
        assert ids.toString().equals("n2 e1 m1 n3 ") : ids;

        assert merge(resume, next, 2).size() == 2;
        assert merge(new ArrayList<>(), new ArrayList<>(), 16).isEmpty();
        List<Cand> only = merge(new ArrayList<>(), next, 16); // no resume: the dated next-up of B beats the older duplicate
        assert only.get(0).id.equals("n2") : only.get(0).id;
        System.out.println("PhoneNextUp OK");
    }
}
