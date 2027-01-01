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
        String seen; // when it (or an episode of its series) was last played, for "Liegen geblieben"; mostly the same as date
        final Object ref; // whatever the caller wants back (the raw JSON object)
        Cand(String id, String seriesId, String date, boolean resume, Object ref) {
            this.id = id; this.seriesId = seriesId == null || seriesId.isEmpty() ? null : seriesId; this.date = seen = key(date); this.resume = resume; this.ref = ref;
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

    /** Date that decides about "Liegen geblieben" for a next episode: its series' last play, or the day the episode came into the library if that is later. Never played = unknown. */
    static String seenAt(String played, String created) {
        String p = key(played), c = key(created);
        return p.isEmpty() || p.compareTo(c) >= 0 ? p : c;
    }

    static final long STALE_MS = 90 * 86_400_000L;

    /** Splits the merged row: `stale` = last played more than 90 days ago ("Liegen geblieben") or the rest ("Weiterschauen"). Unknown date = not stale. */
    static List<Cand> part(List<Cand> all, long now, boolean stale, int limit) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        String edge = f.format(new java.util.Date(now - STALE_MS));
        List<Cand> out = new ArrayList<>();
        for (Cand c : all) if (out.size() < limit && stale == (!c.seen.isEmpty() && c.seen.compareTo(edge) < 0)) out.add(c);
        return out;
    }

    private static final java.util.concurrent.ExecutorService POOL = java.util.concurrent.Executors.newFixedThreadPool(4, r -> { Thread t = new Thread(r, "ff-nextup"); t.setDaemon(true); return t; });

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

    /** Series -> when an episode of it was last watched; "" -> date of the oldest one listed, if the list was cut off there. */
    private static Map<String, String> seen(JSONArray played) {
        Map<String, String> out = new HashMap<>();
        for (int i = 0; played != null && i < played.length(); i++) {
            JSONObject o = played.optJSONObject(i), ud = o == null ? null : o.optJSONObject("UserData");
            String s = o == null ? "" : o.optString("SeriesId"), d = ud == null ? "" : ud.optString("LastPlayedDate", "");
            if (!s.isEmpty() && !out.containsKey(s)) out.put(s, d);
            if (i == Browse.PLAYED - 1) out.put("", d);
        }
        return out;
    }

    /** Newest unwatched episode of series the user watched (Browse.newEpisodes), dated by when it was added. */
    private static List<Cand> fetchNew(Jf jf, JSONArray played) throws Exception {
        List<Cand> out = new ArrayList<>();
        Map<String, String> seen = seen(played);
        JSONArray ns = new JSONObject(Browse.newEpisodes(jf, played)).optJSONArray("Items");
        for (int i = 0; ns != null && i < ns.length(); i++) {
            JSONObject o = ns.getJSONObject(i);
            out.add(new Cand(o.optString("Id", null), o.optString("SeriesId", null), o.optString("DateCreated", ""), false, o));
            out.get(i).seen = seenAt(seen.get(o.optString("SeriesId")), o.optString("DateCreated", "")); // neither a fresh episode nor a series watched lately is "left lying"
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

    private static List<Cand> fetchNext(Jf jf, java.util.concurrent.Future<JSONArray> fp) throws Exception {
        List<Cand> next = new ArrayList<>();
        JSONArray ns = new JSONObject(jf.http("GET", jf.rowPath("next"), null)).optJSONArray("Items");
        if (ns != null && ns.length() > 0) {
            Map<String, String> played = new HashMap<>();
            try { played = seen(fp.get(8, java.util.concurrent.TimeUnit.SECONDS)); } catch (Exception ignored) {}
            for (int i = 0; i < ns.length(); i++) {
                JSONObject o = ns.getJSONObject(i);
                String s = o.optString("SeriesId", null);
                next.add(new Cand(o.optString("Id", null), s, s == null ? "" : played.containsKey(s) ? played.get(s) : "", false, o));
                // a series not among the last ones was watched at least as long ago as the oldest of them
                if (s != null) next.get(i).seen = seenAt(played.containsKey(s) ? played.get(s) : played.get(""), o.optString("DateCreated", ""));
            }
        }
        return next;
    }

    private static java.util.concurrent.FutureTask<String[]> last; // {Weiterschauen, Liegen geblieben}
    private static volatile long doneAt; // of `last`, ms

    /** "Weiterschauen": asks the server now, caches the row as `row_phresume.json` and returns it. */
    static String fetch(Jf jf) throws Exception { return rows(jf, 0)[0]; }

    /** "Liegen geblieben", from the same answers: the pages load it right after "Weiterschauen", so it joins that request. */
    static String stale(Jf jf) throws Exception { return rows(jf, 10_000)[1]; }

    /** A watched mark or position was changed by hand: answers from before no longer count. */
    static synchronized void changed() { last = null; }

    private static String[] rows(Jf jf, long mayBeOld) throws Exception {
        java.util.concurrent.FutureTask<String[]> t, mine = new java.util.concurrent.FutureTask<>(() -> load(jf));
        synchronized (PhoneNextUp.class) {
            long now = System.nanoTime() / 1_000_000;
            if (last != null && mayBeOld > 0 && (!last.isDone() || now - doneAt < mayBeOld)) t = last;
            else t = last = mine;
        }
        if (t == mine) { mine.run(); doneAt = System.nanoTime() / 1_000_000; }
        try { return t.get(); } catch (java.util.concurrent.ExecutionException e) { throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e; }
    }

    /** Fetches the lists in parallel and merges them. Fails only if both lists failed. */
    private static String[] load(Jf jf) throws Exception {
        java.util.concurrent.Future<JSONArray> fp = POOL.submit(() -> Browse.played(jf)); // asked once for both users below
        java.util.concurrent.Future<List<Cand>> fr = POOL.submit(() -> fetchResume(jf));
        java.util.concurrent.Future<List<Cand>> fn = POOL.submit(() -> fetchNew(jf, fp.get(8, java.util.concurrent.TimeUnit.SECONDS)));
        List<Cand> resume = new ArrayList<>(), next = new ArrayList<>();
        String who = jf.user();
        Exception nextErr = null, resumeErr = null;
        try { next = fetchNext(jf, fp); } catch (Exception e) { nextErr = e; }
        try { resume = fr.get(8, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception e) { resumeErr = e; }
        if (resumeErr != null) throw resumeErr; // no row without the in-progress items: the old cache stays (PH-17)
        if (nextErr != null && resume.isEmpty()) throw nextErr;
        next.addAll(newOnly(resume, next, fn)); // "Neu in deinen Serien" lives in this row too
        List<Cand> all = merge(resume, next, 200);
        if (!who.equals(jf.user())) throw new Exception("user changed"); // an answer for the old account is not stored
        String[] out = new String[2];
        for (int i = 0; i < 2; i++) {
            JSONArray a = new JSONArray();
            for (Cand c : part(all, System.currentTimeMillis(), i == 1, 16)) a.put(c.ref);
            out[i] = Jf.withoutMusicVideos(new JSONObject().put("Items", a).toString());
            Jf.write(jf.cacheFile(i == 0 ? "phresume" : Browse.STALE), out[i]);
        }
        ResumeWidget.update(jf.ctx);
        return out;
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
        long now = 1_798_459_200_000L; // 2026-12-28 12:00 UTC; 90 days before: 2026-09-29 12:00
        List<Cand> old = new ArrayList<>();
        old.add(c("new", null, "2026-12-01T08:00:00Z", true));
        old.add(c("edge", null, "2026-09-29T12:00:00Z", true)); // exactly 90 days: still "Weiterschauen"
        old.add(c("old", null, "2026-09-29T11:59:59Z", true));
        old.add(c("none", null, "", true)); // no date: stays
        assert part(old, now, false, 16).size() == 3 && part(old, now, true, 16).size() == 1 && part(old, now, true, 16).get(0).id.equals("old");
        Cand fresh1 = c("added", "S", "2026-01-01T08:00:00Z", false); // added long ago, but its series was watched lately
        fresh1.seen = seenAt("2026-12-20T08:00:00Z", "2026-01-01T08:00:00Z");
        assert part(java.util.Collections.singletonList(fresh1), now, true, 16).isEmpty();
        Cand fresh2 = c("fresh", "S", "2026-12-27T08:00:00Z", false); // added yesterday to a series last watched months ago
        fresh2.seen = seenAt("2026-08-01T08:00:00Z", "2026-12-27T08:00:00Z");
        assert part(java.util.Collections.singletonList(fresh2), now, true, 16).isEmpty() && part(java.util.Collections.singletonList(fresh2), now, false, 16).size() == 1;
        fresh2.seen = seenAt("2026-08-01T08:00:00Z", ""); // no date of its own: the 90 days count
        assert part(java.util.Collections.singletonList(fresh2), now, true, 16).size() == 1;
        fresh2.seen = seenAt("2026-08-01T08:00:00Z", "2026-07-01T08:00:00Z"); // in the library before the last play
        assert part(java.util.Collections.singletonList(fresh2), now, true, 16).size() == 1;
        assert seenAt(null, "2026-01-01T08:00:00Z").isEmpty(); // never played: stays in "Weiterschauen"
        assert part(old, now, false, 2).size() == 2 && part(old, now, false, 16).get(2).id.equals("none");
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
