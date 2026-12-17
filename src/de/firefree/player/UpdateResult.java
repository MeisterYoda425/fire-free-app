package de.firefree.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;

/** Answer of the PackageInstaller session. PENDING_USER_ACTION: show the system's confirm dialog (the user always decides). */
public class UpdateResult extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        Log.i("FireFree", "update result: " + st + " " + msg);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (ask != null) try { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { Log.w("FireFree", "update: confirm dialog: " + e); }
        } else if (st != PackageInstaller.STATUS_SUCCESS) {
            PlayerUpdater.failed(st, msg);
        }
    }
}
