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
    static final int CAP = 200;
    static final long MAX_AGE_MS = 60L * 24 * 3600 * 1000; // an entry nobody could send for two months is stale

    static final class Entry {
        String id, user;
        long ticks, ts;
        boolean played;
        Entry(String id, String user, long ticks, boolean played, long ts) { this.id = id; this.user = user; this.ticks = ticks; this.played = played; this.ts = ts; }
    }

    /** `cur` plus `add`: an older entry of the same item and user is replaced (not merged), the oldest fall off above `cap`. */
    static List<Entry> merge(List<Entry> cur, Entry add, int cap) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : cur) if (!(e.id.equals(add.id) && e.user.equals(add.user))) out.add(e);
        out.add(add);
        while (out.size() > cap) {
            int oldest = 0;
            for (int i = 1; i < out.size(); i++) if (out.get(i).ts < out.get(oldest).ts) oldest = i;
            out.remove(oldest);
        }
        return out;
    }

    /** Played when the position is in the last 5 % (the server decides the same way for its own Stopped reports). */
    static boolean playedAt(long ticks, long runTicks) { return runTicks > 0 && ticks * 100 >= runTicks * 95; }

    /** An entry the server rejects for good (deleted item, bad id: HTTP 4xx) is dropped; 401/403 (session), 408/429, 5xx and IO errors mean "later". Message form: "HTTP 404" (Jf.httpAt). */
    static boolean poison(String msg) {
        if (msg == null || !msg.startsWith("HTTP 4") || msg.length() < 8) return false;
        String c = msg.substring(5, 8);
        return !(c.equals("401") || c.equals("403") || c.equals("408") || c.equals("429"));
    }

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
                    l.add(new Entry(o.getString("id"), o.optString("user"), o.optLong("ticks"), o.optBoolean("played"), o.optLong("ts")));
                }
            }
        } catch (Exception e) { Log.w(TAG, "read: " + e.getMessage()); }
        mem = l;
        return l;
    }

    private static void save(Context c) {
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (Entry e : mem) a.put(new org.json.JSONObject().put("id", e.id).put("user", e.user).put("ticks", e.ticks).put("played", e.played).put("ts", e.ts));
            File f = file(c), t = new File(f.getPath() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(t)) { out.write(a.toString().getBytes("UTF-8")); }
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

    /** Latest position (ticks) waiting for this item and user; 0 when it was finished, -1 when nothing waits. */
    static long pending(Context c, String user, String id) {
        synchronized (LOCK) {
            for (Entry e : load(c)) if (e.id.equals(id) && e.user.equals(user)) return e.played ? 0 : e.ticks;
        }
        return -1;
    }

    /** A report for this item reached the server: an older waiting entry would only overwrite newer data. */
    static void clear(Context c, String user, String id) {
        synchronized (LOCK) {
            List<Entry> l = load(c);
            boolean hit = false;
            for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).id.equals(id) && l.get(i).user.equals(user)) { l.remove(i); hit = true; }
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
                    for (Entry e : l) if (e.user.equals(user) && !e.id.equals(skipId)) todo.add(e);
                }
                if (todo.isEmpty()) return;
                Playback pb = new Playback(jf);
                for (Entry e : todo) {
                    try { pb.late(e.id, e.ticks, e.played); } catch (Exception ex) {
                        Log.w(TAG, "send: " + ex.getMessage());
                        if (!poison(ex.getMessage())) return; // server gone again: later; a rejected entry is dropped below so it cannot block the rest
                    }
                    synchronized (LOCK) { // only the entry that was sent; one written meanwhile stays
                        List<Entry> l = load(app);
                        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).id.equals(e.id) && l.get(i).user.equals(e.user) && l.get(i).ts == e.ts) l.remove(i);
                        save(app);
                    }
                }
                Log.i(TAG, "sent " + todo.size());
            } catch (Exception e) {
                Log.w(TAG, "flush: " + e.getMessage());
            } finally { flushing.set(false); }
        }, "ff-queue").start();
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
        assert poison("HTTP 404") && poison("HTTP 400") && !poison("HTTP 401") && !poison("HTTP 429") && !poison("HTTP 500") && !poison("timeout") && !poison(null);
        assert playedAt(95, 100) && !playedAt(94, 100) && !playedAt(500, 0);
        System.out.println("ProgressQueue OK");
    }

    private static boolean has(List<Entry> l, String id, String user) {
        for (Entry e : l) if (e.id.equals(id) && e.user.equals(user)) return true;
        return false;
    }
}
