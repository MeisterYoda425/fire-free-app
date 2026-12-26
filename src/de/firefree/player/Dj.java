package de.firefree.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The DJ: plays blocks of four to six songs from the user's own library that belong together (TasteLogic.block), says a few words
 * before each block (DjVoice), takes wishes and answers questions. It only ever chooses songs the server returned. Gemini (the user's
 * key, optional) understands what is said and picks from the library's artists and genres, words the announcement and speaks it. It is
 * sent what was said (with the last three exchanges), the genre and up to 250 artist names of the library, the song that plays and per
 * text of the voice when Gemini speaks; never an address, a user name or an id. Its answer is only text and a choice: the only commands are those of TasteLogic.action(). What can be found without Gemini
 * starts at once; Gemini's choice then replaces the songs after the current one.
 *
 * A word to every song ("DJ erzählt"): from the user's own service (DjHome), which knows stories about the songs, else from the library's data. The voice
 * is that service's as well; without it Gemini's (about ten free requests a day and model, so one for a whole block), else the device's.
 */
final class Dj implements AudioPlayer.Listener {
    static final String NAME = "DJ"; // the queue title: any other playList() clears it and ends the DJ
    private static final float QUIET = .16f; // the music under the voice
    private static final long TOO_LATE_MS = 14_000, POOL_MS = 45 * 60_000L, OLD_MS = 2 * 3_600_000L; // "Die Nacht gehört uns" is not true any more in the morning

    private static final int WAIT_MS = 12_000; // for an answer; later ones are dropped

    private static Dj one;

    static synchronized Dj of(Context c, Jf jf) {
        if (one == null || !one.user.equals(jf.user())) {
            if (one != null) { one.end(); one.ap.removeListener(one); }
            one = new Dj(c.getApplicationContext(), jf);
        }
        return one;
    }

    /** Whether a DJ is at work (without making one). */
    static synchronized boolean on() { return one != null && one.active(); }

    private static ExecutorService single(String name) { return Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, name); t.setDaemon(true); return t; }); }

    private final ExecutorService brain = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "ff-dj-ask"); t.setDaemon(true); return t; }); // a new question never waits for an old one

    private final Context app;
    private final Jf jf;
    private final String user;
    private final MusicApi api;
    private final AudioPlayer ap;
    private final DjVoice voice;
    private final DjHome home;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = single("ff-dj"), talk = single("ff-dj-talk"), now = single("ff-dj-now"); // choosing never waits for the voice, the block that plays never for the next one

    // ---- for the DJ page (main thread)
    /** What the DJ said last, the heading of the block that plays, and who wants to know when something changes. */
    String text = "", title = "";
    Runnable page;

    private long shownAt;
    private boolean active, started, loading;
    private volatile int generation; // a new session or wish drops whatever is still on its way
    private volatile int asking;     // the same for the answer to a sentence
    private boolean thinking;
    private Talk next;               // the block in the queue that has not begun yet
    private Talk waiting, saying;
    private String lastId;
    private volatile long skippedAt; // while somebody presses on, no request for a voice goes to Gemini
    private int pushed, quick;       // songs pushed away in this block
    private final Map<String, Talk> notes = new HashMap<>(); // main thread: what is said to a coming song, by its id

    /** One block with what is said before it. */
    private static final class Talk {
        final int gen;
        final List<AudioPlayer.Track> tracks;
        final String title;
        volatile String text;
        private String sound;   // what the own voice says instead: the story as the service has it, spoken ahead
        String kind = "weiter"; // the occasion, for a fixed sentence when the own voice is not ready in time; "" = none
        private volatile boolean fixed; // on screen or being spoken: the text stays (guarded by this)
        DjVoice.Clip clip;      // main thread
        boolean queued;         // main thread: seen in the queue
        boolean ready;          // main thread: clip is final, null = only text
        TasteLogic.DjSong song; // the (first) song it is about, null in a chat
        final List<Talk> notes = new ArrayList<>(); // to the other songs of the block
        final long made = System.currentTimeMillis();
        Talk round = this;      // the block it belongs to
        private volatile int by; // for a round: 1 = Gemini speaks, 2 = the device, 3 = the own service; it stays with one voice, what that one cannot say is only shown
        volatile String why = "";
        Talk(int gen, List<AudioPlayer.Track> tracks, String title, String text) {
            this.gen = gen; this.tracks = tracks; this.title = title; this.text = text;
        }
        String first() { return tracks.get(0).id(); }
        synchronized String fix() { fixed = true; return text; }
        synchronized void word(String s) { if (!fixed) text = s; }
        synchronized void word(String s, String story) { if (!fixed) { text = s; sound = story; } }
        synchronized String sound() { return sound == null ? text : sound; }
        synchronized String story() { return sound == null ? "" : sound; }
        String shown = ""; // that story as it is written on the screen
        String lead = "";  // the answer to a wish, said before the first song
        String intro() { return (lead.isEmpty() ? "" : lead + " ") + TasteLogic.intro(song); }
    }

    // io thread only
    private String wish = "";
    private TasteLogic.Wish criteria;
    private TasteLogic.Wish lastWish; // what "ruhiger" or "nicht den" builds on
    private int step, used = -1;      // which of TasteLogic.steps(criteria) found songs, now and for the block before (-1 = none yet)
    private boolean fresh, replied;   // first block of a wish; Gemini's own words come before it
    private final List<String> talked = new ArrayList<>(); // the last exchanges
    private final Set<String> played = new HashSet<>(), away = new HashSet<>();
    private final List<TasteLogic.Block> blocks = new ArrayList<>();
    private TasteLogic.DjSong prev;
    private List<TasteLogic.DjSong> pool;
    private Map<String, Double> aff = new HashMap<>();
    private long poolAt;
    private List<String> genres, artists;
    private final Map<String, String> artistIds = new HashMap<>();
    // any thread
    private final List<String> said = Collections.synchronizedList(new ArrayList<>()); // the last announcements
    private final TasteLogic.Bag bag = new TasteLogic.Bag(new java.util.Random());

    private Dj(Context c, Jf jf) {
        app = c;
        this.jf = jf;
        user = jf.user();
        api = new MusicApi(jf);
        ap = AudioPlayer.get(c, jf);
        voice = new DjVoice(c);
        home = new DjHome(c, jf);
        ap.addListener(this);
    }

    boolean active() {
        if (saying == null && !text.isEmpty() && System.currentTimeMillis() - shownAt > OLD_MS) text = title = "";
        return active && (!started || NAME.equals(ap.journey) && ap.current() != null);
    }

    /** Still choosing the first songs or answering a wish. */
    boolean busy() { return active && (loading || thinking) && saying == null; }

    boolean speaking() { return saying != null; }

    /** Loudness of the voice right now, and how much of `text` is spoken (0..1). */
    float level() { return saying != null ? voice.level() : pulse(); }

    private VizSpec spec;
    private final float[] bands = new float[VizSpec.BANDS];
    private float high;

    /** 0..1: how strongly the music moves the light, gently: its bass, and less than a voice does. */
    private float pulse() {
        if (!ap.wantsPlay() || page == null) return 0;
        if (spec == null) spec = new VizSpec(ap);
        if (!spec.bands(bands, ap.positionMs())) return 0;
        float top = 0;
        for (int i = 0; i < 8; i++) top = Math.max(top, bands[i]);
        high = Math.max(top, high * .9995f); // loud and quiet songs count the same
        return high < .02f ? 0 : .55f * top / high;
    }

    /** The page is gone: nobody sees the light, so nothing is decoded for it. */
    void still() { if (spec != null) { spec.stop(); spec = null; } }
    float part() { return saying == null ? 1 : voice.part(); }

    boolean voice() { return jf.prefs.getBoolean("djVoice", true); }

    void setVoice(boolean on) {
        jf.prefs.edit().putBoolean("djVoice", on).apply();
        if (!on) hush();
        else {
            final List<Talk> silent = new ArrayList<>(notes.values());
            if (next != null) silent.add(0, next);
            silent.removeIf(t -> !t.ready || t.clip != null);
            for (Talk t : silent) t.ready = false;
            final Map<Talk, List<Talk>> rounds = new java.util.LinkedHashMap<>();
            for (Talk t : silent) rounds.computeIfAbsent(t.round, k -> new ArrayList<>()).add(t);
            talk.execute(() -> { for (List<Talk> l : rounds.values()) voiced(l, false); });
        }
        tell();
    }

    private String key() { return Lyrics.geminiKey(jf.prefs); }

    static final String TELLS = "djTells"; // index into TasteLogic.TELLS
    private int tells() { return Math.max(0, Math.min(2, jf.prefs.getInt(TELLS, 0))); }

    private String sound() { return DjVoice.SOUNDS[DjVoice.gemini(jf.prefs)]; }

    private void tell() { if (page != null) page.run(); }

    /** A new command: neither the block nor the answer that is on its way counts any more. */
    private int renew() { asking++; thinking = false; return ++generation; }

    // ------------------------------------------------------------------ commands (main thread)

    void start() {
        final int g = renew();
        final int before = ap.lists;
        active = true;
        started = false;
        loading = true;
        next = null;
        title = "";
        show(bag.of("start", "Einen Moment, ich suche dir etwas zusammen.", "Gleich geht es los.", "Moment, ich blättere kurz durch deine Sammlung."));
        io.execute(() -> {
            wish = "";
            criteria = lastWish = null;
            talked.clear();
            blocks.clear();
            played.clear();
            away.clear();
            prev = null;
            Talk t = make(g, TasteLogic.GO_ON, Collections.emptySet(), TasteLogic.hello(Taste.part(), bag));
            if (t != null) t.kind = new String[] {"morgen", "tag", "abend", "nacht"}[Taste.part()];
            main.post(() -> begin(g, t, before));
            loadLibrary(); // so that the first wish needs no time for it
            if (voice() && (!DjVoice.own(jf.prefs) || home.voice().isEmpty())) voice.ready(); // looks for a German voice of the device before one is needed
        });
    }

    /** Puts the first block of a session, a wish or another direction on at once. */
    private void begin(int g, Talk t, int before) {
        if (g != generation) return;
        loading = false; tell();
        if (t == null) {
            if (!started) active = false;
            show("Ich erreiche den Server gerade nicht.");
            Toast.makeText(app, text, Toast.LENGTH_LONG).show(); // the page closes with a DJ that never began
            return;
        }
        if (!started && before != ap.lists) { end(); return; } // the user chose something else meanwhile
        started = true;
        next = null;
        quick = 0;
        lastId = t.first();
        pushed = ap.pushedAway;
        // a cut, not "next": the song before was not turned down
        if (NAME.equals(ap.journey) && ap.current() != null) ap.turnTo(t.tracks); else ap.playJourney(t.tracks, NAME);
        now.execute(() -> voiced(Collections.singletonList(t), true));
        notes.clear();
        expect(t);
        if (!t.notes.isEmpty()) talk.execute(() -> {
            Map<String, String> told = new HashMap<>();
            Set<String> open = words(t.notes, false, told);
            voiced(t.notes, false);
            if (!open.isEmpty() && free()) brain.execute(() -> better(t.notes, open, told));
        });
        say(t);
    }

    private void expect(Talk t) { for (Talk n : t.notes) notes.put(n.first(), n); }

    /** Whatever the listener says, typed or spoken: a wish, a question, a command. The music plays on until the answer is there. */
    void wish(String text) {
        final String s = TasteLogic.cut(text, 200);
        if (s.isEmpty()) return;
        final int a = ++asking, before = ap.lists;
        final long t0 = android.os.SystemClock.elapsedRealtime();
        if (!active()) { active = true; started = false; }
        thinking = true;
        hush();
        show(bag.of("heard", "„" + s + "“, mal sehen.", "„" + s + "“. Lass mich kurz nachdenken.", "„" + s + "“. Moment."));
        io.execute(() -> {
            TasteLogic.Answer quick = new TasteLogic.Answer();
            quick.action = TasteLogic.action(s);
            TasteLogic.DjSong here = here();
            if (quick.action.isEmpty() && here != null && TasteLogic.asksSong(s)) quick.reply = TasteLogic.song(here, Taste.today());
            if (!quick.action.isEmpty() || !quick.reply.isEmpty()) { land(a, s, before, quick, t0); return; }
            loadLibrary();
            try { loadPool(); } catch (Exception ignored) {}
            TasteLogic.Wish local = TasteLogic.follow(s, lastWish, here, genres, artists);
            final boolean exact = local.named; // "Queen": nothing for Gemini to add
            boolean key = !key().isEmpty();
            kin(local, key);
            boolean sure = TasteLogic.clear(local, s) && !(key && (local.mood || !local.like.isEmpty() && !local.kin)) && finds(local); // "wie X": the server's similar artists go by genre alone, Gemini knows better
            Log.i("ffdj", "wish local=" + sure + " " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms");
            if (a != asking) return;
            String q = !key || sure && (exact || local.kin || !local.said.isEmpty()) ? null : TasteLogic.question(s, talked, here, Taste.part(), Taste.today(),
                    TasteLogic.ranked(genres, known(), false, 80), TasteLogic.ranked(artists, known(), true, 250));
            final boolean at = sure || q == null;
            if (at) land(a, s, before, settle(null, local, s, key), t0);
            if (q != null) brain.execute(() -> {
                JSONObject o = ask(q, answerSchema(), WAIT_MS);
                io.execute(() -> {
                    if (a != asking) return;
                    TasteLogic.Answer r = o == null ? null : TasteLogic.answer(map(o), genres, artists);
                    if (r != null && r.music && !r.wish.empty()) TasteLogic.bind(r.wish, local);
                    if (at) refine(a, s, r, local); else land(a, s, before, settle(r, local, s, true), t0);
                });
            });
        });
    }

    private List<TasteLogic.DjSong> known() { return pool == null ? new ArrayList<>() : pool; }

    /** Gemini's answer where it leads to something, else what was understood without it, else an honest no (io thread). */
    private TasteLogic.Answer settle(TasteLogic.Answer r, TasteLogic.Wish local, String s, boolean key) {
        if (r != null) {
            if (!r.action.isEmpty() || r.any || !r.wish.empty() && finds(r.wish)) return r;
            if (!r.music) { r.wish = new TasteLogic.Wish(); return r; }
            if (!local.has()) local.heard = true; // Gemini knew nobody similar here
        }
        TasteLogic.Answer x = new TasteLogic.Answer();
        x.none = true;
        boolean asks = r == null && TasteLogic.asks(s);
        if (!asks && !local.empty() && finds(local)) { x.none = false; x.music = true; x.wish = local; return x; }
        if (!asks && r == null && TasteLogic.anything(s)) { x.none = false; x.music = x.any = true; return x; }
        if (pool == null || artists.isEmpty()) { x.reply = "Ich erreiche den Server gerade nicht."; return x; }
        x.reply = TasteLogic.sorry(asks ? new TasteLogic.Wish() : r != null ? r.wish : local, key, bag); // Gemini's own sentence promised music
        return x;
    }

    /** "Wie X": the artists Deezer's listeners put next to X, and those next to them, as far as the library has them. Only the name goes there.
     *  (The server's own "similar" goes by genre: next to Chris Rea it lists every pop singer.) */
    private void kin(TasteLogic.Wish w, boolean key) {
        if (w.like.isEmpty() || w.film || w.heard) return;
        List<List<String>> l = new ArrayList<>();
        try { l = related(w.like); } catch (Exception e) { Log.i("ffdj", "related failed: " + e.getClass().getSimpleName()); }
        for (String a : TasteLogic.kin(l, artists)) if (!w.artists.contains(a)) { w.artists.add(a); w.kin = w.heard = true; }
        if (!w.kin && w.artists.size() == 1 && !key) { w.like = ""; w.named = true; } // nobody similar known: just X
    }

    private final Map<String, List<List<String>>> relatives = new HashMap<>(); // io thread

    private List<List<String>> related(String name) throws Exception {
        String k = TasteLogic.fold(name);
        if (relatives.containsKey(k)) return relatives.get(k);
        JSONArray found = deezer("search/artist?limit=5&q=" + java.net.URLEncoder.encode(name, "UTF-8"));
        JSONObject x = null;
        for (int i = 0; i < found.length() && x == null; i++) if (TasteLogic.fold(found.getJSONObject(i).optString("name")).equals(k)) x = found.getJSONObject(i);
        for (int i = 0; i < found.length() && x == null; i++) if (TasteLogic.closest(name, Collections.singletonList(found.getJSONObject(i).optString("name"))) != null) x = found.getJSONObject(i);
        List<List<String>> l = new ArrayList<>();
        if (x == null) return l;
        JSONArray near = deezer("artist/" + x.optLong("id") + "/related?limit=50");
        l.add(names(near));
        List<java.util.concurrent.Future<List<String>>> far = new ArrayList<>();
        for (int i = 0; i < Math.min(8, near.length()); i++) {
            final long id = near.getJSONObject(i).optLong("id");
            far.add(brain.submit(() -> names(deezer("artist/" + id + "/related?limit=20"))));
        }
        for (java.util.concurrent.Future<List<String>> f : far) try { l.add(f.get(5, java.util.concurrent.TimeUnit.SECONDS)); } catch (Exception ignored) {}
        if (!l.get(0).isEmpty()) relatives.put(k, l);
        return l;
    }

    private static JSONArray deezer(String path) throws Exception {
        JSONArray a = new JSONObject(Podcasts.get("https://api.deezer.com/" + path)).optJSONArray("data");
        return a == null ? new JSONArray() : a;
    }

    private static List<String> names(JSONArray a) {
        List<String> r = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) r.add(a.optJSONObject(i) == null ? "" : a.optJSONObject(i).optString("name"));
        return r;
    }

    /** Carries out an answer (called on the io thread). */
    private void land(int a, String s, int before, TasteLogic.Answer r, long t0) {
        remember(s, r);
        main.post(() -> {
            if (a != asking) return;
            thinking = false;
            hush(); // a block may have begun meanwhile
            Log.i("ffdj", "answer music=" + r.music + " " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms");
            final boolean running = active() && started;
            if (!started && before != ap.lists) { end(); return; } // the user chose something else meanwhile
            if (!r.action.isEmpty()) { control(r.action, running); return; }
            if (running && !r.music) { chat(r.none ? r.reply + " Ich lasse es solange weiterlaufen." : r.reply); if (!r.wish.empty()) after(a, s, r.wish, true); return; }
            final int g = ++generation;
            loading = true;
            next = null;
            tell();
            io.execute(() -> {
                adopt(s, r.wish, true, !r.reply.isEmpty());
                Talk t = make(g, TasteLogic.GO_ON, Collections.emptySet(), r.reply.isEmpty() ? "" : r.reply + " ");
                main.post(() -> begin(g, t, before));
            });
        });
    }

    /** Gemini's choice for a wish that plays already: it takes over after the current song, without a word in between (io thread). */
    private void refine(int a, String s, TasteLogic.Answer r, TasteLogic.Wish local) {
        if (r == null || !r.music || r.wish.empty() || !finds(r.wish) || !TasteLogic.holds(local, step)) return;
        main.post(() -> after(a, s, r.wish, false));
    }

    private void after(int a, String s, TasteLogic.Wish w, boolean first) {
        if (a != asking || !active() || !started) return;
        if (loading) { main.postDelayed(() -> after(a, s, w, first), 300); return; }
        loading = true;
        next = null;
        final int g = generation;
        io.execute(() -> {
            adopt(s, w, first, true);
            Talk t = make(g, TasteLogic.GO_ON, Collections.emptySet(), "");
            main.post(() -> swap(g, t));
        });
    }

    private void adopt(String s, TasteLogic.Wish w, boolean first, boolean spoken) {
        wish = w.empty() ? "" : s;
        criteria = w.empty() ? null : w;
        if (criteria != null) lastWish = w;
        fresh = first;
        replied = spoken;
        used = -1;
    }

    private void remember(String s, TasteLogic.Answer r) {
        if (!r.action.isEmpty()) return;
        talked.add(TasteLogic.exchange(s, r));
        if (talked.size() > 3) talked.remove(0);
    }

    private void control(String what, boolean running) {
        if (!running) { if (what.equals(TasteLogic.PAUSE) || what.equals(TasteLogic.NEXT)) end(); else start(); return; }
        switch (what) {
            case TasteLogic.NEXT: show("Das nächste."); ap.next(); break;
            case TasteLogic.PAUSE: show("Pause."); ap.pause(); break;
            case TasteLogic.PLAY: show("Weiter."); ap.play(); break;
            case TasteLogic.AGAIN: more(); break;
            case TasteLogic.TURN: other(false); break;
        }
    }

    /** Says something over the song that plays. */
    private void chat(String s) {
        if (s.isEmpty()) { tell(); return; }
        Talk t = new Talk(generation, Collections.singletonList(ap.current()), title, s);
        t.kind = "";
        now.execute(() -> voiced(Collections.singletonList(t), true));
        say(t);
    }

    /** The song that plays, as the DJ chose it, or null (io thread). */
    private TasteLogic.DjSong here() {
        String id = playingNow();
        for (TasteLogic.Block b : blocks) for (TasteLogic.DjSong s : b.songs) if (s.id.equals(id)) return s;
        return null;
    }

    private boolean finds(TasteLogic.Wish w) {
        try { return !wished(w).isEmpty(); } catch (Exception e) { return false; }
    }

    /** "Mehr davon": the next block stays with this one's theme. */
    void more() {
        if (!active() || !started) return;
        final int g = renew();
        loading = true;
        next = null;
        hush();
        show(bag.of("moretext", "Gern. Davon kommt gleich mehr.", "Bleiben wir dabei.", "Ich lege nach."));
        io.execute(() -> {
            Talk t = make(g, TasteLogic.MORE, Collections.emptySet(), "");
            main.post(() -> swap(g, t));
        });
    }

    /** The block takes the place of everything after the current song. */
    private void swap(int g, Talk t) {
        if (g != generation) return;
        loading = false; tell();
        if (t == null || !NAME.equals(ap.journey) || ap.current() == null) return;
        if (ap.ended()) { begin(g, t, ap.lists); return; }
        notes.clear();
        queue(t); // first: the player reports the new queue at once
        ap.replaceUpcoming(t.tracks);
    }

    /** "Andere Richtung" (or two songs skipped quickly): another kind of music at once. */
    void other(boolean skipped) {
        if (!active() || !started) return;
        final int g = renew();
        final int before = ap.lists;
        loading = true;
        next = null;
        quick = 0;
        hush();
        show(skipped ? "Okay, nicht deins. Ich suche etwas anderes." : bag.of("turntext", "Alles klar, andere Richtung.", "Gut, etwas anderes.", "Dann biegen wir ab."));
        io.execute(() -> {
            Talk t = make(g, skipped ? TasteLogic.SKIPPED : TasteLogic.OTHER, Collections.emptySet(), "");
            main.post(() -> begin(g, t, before));
        });
    }

    void stop() {
        if (active() && started) ap.pause();
        end();
    }

    private void end() {
        renew();
        active = started = loading = false;
        next = null;
        notes.clear();
        hush();
        voice.close();
        tell();
    }

    private String playingId() { return ap.current() == null ? null : ap.current().id(); }

    // ------------------------------------------------------------------ following the player (main thread)

    @Override public void changed(int what) {
        if (!active || !started) return;
        AudioPlayer.Track c = ap.current();
        if (!NAME.equals(ap.journey) || c == null) { end(); return; } // the user plays something else now
        if (ap.silent() && saying != null) hush(); // paused, or a call or another app took the sound
        Talk note = null;
        if (!c.id().equals(lastId)) {
            if (ap.pushedAway != pushed) { quick++; skippedAt = System.currentTimeMillis(); } // two in one block, not only in a row
            pushed = ap.pushedAway;
            lastId = c.id();
            Talk t = saying != null ? saying : waiting;
            if (t != null && !t.first().equals(lastId)) hush(); // the words belonged to the song before
            if (quick >= 2) { other(true); return; }
            note = notes.remove(lastId);
        }
        if (next != null && next.first().equals(c.id())) { Talk t = next; next = null; quick = 0; say(t); }
        else if (note != null && !thinking) { if (note.ready || owned(note)) say(note); else { show(note.fix()); toast(note.text); Log.i("ffdj", "say text only: late"); } } // the voice is late: only the words, nobody talks into the middle of a song
        if (next != null && !next.queued && queued(next.first())) next.queued = true;
        else if (next != null && next.queued && !queued(next.first())) next = null; // taken out of the queue or skipped past
        if (!loading && next == null && ap.upcoming().size() <= 2) {
            loading = true;
            final int g = generation;
            final Set<String> coming = new HashSet<>();
            for (AudioPlayer.Track t : ap.upcoming()) coming.add(t.id());
            io.execute(() -> {
                Talk b = make(g, TasteLogic.GO_ON, coming, "");
                main.post(() -> {
                    if (g != generation) return;
                    loading = false; tell();
                    if (b == null || !NAME.equals(ap.journey)) return;
                    if (ap.ended()) { begin(g, b, ap.lists); return; } // the queue ran out while the block was chosen
                    queue(b); // first: the player reports the new queue at once
                    ap.addAll(b.tracks);
                });
            });
        }
        tell();
    }

    /** The block waits in the queue: words and voice are made while the music plays. */
    private void queue(Talk t) {
        next = t;
        expect(t);
        brain.execute(() -> { // a story may take minutes: nothing else waits for it
            List<Talk> l = new ArrayList<>(Collections.singletonList(t));
            l.addAll(t.notes);
            words(l, true, new HashMap<>());
            talk.execute(() -> voiced(l, false));
        });
        tell();
    }

    private boolean queued(String id) {
        for (AudioPlayer.Track t : ap.upcoming()) if (t.id().equals(id)) return true;
        return false;
    }

    // ------------------------------------------------------------------ choosing (io thread)

    /** `coming`: ids still in the queue, not to be queued a second time when the songs of a wish start over. Null = no connection. */
    private Talk make(int g, int ask, Set<String> coming, String hello) {
        try {
            loadPool();
            boolean turn = ask == TasteLogic.OTHER || ask == TasteLogic.SKIPPED, missed = false, usedUp = false;
            boolean had = !wish.isEmpty();
            if (ask != TasteLogic.GO_ON || fresh) { // it is about what plays now, not about the block that waits behind it
                String id = playingNow();
                for (TasteLogic.Block w : TasteLogic.rewind(blocks, id)) for (TasteLogic.DjSong s : w.songs) played.remove(s.id);
                if (!blocks.isEmpty()) for (TasteLogic.DjSong s : blocks.get(blocks.size() - 1).songs) if (s.id.equals(id)) prev = s;
            }
            if (ask == TasteLogic.SKIPPED && !blocks.isEmpty()) away.add(blocks.get(blocks.size() - 1).family);
            if (turn) { wish = ""; criteria = lastWish = null; }
            String playing = playingNow();
            java.util.function.ToDoubleFunction<TasteLogic.Cand> keep = c -> Taste.keep(jf, c.id);
            java.util.Random rnd = new java.util.Random();
            TasteLogic.Block b = null;
            if (!wish.isEmpty()) {
                List<TasteLogic.DjSong> all = wished(criteria), fits = unheard(all, playing);
                final int exact = step;
                if (!fresh && fits.isEmpty()) for (int st : TasteLogic.steps(criteria)) { // used up: the next looser step, said aloud below
                    if (criteria.named && (exact & TasteLogic.BY_ARTIST) != 0 && (st & TasteLogic.BY_ARTIST) == 0) break; // Queen stays Queen
                    fits = unheard(by(criteria, st), playing);
                    if (!fits.isEmpty()) { step = st; break; }
                }
                if (fits.isEmpty() && (fresh || all.size() >= 8)) { // all of it played: from the top again, never silently something else
                    step = exact;
                    for (TasteLogic.DjSong s : all) played.remove(s.id);
                    fits = unheard(all, playing);
                    fits.removeIf(s -> coming.contains(s.id));
                }
                final TasteLogic.Wish w = criteria;
                b = TasteLogic.wishBlock(fits, aff, c -> keep.applyAsDouble(c) * w.rank(c.artist), prev, rnd);
                if (b != null && fresh && (w.named || w.has())) for (TasteLogic.DjSong s : fits) if (w.named ? TasteLogic.names(wish, s.title) : TasteLogic.fold(s.artist).equals(TasteLogic.fold(w.artists.get(0)))) { // the song that was named, or X himself, opens
                    b.songs.removeIf(o -> o.id.equals(s.id));
                    b.songs.add(0, s);
                    break;
                }
                if (b == null) { missed = all.isEmpty(); usedUp = !missed; wish = ""; criteria = null; } // said aloud below
            }
            if (b == null) {
                List<TasteLogic.DjSong> free = unheard(pool, playing);
                if (free.size() < 4) { played.clear(); free = unheard(pool, playing); } // a small library: start over
                b = TasteLogic.block(free, aff, keep, blocks, prev, away, ask, Taste.today(), rnd);
            }
            if (b == null) return null;
            Map<String, JSONObject> full = new HashMap<>();
            List<String> ids = new ArrayList<>();
            for (TasteLogic.DjSong s : b.songs) ids.add(s.id);
            for (JSONObject o : Taste.byIds(api, jf, ids)) full.put(o.optString("Id"), o);
            List<AudioPlayer.Track> tracks = new ArrayList<>();
            b.songs.removeIf(s -> !full.containsKey(s.id));
            for (TasteLogic.DjSong s : b.songs) { tracks.add(AudioPlayer.Track.of(full.get(s.id))); played.add(s.id); }
            if (tracks.isEmpty()) return null;
            prev = b.songs.get(b.songs.size() - 1);
            int part = Taste.part();
            long today = Taste.today();
            boolean wished = b.kind == TasteLogic.WISH;
            List<Integer> steps = wished ? TasteLogic.steps(criteria) : null;
            String lead = hello + (wished && fresh ? TasteLogic.opening(criteria, step, replied, bag)
                    : wished && used >= 0 && steps.indexOf(step) > steps.indexOf(used) ? TasteLogic.looser(criteria, used, step, bag) : TasteLogic.lead(ask, had, missed, usedUp, bag));
            if (wished) used = step;
            Talk t = new Talk(g, tracks, TasteLogic.title(b, part), TasteLogic.speakable(lead + TasteLogic.announce(b, part, today, bag)));
            t.song = b.songs.get(0);
            t.lead = TasteLogic.speakable(lead.substring(hello.length()));
            if (wished && fresh && steps.indexOf(step) == 0) t.kind = "wunsch"; // "Wird gemacht!" only when it is
            for (int i : TasteLogic.told(tells(), tracks.size(), rnd)) {
                TasteLogic.DjSong s = b.songs.get(i);
                Talk n = new Talk(g, Collections.singletonList(tracks.get(i)), t.title, TasteLogic.note(s, b.songs.get(i - 1), today, bag));
                n.song = s;
                n.round = t;
                t.notes.add(n);
            }
            blocks.add(b);
            fresh = false;
            Log.i("ffdj", "block kind=" + b.kind + " songs=" + tracks.size());
            return t;
        } catch (Exception e) { Log.i("ffdj", "block failed: " + e.getClass().getSimpleName()); return null; }
    }

    private String playingNow() { AudioPlayer.Track t = ap.current(); return t == null ? "" : t.id(); }

    /** What this session has not played yet. */
    private List<TasteLogic.DjSong> unheard(List<TasteLogic.DjSong> l, String playing) {
        List<TasteLogic.DjSong> r = new ArrayList<>(l);
        r.removeIf(s -> played.contains(s.id) || playing.equals(s.id));
        return r;
    }

    /** About a thousand songs to choose from, in short form: liked, often heard, long not heard, never heard, and by chance. */
    private void loadPool() throws Exception {
        if (pool != null && !pool.isEmpty() && android.os.SystemClock.elapsedRealtime() - poolAt < POOL_MS) return;
        List<String> day = Taste.top(jf, Taste.part(), 60);
        String[] q = {"&Filters=IsFavorite&SortBy=Random&Limit=200", "&Filters=IsPlayed&SortBy=PlayCount&SortOrder=Descending&Limit=250",
                "&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Ascending&Limit=250", "&Filters=IsUnplayed&SortBy=Random&Limit=350", "&SortBy=Random&Limit=350",
                day.isEmpty() ? null : "&Ids=" + String.join(",", day)};
        ExecutorService ex = Executors.newFixedThreadPool(3);
        Map<String, TasteLogic.DjSong> all = new java.util.LinkedHashMap<>();
        try {
            List<Future<List<TasteLogic.DjSong>>> f = new ArrayList<>();
            for (String s : q) if (s != null) f.add(ex.submit(() -> songs(s)));
            Exception bad = null;
            int ok = 0;
            for (int i = 0; i < f.size(); i++) {
                try { for (TasteLogic.DjSong s : f.get(i).get()) all.putIfAbsent(s.id, s); ok++; } catch (java.util.concurrent.ExecutionException e) { bad = e; }
                if (i == 1) aff = TasteLogic.affinity(new ArrayList<TasteLogic.Cand>(all.values())); // favourites and the most played
            }
            if (ok == 0) throw bad;
        } finally { ex.shutdown(); }
        String known = joined("&Artists=", topArtists(12)); // unknown songs by known artists: the best discoveries
        if (!known.isEmpty()) try { for (TasteLogic.DjSong s : songs(known + "&Filters=IsUnplayed&SortBy=Random&Limit=200")) all.putIfAbsent(s.id, s); } catch (Exception ignored) {}
        pool = new ArrayList<>(all.values());
        poolAt = android.os.SystemClock.elapsedRealtime();
        Log.i("ffdj", "pool " + pool.size());
    }

    private List<String> topArtists(int n) {
        List<Map.Entry<String, Double>> l = new ArrayList<>(aff.entrySet());
        l.removeIf(e -> !e.getKey().startsWith("a:") || e.getKey().length() < 3);
        l.sort((x, y) -> Double.compare(y.getValue(), x.getValue()));
        List<String> r = new ArrayList<>();
        for (int i = 0; i < Math.min(n, l.size()); i++) r.add(l.get(i).getKey().substring(2));
        return r;
    }

    /** Songs of a query without the technical details (those come for the chosen ones); no jingles, no hour-long files. */
    private List<TasteLogic.DjSong> songs(String query) throws Exception {
        Set<String> now = new HashSet<>(Taste.top(jf, Taste.part(), 60));
        List<TasteLogic.DjSong> r = new ArrayList<>();
        for (JSONObject o : Taste.once(api.list("/Items?userId=" + user + "&IncludeItemTypes=Audio&Recursive=true" + query + "&Fields=Genres&EnableImages=false"))) {
            long sec = o.optLong("RunTimeTicks") / 10_000_000;
            if (sec < 60 || sec > 12 * 60) continue;
            JSONObject u = o.optJSONObject("UserData");
            String id = o.optString("Id");
            int here = Taste.plays(jf, id); // heard on this device: the server may not know
            r.add(new TasteLogic.DjSong(id, Taste.artist(o), strings(o.optJSONArray("Genres")), o.optString("Name"), o.optString("Album"), o.optInt("ProductionYear"),
                    Math.max(here, u == null ? 0 : u.optInt("PlayCount")), u == null ? 0 : day(u.optString("LastPlayedDate")), Taste.last(jf, id), u != null && u.optBoolean("IsFavorite"), now.contains(id)));
        }
        return r;
    }

    private static long day(String iso) {
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return Math.max(0, f.parse(iso).getTime() / 86_400_000L);
        } catch (Exception e) { return 0; }
    }

    /** The library songs that fit, by the first of TasteLogic.steps() that finds any (`step` = which). */
    private List<TasteLogic.DjSong> wished(TasteLogic.Wish w) throws Exception {
        for (int st : TasteLogic.steps(w)) {
            List<TasteLogic.DjSong> l = by(w, st);
            if (!l.isEmpty()) { step = st; Log.i("ffdj", "found " + l.size() + " by " + st); return l; }
        }
        return new ArrayList<>();
    }

    private List<TasteLogic.DjSong> by(TasteLogic.Wish w, int st) throws Exception {
        List<TasteLogic.DjSong> l = songs(((st & TasteLogic.BY_ARTIST) == 0 ? "" : joined("&Artists=", w.artists)) + ((st & TasteLogic.BY_GENRE) == 0 ? "" : joined("&Genres=", w.genres))
                + ((st & TasteLogic.BY_YEAR) == 0 ? "" : "&Years=" + TasteLogic.years(w.from, w.to)) + ((st & TasteLogic.BY_HEART) == 0 ? "" : "&Filters=IsFavorite") + "&SortBy=Random&Limit=200");
        l.removeIf(s -> !w.allows(s));
        return l;
    }

    private static String joined(String param, List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String s : l) b.append(b.length() == 0 ? param : "%7C").append(TasteLogic.enc(s));
        return b.toString();
    }

    /** Genre and artist names of all music libraries; each kept only once it is there. */
    private void loadLibrary() {
        if (genres == null || genres.isEmpty()) {
            genres = new ArrayList<>();
            try { for (JSONObject o : api.list("/MusicGenres?userId=" + user + "&Recursive=true")) genres.add(o.optString("Name")); }
            catch (Exception e) { Log.i("ffdj", "genres failed: " + e.getClass().getSimpleName()); }
        }
        if (artists == null || artists.isEmpty()) {
            artists = new ArrayList<>();
            try { for (JSONObject o : api.list("/Artists?userId=" + user + "&SortBy=SortName&EnableUserData=false&EnableImages=false&Limit=8000")) { artists.add(o.optString("Name")); artistIds.put(o.optString("Name"), o.optString("Id")); } }
            catch (Exception e) { Log.i("ffdj", "artists failed: " + e.getClass().getSimpleName()); }
        }
    }

    // ------------------------------------------------------------------ Gemini (optional)

    private static JSONObject type(String t) throws Exception { return new JSONObject().put("type", t); }

    private static JSONObject arrayOf(String t) throws Exception { return type("ARRAY").put("items", type(t)); }

    private static final int STORIES_HOUR = 4;

    private synchronized boolean may(int hour) {
        String t = TasteLogic.asked(jf.prefs.getString("djAsks", ""), System.currentTimeMillis(), hour);
        if (t != null) jf.prefs.edit().putString("djAsks", t).putInt(DjHome.ASKED, jf.prefs.getInt(DjHome.ASKED, 0) + 1).apply(); // the service counts them too: usually it is the same quota
        return t != null;
    }

    /** Stories by Gemini for songs nobody has any for yet, with this device's key: the answer as text, null without one. One request, at most one more by the second model. */
    private String write(String prompt, JSONObject schema) throws Lyrics.Refused {
        for (String m : new String[] {"gemini-3.1-flash-lite", "gemini-flash-lite-latest"}) {
            if (!may(STORIES_HOUR)) return null;
            try { return Lyrics.geminiAsk(prompt, schema, key(), m, false, 60_000); }
            catch (Exception e) {
                String w = String.valueOf(e.getMessage());
                Log.i("ffdj", "stories " + m + " " + (w.startsWith("HTTP ") ? w : e.getClass().getSimpleName()));
                if (w.endsWith(" key") || w.startsWith("HTTP 403")) return null;
                if (w.startsWith("HTTP 429") && e instanceof Lyrics.Refused) { jf.prefs.edit().putLong("djRest", System.currentTimeMillis() + 3_600_000L).apply(); throw (Lyrics.Refused) e; }
            }
        }
        return null;
    }

    /** Whether this device may ask Gemini for stories now: not while somebody presses on, not after it was refused. */
    private boolean free() {
        long t = System.currentTimeMillis();
        return !key().isEmpty() && t - skippedAt > 20_000 && t > jf.prefs.getLong("djRest", 0) && TasteLogic.asked(jf.prefs.getString("djAsks", ""), t, STORIES_HOUR) != null;
    }

    /** The answer object, or null without a key, without an answer in time or when the DJ has asked enough. */
    private JSONObject ask(String prompt, JSONObject schema, int maxMs) {
        final String key = key();
        if (key.isEmpty() || schema == null) return null;
        long t = android.os.SystemClock.elapsedRealtime();
        String how = "ok";
        try { return new JSONObject(Lyrics.geminiQuick(prompt, schema, key, maxMs, 2, 3500, () -> may(TasteLogic.ASKS_HOUR))); }
        catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            how = m.startsWith("HTTP ") ? m : e.getClass().getSimpleName();
            return null;
        } finally { Log.i("ffdj", "gemini " + (android.os.SystemClock.elapsedRealtime() - t) + " ms " + how); }
    }

    /** The fields TasteLogic.question() describes. */
    private static JSONObject answerSchema() {
        try {
            JSONObject p = new JSONObject();
            for (String k : new String[] {"art", "aktion", "antwort", "vorbild"}) p.put(k, type("STRING"));
            for (String k : new String[] {"vorbild_ist_kuenstler", "nur_diese", "lieblinge"}) p.put(k, type("BOOLEAN"));
            for (String k : new String[] {"kuenstler", "aehnliche", "genres", "ohne"}) p.put(k, arrayOf("STRING"));
            for (String k : new String[] {"von", "bis"}) p.put(k, type("INTEGER"));
            p.getJSONObject("art").put("enum", new JSONArray().put("musik").put("frage").put("plauderei").put("steuerung"));
            return type("OBJECT").put("properties", p).put("required", new JSONArray().put("art").put("antwort"));
        } catch (Exception e) { return null; }
    }

    private static Map<String, Object> map(JSONObject o) {
        Map<String, Object> m = new HashMap<>();
        for (java.util.Iterator<String> i = o.keys(); i.hasNext(); ) { String k = i.next(); Object v = o.opt(k); m.put(k, v instanceof JSONArray ? strings((JSONArray) v) : v); }
        return m;
    }

    /** The service's stories take the place of the library's sentences ; `l`: the first song's comes after the announcement of its block.
     * `ask`: takes the time to have missing ones written. The ids still without one are returned, `told` takes the others. Off the main thread. */
    private Set<String> words(List<Talk> l, boolean ask, Map<String, String> told) {
        Set<String> open = new HashSet<>();
        if (l.isEmpty() || l.get(0).gen != generation) return open;
        List<TasteLogic.DjSong> songs = new ArrayList<>();
        for (Talk t : l) if (t.song != null && (t.round != t || tells() == 0)) songs.add(t.song);
        final int g = l.get(0).gen;
        told.putAll(home.stories(songs, ask && free(), () -> g == generation && System.currentTimeMillis() - skippedAt > 20_000, this::write, open));
        for (Talk t : l) {
            String s = t.song == null ? null : told.get(t.song.id);
            if (s == null) continue;
            String shown = TasteLogic.speakable(s);
            t.shown = shown;
            if (t.round != t) t.word(TasteLogic.framed(shown, t.song, Taste.today(), bag), s);
            else if (t.text.length() + s.length() < 480) t.word(t.text + " " + shown, s); // more has no room on the phone
        }
        Log.i("ffdj", "stories " + told.size() + " of " + songs.size());
        return open;
    }

    /** The block that plays has its words and sound; stories written meanwhile replace those of songs still to come. Only with the own voice: another request to Gemini for the sound is not worth it, the next time they are there. */
    private void better(List<Talk> l, Set<String> open, Map<String, String> before) {
        List<TasteLogic.DjSong> songs = new ArrayList<>();
        for (Talk t : l) if (open.contains(t.song.id)) songs.add(t.song);
        final int g = l.get(0).gen;
        Map<String, String> told = home.stories(songs, true, () -> g == generation && System.currentTimeMillis() - skippedAt > 20_000, this::write, new HashSet<>());
        for (Talk t : l) {
            String s = told.get(t.song.id);
            if (s == null || s.equals(before.get(t.song.id)) || g != generation || t.fixed) continue;
            String text = TasteLogic.framed(TasteLogic.speakable(s), t.song, Taste.today(), bag);
            String shown = TasteLogic.speakable(s);
            DjVoice.Clip c = voice() && t.round.by == 3 ? voice.song(t.intro(), s, shown, home, home.voice(), true, true, () -> g == generation && !t.fixed) : null;
            if (c != null || !voice()) main.post(() -> { if (!t.fixed) { t.shown = shown; t.word(text, s); t.clip = c; t.ready = true; } });
        }
    }

    private static List<String> strings(JSONArray a) {
        List<String> r = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) r.add(a.optString(i));
        return r;
    }

    // ------------------------------------------------------------------ talking

    /** The sound of several texts, all in one request. `urgent`: the music plays already. */
    private void voiced(List<Talk> l, boolean urgent) {
        if (l.isEmpty() || l.get(0).gen != generation) return;
        List<String> texts = new ArrayList<>();
        for (Talk t : l) texts.add(t.text);
        final int g = l.get(0).gen;
        final Talk round = l.get(0).round;
        if (voice() && (round.by == 3 || round.by == 0 && DjVoice.own(jf.prefs))) {
            String v = home.voice();
            if (!v.isEmpty() || round.by == 3) {
                round.by = 3; // nobody else speaks beside it, what it has not spoken in time gets a fixed sentence of its own (say)
                for (Talk t : l) {
                    DjVoice.Clip x = urgent || v.isEmpty() ? null : spoken(t, v, false, () -> g == generation && !t.fixed);
                    t.why = v.isEmpty() ? "own gone" : voice.state;
                    if (x != null || urgent || v.isEmpty()) done(t, x);
                    else brain.execute(() -> done(t, spoken(t, v, true, () -> g == generation && !t.fixed)));
                }
                return;
            }
        }
        boolean calm = System.currentTimeMillis() - skippedAt > 20_000;
        DjVoice.Clip[] c = voice() && round.by != 2 ? voice.gemini(texts, sound(), calm ? key() : "", urgent, () -> g == generation) : new DjVoice.Clip[l.size()];
        for (DjVoice.Clip x : c) if (x != null) round.by = 1;
        String why = !voice() ? "voice off" : round.by == 2 ? "round has the device" : voice.state;
        for (int i = 0; i < c.length; i++) {
            if (c[i] == null) l.get(i).why = why;
            if (c[i] == null && voice() && round.by != 1 && g == generation) {
                c[i] = voice.device(texts.get(i));
                if (c[i] != null) round.by = 2; else l.get(i).why += ", no German voice";
            }
            done(l.get(i), c[i]);
        }
    }

    /** Whether the own voice speaks here, and so no other one. */
    private boolean owned(Talk t) { return voice() && (t.round.by == 3 || t.round.by == 0 && DjVoice.own(jf.prefs) && !home.speaks().isEmpty()); }

    /** In the own service's voice: a song by name with its story, an answer as it is written. */
    private DjVoice.Clip spoken(Talk t, String version, boolean wait, java.util.function.BooleanSupplier wanted) {
        return t.song == null ? voice.own(t.text, home, version, wait, wanted) : voice.song(t.intro(), t.story(), t.shown, home, version, wait, wait, wanted);
    }

    /** The voice was not ready when the song began: it speaks as soon as it is, while the song still has some time to go. */
    private void late(Talk t) {
        final String id = playingId();
        final java.util.function.BooleanSupplier on = () -> t.gen == generation && voice() && id != null && id.equals(playingId());
        brain.execute(() -> {
            String v = home.voice();
            DjVoice.Clip c = v.isEmpty() ? null : t.song == null ? voice.own(t.text, home, v, true, on) : voice.song(t.intro(), t.story(), t.shown, home, v, true, false, on);
            if (c != null) main.post(() -> speakLate(t, c, on, 0));
        });
    }

    private void speakLate(Talk t, DjVoice.Clip c, java.util.function.BooleanSupplier on, int tries) {
        if (!on.getAsBoolean() || ap.silent() || ap.durationMs() - ap.positionMs() < c.ms() + 12_000) return;
        if (saying != null) { if (tries < 20) main.postDelayed(() -> speakLate(t, c, on, tries + 1), 1000); return; } // after what is being said
        Log.i("ffdj", "say late " + c.by);
        if (c.said != null) show(c.said);
        saying = t;
        ap.setSpeech(QUIET);
        sound(c, this::hush);
    }

    private void done(Talk t, DjVoice.Clip c) {
        main.post(() -> {
            if (t.ready) return;
            t.clip = c;
            t.ready = true;
            if (waiting == t) say(t);
        });
    }

    private void sound(DjVoice.Clip c, Runnable end) {
        main.removeCallbacks(loud);
        main.postDelayed(loud, c.ms() + 8000); // a sound that never reports its end must not leave the music low
        voice.play(c, end);
        tell();
    }

    /** Main thread, as the first song of `t` begins. */
    private void say(Talk t) {
        if (t.song != null && System.currentTimeMillis() - t.made > OLD_MS) { // made before a long pause: the time of day in it is wrong now
            Talk n = new Talk(generation, t.tracks, "", TasteLogic.note(t.song, null, Taste.today(), bag));
            now.execute(() -> voiced(Collections.singletonList(n), true));
            say(n);
            return;
        }
        title = t.title;
        t.fix();
        final boolean mine = owned(t);
        // with the own voice the screen shows what is heard, nothing else; an answer has no song and stays as it is
        show(mine && t.song != null ? t.clip != null && t.clip.said != null ? t.clip.said : t.intro() : t.text);
        if (!t.text.equals(said.isEmpty() ? "" : said.get(said.size() - 1))) said.add(t.text);
        if (said.size() > 6) said.remove(0);
        waiting = null;
        if (!voice()) return;
        if (t.clip == null && owned(t)) { // its name is on the screen, and the same voice says something it has ready
            String f = home.fixed(t.kind, bag);
            late(t);
            if (f == null) return;
            now.execute(() -> {
                DjVoice.Clip c = voice.own(f, home, home.speaks(), false, () -> t.gen == generation);
                main.post(() -> {
                    if (t.gen != generation || saying != null || ap.silent() || !t.first().equals(playingId())) return;
                    if (c == null) return;
                    Log.i("ffdj", "say fixed: " + t.why);
                    if (t.song != null && t.lead.isEmpty()) show(f); // the answer to a wish stays to be read, it is said next
                    saying = t;
                    ap.setSpeech(QUIET);
                    sound(c, this::hush);
                });
            });
            return;
        }
        if (!t.ready) { // the voice is not there yet: the text is, and has to do when it takes too long
            waiting = t;
            main.postDelayed(() -> { if (waiting == t) { waiting = null; Log.i("ffdj", "say text only: late"); toast(t.text); } }, TOO_LATE_MS);
            return;
        }
        if (t.clip == null) {
            Log.i("ffdj", "say text only: " + t.why);
            toast(t.text);
            String why = voice.why(key());
            if (!why.isEmpty()) Toast.makeText(app, why, Toast.LENGTH_LONG).show();
            return;
        }
        if (ap.silent() || !t.first().equals(playingId())) return;
        Log.i("ffdj", "say " + t.clip.by + (t.why.isEmpty() ? "" : ": " + t.why));
        saying = t;
        ap.setSpeech(QUIET);
        sound(t.clip, this::hush);
    }

    private final Runnable loud = this::hush;

    /** Ends whatever is being said or waits to be said; the music always comes back. */
    private void hush() {
        main.removeCallbacks(loud);
        waiting = null;
        boolean spoke = saying != null;
        saying = null;
        voice.stop();
        ap.setSpeech(1f);
        if (spoke) tell();
    }

    private void show(String s) { text = s; shownAt = System.currentTimeMillis(); tell(); }

    /** Only where the DJ page does not show it anyway. */
    private void toast(String s) { if (page == null) Toast.makeText(app, s, Toast.LENGTH_LONG).show(); }
}
