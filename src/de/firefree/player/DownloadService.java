package de.firefree.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service of the offline downloads (type dataSync): keeps the process alive while Downloads works through its queue and shows
 * the progress notification with "Abbrechen". The work itself is in Downloads; the service only starts it (also after a process death:
 * START_STICKY with a null intent) and ends when the queue is empty. Like AudioService it always calls startForeground first.
 */
public final class DownloadService extends Service {
    private static final String CHANNEL = "downloads";
    private static final int ID = 7102;

    private static String title = "", wait;
    private static int left;
    private static float frac = -1f;

    static void start(Context app) { send(app, new Intent(app, DownloadService.class)); }

    static void stop(Context app) { send(app, new Intent(app, DownloadService.class).putExtra("stop", true)); }

    private static void send(Context app, Intent i) {
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
        } catch (Exception ignored) {} // e.g. the app is in the background and may not start a service
    }

    /** New numbers for the notification (called from the worker thread, about once a second). */
    static void progress(Context app, String t, int queued, String waitingText, float fraction) {
        title = t;
        left = queued;
        wait = waitingText;
        frac = fraction;
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(ID, build(app));
        } catch (Exception ignored) {}
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        try {
            startForeground(ID, build(this));
        } catch (Exception e) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean stop = i != null && i.getBooleanExtra("stop", false);
        if (i != null && i.getBooleanExtra("cancel", false)) Downloads.cancelQueue(this);
        // nothing to do (empty queue, null restart intent, cancel) or a stop request while no new worker runs: leave, no zombie notification
        if (stop ? !Downloads.active() : !Downloads.runEngine(this)) {
            stopForeground(true);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private static Notification build(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(c, CHANNEL);
        } else {
            b = new Notification.Builder(c);
        }
        int imm = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        Intent open = new Intent(c, PhoneActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        Intent cancel = new Intent(c, DownloadService.class).putExtra("cancel", true);
        String head = left > 1 ? "Lädt herunter · noch " + left : "Lädt herunter";
        String text = wait != null ? wait : title;
        b.setSmallIcon(R.drawable.ic_launcher).setContentTitle(head).setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | imm))
                .addAction(0, "Abbrechen", PendingIntent.getService(c, 1, cancel, PendingIntent.FLAG_UPDATE_CURRENT | imm));
        if (wait == null && frac >= 0) b.setProgress(100, Math.round(frac * 100), false); else b.setProgress(0, 0, true);
        return b.build();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
