package de.firefree.player;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.function.BooleanSupplier;

/**
 * Alarm clock (phone). Settings in SharedPreferences "alarm" (PhoneAlarm edits them): on, h, m, days (bit 0 = Mo, 0 = once), src
 * (0 Lieblingssongs, 1 Playlist = pl + plName, 2 Radio = radio: JSON of one station, 3 DJ: see DjWake). They lie in the storage that is
 * open before the first unlock, so the alarm also rings when the phone restarted at night. AlarmManager.setAlarmClock needs no
 * exact-alarm permission on any Android version and may start a foreground service from the background. At the time the source plays
 * with a 30 s volume ramp-up; the next alarm is scheduled again at once (and after a reboot).
 */
public final class AlarmReceiver extends BroadcastReceiver {
    static final String ACT = "de.firefree.player.ALARM";

    private static boolean moved;

    static synchronized SharedPreferences prefs(Context c) {
        Context app = c.getApplicationContext(), open = app.createDeviceProtectedStorageContext();
        if (!moved && unlocked(app)) moved = open.moveSharedPreferencesFrom(app, "alarm"); // where they lay before
        return open.getSharedPreferences("alarm", Context.MODE_PRIVATE);
    }

    /** False after a restart until the phone is unlocked: no sign-in, no settings, so neither Jf nor AudioPlayer may be touched. */
    static boolean unlocked(Context c) {
        UserManager u = (UserManager) c.getSystemService(Context.USER_SERVICE);
        return u == null || u.isUserUnlocked();
    }

    /** Media volume 0: the music would play unheard. */
    private static boolean muted(Context c) {
        AudioManager m = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        return m != null && !PhoneActivity.isTv(c) && m.getStreamVolume(AudioManager.STREAM_MUSIC) == 0;
    }

    /** Sets or cancels the system alarm from the stored settings; returns the trigger time (0 = none). */
    static long schedule(Context c) {
        c = c.getApplicationContext();
        SharedPreferences p = prefs(c);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        long t = p.getBoolean("on", false) ? AlarmLogic.next(System.currentTimeMillis(), p.getInt("h", 7), p.getInt("m", 0), p.getInt("days", 31), TimeZone.getDefault()) : 0;
        PendingIntent pi = PendingIntent.getBroadcast(c, 77, new Intent(c, AlarmReceiver.class).setAction(ACT).putExtra("t", t), fl);
        if (am == null) return 0;
        if (t <= 0) am.cancel(pi);
        try { DjWake.plan(c, t); } catch (Exception ignored) {} // without it the alarm plays the favourites
        if (t <= 0) return 0;
        PendingIntent show = PendingIntent.getActivity(c, 78, new Intent(c, PhoneActivity.isTv(c) ? MainActivity.class : PhoneActivity.class), fl);
        try { am.setAlarmClock(new AlarmManager.AlarmClockInfo(t, show), pi); } catch (Exception e) { return 0; }
        return t;
    }

    @Override public void onReceive(Context c, Intent i) {
        Context app = c.getApplicationContext();
        if (ACT.equals(i.getAction())) {
            SharedPreferences p = prefs(app);
            if (p.getBoolean("on", false)) {
                if (p.getInt("days", 31) == 0) p.edit().putBoolean("on", false).apply(); // "Einmalig"
                try { fire(app, p, i.getLongExtra("t", 0)); } catch (Exception e) { AudioService.ring(app); }
            }
        }
        schedule(app); // next alarm; also after a restart, before and after the first unlock
        if (unlocked(app)) RemoteService.ensure(app); // boot / update: TV link service (no-op on a phone)
    }

    /** Keeps the device awake for a minute, long enough to start the next sound. */
    private static void awake(Context app) {
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        // TV: wake the screen too (standby = HDMI off; the Fire TV then switches the TV on over CEC), the phone only needs the CPU
        int lock = PhoneActivity.isTv(app) ? PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP : PowerManager.PARTIAL_WAKE_LOCK;
        if (pm != null) pm.newWakeLock(lock, "firefree:alarm").acquire(60_000);
    }

    private static void fire(Context app, SharedPreferences p, long t) throws Exception {
        awake(app);
        final int src = p.getInt("src", 0);
        final boolean dj = src == DjWake.SRC;
        final File hello = DjWake.hello(app, t), song = DjWake.song(app);
        String first = AlarmLogic.chain(dj, unlocked(app) && !muted(app), hello.isFile(), song.isFile()).split(" ")[0];
        if (first.equals("tone")) { AudioService.ring(app); return; }
        if (first.equals("music")) { music(app, p, src, null); return; }
        if (AudioPlayer.peek() != null) AudioPlayer.peek().pause(); // still playing from the evening
        List<File> files = new ArrayList<>();
        if (hello.isFile()) files.add(hello);
        if (song.isFile()) files.add(song);
        AudioService.wake(app, files, () -> { // after the first song; false = nothing follows
            awake(app);
            if (!AlarmLogic.chain(true, unlocked(app) && !muted(app), false, false).startsWith("music")) return false;
            try { music(app, p, src, AudioService::ringing); return true; } catch (Exception e) { return false; }
        });
    }

    /** Plays the source. after = null: at the alarm itself, with the ringtone as the way out; else only while it still holds ("Stopp" ends it). */
    private static void music(Context app, SharedPreferences p, int src, BooleanSupplier after) throws Exception {
        Jf jf = new Jf(app);
        AudioPlayer ap = AudioPlayer.get(app, jf);
        final long t0 = SystemClock.elapsedRealtime();
        final int stops = AudioService.stops;
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable tone = () -> { if (after == null && stops == AudioService.stops) { ap.setAlarmRamp(1f); AudioService.ring(app); } };
        final Runnable rise = new Runnable() {
            @Override public void run() {
                long e = SystemClock.elapsedRealtime() - t0;
                ap.setAlarmRamp(AlarmLogic.ramp(e, AlarmLogic.RAMP_MS));
                if (e < AlarmLogic.RAMP_MS) h.postDelayed(this, 500);
            }
        };
        if (after == null) {
            AudioService.alarmStart(app); // foreground service now: the fetch below can take longer than the start exemption lasts
            // Fallback: nothing audible after 12 s (no network, error, empty list) -> the system alarm ringtone rings until stopped.
            h.postDelayed(() -> { if (!ap.playing() && stops == AudioService.stops) AudioService.ring(app); }, 12_000);
        }
        if (src == 2) {
            List<RadioLogic.Station> l = RadioLogic.parse(p.getString("radio", "[]"));
            if (l.isEmpty()) { AudioService.ring(app); return; }
            ap.setAlarmRamp(AlarmLogic.ramp(0, AlarmLogic.RAMP_MS));
            ap.playRadio(l.get(0));
            h.post(rise);
            return;
        }
        final boolean pl = src == 1 && !p.getString("pl", "").isEmpty();
        final String id = pl ? p.getString("pl", "") : "liked";
        new Thread(() -> {
            try {
                List<JSONObject> ready = src == DjWake.SRC ? DjWake.rest(app) : new ArrayList<>();
                List<JSONObject> t = !ready.isEmpty() ? ready
                        : MusicApi.items(new JSONObject(new MusicApi(jf).pageJson(pl ? PhoneAlbum.PLAYLIST : PhoneAlbum.LIKED, id)).optJSONArray("t"));
                List<AudioPlayer.Track> tracks = new ArrayList<>();
                for (JSONObject o : t) tracks.add(AudioPlayer.Track.of(o));
                h.post(() -> {
                    if (tracks.isEmpty()) { tone.run(); return; }
                    if (after == null ? stops != AudioService.stops : !after.getAsBoolean()) return; // "Stopp" was pressed while the list was loading
                    ap.setAlarmRamp(AlarmLogic.ramp(0, AlarmLogic.RAMP_MS)); // only now: a "Stopp" while loading must not leave the player quiet
                    if (ready.isEmpty()) ap.playList(tracks, -1, true); // shuffled: not the same first song every morning
                    else ap.playList(tracks, 0, false);
                    h.post(rise);
                });
            } catch (Exception e) { h.post(tone); }
        }, "ff-alarm").start();
    }
}
