package de.firefree.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Image loader: memory LRU + disk cache, RGB_565 decode (cards), 8 LIFO worker threads. */
final class Img {
    static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(Trim.cap(Runtime.getRuntime().maxMemory())) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    // Background priority: decoding must never steal CPU from the UI thread's animations.
    // LIFO queue: the rows the user stopped on (queued last) load first, rows scrolled past are dropped by `wanted`.
    static final ExecutorService POOL = new java.util.concurrent.ThreadPoolExecutor(8, 8, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.LinkedBlockingDeque<Runnable>() {
                @Override public boolean offer(Runnable r) { return offerFirst(r); }
            }, r -> new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                r.run();
            }));
    /** At most half the cores decode at once: eight together held up the first frames of a tab on the Fire TV (a frame of 125 to 270 ms). */
    private static final java.util.concurrent.Semaphore DECODE = new java.util.concurrent.Semaphore(Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
    private static Bitmap decode(String path, byte[] data, BitmapFactory.Options o) {
        DECODE.acquireUninterruptibly();
        try { return path != null ? BitmapFactory.decodeFile(path, o) : BitmapFactory.decodeByteArray(data, 0, data.length, o); } finally { DECODE.release(); }
    }

    static final ExecutorService PREVIEW = Executors.newSingleThreadExecutor(r -> new Thread(r, "ff-preview")); // BlurHash previews never wait behind downloads
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final long MAX_DISK_BYTES = 300L << 20; // LRU by size; every hit touches the file's lastModified

    static final int TRIM_EVERY = 50;
    static final java.util.concurrent.atomic.AtomicInteger downloads = new java.util.concurrent.atomic.AtomicInteger();

    static volatile boolean hidden; // nobody looks (Trim): nothing is cached in memory, nothing prefetched

    interface Done { void on(Bitmap b); }

    /**
     * Hero backdrop for the start page (w x h, not full screen): cropped to the content (no black bars), with a soft left fade for the text
     * column, a bottom fade into the black page and a light shade under the header, all baked into one bitmap. Bright art gets more of it;
     * dots = the page dots lie on the right, above the bottom fade.
     */
    /** The big picture goes to the GPU here, off the main thread, not in the first frame of its fade. */
    static Bitmap toGpu(Bitmap b) {
        Bitmap hw = android.os.Build.VERSION.SDK_INT >= 28 ? b.copy(Bitmap.Config.HARDWARE, false) : null;
        if (hw == null) b.prepareToDraw();
        return hw == null ? b : hw;
    }

    static Bitmap heroScrim(Bitmap src, int w, int h, boolean dots) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        android.graphics.Rect r = content(src);
        float s = Math.max(w / (float) r.width(), h / (float) r.height());
        float dw = r.width() * s, dh = r.height() * s;
        float top = (h - dh) * .28f; // object-position 50% 28% like the preview
        c.drawBitmap(src, r, new android.graphics.RectF((w - dw) / 2, top, (w + dw) / 2, top + dh),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        // how bright is the picture where the text sits (left half, lower 60 %)? bright art gets a darker scrim
        float t = bright(out, 0f, .4f, .5f, .95f); // 0 = preview values, 1 = strongest
        float tTop = bright(out, .5f, 0f, 1f, .14f), tDots = dots ? bright(out, .82f, .66f, .97f, .78f) : 0f;
        android.graphics.Paint g = new android.graphics.Paint();
        g.setDither(true);
        // left fade (preview: .55 -> .18 at 30 % -> 0 at 52 %), pushed toward .88 / .70 / .40 / 0 at 70 % on bright art
        g.setShader(new android.graphics.LinearGradient(0, 0, w, 0,
                new int[] {black(lerp(.55f, .88f, t)), black(lerp(.18f, .70f, t)), black(lerp(.0f, .38f, t)), 0x00000000},
                new float[] {0f, .30f, .52f, lerp(.53f, .72f, t)}, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, g);
        // bottom fade into the black page (preview: black -> .55 at 12 % -> 0 at 32 % of the height)
        g.setShader(new android.graphics.LinearGradient(0, h, 0, h * (1f - lerp(.32f, .40f, t)),
                new int[] {0xFF000000, black(lerp(.55f, .70f, t)), 0x00000000},
                new float[] {0f, .12f / lerp(.32f, .40f, t), 1f}, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0, h * (1f - lerp(.32f, .40f, t)), w, h, g);
        float th = h * .16f;
        g.setShader(new android.graphics.LinearGradient(0, 0, 0, th, TOP_SHADE, null, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, th, g);
        if (tTop > 0) { // clock and account on a bright sky
            g.setShader(new android.graphics.LinearGradient(0, 0, 0, th, black(.35f * tTop), 0, android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, th, g);
        }
        if (tDots > 0) {
            g.setShader(new android.graphics.RadialGradient(w * .89f, h * .72f, w * .18f, black(.55f * tDots), 0, android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(w * .71f, 0, w, h, g);
        }
        return out;
    }

    /** How much darker the area (fractions of the picture) must get, 0..1. */
    private static float bright(Bitmap b, float x0, float y0, float x1, float y1) {
        int[] v = new int[192];
        for (int i = 0; i < v.length; i++) {
            int p = b.getPixel((int) (b.getWidth() * (x0 + (x1 - x0) * (i % 16 + .5f) / 16f)), (int) (b.getHeight() * (y0 + (y1 - y0) * (i / 16 + .5f) / 12f)));
            v[i] = (((p >> 16) & 255) * 299 + ((p >> 8) & 255) * 587 + (p & 255) * 114) / 1000;
        }
        return ImgLogic.shade(v);
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    private static int black(float a) { return ((int) (Math.max(0f, Math.min(1f, a)) * 255) << 24); }

    /** Top-bar shade: ~70 % black on the icons' centre line, gone by 160 dp; evenly spaced, eased stops. */
    static final int[] TOP_SHADE = {0x8C000000, 0x66000000, 0x3A000000, 0x14000000, 0x00000000};

    /**
     * The picture without black bars: edge rows/columns are cut while every sampled pixel in them is near black.
     * At most 12 % per side, so a dark scene is never mistaken for a bar.
     */
    static android.graphics.Rect content(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(), l = 0, t = 0, r = w, btm = h;
        while (t < h * .12f && dark(b, t, true)) t++;
        while (btm > h * .88f && dark(b, btm - 1, true)) btm--;
        while (l < w * .12f && dark(b, l, false)) l++;
        while (r > w * .88f && dark(b, r - 1, false)) r--;
        return new android.graphics.Rect(l, t, r, btm);
    }

    /** True if row (or column) `i` is black: 32 samples along it, none brighter than 18/255. */
    static boolean dark(Bitmap b, int i, boolean row) {
        int n = row ? b.getWidth() : b.getHeight();
        for (int k = 0; k < 32; k++) {
            int p = row ? b.getPixel(k * (n - 1) / 31, i) : b.getPixel(i, k * (n - 1) / 31);
            if (((p >> 16) & 255) > 18 || ((p >> 8) & 255) > 18 || (p & 255) > 18) return false;
        }
        return true;
    }

    /** Rounded card image: BlurHash preview at once, then the real image crossfades in. */
    static void into(RoundImage v, Jf.Pic pic) {
        String url = pic.url;
        v.setTag(url);
        v.hash = pic.hash;
        Bitmap hit = MEM.get(url);
        if (hit != null) { v.set(hit, false); return; }
        v.set(null, false);
        boolean onDisk = onDisk(v.getContext(), url); // decoded within a few ms: no blur flash first
        Bitmap blurHit = pic.hash == null || onDisk ? null : BLURS.get(pic.hash);
        if (blurHit != null) v.set(blurHit, false);
        else if (pic.hash != null && !onDisk) PREVIEW.execute(() -> {
            Bitmap bl = blur(pic.hash);
            MAIN.post(() -> { if (bl != null && url.equals(v.getTag()) && v.cur == null) v.set(bl, false); });
        });
        fetch(v.getContext(), url, () -> url.equals(v.getTag()), (b, st) -> {
            if (b != null && url.equals(v.getTag())) v.set(b, v.cur != null);
        });
    }

    static boolean onDisk(Context c, String url) { return new File(new File(c.getCacheDir(), "img"), sha1(url)).exists(); }

    /** Like into, but nothing is loaded until reload: the card shows its preview (if decoded before) or a dark tile. */
    static void later(RoundImage v, Jf.Pic pic) {
        v.setTag(pic.url);
        v.hash = pic.hash;
        Bitmap hit = MEM.get(pic.url);
        v.set(hit != null ? hit : pic.hash == null ? null : BLURS.get(pic.hash), false);
        v.released = hit == null;
    }

    /** Brings a released picture back (crossfade from the preview). Cheap when there is nothing to do. */
    static void reload(RoundImage v) {
        if (!v.released || v.loading || !(v.getTag() instanceof String)) return;
        String url = (String) v.getTag();
        Bitmap hit = MEM.get(url);
        if (hit != null) { v.set(hit, false); return; }
        v.loading = true;
        if (v.cur == null && v.hash != null && !onDisk(v.getContext(), url)) PREVIEW.execute(() -> {
            Bitmap bl = blur(v.hash);
            MAIN.post(() -> { if (bl != null && url.equals(v.getTag()) && v.cur == null) { v.set(bl, false); v.released = true; } });
        });
        // a card that was scrolled away (or already got its picture) while it waited in the queue is dropped from the queue
        fetch(v.getContext(), url, () -> url.equals(v.getTag()) && v.released && !hidden, (b, st) -> {
            v.loading = false;
            if (st == SKIPPED || !url.equals(v.getTag()) || !v.released) return; // stays released: the next window pass asks again
            if (b != null) { v.set(b, v.cur != null); return; }
            v.released = false; // no picture: not asked for again on every scroll step
            if (st == FAILED && RETRIED.size() < 400 && RETRIED.add(url)) // network error/timeout (not 404): one more try after 30 s, not dark forever
                MAIN.postDelayed(() -> {
                    if (!hidden && url.equals(v.getTag()) && !v.released && !v.loading && MEM.get(url) == null) { v.released = true; reload(v); }
                }, 30000);
        });
    }

    /** Pictures whose one retry after a network error was already scheduled (main thread only). */
    private static final java.util.HashSet<String> RETRIED = new java.util.HashSet<>();

    // ---- BlurHash decoder (https://blurha.sh), 32x20 output, cached by hash.
    static final LruCache<String, Bitmap> BLURS = new LruCache<>(200);
    static final String B83 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~";

    static Bitmap blur(String hash) {
        if (hash == null || hash.length() < 6) return null;
        Bitmap hit = BLURS.get(hash);
        if (hit != null) return hit;
        try {
            int size = b83(hash, 0, 1), ny = size / 9 + 1, nx = size % 9 + 1;
            if (hash.length() != 4 + 2 * nx * ny) return null;
            float maxAc = (b83(hash, 1, 2) + 1) / 166f;
            float[][] col = new float[nx * ny][];
            int dc = b83(hash, 2, 6);
            col[0] = new float[] {toLinear(dc >> 16), toLinear((dc >> 8) & 255), toLinear(dc & 255)};
            for (int i = 1; i < col.length; i++) {
                int v = b83(hash, 4 + i * 2, 6 + i * 2);
                col[i] = new float[] {signPow((v / 361 - 9) / 9f) * maxAc, signPow((v / 19 % 19 - 9) / 9f) * maxAc, signPow((v % 19 - 9) / 9f) * maxAc};
            }
            int w = 32, h = 20;
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                float r = 0, g = 0, b = 0;
                for (int j = 0; j < ny; j++) for (int i = 0; i < nx; i++) {
                    float basis = (float) (Math.cos(Math.PI * x * i / w) * Math.cos(Math.PI * y * j / h));
                    float[] c = col[i + j * nx];
                    r += c[0] * basis; g += c[1] * basis; b += c[2] * basis;
                }
                px[x + y * w] = 0xFF000000 | (toSrgb(r) << 16) | (toSrgb(g) << 8) | toSrgb(b);
            }
            Bitmap out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            BLURS.put(hash, out);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    static int b83(String s, int from, int to) {
        int v = 0;
        for (int i = from; i < to; i++) v = v * 83 + B83.indexOf(s.charAt(i));
        return v;
    }

    static float toLinear(int c) { float x = c / 255f; return x <= .04045f ? x / 12.92f : (float) Math.pow((x + .055f) / 1.055f, 2.4f); }

    static int toSrgb(float v) {
        float x = Math.max(0f, Math.min(1f, v));
        return (int) (x <= .0031308f ? x * 12.92f * 255 + .5f : (1.055f * Math.pow(x, 1 / 2.4f) - .055f) * 255 + .5f);
    }

    static float signPow(float v) { return Math.copySign(v * v, v); }

    static final int OK = 0, SKIPPED = 1, MISSING = 2, FAILED = 3;

    interface Result { void on(Bitmap b, int status); }

    static void get(Context c, String url, Done done) { fetch(c, url, null, (b, st) -> done.on(b)); }

    /** Like get; `wanted` (optional) is asked again when the task finally runs: false = skipped, done gets null. */
    static void get(Context c, String url, java.util.function.BooleanSupplier wanted, Done done) { fetch(c, url, wanted, (b, st) -> done.on(b)); }

    /** Status: OK, SKIPPED (no longer wanted), MISSING (the server has no such picture), FAILED (network error/timeout/5xx: worth another try). */
    static void fetch(Context c, String url, java.util.function.BooleanSupplier wanted, Result done) {
        Bitmap hit = MEM.get(url);
        if (hit != null) { done.on(hit, OK); return; } // memory hit: synchronous, no thread hop
        Context app = c.getApplicationContext();
        boolean first;
        synchronized (INFLIGHT) { // one download per URL, many callbacks
            ArrayList<Object[]> l = INFLIGHT.get(url);
            first = l == null;
            if (first) INFLIGHT.put(url, l = new ArrayList<>());
            l.add(new Object[] {wanted, done});
        }
        if (!first) return;
        POOL.execute(() -> {
            ArrayList<Object[]> ws;
            boolean any = false;
            synchronized (INFLIGHT) {
                ws = INFLIGHT.get(url);
                for (Object[] w : ws) if (w[0] == null || ((java.util.function.BooleanSupplier) w[0]).getAsBoolean()) { any = true; break; }
                if (!any) INFLIGHT.remove(url);
            }
            if (!any) { for (Object[] w : ws) { Result r = (Result) w[1]; MAIN.post(() -> r.on(null, SKIPPED)); } return; }
            int[] st = {OK};
            Bitmap b = null;
            try {
                b = load(app, url, st);
                if (b != null && !hidden && b.getByteCount() <= MEM.maxSize() / 4) MEM.put(url, b); // a full-screen picture (8 MB) would push the cards out
            } catch (Throwable t) { // incl. OutOfMemoryError: waiters still get an answer, the key is freed (CO-16/17)
                b = null; st[0] = FAILED;
            } finally {
                synchronized (INFLIGHT) { INFLIGHT.remove(url); }
            }
            final Bitmap fb = b;
            for (Object[] w : ws) { Result r = (Result) w[1]; MAIN.post(() -> r.on(fb, fb != null ? OK : st[0] == OK ? MISSING : st[0])); }
        });
    }

    /** url -> waiters {wanted, Result}; a waiter that joins after the worker took the list is never lost (it removes the key under the lock first). */
    private static final java.util.HashMap<String, ArrayList<Object[]>> INFLIGHT = new java.util.HashMap<>();

    static Bitmap load(Context c, String url, int[] status) {
        File dir = new File(c.getCacheDir(), "img");
        File f = new File(dir, sha1(url)); // a 32-bit hashCode could map two images to one file
        BitmapFactory.Options o = new BitmapFactory.Options();
        // logos need alpha; full-screen art shows steps in dark areas with 16-bit colour
        o.inPreferredConfig = url.contains("/Images/Logo") || url.contains("/Images/Backdrop") && url.contains("maxWidth=1920") ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        boolean own = url.contains("/Images/"); // our server sends the size asked for; foreign pictures come as they are, up to 3000 px
        if (f.exists()) {
            if (!own) { o.inJustDecodeBounds = true; BitmapFactory.decodeFile(f.getPath(), o); fit(c, o); }
            Bitmap b = decode(f.getPath(), null, o);
            if (b != null) { f.setLastModified(System.currentTimeMillis()); return b; } // touched: the trim is LRU, not FIFO
        }
        File loc = own ? Downloads.imageFor(c, url) : null; // stored with a download: works without a connection
        if (loc != null) { Bitmap b = decode(loc.getPath(), null, o); if (b != null) return b; }
        File tmp = null;
        try {
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(4000);
            con.setReadTimeout(8000);
            con.setRequestProperty("Accept", "image/webp,image/jpeg,image/png,*/*"); // Jellyfin answers with the smaller webp
            int code = con.getResponseCode();
            if (code != 200) { try { con.getErrorStream().close(); } catch (Exception ignored) {} status[0] = code >= 400 && code < 500 && code != 408 && code != 429 ? MISSING : FAILED; return null; }
            byte[] data;
            try (InputStream in = con.getInputStream()) { data = Jf.readAll(in); }
            dir.mkdirs();
            tmp = new File(f.getPath() + ".tmp" + Thread.currentThread().getId()); // a half-written file must never look like a cached picture
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(data); }
            if (!tmp.renameTo(f)) tmp.delete();
            if (downloads.getAndIncrement() % TRIM_EVERY == 0) trim(dir); // at the first download after the start, then every 50th
            if (!own) { o.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(data, 0, data.length, o); fit(c, o); }
            Bitmap decoded = decode(null, data, o);
            if (decoded == null) status[0] = MISSING; // not a picture
            return decoded;
        } catch (Exception | OutOfMemoryError e) {
            status[0] = FAILED;
            return null;
        } finally {
            if (tmp != null && tmp.exists()) tmp.delete(); // a failed write leaves no half file
        }
    }

    /** After a bounds pass: the picture still covers the largest place it is shown in, the cover of Now Playing (TV: under half the screen's height, phone: its full width). */
    private static void fit(Context c, BitmapFactory.Options o) {
        android.util.DisplayMetrics d = c.getResources().getDisplayMetrics();
        o.inSampleSize = ImgLogic.sample(o.outWidth, o.outHeight, Math.min(d.widthPixels, d.heightPixels) / (PhoneActivity.isTv(c) ? 2 : 1));
        o.inJustDecodeBounds = false;
    }

    private static final String HEX = "0123456789abcdef";

    static String sha1(String s) {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : java.security.MessageDigest.getInstance("SHA-1").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                b.append(HEX.charAt((x >> 4) & 15)).append(HEX.charAt(x & 15)); // no String.format: this runs on the UI thread for every card
            return b.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode()) + "_" + s.length();
        }
    }

    static void trim(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long[] len = new long[files.length], used = new long[files.length];
        for (int i = 0; i < files.length; i++) { len[i] = files[i].length(); used[i] = files[i].lastModified(); }
        for (int i : ImgLogic.evict(len, used, MAX_DISK_BYTES)) files[i].delete();
    }
}
