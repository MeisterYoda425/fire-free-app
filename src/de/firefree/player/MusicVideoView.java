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
        setAlpha(0f);
        setVisibility(VISIBLE);
        if (surface != null) open();
    }

    void stop() {
        if (focus != null) {
            try { ((android.media.AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocusRequest(focus); } catch (Exception ignored) {}
            focus = null;
        }
        pendingId = null;
        prepared = false;
        MediaPlayer m = mp;
        mp = null;
        if (m != null) new Thread(() -> { try { m.release(); } catch (Exception ignored) {} }, "ff-mv-release").start();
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
            if (now - lastSeek > 2500 && Math.abs(m.getCurrentPosition() - songMs) > 400) { lastSeek = now; m.seekTo((int) songMs); } // a seek needs time to land
            if (!m.isPlaying()) m.start();
        } catch (IllegalStateException ignored) {}
    }

    private void open() {
        final String id = pendingId;
        if (id == null) return;
        try {
            MediaPlayer m = new MediaPlayer();
            mp = m;
            m.setSurface(surface);
            if (!sound) m.setVolume(0f, 0f);
            Map<String, String> h = new HashMap<>();
            h.put("Authorization", jf.auth());
            m.setDataSource(getContext(), Uri.parse(jf.server() + "/Videos/" + id + "/stream?static=true"), h);
            m.setOnVideoSizeChangedListener((x, w, hh) -> { vw = w; vh = hh; crop(); if (onSize != null && w > 0) onSize.run(); });
            m.setOnPreparedListener(x -> {
                if (mp != x) return;
                prepared = true;
                if (!sound) x.setVolume(0f, 0f);
                if (pendingMs > 0 && pendingMs < x.getDuration()) x.seekTo((int) pendingMs);
                x.start();
            });
            m.setOnInfoListener((x, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && mp == x) animate().alpha(1f).setDuration(400).start();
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
            m.setOnErrorListener((x, w, e) -> { android.util.Log.w("ffmusicvideo", "video error " + w + "/" + e); if (mp == x) stop(); return true; });
            m.prepareAsync();
        } catch (Exception e) {
            android.util.Log.w("ffmusicvideo", "video: " + e.getMessage());
            stop();
        }
    }

    // ---- own-sound mode: the screen's controls steer the video
    long pos() { MediaPlayer m = mp; try { return m != null && prepared ? m.getCurrentPosition() : 0; } catch (IllegalStateException e) { return 0; } }
    long dur() { MediaPlayer m = mp; try { return m != null && prepared ? Math.max(0, m.getDuration()) : 0; } catch (IllegalStateException e) { return 0; } }
    boolean videoPlaying() { MediaPlayer m = mp; try { return m != null && prepared && m.isPlaying(); } catch (IllegalStateException e) { return false; } }
    void toggle() { MediaPlayer m = mp; if (m == null || !prepared) return; try { if (m.isPlaying()) m.pause(); else m.start(); } catch (IllegalStateException ignored) {} }
    void seek(long ms) { MediaPlayer m = mp; if (m == null || !prepared) return; try { m.seekTo((int) ms); } catch (IllegalStateException ignored) {} }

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
