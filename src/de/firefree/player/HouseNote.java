package de.firefree.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** What happens in the house, as a notification of the phone. Only while the app runs. */
final class HouseNote {
    private static final String CHANNEL = "zuhause";

    private HouseNote() {}

    /** Not on the main thread: the camera takes its time. */
    static void show(Context c, Jf jf, HomeNet.News n) {
        post(c, n, null);
        if (!n.bild) return;
        android.graphics.Bitmap b = HomeNews.picture(jf, n.nr, 640);
        if (b != null) post(c, n, b);
    }

    @SuppressWarnings("deprecation")
    private static void post(Context c, HomeNet.News n, android.graphics.Bitmap b) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification.Builder o;
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Zuhause", NotificationManager.IMPORTANCE_HIGH));
            o = new Notification.Builder(c, CHANNEL);
        } else o = new Notification.Builder(c).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
        o.setSmallIcon(R.drawable.ic_stat_music).setContentTitle("Zuhause").setContentText(n.text).setAutoCancel(true).setOnlyAlertOnce(true).setWhen(System.currentTimeMillis()).setShowWhen(true)
                .setContentIntent(PendingIntent.getActivity(c, 7612, new Intent(c, PhoneActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        if (b != null) o.setLargeIcon(b).setStyle(new Notification.BigPictureStyle().bigPicture(b).setSummaryText(n.text));
        try { nm.notify("zuhause", (int) (n.nr % 1_000_000), o.build()); } catch (RuntimeException e) { android.util.Log.w("FireFree", "house: " + e); }
    }
}
