package de.firefree.player;

import android.content.Context;
import android.util.Log;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.CacheWriter;
import androidx.media3.datasource.cache.ContentMetadata;
import androidx.media3.datasource.cache.NoOpCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.Callable;

/**
 * The next episode, made ready while the running one ends: item info, PlaybackInfo and the first seconds of the file (plus its end,
 * where the index of an MKV or MP4 may lie). On disk, not in memory: the TV has little. One title at a time.
 */
final class Ahead {
    private static final long TAIL = 2 << 20;
    private static SimpleCache cache; // only one instance per folder is allowed

    final String id;
    final int quality, rating;
    volatile Playback.Info info;
    volatile Playback.Plan plan; // only set for direct play
    volatile int[] pick; // default tracks the plan was asked for with
    private volatile boolean gone, stop, busy, done;
    private volatile CacheWriter writer;

    Ahead(String id, int quality) { this.id = id; this.quality = quality; rating = RatingFilter.max; }

    boolean fits(String id, int quality) { return this.id.equals(id) && this.quality == quality && rating == RatingFilter.max; }

    /** Goes on where it stopped; nothing to do if it runs or is finished. `open` fills info and plan (network). */
    void go(Context c, String auth, Callable<Void> open) {
        if (busy || done || gone) return;
        busy = true;
        stop = false;
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            try {
                if (info == null) open.call();
                Playback.Plan p = plan;
                if (p != null && !stop) fill(c.getApplicationContext(), auth, p);
                if (!stop) { done = true; Log.i(Playback.TAG, "next one ready" + (p == null ? " (info only)" : "")); }
            } catch (Exception e) {
                if (!stop) { done = true; Log.i(Playback.TAG, "next one not ready: " + e.getClass().getSimpleName()); } // the normal start follows; no second try
            } finally { busy = false; }
        }, "ff-ahead").start();
    }

    /** The running film needs the line: what is there stays, go() continues later. */
    void pause() {
        if (!busy) return;
        stop = true;
        CacheWriter w = writer;
        if (w != null) w.cancel();
    }

    void close() { gone = true; pause(); }

    private static synchronized SimpleCache cache(Context c) {
        if (cache == null) cache = new SimpleCache(new File(c.getCacheDir(), "next"), new NoOpCacheEvictor(), new StandaloneDatabaseProvider(c));
        return cache;
    }

    /** Reads the prepared parts from disk and everything else from the server; never writes. */
    static DataSource.Factory source(Context c, DataSource.Factory http) {
        return new CacheDataSource.Factory().setCache(cache(c.getApplicationContext())).setUpstreamDataSourceFactory(http).setCacheWriteDataSinkFactory(null)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }

    private void fill(Context c, String auth, Playback.Plan p) throws Exception {
        if (c.getCacheDir().getUsableSpace() < 200L << 20) return;
        SimpleCache k = cache(c);
        for (String old : new ArrayList<>(k.getKeys())) if (!old.equals(p.url)) k.removeResource(old);
        CacheDataSource.Factory f = new CacheDataSource.Factory().setCache(k).setUpstreamDataSourceFactory(VideoEngine.Exo.http(auth));
        p.ahead = true;
        long head = PlayerLogic.aheadBytes(p.bitrate);
        // open-ended on purpose: only then the cache learns the real length, without it the player would ask for bytes behind the end
        if (k.getCachedBytes(p.url, 0, head) < head) write(f, new DataSpec.Builder().setUri(p.url).build(), head);
        long len = ContentMetadata.getContentLength(k.getContentMetadata(p.url));
        if (!stop && len > head + TAIL) write(f, new DataSpec.Builder().setUri(p.url).setPosition(len - TAIL).setLength(TAIL).build(), Long.MAX_VALUE);
    }

    private void write(CacheDataSource.Factory f, DataSpec spec, long max) throws Exception {
        final boolean[] full = {false};
        final CacheWriter[] w = {null};
        w[0] = new CacheWriter(f.createDataSourceForDownloading(), spec, null, (len, cached, fresh) -> { if (cached >= max) { full[0] = true; w[0].cancel(); } });
        writer = w[0];
        try { if (!stop) w[0].cache(); }
        catch (java.io.InterruptedIOException e) { if (!full[0]) throw e; }
        finally { writer = null; }
    }
}
