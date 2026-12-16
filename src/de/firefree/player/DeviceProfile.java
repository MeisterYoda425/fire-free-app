package de.firefree.player;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Builds the Jellyfin DeviceProfile (JSON text) from what the decoders of this device report. Pure logic, no Android and no
 * org.json imports: the JSON is written by hand so the self-test runs on a plain JVM (java -ea ... DeviceProfile).
 */
final class DeviceProfile {
    /** A hardware video decoder family: Jellyfin codec name, largest picture, highest level constant, OR of the profile constants. */
    static final class Video {
        final String codec;
        final int maxW, maxH, levelMask, profileMask;
        Video(String codec, int maxW, int maxH, int levelMask, int profileMask) {
            this.codec = codec; this.maxW = maxW; this.maxH = maxH; this.levelMask = levelMask; this.profileMask = profileMask;
        }
    }

    private static int sdk() {
        try { return android.os.Build.VERSION.SDK_INT; } catch (Throwable t) { return 99; } // JVM self-test: no Android
    }

    static boolean amazon() {
        try { return "Amazon".equalsIgnoreCase(android.os.Build.MANUFACTURER); } catch (Throwable t) { return false; }
    }

    static final class Caps {
        final List<Video> video = new ArrayList<>();
        final Set<String> audio = new LinkedHashSet<>();
        int maxChannels = 2;
        /** Fire TV (seen on Fire OS 8 / Android 11) and Android 9 and older: MediaPlayer drops AC3/EAC3/DTS/FLAC tracks in MKV,
         *  the film plays silent ("Avatar"). Such files go as HLS remux: video copied, Dolby audio copied into ts. */
        boolean weakMkv = sdk() < 29 || amazon();
        boolean dolbyVision; // a hardware "video/dolby-vision" decoder exists: Dolby Vision without an HDR10/SDR base layer (profile 5) can play
        Video video(String codec) { for (Video v : video) if (v.codec.equals(codec)) return v; return null; }
    }

    // Device facts MediaCodecList does not tell (measured on the Fire TV, see the brain): MediaPlayer plays no AV1 even when a decoder
    // is listed, and VP9 inside mp4 gives sound only (VP9 in mkv/webm works). So AV1 never direct-plays and VP9 only in mkv/webm.
    // Each row: container names, video codecs MediaPlayer can show in it, audio codecs it can play in it.
    private static final String[][] CONTAINERS = {
        {"mp4,m4v,mov", "h264,hevc,mpeg4", "aac,mp3,ac3,eac3"},
        {"mkv", "h264,hevc,vp9,vp8,mpeg2video,mpeg4", "aac,mp3,ac3,eac3,opus,vorbis,flac"},
        {"webm", "vp9,vp8", "opus,vorbis"},
        {"ts,mpegts", "h264,hevc,mpeg2video", "aac,mp3,ac3,eac3"},
    };

    // ExoPlayer decodes through MediaCodec itself: VP9 in mp4 and AV1 work, MKV keeps its Dolby / FLAC audio. Audio per container is cut by what the device can take.
    private static final String EXO_AUDIO = "aac,mp3,ac3,eac3,opus,vorbis,flac,truehd,dts";
    private static final String[][] EXO_CONTAINERS = {
        {"mp4,m4v,mov", "h264,hevc,vp9,av1,mpeg4", EXO_AUDIO},
        {"mkv", "h264,hevc,vp9,vp8,av1,mpeg2video,mpeg4", EXO_AUDIO},
        {"webm", "vp9,vp8,av1", "opus,vorbis"},
        {"ts,mpegts", "h264,hevc,mpeg2video", "aac,mp3,ac3,eac3"},
    };

    /** Jellyfin codec name for a MediaCodec mime type, null if we do not care. */
    static String codecName(String mime) {
        switch (mime.toLowerCase(java.util.Locale.ROOT)) {
            case "video/avc": return "h264";
            case "video/hevc": return "hevc";
            case "video/x-vnd.on2.vp9": return "vp9";
            case "video/x-vnd.on2.vp8": return "vp8";
            case "video/av01": return "av1";
            case "video/mp4v-es": return "mpeg4";
            case "video/mpeg2": return "mpeg2video";
            case "audio/mp4a-latm": return "aac";
            case "audio/mpeg": return "mp3";
            case "audio/ac3": return "ac3";
            case "audio/eac3": return "eac3";
            case "audio/opus": return "opus";
            case "audio/vorbis": return "vorbis";
            case "audio/flac": return "flac";
            case "audio/vnd.dts": return "dts";
            case "audio/true-hd": return "truehd";
            default: return null;
        }
    }

    private static int highBit(int mask) { return mask == 0 ? -1 : 31 - Integer.numberOfLeadingZeros(mask); }

    // AVCLevel constants are one bit per level: 1, 1b, 1.1, 1.2, 1.3, 2, 2.1, 2.2, 3, 3.1, 3.2, 4, 4.1, 4.2, 5, 5.1, 5.2, 6, 6.1, 6.2
    private static final int[] AVC_LEVELS = {10, 10, 11, 12, 13, 20, 21, 22, 30, 31, 32, 40, 41, 42, 50, 51, 52, 60, 61, 62};
    // HEVC levels come as main/high tier pairs of bits: 1, 2, 2.1, 3, 3.1, 4, 4.1, 5, 5.1, 5.2, 6, 6.1, 6.2 (Jellyfin wants level * 3)
    private static final int[] HEVC_LEVELS = {30, 60, 63, 90, 93, 120, 123, 150, 153, 156, 180, 183, 186};

    /** Jellyfin "VideoLevel" value for the highest level a decoder reports, 0 if unknown. */
    static int level(String codec, int levelMask) {
        int b = highBit(levelMask);
        if (b < 0) return 0;
        if (codec.equals("h264")) return b < AVC_LEVELS.length ? AVC_LEVELS[b] : 62;
        if (codec.equals("hevc")) return HEVC_LEVELS[Math.min(b / 2, HEVC_LEVELS.length - 1)];
        return 0;
    }

    /** Jellyfin "VideoProfile" names ("|" separated) for the profile bits, "" if unknown. */
    static String profiles(String codec, int m) {
        List<String> p = new ArrayList<>();
        if (codec.equals("h264")) {
            if ((m & (0x1 | 0x10000)) != 0) { p.add("baseline"); p.add("constrained baseline"); }
            if ((m & 0x2) != 0) p.add("main");
            if ((m & (0x8 | 0x80000)) != 0) { p.add("high"); p.add("constrained high"); }
            if ((m & 0x10) != 0) p.add("high 10");
        } else if (codec.equals("hevc")) {
            if ((m & 0x1) != 0) p.add("main");
            if ((m & (0x2 | 0x1000 | 0x2000)) != 0) p.add("main 10"); // Main10, Main10HDR10, Main10HDR10Plus
        }
        return String.join("|", p);
    }

    /** True when the decoder takes 10-bit pictures, false when it only reports 8-bit profiles; null = unknown (no profiles reported). */
    static Boolean tenBit(String codec, int m) {
        if (m == 0) return null;
        if (codec.equals("hevc")) return (m & (0x2 | 0x1000 | 0x2000)) != 0;
        if (codec.equals("vp9")) return (m & (0x4 | 0x8 | 0x1000 | 0x2000 | 0x4000 | 0x8000)) != 0; // profile 2/3 (+HDR variants)
        if (codec.equals("h264")) return (m & 0x10) != 0;
        return null;
    }

    /** Jellyfin VideoRangeType values that may direct-play. HDR10 / HLG keep their status quo (the screen decides); Dolby Vision
     *  profile 5 (no HDR10/SDR base layer) shows green/purple on a decoder without Dolby Vision, so it only plays with one. */
    static String ranges(boolean dolbyVision) {
        return "SDR|HDR10|HDR10Plus|HLG|DOVIWithHDR10|DOVIWithHDR10Plus|DOVIWithHLG|DOVIWithSDR|DOVIWithEL|DOVIWithELHDR10Plus"
                + (dolbyVision ? "|DOVI|DOVIInvalid" : "");
    }

    private static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\');
            b.append(c);
        }
        return b.append('"').toString();
    }

    private static List<String> keep(String csv, Set<String> have) {
        List<String> out = new ArrayList<>();
        for (String s : csv.split(",")) if (have.contains(s)) out.add(s);
        return out;
    }

    private static String cond(String op, String prop, long value, boolean required) {
        return "{\"Condition\":" + q(op) + ",\"Property\":" + q(prop) + ",\"Value\":" + q(String.valueOf(value)) + ",\"IsRequired\":" + required + "}";
    }

    /** The video codecs that may direct-play at all (AV1 is never one of them). */
    static Set<String> directVideo(Caps c) {
        Set<String> s = new LinkedHashSet<>();
        for (Video v : c.video) if (!v.codec.equals("av1")) s.add(v.codec);
        return s;
    }

    /** MediaPlayer profile (old path, downloaded files stay on it). */
    static String build(Caps c, long maxBitrate) { return build(c, maxBitrate, false); }

    /**
     * DeviceProfile JSON for a PlaybackInfo request; maxBitrate in bit/s. exo = the ExoPlayer profile: every container, AV1 and VP9 in
     * mp4, no weakMkv cut. AC3 / EAC3 count on the Fire TV (decoder or passthrough, proven) and wherever a decoder is listed; DTS / TrueHD only
     * when the device lists a decoder, else the server converts the audio (video stays a copy).
     */
    static String build(Caps c, long maxBitrate, boolean exo) {
        Set<String> vid = new LinkedHashSet<>();
        if (exo) for (Video v : c.video) vid.add(v.codec); else vid = directVideo(c);
        Set<String> aud = new LinkedHashSet<>(c.audio);
        aud.add("aac"); aud.add("mp3"); // every Android device decodes these, even if the list did not say so
        if (exo) { aud.add("opus"); aud.add("vorbis"); aud.add("flac"); if (amazon()) { aud.add("ac3"); aud.add("eac3"); } }
        int ch = Math.max(2, Math.min(8, c.maxChannels));
        StringBuilder b = new StringBuilder("{\"Name\":\"Fire Free Player\",\"MaxStreamingBitrate\":" + maxBitrate
                + ",\"MaxStaticBitrate\":" + maxBitrate + ",\"MusicStreamingTranscodingBitrate\":192000,\"DirectPlayProfiles\":[");
        boolean first = true;
        for (String[] row : exo ? EXO_CONTAINERS : CONTAINERS) {
            List<String> v = keep(row[1], vid), a = keep(c.weakMkv && !exo && row[0].equals("mkv") ? "aac,mp3,opus,vorbis" : row[2], aud);
            if (v.isEmpty() || a.isEmpty()) continue;
            b.append(first ? "" : ",").append("{\"Container\":").append(q(row[0])).append(",\"Type\":\"Video\",\"VideoCodec\":")
                    .append(q(String.join(",", v))).append(",\"AudioCodec\":").append(q(String.join(",", a))).append("}");
            first = false;
        }
        // Transcode = HLS in ts with h264 video: MediaPlayer's fragmented-mp4 HLS support is weak. Audio: aac first (what the server
        // encodes to), then the device's own ts-capable codecs, so an AC3/EAC3/MP3 track is copied instead of converted (pure remux
        // of an h264 file; before, the fallback HLS always said AudioCodecNotSupported because only aac was listed here).
        List<String> ta = new ArrayList<>();
        ta.add("aac");
        for (String x : new String[] {"ac3", "eac3", "mp3"}) if (aud.contains(x)) ta.add(x); // aud always has mp3
        b.append("],\"TranscodingProfiles\":[{\"Container\":\"ts\",\"Type\":\"Video\",\"AudioCodec\":").append(q(String.join(",", ta))).append(",\"VideoCodec\":").append(q(vid.contains("hevc") ? "h264,hevc" : "h264")).append(","
                + "\"Context\":\"Streaming\",\"Protocol\":\"hls\",\"MaxAudioChannels\":").append(q(String.valueOf(Math.min(6, ch))))
                .append(",\"MinSegments\":\"1\",\"BreakOnNonKeyFrames\":true}],\"ContainerProfiles\":[],\"CodecProfiles\":[");
        first = true;
        for (String codec : vid) {
            Video v = c.video(codec);
            if (v == null) continue;
            StringBuilder k = new StringBuilder();
            k.append(cond("LessThanEqual", "Width", v.maxW, false)).append(',').append(cond("LessThanEqual", "Height", v.maxH, false));
            int lv = level(codec, v.levelMask);
            if (lv > 0) k.append(',').append(cond("LessThanEqual", "VideoLevel", lv, false));
            String pr = profiles(codec, v.profileMask);
            if (!pr.isEmpty())
                k.append(",{\"Condition\":\"EqualsAny\",\"Property\":\"VideoProfile\",\"Value\":").append(q(pr)).append(",\"IsRequired\":false}");
            if (Boolean.FALSE.equals(tenBit(codec, v.profileMask))) k.append(',').append(cond("LessThanEqual", "VideoBitDepth", 8, false));
            if (codec.equals("hevc") || codec.equals("vp9"))
                k.append(",{\"Condition\":\"EqualsAny\",\"Property\":\"VideoRangeType\",\"Value\":").append(q(ranges(c.dolbyVision))).append(",\"IsRequired\":false}");
            b.append(first ? "" : ",").append("{\"Type\":\"Video\",\"Codec\":").append(q(codec)).append(",\"Conditions\":[").append(k).append("]}");
            first = false;
        }
        b.append(first ? "" : ",").append("{\"Type\":\"VideoAudio\",\"Conditions\":[").append(cond("LessThanEqual", "AudioChannels", ch, false))
                .append("]}],\"SubtitleProfiles\":[");
        String[] ext = {"srt", "subrip", "ass", "ssa", "vtt", "webvtt"}, enc = {"pgssub", "pgs", "dvdsub", "dvbsub", "sub"};
        first = true;
        for (String f : ext) { b.append(first ? "" : ",").append("{\"Format\":").append(q(f)).append(",\"Method\":\"External\"}"); first = false; }
        for (String f : enc) b.append(",{\"Format\":").append(q(f)).append(",\"Method\":\"Encode\"}");
        return b.append("]}").toString();
    }

    public static void main(String[] a) {
        assert level("h264", 0x8000) == 51 && level("h264", 0x1000) == 41 && level("h264", 0) == 0;
        assert level("hevc", 0x10000) == 153 && level("hevc", 0x1000) == 123 && level("hevc", 0x2000) == 123;
        assert profiles("h264", 0x1 | 0x2 | 0x8).equals("baseline|constrained baseline|main|high|constrained high");
        assert profiles("hevc", 0x1 | 0x2).equals("main|main 10") && profiles("vp9", 0xFF).isEmpty() && profiles("hevc", 0x1 | 0x1000).equals("main|main 10");
        assert tenBit("vp9", 0x1) == Boolean.FALSE && tenBit("vp9", 0x1 | 0x4) == Boolean.TRUE && tenBit("hevc", 0x1) == Boolean.FALSE && tenBit("vp9", 0) == null;
        assert !ranges(false).contains("|DOVI|") && ranges(true).contains("|DOVI|") && ranges(false).contains("DOVIWithHDR10");
        assert "h264".equals(codecName("video/avc")) && "eac3".equals(codecName("AUDIO/EAC3")) && codecName("video/foo") == null;

        Caps c = new Caps();
        c.video.add(new Video("h264", 4096, 2304, 0x8000, 0x1 | 0x2 | 0x8));
        c.video.add(new Video("hevc", 4096, 2304, 0x10000, 0x1 | 0x2));
        c.video.add(new Video("vp9", 4096, 2176, 0, 0x1));
        c.video.add(new Video("av1", 3840, 2160, 0, 0));
        c.audio.add("ac3"); c.audio.add("eac3"); c.audio.add("opus"); c.audio.add("dts");
        c.maxChannels = 6;
        c.weakMkv = true;
        String jw = build(c, 80_000_000L);
        assert jw.contains("{\"Container\":\"mkv\",\"Type\":\"Video\",\"VideoCodec\":\"h264,hevc,vp9\",\"AudioCodec\":\"aac,mp3,opus\"}") : "old Android: no Dolby in mkv";
        c.weakMkv = false;
        String j = build(c, 80_000_000L);
        // brackets balance (cheap JSON sanity check)
        int depth = 0;
        boolean inStr = false;
        for (int i = 0; i < j.length(); i++) {
            char ch = j.charAt(i);
            if (ch == '\\' && inStr) { i++; continue; }
            if (ch == '"') inStr = !inStr;
            else if (!inStr) { if (ch == '{' || ch == '[') depth++; else if (ch == '}' || ch == ']') depth--; }
            assert depth >= 0;
        }
        assert depth == 0 && !inStr;
        assert j.contains("\"MaxStreamingBitrate\":80000000");
        assert j.contains("{\"Container\":\"mp4,m4v,mov\",\"Type\":\"Video\",\"VideoCodec\":\"h264,hevc\",\"AudioCodec\":\"aac,mp3,ac3,eac3\"}");
        assert j.contains("\"Container\":\"mkv\",\"Type\":\"Video\",\"VideoCodec\":\"h264,hevc,vp9\"");
        assert j.contains("\"Container\":\"webm\",\"Type\":\"Video\",\"VideoCodec\":\"vp9\",\"AudioCodec\":\"opus\"");
        assert !j.contains("vp9\",\"AudioCodec\":\"aac,mp3,ac3,eac3\"}") : "VP9 must not direct-play in mp4";
        assert !j.contains("av1");
        assert !j.contains("dts"); // not in any container list: the server converts the audio
        assert j.contains("\"Property\":\"VideoLevel\",\"Value\":\"51\"") && j.contains("\"Property\":\"VideoLevel\",\"Value\":\"153\"");
        assert j.contains("\"Value\":\"main|main 10\"");
        assert j.contains("\"Property\":\"AudioChannels\",\"Value\":\"6\"");
        assert j.contains("\"Format\":\"pgssub\",\"Method\":\"Encode\"") && j.contains("\"Format\":\"pgs\",\"Method\":\"Encode\"");
        assert j.contains("\"Format\":\"srt\",\"Method\":\"External\"");
        assert j.contains("\"AudioCodec\":\"aac,ac3,eac3,mp3\",\"VideoCodec\":\"h264,hevc\"") : "device codecs (also HEVC video) are copied into the HLS stream";
        assert j.contains("\"Codec\":\"vp9\",\"Conditions\":[{\"Condition\":\"LessThanEqual\",\"Property\":\"Width\",\"Value\":\"4096\",\"IsRequired\":false},"
                + "{\"Condition\":\"LessThanEqual\",\"Property\":\"Height\",\"Value\":\"2176\",\"IsRequired\":false},{\"Condition\":\"LessThanEqual\",\"Property\":\"VideoBitDepth\"") : "8-bit-only VP9 decoder";
        assert j.contains("\"Property\":\"VideoRangeType\"") && !j.contains("|DOVI|");
        assert j.contains("\"Protocol\":\"hls\"") && j.contains("\"VideoCodec\":\"h264,hevc\",\"Context\"");
        // a device without any of the known decoders still gets a valid (empty-container) profile
        String empty = build(new Caps(), 1_000_000L);
        assert empty.contains("\"DirectPlayProfiles\":[]") && empty.contains("\"AudioCodec\":\"aac,mp3\",\"VideoCodec\"");

        // ExoPlayer profile: MKV keeps the Dolby audio even where weakMkv would cut it, AV1 and VP9 in mp4 play, DTS only with a decoder
        c.weakMkv = true;
        String je = build(c, 80_000_000L, true);
        assert je.contains("\"Container\":\"mkv\",\"Type\":\"Video\",\"VideoCodec\":\"h264,hevc,vp9,av1\",\"AudioCodec\":\"aac,mp3,ac3,eac3,opus,vorbis,flac,dts\"") : "exo mkv: full audio list, weakMkv ignored";
        assert je.contains("\"Container\":\"mp4,m4v,mov\",\"Type\":\"Video\",\"VideoCodec\":\"h264,hevc,vp9,av1\"") : "exo mp4: VP9 and AV1";
        assert je.contains("\"Container\":\"webm\",\"Type\":\"Video\",\"VideoCodec\":\"vp9,av1\",\"AudioCodec\":\"opus,vorbis\"");
        assert !je.contains("truehd") : "no decoder listed: the server converts TrueHD";
        assert je.contains("\"Codec\":\"av1\",\"Conditions\":[") && je.contains("\"Protocol\":\"hls\"");
        assert build(c, 80_000_000L).equals(build(c, 80_000_000L, false)) && !build(c, 80_000_000L).contains("av1") : "the MediaPlayer profile is unchanged";
        Caps nd = new Caps(); // no Dolby decoder reported (phone, not Fire TV): the server converts AC3, the file still direct-plays with aac / flac
        nd.video.add(new Video("hevc", 4096, 2304, 0x10000, 0x1 | 0x2));
        String jn = build(nd, 1_000_000L, true);
        assert !jn.contains("ac3") && jn.contains("\"Container\":\"mkv\",\"Type\":\"Video\",\"VideoCodec\":\"hevc\",\"AudioCodec\":\"aac,mp3,opus,vorbis,flac\"");
        System.out.println("DeviceProfile OK");
    }
}
