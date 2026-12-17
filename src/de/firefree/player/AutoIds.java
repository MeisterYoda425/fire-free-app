package de.firefree.player;

/**
 * Media ids of the Android Auto browse tree (pure logic, self-tested).
 * A list id is "pl:<id>", "al:<id>", "ar:<id>", "pod:<n>", or one of "liked", "books", "radio".
 * Playable ids: "t:<index>:<listId>" (a track of a list: plays the whole list from there), "all:<listId>", "shuf:<listId>",
 * "s:<itemId>" (one song, e.g. a search hit), "book:<id>", "mix:<n>", "dl", "dl:shuf", "last".
 */
final class AutoIds {
    private AutoIds() {}

    static final int CAP = 200; // most children of one list shown to the car

    static final class P {
        final String kind, list; final int idx; // kind: t, all, shuf, s, book, mix, other
        P(String kind, String list, int idx) { this.kind = kind; this.list = list; this.idx = idx; }
    }

    static String track(int idx, String list) { return "t:" + idx + ":" + list; }
    static String all(String list) { return "all:" + list; }
    static String shuf(String list) { return "shuf:" + list; }

    /** Kind of a list id ("pl", "liked", ...), arg after the first colon ("" if none). */
    static String listKind(String list) { int i = list.indexOf(':'); return i < 0 ? list : list.substring(0, i); }
    static String listArg(String list) { int i = list.indexOf(':'); return i < 0 ? "" : list.substring(i + 1); }

    static P parse(String id) {
        if (id == null) return new P("other", "", 0);
        try {
            if (id.startsWith("t:")) {
                int j = id.indexOf(':', 2);
                int idx = Integer.parseInt(id.substring(2, j));
                String list = id.substring(j + 1);
                if (idx >= 0 && !list.isEmpty()) return new P("t", list, idx);
            } else if (id.startsWith("all:") && id.length() > 4) return new P("all", id.substring(4), 0);
            else if (id.startsWith("shuf:") && id.length() > 5) return new P("shuf", id.substring(5), 0);
            else if (id.startsWith("s:") && id.length() > 2) return new P("s", id.substring(2), 0);
            else if (id.startsWith("book:") && id.length() > 5) return new P("book", id.substring(5), 0);
            else if (id.startsWith("mix:")) return new P("mix", "", Integer.parseInt(id.substring(4)));
        } catch (RuntimeException ignored) { /* falls through: not ours */ }
        return new P("other", id, 0);
    }

    /** Voice search: the spoken text, else the structured fields the Assistant fills in ("unstructured" focus leaves the text empty). */
    static String voice(String q, String title, String playlist, String album, String artist) {
        if (q != null && !q.trim().isEmpty()) return q.trim();
        for (String s : new String[] {title, playlist, album, artist}) if (s != null && !s.trim().isEmpty()) return s.trim();
        return "";
    }

    /** Spoken phrase → {title or whole query, artist or null}: drops "spiel(e) …" / "… auf Fire Free", splits "X von Y" / "X by Y". */
    static String[] spoken(String q) {
        String s = q == null ? "" : q.trim().replaceAll("\\s+", " ");
        s = s.replaceFirst("(?i)^(bitte )?(spiel(e)?( mir)?|abspielen|play|hör(e)?|höre mir|starte?)( bitte)? ", "");
        s = s.replaceFirst("(?i) (auf|in|on|mit|with) fire ?free( player)?$", "").trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)^(.+?) (?:von|by|-) (.+)$").matcher(s);
        if (m.matches()) return new String[] {m.group(1).trim(), m.group(2).trim()};
        return new String[] {s, null};
    }

    public static void main(String[] a) {
        assert java.util.Arrays.equals(spoken("Spiele Heartless von Kanye West auf Fire Free"), new String[] {"Heartless", "Kanye West"});
        assert java.util.Arrays.equals(spoken("play heartless by kanye west"), new String[] {"heartless", "kanye west"});
        assert java.util.Arrays.equals(spoken("SSIO"), new String[] {"SSIO", null}) && spoken(null)[0].isEmpty();
        assert java.util.Arrays.equals(spoken("Hör Daft Punk"), new String[] {"Daft Punk", null});
        assert voice(" x ", "t", null, null, null).equals("x") && voice("", null, "", "alb", "art").equals("alb");
        assert voice(null, null, null, null, null).isEmpty() && voice("", "t", "p", null, null).equals("t");
        assert track(12, "pl:abc").equals("t:12:pl:abc");
        P p = parse("t:12:pl:abc");
        assert p.kind.equals("t") && p.idx == 12 && p.list.equals("pl:abc");
        p = parse("t:0:liked");
        assert p.kind.equals("t") && p.idx == 0 && p.list.equals("liked");
        p = parse("t:3:pod:2");
        assert p.list.equals("pod:2") && listKind(p.list).equals("pod") && listArg(p.list).equals("2");
        assert parse(all("al:x")).kind.equals("all") && parse(all("al:x")).list.equals("al:x");
        assert parse(shuf("ar:y")).kind.equals("shuf") && parse(shuf("ar:y")).list.equals("ar:y");
        assert parse("s:77").list.equals("77") && parse("book:9").list.equals("9") && parse("mix:3").idx == 3;
        assert parse("t:x:pl:1").kind.equals("other") && parse("t:5:").kind.equals("other") && parse("t:-1:liked").kind.equals("other");
        assert parse("dl").kind.equals("other") && parse(null).kind.equals("other") && parse("mix:z").kind.equals("other");
        assert listKind("liked").equals("liked") && listArg("liked").isEmpty();
        System.out.println("AutoIds OK");
    }
}
