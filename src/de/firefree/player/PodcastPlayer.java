package de.firefree.player;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * Thin view of AudioPlayer for the podcast page: an episode is an AudioPlayer.Track (kind podcast), so sound, resume / heard
 * bookkeeping, notification, media keys, sleep timer and speed are the normal player's. Main thread only.
 */
final class PodcastPlayer {
    interface Listener { void podcastChanged(); }

    private static PodcastPlayer inst;

    static PodcastPlayer get(Context c, AudioPlayer ap) {
        if (inst == null) inst = new PodcastPlayer(ap);
        return inst;
    }

    private final AudioPlayer ap;
    private final List<Listener> listeners = new ArrayList<>();
    private PodcastLogic.Episode cur;

    private PodcastPlayer(AudioPlayer ap) {
        this.ap = ap;
        ap.addListener(what -> { for (Listener l : new ArrayList<>(listeners)) l.podcastChanged(); });
    }

    private AudioPlayer.Track track() { AudioPlayer.Track t = ap.current(); return t != null && t.isPodcast() ? t : null; }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    /** The episode that is loaded (also paused) in the player, else null. */
    PodcastLogic.Episode current() {
        AudioPlayer.Track t = track();
        if (t == null) return null;
        if (cur == null || !t.id().equals("podcast:" + cur.key())) {
            PodcastLogic.Episode e = new PodcastLogic.Episode();
            e.guid = t.extKey;
            e.title = t.title;
            e.url = t.streamUrl;
            e.durMs = t.runMs;
            cur = e;
        }
        return cur;
    }

    String show() { AudioPlayer.Track t = track(); return t == null ? "" : t.artist; }
    String image() { AudioPlayer.Track t = track(); return t == null || t.imageUrl == null ? "" : t.imageUrl; }
    float speed() { return track() == null ? 1f : ap.speed(); }
    boolean wantsPlay() { return track() != null && ap.wantsPlay(); }
    boolean buffering() { return track() != null && ap.wantsPlay() && ap.loading(); }
    long position() { return track() == null ? 0 : ap.positionMs(); }
    long duration() { return track() == null ? 0 : ap.durationMs(); }

    void play(PodcastLogic.Episode e, String showTitle, String img) { cur = e; ap.playPodcast(e, showTitle, img); }
    void toggle() { if (track() != null) ap.toggle(); }
    void skipBy(long ms) { if (track() != null) ap.skipBy(ms); }
    void seekTo(long ms) { if (track() != null) ap.seekTo(ms); }
    void cycleSpeed() { if (track() != null) ap.setSpeed(PodcastLogic.nextSpeed(ap.speed()), ap.keepPitch()); }
    void stop() { if (track() != null) ap.stop(); }
}
