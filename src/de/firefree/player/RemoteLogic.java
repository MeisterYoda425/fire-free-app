package de.firefree.player;

/** Pure logic of the phone remote (PhoneRemote, its mini entry): positions between polls, tick/ms, which buttons, when the entry shows. Self-test in main. */
final class RemoteLogic {
    private RemoteLogic() {}

    static final long STARTING_MS = 25_000; // after a hand-off the TV needs a while before its session reports the item

    static long ticksToMs(long ticks) { return ticks / 10_000L; }
    static long msToTicks(long ms) { return Math.max(0, ms) * 10_000L; }

    /** Position now: the last polled position plus the time since, frozen while paused, never past the end (dur 0 = unknown). */
    static long extrapolate(long baseMs, long baseAtMs, long nowMs, boolean paused, long durMs) {
        long p = paused ? baseMs : baseMs + Math.max(0, nowMs - baseAtMs);
        return Math.max(0, durMs > 0 ? Math.min(p, durMs) : p);
    }

    /** Target of a seek / skip: not below 0, not within the last second (the TV would end the item). */
    static long clampSeek(long ms, long durMs) { return Math.max(0, durMs > 0 ? Math.min(ms, durMs - 1000) : ms); }

    /** Previous/next only make sense for music: a video was sent as a single item. */
    static boolean showSkip(boolean video) { return !video; }
    static boolean showAudio(int audioTracks) { return audioTracks > 1; }
    static boolean showSubs(boolean video, int subTracks) { return video && subTracks > 0; }

    /** The mini entry shows while the TV session plays something, or shortly after the hand-off while it is still starting. */
    static boolean entryActive(boolean haveSession, boolean playing, long sinceHandoffMs) {
        return haveSession && (playing || sinceHandoffMs < STARTING_MS);
    }

    /** The mini player shows the TV playback while the entry is active, unless the phone itself plays again. */
    static boolean miniTv(boolean entryActive, boolean localPlaying) { return entryActive && !localPlaying; }

    /** Second line of the TV mini player: device name, then artist / series. */
    static String miniSub(String device, String sub) { return sub == null || sub.isEmpty() ? device : device + " · " + sub; }

    public static void main(String[] x) {
        assert miniTv(true, false) && !miniTv(true, true) && !miniTv(false, false);
        assert miniSub("Fire TV", "").equals("Fire TV") && miniSub("Fire TV", "Queen").equals("Fire TV · Queen") && miniSub("TV", null).equals("TV");
        assert ticksToMs(600_000_000L) == 60_000 && msToTicks(60_000) == 600_000_000L && msToTicks(-5) == 0;
        assert extrapolate(10_000, 1_000, 4_000, false, 0) == 13_000;
        assert extrapolate(10_000, 1_000, 4_000, true, 0) == 10_000;
        assert extrapolate(10_000, 1_000, 99_000, false, 20_000) == 20_000; // clamped to the length
        assert extrapolate(10_000, 5_000, 4_000, false, 0) == 10_000; // clock never runs backwards
        assert clampSeek(-5, 100_000) == 0 && clampSeek(200_000, 100_000) == 99_000 && clampSeek(50_000, 0) == 50_000;
        assert !showSkip(true) && showSkip(false);
        assert !showAudio(1) && showAudio(2) && showSubs(true, 1) && !showSubs(true, 0) && !showSubs(false, 3);
        assert !entryActive(false, true, 0) && entryActive(true, true, 999_999) && entryActive(true, false, 1_000) && !entryActive(true, false, 30_000);
        System.out.println("RemoteLogic OK");
    }
}
