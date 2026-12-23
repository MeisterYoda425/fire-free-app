package de.firefree.player;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * Thin view of AudioPlayer for the radio page: a station is an AudioPlayer.Track (kind radio), so sound, notification, media keys, sleep
 * timer and alarm ramp are the normal player's. Main thread only.
 */
final class RadioPlayer {
    interface Listener { void radioChanged(); }

    private static RadioPlayer inst;

    static RadioPlayer get(Context c, AudioPlayer ap) {
        if (inst == null) inst = new RadioPlayer(c.getApplicationContext(), ap);
        return inst;
    }

    static RadioPlayer peek() { return inst; }

    /** Media keys are handled by the normal player now. */
    static boolean handleKey(android.view.KeyEvent e) { return false; }

    private final Context app;
    private final AudioPlayer ap;
    private final List<Listener> listeners = new ArrayList<>();
    private RadioLogic.Station cur;
    private int sleepMin;

    private RadioPlayer(Context c, AudioPlayer ap) {
        this.app = c;
        this.ap = ap;
        ap.addListener(what -> { if (!isOn() && cur != null) { cur = null; sleepMin = 0; } for (Listener l : new ArrayList<>(listeners)) l.radioChanged(); });
    }

    private boolean isOn() { AudioPlayer.Track t = ap.current(); return t != null && t.isRadio(); }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    /** The station that is loaded (also paused) in the player, else null. */
    RadioLogic.Station current() {
        AudioPlayer.Track t = ap.current();
        if (t == null || !t.isRadio()) return null;
        if (cur == null || !t.id().equals("radio:" + cur.key())) { // changed from outside (notification next / previous): find it again
            cur = null;
            for (RadioLogic.Station s : Radio.favs(app)) if (t.id().equals("radio:" + s.key())) cur = s;
            if (cur == null) cur = new RadioLogic.Station("", t.artist, t.streamUrl, t.altUrl == null ? "" : t.altUrl, t.imageUrl == null ? "" : t.imageUrl, "", "", "", 0);
        }
        return cur;
    }

    // songs kept from the radio: "Interpret - Titel" as the station sends it, newest first
    static java.util.List<String> kept(Jf jf) {
        String l = jf.prefs.getString("radio_songs", "");
        return l.isEmpty() ? new java.util.ArrayList<>() : new java.util.ArrayList<>(java.util.Arrays.asList(l.split("\n")));
    }

    static void keep(Jf jf, String song, boolean on) {
        java.util.List<String> l = kept(jf);
        l.remove(song);
        if (on) l.add(0, song);
        jf.prefs.edit().putString("radio_songs", String.join("\n", l.subList(0, Math.min(l.size(), 100)))).apply();
    }

    /** Current song from the stream (empty when the station sends none). */
    String song() {
        AudioPlayer.Track t = ap.current();
        return t == null || !t.isRadio() || t.title == null || t.title.equals(t.artist) ? "" : t.title;
    }

    boolean buffering() { return isOn() && ap.loading(); }
    boolean wantsPlay() { return isOn() && ap.wantsPlay(); }

    void play(RadioLogic.Station s) { cur = s; ap.playRadio(s); }
    void stop() { if (isOn()) ap.stop(); }
    void toggle() { if (isOn()) ap.toggle(); }

    int sleepMin() { return ap.sleepMode() == 1 ? sleepMin : 0; }
    void sleepIn(int minutes) { sleepMin = Math.max(0, minutes); ap.sleepIn(sleepMin); }
}
