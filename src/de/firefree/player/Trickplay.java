package de.firefree.player;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import android.os.Handler;
import android.util.Log;
import android.util.LruCache;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Scrub thumbnails from Jellyfin's trickplay tile sheets. A sheet (10 x 10 pictures, ~3200 x 1800 px) is never decoded whole:
 * only its JPEG bytes are kept (4 sheets, LRU), and BitmapRegionDecoder cuts out the one picture as RGB_565. One worker thread;
 * the newest request wins (older ones are skipped when their turn comes). Everything stays out of Img.MEM.
 */
final class Trickplay {
    interface Sink { void on(Bitmap b, long posMs); }

    private final Playback pb;
    private final String itemId, sourceId;
    private final Playback.Trick t;
    private final Handler ui = new Handler();
    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private final Map<Integer, byte[]> tiles = new LinkedHashMap<Integer, byte[]>(8, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Integer, byte[]> e) { return size() > 4; }
    };
    private final LruCache<Integer, Bitmap> thumbs = new LruCache<>(16);
    private BitmapRegionDecoder dec; // for decTile only (worker thread)
    private int decTile = -1;
    private volatile int want = -1;
    private volatile boolean closed;

    Trickplay(Playback pb, String itemId, String sourceId, Playback.Trick t) {
        this.pb = pb; this.itemId = itemId; this.sourceId = sourceId; this.t = t;
    }

    /** Thumbnail for posMs, delivered on the UI thread (at once if it is cached). */
    void request(long posMs, Sink sink) {
        final int n = PlayerLogic.trickIndex(posMs, t.interval, t.count);
        if (n < 0 || closed) return;
        Bitmap b = thumbs.get(n);
        if (b != null) { sink.on(b, posMs); return; }
        want = n;
        try {
            ex.execute(() -> {
                if (want != n || closed) return; // a newer position was asked for meanwhile
                Bitmap x = decode(n);
                if (x == null) return;
                thumbs.put(n, x);
                ui.post(() -> { if (!closed && want == n) sink.on(x, posMs); });
            });
        } catch (RejectedExecutionException ignored) {}
    }

    private Bitmap decode(int n) {
        int[] c = PlayerLogic.trickCell((long) n * t.interval, t.interval, t.count, t.tileW, t.tileH);
        if (c == null) return null;
        try {
            byte[] bytes;
            synchronized (tiles) { bytes = tiles.get(c[0]); }
            if (bytes == null) {
                bytes = pb.trickTile(itemId, sourceId, t.width, c[0]);
                synchronized (tiles) { tiles.put(c[0], bytes); }
            }
            if (decTile != c[0] || dec == null) {
                if (dec != null) dec.recycle();
                dec = BitmapRegionDecoder.newInstance(bytes, 0, bytes.length, false);
                decTile = c[0];
            }
            int w = t.width, h = t.height;
            Rect r = new Rect(c[1] * w, c[2] * h, c[1] * w + w, c[2] * h + h);
            r.intersect(0, 0, dec.getWidth(), dec.getHeight());
            if (r.isEmpty()) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return dec.decodeRegion(r, o);
        } catch (Throwable e) {
            Log.w(PlayerActivity.TAG, "trickplay: " + e.getMessage());
            return null;
        }
    }

    void close() {
        closed = true;
        ex.shutdownNow();
        thumbs.evictAll();
        synchronized (tiles) { tiles.clear(); }
        // the decoder is released by the worker thread's garbage; recycling it here could race a running decode
    }
}
