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
 * block what TasteLogic.facts() says plus sometimes a short part of the artist's or album's description; never an address, a user name
 * or an id. Its answer is only text and a choice: the only commands are those of TasteLogic.action(). What can be found without Gemini
 * starts at once; Gemini's choice then replaces the songs after the current one.
 *
 * A word to every song ("DJ erzählt"): made with the announcement of the block, one Gemini request for the words (one more with web search
 * where the key may do that) and one for the sound, long before the songs come. Free speech requests are few: about ten a day and model.
 */
final class Dj implements AudioPlayer.Listener {
    static final String NAME = "DJ"; // the queue title: any other playList() clears it and ends the DJ
    private static final float QUIET = .16f; // the music under the voice
    private static final long TOO_LATE_MS = 14_000, POOL_MS = 45 * 60_000L, OLD_MS = 2 * 3_600_000L; // "Die Nacht gehört uns" is not true any more in the morning

    private static final int WAIT_MS = 6000; // for an answer; later ones are dropped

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
    private int pushed, quick;       // songs pushed away in this block
    private final Map<String, Talk> notes = new HashMap<>(); // main thread: what is said to a coming song, by its id

    /** One block with what is said before it. */
    private static final class Talk {
        final int gen;
        final List<AudioPlayer.Track> tracks;
        final String title, lead, facts;
        volatile String text;
        private boolean fixed;  // on screen or being spoken: the text stays (guarded by this)
        DjVoice.Clip clip;      // main thread
        boolean queued;         // main thread: seen in the queue
        boolean ready;          // main thread: clip is final, null = only text
        TasteLogic.DjSong song; // the (first) song it is about, null in a chat
        boolean fact;           // main thread: from the web or a description, not to be told again
        final List<Talk> notes = new ArrayList<>(); // to the other songs of the block
        final long made = System.currentTimeMillis();
        Talk round = this;      // the block it belongs to
        private volatile int by; // for a round: 1 = Gemini speaks, 2 = the device; it stays with one voice, what that one cannot say is only shown
        volatile String why = "";
        Talk(int gen, List<AudioPlayer.Track> tracks, String title, String lead, String text, String facts) {
            this.gen = gen; this.tracks = tracks; this.title = title; this.lead = lead; this.text = text; this.facts = facts;
        }
        String first() { return tracks.get(0).id(); }
        synchronized String fix() { fixed = true; return text; }
        synchronized void word(String s) { if (!fixed) text = s; }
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
    float level() { return voice.level(); }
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

    private String sound() { return DjVoice.SOUNDS[Math.max(0, Math.min(DjVoice.SOUNDS.length - 1, jf.prefs.getInt(DjVoice.SOUND, 0)))]; }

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
            main.post(() -> begin(g, t, before));
            loadLibrary(); // so that the first wish needs no time for it
            if (voice()) voice.ready(); // looks for a German voice of the device before one is needed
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
        ap.playJourney(t.tracks, NAME); // a cut, not "next": the song before was not turned down
        now.execute(() -> prepare(t, true));
        notes.clear();
        expect(t);
        if (!t.notes.isEmpty()) talk.execute(() -> { words(t, false); voiced(t.notes, false); });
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
            kin(local);
            boolean sure = TasteLogic.clear(local, s) && finds(local), key = !key().isEmpty();
            Log.i("ffdj", "wish local=" + sure + " " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms");
            if (a != asking) return;
            String q = !key || sure && exact ? null : TasteLogic.question(s, talked, here, Taste.part(), Taste.today(),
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
        if (r != null) x.reply = r.reply;
        boolean asks = r == null && TasteLogic.asks(s);
        if (!asks && !local.empty() && finds(local)) { x.none = false; x.music = true; x.wish = local; return x; }
        if (!asks && r == null && TasteLogic.anything(s)) { x.none = false; x.music = x.any = true; return x; }
        if (pool == null || artists.isEmpty()) { x.reply = "Ich erreiche den Server gerade nicht."; return x; }
        x.reply = (x.reply + " " + TasteLogic.sorry(asks ? new TasteLogic.Wish() : r != null ? r.wish : local, key, bag)).trim();
        return x;
    }

    /** "Wie X" without Gemini: X with the artists the server lists as similar (it goes by genres). */
    private void kin(TasteLogic.Wish w) {
        if (!w.has() || w.heard) return;
        try {
            for (JSONObject o : api.list("/Artists/" + artistIds.get(w.like) + "/Similar?userId=" + user + "&Limit=20"))
                if (artists.contains(o.optString("Name")) && !w.artists.contains(o.optString("Name"))) w.artists.add(o.optString("Name"));
        } catch (Exception e) { Log.i("ffdj", "similar failed: " + e.getClass().getSimpleName()); }
        if (w.artists.size() == 1) { w.like = ""; w.named = true; } // nobody similar known: just X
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
        Talk t = new Talk(generation, Collections.singletonList(ap.current()), title, "", s, "");
        now.execute(() -> prepare(t, true));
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
            if (ap.pushedAway != pushed) quick++; // two in one block, not only in a row
            pushed = ap.pushedAway;
            lastId = c.id();
            Talk t = saying != null ? saying : waiting;
            if (t != null && !t.first().equals(lastId)) hush(); // the words belonged to the song before
            if (quick >= 2) { other(true); return; }
            note = notes.remove(lastId);
        }
        if (next != null && next.first().equals(c.id())) { Talk t = next; next = null; quick = 0; say(t); }
        else if (note != null && !thinking) { if (note.ready) say(note); else { show(note.fix()); toast(note.text); Log.i("ffdj", "say text only: late"); } } // the voice is late: only the words, nobody talks into the middle of a song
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
        talk.execute(() -> prepare(t, false));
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
            Talk t = new Talk(g, tracks, TasteLogic.title(b, part), lead, TasteLogic.speakable(lead + TasteLogic.announce(b, part, today, bag)),
                    TasteLogic.facts(b, part, today, wish) + (wished ? TasteLogic.basis(criteria, step) : ""));
            t.song = b.songs.get(0);
            for (int i : TasteLogic.told(tells(), tracks.size(), rnd)) {
                TasteLogic.DjSong s = b.songs.get(i);
                Talk n = new Talk(g, Collections.singletonList(tracks.get(i)), t.title, "", TasteLogic.note(s, b.songs.get(i - 1), today, bag), TasteLogic.line(s, today));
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

    /** The answer object, or null without a key or without an answer in time. */
    private JSONObject ask(String prompt, JSONObject schema, int maxMs) {
        final String key = key();
        if (key.isEmpty() || schema == null) return null;
        long t = android.os.SystemClock.elapsedRealtime();
        String how = "ok";
        try { return new JSONObject(Lyrics.geminiQuick(prompt, schema, key, maxMs)); }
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

    /** The answer of the first model that has one, one after the other: nobody waits, and the free requests are few. */
    private JSONObject askCalm(String prompt, JSONObject schema) {
        for (String m : new String[] {"gemini-3.1-flash-lite", "gemini-flash-lite-latest", "gemini-3.6-flash"}) {
            long t = android.os.SystemClock.elapsedRealtime();
            String how = "ok";
            try { return new JSONObject(Lyrics.geminiAsk(prompt, schema, key(), m, false, 30_000)); }
            catch (Exception e) {
                String w = String.valueOf(e.getMessage());
                how = w.startsWith("HTTP ") ? w : e.getClass().getSimpleName();
                if (w.endsWith(" key") || w.startsWith("HTTP 403")) return null;
            } finally { Log.i("ffdj", "words " + m + " " + (android.os.SystemClock.elapsedRealtime() - t) + " ms " + how); }
        }
        return null;
    }

    /**
     * The words of a block by Gemini: its announcement (`whole`) and the sentences to the other songs, all in one request (talk thread).
     * What is missing, repeats itself or does not follow from the data stays as it is: made from the library alone.
     */
    private void words(Talk t, boolean whole) {
        if (key().isEmpty() || t.gen != generation || !whole && t.notes.isEmpty()) return;
        List<Talk> songs = new ArrayList<>(t.notes);
        if (whole && tells() == 0) songs.add(0, t);
        Map<String, String> about = about(t), told = told();
        Map<Talk, String> web = web(songs, told);
        List<String> before = new ArrayList<>(Arrays.asList(said.toArray(new String[0])));
        List<Talk> open = new ArrayList<>(t.notes);
        for (Talk n : t.notes) if (web.containsKey(n)) { word(n, web.get(n), true); before.add(web.get(n)); open.remove(n); }
        if (!whole && open.isEmpty()) return;
        try {
            StringBuilder list = new StringBuilder();
            for (int i = 0; i < open.size(); i++) { Talk n = open.get(i); list.append(TasteLogic.song(i + 1, n.facts, about.getOrDefault(n.first(), ""), told.getOrDefault(n.first(), ""))); }
            JSONObject p = new JSONObject();
            List<String> last = before.subList(Math.max(0, before.size() - 6), before.size());
            String first = "", angle = "", prompt;
            if (whole) {
                p.put("ansage", type("STRING"));
                String fact = web.getOrDefault(t, ""), story = about.getOrDefault(t.first(), "");
                angle = TasteLogic.angle(!story.isEmpty() || !fact.isEmpty(), bag);
                first = !fact.isEmpty() ? "\nBelegter Fakt zum ersten Lied, bau ihn ein: " + fact : angle.equals(TasteLogic.STORY) ? "\nHintergrund zum ersten Lied (Auszug): " + story : "";
                prompt = TasteLogic.wording(t.facts, first, t.lead, angle, last);
            } else prompt = TasteLogic.wording(t.facts, "", "", "", last) + "\nDie Ansage gibt es schon, es fehlen nur die Sätze zu den Liedern.";
            if (!open.isEmpty()) {
                p.put("lieder", type("ARRAY").put("items", type("OBJECT").put("properties", new JSONObject().put("nr", type("INTEGER")).put("satz", type("STRING"))).put("required", new JSONArray().put("nr").put("satz"))));
                prompt += TasteLogic.notes(list.toString());
            }
            JSONObject o = askCalm(prompt, type("OBJECT").put("properties", p).put("required", p.names()));
            if (o == null) return;
            int good = 0;
            if (whole) {
                String s = TasteLogic.checked(o.optString("ansage"), t.facts + first + t.lead);
                if (s != null && !TasteLogic.repeats(s, before)) { word(t, s, web.containsKey(t) || angle.equals(TasteLogic.STORY)); before.add(s); good++; }
            }
            JSONArray l = o.optJSONArray("lieder");
            for (int i = 0; l != null && i < l.length(); i++) {
                JSONObject x = l.optJSONObject(i);
                int nr = x == null ? 0 : x.optInt("nr");
                if (nr < 1 || nr > open.size()) continue;
                Talk n = open.get(nr - 1);
                String story = about.getOrDefault(n.first(), ""), s = TasteLogic.remark(x.optString("satz"));
                if (s != null) s = TasteLogic.checked(s, n.facts + story); // only the numbers of this very song
                if (s == null || TasteLogic.repeats(s, before) || TasteLogic.same(s, told.getOrDefault(n.first(), ""))) continue;
                word(n, s, !story.isEmpty());
                before.add(s);
                good++;
            }
            Log.i("ffdj", "words " + good + " of " + (open.size() + (whole ? 1 : 0)) + ", web " + web.size());
        } catch (Exception e) { Log.i("ffdj", "words failed: " + e.getClass().getSimpleName()); }
    }

    private void word(Talk t, String s, boolean fact) { t.word(s); if (fact) main.post(() -> t.fact = t.text.equals(s)); }

    /** Facts from the web, each with a source; empty when the key may not search. One request for all songs. */
    private Map<Talk, String> web(List<Talk> songs, Map<String, String> told) {
        Map<Talk, String> r = new HashMap<>();
        if (songs.isEmpty()) return r;
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < songs.size(); i++) { TasteLogic.DjSong s = songs.get(i).song; list.append(TasteLogic.song(i + 1, TasteLogic.cut(s.title, 80) + " | " + TasteLogic.cut(s.artist, 60), "", told.getOrDefault(s.id, ""))); }
        for (String m : new String[] {"gemini-flash-latest", "gemini-2.5-flash-lite"}) { // the second is the only one with free search (December 2026), and only for keys that used 2.5 before
            long now = System.currentTimeMillis();
            if (now < jf.prefs.getLong("djWeb+" + m, 0)) continue;
            String how = "ok";
            try {
                JSONObject c = Lyrics.geminiWeb(TasteLogic.research(list.toString()), key(), m, 40_000), g = c.optJSONObject("groundingMetadata");
                StringBuilder text = new StringBuilder();
                JSONArray p = c.getJSONObject("content").getJSONArray("parts"), sup = g == null ? null : g.optJSONArray("groundingSupports");
                for (int i = 0; i < p.length(); i++) text.append(p.getJSONObject(i).optString("text"));
                List<String> sure = new ArrayList<>();
                for (int i = 0; sup != null && i < sup.length(); i++) {
                    JSONObject x = sup.getJSONObject(i);
                    JSONArray from = x.optJSONArray("groundingChunkIndices");
                    if (from != null && from.length() > 0 && x.optJSONObject("segment") != null) sure.add(x.getJSONObject("segment").optString("text"));
                }
                for (Map.Entry<Integer, String> e : TasteLogic.numbered(text.toString()).entrySet()) {
                    if (e.getKey() < 1 || e.getKey() > songs.size()) continue;
                    Talk t = songs.get(e.getKey() - 1);
                    String s = TasteLogic.sourced(e.getValue(), sure);
                    if (s != null && !TasteLogic.same(s, told.getOrDefault(t.song.id, ""))) r.put(t, s);
                }
                return r;
            } catch (Exception e) {
                String w = String.valueOf(e.getMessage());
                how = w.startsWith("HTTP ") ? w : e.getClass().getSimpleName();
                if (w.startsWith("HTTP 4")) { // not for this key: asked again tomorrow
                    TasteLogic.Quota q = w.startsWith("HTTP 429") && e instanceof Lyrics.Refused ? TasteLogic.Quota.of(((Lyrics.Refused) e).body, now) : null;
                    jf.prefs.edit().putLong("djWeb+" + m, q != null && !q.id.isEmpty() ? q.from : now + 86_400_000L).apply();
                }
            } finally { Log.i("ffdj", "web " + m + " " + (System.currentTimeMillis() - now) + " ms " + how + ", facts " + r.size()); }
        }
        return r;
    }

    /** What was told about a song before, by id: the same fact does not come twice. */
    private Map<String, String> told() {
        Map<String, String> r = new HashMap<>();
        try {
            JSONObject o = new JSONObject(jf.prefs.getString("djTold", "{}"));
            for (java.util.Iterator<String> i = o.keys(); i.hasNext(); ) { String k = i.next(); r.put(k, o.optString(k)); }
        } catch (Exception ignored) {}
        return r;
    }

    private void tellOnce(String id, String s) {
        try {
            JSONObject o = new JSONObject(jf.prefs.getString("djTold", "{}"));
            o.remove(id); // goes to the end
            o.put(id, s);
            while (o.length() > 300) o.remove(o.keys().next());
            jf.prefs.edit().putString("djTold", o.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** A short part of what the library says about the album, else the artist, of every song that gets words; by song id. */
    private Map<String, String> about(Talk t) {
        Map<String, String> r = new HashMap<>(), text = new HashMap<>();
        List<AudioPlayer.Track> l = new ArrayList<>();
        l.add(t.tracks.get(0));
        for (Talk n : t.notes) l.add(n.tracks.get(0));
        Set<String> ids = new HashSet<>();
        for (AudioPlayer.Track x : l) for (String id : sources(x.raw)) if (!id.isEmpty()) ids.add(id);
        if (ids.isEmpty()) return r;
        try {
            for (JSONObject o : api.list("/Items?userId=" + user + "&Ids=" + String.join(",", ids) + "&Fields=Overview&EnableImages=false")) {
                String s = TasteLogic.cut(o.optString("Overview").replaceAll("<[^>]*>", " "), 400);
                if (s.length() > 60) text.put(o.optString("Id"), s);
            }
        } catch (Exception ignored) {}
        for (AudioPlayer.Track x : l) for (String id : sources(x.raw)) if (text.containsKey(id)) { r.put(x.id(), text.get(id)); break; }
        return r;
    }

    private static String[] sources(JSONObject track) {
        JSONArray a = track == null ? null : track.optJSONArray("ArtistItems");
        return new String[] {track == null ? "" : track.optString("AlbumId"), a == null || a.optJSONObject(0) == null ? "" : a.optJSONObject(0).optString("Id")};
    }

    private static List<String> strings(JSONArray a) {
        List<String> r = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) r.add(a.optString(i));
        return r;
    }

    // ------------------------------------------------------------------ talking

    /** Words and sound of a block (talk thread). `urgent`: its music plays already, so no time for other words, and only the announcement. */
    private void prepare(Talk t, boolean urgent) {
        if (!urgent) words(t, true);
        List<Talk> l = new ArrayList<>(Collections.singletonList(t));
        if (!urgent) l.addAll(t.notes);
        voiced(l, urgent);
    }

    /** The sound of several texts, all in one request. */
    private void voiced(List<Talk> l, boolean urgent) {
        if (l.isEmpty() || l.get(0).gen != generation) return;
        List<String> texts = new ArrayList<>();
        for (Talk t : l) texts.add(t.text);
        final int g = l.get(0).gen;
        final Talk round = l.get(0).round;
        DjVoice.Clip[] c = voice() && round.by != 2 ? voice.gemini(texts, sound(), key(), urgent, () -> g == generation) : new DjVoice.Clip[l.size()];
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
            Talk n = new Talk(generation, t.tracks, "", "", TasteLogic.note(t.song, null, Taste.today(), bag), "");
            now.execute(() -> prepare(n, true));
            say(n);
            return;
        }
        title = t.title;
        show(t.fix());
        if (t.fact) tellOnce(t.first(), t.text);
        if (!t.text.equals(said.isEmpty() ? "" : said.get(said.size() - 1))) said.add(t.text);
        if (said.size() > 6) said.remove(0);
        waiting = null;
        if (!voice()) return;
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
