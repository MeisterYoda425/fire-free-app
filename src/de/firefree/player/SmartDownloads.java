package de.firefree.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Automatisch laden" per series (phone): keeps the next N unwatched episodes downloaded and, if wished, deletes watched ones that this
 * feature downloaded (never anything the user downloaded by hand). The rules are DownloadLogic.smartPlan; the downloads go through the
 * normal queue, so "Nur über WLAN" applies as everywhere. Runs on app start, when a series page opens and when the downloads page opens
 * (at most once a minute unless forced; also when a series page comes back after playback). Settings in the "smartdl" preferences.
 */
final class SmartDownloads {
    private SmartDownloads() {}

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-smartdl"); t.setDaemon(true); return t; });
    private static long last;

    /** A download of an auto episode failed (404, no space, server errors): leave it alone for 24 h instead of queueing it every minute. */
    static void markFailed(Context c, String id) {
        SharedPreferences sp = prefs(c);
        long now = System.currentTimeMillis();
        Set<String> f = new HashSet<>();
        for (String x : sp.getStringSet("failed", new HashSet<>())) { int k = x.lastIndexOf('|'); if (k > 0 && !x.substring(0, k).equals(id)) { try { if (now - Long.parseLong(x.substring(k + 1)) < DownloadLogic.RETRY_AFTER_MS) f.add(x); } catch (NumberFormatException ignored) {} } }
        f.add(id + "|" + now);
        sp.edit().putStringSet("failed", f).apply();
        manual(c, java.util.Collections.singletonList(id)); // no longer queued by us; "failed" keeps it away, not "removed by hand"
    }

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("smartdl", Context.MODE_PRIVATE); }

    /** 0 = off, else the number of episodes to keep ready (DownloadLogic.SMART_N). */
    static int count(Context c, String seriesId) { return prefs(c).getInt("n:" + seriesId, 0); }

    static boolean deleteWatched(Context c, String seriesId) { return prefs(c).getBoolean("d:" + seriesId, false); }

    static void set(Context c, String seriesId, int n, boolean del) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (n == 0 && !del) e.remove("n:" + seriesId).remove("d:" + seriesId); else e.putInt("n:" + seriesId, n).putBoolean("d:" + seriesId, del);
        e.apply();
        sync(c, true);
    }

    /** "Aus", "Nächste 3 Folgen" (+ ", Gesehene löschen") for the row on the series page. */
    static String label(Context c, String seriesId) {
        int n = count(c, seriesId);
        boolean d = deleteWatched(c, seriesId);
        if (n == 0 && !d) return "Aus";
        return (n == 0 ? "" : "Nächste " + n + " Folgen") + (d ? (n == 0 ? "" : ", ") + "Gesehene löschen" : "");
    }

    // ---- automatic music and tidying up (phone)

    static boolean music(Context c) { return prefs(c).getBoolean("music", true); }

    static int musicGb(Context c) { return prefs(c).getInt("musicGb", 2); }

    static void setMusic(Context c, boolean on, int gb) {
        prefs(c).edit().putBoolean("music", on).putInt("musicGb", gb).apply();
        sync(c, true);
    }

    static boolean autoMusic(Context c, String id) { return prefs(c).getStringSet("musicAuto", new HashSet<>()).contains(id); }

    /** Every change of the marks (auto, musicAuto, dropped) and every automatic delete. Never held during a network call. */
    static final Object SETS = new Object();

    private static Set<String> marks(Context c, String key) { return new HashSet<>(prefs(c).getStringSet(key, new HashSet<>())); }

    private static void mark(Context c, String key, java.util.Collection<String> add, java.util.Collection<String> remove) {
        synchronized (SETS) { prefs(c).edit().putStringSet(key, TasteLogic.marks(marks(c, key), add, remove)).commit(); }
    }

    /** The user asked for these by hand: from now on they are theirs and are never removed automatically. */
    static void manual(Context c, java.util.Collection<String> ids) {
        synchronized (SETS) {
            Set<String> none = new HashSet<>();
            mark(c, "auto", none, ids);
            mark(c, "musicAuto", none, ids);
        }
    }

    /** One of these was loaded automatically and may be tidied away again. */
    static boolean anyAuto(Context c, java.util.Collection<String> ids) {
        Set<String> m = marks(c, "auto");
        m.addAll(marks(c, "musicAuto"));
        return !java.util.Collections.disjoint(m, ids);
    }

    /** Removed by hand (or cleaned up): music is not loaded again for a month. */
    static void removed(Context c, java.util.Collection<String> ids) {
        synchronized (SETS) {
            manual(c, ids);
            drop(c, ids);
        }
    }

    private static void drop(Context c, java.util.Collection<String> ids) {
        long today = Taste.today();
        List<String> add = new ArrayList<>(), old = new ArrayList<>();
        for (String id : ids) add.add(id + "|" + today);
        synchronized (SETS) {
            for (String x : marks(c, "dropped")) if (!recent(x, today)) old.add(x);
            mark(c, "dropped", add, old);
        }
    }

    private static boolean recent(String dropped, long today) {
        try { return today - Long.parseLong(dropped.substring(dropped.lastIndexOf('|') + 1)) < TasteLogic.IDLE_DAYS; }
        catch (NumberFormatException e) { return false; }
    }

    private static Set<String> dropped(Context c) {
        Set<String> r = new HashSet<>();
        long today = Taste.today();
        for (String x : marks(c, "dropped")) if (x.lastIndexOf('|') > 0 && recent(x, today)) r.add(x.substring(0, x.lastIndexOf('|')));
        return r;
    }

    /** Marks of things that are not in the index any more. */
    private static void forgetMissing(Context c) {
        synchronized (SETS) {
            for (String key : new String[] {"auto", "musicAuto"}) {
                List<String> gone = new ArrayList<>();
                for (String id : marks(c, key)) if (Downloads.entry(c, id) == null) gone.add(id);
                if (!gone.isEmpty()) mark(c, key, new HashSet<>(), gone);
            }
        }
    }

    /** What plays, is coming up, or is saved to be restored; null = the saved queue cannot be read, so nothing may be deleted. */
    private static Set<String> queued(Context c) {
        Set<String> q = new HashSet<>();
        AudioPlayer ap = AudioPlayer.peek();
        if (ap != null && ap.current() != null) { q.add(ap.current().id()); for (AudioPlayer.Track t : ap.upcoming()) q.add(t.id()); }
        java.io.File f = new java.io.File(c.getFilesDir(), "queue.json"); // AudioPlayer.QFILE
        if (f.exists()) try {
            org.json.JSONArray a = new org.json.JSONObject(Jf.read(f)).optJSONArray("t");
            for (int i = 0; a != null && i < a.length(); i++) q.add(a.getJSONObject(i).optString("Id"));
        } catch (Exception e) { return null; }
        return q;
    }

    /** Deletes what of `drop` is still deletable now; marks and queue are read again here, under the lock. Returns what went. */
    private static List<String> delete(Context c, List<String> drop, String user) {
        synchronized (SETS) {
            Set<String> queued = queued(c);
            if (queued == null) return new ArrayList<>();
            Set<String> marked = marks(c, "auto");
            marked.addAll(marks(c, "musicAuto"));
            java.util.Map<String, String> owner = new java.util.HashMap<>();
            for (String id : drop) { DownloadLogic.Entry e = Downloads.entry(c, id); if (e != null) owner.put(id, e.userId); }
            List<String> gone = TasteLogic.deletable(drop, marked, queued, owner, user);
            if (gone.isEmpty()) return gone;
            manual(c, gone); // unmarked
            Downloads.discard(c, gone);
            return gone;
        }
    }

    private static long day(long millis) { return Math.floorDiv(millis + java.util.TimeZone.getDefault().getOffset(millis), 86_400_000L); }

    /** Cleans up when space is short (or the music is over its limit), then loads often heard songs and albums over Wi-Fi. */
    private static void tidyAndLoad(Context c, boolean force) throws Exception {
        if (PhoneActivity.isTv(c)) return;
        SharedPreferences sp = prefs(c);
        Downloads.init(c);
        Jf jf = new Jf(c);
        if (jf.user().isEmpty()) return;
        java.io.File dir = c.getExternalFilesDir("offline");
        if (dir == null || Downloads.broken()) return;
        forgetMissing(c);
        Set<String> auto = marks(c, "auto"), mine = marks(c, "musicAuto"), all = new HashSet<>(auto);
        all.addAll(mine);
        all.removeIf(id -> !DownloadLogic.safeId(id));

        java.util.Map<String, org.json.JSONObject> server = new java.util.HashMap<>();
        List<String> ids = new ArrayList<>(all);
        for (int i = 0; i < ids.size(); i += 80) {
            try {
                for (Jf.Item it : Jf.parse(jf.http("GET", "/Items?userId=" + jf.user() + "&Ids=" + String.join(",", ids.subList(i, Math.min(ids.size(), i + 80))), null, 20_000)))
                    server.put(it.id, new org.json.JSONObject().put("played", it.isPlayed));
            } catch (Exception offline) { break; } // without the server nothing counts as watched
        }
        long today = Taste.today();
        List<TasteLogic.Stored> stored = new ArrayList<>();
        long ownBytes = 0;
        for (String id : all) {
            DownloadLogic.Entry e = Downloads.entry(c, id);
            if (e == null || !e.done || TasteLogic.foreign(e.userId, jf.user())) continue;
            if (mine.contains(id)) ownBytes += e.size;
            org.json.JSONObject s = server.get(id);
            boolean audio = e.isAudio(), watched = TasteLogic.watchedGoes(audio, s != null && s.optBoolean("played"), e.seriesId != null && deleteWatched(c, e.seriesId));
            // a film or episode only goes once it is watched; music also when it was not heard for a month
            stored.add(new TasteLogic.Stored(id, e.size, audio ? Math.max(day(e.date), Taste.last(jf, id)) : today, watched));
        }
        long free = dir.getUsableSpace(), over = ownBytes - musicGb(c) * TasteLogic.GB;
        List<String> drop = new ArrayList<>(TasteLogic.cleanup(stored, all, free, 0, today));
        if (over > 0) for (String id : TasteLogic.cleanup(stored, mine, Long.MAX_VALUE, over, today)) if (!drop.contains(id)) drop.add(id);
        if (!drop.isEmpty()) {
            List<String> gone = delete(c, drop, jf.user()), music = new ArrayList<>(gone);
            music.retainAll(mine);
            drop(c, music);
            for (TasteLogic.Stored s : stored) if (gone.contains(s.id)) free += s.size;
        }
        mine = marks(c, "musicAuto");
        long musicBytes = 0; // of every account: the limit is the phone's
        for (String id : mine) { DownloadLogic.Entry e = Downloads.entry(c, id); if (e != null && e.done) musicBytes += e.size; }

        android.net.ConnectivityManager cm = (android.net.ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (!music(c) || cm == null || cm.getActiveNetworkInfo() == null || !cm.getActiveNetworkInfo().isConnected() || cm.isActiveNetworkMetered()) return;
        long now = System.currentTimeMillis();
        if (!force && now - sp.getLong("musicAt", 0) < 6 * 3_600_000L) return;

        MusicApi api = new MusicApi(jf);
        List<org.json.JSONObject> often = Taste.songs(api, jf, "&Filters=IsPlayed&SortBy=PlayCount&SortOrder=Descending&Limit=200");
        often.removeIf(o -> o.optJSONObject("UserData") == null || o.optJSONObject("UserData").optInt("PlayCount") < 3);
        often = Taste.full(api, jf, often); // with the file size
        java.util.Map<String, Integer> albums = new java.util.LinkedHashMap<>();
        for (org.json.JSONObject o : often) if (!o.optString("AlbumId").isEmpty()) albums.merge(o.optString("AlbumId"), 1, Integer::sum);
        List<org.json.JSONObject> wanted = new ArrayList<>(often);
        int whole = 0;
        for (java.util.Map.Entry<String, Integer> al : albums.entrySet()) if (al.getValue() >= 4 && whole++ < 5) wanted.addAll(api.albumTracks(al.getKey()));

        Set<String> skip = dropped(c), failed = marks(c, "failed");
        java.util.Map<String, org.json.JSONObject> byId = new java.util.LinkedHashMap<>();
        List<TasteLogic.Stored> want = new ArrayList<>();
        for (org.json.JSONObject o : wanted) {
            String id = o.optString("Id");
            org.json.JSONArray ms = o.optJSONArray("MediaSources");
            long size = ms == null || ms.length() == 0 ? 0 : ms.optJSONObject(0).optLong("Size");
            if (!DownloadLogic.safeId(id) || skip.contains(id) || DownloadLogic.failedRecently(failed, id, now) || byId.put(id, o) != null) continue;
            want.add(new TasteLogic.Stored(id, size, today, false));
        }
        Set<String> have = new HashSet<>();
        for (String id : byId.keySet()) if (Downloads.entry(c, id) != null) have.add(id); // already there or queued: not ours to claim
        for (String id : mine) { DownloadLogic.Entry e = Downloads.entry(c, id); org.json.JSONObject o = byId.get(id); // queued ones count against the limit too
            if (e != null && !e.done && o != null && o.optJSONArray("MediaSources") != null) musicBytes += o.optJSONArray("MediaSources").optJSONObject(0).optLong("Size"); }
        List<String> go = TasteLogic.musicPlan(want, have, musicBytes, musicGb(c) * TasteLogic.GB, free);
        List<DownloadLogic.Entry> entries = new ArrayList<>();
        for (String id : go) entries.add(Downloads.of(AudioPlayer.Track.of(byId.get(id))));
        synchronized (SETS) { // the user may have removed or loaded some of them while the server was asked
            Set<String> no = dropped(c);
            entries.removeIf(e -> no.contains(e.id) || Downloads.entry(c, e.id) != null);
            if (!entries.isEmpty() && music(c)) {
                List<String> add = new ArrayList<>();
                for (DownloadLogic.Entry e : entries) add.add(e.id);
                mark(c, "musicAuto", add, new HashSet<>()); // marked before it is queued: the worker looks at the mark
                Downloads.enqueue(c, entries);
            }
        }
        sp.edit().putLong("musicAt", now).apply();
    }

    /** Brings every series with a setting up to date, then tidies up and loads music, in the background. */
    static void sync(Context ctx, boolean force) {
        final Context c = ctx.getApplicationContext();
        long now = SystemClock.elapsedRealtime();
        if (!force && last != 0 && now - last < 60_000) return;
        last = now;
        IO.execute(() -> {
            try { run(c); } catch (Exception ignored) { /* no server / no login: next time */ }
            try { tidyAndLoad(c, force); } catch (Exception ignored) {}
        });
    }

    private static void run(Context c) throws Exception {
        SharedPreferences sp = prefs(c);
        List<String> series = new ArrayList<>();
        for (String k : sp.getAll().keySet()) if (k.startsWith("n:")) series.add(k.substring(2));
        if (series.isEmpty()) return;
        Downloads.init(c);
        Jf jf = new Jf(c);
        if (jf.user().isEmpty() || Downloads.broken()) return;
        forgetMissing(c);
        Set<String> failed = marks(c, "failed");
        long now = System.currentTimeMillis();
        for (String sid : series) {
            if (!DownloadLogic.safeId(sid)) continue;
            try {
            List<Jf.Item> eps = Jf.parse(jf.http("GET", "/Shows/" + sid + "/Episodes?userId=" + jf.user() + "&IsMissing=false" + Jf.FIELDS, null, 20_000));
            List<String> order = new ArrayList<>();
            Set<String> played = new HashSet<>(), have = new HashSet<>();
            List<DownloadLogic.Entry> entries = new ArrayList<>();
            java.util.Map<String, DownloadLogic.Entry> byId = new java.util.HashMap<>();
            for (Jf.Item it : eps) {
                if (it.season == 0 || !DownloadLogic.safeId(it.id)) continue; // specials are not "next"
                order.add(it.id);
                if (it.isPlayed) played.add(it.id);
                if (Downloads.entry(c, it.id) != null) have.add(it.id);
                byId.put(it.id, Downloads.of(it));
            }
            List<List<String>> plan = DownloadLogic.smartPlan(order, played, count(c, sid), deleteWatched(c, sid), have, marks(c, "auto"));
            for (String id : plan.get(0)) if (!DownloadLogic.failedRecently(failed, id, now)) entries.add(byId.get(id));
            synchronized (SETS) {
                entries.removeIf(e -> Downloads.entry(c, e.id) != null); // loaded by hand meanwhile: not ours
                if (!entries.isEmpty()) {
                    List<String> add = new ArrayList<>();
                    for (DownloadLogic.Entry e : entries) add.add(e.id);
                    mark(c, "auto", add, new HashSet<>());
                    Downloads.enqueue(c, entries);
                }
            }
            if (!plan.get(1).isEmpty()) delete(c, plan.get(1), jf.user());
            } catch (Exception oneSeries) { /* this series next time; the others go on */ }
        }
    }
}
