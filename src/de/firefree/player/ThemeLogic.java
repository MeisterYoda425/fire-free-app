package de.firefree.player;

/** Decisions of the title-page theme music without any Android dependency (self-test: java -ea de.firefree.player.ThemeLogic). */
final class ThemeLogic {
    private ThemeLogic() {}

    /** What to do when a title page asks for its theme music. */
    static final int STOP = 0, KEEP = 1, START = 2, SWITCH = 3;
    /** AudioManager.RINGER_MODE_NORMAL (silent = 0, vibrate = 1). */
    static final int RINGER_NORMAL = 2;

    static final float DEF_VOL = .35f;
    /** The five volume levels of the settings pages (pref_theme_volume holds the float). */
    static final float[] LEVELS = {.1f, .2f, .35f, .6f, 1f};
    static final String[] LEVEL_NAMES = {"Sehr leise", "Leise", "Mittel", "Laut", "Voll"};

    /** Music may start only if it is switched on, the phone is not on silent/vibrate and no music from the audio player is running. */
    static boolean allowed(boolean prefOn, int ringerMode, boolean audioPlayerPlaying) {
        return prefOn && ringerMode == RINGER_NORMAL && !audioPlayerPlaying;
    }

    /** One theme per series: episodes and seasons share the key of their series, everything else uses its own id. */
    static String key(String itemId, String seriesId) { return seriesId != null && !seriesId.isEmpty() ? seriesId : itemId; }

    /** `cur` = key of the voice that exists (also one that is just fading out), null = none. */
    static int decide(boolean allowed, String cur, String req) {
        if (!allowed || req == null) return STOP;
        if (cur == null) return START;
        return cur.equals(req) ? KEEP : SWITCH;
    }

    static float clampVolume(float v) { return Float.isNaN(v) ? DEF_VOL : Math.max(.1f, Math.min(1f, v)); }

    static int nearestLevel(float v) {
        int b = 0;
        for (int i = 1; i < LEVELS.length; i++) if (Math.abs(LEVELS[i] - v) < Math.abs(LEVELS[b] - v)) b = i;
        return b;
    }

    /** Volume `elapsed` ms into a fade of `dur` ms (smoothstep: starts and ends softly). */
    static float fade(float from, float to, long elapsed, long dur) {
        if (dur <= 0 || elapsed >= dur) return to;
        if (elapsed <= 0) return from;
        float t = (float) elapsed / dur;
        return from + (to - from) * t * t * (3f - 2f * t);
    }

    public static void main(String[] a) {
        // allowed
        assert allowed(true, RINGER_NORMAL, false);
        assert !allowed(false, RINGER_NORMAL, false);
        assert !allowed(true, 0, false) && !allowed(true, 1, false); // silent / vibrate
        assert !allowed(true, RINGER_NORMAL, true);                  // the audio player is playing
        // key: episodes and seasons of one series share the key
        assert key("e1", "s1").equals("s1") && key("e2", "s1").equals("s1");
        assert key("m1", null).equals("m1") && key("m1", "").equals("m1");
        // decide
        assert decide(true, null, "s1") == START;
        assert decide(true, "s1", "s1") == KEEP;                      // back from cast / similar titles: no restart
        assert decide(true, "s1", key("e5", "s1")) == KEEP;           // deeper into the same series
        assert decide(true, "s1", "m2") == SWITCH;                    // another title: crossfade
        assert decide(false, "s1", "s1") == STOP && decide(false, null, "s1") == STOP;
        assert decide(true, "s1", null) == STOP;
        // volume
        assert clampVolume(0f) == .1f && clampVolume(5f) == 1f && clampVolume(.35f) == .35f && clampVolume(Float.NaN) == DEF_VOL;
        assert nearestLevel(.35f) == 2 && nearestLevel(.12f) == 0 && nearestLevel(.9f) == 4 && nearestLevel(.5f) == 3;
        // fade: monotone, hits both ends, half way is the middle
        assert fade(0, .5f, 0, 1500) == 0 && fade(0, .5f, 1500, 1500) == .5f && fade(0, .5f, 9999, 1500) == .5f;
        assert Math.abs(fade(0, .5f, 750, 1500) - .25f) < 1e-6;
        float p = 0;
        for (long t = 0; t <= 1500; t += 50) { float v = fade(0, .5f, t, 1500); assert v >= p; p = v; }
        assert fade(.4f, 0, 400, 800) < .4f && fade(.4f, 0, 400, 800) > 0 && fade(.4f, 0, 0, 0) == 0;
        System.out.println("ThemeLogic OK");
    }
}
