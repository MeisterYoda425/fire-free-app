package de.firefree.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Technical badges of a title (4K, HDR10, Dolby Vision, Dolby Atmos, 5.1 ...) and the "Endet um 22:41" line. The decisions are
 * pure functions on plain values (self-test: java -ea Badges, it never touches org.json); of() only reads them from the item's
 * MediaStreams.
 */
final class Badges {
    private Badges() {}

    /** "4K" from 3200 px width up (3840x1600 scope films count), "HD" from 1200 px, else null. */
    static String resolution(int width) { return width >= 3200 ? "4K" : width >= 1200 ? "HD" : null; }

    /** Dynamic range: "Dolby Vision", "HDR10+", "HDR10", "HLG", or null (SDR). `rangeType` = Jellyfin VideoRangeType, `range` = VideoRange. */
    static String hdr(String rangeType, String range) {
        String t = rangeType == null ? "" : rangeType.toUpperCase(Locale.ROOT);
        if (t.startsWith("DOVI")) return t.contains("HDR10PLUS") ? "Dolby Vision" : "Dolby Vision";
        if (t.contains("HDR10PLUS")) return "HDR10+";
        if (t.startsWith("HDR10")) return "HDR10";
        if (t.startsWith("HLG")) return "HLG";
        String r = range == null ? "" : range.toUpperCase(Locale.ROOT);
        if (r.equals("HDR")) return "HDR";
        return null;
    }

    /** Dolby Atmos / DTS:X are object audio: found in the audio stream's profile or title. */
    static boolean atmos(String codec, String profile, String displayTitle) {
        String s = ((profile == null ? "" : profile) + " " + (displayTitle == null ? "" : displayTitle)).toLowerCase(Locale.ROOT);
        String c = codec == null ? "" : codec.toLowerCase(Locale.ROOT);
        return s.contains("atmos") && (c.isEmpty() || c.equals("truehd") || c.equals("eac3") || c.equals("ac3"));
    }

    /** Audio badge: "Dolby Atmos" or the codec name; null if unknown. */
    static String audio(String codec, String profile, String displayTitle) {
        if (atmos(codec, profile, displayTitle)) return "Dolby Atmos";
        String c = codec == null ? "" : codec.toLowerCase(Locale.ROOT), p = profile == null ? "" : profile;
        switch (c) {
            case "ac3": return "Dolby Digital";
            case "eac3": return "Dolby Digital+";
            case "truehd": return "Dolby TrueHD";
            case "dts": return p.contains("DTS:X") ? "DTS:X" : p.contains("MA") ? "DTS-HD MA" : p.contains("HRA") ? "DTS-HD HRA" : "DTS";
            case "": return null;
            default: return null; // AAC / FLAC / MP3 etc. are no selling point
        }
    }

    /** "5.1" / "7.1" for surround, null for stereo and mono (no badge). */
    static String channels(int n) { return n == 6 ? "5.1" : n == 8 ? "7.1" : n > 2 ? String.valueOf(n) : null; }

    /** "Endet um 22:41": now + (run time - position). Null without a run time. */
    static String endsAt(long nowMs, long runTicks, long posTicks, TimeZone tz) {
        if (runTicks <= 0) return null;
        long leftMs = Math.max(0, runTicks - Math.max(0, posTicks)) / 10_000L;
        return "Endet um " + PlayerLogic.endsAt(nowMs, leftMs, 1f, tz);
    }

    /** Badge texts of an item whose raw JSON carries MediaStreams (detail fields); empty if there are none. */
    static List<String> of(Jf.Item it, JSONObject raw) {
        List<String> out = new ArrayList<>();
        JSONArray ms = raw == null ? null : raw.optJSONArray("MediaStreams");
        JSONObject v = null, a = null;
        for (int i = 0; ms != null && i < ms.length(); i++) {
            JSONObject s = ms.optJSONObject(i);
            if (s == null) continue;
            String ty = s.optString("Type");
            if (ty.equals("Video") && (v == null || s.optBoolean("IsDefault") && !v.optBoolean("IsDefault"))) v = s;
            else if (ty.equals("Audio") && (a == null || s.optBoolean("IsDefault") && !a.optBoolean("IsDefault"))) a = s;
        }
        if (v != null) {
            String r = resolution(v.optInt("Width"));
            if (r != null) out.add(r);
            String h = hdr(v.optString("VideoRangeType", null), v.optString("VideoRange", null));
            if (h != null) out.add(h);
        }
        if (a != null) {
            String au = audio(a.optString("Codec", null), a.optString("Profile", null), a.optString("DisplayTitle", null));
            if (au != null) out.add(au);
            String ch = channels(a.optInt("Channels"));
            if (ch != null) out.add(ch);
        }
        return out;
    }

    /** Critic score of the raw item ("CriticRating", 0-100, Rotten Tomatoes style) as "92 %", or null. */
    static String critic(JSONObject raw) {
        double c = raw == null ? 0 : raw.optDouble("CriticRating", 0);
        return c > 0 ? Math.round(c) + " %" : null;
    }

    public static void main(String[] args) {
        assert "4K".equals(resolution(3840)) && "4K".equals(resolution(3200)) && "HD".equals(resolution(1920)) && resolution(720) == null;
        assert "Dolby Vision".equals(hdr("DOVIWithHDR10", "HDR")) && "Dolby Vision".equals(hdr("DOVI", null));
        assert "HDR10+".equals(hdr("HDR10Plus", "HDR")) && "HDR10".equals(hdr("HDR10", "HDR")) && "HLG".equals(hdr("HLG", "HDR"));
        assert "HDR".equals(hdr(null, "HDR")) && hdr("SDR", "SDR") == null && hdr(null, null) == null;
        assert atmos("truehd", "Dolby TrueHD + Dolby Atmos", null) && atmos("eac3", null, "English - Dolby Digital+ Atmos - 5.1");
        assert !atmos("eac3", "", "English - Dolby Digital+ - 5.1") && !atmos("aac", "", "Atmos aac");
        assert "Dolby Atmos".equals(audio("truehd", "Dolby TrueHD + Dolby Atmos", null)) && "Dolby Digital+".equals(audio("eac3", null, null));
        assert "DTS-HD MA".equals(audio("dts", "DTS-HD MA", null)) && "DTS:X".equals(audio("dts", "DTS:X", null)) && audio("aac", null, null) == null;
        assert "5.1".equals(channels(6)) && "7.1".equals(channels(8)) && channels(2) == null && channels(0) == null;
        TimeZone utc = TimeZone.getTimeZone("UTC");
        long noon = 12L * 3600_000, min = 600_000_000L;
        assert "Endet um 13:30".equals(endsAt(noon, 90 * min, 0, utc));
        assert "Endet um 12:30".equals(endsAt(noon, 90 * min, 60 * min, utc));
        assert "Endet um 12:00".equals(endsAt(noon, 90 * min, 200 * min, utc));
        assert endsAt(noon, 0, 0, utc) == null;
        System.out.println("Badges OK");
    }
}
