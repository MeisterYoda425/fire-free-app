package de.firefree.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.media.session.MediaSession;
import android.os.Build;
import android.os.IBinder;

import java.io.File;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Keeps the process in the foreground while music plays, so Android does not stop playback when another app (or the home screen)
 * is in front, and shows the media notification: MediaStyle bound to the player's MediaSession (lock screen, notification shade,
 * Quick Settings player with seek bar, Bluetooth/headset buttons, Android Auto metadata), cover as large icon, buttons
 * prev / play-pause / next (audiobook: back / play-pause / forward) and "+10 Min." while the sleep timer runs.
 * MediaStyle notifications of a media session are exempt from the Android 13 notification permission; for the rest the channel is
 * created early (AudioPlayer constructor, with an activity in front), which makes Android ask once (targetSdk 28 apps are asked by
 * the system itself). Started and updated only by AudioPlayer (sync), button presses come back here as intents.
 */
public final class AudioService extends Service {
    static final String CHANNEL = "playback";
    private static final int ID = 7;
    static final String A_PREV = "ff.prev", A_TOGGLE = "ff.toggle", A_NEXT = "ff.next", A_BACK = "ff.back", A_FWD = "ff.fwd", A_SLEEP10 = "ff.sleep10", A_STOP = "ff.stop";
    // Alarm fallback: when the alarm's music/radio could not start, the system alarm ringtone rings (looping, USAGE_ALARM) until stopped.
    static final String A_RINGSTOP = "ff.ringstop", RING_CHANNEL = "alarmring";
    private static final int RING_ID = 8;
    private static final long RING_MAX_MS = 10 * 60_000L; // never rings forever
    private static MediaPlayer ring;
    private static ToneGenerator beep; // when the system has no ringtone that plays
    private static final Handler ringMain = new Handler(Looper.getMainLooper());
    private static Context ringApp;
    private static final Runnable ringTimeout = () -> ringStop(ringApp);
    private static String title = "", artist = "";
    private static Bitmap art;
    private static MediaSession.Token token;
    private static boolean active, playing, shown, book, live, sleeping; // foreground service running / sound wanted / notification may be on screen

    /** The notification channel; created as soon as the player exists (Android 13+ asks for the notification permission then). */
    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Wiedergabe", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                nm.createNotificationChannel(ch);
            }
        } catch (Exception ignored) {}
    }

    /** Cover of the playing track (null = none yet): updates a visible notification. */
    static void art(Context app, Bitmap b, AudioPlayer p) { art = b; if (shown) refresh(app, p); }

    /** Called by AudioPlayer after every state change (main thread). Starts the service while sound runs, ends it when nothing is queued. */
    static void sync(Context app, AudioPlayer p) {
        AudioPlayer.Track t = p.current();
        title = t == null ? "" : t.title;
        artist = t == null ? "" : t.isBook() && t.artist.isEmpty() ? t.album : t.artist;
        book = t != null && (t.isBook() || t.isPodcast()); // back / forward buttons
        live = t != null && t.isRadio();                   // pause + stop only
        sleeping = p.sleepMode() != 0;
        token = p.token();
        if (t == null) art = null;
        boolean on = t != null && p.wantsPlay();
        playing = on;
        Intent i = new Intent(app, AudioService.class);
        if (on) {
            active = true;
            shown = true;
            send(app, i);
        } else if (active) {
            active = false;
            shown = t != null;
            // Never stopService: a startForegroundService that is stopped before startForeground crashes the app. Both ways end through
            // onStartCommand, which always calls startForeground first. Paused: leave the foreground but keep the notification.
            send(app, i.putExtra(t == null ? "stop" : "pause", true));
        } else if (shown && t == null) {
            // Paused earlier (notification kept), now the queue is gone: no service is running any more, remove the notification directly.
            shown = false;
            NotificationManager nm = (NotificationManager) app.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(ID);
        } else if (shown) refresh(app, p); // paused and still shown: new title / cover / timer state
    }

    /** Redraws the kept notification of a paused player (no service running). */
    private static void refresh(Context app, AudioPlayer p) {
        if (active) { send(app, new Intent(app, AudioService.class)); return; }
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && p.current() != null) nm.notify(ID, build(app));
        } catch (Exception ignored) {}
    }

    private static void send(Context app, Intent i) {
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
        } catch (Exception e) { android.util.Log.w("ffaudio", "service start refused: " + e.getClass().getSimpleName()); } // e.g. the app is in the background and may not start a service
    }

    /** Alarm: promotes the process to a foreground service at once (inside the alarm's start window), before the slow network fetch. A later sync() ends it if nothing plays. */
    static void alarmStart(Context c) {
        active = true;
        send(c.getApplicationContext(), new Intent(c, AudioService.class));
    }

    /** Starts the system alarm ringtone (main thread). The sound starts here at once; the service + notification with "Stopp" follow if Android allows. */
    static void ring(Context c) {
        final Context app = c.getApplicationContext();
        if (ringing()) return;
        ringApp = app;
        for (int type : new int[] {RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION}) {
            MediaPlayer m = alarmPlayer(app);
            try { // each on its own: "no alarm tone" in the system settings fails here, not in getDefaultUri
                m.setDataSource(app, RingtoneManager.getDefaultUri(type));
                m.setLooping(true);
                m.prepare();
                m.start();
                ring = m;
                break;
            } catch (Exception e) { m.release(); }
        }
        if (ring == null) try {
            beep = new ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME);
            beep.startTone(ToneGenerator.TONE_SUP_RINGTONE); // repeats until stopped
        } catch (Exception e) { beep = null; send(app, new Intent(app, AudioService.class).setAction(A_RINGSTOP)); return; } // no sound at all: at least let the service leave
        ringMain.removeCallbacks(ringTimeout);
        ringMain.postDelayed(ringTimeout, RING_MAX_MS);
        ringShow(app);
    }

    /** Counts what the user stopped or paused by hand: an alarm whose music is still loading then stays silent. Main thread. */
    static int stops;

    static boolean ringing() { return ring != null || beep != null; }

    private static MediaPlayer alarmPlayer(Context app) {
        MediaPlayer m = new MediaPlayer();
        m.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        m.setWakeMode(app, android.os.PowerManager.PARTIAL_WAKE_LOCK);
        return m;
    }

    /** The service and the notification with "Stopp" for what rings. */
    private static void ringShow(Context app) {
        try {
            Intent i = new Intent(app, AudioService.class).setAction(A_RINGSTOP).putExtra("ring", true);
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
        } catch (Exception e) { // not allowed from the background: a plain notification still gives the "Stopp" button
            try { ((NotificationManager) app.getSystemService(NOTIFICATION_SERVICE)).notify(RING_ID, ringNote(app)); } catch (Exception ignored) {}
        }
    }

    /**
     * "DJ weckt dich": the prepared files one after the other, as loud as an alarm. Then `next` starts the music (false = there is none);
     * its start ends this through ringStop. Without music 15 s later the song starts again, and without a song the ringtone rings.
     */
    static void wake(Context c, List<File> files, BooleanSupplier next) {
        final Context app = c.getApplicationContext();
        if (ringing()) return;
        ringApp = app;
        if (!piece(app, files, 0, next)) { ring(app); return; }
        ringMain.removeCallbacks(ringTimeout);
        ringMain.postDelayed(ringTimeout, 2 * RING_MAX_MS);
        ringShow(app);
    }

    private static boolean piece(Context app, List<File> files, int from, BooleanSupplier next) {
        for (int i = from; i < files.size(); i++) {
            final int at = i;
            final MediaPlayer m = alarmPlayer(app);
            try {
                m.setDataSource(files.get(i).getPath());
                m.prepare();
                m.setOnCompletionListener(x -> ended(app, files, at, next, m));
                m.setOnErrorListener((x, what, extra) -> { ended(app, files, at, next, m); return true; });
                m.setVolume(.02f, .02f);
                m.start();
            } catch (Exception e) { m.release(); continue; }
            if (ring != null) ring.release();
            ring = m;
            final boolean song = DjWake.SONG.equals(files.get(i).getName());
            final long t0 = android.os.SystemClock.elapsedRealtime();
            new Runnable() {
                @Override public void run() {
                    if (ring != m) return;
                    long e = android.os.SystemClock.elapsedRealtime() - t0;
                    float v = song ? AlarmLogic.ramp(e + 10_000, 90_000) : .6f; // the voice is understood from the first word, the song comes slowly
                    try { m.setVolume(v, v); } catch (Exception ignored) {}
                    if (song && v < 1f) ringMain.postDelayed(this, 500);
                }
            }.run();
            return true;
        }
        return false;
    }

    private static void ended(Context app, List<File> files, int at, BooleanSupplier next, MediaPlayer m) {
        if (ring != m || piece(app, files, at + 1, next)) return; // stopped meanwhile, or the next file plays
        ringMain.postDelayed(() -> {
            if (ring != m) return; // "Stopp", or the music plays
            try {
                if (!DjWake.SONG.equals(files.get(at).getName())) throw new IllegalStateException();
                m.setLooping(true);
                m.start();
                ringMain.removeCallbacks(ringTimeout);
                ringMain.postDelayed(ringTimeout, RING_MAX_MS);
            } catch (Exception e) { ring = null; m.release(); ring(app); }
        }, next.getAsBoolean() ? 15_000 : 0);
    }

    /** Stops the fallback ringtone (the alarm music started, the user pressed Stopp or opened the app). Safe when nothing rings. */
    static void ringStop(Context c) {
        if (!ringing()) return;
        MediaPlayer m = ring;
        ring = null;
        ringMain.removeCallbacks(ringTimeout);
        if (m != null) {
            try { m.stop(); } catch (Exception ignored) {}
            try { m.release(); } catch (Exception ignored) {}
        }
        if (beep != null) { beep.stopTone(); beep.release(); beep = null; }
        if (c == null) return;
        Context app = c.getApplicationContext();
        try { ((NotificationManager) app.getSystemService(NOTIFICATION_SERVICE)).cancel(RING_ID); } catch (Exception ignored) {}
        send(app, new Intent(app, AudioService.class).setAction(A_RINGSTOP)); // lets the service leave the foreground
    }

    @SuppressWarnings("deprecation")
    private static Notification ringNote(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
                if (nm != null && nm.getNotificationChannel(RING_CHANNEL) == null) nm.createNotificationChannel(new NotificationChannel(RING_CHANNEL, "Wecker", NotificationManager.IMPORTANCE_HIGH));
            }
        } catch (Exception ignored) {}
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, RING_CHANNEL) : new Notification.Builder(c);
        PendingIntent stop = act(c, A_RINGSTOP, 9);
        b.setSmallIcon(R.drawable.ic_stat_music).setContentTitle("Wecker").setContentText("Tippen zum Stoppen").setOngoing(true).setContentIntent(stop)
                .setCategory(Notification.CATEGORY_ALARM).setVisibility(Notification.VISIBILITY_PUBLIC).addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stopp", stop).build());
        return b.build();
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        String action = i == null ? null : i.getAction();
        if (A_RINGSTOP.equals(action)) { // alarm ringtone: started with "ring" (notification), ended without
            try { startForeground(RING_ID, ringNote(this)); } catch (Exception e) { stopSelf(startId); return START_NOT_STICKY; }
            if (!i.getBooleanExtra("ring", false) && ringing()) { // still ringing: this is "Stopp", not the player taking over
                stops++;
                ringStop(null);
                if (AudioPlayer.peek() != null && AudioPlayer.peek().wantsPlay()) AudioPlayer.peek().pause(); // music that is only being loaded
            }
            if (ringing()) return START_NOT_STICKY; // still ringing
            AudioPlayer p = AudioPlayer.peek();
            if (p != null && p.wantsPlay() && p.hasTrack()) { try { startForeground(ID, build(this)); } catch (Exception ignored) {} }
            else stopForeground(true);
            try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(RING_ID); } catch (Exception ignored) {}
            if (p == null || !p.wantsPlay()) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (action == null && ringing()) { // the player loads or gave up while the alarm sounds: "Stopp" and the foreground stay the alarm's
            try { startForeground(RING_ID, ringNote(this)); } catch (Exception ignored) {}
            return START_NOT_STICKY;
        }
        try {
            startForeground(ID, build(this)); // always first, whatever the intent says (startForegroundService requires it)
        } catch (Exception e) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (action != null) {
            AudioPlayer p = AudioPlayer.peek();
            if (p == null || !p.hasTrack()) { stopForeground(true); stopSelf(startId); return START_NOT_STICKY; }
            switch (action) {
                case A_PREV: p.prev(); break;
                case A_NEXT: p.next(); break;
                case A_TOGGLE: p.toggle(); break;
                case A_BACK: p.skipBy(-p.bookSec() * 1000L); break;
                case A_FWD: p.skipBy(p.bookSec() * 1000L); break;
                case A_SLEEP10: p.sleepExtend(10); break;
                case A_STOP: stops++; p.stop(); break;
                default:
            }
            if (!p.wantsPlay()) { stopForeground(false); stopSelf(startId); } // the press paused (or did not start) it
            return START_NOT_STICKY;
        }
        if (i != null && i.getBooleanExtra("stop", false)) {
            stopForeground(true);
            stopSelf(startId);
        } else if (i != null && i.getBooleanExtra("pause", false)) {
            stopForeground(false);
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    private static PendingIntent act(Context c, String a, int code) {
        Intent i = new Intent(c, AudioService.class).setAction(a);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return Build.VERSION.SDK_INT >= 26 ? PendingIntent.getForegroundService(c, code, i, fl) : PendingIntent.getService(c, code, i, fl);
    }

    @SuppressWarnings("deprecation")
    private static Notification build(Context c) {
        ensureChannel(c);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        Intent open = new Intent(c, PhoneActivity.isTv(c) ? MainActivity.class : PhoneActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("openNowPlaying", true);
        PendingIntent content = PendingIntent.getActivity(c, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        b.setSmallIcon(R.drawable.ic_stat_music).setContentTitle(title.isEmpty() ? "Fire Free" : title).setContentText(artist)
                .setOngoing(playing).setShowWhen(false).setContentIntent(content).setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT);
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_LOW);
        if (art != null) b.setLargeIcon(art);
        if (live) { // radio: no jumps, no seek bar
            b.addAction(new Notification.Action.Builder(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                    playing ? "Pause" : "Abspielen", act(c, A_TOGGLE, 2)).build());
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stopp", act(c, A_STOP, 5)).build());
            Notification.MediaStyle rs = new Notification.MediaStyle().setShowActionsInCompactView(0, 1);
            if (token != null) rs.setMediaSession(token);
            return b.setStyle(rs).build();
        }
        if (book) b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_rew, "Zurück", act(c, A_BACK, 1)).build());
        else b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous, "Vorheriger Titel", act(c, A_PREV, 1)).build());
        b.addAction(new Notification.Action.Builder(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "Pause" : "Abspielen", act(c, A_TOGGLE, 2)).build());
        if (book) b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_ff, "Vor", act(c, A_FWD, 3)).build());
        else b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next, "Nächster Titel", act(c, A_NEXT, 3)).build());
        if (sleeping) b.addAction(new Notification.Action.Builder(android.R.drawable.ic_lock_idle_alarm, "+10 Min.", act(c, A_SLEEP10, 4)).build());
        Notification.MediaStyle st = new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2);
        if (token != null) st.setMediaSession(token);
        b.setStyle(st);
        return b.build();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
