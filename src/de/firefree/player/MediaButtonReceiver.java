package de.firefree.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;

/** Play key from a headset / car / Bluetooth while no session is alive: resume the last thing Fire Free played (Android routes here once it was the last player). */
public final class MediaButtonReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (i == null || !Intent.ACTION_MEDIA_BUTTON.equals(i.getAction())) return;
        KeyEvent k = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (k == null || k.getAction() != KeyEvent.ACTION_DOWN) return;
        int code = k.getKeyCode();
        if (code != KeyEvent.KEYCODE_MEDIA_PLAY && code != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && code != KeyEvent.KEYCODE_HEADSETHOOK) return;
        try {
            Context app = c.getApplicationContext();
            Jf jf = new Jf(app);
            if (!jf.connected()) return;
            AutoService.resume(AudioPlayer.get(app, jf));
        } catch (Exception ignored) {}
    }
}
