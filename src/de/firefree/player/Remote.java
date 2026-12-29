package de.firefree.player;

import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Play on this device" and "phone as remote" through Jellyfin's session API (no server code of our own).
 * Every app instance tells Jellyfin what it can do (POST /Sessions/Capabilities/Full) and holds a WebSocket /socket while somebody
 * holds the link: a started activity (foreground), a running video, or music that is playing. Jellyfin then lists this device as a
 * controllable session; its commands (Play, Playstate, GeneralCommand) arrive here, are parsed by RemoteMsg (whitelist, GUID ids only)
 * and handed to the running player through {@link Target}. The token goes only in the Authorization header (never in the URL) and is never logged.
 */
final class Remote {
    private Remote() {}

    static final String TAG = "ffremote";

    /** What a player offers to the remote. All calls come on the main thread. Missing abilities do nothing. */
    abstract static class Target {
        void pause() {}
        void unpause() {}
        void toggle() {}
        void seekTo(long ms) {}
        void seekBy(long ms) {}
        void stop() {}
        void next() {}
        void prev() {}
        void audio(int streamIndex) {}
        /** -1 = off */
        void subtitle(int streamIndex) {}
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-remote-io"); t.setDaemon(true); return t; });
    private static final Object LK = new Object();
    private static final Set<Object> OWNERS = Collections.newSetFromMap(new IdentityHashMap<>());
    private static Jf jf;
    private static int gen;
    private static volatile Socket sock;
    private static volatile Target video, audio;
    private static volatile Nav nav;

    // ------------------------------------------------------------------ hooks for the players and screens
    /** The video player of PlayerActivity; clear it with the same object (an older instance never removes a newer one's hook). */
    static void setVideo(Target t) { video = t; }
    static void clearVideo(Target t) { if (video == t) video = null; }

    /** Opens/closes the link for `owner` (a started activity, a video player, the music player). Many owners share one socket. */
    static void hold(Object owner, Jf j) {
        if (owner == null || j == null) return;
        synchronized (LK) {
            jf = j;
            OWNERS.add(owner);
            if (!threadRunning) start();
        }
    }

    static void drop(Object owner) {
        synchronized (LK) {
            if (!OWNERS.remove(owner) || !OWNERS.isEmpty()) return;
            gen++;
            threadRunning = false;
            LK.notifyAll();
        }
        closeSocket();
    }

    /** Screen that can open a title page when Jellyfin sends DisplayContent (MainActivity / PhoneActivity while started). */
    static void setNav(Nav n) { nav = n; }
    static void clearNav(Nav n) { if (nav == n) nav = null; }

    /** From AudioPlayer.publish(): the music player answers Playstate while it has a track and keeps the link while it plays. */
    static void audioState(AudioPlayer ap) {
        audio = ap.hasTrack() ? MUSIC : null;
        if (ap.wantsPlay()) hold(ap, ap.jf); else drop(ap);
    }

    private static final Target MUSIC = new Target() {
        private AudioPlayer p() { return AudioPlayer.peek(); }
        @Override void pause() { AudioPlayer a = p(); if (a != null) a.pause(); }
        @Override void unpause() { AudioPlayer a = p(); if (a != null) a.play(); }
        @Override void toggle() { AudioPlayer a = p(); if (a != null) a.toggle(); }
        @Override void seekTo(long ms) { AudioPlayer a = p(); if (a != null) a.seekTo(ms); }
        @Override void seekBy(long ms) { AudioPlayer a = p(); if (a != null) a.skipBy(ms); }
        @Override void stop() { AudioPlayer a = p(); if (a != null) a.stop(); }
        @Override void next() { AudioPlayer a = p(); if (a != null) a.next(); }
        @Override void prev() { AudioPlayer a = p(); if (a != null) a.prev(); }
    };

    private static boolean threadRunning;

    private static void start() {
        final int g = ++gen;
        threadRunning = true;
        Thread t = new Thread(() -> loop(g), "ff-remote");
        t.setDaemon(true);
        t.start();
    }

    private static boolean alive(int g) { synchronized (LK) { return g == gen && threadRunning; } }

    private static void closeSocket() {
        Socket s = sock;
        sock = null;
        if (s != null) new Thread(() -> { try { s.close(); } catch (Exception ignored) {} }, "ff-remote-close").start();
    }

    // ------------------------------------------------------------------ connection
    private static void loop(int g) {
        long backoff = 1000;
        while (alive(g)) {
            long t0 = System.currentTimeMillis();
            try {
                run(g);
            } catch (Exception e) {
                Log.i(TAG, "link: " + e.getClass().getSimpleName() + (e instanceof java.io.IOException ? " " + safe(e.getMessage()) : ""));
            }
            if (!alive(g)) break;
            backoff = System.currentTimeMillis() - t0 > 15_000 ? 1000 : Math.min(60_000, backoff * 2);
            synchronized (LK) {
                try { if (alive(g)) LK.wait(backoff); } catch (InterruptedException e) { return; }
            }
        }
    }

    /** Message text without anything that looks like a URL or token (only the first 60 printable characters). */
    private static String safe(String m) {
        if (m == null) return "";
        m = m.replaceAll("[^ -~]", "");
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    private static void run(int g) throws Exception {
        final Jf j;
        synchronized (LK) { j = jf; }
        String token = j == null ? null : j.prefs.getString("token", null);
        if (token == null || j.server().isEmpty()) { // not signed in yet: look again soon (no backoff growth)
            synchronized (LK) { if (alive(g)) LK.wait(3000); }
            return;
        }
        postCapabilities(j);
        if (!alive(g)) return;

        URL u = new URL(j.server());
        boolean tls = u.getProtocol().equals("https");
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
        String prefix = u.getPath() == null ? "" : u.getPath().replaceAll("/+$", "");
        String path = prefix + "/socket?deviceId=" + enc(j.deviceId); // the token goes as Authorization header, never into the URL

        Socket s = new Socket();
        s.connect(new InetSocketAddress(host.startsWith("[") ? host.substring(1, host.length() - 1) : host, port), 6000);
        if (tls) {
            SSLSocket ss = null;
            try {
                ss = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(s, host, port, true);
                ss.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ss.getSession())) throw new java.io.IOException("certificate does not match the host");
            } catch (Exception e) { // no leaked socket per retry on a flaky network
                try { (ss != null ? ss : s).close(); } catch (Exception ignored) {}
                throw e;
            }
            s = ss;
        }
        s.setTcpNoDelay(true);
        s.setSoTimeout(100_000);
        final Socket fs = s;
        synchronized (LK) {
            if (!alive(g)) { try { fs.close(); } catch (Exception ignored) {} return; }
            sock = fs; // only the current generation owns the shared field
        }
        try {
        final InputStream in = new java.io.BufferedInputStream(fs.getInputStream());
        final OutputStream out = fs.getOutputStream();
        final SecureRandom rnd = new SecureRandom();
        String key = RemoteWs.newKey(rnd);
        String req = RemoteWs.request(u.getPort() > 0 ? host + ":" + port : host, path, key, j.auth());
        out.write(req.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        RemoteWs.readUpgrade(in, key);
        Log.i(TAG, "connected");

        final long[] every = {30_000};
        Thread ka = new Thread(() -> {
            try {
                while (alive(g) && !fs.isClosed()) {
                    RemoteWs.send(out, RemoteWs.TEXT, "{\"MessageType\":\"KeepAlive\"}".getBytes(StandardCharsets.UTF_8), rnd);
                    RemoteWs.send(out, RemoteWs.PING, new byte[0], rnd); // the server's pong keeps the read timeout honest
                    Thread.sleep(every[0]);
                }
            } catch (Exception e) {
                try { fs.close(); } catch (Exception ignored) {}
            }
        }, "ff-remote-ka");
        ka.setDaemon(true);
        ka.start();
        try {
            int code = RemoteWs.pump(in, out, text -> {
                RemoteMsg.Cmd c = RemoteMsg.parse(text);
                if (c == null) return;
                if (c.kind == RemoteMsg.KEEPALIVE) {
                    every[0] = Math.max(5000, c.value * 500L);
                    try { fs.setSoTimeout((int) Math.min(Integer.MAX_VALUE, every[0] * 4 + 5000)); } catch (Exception ignored) {}
                    return;
                }
                MAIN.post(() -> handle(c));
            }, rnd);
            Log.i(TAG, "closed " + code);
        } finally {
            ka.interrupt();
        }
        } finally {
            try { fs.close(); } catch (Exception ignored) {}
            synchronized (LK) { if (sock == fs) sock = null; }
        }
    }

    private static void postCapabilities(Jf j) throws Exception {
        java.util.List<String> cmds = new java.util.ArrayList<>(java.util.Arrays.asList("DisplayContent", "SetAudioStreamIndex", "SetSubtitleStreamIndex", "VolumeUp", "VolumeDown", "SetVolume"));
        if (PhoneActivity.isTv(j.ctx)) { java.util.Collections.addAll(cmds, RemoteMsg.KEYS); cmds.add("SendString"); } // the arrow pad and the keyboard of a remote
        JSONObject o = new JSONObject()
                .put("PlayableMediaTypes", new JSONArray().put("Video").put("Audio"))
                .put("SupportedCommands", new JSONArray(cmds))
                .put("SupportsMediaControl", true)
                .put("SupportsPersistentIdentifier", false);
        j.http("POST", "/Sessions/Capabilities/Full", o.toString());
    }

    // ------------------------------------------------------------------ commands (main thread)
    private static Target current() { Target v = video; return v != null ? v : audio; }

    private static final java.util.concurrent.ExecutorService KEYS = java.util.concurrent.Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-keys"); t.setDaemon(true); return t; });

    private static void handle(RemoteMsg.Cmd c) {
        try {
            switch (c.kind) {
                case RemoteMsg.PLAY: play(c); break;
                case RemoteMsg.STATE: state(c); break;
                case RemoteMsg.DISPLAY: { Nav n = nav; if (n != null) n.openDetail(c.ids.get(0)); break; }
                case RemoteMsg.AUDIO: { Target t = video; if (t != null) t.audio(c.index); break; }
                case RemoteMsg.SUBTITLE: { Target t = video; if (t != null) t.subtitle(c.index); break; }
                case RemoteMsg.KEY: if (jf != null && PhoneActivity.isTv(jf.ctx)) KEYS.execute(() -> {
                    try { new android.app.Instrumentation().sendKeyDownUpSync(c.value); } catch (Exception e) { Log.w(TAG, "key: " + e.getClass().getSimpleName()); } // another app is in front: Android refuses
                }); break;
                case RemoteMsg.TEXT: { // into the open keyboard, else into the search; never into a password or PIN
                    Nav n = nav;
                    if (n != null && video == null && PhoneActivity.isTv(jf.ctx) && !TvKeyboard.put(c.name)) n.searchFor(c.name);
                    break;
                }
                case RemoteMsg.VOL_UP: case RemoteMsg.VOL_DOWN: case RemoteMsg.VOL_SET: volume(c); break;
                default: break;
            }
        } catch (Exception e) {
            Log.w(TAG, "command " + c.kind + ": " + e.getClass().getSimpleName());
        }
    }

    private static void state(RemoteMsg.Cmd c) {
        Target t = current();
        if (t == null) return;
        switch (c.name) {
            case "Pause": t.pause(); break;
            case "Unpause": t.unpause(); break;
            case "PlayPause": t.toggle(); break;
            case "Stop": t.stop(); break;
            case "NextTrack": t.next(); break;
            case "PreviousTrack": t.prev(); break;
            case "Seek": t.seekTo(c.ticks / 10_000L); break;
            case "Rewind": t.seekBy(-10_000); break;
            case "FastForward": t.seekBy(10_000); break;
            default: break;
        }
    }

    /** One step; false = this device has a fixed volume. */
    static boolean louder(Context c, boolean up) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null || am.isVolumeFixed()) return false;
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
        return true;
    }

    private static void volume(RemoteMsg.Cmd c) {
        Jf j = jf;
        if (j == null) return;
        AudioManager am = (AudioManager) j.ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null || am.isVolumeFixed()) return;
        if (c.kind == RemoteMsg.VOL_UP) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
        else if (c.kind == RemoteMsg.VOL_DOWN) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
        else am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * c.value / 100f), AudioManager.FLAG_SHOW_UI);
    }

    // ------------------------------------------------------------------ Play
    /** What the ids are (one request, ids come back in any order), then music into AudioPlayer or the first video into PlayerActivity. */
    private static void play(RemoteMsg.Cmd c) {
        final Jf j = jf;
        if (j == null) return;
        IO.execute(() -> {
            try {
                String q = "/Items?userId=" + j.user() + "&Ids=" + android.text.TextUtils.join(",", c.ids) + "&Fields=MediaSources,Genres,Chapters" + MusicApi.ART;
                JSONArray items = new JSONObject(j.http("GET", q, null)).optJSONArray("Items");
                Map<String, JSONObject> byId = new HashMap<>();
                for (int i = 0; items != null && i < items.length(); i++) {
                    JSONObject o = items.optJSONObject(i);
                    if (o != null) byId.put(RemoteMsg.plain(o.optString("Id")), o);
                }
                List<JSONObject> ordered = new ArrayList<>();
                int start = 0;
                for (int i = 0; i < c.ids.size(); i++) {
                    JSONObject o = byId.get(c.ids.get(i));
                    if (o == null) continue;
                    if (i == c.startIndex) start = ordered.size();
                    ordered.add(o);
                }
                if (ordered.isEmpty()) return;
                JSONObject first = ordered.get(Math.min(start, ordered.size() - 1));
                String type = first.optString("Type"), media = first.optString("MediaType");
                final long ticks = c.ticks;
                if (media.equals("Audio")) {
                    List<AudioPlayer.Track> tracks = new ArrayList<>();
                    for (JSONObject o : ordered) if (o.optString("MediaType").equals("Audio")) tracks.add(AudioPlayer.Track.of(o));
                    final int st = Math.min(start, tracks.size() - 1);
                    MAIN.post(() -> playMusic(j, tracks, st, ticks / 10_000L));
                } else if (media.equals("Video")) {
                    final String id = RemoteMsg.plain(first.optString("Id"));
                    MAIN.post(() -> playVideo(j, id, ticks));
                } else if (type.equals("Series")) {
                    List<Jf.Item> n = Jf.parse(j.nextUp(RemoteMsg.plain(first.optString("Id"))));
                    if (!n.isEmpty()) { final Jf.Item e = n.get(0); MAIN.post(() -> playVideo(j, e.id, ticks > 0 ? ticks : e.posTicks)); }
                } else if (type.equals("MusicAlbum") || type.equals("Playlist")) {
                    MusicApi api = new MusicApi(j);
                    String id = RemoteMsg.plain(first.optString("Id"));
                    List<AudioPlayer.Track> tracks = new ArrayList<>();
                    for (JSONObject o : type.equals("Playlist") ? api.playlistTracks(id) : api.albumTracks(id)) tracks.add(AudioPlayer.Track.of(o));
                    if (!tracks.isEmpty()) MAIN.post(() -> playMusic(j, tracks, 0, 0));
                } // anything else (a folder the server did not expand): ignored
            } catch (Exception e) {
                Log.w(TAG, "play: " + e.getClass().getSimpleName());
            }
        });
    }

    private static boolean activityShown() {
        synchronized (LK) { for (Object o : OWNERS) if (o instanceof android.app.Activity) return true; }
        return false;
    }

    private static boolean launcherInstalled(Context c) {
        try { c.getPackageManager().getPackageInfo(RelayLogic.LAUNCHER, 0); return true; } catch (Exception e) { return false; }
    }

    /**
     * No screen of ours is open (TV idle behind the link service): Android blocks our own activity start, the launcher (home app) may do it.
     * The broadcast carries a PendingIntent of ours; the launcher checks its creator package (set by the system, not forgeable) and starts
     * the existing OPEN intent. Only id and position travel, never a token.
     */
    private static boolean relayToLauncher(Context c, String id, long ticks) {
        String cid = RelayLogic.cleanId(id);
        if (cid == null || !RelayLogic.useLauncher(activityShown(), launcherInstalled(c))) return false;
        android.app.PendingIntent auth = android.app.PendingIntent.getBroadcast(c, 0, new Intent("de.firefree.player.AUTH").setPackage(c.getPackageName()),
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        c.sendBroadcast(new Intent(RelayLogic.ACTION).setPackage(RelayLogic.LAUNCHER).putExtra("auth", auth).putExtra("id", cid).putExtra("startTicks", RelayLogic.cleanTicks(ticks)));
        return true;
    }

    private static void playVideo(Jf j, String id, long ticks) {
        if (relayToLauncher(j.ctx, id, ticks)) return;
        Intent i = new Intent(j.ctx, PlayerActivity.class).putExtra(PlayerActivity.EXTRA_ID, id).putExtra(PlayerActivity.EXTRA_START, ticks)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); // no Activity as context: the application context needs the flag
        j.ctx.startActivity(i);
    }

    private static void playMusic(Jf j, List<AudioPlayer.Track> tracks, int start, long startMs) {
        if (tracks.isEmpty()) return;
        Target v = video;
        if (v != null) v.stop(); // a video still on screen would pause the music again
        AudioPlayer.get(j.ctx, j).playList(tracks, Math.max(0, Math.min(start, tracks.size() - 1)), false, startMs);
    }
}
