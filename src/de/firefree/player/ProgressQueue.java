package de.firefree.player;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Progress that could not be reported (offline, server down) waits here and is sent when the server answers again.
 * One entry per item (the latest wins), kept in files/pending_reports.json. The merge logic has no Android calls: java -ea ProgressQueue.
 */
final class ProgressQueue {
    private static final String TAG = "ffqueue";
    static final int CAP = 200, SONGS = 1000;
    static final long MAX_AGE_MS = 60L * 24 * 3600 * 1000; // an entry nobody could send for two months is stale

    static final class Entry {
        String id, user;
        long ticks, ts;
        boolean played;
        boolean song; // one play of a song: each counts for itself and only as a play, `ticks` is unused
        Entry(String id, String user, long ticks, boolean played, long ts) { this.id = id; this.user = user; this.ticks = ticks; this.played = played; this.ts = ts; }
    }

    static Entry song(String id, String user, long ts) { Entry e = new Entry(id, user, 0, true, ts); e.song = true; return e; }

    /** `cur` plus `add`: an older entry of the same item and user is replaced (not merged; songs are all kept), the oldest of the same sort fall off above `cap`. */
    static List<Entry> merge(List<Entry> cur, Entry add, int cap) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : cur) if (add.song || e.song || !(e.id.equals(add.id) && e.user.equals(add.user))) out.add(e);
        out.add(add);
        while (true) {
            int n = 0;
            Entry oldest = add;
            for (Entry e : out) if (e.song == add.song) { n++; if (e.ts < oldest.ts) oldest = e; }
            if (n <= cap) return out;
            out.remove(oldest);
        }
    }

    /** Played when the position is in the last 5 % (the server decides the same way for its own Stopped reports). */
    static boolean playedAt(long ticks, long runTicks) { return runTicks > 0 && ticks * 100 >= runTicks * 95; }

    /** An entry the server rejects for good (deleted item, bad id: HTTP 4xx) is dropped; 401/403 (session), 408/429, 5xx and IO errors mean "later". Message form: "HTTP 404" (Jf.httpAt). */
    static boolean poison(String msg) {
        if (msg == null || !msg.startsWith("HTTP 4") || msg.length() < 8) return false;
        String c = msg.substring(5, 8);
        return !(c.equals("401") || c.equals("403") || c.equals("408") || c.equals("429"));
    }

    /** Started on another device after this position was kept here (offline): the server's own state is the newer one. `serverLast` 0 = never played. */
    static boolean outdated(long serverLast, long ts, long skew) { return serverLast > ts + skew; }

    /**
     * Jellyfin 12.4 counts a play with the start report, never with the stop: one whose start was lost has to be sent later, whether or not the stop
     * arrived. shortcut: a server that counts songs at the stop (Jellyfin after 12.4) would count twice when only the start was lost, check when it is updated.
     */
    static boolean songMissing(boolean startLost, long posMs, long runMs) { return startLost && (posMs >= 30_000 || playedAt(posMs, runMs)); }

    /** Date to store for a play from `ts` (our clock): never older than what the server has, the song may have run somewhere else since. */
    static long songDate(long serverLast, long ts, long skew) { return Math.max(serverLast, ts + skew); }

    // ---- storage (device only)
    private static final Object LOCK = new Object();
    private static List<Entry> mem;
    private static final AtomicBoolean flushing = new AtomicBoolean();

    private static File file(Context c) { return new File(c.getApplicationContext().getFilesDir(), "pending_reports.json"); }

    private static List<Entry> load(Context c) {
        if (mem != null) return mem;
        List<Entry> l = new ArrayList<>();
        try {
            File f = file(c);
            if (f.exists()) {
                byte[] b = new byte[(int) f.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { int n = 0; while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; } }
                org.json.JSONArray a = new org.json.JSONArray(new String(b, "UTF-8"));
                for (int i = 0; i < a.length(); i++) {
                    org.json.JSONObject o = a.getJSONObject(i);
                    Entry e = new Entry(o.getString("id"), o.optString("user"), o.optLong("ticks"), o.optBoolean("played"), o.optLong("ts"));
                    e.song = o.optBoolean("song");
                    l.add(e);
                }
            }
        } catch (Exception e) { Log.w(TAG, "read: " + e.getMessage()); }
        mem = l;
        return l;
    }

    private static void save(Context c) {
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (Entry e : mem) a.put(new org.json.JSONObject().put("id", e.id).put("user", e.user).put("ticks", e.ticks).put("played", e.played).put("ts", e.ts).put("song", e.song));
            File f = file(c), t = new File(f.getPath() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(t)) { out.write(a.toString().getBytes("UTF-8")); out.getFD().sync(); }
            if (!t.renameTo(f)) { f.delete(); t.renameTo(f); }
        } catch (Exception e) { Log.w(TAG, "write: " + e.getMessage()); }
    }

    /** Remember the latest position of an item for later. Never blocks long: call from a worker thread. */
    static void add(Context c, String user, String id, long ticks, boolean played) {
        if (id == null || id.isEmpty() || user == null || user.isEmpty() || ticks < 0) return;
        synchronized (LOCK) {
            mem = merge(load(c), new Entry(id, user, ticks, played, System.currentTimeMillis()), CAP);
            save(c);
        }
    }

    /** A song was heard to its end or for a while and the server knows nothing of it. Worker thread. */
    static void addSong(Context c, String user, String id, long ts) {
        if (user == null || user.isEmpty()) return;
        synchronized (LOCK) { mem = merge(load(c), song(id, user, ts), SONGS); save(c); }
    }

    /** Latest position (ticks) waiting for this item and user; 0 when it was finished, -1 when nothing waits. */
    static long pending(Context c, String user, String id) {
        synchronized (LOCK) {
            for (Entry e : load(c)) if (!e.song && e.id.equals(id) && e.user.equals(user)) return e.played ? 0 : e.ticks;
        }
        return -1;
    }

    /** A report for this item reached the server: an older waiting entry would only overwrite newer data. */
    static void clear(Context c, String user, String id) {
        synchronized (LOCK) {
            List<Entry> l = load(c);
            boolean hit = false;
            for (int i = l.size() - 1; i >= 0; i--) if (!l.get(i).song && l.get(i).id.equals(id) && l.get(i).user.equals(user)) { l.remove(i); hit = true; }
            if (hit) save(c);
        }
    }

    /** Sends what waits (own user only, not `skipId` which is playing right now) on a background thread; an entry goes only after a successful send. */
    static void flush(Context c, Jf jf, String skipId) {
        final Context app = c.getApplicationContext();
        if (!flushing.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                String user = jf.user();
                List<Entry> todo = new ArrayList<>();
                synchronized (LOCK) {
                    long now = System.currentTimeMillis();
                    List<Entry> l = load(app);
                    boolean changed = false;
                    for (int i = l.size() - 1; i >= 0; i--) if (now - l.get(i).ts > MAX_AGE_MS) { l.remove(i); changed = true; }
                    if (changed) save(app);
                    for (Entry e : l) if (e.user.equals(user) && (e.song || !e.id.equals(skipId))) todo.add(e);
                }
                if (todo.isEmpty()) return;
                Playback pb = new Playback(jf);
                for (Entry e : todo) {
                    try {
                        if (e.song) {
                            org.json.JSONObject ud = new org.json.JSONObject(jf.http("GET", "/Items/" + e.id + "?userId=" + user, null)).optJSONObject("UserData");
                            long at = songDate(ud == null ? 0 : MusicApi.date(ud.optString("LastPlayedDate")), e.ts, Jf.serverSkew);
                            drop(app, e); // before the request, not after it: the server adds one each time, and a lost answer must not count the song twice
                            jf.songPlayed(user, e.id, at);
                            continue;
                        }
                        org.json.JSONObject ud = e.played ? null : new org.json.JSONObject(jf.http("GET", "/Items/" + e.id + "?userId=" + user, null)).optJSONObject("UserData");
                        if (ud == null || !outdated(MusicApi.date(ud.optString("LastPlayedDate")), e.ts, Jf.serverSkew)) pb.late(e.id, e.ticks, e.played);
                    } catch (Exception ex) {
                        Log.w(TAG, "send: " + ex.getMessage());
                        if (!poison(ex.getMessage())) return; // server gone again: later; a rejected entry is dropped below so it cannot block the rest
                    }
                    drop(app, e);
                }
                Log.i(TAG, "sent " + todo.size());
            } catch (Exception e) {
                Log.w(TAG, "flush: " + e.getMessage());
            } finally { flushing.set(false); }
        }, "ff-queue").start();
    }

    /** Only the entry that was sent; one written meanwhile stays. */
    private static void drop(Context c, Entry e) {
        synchronized (LOCK) {
            List<Entry> l = load(c);
            for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).song == e.song && l.get(i).id.equals(e.id) && l.get(i).user.equals(e.user) && l.get(i).ts == e.ts) l.remove(i);
            save(c);
        }
    }

    public static void main(String[] a) {
        List<Entry> l = new ArrayList<>();
        l = merge(l, new Entry("a", "u", 100, false, 1), 3);
        l = merge(l, new Entry("b", "u", 200, false, 2), 3);
        l = merge(l, new Entry("a", "u", 300, true, 3), 3); // latest per item
        assert l.size() == 2 && l.get(0).id.equals("b") && l.get(1).id.equals("a") && l.get(1).ticks == 300 && l.get(1).played;
        l = merge(l, new Entry("a", "other", 5, false, 4), 3); // same item, other user: separate
        assert l.size() == 3;
        l = merge(l, new Entry("c", "u", 1, false, 5), 3); // cap: the oldest (b, ts 2) falls off
        assert l.size() == 3 && !has(l, "b", "u") && has(l, "c", "u") && has(l, "a", "u") && has(l, "a", "other");
        List<Entry> big = new ArrayList<>();
        for (int i = 0; i < 250; i++) big = merge(big, new Entry("i" + i, "u", i, false, i), CAP);
        assert big.size() == CAP && !has(big, "i49", "u") && has(big, "i50", "u") && has(big, "i249", "u");
        List<Entry> s = merge(merge(new ArrayList<>(), song("a", "u", 1), 2), song("a", "u", 2), 2); // the same song twice: two plays
        assert s.size() == 2;
        s = merge(s, new Entry("a", "u", 7, false, 0), 2); // a position neither replaces plays nor pushes them out, and the other way round
        assert s.size() == 3;
        s = merge(s, song("b", "u", 3), 2);
        assert s.size() == 3 && s.get(0).ts == 2 && !s.get(1).song && s.get(2).id.equals("b");
        assert !songMissing(false, 200_000, 200_000) && songMissing(true, 30_000, 200_000) && !songMissing(true, 5_000, 200_000) && songMissing(true, 20_000, 20_000);
        assert songDate(0, 1000, 50) == 1050 && songDate(5000, 1000, 50) == 5000;
        assert poison("HTTP 404") && poison("HTTP 400") && !poison("HTTP 401") && !poison("HTTP 429") && !poison("HTTP 500") && !poison("timeout") && !poison(null);
        assert outdated(2000, 1000, 0) && !outdated(1000, 2000, 0) && !outdated(0, 1000, 0);
        assert !outdated(5500, 1000, 5000) && outdated(1000, 5000, -5000); // clocks that differ
        assert playedAt(95, 100) && !playedAt(94, 100) && !playedAt(500, 0);
        System.out.println("ProgressQueue OK");
    }

    private static boolean has(List<Entry> l, String id, String user) {
        for (Entry e : l) if (e.id.equals(id) && e.user.equals(user)) return true;
        return false;
    }
}
