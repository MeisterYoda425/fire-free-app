package de.firefree.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns one spoken German sentence into a small command, or null when unsure. A command has to match
 * the whole sentence (never a part of it), so negations, double commands and delete / logout / server
 * phrases fall through to null. On the TV the words come from the launcher (SayActivity).
 * Self-test: `java -ea de.firefree.player.VoiceLogic`.
 */
final class VoiceLogic {
    private VoiceLogic() {}

    /** Where the user is right now. */
    enum Where { VIDEO, MUSIK, SEITE }

    enum Kind {
        SUB_ON, SUB_OFF, SUB_NEXT, SUB_LANG, SUB_TRANSLATE, AUDIO_NEXT, AUDIO_LANG,
        LYRICS_SHOW, LYRICS_HIDE, LYRICS_TRANSLATE, LYRICS_ORIGINAL, LINE_REPEAT,
        PAUSE, RESUME, NEXT, PREV, RESTART, SEEK_BY, SEEK_TO, SPEED_SET, SPEED_UP, SPEED_DOWN,
        SKIP_INTRO, SKIP_CREDITS, SHUFFLE_ON, SHUFFLE_OFF, REPEAT_ON, REPEAT_OFF, VOL_UP, VOL_DOWN,
        FAVORITE, SAVE_SCENE, SLEEP_IN, SLEEP_END, SLEEP_OFF,
        OPEN, PLAY, SEARCH, NEXT_EPISODE_OF, DJ_WISH, ASK
    }

    static final class Cmd {
        final Kind kind;
        String text;    // title, series, wish or question as spoken; OPEN: the key MainActivity.goTo takes
        String lang;    // two-letter code, understood by PlayerLogic.langName
        int sec;        // SEEK_BY (signed), SEEK_TO, SLEEP_IN
        float speed;    // SPEED_SET

        Cmd(Kind kind) { this.kind = kind; }

        @Override public String toString() {
            return kind + (text == null ? "" : " " + text) + (lang == null ? "" : " " + lang)
                    + (sec == 0 ? "" : " " + sec) + (speed == 0 ? "" : " x" + speed);
        }
    }

    // ------------------------------------------------------------------ from the voice key

    static final String LAUNCHER = "de.firefree.launcher";

    /** The words to act on: "" = none, only to the front; null = not from the launcher, or too long. */
    static String words(String creator, String text) {
        if (!LAUNCHER.equals(creator)) return null;
        String t = text == null ? "" : text.trim();
        return t.length() > 200 ? null : t;
    }

    /**
     * Whether the voice key stopped the film: another app paused it at `cutAt` (0 = it stood before), and since it came back to the
     * front (`seen`, 0 = not yet) only moments have passed: the launcher closes Amazon's page first and sends the words after that.
     */
    static boolean goOn(long now, long cutAt, long seen) {
        return cutAt > 0 && now - cutAt < 40_000 && (seen == 0 || now - seen < 3000);
    }

    /** What happens with a sentence: DO the command, SEARCH / WISH with a text, HINT = nothing but a short note. */
    enum Way { DO, SEARCH, WISH, HINT }

    static Way way(Cmd c, Where where, boolean dj) {
        if (c == null) return where == Where.VIDEO ? Way.HINT : dj ? Way.WISH : Way.SEARCH;
        switch (c.kind) {
            case OPEN: return where == Where.VIDEO ? Way.HINT : Way.DO; // a film is never left because of a sentence
            case PLAY: case NEXT_EPISODE_OF: return where == Where.VIDEO ? Way.HINT : dj ? Way.WISH : Way.SEARCH; // found, not started: the name may be misheard
            case SEARCH: return where == Where.VIDEO ? Way.HINT : Way.SEARCH;
            case DJ_WISH: return where == Where.VIDEO ? Way.HINT : Way.WISH;
            default: return Way.DO;
        }
    }

    // ------------------------------------------------------------------ words

    private static final class Word {
        final String raw, norm;
        final int start, end;
        Word(String raw, int start) {
            this.raw = raw;
            this.start = start;
            this.end = start + raw.length();
            this.norm = normalize(raw);
        }
    }

    private static String normalize(String s) {
        return s.toLowerCase(Locale.ROOT).replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
                .replaceAll("(\\d),(\\d)", "$1.$2").replaceAll("[^a-z0-9. ]+", " ")
                .replaceAll("(?<!\\d)\\.|\\.(?!\\d)", " ").trim().replaceAll(" +", " ");
    }

    private static List<Word> words(String said) {
        List<Word> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\S+").matcher(said);
        while (m.find()) {
            Word w = new Word(m.group(), m.start());
            if (!w.norm.isEmpty()) out.add(w);
        }
        return out;
    }

    private static String join(List<Word> w, int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < to; i++) b.append(b.length() == 0 ? "" : " ").append(w.get(i).norm);
        return b.toString();
    }

    /** The original spelling of words from..to (exclusive), without the sentence's closing mark. */
    private static String original(String said, List<Word> w, int from, int to) {
        return said.substring(w.get(from).start, w.get(to - 1).end).replaceAll("(?<=[\\p{L}\\p{N}])[.!?,]$", "");
    }

    private static final Pattern POLITE = Pattern.compile(
            "^(?:(kannst du|koenntest du|wuerdest du|ich moechte|ich will|ich wuerde gerne?|ich haette gerne?)"
            + "|bitte|mal|hey|ok|okay|jetzt|dann|und|doch|gerne?|mir|uns|einfach)(?: |$)");
    private static final Pattern FILLER = Pattern.compile(
            "\\b(?:bitte|mal|doch|einfach|kurz|eben|jetzt|gerne?|mir|uns|danke|hey|okay|ok|denn|dann)\\b");

    // ------------------------------------------------------------------ parse

    static Cmd parse(String said, Where where) {
        if (said == null || said.length() > 300) return null;
        List<Word> w = words(said);
        int from = 0, to = w.size();
        boolean polite = false;
        while (from < to) {
            Matcher m = POLITE.matcher(join(w, from, to));
            if (!m.find()) break;
            polite |= m.group(1) != null;
            from += m.group().trim().split(" ").length;
        }
        while (to > from && w.get(to - 1).norm.matches("bitte|danke")) to--;
        if (from >= to) return null;

        String first = w.get(from).norm;
        if (first.matches("spiele?|suche?")) return freeText(said, w, from + 1, to, first.startsWith("such"), where);

        Matcher dj = Pattern.compile("^(?:ich )?(?:habe|hab|haette) (?:(?:gerade|grad|voll|total|richtig|so|mal|jetzt|heute) )*"
                + "(?:bock|lust) auf (?=.)").matcher(join(w, from, to));
        if (dj.find()) return text(Kind.DJ_WISH, original(said, w, from + dj.group().trim().split(" ").length, to));

        // "kannst du Voyager abspielen" / "ich möchte Voyager gucken": only after a polite opening
        String last = w.get(to - 1).norm;
        boolean verbLast = polite && to - from > 1 && last.matches("spielen|abspielen|gucken|sehen|schauen|hoeren|suchen");
        Cmd c = command(said, clean(join(w, from, to)), where);
        if (c == null && verbLast && !last.equals("suchen")) c = command(said, clean(join(w, from, to - 1)), where);
        if (c != null || !verbLast) return c;
        int end = to - 1;
        String rest = join(w, from, end);
        if (rest.matches("(?:das|es|ihn|sie|den|die|dies|diese[ns]?)(?: (?:film|serie|folge|lied|song|an|ab))?")
                || rest.matches(".*\\b(?:loeschen|nicht|nichts|nochmal|kein\\w*)\\b.*")) return null;
        if (vague(w.get(from)) && !(last.equals("hoeren") && end - from > 1)) return null;
        return freeText(said, w, from, end, last.equals("suchen"), where);
    }

    /** "was Ruhiges", "irgendwas": lower case only, so that "Was Frauen wollen" stays a title. */
    private static boolean vague(Word w) { return w.raw.matches("was|etwas|irgendwas|irgendetwas"); }

    /** After "spiel" / "such": only a small closed list of commands, everything else is a title. */
    private static Cmd freeText(String said, List<Word> w, int from, int to, boolean search, Where where) {
        // shortcut: lower-case "mir", "nach", "mal" right after the verb count as fillers; a title starting so loses that word
        while (from < to && w.get(from).raw.matches("mir|mal|bitte|doch|uns" + (search ? "|nach" : ""))) from++;
        if (search) {
            String rest = join(w, from, to);
            if (rest.isEmpty() || rest.matches("oeffnen|anzeigen|zeigen|starten|auf")) return text(Kind.OPEN, "suche");
            return text(Kind.SEARCH, original(said, w, from, to));
        }
        String all = clean(join(w, from, to));
        if (all.isEmpty() || all.matches("(?:das |es )?ab|weiter")) return where == Where.SEITE && !all.endsWith("ab") ? null : cmd(Kind.RESUME);
        if (to - from > 1 && w.get(to - 1).raw.equals("ab")) to--;
        all = clean(join(w, from, to));
        Matcher series = Pattern.compile("^(?:die )?naechste (?:folge|episode) von (?=.)").matcher(join(w, from, to));
        if (series.find()) return text(Kind.NEXT_EPISODE_OF, original(said, w, from + series.group().trim().split(" ").length, to));
        if (all.matches(NEXT_ITEM)) return cmd(Kind.NEXT);
        if (all.matches(PREV_ITEM)) return cmd(Kind.PREV);
        if (all.matches("(?:nochmal )?von vorne?")) return cmd(Kind.RESTART);
        if (all.matches("(?:den |meinen )?mix der woche")) return text(Kind.OPEN, "woche");
        if (all.equals("musik")) return text(Kind.OPEN, "musik");
        if (all.matches("(?:die )?letzte (?:folge|episode)(?: von .*)?")) return null; // the one before, or the final one?
        if (from < to && vague(w.get(from)))
            return to - from > 1 ? text(Kind.DJ_WISH, original(said, w, from, to)) : null;
        return text(Kind.PLAY, original(said, w, from, to));
    }

    private static Cmd cmd(Kind k) { return new Cmd(k); }
    private static Cmd text(Kind k, String t) { Cmd c = new Cmd(k); c.text = t; return c; }
    private static Cmd lang(Kind k, String l) { Cmd c = new Cmd(k); c.lang = l; return c; }
    private static Cmd sec(Kind k, int s) { Cmd c = new Cmd(k); c.sec = s; return c; }
    private static Cmd speed(float f) {
        if (!(f >= .5f && f <= 2f)) return null; // AudioLogic.SPEED_MIN..MAX
        Cmd c = new Cmd(Kind.SPEED_SET);
        c.speed = f;
        return c;
    }

    // ------------------------------------------------------------------ numbers

    private static final String[] ONES = {"null", "eins", "zwei", "drei", "vier", "fuenf", "sechs", "sieben", "acht", "neun",
            "zehn", "elf", "zwoelf", "dreizehn", "vierzehn", "fuenfzehn", "sechzehn", "siebzehn", "achtzehn", "neunzehn"};
    private static final String[] TENS = {"zwanzig", "dreissig", "vierzig", "fuenfzig", "sechzig", "siebzig", "achtzig", "neunzig"};

    /** 0..199 written as one word, -1 otherwise. */
    private static int number(String s) {
        if (s.startsWith("hundert") || s.startsWith("einhundert")) {
            String rest = s.substring(s.indexOf("hundert") + 7);
            if (rest.isEmpty()) return 100;
            int n = number(rest);
            return n > 0 && n < 100 ? 100 + n : -1;
        }
        if (s.equals("ein")) return -1;
        for (int i = 0; i < ONES.length; i++) if (ONES[i].equals(s)) return i;
        for (int t = 0; t < TENS.length; t++) {
            if (s.equals(TENS[t])) return 20 + t * 10;
            if (!s.endsWith("und" + TENS[t])) continue;
            String one = s.substring(0, s.length() - TENS[t].length() - 3);
            for (int i = 1; i < 10; i++) if (one.equals(i == 1 ? "ein" : ONES[i])) return 20 + t * 10 + i;
        }
        return -1;
    }

    /** Drops fillers and writes numbers and durations the same way ("eine halbe Stunde" → "30 minuten"). */
    private static String clean(String s) {
        s = FILLER.matcher(s).replaceAll("").trim().replaceAll(" +", " ");
        s = s.replaceAll("\\b(?:eine )?dreiviertel ?stunde\\b", "45 minuten")
                .replaceAll("\\b(?:eine )?viertel ?stunde\\b", "15 minuten")
                .replaceAll("\\b(?:eine )?halbe stunde\\b", "30 minuten")
                .replaceAll("\\b(?:eine )?halbe minute\\b", "30 sekunden")
                .replaceAll("\\b(?:anderthalb|eineinhalb)(?=fach|\\b)", "1.5")
                .replaceAll("\\bzweieinhalb(?=fach|\\b)", "2.5")
                .replaceAll("\\b(?:ein|eine|einer|einen) (?=(?:sekunde|minute|stunde)\\b)", "1 ")
                .replaceAll("(?<=[a-z0-9])fach(?:e[rns]?)?\\b", " fach");
        StringBuilder b = new StringBuilder();
        for (String t : s.split(" ")) {
            int n = number(t);
            b.append(b.length() == 0 ? "" : " ").append(n < 0 ? t : String.valueOf(n));
        }
        return b.toString();
    }

    private static final String DUR =
            "\\d{1,4}(?:\\.5)? (?:sekunden?|minuten?|stunden?)(?: (?:und )?\\d{1,4}(?: (?:sekunden?|minuten?))?)*";

    /** Seconds of a DUR match; -1 above 24 hours. A bare number after hours means minutes. */
    private static int seconds(String d) {
        Matcher m = Pattern.compile("(\\d+(?:\\.5)?)(?: (sekunde|minute|stunde))?").matcher(d);
        double sum = 0;
        while (m.find()) {
            String u = m.group(2);
            sum += Double.parseDouble(m.group(1)) * ("sekunde".equals(u) ? 1 : "stunde".equals(u) ? 3600 : 60);
        }
        return sum > 0 && sum <= 86400 ? (int) sum : -1;
    }

    // ------------------------------------------------------------------ commands

    private static final String V = "(?:(?:mach|mache|schalte?|stelle?|blende?|zeige?|aktiviere?|setze?|wechsel|wechsle|aendere?|nimm) )?";
    private static final String ON = "(?:an|ein|anmachen|einschalten|anschalten|einblenden|anzeigen|zeigen|sehen|aktivieren)";
    private static final String OFF = "(?:aus|weg|ausmachen|ausschalten|abschalten|ausblenden|deaktivieren)";
    private static final String SWAP = "(?:wechseln|aendern|umschalten)";
    private static final String PUT = "(?: (?:an|ein|um|stellen|schalten|wechseln|umschalten|umstellen|aendern|machen|anzeigen|zeigen))?";
    private static final String LANG =
            "(deutsch|englisch|franzoesisch|spanisch|italienisch|japanisch|russisch|tuerkisch|polnisch|koreanisch)(?:e|en|em|er|es)?";
    private static final String NEXT_ITEM = "(?:(?:die|das|den|der) )?naechste[rns]? (?:folge|lied|song|titel|track|episode)"
            + "(?: (?:abspielen|spielen|starten|an))?";
    private static final String PREV_ITEM = "(?:(?:die|das|den|der) )?(?:vorige|vorherige|letzte(?= (?:lied|song))|vorige[rns]|vorherige[rns])"
            + " (?:folge|lied|song|titel|track|episode)(?: (?:abspielen|spielen|starten|an))?"
            + "|(?:das )?letztes? (?:lied|song)(?: nochmal)?";
    // Film questions, VIDEO only; a closed list so that other sentences stay null
    private static final String ASK = "wer ist (?:das|der|die|er|sie)(?: (?:da|denn|gerade|nochmal|eigentlich|der|die|typ|mann|frau|schauspieler|schauspielerin))*"
            + "|wer spielt (?:das|den|die|der|da)\\b.*|wer spielt (?:da )?(?:alles )?mit"
            + "|was ist (?:hier )?(?:bisher|bis jetzt|vorher|gerade|eben) passiert|was habe? ich verpasst|was bisher geschah"
            + "|was hat (?:er|sie|der|die) (?:da )?(?:gerade |eben )?gesagt|worum geht (?:es|s)(?: hier| da| in (?:dem|diesem) film| in der serie)?"
            + "|wo(?:her)? kenne? ich (?:den|die)\\b.*";

    private static final String[][] PAGES = {
            {"filme", "(?:meine |alle )?filme"}, {"serien", "(?:meine |alle )?serien"}, {"musik", "(?:meine )?musik"},
            {"musikvideos", "(?:meine )?musik ?videos"}, {"radio", "radio"}, {"podcasts", "(?:meine )?podcasts?"},
            {"suche", "suche"}, {"berater", "film ?berater"}, {"dj", "dj"}, {"woche", "(?:meinen )?mix der woche"}};

    private static String code(String language) {
        switch (language) {
            case "deutsch": return "de";
            case "englisch": return "en";
            case "franzoesisch": return "fr";
            case "spanisch": return "es";
            case "italienisch": return "it";
            case "japanisch": return "ja";
            case "russisch": return "ru";
            case "tuerkisch": return "tr";
            case "polnisch": return "pl";
            default: return "ko";
        }
    }

    private static boolean is(String s, String regex) { return s.matches(regex); }

    private static Matcher full(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.matches() ? m : null;
    }

    private static Cmd command(String said, String s, Where where) {
        if (s.isEmpty()) return null;
        Matcher m;
        if (where == Where.VIDEO && is(s, ASK)) return text(Kind.ASK, said.trim());

        // subtitles
        String sub = "(?:(?:die|den) )?untertitel(?: ?spur)?";
        if (is(s, V + sub + " " + ON) || is(s, "(?:zeige?|aktiviere?) " + sub)) return cmd(Kind.SUB_ON);
        if (is(s, V + sub + " " + OFF) || is(s, "deaktiviere? " + sub) || is(s, "(?:keine|ohne) untertitel(?: mehr)?"))
            return cmd(Kind.SUB_OFF);
        if (is(s, V + sub + " " + SWAP) || is(s, "(?:wechsel|wechsle|aendere?) " + sub)
                || is(s, V + "(?:(?:die|den) )?(?:naechste[nr]?|andere[nr]?) untertitel(?: ?spur)?")) return cmd(Kind.SUB_NEXT);
        // only German is a translation target: video subtitles always go to German, lyrics to the device language
        String intoDe = "(?: (?:auf deutsch|ins deutsche))?";
        if (is(s, V + sub + intoDe + " uebersetzen") || is(s, "uebersetze? " + sub + intoDe)) return lang(Kind.SUB_TRANSLATE, "de");
        if ((m = full(s, V + "(?:(?:die|den) )?" + LANG + " untertitel(?: " + ON + "| " + SWAP + ")?")) != null
                || (m = full(s, V + sub + " (?:auf|in) " + LANG + PUT)) != null) return lang(Kind.SUB_LANG, code(m.group(1)));

        // audio track
        String track = "(?:(?:die|den) )?(?:sprache|tonsprache|tonspur|audiospur)";
        if (is(s, V + track + " " + SWAP) || is(s, "(?:wechsel|wechsle|aendere?) " + track)
                || is(s, V + "(?:(?:die|eine) )?(?:andere|naechste) (?:sprache|tonspur|audiospur)")) return cmd(Kind.AUDIO_NEXT);
        if ((m = full(s, V + "(?:" + track + "|(?:den )?ton) (?:auf|in) " + LANG + PUT)) != null
                || (m = full(s, V + LANG + " (?:ton|tonspur|sprache)" + PUT)) != null) return lang(Kind.AUDIO_LANG, code(m.group(1)));
        if (where == Where.VIDEO && (m = full(s, V + "(?:auf|in) " + LANG + PUT)) != null) return lang(Kind.AUDIO_LANG, code(m.group(1)));

        // lyrics
        String ly = "(?:(?:den|die) )?(?:liedtext|songtext|lyrics" + (where == Where.MUSIK ? "|text" : "") + ")";
        if (is(s, V + ly + " " + ON) || is(s, "zeige? " + ly)) return cmd(Kind.LYRICS_SHOW);
        if (is(s, V + ly + " " + OFF)) return cmd(Kind.LYRICS_HIDE);
        if (is(s, ly + intoDe + " uebersetzen") || is(s, "uebersetze? " + ly + intoDe)) return lang(Kind.LYRICS_TRANSLATE, "de");
        String orig = "(?:(?:das|den) )?original(?: ?text)?";
        if (is(s, ly + " im original(?: zeigen| anzeigen)?")
                || where == Where.MUSIK && is(s, V + orig + "(?: zeigen| anzeigen)?")) return cmd(Kind.LYRICS_ORIGINAL);
        if (is(s, "(?:(?:die|diese) )?zeile (?:wiederholen|nochmal)|(?:wiederhole?|nochmal) (?:die|diese) zeile")) return cmd(Kind.LINE_REPEAT);

        // bare "translate": depends on the place
        if (is(s, "(?:(?:das|es) )?(?:auf deutsch |ins deutsche )?uebersetzen|uebersetze?(?: (?:das|es))?" + intoDe))
            return where == Where.VIDEO ? lang(Kind.SUB_TRANSLATE, "de") : where == Where.MUSIK ? lang(Kind.LYRICS_TRANSLATE, "de") : null;

        // transport
        if (is(s, "(?:mach )?(?:(?:eine )?pause)(?: machen)?|pausiere?n?(?: das)?|stopp?|anhalten|halt (?:das )?an")) return cmd(Kind.PAUSE);
        if (where != Where.SEITE && is(s, "weiter(?: ?(?:machen|spielen|abspielen|gucken|schauen|hoeren))?|mach weiter|fortsetzen|play|abspielen"))
            return cmd(Kind.RESUME);
        if (is(s, NEXT_ITEM) || is(s, "(?:ueberspringe? (?:das|diese[sn]?) (?:lied|song|folge))|skip")) return cmd(Kind.NEXT);
        if (is(s, PREV_ITEM)) return cmd(Kind.PREV);
        if (where != Where.SEITE && is(s, "(?:das )?naechste[sn]?")) return cmd(Kind.NEXT);
        if (where != Where.SEITE && is(s, "(?:das )?(?:vorige|vorherige)[sn]?")) return cmd(Kind.PREV);
        if (is(s, "(?:(?:fang|fange|starte|spiel) )?(?:nochmal )?(?:ganz )?(?:von vorne?|von anfang an)(?: an| anfangen| beginnen| abspielen| starten)?"))
            return cmd(Kind.RESTART);

        // seeking
        String go = "(?:(?:spule?|springe?|gehe?) )?";
        if ((m = full(s, go + "(?:um )?(" + DUR + ") (zurueck|vor|vorwaerts|weiter)(?: ?(?:spulen|springen|gehen))?")) != null
                || (m = full(s, go + "(?:um )?(" + DUR + ") (zurueck|vor|vorwaerts)(?:spulen|springen)")) != null) {
            int n = seconds(m.group(1));
            return n < 0 ? null : sec(Kind.SEEK_BY, m.group(2).equals("zurueck") ? -n : n);
        }
        // shortcut: rewinding without a length is 30 s
        if (is(s, "(?:spule?|springe?) (?:ein stueck )?zurueck|zurueck ?spulen")) return sec(Kind.SEEK_BY, -30);
        if (is(s, "(?:spule?|springe?) (?:ein stueck )?vor|vor ?spulen")) return sec(Kind.SEEK_BY, 30);
        String goTo = "(?:(?:spule?|springe?|gehe?) )?(?:zu|zur|auf|bis) ";
        String tail = "(?: (?:springen|spulen|gehen))?";
        if ((m = full(s, goTo + "minute (\\d{1,3})" + tail)) != null) return sec(Kind.SEEK_TO, Integer.parseInt(m.group(1)) * 60);
        if ((m = full(s, goTo + "(" + DUR + ")" + tail)) != null) {
            int n = seconds(m.group(1));
            return n < 0 ? null : sec(Kind.SEEK_TO, n);
        }

        // speed
        if (is(s, "(?:(?:mach|spiel) )?(?:etwas |ein bisschen )?schneller(?: (?:abspielen|machen|stellen))?")) return cmd(Kind.SPEED_UP);
        if (is(s, "(?:(?:mach|spiel) )?(?:etwas |ein bisschen )?langsamer(?: (?:abspielen|machen|stellen))?")) return cmd(Kind.SPEED_DOWN);
        if (is(s, V + "(?:wieder )?(?:(?:die|das) )?(?:normale[sn]? )(?:geschwindigkeit|tempo)")
                || is(s, V + "(?:(?:die|das) )?(?:geschwindigkeit|tempo) (?:wieder )?(?:auf )?normal")) return speed(1f);
        if (is(s, V + "(?:(?:die|mit) )?doppelte[rn]? (?:geschwindigkeit|tempo)")) return speed(2f);
        if (is(s, V + "(?:(?:die|mit) )?halbe[rn]? (?:geschwindigkeit|tempo)")) return speed(.5f);
        String num = "(\\d(?:\\.\\d{1,2})?)";
        if ((m = full(s, V + "(?:(?:das|die) )?(?:(?:tempo|geschwindigkeit) )?(?:auf )?" + num + " fach(?: (?:abspielen|geschwindigkeit|tempo))?")) != null
                || (m = full(s, V + "(?:(?:das|die) )?(?:tempo|geschwindigkeit) (?:auf )?" + num)) != null)
            return speed(Float.parseFloat(m.group(1)));

        // skipping parts
        if (is(s, "(?:(?:das|den) )?(?:intro|vorspann) (?:ueberspringen|weg)|ueberspringe? (?:das intro|den vorspann|intro|vorspann)"))
            return cmd(Kind.SKIP_INTRO);
        if (is(s, "(?:den )?abspann (?:ueberspringen|weg)|ueberspringe? (?:den )?abspann")) return cmd(Kind.SKIP_CREDITS);

        // shuffle and repeat
        String mix = "(?:(?:den|die) )?(?:zufall|zufallswiedergabe|zufallsmodus|shuffle)";
        if (is(s, V + mix + " " + ON) || is(s, "zufaellig(?:e wiedergabe)?(?: abspielen| spielen)?")) return cmd(Kind.SHUFFLE_ON);
        if (is(s, V + mix + " " + OFF)) return cmd(Kind.SHUFFLE_OFF);
        String rep = "(?:(?:die )?wiederholung|repeat)";
        if (is(s, V + rep + " " + ON) || is(s, "(?:das )?(?:lied|song) wiederholen|wiederhole? (?:das lied|den song)|endlosschleife")
                || where == Where.MUSIK && s.equals("wiederholen")) return cmd(Kind.REPEAT_ON);
        if (is(s, V + rep + " " + OFF) || is(s, "nicht mehr wiederholen")) return cmd(Kind.REPEAT_OFF);

        // volume (no effect on a TV with fixed HDMI volume)
        String much = "(?:(?:das|es|den ton|die musik) )?(?:(?:etwas|ein bisschen|viel|noch) )?";
        if (is(s, "(?:(?:mach|stell) )?" + much + "lauter(?: (?:machen|stellen))?|(?:die )?lautstaerke (?:hoch|hoeher|rauf)")) return cmd(Kind.VOL_UP);
        if (is(s, "(?:(?:mach|stell) )?" + much + "leiser(?: (?:machen|stellen))?|(?:die )?lautstaerke (?:runter|niedriger)")) return cmd(Kind.VOL_DOWN);

        // keeping things
        String thing = "(?:das|den|dies|diese[ns]?)(?: (?:lied|song|film|titel|serie))?";
        if (is(s, "favorit|(?:(?:das|diese[ns]?) )?(?:(?:lied|song|film) )?als favorit (?:merken|speichern|markieren)"
                + "|(?:(?:fuege?|pack|setze?) )?(?:(?:das|den|diese[ns]?)(?: (?:lied|song|film))? )?(?:zu|in) (?:den |meine[n]? )?favoriten(?: (?:hinzu|hinzufuegen|packen|speichern))?"
                + "|merke? dir " + thing)) return cmd(Kind.FAVORITE);
        if (is(s, "(?:merke? (?:dir )?(?:die|diese) (?:szene|stelle))|(?:(?:die|diese) )?(?:szene|stelle) (?:merken|speichern)"))
            return cmd(Kind.SAVE_SCENE);

        // sleep timer
        String timer = "(?:(?:(?:den|einen) )?(?:sleep ?timer|einschlaf ?timer|timer))";
        String off = "(?:aus|ausschalten|ausmachen|abschalten)";
        String stop = "(?:(?:mach|schalte?|geh) )?(?:(?:das|den fernseher|die musik|den film) )?";
        if (is(s, V + timer + " " + OFF)) return cmd(Kind.SLEEP_OFF);
        if ((m = full(s, stop + "in (" + DUR.replace("stunden?", "stunden?|stunde") + ") " + off)) != null
                || (m = full(s, V + timer + " (?:(?:auf|in|fuer) )?(" + DUR + ")(?: (?:stellen|setzen|an))?")) != null) {
            int n = seconds(m.group(1));
            return n < 0 ? null : sec(Kind.SLEEP_IN, n);
        }
        if (is(s, stop + "(?:nach|am ende) (?:dieser|diesem|diesen|der|dem) (?:folge|episode|film|lied|song|kapitel) " + off))
            return cmd(Kind.SLEEP_END);

        // pages
        for (String[] p : PAGES)
            if (is(s, "(?:(?:oeffne|zeige?|starte|geh zu|gehe zu|geh zur|gehe zur|zu den|zu|zur) )?(?:(?:die|den|das|der) )?" + p[1]
                    + "(?: (?:oeffnen|anzeigen|zeigen|starten|an|auf))?")) return text(Kind.OPEN, p[0]);
        return null;
    }

    // ------------------------------------------------------------------ self-test

    private static int tests;

    private static void t(Where where, String said, String want) {
        tests++;
        Cmd c = parse(said, where);
        String got = c == null ? null : c.toString();
        assert want == null ? got == null : want.equals(got) : "[" + where + "] " + said + " -> " + got + " (want " + want + ")";
    }

    private static void v(String said, String want) { t(Where.VIDEO, said, want); }
    private static void m(String said, String want) { t(Where.MUSIK, said, want); }
    private static void s(String said, String want) { t(Where.SEITE, said, want); }
    private static void all(String said, String want) { v(said, want); m(said, want); s(said, want); }

    public static void main(String[] args) {
        boolean ea = false;
        assert ea = true;
        if (!ea) throw new IllegalStateException("run with -ea");

        v("Untertitel an", "SUB_ON");
        v("Kannst du bitte die Untertitel anmachen?", "SUB_ON");
        v("Mach mal die Untertitel aus", "SUB_OFF");
        v("keine Untertitel mehr", "SUB_OFF");
        v("Untertitel wechseln", "SUB_NEXT");
        v("nächste Untertitelspur", "SUB_NEXT");
        v("deutsche Untertitel", "SUB_LANG de");
        v("Untertitel auf Englisch bitte", "SUB_LANG en");
        v("Untertitel auf Deutsch übersetzen", "SUB_TRANSLATE de");
        v("übersetz die Untertitel", "SUB_TRANSLATE de");
        v("übersetzen", "SUB_TRANSLATE de");
        m("übersetzen", "LYRICS_TRANSLATE de");
        s("übersetzen", null);
        v("Untertitel auf Französisch übersetzen", null);
        v("Sprache wechseln", "AUDIO_NEXT");
        v("auf Englisch", "AUDIO_LANG en");
        m("auf Englisch", null);
        v("stell den Ton auf Deutsch", "AUDIO_LANG de");
        v("englische Tonspur", "AUDIO_LANG en");
        m("Liedtext anzeigen", "LYRICS_SHOW");
        m("zeig mir den Songtext", "LYRICS_SHOW");
        m("Liedtext ausblenden", "LYRICS_HIDE");
        m("kannst du den Liedtext übersetzen", "LYRICS_TRANSLATE de");
        m("zeig das Original", "LYRICS_ORIGINAL");
        m("Zeile wiederholen", "LINE_REPEAT");
        v("Pause", "PAUSE");
        m("mach mal eine Pause", "PAUSE");
        s("Stopp", "PAUSE");
        v("weiter", "RESUME");
        s("weiter", null);
        v("nächste Folge", "NEXT");
        m("nächstes Lied bitte", "NEXT");
        m("nächstes", "NEXT");
        s("nächstes", null);
        v("vorherige Folge", "PREV");
        m("das letzte Lied", "PREV");
        v("von vorn", "RESTART");
        m("nochmal von vorne", "RESTART");
        v("zwei Minuten zurück", "SEEK_BY -120");
        v("30 Sekunden vor", "SEEK_BY 30");
        v("spul fünfunddreißig Sekunden zurück", "SEEK_BY -35");
        v("eine halbe Minute vorspulen", "SEEK_BY 30");
        v("zurückspulen", "SEEK_BY -30");
        v("zu Minute 40", "SEEK_TO 2400");
        v("spring zu Minute vierzig", "SEEK_TO 2400");
        v("geh zu 1 Stunde 20", "SEEK_TO 4800");
        v("30 Sekunden", null);
        v("zurück", null);
        v("zu Minute 99999999999", null);
        v("99999999 Minuten zurück", null);
        v("schneller", "SPEED_UP");
        m("etwas langsamer", "SPEED_DOWN");
        v("normale Geschwindigkeit", "SPEED_SET x1.0");
        v("anderthalbfach", "SPEED_SET x1.5");
        v("1,5-fach", "SPEED_SET x1.5");
        v("doppelte Geschwindigkeit", "SPEED_SET x2.0");
        v("Tempo auf 1,25", "SPEED_SET x1.25");
        v("zehnfach", null);
        v("Intro überspringen", "SKIP_INTRO");
        v("überspring den Abspann", "SKIP_CREDITS");
        m("Zufall an", "SHUFFLE_ON");
        m("mach den Zufall aus", "SHUFFLE_OFF");
        m("wiederholen", "REPEAT_ON");
        v("wiederholen", null);
        m("Wiederholung aus", "REPEAT_OFF");
        v("lauter", "VOL_UP");
        m("mach das mal ein bisschen leiser", "VOL_DOWN");
        m("Favorit", "FAVORITE");
        m("füge das Lied zu meinen Favoriten hinzu", "FAVORITE");
        v("Szene merken", "SAVE_SCENE");
        v("merk dir diese Szene", "SAVE_SCENE");
        v("in 30 Minuten aus", "SLEEP_IN 1800");
        m("mach in einer Stunde aus", "SLEEP_IN 3600");
        m("Sleeptimer auf eine Viertelstunde", "SLEEP_IN 900");
        v("nach dieser Folge aus", "SLEEP_END");
        v("Sleeptimer aus", "SLEEP_OFF");
        s("Filme", "OPEN filme");
        s("öffne die Serien", "OPEN serien");
        s("geh zur Musik", "OPEN musik");
        s("Musikvideos", "OPEN musikvideos");
        s("Radio an", "OPEN radio");
        s("zeig mir die Podcasts", "OPEN podcasts");
        s("Suche", "OPEN suche");
        s("öffne die Suche", "OPEN suche");
        s("Film-Berater", "OPEN berater");
        s("starte den DJ", "OPEN dj");
        s("spiel den Mix der Woche", "OPEN woche");

        // titles keep their spelling, even when they sound like commands
        all("such Pause", "SEARCH Pause");
        all("spiel Zurück in die Zukunft", "PLAY Zurück in die Zukunft");
        all("spiel Lauter", "PLAY Lauter");
        s("spiel lauter", "PLAY lauter");
        s("such Spiel mir das Lied vom Tod", "SEARCH Spiel mir das Lied vom Tod");
        s("spiel Das Lied von Eis und Feuer", "PLAY Das Lied von Eis und Feuer");
        s("Spiel bitte Die Ärzte – Männer sind Schweine!", "PLAY Die Ärzte – Männer sind Schweine");
        s("kannst du mir Voyager abspielen", "PLAY Voyager");
        s("ich möchte Zurück in die Zukunft sehen", "PLAY Zurück in die Zukunft");
        s("kannst du nach Über den Dächern suchen", "SEARCH Über den Dächern");
        s("ich möchte Filme sehen", "OPEN filme");
        s("ich möchte das sehen", null);
        s("spiel Was Frauen wollen", "PLAY Was Frauen wollen");
        v("spiel die letzte Folge", null);
        v("spiel die letzte Folge von Voyager", null);
        v("kannst du die nächste Folge von Voyager abspielen", "NEXT_EPISODE_OF Voyager");
        v("ich möchte die letzte Folge sehen", null);
        s("ich möchte weiter gucken", null);
        m("ich möchte den Liedtext sehen", "LYRICS_SHOW");
        v("ich möchte Untertitel sehen", "SUB_ON");
        v("ich will das nochmal sehen", null);
        v("kannst du Pause suchen", "SEARCH Pause");
        m("ich möchte was hören", null);
        m("ich möchte nichts hören", null);
        v("stell einen Timer auf 20 Minuten", "SLEEP_IN 1200");
        m("spiel was Ruhiges", "DJ_WISH was Ruhiges");
        v("spiel die nächste Folge von Star Trek: Voyager", "NEXT_EPISODE_OF Star Trek: Voyager");
        v("spiel die nächste Folge", "NEXT");
        v("spiel weiter", "RESUME");
        m("ich habe Bock auf 80er Synthpop", "DJ_WISH 80er Synthpop");
        s("Ich hab gerade richtig Lust auf etwas Ruhiges.", "DJ_WISH etwas Ruhiges");
        s("ich habe keine Lust auf Schlager", null);

        // questions about the film
        v("Wer ist das?", "ASK Wer ist das?");
        v("was ist bisher passiert", "ASK was ist bisher passiert");
        m("wer ist das", null);

        // never guess
        v("mach die Untertitel nicht aus", null);
        v("Pause und dann weiter", null);
        v("Untertitel", null);
        all("lösche den Film", null);
        all("melde mich ab", null);
        all("starte den Server neu", null);
        all("kannst du den Film löschen", null);
        all("ich möchte den Film nicht sehen", null);
        all("bitte mal", null);
        all("", null);
        all(null, null);
        all("?!", null);

        assert "".equals(words(LAUNCHER, null)) && "".equals(words(LAUNCHER, "  ")) && "Pause".equals(words(LAUNCHER, " Pause "));
        assert words(null, "Pause") == null && words("com.example", "Pause") == null;
        String long200 = new String(new char[200]).replace('\0', 'a');
        assert long200.equals(words(LAUNCHER, long200)) && words(LAUNCHER, long200 + "a") == null;
        assert goOn(10_000, 5000, 0) && goOn(10_000, 5000, 9700);
        assert !goOn(10_000, 0, 0) && !goOn(10_000, 0, 9900) : "stood before";
        assert !goOn(10_000, 5000, 6000) : "back in front for a while, then the voice key";
        assert !goOn(90_000, 5000, 0);
        assert way(null, Where.VIDEO, false) == Way.HINT && way(null, Where.SEITE, false) == Way.SEARCH && way(null, Where.MUSIK, false) == Way.SEARCH && way(null, Where.MUSIK, true) == Way.WISH;
        for (String said : new String[] {"Filme", "spiel Voyager", "such Matrix", "spiel die nächste Folge von Dark", "spiel was Ruhiges"}) assert way(parse(said, Where.VIDEO), Where.VIDEO, false) == Way.HINT : said;
        assert way(parse("spiel Queen", Where.MUSIK), Where.MUSIK, true) == Way.WISH && way(parse("spiel Queen", Where.SEITE), Where.SEITE, false) == Way.SEARCH;
        assert way(parse("such Matrix", Where.MUSIK), Where.MUSIK, true) == Way.SEARCH && way(parse("spiel was Ruhiges", Where.SEITE), Where.SEITE, false) == Way.WISH;
        assert way(parse("Pause", Where.VIDEO), Where.VIDEO, false) == Way.DO && way(parse("Filme", Where.SEITE), Where.SEITE, false) == Way.DO;

        System.out.println("VoiceLogic ok (" + tests + " cases)");
    }
}
