package de.firefree.player;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Stale-while-revalidate cache for request answers (JSON text), one file each in files/dc/. The pages show whatever was stored last
 * (also old answers) at once and ask the server in the background; only a differing answer replaces what is on screen.
 * Keys carry the user id (key()), so another account never sees foreign data; file names are a hash of the key (no ids on disk).
 * Writes are atomic (.tmp + rename). Limits: 40 MB / 2000 files, the least recently used entries go first.
 * Pure Java (no Android): the file layer is the small Store interface, self-test at the bottom (java -ea ... DataCache).
 * Methods block on file IO: call them off the main thread.
 */
final class DataCache {
    static final long MAX_BYTES = 40L << 20;
    static final int MAX_FILES = 2000;

    interface Store {
        List<Entry> list();
        String read(String name) throws IOException;            // null when absent
        long write(String name, String data) throws IOException; // atomic, returns the stored size in bytes
        void touch(String name, long time);
        void delete(String name);
    }

    static final class Entry {
        final String name;
        long size, written, used;
        Entry(String name, long size, long written) { this.name = name; this.size = size; this.written = written; }
    }

    interface Fetch { String get() throws Exception; }

    /** Receiver of swr(): data() first with the stored answer (cached = true), again only when the server answered differently. */
    interface Sink {
        void data(String json, boolean cached);
        void fail(boolean hadCache);
    }

    private final Store store;
    private final long maxBytes;
    private final int maxFiles;
    private final LongSupplier clock;
    private final Map<String, Entry> idx = new HashMap<>();
    private long total, seq;

    DataCache(Store store, long maxBytes, int maxFiles, LongSupplier clock) {
        this.store = store;
        this.maxBytes = maxBytes;
        this.maxFiles = maxFiles;
        this.clock = clock;
        List<Entry> l = new ArrayList<>(store.list());
        Collections.sort(l, (x, y) -> Long.compare(x.written, y.written)); // oldest write = least recently used at the start
        for (Entry e : l) { e.used = ++seq; idx.put(e.name, e); total += e.size; }
        trim(null);
    }

    private static DataCache shared;

    /** The app-wide cache in filesDir/dc. */
    static synchronized DataCache of(File filesDir) {
        if (shared == null) shared = new DataCache(new FileStore(new File(filesDir, "dc")), MAX_BYTES, MAX_FILES, System::currentTimeMillis);
        return shared;
    }

    /** Request key: user id, kind of request, argument (playlist id, album id, grid query ...). */
    static String key(String user, String type, String arg) { return (user == null ? "" : user) + "|" + type + "|" + arg; }

    static String name(String key) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) sb.append(String.format("%02x", d[i] & 255));
            return sb.append(".json").toString();
        } catch (Exception e) { return Integer.toHexString(key.hashCode()) + ".json"; }
    }

    /** The stored answer (any age) or null. */
    synchronized String get(String key) {
        String n = name(key);
        Entry e = idx.get(n);
        if (e == null) return null;
        try {
            String s = store.read(n);
            if (s != null) { e.used = ++seq; return s; }
        } catch (IOException ignored) {}
        drop(e);
        return null;
    }

    /** get() plus a log line: "ffcache hit|miss type ms" (type = kind of request, never a URL or an id). */
    String lookup(String key, String type) {
        long t = clock.getAsLong();
        String s = get(key);
        note(s != null ? "hit" : "miss", type, clock.getAsLong() - t);
        return s;
    }

    /** Was it stored (or confirmed unchanged) at most maxAgeMs ago? */
    synchronized boolean fresh(String key, long maxAgeMs) {
        Entry e = idx.get(name(key));
        long age = e == null ? -1 : clock.getAsLong() - e.written;
        return e != null && age >= 0 && age <= maxAgeMs; // a clock set backwards makes it stale, not fresh
    }

    /** Stores an answer; true when it differs from what was stored (an identical answer only renews the time). */
    synchronized boolean put(String key, String json) {
        if (json == null) return false;
        String n = name(key);
        Entry e = idx.get(n);
        long now = clock.getAsLong();
        if (e != null) {
            try {
                if (json.equals(store.read(n))) { e.written = now; e.used = ++seq; store.touch(n, now); return false; }
            } catch (IOException ignored) {}
        }
        try {
            long size = store.write(n, json);
            if (e != null) total -= e.size; else idx.put(n, e = new Entry(n, 0, now));
            e.size = size; e.written = now; e.used = ++seq;
            total += size;
        } catch (IOException ex) { return true; } // not stored, but the caller shows it anyway
        trim(n);
        return true;
    }

    synchronized void remove(String key) {
        Entry e = idx.get(name(key));
        if (e != null) drop(e);
    }

    synchronized int count() { return idx.size(); }
    synchronized long bytes() { return total; }

    private void drop(Entry e) {
        idx.remove(e.name);
        total -= e.size;
        store.delete(e.name);
    }

    private void trim(String keep) {
        while (total > maxBytes || idx.size() > maxFiles) {
            Entry old = null;
            for (Entry e : idx.values()) if (!e.name.equals(keep) && (old == null || e.used < old.used)) old = e;
            if (old == null) break;
            drop(old);
        }
    }

    /**
     * Stale-while-revalidate: the stored answer goes to the sink at once; the server is asked unless the answer is younger than
     * maxAgeMs; a differing answer goes to the sink again. Runs on the calling (background) thread.
     */
    void swr(String key, String type, long maxAgeMs, Fetch f, Sink s) {
        String old = lookup(key, type);
        if (old != null) {
            s.data(old, true);
            if (fresh(key, maxAgeMs)) return;
        }
        long t = clock.getAsLong();
        String now;
        try { now = f.get(); } catch (Exception e) { now = null; }
        if (now == null) { s.fail(old != null); return; }
        note("net", type, clock.getAsLong() - t);
        put(key, now);
        if (!now.equals(old)) s.data(now, false);
    }

    // ------------------------------------------------------------------ log and network state (Android only, never touched by the self-test)
    static void note(String what, String type, long ms) {
        try { Droid.log(what + " " + type + " " + ms + "ms"); } catch (Throwable ignored) {}
    }

    static final class Droid {
        static void log(String s) { android.util.Log.i("ffcache", s); }

        /** Connected and not metered (WLAN): safe for prebuffering. */
        static boolean unmetered(android.content.Context c) {
            try {
                android.net.ConnectivityManager cm = (android.net.ConnectivityManager) c.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
                android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
                return ni != null && ni.isConnected() && !cm.isActiveNetworkMetered();
            } catch (Exception e) { return false; }
        }
    }

    // ------------------------------------------------------------------ files
    static final class FileStore implements Store {
        private final File dir;

        FileStore(File dir) { this.dir = dir; dir.mkdirs(); }

        @Override public List<Entry> list() {
            List<Entry> out = new ArrayList<>();
            File[] fs = dir.listFiles();
            for (int i = 0; fs != null && i < fs.length; i++) {
                String n = fs[i].getName();
                if (n.endsWith(".tmp")) fs[i].delete(); // leftover of an interrupted write
                else if (n.endsWith(".json")) out.add(new Entry(n, fs[i].length(), fs[i].lastModified()));
            }
            return out;
        }

        @Override public String read(String name) throws IOException {
            File f = new File(dir, name);
            if (!f.isFile()) return null;
            try (InputStream in = new FileInputStream(f)) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) bo.write(buf, 0, n);
                return new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }
        }

        @Override public long write(String name, String data) throws IOException {
            dir.mkdirs();
            byte[] b = data.getBytes(StandardCharsets.UTF_8);
            File tmp = new File(dir, name + ".tmp"), f = new File(dir, name);
            try (OutputStream o = new FileOutputStream(tmp)) { o.write(b); }
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) { tmp.delete(); throw new IOException("rename"); } }
            return b.length;
        }

        @Override public void touch(String name, long time) { new File(dir, name).setLastModified(time); }
        @Override public void delete(String name) { new File(dir, name).delete(); }
    }

    // ------------------------------------------------------------------ self-test (java -ea de.firefree.player.DataCache)
    static final class MemStore implements Store {
        final Map<String, String> data = new HashMap<>();
        final Map<String, Long> times = new HashMap<>();
        long now;
        @Override public List<Entry> list() {
            List<Entry> l = new ArrayList<>();
            for (Map.Entry<String, String> e : data.entrySet()) l.add(new Entry(e.getKey(), e.getValue().getBytes(StandardCharsets.UTF_8).length, times.get(e.getKey())));
            return l;
        }
        @Override public String read(String name) { return data.get(name); }
        @Override public long write(String name, String d) { data.put(name, d); times.put(name, now); return d.getBytes(StandardCharsets.UTF_8).length; }
        @Override public void touch(String name, long t) { times.put(name, t); }
        @Override public void delete(String name) { data.remove(name); times.remove(name); }
    }

    private static String rep(char c, int n) { char[] a = new char[n]; java.util.Arrays.fill(a, c); return new String(a); }

    public static void main(String[] args) throws Exception {
        long[] t = {1000};
        MemStore ms = new MemStore();
        DataCache c = new DataCache(ms, 1000, 5, () -> t[0]);
        String k = key("u1", "page2", "abc");
        assert c.get(k) == null && !c.fresh(k, 10);
        assert c.put(k, "{\"a\":1}");
        assert "{\"a\":1}".equals(c.get(k));
        t[0] += 500;
        assert c.fresh(k, 600) && !c.fresh(k, 400);
        assert !c.put(k, "{\"a\":1}") : "same answer is no change";
        assert c.fresh(k, 100) : "same answer renews the time";
        assert c.put(k, "{\"a\":2}") && c.count() == 1;
        // another user never sees it
        assert c.get(key("u2", "page2", "abc")) == null;
        assert !name(k).contains("abc") && !name(k).contains("u1");

        // swr: cache first, then the server only when not fresh; unchanged answer is not delivered twice
        List<String> got = new ArrayList<>();
        Sink sk = new Sink() {
            public void data(String j, boolean cached) { got.add(j + (cached ? "c" : "n")); }
            public void fail(boolean had) { got.add("fail" + had); }
        };
        int[] calls = {0};
        c.swr(k, "page2", 10_000, () -> { calls[0]++; return "{\"a\":3}"; }, sk);
        assert got.toString().equals("[{\"a\":2}c]") && calls[0] == 0 : got.toString();
        got.clear();
        t[0] += 20_000;
        c.swr(k, "page2", 10_000, () -> { calls[0]++; return "{\"a\":3}"; }, sk);
        assert got.toString().equals("[{\"a\":2}c, {\"a\":3}n]") && calls[0] == 1 : got.toString();
        got.clear();
        t[0] += 20_000;
        c.swr(k, "page2", 10_000, () -> { calls[0]++; return "{\"a\":3}"; }, sk);
        assert got.toString().equals("[{\"a\":3}c]") && calls[0] == 2 : got.toString();
        got.clear();
        c.swr(k, "page2", -1, () -> { throw new Exception("offline"); }, sk);
        assert got.toString().equals("[{\"a\":3}c, failtrue]") : got.toString();
        got.clear();
        String k2 = key("u1", "page2", "xyz");
        c.swr(k2, "page2", -1, () -> { throw new Exception("offline"); }, sk);
        assert got.toString().equals("[failfalse]") : got.toString();
        got.clear();
        c.swr(k2, "page2", -1, () -> "{\"b\":1}", sk);
        assert got.toString().equals("[{\"b\":1}n]") : got.toString();
        c.remove(k2);
        assert c.get(k2) == null && c.count() == 1;

        // file limit: the least recently used goes first
        DataCache d = new DataCache(new MemStore(), 1 << 20, 3, () -> t[0]);
        for (int i = 0; i < 3; i++) d.put(key("u", "x", "" + i), "v" + i);
        assert d.get(key("u", "x", "0")) != null; // 0 is now recently used, 1 the oldest
        d.put(key("u", "x", "3"), "v3");
        assert d.count() == 3 && d.get(key("u", "x", "1")) == null && d.get(key("u", "x", "0")) != null && d.get(key("u", "x", "3")) != null;

        // size limit
        DataCache s = new DataCache(new MemStore(), 100, 100, () -> t[0]);
        s.put(key("u", "x", "a"), rep('x', 60));
        s.put(key("u", "x", "b"), rep('y', 60));
        assert s.count() == 1 && s.get(key("u", "x", "a")) == null && s.bytes() == 60;
        s.put(key("u", "x", "b"), rep('z', 90)); // grows in place: counted once
        assert s.count() == 1 && s.bytes() == 90;
        s.put(key("u", "x", "c"), rep('q', 200)); // bigger than the limit: the newest entry stays alone
        assert s.count() == 1 && s.get(key("u", "x", "c")) != null;

        // a new instance over the same store sees the old data (and umlauts survive)
        MemStore m2 = new MemStore();
        DataCache e1 = new DataCache(m2, 1000, 10, () -> t[0]);
        e1.put(key("u", "x", "k"), "Zuletzt gehört äöü");
        assert "Zuletzt gehört äöü".equals(new DataCache(m2, 1000, 10, () -> t[0]).get(key("u", "x", "k")));

        // real files: atomic write, reload, leftover .tmp is removed
        File dir = File.createTempFile("dctest", "");
        dir.delete();
        dir.mkdirs();
        try {
            DataCache f1 = new DataCache(new FileStore(dir), 1000, 10, System::currentTimeMillis);
            f1.put(key("u", "x", "k"), "Zuletzt gehört äöü");
            f1.put(key("u", "x", "k"), "Zweite Fassung ß");
            new File(dir, "kaputt.json.tmp").createNewFile();
            DataCache f2 = new DataCache(new FileStore(dir), 1000, 10, System::currentTimeMillis);
            assert "Zweite Fassung ß".equals(f2.get(key("u", "x", "k"))) && f2.count() == 1;
            assert !new File(dir, "kaputt.json.tmp").exists();
            assert dir.list().length == 1;
            f2.remove(key("u", "x", "k"));
            assert dir.list().length == 0 && f2.count() == 0;
        } finally {
            File[] fs = dir.listFiles();
            for (int i = 0; fs != null && i < fs.length; i++) fs[i].delete();
            dir.delete();
        }
        System.out.println("DataCache OK");
    }
}
