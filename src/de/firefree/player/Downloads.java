package de.firefree.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import de.firefree.player.DownloadLogic.Entry;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Offline downloads on the phone (music and video). One worker thread downloads the queue one item at a time into
 * getExternalFilesDir("offline") (`<id>.<ext>.part`, renamed when complete, resumed with an HTTP Range request); index.json (itemId to
 * file, size, type, titles, album/series ids, date, user) is written atomically. The players ask localFile() before they stream.
 * The token only ever travels in the Authorization header: never in a URL, a log line or a file name.
 * Network policy: pref_dl_wifi_only (default true) = never on a metered network; a lost connection pauses and continues by itself.
 * A foreground service (DownloadService) keeps the process alive and shows the progress notification.
 */
final class Downloads {
    private Downloads() {}

    /** Plays a downloaded film / episode; the player does not look up a saved position itself, so the known one is passed (with the resume question). */
    static void playLocal(Context c, Jf jf, DownloadLogic.Entry e) {
        long t = ProgressQueue.pending(c, jf.user(), e.id);
        if (t < 0) {
            t = 0;
            try { Jf.Item it = e.raw == null ? null : Jf.item(new org.json.JSONObject(e.raw)); if (it != null && !it.isPlayed) t = it.posTicks; } catch (Exception ignored) {}
        }
        PlayerActivity.play(c, e.id, Math.max(0, t), true);
    }

    /** pref_dl_quality: Int (1 = Original, 1080, 720 = default). pref_dl_wifi_only: Boolean, default true. Both in the "jf" preferences. */
    static final String PREF_QUALITY = "pref_dl_quality", PREF_WIFI = "pref_dl_wifi_only";

    interface Listener { void changed(); }

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final ConcurrentHashMap<String, File> DONE = new ConcurrentHashMap<>();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-dl-io"); t.setDaemon(true); return t; });

    private static volatile boolean ready;
    private static Context app;
    private static File dir;
    private static DownloadLogic.Index idx = new DownloadLogic.Index();
    private static Thread engine;

    // what the worker is doing right now (read by the UI)
    private static volatile Entry cur;
    private static volatile long curBytes, curTotal;
    private static volatile boolean curEstimate;
    /** null = downloading, else why it waits ("Warte auf WLAN", "Warte auf Verbindung"). */
    private static volatile String waiting;
    private static long lastTick;

    // ------------------------------------------------------------------ setup

    static void init(Context ctx) {
        if (ready) return;
        synchronized (LOCK) {
            if (ready) return;
            app = ctx.getApplicationContext();
            File d = app.getExternalFilesDir("offline");
            if (d == null) d = new File(app.getFilesDir(), "offline");
            d.mkdirs();
            dir = d;
            boolean unreadable = false;
            try {
                File f = new File(dir, "index.json");
                if (f.isFile()) {
                    JSONObject o = new JSONObject(Jf.read(f));
                    JSONArray a = o.optJSONArray("items");
                    for (int i = 0; a != null && i < a.length(); i++) {
                        Entry e;
                        try { e = fromJson(a.getJSONObject(i)); } catch (Exception bad) { continue; } // one broken entry costs only itself
                        if (e == null || !DownloadLogic.safeId(e.id)) continue;
                        if (e.done && (e.file == null || !new File(dir, e.file).isFile())) continue; // file gone: forget it
                        idx.put(e);
                        if (e.done) DONE.put(e.id, new File(dir, e.file));
                    }
                }
            } catch (Exception ignored) { unreadable = true; }
            indexBroken = DownloadLogic.setAside(dir, unreadable);
            ready = true;
        }
        if (!indexBroken) IO.execute(Downloads::sweep);
        backfill(app);
        SmartDownloads.sync(app, false);
    }

    /** The index could not be read once (kept as index.bad): nothing is swept and nothing loaded or removed automatically. */
    static boolean broken() { return indexBroken; }

    /** Deletes leftovers: temp files and files of ids that are not in the index (not the .part of a queued item). */
    private static boolean indexBroken;

    private static void sweep() {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String n = f.getName();
            if (n.equals("index.json")) continue;
            if (n.endsWith(".tmp")) { f.delete(); continue; }
            if (DownloadLogic.isExtra(n)) { // pictures and lyrics: kept while an entry still wants them
                synchronized (LOCK) { if (!allExtras().contains(n)) f.delete(); }
                continue;
            }
            if (n.startsWith("cover-")) {
                String cid = n.substring(6, Math.max(6, n.length() - 4));
                synchronized (LOCK) { if (!idx.coverUsed(cid, "")) f.delete(); }
                continue;
            }
            String id = n.contains(".") ? n.substring(0, n.indexOf('.')) : n;
            synchronized (LOCK) { if (!idx.has(id)) f.delete(); }
        }
    }

    // ------------------------------------------------------------------ API for the players

    /** The finished local copy of an item, or null if it is not downloaded. Cheap: a map lookup and one stat. */
    static File localFile(Context ctx, String itemId) {
        if (itemId == null) return null;
        if (!ready) init(ctx);
        File f = DONE.get(itemId);
        return f != null && f.isFile() ? f : null;
    }

    /** Local copy of a Jellyfin image URL (`img-<id>-<type>`, or the old `cover-<id>.jpg` for a poster), or null. For Img.load. */
    static File imageFor(Context ctx, String url) {
        String n = DownloadLogic.imgNameForUrl(url);
        if (n == null) return null;
        if (!ready) init(ctx);
        File f = new File(dir, n);
        if (f.length() > 0) return f;
        String[] p = DownloadLogic.imgParts(n);
        if (p != null && "Primary".equals(p[1])) { f = new File(dir, "cover-" + p[0] + ".jpg"); if (f.length() > 0) return f; }
        return null;
    }

    /** Downloaded lyrics JSON (Jellyfin /Audio/{id}/Lyrics answer) / word timing JSON of a track, or null (not stored, or the server had none). */
    static String lyricsLocal(String id) { return extraText(DownloadLogic.lyrName(id)); }

    static String wordsLocal(String id) { return extraText(DownloadLogic.wrdName(id)); }

    private static String extraText(String name) {
        if (name == null || !ready) return null;
        File f = new File(dir, name);
        if (f.length() == 0) return null;
        try { return Jf.read(f); } catch (Exception e) { return null; }
    }

    /** Subtitle files (SRT) that were downloaded with a video, `<id>.<lang>.srt`; empty if none. Language: subtitleLang(id, file). */
    static List<File> subtitles(Context ctx, String itemId) {
        List<File> out = new ArrayList<>();
        if (itemId == null || !DownloadLogic.safeId(itemId)) return out;
        if (!ready) init(ctx);
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) if (DownloadLogic.subLang(itemId, f.getName()) != null) out.add(f);
        java.util.Collections.sort(out);
        return out;
    }

    /** Three-letter language of a file from subtitles() ("deu"), "und" if unknown. */
    static String subtitleLang(String itemId, File f) {
        String l = DownloadLogic.subLang(itemId, f.getName());
        return l == null ? "und" : l;
    }

    /** The index entry (title, album, series ...) of a downloaded or queued item, or null. */
    static Entry entry(Context ctx, String itemId) {
        if (!ready) init(ctx);
        synchronized (LOCK) { return idx.get(itemId); }
    }

    // ------------------------------------------------------------------ state for the UI

    static void addListener(Listener l) { LISTENERS.addIfAbsent(l); }
    static void removeListener(Listener l) { LISTENERS.remove(l); }

    private static void fire() { MAIN.post(() -> { for (Listener l : LISTENERS) l.changed(); }); }

    static boolean isDone(Context ctx, String id) { if (!ready) init(ctx); return id != null && DONE.containsKey(id); }

    /** What the group of ids looks like: state, progress (0..1 over all of them, -1 = unknown) and how many are done. */
    static final class Agg {
        int state, done, total;
        float frac = -1f;
        String waiting;
    }

    static Agg agg(Context ctx, Collection<String> ids) {
        if (!ready) init(ctx);
        Agg a = new Agg();
        a.total = ids.size();
        if (a.total == 0) return a;
        float sum = 0;
        boolean unknown = false, any = false;
        synchronized (LOCK) {
            for (String id : ids) {
                Entry e = idx.get(id);
                if (e == null) continue;
                if (e.done) { a.done++; sum += 1; continue; }
                any = true;
                if (e == cur) {
                    float f = DownloadLogic.fraction(curBytes, curTotal, curEstimate);
                    if (f < 0) unknown = true; else sum += f;
                }
            }
        }
        a.state = a.done == a.total ? DownloadLogic.DONE : any ? (cur != null && ids.contains(cur.id) ? DownloadLogic.ACTIVE : DownloadLogic.QUEUED) : DownloadLogic.NONE;
        a.frac = unknown && a.total == 1 ? -1f : sum / a.total;
        a.waiting = any ? waiting : null;
        return a;
    }

    /** Waiting reason and progress of the item that is running now (frac -1 = unknown or nothing running). */
    static Agg queueStatus(Context ctx) {
        Agg a = new Agg();
        Entry c = cur;
        a.waiting = waiting;
        a.frac = c == null ? -1f : DownloadLogic.fraction(curBytes, curTotal, curEstimate);
        return a;
    }

    static Agg agg(Context ctx, String id) { return agg(ctx, java.util.Collections.singletonList(id)); }

    /** All finished entries of the signed-in user (a copy). */
    static List<Entry> done(Context ctx) {
        if (!ready) init(ctx);
        String user = ctx.getApplicationContext().getSharedPreferences("jf", Context.MODE_PRIVATE).getString("user", "");
        List<Entry> l = new ArrayList<>();
        synchronized (LOCK) { for (Entry e : idx.done()) if (DownloadLogic.mine(e, user)) l.add(e); }
        return l;
    }

    static int queuedCount(Context ctx) { if (!ready) init(ctx); synchronized (LOCK) { return idx.queued(me()).size(); } }

    private static String me() { return app.getSharedPreferences("jf", Context.MODE_PRIVATE).getString("user", ""); }

    static long usedBytes(Context ctx) { if (!ready) init(ctx); synchronized (LOCK) { return idx.doneBytes(); } }

    static boolean wifiOnly(Context ctx) { return prefBool(ctx, PREF_WIFI, true); }

    static int quality(Context ctx) { return DownloadLogic.quality((int) prefLong(ctx, PREF_QUALITY, DownloadLogic.Q720)); }

    static void setQuality(Context ctx, int q) { ctx.getApplicationContext().getSharedPreferences("jf", Context.MODE_PRIVATE).edit().putInt(PREF_QUALITY, q).apply(); }

    static void setWifiOnly(Context ctx, boolean on) { ctx.getApplicationContext().getSharedPreferences("jf", Context.MODE_PRIVATE).edit().putBoolean(PREF_WIFI, on).apply(); }

    /** Local cover picture (`cover-<id>.jpg`) of an entry, or null. */
    static File cover(Context ctx, Entry e) {
        if (e == null || e.coverId == null || !DownloadLogic.safeId(e.coverId)) return null;
        if (!ready) init(ctx);
        File f = new File(dir, "cover-" + e.coverId + ".jpg");
        return f.isFile() ? f : null;
    }

    private static Object pref(Context ctx, String k) { return ctx.getApplicationContext().getSharedPreferences("jf", Context.MODE_PRIVATE).getAll().get(k); }

    private static boolean prefBool(Context ctx, String k, boolean def) {
        Object v = pref(ctx, k);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) return "true".equalsIgnoreCase((String) v) || "1".equals(v);
        return def;
    }

    private static long prefLong(Context ctx, String k, long def) {
        Object v = pref(ctx, k);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) try { return Long.parseLong(((String) v).trim()); } catch (NumberFormatException ignored) {}
        return def;
    }

    // ------------------------------------------------------------------ building entries

    private static final String[] RAW_KEYS = {"Id", "Name", "Type", "Album", "AlbumId", "AlbumArtist", "AlbumPrimaryImageTag", "Artists", "ArtistItems",
        "AlbumArtists", "ImageTags", "RunTimeTicks", "IndexNumber", "ParentIndexNumber", "ProductionYear", "Container", "Genres", "SeriesName", "SeriesId"};

    /** The item JSON reduced to what Track.of needs (no MediaSources: 1000 tracks must stay a small index). */
    private static String slim(JSONObject raw) {
        if (raw == null) return null;
        JSONObject o = new JSONObject();
        try { for (String k : RAW_KEYS) if (raw.has(k)) o.put(k, raw.get(k)); } catch (Exception ignored) {}
        return o.toString();
    }

    /** A track for the queue (cover = the album's). */
    static Entry of(AudioPlayer.Track t) {
        Entry e = new Entry();
        e.id = t.id();
        e.type = "Audio";
        e.title = t.title;
        e.artist = t.artist;
        e.album = t.album;
        e.albumId = t.it.albumId;
        e.albumArtist = t.raw == null ? t.artist : t.raw.optString("AlbumArtist", t.artist);
        e.track = t.it.episode;
        e.disc = t.it.season;
        e.year = t.it.year;
        e.runMs = t.runMs;
        e.container = t.container;
        e.coverId = t.it.albumId != null && !t.it.albumId.isEmpty() ? t.it.albumId : t.id();
        e.raw = slim(t.raw);
        return e;
    }

    /** A film or an episode for the queue (cover = the series' poster for an episode). */
    static Entry of(Jf.Item it) {
        Entry e = new Entry();
        e.id = it.id;
        e.type = it.isEpisode() ? "Episode" : "Movie";
        e.title = it.name;
        e.series = it.series;
        e.seriesId = it.seriesId;
        e.seasonId = it.seasonId;
        e.season = it.season;
        e.episode = it.episode;
        e.year = it.year;
        e.runMs = it.runTicks / 10_000L;
        e.coverId = it.isEpisode() && it.seriesId != null ? it.seriesId : it.id;
        return e;
    }

    // ------------------------------------------------------------------ queue

    /** Puts items in the queue (those already there or done are skipped) and starts the service. Returns how many were added. */
    static int enqueue(Context ctx, List<Entry> list) {
        if (!ready) init(ctx);
        String user = app.getSharedPreferences("jf", Context.MODE_PRIVATE).getString("user", "");
        int q = quality(app), n = 0;
        synchronized (LOCK) {
            for (Entry e : list) {
                if (e == null || !DownloadLogic.safeId(e.id) || idx.has(e.id)) continue;
                e.userId = user;
                e.date = System.currentTimeMillis();
                e.quality = e.isAudio() ? 0 : q;
                e.done = false;
                idx.put(e);
                n++;
            }
            if (n > 0) save();
        }
        if (n > 0) { kick(); fire(); }
        return n;
    }

    /** Removes items: stops them if they run, deletes files (also subtitles and an unused cover). */
    static void remove(Context ctx, Collection<String> ids) {
        SmartDownloads.removed(ctx, ids); // by hand: it stays away
        discard(ctx, ids);
    }

    /** remove() for the automation, which keeps its own marks. */
    static void discard(Context ctx, Collection<String> ids) {
        if (!ready) init(ctx);
        List<Entry> gone = new ArrayList<>();
        synchronized (LOCK) {
            for (String id : new ArrayList<>(ids)) {
                Entry e = idx.remove(id);
                if (e == null) continue;
                e.cancelled = true;
                DONE.remove(id);
                gone.add(e);
            }
            if (!gone.isEmpty()) save();
        }
        if (gone.isEmpty()) return;
        fire();
        IO.execute(() -> {
            for (Entry e : gone) wipe(e, e != cur); // the running one deletes its own .part
        });
    }

    static void removeAll(Context ctx) {
        if (!ready) init(ctx);
        List<String> ids = new ArrayList<>();
        synchronized (LOCK) { for (Entry e : idx.done()) ids.add(e.id); for (Entry e : idx.queued()) ids.add(e.id); }
        remove(ctx, ids);
    }

    /** Stops everything that is still queued or running (finished downloads stay): the notification's "Abbrechen". */
    static void cancelQueue(Context ctx) {
        if (!ready) init(ctx);
        List<String> ids = new ArrayList<>();
        synchronized (LOCK) { for (Entry e : idx.queued(me())) ids.add(e.id); }
        remove(ctx, ids);
    }

    private static void wipe(Entry e, boolean part) {
        if (e.file != null) {
            new File(dir, e.file).delete();
            if (part) new File(dir, DownloadLogic.partName(e.file)).delete();
        }
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) if (DownloadLogic.subLang(e.id, f.getName()) != null) f.delete();
        boolean used;
        synchronized (LOCK) { used = idx.coverUsed(e.coverId, e.id); }
        if (!used && e.coverId != null && DownloadLogic.safeId(e.coverId)) new File(dir, "cover-" + e.coverId + ".jpg").delete();
        Set<String> keep;
        synchronized (LOCK) { keep = allExtras(); }
        for (String n : DownloadLogic.extras(e, artistIds(e))) if (!keep.contains(n)) new File(dir, n).delete(); // pictures/lyrics nobody else needs
    }

    /** Extra files every entry in the index (done or queued) still wants. Caller holds LOCK. */
    private static Set<String> allExtras() {
        Set<String> s = new HashSet<>();
        for (Entry o : idx.done()) s.addAll(DownloadLogic.extras(o, artistIds(o)));
        for (Entry o : idx.queued()) s.addAll(DownloadLogic.extras(o, artistIds(o)));
        return s;
    }

    /** Artist ids in a track's stored JSON (ArtistItems, AlbumArtists), at most 6. */
    private static List<String> artistIds(Entry e) {
        List<String> l = new ArrayList<>();
        if (!e.isAudio() || e.raw == null) return l;
        try {
            JSONObject o = new JSONObject(e.raw);
            for (String k : new String[] {"ArtistItems", "AlbumArtists"}) {
                JSONArray a = o.optJSONArray(k);
                for (int i = 0; a != null && i < a.length() && l.size() < 6; i++) {
                    String id = a.optJSONObject(i) == null ? null : a.optJSONObject(i).optString("Id", null);
                    if (DownloadLogic.safeId(id) && !l.contains(id)) l.add(id);
                }
            }
        } catch (Exception ignored) {}
        return l;
    }

    // ------------------------------------------------------------------ index file

    private static void save() { // caller holds LOCK
        try {
            JSONArray a = new JSONArray();
            for (Entry e : idx.done()) a.put(toJson(e));
            for (Entry e : idx.queued()) a.put(toJson(e));
            Jf.write(new File(dir, "index.json"), new JSONObject().put("v", 1).put("items", a).toString());
        } catch (Exception ignored) { /* the next change writes again */ }
    }

    private static JSONObject toJson(Entry e) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", e.id).put("type", e.type).put("title", e.title).put("done", e.done).put("size", e.size).put("date", e.date);
        o.put("file", e.file).put("container", e.container).put("user", e.userId).put("cover", e.coverId).put("raw", e.raw);
        o.put("album", e.album).put("albumId", e.albumId).put("artist", e.artist).put("albumArtist", e.albumArtist);
        o.put("series", e.series).put("seriesId", e.seriesId).put("seasonId", e.seasonId);
        o.put("disc", e.disc).put("track", e.track).put("season", e.season).put("episode", e.episode).put("year", e.year);
        o.put("runMs", e.runMs).put("q", e.quality);
        return o;
    }

    private static String str(JSONObject o, String k) { return o.isNull(k) ? null : o.optString(k, null); }

    private static Entry fromJson(JSONObject o) {
        Entry e = new Entry();
        e.id = str(o, "id");
        e.type = str(o, "type");
        e.title = str(o, "title");
        e.done = o.optBoolean("done");
        e.size = o.optLong("size");
        e.date = o.optLong("date");
        e.file = str(o, "file");
        e.container = str(o, "container");
        e.userId = str(o, "user");
        e.coverId = str(o, "cover");
        e.raw = str(o, "raw");
        e.album = str(o, "album");
        e.albumId = str(o, "albumId");
        e.artist = str(o, "artist");
        e.albumArtist = str(o, "albumArtist");
        e.series = str(o, "series");
        e.seriesId = str(o, "seriesId");
        e.seasonId = str(o, "seasonId");
        e.disc = o.optInt("disc");
        e.track = o.optInt("track");
        e.season = o.optInt("season");
        e.episode = o.optInt("episode");
        e.year = o.optInt("year");
        e.runMs = o.optLong("runMs");
        e.quality = o.optInt("q");
        return e.id == null || e.type == null ? null : e;
    }

    // ------------------------------------------------------------------ worker

    private static void kick() { DownloadService.start(app); }

    /** Goes on with a queue an earlier run left behind (app closed, device restarted, signed in again). `signedIn`: a refused login no longer counts. */
    static void resume(Context ctx, boolean signedIn) {
        if (!ready) init(ctx);
        if (signedIn) deniedAt = 0;
        boolean go;
        synchronized (LOCK) { go = engine == null && idx.next(me()) != null && System.currentTimeMillis() - deniedAt >= 5 * 60_000L; }
        if (go) kick();
    }

    /** Called by DownloadService: starts the worker thread if it is not running (and resumes a persisted queue after a process death). */
    static boolean runEngine(Context ctx) {
        if (!ready) init(ctx);
        synchronized (LOCK) {
            if (engine != null) return true;
            if (idx.next(me()) == null || System.currentTimeMillis() - deniedAt < 5 * 60_000L) return false; // empty, or the server refused the login a moment ago
            engine = new Thread(Downloads::loop, "ff-dl");
            engine.setDaemon(true);
            engine.start();
            return true;
        }
    }

    /** True while a worker runs or something waits: the service must stay (a late "stop" of an old worker must not end a new one). */
    static boolean active() {
        synchronized (LOCK) { return ready && (engine != null || idx.next(me()) != null) && System.currentTimeMillis() - deniedAt >= 5 * 60_000L; }
    }

    private static volatile long deniedAt;
    private static android.os.PowerManager.WakeLock wl;
    private static android.net.wifi.WifiManager.WifiLock fl;

    /** CPU and Wi-Fi locks only while bytes can flow: waiting for Wi-Fi for hours must not keep the phone awake. */
    private static synchronized void lock(boolean on) {
        try {
            if (on) {
                android.os.PowerManager pm = (android.os.PowerManager) app.getSystemService(Context.POWER_SERVICE);
                if (wl == null && pm != null) { wl = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ff-download"); wl.setReferenceCounted(false); }
                if (wl != null && !wl.isHeld()) wl.acquire(6 * 3600_000L);
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) app.getSystemService(Context.WIFI_SERVICE);
                if (fl == null && wm != null) { fl = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ff-download"); fl.setReferenceCounted(false); }
                if (fl != null && !fl.isHeld()) fl.acquire();
            } else {
                if (wl != null && wl.isHeld()) wl.release();
                if (fl != null && fl.isHeld()) fl.release();
            }
        } catch (Exception ignored) {}
    }

    private static final class Fatal extends IOException { Fatal(String m) { super(m); } }
    private static final class Denied extends IOException { Denied() { super("HTTP 401/403"); } }
    private static final class Gone extends IOException { Gone() { super("cancelled"); } }
    private static final class Http extends IOException { final int code; Http(int c) { super("HTTP " + c); code = c; } }

    private static void loop() {
        lock(true);
        Jf jf = new Jf(app);
        try {
            while (true) {
                Entry e;
                synchronized (LOCK) {
                    e = idx.next(me());
                    if (e == null) { engine = null; break; }
                }
                cur = e;
                curBytes = 0;
                curTotal = -1;
                waiting = null;
                try {
                    step(jf, e);
                } catch (Gone g) {
                    if (e.file != null) new File(dir, DownloadLogic.partName(e.file)).delete();
                    wipe(e, true);
                } catch (Denied d) { // login refused (token expired): keep the queue, say so once, try again later
                    deniedAt = System.currentTimeMillis();
                    toast("Downloads pausiert: bitte neu anmelden");
                    cur = null;
                    break;
                } catch (Throwable t) {
                    synchronized (LOCK) { idx.remove(e.id); save(); }
                    if (e.file != null) new File(dir, DownloadLogic.partName(e.file)).delete();
                    wipe(e, true);
                    try { SmartDownloads.markFailed(app, e.id); } catch (Exception ignored) {}
                    toast("Download fehlgeschlagen: " + (e.title == null ? "" : e.title) + (t instanceof Fatal ? " (" + t.getMessage() + ")" : ""));
                }
                cur = null;
                fire();
            }
        } finally {
            synchronized (LOCK) { if (engine == Thread.currentThread()) engine = null; }
            cur = null;
            waiting = null;
            lock(false);
            DownloadService.stop(app);
            fire();
        }
    }

    private static void toast(String s) { MAIN.post(() -> Toast.makeText(app, s, Toast.LENGTH_LONG).show()); }

    private static boolean connected() {
        ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
        return ni != null && ni.isConnected();
    }

    private static boolean metered() {
        ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        return cm != null && cm.isActiveNetworkMetered();
    }

    /** `e`: the entry being loaded (null: extras). Automatic music never uses mobile data, whatever "Nur über WLAN" says. */
    private static boolean allowed(Entry e) {
        return DownloadLogic.mayRun(wifiOnly(app) || e != null && SmartDownloads.autoMusic(app, e.id), connected(), metered());
    }

    private static void check(Entry e) throws Gone { if (e.cancelled) throw new Gone(); }

    /** Blocks while the network policy forbids downloading (no connection, or mobile data with "nur WLAN"). */
    private static void waitForNetwork(Entry e) throws Gone {
        while (!allowed(e)) {
            check(e);
            if (metered() && SmartDownloads.autoMusic(app, e.id)) { // it would block what is queued behind it: out, it comes back later
                List<String> one = java.util.Collections.singletonList(e.id);
                SmartDownloads.manual(app, one); // forget the mark
                discard(app, one);
                throw new Gone();
            }
            lock(false);
            waiting = connected() ? "Warte auf WLAN" : "Warte auf Verbindung";
            notifyProgress(e, true);
            fire();
            try { Thread.sleep(5000); } catch (InterruptedException ie) { throw new Gone(); }
        }
        lock(true);
        waiting = null;
    }

    private static void step(Jf jf, Entry e) throws Exception {
        int errors = 0;
        JSONObject[] info = new JSONObject[1];
        while (true) {
            check(e);
            waitForNetwork(e);
            long before = partBytes(e);
            try {
                if (info[0] == null) info[0] = info(jf, e);
                transfer(jf, e, info[0]);
                return;
            } catch (Gone | Fatal | Denied g) {
                throw g;
            } catch (Http h) {
                if (h.code == 401 || h.code == 403) throw new Denied();
                if (h.code >= 300 && h.code < 500 && h.code != 408 && h.code != 429) throw new Fatal(h.getMessage()); // 3xx: redirects are off (token), so it can never work
                if (serverAway(jf, e)) continue;
                if (++errors >= 12) throw new Fatal(h.getMessage());
            } catch (IOException io) {
                if (partBytes(e) > before) errors = 0; // it got further: many small hiccups over a long film are no failure
                if (allowed(e)) {
                    if (serverAway(jf, e)) continue;
                    if (++errors >= 12) throw new Fatal("Netzwerkfehler");
                }
            }
            // the server is there but this item fails: waits grow to a minute, about 10 minutes in all
            try { Thread.sleep(allowed(e) ? Math.min(60_000L, 2000L * errors * errors) : 500); } catch (InterruptedException ie) { throw new Gone(); }
        }
    }

    /** Bytes on disk of a file that can go on where it stopped; 0 for a transcode (it always starts over). */
    private static long partBytes(Entry e) {
        return e.file == null || !e.isAudio() && e.quality != DownloadLogic.ORIGINAL ? 0 : new File(dir, DownloadLogic.partName(e.file)).length();
    }

    /** True = the server does not answer at all: said in the list, and after a pause the caller tries again. Queue and half files stay, however long it takes. */
    private static boolean serverAway(Jf jf, Entry e) throws Gone {
        try { jf.http("GET", "/System/Info/Public", null, 4000); return false; }
        catch (Exception ex) { if (!DownloadLogic.serverDown(ex instanceof IOException, ex.getMessage())) return false; }
        lock(false);
        waiting = "Warte auf den Server";
        notifyProgress(e, true);
        fire();
        for (int i = 0; i < 10; i++) {
            check(e);
            try { Thread.sleep(2000); } catch (InterruptedException ie) { throw new Gone(); }
        }
        return true;
    }

    private static JSONObject info(Jf jf, Entry e) throws Exception {
        try {
            JSONObject o = new JSONObject(jf.http("GET", "/Items/" + e.id + "?userId=" + jf.user(), null, 15000));
            if (!"Audio".equals(o.optString("Type"))) try { // skipping the intro works offline too
                jf.prefs.edit().putString("seg_" + e.id, jf.http("GET", "/MediaSegments/" + e.id, null, 8000)).apply();
            } catch (Exception ignored) {}
            return o;
        } catch (Exception ex) {
            String m = String.valueOf(ex.getMessage());
            if (m.startsWith("HTTP ")) { try { throw new Http(Integer.parseInt(m.substring(5).trim())); } catch (NumberFormatException nf) { /* fall through */ } }
            throw new IOException("info");
        }
    }

    static HttpURLConnection open(Jf jf, String path, long rangeFrom) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(Jf.base + path).openConnection();
        c.setInstanceFollowRedirects(false); // a redirect would carry the Authorization header to another host
        c.setConnectTimeout(8000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Authorization", jf.auth());
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Encoding", "identity");
        if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=" + rangeFrom + "-");
        return c;
    }

    private static void transfer(Jf jf, Entry e, JSONObject info) throws Exception {
        boolean audio = e.isAudio();
        JSONArray ms = info.optJSONArray("MediaSources");
        JSONObject src = ms != null && ms.length() > 0 ? ms.optJSONObject(0) : null;
        String msid = src == null ? null : src.optString("Id", null);
        boolean original = audio || e.quality == DownloadLogic.ORIGINAL;
        if (e.container == null || e.container.isEmpty()) e.container = src != null ? src.optString("Container", info.optString("Container", "")) : info.optString("Container", "");
        String ext = original ? DownloadLogic.ext(e.container, audio ? "mp3" : "mkv") : "mp4";
        String name = DownloadLogic.fileName(e.id, ext);
        if (name == null) throw new Fatal("ungültige Kennung");
        e.file = name;
        File part = new File(dir, DownloadLogic.partName(name)), fin = new File(dir, name);
        if (!original) part.delete(); // a transcode cannot continue: the server starts it from the beginning
        String[] paths = original
                ? new String[] {"/Items/" + e.id + "/Download", audio ? "/Audio/" + e.id + "/stream?static=true" : "/Videos/" + e.id + "/stream?static=true" + (msid == null ? "" : "&MediaSourceId=" + msid)}
                : new String[] {"/Videos/" + e.id + "/stream.mp4?" + DownloadLogic.transcodeQuery(e.quality, msid, jf.deviceId)};
        long est = original ? 0 : DownloadLogic.estimateBytes(e.quality, e.runMs);

        HttpURLConnection c = null;
        long have = part.isFile() ? part.length() : 0;
        int code = 0;
        for (int i = 0; i < paths.length; i++) {
            c = open(jf, paths[i], original ? have : 0);
            code = c.getResponseCode();
            if (code >= 300 && code != 416) {
                c.disconnect();
                c = null;
                if (i + 1 < paths.length && (code == 401 || code == 403 || code == 404 || code == 405)) continue;
                throw new Http(code);
            }
            break;
        }
        if (c == null) throw new Http(code);
        try {
            int mode = original ? DownloadLogic.resume(have, code, c.getHeaderField("Content-Range")) : DownloadLogic.RESUME_RESTART;
            if (code == 416 && mode == DownloadLogic.RESUME_RESTART) { // our .part is longer than the file: start over
                part.delete();
                have = 0;
                throw new IOException("restart");
            }
            if (mode == DownloadLogic.RESUME_RESTART) have = 0;
            long total = mode == DownloadLogic.RESUME_DONE ? have : DownloadLogic.totalSize(code, c.getHeaderField("Content-Range"), c.getContentLengthLong(), have);
            boolean estimate = total < 0 && est > 0;
            curTotal = total > 0 ? total : est;
            curEstimate = estimate;
            curBytes = have;
            long need = (total > 0 ? total - have : est) + 50L * 1024 * 1024;
            if (dir.getUsableSpace() < need) throw new Fatal("zu wenig Speicher");
            if (mode != DownloadLogic.RESUME_DONE) {
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part, mode == DownloadLogic.RESUME_APPEND)) {
                    byte[] buf = new byte[64 * 1024];
                    long last = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        check(e);
                        out.write(buf, 0, n);
                        curBytes += n;
                        long now = System.currentTimeMillis();
                        if (now - last > 800) {
                            last = now;
                            if (!allowed(e)) throw new IOException("paused");
                            notifyProgress(e, false);
                            fire();
                        }
                    }
                } catch (IOException io) {
                    if (io instanceof Gone) throw io;
                    if (dir.getUsableSpace() < 5L * 1024 * 1024) throw new Fatal("zu wenig Speicher");
                    throw io;
                }
                if (total > 0 && part.length() != total) throw new IOException("short");
                if (total <= 0 && !original && e.runMs > 0 && playLengthMs(part) < e.runMs * 95 / 100) throw new IOException("short"); // transcode cut off by the server: not done
            }
            if (part.length() == 0) throw new IOException("empty");
        } finally {
            c.disconnect();
        }
        check(e);
        fin.delete();
        if (!part.renameTo(fin)) throw new Fatal("Datei konnte nicht abgelegt werden");
        if (!audio) fetchSubtitles(jf, e, info, msid);
        fetchCover(jf, e);
        fetchExtras(jf, e);
        synchronized (LOCK) {
            if (e.cancelled || idx.get(e.id) != e) { fin.delete(); throw new Gone(); }
            e.done = true;
            e.size = fin.length() + subtitleBytes(e.id);
            e.date = System.currentTimeMillis();
            DONE.put(e.id, fin);
            save();
        }
    }

    /** Length of a video file in ms; Long.MAX_VALUE when it cannot be read (then it is not judged). */
    private static long playLengthMs(File f) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            long ms = d == null ? 0 : Long.parseLong(d);
            return ms <= 0 ? Long.MAX_VALUE : ms; // fragmented mp4 may report 0: unknown, not short
        } catch (Exception ex) { return Long.MAX_VALUE; } finally { try { r.release(); } catch (Exception ignored) {} }
    }

    private static long subtitleBytes(String id) {
        long n = 0;
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) if (DownloadLogic.subLang(id, f.getName()) != null) n += f.length();
        return n;
    }

    /** Subtitle of the wanted language as SRT next to the video (text subtitles only; failures do not matter). */
    private static void fetchSubtitles(Jf jf, Entry e, JSONObject info, String msid) {
        try {
            if (msid == null || "2".equals(String.valueOf(prefLong(app, "pref_subs", 0)))) return; // 2 = subtitles off
            JSONArray ms = info.optJSONArray("MediaSources");
            JSONArray st = ms.optJSONObject(0).optJSONArray("MediaStreams");
            String want = DownloadLogic.subLangWanted(String.valueOf(pref(app, "pref_sub_lang") == null ? "" : pref(app, "pref_sub_lang")), Locale.getDefault().getISO3Language());
            JSONObject pick = null;
            for (int pass = 0; pass < 2 && pick == null; pass++) {
                for (int i = 0; st != null && i < st.length(); i++) {
                    JSONObject s = st.optJSONObject(i);
                    if (s == null || !"Subtitle".equals(s.optString("Type")) || !s.optBoolean("IsTextSubtitleStream", false)) continue;
                    if (pass == 0 ? DownloadLogic.sameLang(s.optString("Language"), want) && !s.optBoolean("IsForced") : s.optBoolean("IsDefault")) { pick = s; break; }
                }
            }
            if (pick == null) return;
            String lang = pick.optString("Language", "");
            HttpURLConnection c = open(jf, "/Videos/" + e.id + "/" + msid + "/Subtitles/" + pick.optInt("Index") + "/Stream.srt", 0);
            try {
                if (c.getResponseCode() != 200) return;
                File tmp = new File(dir, e.id + ".sub.tmp"), out = new File(dir, DownloadLogic.subName(e.id, lang));
                long total = 0;
                try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0 && total < 5_000_000) { o.write(buf, 0, n); total += n; }
                }
                out.delete();
                if (total == 0 || !tmp.renameTo(out)) tmp.delete();
            } finally {
                c.disconnect();
            }
        } catch (Exception ignored) { /* the video plays without it */ }
    }

    private static void fetchCover(Jf jf, Entry e) {
        if (e.coverId == null || !DownloadLogic.safeId(e.coverId)) return;
        File f = new File(dir, "cover-" + e.coverId + ".jpg");
        if (f.isFile()) return;
        try {
            HttpURLConnection c = open(jf, "/Items/" + e.coverId + "/Images/Primary?maxHeight=480&quality=85", 0);
            try {
                if (c.getResponseCode() != 200) return;
                File tmp = new File(dir, e.coverId + ".cover.tmp");
                try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    long total = 0;
                    while ((n = in.read(buf)) > 0 && total < 3_000_000) { o.write(buf, 0, n); total += n; }
                }
                if (!tmp.renameTo(f)) tmp.delete();
            } finally {
                c.disconnect();
            }
        } catch (Exception ignored) { /* no cover offline: the list shows an empty tile */ }
    }

    // ------------------------------------------------------------------ extras: pictures, lyrics, word timing

    private static final java.util.concurrent.atomic.AtomicBoolean FILLING = new java.util.concurrent.atomic.AtomicBoolean();

    /** Fetches what a finished download lacks (images, lyrics, word timing) in the background: at the start and when the downloads page opens. */
    static void backfill(Context ctx) {
        if (!ready) init(ctx);
        if (!FILLING.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                Jf jf = new Jf(app);
                if (!jf.connected()) return;
                for (Entry e : done(app)) {
                    if (!allowed(null)) return;
                    for (String n : DownloadLogic.missing(DownloadLogic.extras(e, artistIds(e)), haveExtras())) {
                        synchronized (LOCK) { if (idx.get(e.id) != e) break; } // removed meanwhile
                        if (!allowed(null) || !fetchExtra(jf, n)) return; // false = network trouble: try again next time
                    }
                }
            } catch (Throwable ignored) {
            } finally { FILLING.set(false); }
        }, "ff-dl-fill");
        t.setDaemon(true);
        t.start();
    }

    private static Set<String> haveExtras() {
        Set<String> s = new HashSet<>();
        String[] fs = dir.list();
        if (fs != null) for (String n : fs) if (DownloadLogic.isExtra(n)) s.add(n);
        return s;
    }

    /** After a download: everything missing for this entry (a failure only costs that extra; the backfill retries). */
    private static void fetchExtras(Jf jf, Entry e) {
        try {
            for (String n : DownloadLogic.missing(DownloadLogic.extras(e, artistIds(e)), haveExtras())) if (!fetchExtra(jf, n)) return;
        } catch (Exception ignored) {}
    }

    /** One extra file. True = done or the server has none (a zero-byte file remembers that); false = network trouble. */
    private static boolean fetchExtra(Jf jf, String name) {
        File f = new File(dir, name);
        try {
            String[] p = DownloadLogic.imgParts(name);
            if (p != null) {
                String size = "Backdrop".equals(p[1]) ? "maxWidth=1280&quality=80" : "maxHeight=480&quality=85";
                HttpURLConnection c = open(jf, "/Items/" + p[0] + "/Images/" + p[1] + "?" + size, 0);
                try {
                    int code = c.getResponseCode();
                    if (code == 200) {
                        File tmp = new File(dir, name + ".tmp");
                        long total = 0;
                        try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
                            byte[] buf = new byte[16 * 1024];
                            int n;
                            while ((n = in.read(buf)) > 0 && total < 3_000_000) { o.write(buf, 0, n); total += n; }
                        }
                        if (total == 0 || total >= 3_000_000 || !tmp.renameTo(f)) { tmp.delete(); mark(f); }
                        return true;
                    }
                    if (code >= 400 && code < 500 && code != 408 && code != 429) { mark(f); return true; }
                    return false;
                } finally { c.disconnect(); }
            }
            String id = name.substring(4, name.length() - 5);
            if (name.startsWith("lyr-")) {
                try { Jf.write(f, jf.http("GET", "/Audio/" + id + "/Lyrics", null, 15000)); return true; }
                catch (Exception ex) { if (String.valueOf(ex.getMessage()).startsWith("HTTP 404")) { mark(f); return true; } return false; }
            }
            // word timing: only for a song that has lyrics (a zero-byte lyrics file = none); the status server answers without a token
            File lyr = new File(dir, DownloadLogic.lyrName(id));
            if (!lyr.exists()) return true;
            String url = wordsStatusUrl(jf);
            if (lyr.length() == 0 || url == null) { mark(f); return true; }
            try {
                String j = Lyrics.fetchWords(url, id);
                if (j == null) mark(f); else Jf.write(f, j);
                return true;
            } catch (java.io.IOException io) { return false; }
        } catch (Exception ex) {
            return false;
        }
    }

    private static void mark(File f) { try { f.createNewFile(); } catch (IOException ignored) {} }

    /** Same address the now-playing page uses for /words/<id>: the setting, else the server host on port 8095. */
    private static String wordsStatusUrl(Jf jf) {
        String s = jf.prefs.getString("statusUrl", "");
        if (!s.isEmpty()) return s;
        try {
            java.net.URI u = new java.net.URI(Jf.base);
            return u.getHost() == null ? null : "http://" + u.getHost() + ":8095/status.json";
        } catch (Exception e) { return null; }
    }

    /** Hands the notification the current numbers (at most once a second unless forced). */
    private static void notifyProgress(Entry e, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastTick < 1000) return;
        lastTick = now;
        int left, total;
        synchronized (LOCK) { left = idx.queued(me()).size(); total = idx.size(); }
        float f = DownloadLogic.fraction(curBytes, curTotal, curEstimate);
        DownloadService.progress(app, e.title == null ? "" : e.title, left, waiting, f);
    }
}
