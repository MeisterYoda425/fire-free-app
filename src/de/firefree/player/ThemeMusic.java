package de.firefree.player;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Theme music of a title page (Jellyfin ThemeSongs, also inherited from the series): fades in, loops, fades out.
 * Own MediaPlayer, volume only through MediaPlayer.setVolume (the system volume is never touched). The stream goes out with the
 * Authorization header, so no token appears in a URL or a log. All state lives on the main thread; the decisions are in ThemeLogic.
 * Title pages call play() when they are shown and leave() when they go away: the short grace period lets the next page of the same
 * series take over without a restart, a page of another title crossfades, the start page lets the music fade out.
 */
final class ThemeMusic {
    private ThemeMusic() {}

    /** Boolean, default true. */
    static final String ON = "pref_theme_music";
    /** Float 0.1 - 1.0, default 0.35 (ThemeLogic.LEVELS). */
    static final String VOLUME = "pref_theme_volume";

    private static final long GRACE = 900, FADE_IN = 1500, FADE_OUT = 800, CROSS_OUT = 1200, REVIVE = 600;
    private static final long NONE_TTL = 5 * 60_000L;

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Map<String, String> urls = new HashMap<>();   // key -> stream URL
    private static final Map<String, Long> none = new HashMap<>();     // key -> until when "has no theme" is believed
    private static Voice cur;       // the voice that carries the current title (may be fading out)
    private static String want;     // key the pages asked for last; null = nobody wants music
    private static Context lastCtx; private static Jf lastJf; private static String lastItem, lastSeries; // the page that is shown, for hold(false)
    private static boolean held;    // a trailer with sound is running: the theme music is away
    private static AudioManager am;
    private static boolean focus;
    private static final Runnable leaveRun = () -> { want = null; fadeOutCur(FADE_OUT); };

    private static final AudioManager.OnAudioFocusChangeListener FL = ch -> {
        if (ch == AudioManager.AUDIOFOCUS_LOSS || ch == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) H.post(() -> { want = null; fadeOutCur(300); });
    };

    /** A title page is shown (or its title is known): play its theme, keep it if it already runs. `seriesId` of episodes/seasons, else null. */
    static void play(Context ctx, Jf jf, String itemId, String seriesId) {
        if (itemId == null) return;
        H.removeCallbacks(leaveRun);
        Context app = ctx.getApplicationContext();
        lastCtx = app; lastJf = jf; lastItem = itemId; lastSeries = seriesId;
        if (held) return;
        String key = ThemeLogic.key(itemId, seriesId);
        want = key;
        float vol = ThemeLogic.clampVolume(jf.prefs.getFloat(VOLUME, ThemeLogic.DEF_VOL));
        switch (ThemeLogic.decide(allowed(app, jf), cur == null ? null : cur.key, key)) {
            case ThemeLogic.STOP:
                fadeOutCur(FADE_OUT);
                break;
            case ThemeLogic.KEEP:
                revive(vol);
                break;
            default:
                fetch(app, jf, key, vol);
        }
    }

    /** "Dein Jahr": one song of the user from `startMs` on, crossfaded over the one before. Music that already plays is left alone. */
    static void song(Context ctx, Jf jf, String id, long startMs) {
        AudioPlayer ap = AudioPlayer.peek();
        if (id == null || ap != null && ap.playing()) return;
        H.removeCallbacks(leaveRun);
        lastJf = null;
        Context app = ctx.getApplicationContext();
        if (am == null) am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        want = SONG + id;
        begin(app, jf, want, Jf.base + "/Audio/" + id + "/stream?static=true", .6f);
        if (cur != null && cur.key.equals(want) && !cur.ready) cur.at = startMs;
    }
    private static final String SONG = "song:";

    /** "Dein Jahr": the title music of a film or series; without one the running song simply goes on. */
    static void title(Context ctx, Jf jf, String itemId) {
        AudioPlayer ap = AudioPlayer.peek();
        if (itemId == null || ap != null && ap.playing()) return;
        H.removeCallbacks(leaveRun);
        lastJf = null;
        Context app = ctx.getApplicationContext();
        if (am == null) am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        final String key = want = SONG + itemId;
        IO.execute(() -> {
            String url = null;
            try { url = jf.themeSongUrl(itemId); } catch (Throwable ignored) {}
            final String u = url;
            if (u != null) H.post(() -> begin(app, jf, key, u, .6f));
        });
    }

    /** The title page goes away (another page on top, start page, app in the background): fade out unless the next page asks for the same series. */
    static void leave() {
        lastJf = null;
        H.removeCallbacks(leaveRun);
        H.postDelayed(leaveRun, GRACE);
    }

    /** Fade out now (a video starts). */
    static void stop() {
        TrailerBg.stopAll();
        lastJf = null;
        H.removeCallbacks(leaveRun);
        want = null;
        fadeOutCur(FADE_OUT);
    }

    /** Starts the video player; the theme music stops first. */
    static void watch(Context c, String itemId, long startTicks) {
        stop();
        PlayerActivity.play(c, itemId, startTicks);
    }

    /** Plays theme songs (Jf.themeSongs JSON) as normal music from `start` on: the quiet background theme stops first. */
    static void listen(Context c, Jf jf, List<org.json.JSONObject> songs, int start) {
        stop();
        List<AudioPlayer.Track> t = new java.util.ArrayList<>();
        for (org.json.JSONObject s : songs) t.add(AudioPlayer.Track.of(s));
        AudioPlayer.get(c, jf).playList(t, start, false);
    }

    /** A trailer with sound takes over (true): the theme music fades out; when it ends (false) the music of the shown page comes back. */
    static void hold(boolean on) {
        held = on;
        if (on) { H.removeCallbacks(leaveRun); fadeOutCur(REVIVE); want = null; }
        else if (lastJf != null) play(lastCtx, lastJf, lastItem, lastSeries);
    }

    /** Volume setting of the theme music (the trailer with sound uses the same). */
    static float volume(Jf jf) { return ThemeLogic.clampVolume(jf.prefs.getFloat(VOLUME, ThemeLogic.DEF_VOL)); }

    // ------------------------------------------------------------------ internals

    private static boolean allowed(Context app, Jf jf) {
        if (am == null) am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        AudioPlayer ap = AudioPlayer.peek();
        return ThemeLogic.allowed(jf.prefs.getBoolean(ON, true), am.getRingerMode(), ap != null && ap.playing());
    }

    private static void revive(float vol) {
        if (cur == null) return;
        cur.vol = vol;
        if (!cur.ready) { cur.leaving = false; return; } // onPrepared fades in
        if (cur.leaving || Math.abs(cur.to - vol) > .001f) { cur.leaving = false; cur.fade(vol, REVIVE); }
    }

    private static void fadeOutCur(long ms) {
        if (cur == null) return;
        cur.leaving = true;
        cur.fade(0, ms);
    }

    private static void fetch(Context app, Jf jf, String key, float vol) {
        String u = urls.get(key);
        if (u != null) { begin(app, jf, key, u, vol); return; }
        Long until = none.get(key);
        if (until != null && until > SystemClock.uptimeMillis()) { begin(app, jf, key, null, vol); return; }
        IO.execute(() -> {
            String url = null;
            try { url = jf.themeSongUrl(key); } catch (Throwable ignored) {}
            final String res = url;
            android.util.Log.i("fftheme", res != null ? "song found" : "no song"); // never the URL
            H.post(() -> {
                if (res != null) urls.put(key, res); else none.put(key, SystemClock.uptimeMillis() + NONE_TTL);
                begin(app, jf, key, res, vol);
            });
        });
    }

    private static void begin(Context app, Jf jf, String key, String url, float vol) {
        if (!key.equals(want)) return;               // the page moved on while the server answered
        if (url == null) { fadeOutCur(FADE_OUT); return; } // this title has no theme: the previous one fades away
        if (!key.startsWith(SONG) && !allowed(app, jf)) { fadeOutCur(FADE_OUT); return; }
        if (cur != null && cur.key.equals(key)) { revive(vol); return; }
        if (!requestFocus()) return;
        Voice old = cur;
        Voice v = new Voice(key, vol);
        cur = v;
        if (old != null) { old.leaving = true; old.fade(0, CROSS_OUT); } // crossfade
        try {
            Map<String, String> h = new HashMap<>();
            h.put("Authorization", jf.auth()); // header only: the token never appears in a URL or a log line
            h.put("android-allow-cross-domain-redirect", "0");
            v.mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            v.mp.setDataSource(app, Uri.parse(url), h);
            v.mp.setLooping(true);
            v.mp.setOnPreparedListener(m -> v.prepared());
            v.mp.setOnErrorListener((m, w, e) -> { v.release(); return true; });
            v.mp.prepareAsync();
        } catch (Throwable t) {
            v.release();
        }
    }

    private static boolean requestFocus() {
        if (focus) return true;
        if (am == null) return false;
        focus = am.requestAudioFocus(FL, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        return focus;
    }

    private static void abandonFocus() {
        if (focus && am != null) { am.abandonAudioFocus(FL); }
        focus = false;
    }

    /** One MediaPlayer with its own fade; `lvl` is the absolute MediaPlayer volume. */
    private static final class Voice implements Runnable {
        final String key;
        final MediaPlayer mp = new MediaPlayer();
        float vol, lvl, from, to;
        long t0, dur, at;
        boolean ready, released, leaving;

        Voice(String key, float vol) { this.key = key; this.vol = vol; }

        void prepared() {
            if (released) return;
            ready = true;
            apply();
            try { if (at > 0) mp.seekTo((int) at); mp.start(); } catch (Throwable t) { release(); return; }
            if (!leaving) fade(vol, FADE_IN);
        }

        void fade(float target, long ms) {
            H.removeCallbacks(this);
            from = lvl; to = target; t0 = SystemClock.uptimeMillis(); dur = ms;
            run();
        }

        @Override public void run() {
            if (released) return;
            long e = SystemClock.uptimeMillis() - t0;
            lvl = ThemeLogic.fade(from, to, e, dur);
            apply();
            if (e >= dur) { if (to <= 0f) release(); return; }
            H.postDelayed(this, 40);
        }

        void apply() {
            if (!ready || released) return;
            try { mp.setVolume(lvl, lvl); } catch (Throwable ignored) {}
        }

        void release() {
            if (released) return;
            released = true;
            H.removeCallbacks(this);
            try { mp.release(); } catch (Throwable ignored) {}
            if (cur == this) { cur = null; abandonFocus(); }
        }
    }
}
