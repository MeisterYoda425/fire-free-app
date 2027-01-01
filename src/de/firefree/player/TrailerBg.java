package de.firefree.player;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/**
 * Background trailer over a backdrop picture (Apple-TV style): the picture stays, after 3 s the local trailer fades in over it (600 ms),
 * plays without controls and fades back to the picture at its end or on an error. Own MediaPlayer in a TextureView, muted unless
 * "Trailer mit Ton". Only local trailers (Jellyfin LocalTrailers) - YouTube links are not played here. The stream goes through the server
 * with the Authorization header (never a token in a URL or a log). One instance plays at a time. Decisions: TrailerLogic.
 * `box` is added by the page above the picture and below its texts.
 */
final class TrailerBg {
    static final String ON = "pref_trailer_bg", SOUND = "pref_trailer_sound";

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Map<String, String> urls = new HashMap<>(); // item id -> stream URL, "" = no local trailer
    private static TrailerBg active;
    private static final AudioManager.OnAudioFocusChangeListener NOOP = c -> {};

    /** The video player starts: every trailer stops. */
    static void stopAll() { if (active != null) active.stop(); }

    private static Thread ending; // the last trailer's player on its way out (UI thread)
    private Surface surface;
    private SurfaceTexture held;

    /** Before a film's player is made: the trailer's hardware decoder is free again. Nearly always long done. */
    static void awaitGone() {
        Thread t = ending;
        ending = null;
        if (t != null) try { t.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static boolean covered;

    /** "Zuhause" lies over the page: silence at once; when it closes, the trailer begins again after the usual wait. */
    static void hush(boolean on) {
        covered = on;
        if (on && active != null) active.start(active.id, active.valid);
    }

    final FrameLayout box;
    java.util.function.Consumer<Boolean> seen; // the video comes into sight / goes: for what lies over it
    private final Context ctx;
    private final Jf jf;
    private final boolean phone;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextureView tv;
    private MediaPlayer mp;
    private int token;
    private boolean busy, sound, shown, focus, ended;
    private int vw, vh;
    private float bars = 1f; // extra zoom that hides black bars baked into the video
    private BooleanSupplier valid;
    private String id;
    private Listener listener;

    interface Listener { void busy(boolean b); }

    /** `scrim`: darkening of top and bottom over the video (pages whose picture has its own shade pass false). */
    TrailerBg(Context c, Jf jf, boolean phone, boolean scrim) {
        this.ctx = c.getApplicationContext();
        this.jf = jf;
        this.phone = phone;
        box = new FrameLayout(c);
        box.setAlpha(0f);
        box.setVisibility(View.GONE);
        box.setClipChildren(true);
        box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.setClipBounds(new android.graphics.Rect(0, 0, r - l, b - t))); // the enlarged video never reaches below the picture
        if (scrim) {
            View sh = new View(c);
            sh.setBackground(Ui.fade(GradientDrawable.Orientation.TOP_BOTTOM, 0x99000000, 0x33000000, 0x55000000, 0xFF000000));
            box.addView(sh, new FrameLayout.LayoutParams(-1, -1));
        }
    }

    TrailerBg listener(Listener l) { listener = l; return this; }

    /** True from the start request of the dwell until the trailer is gone again: the hero must not rotate meanwhile. */
    boolean busy() { return busy; }

    /**
     * Starts after the dwell time if nothing changed: `valid` is asked every 400 ms (page visible, hero still on this title ...);
     * the first "false" stops the trailer at once.
     */
    void start(String itemId, BooleanSupplier valid) {
        stop();
        if (itemId == null || mode() == TrailerLogic.NO) return;
        this.valid = valid;
        id = itemId;
        final int t = ++token;
        setBusy(true);
        ui.postDelayed(new Runnable() {
            long waited;
            @Override public void run() {
                if (t != token) return;
                if (!valid.getAsBoolean()) { stop(); return; }
                waited = covered ? 0 : waited + 400;
                if (waited < TrailerLogic.DWELL_MS) { ui.postDelayed(this, 400); return; }
                resolve(itemId, t);
            }
        }, 400);
    }

    /** Immediately away (hero switched, page left, video starts). */
    void stop() {
        token++;
        ui.removeCallbacksAndMessages(null);
        release();
        setBusy(false);
    }

    private void setBusy(boolean b) {
        if (busy == b) return;
        busy = b;
        if (listener != null) listener.busy(b);
    }

    private int mode() {
        AudioPlayer ap = AudioPlayer.peek();
        boolean powerSave = false, metered = false;
        try { powerSave = ((PowerManager) ctx.getSystemService(Context.POWER_SERVICE)).isPowerSaveMode(); } catch (Throwable ignored) {}
        try { metered = ((ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE)).isActiveNetworkMetered(); } catch (Throwable ignored) {}
        return TrailerLogic.mode(jf.prefs.getBoolean(ON, true), jf.prefs.getBoolean(SOUND, true), true, powerSave, metered, phone,
                false, ap != null && ap.playing());
    }

    // ------------------------------------------------------------------ source

    private void resolve(String itemId, int t) {
        String known = urls.get(itemId);
        if (known != null) { open(known, t); return; }
        IO.execute(() -> {
            String url = "";
            try { url = pickUrl(itemId); } catch (Throwable ignored) { url = null; } // network error: not remembered
            final String res = url;
            android.util.Log.i("fftrailer", res == null ? "lookup failed" : res.isEmpty() ? "no local trailer" : "trailer found"); // never the URL
            ui.post(() -> {
                if (res != null) urls.put(itemId, res);
                if (t != token) return;
                if (res == null || res.isEmpty()) { stop(); return; }
                open(res, t);
            });
        });
    }

    /** First local trailer of the title as a stream URL within the limits ("" = none). Runs off the main thread. */
    private String pickUrl(String itemId) throws Exception {
        JSONArray a = new JSONArray(jf.http("GET", "/Items/" + itemId + "/LocalTrailers?userId=" + jf.user(), null));
        if (a.length() == 0) return "";
        String tid = a.getJSONObject(0).getString("Id");
        String container = null, codec = null;
        int height = 0;
        long bitrate = 0;
        try {
            JSONObject o = new JSONObject(jf.http("GET", "/Users/" + jf.user() + "/Items/" + tid, null));
            JSONObject src = o.getJSONArray("MediaSources").getJSONObject(0);
            container = src.optString("Container", null);
            bitrate = src.optLong("Bitrate", 0);
            JSONArray ms = src.optJSONArray("MediaStreams");
            for (int i = 0; ms != null && i < ms.length(); i++) {
                JSONObject s = ms.getJSONObject(i);
                if ("Video".equals(s.optString("Type"))) { codec = s.optString("Codec", null); height = s.optInt("Height", 0); break; }
            }
        } catch (Exception ignored) {}
        if (TrailerLogic.plan(container, codec, height, bitrate, phone) == TrailerLogic.DIRECT)
            return jf.server() + "/Videos/" + tid + "/stream?static=true&MediaSourceId=" + tid;
        long bps = TrailerLogic.maxBitrate(phone);
        int h = TrailerLogic.maxHeight(phone);
        return jf.server() + "/Videos/" + tid + "/main.m3u8?MediaSourceId=" + tid + "&DeviceId=" + jf.deviceId + "&PlaySessionId=" + UUID.randomUUID().toString().replace("-", "")
                + "&VideoCodec=h264&AudioCodec=aac&TranscodingMaxAudioChannels=2&SegmentContainer=ts&MinSegments=1&BreakOnNonKeyFrames=true"
                + "&MaxStreamingBitrate=" + bps + "&VideoBitRate=" + (bps * 9 / 10) + "&MaxWidth=" + (h * 16 / 9) + "&MaxHeight=" + h;
    }

    // ------------------------------------------------------------------ playback

    private void open(String url, int t) {
        if (t != token || ended) return;
        int m = mode();
        if (m == TrailerLogic.NO || !valid.getAsBoolean()) { stop(); return; }
        if (covered) { start(id, valid); return; } // opened while the address was on its way
        if (active != null && active != this) active.stop(); // only one at a time
        active = this;
        sound = m == TrailerLogic.SOUND;
        tv = new TextureView(ctx);
        box.addView(tv, 0, new FrameLayout.LayoutParams(-1, -1));
        box.setVisibility(View.VISIBLE);
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            boolean started;
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                if (started || t != token) return;
                started = true;
                // after this drawing pass: a trailer that fails at once takes the view away, and Android crashes if that happens while it draws
                ui.post(() -> { if (t == token && tv != null && tv.isAvailable()) play(url, new Surface(st), t); });
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { crop(); }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return st != held; } // held: release() frees it after the player
            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
        // no first picture within 15 s: give up quietly
        ui.postDelayed(() -> { if (t == token && !shown) stop(); }, 15000);
        // the poll goes on while it plays: the page may have lost the hero
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (t != token) return;
                if (!valid.getAsBoolean()) { stop(); return; }
                ui.postDelayed(this, 400);
            }
        }, 400);
    }

    private void play(String url, Surface s, int t) {
        try {
            MediaPlayer p = new MediaPlayer();
            mp = p;
            p.setSurface(surface = s);
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            Map<String, String> h = new HashMap<>();
            h.put("Authorization", jf.auth()); // header only
            h.put("android-allow-cross-domain-redirect", "0");
            p.setDataSource(ctx, Uri.parse(url), h);
            float v = sound ? TrailerLogic.soundVolume(ThemeMusic.volume(jf)) : 0f;
            p.setVolume(v, v);
            p.setOnVideoSizeChangedListener((m, w, hh) -> { vw = w; vh = hh; crop(); });
            p.setOnInfoListener((m, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && t == token && !shown) {
                    shown = true;
                    // trailers often carry black letterbox bars inside a 16:9 file: measure them on a frame first, zoom them away, then fade in
                    ui.postDelayed(() -> { if (t == token) { trimBars(); if (seen != null) seen.accept(true); box.animate().alpha(1f).setDuration(600).withEndAction(() -> { if (t == token) cover(true); }).start(); } }, 350);
                    for (int ms : new int[] {2500, 8000}) ui.postDelayed(() -> { if (t == token) trimBars(); }, ms); // first frames may be dark logos
                }
                return false;
            });
            p.setOnCompletionListener(m -> { if (t == token) end(t); });
            p.setOnErrorListener((m, w, e) -> { android.util.Log.w("fftrailer", "error " + w + "/" + e); if (t == token) end(t); return true; });
            p.setOnPreparedListener(m -> {
                if (t != token) return;
                if (sound) {
                    AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    focus = am.requestAudioFocus(NOOP, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                    ThemeMusic.hold(true);
                }
                try { m.start(); } catch (Throwable e) { end(t); }
            });
            p.prepareAsync();
        } catch (Throwable e) {
            end(t);
        }
    }

    /** End of the trailer or an error: fade back to the picture, then let go. */
    private void end(int t) {
        if (t != token) return;
        ended = true;
        token++;
        ui.removeCallbacksAndMessages(null);
        if (!shown) { release(); setBusy(false); return; }
        cover(false);
        if (seen != null) seen.accept(false);
        box.animate().alpha(0f).setDuration(600).withEndAction(() -> { release(); setBusy(false); }).start();
    }

    private final java.util.ArrayList<View> hidden = new java.util.ArrayList<>();

    /** While the video fully covers the picture, the views under it (the full-screen backdrop) are not drawn: on the Fire TV
     *  every full-screen layer costs GPU time, and the trailer stuttered at ~22 ms per frame. */
    private void cover(boolean on) {
        if (!on) { for (View v : hidden) v.setVisibility(View.VISIBLE); hidden.clear(); return; }
        if (!(box.getParent() instanceof android.view.ViewGroup) || box.getAlpha() < 1f) return;
        android.view.ViewGroup g = (android.view.ViewGroup) box.getParent();
        for (int i = 0, me = g.indexOfChild(box); i < me; i++) {
            View v = g.getChildAt(i);
            if (v.getVisibility() == View.VISIBLE && v.getWidth() >= box.getWidth() && v.getHeight() >= box.getHeight()) { v.setVisibility(View.INVISIBLE); hidden.add(v); }
        }
    }

    private void release() {
        cover(false);
        if (seen != null && shown) seen.accept(false);
        box.animate().cancel();
        MediaPlayer p = mp;
        mp = null;
        if (p != null) {
            p.setOnPreparedListener(null);
            p.setOnCompletionListener(null);
            p.setOnErrorListener(null);
            final Surface s = surface;
            final SurfaceTexture st = held = tv != null ? tv.getSurfaceTexture() : null; // the view lets go of it below, it goes after the player
            surface = null;
            // release() waits for the media server, 110 ms on the Fire TV: the page change stood still for it
            Thread t = new Thread(() -> {
                try { p.setVolume(0f, 0f); } catch (Throwable ignored) {}
                try { p.release(); } catch (Throwable ignored) {}
                if (s != null) s.release();
                if (st != null) st.release();
            }, "ff-trailer-end");
            ending = t;
            t.start();
        }
        if (tv != null) { box.removeView(tv); tv = null; }
        box.setAlpha(0f);
        box.setVisibility(View.GONE);
        shown = false;
        ended = false;
        vw = vh = 0;
        bars = 1f;
        if (sound) {
            sound = false;
            if (focus) { try { ((AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocus(NOOP); } catch (Throwable ignored) {} focus = false; }
            ThemeMusic.hold(false);
        }
        if (active == this) active = null;
    }

    /** Looks at a small copy of the shown frame; symmetric black rows at top and bottom are letterbox bars and get zoomed away. */
    private void trimBars() {
        if (tv == null || !tv.isAvailable()) return;
        android.graphics.Bitmap b = null;
        try {
            b = tv.getBitmap(64, 36);
            if (b == null) return;
            int top = 0, bottom = 0;
            while (top < 18 && dark(b, top)) top++;
            while (bottom < 18 && dark(b, 35 - bottom)) bottom++;
            int left = 0, right = 0;
            while (left < 32 && darkCol(b, left)) left++;
            while (right < 32 && darkCol(b, 63 - right)) right++;
            float z = 1f;
            int bar = Math.min(top, bottom), side = Math.min(left, right);
            if (bar >= 2 && top < 12 && bottom < 12) z = Math.max(z, 36f / (36 - 2 * bar));     // letterbox; a dark scene is left alone
            if (side >= 3 && left < 20 && right < 20) z = Math.max(z, 64f / (64 - 2 * side));  // pillarbox (4:3 inside 16:9)
            if (z <= 1.01f) return;
            bars = Math.min(1.6f, bars * z);
            crop();
        } catch (Throwable ignored) {
        } finally {
            if (b != null) b.recycle();
        }
    }

    private static boolean darkCol(android.graphics.Bitmap b, int x) {
        for (int y = 0; y < b.getHeight(); y++) {
            int c = b.getPixel(x, y);
            if (((c >> 16) & 255) > 28 || ((c >> 8) & 255) > 28 || (c & 255) > 28) return false;
        }
        return true;
    }

    private static boolean dark(android.graphics.Bitmap b, int y) {
        for (int x = 0; x < b.getWidth(); x++) {
            int c = b.getPixel(x, y);
            if (((c >> 16) & 255) > 28 || ((c >> 8) & 255) > 28 || (c & 255) > 28) return false;
        }
        return true;
    }

    /** Center-crop: the video fills the picture like the backdrop does. */
    private void crop() {
        if (tv == null || vw <= 0 || vh <= 0 || tv.getWidth() <= 0) return;
        float w = tv.getWidth(), h = tv.getHeight(), sc = Math.max(w / vw, h / vh) * bars * 1.02f; // a little more: some decoders leave a green line at the edge
        Matrix m = new Matrix();
        m.setScale(sc * vw / w, sc * vh / h, w / 2f, h / 2f);
        tv.setTransform(m);
    }
}
