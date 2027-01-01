package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phone settings: a top-level page (TOP) with navigation rows, and one sub-page per group (modes above). Contents: account (server, user, sign out), playback (quality, subtitles, languages), mobile data, spoiler protection,
 * TMDB key for the Top 10 rows, image cache, version. Everything is stored in the "jf" preferences (Jf.prefs); the keys are the
 * constants below, read by the player and the pages.
 */
final class PhoneSettings extends Screen {
    /** pref_quality: Int. 0 = Automatisch (default), 1 = Original, else max video height (1080 / 720 / 480). */
    static final String QUALITY = "pref_quality";
    /** pref_cell_max: Int, bit/s of the maximum stream bitrate on mobile data; 0 = unlimited (default). */
    static final String CELL_MAX = "pref_cell_max";
    /** pref_audio_lang / pref_sub_lang: String, ISO 639-2 three-letter code of the server culture (ThreeLetterISOName, "deu" "eng" ...), "" = automatic (default). */
    static final String AUDIO_LANG = "pref_audio_lang", SUB_LANG = "pref_sub_lang";
    /** pref_subs: Int. 0 = nur erzwungene (default), 1 = immer, 2 = aus. */
    static final String SUBS = "pref_subs";
    /** pref_spoiler: Boolean, default false. */
    static final String SPOILER = "pref_spoiler";

    /** pref_crossfade: Int seconds (0 = aus, default; values CROSSFADE_VALUES). Stored only, the audio player reads it. */
    static final String CROSSFADE = "pref_crossfade";
    /** pref_gapless: Boolean, default true. */
    static final String GAPLESS = "pref_gapless";
    /** autoMix: Boolean, default true: "Danach ähnliche Titel" (same key AudioPlayer already uses; no pref_automix). */
    static final String AUTOMIX = "autoMix";
    /** pref_sleep_default: Int minutes of the sleep timer to start directly, 0 = ask (default). */
    static final String SLEEP_DEFAULT = "pref_sleep_default";
    /** pref_autoplay_next: Boolean, default true (next episode starts by itself). */
    static final String AUTOPLAY_NEXT = "pref_autoplay_next";
    /** Boolean, default true: 10 seconds back shows the subtitles for that part. */
    static final String ECHO = "pref_echo_subs";
    /** pref_still: Int, episodes without a sign of life until "Schaust du noch?", 0 = never. pref_jump: Int, seconds one jump takes in a film. */
    static final String STILL = "pref_still", JUMP = "pref_jump";
    static final String[] STILL_NAMES = {"Nach 2 Folgen", "Nach 4 Folgen", "Nach 6 Folgen", "Nie"};
    static final int[] STILL_VALUES = {2, 4, 6, 0};
    static final String[] JUMP_NAMES = {"5 Sekunden", "10 Sekunden", "15 Sekunden", "30 Sekunden"}, JUMP_BOOK_NAMES = {"10 Sekunden", "15 Sekunden", "30 Sekunden", "60 Sekunden"};
    static final int[] JUMP_VALUES = {5, 10, 15, 30}, JUMP_BOOK_VALUES = {10, 15, 30, 60};
    /** pref_skip_intro: Int. 0 = Button zeigen (default), 1 = automatisch überspringen, 2 = aus. */
    static final String SKIP_INTRO = "pref_skip_intro";
    /** pref_hero_autoplay: Boolean, default true (the start-page hero switches by itself). Read by HomeView / PhoneRows. */
    static final String HERO_AUTOPLAY = "pref_hero_autoplay";
    /** pref_rows: String, see RowPrefs. */

    static final String[] CROSSFADE_NAMES = {"Aus", "2 s", "4 s", "6 s", "8 s", "12 s"};
    static final int[] CROSSFADE_VALUES = {0, 2, 4, 6, 8, 12};
    /** Loudness matching (AudioPlayer.RG): Jellyfin NormalizationGain per track or per album. */
    static final String[] RG_NAMES = {"Aus", "Pro Titel", "Pro Album"};
    static final int[] RG_VALUES = {0, 1, 2};
    static final String[] SLEEP_NAMES = {"Nachfragen", "10 Min.", "15 Min.", "30 Min.", "45 Min.", "60 Min.", "90 Min."};
    static final int[] SLEEP_VALUES = {0, 10, 15, 30, 45, 60, 90};
    static final String[] INTRO_NAMES = {"Button zeigen", "Automatisch überspringen", "Aus"};

    static int indexOf(int[] a, int v) { for (int i = 0; i < a.length; i++) if (a[i] == v) return i; return 0; }

    static boolean spoiler(Jf jf) { return jf.prefs.getBoolean(SPOILER, false); }

    static final String[] QUALITY_NAMES = {"Automatisch", "Original", "1080p", "720p", "480p"};
    static final int[] QUALITY_VALUES = {0, 1, 1080, 720, 480};
    static final String[] CELL_NAMES = {"Unbegrenzt", "20 Mbit/s", "10 Mbit/s", "8 Mbit/s", "5 Mbit/s", "3 Mbit/s", "1,5 Mbit/s"};
    static final int[] CELL_VALUES = {0, 20_000_000, 10_000_000, 8_000_000, 5_000_000, 3_000_000, 1_500_000};
    /** Fresh installs cap metered networks at 8 Mbit/s; a stored choice (also "Unbegrenzt" = 0) always wins. */
    static final int CELL_DEFAULT = 8_000_000;
    static int cellMax(Jf jf) { return jf.prefs.contains(CELL_MAX) ? jf.prefs.getInt(CELL_MAX, 0) : CELL_DEFAULT; }
    static final String[] SUBS_NAMES = {"Nur erzwungene", "Immer", "Aus"};

    final PhoneActivity a;
    private final Jf jf;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final Page page;
    private LinearLayout col; // where the next card goes
    private TextView stillV, jumpV, jumpBookV, syncV;
    private TextView kbpsV, qualityV, cellV, audioV, subLangV, subsV, tmdbV, geminiV, cacheV, fadeV, rgV, djV, driveV, tellsV, sleepV, introV, themeV;
    private Toggle spoilerT;
    private boolean destroyed;
    private static List<String[]> cultures; // {code, German name}, loaded once

    private static int d(float v) { return Ui.dp(v); }

    static final int TOP = 0, ACCOUNT = 1, PLAY = 2, MUSIC = 3, HOME = 4, DATA = 5, KIDS = 6, SERVICES = 7, ABOUT = 8;
    private static final String[] TITLES = {"Einstellungen", "Konto", "Wiedergabe", "Musik", "Startseite & Darstellung", "Mobile Daten", "Kinder & Spoiler", "Dienste", "Speicher & Info"};
    private final int mode;
    private final List<Runnable> sums = new ArrayList<>(); // top-level summaries, refreshed in paint()

    PhoneSettings(PhoneActivity act) { this(act, TOP); }

    PhoneSettings(PhoneActivity act, int mode) {
        super(act);
        this.a = act;
        this.jf = act.jf;
        this.mode = mode;
        setBackgroundColor(Ui.BG);

        page = new Page(act);
        page.setFillViewport(false);
        addView(page, new LayoutParams(-1, -1));
        col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(P.EDGE), P.top + d(P.TOP_GAP + P.CTRL + 14), d(P.EDGE), P.pageEnd());
        page.content.addView(col, new LinearLayout.LayoutParams(-1, -2));

        col.addView(Ui.text(act, TITLES[mode], P.T_PAGE, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        if (mode == TOP) buildSearch(); else build(mode);

        View back = PhoneRows.roundButton(act, IconView.BACK, 0xB31E1E20);
        LayoutParams bl = new LayoutParams(d(P.CTRL), d(P.CTRL), Gravity.TOP | Gravity.START);
        bl.leftMargin = d(P.EDGE);
        bl.topMargin = P.top + d(P.TOP_GAP);
        addView(back, bl);
        PhoneRows.tap(back, a::back, null);

        if (mode == TOP || mode == ABOUT) PlayerUpdater.hook = () -> ui.post(() -> { if (!destroyed) paint(); });
        Sync.hook = () -> { if (destroyed) return; paint(); if (rowsBox != null) buildRows(); };
        paint();
        cacheSize();
    }

    private void cacheSize() {
        if (cacheV != null) io.execute(() -> {
            long n = size(new File(a.getCacheDir(), "img"));
            ui.post(() -> { if (!destroyed) cacheV.setText(mb(n)); });
        });
    }

    // ------------------------------------------------------------------ pages

    private void build(int m) {
        switch (m) {
            case ACCOUNT: buildAccount(); break;
            case PLAY: buildPlay(); break;
            case MUSIC: buildMusic(); break;
            case HOME: buildHome(); break;
            case DATA: buildData(); break;
            case KIDS: buildKids(); break;
            case SERVICES: buildServices(); break;
            case ABOUT: buildAbout(); break;
            default: buildTop();
        }
    }

    // ------------------------------------------------------------------ search: the rows of all pages, to be used where they are found

    private final java.util.Map<View, String> texts = new java.util.IdentityHashMap<>(); // row -> its words
    private LinearLayout main, all;
    private TextView none;
    private EditText input;

    /** A touch beside the search field puts the keyboard away, so it does not stay over the page that opens. */
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        android.graphics.Rect r = new android.graphics.Rect();
        if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && input != null && input.hasFocus() && !(input.getGlobalVisibleRect(r) && r.contains((int) e.getRawX(), (int) e.getRawY()))) {
            InputMethodManager im = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null) im.hideSoftInputFromWindow(input.getWindowToken(), 0);
            input.clearFocus();
        }
        return super.dispatchTouchEvent(e);
    }

    private LinearLayout box(LinearLayout into) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        into.addView(l, new LinearLayout.LayoutParams(-1, -2));
        return l;
    }

    private void buildSearch() {
        LinearLayout outer = col;
        outer.setFocusableInTouchMode(true); // takes the first focus, else the keyboard field would have it
        EditText in = input = new EditText(a);
        in.setHint("Einstellung suchen");
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        in.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        in.setHintTextColor(Ui.INK3);
        in.setTextColor(Ui.TEXT);
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, d(P.T_BODY + 1));
        in.setPadding(d(P.S2), 0, d(P.S2), 0);
        in.setBackground(Ui.box(Ui.CARD, P.R_PANEL, Ui.LINE, Math.max(1, d(1))));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, d(48));
        il.topMargin = d(P.S2);
        outer.addView(in, il);
        none = Ui.text(a, "Dazu gibt es keine Einstellung.", P.T_BODY, Ui.INK3, Ui.REGULAR);
        none.setPadding(d(Dim.S0), d(P.S3), 0, 0);
        none.setVisibility(GONE);
        outer.addView(none, new LinearLayout.LayoutParams(-1, -2));
        col = main = box(outer);
        build(TOP);
        all = box(outer);
        in.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int x, int y, int z) {}
            @Override public void onTextChanged(CharSequence s, int x, int y, int z) {}
            @Override public void afterTextChanged(android.text.Editable s) { find(s.toString()); }
        });
    }

    private void find(String q) {
        List<String> words = new ArrayList<>();
        for (String w : q.trim().split("\\s+")) if (!TasteLogic.fold(w).isEmpty()) words.add(TasteLogic.fold(w));
        if (!words.isEmpty() && all.getChildCount() == 0) {
            for (int m = ACCOUNT; m <= ABOUT; m++) {
                all.addView(label(TITLES[m]), new LinearLayout.LayoutParams(-1, -2));
                col = box(all);
                build(m);
            }
            col = main;
            paint();
            cacheSize();
        }
        boolean any = filter(main, "", words);
        for (int i = 0; i < all.getChildCount(); i += 2) {
            boolean hit = !words.isEmpty() && filter(all.getChildAt(i + 1), TITLES[ACCOUNT + i / 2], words);
            all.getChildAt(i).setVisibility(hit ? VISIBLE : GONE);
            all.getChildAt(i + 1).setVisibility(hit ? VISIBLE : GONE);
            any |= hit;
        }
        none.setVisibility(any || words.isEmpty() ? GONE : VISIBLE);
    }

    /** Leaves only the rows with all words, and what they stand in; without words everything is there again. */
    private boolean filter(View v, String head, List<String> words) {
        boolean hit = words.isEmpty();
        if (texts.containsKey(v)) {
            String t = TasteLogic.fold(head + " " + texts.get(v));
            hit = true;
            for (String w : words) hit &= t.contains(w);
        } else if (v instanceof LinearLayout) for (int i = 0; i < ((LinearLayout) v).getChildCount(); i++) hit |= filter(((LinearLayout) v).getChildAt(i), head, words);
        v.setVisibility(hit ? VISIBLE : GONE);
        return hit;
    }

    private void sub(int m) { a.push(new PhoneSettings(a, m)); }

    private LinearLayout updSlot;
    private TextView updV, updNote;

    /** "Update verfügbar" card at the top of the settings: version, changelog, install button, status of a running update. */
    private void paintUpdate() {
        if (updSlot == null) return;
        updSlot.removeAllViews();
        String v = PlayerUpdater.pending(a);
        if (v == null) return;
        LinearLayout c = card(null, updSlot);
        LinearLayout in = new LinearLayout(a);
        in.setOrientation(LinearLayout.VERTICAL);
        in.setPadding(d(P.S2), d(P.S2), d(P.S2), d(P.S2));
        c.addView(in, new LinearLayout.LayoutParams(-1, -2));
        in.addView(Ui.text(a, "Update verfügbar \u00b7 " + v, P.T_LEAD, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        String log = PlayerUpdater.changelog(a);
        if (!log.isEmpty()) {
            TextView t = Ui.text(a, log, P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            t.setLineSpacing(0, 1.25f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = d(P.S1);
            in.addView(t, lp);
        }
        String st = PlayerUpdater.status.startsWith("Update verfügbar") ? "" : PlayerUpdater.status;
        if (!st.isEmpty()) {
            TextView t = Ui.text(a, st + (PlayerUpdater.desc.isEmpty() ? "" : ": " + PlayerUpdater.desc), P.T_CAPTION, Ui.TEXT2, Ui.MEDIUM);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = d(P.S1);
            in.addView(t, lp);
        }
        TextView b = Ui.text(a, PlayerUpdater.busy ? "Bitte warten …" : "Installieren", P.T_BODY, 0xFF000000, Ui.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.box(PlayerUpdater.busy ? 0xFF7C7C86 : 0xFFFFFFFF, P.R_CARD, 0, 0));
        if (!PlayerUpdater.busy) PhoneRows.tap(b, () -> PlayerUpdater.install(a), null);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, d(44));
        bl.topMargin = d(P.GAP);
        in.addView(b, bl);
    }

    private void updateTap() {
        if (PlayerUpdater.busy) return;
        if (PlayerUpdater.pending(a) != null) PlayerUpdater.install(a); else PlayerUpdater.check(a, true);
    }

    /** Nothing of the house to see yet: how it gets here. */
    private void houseHelp() {
        TextView t = Ui.text(a, "Hier erscheinen Lampen, Heizung, Szenen und Kameras aus Home Assistant. Das richtet ein Administrator einmal ein:\n\n1. Öffne im Browser die Seite „Fire Free · Dienst“ auf dem Server (Port 8095).\n2. Schalte „Home Assistant verbinden“ ein und trage dort Adresse und Zugangsschlüssel ein.\n3. Wähle unter „Geräte und Benutzer auswählen“, was hier erscheint und wer es benutzen darf.\n\nDanach steht oben auf der Startseite ein Haus.", P.T_BODY, Ui.INK3, Ui.REGULAR);
        t.setLineSpacing(0, 1.25f);
        t.setPadding(d(P.EDGE), 0, d(P.EDGE), d(P.S3));
        PhoneSheet.of(a).header(null, "Zuhause", "Noch nichts freigegeben").body(t).show();
    }

    private void buildTop() {
        updSlot = new LinearLayout(a);
        updSlot.setOrientation(LinearLayout.VERTICAL);
        col.addView(updSlot, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout hc = card(null);
        LinearLayout who = accountHeader(true);
        PhoneRows.tap(who, () -> sub(ACCOUNT), null);
        texts.put(who, "Konto");
        hc.addView(who, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout house = new LinearLayout(a);
        house.setOrientation(LinearLayout.VERTICAL);
        col.addView(house, new LinearLayout.LayoutParams(-1, -2));
        Runnable show = () -> {
            house.removeAllViews();
            nav(card(null, house), IconView.HOUSE, "Zuhause", () -> HomeNet.on ? "Licht, Heizung und mehr" : "Noch nichts freigegeben", () -> { if (HomeNet.on) HomePage.open(a, jf, true); else houseHelp(); });
        };
        show.run();
        HomeNet.check(jf, () -> ui.post(() -> { if (!destroyed) show.run(); }));

        // administrators only (asked once, the row appears when the answer is in)
        adminSlot = new LinearLayout(a);
        adminSlot.setOrientation(LinearLayout.VERTICAL);
        col.addView(adminSlot, new LinearLayout.LayoutParams(-1, -2));
        io.execute(() -> {
            boolean admin;
            try { admin = AdminLogic.isAdmin(jf.http("GET", "/Users/Me", null)); } catch (Exception e) { admin = false; }
            final boolean ad = admin;
            ui.post(() -> { if (!destroyed && ad) buildAdmin(); });
        });

        LinearLayout g = card(null);
        nav(g, IconView.PLAY, "Wiedergabe", () -> qualityText() + " · " + SUBS_NAMES[Math.max(0, Math.min(2, jf.prefs.getInt(SUBS, 0)))], () -> sub(PLAY));
        nav(g, IconView.NOTE, "Musik", () -> "Überblenden: " + CROSSFADE_NAMES[indexOf(CROSSFADE_VALUES, jf.prefs.getInt(CROSSFADE, 0))]
                + " · Lückenlos " + (jf.prefs.getBoolean(GAPLESS, true) ? "an" : "aus"), () -> sub(MUSIC));
        nav(g, IconView.ALARM, "Wecker", this::alarmSummary, () -> PhoneAlarm.open(a, AudioPlayer.get(a, jf), this::paint));
        g = card(null);
        nav(g, IconView.GEAR, "Startseite & Darstellung", () -> "Titelbild " + (jf.prefs.getBoolean(HERO_AUTOPLAY, true) ? "wechselt" : "fest")
                + " · Titelmusik " + (jf.prefs.getBoolean(ThemeMusic.ON, true) ? "an" : "aus"), () -> sub(HOME));
        nav(g, IconView.SIGNAL, "Mobile Daten", () -> cellText() + " · Musik " + KBPS_NAMES[indexOf(KBPS_VALUES, jf.prefs.getInt(AudioPlayer.CELL_KBPS, 0))], () -> sub(DATA));
        g = card(null);
        nav(g, IconView.PEOPLE, "Kinder & Spoiler", () -> RatingFilter.name(jf.prefs.getInt(RatingFilter.PREF, RatingFilter.ALL))
                + " · Spoilerschutz " + (jf.prefs.getBoolean(SPOILER, false) ? "an" : "aus"), () -> sub(KIDS));
        nav(g, IconView.SEARCH, "Dienste", () -> "Top 10: TMDB-Schlüssel " + (Top10.key(jf).isEmpty() ? "nicht gesetzt" : "gesetzt"), () -> sub(SERVICES));
        g = card(null);
        nav(g, IconView.INFO, "Speicher & Info", () -> "Version " + version(), () -> sub(ABOUT));
    }

    private void buildAccount() {
        LinearLayout acc = card(null);
        acc.addView(accountHeader(false), new LinearLayout.LayoutParams(-1, -2));
        divider(acc);
        TextView out = Ui.text(a, "Abmelden", P.T_LEAD, 0xFFFF6B6B, Ui.MEDIUM);
        out.setGravity(Gravity.CENTER_VERTICAL);
        out.setPadding(d(P.S2), 0, d(P.S2), 0);
        PhoneRows.tap(out, this::confirmLogout, null);
        texts.put(out, "Abmelden");
        acc.addView(out, new LinearLayout.LayoutParams(-1, d(52)));
        divider(acc);
        row(acc, "Quick Connect", () -> a.push(new PhoneAdmin(a, PhoneAdmin.QUICK)));
        divider(acc);
        syncV = row(acc, "Einstellungen abgleichen", () -> Sync.toggle(a, jf, () -> { if (!destroyed) paint(); }));
    }

    private void buildPlay() {
        LinearLayout play = card(null);
        qualityV = row(play, "Standardqualität", this::pickQuality);
        divider(play);
        subsV = row(play, "Untertitel", this::pickSubs);
        divider(play);
        audioV = row(play, "Audiosprache", () -> pickLang(AUDIO_LANG, "Audiosprache"));
        divider(play);
        subLangV = row(play, "Untertitelsprache", () -> pickLang(SUB_LANG, "Untertitelsprache"));
        divider(play);
        switchRow(play, "Nächste Folge automatisch", "Die nächste Folge startet von allein", AUTOPLAY_NEXT, true);
        switchRow(play, "Untertitel beim Zurückspringen", "Zeigt für die Stelle, zu der du zurückspringst, was gesagt wurde", ECHO, true);
        divider(play);
        stillV = row(play, "„Schaust du noch?“", () -> pickInt("„Schaust du noch?“", STILL_NAMES, STILL_VALUES, STILL, 4));
        divider(play);
        jumpV = row(play, "Springen im Film", () -> pickInt("Springen im Film", JUMP_NAMES, JUMP_VALUES, JUMP, 10));
        divider(play);
        introV = row(play, "Intro überspringen", () -> pickInt("Intro überspringen", INTRO_NAMES, null, SKIP_INTRO, 0));
    }

    private void buildMusic() {
        LinearLayout mus = card(null);
        fadeV = row(mus, "Überblenden", () -> pickInt("Überblenden", CROSSFADE_NAMES, CROSSFADE_VALUES, CROSSFADE, 0));
        divider(mus);
        switchRow(mus, "Lückenlos", "Alben ohne Pause zwischen den Titeln", GAPLESS, true);
        divider(mus);
        rgV = row(mus, "Gleiche Lautstärke", () -> pickInt("Gleiche Lautstärke", RG_NAMES, RG_VALUES, AudioPlayer.RG, 2));
        divider(mus);
        switchRow(mus, "Neues von deinen Künstlern", "Fragt einmal pro Woche bei Deezer nach, nur mit dem Namen des Künstlers", Fresh.ON, true);
        divider(mus);
        switchRow(mus, "Künstler gut mischen", "Zufall ohne denselben Künstler zweimal hintereinander", AudioPlayer.SMART_SHUFFLE, true);
        divider(mus);
        switchRow(mus, "Liedtext in Android Auto", "Die aktuelle Zeile erscheint im Auto statt des Künstlers (nur bei Titeln mit zeitgenauem Liedtext)", AudioPlayer.AUTO_LYRICS, false);
        divider(mus);
        switchRow(mus, "Danach ähnliche Titel", "Nach der Warteschlange läuft ein passender Mix weiter", AUTOMIX, true);
        divider(mus);
        driveV = row(mus, "Fahrmodus bei Bluetooth", this::pickDrive);
        divider(mus);
        djV = row(mus, "Stimme des DJs", this::pickVoice);
        divider(mus);
        tellsV = row(mus, "DJ erzählt", () -> pickInt("DJ erzählt etwas zum Lied", TasteLogic.TELLS, null, Dj.TELLS, 0));
        divider(mus);
        geminiV = row(mus, "Gemini-Schlüssel", () -> keyDialog("Gemini-API-Schlüssel",
                "Mit Schlüssel übersetzt Google Gemini die Liedtexte, auch Dialekte wie algerisches Darja. Kostenlos unter aistudio.google.com. Außerdem für Film-Berater, Fragen zum Film und Untertitel-Übersetzung. Gesendet werden Liedzeilen, Titel und Künstler, dein Wunsch oder deine Frage, Titel, Jahr, Genres, Laufzeit, Rollen und Untertitelzeilen. Beim DJ: was du ihm sagst, die Genres und bis zu 250 Künstler deiner Sammlung, das laufende Lied und, wenn Gemini spricht, der Text der Ansagen. Mit der eigenen Stimme bleiben sie auf deinem Server. Für Hintergründe zu Liedern gehen Titel und Künstler an Wikipedia, dazu kurze Auszüge der Artikel an Google. Im Gratis-Tarif darf Google sie zum Verbessern nutzen. Ohne Schlüssel übersetzt Google Übersetzer. Leer lassen und speichern entfernt ihn.",
                !Lyrics.geminiKey(jf.prefs).isEmpty(), k -> jf.prefs.edit().putString(Lyrics.GEMINI_KEY, k).apply()));
        divider(mus);
        jumpBookV = row(mus, "Springen im Hörbuch", () -> pickInt("Springen im Hörbuch und im Podcast", JUMP_BOOK_NAMES, JUMP_BOOK_VALUES, AudioPlayer.JUMP_BOOK, 30));
        divider(mus);
        sleepV = row(mus, "Einschlaftimer", () -> pickInt("Einschlaftimer", SLEEP_NAMES, SLEEP_VALUES, SLEEP_DEFAULT, 0));
    }

    private void buildHome() {
        LinearLayout look = card(label("Darstellung"));
        switchRow(look, "Titelbild wechselt automatisch", "Das große Bild oben wechselt alle paar Sekunden", HERO_AUTOPLAY, true);
        rowsBox = card(label("Reihen der Startseite"));
        texts.put(rowsBox, "Reihen der Startseite ordnen");
        buildRows();
        LinearLayout tp = card(label("Titelseiten"));
        switchRow(tp, "Titelmusik", "Beim Öffnen eines Films oder einer Serie läuft leise deren Titelmelodie (nicht im Lautlos-Modus)", ThemeMusic.ON, true);
        divider(tp);
        themeV = row(tp, "Lautstärke Titelmusik", this::pickThemeVolume);
        divider(tp);
        switchRow(tp, "Trailer im Hintergrund", "Nach ein paar Sekunden läuft der Trailer über dem Titelbild (nicht über Mobilfunk oder im Energiesparmodus)", TrailerBg.ON, true);
        divider(tp);
        switchRow(tp, "Trailer mit Ton", "Die Titelmusik wird währenddessen ausgeblendet", TrailerBg.SOUND, true);
    }

    static final String[] KBPS_NAMES = {"Original", "320 kbit/s", "192 kbit/s", "128 kbit/s", "96 kbit/s", "64 kbit/s"};
    static final int[] KBPS_VALUES = {0, 320, 192, 128, 96, 64};

    private void buildData() {
        LinearLayout net = card(null);
        cellV = row(net, "Maximale Bitrate im Mobilfunk", this::pickCell);
        TextView cellNote = Ui.text(a, "Gilt bei Qualität „Automatisch“.", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        cellNote.setPadding(d(P.S2), 0, d(P.S2), d(P.S2));
        net.addView(cellNote, new LinearLayout.LayoutParams(-1, -2));
        divider(net);
        kbpsV = row(net, "Musik im Mobilfunk", () -> pickInt("Musik im Mobilfunk", KBPS_NAMES, KBPS_VALUES, AudioPlayer.CELL_KBPS, 0));
        TextView kbpsNote = Ui.text(a, "Lieder werden im Mobilfunk vom Server kleiner umgewandelt (spart Daten). Downloads sind nicht betroffen.", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        kbpsNote.setLineSpacing(0, 1.25f);
        kbpsNote.setPadding(d(P.S2), 0, d(P.S2), d(P.S2));
        net.addView(kbpsNote, new LinearLayout.LayoutParams(-1, -2));
    }

    private void buildKids() {
        LinearLayout kid = card(label("Kindersicherung"));
        ratingV = row(kid, "Maximale Altersfreigabe", this::pickMaxRating);
        pinV = row(kid, "PIN", this::pinMenu);
        LinearLayout sp = card(label("Spoilerschutz"));
        spoilerT = switchRow(sp, "Spoiler ausblenden", "Ungesehene Folgen: unscharfes Bild, keine Beschreibung", SPOILER, false);
    }

    private void buildServices() {
        LinearLayout t10 = card(label("Top 10"));
        tmdbV = row(t10, "TMDB-API-Schlüssel", () -> keyDialog("TMDB-API-Schlüssel",
                "Der Schlüssel bleibt nur auf diesem Gerät. Ein Eintrag überschreibt den eingebauten Schlüssel. Leer lassen und speichern entfernt ihn.",
                !Top10.key(jf).isEmpty(), k -> {
                    jf.prefs.edit().putString(Top10.PREF_KEY, k).apply();
                    io.execute(() -> { jf.cacheFile(Top10.rowKey(true)).delete(); jf.cacheFile(Top10.rowKey(false)).delete(); });
                }));
        TextView note = Ui.text(a, "Für die Reihen „Top 10 dieser Woche“. Den kostenlosen Schlüssel gibt es unter themoviedb.org. Ohne Schlüssel erscheinen die Reihen nicht.", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        note.setLineSpacing(0, 1.25f);
        note.setPadding(d(P.S2), 0, d(P.S2), d(P.S2));
        t10.addView(note, new LinearLayout.LayoutParams(-1, -2));
    }

    private void buildAbout() {
        LinearLayout more = card(null);
        updV = row(more, "Nach Updates suchen", this::updateTap);
        updNote = Ui.text(a, "", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        updNote.setLineSpacing(0, 1.25f);
        updNote.setPadding(d(P.S2), 0, d(P.S2), d(P.S2));
        more.addView(updNote, new LinearLayout.LayoutParams(-1, -2));
        divider(more);
        cacheV = row(more, "Bild-Cache leeren", this::clearCache);
        divider(more);
        TextView ver = row(more, "Version", null);
        ver.setText(version());
    }


    /** Avatar, user name and server host. */
    private LinearLayout accountHeader(boolean chevron) {
        LinearLayout who = new LinearLayout(a);
        who.setOrientation(LinearLayout.HORIZONTAL);
        who.setGravity(Gravity.CENTER_VERTICAL);
        who.setPadding(d(P.S2), d(P.S2), d(P.S2), d(P.S2));
        who.addView(avatar(a, jf, 52), new LinearLayout.LayoutParams(d(52), d(52)));
        LinearLayout names = new LinearLayout(a);
        names.setOrientation(LinearLayout.VERTICAL);
        String user = jf.userName().isEmpty() ? "Angemeldet" : jf.userName();
        TextView un = Ui.text(a, user, P.T_ROW, Ui.TEXT, Ui.BOLD);
        un.setSingleLine(true);
        un.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(un, new LinearLayout.LayoutParams(-1, -2));
        TextView sv = Ui.text(a, jf.server().replaceFirst("^https?://", ""), P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        sv.setSingleLine(true);
        sv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams svl = new LinearLayout.LayoutParams(-1, -2);
        svl.topMargin = d(Dim.S0);
        names.addView(sv, svl);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0, -2, 1f);
        nl.leftMargin = d(P.GAP);
        who.addView(names, nl);
        if (chevron) who.addView(chevron(), chevronLp());
        return who;
    }

    private IconView chevron() {
        IconView ch = new IconView(a, IconView.CHEVRON, 16);
        ch.setColor(Ui.INK3);
        return ch;
    }

    private LinearLayout.LayoutParams chevronLp() {
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(d(16), d(16));
        cl.leftMargin = d(P.S1);
        return cl;
    }

    /** Navigation row of the top level: icon tile, title, one-line summary (refreshed in paint()), chevron. */
    private void nav(LinearLayout c, int icon, String title, java.util.function.Supplier<String> sum, Runnable tap) {
        if (c.getChildCount() > 0) divider(c);
        LinearLayout r = new LinearLayout(a);
        texts.put(r, title);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(d(P.S2), d(P.GAP), d(P.S2), d(P.GAP));
        FrameLayout tile = new FrameLayout(a);
        tile.setBackground(Ui.box(0xFF2A2A2C, P.R_CARD, 0, 0));
        IconView ic = new IconView(a, icon, 20);
        ic.setColor(Ui.TEXT);
        tile.addView(ic, new FrameLayout.LayoutParams(d(20), d(20), Gravity.CENTER));
        r.addView(tile, new LinearLayout.LayoutParams(d(36), d(36)));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(Ui.text(a, title, P.T_LEAD, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
        if (sum != null) {
            TextView s = Ui.text(a, "", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
            sl.topMargin = d(Dim.NUDGE);
            tx.addView(s, sl);
            Runnable up = () -> s.setText(sum.get());
            sums.add(up);
            up.run();
        }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = d(P.GAP);
        r.addView(tx, tl);
        r.addView(chevron(), chevronLp());
        PhoneRows.tap(r, tap, null);
        c.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    private String alarmSummary() {
        android.content.SharedPreferences p = AlarmReceiver.prefs(a);
        return (p.getBoolean("on", false) ? "An" : "Aus") + " · " + String.format(Locale.GERMANY, "%02d:%02d ", p.getInt("h", 7), p.getInt("m", 0)) + AlarmLogic.days(p.getInt("days", 31));
    }

    private String qualityText() {
        int q = jf.prefs.getInt(QUALITY, 0);
        return q == 0 ? QUALITY_NAMES[0] : q == 1 ? QUALITY_NAMES[1] : q + "p";
    }

    private String cellText() {
        int cell = cellMax(jf);
        for (int i = 0; i < CELL_VALUES.length; i++) if (CELL_VALUES[i] == cell) return CELL_NAMES[i];
        return CELL_NAMES[0];
    }

    // ------------------------------------------------------------------ building blocks

    private TextView label(String t) {
        TextView v = Ui.text(a, t, P.T_CAPTION, Ui.INK3, Ui.BOLD);
        v.setAllCaps(true);
        v.setLetterSpacing(.06f);
        v.setPadding(d(Dim.S0), d(P.S3), 0, d(P.S1));
        return v;
    }

    /** Rounded card under a section label; rows are added to the returned box. */
    private LinearLayout card(TextView head) { return card(head, col); }

    private LinearLayout card(TextView head, LinearLayout into) {
        if (head != null) into.addView(head, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.box(Ui.CARD, P.R_PANEL, Ui.LINE, Math.max(1, d(1))));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        if (head == null) cl.topMargin = d(P.S2);
        into.addView(c, cl);
        return c;
    }

    private LinearLayout adminSlot;

    private void buildAdmin() {
        nav(card(null, adminSlot), IconView.SERVER, "Server", () -> "Dashboard, Nutzer, Bibliotheken, Plugins, Einstellungen", () -> a.push(new PhoneAdmin(a, PhoneAdmin.DASH)));
    }

    private void divider(LinearLayout c) {
        View v = new View(a);
        v.setBackgroundColor(0x14FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, d(1)));
        lp.leftMargin = d(P.S2);
        c.addView(v, lp);
    }

    /** Row with title left and the current value + chevron right; returns the value view. */
    private TextView row(LinearLayout c, String title, Runnable tap) {
        LinearLayout r = new LinearLayout(a);
        texts.put(r, title);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(d(P.S2), 0, d(P.S2), 0);
        TextView t = Ui.text(a, title, P.T_LEAD, Ui.TEXT, Ui.MEDIUM);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView v = Ui.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(d(160));
        r.addView(v, new LinearLayout.LayoutParams(-2, -2));
        if (tap != null) {
            IconView ch = new IconView(a, IconView.CHEVRON, 16);
            ch.setColor(Ui.INK3);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(d(16), d(16));
            cl.leftMargin = d(Dim.S0);
            r.addView(ch, cl);
            PhoneRows.tap(r, tap, null);
        }
        c.addView(r, new LinearLayout.LayoutParams(-1, d(54)));
        return v;
    }

    private LinearLayout rowsBox;

    /** Start-page rows: name, up / down, switch; every change is stored at once (RowPrefs). */
    private void buildRows() {
        rowsBox.removeAllViews();
        String[] defs = new String[PhoneRows.homeRows().length];
        PhoneRows.RowDef[] base = PhoneRows.homeRows();
        for (int i = 0; i < base.length; i++) defs[i] = base[i].key;
        List<RowPrefs.Entry> list = RowPrefs.parse(jf.prefs.getString(RowPrefs.PREF, ""), defs);
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            RowPrefs.Entry e = list.get(i);
            if (i > 0) divider(rowsBox);
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(d(P.S2), 0, d(P.S1), 0);
            TextView t = Ui.text(a, RowPrefs.name(e.key), P.T_LEAD, e.visible ? Ui.TEXT : Ui.INK3, Ui.MEDIUM);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            r.addView(arrow("↑", i > 0, () -> move(list, idx, -1)), new LinearLayout.LayoutParams(d(40), d(48)));
            r.addView(arrow("↓", i < list.size() - 1, () -> move(list, idx, 1)), new LinearLayout.LayoutParams(d(40), d(48)));
            Toggle tg = new Toggle(a, e.visible);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(d(46), d(28));
            tl.leftMargin = d(P.S1);
            r.addView(tg, tl);
            PhoneRows.tap(tg, () -> {
                list.set(idx, new RowPrefs.Entry(e.key, !e.visible));
                jf.prefs.edit().putString(RowPrefs.PREF, RowPrefs.serialize(list)).apply();
                buildRows();
            }, null);
            rowsBox.addView(r, new LinearLayout.LayoutParams(-1, d(54)));
        }
    }

    private TextView arrow(String glyph, boolean on, Runnable go) {
        TextView v = Ui.text(a, glyph, P.T_ROW, on ? Ui.TEXT : 0xFF3A3A3E, Ui.BOLD);
        v.setGravity(Gravity.CENTER);
        if (on) PhoneRows.tap(v, go, null);
        return v;
    }

    private void move(List<RowPrefs.Entry> list, int idx, int by) {
        RowPrefs.Entry e = list.remove(idx);
        list.add(idx + by, e);
        jf.prefs.edit().putString(RowPrefs.PREF, RowPrefs.serialize(list)).apply();
        buildRows();
    }

    private Toggle switchRow(LinearLayout c, String title, String sub, String key, boolean def) {
        LinearLayout r = new LinearLayout(a);
        texts.put(r, title + " " + sub);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(d(P.S2), d(P.GAP), d(P.S2), d(P.GAP));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(Ui.text(a, title, P.T_LEAD, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
        TextView s = Ui.text(a, sub, P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        s.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = d(Dim.S0);
        tx.addView(s, sl);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.rightMargin = d(P.S2);
        r.addView(tx, tl);
        Toggle t = new Toggle(a, jf.prefs.getBoolean(key, def));
        r.addView(t, new LinearLayout.LayoutParams(d(46), d(28)));
        sums.add(() -> { boolean on = jf.prefs.getBoolean(key, def); if (on != t.on) t.set(on); });
        PhoneRows.tap(r, () -> { boolean on = !t.on; t.set(on); jf.prefs.edit().putBoolean(key, on).apply(); }, null);
        c.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    /** iOS-like switch: 46 x 28 dp track, knob slides. */
    private static final class Toggle extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        boolean on;
        private float x; // 0 = off, 1 = on
        Toggle(Context c, boolean on) { super(c); this.on = on; x = on ? 1f : 0f; }
        void set(boolean v) {
            on = v;
            android.animation.ValueAnimator an = android.animation.ValueAnimator.ofFloat(x, v ? 1f : 0f).setDuration(160);
            an.addUpdateListener(u -> { x = (float) u.getAnimatedValue(); invalidate(); });
            an.start();
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setColor(x > .5f ? 0xFFFFFFFF : 0xFF3A3A3E);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            float pad = h * .12f, kd = h - 2 * pad;
            p.setColor(x > .5f ? 0xFF000000 : 0xFFB0B0B0);
            float cx = pad + kd / 2 + (w - 2 * pad - kd) * x;
            c.drawCircle(cx, h / 2, kd / 2, p);
        }
    }

    // ------------------------------------------------------------------ values

    private static void set(TextView v, String t) { if (v != null) v.setText(t); }

    private void paint() {
        set(qualityV, qualityText());
        set(cellV, cellText());
        set(kbpsV, KBPS_NAMES[indexOf(KBPS_VALUES, jf.prefs.getInt(AudioPlayer.CELL_KBPS, 0))]);
        if (ratingV != null) ratingV.setText(RatingFilter.name(jf.prefs.getInt(RatingFilter.PREF, RatingFilter.ALL)));
        set(pinV, RatingFilter.hasPin(jf) ? "Gesetzt" : "Nicht gesetzt");
        set(subsV, SUBS_NAMES[Math.max(0, Math.min(2, jf.prefs.getInt(SUBS, 0)))]);
        if (audioV != null) audioV.setText(langLabel(jf.prefs.getString(AUDIO_LANG, "")));
        if (subLangV != null) subLangV.setText(langLabel(jf.prefs.getString(SUB_LANG, "")));
        set(tmdbV, Top10.key(jf).isEmpty() ? "Nicht gesetzt" : "Gesetzt");
        set(geminiV, Lyrics.geminiKey(jf.prefs).isEmpty() ? "Aus" : "An");
        set(fadeV, CROSSFADE_NAMES[indexOf(CROSSFADE_VALUES, jf.prefs.getInt(CROSSFADE, 0))]);
        set(rgV, RG_NAMES[indexOf(RG_VALUES, jf.prefs.getInt(AudioPlayer.RG, 2))]);
        set(tellsV, TasteLogic.TELLS[Math.max(0, Math.min(TasteLogic.TELLS.length - 1, jf.prefs.getInt(Dj.TELLS, 0)))]);
        set(djV, DjVoice.label(jf.prefs));
        set(driveV, jf.prefs.getString(DriveReceiver.NAME, "Aus"));
        set(sleepV, SLEEP_NAMES[indexOf(SLEEP_VALUES, jf.prefs.getInt(SLEEP_DEFAULT, 0))]);
        if (themeV != null) themeV.setText(ThemeLogic.LEVEL_NAMES[ThemeLogic.nearestLevel(ThemeMusic.volume(jf))]);
        set(stillV, STILL_NAMES[indexOf(STILL_VALUES, jf.prefs.getInt(STILL, 4))]);
        set(jumpV, jf.prefs.getInt(JUMP, 10) + " Sekunden");
        set(jumpBookV, jf.prefs.getInt(AudioPlayer.JUMP_BOOK, 30) + " Sekunden");
        set(syncV, Sync.on(jf) ? "An" : "Aus");
        set(introV, INTRO_NAMES[Math.max(0, Math.min(2, jf.prefs.getInt(SKIP_INTRO, 0)))]);
        set(updV, PlayerUpdater.summary(a));
        if (updNote != null) { updNote.setText(PlayerUpdater.desc); updNote.setVisibility(PlayerUpdater.desc.isEmpty() ? GONE : VISIBLE); }
        paintUpdate();
        for (Runnable r : sums) r.run();
    }

    private void pickThemeVolume() {
        int cur = ThemeLogic.nearestLevel(ThemeMusic.volume(jf));
        List<Overlays.Row> rows = new ArrayList<>();
        for (int i = 0; i < ThemeLogic.LEVELS.length; i++) {
            final float v = ThemeLogic.LEVELS[i];
            rows.add(new Overlays.Row(ThemeLogic.LEVEL_NAMES[i], null, () -> { jf.prefs.edit().putFloat(ThemeMusic.VOLUME, v).apply(); paint(); }).checked(i == cur));
        }
        a.showOverlay(PhoneRows.sheet(a, "Lautstärke Titelmusik", rows));
    }

    /** Choice sheet for an Int pref: values[i] is stored for names[i]; values == null = the index itself. */
    /** Which paired device opens driving mode when it connects; "Aus" until one is picked. */
    private void pickDrive() {
        String now = jf.prefs.getString(DriveReceiver.PREF, "");
        List<Overlays.Row> rows = new ArrayList<>();
        if (android.os.Build.VERSION.SDK_INT >= 31 && a.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            a.requestPermissions(new String[] {"android.permission.BLUETOOTH_CONNECT"}, 48); // "Geräte in der Nähe"; the list is there at the next tap
        rows.add(new Overlays.Row("Aus", null, () -> { jf.prefs.edit().remove(DriveReceiver.PREF).remove(DriveReceiver.NAME).apply(); paint(); }).checked(now.isEmpty()));
        try {
            android.bluetooth.BluetoothAdapter bt = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (bt != null) for (android.bluetooth.BluetoothDevice x : bt.getBondedDevices()) {
                String name = x.getName() == null ? "Gerät ohne Namen" : x.getName(), at = x.getAddress();
                rows.add(new Overlays.Row(name, null, () -> { jf.prefs.edit().putString(DriveReceiver.PREF, at).putString(DriveReceiver.NAME, name).apply(); paint(); }).checked(at.equals(now)));
            }
            if (rows.size() == 1) rows.add(Overlays.Row.head(bt != null && bt.isEnabled() ? "Noch kein Gerät gekoppelt" : "Bluetooth ist aus"));
        } catch (SecurityException e) { rows.add(Overlays.Row.head("Erlaube Fire Free „Geräte in der Nähe“ in den App-Einstellungen")); }
        a.showOverlay(PhoneRows.sheet(a, "Fahrmodus bei Bluetooth", rows));
    }

    private void pickVoice() {
        List<Overlays.Row> rows = new ArrayList<>();
        for (String n : DjVoice.labels(jf.prefs)) rows.add(new Overlays.Row(n, null, () -> { DjVoice.choose(jf.prefs, n); paint(); }).checked(n.equals(DjVoice.label(jf.prefs))));
        a.showOverlay(PhoneRows.sheet(a, "Stimme des DJs", rows));
    }

    private void pickInt(String title, String[] names, int[] values, String key, int def) {
        int cur = jf.prefs.getInt(key, def);
        List<Overlays.Row> rows = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            final int v = values == null ? i : values[i];
            rows.add(new Overlays.Row(names[i], null, () -> { jf.prefs.edit().putInt(key, v).apply(); paint(); }).checked(v == cur));
        }
        a.showOverlay(PhoneRows.sheet(a, title, rows));
    }

    static String langLabel(String code) {
        if (code == null || code.isEmpty()) return "Automatisch";
        if (cultures != null) for (String[] c : cultures) if (c[0].equals(code)) return c[1];
        String n = new Locale(code).getDisplayLanguage(Locale.GERMAN);
        return n == null || n.isEmpty() || n.equalsIgnoreCase(code) ? code.toUpperCase(Locale.ROOT) : n;
    }

    private void pickQuality() {
        int cur = jf.prefs.getInt(QUALITY, 0);
        List<Overlays.Row> rows = new ArrayList<>();
        for (int i = 0; i < QUALITY_NAMES.length; i++) {
            final int v = QUALITY_VALUES[i];
            rows.add(new Overlays.Row(QUALITY_NAMES[i], null, () -> { jf.prefs.edit().putInt(QUALITY, v).apply(); paint(); }).checked(v == cur));
        }
        a.showOverlay(PhoneRows.sheet(a, "Standardqualität", rows));
    }

    private void pickCell() {
        int cur = cellMax(jf);
        List<Overlays.Row> rows = new ArrayList<>();
        for (int i = 0; i < CELL_NAMES.length; i++) {
            final int v = CELL_VALUES[i];
            rows.add(new Overlays.Row(CELL_NAMES[i], null, () -> { jf.prefs.edit().putInt(CELL_MAX, v).apply(); paint(); }).checked(v == cur));
        }
        a.showOverlay(PhoneRows.sheet(a, "Maximale Bitrate im Mobilfunk", rows));
    }

    private void pickSubs() {
        int cur = jf.prefs.getInt(SUBS, 0);
        List<Overlays.Row> rows = new ArrayList<>();
        for (int i = 0; i < SUBS_NAMES.length; i++) {
            final int v = i;
            rows.add(new Overlays.Row(SUBS_NAMES[i], null, () -> { jf.prefs.edit().putInt(SUBS, v).apply(); paint(); }).checked(v == cur));
        }
        a.showOverlay(PhoneRows.sheet(a, "Untertitel", rows));
    }

    /** Language list from the server cultures, shown with German names; fetched off the UI thread. */
    private boolean langBusy;
    private void pickLang(String key, String title) {
        if (langBusy) return; // the list comes from the server: a second tap would open two sheets
        langBusy = true;
        PhoneTrackMenu.say(a, "Lädt …");
        io.execute(() -> {
            List<String[]> list = loadCultures(jf);
            ui.post(() -> {
                langBusy = false;
                if (destroyed) return;
                String cur = jf.prefs.getString(key, "");
                List<Overlays.Row> rows = new ArrayList<>();
                rows.add(new Overlays.Row("Automatisch", null, () -> { jf.prefs.edit().putString(key, "").apply(); paint(); }).checked(cur.isEmpty()));
                for (String[] c : list) rows.add(new Overlays.Row(c[1], c[0].toUpperCase(Locale.ROOT), () -> { jf.prefs.edit().putString(key, c[0]).apply(); paint(); }).checked(c[0].equals(cur)));
                a.showOverlay(PhoneRows.sheet(a, title, rows));
            });
        });
    }

    static List<String[]> loadCultures(Jf jf) {
        synchronized (PhoneSettings.class) {
            if (cultures != null) return cultures;
            List<String[]> out = new ArrayList<>();
            boolean fromServer = false;
            try {
                JSONArray arr = new JSONArray(jf.http("GET", "/Localization/Cultures", null));
                Set<String> seen = new HashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String three = o.optString("ThreeLetterISOLanguageName", o.optString("ThreeLetterISOName", "")).toLowerCase(Locale.ROOT);
                    String two = o.optString("TwoLetterISOLanguageName", "").toLowerCase(Locale.ROOT);
                    if (three.isEmpty() || !seen.add(three)) continue;
                    String name = two.isEmpty() ? "" : new Locale(two).getDisplayLanguage(Locale.GERMAN);
                    if (name == null || name.isEmpty() || name.equalsIgnoreCase(two)) name = o.optString("DisplayName", three);
                    out.add(new String[] {three, name});
                }
                fromServer = !out.isEmpty();
            } catch (Exception ignored) {}
            if (out.isEmpty()) { // server did not answer: the common ones
                String[] c = {"deu", "eng", "fra", "spa", "ita", "jpn", "kor", "zho", "rus", "tur", "pol", "nld", "por"};
                for (String x : c) out.add(new String[] {x, langLabel(x)});
            }
            final Collator col = Collator.getInstance(Locale.GERMAN);
            Collections.sort(out, (x, y) -> col.compare(x[1], y[1]));
            if (fromServer) cultures = out; // the fallback list is not kept: the next try asks the server again (PH-43)
            return out;
        }
    }

    // ------------------------------------------------------------------ account

    private void confirmLogout() {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(new Overlays.Row("Abmelden", null, a::logout).color(0xFFFF6B6B));
        rows.add(new Overlays.Row("Abbrechen", null, null));
        a.showOverlay(PhoneRows.sheet(a, "Von diesem Server abmelden?", rows));
    }

    /** Round user picture (Jellyfin profile photo) with the first letter of the name as fallback; sizeDp wide. */
    static View avatar(Activity act, Jf jf, int sizeDp) {
        FrameLayout f = new FrameLayout(act);
        f.setBackground(Glass.circle());
        String name = jf.userName();
        if (name.isEmpty()) {
            IconView ic = new IconView(act, IconView.USER, sizeDp * .55f);
            f.addView(ic, new FrameLayout.LayoutParams(-1, -1));
        } else {
            TextView t = Ui.text(act, name.substring(0, 1).toUpperCase(Locale.ROOT), sizeDp * .42f, Ui.TEXT, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            f.addView(t, new FrameLayout.LayoutParams(-1, -1));
        }
        if (!jf.user().isEmpty()) {
            String url = Jf.base + "/Users/" + jf.user() + "/Images/Primary?maxHeight=" + Math.round(sizeDp * 3) + "&quality=90";
            Img.get(act, url, b -> {
                if (b == null) return;
                RoundImage pic = new RoundImage(act, Ui.dp(sizeDp) / 2f);
                pic.set(b, false);
                pic.setForeground(Ui.oval(0, 0x38FFFFFF, Math.max(1, Ui.dp(1)))); // a dark picture still shows as a round button
                f.addView(pic, new FrameLayout.LayoutParams(-1, -1));
            });
        }
        if (PlayerUpdater.pending(act) != null) { // update waiting: small dot on the settings avatar
            View dot = new View(act);
            int ds = Math.max(8, Math.round(sizeDp * .26f));
            dot.setBackground(Ui.box(0xFFFF6B6B, ds, Ui.BG, 2));
            f.addView(dot, new FrameLayout.LayoutParams(Ui.dp(ds), Ui.dp(ds), Gravity.TOP | Gravity.END));
        }
        f.setContentDescription("Einstellungen");
        return f;
    }

    // ------------------------------------------------------------------ child mode: age limit + PIN

    private TextView ratingV, pinV;

    private void pickMaxRating() {
        int cur = jf.prefs.getInt(RatingFilter.PREF, RatingFilter.ALL);
        List<Overlays.Row> rows = new ArrayList<>();
        for (int i = 0; i < RatingFilter.LEVELS.length; i++) {
            final int lv = RatingFilter.LEVELS[i];
            rows.add(new Overlays.Row(RatingFilter.NAMES[i], null, () -> applyRating(cur, lv)).checked(lv == cur));
        }
        a.showOverlay(PhoneRows.sheet(a, "Maximale Altersfreigabe", rows));
    }

    /** Tightening is free, loosening needs the PIN (if one is set); a new limit without a PIN offers to set one. */
    private void applyRating(int from, int to) {
        if (from == to) return;
        if (RatingFilter.loosens(from, to) && RatingFilter.hasPin(jf)) { askPin("Altersfreigabe ändern", () -> { RatingFilter.set(jf, to); paint(); }); return; }
        RatingFilter.set(jf, to);
        paint();
        if (to < RatingFilter.ALL && !RatingFilter.hasPin(jf)) newPin("Schütze die Einstellung mit einer PIN");
    }

    private void askPin(String title, Runnable ok) {
        pinDialog(title, "Aktuelle PIN eingeben.", pin -> {
            int l = RatingFilter.locked(jf);
            if (l > 0) return "Zu viele Versuche. Gesperrt für " + l + " s.";
            if (RatingFilter.verify(jf, pin)) return null;
            l = RatingFilter.locked(jf);
            return l > 0 ? "Zu viele Versuche. Gesperrt für " + l + " s." : "Falsche PIN.";
        }, pin -> ok.run());
    }

    private void newPin(String title) {
        pinDialog(title, "Neue PIN aus 4 Ziffern.", pin -> RatingFilter.validPin(pin) ? null : "Die PIN braucht genau 4 Ziffern.", first ->
                pinDialog("PIN wiederholen", "Zur Bestätigung noch einmal eingeben.", again -> again.equals(first) ? null : "Die Eingaben sind verschieden.", again -> { RatingFilter.setPin(jf, again); paint(); }));
    }

    private void pinMenu() {
        final boolean has = RatingFilter.hasPin(jf);
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(new Overlays.Row(has ? "PIN ändern" : "PIN festlegen", null, () -> { if (has) askPin("PIN ändern", () -> newPin("Neue PIN")); else newPin("PIN festlegen"); }));
        if (has) rows.add(new Overlays.Row("PIN entfernen", null, () -> askPin("PIN entfernen", () -> { RatingFilter.setPin(jf, ""); paint(); })));
        a.showOverlay(PhoneRows.sheet(a, "PIN", rows));
    }

    /** Panel with a number field; `check` returns an error text or null (accepted: the panel closes, then `done` gets the digits). */
    private void pinDialog(String title, String subText, java.util.function.Function<String, String> check, java.util.function.Consumer<String> done) {
        Overlay o = new Overlay(a) {
            @Override boolean handleKey(KeyEvent e) { return false; }
            @Override View first() { return null; }
        };
        o.setBackgroundColor(0xCC000000);
        o.setClickable(true);
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        panel.setPadding(d(P.EDGE), d(P.EDGE), d(P.EDGE), d(P.EDGE));
        panel.setBackground(Ui.box(0xFF1C1C1E, P.R_SHEET, Ui.LINE, Math.max(1, d(1))));
        panel.addView(Ui.text(a, title, P.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        TextView sub = Ui.text(a, subText, P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = d(P.S1);
        panel.addView(sub, sl);
        EditText in = new EditText(a);
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        in.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(4)});
        in.setSingleLine(true);
        in.setGravity(Gravity.CENTER);
        in.setHint("4 Ziffern");
        in.setHintTextColor(Ui.INK3);
        in.setTextColor(Ui.TEXT);
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, d(P.T_ROW));
        in.setBackground(Ui.box(0xFF000000, P.R_CARD, Ui.LINE, Math.max(1, d(1))));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, d(48));
        il.topMargin = d(P.S2);
        panel.addView(in, il);
        TextView err = Ui.text(a, "", P.T_CAPTION, 0xFFFF6B6B, Ui.MEDIUM);
        err.setVisibility(View.GONE);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.topMargin = d(P.S1);
        panel.addView(err, el);
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, d(P.CTA));
        bl.topMargin = d(P.S2);
        panel.addView(btns, bl);
        TextView cancel = Ui.text(a, "Abbrechen", P.T_LEAD, Ui.TEXT, Ui.BOLD);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(Ui.box(0xFF2A2A2C, P.CTA / 2f, 0, 0));
        TextView ok = Ui.text(a, "Weiter", P.T_LEAD, 0xFF000000, Ui.BOLD);
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -1, 1f);
        cl.rightMargin = d(P.S1);
        btns.addView(cancel, cl);
        btns.addView(ok, new LinearLayout.LayoutParams(0, -1, 1f));
        Runnable close = () -> {
            InputMethodManager im = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null) im.hideSoftInputFromWindow(in.getWindowToken(), 0);
            a.closeOverlay();
        };
        PhoneRows.tap(cancel, close, null);
        PhoneRows.tap(ok, () -> {
            String pin = in.getText().toString().trim();
            String e = check.apply(pin);
            if (e == null) { close.run(); done.accept(pin); }
            else { err.setText(e); err.setVisibility(View.VISIBLE); in.setText(""); }
        }, null);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        pl.topMargin = P.top + d(70);
        pl.leftMargin = pl.rightMargin = d(P.EDGE);
        o.addView(panel, pl);
        a.showOverlay(o);
        in.requestFocus();
    }

    // ------------------------------------------------------------------ API keys (TMDB, Gemini)

    /** Password field for an API key; `onSave` gets the trimmed text (empty = remove). The key itself is never shown again. */
    private void keyDialog(String title, String subText, boolean has, java.util.function.Consumer<String> onSave) {
        Overlay o = new Overlay(a) {
            @Override boolean handleKey(KeyEvent e) { return false; }
            @Override View first() { return null; }
        };
        o.setBackgroundColor(0xCC000000);
        o.setClickable(true);
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        panel.setPadding(d(P.EDGE), d(P.EDGE), d(P.EDGE), d(P.EDGE));
        panel.setBackground(Ui.box(0xFF1C1C1E, P.R_SHEET, Ui.LINE, Math.max(1, d(1))));
        panel.addView(Ui.text(a, title, P.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        TextView sub = Ui.text(a, subText, P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        sub.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = d(P.S1);
        panel.addView(sub, sl);
        EditText in = new EditText(a);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        in.setSingleLine(true);
        in.setHint(has ? "Neuen Schlüssel einfügen" : "Schlüssel einfügen");
        in.setHintTextColor(Ui.INK3);
        in.setTextColor(Ui.TEXT);
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, d(P.T_BODY));
        in.setBackground(Ui.box(0xFF000000, P.R_CARD, Ui.LINE, Math.max(1, d(1))));
        in.setPadding(d(P.GAP), 0, d(P.GAP), 0);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, d(48));
        il.topMargin = d(P.S2);
        panel.addView(in, il);
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, d(P.CTA));
        bl.topMargin = d(P.S2);
        panel.addView(btns, bl);
        TextView cancel = Ui.text(a, "Abbrechen", P.T_LEAD, Ui.TEXT, Ui.BOLD);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(Ui.box(0xFF2A2A2C, P.CTA / 2f, 0, 0));
        TextView save = Ui.text(a, "Speichern", P.T_LEAD, 0xFF000000, Ui.BOLD);
        save.setGravity(Gravity.CENTER);
        save.setBackground(Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -1, 1f);
        cl.rightMargin = d(P.S1);
        btns.addView(cancel, cl);
        btns.addView(save, new LinearLayout.LayoutParams(0, -1, 1f));
        Runnable close = () -> {
            InputMethodManager im = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null) im.hideSoftInputFromWindow(in.getWindowToken(), 0);
            a.closeOverlay();
        };
        PhoneRows.tap(cancel, close, null);
        PhoneRows.tap(save, () -> {
            onSave.accept(in.getText().toString().trim());
            close.run();
            paint();
        }, null);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        pl.topMargin = P.top + d(70);
        pl.leftMargin = pl.rightMargin = d(P.EDGE);
        o.addView(panel, pl);
        a.showOverlay(o);
        in.requestFocus();
    }

    // ------------------------------------------------------------------ cache + version

    private void clearCache() {
        Img.MEM.evictAll();
        cacheV.setText("wird geleert …");
        io.execute(() -> {
            File[] fs = new File(a.getCacheDir(), "img").listFiles();
            if (fs != null) for (File f : fs) f.delete();
            ui.post(() -> { if (!destroyed) cacheV.setText(mb(0)); });
        });
    }

    private static long size(File dir) {
        long n = 0;
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) n += f.isDirectory() ? size(f) : f.length();
        return n;
    }

    private static String mb(long bytes) { return String.format(Locale.GERMANY, "%.1f MB", bytes / 1048576.0); }

    private String version() {
        try { return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    // ------------------------------------------------------------------ lifecycle

    @Override void resume() { paint(); if (rowsBox != null) buildRows(); }
    @Override void destroy() { destroyed = true; Sync.hook = null; if (mode == TOP || mode == ABOUT) PlayerUpdater.hook = null; ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    @Override boolean handleKey(KeyEvent e) { return false; }
}
