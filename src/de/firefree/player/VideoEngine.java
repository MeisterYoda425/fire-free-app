package de.firefree.player;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.SurfaceHolder;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What PlayerActivity needs from a video backend. Two implementations: Exo (Media3 ExoPlayer, the default: MKV / AC3 / HEVC / VP9 /
 * AV1 play directly) and Mp (Android's MediaPlayer, the old path, also for downloaded files). Everything runs on the main thread;
 * callbacks arrive there too and stop after release().
 */
interface VideoEngine {
    interface Cb {
        void prepared();              // ready to play, tracks known
        void firstFrame();            // a picture is on screen (once, after start())
        void buffering(boolean on);   // a stall (not the initial load)
        void seekDone();
        void ended();
        void error(String why);       // German text for the user
        void size(int w, int h);      // display size (pixel aspect applied)
    }

    void setDisplay(SurfaceHolder h);          // null = detach
    long pos();                                // ms, from the start of the stream the engine plays
    long dur();                                // ms, 0 = unknown
    void start();
    void pause();
    void seekTo(long ms);
    void setSpeed(float speed, boolean keepPitch);
    void setVolume(float v);
    int audioSession();
    boolean hasVideo();
    List<String> audioLangs();                 // MediaPlayer only (downloaded files); null = not supported
    boolean selectAudio(Playback.Plan p, int index); // direct play: audio track with Jellyfin index `index`; false = let the server do it
    float buffered();                          // 0..1
    boolean spare();                           // so much is loaded ahead that other downloads may use the line
    String stats();                            // overlay lines (decoder, frames), "" if none
    boolean isExo();
    void release(boolean async);

    // ------------------------------------------------------------------------------------------------ ExoPlayer
    final class Exo implements VideoEngine {
        private final ExoPlayer p;
        private final Cb cb;
        private final Handler h = new Handler(Looper.getMainLooper());
        private boolean dead, readySeen, seeking, wantPlay, frameSeen, frameFired, spare, audioDone;
        private String decoder = "";
        private final Runnable stall, seekGuard;

        private static boolean sameHost(Uri u, Uri home) {
            return u != null && u.getHost() != null && u.getHost().equalsIgnoreCase(home.getHost())
                    && (u.getPort() == home.getPort() || u.getPort() == -1 || home.getPort() == -1);
        }

        /** The file from the server, with the login only for the Jellyfin host. */
        static androidx.media3.datasource.DataSource.Factory http(String auth) {
            DefaultHttpDataSource.Factory plain = new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false)
                    .setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000);
            // Only requests to the Jellyfin host carry the Authorization header (never the token in a URL). A same-protocol redirect is
            // followed by Android's HttpURLConnection (OkHttp), which drops Authorization when the redirect leaves the host.
            final Uri home = Uri.parse(Jf.base);
            final java.util.Map<String, String> hdr = java.util.Collections.singletonMap("Authorization", auth);
            return new androidx.media3.datasource.ResolvingDataSource.Factory(plain, spec ->
                    auth != null && sameHost(spec.uri, home) ? spec.withAdditionalHeaders(hdr) : spec);
        }

        /** startMs: loading begins right there, not at 0; audio: Jellyfin index of the wanted track (-1 = the file's own choice). */
        Exo(Context c, String auth, Playback.Plan pl, long startMs, int audio, SurfaceHolder holder, Cb cb) {
            this.cb = cb;
            stall = () -> { if (!dead && readySeen) cb.buffering(true); };
            androidx.media3.datasource.DataSource.Factory src = pl.ahead ? Ahead.source(c, http(auth)) : new DefaultDataSource.Factory(c, http(auth));
            p = new ExoPlayer.Builder(c, new DefaultRenderersFactory(c).setEnableDecoderFallback(true))
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(src))
                    .setLoadControl(new androidx.media3.exoplayer.DefaultLoadControl.Builder().setTargetBufferBytes(PlayerLogic.bufferBytes(Runtime.getRuntime().maxMemory())).build())
                    .setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false) // focus: PlayerActivity handles it
                    .setHandleAudioBecomingNoisy(false) // PlayerActivity's receiver does that
                    .build();
            seekGuard = () -> { // a seek inside the buffer may not leave READY: do not wait for a state change that never comes
                if (!dead && seeking && p.getPlaybackState() == Player.STATE_READY) { seeking = false; cb.seekDone(); flushFrame(); }
            };
            p.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF); // the screen keeps its mode: a switch is seconds of black at the start
            p.setTrackSelectionParameters(p.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()); // the app draws the subtitles itself
            p.setVideoSurfaceHolder(holder);
            p.addAnalyticsListener(new AnalyticsListener() {
                @Override public void onVideoDecoderInitialized(AnalyticsListener.EventTime t, String name, long a, long b) { decoder = name; }
            });
            p.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int s) {
                    if (dead) return;
                    if (s == Player.STATE_BUFFERING) { h.removeCallbacks(stall); h.postDelayed(stall, 400); } // short buffering (seeks) shows nothing
                    else h.removeCallbacks(stall);
                    if (s == Player.STATE_READY) {
                        boolean sk = seeking;
                        seeking = false;
                        if (!readySeen) { readySeen = true; cb.prepared(); }
                        else { cb.buffering(false); if (sk) { cb.seekDone(); flushFrame(); } }
                    } else if (s == Player.STATE_ENDED) cb.ended();
                }
                @Override public void onTracksChanged(Tracks t) { // the wanted language before anything is buffered in the other one
                    if (dead || audioDone || t.isEmpty()) return;
                    audioDone = true;
                    if (pl.direct && audio >= 0 && pl.audio.size() > 1) selectAudio(pl, audio);
                }
                @Override public void onPlayerError(PlaybackException e) {
                    if (dead) return;
                    Log.w(Playback.TAG, "exo error " + e.getErrorCodeName()); // never the message: it can carry the URL
                    cb.error(describe(e));
                }
                @Override public void onVideoSizeChanged(VideoSize v) {
                    if (dead || v.width <= 0 || v.height <= 0) return;
                    cb.size(Math.round(v.width * (v.pixelWidthHeightRatio > 0 ? v.pixelWidthHeightRatio : 1f)), v.height);
                }
                @Override public void onRenderedFirstFrame() {
                    frameSeen = true;
                    if (!dead && wantPlay && !seeking) flushFrame();
                }
            });
            MediaItem.Builder mi = new MediaItem.Builder().setUri(Uri.parse(pl.url));
            if (!pl.direct && !pl.local) mi.setMimeType(MimeTypes.APPLICATION_M3U8); // the server's transcode is HLS
            if (startMs > 0) p.setMediaItem(mi.build(), startMs); else p.setMediaItem(mi.build());
            p.setPlayWhenReady(false);
            p.prepare();
        }

        /** Exo shows the first picture while still paused; the activity only hears about it once playback was started. */
        private void flushFrame() {
            if (frameSeen && wantPlay && !frameFired && !seeking) { frameFired = true; cb.firstFrame(); }
        }

        static String describe(PlaybackException e) {
            switch (e.errorCode) {
                case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
                case PlaybackException.ERROR_CODE_DECODING_FAILED:
                case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
                case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
                case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
                case PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED:
                    return "Format wird vom Gerät nicht unterstützt";
                case PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED:
                    return "Datei ist beschädigt";
                case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                case PlaybackException.ERROR_CODE_TIMEOUT:
                    return "Zeitüberschreitung beim Laden";
                case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
                    return "Server lehnt die Wiedergabe ab";
                default: return "Wiedergabefehler (" + e.getErrorCodeName() + ")";
            }
        }

        @Override public void setDisplay(SurfaceHolder holder) {
            if (holder == null) p.clearVideoSurface(); else p.setVideoSurfaceHolder(holder);
        }
        @Override public long pos() { return Math.max(0, p.getCurrentPosition()); }
        @Override public long dur() { long d = p.getDuration(); return d == C.TIME_UNSET ? 0 : d; }
        @Override public void start() { wantPlay = true; p.setPlayWhenReady(true); flushFrame(); }
        @Override public void pause() { p.setPlayWhenReady(false); }
        @Override public void seekTo(long ms) {
            seeking = true;
            spare = false;
            p.seekTo(ms);
            h.removeCallbacks(seekGuard);
            h.postDelayed(seekGuard, 1500);
        }
        @Override public void setSpeed(float speed, boolean keepPitch) { p.setPlaybackParameters(new PlaybackParameters(speed, keepPitch ? 1f : speed)); }
        @Override public void setVolume(float v) { p.setVolume(v); }
        @Override public int audioSession() { return p.getAudioSessionId(); }
        @Override public boolean hasVideo() { return p.getCurrentTracks().containsType(C.TRACK_TYPE_VIDEO); }
        @Override public List<String> audioLangs() { return null; }

        @Override public boolean selectAudio(Playback.Plan pl, int index) {
            int ord = -1;
            for (int i = 0; i < pl.audio.size(); i++) if (pl.audio.get(i).index == index) ord = i;
            List<Tracks.Group> ag = new ArrayList<>();
            for (Tracks.Group g : p.getCurrentTracks().getGroups()) if (g.getType() == C.TRACK_TYPE_AUDIO) ag.add(g);
            if (ord < 0 || ag.size() != pl.audio.size()) { Log.i(Playback.TAG, "audio tracks: player sees " + ag.size() + ", server lists " + pl.audio.size()); return false; }
            p.setTrackSelectionParameters(p.getTrackSelectionParameters().buildUpon()
                    .setOverrideForType(new TrackSelectionOverride(ag.get(ord).getMediaTrackGroup(), 0)).build());
            Log.i(Playback.TAG, "audio track " + (ord + 1) + " of " + ag.size() + " selected in the player");
            return true;
        }

        @Override public float buffered() { return p.getBufferedPercentage() / 100f; }
        @Override public boolean spare() { return spare = PlayerLogic.spare(spare, p.getPlaybackState() == Player.STATE_READY, p.isLoading(), p.getTotalBufferedDuration()); }

        @Override public String stats() {
            StringBuilder b = new StringBuilder("Engine  ExoPlayer");
            if (!decoder.isEmpty()) b.append("\nDecoder  ").append(decoder);
            DecoderCounters c = p.getVideoDecoderCounters();
            if (c != null) { c.ensureUpdated(); b.append("\nBilder  ").append(c.renderedOutputBufferCount).append("  verworfen ").append(c.droppedBufferCount); }
            return b.toString();
        }

        @Override public boolean isExo() { return true; }

        @Override public void release(boolean async) { // Exo must be released on its own (main) thread
            if (dead) return;
            dead = true;
            h.removeCallbacksAndMessages(null);
            try {
                DecoderCounters c = p.getVideoDecoderCounters();
                if (c != null) { c.ensureUpdated(); Log.i(Playback.TAG, "rendered " + c.renderedOutputBufferCount + " dropped " + c.droppedBufferCount); }
            } catch (Exception ignored) {}
            try { p.release(); } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------------------------------------------ MediaPlayer (old path)
    final class Mp implements VideoEngine {
        private final MediaPlayer m = new MediaPlayer();
        private boolean dead;
        private float bufferedF;

        Mp(Context c, Playback.Plan p, String auth, SurfaceHolder holder, Cb cb) throws Exception {
            try {
            m.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            m.setDisplay(holder);
            if (p.local) m.setDataSource(p.url); // downloaded file: no network, no header
            else {
                Map<String, String> hd = new HashMap<>();
                hd.put("Authorization", auth); // header: the token stays out of logs
                hd.put("android-allow-cross-domain-redirect", "0"); // a redirect to another host must not receive the token
                hd.put("Accept-Encoding", "identity"); // a proxy that gzips the file breaks byte ranges (sizes no longer match -> HTTP 416)
                m.setDataSource(c, Uri.parse(p.url), hd);
            }
            m.setOnBufferingUpdateListener((x, pct) -> { if (!dead) bufferedF = pct / 100f; });
            m.setOnPreparedListener(x -> { if (!dead) cb.prepared(); });
            m.setOnSeekCompleteListener(x -> { if (!dead) cb.seekDone(); });
            m.setOnVideoSizeChangedListener((x, w, hh) -> { if (!dead) cb.size(w, hh); });
            m.setOnInfoListener((x, what, extra) -> {
                if (dead) return false;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START || what == MediaPlayer.MEDIA_INFO_BUFFERING_END) { cb.buffering(what == MediaPlayer.MEDIA_INFO_BUFFERING_START); return true; }
                if (what != MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) return false;
                cb.firstFrame();
                return true;
            });
            m.setOnCompletionListener(x -> { if (!dead) cb.ended(); });
            m.setOnErrorListener((x, what, extra) -> { if (!dead) cb.error(mpError(what, extra)); return true; });
            m.prepareAsync();
            } catch (Exception e) { try { m.release(); } catch (Exception ignored) {} throw e; } // a half-built engine must not leak the native player
        }

        static String mpError(int what, int extra) {
            switch (extra) {
                case -1010: return "Format wird vom Gerät nicht unterstützt";
                case -1007: return "Datei ist beschädigt";
                case -1004: return "Datei lässt sich nicht lesen";
                case -110: return "Zeitüberschreitung beim Laden";
                default: return "Fehler " + what + "/" + extra;
            }
        }

        @Override public void setDisplay(SurfaceHolder h) { m.setDisplay(h); }
        @Override public long pos() { return m.getCurrentPosition(); }
        @Override public long dur() { int d = m.getDuration(); return d > 0 ? d : 0; }
        @Override public void start() { m.start(); }
        @Override public void pause() { m.pause(); }
        @Override public void seekTo(long ms) { m.seekTo((int) ms); }
        @Override public void setSpeed(float speed, boolean keepPitch) {
            try { m.setPlaybackParams(m.getPlaybackParams().setSpeed(speed).setPitch(keepPitch ? 1f : speed)); }
            catch (Exception e) {
                Log.w(Playback.TAG, "speed: " + e);
                try { m.setPlaybackParams(m.getPlaybackParams().setSpeed(speed)); } catch (Exception ignored) {}
            }
        }
        @Override public void setVolume(float v) { m.setVolume(v, v); }
        @Override public int audioSession() { return m.getAudioSessionId(); }

        @Override public boolean hasVideo() {
            try {
                for (MediaPlayer.TrackInfo t : m.getTrackInfo()) if (t.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) return true;
                return false;
            } catch (Exception e) { return true; }
        }

        @Override public List<String> audioLangs() {
            List<String> l = new ArrayList<>();
            try {
                for (MediaPlayer.TrackInfo t : m.getTrackInfo()) if (t.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) l.add(t.getLanguage());
            } catch (Exception e) { Log.w(Playback.TAG, "local audio tracks: " + e); }
            return l;
        }

        @Override public boolean selectAudio(Playback.Plan p, int index) {
            // Fire TV: selectTrack reports success but keeps playing the first track ("English stays English"): the server delivers it
            if (!p.local && DeviceProfile.amazon()) return false;
            try {
                int ord = -1;
                for (int i = 0; i < p.audio.size(); i++) if (p.audio.get(i).index == index) ord = i;
                List<Integer> at = new ArrayList<>();
                MediaPlayer.TrackInfo[] ti = m.getTrackInfo();
                for (int i = 0; i < ti.length; i++) if (ti[i].getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) at.add(i);
                if (ord >= 0 && at.size() == p.audio.size()) {
                    m.selectTrack(at.get(ord));
                    boolean okSel = m.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) == at.get(ord);
                    Log.i(Playback.TAG, "audio track " + (okSel ? "selected" : "NOT taken") + " in the player (" + (ord + 1) + " of " + at.size() + ")");
                    return okSel;
                }
                Log.i(Playback.TAG, "audio tracks: player sees " + at.size() + ", server lists " + p.audio.size());
            } catch (Exception e) { Log.w(Playback.TAG, "selectTrack: " + e); }
            return false;
        }

        @Override public float buffered() { return bufferedF; }
        @Override public boolean spare() { return true; } // MediaPlayer does not tell

        @Override public String stats() {
            if (Build.VERSION.SDK_INT < 26) return "";
            StringBuilder b = new StringBuilder("Engine  MediaPlayer");
            try {
                android.os.PersistableBundle mb = m.getMetrics();
                if (mb != null) {
                    String dc = mb.getString(MediaPlayer.MetricsConstants.CODEC_VIDEO, "");
                    if (!dc.isEmpty()) b.append("\nDecoder  ").append(dc);
                    int fr = mb.getInt(MediaPlayer.MetricsConstants.FRAMES, -1), dr = mb.getInt(MediaPlayer.MetricsConstants.FRAMES_DROPPED, -1);
                    if (fr >= 0) b.append("\nBilder  ").append(fr).append("  verworfen ").append(Math.max(0, dr));
                }
            } catch (Throwable ignored) {}
            return b.toString();
        }

        @Override public boolean isExo() { return false; }

        @Override public void release(boolean async) {
            if (dead) return;
            dead = true;
            if (async) new Thread(() -> { try { m.release(); } catch (Exception ignored) {} }, "ffplay-release").start(); // HLS release can block for seconds
            else try { m.release(); } catch (Exception ignored) {}
        }
    }
}
