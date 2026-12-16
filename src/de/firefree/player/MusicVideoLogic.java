package de.firefree.player;

/** Pure decisions of the music video (self-test: java -ea MusicVideoLogic). */
final class MusicVideoLogic {
    private MusicVideoLogic() {}

    /** A muted background video needs little: 720p / 2.5 Mbit on the phone, 1080p / 5 Mbit on the TV (the file decides direct vs HLS via TrailerLogic.plan limits). */
    static long bps(boolean phone) { return phone ? 2_500_000L : 5_000_000L; }

    /** HLS (h264/aac, mpegts) path with query; no token in it (the Authorization header carries it). */
    static String hlsPath(String id, String deviceId, String playSession, boolean phone) {
        int h = TrailerLogic.maxHeight(phone);
        long bps = bps(phone);
        return "/Videos/" + id + "/main.m3u8?MediaSourceId=" + id + "&DeviceId=" + deviceId + "&PlaySessionId=" + playSession
                + "&VideoCodec=h264&AudioCodec=aac&TranscodingMaxAudioChannels=2&SegmentContainer=ts&MinSegments=1&BreakOnNonKeyFrames=true"
                + "&MaxStreamingBitrate=" + bps + "&VideoBitRate=" + (bps * 9 / 10) + "&MaxWidth=" + (h * 16 / 9) + "&MaxHeight=" + h;
    }

    /**
     * Should the muted video be seeked to the song's position? A seek makes the player re-buffer (HLS: re-start a transcode), so: never while it
     * buffers, rarely, and with a bigger tolerance for HLS.
     */
    static boolean needSeek(long videoMs, long songMs, boolean hls, boolean buffering, long sinceLastSeekMs) {
        if (buffering) return false;
        return sinceLastSeekMs > (hls ? 6000 : 2500) && Math.abs(videoMs - songMs) > (hls ? 1500 : 400);
    }

    public static void main(String[] a) {
        String p = hlsPath("abc", "dev", "ps", true);
        assert p.startsWith("/Videos/abc/main.m3u8?MediaSourceId=abc&DeviceId=dev&PlaySessionId=ps&");
        assert p.endsWith("&MaxStreamingBitrate=2500000&VideoBitRate=2250000&MaxWidth=1280&MaxHeight=720");
        assert hlsPath("abc", "dev", "ps", false).endsWith("&MaxWidth=1920&MaxHeight=1080") && !p.contains("api_key") && !p.contains("Token");
        assert !needSeek(0, 9000, false, true, 99999);          // buffering: no seek
        assert needSeek(0, 9000, false, false, 99999);          // drift, long ago
        assert !needSeek(0, 9000, false, false, 1000);          // too soon after the last seek
        assert !needSeek(8700, 9000, false, false, 99999);      // within 400 ms
        assert !needSeek(8000, 9000, true, false, 99999);       // HLS tolerates 1.5 s
        assert needSeek(5000, 9000, true, false, 99999) && !needSeek(5000, 9000, true, false, 5000);
        System.out.println("MusicVideoLogic OK");
    }
}
