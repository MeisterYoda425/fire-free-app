package de.firefree.player;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;

/**
 * Words of the voice key, from the Fire Free launcher (extras `text`, `auth`). Shows nothing and is gone at once; the page below takes
 * the words when it is in front again. Words never reach the log.
 */
public final class SayActivity extends Activity {
    private static String words; // main thread only
    private static long at;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            PendingIntent auth = getIntent().getParcelableExtra("auth"); // exported: only the system can write the creator's name
            String t = VoiceLogic.words(auth == null ? null : auth.getCreatorPackage(), getIntent().getStringExtra("text"));
            if (t != null && PhoneActivity.isTv(this)) {
                words = t;
                at = SystemClock.elapsedRealtime();
                if (isTaskRoot()) startActivity(new Intent(this, MainActivity.class)); // nothing of the player was open below
            }
        } catch (RuntimeException ignored) {} // extras nobody can read
        finish();
    }

    /** What was said a moment ago ("" = only to the front), once; null = nothing. */
    static String take() {
        String t = words;
        words = null;
        return t != null && SystemClock.elapsedRealtime() - at < 10_000 ? t : null;
    }
}
