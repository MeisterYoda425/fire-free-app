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
     * Merge: one entry per series, the newer one wins (a half-watched episode left behind loses to the next-up of a series
     * watched further since; on the same date the half-watched one wins), movies by id,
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
            int cmp = c.date.compareTo(old.date);
            boolean take = cmp > 0 || cmp == 0 && c.resume && !old.resume;
            if (take) { best.put(k, c); order.set(order.indexOf(old), c); }
        }
        List<Cand> out = new ArrayList<>(order);
        Collections.sort(out, (x, y) -> y.date.compareTo(x.date)); // stable: equal dates keep the server order
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    private static final java.util.concurrent.ExecutorService POOL = java.util.concurrent.Executors.newFixedThreadPool(3, r -> { Thread t = new Thread(r, "ff-nextup"); t.setDaemon(true); return t; });

    private static List<Cand> fetchResume(Jf jf) throws Exception {
        List<Cand> resume = new ArrayList<>();
        JSONArray rs = new JSONObject(jf.http("GET", jf.rowPath("resume"), null)).optJSONArray("Items");
        for (int i = 0; rs != null && i < rs.length(); i++) {
            JSONObject o = rs.getJSONObject(i);
            JSONObject ud = o.optJSONObject("UserData");
            resume.add(new Cand(o.optString("Id", null), o.optString("SeriesId", null), ud == null ? "" : ud.optString("LastPlayedDate", ""), true, o));
        }
        return resume;
    }

    /** Newest unwatched episode of series the user watched (Browse.newEpisodes), dated by when it was added. */
    private static List<Cand> fetchNew(Jf jf) throws Exception {
        List<Cand> out = new ArrayList<>();
        JSONArray ns = new JSONObject(Browse.newEpisodes(jf)).optJSONArray("Items");
        for (int i = 0; ns != null && i < ns.length(); i++) {
            JSONObject o = ns.getJSONObject(i);
            out.add(new Cand(o.optString("Id", null), o.optString("SeriesId", null), o.optString("DateCreated", ""), false, o));
        }
        return out;
    }

    /** New episodes of series that are not in the row yet (a series already there keeps its next episode, nothing is skipped). */
    static List<Cand> newOnly(List<Cand> resume, List<Cand> next, java.util.concurrent.Future<List<Cand>> fn) {
        List<Cand> add = new ArrayList<>();
        List<Cand> fresh;
        try { fresh = fn.get(8, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception e) { return add; } // optional: the row still works without it
        Set<String> have = new HashSet<>();
        for (Cand c : resume) if (c.seriesId != null) have.add(c.seriesId);
        for (Cand c : next) if (c.seriesId != null) have.add(c.seriesId);
        for (Cand c : fresh) if (c.seriesId != null && have.add(c.seriesId)) add.add(c);
        return add;
    }

    private static List<Cand> fetchNext(Jf jf) throws Exception {
        List<Cand> next = new ArrayList<>();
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
        return next;
    }

    /** Fetches both lists in parallel, merges them, caches the row as `row_phresume.json` and returns it. Fails only if both lists failed. */
    static String fetch(Jf jf) throws Exception {
        java.util.concurrent.Future<List<Cand>> fr = POOL.submit(() -> fetchResume(jf));
        java.util.concurrent.Future<List<Cand>> fn = POOL.submit(() -> fetchNew(jf));
        List<Cand> resume = new ArrayList<>(), next = new ArrayList<>();
        Exception nextErr = null, resumeErr = null;
        try { next = fetchNext(jf); } catch (Exception e) { nextErr = e; }
        try { resume = fr.get(8, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception e) { resumeErr = e; }
        if (resumeErr != null) throw resumeErr; // no row without the in-progress items: the old cache stays (PH-17)
        if (nextErr != null && resume.isEmpty()) throw nextErr;
        next.addAll(newOnly(resume, next, fn)); // "Neu in deinen Serien" lives in this row too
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
        resume.add(c("v1", "V", "2026-12-10T15:51:00Z", true));        // V: an old half-watched episode ...
        next.add(c("v9", "V", "2026-12-16T21:00:00Z", false));          // ... but watched further since: its next-up wins
        List<Cand> m = merge(resume, next, 16);
        StringBuilder ids = new StringBuilder();
        for (Cand x : m) ids.append(x.id).append(' ');
        assert ids.toString().equals("v9 n2 e1 m1 n3 ") : ids;

        assert merge(resume, next, 2).size() == 2;
        List<Cand> fresh = new ArrayList<>();
        fresh.add(c("f1", "A", "2026-12-10T00:00:00Z", false)); // A already in the row: dropped
        fresh.add(c("f2", "D", "2026-12-10T00:00:00Z", false)); // D new: added
        List<Cand> add = newOnly(resume, next, java.util.concurrent.CompletableFuture.completedFuture(fresh));
        assert add.size() == 1 && add.get(0).id.equals("f2") : add.size();
        assert merge(new ArrayList<>(), new ArrayList<>(), 16).isEmpty();
        List<Cand> only = merge(new ArrayList<>(), next, 16); // no resume: the dated next-up of B beats the older duplicate
        assert only.get(1).id.equals("n2") && only.size() == 5 : only.get(1).id; // v9 n2 n1 n3 m1, n2b dropped
        System.out.println("PhoneNextUp OK");
    }
}
