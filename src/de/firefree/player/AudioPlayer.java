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
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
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
        int early;          // streams that ended long before the end of the file (dropped connection) and were resumed
        volatile boolean unknown; // the server did not get the start of this play
        boolean retried;    // the direct stream failed once and was tried again (a Wi-Fi change is no reason to transcode)
        // audiobook parts
        String bookId;
        int bookIndex;           // index of this file in the book
        long bookOffsetMs, bookTotalMs;
        long[] chapMs = new long[0];
        String[] chapName = new String[0];
        /** Loudness correction from Jellyfin (dB): NormalizationGain of the track and AlbumNormalizationGain; NaN = not analysed. */
        double gainDb = Double.NaN, albumGainDb = Double.NaN;

        // external tracks (internet radio, podcast episodes): not on the Jellyfin server, played without the Jellyfin token, never reported to it
        static final String RADIO = "radio", PODCAST = "podcast";
        /** null = Jellyfin item, else RADIO / PODCAST. */
        String kind;
        /** External URL (radio stream / podcast enclosure), its fallback (radio), external artwork, key of the episode (podcast position prefs). */
        String streamUrl, altUrl, imageUrl, extKey;

        Track(Jf.Item it, JSONObject raw) { this.it = it; fill(raw); }

        boolean isRadio() { return RADIO.equals(kind); }
        boolean isPodcast() { return PODCAST.equals(kind); }
        boolean isExternal() { return kind != null; }

        private static Track ext(String kind, String key, String title, String artist, String album, String url, String img) {
            Jf.Item i = new Jf.Item();
            i.id = kind + ":" + key;
            i.name = title;
            i.type = "Audio";
            Track t = new Track(i, null);
            t.kind = kind; t.extKey = key; t.title = title; t.artist = artist; t.album = album; t.streamUrl = url; t.imageUrl = img;
            return t;
        }

        /** A radio station: title = station name until the stream sends a song, artist = station, album "Radio", no length. */
        static Track radio(RadioLogic.Station s) {
            Track t = ext(RADIO, s.key(), s.name, s.name, "Radio", s.playUrl(), s.favicon.isEmpty() ? null : s.favicon);
            t.altUrl = s.altUrl();
            return t;
        }

        /** A podcast episode: title = episode, artist = podcast, album "Podcast". image = episode / podcast image (may be null). */
        static Track podcast(PodcastLogic.Episode e, String show, String image) {
            Track t = ext(PODCAST, e.key(), e.title, show == null ? "" : show, "Podcast", e.url, image == null || image.isEmpty() ? null : image);
            t.runMs = e.durMs;
            return t;
        }

        /** Set for a music video that plays as music: only its sound comes from the server. */
        boolean video() { return "MusicVideo".equals(it.type); }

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
        String badge() { return transcoded ? "Transkodiert" : AudioLogic.badge(codec == null || codec.isEmpty() ? container : codec, bits, hz, (int) Math.round(bitrate / 1000.0)); }

        boolean asked; // the server was asked for the codec once

        /** A box that can hold anything (M4A: AAC, ALAC, E-AC-3) from a list, which carries no codec: {@link AudioPlayer#learn}. */
        boolean unsure() { return !isExternal() && AudioLogic.unsure(container, codec); }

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

    static Track videoTrack(Jf.Item i) {
        JSONObject o = new JSONObject();
        try { o.put("Id", i.id).put("Name", i.name).put("Type", "MusicVideo").put("Artists", new JSONArray().put(i.artist == null ? "" : i.artist)).put("RunTimeTicks", i.runTicks); } catch (Exception ignored) {}
        Track t = new Track(i, o);
        t.transcoded = true;
        return t;
    }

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
    private float speedMusic, speedBook, speedPod;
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
    boolean autoMix() { return jf.prefs.getBoolean("autoMix", true); }
    /** Seconds one jump takes in an audiobook or a podcast. */
    static final String JUMP_BOOK = "abBack";
    int bookSec() { return jf.prefs.getInt(JUMP_BOOK, 30); }

    private AudioPlayer(Context c, Jf jf) {
        app = c;
        this.jf = jf;
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        speedMusic = AudioLogic.clampSpeed(prefFloat(SPEED_MUSIC, 1f));
        speedBook = AudioLogic.clampSpeed(prefFloat(SPEED_BOOK, 1f));
        speedPod = AudioLogic.clampSpeed(prefFloat(SPEED_POD, 1f));
        int sid = 0;
        try { sid = am.generateAudioSessionId(); } catch (Exception ignored) {}
        audioSession = sid > 0 ? sid : 0;
        fx = audioSession > 0 ? new AudioFx(jf.prefs, audioSession) : null;
        q.artistOf = t -> t.artist;
        q.albumOf = t -> t.raw == null ? t.album : t.raw.optString("AlbumId", t.album);
        heard.addAll(java.util.Arrays.asList(jf.prefs.getString("heard", "").split(",")));
        q.heard = t -> { if (Taste.holdBack(jf, t.id())) return Integer.MAX_VALUE; Integer n = heardAt.get(t.id()); return n == null ? 0 : n; }; // often skipped: behind, like just heard
        rankHeard();
        session = new MediaSession(c, "FireFreePlayer");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        try { // a Play key (headset, car, Bluetooth) while no session is alive goes to this receiver: Fire Free resumes where it was
            session.setMediaButtonReceiver(android.app.PendingIntent.getBroadcast(c, 2,
                    new Intent(Intent.ACTION_MEDIA_BUTTON).setClass(c, MediaButtonReceiver.class), android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT));
        } catch (Exception ignored) {}
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (q.current() == null) AutoService.resume(AudioPlayer.this); else play(); }
            @Override public void onPlayFromMediaId(String id, android.os.Bundle extras) { AutoService.play(AudioPlayer.this, id); } // Android Auto
            @Override public void onPlayFromSearch(String query, android.os.Bundle extras) { AutoService.playSearch(AudioPlayer.this, query, extras); } // voice
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onStop() { stop(); }
            @Override public void onSeekTo(long pos) { seekTo(pos); }
            @Override public void onFastForward() { skipBy(bookSec() * 1000L); }
            @Override public void onRewind() { skipBy(-bookSec() * 1000L); }
            @Override public void onSkipToQueueItem(long id) { jumpTo((int) id); }
            @Override public void onCustomAction(String action, android.os.Bundle extras) { customAction(action); } // Android Auto buttons
        });
        PhoneFav.add(id -> publish()); // the heart in the car follows the phone (the singleton lives as long as the process)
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
    static final String SPEED_POD = "pref_speed_podcast", SPEED_MUSIC = "pref_speed_music", SPEED_BOOK = "pref_speed_book", PITCH_FOLLOW = "pref_pitch_follow";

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

    int session() { return audioSession; }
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
        if (t == null || t.isExternal()) return 1f;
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
        MusicWidget.update(app); // returns at once when no widget is placed
        publish();
        if ((what & (TRACK | QUEUE)) != 0) publishQueue();
    }

    private static android.net.Uri cover(Track t) {
        Jf.Pic p = t.isExternal() ? null : Jf.poster(t.it, 256);
        String u = ArtProvider.uri(t.isExternal() ? t.imageUrl : p == null ? null : p.url);
        return u == null ? null : android.net.Uri.parse(u);
    }

    /** The queue for Android Auto's "Warteschlange": a window of 100 around the current song; the id is the index in the queue (onSkipToQueueItem). */
    private void publishQueue() {
        try {
            int n = q.size(), cur = Math.max(0, q.index()), from = Math.max(0, Math.min(cur - 10, n - 100)), to = Math.min(n, from + 100);
            if (n == 0) { session.setQueue(null); return; }
            List<MediaSession.QueueItem> l = new ArrayList<>();
            for (int i = from; i < to; i++) {
                Track t = q.items.get(i);
                l.add(new MediaSession.QueueItem(new android.media.MediaDescription.Builder().setMediaId(t.id()).setTitle(t.title).setSubtitle(t.artist)
                        .setIconUri(AutoService.carSeen ? cover(t) : null).build(), i));
            }
            session.setQueue(l);
            session.setQueueTitle(journey != null ? journey : "Warteschlange");
        } catch (Exception ignored) {}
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
        if (cur.isBook() || cur.isExternal()) return; // audiobooks keep their own place (bk_), radio / podcasts theirs (Podcasts prefs); the music queue file stays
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
    boolean playing() { return xp != null ? xp.getPlaybackState() == Player.STATE_READY && want && !lostFocus : mp != null && prepared && want && !lostFocus; }
    boolean wantsPlay() { return want; }
    boolean loading() {
        if (waiting != null) return true; // for the server
        return xp != null ? xp.getPlaybackState() == Player.STATE_BUFFERING && error.isEmpty() : mp != null && !prepared && error.isEmpty();
    }
    /** Seek bar / skip buttons make sense (false for live radio). */
    boolean canSeek() { Track t = q.current(); return t != null && !t.isRadio(); }
    /** The current track is a live radio stream. */
    boolean isLive() { Track t = q.current(); return t != null && t.isRadio(); }
    boolean shuffle() { return q.shuffle; }
    int repeat() { return q.repeat; }

    /** Playback speed of what plays now: the audiobook speed for a book, else the music speed (1 = normal). */
    float speed() { Track t = q.current(); return t == null ? speedMusic : t.isRadio() ? 1f : t.isPodcast() ? speedPod : t.isBook() ? speedBook : speedMusic; }

    /** True: the pitch stays when the speed changes (default); false: it follows the speed like a tape. */
    boolean keepPitch() { return !prefBool(PITCH_FOLLOW, false); }

    /**
     * Sets the speed (clamped to 0.5..2.0, rounded to steps of 0.05) for the kind that plays now (audiobook or music; music when nothing
     * is loaded) and the pitch mode (shared), stores both and applies them at once while playing. Paused: only stored, applied at the
     * next start (setPlaybackParams starts a paused player on some devices). Fires STATE.
     */
    void setSpeed(float speed, boolean keepPitch) {
        float s = AudioLogic.clampSpeed(speed);
        Track t = q.current();
        if (t != null && t.isRadio()) return; // live: no speed
        boolean book = t != null && t.isBook(), pod = t != null && t.isPodcast();
        if (pod) speedPod = s; else if (book) speedBook = s; else speedMusic = s;
        jf.prefs.edit().putFloat(pod ? SPEED_POD : book ? SPEED_BOOK : SPEED_MUSIC, s).putBoolean(PITCH_FOLLOW, !keepPitch).apply();
        paramsDirty = true;
        if (xp != null) applyExtParams();
        else if (playing()) { applyParams(mp); applyParams(fadeMp); }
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
        if (xp != null) { Track t = q.current(); return t != null && t.isRadio() ? 0 : Math.max(0, xp.getCurrentPosition()); }
        if (seekTarget >= 0 && SystemClock.elapsedRealtime() - seekAt < 3000) return seekTarget;
        if (mp != null && prepared) {
            try { lastPosMs = baseMs + mp.getCurrentPosition(); } catch (Exception ignored) {}
            return lastPosMs;
        }
        return pendingStart;
    }

    private final AudioLogic.SmoothClock lyricClock = new AudioLogic.SmoothClock();
    private Track lyricTrack;

    /** Position for animations, asked every frame; the player itself is read at most every 120 ms (binder call). */
    long smoothPositionMs() {
        long now = SystemClock.uptimeMillis();
        Track t = q.current();
        boolean on = playing() && seekTarget < 0;
        if (t != lyricTrack || seekTarget >= 0) { lyricTrack = t; lyricClock.reset(); }
        return lyricClock.at(now, !on || lyricClock.due(now) ? positionMs() : 0, on, speed());
    }

    long durationMs() {
        Track t = q.current();
        if (t != null && t.isRadio()) return 0;
        if (xp != null) { long d = xp.getDuration(); return d == C.TIME_UNSET || d <= 0 ? t == null ? 0 : t.runMs : d; }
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
    /** Name of a "Klang-Reise" queue (shown as the queue title, forces a crossfade); any other playList() clears it. */
    volatile String journey;
    private String nextJourney;
    /** Counts the queues put on by playList(): the DJ sees whether something else was chosen while he was thinking. */
    int lists;

    /** The playlist that plays (null = something else), and how each one is shuffled: 0 in order, 1 shuffled, 2 Smart Shuffle. */
    private String listId, nextListId;

    int listMode(String id) { return prefInt("shuffle_of_" + id, 0); }

    private int mode() { return smart ? 2 : q.shuffle ? 1 : 0; }

    /** A playlist in its remembered mode; at = the chosen song (it comes first), -1 = none. */
    void playFrom(String id, List<Track> tracks, int at, java.util.function.Consumer<String> say) {
        int m = listMode(id);
        nextListId = id;
        playList(tracks, at < 0 && m == 0 ? 0 : at, m > 0);
        if (m == 2) smartOn(say);
    }

    /** The shuffle button of a playlist's page; applies at once when that playlist plays. */
    void cycleListMode(String id, java.util.function.Consumer<String> say) {
        int m = (listMode(id) + 1) % 3;
        jf.prefs.edit().putInt("shuffle_of_" + id, m).apply();
        if (id.equals(listId) && q.current() != null) for (int i = 0; i < 3 && mode() != m; i++) stepShuffle(say);
        else say.accept(m == 0 ? "Zufall aus" : m == 1 ? "Zufall an" : "Smart Shuffle: passende Lieder kommen dazu");
    }

    /** The DJ turns to other songs: what was played stays behind the "back" key. */
    void turnTo(List<Track> l) {
        if (q.current() == null || l.isEmpty()) return;
        List<Integer> up = new ArrayList<>(q.upcoming());
        java.util.Collections.sort(up, java.util.Collections.reverseOrder());
        for (int i : up) q.remove(i);
        for (Track t : l) q.append(t);
        reportStop();
        q.advance(false);
        errors = 0;
        loadCurrent(0, true);
        fire(TRACK | QUEUE);
    }

    void playJourney(List<Track> tracks, String name) { nextJourney = name; playList(tracks, 0, false); }

    void playList(List<Track> tracks, int start, boolean shuffle, long startMs) {
        if (tracks.isEmpty()) return;
        TrailerBg.stopAll();
        lists++;
        journey = nextJourney;
        nextJourney = null;
        listId = nextListId;
        nextListId = null;
        reportStop();
        Track first = tracks.get(Math.max(0, Math.min(start, tracks.size() - 1)));
        smart = false;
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
        TrailerBg.stopAll(); // music and the trailer behind the title never run together
        if (ended) { ended = false; loadCurrent(pendingStart, true); fire(TRACK | STATE); return; } // 0, or where the bar was dragged to since
        want = true;
        if (!focus()) { want = false; fire(STATE); return; }
        if (q.current().isExternal()) {
            if (xp == null) loadCurrent(pendingStart, true);
            else {
                if (q.current().isRadio()) { xp.seekToDefaultPosition(); xp.prepare(); } // live stream paused for long: not the old buffer
                if (xp.getPlaybackState() == Player.STATE_ENDED) xp.seekTo(0);
                xp.setPlayWhenReady(true);
            }
            AudioService.sync(app, this);
            scheduleTick();
            fire(STATE);
            return;
        }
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
        stopWaiting(); // play() asks the server anew
        endFade(); // a running crossfade ends: the old track stops, the new one stays (at full volume on resume)
        if (mp != null && prepared) { try { mp.pause(); } catch (Exception ignored) {} }
        if (xp != null) { xp.setPlayWhenReady(false); saveExt(); }
        report("Progress", "Pause");
        saveBook();
        AudioService.sync(app, this);
        fire(STATE);
    }

    void toggle() { if (want && !lostFocus) { AudioService.stops++; pause(); } else play(); }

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

    /** Counts the songs skipped within their first 30 s (the DJ changes direction after two). */
    int pushedAway;

    /** Next track (or, in an audiobook file with chapters, the next chapter). */
    void next() {
        Track t = q.current();
        if (t == null) return;
        if (t.isRadio()) { switchStation(1); return; }
        if (t.chapMs.length > 0) {
            int c = AudioLogic.chapterAt(t.chapMs, positionMs());
            if (c + 1 < t.chapMs.length) { seekTo(t.chapMs[c + 1]); return; }
        }
        if (!t.isBook() && !t.isExternal() && positionMs() < 30_000 && (autoMix() || q.peekNext(false) >= 0)) { pushedAway++; Taste.note(jf, t.id(), true); }
        if (q.peekNext(false) < 0) {
            if (!t.isBook() && !t.isExternal() && autoMix()) { appendMixThen(false); return; }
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
        if (t.isRadio()) { switchStation(-1); return; }
        // chapters step back inside the file; at its very start "back" goes to the previous file, like without chapters
        if (t.chapMs.length > 0 && !(positionMs() <= 3000 && hasPrevious())) { seekTo(AudioLogic.chapterBack(t.chapMs, positionMs())); return; }
        // a DJ session has no "song before the first": repeat-all would bring any other one
        if (positionMs() > 3000 || !hasPrevious() || journey != null && indexInOrder() == 0) { seekTo(0); return; }
        reportStop();
        q.back();
        loadCurrent(0, true);
        fire(TRACK | QUEUE);
    }

    /** Previous track even after 3 s (mini player swipe: the slide promises a track change); the first track restarts. */
    void prevTrack() {
        if (q.current() == null) return;
        if (!hasPrevious()) { seekTo(0); return; }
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
        if (t == null || t.isRadio()) return;
        long d = durationMs();
        ms = Math.max(0, d > 0 ? Math.min(ms, d - 500) : ms);
        pendingStart = ms;
        lyricClock.reset();
        if (xp != null) { xp.seekTo(ms); saveExt(); fire(STATE); return; }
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

    private boolean viaServer(Track t) { return !t.isExternal() && (t.transcoded || ((!t.directOk() || capKbps > 0) && local(t) == null)); }

    /** "Musik im Mobilfunk" (kbit/s, 0 = Original). */
    static final String CELL_KBPS = "pref_cell_audio_kbps";
    /** Bitrate cap of the current track, fixed when it is loaded so a network change mid-song does not mix up seeking. 0 = none. */
    private int capKbps;

    private Track reloadTrack;
    private final Runnable seekReload = () -> {
        Track t = reloadTrack;
        reloadTrack = null;
        if (t == null || q.current() != t) return;
        loadCurrent(pendingStart, want);
    };

    void skipBy(long deltaMs) { seekTo(positionMs() + deltaMs); }

    /** Now-playing buttons of Android Auto (PlaybackState.CustomAction, see publish). */
    private void customAction(String a) {
        Track t = q.current();
        if (t == null || a == null) return;
        switch (a) {
            case AutoLogic.ACT_SHUFFLE: setShuffle(!q.shuffle); break;
            case AutoLogic.ACT_REPEAT: cycleRepeat(); break;
            case AutoLogic.ACT_FAV: if (!t.isExternal() && !t.isBook()) PhoneFav.toggle(app, jf, t); break;
            case AutoLogic.ACT_BACK: skipBy(-AutoLogic.BACK_MS); break;
            case AutoLogic.ACT_FWD: skipBy(AutoLogic.FWD_MS); break;
            default: break;
        }
    }

    // ---- lyric line in the car (pref "pref_auto_lyrics"): the current line replaces the artist line while playing and a car has browsed us
    static final String AUTO_LYRICS = "pref_auto_lyrics";
    private Lyrics carLyrics;
    private String carLyricsFor = "", lyricLine;
    private boolean lyrTicking;
    private final AutoLogic.LineThrottle lineThrottle = new AutoLogic.LineThrottle();
    private final Runnable lyrTick = new Runnable() {
        @Override public void run() {
            Track t = q.current();
            boolean on = AutoService.carSeen && prefBool(AUTO_LYRICS, false) && t != null && !t.isExternal() && !t.isBook() && playing();
            if (!on) { // off / paused / nothing to show: the normal artist line comes back
                lyrTicking = false;
                lineThrottle.reset();
                if (lyricLine != null) { lyricLine = null; publish(); }
                return;
            }
            if (!t.id().equals(carLyricsFor)) {
                carLyricsFor = t.id(); carLyrics = null;
                lineThrottle.reset();
                if (lyricLine != null) { lyricLine = null; publish(); }
                final String id = t.id();
                io.execute(() -> {
                    String json = jf.lyrics(id);
                    Lyrics l = json == null ? null : Lyrics.fromJson(json);
                    main.post(() -> { if (id.equals(carLyricsFor)) carLyrics = l; });
                });
            }
            String line = "";
            if (carLyrics != null) {
                int i = carLyrics.lineAt((positionMs() + jf.prefs.getLong("lyr_off_" + t.id(), 0)) * Lyrics.MS);
                if (i >= 0) line = carLyrics.text[i].trim();
            }
            String ch = lineThrottle.offer(line, android.os.SystemClock.elapsedRealtime());
            if (ch != null) { lyricLine = ch.isEmpty() ? null : ch; publish(); }
            main.postDelayed(this, 250);
        }
    };

    private void lyrKick() {
        if (lyrTicking || !AutoService.carSeen || !prefBool(AUTO_LYRICS, false) || !playing()) return;
        lyrTicking = true;
        main.post(lyrTick);
    }

    // ---- Smart Shuffle: fitting songs of the own library between those of the queue
    static final int SMART_EVERY = 3;
    private boolean smart;
    private final java.util.Set<String> extra = new java.util.HashSet<>();
    boolean smart() { return smart; }
    boolean isExtra(Track t) { return smart && extra.contains(t.id()); }

    /** The shuffle button: off -> shuffle -> Smart Shuffle -> off. Says what it does now. */
    void cycleShuffle(java.util.function.Consumer<String> say) {
        stepShuffle(say);
        if (listId != null) jf.prefs.edit().putInt("shuffle_of_" + listId, mode()).apply();
    }

    private void stepShuffle(java.util.function.Consumer<String> say) {
        if (!q.shuffle) { setShuffle(true); say.accept("Zufall an"); return; }
        if (smart) { setShuffle(false); say.accept("Zufall aus"); return; }
        smartOn(say);
    }

    private void smartOn(java.util.function.Consumer<String> say) {
        Track cur = q.current();
        if (cur == null || cur.isExternal()) { setShuffle(false); return; }
        smart = true;
        extra.clear();
        fire(QUEUE | STATE);
        say.accept("Smart Shuffle: passende Lieder kommen dazu");
        List<Track> up = upcoming();
        List<String> seeds = new ArrayList<>();
        seeds.add(cur.id());
        for (int i = 0; i < up.size() && seeds.size() < 4; i += Math.max(1, up.size() / 3)) seeds.add(up.get(i).id());
        java.util.Set<String> have = new java.util.HashSet<>();
        for (Track t : q.items) have.add(t.id());
        io.execute(() -> {
            List<List<Track>> found = new ArrayList<>();
            for (String id : seeds) {
                List<Track> l = new ArrayList<>();
                try {
                    JSONArray a = new JSONObject(jf.http("GET", "/Items/" + id + "/InstantMix?userId=" + jf.user() + "&Limit=60" + MusicApi.TRACKS, null)).optJSONArray("Items");
                    for (int i = 0; a != null && i < a.length(); i++) { Track t = Track.of(a.getJSONObject(i)); if (have.add(t.id())) l.add(t); }
                } catch (Exception ignored) {}
                java.util.Collections.shuffle(l);
                found.add(l);
            }
            List<Track> add = new ArrayList<>(); // the seeds take turns
            for (int i = 0; i < 60; i++) for (List<Track> l : found) if (i < l.size()) add.add(l.get(i));
            main.post(() -> {
                if (!smart || !have.contains(cur.id())) return;
                Track before = nextTrack();
                int n = Math.min(add.size(), Math.min(40, Math.max(5, upcoming().size() / SMART_EVERY)));
                for (int i = 0; i < n; i++) { Track t = add.get(i); extra.add(t.id()); q.insertAt(Math.min(upcoming().size(), i * (SMART_EVERY + 1) + SMART_EVERY - 1), t); }
                resyncNext(before);
                if (n == 0) { smart = false; say.accept("Keine passenden Lieder gefunden"); }
                fire(QUEUE | STATE);
            });
        });
    }

    void setShuffle(boolean on) {
        if (smart) { // the added songs leave again, the playing one stays
            smart = false;
            for (int i = q.items.size() - 1; i >= 0; i--) if (extra.contains(q.items.get(i).id())) q.remove(i);
        }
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
        jf.prefs.edit().putBoolean("autoMix", on).apply();
        fire(QUEUE);
    }

    void playNext(Track t) { q.insertNext(t); dropNext(); maybePrepareNext(); fire(QUEUE); }
    /** Repeat-all: the prepared next was the wrap to the first track; after an append it may be wrong, hence resyncNext. */
    void addToQueue(Track t) { Track b = nextTrack(); q.append(t); resyncNext(b); fire(QUEUE); }

    /** Everything after the current track gives way to `l` (a new wish to the DJ). */
    void replaceUpcoming(List<Track> l) {
        if (q.current() == null || l.isEmpty()) return;
        Track before = nextTrack();
        List<Integer> up = new ArrayList<>(q.upcoming());
        java.util.Collections.sort(up, java.util.Collections.reverseOrder()); // from the back: the other indexes stay valid
        for (int i : up) q.remove(i);
        for (Track t : l) q.append(t);
        resyncNext(before);
        fire(QUEUE);
    }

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
        if (q.current() == null || q.current().isRadio()) return;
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
        HomeNet.night(jf); // before the pause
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
                    + "&transcodingContainer=mp3&transcodingProtocol=http&maxStreamingBitrate=" + (capKbps > 0 ? capKbps * 1000 : 320000)
                    + (capKbps > 0 ? "&audioBitRate=" + capKbps * 1000 : "")
                    + (startMs > 0 ? "&startTimeTicks=" + startMs * Lyrics.MS : "");
        return Jf.base + "/Audio/" + id + "/stream?static=true";
    }

    /** Downloaded copy of the track (Downloads), null = stream. Not after a failure: then the server converts it. */
    private java.io.File local(Track t) {
        if (t.transcoded) return null;
        try { return Downloads.localFile(app, t.id()); } catch (Throwable e) { return null; }
    }

    /** Opens the song a second time for the visualizer; false = not possible (radio, stream converted by the server, mobile data). */
    boolean open(Track t, android.media.MediaExtractor ex) throws Exception {
        java.io.File f = local(t);
        if (t.isRadio() || viaServer(t) || (f == null && !DataCache.Droid.unmetered(app))) return false;
        Map<String, String> h = new HashMap<>();
        if (!t.isExternal()) { // like newPlayer: the token only as a header, only to our server, never along a redirect
            h.put("Authorization", jf.auth());
            h.put("android-allow-cross-domain-redirect", "0");
        }
        if (f != null) ex.setDataSource(f.getAbsolutePath());
        else ex.setDataSource(t.isExternal() ? t.streamUrl : streamUrl(t, 0), h);
        return true;
    }

    private MediaPlayer newPlayer(Track t, boolean book, long startMs) throws Exception {
        if (t.isExternal()) throw new IllegalStateException("external track: never with the Jellyfin header"); // security: ExoPlayer plays those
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
        try {
            if (f != null) p.setDataSource(f.getAbsolutePath()); // offline copy: no network, no header
            else p.setDataSource(app, Uri.parse(streamUrl(t, startMs)), h);
        } catch (Exception e) { try { p.release(); } catch (Exception ignored) {} throw e; } // no native leak per failed track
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
        goesOn = t == started && !stopSent;
        stopSent = false;
        pendingStart = startMs;
        lastPosMs = startMs;
        seekTarget = -1;
        capKbps = t.isExternal() || DataCache.Droid.unmetered(app) ? 0 : Math.max(0, prefInt(CELL_KBPS, 0)); // mobile data: smaller stream
        baseMs = startMs > 0 && viaServer(t) ? startMs : 0; // transcoded: the URL carries the start, no seek afterwards
        want = play;
        if (t.unsure() && !t.transcoded && local(t) == null) {
            if (!t.asked) {
                learn(t, () -> { if (q.current() == t && mp == null) loadCurrent(pendingStart, want); });
                AudioService.sync(app, this);
                fire(STATE);
                return;
            }
            t.transcoded = true; // no answer: the server converts it, and that stays so when the codec turns up while it plays
            baseMs = startMs;
        }
        if (play && !focus()) want = false;
        if (t.isExternal()) { loadExternal(t, startMs); return; }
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
        if (want && !lostFocus) { try { startPlayer(mp); } catch (Exception ignored) {} AudioService.ringStop(app); } // alarm fallback ringtone ends when real playback starts
        setVol(duck ? .25f : 1f);
        errors = 0;
        reportStart();
        scheduleTick();
        maybePrepareNext();
        fire(STATE);
        if (t != null) publish();
    }

    private void onDone(MediaPlayer p) {
        if (p == fadeMp) { endFade(); return; } // the old track of a crossfade ran out
        if (p != mp) return;
        Track t = q.current();
        if (t != null && !t.isExternal() && local(t) == null && t.early < 3 && AudioLogic.earlyEnd(Math.max(lastPosMs, positionMs()), durationMs())) {
            // a dropped stream can end as "completed": not finished, so no played report and no book advance; resume from here
            t.early++; // after three resumes it counts as finished (a wrong length tag must not loop)
            loadCurrent(lastPosMs, want);
            fire(STATE);
            return;
        }
        reportStopAt(t, t == null ? 0 : t.runMs);
        saveBookDone(t);
        boolean more = q.peekNext(true) >= 0;
        if (sleepEnd) { // sleep timer "Ende des Titels": the next track is loaded but stays paused
            sleepEnd = false;
            HomeNet.night(jf); // before the pause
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
            reportStart();
            maybePrepareNext();
            AudioService.sync(app, this); // the notification shows the new title
            fire(TRACK | QUEUE | STATE);
            return;
        }
        if (more) {
            q.advance(true);
            loadCurrent(0, true);
            fire(TRACK | QUEUE);
        } else if (t != null && !t.isBook() && autoMix() && q.repeat == AudioLogic.REPEAT_OFF) {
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
            ask(t, from, 0, () -> {
                t.transcoded = true;
                loadCurrent(from, want);
                fire(TRACK);
            });
            return true;
        }
        if (t == null) return true;
        ask(t, prepared ? lastPosMs : pendingStart, 0, () -> failed(t));
        return true;
    }

    private Object waiting; // the wait for the server that still counts; null = none
    private PowerManager.WakeLock waitLock;

    private void stopWaiting() {
        waiting = null;
        if (waitLock != null && waitLock.isHeld()) try { waitLock.release(); } catch (Exception ignored) {}
    }

    /**
     * A stream broke twice: is it this song or the server? With the server there `song` runs at once. Without it the song keeps its place and goes on
     * as soon as the server answers again; pause, stop or another song ends the wait (stopWaiting).
     */
    private void ask(Track t, long from, int tries, Runnable song) {
        if (tries == 0) { releaseAll(); pendingStart = lastPosMs = from; } // also ends an older wait; the bar may be dragged meanwhile
        final Object me = waiting = new Object();
        if (tries == 0) {
            if (waitLock == null) { PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE); if (pm != null) { waitLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "firefree:wait"); waitLock.setReferenceCounted(false); } }
            if (waitLock != null) waitLock.acquire(12 * 60_000L); // no player holds the CPU now (screen off)
            fire(STATE);
        }
        new Thread(() -> {
            boolean away = false;
            try { jf.http("GET", "/System/Info/Public", null, 4000); } catch (Exception e) { away = DownloadLogic.serverDown(e instanceof java.io.IOException, e.getMessage()); }
            final boolean off = away;
            main.post(() -> {
                if (waiting != me || q.current() != t) return;
                if (!off && !lostFocus) {
                    stopWaiting();
                    if (tries == 0) { song.run(); return; }
                    t.retried = false;
                    loadCurrent(pendingStart, want);
                    return;
                }
                if (tries == 0 && off) say("Keine Verbindung, versuche es weiter");
                if (tries >= AudioLogic.WAIT_LOCAL && off) for (int i : q.upcoming()) if (!q.items.get(i).isExternal() && local(q.items.get(i)) != null) {
                    reportStop();
                    q.jump(i);
                    loadCurrent(0, want);
                    fire(TRACK | QUEUE);
                    return;
                }
                int d = AudioLogic.waitMs(tries);
                if (d >= 0) { main.postDelayed(() -> { if (waiting == me && q.current() == t) ask(t, from, tries + 1, song); }, d); return; }
                say("Keine Verbindung zum Server.");
                pause(); // song and place stay
            });
        }, "ff-wait").start();
    }

    private void say(String s) { android.widget.Toast.makeText(app, s, android.widget.Toast.LENGTH_LONG).show(); }

    /** Unplayable track: say so, and try the next ones (at most three in a row). */
    private void failed(Track t) {
        errors++;
        error = "Dieser Titel lässt sich nicht abspielen.";
        if (errors == 1) say(t.title.isEmpty() ? error : "„" + t.title + "“ lässt sich nicht abspielen.");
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

    /** Asks once for the codec of a track; `then` runs on the main thread, also without an answer. */
    private void learn(Track t, Runnable then) {
        t.asked = true;
        Thread th = new Thread(() -> {
            JSONArray ms = null;
            try { ms = new MusicApi(jf).detail(t.id()).optJSONArray("MediaSources"); } catch (Exception ignored) {}
            final JSONArray got = ms;
            main.post(() -> {
                if (got != null && t.raw != null) try { t.raw.put("MediaSources", got); t.fill(t.raw); } catch (Exception ignored) {}
                then.run();
            });
        }, "ff-codec");
        th.setDaemon(true);
        th.start();
    }

    private void maybePrepareNext() {
        if (nextMp != null || fadeMp != null || mp == null || !prepared || !want || sleepEnd) return; // during a crossfade: after it
        if (q.repeat == AudioLogic.REPEAT_ONE) return; // the player loops by itself
        if (q.atShuffledWrap()) return; // the next round starts at a random track: loaded when this one ends
        int i = q.peekNext(true);
        if (i < 0) return;
        Track t = q.items.get(i);
        if (t.isExternal() || q.current().isExternal()) return; // no gapless / crossfade into or out of radio and podcasts
        int cf = crossfadeSec(q.current(), t);
        if (cf == 0 && !prefBool(PhoneSettings.GAPLESS, true)) return; // "Lückenlos" off: the next track loads when this one has ended
        if (t.unsure() && !t.transcoded && local(t) == null) {
            if (!t.asked) { learn(t, this::maybePrepareNext); return; }
            t.transcoded = true;
        }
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
        int s = Math.max(prefInt(PhoneSettings.CROSSFADE, 0), journey != null ? 6 : 0);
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
        stopWaiting();
        killFade();
        dropNext();
        if (mp != null) { try { mp.release(); } catch (Exception ignored) {} }
        mp = null;
        prepared = false;
        releaseExt();
    }

    // ------------------------------------------------------------------ external tracks (internet radio, podcasts)
    // Played by an ExoPlayer (ICY metadata, seeking in podcasts) with no Jellyfin header. While xp exists mp is null; loadCurrent /
    // releaseAll switch between the two. Nothing of it is reported to Jellyfin (report* return for external tracks).
    private ExoPlayer xp;
    private Track xTrack;
    private boolean xAlt;
    private int xRetry; // same-stream retries after a player error (radio, podcast)

    /** Plays one station (the queue becomes just that station); the same station again only resumes. */
    void playRadio(RadioLogic.Station s) {
        Track c = q.current();
        if (c != null && c.isRadio() && c.id().equals("radio:" + s.key())) { play(); return; }
        jf.prefs.edit().putString("last_radio", RadioLogic.toJson(java.util.Collections.singletonList(s))).apply(); // media resumption
        playList(java.util.Collections.singletonList(Track.radio(s)), 0, false);
    }

    /** Plays one podcast episode from its saved place (the queue becomes just that episode); the same episode again only resumes. */
    void playPodcast(PodcastLogic.Episode e, String show, String image) {
        Track c = q.current();
        if (c != null && c.isPodcast() && c.id().equals("podcast:" + e.key())) { play(); return; }
        playList(java.util.Collections.singletonList(Track.podcast(e, show, image)), 0, false);
    }

    /** Next / previous favourite station while a station plays (nothing when there are fewer than two). */
    private void switchStation(int d) {
        List<RadioLogic.Station> l = Radio.favs(app);
        Track t = q.current();
        if (l.size() < 2 || t == null) return;
        int i = -1;
        for (int k = 0; k < l.size(); k++) if (t.id().equals("radio:" + l.get(k).key())) i = k;
        int n = i < 0 ? (d > 0 ? 0 : l.size() - 1) : (i + d + l.size()) % l.size();
        playRadio(l.get(n));
    }

    private void loadExternal(Track t, long startMs) {
        if (t.streamUrl == null || !ExtLogic.isHttp(t.streamUrl)) { failExt(t); return; }
        xAlt = false;
        xRetry = 0;
        long at = startMs;
        if (t.isPodcast() && at <= 0) at = PodcastLogic.resumeAt(Podcasts.pos(app, t.extKey), t.runMs, Podcasts.played(app, t.extKey));
        pendingStart = at;
        lastPosMs = at;
        try {
            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                    .setUserAgent("FireFreePlayer/1.0").setAllowCrossProtocolRedirects(true) // many stations redirect http -> https
                    .setConnectTimeoutMs(8_000).setReadTimeoutMs(15_000);
            final ExoPlayer ex = new ExoPlayer.Builder(app)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(app, http)))
                    .setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                            .setContentType(t.isRadio() ? C.AUDIO_CONTENT_TYPE_MUSIC : C.AUDIO_CONTENT_TYPE_SPEECH).build(), false) // focus: our own focusL
                    .build();
            ex.setWakeMode(C.WAKE_MODE_NETWORK);
            if (audioSession > 0) { try { ex.setAudioSessionId(audioSession); } catch (Exception ignored) {} }
            final boolean[] ran = {false};
            ex.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int s) {
                    if (xp != ex) return;
                    if (s == Player.STATE_ENDED) { onExtEnded(t); return; }
                    if (s == Player.STATE_READY) {
                        long d = ex.getDuration();
                        if (t.isPodcast() && d != C.TIME_UNSET && d > 0) t.runMs = d;
                        errors = 0;
                        xRetry = 0;
                        ran[0] = true;
                        if (want) AudioService.ringStop(app);
                    }
                    AudioService.sync(app, AudioPlayer.this);
                    fire(STATE);
                }
                @Override public void onMediaMetadataChanged(androidx.media3.common.MediaMetadata m) {
                    if (xp != ex || !t.isRadio()) return;
                    String s = ExtLogic.song(m.title == null ? null : m.title.toString(), t.artist);
                    if (s.equals(t.title)) return;
                    t.title = s; // ICY song title (the station name while the stream sends none)
                    AudioService.sync(app, AudioPlayer.this);
                    fire(TRACK);
                }
                @Override public void onPlayerError(PlaybackException e) {
                    if (xp != ex) return;
                    if (t.isRadio() && !xAlt && t.altUrl != null && !t.altUrl.isEmpty() && ExtLogic.isHttp(t.altUrl)) { // url_resolved failed: the plain url
                        xAlt = true;
                        ex.setMediaItem(MediaItem.fromUri(t.altUrl));
                        ex.prepare();
                        ex.setPlayWhenReady(want);
                        fire(STATE);
                        return;
                    }
                    if (xRetry < (ran[0] ? 8 : 3)) { // a dropped connection: same stream again (Exo keeps the position); one that has played before gets about two minutes
                        int d = ran[0] ? AudioLogic.waitMs(xRetry) : 2000;
                        xRetry++;
                        main.postDelayed(() -> { if (xp == ex) { ex.prepare(); ex.setPlayWhenReady(want && !lostFocus); } }, d);
                        return;
                    }
                    failExt(t);
                }
            });
            xp = ex;
            xTrack = t;
            if (at > 0) ex.setMediaItem(MediaItem.fromUri(t.streamUrl), at); else ex.setMediaItem(MediaItem.fromUri(t.streamUrl));
            applyExtParams();
            setVol(duck ? .25f : 1f);
            if (fx != null) fx.apply();
            ex.prepare();
            ex.setPlayWhenReady(want);
        } catch (Exception e) {
            failExt(t);
            return;
        }
        AudioService.sync(app, this);
        scheduleTick();
        fire(STATE);
    }

    private void applyExtParams() {
        if (xp == null) return;
        float s = speed();
        xp.setPlaybackParameters(new PlaybackParameters(s, keepPitch() ? 1f : s));
    }

    /** Podcast: position into the preferences, or "heard" near the end / at the end. Radio: nothing. */
    private void saveExt() {
        Track t = xTrack;
        if (xp == null || t == null || !t.isPodcast()) return;
        long pos = Math.max(0, xp.getCurrentPosition()), d = xp.getDuration(), dur = d == C.TIME_UNSET || d <= 0 ? t.runMs : d;
        int st = xp.getPlaybackState();
        if (st == Player.STATE_ENDED || PodcastLogic.finished(pos, dur)) Podcasts.setPlayed(app, t.extKey, true);
        else if (st == Player.STATE_READY || pos > 0 || pendingStart == 0) Podcasts.setPos(app, t.extKey, pos); // not 0 before the resume point is reached
    }

    private void releaseExt() {
        if (xp == null) return;
        saveExt();
        ExoPlayer x = xp;
        xp = null;
        xTrack = null;
        try { x.release(); } catch (Exception ignored) {}
    }

    private void onExtEnded(Track t) {
        saveExt(); // ENDED = heard
        boolean more = q.peekNext(true) >= 0 && !sleepEnd && !t.isRadio();
        if (sleepEnd) { sleepEnd = false; HomeNet.night(jf); main.removeCallbacks(sleepTick); fade = 1f; }
        if (more) {
            q.advance(true);
            loadCurrent(0, true);
            fire(TRACK | QUEUE);
        } else {
            ended = true;
            want = false;
            pendingStart = 0;
            AudioService.sync(app, this);
            fire(STATE);
        }
    }

    private void failExt(Track t) {
        android.widget.Toast.makeText(app, t.isRadio() ? "Sender nicht erreichbar" : "Folge nicht abspielbar", android.widget.Toast.LENGTH_LONG).show();
        stop();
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
        reportStart();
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
                JSONArray a = new JSONObject(jf.http("GET", "/Items/" + id + "/InstantMix?userId=" + jf.user() + "&Limit=30" + MusicApi.TRACKS, null)).optJSONArray("Items");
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
                    else say("Keine weiteren Titel gefunden"); // the press on "next" gets an answer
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
                if (lostFocus) {
                    lostFocus = false;
                    if (want && mp != null && prepared) { try { startPlayer(mp); } catch (Exception ignored) {} watchFade(); }
                    if (want && xp != null) xp.setPlayWhenReady(true);
                    fire(STATE);
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                duck = true;
                setVol(.25f);
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                lostFocus = true;
                endFade();
                if (mp != null && prepared) { try { mp.pause(); } catch (Exception ignored) {} }
                if (xp != null) { xp.setPlayWhenReady(false); saveExt(); }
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

    private float alarmRamp = 1f; // the alarm clock's volume ramp-up (AlarmReceiver), 1 = off
    /** Alarm ramp-up factor (0..1) applied on top of ducking / sleep fade / loudness matching. */
    void setAlarmRamp(float f) { alarmRamp = f; setVol(duck ? .25f : 1f); }

    private float speech = 1f, speechTo = 1f; // turned down while the DJ talks; every player that starts meanwhile gets it too
    private final Runnable speechRamp = new Runnable() {
        @Override public void run() {
            main.removeCallbacks(this);
            speech = speech > speechTo ? Math.max(speechTo, speech - .07f) : Math.min(speechTo, speech + .035f); // down in 0.4 s, up in 0.8 s
            setVol(duck ? .25f : 1f);
            if (speech != speechTo) main.postDelayed(this, 33);
        }
    };
    void setSpeech(float f) { if (f != speechTo) { speechTo = f; speechRamp.run(); } }
    /** Nothing is heard on purpose: paused, stopped, or a call or another app has the sound for now. */
    boolean silent() { return !want || lostFocus; }
    /** Not meant to be playing (paused or stopped), as opposed to still loading. */
    boolean paused() { return !want; }
    /** The queue ran out: what is added now does not start by itself. */
    boolean ended() { return ended; }

    private void setVol(float v) {
        // v = duck level, fade = the sleep timer's fade-out, rampIn/rampOut = the crossfade. Only the MediaPlayers' own volume, never the system volume.
        float f = v * fade * alarmRamp * speech;
        if (android.util.Log.isLoggable("ffleise", android.util.Log.DEBUG)) f *= .03f; // tests on the TV, whose HDMI volume is fixed: "setprop log.tag.ffleise DEBUG"
        try {
            if (mp != null) mp.setVolume(f * rampIn * gMp, f * rampIn * gMp);
            if (fadeMp != null) fadeMp.setVolume(f * rampOut * gFade, f * rampOut * gFade);
            if (nextMp != null) nextMp.setVolume(f * gNext, f * gNext);
            if (xp != null) xp.setVolume(Math.min(1f, f));
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ reports to Jellyfin + book position
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if ((mp == null && xp == null) || !want) return;
            reportTick();
            saveBook();
            saveExt(); // podcast position every 10 s
            Track c = q.current();
            if (c != null && !c.isBook() && !c.isExternal()) jf.prefs.edit().putLong("q_pos", positionMs()).apply(); // the place survives the app being killed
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

    private Track started; // the song whose start was reported last
    private boolean goesOn; // loaded again in the middle of a play (seek or retry of a stream)

    /** The server counts a play with every "Playing": a song that only had to be loaded again must not count twice. */
    private void reportStart() {
        Track t = q.current();
        boolean same = goesOn && t == started && !t.unknown;
        goesOn = false;
        started = t;
        if (same) report("Progress", "TimeUpdate"); else report("Playing");
    }

    private void report(String kind, String event) {
        Track t = q.current();
        if (t == null || t.isExternal()) return; // external tracks are never reported to Jellyfin
        lastReport = SystemClock.elapsedRealtime();
        String b = body(t, positionMs(), event), path = kind.equals("Playing") ? "/Sessions/Playing" : "/Sessions/Playing/Progress";
        final boolean start = kind.equals("Playing");
        io.execute(() -> {
            try {
                jf.http("POST", path, b);
                if (start) t.unknown = false;
                if (late) { late = false; ProgressQueue.flush(app, jf, null); } // back online: the songs heard meanwhile
            } catch (Exception e) { if (start) t.unknown = true; }
        });
    }

    private boolean late = true; // songs may wait in ProgressQueue, also from an earlier run (io thread)

    private void reportStop() { Track t = q.current(); if (t != null) reportStopAt(t, positionMs()); }

    /** Stopped goes out once per loaded track (reset in loadCurrent and on the gapless/crossfade switch). */
    private boolean stopSent;

    /** Ids of the last songs played, skipped ones too, oldest first: shuffle plays them last, so it does not start with the same ones again. */
    private final java.util.LinkedHashSet<String> heard = new java.util.LinkedHashSet<>();
    private static final int HEARD_MAX = 1000;
    private final java.util.Map<String, Integer> heardAt = new java.util.HashMap<>();
    private void rankHeard() { heardAt.clear(); int n = 0; for (String s : heard) heardAt.put(s, ++n); }

    private void reportStopAt(Track t, long posMs) {
        if (t == null || stopSent || t.isExternal()) return;
        stopSent = true;
        if (!t.isBook()) {
            heard.remove(t.id());
            heard.add(t.id());
            if (heard.size() > HEARD_MAX) heard.remove(heard.iterator().next());
            rankHeard();
            jf.prefs.edit().putString("heard", String.join(",", heard)).apply();
            if (posMs >= 30_000) Taste.note(jf, t.id(), false);
        }
        String b = body(t, posMs, null), user = jf.user();
        final long now = System.currentTimeMillis();
        io.execute(() -> {
            boolean sent = true;
            try { jf.http("POST", "/Sessions/Playing/Stopped", b); } catch (Exception e) { sent = false; }
            if (t.isBook() || !ProgressQueue.songMissing(t.unknown, posMs, t.runMs)) return;
            ProgressQueue.addSong(app, user, t.id(), now);
            late = !sent;
            if (sent) ProgressQueue.flush(app, jf, null);
        });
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
    android.graphics.Bitmap cover() { return artBm; } // the widget shows the same cover as the notification

    MediaSession.Token token() { try { return session.getSessionToken(); } catch (Exception e) { return null; } }

    /** Cover of the session / notification: loaded once per track (in the background), then metadata and notification are redrawn. */
    private String artFor = "", litFor = "";
    private android.graphics.Bitmap artBm;

    private boolean carBusy;
    private String carNote = "";

    /** The car asked for something: busy = still looking for it; note = why nothing came of it ("" = fine). Main thread. */
    void car(boolean busy, String note) {
        carBusy = busy;
        carNote = note;
        if (!note.isEmpty() && DriveReceiver.front != null) say(note); // asked on the phone itself (driving mode): the note must be seen
        publish();
        carNote = "";
    }

    /** Nothing loaded: the car and the Assistant still have to know what they may ask for. */
    private void publishIdle() {
        PlaybackState.Builder b = new PlaybackState.Builder().setState(carBusy ? PlaybackState.STATE_CONNECTING : carNote.isEmpty() ? PlaybackState.STATE_NONE : PlaybackState.STATE_ERROR, 0, 0f)
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_FROM_MEDIA_ID | PlaybackState.ACTION_PLAY_FROM_SEARCH);
        if (!carNote.isEmpty()) b.setErrorMessage(carNote);
        session.setPlaybackState(b.build());
    }

    private void publish() {
        Remote.audioState(this); // remote control through Jellyfin: link while playing, Playstate commands while a track is loaded
        Track t = q.current();
        try {
            session.setActive(t != null);
            if (t == null) { if (!litFor.isEmpty()) HomeNet.light(jf, null); artFor = litFor = ""; artBm = null; publishIdle(); return; }
            if (!artFor.equals(t.id())) {
                artFor = t.id();
                artBm = null;
                final String id = t.id();
                Jf.Pic pic = t.isExternal() ? null : Jf.poster(t.it, 512);
                String url = t.isExternal() ? t.imageUrl : pic == null ? null : pic.url; // external artwork: plain fetch, no Jellyfin header
                try { // what "Play" brings back (AutoService.resume / recent root): kind, id, texts, plain cover address
                    android.content.SharedPreferences.Editor e = jf.prefs.edit().putString("last_kind", t.isRadio() ? "radio" : t.isPodcast() ? "podcast" : t.isBook() ? "book" : "music")
                            .putString("last_id", t.isBook() ? t.bookId : "").putString("last_title", t.isBook() && !t.album.isEmpty() ? t.album : t.title)
                            .putString("last_sub", t.isBook() && t.artist.isEmpty() ? "" : t.artist).putString("last_art", url == null ? "" : url);
                    if (t.isPodcast()) e.putString("last_pod", new JSONObject().put("g", t.extKey).put("t", t.title).put("u", t.streamUrl).put("d", t.runMs).put("s", t.artist).put("i", t.imageUrl == null ? "" : t.imageUrl).toString());
                    e.apply();
                } catch (Exception ignored) {}
                if (url != null) try {
                    Img.get(app, url, b -> {
                        if (b == null || !id.equals(artFor)) return;
                        // own small copy: the notification parcels it (1 MB at 512 px), and a cache bitmap must not be shared with it
                        try { int m = Math.max(b.getWidth(), b.getHeight()); float k = Math.min(1f, 320f / Math.max(1, m)); b = android.graphics.Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true); } catch (Exception e) { return; }
                        artBm = b;
                        MusicWidget.update(app);
                        publish();
                        AudioService.art(app, b, this);
                    });
                } catch (Exception ignored) {}
                AudioService.art(app, null, this);
            }
            if (want && artBm != null && !litFor.equals(t.id()) && !t.isExternal() && !t.isBook()) { // lamps in the colour of the cover
                litFor = t.id();
                HomeNet.light(jf, MusicUi.accent(artBm));
            }
            lyrKick();
            String who = lyricLine != null ? lyricLine : t.isBook() && t.artist.isEmpty() ? t.album : t.artist;
            MediaMetadata.Builder mb = new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_MEDIA_ID, t.id())
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t.title).putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, t.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, who).putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, who)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album).putString(MediaMetadata.METADATA_KEY_GENRE, t.genre == null ? "" : t.genre)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, t.isRadio() ? -1 : durationMs())
                    .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, q.index() + 1).putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, q.size());
            if (t.raw != null && !t.raw.optString("AlbumArtist").isEmpty()) mb.putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, t.raw.optString("AlbumArtist"));
            if (artBm != null) mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artBm).putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, artBm);
            session.setMetadata(mb.build());
            int st = want && !lostFocus ? (playing() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_BUFFERING) : PlaybackState.STATE_PAUSED; // playing() also knows the external (Exo) path
            if (!error.isEmpty() && !want) st = PlaybackState.STATE_ERROR;
            if (carBusy && st != PlaybackState.STATE_PLAYING) st = PlaybackState.STATE_CONNECTING;
            long acts = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_FROM_MEDIA_ID | PlaybackState.ACTION_PLAY_FROM_SEARCH | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO
                    | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
                    | PlaybackState.ACTION_SKIP_TO_PREVIOUS; // previous = restart / previous chapter, always possible
            if (q.peekNext(false) >= 0 || t.chapMs.length > 0 || (!t.isBook() && !t.isExternal() && autoMix())) acts |= PlaybackState.ACTION_SKIP_TO_NEXT;
            if (t.isRadio()) { // live: no seek bar, no jumps; next / previous = the next / previous favourite station
                acts &= ~(PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND);
                if (Radio.favs(app).size() > 1) acts |= PlaybackState.ACTION_SKIP_TO_NEXT; else acts &= ~PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            }
            PlaybackState.Builder pb = new PlaybackState.Builder().setState(st, t.isRadio() ? PlaybackState.PLAYBACK_POSITION_UNKNOWN : positionMs(), st == PlaybackState.STATE_PLAYING ? speed() : 0f)
                    .setActions(acts).setActiveQueueItemId(q.index());
            if (!t.isRadio()) { // Android Auto buttons: music = shuffle / repeat / heart, podcast and audiobook = -15 s / +30 s
                if (t.isPodcast() || t.isBook()) {
                    pb.addCustomAction(AutoLogic.ACT_BACK, "15 s zurück", R.drawable.ic_a_back15).addCustomAction(AutoLogic.ACT_FWD, "30 s vor", R.drawable.ic_a_fwd30);
                } else {
                    pb.addCustomAction(AutoLogic.ACT_SHUFFLE, q.shuffle ? "Zufall aus" : "Zufall an", q.shuffle ? R.drawable.ic_a_shuffle_on : R.drawable.ic_a_shuffle);
                    pb.addCustomAction(AutoLogic.ACT_REPEAT, AutoLogic.repeatName(q.repeat), q.repeat == AudioLogic.REPEAT_ONE ? R.drawable.ic_a_repeat_one
                            : q.repeat == AudioLogic.REPEAT_ALL ? R.drawable.ic_a_repeat_all : R.drawable.ic_a_repeat);
                    boolean fav = PhoneFav.is(t);
                    pb.addCustomAction(AutoLogic.ACT_FAV, fav ? "Favorit entfernen" : "Favorit", fav ? R.drawable.ic_a_heart_on : R.drawable.ic_a_heart);
                }
            }
            if (st == PlaybackState.STATE_ERROR) pb.setErrorMessage(error);
            else if (!carNote.isEmpty()) pb.setErrorMessage(carNote); // shown for a moment, what plays goes on
            session.setPlaybackState(pb.build());
        } catch (Exception ignored) {}
    }
}
