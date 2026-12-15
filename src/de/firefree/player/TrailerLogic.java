package de.firefree.player;

/** Decisions of the background trailer without any Android dependency (self-test: java -ea de.firefree.player.TrailerLogic). */
final class TrailerLogic {
    private TrailerLogic() {}

    static final int NO = 0, MUTED = 1, SOUND = 2;
    static final int DIRECT = 0, HLS = 1;
    /** The backdrop stays alone this long before the trailer fades in. */
    static final long DWELL_MS = 3000;

    /**
     * Whether and how the trailer plays. Never when switched off, invisible, in power-saving mode or while the video player starts;
     * never on a metered connection on the phone. With sound only if the setting says so and no music of the audio player is running
     * (a muted trailer may play over music).
     */
    static int mode(boolean bgOn, boolean soundPref, boolean visible, boolean powerSave, boolean metered, boolean phone,
                    boolean launching, boolean audioPlayerPlaying) {
        if (!bgOn || !visible || powerSave || launching) return NO;
        if (phone && metered) return NO;
        return soundPref && !audioPlayerPlaying ? SOUND : MUTED;
    }

    static int maxHeight(boolean phone) { return phone ? 720 : 1080; }
    static long maxBitrate(boolean phone) { return phone ? 3_000_000L : 8_000_000L; }

    /** Direct stream only if the file already fits the limits and the device plays it (h264 in mp4); otherwise an HLS transcode. */
    static int plan(String container, String videoCodec, int height, long bitrate, boolean phone) {
        boolean mp4 = container != null && (container.toLowerCase().contains("mp4") || container.toLowerCase().contains("m4v") || container.toLowerCase().contains("mov"));
        boolean h264 = videoCodec != null && videoCodec.equalsIgnoreCase("h264");
        boolean small = height > 0 && height <= maxHeight(phone) && bitrate > 0 && bitrate <= maxBitrate(phone);
        return mp4 && h264 && small ? DIRECT : HLS;
    }

    /** The trailer with sound plays at the volume of the theme music. */
    static float soundVolume(float themeVolume) { return ThemeLogic.clampVolume(themeVolume); }

    /** The hero must not switch to the next title while a trailer is loading or playing. */
    static boolean heroMayRotate(boolean trailerBusy) { return !trailerBusy; }

    public static void main(String[] a) {
        // mode
        assert mode(true, false, true, false, false, false, false, false) == MUTED;
        assert mode(true, true, true, false, false, false, false, false) == SOUND;
        assert mode(true, true, true, false, false, false, false, true) == MUTED;   // music of the audio player: only muted
        assert mode(false, true, true, false, false, false, false, false) == NO;    // switched off
        assert mode(true, true, false, false, false, false, false, false) == NO;    // page invisible / onPause
        assert mode(true, true, true, true, false, false, false, false) == NO;      // power saving
        assert mode(true, true, true, false, false, false, true, false) == NO;      // the video player starts
        assert mode(true, false, true, false, true, true, false, false) == NO;      // phone on a metered connection
        assert mode(true, false, true, false, true, false, false, false) == MUTED;  // the TV does not care
        // plan
        assert plan("mp4", "h264", 1080, 6_000_000, false) == DIRECT;
        assert plan("mp4", "h264", 1080, 6_000_000, true) == HLS;                   // too big for the phone
        assert plan("mov,mp4,m4a", "H264", 720, 2_500_000, true) == DIRECT;
        assert plan("matroska,webm", "vp9", 720, 1_000_000, true) == HLS;
        assert plan("mp4", "hevc", 720, 1_000_000, false) == HLS;
        assert plan("mp4", "h264", 2160, 6_000_000, false) == HLS;
        assert plan("mp4", "h264", 0, 0, false) == HLS;                             // unknown: be safe
        assert maxHeight(true) == 720 && maxHeight(false) == 1080 && maxBitrate(true) == 3_000_000L && maxBitrate(false) == 8_000_000L;
        assert soundVolume(.35f) == .35f && soundVolume(3f) == 1f;
        assert heroMayRotate(false) && !heroMayRotate(true);
        System.out.println("TrailerLogic OK");
    }
}
