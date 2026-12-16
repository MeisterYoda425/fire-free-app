package de.firefree.player;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Podcasts without Android: parses an RSS feed (title, picture, episodes with enclosure, date, duration, description) with a tiny tolerant
 * reader (no XML parser: feeds are often not well formed), durations, "Neu" / resume rules. Self-test in main.
 */
final class PodcastLogic {
    private PodcastLogic() {}

    static final long NEW_DAYS = 14, SKIP_MS = 30_000;
    static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, .8f};

    static final class Episode {
        String guid, title, url, desc = "";
        long date, durMs; // date: epoch ms (0 = unknown)
        /** Stable key for position / played flag: guid, else the enclosure address. */
        String key() { return guid != null && !guid.isEmpty() ? guid : url; }
    }

    static final class Feed {
        String title = "", image = "";
        final List<Episode> episodes = new ArrayList<>();
    }

    // ------------------------------------------------------------------ RSS
    static Feed parse(String xml) {
        Feed f = new Feed();
        if (xml == null) return f;
        int firstItem = indexOfTag(xml, "<item", 0);
        String head = firstItem < 0 ? xml : xml.substring(0, firstItem);
        f.title = text(head, "title");
        Matcher m = Pattern.compile("<itunes:image[^>]*?href\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(head);
        if (m.find()) f.image = unescape(m.group(1));
        else f.image = text(between(head, "<image", "</image>"), "url");
        for (int at = firstItem; at >= 0 && f.episodes.size() < 150; ) {
            int end = xml.indexOf("</item>", at);
            String it = xml.substring(at, end < 0 ? xml.length() : end);
            Episode e = new Episode();
            e.title = text(it, "title");
            e.guid = text(it, "guid");
            Matcher en = Pattern.compile("<enclosure\\b[^>]*>", Pattern.CASE_INSENSITIVE).matcher(it);
            if (en.find()) e.url = unescape(attr(en.group(), "url"));
            e.date = date(text(it, "pubDate"));
            e.durMs = duration(text(it, "itunes:duration")) * 1000L;
            String d = text(it, "description");
            if (d.isEmpty()) d = text(it, "itunes:summary");
            e.desc = strip(d);
            if (e.url != null && e.url.startsWith("http") && !e.title.isEmpty()) f.episodes.add(e);
            at = end < 0 ? -1 : indexOfTag(xml, "<item", end);
        }
        f.episodes.sort((a, b) -> Long.compare(b.date, a.date)); // newest first (stable: feeds without dates keep their order)
        return f;
    }

    /** Index of `<item` followed by a space, `>` or `/` (not `<itemfoo`), from `from`; -1 = none. */
    private static int indexOfTag(String s, String tag, int from) {
        for (int i = s.indexOf(tag, from); i >= 0; i = s.indexOf(tag, i + 1)) {
            int n = i + tag.length();
            if (n >= s.length() || " >/\r\n\t".indexOf(s.charAt(n)) >= 0) return i;
        }
        return -1;
    }

    private static String between(String s, String a, String b) {
        int i = s.indexOf(a);
        if (i < 0) return "";
        int j = s.indexOf(b, i);
        return j < 0 ? s.substring(i) : s.substring(i, j);
    }

    /** Text of the first <tag>...</tag> (CDATA and entities resolved, trimmed), "" when absent. */
    static String text(String s, String tag) {
        Matcher m = Pattern.compile("<" + Pattern.quote(tag) + "(?:\\s[^>]*)?>(.*?)</" + Pattern.quote(tag) + ">", Pattern.DOTALL).matcher(s);
        if (!m.find()) return "";
        String v = m.group(1).trim();
        if (v.startsWith("<![CDATA[")) { int e = v.lastIndexOf("]]>"); return v.substring(9, e < 0 ? v.length() : e).trim(); }
        return unescape(v);
    }

    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile("\\b" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", Pattern.CASE_INSENSITIVE).matcher(tag);
        if (!m.find()) return "";
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
                .replace("&nbsp;", " ").replace("&amp;", "&");
    }

    /** Description without HTML tags and with collapsed blanks. */
    static String strip(String s) { return unescape(s.replaceAll("(?s)<[^>]*>", " ")).replaceAll("\\s+", " ").trim(); }

    /** "3600", "45:10" or "1:02:03" -> seconds; 0 when unreadable. */
    static long duration(String s) {
        if (s == null || s.trim().isEmpty()) return 0;
        long t = 0;
        try {
            for (String p : s.trim().split(":")) t = t * 60 + (long) Double.parseDouble(p.trim());
        } catch (NumberFormatException e) { return 0; }
        return t;
    }

    private static final String[] DATES = {"EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "dd MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss Z"};

    /** RFC 822 date of an RSS item -> epoch ms, 0 when unreadable. */
    static long date(String s) {
        if (s == null || s.isEmpty()) return 0;
        for (String p : DATES) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(p, Locale.ENGLISH);
                f.setTimeZone(TimeZone.getTimeZone("UTC"));
                return f.parse(s.trim()).getTime();
            } catch (Exception ignored) {}
        }
        return 0;
    }

    // ------------------------------------------------------------------ rules
    /** "Neu": not heard, not started and published within NEW_DAYS (an undated episode is not new). */
    static boolean isNew(Episode e, long posMs, boolean played, long now) {
        return !played && posMs <= 0 && e.date > 0 && now - e.date <= NEW_DAYS * 86_400_000L;
    }

    /** Position to resume at: back to 0 for a finished one or when the rest is under 30 s; 5 s are repeated. */
    static long resumeAt(long posMs, long durMs, boolean played) {
        if (played || posMs < 10_000) return 0;
        if (durMs > posMs && durMs - posMs < SKIP_MS) return 0; // a length shorter than the position is a wrong RSS value: ignore it
        return posMs - 5_000;
    }

    /** Heard to the end (or within the last 30 s): flagged as played. */
    static boolean finished(long posMs, long durMs) { return durMs > 0 && posMs <= durMs && durMs - posMs < SKIP_MS; }

    static float nextSpeed(float cur) {
        for (int i = 0; i < SPEEDS.length; i++) if (Math.abs(SPEEDS[i] - cur) < .01f) return SPEEDS[(i + 1) % SPEEDS.length];
        return 1f;
    }

    static String speedLabel(float s) { return (s == Math.floor(s) ? String.valueOf((int) s) : String.valueOf(s)).replace('.', ',') + "x"; }

    /** "45 Min." or "1 Std. 05 Min."; "" when unknown. */
    static String lengthLabel(long durMs) {
        long min = Math.round(durMs / 60_000.0);
        if (durMs <= 0) return "";
        return min >= 60 ? (min / 60) + " Std. " + String.format(Locale.ROOT, "%02d", min % 60) + " Min." : Math.max(1, min) + " Min.";
    }

    /** "12.03.2026" */
    static String dateLabel(long ms) {
        if (ms <= 0) return "";
        SimpleDateFormat f = new SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY);
        return f.format(new java.util.Date(ms));
    }

    // ------------------------------------------------------------------ self-test
    public static void main(String[] a) {
        String xml = "<?xml version=\"1.0\"?><rss><channel><title>Mein &amp; Podcast</title><itunes:image href=\"http://x/i.jpg\"/>"
                + "<item><title><![CDATA[Folge 1]]></title><guid>g1</guid><pubDate>Mon, 01 Jan 2024 10:00:00 +0000</pubDate>"
                + "<enclosure url=\"http://x/1.mp3?a=1&amp;b=2\" length=\"1\" type=\"audio/mpeg\"/><itunes:duration>1:02:03</itunes:duration>"
                + "<description><![CDATA[<p>Hallo <b>Welt</b></p>]]></description></item>"
                + "<item><title>Folge 2</title><pubDate>Tue, 02 Jan 2024 10:00:00 GMT</pubDate><enclosure url='http://x/2.mp3'/>"
                + "<itunes:duration>45:10</itunes:duration></item>"
                + "<item><title>Ohne Audio</title></item></channel></rss>";
        Feed f = parse(xml);
        assert f.title.equals("Mein & Podcast") : f.title;
        assert f.image.equals("http://x/i.jpg");
        assert f.episodes.size() == 2 : f.episodes.size();
        assert f.episodes.get(0).title.equals("Folge 2") : "newest first";
        Episode e1 = f.episodes.get(1);
        assert e1.title.equals("Folge 1") && e1.url.equals("http://x/1.mp3?a=1&b=2") : e1.url;
        assert e1.durMs == 3723_000L && e1.desc.equals("Hallo Welt") : e1.desc;
        assert e1.key().equals("g1") && f.episodes.get(0).key().equals("http://x/2.mp3");
        assert duration("90") == 90 && duration("45:10") == 2710 && duration("x") == 0 && duration("") == 0;
        assert date("Mon, 01 Jan 2024 10:00:00 +0000") == 1704103200000L : date("Mon, 01 Jan 2024 10:00:00 +0000");
        assert date("Mon, 01 Jan 2024 10:00:00 GMT") == 1704103200000L && date("quatsch") == 0;
        long now = 1704103200000L + 86_400_000L;
        assert isNew(e1, 0, false, now) && !isNew(e1, 5000, false, now) && !isNew(e1, 0, true, now) && !isNew(e1, 0, false, now + 30 * 86_400_000L);
        assert resumeAt(0, 100_000, false) == 0 && resumeAt(60_000, 600_000, false) == 55_000 && resumeAt(590_000, 600_000, false) == 0 && resumeAt(60_000, 600_000, true) == 0;
        assert finished(580_000, 600_000) && !finished(100_000, 600_000) && !finished(100_000, 0);
        assert resumeAt(31 * 60_000L, 30 * 60_000L, false) == 31 * 60_000L - 5_000 && !finished(31 * 60_000L, 30 * 60_000L); // RSS length shorter than the real file
        assert nextSpeed(1f) == 1.25f && nextSpeed(.8f) == 1f && nextSpeed(3f) == 1f;
        assert speedLabel(1.25f).equals("1,25x") && speedLabel(2f).equals("2x");
        assert lengthLabel(45 * 60_000L).equals("45 Min.") && lengthLabel(65 * 60_000L).equals("1 Std. 05 Min.") && lengthLabel(0).isEmpty();
        assert parse(null).episodes.isEmpty() && parse("kein xml").episodes.isEmpty();
    }
}
