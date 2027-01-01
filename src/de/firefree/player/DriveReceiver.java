package de.firefree.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * The chosen Bluetooth device connected (off until one is picked in the settings). App in front: driving mode opens. Else Android
 * does not let an app open itself, so a notification offers it.
 */
public final class DriveReceiver extends BroadcastReceiver {
    static final String PREF = "driveBt", NAME = "driveBtName"; // address and name stay on this phone
    static PhoneActivity front; // set while the phone pages are on screen
    private static final int ID = 47;

    @Override public void onReceive(Context c, Intent i) {
        BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        SharedPreferences p = c.getSharedPreferences("jf", Context.MODE_PRIVATE);
        if (d == null || !matches(p.getString(PREF, ""), d.getAddress()) || p.getString("token", null) == null) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(i.getAction())) { nm.cancel(ID); return; }
        if (!BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction())) return;
        if (front != null) { front.openDrive(); return; }
        Intent open = new Intent(c, PhoneActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("go", "drive");
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("drive", "Fahrmodus", NotificationManager.IMPORTANCE_HIGH));
            b = new Notification.Builder(c, "drive").setTimeoutAfter(120_000);
        } else b = new Notification.Builder(c).setPriority(Notification.PRIORITY_HIGH);
        nm.notify(ID, b.setSmallIcon(R.drawable.ic_stat_music).setContentTitle("Fahrmodus öffnen").setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, ID, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
    }

    static boolean matches(String chosen, String address) { return !chosen.isEmpty() && chosen.equalsIgnoreCase(address); }
}
