package de.firefree.player;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure player logic (no Android imports): time labels, "Endet um", chapter positions, SRT parsing, next-episode card. Self-test: java -ea PlayerLogic. */
final class PlayerLogic {
    static final long TICKS_PER_MS = 10_000L;
    static final int NEXT_CARD_MS = 30_000, NEXT_COUNT_S = 10, STILL_THERE = 4;

    private PlayerLogic() {}

    /** "m:ss", or "h:mm:ss" from one hour on. */
    static String fmt(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = s % 3600 / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }

    /** "-9:10": time that is left (in media time). */
    static String remaining(long ms) { return "-" + fmt(ms); }

    /** Wall-clock end "HH:mm": what is left, divided by the speed, added to now. */
    static String endsAt(long nowMs, long remainingMs, float speed, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.ROOT);
        f.setTimeZone(tz);
        return f.format(new Date(nowMs + (long) (Math.max(0, remainingMs) / Math.max(.25f, speed))));
    }

    /** Is this a chapter of its own, or a repeat of the one before (same name or same second)? The server lists "Ending" a dozen times. */
    static boolean newChapter(String lastName, long lastTicks, String name, long ticks) {
        return !name.equals(lastName) && ticks / 10_000_000 != lastTicks / 10_000_000;
    }

    /** Position of each chapter mark on the bar (0..1); the one at 0 and any past the end are left out. */
    static float[] chapterFractions(long[] startTicks, long runTicks) {
        if (startTicks == null || runTicks <= 0) return new float[0];
        List<Float> l = new ArrayList<>();
        for (long t : startTicks) {
            float f = (float) ((double) t / runTicks);
            if (t > 0 && f < 1f) l.add(f);
        }
        float[] out = new float[l.size()];
        for (int i = 0; i < out.length; i++) out[i] = l.get(i);
        return out;
    }

    /** Index of the chapter that contains posTicks (last one that started), -1 if there are none. */
    static int chapterAt(long[] startTicks, long posTicks) {
        int at = -1;
        for (int i = 0; startTicks != null && i < startTicks.length; i++) if (startTicks[i] <= posTicks) at = i;
        return at;
    }

    /** pos + delta, kept inside [0, dur - 1 s] (the very end is left to the completion event). */
    static long clampSeek(long pos, long delta, long dur) {
        long t = pos + delta;
        if (dur > 1000) t = Math.min(t, dur - 1000);
        return Math.max(0, t);
    }

    /** Past 90 % of the running time counts as watched. */
    static boolean played(long posMs, long durMs) { return durMs > 0 && posMs * 10 > durMs * 9; }

    /** Seconds left on the "Nächste Folge in ..." card, 0 = card hidden. It shows for the last windowMs. */
    static int nextCountdown(long remainingMs, long windowMs) {
        return remainingMs <= 0 || remainingMs > windowMs ? 0 : (int) ((remainingMs + 999) / 1000);
    }

    /** Bytes of the speed test's step `n` (0, 1, 2), 0 = enough: a slow line is known after the first one. */
    static int lineStep(int n, long best) { return n == 0 ? 500_000 : n == 1 && best >= 500_000 ? 1_000_000 : n == 2 && best >= 20_000_000 ? 3_000_000 : 0; }

    /** 70 % of the measured speed, at least 0.5 Mbit/s; nothing measured = no limit. */
    static long lineCap(long best) { return best <= 0 ? Long.MAX_VALUE : Math.max(500_000, best / 10 * 7); }

    /** Start of the next episode that is fetched ahead: about 10 s of it, 4 to 24 MB. */
    static long aheadBytes(long bitrate) { return Math.max(4L << 20, Math.min(24L << 20, bitrate / 8 * 10)); }

    /** Time to make the next episode ready: the last 3 minutes, or 2 minutes before the credits. */
    static boolean aheadTime(long posMs, long durMs, long outroMs) { return durMs > 0 && (durMs - posMs < 180_000 || outroMs > 0 && posMs > outroMs - 120_000); }

    /**
     * Has the player so much ahead that other downloads may use the line? Loading pauses when its memory is full (that may be only a
     * few seconds of a 4K film), so a pause counts too; once true it stays true until the buffer runs low.
     */
    static boolean spare(boolean was, boolean ready, boolean loading, long aheadMs) {
        return ready && (aheadMs >= 25_000 || !loading || was && aheadMs >= 3_000);
    }

    /** Memory for the video buffer: ExoPlayer's own 137 MB only where the app's heap has room for it. */
    static int bufferBytes(long maxHeap) { return (int) Math.min(144_179_200L, maxHeap / 5 * 2); }

    /**
     * The tracks for a PlaybackInfo request. Jellyfin reads both numbers only together with MediaSourceId; without it, it silently
     * takes the track it remembered for the title (a picture subtitle is then burnt in even after "Aus"). sub -1 = none.
     */
    static java.util.Map<String, Object> trackChoice(String itemId, int audio, int sub) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("MediaSourceId", itemId.replace("-", "")); // the server compares with its own spelling
        if (audio >= 0) m.put("AudioStreamIndex", audio);
        m.put("SubtitleStreamIndex", sub);
        return m;
    }

    /** Subtitle number for the playback reports: -1 = off, -2 = unknown to the server (file of a download, 10000 and up). */
    static int reportSub(int sel) { return sel >= 10_000 ? -2 : sel; }

    /**
     * May a plan that was asked for before the default tracks were known be used? Not with burnt-in subtitles; another audio track
     * only for a direct file where it has the same format as the default one (the server decided for that one).
     */
    static boolean planFits(boolean direct, int sub, int audio, int planAudio, String codec, int channels, String planCodec, int planChannels) {
        if (sub >= 0) return false;
        return audio < 0 || audio == planAudio || direct && codec != null && codec.equals(planCodec) && channels <= planChannels;
    }

    /** One film (or something else) in a collection. */
    static final class Member {
        final String id, date;
        final boolean film;
        Member(String id, boolean film, String date) { this.id = id; this.film = film; this.date = date == null ? "" : date; }
    }

    /** Film after `id` by release date in the smallest collection that holds only dated films, null = none. */
    static String filmAfter(List<List<Member>> sets, String id) {
        List<Member> best = null;
        for (List<Member> s : sets) {
            boolean in = false, ok = true;
            for (Member m : s) { in |= m.id.equals(id); ok &= m.film && m.date.length() >= 10; }
            if (in && ok && (best == null || s.size() < best.size())) best = s;
        }
        if (best == null) return null;
        List<Member> l = new ArrayList<>(best);
        java.util.Collections.sort(l, (a, b) -> a.date.compareTo(b.date)); // stable: same day keeps the server's order
        for (int i = 0; i + 1 < l.size(); i++) if (l.get(i).id.equals(id)) return l.get(i + 1).id;
        return null;
    }

    /** "Folge 7 fehlt": known to the server, already aired, not a special, and its number is in none of the `have` ranges {first, last}. `date` ISO, UTC. */
    static boolean missing(int season, int number, String date, long now, List<int[]> have) {
        if (season <= 0 || number <= 0 || date == null || date.length() < 10) return false;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        try { if (f.parse(date.substring(0, 10)).getTime() + 86_400_000L > now) return false; } catch (java.text.ParseException e) { return false; } // its day is over
        for (int[] h : have) if (number >= h[0] && number <= Math.max(h[0], h[1])) return false;
        return true;
    }

    /** How long the card shows: from the start of the credits if they are known (autoplay switches 10 s into them), else the last 30 s. */
    static long nextWindow(long durMs, long outroMs, boolean autoNext) {
        return outroMs <= 0 || outroMs >= durMs ? NEXT_CARD_MS : autoNext ? NEXT_COUNT_S * 1000L : durMs - outroMs;
    }

    /** Jumped so far into the credits that the card would be over at once: the user wants to see them, the next episode waits for the real end. */
    static boolean pastCredits(long toMs, long outroMs) { return outroMs > 0 && toMs >= outroMs + NEXT_COUNT_S * 1000L; }

    /** Stream bit rate for the quality entries (bit/s); the heights offered are the ones below the source. */
    static long bitrateForHeight(int h) { return h >= 1080 ? 12_000_000L : h >= 720 ? 4_000_000L : h >= 480 ? 1_500_000L : 800_000L; }

    /** `chosen` stays in the list even if this title is smaller: the menu always shows what is set. */
    static int[] qualityHeights(int sourceHeight, int chosen) {
        List<Integer> l = new ArrayList<>();
        for (int h : new int[] {720, 480, 360}) if (h < sourceHeight || h == chosen) l.add(h);
        int[] o = new int[l.size()];
        for (int i = 0; i < o.length; i++) o[i] = l.get(i);
        return o;
    }

    /** "Deutsch 5.1" from a channel count; empty if unknown. */
    static String channels(int n) {
        switch (n) {
            case 1: return "1.0";
            case 2: return "2.0";
            case 6: return "5.1";
            case 8: return "7.1";
            default: return n > 0 ? n + ".0" : "";
        }
    }

    // ---- robustness: retries, early end, stalls
    static final int STALL_MS = 30_000; // long enough for a 4K transcode to restart after a seek
    private static final int[] RETRY_MS = {2000, 4000, 8000, 15_000, 30_000};

    /** Wait before reconnect attempt n (0-based), -1 = give up. About a minute in all: enough for a server restart or a WLAN switch. */
    static int retryDelayMs(int attempt) { return attempt >= 0 && attempt < RETRY_MS.length ? RETRY_MS[attempt] : -1; }

    /** Engine choice: ExoPlayer, except a downloaded file (MediaPlayer, as before) and an item where Exo already failed. */
    static boolean useExo(boolean local, boolean exoFailed) { return !local && !exoFailed; }

    /** ExoPlayer failed: switch to MediaPlayer once, and only before anything of this item was ever shown (afterwards: reconnect). */
    static boolean exoFallback(boolean exo, boolean everPlayed, boolean exoFailed) { return exo && !everPlayed && !exoFailed; }

    /** HLS on NuPlayer sometimes signals "completed" when the connection drops: an end more than a minute before the running time is no real end. */
    static boolean earlyEnd(long posMs, long durMs) { return durMs > 120_000 && posMs < durMs - 60_000; }

    /** Errors worth reconnecting for; a lost login or a missing item is not. */
    static boolean retryable(String msg) {
        String m = msg == null ? "" : msg;
        return !(m.contains("HTTP 401") || m.contains("HTTP 403") || m.contains("HTTP 404") || m.contains("HTTP 400"));
    }

    // ---- transcode size: the server encodes no 4K picture for a 1080p screen
    /** True when the server's transcode reasons mean the video gets encoded (not copied); "Audio..." / "Container..." alone keep a copy. */
    static boolean videoReencoded(String reasons) {
        if (reasons == null) return false;
        for (String r : reasons.replace("%2C", ",").replace("%2c", ",").split(",")) {
            r = r.trim();
            if (r.startsWith("Video") || r.equals("RefFramesNotSupported") || r.equals("InterlacedVideoNotSupported") || r.equals("AnamorphicVideoNotSupported")
                    || r.equals("ContainerBitrateExceedsLimit") || r.equals("SubtitleCodecNotSupported")) return true;
        }
        return false;
    }

    /** Adds MaxWidth/MaxHeight (screen size) to a transcode URL that does not carry them yet; w/h <= 0 = unchanged. */
    static String capSize(String url, int w, int h) {
        if (url == null || w <= 0 || h <= 0 || url.toLowerCase(Locale.ROOT).contains("maxwidth=")) return url;
        return url + (url.contains("?") ? "&" : "?") + "MaxWidth=" + Math.max(w, h) + "&MaxHeight=" + Math.min(w, h);
    }

    // ---- media segments (Jellyfin 10.10+: intro, recap, outro, preview)
    static final class Segment {
        final String type;
        final long start, end; // ms
        Segment(String type, long start, long end) { this.type = type; this.start = start; this.end = end; }
    }

    /** Index of the Intro/Recap segment the position is in (skip button), -1 if none. The last second shows no button. */
    static int skippableAt(List<Segment> segs, long posMs) {
        for (int i = 0; segs != null && i < segs.size(); i++) {
            Segment s = segs.get(i);
            if ((s.type.equals("Intro") || s.type.equals("Recap")) && posMs >= s.start && posMs < s.end - 1000) return i;
        }
        return -1;
    }

    /** Menu column: the longest line decides, never narrower than usual and never wider than the room there is. */
    static int columnWidth(int longest, int usual, int room) { return Math.max(usual, Math.min(longest, room)); }

    /** Start of the credits (first Outro that begins after half the running time), -1 if none. */
    static long outroStart(List<Segment> segs, long durMs) {
        long at = -1;
        for (int i = 0; segs != null && i < segs.size(); i++) {
            Segment s = segs.get(i);
            if (s.type.equals("Outro") && s.start > durMs / 2 && (at < 0 || s.start < at)) at = s.start;
        }
        return at;
    }

    /** Time the next-episode card counts against: the real end, or 10 s into the credits when there is an Outro segment. */
    static long nextRemaining(long posMs, long durMs, long outroMs) {
        long end = outroMs > 0 && outroMs < durMs ? Math.min(durMs, outroMs + NEXT_COUNT_S * 1000L) : durMs;
        return end - posMs;
    }

    // ---- track defaults from the app settings (language codes compared by name: "ger" = "deu" = "de")
    static boolean sameLang(String a, String b) {
        return a != null && b != null && !a.isEmpty() && !b.isEmpty() && langName(a).equals(langName(b));
    }

    /** Position in `langs` of the first entry in language `pref`, -1 if none (or no preference). */
    static int firstInLang(List<String> langs, String pref) {
        if (pref == null || pref.isEmpty()) return -1;
        for (int i = 0; i < langs.size(); i++) if (sameLang(langs.get(i), pref)) return i;
        return -1;
    }

    /** Remembered scenes of a title, "ms,ms,…" in order. Within 5 s of a mark the same tap takes it away again. */
    static String toggleScene(String saved, long ms) {
        java.util.TreeSet<Long> t = new java.util.TreeSet<>();
        for (long x : scenes(saved)) t.add(x);
        if (!t.removeIf(x -> Math.abs(x - ms) < 5000)) t.add(ms);
        StringBuilder b = new StringBuilder();
        for (long x : t) b.append(b.length() > 0 ? "," : "").append(x);
        return b.toString();
    }

    static long[] scenes(String saved) {
        return saved == null || !saved.matches("\\d{1,12}(,\\d{1,12})*") ? new long[0] : java.util.Arrays.stream(saved.split(",")).mapToLong(Long::parseLong).toArray();
    }

    /** Subtitle for "Was hat er gesagt?": full text in the spoken language, else German; no forced or signs-only track. -1 = none. */
    static int echoSubtitle(List<String> langs, List<Boolean> forced, List<Boolean> text, List<String> titles, String spoken) {
        for (String want : new String[] {spoken, "deu"})
            for (int i = 0; i < langs.size(); i++)
                if (text.get(i) && !forced.get(i) && sameLang(langs.get(i), want) && !String.valueOf(titles.get(i)).toLowerCase(java.util.Locale.ROOT).matches(".*(sign|song|forc|erzwungen).*")) return i;
        return -1;
    }

    /** "Zuletzt passiert": the episode before was seen, and that is two weeks or more ago. `seen` = Jellyfin's LastPlayedDate (UTC). */
    static boolean recapDue(boolean played, String seen, long now) {
        if (!played || seen == null || seen.length() < 19) return false;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        try { return now - f.parse(seen.substring(0, 19)).getTime() >= 14 * 86_400_000L; } catch (java.text.ParseException e) { return false; }
    }

    /** Subtitle to show by default. mode: "always" / "forced" / anything else = none. Prefers a match in `lang`, then text over picture tracks. */
    static int pickSubtitle(List<String> langs, List<Boolean> forced, List<Boolean> text, String mode, String lang) {
        boolean always = "always".equals(mode), onlyForced = "forced".equals(mode);
        if (!always && !onlyForced) return -1;
        int best = -1, bestScore = -1;
        for (int i = 0; i < langs.size(); i++) {
            if (onlyForced && !forced.get(i)) continue;
            boolean match = lang == null || lang.isEmpty() || sameLang(langs.get(i), lang);
            if (always && !match) continue;
            // "always": a full track beats a forced-only one; then text beats picture (picture = burnt in = transcode)
            int score = (match ? 4 : 0) + (always && !forced.get(i) ? 2 : 0) + (text.get(i) ? 1 : 0);
            if (score > bestScore) { best = i; bestScore = score; }
        }
        return best;
    }

    // ---- SRT / WebVTT
    static final class Cue {
        final long start, end;
        final String text;
        Cue(long s, long e, String t) { start = s; end = e; text = t; }
    }

    private static final Pattern TIME = Pattern.compile("(?:(\\d+):)?(\\d{1,2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(?:(\\d+):)?(\\d{1,2}):(\\d{2})[,.](\\d{1,3})");

    private static long ms(String h, String m, String s, String f) {
        long frac = Long.parseLong((f + "00").substring(0, 3));
        return ((h == null ? 0 : Long.parseLong(h)) * 3600 + Long.parseLong(m) * 60 + Long.parseLong(s)) * 1000 + frac;
    }

    static String cleanText(String s) {
        return s.replaceAll("\\{\\\\[^}]*\\}", "").replaceAll("<[^>]*>", "").replace("\\N", "\n").replace("\\n", "\n").trim();
    }

    /** Parses SRT (and the WebVTT subset Jellyfin sends); cues come back sorted by start. Bad blocks are skipped. */
    static List<Cue> parseSrt(String src) {
        List<Cue> out = new ArrayList<>();
        if (src == null) return out;
        String[] blocks = src.replace("\r\n", "\n").replace('\r', '\n').replace("﻿", "").split("\n\\s*\n");
        for (String blk : blocks) {
            String[] lines = blk.split("\n");
            for (int i = 0; i < lines.length; i++) {
                Matcher m = TIME.matcher(lines[i]);
                if (!m.find()) continue;
                StringBuilder t = new StringBuilder();
                for (int j = i + 1; j < lines.length; j++) t.append(t.length() > 0 ? "\n" : "").append(lines[j]);
                String text = cleanText(t.toString());
                try { if (!text.isEmpty()) out.add(new Cue(ms(m.group(1), m.group(2), m.group(3), m.group(4)), ms(m.group(5), m.group(6), m.group(7), m.group(8)), text)); }
                catch (NumberFormatException bad) { /* a corrupted time: this cue only */ }
                break;
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(a.start, b.start));
        return out;
    }

    /** Cue showing at `ms` (the latest one that started and has not ended), -1 if none. */
    static int cueAt(List<Cue> cues, long ms) {
        if (cues == null) return -1;
        int lo = 0, hi = cues.size() - 1, at = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (cues.get(mid).start <= ms) { at = mid; lo = mid + 1; } else hi = mid - 1;
        }
        for (int i = at; i >= 0 && i > at - 4; i--) if (cues.get(i).end > ms) return i; // overlapping cues: look a few back
        return -1;
    }

    /** German language name for a Jellyfin language code (ISO 639-2, "ger"/"deu"); the code itself if unknown, "Unbekannt" if none. */
    static String langName(String code) {
        if (code == null || code.isEmpty() || code.equals("und")) return "Unbekannt";
        switch (code.toLowerCase(Locale.ROOT)) {
            case "ger": case "deu": case "de": return "Deutsch";
            case "eng": case "en": return "Englisch";
            case "jpn": case "ja": return "Japanisch";
            case "fre": case "fra": case "fr": return "Französisch";
            case "spa": case "es": return "Spanisch";
            case "ita": case "it": return "Italienisch";
            case "rus": case "ru": return "Russisch";
            case "por": case "pt": return "Portugiesisch";
            case "chi": case "zho": case "zh": return "Chinesisch";
            case "kor": case "ko": return "Koreanisch";
            case "dut": case "nld": case "nl": return "Niederländisch";
            case "pol": case "pl": return "Polnisch";
            case "tur": case "tr": return "Türkisch";
            case "swe": case "sv": return "Schwedisch";
            case "dan": case "da": return "Dänisch";
            case "nor": case "nob": case "no": return "Norwegisch";
            case "fin": case "fi": return "Finnisch";
            case "cze": case "ces": case "cs": return "Tschechisch";
            case "hun": case "hu": return "Ungarisch";
            case "ara": case "ar": return "Arabisch";
            case "hin": case "hi": return "Hindi";
            default: return code.toUpperCase(Locale.ROOT);
        }
    }

    /** Short format name of a subtitle codec ("subrip" -> "SRT", "hdmv_pgs_subtitle" -> "PGS"). */
    static String subFormat(String codec) {
        String c = codec == null ? "" : codec.toLowerCase(Locale.ROOT);
        if (c.equals("subrip") || c.equals("srt")) return "SRT";
        if (c.equals("ass") || c.equals("ssa")) return "ASS";
        if (c.contains("pgs")) return "PGS";
        if (c.contains("dvd")) return "DVD";
        if (c.contains("vtt")) return "VTT";
        return c.isEmpty() ? "" : c.toUpperCase(Locale.ROOT);
    }

    // ---- trickplay (Jellyfin 10.9+): thumbnails in tile sheets of tileW x tileH cells, one every `interval` ms
    /** {tile sheet index, column, row} of the thumbnail for posMs; null without usable data. */
    static int[] trickCell(long posMs, int interval, int count, int tileW, int tileH) {
        if (interval <= 0 || count <= 0 || tileW <= 0 || tileH <= 0) return null;
        int n = (int) Math.min(count - 1, Math.max(0, posMs) / interval), per = tileW * tileH, cell = n % per;
        return new int[] {n / per, cell % tileW, cell / tileW};
    }

    /** Thumbnail number for posMs (cache key: neighbouring positions share one picture). */
    static int trickIndex(long posMs, int interval, int count) {
        return interval <= 0 || count <= 0 ? -1 : (int) Math.min(count - 1, Math.max(0, posMs) / interval);
    }

    /** Width to use: the smallest that is at least `target`, else the largest there is; -1 if none. */
    static int pickTrickWidth(int[] widths, int target) {
        int best = -1, max = -1;
        for (int w : widths) {
            if (w >= target && (best < 0 || w < best)) best = w;
            max = Math.max(max, w);
        }
        return best > 0 ? best : max;
    }

    /**
     * TV: holding left/right seeks continuously faster the longer the key repeats (about 20 repeats a second): 10 s per step for
     * the first half second, then +1 s per repeat, at most 2 min, and never more than 1 % of the running time (a 2 h film: 72 s).
     */
    static long seekStep(int repeat) { return Math.min(120_000L, 10_000L + Math.max(0, repeat - 10) * 1_000L); }

    static long scrubStep(int repeat, long durMs) { return Math.min(seekStep(repeat), Math.max(10_000L, durMs / 100)); }

    // ---- subtitle style (prefs pref_sub_size 0..3, pref_sub_pos -1..6, pref_sub_color 0 white / 1 yellow, pref_sub_bg)
    static final int[] SUB_SIZE_DP = {17, 22, 28, 35};
    static final String[] SUB_SIZE_NAME = {"S", "M", "L", "XL"};
    static final int SUB_POS_MIN = -1, SUB_POS_MAX = 6, SUB_POS_STEP_DP = 24, SUB_BOTTOM_DP = 44;
    static final int SUB_WHITE = 0xFFFFFFFF, SUB_YELLOW = 0xFFFFE14D;

    static int clampSubSize(long v) { return (int) Math.max(0, Math.min(SUB_SIZE_DP.length - 1, v)); }
    static int clampSubPos(long v) { return (int) Math.max(SUB_POS_MIN, Math.min(SUB_POS_MAX, v)); }
    static int subSizeDp(long level) { return SUB_SIZE_DP[clampSubSize(level)]; }
    /** Distance of the subtitle block from the bottom edge (dp); position -1 sits lower than the default 0. */
    static int subBottomDp(long pos) { return Math.max(12, SUB_BOTTOM_DP + clampSubPos(pos) * SUB_POS_STEP_DP); }
    static int subColor(long c) { return c == 1 ? SUB_YELLOW : SUB_WHITE; }
    static String subPosName(long pos) { int p = clampSubPos(pos); return p > 0 ? "+" + p : String.valueOf(p); }

    // ---- sleep timer
    static final int SLEEP_FADE_MS = 12_000;
    /** MediaPlayer volume (0..1) while the timer runs out: full until the last SLEEP_FADE_MS, then down to 0. */
    static float sleepVolume(long leftMs) { return leftMs >= SLEEP_FADE_MS ? 1f : Math.max(0f, (float) leftMs / SLEEP_FADE_MS); }

    /** "4,2 Mbit/s" / "850 kbit/s"; "" for 0. */
    static String bitrate(long bps) {
        if (bps <= 0) return "";
        if (bps < 1_000_000) return bps / 1000 + " kbit/s";
        return String.format(Locale.GERMAN, "%.1f Mbit/s", bps / 1e6);
    }

    /** What a subtitle choice means: the track in the menu, the track the server burns in (-1 = none), new stream or load the texts now. */
    static final class SubStep {
        final int sel, burn;
        final boolean reopen, fetch;
        SubStep(int sel, int burn, boolean reopen, boolean fetch) { this.sel = sel; this.burn = burn; this.reopen = reopen; this.fetch = fetch; }
    }

    /**
     * pick -1 = "Aus"; text: SRT, ASS, outside files, translated: drawn by the app over any stream. Picture tracks (PGS, VobSub, DVB) are
     * burnt in by the server. burnt = the track in the running picture: whenever that has to change, a new stream is needed.
     */
    static SubStep subStep(int pick, boolean text, int burnt) {
        int burn = pick >= 0 && !text ? pick : -1;
        boolean reopen = burn != burnt;
        return new SubStep(pick, burn, reopen, pick >= 0 && text && !reopen);
    }

    /** The track the server burns into the stream of this address, -1 = none. */
    static int burnt(String url) {
        if (!query(url, "SubtitleMethod").equalsIgnoreCase("Encode")) return -1;
        try { return Integer.parseInt(query(url, "SubtitleStreamIndex")); } catch (NumberFormatException e) { return -1; }
    }

    // ---- tracks picked by hand: "index|language" for the title itself, the language ("|f" = forced only, "off") for its series
    static String keepOwn(int index, String lang) { return index + "|" + (lang == null ? "" : lang); }

    static String keepSeries(boolean on, String lang, boolean forced) { return !on ? "off" : lang == null || lang.isEmpty() ? "" : forced ? lang + "|f" : lang; }

    /** Position of the track kept for this very title; -1 = switched off, -2 = nothing that still fits (the file may have changed). */
    static int ownTrack(String own, List<Integer> index, List<String> langs) {
        int c = own == null ? -1 : own.indexOf('|');
        if (c <= 0) return -2;
        if (own.startsWith("-1|")) return -1;
        for (int i = 0; i < index.size(); i++) if (own.equals(keepOwn(index.get(i), langs.get(i)))) return i;
        return -2;
    }

    /** The subtitles picked before: the title's own choice, else the series'. -1 = off (or no such language), -2 = nothing kept, the settings decide. */
    static int keptSub(String own, String series, List<Integer> index, List<String> langs, List<Boolean> forced, List<Boolean> text) {
        int k = ownTrack(own, index, langs);
        if (k != -2) return k;
        if (series == null || series.isEmpty()) return -2;
        if (series.equals("off")) return -1;
        boolean f = series.endsWith("|f");
        return pickSubtitle(langs, forced, text, f ? "forced" : "always", f ? series.substring(0, series.length() - 2) : series);
    }

    /** Can the player switch to this audio track itself (restart on the same file)? Else the server delivers it. */
    static boolean audioInPlayer(boolean direct, boolean local, boolean decodes, boolean exo, boolean amazon) {
        return direct && (local || decodes && (exo || !amazon));
    }

    /** Every kind of subtitle on every kind of stream through every change, against a server that behaves like Jellyfin. */
    private static void checkTracks() {
        String[] kinds = {"srt", "ass", "extern", "uebersetzt", "pgs", "vobsub"}; // index = track number; up to 3: text
        String[] lang = {"ger", "ger", "eng", "eng", "eng", ""};
        List<Integer> index = java.util.Arrays.asList(0, 1, 2, 3, 4, 5);
        List<String> langs = java.util.Arrays.asList(lang);
        List<Boolean> forced = java.util.Arrays.asList(false, true, false, false, false, false), text = java.util.Arrays.asList(true, true, true, true, false, false);
        int off = -1;
        for (String way : new String[] {null, "/x.m3u8?VideoCodec=copy", "/x.m3u8?VideoCodec=h264"}) // direct, repacked, converted
            for (int a = 0; a < kinds.length; a++) for (int b = 0; b < kinds.length; b++) {
                int sel = off, burnt = off, loaded = off, remembered = 4; // remembered: what the server kept from an earlier evening
                int[] picks = {a, b, off, a, a, 90, b, 91, 92, b, off, 91, 92}; // 90 = seek, 91 = next episode, 92 = stopped and resumed
                int want = off, last = -2; // last: what was picked by hand (a translation is not kept)
                String own = "", series = "";
                for (int step : picks) {
                    boolean open = false;
                    if (step == 91 || step == 92) { // a fresh player starts with what was kept
                        if (step == 91) own = "";
                        int k = keptSub(own, series, index, langs, forced, text);
                        if (last < 0 || lang[last].isEmpty() && own.isEmpty()) assert k < 0;
                        else if (!own.isEmpty()) assert k == last : "resumed with " + k + " instead of " + last;
                        else assert lang[k].equals(lang[last]) && forced.get(k).equals(forced.get(last)) : "next episode with " + k + " instead of " + last;
                        sel = want = Math.max(off, k); loaded = off; burnt = off; open = true;
                    }
                    else if (step != 90) {
                        want = step;
                        if (step != 3) { last = step; own = keepOwn(step, step < 0 ? null : lang[step]); series = keepSeries(step >= 0, step < 0 ? null : lang[step], step >= 0 && forced.get(step)); }
                        SubStep s = subStep(step, step <= 3, burnt);
                        sel = s.sel; open = s.reopen; loaded = s.fetch ? sel : off;
                        assert !s.fetch || !s.reopen;
                    }
                    if (open) {
                        java.util.Map<String, Object> q = trackChoice("ab-cd", -1, sel > 3 ? sel : off);
                        int idx = "abcd".equals(q.get("MediaSourceId")) ? (Integer) q.get("SubtitleStreamIndex") : remembered;
                        burnt = burnt(idx < 0 ? way : "/x.m3u8?SubtitleStreamIndex=" + idx + "&SubtitleMethod=Encode");
                        if (sel >= 0 && sel <= 3) loaded = sel; // prepared()
                    }
                    remembered = reportSub(sel);
                    String at = kinds[a] + "/" + kinds[b] + " way " + way + " step " + step;
                    assert sel == want : at + ": the menu shows " + sel;
                    assert burnt == (want > 3 ? want : off) : at + ": the picture carries " + burnt;
                    assert loaded == (want <= 3 ? want : off) : at + ": the app draws " + loaded;
                    assert remembered == want : at;
                }
            }
        for (int m = 0; m < 32; m++) { // audio: what is asked for is what the menu shows
            boolean direct = (m & 1) > 0, local = (m & 2) > 0, dec = (m & 4) > 0, exo = (m & 8) > 0, amazon = (m & 16) > 0;
            boolean in = audioInPlayer(direct, local, dec, exo, amazon);
            assert !in || direct && (local || dec) : "the player cannot play this track";
            assert !(in && amazon && !exo && !local) : "the Fire TV's own player cannot switch";
            assert trackChoice("a", 2, off).get("AudioStreamIndex").equals(2);
        }
    }

    /** Value of a query parameter (case-insensitive name), "" if missing. Only for harmless ones (codecs, bit rates). */
    static String query(String url, String name) {
        if (url == null) return "";
        int q = url.indexOf('?');
        if (q < 0) return "";
        for (String kv : url.substring(q + 1).split("&")) {
            int e = kv.indexOf('=');
            if (e > 0 && kv.substring(0, e).equalsIgnoreCase(name)) return kv.substring(e + 1);
        }
        return "";
    }

    /** Resume prompt only for a real position: more than 30 s in and not within the last 3 % (that counts as watched). */
    static boolean askResume(long posMs, long durMs) { return posMs > 30_000 && (durMs <= 0 || posMs < durMs * 97 / 100); }

    public static void main(String[] a) {
        { // Glide: from rest never past the target, there after half a second whatever the frame rate; a new target keeps the speed
            for (float dt : new float[] {1 / 60f, 1 / 30f}) {
                float d = -400, v = 0;
                for (float t = 0; t < .5f; t += dt) { float[] n = Glide.step(d, v, dt); assert n[0] <= 0 && n[0] >= d - .01f : n[0]; d = n[0]; v = n[1]; }
                assert d > -4 : d;
            }
            float[] n = Glide.step(-300, 900, 1 / 60f);
            assert n[0] > -300 && n[1] > 900 : "speeds up further";
        }
        {
            List<String> l = java.util.Arrays.asList("ger", "eng", "eng", "jpn"), t = java.util.Arrays.asList(null, "Signs & Songs", "Full", "");
            List<Boolean> no = java.util.Arrays.asList(false, false, false, false), yes = java.util.Arrays.asList(true, true, true, false);
            assert echoSubtitle(l, no, yes, t, "en") == 2 && echoSubtitle(l, no, yes, t, "deu") == 0;
            assert echoSubtitle(l, no, yes, t, "jpn") == 0 : "picture subtitles do not count";
            assert echoSubtitle(l, yes, yes, t, "eng") == -1 && echoSubtitle(l, no, yes, t, null) == 0;
            long day = 86_400_000L, at = 1_798_000_000_000L; // 2026-12-23
            assert toggleScene(null, 9000).equals("9000") && toggleScene("9000", 2000).equals("2000,9000") && toggleScene("2000,9000", 10_000).equals("2000");
            assert toggleScene("2000", 2500).isEmpty() && scenes("").length == 0 && scenes("x,1").length == 0;
            assert recapDue(true, "2026-12-01T10:00:00.1234567Z", at) && !recapDue(false, "2026-12-01T10:00:00Z", at);
            assert !recapDue(true, "2026-12-20T10:00:00Z", at) && recapDue(true, "2026-12-20T10:00:00Z", at + 14 * day) && !recapDue(true, null, at) && !recapDue(true, "gestern, irgendwann", at);
        }
        assert useExo(false, false) && !useExo(true, false) && !useExo(false, true) && !useExo(true, true);
        assert exoFallback(true, false, false) && !exoFallback(false, false, false) && !exoFallback(true, true, false) && !exoFallback(true, false, true);
        assert fmt(0).equals("0:00") && fmt(65_000).equals("1:05") && fmt(3_600_000).equals("1:00:00") && fmt(-5).equals("0:00");
        assert fmt(3_725_000).equals("1:02:05") && remaining(550_000).equals("-9:10");
        TimeZone utc = TimeZone.getTimeZone("UTC");
        long noon = 12L * 3600_000; // 12:00 UTC on 1970-01-01
        assert endsAt(noon, 90 * 60_000L, 1f, utc).equals("13:30");
        assert endsAt(noon, 90 * 60_000L, 2f, utc).equals("12:45") : endsAt(noon, 90 * 60_000L, 2f, utc);
        assert endsAt(noon, 60 * 60_000L, .5f, utc).equals("14:00");
        assert endsAt(noon, -5, 1f, utc).equals("12:00");
        assert endsAt(23L * 3600_000 + 50 * 60_000L, 20 * 60_000L, 1f, utc).equals("00:10"); // past midnight

        long run = 1000 * TICKS_PER_MS * 100; // 100 s
        long[] ch = {0, 6 * run / 100, 22 * run / 100, 100 * run / 100};
        float[] fr = chapterFractions(ch, run);
        assert fr.length == 2 && Math.abs(fr[0] - .06f) < 1e-6 && Math.abs(fr[1] - .22f) < 1e-6;
        assert newChapter("Main", 0, "Ending", 900_000_000L) && !newChapter("Ending", 900_000_000L, "Ending", 950_000_000L) && !newChapter("Recap", 5, "Opening", 9);
        assert chapterFractions(null, run).length == 0 && chapterFractions(ch, 0).length == 0;
        assert chapterAt(ch, 0) == 0 && chapterAt(ch, 6 * run / 100) == 1 && chapterAt(ch, 6 * run / 100 - 1) == 0 && chapterAt(ch, 50 * run / 100) == 2;
        assert chapterAt(new long[0], 5) == -1;

        assert clampSeek(5000, -10_000, 60_000) == 0 && clampSeek(55_000, 10_000, 60_000) == 59_000 && clampSeek(1000, 10_000, 60_000) == 11_000;
        assert played(91_000, 100_000) && !played(90_000, 100_000) && !played(5, 0);
        assert nextCountdown(40_000, 30_000) == 0 && nextCountdown(30_000, 30_000) == 30 && nextCountdown(8_500, 30_000) == 9
                && nextCountdown(100, 30_000) == 1 && nextCountdown(0, 30_000) == 0 && nextCountdown(10_001, 10_000) == 0;
        assert nextWindow(2_700_000, -1, true) == 30_000 && nextWindow(2_700_000, 2_500_000, true) == 10_000 && nextWindow(2_700_000, 2_500_000, false) == 200_000;
        assert qualityHeights(1080, 0).length == 3 && qualityHeights(720, 1).length == 2 && qualityHeights(360, 0).length == 0;
        assert java.util.Arrays.equals(qualityHeights(720, 480), new int[] {480, 360}) && bitrateForHeight(480) == 1_500_000L; // 480p stays 480p at a 720p source
        assert java.util.Arrays.equals(qualityHeights(480, 720), new int[] {720, 360}); // set earlier, now a smaller title: still marked
        assert !pastCredits(100_000, 100_000) && !pastCredits(105_000, 100_000) && pastCredits(110_000, 100_000) && !pastCredits(5_000, -1);
        assert bitrateForHeight(720) == 4_000_000L && channels(6).equals("5.1") && channels(0).isEmpty();

        String srt = "﻿1\r\n00:00:01,000 --> 00:00:03,500\r\n<i>Hallo</i>\r\nWelt\r\n\r\n2\r\n01:00:00,250 --> 01:00:02,000\r\n{\\an8}Spät\r\n\r\n"
                + "garbage block\r\n\r\n3\r\n00:00:02,000 --> 00:00:05,000\r\nUeberlappend\r\n";
        assert parseSrt("1\n00:00:01,000 --> 00:00:02,000\nA\n\n2\n99999999999999999999:00:01,000 --> 00:00:02,000\nB\n").size() == 1; // overflow: skip the cue, keep the track
        List<Cue> c = parseSrt(srt);
        assert c.size() == 3 : c.size();
        assert c.get(0).start == 1000 && c.get(0).end == 3500 && c.get(0).text.equals("Hallo\nWelt");
        assert c.get(1).start == 2000 && c.get(2).start == 3_600_250 && c.get(2).text.equals("Spät");
        assert cueAt(c, 500) == -1 && cueAt(c, 1000) == 0 && cueAt(c, 2500) == 1 && cueAt(c, 3200) == 1 && cueAt(c, 3600) == 1 && cueAt(c, 4000) == 1;
        assert cueAt(c, 5000) == -1 && cueAt(c, 3_600_500) == 2 && cueAt(null, 1) == -1;
        List<Cue> v = parseSrt("WEBVTT\n\n00:01.500 --> 00:02.000\nKurz\n");
        assert v.size() == 1 && v.get(0).start == 1500 && v.get(0).text.equals("Kurz");
        assert langName("ger").equals("Deutsch") && langName("eng").equals("Englisch") && langName(null).equals("Unbekannt") && langName("xyz").equals("XYZ");
        assert trackChoice("ab-cd", -1, -1).toString().equals("{MediaSourceId=abcd, SubtitleStreamIndex=-1}") : "off must reach the server";
        assert trackChoice("ab", 1, 3).toString().equals("{MediaSourceId=ab, AudioStreamIndex=1, SubtitleStreamIndex=3}");
        checkTracks();
        assert ownTrack("2|ger", java.util.Arrays.asList(1, 2), java.util.Arrays.asList("ger", "ger")) == 1 : "the second of two German audio tracks";
        assert ownTrack("2|ger", java.util.Arrays.asList(1, 2), java.util.Arrays.asList("ger", "eng")) == -2 && ownTrack("", new ArrayList<>(), new ArrayList<>()) == -2 && ownTrack(null, null, null) == -2;
        assert burnt("/x?SubtitleStreamIndex=3&SubtitleMethod=Hls") == -1 && burnt(null) == -1;
        assert reportSub(-1) == -1 && reportSub(3) == 3 && reportSub(10_001) == -2;
        assert subFormat("hdmv_pgs_subtitle").equals("PGS") && subFormat("subrip").equals("SRT") && subFormat("").isEmpty();
        assert retryDelayMs(0) == 2000 && retryDelayMs(4) == 30_000 && retryDelayMs(5) == -1 && retryDelayMs(-1) == -1;
        assert earlyEnd(600_000, 3_600_000) && !earlyEnd(3_590_000, 3_600_000) && !earlyEnd(10_000, 60_000) && !earlyEnd(5, 0);
        assert !retryable("HTTP 401") && !retryable("x HTTP 404") && retryable("HTTP 500") && retryable(null) && retryable("timeout");
        assert videoReencoded("VideoCodecNotSupported,AudioCodecNotSupported") && videoReencoded("AudioCodecNotSupported%2CVideoRangeTypeNotSupported");
        assert !videoReencoded("AudioCodecNotSupported") && !videoReencoded("ContainerNotSupported,AudioChannelsNotSupported") && !videoReencoded("") && !videoReencoded(null);
        assert videoReencoded("SubtitleCodecNotSupported") && videoReencoded("ContainerBitrateExceedsLimit");
        assert capSize("http://s/v/master.m3u8?a=1", 1920, 1080).endsWith("?a=1&MaxWidth=1920&MaxHeight=1080");
        assert capSize("http://s/m?a=1&maxWidth=1280", 1920, 1080).endsWith("maxWidth=1280") && capSize("u?x", 0, 0).equals("u?x");
        assert capSize("u?x", 1080, 1920).endsWith("MaxWidth=1920&MaxHeight=1080"); // portrait numbers come out landscape
        List<Segment> sg = new ArrayList<>();
        sg.add(new Segment("Recap", 0, 40_000)); sg.add(new Segment("Intro", 60_000, 150_000)); sg.add(new Segment("Outro", 2_500_000, 2_640_000));
        sg.add(new Segment("Outro", 100_000, 110_000)); // an "outro" in the first half (bad data) is no credits start
        assert skippableAt(sg, 10_000) == 0 && skippableAt(sg, 45_000) == -1 && skippableAt(sg, 60_000) == 1 && skippableAt(sg, 149_500) == -1;
        assert skippableAt(sg, 2_550_000) == -1 && skippableAt(null, 5) == -1;
        assert columnWidth(300, 220, 400) == 300 && columnWidth(100, 220, 400) == 220 && columnWidth(900, 220, 400) == 400 && columnWidth(300, 220, 0) == 220;
        assert outroStart(sg, 2_700_000) == 2_500_000 && outroStart(new ArrayList<>(), 100) == -1;
        assert nextRemaining(2_400_000, 2_700_000, 2_500_000) == 110_000 && nextRemaining(2_400_000, 2_700_000, -1) == 300_000;
        assert nextCountdown(nextRemaining(2_505_000, 2_700_000, 2_500_000), 10_000) == 5; // 5 s into the credits: 5 s left on the card
        assert sameLang("ger", "de") && sameLang("deu", "ger") && !sameLang("eng", "ger") && !sameLang(null, "ger") && !sameLang("", "");
        List<String> ln = java.util.Arrays.asList("eng", "ger", "ger", "jpn");
        assert firstInLang(ln, "de") == 1 && firstInLang(ln, "fr") == -1 && firstInLang(ln, null) == -1;
        List<Boolean> fo = java.util.Arrays.asList(false, true, false, false), tx = java.util.Arrays.asList(true, true, false, true);
        assert pickSubtitle(ln, fo, tx, "always", "ger") == 2 : "the full German track beats the forced-only one";
        assert pickSubtitle(ln, fo, tx, "forced", "ger") == 1 && pickSubtitle(ln, fo, tx, "forced", "jpn") == 1 && pickSubtitle(ln, fo, tx, "off", "ger") == -1;
        assert pickSubtitle(ln, fo, tx, null, "ger") == -1 && pickSubtitle(ln, fo, tx, "always", "fra") == -1 && pickSubtitle(ln, fo, tx, "always", null) == 0;
        int[] tc = trickCell(0, 10_000, 250, 10, 10);
        assert tc[0] == 0 && tc[1] == 0 && tc[2] == 0;
        tc = trickCell(125_000, 10_000, 250, 10, 10); // thumbnail 12: sheet 0, column 2, row 1
        assert tc[0] == 0 && tc[1] == 2 && tc[2] == 1;
        tc = trickCell(1_005_000, 10_000, 250, 10, 10); // thumbnail 100: first cell of sheet 1
        assert tc[0] == 1 && tc[1] == 0 && tc[2] == 0;
        tc = trickCell(99_999_000, 10_000, 250, 10, 10); // past the end: last thumbnail 249 = sheet 2, cell 49
        assert tc[0] == 2 && tc[1] == 9 && tc[2] == 4;
        assert trickCell(5, 0, 10, 10, 10) == null && trickCell(5, 1000, 0, 10, 10) == null && trickCell(-5, 1000, 10, 3, 2)[0] == 0;
        assert trickIndex(19_999, 10_000, 250) == 1 && trickIndex(5, 0, 1) == -1;
        assert pickTrickWidth(new int[] {320, 480}, 300) == 320 && pickTrickWidth(new int[] {160, 320}, 400) == 320 && pickTrickWidth(new int[0], 320) == -1;
        assert seekStep(0) == 10_000 && seekStep(10) == 10_000 && seekStep(30) == 30_000 && seekStep(500) == 120_000 && seekStep(-1) == 10_000;
        assert scrubStep(500, 7_200_000) == 72_000 && scrubStep(0, 600_000) == 10_000 && scrubStep(40, 0) == 10_000;
        assert subSizeDp(1) == 22 && subSizeDp(-3) == 17 && subSizeDp(9) == 35 && SUB_SIZE_NAME[clampSubSize(3)].equals("XL");
        assert subBottomDp(0) == 44 && subBottomDp(-1) == 20 && subBottomDp(2) == 92 && subBottomDp(99) == 44 + 6 * 24;
        assert subColor(1) == SUB_YELLOW && subColor(0) == SUB_WHITE && subPosName(2).equals("+2") && subPosName(-1).equals("-1");
        assert sleepVolume(60_000) == 1f && sleepVolume(6_000) == .5f && sleepVolume(-1) == 0f;
        assert bitrate(0).isEmpty() && bitrate(850_000).equals("850 kbit/s") && bitrate(4_200_000).equals("4,2 Mbit/s");
        assert query("http://s/x.m3u8?VideoCodec=h264&videoBitrate=400", "VideoBitrate").equals("400") && query("u", "a").isEmpty();
        assert askResume(60_000, 3_600_000) && !askResume(20_000, 3_600_000) && !askResume(3_550_000, 3_600_000) && askResume(60_000, 0);
        assert lineStep(0, 0) == 500_000 && lineStep(1, 400_000) == 0 && lineStep(1, 2_000_000) == 1_000_000 && lineStep(2, 5_000_000) == 0 && lineStep(2, 60_000_000) == 3_000_000 && lineStep(3, 90_000_000) == 0;
        assert lineCap(0) == Long.MAX_VALUE && lineCap(100_000) == 500_000 && lineCap(10_000_000) == 7_000_000;
        assert aheadBytes(0) == 4L << 20 && aheadBytes(8_000_000) == 10_000_000 && aheadBytes(90_000_000) == 24L << 20;
        assert aheadTime(2_600_000, 2_700_000, -1) && !aheadTime(2_400_000, 2_700_000, -1) && aheadTime(2_400_000, 2_700_000, 2_500_000) && !aheadTime(5, 0, -1);
        assert spare(false, true, true, 26_000) && spare(false, true, false, 5_000) && !spare(false, true, true, 5_000); // enough time / memory full / still filling
        assert spare(true, true, true, 5_000) && !spare(true, true, true, 2_000) && !spare(true, false, false, 60_000); // stays / runs low / stalled
        assert bufferBytes(192L << 20) < 81 << 20 && bufferBytes(512L << 20) == 144_179_200;
        assert planFits(true, -1, -1, 1, null, 0, null, 0) && !planFits(true, 3, -1, 1, null, 0, null, 0) && planFits(false, -1, 1, 1, "ac3", 6, "ac3", 6);
        assert planFits(true, -1, 2, 1, "ac3", 2, "ac3", 6) && !planFits(true, -1, 2, 1, "dts", 6, "ac3", 6) && !planFits(false, -1, 2, 1, "ac3", 6, "ac3", 6);
        {
            Member fa = new Member("a", true, "2001-05-01T00:00:00Z"), fb = new Member("b", true, "2004-05-01T00:00:00Z"), fc = new Member("c", true, "2003-05-01T00:00:00Z"), fs = new Member("s", false, "2002-01-01T00:00:00Z"), fu = new Member("u", true, null);
            assert "c".equals(filmAfter(java.util.Arrays.asList(java.util.Arrays.asList(fa, fb, fc)), "a")) && filmAfter(java.util.Arrays.asList(java.util.Arrays.asList(fa, fb, fc)), "b") == null;
            assert "b".equals(filmAfter(java.util.Arrays.asList(java.util.Arrays.asList(fa, fb, fc), java.util.Arrays.asList(fb, fa)), "a")); // the smallest one
            assert filmAfter(java.util.Arrays.asList(java.util.Arrays.asList(fa, fs, fb)), "a") == null && filmAfter(java.util.Arrays.asList(java.util.Arrays.asList(fa, fu)), "a") == null; // mixed / undated
            assert "c".equals(filmAfter(java.util.Arrays.asList(java.util.Arrays.asList(fa, fs), java.util.Arrays.asList(fa, fb, fc)), "a")) && filmAfter(new ArrayList<>(), "a") == null;
            long now = 1_798_459_200_000L; // 2026-12-28 12:00 UTC
            List<int[]> have = java.util.Arrays.asList(new int[] {1, 0}, new int[] {5, 6});
            assert missing(1, 7, "2026-12-01T00:00:00.0000000Z", now, have) && !missing(1, 6, "2026-12-01T00:00:00Z", now, have) && !missing(1, 1, "2026-12-01T00:00:00Z", now, have);
            assert !missing(0, 7, "2026-12-01T00:00:00Z", now, have) && !missing(1, 7, null, now, have) && !missing(1, 7, "2027-01-01T00:00:00Z", now, have) && !missing(1, 7, "2026-12-28T00:00:00Z", now, have);
        }
        System.out.println("PlayerLogic OK");
    }
}
