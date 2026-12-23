package de.firefree.player;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * Alarm clock (phone). Settings in SharedPreferences "alarm" (PhoneAlarm edits them): on, h, m, days (bit 0 = Mo, 0 = once), src
 * (0 Lieblingssongs, 1 Playlist = pl + plName, 2 Radio = radio: JSON of one station). AlarmManager.setAlarmClock needs no
 * exact-alarm permission on any Android version and may start a foreground service from the background. At the time the source plays
 * with a 30 s volume ramp-up; the next alarm is scheduled again at once (and after a reboot).
 */
public final class AlarmReceiver extends BroadcastReceiver {
    static final String ACT = "de.firefree.player.ALARM";

    static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("alarm", Context.MODE_PRIVATE); }

    /** Sets or cancels the system alarm from the stored settings; returns the trigger time (0 = none). */
    static long schedule(Context c) {
        c = c.getApplicationContext();
        SharedPreferences p = prefs(c);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(c, 77, new Intent(c, AlarmReceiver.class).setAction(ACT), fl);
        if (am == null) return 0;
        if (!p.getBoolean("on", false)) { am.cancel(pi); return 0; }
        long t = AlarmLogic.next(System.currentTimeMillis(), p.getInt("h", 7), p.getInt("m", 0), p.getInt("days", 31), TimeZone.getDefault());
        PendingIntent show = PendingIntent.getActivity(c, 78, new Intent(c, PhoneActivity.isTv(c) ? MainActivity.class : PhoneActivity.class), fl);
        try { am.setAlarmClock(new AlarmManager.AlarmClockInfo(t, show), pi); } catch (Exception e) { return 0; }
        return t;
    }

    @Override public void onReceive(Context c, Intent i) {
        Context app = c.getApplicationContext();
        RemoteService.ensure(app); // boot / update: TV link service (no-op on a phone)
        if (ACT.equals(i.getAction())) {
            SharedPreferences p = prefs(app);
            if (p.getBoolean("on", false)) {
                if (p.getInt("days", 31) == 0) p.edit().putBoolean("on", false).apply(); // "Einmalig"
                try { fire(app, p); } catch (Exception e) { AudioService.ring(app); }
            }
        }
        schedule(app); // next alarm; also after BOOT_COMPLETED
    }

    private static void fire(Context app, SharedPreferences p) throws Exception {
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        // TV: wake the screen too (standby = HDMI off; the Fire TV then switches the TV on over CEC), the phone only needs the CPU
        int lock = PhoneActivity.isTv(app) ? PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP : PowerManager.PARTIAL_WAKE_LOCK;
        if (pm != null) pm.newWakeLock(lock, "firefree:alarm").acquire(60_000);
        Jf jf = new Jf(app);
        AudioPlayer ap = AudioPlayer.get(app, jf);
        int src = p.getInt("src", 0);
        final long t0 = SystemClock.elapsedRealtime();
        final Handler h = new Handler(Looper.getMainLooper());
        AudioService.alarmStart(app); // foreground service now: the fetch below can take longer than the start exemption lasts
        // Fallback: nothing audible after 12 s (no network, error, empty list) -> the system alarm ringtone rings until stopped.
        h.postDelayed(() -> { if (!ap.playing()) AudioService.ring(app); }, 12_000);
        if (src == 2) {
            List<RadioLogic.Station> l = RadioLogic.parse(p.getString("radio", "[]"));
            if (l.isEmpty()) { AudioService.ring(app); return; }
            ap.setAlarmRamp(AlarmLogic.ramp(0, AlarmLogic.RAMP_MS));
            ap.playRadio(l.get(0));
            h.post(new Runnable() {
                @Override public void run() {
                    long e = SystemClock.elapsedRealtime() - t0;
                    ap.setAlarmRamp(AlarmLogic.ramp(e, AlarmLogic.RAMP_MS));
                    if (e < AlarmLogic.RAMP_MS) h.postDelayed(this, 500);
                }
            });
            return;
        }
        ap.setAlarmRamp(AlarmLogic.ramp(0, AlarmLogic.RAMP_MS));
        final boolean pl = src == 1 && !p.getString("pl", "").isEmpty();
        final String id = pl ? p.getString("pl", "") : "liked";
        new Thread(() -> {
            try {
                MusicApi api = new MusicApi(jf);
                List<JSONObject> t = MusicApi.items(new JSONObject(api.pageJson(pl ? PhoneAlbum.PLAYLIST : PhoneAlbum.LIKED, id)).optJSONArray("t"));
                List<AudioPlayer.Track> tracks = new ArrayList<>();
                for (JSONObject o : t) tracks.add(AudioPlayer.Track.of(o));
                h.post(() -> {
                    if (tracks.isEmpty()) { ap.setAlarmRamp(1f); AudioService.ring(app); return; }
                    ap.playList(tracks, -1, true); // shuffled: not the same first song every morning
                    h.post(new Runnable() {
                        @Override public void run() {
                            long e = SystemClock.elapsedRealtime() - t0;
                            ap.setAlarmRamp(AlarmLogic.ramp(e, AlarmLogic.RAMP_MS));
                            if (e < AlarmLogic.RAMP_MS) h.postDelayed(this, 500);
                        }
                    });
                });
            } catch (Exception e) { h.post(() -> { ap.setAlarmRamp(1f); AudioService.ring(app); }); }
        }, "ff-alarm").start();
    }
}
