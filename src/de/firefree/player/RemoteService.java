package de.firefree.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * TV only: keeps the Jellyfin remote link (capabilities + socket, see {@link Remote}) alive without a screen, so "Auf Fernseher weiter"
 * from the phone finds the TV while Fire Free is closed. Started on boot, after an update and whenever the TV app starts. A foreground
 * service (minimum-importance notification) because a plain background service is stopped a few seconds after boot. Remote reconnects
 * with backoff up to 60 s; the TV is mains powered, the idle cost is one keep-alive every 30 s.
 */
public final class RemoteService extends Service {
    private static final String CHANNEL = "ff_link";

    /** Starts the link service on a TV; does nothing on a phone and never throws (a boot receiver must not crash). */
    static void ensure(Context c) {
        try {
            Context app = c.getApplicationContext();
            if (!PhoneActivity.isTv(app)) return;
            Intent i = new Intent(app, RemoteService.class);
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
        } catch (Exception ignored) { /* background start not allowed right now: the next app start tries again */ }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Fernbedienung", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, CHANNEL);
        } else b = new Notification.Builder(this).setPriority(Notification.PRIORITY_MIN);
        startForeground(7611, b.setSmallIcon(R.drawable.ic_stat_music).setContentTitle("Fire Free").setContentText("Bereit für Fernbedienung").setOngoing(true).build());
        Remote.hold(this, new Jf(this));
        return START_STICKY;
    }

    @Override public void onDestroy() { Remote.drop(this); super.onDestroy(); }

    @Override public IBinder onBind(Intent i) { return null; }
}
