package de.firefree.player;

import android.content.Intent;
import android.service.quicksettings.TileService;

/** Tile in the quick settings of the phone: opens the remote control. */
public final class RemoteTile extends TileService {
    @Override public void onClick() {
        Runnable go = () -> startActivityAndCollapse(new Intent(this, PhoneActivity.class).setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("go", "remote"));
        if (isLocked()) unlockAndRun(go); else go.run();
    }
}
