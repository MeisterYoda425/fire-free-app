package de.firefree.player;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.Surface;
import android.view.TextureView;

import java.util.HashMap;
import java.util.Map;

/**
 * Spotify-like: the song's music video in place of the cover in "Läuft gerade". Muted (the song keeps playing), center-cropped,
 * and kept on the song's clock by sync() from the views' progress tick. Stream with the Authorization header, never a token in the URL.
 */
final class MusicVideoView extends TextureView implements TextureView.SurfaceTextureListener {
    private final Jf jf;
    private MediaPlayer mp;
    private Surface surface;
    private String pendingId;
    private long pendingMs;
    private boolean prepared;
    private boolean buffering, hls, forceHls;
    private int gen; // bumped by every start/stop/fallback: late async results of an older open are dropped
    private Plan plan;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final java.util.concurrent.ConcurrentHashMap<String, Plan> PLANS = new java.util.concurrent.ConcurrentHashMap<>();

    /** How one video is fetched: url (no token in it), psid (HLS session, "" for direct). */
    private static final class Plan {
        final String url, psid;
        Plan(String url, String psid) { this.url = url; this.psid = psid; }
        boolean hls() { return !psid.isEmpty(); }
    }

    /** Blocking (call off the UI thread): direct stream if the file is small h264/mp4, else a capped HLS transcode; cached per video. */
    private static Plan resolve(Jf jf, String id, boolean phone, boolean forceHls) {
        String key = id + (phone ? "p" : "t");
        Plan c = PLANS.get(key);
        if (c != null && (!forceHls || c.hls())) return c;
        String container = null, codec = null;
        int height = 0;
        long bitrate = 0;
        if (!forceHls) try {
            org.json.JSONObject src = new org.json.JSONObject(jf.http("GET", "/Users/" + jf.user() + "/Items/" + id, null)).getJSONArray("MediaSources").getJSONObject(0);
            container = src.optString("Container", null);
            bitrate = src.optLong("Bitrate", 0);
            org.json.JSONArray ms = src.optJSONArray("MediaStreams");
            for (int i = 0; ms != null && i < ms.length(); i++) {
                org.json.JSONObject m = ms.getJSONObject(i);
                if ("Video".equals(m.optString("Type"))) { codec = m.optString("Codec", null); height = m.optInt("Height", 0); break; }
            }
        } catch (Exception ignored) {} // unknown file: HLS is the safe plan
        Plan p;
        if (!forceHls && TrailerLogic.plan(container, codec, height, bitrate, phone) == TrailerLogic.DIRECT) p = new Plan(jf.server() + "/Videos/" + id + "/stream?static=true&MediaSourceId=" + id, "");
        else {
            String ps = java.util.UUID.randomUUID().toString().replace("-", "");
            p = new Plan(jf.server() + MusicVideoLogic.hlsPath(id, jf.deviceId, ps, phone), ps);
        }
        PLANS.put(key, p);
        return p;
    }

    /**
     * Warm-up when a song with a music video starts: decides the plan (cached) and, for a direct file, fetches the first 512 KB
     * (server disk cache), so "Musikvideo" starts quickly. Fire and forget.
     */
    static void prefetch(Jf jf, String id, boolean phone) {
        if (id == null || PLANS.containsKey(id + (phone ? "p" : "t"))) return;
        new Thread(() -> {
            try {
                Plan p = resolve(jf, id, phone, false);
                if (p.hls()) return; // the plan is cached now; starting a transcode for every song with a video would load the server for nothing
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(p.url).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(4000);
                c.setReadTimeout(20000);
                c.setRequestProperty("Authorization", jf.auth());
                if (!p.hls()) c.setRequestProperty("Range", "bytes=0-524287");
                try (java.io.InputStream in = c.getInputStream()) { byte[] b = new byte[16384]; int n = 0, r; while ((r = in.read(b)) > 0 && (n += r) < 600000) { } }
                c.disconnect();
            } catch (Exception ignored) {}
        }, "ff-mv-prefetch").start();
    }
    private int vw, vh;
    private long lastSeek;
    /** true: the whole picture in the box (phone, Spotify-like), false: fills the area (TV background). */
    boolean fit;
    /** true: the video plays with its own sound from the start (phone: the song pauses meanwhile), sync() does nothing. */
    boolean sound;
    /** Own-sound mode: the video ended or its surface went away (lock, home). The screen resumes the song. */
    Runnable onEnd;
    private android.media.AudioFocusRequest focus;
    /** Called on the UI thread when the video's size is known (the phone box takes its height from it). */
    Runnable onSize;

    /** Height / width of the video, 9/16 until it is known. */
    float aspect() { return vw > 0 && vh > 0 ? (float) vh / vw : 9f / 16f; }

    MusicVideoView(Context c, Jf jf) {
        super(c);
        this.jf = jf;
        setSurfaceTextureListener(this);
        setAlpha(0f);
        setVisibility(GONE);
    }

    boolean on() { return getVisibility() == VISIBLE; }

    /** Shows the video of item id, starting at the song position. */
    /** Rounded corners for the boxed (fit) look. */
    void round(float radiusPx) {
        setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(android.view.View v, android.graphics.Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radiusPx); }
        });
        setClipToOutline(true);
    }

    void start(String id, long songMs) {
        stop();
        pendingId = id;
        pendingMs = songMs;
        forceHls = false;
        setAlpha(0f);
        setVisibility(VISIBLE);
        if (surface != null) open();
    }

    private void release() {
        ui.removeCallbacksAndMessages(null);
        gen++;
        prepared = false;
        buffering = false;
        MediaPlayer m = mp;
        mp = null;
        if (m != null) new Thread(() -> { try { m.release(); } catch (Exception ignored) {} }, "ff-mv-release").start();
        Plan p = plan;
        plan = null;
        if (p != null && p.hls()) new Thread(() -> { // the server stops the transcode at once instead of after its idle timeout
            try { jf.http("DELETE", "/Videos/ActiveEncodings?deviceId=" + jf.deviceId + "&playSessionId=" + p.psid, null); } catch (Exception ignored) {}
        }, "ff-mv-enc").start();
    }

    /** Direct stream stalled or failed: once, continue from where it was as a capped HLS transcode. */
    private void fallback() {
        if (hls || forceHls || pendingId == null) { stop(); return; }
        long at = prepared && mp != null ? pos() : pendingMs;
        if (at > 0) pendingMs = at;
        release();
        forceHls = true;
        open();
    }

    void stop() {
        if (focus != null) {
            try { ((android.media.AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocusRequest(focus); } catch (Exception ignored) {}
            focus = null;
        }
        pendingId = null;
        forceHls = false;
        release();
        animate().cancel();
        setVisibility(GONE);
        setAlpha(0f);
    }

    /** The user jumped in the song (seek bar, previous): the next sync() may seek at once. */
    void jumped() { lastSeek = 0; }

    /** Called with the song's state about every 100-500 ms: follows pause and drifts of more than 0.4 s. */
    void sync(long songMs, boolean playing) {
        MediaPlayer m = mp;
        if (m == null || !prepared || sound) return;
        try {
            if (!playing) { if (m.isPlaying()) m.pause(); return; }
            int dur = m.getDuration();
            if (dur > 0 && songMs >= dur) { if (m.isPlaying()) m.pause(); return; } // the song runs longer than its video
            long now = android.os.SystemClock.uptimeMillis();
            if (MusicVideoLogic.needSeek(m.getCurrentPosition(), songMs, hls, buffering, now - lastSeek)) { lastSeek = now; seekTo(m, songMs); } // a seek needs time to land
            if (!m.isPlaying() && !buffering) m.start();
        } catch (IllegalStateException ignored) {}
    }

    private static void seekTo(MediaPlayer m, long ms) {
        if (android.os.Build.VERSION.SDK_INT >= 26) m.seekTo(ms, MediaPlayer.SEEK_CLOSEST); // plain seekTo lands on the previous keyframe: drift again, seek again
        else m.seekTo((int) ms);
    }

    private void open() {
        final String id = pendingId;
        if (id == null) return;
        final int g = ++gen;
        final boolean fh = forceHls, phone = fit;
        new Thread(() -> { // the plan needs a request: never on the UI thread
            Plan p = resolve(jf, id, phone, fh);
            ui.post(() -> { if (g == gen && id.equals(pendingId) && mp == null && surface != null) play(p, g); });
        }, "ff-mv-plan").start();
    }

    private void play(Plan p, int g) {
        try {
            MediaPlayer m = new MediaPlayer();
            mp = m;
            plan = p;
            hls = p.hls();
            buffering = false;
            m.setSurface(surface);
            if (!sound) m.setVolume(0f, 0f);
            Map<String, String> h = new HashMap<>();
            h.put("Authorization", jf.auth());
            m.setDataSource(getContext(), Uri.parse(p.url), h);
            m.setOnVideoSizeChangedListener((x, w, hh) -> { vw = w; vh = hh; crop(); if (onSize != null && w > 0) onSize.run(); });
            m.setOnPreparedListener(x -> {
                if (mp != x) return;
                prepared = true;
                ui.removeCallbacksAndMessages(null);
                if (!sound) x.setVolume(0f, 0f);
                if (pendingMs > 0 && pendingMs < x.getDuration()) seekTo(x, pendingMs);
                x.start();
            });
            m.setOnInfoListener((x, what, extra) -> {
                if (mp != x) return false;
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) animate().alpha(1f).setDuration(400).start();
                else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    buffering = true;
                    ui.postDelayed(() -> { if (g == gen && buffering) fallback(); }, 15000); // stuck buffering: HLS once, else give up
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) buffering = false;
                return false;
            });
            if (sound) {
                m.setOnCompletionListener(x -> { if (mp == x) { stop(); if (onEnd != null) onEnd.run(); } });
                try { // the video's sound takes the audio focus, so Spotify or a call does not play over it
                    focus = new android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build())
                            .setOnAudioFocusChangeListener(ch -> { if (ch < 0 && mp != null && prepared) try { mp.pause(); } catch (IllegalStateException ignored) {} })
                            .build();
                    ((android.media.AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE)).requestAudioFocus(focus);
                } catch (Exception ignored) {}
            }
            m.setOnErrorListener((x, w, e) -> { android.util.Log.w("ffmusicvideo", "video error " + w + "/" + e); if (mp == x) fallback(); return true; });
            m.prepareAsync();
            ui.postDelayed(() -> { if (g == gen && !prepared) fallback(); }, hls ? 25000 : 10000); // a huge moov-at-end file or a dead server must not hang forever
        } catch (Exception e) {
            android.util.Log.w("ffmusicvideo", "video: " + e.getMessage());
            fallback();
        }
    }

    // ---- own-sound mode: the screen's controls steer the video
    long pos() { MediaPlayer m = mp; try { return m != null && prepared ? m.getCurrentPosition() : 0; } catch (IllegalStateException e) { return 0; } }
    long dur() { MediaPlayer m = mp; try { return m != null && prepared ? Math.max(0, m.getDuration()) : 0; } catch (IllegalStateException e) { return 0; } }
    boolean videoPlaying() { MediaPlayer m = mp; try { return m != null && prepared && m.isPlaying(); } catch (IllegalStateException e) { return false; } }
    void toggle() { MediaPlayer m = mp; if (m == null || !prepared) return; try { if (m.isPlaying()) m.pause(); else m.start(); } catch (IllegalStateException ignored) {} }
    void seek(long ms) { MediaPlayer m = mp; if (m == null || !prepared) return; try { seekTo(m, ms); } catch (IllegalStateException ignored) {} }

    private void crop() {
        int w = getWidth(), h = getHeight();
        if (vw <= 0 || vh <= 0 || w <= 0 || h <= 0) return;
        float s = fit ? Math.min((float) w / vw, (float) h / vh) : Math.max((float) w / vw, (float) h / vh);
        Matrix mx = new Matrix();
        mx.setScale(vw * s / w, vh * s / h, w / 2f, h / 2f); // fills the area like the cover did, no bars
        setTransform(mx);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); crop(); }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        surface = new Surface(st);
        if (pendingId != null && mp == null) open();
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { crop(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        if (sound && on()) { stop(); if (surface != null) { surface.release(); surface = null; } if (onEnd != null) onEnd.run(); return true; }
        String id = pendingId;
        long ms = pendingMs;
        stop();
        pendingId = null;
        if (surface != null) { surface.release(); surface = null; }
        if (id != null) { pendingId = null; pendingMs = ms; }
        return true;
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
}
