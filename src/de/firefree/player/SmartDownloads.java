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

    /** Brings every series with a setting up to date, in the background. */
    static void sync(Context ctx, boolean force) {
        final Context c = ctx.getApplicationContext();
        long now = SystemClock.elapsedRealtime();
        if (!force && last != 0 && now - last < 60_000) return;
        last = now;
        IO.execute(() -> {
            try { run(c); } catch (Exception ignored) { /* no server / no login: next time */ }
        });
    }

    private static void run(Context c) throws Exception {
        SharedPreferences sp = prefs(c);
        List<String> series = new ArrayList<>();
        for (String k : sp.getAll().keySet()) if (k.startsWith("n:")) series.add(k.substring(2));
        if (series.isEmpty()) return;
        Downloads.init(c);
        Jf jf = new Jf(c);
        if (jf.user().isEmpty()) return;
        Set<String> auto = new HashSet<>(sp.getStringSet("auto", new HashSet<>()));
        auto.removeIf(id -> Downloads.entry(c, id) == null); // deleted by hand: no longer ours
        Set<String> failed = new HashSet<>(sp.getStringSet("failed", new HashSet<>()));
        long now = System.currentTimeMillis();
        try {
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
            List<List<String>> plan = DownloadLogic.smartPlan(order, played, count(c, sid), deleteWatched(c, sid), have, auto);
            List<String> go = new ArrayList<>();
            for (String id : plan.get(0)) if (!DownloadLogic.failedRecently(failed, id, now)) { entries.add(byId.get(id)); go.add(id); }
            if (!entries.isEmpty()) { Downloads.enqueue(c, entries); auto.addAll(go); }
            if (!plan.get(1).isEmpty()) { Downloads.remove(c, plan.get(1)); auto.removeAll(plan.get(1)); }
            } catch (Exception oneSeries) { /* this series next time; the others go on */ }
        }
        } finally { sp.edit().putStringSet("auto", auto).apply(); } // what was queued is recorded even if a later series failed
    }
}
