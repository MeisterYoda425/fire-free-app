package de.firefree.player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Internet radio without Android: parses radio-browser.info station lists, turns the favourites list into a JSON string for the
 * preferences and back (same format), removes duplicates. Own tiny JSON reader, because org.json only exists on the device and the
 * self-test runs on the plain JVM.
 */
final class RadioLogic {
    private RadioLogic() {}

    static final class Station {
        final String uuid, name, resolved, raw, favicon, country, tags, codec;
        final int bitrate;

        Station(String uuid, String name, String resolved, String raw, String favicon, String country, String tags, String codec, int bitrate) {
            this.uuid = uuid; this.name = name; this.resolved = resolved; this.raw = raw; this.favicon = favicon;
            this.country = country; this.tags = tags; this.codec = codec; this.bitrate = bitrate;
        }

        /** The stream to try first: url_resolved, else url. */
        String playUrl() { return !resolved.isEmpty() ? resolved : raw; }

        /** The second try when the first one fails (empty when there is none). */
        String altUrl() { return !resolved.isEmpty() && !raw.isEmpty() && !raw.equals(resolved) ? raw : ""; }

        /** Identity for de-duplication and favourites: the uuid, else the stream address. */
        String key() { return !uuid.isEmpty() ? uuid : playUrl(); }

        /** "Pop, Rock · MP3 128 kbit/s" */
        String sub() {
            List<String> t = new ArrayList<>();
            for (String s : tags.split(",")) { s = s.trim(); if (!s.isEmpty() && t.size() < 2) t.add(cap(s)); }
            StringBuilder b = new StringBuilder(String.join(", ", t));
            String q = (codec.isEmpty() ? "" : codec) + (bitrate > 0 ? (codec.isEmpty() ? "" : " ") + bitrate + " kbit/s" : "");
            if (!q.isEmpty()) b.append(b.length() > 0 ? " · " : "").append(q);
            return b.toString();
        }
    }

    private static String cap(String s) { return Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    // ------------------------------------------------------------------ stations <-> JSON
    /** radio-browser list (or our own favourites string) -> stations; unusable entries (no name, no http address) are dropped, duplicates removed. */
    static List<Station> parse(String json) {
        List<Station> out = new ArrayList<>();
        try {
            Object root = new Reader(json).value();
            if (root instanceof List) {
                for (Object o : (List<?>) root) {
                    if (!(o instanceof Map)) continue;
                    Map<?, ?> m = (Map<?, ?>) o;
                    String name = str(m, "name").trim(), res = str(m, "url_resolved").trim(), raw = str(m, "url").trim();
                    boolean ok = res.startsWith("http") || raw.startsWith("http");
                    if (name.isEmpty() || !ok) continue;
                    if (!res.startsWith("http")) res = "";
                    if (!raw.startsWith("http")) raw = "";
                    int br = 0;
                    try { br = (int) Double.parseDouble(str(m, "bitrate")); } catch (NumberFormatException ignored) {}
                    out.add(new Station(str(m, "stationuuid").trim(), name, res, raw, str(m, "favicon").trim(), str(m, "country").trim(),
                            str(m, "tags").trim(), str(m, "codec").trim(), br));
                }
            }
        } catch (RuntimeException e) {
            return new ArrayList<>();
        }
        return dedupe(out);
    }

    private static String str(Map<?, ?> m, String k) { Object v = m.get(k); return v == null ? "" : v.toString(); }

    /** First occurrence of every station wins (by stationuuid, else by stream address). */
    static List<Station> dedupe(List<Station> in) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<Station> out = new ArrayList<>();
        for (Station s : in) if (seen.add(s.key())) out.add(s);
        return out;
    }

    /** Favourites -> JSON string for the preferences (read back with parse). */
    static String toJson(List<Station> l) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) {
            Station s = l.get(i);
            if (i > 0) b.append(',');
            b.append('{');
            kv(b, "stationuuid", s.uuid).append(',');
            kv(b, "name", s.name).append(',');
            kv(b, "url_resolved", s.resolved).append(',');
            kv(b, "url", s.raw).append(',');
            kv(b, "favicon", s.favicon).append(',');
            kv(b, "country", s.country).append(',');
            kv(b, "tags", s.tags).append(',');
            kv(b, "codec", s.codec).append(",\"bitrate\":").append(s.bitrate).append('}');
        }
        return b.append(']').toString();
    }

    private static StringBuilder kv(StringBuilder b, String k, String v) {
        b.append('"').append(k).append("\":\"");
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"');
    }

    /** Adds the station at the top, or removes it when it is already a favourite. */
    static List<Station> toggle(List<Station> favs, Station s) {
        List<Station> out = new ArrayList<>();
        boolean had = false;
        for (Station f : favs) { if (f.key().equals(s.key())) had = true; else out.add(f); }
        if (!had) out.add(0, s);
        return out;
    }

    static boolean has(List<Station> favs, Station s) {
        for (Station f : favs) if (f.key().equals(s.key())) return true;
        return false;
    }

    // ------------------------------------------------------------------ minimal JSON reader (objects, arrays, strings, numbers as text, literals)
    private static final class Reader {
        private final String s;
        private int i;

        Reader(String s) { this.s = s == null ? "" : s; }

        private void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

        Object value() {
            ws();
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    ws();
                    String k = string();
                    ws();
                    expect(':');
                    m.put(k, value());
                    ws();
                    if (s.charAt(i) == ',') { i++; continue; }
                    expect('}');
                    return m;
                }
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                ws();
                if (s.charAt(i) == ']') { i++; return l; }
                while (true) {
                    l.add(value());
                    ws();
                    if (s.charAt(i) == ',') { i++; continue; }
                    expect(']');
                    return l;
                }
            }
            if (c == '"') return string();
            int from = i;
            while (i < s.length() && ",}] \t\r\n".indexOf(s.charAt(i)) < 0) i++;
            String lit = s.substring(from, i);
            return lit.equals("null") ? null : lit;
        }

        private void expect(char c) { if (s.charAt(i) != c) throw new IllegalStateException("json: " + c + " at " + i); i++; }

        private String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': b.append('\n'); break;
                    case 't': b.append('\t'); break;
                    case 'r': b.append('\r'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                    default: b.append(e); // " \ /
                }
            }
        }
    }

    // ------------------------------------------------------------------ self-test (java -ea)
    public static void main(String[] args) {
        String json = "[{\"stationuuid\":\"a1\",\"name\":\" Radio \\\"Eins\\\" \",\"url\":\"http://x/y.pls\",\"url_resolved\":\"https://x/stream\",\"favicon\":\"https://x/f.png\","
                + "\"country\":\"Germany\",\"tags\":\"pop,rock,hits\",\"codec\":\"MP3\",\"bitrate\":128,\"votes\":3,\"ok\":true,\"geo\":null},"
                + "{\"stationuuid\":\"a1\",\"name\":\"Doppelt\",\"url_resolved\":\"https://x/dup\"},"
                + "{\"stationuuid\":\"b2\",\"name\":\"Nur url\",\"url\":\"http://y/s\",\"url_resolved\":\"\",\"bitrate\":0,\"tags\":\"\",\"codec\":\"\"},"
                + "{\"stationuuid\":\"c3\",\"name\":\"\",\"url_resolved\":\"https://z\"},"
                + "{\"stationuuid\":\"d4\",\"name\":\"Kaputt\",\"url_resolved\":\"ftp://z\"}]";
        List<Station> l = parse(json);
        assert l.size() == 2 : l.size();
        Station a = l.get(0), b = l.get(1);
        assert a.name.equals("Radio \"Eins\"") && a.playUrl().equals("https://x/stream") && a.altUrl().equals("http://x/y.pls");
        assert a.bitrate == 128 && a.sub().equals("Pop, Rock · MP3 128 kbit/s") : a.sub();
        assert b.playUrl().equals("http://y/s") && b.altUrl().isEmpty() && b.sub().isEmpty() : b.sub();
        String back = toJson(l);
        List<Station> l2 = parse(back);
        assert l2.size() == 2 && l2.get(0).name.equals(a.name) && l2.get(0).favicon.equals(a.favicon) && l2.get(1).key().equals("b2");
        assert toJson(l2).equals(back);
        List<Station> f = toggle(new ArrayList<>(), a);
        assert f.size() == 1 && has(f, a) && !has(f, b);
        f = toggle(toggle(f, b), a);
        assert f.size() == 1 && f.get(0).key().equals("b2");
        assert dedupe(java.util.Arrays.asList(a, a, b)).size() == 2;
        assert parse("").isEmpty() && parse("{}").isEmpty() && parse("[{\"name\":").isEmpty() && parse(null).isEmpty();
        assert parse("[\"\\u00e4\\n\"]").isEmpty(); // a list of strings is no station list
        Station u = parse("[{\"stationuuid\":\"u\",\"name\":\"\\u00dcber\\\\Weg\",\"url\":\"http://u\"}]").get(0);
        assert u.name.equals("Über\\Weg") && parse(toJson(java.util.Collections.singletonList(u))).get(0).name.equals(u.name);
        System.out.println("RadioLogic OK");
    }
}
