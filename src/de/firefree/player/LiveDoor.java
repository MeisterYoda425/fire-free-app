package de.firefree.player;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Bundle;

/** The launcher asks for a live picture (extras `kamera`, `auth`). Takes nothing but the name of a camera, and only from the launcher; whether the user may see it decides the service. */
public final class LiveDoor extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            PendingIntent auth = getIntent().getParcelableExtra("auth"); // exported: only the system can write the creator's name
            String id = VoiceLogic.words(auth == null ? null : auth.getCreatorPackage(), getIntent().getStringExtra("kamera"));
            if (id != null && HomeNet.CAMERA.matcher(id).matches() && PhoneActivity.isTv(this)) startActivity(new Intent(this, LiveActivity.class).putExtra(LiveActivity.CAMERA, id));
        } catch (RuntimeException ignored) {} // extras nobody can read
        finish();
    }
}
