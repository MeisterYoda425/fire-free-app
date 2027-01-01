package de.firefree.player;

/**
 * Media ids of the Android Auto browse tree (pure logic, self-tested).
 * A list id is "pl:<id>", "al:<id>", "ar:<id>", "pod:<n>", or one of "liked", "books", "radio", "dl" (on the phone).
 * Playable ids: "t:<index>:<listId>" (a track of a list: plays the whole list from there), "all:<listId>", "shuf:<listId>",
 * "s:<itemId>" (one song, e.g. a search hit), "book:<id>", "mix:<n>", "dj", "last".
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

    /** What was asked for. type: Playlist, MusicAlbum, MusicArtist, Audio, Radio, Podcast, AudioBook, genre, liked, dj, any (just music) or null = find out. */
    static final class Ask {
        final String whole, title, artist, type; // whole: the phrase without "spiel … auf Fire Free"; artist: null if none was named
        String raw = ""; // as it came: "Start Me Up" and "Band on the Run" are songs, not commands
        Ask(String whole, String title, String artist, String type) { this.whole = whole; this.title = title; this.artist = artist; this.type = type; }
        @Override public String toString() { return type + "/" + title + "/" + artist; }
    }

    private static final java.util.regex.Pattern LEAD = java.util.regex.Pattern.compile("(?i)^(?:ok(?:ay)? google |hey google )?(?:bitte )?(?:spiele?|abspielen|play|höre?|starte?|mach)(?: mir| mal| bitte)*(?: |$)"),
            TAIL = java.util.regex.Pattern.compile("(?i)(?:^| )(?:auf|in|on|mit|with|bei|über) (?:fire ?free|feier ?free|fire ?fri)(?: player)?$| bitte$| (?:ab|an)$"),
            ANY = java.util.regex.Pattern.compile("(?i)(?:(?:etwas|meine|irgendeine|ein bisschen|some|zufällige) )?(?:musik|music|lieder|songs|etwas|irgendwas|was|zufall)"),
            LIKED = java.util.regex.Pattern.compile("(?i)(?:(?:die|meine|my) )?(?:lieblingslieder|lieblingssongs|lieblingsmusik|favoriten|liked songs)"),
            DJ = java.util.regex.Pattern.compile("(?i)(?:(?:den|der|meinen) )?(?:dj|d ?j|diejay|deejay)"),
            BY = java.util.regex.Pattern.compile("(?i)(?:(?:die|ein paar|etwas|alles|alle|some) )?(?:lieder|songs|musik|music|titel|alles|etwas|was) (?:von|by|from) (.+)"),
            KIND = java.util.regex.Pattern.compile("(?i)(?:(?:die|der|das|den|dem|mein|meine|meinen|ein|eine|einen|the|my) )?(playlist|wiedergabeliste|album|lied|song|titel|künstlerin|künstler|sängerin|sänger|band|gruppe|hörbuch|hörspiel|podcast|sender|radiosender|genre) (?:von |mit |by |namens )?(.+)"),
            KIND_LAST = java.util.regex.Pattern.compile("(?i)(?:(?:die|das|meine|mein|the|my) )?(.+) (playlist|album|podcast|hörbuch)"),
            SPLIT = java.util.regex.Pattern.compile("(?i)(.+) (?:von|by) (.+)");

    private static String type(String word) {
        switch (word.toLowerCase(java.util.Locale.ROOT)) {
            case "playlist": case "wiedergabeliste": return "Playlist";
            case "album": return "MusicAlbum";
            case "lied": case "song": case "titel": return "Audio";
            case "hörbuch": case "hörspiel": return "AudioBook";
            case "podcast": return "Podcast";
            case "sender": case "radiosender": return "Radio";
            case "genre": return "genre";
            default: return "MusicArtist";
        }
    }

    private static boolean has(String s) { return s != null && !s.trim().isEmpty(); }

    /**
     * Spoken or typed phrase plus the fields the Assistant fills in (any may be null). `focus` is its content type ("…/artist"): with it the
     * fields are its own reading of the phrase and win over ours.
     */
    static Ask ask(String q, String focus, String title, String playlist, String album, String artist, String genre) {
        Ask a = read(q, focus, title, playlist, album, artist, genre);
        if (q != null) a.raw = q.trim();
        return a;
    }

    private static Ask read(String q, String focus, String title, String playlist, String album, String artist, String genre) {
        String s = q == null ? "" : q.trim().replaceAll("\\s+", " ");
        s = LEAD.matcher(s).replaceFirst("");
        for (String was = null; !s.equals(was); ) { was = s; s = TAIL.matcher(s).replaceFirst("").trim(); }
        if (DJ.matcher(s).matches()) return new Ask(s, s, null, "dj");
        if (LIKED.matcher(s).matches()) return new Ask(s, s, null, "liked");
        if (ANY.matcher(s).matches()) return new Ask("", "", null, "any");
        String f = focus == null ? "" : focus.substring(focus.lastIndexOf('/') + 1), who = has(artist) ? artist.trim() : null;
        if (f.equals("genre") && has(genre)) return new Ask(s, genre.trim(), null, "genre");
        if (f.equals("playlist") && has(playlist)) return new Ask(has(s) ? s : playlist, playlist.trim(), null, "Playlist");
        if (has(title)) return new Ask(has(s) ? s : title.trim(), title.trim(), who, "Audio");
        if (f.equals("album") && has(album) || !has(s) && has(album)) return new Ask(has(s) ? s : album.trim(), album.trim(), who, "MusicAlbum");
        if (f.equals("artist") && who != null || !has(s) && who != null) return new Ask(has(s) ? s : who, who, null, "MusicArtist");
        if (!has(s)) return has(playlist) ? new Ask(playlist, playlist.trim(), null, "Playlist") : has(genre) ? new Ask(genre, genre.trim(), null, "genre") : new Ask("", "", null, "any");
        java.util.regex.Matcher m = BY.matcher(s);
        if (m.matches()) return new Ask(s, m.group(1).trim(), null, "MusicArtist");
        String t = s, type = null;
        if ((m = KIND.matcher(s)).matches()) { type = type(m.group(1)); t = m.group(2).trim(); }
        else if ((m = KIND_LAST.matcher(s)).matches()) { type = type(m.group(2)); t = m.group(1).trim(); }
        if ((type == null || type.equals("Audio") || type.equals("MusicAlbum")) && (m = SPLIT.matcher(t)).matches()) return new Ask(s, m.group(1).trim(), m.group(2).trim(), type);
        return new Ask(s, t, null, type);
    }

    public static void main(String[] a) {
        String[][] said = {
                {"Spiele Heartless von Kanye West auf Fire Free", "null/Heartless/Kanye West"}, {"play heartless by kanye west", "null/heartless/kanye west"},
                {"SSIO", "null/SSIO/null"}, {"Hör Daft Punk", "null/Daft Punk/null"}, {"Spiel mir bitte das Lied Halo von Beyoncé", "Audio/Halo/Beyoncé"},
                {"spiel das Album Thriller von Michael Jackson auf Fire Free", "MusicAlbum/Thriller/Michael Jackson"}, {"Spiele Musik von Falco", "MusicArtist/Falco/null"},
                {"spiele Lieder von den Ärzten ab", "MusicArtist/den Ärzten/null"}, {"spiel meine Playlist Autofahrt", "Playlist/Autofahrt/null"}, {"spiel meine Party Playlist", "Playlist/Party/null"},
                {"spiel den Sender Radio Bob", "Radio/Radio Bob/null"}, {"Radio Ga Ga", "null/Radio Ga Ga/null"}, {"Hörbuch Der Hobbit", "AudioBook/Der Hobbit/null"},
                {"spiel meine Lieblingslieder", "liked/meine Lieblingslieder/null"}, {"starte den DJ", "dj/den DJ/null"}, {"Spiele Musik auf Fire Free", "any//null"}, {"spiel etwas", "any//null"},
                {"", "any//null"}, {null, "any//null"}, {"auf Fire Free", "any//null"}, {"Spiel", "any//null"}, {"Spieluhr", "null/Spieluhr/null"}, {"Songs of Innocence", "null/Songs of Innocence/null"}};
        for (String[] t : said) assert ask(t[0], null, null, null, null, null, null).toString().equals(t[1]) : t[0] + " -> " + ask(t[0], null, null, null, null, null, null);
        String c = "vnd.android.cursor.item/"; // the Assistant's own reading; it drops "von" from the text
        assert ask("bad michael jackson", c + "audio", "Bad", null, null, "Michael Jackson", null).toString().equals("Audio/Bad/Michael Jackson");
        assert ask("thriller michael jackson", c + "album", null, null, "Thriller", "Michael Jackson", null).toString().equals("MusicAlbum/Thriller/Michael Jackson");
        assert ask("queen", c + "artist", null, null, null, "Queen", null).toString().equals("MusicArtist/Queen/null") && ask("jazz", c + "genre", null, null, null, null, "Jazz").toString().equals("genre/Jazz/null");
        assert ask("", null, null, null, null, "Queen", null).toString().equals("MusicArtist/Queen/null") && ask("", null, null, "Autofahrt", null, null, null).toString().equals("Playlist/Autofahrt/null");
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
        assert parse("t:4:dl").list.equals("dl") && parse("dl").kind.equals("other") && parse(null).kind.equals("other") && parse("mix:z").kind.equals("other");
        assert listKind("liked").equals("liked") && listArg("liked").isEmpty();
        System.out.println("AutoIds OK");
    }
}
