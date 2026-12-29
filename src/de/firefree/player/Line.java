package de.firefree.player;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.Log;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * How much the line to the server carries: the bit-rate limit of "Automatisch" for TV and phone. Measured in growing steps with
 * /Playback/BitrateTest, once per server and network, usually a few seconds after the app started, so a film start finds it ready.
 */
final class Line {
    private Line() {}

    private static final long KEEP_MS = 3_600_000, KEEP_METERED_MS = 300_000;
    private static Probe cur;

    /** Measures ahead of time; not on a metered line, there only a film start is worth the data. */
    static void warm(Context c, Jf jf, boolean tv) {
        if (!metered(c)) probe(c, jf, tv);
    }

    /** Limit in bit/s, Long.MAX_VALUE = none. Waits at most waitMs for a running measurement, then takes what it has seen so far. Worker thread only. */
    static long limit(Context c, Jf jf, boolean tv, long waitMs) throws InterruptedException {
        Probe p = probe(c, jf, tv);
        if (!p.done.await(waitMs, TimeUnit.MILLISECONDS)) p.stop = true; // the film needs the line now
        return p.cap();
    }

    /** The line may have changed (reconnect): measure again next time. */
    static synchronized void reset() { cur = null; }

    static boolean metered(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm != null && cm.isActiveNetworkMetered();
        } catch (Exception e) { return false; }
    }

    /** Neither metered nor mobile data (a VPN over mobile data may not say that it is metered). */
    static boolean free(Context c) {
        if (metered(c)) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities n = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return n != null && !n.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
        } catch (Exception e) { return false; }
    }

    private static synchronized Probe probe(Context c, Jf jf, boolean tv) {
        Network n = null;
        try { n = ((ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetwork(); } catch (Exception ignored) {}
        String key = jf.server() + "|" + n;
        long now = android.os.SystemClock.elapsedRealtime();
        if (cur == null || !cur.key.equals(key) || cur.failed || now - cur.at > (metered(c) ? KEEP_METERED_MS : KEEP_MS)) {
            cur = new Probe(key, now, jf, tv);
            new Thread(cur, "ff-line").start();
        }
        return cur;
    }

    private static final class Probe implements Runnable {
        final String key;
        final long at;
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean stop, failed;
        private final Jf jf;
        private final boolean tv;
        private volatile boolean home; // same network as the server: no limit
        private volatile long best, bytes, from; // bit/s of the finished steps; the running step

        Probe(String key, long at, Jf jf, boolean tv) { this.key = key; this.at = at; this.jf = jf; this.tv = tv; }

        long cap() {
            if (home) return Long.MAX_VALUE;
            long b = best, ms = from == 0 ? 0 : android.os.SystemClock.elapsedRealtime() - from;
            if (ms >= 300 && bytes > 0) b = Math.max(b, bytes * 8000 / ms);
            return PlayerLogic.lineCap(b);
        }

        @Override public void run() {
            try {
                // shortcut: only the TV trusts the server's word that it stands in the same house; a phone often comes in through a VPN that looks local
                if (tv) try { home = new JSONObject(jf.http("GET", "/System/Endpoint", null, 3000)).optBoolean("IsInNetwork"); } catch (Exception ignored) {}
                for (int step = 0; !home && !stop && PlayerLogic.lineStep(step, best) > 0; step++) best = Math.max(best, step(PlayerLogic.lineStep(step, best)));
                Log.i(Playback.TAG, "line: " + (home ? "same network, no limit" : best / 1000 + " kbit/s"));
            } catch (Exception e) {
                Log.w(Playback.TAG, "line: " + e.getClass().getSimpleName());
            } finally {
                failed = !home && best == 0;
                from = 0;
                done.countDown();
            }
        }

        private long step(int size) throws Exception {
            HttpURLConnection c = (HttpURLConnection) new URL(jf.server() + "/Playback/BitrateTest?size=" + size).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(10_000);
            c.setRequestProperty("Authorization", jf.auth());
            c.setRequestProperty("Accept-Encoding", "identity");
            try {
                bytes = 0;
                from = android.os.SystemClock.elapsedRealtime();
                if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                byte[] b = new byte[32 << 10];
                try (InputStream in = c.getInputStream()) { for (int n; !stop && (n = in.read(b)) > 0; ) bytes += n; }
                return bytes * 8000 / Math.max(1, android.os.SystemClock.elapsedRealtime() - from);
            } finally { if (stop) c.disconnect(); }
        }
    }
}
