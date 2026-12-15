package de.firefree.player;

import android.content.SharedPreferences;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;

/**
 * Equalizer and bass boost of the music player. All MediaPlayers of AudioPlayer (current, gapless next, crossfade) share one audio
 * session, so one Equalizer and one BassBoost cover them all. Devices without these effects (some TVs) leave eq/bb null:
 * supported() is false and the UI hides the equalizer. Never throws.
 *
 * Prefs (file "jf"): pref_eq_on Boolean (default false), pref_eq_preset Int (system preset index, -1 = "Eigene"),
 * pref_eq_bands String (millibel per band, comma separated, for "Eigene"), pref_eq_bass Int (0..1000, 0 = off).
 */
final class AudioFx {
    static final String ON = "pref_eq_on", PRESET = "pref_eq_preset", BANDS = "pref_eq_bands", BASS = "pref_eq_bass";

    private final SharedPreferences prefs;
    private Equalizer eq;
    private BassBoost bb;

    AudioFx(SharedPreferences prefs, int session) {
        this.prefs = prefs;
        try { eq = new Equalizer(0, session); } catch (Throwable e) { eq = null; }
        try { bb = new BassBoost(0, session); if (!bb.getStrengthSupported()) { bb.release(); bb = null; } } catch (Throwable e) { bb = null; }
        apply();
    }

    boolean supported() { return eq != null; }
    boolean bassSupported() { return bb != null; }
    boolean on() { return prefs.getBoolean(ON, false); }
    int preset() { return prefs.getInt(PRESET, eq == null || presetCount() == 0 ? -1 : 0); }
    int bass() { return Math.max(0, Math.min(1000, prefs.getInt(BASS, 0))); }

    int bands() { try { return eq == null ? 0 : eq.getNumberOfBands(); } catch (Throwable e) { return 0; } }

    /** Lowest and highest band level in millibel (e.g. -1500..1500). */
    int[] range() {
        try { short[] r = eq.getBandLevelRange(); return new int[] {r[0], r[1]}; } catch (Throwable e) { return new int[] {-1500, 1500}; }
    }

    /** "60 Hz", "1 kHz", "14 kHz": the band's center. */
    String bandName(int b) {
        try {
            int hz = eq.getCenterFreq((short) b) / 1000;
            return hz >= 1000 ? (hz % 1000 == 0 ? hz / 1000 + "" : String.format(java.util.Locale.GERMAN, "%.1f", hz / 1000f)) + " kHz" : hz + " Hz";
        } catch (Throwable e) { return ""; }
    }

    int presetCount() { try { return eq == null ? 0 : eq.getNumberOfPresets(); } catch (Throwable e) { return 0; } }

    String presetName(int i) {
        try { return german(eq.getPresetName((short) i)); } catch (Throwable e) { return "Preset " + (i + 1); }
    }

    /** The system names are English; the common ones get German names. */
    private static String german(String n) {
        switch (n == null ? "" : n) {
            case "Normal": return "Normal";
            case "Classical": return "Klassik";
            case "Dance": return "Dance";
            case "Flat": return "Neutral";
            case "Folk": return "Folk";
            case "Heavy Metal": return "Metal";
            case "Hip Hop": return "Hip-Hop";
            case "Jazz": return "Jazz";
            case "Pop": return "Pop";
            case "Rock": return "Rock";
            default: return n == null ? "" : n;
        }
    }

    /** Current level of band b in millibel (what the equalizer has now: preset or own values). */
    int level(int b) {
        try { return eq.getBandLevel((short) b); } catch (Throwable e) { return 0; }
    }

    void setOn(boolean on) { prefs.edit().putBoolean(ON, on).apply(); apply(); }

    void usePreset(int i) { prefs.edit().putInt(PRESET, i).putBoolean(ON, true).apply(); apply(); }

    /** Moves one band: switches to "Eigene" (keeping the other bands where the preset had them). */
    void setBand(int b, int mB) {
        int n = bands();
        if (b < 0 || b >= n) return;
        int[] r = range();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int v = i == b ? Math.max(r[0], Math.min(r[1], mB)) : level(i);
            sb.append(i > 0 ? "," : "").append(v);
        }
        prefs.edit().putInt(PRESET, -1).putString(BANDS, sb.toString()).putBoolean(ON, true).apply();
        try { eq.setBandLevel((short) b, (short) Math.max(r[0], Math.min(r[1], mB))); eq.setEnabled(true); } catch (Throwable ignored) {}
    }

    void setBass(int strength) { prefs.edit().putInt(BASS, Math.max(0, Math.min(1000, strength))).apply(); apply(); }

    /** Pushes the stored settings into the effects (after a change and when the player starts). */
    void apply() {
        boolean on = on();
        if (eq != null) {
            try {
                int p = preset();
                if (p >= 0 && p < presetCount()) eq.usePreset((short) p);
                else {
                    String[] v = prefs.getString(BANDS, "").split(",");
                    int[] r = range();
                    for (int i = 0; i < bands(); i++) {
                        int mB = 0;
                        try { if (i < v.length) mB = Integer.parseInt(v[i].trim()); } catch (NumberFormatException ignored) {}
                        eq.setBandLevel((short) i, (short) Math.max(r[0], Math.min(r[1], mB)));
                    }
                }
                eq.setEnabled(on);
            } catch (Throwable ignored) {}
        }
        if (bb != null) {
            try { int s = bass(); bb.setStrength((short) s); bb.setEnabled(on && s > 0); } catch (Throwable ignored) {}
        }
    }
}
