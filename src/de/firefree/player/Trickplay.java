package de.firefree.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import android.os.Handler;
import android.util.Log;
import android.util.LruCache;
import java.io.File;
import java.io.FileOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Scrub thumbnails from Jellyfin's trickplay tile sheets. A sheet (10 x 10 pictures, ~3200 x 1800 px) is never decoded whole:
 * only its JPEG bytes are kept (memory LRU by bytes, plus cacheDir/trick/<item>/ on disk, LRU 150 MB), and BitmapRegionDecoder
 * cuts out the one picture as RGB_565. prefetch() loads the sheets around a position first, then the rest, on a low-priority thread;
 * request() answers at once from the cache or, while the wanted sheet is still on its way, with the nearest picture that exists.
 */
final class Trickplay {
    interface Sink { void on(Bitmap b, long posMs); }

    private final Playback pb;
    private final String itemId, sourceId;
    private final Playback.Trick t;
    private final File dir, root; // null without a context: memory cache only
    private final int per, sheets, small; // small: 1/small of the server's picture size is kept
    private final Handler ui = new Handler(android.os.Looper.getMainLooper());
    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private final ExecutorService bg = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND + 4);
        r.run();
    }, "ff-trick-prefetch"));
    private final Object[] locks;
    private final boolean[] have; // sheet is in memory or on disk
    private final LinkedHashMap<Integer, byte[]> tiles = new LinkedHashMap<>(8, .75f, true);
    private long tileBytes;
    private final LruCache<Integer, Bitmap> thumbs = new LruCache<>(128);
    private BitmapRegionDecoder dec; // for decTile only (worker thread)
    private int decTile = -1;
    private volatile int want = -1, gen, nearSheet = -1;
    private volatile boolean closed;
    volatile boolean room = true; // false: prefetch() waits, the film needs the line (a wanted picture is still fetched at once)

    Trickplay(Playback pb, String itemId, String sourceId, Playback.Trick t) { this(null, pb, itemId, sourceId, t); }

    /** With a context the sheets are also kept on disk (and found again at the next start). */
    Trickplay(Context ctx, Playback pb, String itemId, String sourceId, Playback.Trick t) {
        this.pb = pb; this.itemId = itemId; this.sourceId = sourceId; this.t = t;
        per = t.tileW * t.tileH;
        small = ImgLogic.shrink(t.width);
        sheets = ImgLogic.sheets(t.count, t.tileW, t.tileH);
        locks = new Object[sheets]; have = new boolean[sheets];
        for (int i = 0; i < sheets; i++) locks[i] = new Object();
        root = ctx == null ? null : new File(ctx.getCacheDir(), "trick");
        dir = root == null ? null : new File(root, ImgLogic.safe(itemId));
    }

    /** One picture for a list, apart from the scrubbing: it neither replaces a wanted position nor is replaced by one. */
    void still(long posMs, Sink sink) {
        final int n = PlayerLogic.trickIndex(posMs, t.interval, t.count);
        if (n < 0 || closed) return;
        try {
            ex.execute(() -> {
                if (closed) return;
                Bitmap b = thumbs.get(n) != null ? thumbs.get(n) : decode(n, true);
                if (b != null) ui.post(() -> { if (!closed) sink.on(b, posMs); });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    /** Thumbnail for posMs, delivered on the UI thread (at once if it is cached). */
    void request(long posMs, Sink sink) {
        final int n = PlayerLogic.trickIndex(posMs, t.interval, t.count);
        if (n < 0 || closed) return;
        if (n / per != nearSheet) prefetch(posMs); // the position moved to another sheet: load around the new one
        Bitmap b = thumbs.get(n);
        if (b != null) { sink.on(b, posMs); return; }
        want = n;
        try {
            ex.execute(() -> {
                if (want != n || closed) return; // a newer position was asked for meanwhile
                Bitmap x = decode(n, false);
                if (x == null) { // sheet not here yet: show the closest picture we have, then wait for the sheet
                    int m = ImgLogic.nearestThumb(n, per, t.count, have.clone());
                    Bitmap y = m < 0 ? null : thumbs.get(m) != null ? thumbs.get(m) : decode(m, false);
                    if (y != null && want == n && !closed) ui.post(() -> { if (!closed && want == n) sink.on(y, posMs); });
                    x = decode(n, true);
                }
                if (x == null) return;
                final Bitmap z = x;
                ui.post(() -> { if (!closed && want == n) sink.on(z, posMs); });
            });
        } catch (RejectedExecutionException ignored) {}
    }

    /** Loads the sheets around posMs (nearest first, about 10 minutes either side without a pause), then the rest slowly. */
    void prefetch(long posMs) {
        final int n = PlayerLogic.trickIndex(posMs, t.interval, t.count);
        if (n < 0 || closed) return;
        final int g = ++gen, cur = n / per;
        nearSheet = cur;
        try {
            bg.execute(() -> {
                int near = ImgLogic.nearSheets(600_000, t.interval, per);
                for (int s : ImgLogic.sheetOrder(cur, sheets)) {
                    if (closed || g != gen) return; // a newer prefetch took over
                    if (!have[s] && local(s) == null) {
                        while (!room) { if (closed || g != gen) return; try { Thread.sleep(250); } catch (InterruptedException e) { return; } }
                        if (Math.abs(s - cur) > near) try { Thread.sleep(300); } catch (InterruptedException e) { return; }
                        try { sheet(s); } catch (Throwable e) { Log.w(PlayerActivity.TAG, "trickplay prefetch: " + e.getMessage()); }
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {}
    }

    /** Sheet bytes from memory or disk, null if neither has it (no network). */
    private byte[] local(int s) {
        synchronized (tiles) { byte[] b = tiles.get(s); if (b != null) return b; }
        if (dir == null) return null;
        File f = new File(dir, ImgLogic.sheetFile(sourceId, t.width / small, s));
        if (!f.isFile()) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = Jf.readAll(in);
            f.setLastModified(System.currentTimeMillis()); // LRU
            remember(s, b);
            return b;
        } catch (Throwable e) { return null; }
    }

    /** Sheet bytes, from the network if need be. One download per sheet at a time (prefetch and request wait for each other). */
    private byte[] sheet(int s) throws Exception {
        synchronized (locks[s]) {
            byte[] b = local(s);
            if (b != null) return b;
            b = shrink(pb.trickTile(itemId, sourceId, t.width, s));
            remember(s, b);
            store(s, b);
            return b;
        }
    }

    /** Some servers keep 1280 px pictures: sheets of 12800 px and 20 MB, seconds to cut one picture out of. Made small once, here. */
    private byte[] shrink(byte[] b) throws Exception {
        if (small == 1) return b;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        o.inSampleSize = small;
        Bitmap x = BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (x == null) throw new Exception("sheet not readable");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(1 << 20);
        x.compress(Bitmap.CompressFormat.JPEG, 82, out);
        x.recycle();
        return out.toByteArray();
    }

    /** Is any picture there yet? */
    boolean any() { for (boolean h : have) if (h) return true; return false; }

    private void remember(int s, byte[] b) {
        synchronized (tiles) {
            byte[] old = tiles.put(s, b);
            if (old != null) tileBytes -= old.length;
            tileBytes += b.length;
            for (java.util.Iterator<Map.Entry<Integer, byte[]>> it = tiles.entrySet().iterator(); it.hasNext() && tileBytes > ImgLogic.MEM_SHEETS && tiles.size() > 1; ) {
                Map.Entry<Integer, byte[]> e = it.next();
                if (e.getKey() == s) continue; // never the one just stored
                tileBytes -= e.getValue().length;
                it.remove();
            }
        }
        have[s] = true;
    }

    private void store(int s, byte[] b) {
        if (dir == null) return;
        try {
            dir.mkdirs();
            File f = new File(dir, ImgLogic.sheetFile(sourceId, t.width / small, s)), tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(b); }
            if (!tmp.renameTo(f)) tmp.delete();
            trim();
        } catch (Throwable e) { Log.w(PlayerActivity.TAG, "trickplay cache: " + e.getMessage()); }
    }

    /** Whole trickplay cache (all items) back under its cap, least recently used sheets first; empty item folders go. */
    private void trim() {
        File[] ds = root.listFiles();
        if (ds == null) return;
        java.util.ArrayList<File> all = new java.util.ArrayList<>();
        for (File d : ds) { File[] fs = d.listFiles(); if (fs != null) java.util.Collections.addAll(all, fs); else d.delete(); }
        long[] len = new long[all.size()], used = new long[all.size()];
        for (int i = 0; i < len.length; i++) { len[i] = all.get(i).length(); used[i] = all.get(i).lastModified(); }
        for (int i : ImgLogic.evict(len, used, ImgLogic.trickCap(root.getUsableSpace()))) {
            File f = all.get(i);
            f.delete();
            f.getParentFile().delete(); // only succeeds when empty
        }
    }

    private Bitmap decode(int n, boolean net) {
        Bitmap hit = thumbs.get(n);
        if (hit != null) return hit;
        int[] c = PlayerLogic.trickCell((long) n * t.interval, t.interval, t.count, t.tileW, t.tileH);
        if (c == null) return null;
        try {
            byte[] bytes = net ? sheet(c[0]) : local(c[0]);
            if (bytes == null) return null;
            if (decTile != c[0] || dec == null) {
                if (dec != null) dec.recycle();
                dec = null;
                dec = BitmapRegionDecoder.newInstance(bytes, 0, bytes.length, false);
                decTile = c[0];
            }
            float w = (float) t.width / small, h = (float) t.height / small;
            Rect r = new Rect((int) Math.ceil(c[1] * w), (int) Math.ceil(c[2] * h), (int) (c[1] * w + w), (int) (c[2] * h + h));
            r.intersect(0, 0, dec.getWidth(), dec.getHeight());
            if (r.isEmpty()) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap x = dec.decodeRegion(r, o);
            if (x != null) thumbs.put(n, x);
            return x;
        } catch (Throwable e) {
            Log.w(PlayerActivity.TAG, "trickplay: " + e.getMessage());
            return null;
        }
    }

    void close() {
        closed = true;
        ex.shutdownNow();
        bg.shutdownNow();
        thumbs.evictAll();
        synchronized (tiles) { tiles.clear(); tileBytes = 0; }
        // the decoder is released by the worker thread's garbage; recycling it here could race a running decode
    }
}
