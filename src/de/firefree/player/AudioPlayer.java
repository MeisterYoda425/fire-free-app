package de.firefree.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.wifi.WifiManager;
import android.os.PowerManager;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Music and audiobook playback for the whole process (singleton, lives as long as the process; AudioService keeps the process
 * alive while playing). Everything that touches MediaPlayer runs on the main thread; network calls run on one worker thread.
 * Direct stream with the Authorization header (no token in any URL), one forced transcode retry, gapless via setNextMediaPlayer,
 * progress reports to Jellyfin (/Sessions/Playing, Progress, Stopped), audio focus and a MediaSession for the remote's keys.
 */
final class AudioPlayer {
    // ------------------------------------------------------------------ track
    static final class Track {
        final Jf.Item it;
        JSONObject raw;
        String title, artist, album, container, codec, genre;
        long runMs, size, bitrate;
        int bits, hz, channels, plays;
        boolean transcoded; // set after the direct stream failed: Info and the quality badge say so
        boolean retried;    // the direct stream failed once and was tried again (a Wi-Fi change is no reason to transcode)
        // audiobook parts
        String bookId;
        int bookIndex;           // index of this file in the book
        long bookOffsetMs, bookTotalMs;
        long[] chapMs = new long[0];
        String[] chapName = new String[0];
        /** Loudness correction from Jellyfin (dB): NormalizationGain of the track and AlbumNormalizationGain; NaN = not analysed. */
        double gainDb = Double.NaN, albumGainDb = Double.NaN;

        Track(Jf.Item it, JSONObject raw) { this.it = it; fill(raw); }

        static Track of(JSONObject o) { return new Track(Jf.item(o), o); }

        String id() { return it.id; }

        /** (Re)reads everything that the item JSON offers; later, fuller answers just call it again. */
        void fill(JSONObject o) {
            if (o == null) return;
            raw = o;
            title = o.optString("Name");
            JSONArray ar = o.optJSONArray("Artists");
            artist = ar != null && ar.length() > 0 ? ar.optString(0) : o.optString("AlbumArtist", "");
            album = o.optString("Album", "");
            runMs = o.optLong("RunTimeTicks") / Lyrics.MS;
            container = o.optString("Container", "");
            JSONArray g = o.optJSONArray("Genres");
            genre = g != null && g.length() > 0 ? g.optString(0) : "";
            JSONObject ud = o.optJSONObject("UserData");
            if (ud != null) plays = ud.optInt("PlayCount");
            JSONArray ms = o.optJSONArray("MediaSources");
            if (ms != null && ms.length() > 0) {
                JSONObject m = ms.optJSONObject(0);
                size = m.optLong("Size");
                bitrate = m.optLong("Bitrate");
                if (container.isEmpty()) container = m.optString("Container", "");
                JSONArray st = m.optJSONArray("MediaStreams");
                for (int i = 0; st != null && i < st.length(); i++) {
                    JSONObject s = st.optJSONObject(i);
                    if (s != null && "Audio".equals(s.optString("Type"))) {
                        codec = s.optString("Codec", "");
                        bits = s.optInt("BitDepth");
                        hz = s.optInt("SampleRate");
                        channels = s.optInt("Channels");
                        if (s.optLong("BitRate") > 0) bitrate = s.optLong("BitRate");
                        break;
                    }
                }
            }
            if (o.has("NormalizationGain")) gainDb = o.optDouble("NormalizationGain", Double.NaN);
            if (o.has("AlbumNormalizationGain")) albumGainDb = o.optDouble("AlbumNormalizationGain", Double.NaN);
            else if (o.has("LUFS") && Double.isNaN(gainDb)) { double l = o.optDouble("LUFS", Double.NaN); if (!Double.isNaN(l)) gainDb = -18 - l; } // older servers
            JSONArray ch = o.optJSONArray("Chapters");
            if (ch != null && ch.length() > 1) {
                chapMs = new long[ch.length()];
                chapName = new String[ch.length()];
                for (int i = 0; i < ch.length(); i++) {
                    JSONObject c = ch.optJSONObject(i);
                    chapMs[i] = c == null ? 0 : c.optLong("StartPositionTicks") / Lyrics.MS;
                    chapName[i] = c == null ? "" : c.optString("Name", "");
                }
            }
        }

        boolean isBook() { return bookId != null; }

        /** Short quality text: "FLAC 24/96", "MP3 320". */
        String badge() { return transcoded ? "Transkodiert" : AudioLogic.badge(codec, bits, hz, (int) Math.round(bitrate / 1000.0)); }

        /** Can Android's MediaPlayer play this as it is? Unknown containers go to the server for conversion. */
        boolean directOk() {
            String c = codec == null ? "" : codec.toLowerCase(java.util.Locale.ROOT);
            String k = container == null ? "" : container.toLowerCase(java.util.Locale.ROOT);
            boolean codecOk = c.isEmpty() || c.equals("flac") || c.equals("mp3") || c.equals("aac") || c.equals("vorbis") || c.equals("opus")
                    || c.startsWith("pcm") || c.equals("mp2");
            boolean boxOk = k.isEmpty() || k.contains("flac") || k.contains("mp3") || k.contains("m4a") || k.contains("m4b") || k.contains("mp4")
                    || k.contains("ogg") || k.contains("opus") || k.contains("wav") || k.contains("aac") || k.contains("mka") || k.contains("matroska");
            return codecOk && boxOk;
        }
    }

    interface Listener {
        /** what: TRACK (another track), STATE (play/pause/error), QUEUE (queue changed). Always on the main thread. */
        void changed(int what);
    }

    static final int TRACK = 1, STATE = 2, QUEUE = 4;

    // ------------------------------------------------------------------ singleton
    private static AudioPlayer inst;

    static synchronized AudioPlayer get(Context c, Jf jf) {
        if (inst == null) { inst = new AudioPlayer(c.getApplicationContext(), jf); inst.io.execute(inst::restoreQueue); } // file + JSON off the main thread
        return inst;
    }

    /** The player if it exists (views must not create it just to look). */
    static synchronized AudioPlayer peek() { return inst; }

    // ------------------------------------------------------------------ state
    private final Context app;
    final Jf jf;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-audio-net"); t.setDaemon(true); return t; });
    private final AudioManager am;
    private final MediaSession session;
    private final List<Listener> listeners = new ArrayList<>();
    final AudioLogic.Queue<Track> q = new AudioLogic.Queue<>(new Random());

    private MediaPlayer mp, nextMp;
    /** Crossfade: the old track fading out (mp already is the new one, fading in). null = no crossfade running. */
    private MediaPlayer fadeMp;
    /** nextMp is chained with setNextMediaPlayer (gapless); false while it waits for a crossfade start. */
    private boolean chained;
    /** Crossfade length (s) planned into nextMp, 0 = gapless/plain switch. Decided when nextMp is made. */
    private int nextFade;
    private long fadeStart, fadeLen;
    /** Volume factors of the crossfade: mp (fading in) and fadeMp (fading out). */
    private float rampIn = 1f, rampOut;
    /** Playback speed (0.5..2, steps of 0.05) for music and for audiobooks, and whether the pitch stays (else it follows the speed). */
    private float speedMusic, speedBook;
    private boolean paramsDirty;
    private int nextIdx = -1;
    private boolean prepared, nextReady, want, lostFocus, duck, ended;
    private long pendingStart;
    /** Last position read from a healthy player (tick, pause, UI): what a retry after an error starts from. */
    private long lastPosMs;
    /** Offset of a stream that the server started at an offset itself (transcoded retry): the player clock then runs from 0. */
    private long baseMs;
    /** Seek that is still on its way (-1 = none): reported as the position so nothing saves or shows 0 meanwhile. */
    private long seekTarget = -1, seekAt;
    private int errors;
    private long lastReport;
    String error = "";
    /** After the queue ends, similar tracks (Jellyfin instant mix) play on. Pref "autoMix", default on. */
    boolean autoMix;
    /** Audiobook jump distances in seconds (prefs "abBack", "abFwd"). */
    int backSec = 30, fwdSec = 30;

    private AudioPlayer(Context c, Jf jf) {
        app = c;
        this.jf = jf;
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        autoMix = jf.prefs.getBoolean("autoMix", true);
        backSec = jf.prefs.getInt("abBack", 30);
        fwdSec = jf.prefs.getInt("abFwd", 30);
        speedMusic = AudioLogic.clampSpeed(prefFloat(SPEED_MUSIC, 1f));
        speedBook = AudioLogic.clampSpeed(prefFloat(SPEED_BOOK, 1f));
        int sid = 0;
        try { sid = am.generateAudioSessionId(); } catch (Exception ignored) {}
        audioSession = sid > 0 ? sid : 0;
        fx = audioSession > 0 ? new AudioFx(jf.prefs, audioSession) : null;
        q.artistOf = t -> t.artist;
        q.albumOf = t -> t.raw == null ? t.album : t.raw.optString("AlbumId", t.album);
        session = new MediaSession(c, "FireFreePlayer");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onStop() { stop(); }
            @Override public void onSeekTo(long pos) { seekTo(pos); }
            @Override public void onFastForward() { skipBy(fwdSec * 1000L); }
            @Override public void onRewind() { skipBy(-backSec * 1000L); }
            @Override public void onSkipToQueueItem(long id) { jumpTo((int) id); }
        });
        try {
            Intent open = new Intent(c, PhoneActivity.isTv(c) ? MainActivity.class : PhoneActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("openNowPlaying", true);
            session.setSessionActivity(android.app.PendingIntent.getActivity(c, 1, open,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE));
        } catch (Exception ignored) {}
        AudioService.ensureChannel(c); // with an activity in front: Android 13+ asks for the notification permission once
        // headphones / Bluetooth gone: pause instead of playing out loud (registered once, the singleton lives as long as the process)
        c.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) { main.post(() -> { if (want) pause(); }); }
        }, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
        WifiManager.WifiLock wl = null;
        try { if (wm != null) { wl = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ff-audio"); wl.setReferenceCounted(false); } } catch (Exception ignored) {}
        wifi = wl;
    }

    // ------------------------------------------------------------------ settings (prefs file "jf", keys as in PhoneSettings)
    /** pref_speed_music / pref_speed_book: Float 0.5..2.0 (steps of 0.05), default 1. pref_pitch_follow: Boolean, false (default) = keep pitch. */
    static final String SPEED_MUSIC = "pref_speed_music", SPEED_BOOK = "pref_speed_book", PITCH_FOLLOW = "pref_pitch_follow";

    /** Tolerant reads: a value stored with another type (Int/String/Float) must never stop playback with a ClassCastException. */
    private int prefInt(String k, int def) {
        Object v = jf.prefs.getAll().get(k);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) try { return Integer.parseInt(((String) v).trim()); } catch (NumberFormatException ignored) {}
        return def;
    }

    private float prefFloat(String k, float def) {
        Object v = jf.prefs.getAll().get(k);
        if (v instanceof Number) return ((Number) v).floatValue();
        if (v instanceof String) try { return Float.parseFloat(((String) v).trim()); } catch (NumberFormatException ignored) {}
        return def;
    }

    private boolean prefBool(String k, boolean def) {
        Object v = jf.prefs.getAll().get(k);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) return Boolean.parseBoolean(((String) v).trim());
        return def;
    }

    /** One audio session for every MediaPlayer of this player (gapless next and crossfade too): one equalizer covers them all. 0 = none. */
    private final int audioSession;
    /** Equalizer / bass boost, null when no session could be made; fx.supported() false on devices without the effect. */
    final AudioFx fx;

    /** pref_replaygain: Int 0 = Aus, 1 = Titel, 2 = Album (default). pref_replaygain_preamp: Float dB (0 or -6). pref_smart_shuffle: Boolean, default true. */
    static final String RG = "pref_replaygain", RG_PREAMP = "pref_replaygain_preamp", SMART_SHUFFLE = "pref_smart_shuffle";

    int gainMode() { int m = prefInt(RG, AudioLogic.RG_ALBUM); return m < 0 || m > 2 ? AudioLogic.RG_ALBUM : m; }
    float preampDb() { return prefFloat(RG_PREAMP, 0f); }

    /** Changes the loudness mode / pre-amp and applies it at once (all players). */
    void setGain(int mode, float preampDb) {
        jf.prefs.edit().putInt(RG, mode).putFloat(RG_PREAMP, preampDb).apply();
        gMp = gainOf(q.current());
        gNext = gainOf(nextTrack());
        setVol(duck ? .25f : 1f);
        fire(STATE);
    }

    /** Volume factor of a track (never above 1), from its Jellyfin loudness value. */
    private float gainOf(Track t) {
        if (t == null) return 1f;
        int m = gainMode();
        return AudioLogic.gainFactor(m, AudioLogic.pickGain(m, t.gainDb, t.albumGainDb), m == AudioLogic.RG_OFF ? 0 : preampDb());
    }

    /** Loudness factors of the players: mp (current), fadeMp (old track of a crossfade), nextMp (prepared next). */
    private float gMp = 1f, gFade = 1f, gNext = 1f;

    boolean smartShuffle() { return prefBool(SMART_SHUFFLE, true); }

    void setSmartShuffle(boolean on) {
        jf.prefs.edit().putBoolean(SMART_SHUFFLE, on).apply();
        if (q.shuffle) { q.setShuffle(false); applyShuffleKeys(); q.setShuffle(true); dropNext(); maybePrepareNext(); fire(QUEUE | STATE); }
    }

    private void applyShuffleKeys() {
        boolean on = smartShuffle();
        q.artistOf = on ? t -> t.artist : null;
        q.albumOf = on ? t -> t.raw == null ? t.album : t.raw.optString("AlbumId", t.album) : null;
    }

    /** Minutes of the sleep timer to start directly (setting "Einschlaftimer"), 0 = ask (show the choice). */
    int defaultSleepMinutes() { return Math.max(0, prefInt(PhoneSettings.SLEEP_DEFAULT, 0)); }

    /** Keeps Wi-Fi awake while music streams with the screen off (the CPU is held by each MediaPlayer's wake mode). */
    private final WifiManager.WifiLock wifi;

    private void syncWifi() {
        if (wifi == null) return;
        boolean on = playing() || (want && loading());
        try { if (on && !wifi.isHeld()) wifi.acquire(); else if (!on && wifi.isHeld()) wifi.release(); } catch (Exception ignored) {}
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    private void fire(int what) {
        syncWifi();
        if ((what & (TRACK | QUEUE)) != 0) saveQueue(true);
        else if ((what & STATE) != 0 && !want) saveQueue(false); // paused: the position
        for (Listener l : new ArrayList<>(listeners)) l.changed(what);
        publish();
    }

    // ------------------------------------------------------------------ queue across restarts (like Symfonium)
    // queue.json in the app files: the tracks in play order (their item JSON), the place and shuffle; the position goes to prefs.
    // Restored paused when the player is created, so "Läuft gerade" and the mini player show the last song after a restart.
    private static final String QFILE = "queue.json";

    private final Runnable writeQueue = this::writeQueueNow;
    private final ExecutorService qio = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-queue"); t.setDaemon(true); return t; });

    private void saveQueue(boolean full) {
        Track cur = q.current();
        if (cur == null) { qio.execute(() -> new java.io.File(app.getFilesDir(), QFILE).delete()); return; } // stopped: nothing to bring back
        if (cur.isBook()) return; // audiobooks keep their own place (bk_)
        jf.prefs.edit().putLong("q_pos", positionMs()).apply();
        if (!full) return;
        main.removeCallbacks(writeQueue); // edits in a row (adding a whole album) write once
        main.postDelayed(writeQueue, 2000);
    }

    private void writeQueueNow() {
        if (q.current() == null) return;
        final List<Track> l = q.inOrder();
        final int at = q.orderPos(), rep = q.repeat;
        final boolean sh = q.shuffle;
        qio.execute(() -> {
            try {
                JSONArray a = new JSONArray();
                for (Track t : l) if (t.raw != null) a.put(t.raw);
                String s = new JSONObject().put("at", at).put("shuffle", sh).put("repeat", rep).put("t", a).toString();
                java.io.File f = new java.io.File(app.getFilesDir(), QFILE + ".tmp");
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                if (!f.renameTo(new java.io.File(app.getFilesDir(), QFILE))) f.delete();
            } catch (Exception ignored) { /* the queue is a convenience; playing goes on */ }
        });
    }

    private void restoreQueue() {
        try {
            java.io.File f = new java.io.File(app.getFilesDir(), QFILE);
            if (!f.exists() || !jf.connected()) return;
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { int n = 0; while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; } }
            JSONObject o = new JSONObject(new String(b, java.nio.charset.StandardCharsets.UTF_8));
            JSONArray a = o.optJSONArray("t");
            List<Track> l = new ArrayList<>();
            for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) l.add(Track.of(a.optJSONObject(i)));
            if (l.isEmpty()) return;
            final int at = o.optInt("at"), rep = o.optInt("repeat", AudioLogic.REPEAT_OFF);
            final boolean sh = o.optBoolean("shuffle");
            main.post(() -> {
                if (q.current() != null) return; // something was started meanwhile
                q.restore(l, at, sh);
                q.repeat = rep;
                pendingStart = Math.max(0, jf.prefs.getLong("q_pos", 0));
                Track c = q.current();
                if (c != null && c.runMs > 0 && pendingStart > c.runMs - 2000) pendingStart = 0;
                fire(TRACK | QUEUE);
            });
        } catch (Exception e) { android.util.Log.w("ffaudio", "queue restore: " + e); }
    }

    // ------------------------------------------------------------------ queries
    Track current() { return q.current(); }
    boolean hasTrack() { return q.current() != null; }
    /** True while sound is (or should be) running. */
    boolean playing() { return mp != null && prepared && want && !lostFocus; }
    boolean wantsPlay() { return want; }
    boolean loading() { return mp != null && !prepared && error.isEmpty(); }
    boolean shuffle() { return q.shuffle; }
    int repeat() { return q.repeat; }

    /** Playback speed of what plays now: the audiobook speed for a book, else the music speed (1 = normal). */
    float speed() { Track t = q.current(); return t != null && t.isBook() ? speedBook : speedMusic; }

    /** True: the pitch stays when the speed changes (default); false: it follows the speed like a tape. */
    boolean keepPitch() { return !prefBool(PITCH_FOLLOW, false); } // read live: the video player's menu sets the same pref

    /**
     * Sets the speed (clamped to 0.5..2.0, rounded to steps of 0.05) for the kind that plays now (audiobook or music; music when nothing
     * is loaded) and the pitch mode (shared), stores both and applies them at once while playing. Paused: only stored, applied at the
     * next start (setPlaybackParams starts a paused player on some devices). Fires STATE.
     */
    void setSpeed(float speed, boolean keepPitch) {
        float s = AudioLogic.clampSpeed(speed);
        Track t = q.current();
        boolean book = t != null && t.isBook();
        if (book) speedBook = s; else speedMusic = s;
        jf.prefs.edit().putFloat(book ? SPEED_BOOK : SPEED_MUSIC, s).putBoolean(PITCH_FOLLOW, !keepPitch).apply();
        paramsDirty = true;
        if (playing()) { applyParams(mp); applyParams(fadeMp); }
        fire(STATE);
    }

    /** setPlaybackParams on a running player (never on a waiting or paused one: on some devices it would start it). */
    private void applyParams(MediaPlayer p) {
        if (p == null) return;
        float s = speed();
        boolean keep = keepPitch();
        try { p.setPlaybackParams(new PlaybackParams().setSpeed(s).setPitch(keep ? 1f : s)); }
        catch (Exception e) { try { p.setPlaybackParams(new PlaybackParams().setSpeed(s)); } catch (Exception ignored) {} }
        if (p == mp) paramsDirty = false;
    }

    /** Every start of mp goes through here: start, then the speed (a fresh player at speed 1 needs no call). */
    private void startPlayer(MediaPlayer p) {
        p.start();
        if (speed() != 1f || paramsDirty) applyParams(p);
    }

    long positionMs() {
        if (seekTarget >= 0 && SystemClock.elapsedRealtime() - seekAt < 3000) return seekTarget;
        if (mp != null && prepared) {
            try { lastPosMs = baseMs + mp.getCurrentPosition(); } catch (Exception ignored) {}
            return lastPosMs;
        }
        return pendingStart;
    }

    // ---- smooth clock for the lyrics (asked every frame): the player's position is read at most every 120 ms (binder call, steps
    // of ~20-50 ms); in between it runs on from the last anchor at the playback speed, drifting gently toward the real value.
    private long anchorPos = -1, anchorAt, realAt, lastSmooth;

    /** Position for animations: interpolated with uptimeMillis × speed while playing, never backwards except on a real jump. */
    long smoothPositionMs() {
        long now = SystemClock.uptimeMillis();
        if (!playing() || seekTarget >= 0) { anchorPos = -1; return lastSmooth = positionMs(); }
        float sp = speed();
        if (anchorPos < 0) { anchorPos = positionMs(); anchorAt = realAt = now; return lastSmooth = anchorPos; }
        long est = anchorPos + (long) ((now - anchorAt) * sp);
        if (now - realAt >= 120) {
            realAt = now;
            long real = positionMs(), d = real - est;
            if (Math.abs(d) > 300) { anchorPos = real; anchorAt = now; return lastSmooth = real; } // seek, new track, stall
            anchorPos = est + d / 4; // drift correction spread over the next reads, no visible step
            anchorAt = now;
            est = anchorPos;
        }
        if (est < lastSmooth && lastSmooth - est < 300) est = lastSmooth;
        return lastSmooth = est;
    }

    long durationMs() {
        Track t = q.current();
        if (mp != null && prepared && baseMs == 0) { try { int d = mp.getDuration(); if (d > 0) return d; } catch (Exception ignored) {} }
        return t == null ? 0 : t.runMs;
    }

    /** Position across a whole audiobook (all files), else the position in the track. */
    long bookPositionMs() { Track t = q.current(); return t == null ? 0 : t.bookOffsetMs + positionMs(); }

    /** Tracks that play after the current one, in play order. */
    List<Track> upcoming() {
        List<Track> r = new ArrayList<>();
        for (int i : q.upcoming()) r.add(q.items.get(i));
        return r;
    }

    /** Index of the chapter playing now (inside the file's chapters), -1 when the file has none. */
    int chapter() {
        Track t = q.current();
        return t == null || t.chapMs.length == 0 ? -1 : AudioLogic.chapterAt(t.chapMs, positionMs());
    }

    // ------------------------------------------------------------------ commands
    /** Replaces the queue and plays `start` (an index of `tracks`), optionally shuffled, optionally from `startMs`. */
    void playList(List<Track> tracks, int start, boolean shuffle, long startMs) {
        if (tracks.isEmpty()) return;
        reportStop();
        Track first = tracks.get(Math.max(0, Math.min(start, tracks.size() - 1)));
        if (first.isBook()) q.repeat = AudioLogic.REPEAT_OFF; // repeat set for music must not loop an audiobook file
        applyShuffleKeys();
        q.set(tracks, start, shuffle);
        errors = 0;
        ended = false;
        loadCurrent(startMs, true);
        fire(TRACK | QUEUE);
    }

    void playList(List<Track> tracks, int start, boolean shuffle) { playList(tracks, start, shuffle, 0); }

    void play() {
        if (q.current() == null) return;
        if (ended) { ended = false; loadCurrent(0, true); fire(TRACK | STATE); return; }
        want = true;
        if (!focus()) { want = false; fire(STATE); return; }
        if (mp != null && prepared) {
            try { startPlayer(mp); } catch (Exception e) { loadCurrent(positionMs(), true); }
            report("Progress", "Unpause");
            maybePrepareNext();
            watchFade();
        } else if (mp == null) loadCurrent(pendingStart, true);
        AudioService.sync(app, this);
        scheduleTick();
        fire(STATE);
    }

    void pause() {
        want = false;
        endFade(); // a running crossfade ends: the old track stops, the new one stays (at full volume on resume)
        if (mp != null && prepared) { try { mp.pause(); } catch (Exception ignored) {} }
        report("Progress", "Pause");
        saveBook();
        AudioService.sync(app, this);
        fire(STATE);
    }

    void toggle() { if (want && !lostFocus) pause(); else play(); }

    void stop() {
        clearSleep();
        reportStop();
        saveBook();
        want = false;
        releaseAll();
        q.set(new ArrayList<Track>(), 0, false);
        pendingStart = 0;
        error = "";
        am.abandonAudioFocus(focusL);
        AudioService.sync(app, this);
        fire(TRACK | STATE | QUEUE);
    }

    /** Next track (or, in an audiobook file with chapters, the next chapter). */
    void next() {
        Track t = q.current();
        if (t == null) return;
        if (t.chapMs.length > 0) {
            int c = AudioLogic.chapterAt(t.chapMs, positionMs());
            if (c + 1 < t.chapMs.length) { seekTo(t.chapMs[c + 1]); return; }
        }
        if (q.peekNext(false) < 0) {
            if (!t.isBook() && autoMix) { appendMixThen(false); return; }
            return;
        }
        reportStop();
        q.advance(false);
        errors = 0;
        loadCurrent(0, true);
        fire(TRACK | QUEUE);
    }

    /** Restarts the track after 3 s, else the previous one (in a chapter list: previous chapter). */
    void prev() {
        Track t = q.current();
        if (t == null) return;
        // chapters step back inside the file; at its very start "back" goes to the previous file, like without chapters
        if (t.chapMs.length > 0 && !(positionMs() <= 3000 && hasPrevious())) { seekTo(AudioLogic.chapterBack(t.chapMs, positionMs())); return; }
        if (positionMs() > 3000 || !hasPrevious()) { seekTo(0); return; }
        reportStop();
        q.back();
        loadCurrent(0, true);
        fire(TRACK | QUEUE);
    }

    private boolean hasPrevious() { return q.repeat == AudioLogic.REPEAT_ALL || indexInOrder() > 0; }

    private int indexInOrder() { return q.items.size() - q.upcoming().size() - 1; }

    /** Plays queue item `itemIdx` now (the queue list). */
    void jumpTo(int itemIdx) {
        if (itemIdx < 0 || itemIdx >= q.items.size()) return;
        reportStop();
        q.jump(itemIdx);
        errors = 0;
        loadCurrent(0, true);
        fire(TRACK | QUEUE);
    }

    void seekTo(long ms) {
        Track t = q.current();
        if (t == null) return;
        long d = durationMs();
        ms = Math.max(0, d > 0 ? Math.min(ms, d - 500) : ms);
        pendingStart = ms;
        if (viaServer(t)) {
            // converted stream: the server has to start it again at the new place. Debounced, so a run of skips is one reload.
            seekTarget = ms;
            seekAt = SystemClock.elapsedRealtime();
            main.removeCallbacks(seekReload);
            reloadTrack = t;
            main.postDelayed(seekReload, 300);
            fire(STATE);
            return;
        }
        endFade();
        if (mp != null && prepared) {
            try { mp.seekTo((int) ms); seekTarget = ms; seekAt = SystemClock.elapsedRealtime(); } catch (Exception ignored) {}
        }
        reportTick();
        watchFade();
        fire(STATE);
    }

    private boolean viaServer(Track t) { return t.transcoded || (!t.directOk() && local(t) == null); }

    private Track reloadTrack;
    private final Runnable seekReload = () -> {
        Track t = reloadTrack;
        reloadTrack = null;
        if (t == null || q.current() != t) return;
        loadCurrent(pendingStart, want);
    };

    void skipBy(long deltaMs) { seekTo(positionMs() + deltaMs); }

    void setShuffle(boolean on) {
        applyShuffleKeys();
        q.setShuffle(on);
        dropNext();
        maybePrepareNext();
        fire(QUEUE | STATE);
    }

    /** off -> all -> one -> off. */
    void cycleRepeat() {
        q.repeat = (q.repeat + 1) % 3;
        if (mp != null) { try { mp.setLooping(loops()); } catch (Exception ignored) {} }
        dropNext();
        maybePrepareNext();
        fire(STATE | QUEUE);
    }

    void setAutoMix(boolean on) {
        autoMix = on;
        jf.prefs.edit().putBoolean("autoMix", on).apply();
        fire(QUEUE);
    }

    void playNext(Track t) { q.insertNext(t); dropNext(); maybePrepareNext(); fire(QUEUE); }
    /** Repeat-all: the prepared next was the wrap to the first track; after an append it may be wrong, hence resyncNext. */
    void addToQueue(Track t) { Track b = nextTrack(); q.append(t); resyncNext(b); fire(QUEUE); }

    /** Adds several tracks at the end; starts them when nothing plays. */
    void addAll(List<Track> l) {
        if (l.isEmpty()) return;
        if (q.current() == null) { playList(l, 0, false); return; }
        Track b = nextTrack();
        for (Track t : l) q.append(t);
        resyncNext(b);
        fire(QUEUE);
    }

    /** Removes queue entry `itemIdx` (an index into q.items, never the playing one). The prepared gapless player stays when it is still right. */
    boolean remove(int itemIdx) {
        Track before = nextTrack();
        if (!q.remove(itemIdx)) return false;
        resyncNext(before);
        fire(QUEUE);
        return true;
    }

    /** Moves an upcoming track: `from` and `to` are positions in upcoming() (0 = plays right after the current one). */
    boolean move(int from, int to) {
        Track before = nextTrack();
        if (!PhoneQueueOps.move(q, from, to)) return false;
        resyncNext(before);
        fire(QUEUE);
        return true;
    }

    /** Undo of a remove: puts `t` back at position `upPos` of upcoming(). */
    void reinsert(int upPos, Track t) {
        Track before = nextTrack();
        q.insertAt(upPos, t);
        resyncNext(before);
        fire(QUEUE);
    }

    /** "Warteschlange leeren": everything after the current track goes (the current one keeps playing). */
    void clearUpcoming() {
        dropNext();
        q.clearUpcoming();
        maybePrepareNext();
        fire(QUEUE);
    }

    /** The track the prepared gapless player holds, null when there is none. */
    private Track nextTrack() { return nextMp != null && nextIdx >= 0 && nextIdx < q.items.size() ? q.items.get(nextIdx) : null; }

    /** After the queue changed: item indexes moved, so keep the prepared next player only when it still is the next track. */
    private void resyncNext(Track before) {
        if (before != null) {
            int ni = q.peekNext(true);
            if (ni >= 0 && ni < q.items.size() && q.items.get(ni) == before) nextIdx = ni; else dropNext();
        }
        maybePrepareNext();
    }

    // ------------------------------------------------------------------ sleep timer
    /** The timer fades out over the last 30 s (only the player's volume). */
    static final long SLEEP_FADE_MS = 30_000;
    /** "Ende des Kapitels": pauses when the position reaches this (ms in the file), -1 = not this mode. */
    private long sleepChapEnd = -1;
    private Track sleepChapTrack;
    private long sleepAt;          // elapsedRealtime at which the timer ends (timed mode), 0 = none
    private boolean sleepEnd;      // "Ende des Titels"
    private float fade = 1f;       // factor of the fade-out, applied to the MediaPlayer volume only (never the system volume)

    /** 0 = timer off, 1 = pauses after a set time, 2 = pauses when the current track ends, 3 = at the end of the chapter. */
    int sleepMode() { return sleepChapEnd >= 0 ? 3 : sleepEnd ? 2 : sleepAt != 0 ? 1 : 0; }

    /** Time until the timer pauses the music (ms of playing time at the current speed), -1 when it is off. */
    long sleepLeftMs() {
        if (sleepChapEnd >= 0) return (long) (Math.max(0, sleepChapEnd - positionMs()) / Math.max(.5f, speed()));
        if (sleepEnd) return (long) (Math.max(0, durationMs() - positionMs()) / Math.max(.5f, speed()));
        return sleepAt == 0 ? -1 : Math.max(0, sleepAt - SystemClock.elapsedRealtime());
    }

    /** Pauses after `minutes` (fading out over the last 5 s); 0 or less switches the timer off. */
    void sleepIn(int minutes) {
        clearSleep();
        maybePrepareNext();
        if (minutes <= 0) return;
        sleepAt = SystemClock.elapsedRealtime() + minutes * 60_000L;
        main.post(sleepTick);
        AudioService.sync(app, this); // the notification gets its "+10 Min." button
    }

    /** Pauses when the current track has played to its end (no gapless chaining into the next one). */
    void sleepAtEndOfTrack() {
        clearSleep();
        if (q.current() == null) return;
        sleepEnd = true;
        if (mp != null) { try { mp.setLooping(false); } catch (Exception ignored) {} }
        dropNext();
        main.post(sleepTick);
        AudioService.sync(app, this);
    }

    /**
     * Audiobook: pauses at the end of the chapter that plays now. A file without chapters (or in its last chapter) is the
     * "end of track" mode. The end is a position, so speed changes and seeks inside the chapter count correctly.
     */
    void sleepAtEndOfChapter() {
        Track t = q.current();
        if (t == null) return;
        int c = t.chapMs.length > 0 ? AudioLogic.chapterAt(t.chapMs, positionMs()) : -1;
        if (c < 0 || c + 1 >= t.chapMs.length) { sleepAtEndOfTrack(); return; }
        clearSleep();
        sleepChapEnd = t.chapMs[c + 1];
        sleepChapTrack = t;
        main.post(sleepTick);
        AudioService.sync(app, this);
    }

    void cancelSleep() { clearSleep(); maybePrepareNext(); AudioService.sync(app, this); fire(STATE); }

    /** "+10 Min." (notification): a running timed sleep gets `minutes` more (also out of its fade); other modes become a timed one. */
    void sleepExtend(int minutes) {
        long left = sleepMode() == 1 ? sleepLeftMs() : sleepLeftMs() < 0 ? 0 : sleepLeftMs();
        sleepIn(0);
        sleepAt = SystemClock.elapsedRealtime() + Math.max(0, left) + minutes * 60_000L;
        main.post(sleepTick);
        AudioService.sync(app, this);
        fire(STATE);
    }

    private void clearSleep() {
        boolean was = sleepEnd;
        sleepAt = 0;
        sleepEnd = false;
        sleepChapEnd = -1;
        main.removeCallbacks(sleepTick);
        if (was && mp != null) { try { mp.setLooping(loops()); } catch (Exception ignored) {} }
        if (fade < 1f) { fade = 1f; setVol(duck ? .25f : 1f); }
    }

    /** Repeat-one loops inside the player, except while the sleep timer waits for the end of the track (it needs the completion). */
    private boolean loops() { return q.repeat == AudioLogic.REPEAT_ONE && !sleepEnd; }

    private final Runnable sleepTick = new Runnable() {
        @Override public void run() {
            if (sleepAt == 0 && !sleepEnd && sleepChapEnd < 0) return;
            if (sleepChapEnd >= 0) {
                Track ct = q.current();
                if (ct != sleepChapTrack) { cancelSleep(); return; } // another file plays: that chapter is gone
                long pos = positionMs();
                if (pos > sleepChapEnd + 2000) { int c = AudioLogic.chapterAt(ct.chapMs, pos); sleepChapEnd = c + 1 < ct.chapMs.length ? ct.chapMs[c + 1] : ct.runMs; } // jumped ahead: end of that chapter
            }
            long left = sleepLeftMs();
            if (!sleepEnd && left <= 0) { sleepDone(); return; }
            long len = sleepEnd ? 8000 : SLEEP_FADE_MS; // the end of a song only gets a short fade, the timer and a chapter the long one
            float f = want && left < len ? Math.max(0f, left / (float) len) : 1f;
            f = f * f * (3 - 2 * f); // smooth start and end of the fade
            if (Math.abs(f - fade) > .002f) { fade = f; setVol(duck ? .25f : 1f); }
            main.postDelayed(this, want && left < len + 600 ? 80 : 500); // paused: no fade runs, a slow check is enough
        }
    };

    private void sleepDone() {
        sleepAt = 0;
        sleepEnd = false;
        sleepChapEnd = -1;
        if (want) pause();
        fade = 1f;
        setVol(duck ? .25f : 1f); // paused already: the next play starts at the normal volume
        fire(STATE);
    }

    // ------------------------------------------------------------------ MediaPlayer plumbing
    private String streamUrl(Track t, long startMs) {
        String id = t.id();
        if (viaServer(t))
            return Jf.base + "/Audio/" + id + "/universal?userId=" + jf.user() + "&deviceId=" + jf.deviceId + "&container=mp3&audioCodec=mp3"
                    + "&transcodingContainer=mp3&transcodingProtocol=http&maxStreamingBitrate=320000"
                    + (startMs > 0 ? "&startTimeTicks=" + startMs * Lyrics.MS : "");
        return Jf.base + "/Audio/" + id + "/stream?static=true";
    }

    /** Downloaded copy of the track (Downloads), null = stream. Not after a failure: then the server converts it. */
    private java.io.File local(Track t) {
        if (t.transcoded) return null;
        try { return Downloads.localFile(app, t.id()); } catch (Throwable e) { return null; }
    }

    private MediaPlayer newPlayer(Track t, boolean book, long startMs) throws Exception {
        MediaPlayer p = new MediaPlayer();
        if (audioSession > 0) { try { p.setAudioSessionId(audioSession); } catch (Exception ignored) {} }
        p.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK); // the CPU stays awake while this player plays (screen off); WAKE_LOCK in the manifest
        p.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(book ? AudioAttributes.CONTENT_TYPE_SPEECH : AudioAttributes.CONTENT_TYPE_MUSIC).build());
        Map<String, String> h = new HashMap<>();
        h.put("Authorization", jf.auth()); // header only: the token never appears in a URL or a log line
        h.put("android-allow-cross-domain-redirect", "0"); // a redirect to another host must not receive the token
        java.io.File f = local(t);
        if (f != null) p.setDataSource(f.getAbsolutePath()); // offline copy: no network, no header
        else p.setDataSource(app, Uri.parse(streamUrl(t, startMs)), h);
        p.setOnSeekCompleteListener(x -> { if (x == mp) seekTarget = -1; });
        p.setOnPreparedListener(this::onPrepared);
        p.setOnCompletionListener(this::onDone);
        p.setOnErrorListener(this::onError);
        return p;
    }

    private void loadCurrent(long startMs, boolean play) {
        Track t = q.current();
        releaseAll();
        if (t == null) return;
        error = "";
        ended = false;
        stopSent = false;
        pendingStart = startMs;
        lastPosMs = startMs;
        seekTarget = -1;
        baseMs = startMs > 0 && viaServer(t) ? startMs : 0; // transcoded: the URL carries the start, no seek afterwards
        want = play;
        if (play && !focus()) want = false;
        try {
            mp = newPlayer(t, t.isBook(), baseMs);
            gMp = gainOf(t);
            if (fx != null) fx.apply();
            mp.setLooping(loops());
            mp.prepareAsync();
        } catch (Exception e) {
            failed(t);
            return;
        }
        AudioService.sync(app, this);
        fire(STATE);
    }

    private void onPrepared(MediaPlayer p) {
        if (p == nextMp) {
            nextReady = true;
            if (nextFade > 0) watchFade(); // crossfade: started by fadeWatch near the end, not chained
            else if (mp != null && prepared && nextIdx >= 0) { try { mp.setNextMediaPlayer(nextMp); chained = true; } catch (Exception e) { dropNext(); } }
            return;
        }
        if (p != mp) { try { p.release(); } catch (Exception ignored) {} return; }
        prepared = true;
        Track t = q.current();
        if (pendingStart > 0 && baseMs == 0) {
            try { mp.seekTo((int) pendingStart); seekTarget = pendingStart; seekAt = SystemClock.elapsedRealtime(); } catch (Exception ignored) {}
        }
        if (want && !lostFocus) { try { startPlayer(mp); } catch (Exception ignored) {} }
        setVol(duck ? .25f : 1f);
        errors = 0;
        report("Playing");
        scheduleTick();
        maybePrepareNext();
        fire(STATE);
        if (t != null) publish();
    }

    private void onDone(MediaPlayer p) {
        if (p == fadeMp) { endFade(); return; } // the old track of a crossfade ran out
        if (p != mp) return;
        Track t = q.current();
        reportStopAt(t, t == null ? 0 : t.runMs);
        saveBookDone(t);
        boolean more = q.peekNext(true) >= 0;
        if (sleepEnd) { // sleep timer "Ende des Titels": the next track is loaded but stays paused
            sleepEnd = false;
            main.removeCallbacks(sleepTick);
            fade = 1f;
            if (more) { q.advance(true); loadCurrent(0, false); fire(TRACK | QUEUE); }
            else { ended = true; want = false; pendingStart = 0; AudioService.sync(app, this); fire(STATE); }
            return;
        }
        if (more && nextReady && nextMp != null && nextIdx >= 0 && nextIdx == q.peekNext(true)) {
            // gapless: the chained next player has already started by itself (unchained, e.g. a missed crossfade: start it now)
            boolean wasChained = chained;
            MediaPlayer old = mp;
            mp = nextMp;
            gMp = gNext;
            nextMp = null;
            nextReady = false;
            nextIdx = -1;
            chained = false;
            nextFade = 0;
            q.advance(true);
            try { old.release(); } catch (Exception ignored) {}
            prepared = true;
            stopSent = false;
            pendingStart = 0;
            lastPosMs = 0;
            baseMs = 0;
            seekTarget = -1;
            setVol(duck ? .25f : 1f);
            if (!wasChained) { try { startPlayer(mp); } catch (Exception e) { loadCurrent(0, true); fire(TRACK | QUEUE); return; } }
            else if (speed() != 1f || paramsDirty) applyParams(mp); // it is running now, so the speed can be set without starting anything
            report("Playing");
            maybePrepareNext();
            AudioService.sync(app, this); // the notification shows the new title
            fire(TRACK | QUEUE | STATE);
            return;
        }
        if (more) {
            q.advance(true);
            loadCurrent(0, true);
            fire(TRACK | QUEUE);
        } else if (t != null && !t.isBook() && autoMix && q.repeat == AudioLogic.REPEAT_OFF) {
            appendMixThen(true);
        } else {
            ended = true;
            want = false;
            pendingStart = 0;
            AudioService.sync(app, this);
            fire(STATE);
        }
    }

    private boolean onError(MediaPlayer p, int what, int extra) {
        if (p == fadeMp) { endFade(); return true; }
        if (p == nextMp) { dropNext(); return true; }
        if (p != mp) return true;
        Track t = q.current();
        if (t != null && !t.transcoded) { // first failure: once more the same way, then let the server convert it, from where we really were
            long from = prepared ? lastPosMs : pendingStart; // the failed player cannot tell its position any more
            if (!t.retried && local(t) == null) { t.retried = true; loadCurrent(from, want); return true; } // network hiccup: same stream again
            if (local(t) != null) { failed(t); return true; } // a downloaded file never switches to the server (it may be offline)
            t.transcoded = true;
            loadCurrent(from, want);
            fire(TRACK);
            return true;
        }
        failed(t);
        return true;
    }

    /** Unplayable track: say so, and try the next ones (at most three in a row). */
    private void failed(Track t) {
        errors++;
        error = "Dieser Titel lässt sich nicht abspielen.";
        releaseAll();
        if (errors < 3 && q.peekNext(false) >= 0) {
            q.advance(false);
            loadCurrent(0, want);
            fire(TRACK | QUEUE);
            return;
        }
        want = false;
        AudioService.sync(app, this);
        fire(STATE);
    }

    private void maybePrepareNext() {
        if (nextMp != null || fadeMp != null || mp == null || !prepared || !want || sleepEnd) return; // during a crossfade: after it
        if (q.repeat == AudioLogic.REPEAT_ONE) return; // the player loops by itself
        int i = q.peekNext(true);
        if (i < 0) return;
        Track t = q.items.get(i);
        int cf = crossfadeSec(q.current(), t);
        if (cf == 0 && !prefBool(PhoneSettings.GAPLESS, true)) return; // "Lückenlos" off: the next track loads when this one has ended
        try {
            nextMp = newPlayer(t, t.isBook(), 0);
            gNext = gainOf(t);
            setVol(duck ? .25f : 1f); // a chained next starts by itself: its loudness must be right before
            nextIdx = i;
            nextReady = false;
            chained = false;
            nextFade = cf;
            nextMp.prepareAsync();
        } catch (Exception e) {
            dropNext();
        }
    }

    /**
     * Crossfade seconds from `cur` into `n` (setting "Überblenden"), 0 = none. Only between different albums (by AlbumId; an unknown
     * album counts as different); the same album stays gapless. Never for audiobooks, repeat-one or the sleep timer's "end of track".
     * "Lückenlos" off does not switch a crossfade off: it only stops same-album chaining.
     */
    private int crossfadeSec(Track cur, Track n) {
        if (cur == null || n == null || cur.isBook() || n.isBook() || q.repeat == AudioLogic.REPEAT_ONE || sleepEnd) return 0;
        int s = prefInt(PhoneSettings.CROSSFADE, 0);
        if (s <= 0) return 0;
        String a = cur.raw == null ? "" : cur.raw.optString("AlbumId", ""), b = n.raw == null ? "" : n.raw.optString("AlbumId", "");
        if (!a.isEmpty() && a.equals(b)) return 0;
        return Math.min(s, 12);
    }

    private void dropNext() {
        main.removeCallbacks(fadeWatch);
        if (nextMp != null) {
            if (mp != null && chained) { try { mp.setNextMediaPlayer(null); } catch (Exception ignored) {} }
            try { nextMp.release(); } catch (Exception ignored) {}
        }
        nextMp = null;
        nextReady = false;
        nextIdx = -1;
        chained = false;
        nextFade = 0;
    }

    private void releaseAll() {
        main.removeCallbacks(seekReload);
        reloadTrack = null;
        killFade();
        dropNext();
        if (mp != null) { try { mp.release(); } catch (Exception ignored) {} }
        mp = null;
        prepared = false;
    }

    // ------------------------------------------------------------------ crossfade
    private void watchFade() { main.removeCallbacks(fadeWatch); if (nextFade > 0) main.post(fadeWatch); }

    /** Near the end of the track (in real time, so the speed counts) the prepared next track starts and the two cross over. */
    private final Runnable fadeWatch = new Runnable() {
        @Override public void run() {
            if (nextMp == null || !nextReady || nextFade <= 0 || fadeMp != null || mp == null || !prepared || !want || lostFocus) return;
            long dur = durationMs(), pos = positionMs();
            if (dur <= 0) { main.postDelayed(this, 1000); return; }
            long len = Math.min(nextFade * 1000L, dur / 3); // short tracks: a shorter fade
            long left = (long) ((dur - pos) / Math.max(.5f, speed()));
            if (left <= len) startFade(Math.max(300, left));
            else main.postDelayed(this, left - len > 2000 ? 500 : 40);
        }
    };

    private void startFade(long len) {
        Track old = q.current();
        reportStopAt(old, positionMs());
        fadeMp = mp;
        gFade = gMp;
        mp = nextMp;
        gMp = gNext;
        nextMp = null;
        nextReady = false;
        nextIdx = -1;
        chained = false;
        nextFade = 0;
        q.advance(true);
        prepared = true;
        stopSent = false;
        pendingStart = 0;
        lastPosMs = 0;
        baseMs = 0;
        seekTarget = -1;
        fadeStart = SystemClock.elapsedRealtime();
        fadeLen = len;
        rampIn = 0f;
        rampOut = 1f;
        setVol(duck ? .25f : 1f);
        try { startPlayer(mp); } catch (Exception e) { killFade(); loadCurrent(0, true); fire(TRACK | QUEUE); return; }
        main.post(rampTick);
        report("Playing");
        AudioService.sync(app, this);
        fire(TRACK | QUEUE | STATE);
    }

    /** Equal-power ramp, 40 ms steps: the new track rises with sin, the old one falls with cos. */
    private final Runnable rampTick = new Runnable() {
        @Override public void run() {
            if (fadeMp == null) return;
            float f = Math.min(1f, (SystemClock.elapsedRealtime() - fadeStart) / (float) Math.max(1, fadeLen));
            rampIn = (float) Math.sin(f * Math.PI / 2);
            rampOut = (float) Math.cos(f * Math.PI / 2);
            setVol(duck ? .25f : 1f);
            if (f >= 1f) endFade(); else main.postDelayed(this, 40);
        }
    };

    /** Crossfade over (or cut short by pause, seek, focus loss): the old track goes, the new one plays at full volume. */
    private void endFade() {
        if (fadeMp == null) return;
        killFade();
        setVol(duck ? .25f : 1f);
        maybePrepareNext();
    }

    private void killFade() {
        main.removeCallbacks(rampTick);
        if (fadeMp != null) { try { fadeMp.release(); } catch (Exception ignored) {} }
        fadeMp = null;
        rampIn = 1f;
        rampOut = 0f;
    }

    /** An instant-mix request is on its way: only one at a time. */
    private boolean mixPending;

    /**
     * Queue ended: similar tracks of the last one play on (Jellyfin instant mix). `fromEnd`: the last track ran out (an empty answer
     * ends playback); false: "next" was pressed on the last track while it plays (an empty answer changes nothing).
     */
    private void appendMixThen(boolean fromEnd) {
        Track t = q.current();
        if (t == null || mixPending) return;
        mixPending = true;
        String id = t.id();
        io.execute(() -> {
            List<Track> add = new ArrayList<>();
            try {
                JSONArray a = new JSONObject(jf.http("GET", "/Items/" + id + "/InstantMix?userId=" + jf.user() + "&Limit=30&Fields=MediaSources", null)).optJSONArray("Items");
                for (int i = 0; a != null && i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null && !id.equals(o.optString("Id"))) add.add(Track.of(o));
                }
            } catch (Exception ignored) {}
            main.post(() -> {
                mixPending = false;
                if (q.current() != t) return; // something else plays by now: the late answer must not stop it
                if (add.isEmpty()) {
                    if (fromEnd) { ended = true; want = false; AudioService.sync(app, this); fire(STATE); }
                    return;
                }
                for (Track x : add) q.append(x);
                reportStop();
                q.advance(false);
                errors = 0;
                loadCurrent(0, true);
                fire(TRACK | QUEUE);
            });
        });
    }

    // ------------------------------------------------------------------ audio focus
    private final AudioManager.OnAudioFocusChangeListener focusL = change -> main.post(() -> {
        switch (change) {
            case AudioManager.AUDIOFOCUS_GAIN:
                duck = false;
                setVol(1f);
                if (lostFocus) { lostFocus = false; if (want && mp != null && prepared) { try { startPlayer(mp); } catch (Exception ignored) {} watchFade(); } fire(STATE); }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                duck = true;
                setVol(.25f);
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                lostFocus = true;
                endFade();
                if (mp != null && prepared) { try { mp.pause(); } catch (Exception ignored) {} }
                fire(STATE);
                break;
            default: // LOSS: another player (the video player) took over for good
                lostFocus = false;
                pause();
        }
    });

    private boolean focus() {
        lostFocus = false;
        return am.requestAudioFocus(focusL, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void setVol(float v) {
        // v = duck level, fade = the sleep timer's fade-out, rampIn/rampOut = the crossfade. Only the MediaPlayers' own volume, never the system volume.
        float f = v * fade;
        try {
            if (mp != null) mp.setVolume(f * rampIn * gMp, f * rampIn * gMp);
            if (fadeMp != null) fadeMp.setVolume(f * rampOut * gFade, f * rampOut * gFade);
            if (nextMp != null) nextMp.setVolume(f * gNext, f * gNext);
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ reports to Jellyfin + book position
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (mp == null || !want) return;
            reportTick();
            saveBook();
            Track c = q.current();
            if (c != null && !c.isBook()) jf.prefs.edit().putLong("q_pos", positionMs()).apply(); // the place survives the app being killed
            main.postDelayed(this, 10_000);
        }
    };

    private void scheduleTick() { main.removeCallbacks(tick); if (want) main.postDelayed(tick, 10_000); }

    private String body(Track t, long posMs, String event) {
        try {
            JSONObject o = new JSONObject().put("ItemId", t.id()).put("PositionTicks", posMs * Lyrics.MS).put("IsPaused", !want)
                    .put("CanSeek", true).put("PlayMethod", viaServer(t) ? "Transcode" : "DirectPlay");
            if (event != null) o.put("EventName", event);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    /** The 10 s heartbeat: skipped when another report went out a moment ago. Pause, unpause and seek always go out. */
    private void reportTick() {
        if (SystemClock.elapsedRealtime() - lastReport < 800) return;
        report("Progress", "TimeUpdate");
    }

    private void report(String kind) { report(kind, null); }

    private void report(String kind, String event) {
        Track t = q.current();
        if (t == null) return;
        lastReport = SystemClock.elapsedRealtime();
        String b = body(t, positionMs(), event), path = kind.equals("Playing") ? "/Sessions/Playing" : "/Sessions/Playing/Progress";
        io.execute(() -> { try { jf.http("POST", path, b); } catch (Exception ignored) {} });
    }

    private void reportStop() { Track t = q.current(); if (t != null) reportStopAt(t, positionMs()); }

    /** Stopped goes out once per loaded track (reset in loadCurrent and on the gapless/crossfade switch). */
    private boolean stopSent;

    private void reportStopAt(Track t, long posMs) {
        if (t == null || stopSent) return;
        stopSent = true;
        String b = body(t, posMs, null);
        io.execute(() -> { try { jf.http("POST", "/Sessions/Playing/Stopped", b); } catch (Exception ignored) {} });
    }

    /** Local resume point of an audiobook: file index, position in the file, position in the whole book, time. */
    private void saveBook() {
        Track t = q.current();
        if (t == null || !t.isBook() || mp == null || !prepared) return;
        long pos = positionMs();
        if (pos == 0 && pendingStart > 0 && baseMs == 0) return; // the player has not reached the resume point yet: 0 is not a real position
        jf.prefs.edit().putString("bk_" + t.bookId, t.bookIndex + "|" + pos + "|" + (t.bookOffsetMs + pos) + "|" + System.currentTimeMillis()).apply();
    }

    private void saveBookDone(Track t) {
        if (t == null || !t.isBook()) return;
        boolean last = q.peekNext(false) < 0;
        long now = System.currentTimeMillis();
        jf.prefs.edit().putString("bk_" + t.bookId, last ? AudioLogic.BookPos.format(0, 0, t.bookTotalMs, now, true) // finished: marked, at the end
                : AudioLogic.BookPos.format(t.bookIndex + 1, 0, t.bookOffsetMs + t.runMs, now, false)).apply();
    }

    // ------------------------------------------------------------------ session / notification
    MediaSession.Token token() { try { return session.getSessionToken(); } catch (Exception e) { return null; } }

    /** Cover of the session / notification: loaded once per track (in the background), then metadata and notification are redrawn. */
    private String artFor = "";
    private android.graphics.Bitmap artBm;

    private void publish() {
        Remote.audioState(this); // remote control through Jellyfin: link while playing, Playstate commands while a track is loaded
        Track t = q.current();
        try {
            session.setActive(t != null);
            if (t == null) { artFor = ""; artBm = null; return; }
            if (!artFor.equals(t.id())) {
                artFor = t.id();
                artBm = null;
                final String id = t.id();
                Jf.Pic pic = Jf.poster(t.it, 512);
                if (pic != null && pic.url != null) try {
                    Img.get(app, pic.url, b -> {
                        if (b == null || !id.equals(artFor)) return;
                        // own small copy: the notification parcels it (1 MB at 512 px), and a cache bitmap must not be shared with it
                        try { int m = Math.max(b.getWidth(), b.getHeight()); float k = Math.min(1f, 320f / Math.max(1, m)); b = android.graphics.Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true); } catch (Exception e) { return; }
                        artBm = b;
                        publish();
                        AudioService.art(app, b, this);
                    });
                } catch (Exception ignored) {}
                AudioService.art(app, null, this);
            }
            String who = t.isBook() && t.artist.isEmpty() ? t.album : t.artist;
            MediaMetadata.Builder mb = new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_MEDIA_ID, t.id())
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t.title).putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, t.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, who).putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, who)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album).putString(MediaMetadata.METADATA_KEY_GENRE, t.genre == null ? "" : t.genre)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs())
                    .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, q.index() + 1).putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, q.size());
            if (t.raw != null && !t.raw.optString("AlbumArtist").isEmpty()) mb.putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, t.raw.optString("AlbumArtist"));
            if (artBm != null) mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artBm).putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, artBm);
            session.setMetadata(mb.build());
            int st = want && !lostFocus ? (prepared ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_BUFFERING) : PlaybackState.STATE_PAUSED;
            if (!error.isEmpty() && !want) st = PlaybackState.STATE_ERROR;
            long acts = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO
                    | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
                    | PlaybackState.ACTION_SKIP_TO_PREVIOUS; // previous = restart / previous chapter, always possible
            if (q.peekNext(false) >= 0 || t.chapMs.length > 0 || (!t.isBook() && autoMix)) acts |= PlaybackState.ACTION_SKIP_TO_NEXT;
            PlaybackState.Builder pb = new PlaybackState.Builder().setState(st, positionMs(), st == PlaybackState.STATE_PLAYING ? speed() : 0f)
                    .setActions(acts).setActiveQueueItemId(q.index());
            if (st == PlaybackState.STATE_ERROR) pb.setErrorMessage(error);
            session.setPlaybackState(pb.build());
        } catch (Exception ignored) {}
    }
}
