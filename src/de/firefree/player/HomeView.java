package de.firefree.player;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Start / Filme / Serien (960 x 540 dp, measured from the preview CSS): header, hero (380 dp, picture 430 dp high under the
 * first row) that switches every 10 s, and rows. Focus moves by Zoner zones (header, hero buttons, per row "Alle anzeigen"
 * and the cards), never by Android's geometry search.
 */
final class HomeView extends Screen implements Zoner.Host {
    // the backdrop fills the whole screen (Ui.H design dp); the hero block ends 25 % above the bottom edge so the first row peeks out over the fade
    static final int HERO_PIC_H = Ui.H, HERO_H = Math.round(Ui.H * .80f), MARGIN = Dim.EDGE, ANCHOR = 130, HERO_MS = 10000;

    // ---- row definitions per tab
    static final class RowDef {
        final String key, title;
        final boolean landscape;
        final Grid grid; // "Alle anzeigen" target; null = the row's own items as a fixed list
        RowDef(String key, String title, boolean landscape, Grid grid) { this.key = key; this.title = title; this.landscape = landscape; this.grid = grid; }
    }

    private static Grid grid(String title, String types, String sort, boolean asc) {
        Grid g = new Grid();
        g.title = title; g.types = types; g.sortBy = sort; g.ascending = asc;
        return g;
    }

    /** The rows of tab `tab` as shown: the start page follows pref_rows (order + visibility, see RowPrefs), Filme/Serien are fixed. */
    private RowDef[] rowsShown(int tab) {
        RowDef[] base = rowsOf(tab);
        if (tab != 0) return base;
        return RowPrefs.arrange(jf.prefs.getString(RowPrefs.PREF, ""), base, d -> d.key).toArray(new RowDef[0]);
    }

    /** Built-in rows of tab `tab` in the built-in order (the settings page lists them). */
    static RowDef[] rowsOf(int tab) {
        Grid movies = grid("Filme", "Movie", "DateCreated", false), series = grid("Serien", "Series", "DateCreated", false);
        if (tab == 1) {
            Grid drama = grid("Drama", "Movie", "SortName", true), top = grid("Hoch bewertet", "Movie", "CommunityRating", false), sets = grid("Sammlungen", "BoxSet", "SortName", true);
            drama.genre = "Drama";
            top.minRating = 7.5;
            return new RowDef[] {
                new RowDef("newMovies", "Kürzlich hinzugefügt", false, movies),
                new RowDef(Top10.rowKey(true), "Top 10 Filme dieser Woche", false, null),
                new RowDef("movSim", "Weil du etwas gesehen hast", false, null),
                new RowDef("movDrama", "Drama für dich", false, drama),
                new RowDef("movTop", "Hoch bewertet", false, top),
                new RowDef("movSets", "Sammlungen", false, sets)};
        }
        if (tab == 2) {
            Grid action = grid("Action", "Series", "SortName", true), top = grid("Hoch bewertet", "Series", "CommunityRating", false);
            action.genre = Jf.ACTION;
            top.minRating = 7.5;
            return new RowDef[] {
                new RowDef(Top10.rowKey(false), "Top 10 Serien dieser Woche", false, null),
                new RowDef("newSeries", "Kürzlich hinzugefügt", false, series),
                new RowDef("serSim", "Weil du etwas gesehen hast", false, null),
                new RowDef("serTop", "Hoch bewertet", false, top),
                new RowDef("serAction", "Action", false, action)};
        }
        return new RowDef[] {
            new RowDef("resume", "Weiterschauen", true, null),
            new RowDef(Browse.LATER, "Merkliste", false, null), // hidden while empty
            new RowDef(Top10.rowKey(true), "Top 10 Filme dieser Woche", false, null),
            new RowDef(Top10.rowKey(false), "Top 10 Serien dieser Woche", false, null),
            new RowDef("sim", "Weil du etwas gesehen hast", false, null),
            new RowDef("newMovies", "Neu bei Filmen", false, movies),
            new RowDef("newSeries", "Neu bei Serien", false, series),
            new RowDef(Browse.STALE, "Liegen geblieben", true, null), // hidden while empty
            new RowDef("fav", "Favoriten", false, null), // hidden by applyRow while empty
            new RowDef("default", "Empfohlen für dich", false, null)};
    }

    // ---- rows: a def with no items has no view
    static final class RowUi {
        final RowDef def;
        String title;
        View section;
        TextView titleView;
        FocusRow scroller;
        final Zoner.Zone zRow;
        final List<View> wraps = new ArrayList<>(), foc;
        final List<RoundImage> pics = new ArrayList<>();
        List<Jf.Item> items = new ArrayList<>();
        String json;
        RowUi(RowDef d) {
            def = d;
            title = d.title;
            zRow = new Zoner.Zone(this);
            foc = zRow.v;
        }
    }

    private final Activity act;
    private final Jf jf;
    private final Nav nav;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final ExecutorService heroExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "ff-hero");
        t.setDaemon(true);
        return t;
    });
    private final Zoner zoner = new Zoner(this);

    private final Page page;
    private final Header header;
    private final Zoner.Zone headerZone, heroZone, retryZone = new Zoner.Zone("retry");
    private final LinearLayout offline; // "Keine Verbindung zum Server" + retry
    private final View retryBtn;
    private int tab, gen;
    private boolean resumed, navigated, destroyed;
    private long loadedAt;

    // hero
    private final FrameLayout hero;
    private final ImageView heroBack, heroTop, logoView;
    private final TrailerBg trailer; // local trailer over the hero picture while the hero rests on a title
    private final LinearLayout htxt;
    private final TextView title, meta, desc;
    private final View play, plus, info;
    private final TextView playText;
    private final IconView plusIcon;
    private final IconView surprise; // Filme tab only: a random unwatched film
    private final Dots dots;
    private final List<Jf.Item> heroItems = new ArrayList<>();
    private int heroCur = -1, heroFails;
    private boolean heroLoading;

    private RowUi[] slots = new RowUi[0];
    private View tail;
    private FrameLayout rowBox; // the rows of all three tabs, one over the other

    // focus memory for the back stack
    private View savedFocus;
    private String savedKey;
    private int savedIdx;

    HomeView(Activity a, Jf jf, Nav nav) {
        super(a);
        this.act = a;
        this.jf = jf;
        this.nav = nav;
        setBackgroundColor(Ui.BG);
        setClipChildren(false);
        RatingFilter.init(jf);
        ratingSeen = RatingFilter.max;

        page = new Page(a);
        addView(page, new LayoutParams(-1, -1));

        // ---- hero block: 80 % of the screen (Apple TV: the first row only peeks in), its full-screen picture runs under the first row
        hero = new FrameLayout(a);
        hero.setClipChildren(false);
        page.content.addView(hero, new LinearLayout.LayoutParams(-1, Ui.dp(HERO_H)));
        heroBack = new ImageView(a);
        heroBack.setScaleType(ImageView.ScaleType.FIT_XY);
        hero.addView(heroBack, new LayoutParams(-1, Ui.dp(HERO_PIC_H)));
        heroTop = new ImageView(a);
        heroTop.setScaleType(ImageView.ScaleType.FIT_XY);
        heroTop.setAlpha(0f);
        hero.addView(heroTop, new LayoutParams(-1, Ui.dp(HERO_PIC_H)));

        htxt = new LinearLayout(a);
        htxt.setOrientation(LinearLayout.VERTICAL);
        htxt.setClipChildren(false); // the focused pill grows past the column: nothing may cut it
        htxt.setClipToPadding(false);
        htxt.setVisibility(INVISIBLE); // until the first hero is ready
        LayoutParams tp = new LayoutParams(Ui.dp(Dim.HERO_TEXT_W), -2, Gravity.BOTTOM | Gravity.START);
        tp.leftMargin = Ui.dp(MARGIN);
        tp.bottomMargin = Ui.dp(Dim.U31);
        hero.addView(htxt, tp);
        trailer = new TrailerBg(a, jf, false, true);
        hero.addView(trailer.box, hero.indexOfChild(htxt), new LayoutParams(-1, Ui.dp(HERO_PIC_H)));

        logoView = new ImageView(a);
        logoView.setScaleType(ImageView.ScaleType.FIT_XY);
        htxt.addView(logoView, new LinearLayout.LayoutParams(Ui.dp(Dim.U100), Ui.dp(Dim.U84)));
        title = Ui.text(a, "", Dim.T_HERO, Ui.TEXT, Ui.BOLD);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        htxt.addView(title, new LinearLayout.LayoutParams(-1, -2));
        meta = Ui.text(a, "", Dim.T_META, Ui.META, Ui.REGULAR);
        meta.setSingleLine(true);
        // no ellipsize: it turns the age-rating box (BoxSpan) into "OBJ"
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, -2);
        mp.topMargin = Ui.dp(Dim.S1);
        meta.setPadding(0, Ui.dp(Dim.RING), 0, Ui.dp(Dim.RING));
        htxt.addView(meta, mp);
        desc = Ui.text(a, "", Dim.T_BODY, 0xE6FFFFFF, Ui.REGULAR);
        desc.setMaxLines(3);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        desc.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(-1, -2);
        dp.topMargin = Ui.dp(Dim.S1);
        htxt.addView(desc, dp);
        HeroFit.attach(htxt, logoView, desc, 31);

        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        btns.setClipChildren(false);
        btns.setClipToPadding(false);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.topMargin = Ui.dp(Dim.S2);
        htxt.addView(btns, bp);

        LinearLayout pl = new LinearLayout(a);
        pl.setOrientation(LinearLayout.HORIZONTAL);
        pl.setGravity(Gravity.CENTER);
        pl.setClipChildren(false);
        pl.setPadding(Ui.dp(Dim.U28), 0, Ui.dp(Dim.U28), 0);
        pl.setBackground(Ui.box(0xFFFFFFFF, Dim.CTA / 2f, 0, 0));
        IconView pi = new IconView(a, IconView.PLAY, 16);
        pi.setColor(0xFF000000);
        pl.addView(pi, new LinearLayout.LayoutParams(Ui.dp(Dim.S2), Ui.dp(Dim.S2)));
        playText = Ui.text(a, "Abspielen", Dim.T_BODY, 0xFF000000, Ui.BOLD);
        LinearLayout.LayoutParams ptp = new LinearLayout.LayoutParams(-2, -2);
        ptp.leftMargin = Ui.dp(Dim.S1);
        pl.addView(playText, ptp);
        play = pl;
        btns.addView(play, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTA)));
        plusIcon = new IconView(a, IconView.PLUS, 18);
        plusIcon.setBackground(Glass.circle());
        plus = plusIcon;
        IconView ii = new IconView(a, IconView.INFO, 18);
        ii.setBackground(Glass.circle());
        info = ii;
        for (View v : new View[] {plus, info}) {
            Focus.make(v, Dim.CTA / 2f);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
            rp.leftMargin = Ui.dp(Dim.S1);
            btns.addView(v, rp);
        }
        surprise = new IconView(a, IconView.SHUFFLE, 18);
        surprise.setBackground(Glass.circle());
        surprise.setContentDescription("Überrasch mich");
        Focus.make(surprise, Dim.CTA / 2f);
        LinearLayout.LayoutParams sup = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
        sup.leftMargin = Ui.dp(Dim.S1);
        btns.addView(surprise, sup);
        surprise.setVisibility(GONE);
        Press.click(surprise, Focus.SCALE, .94f, () -> exec(() -> {
            try { Jf.Item it = jf.surprise("", 0); if (it != null) ui.post(() -> { if (!destroyed) nav.openDetail(it.id); }); } catch (Exception ignored) { failed(); }
        }));
        Focus.make(play, Dim.CTA / 2f);
        Press.click(play, Focus.SCALE, .94f, () -> { Jf.Item it = heroItem(); if (it != null) Play.item(act, jf, nav, it); });
        Press.click(plus, Focus.SCALE, .94f, this::toggleFav);
        Press.click(info, Focus.SCALE, .94f, () -> { Jf.Item it = heroItem(); if (it != null) nav.openDetail(it.id); });

        dots = new Dots(a);
        LayoutParams dlp = new LayoutParams(Ui.dp(Dim.DOTS_W), Ui.dp(Dim.S1), Gravity.BOTTOM | Gravity.END);
        dlp.rightMargin = Ui.dp(MARGIN);
        dlp.bottomMargin = Ui.dp(Dim.U36); // dot centre 40 dp above the hero's bottom edge, like the preview
        hero.addView(dots, dlp);

        offline = new LinearLayout(a);
        offline.setOrientation(LinearLayout.VERTICAL);
        offline.setGravity(Gravity.CENTER_HORIZONTAL);
        offline.setClipChildren(false);
        offline.addView(Ui.text(a, "Keine Verbindung zum Server", Dim.T_ROW, Ui.TEXT, Ui.BOLD));
        TextView rt = Ui.text(a, "Erneut versuchen", Dim.T_BODY, Ui.TEXT, Ui.BOLD);
        rt.setGravity(Gravity.CENTER);
        rt.setPadding(Ui.dp(Dim.U28), 0, Ui.dp(Dim.U28), 0);
        rt.setBackground(Glass.pill(Dim.CTA));
        Focus.make(rt, Dim.CTA / 2f);
        Press.click(rt, Focus.SCALE, .94f, this::rebuild);
        LinearLayout.LayoutParams rtp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTA));
        rtp.topMargin = Ui.dp(Dim.U20);
        offline.addView(rt, rtp);
        retryBtn = rt;
        retryZone.v.add(rt);
        offline.setVisibility(GONE);
        hero.addView(offline, new LayoutParams(-2, -2, Gravity.CENTER));

        tail = new View(a);
        rowBox = new FrameLayout(act);
        for (int i = 0; i < rows.length; i++) {
            rows[i] = new Near(act, LinearLayout.VERTICAL);
            rows[i].setVisibility(i == tab ? VISIBLE : INVISIBLE);
            rowBox.addView(rows[i], new LayoutParams(-1, -2));
        }
        rowBox.setClipChildren(false);
        page.parts = rows;
        page.content.addView(rowBox, new LinearLayout.LayoutParams(-1, -2));
        page.content.addView(tail, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.U240)));

        // ---- header (on top of everything)
        header = new Header(a, false, 0, new Header.Cb() {
            @Override public void tab(int i) { if (i <= 2) selectTab(i); else nav.goTab(i); }
            @Override public boolean tabFocus(int i) { if (i <= 2) selectTab(i); else nav.goTab(i); return true; }
            @Override public void search() { nav.openSearch(); }
            @Override public void avatar() { nav.showOverlay(Overlays.account(act, jf, nav)); }
            @Override public void back() {}
        });
        addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        headerZone = new Zoner.Zone("header");
        header.bind(headerZone.v);
        heroZone = new Zoner.Zone("hero").first();
        heroZone.v.add(play);
        heroZone.v.add(plus);
        heroZone.v.add(info);

        page.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            header.setScrollY(y);
            windowSoon();
        });
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> windowSoon());
    }

    // ------------------------------------------------------------------ building blocks

    private Jf.Item heroItem() { return heroCur >= 0 && heroCur < heroItems.size() ? heroItems.get(heroCur) : null; }


    /** Hero "+": adds the title to / removes it from the favorites (icon: plus -> check). */
    private void toggleFav() {
        Jf.Item it = heroItem();
        if (it == null) return;
        boolean want = !it.isFav;
        exec(() -> {
            try {
                jf.setFavorite(it.id, want);
                ui.post(() -> { it.isFav = want; if (heroItem() == it) plusIcon.setKind(want ? IconView.CHECK : IconView.PLUS); });
            } catch (Exception e) { failed(); }
        });
    }

    /** A background action failed: say so instead of doing nothing (TV-19). */
    private void failed() { ui.post(() -> { if (!destroyed) android.widget.Toast.makeText(act, "Das hat nicht geklappt", android.widget.Toast.LENGTH_SHORT).show(); }); }

    /** No work after destroy(): the executor is shut down then (TV-23). */
    private void exec(Runnable r) { if (!destroyed) try { io.execute(r); } catch (java.util.concurrent.RejectedExecutionException ignored) {} }

    void goTab(int i) { selectTab(i); }
    int tab() { return tab; }

    private void selectTab(int i) {
        if (i == tab) return;
        final long t0 = Marks.now();
        tab = i;
        header.setActive(i);
        rebuild();
        Marks.step("tab " + i, t0);
    }

    /** Page of tab 0/1/2: new rows and a new hero draw. */
    private void rebuild() {
        gen++;
        if (slotsTab >= 0 && slotsTab != tab) { kept[slotsTab] = slots; keptAt[slotsTab] = loadedAt; }
        loadedAt = System.currentTimeMillis();
        String pref = jf.prefs.getString(RowPrefs.PREF, "");
        if (!pref.equals(rowsPref)) dropKept();
        rowsPref = pref;
        RowUi[] old = slotsTab != tab && loadedAt - keptAt[tab] < KEEP_MS ? kept[tab] : null;
        kept[tab] = null;
        slotsTab = tab;
        into = rows[tab];
        if (old == null) into.removeAllViews();
        slots = old != null ? old : newSlots(tab);
        for (Near n : rows) {
            n.animate().cancel();
            n.setAlpha(n == into ? 0f : 1f);
            n.setVisibility(n == into ? VISIBLE : INVISIBLE); // laid out long before: showing it is only drawing
        }
        into.animate().alpha(1f).setDuration(180).start();
        heroItems.clear();
        heroCur = -1;
        heroFails = 0;
        heroLoading = false;
        htxt.setVisibility(INVISIBLE);
        offline.setVisibility(GONE);
        heroTop.animate().cancel(); // the picture of the tab before stays until the new one fades in over it: no black gap
        htxt.animate().cancel();
        htxt.setAlpha(1f);
        heroTop.setImageDrawable(null);
        heroTop.setAlpha(0f);
        dots.set(0, 0);
        page.scrollTo(0, 0);
        header.setScrolled(false);
        header.setHidden(false);
        surprise.setVisibility(tab == 1 ? VISIBLE : GONE);
        heroZone.v.remove(surprise);
        if (tab == 1) heroZone.v.add(surprise);
        loadHeroItems();
        final int g = gen;
        for (int i = 0; i < slots.length && i < 2; i++) if (slots[i].json == null && old == null) loadRow(i); // hero and the first visible rows now, the rest one per frame or two
        for (int i = old == null ? 2 : 0; i < slots.length; i++) if (slots[i].json == null) { final int slot = i; ui.postDelayed(() -> { if (g == gen && !destroyed) loadRow(slot); }, (old == null ? 0 : 500) + i * 32); } // kept page: only rows that had too few titles, once the switch is over
    }

    private static final long KEEP_MS = 10 * 60_000;
    private final RowUi[][] kept = new RowUi[3][]; // built rows of the other two tabs: switching only swaps them in
    private final long[] keptAt = new long[3];
    private int slotsTab = -1; // tab the current slots belong to
    private final Near[] rows = new Near[3]; // the rows of each tab, all attached one over the other, only one visible
    private RowUi[] building; // what ahead() is at
    private Near into; // where applyRow puts a new row

    /** Forgets the built rows of the tabs not shown. */
    private void dropKept() {
        Arrays.fill(kept, null);
        building = null;
        for (Near n : rows) if (n != into) n.removeAllViews();
    }

    private RowUi[] newSlots(int t) {
        RowDef[] defs = rowsShown(t);
        RowUi[] out = new RowUi[defs.length];
        for (int i = 0; i < defs.length; i++) out[i] = new RowUi(defs[i]);
        return out;
    }

    /** Builds the rows of the film and series tabs ahead from the disk cache, one row per message and only while no key is pressed. */
    private void ahead(int t, RowUi[] pre, int slot) {
        if (destroyed || t > 2) return;
        if (t == tab || kept[t] != null) { ahead(t + 1, null, 0); return; }
        if (!resumed || !MainActivity.idle()) { ui.postDelayed(() -> ahead(t, pre, slot), 1500); return; }
        if (pre != null && pre != building) { ahead(t, null, 0); return; } // forgotten meanwhile
        RowUi[] p = pre != null ? pre : newSlots(t);
        if (pre == null) { building = p; rows[t].removeAllViews(); }
        if (slot >= p.length) { kept[t] = p; keptAt[t] = System.currentTimeMillis(); ahead(t + 1, null, 0); return; }
        String json = jf.cachedRow(p[slot].def.key);
        if (json != null) {
            RowUi[] was = slots;
            Near wasInto = into;
            long t0 = Marks.now();
            slots = p;
            into = rows[t];
            try { applyRow(slot, json); } finally { slots = was; into = wasInto; }
            Marks.step("ahead tab " + t + " row " + slot, t0);
            for (int i = 0; slot < 2 && i < 7 && i < p[slot].pics.size(); i++) Img.reload(p[slot].pics.get(i)); // what the first screen shows
        }
        ui.postDelayed(() -> ahead(t, p, slot + 1), 60);
    }

    /** Page dots: the active one is a short bar (preview: 5 dp dots, 22 dp bar, gap 6, white at 30 %). */
    static final class Dots extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        int n, cur;
        Dots(android.content.Context c) { super(c); }
        void set(int n, int cur) { this.n = n; this.cur = cur; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float dot = Ui.dp(Dim.DOT), bar = Ui.dp(Dim.DOT_BAR), gap = Ui.dp(Dim.DOT_GAP), x = getWidth(), y = getHeight() / 2f;
            for (int i = n - 1; i >= 0; i--) {
                float w = i == cur ? bar : dot;
                p.setColor(i == cur ? 0xFFFFFFFF : 0x4DFFFFFF);
                r.set(x - w, y - dot / 2, x, y + dot / 2);
                c.drawRoundRect(r, dot / 2, dot / 2, p);
                x -= w + gap;
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    void start() {
        headerZone.v.get(header.tabView(0)).requestFocus();
        rebuild();
        ui.postDelayed(() -> ahead(1, null, 0), 3000);
    }

    private String rowsPref = ""; // pref_rows the shown rows were built from
    private int ratingSeen = RatingFilter.max; // age limit the shown rows were filtered with

    @Override void resume() {
        resumed = true;
        if (ratingSeen != RatingFilter.max || tab == 0 && !rowsPref.equals(jf.prefs.getString(RowPrefs.PREF, ""))) { // rows were re-ordered / hidden, or the age limit changed, in the settings
            ratingSeen = RatingFilter.max;
            dropKept();
            slotsTab = -1; // build anew
            rebuild();
            ui.removeCallbacks(heroTick);
            ui.postDelayed(heroTick, HERO_MS);
            return;
        }
        ui.removeCallbacks(heroTick);
        if (heroItems.size() > 1) ui.postDelayed(heroTick, HERO_MS);
        if (heroCur >= 0) startTrailer(heroCur);
        if (System.currentTimeMillis() - loadedAt > 20000) { // back from the player / a title page: progress and favorites changed
            loadedAt = System.currentTimeMillis();
            reloadRows("resume", Browse.STALE, "fav", Browse.LATER, Browse.NEW_EPS);
        }
        windowSoon();
    }

    /** Fetches the named rows again and swaps them in only if they differ from what is shown. */
    private void reloadRows(String... keys) {
        final int g = gen;
        for (int i = 0; i < slots.length; i++) {
            for (String k : keys) {
                if (!slots[i].def.key.equals(k)) continue;
                final int slot = i;
                exec(() -> {
                    try {
                        String fresh = Browse.isExtra(k) ? Browse.fetch(jf, k) : jf.fetchRow(k);
                        ui.post(() -> { if (g == gen && !destroyed && slot < slots.length && !fresh.equals(slots[slot].json)) applyRow(slot, fresh); });
                    } catch (Exception ignored) {}
                });
            }
        }
    }

    @Override void pause() {
        resumed = false;
        trailer.stop();
        ui.removeCallbacks(heroTick);
        Press.reset();
    }

    @Override void destroy() {
        destroyed = true;
        trailer.stop();
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        heroExec.shutdownNow();
    }

    @Override void rememberFocus() {
        savedFocus = act.getCurrentFocus();
        savedKey = null;
        for (RowUi r : slots) {
            int i = r.foc.indexOf(savedFocus);
            if (i >= 0) { savedKey = r.def.key; savedIdx = i; }
        }
    }

    @Override void restoreFocus() {
        header.setActive(tab);
        int si = header.focusables.indexOf(savedFocus);
        if (si >= header.tabView(0) && si <= header.tabView(Header.TABS.length - 1)) { // another header tab would re-open its page after 350 ms: rest on the own tab
            header.focusables.get(header.tabView(tab)).requestFocus();
            return;
        }
        if (savedFocus != null && savedFocus.isAttachedToWindow() && savedFocus.getVisibility() == VISIBLE) { savedFocus.requestFocus(); return; }
        if (savedKey != null) {
            for (RowUi r : slots) {
                if (r.def.key.equals(savedKey) && !r.foc.isEmpty()) { r.foc.get(Math.min(savedIdx, r.foc.size() - 1)).requestFocus(); return; }
            }
        }
        zoner.focusFirst(0);
    }

    // ------------------------------------------------------------------ hero

    private String wheelKey() { return tab == 1 ? "wheelMovie" : tab == 2 ? "wheelSeries" : "wheel"; }

    private void loadHeroItems() {
        final int g = gen;
        String key = wheelKey();
        if (heroBack.getDrawable() == null) { heroFrom(key, g, jf.cachedRow(key)); return; } // app start: at once
        ui.postDelayed(() -> { // not for a tab the user only passes
            if (g == gen) exec(() -> {
                String cached = jf.cachedRow(key);
                ui.post(() -> { if (g == gen) heroFrom(key, g, cached); });
            });
        }, 120);
    }

    private void heroFrom(String key, int g, String cached) {
        if (cached != null) setHeroItems(cached);
        exec(() -> {
            try {
                String fresh = jf.fetchRow(key); // refreshes the disk cache; the visible hero is not swapped under the user
                if (cached == null) ui.post(() -> { if (g == gen) setHeroItems(fresh); });
            } catch (Exception e) {
                if (cached == null) ui.post(() -> { // nothing cached and the server does not answer
                    if (g != gen || destroyed || !heroItems.isEmpty()) return;
                    offline.setVisibility(VISIBLE);
                    if (!navigated) retryBtn.requestFocus();
                });
            }
        });
    }

    private void setHeroItems(String json) {
        if (destroyed || !heroItems.isEmpty()) return;
        for (Jf.Item it : Jf.parse(json)) {
            if (it.backdropTag != null && heroItems.size() < 5) heroItems.add(it);
        }
        if (heroItems.isEmpty()) return;
        offline.setVisibility(GONE);
        dots.set(heroItems.size(), 0);
        loadHero(0);
    }

    private final Runnable heroTick = new Runnable() {
        @Override public void run() {
            if (destroyed || !resumed) return;
            // nobody sees the hero while another tab is open or the page is scrolled down: do not decode pictures for it
            boolean seen = page.getVisibility() == VISIBLE && page.getScrollY() < Ui.dp(HERO_H) / 2;
            if (seen && heroItems.size() > 1 && !heroLoading && TrailerLogic.heroMayRotate(trailer.busy()) && jf.prefs.getBoolean(PhoneSettings.HERO_AUTOPLAY, true)) loadHero((heroCur + 1) % heroItems.size());
            ui.postDelayed(this, HERO_MS);
        }
    };

    /** Trailer of the hero title after the dwell time; it stops at once when the hero changes, the page scrolls away or the tab changes. */
    private void startTrailer(int idx) {
        if (idx < 0 || idx >= heroItems.size()) return;
        trailer.start(heroItems.get(idx).id, () -> resumed && !destroyed && tab == 0 && heroCur == idx
                && page.getVisibility() == VISIBLE && page.getScrollY() < Ui.dp(HERO_H) / 2);
    }

    private static final class Prep { Bitmap bg, logo; boolean textDone; }

    /** Loads backdrop (+ baked scrim) and logo of hero `idx` off the main thread. The picture shows as soon as it is there; the logo may follow (waited for at most 350 ms). */
    private void loadHero(int idx) {
        heroLoading = true;
        final int g = gen;
        Jf.Item it = heroItems.get(idx);
        String next = heroItems.size() > 1 ? Jf.backdrop(heroItems.get((idx + 1) % heroItems.size()), Math.min(1920, Ui.dp(Ui.W))).url : null;
        if (next != null && !Img.onDisk(act, next)) Img.get(act, next, b -> {}); // only fetched to the disk: too big for the memory cache
        Prep p = new Prep();
        Jf.Pic lg = Jf.logo(it);
        java.util.concurrent.atomic.AtomicBoolean shown = new java.util.concurrent.atomic.AtomicBoolean(), bgDone = new java.util.concurrent.atomic.AtomicBoolean(), logoDone = new java.util.concurrent.atomic.AtomicBoolean(lg == null);
        Runnable show = () -> { if (shown.compareAndSet(false, true)) ui.post(() -> { if (g == gen) showHero(idx, p); }); };
        Img.get(act, Jf.backdrop(it, Math.min(1920, Ui.dp(Ui.W))).url, src -> {
            if (src == null || destroyed) { bgDone.set(true); show.run(); return; }
            heroExec.execute(() -> {
                try { p.bg = Img.heroScrim(src, Math.min(1920, Ui.dp(Ui.W)), Ui.dp(HERO_PIC_H), true); p.bg = Img.toGpu(p.bg); } catch (Throwable ignored) {} // its 8 MB go to the GPU before the fade, not during it
                bgDone.set(true);
                if (p.bg == null || logoDone.get()) show.run(); else ui.postDelayed(show, 350);
            });
        });
        if (lg != null) Img.get(act, lg.url, b -> {
            p.logo = b;
            logoDone.set(true);
            if (bgDone.get()) { if (shown.get()) ui.post(() -> { if (g == gen && heroCur == idx && p.textDone) heroText(it, p); }); else show.run(); }
        });
    }

    /** Logo (or title), meta line, description and buttons of the hero title. */
    private void heroText(Jf.Item it, Prep p) {
        p.textDone = true;
        if (p.logo != null) {
            HeroFit.setLogo(logoView, desc, p.logo.getWidth(), p.logo.getHeight());
            logoView.setImageBitmap(p.logo);
            logoView.setVisibility(VISIBLE);
            title.setVisibility(GONE);
        } else {
            logoView.setImageDrawable(null);
            logoView.setVisibility(GONE);
            desc.setMaxLines(3);
            title.setText(it.name);
            title.setVisibility(VISIBLE);
        }
        CharSequence line = metaLine(it, 3); // whole genres only: an ellipsis would turn the age box into "OBJ"
        for (int n = 2; n >= 0 && android.text.Layout.getDesiredWidth(line, meta.getPaint()) > Ui.dp(Dim.HERO_TEXT_W); n--) line = metaLine(it, n);
        meta.setText(line);
        desc.setText(it.overview == null ? "" : it.overview.replace('\n', ' ').trim());
        plusIcon.setKind(it.isFav ? IconView.CHECK : IconView.PLUS);
        playText.setText(it.posTicks > 0 ? "Fortsetzen" : "Abspielen");
    }

    private void showHero(int idx, Prep p) {
        heroLoading = false;
        if (destroyed) return;
        if (p.bg == null) { // picture failed: try the next one a few times, then give up until the next tick
            if (heroCur < 0 && ++heroFails < heroItems.size()) loadHero((idx + 1) % heroItems.size());
            return;
        }
        Jf.Item it = heroItems.get(idx);
        boolean first = heroCur < 0;
        heroCur = idx;
        startTrailer(idx);
        dots.set(heroItems.size(), idx);
        Runnable swap = () -> heroText(it, p);
        if (first) {
            if (heroBack.getDrawable() == null) heroBack.setImageBitmap(p.bg);
            else { // another tab's picture is still there
                heroTop.setImageBitmap(p.bg);
                heroTop.animate().alpha(1f).setDuration(200).withEndAction(() -> { heroBack.setImageBitmap(p.bg); heroTop.setAlpha(0f); heroTop.setImageDrawable(null); }).start();
            }
            swap.run();
            htxt.setVisibility(VISIBLE);
            if (!navigated && act.getCurrentFocus() == headerZone.v.get(header.tabView(0))) play.requestFocus();
            if (resumed) { ui.removeCallbacks(heroTick); ui.postDelayed(heroTick, HERO_MS); }
        } else {
            // The text fades out while the new picture fades in over the old one; only when the picture is there
            // the old text is replaced and fades back in. The picture never shows two pictures half-way: the old one
            // stays fully opaque below the fading new one.
            htxt.animate().cancel();
            heroTop.animate().cancel();
            heroTop.setImageBitmap(p.bg);
            heroTop.setAlpha(0f);
            htxt.animate().alpha(0f).setDuration(160).start();
            heroTop.animate().alpha(1f).setDuration(200).withEndAction(() -> {
                heroBack.setImageBitmap(p.bg);
                heroTop.setAlpha(0f);
                heroTop.setImageDrawable(null);
                swap.run();
                htxt.animate().alpha(1f).setDuration(160).start();
            }).start();
        }
    }

    /** "2005 · [FSK 12] · 1 Std. 52 Min. · ★ 8,2 · Drama · Krimi · Thriller" */
    static CharSequence metaLine(Jf.Item it) { return metaLine(it, 3); }

    private static CharSequence metaLine(Jf.Item it, int genres) {
        List<String> parts = new ArrayList<>();
        if (it.year > 0) parts.add(String.valueOf(it.year));
        String fsk = ShowLogic.fsk(it.rating);
        if (fsk != null) parts.add("\u0001" + fsk);
        long min = it.runTicks / 600_000_000L;
        if (min > 0 && !"Series".equals(it.type)) parts.add(Ui.duration(min));
        if (it.stars > 0) parts.add(Ui.stars(it.stars));
        for (String g : it.shownGenres()) if (genres-- > 0) parts.add(g);
        return Ui.joinMeta(parts);
    }

    // ------------------------------------------------------------------ rows

    private void loadRow(int slot) {
        final int g = gen;
        RowUi r = slots[slot];
        String cached = jf.cachedRow(r.def.key);
        if (cached != null) applyRow(slot, cached);
        exec(() -> {
            try {
                String fresh = r.def.key.equals(Top10.rowKey(true)) ? Top10.row(jf, true) : r.def.key.equals(Top10.rowKey(false)) ? Top10.row(jf, false) : Browse.isExtra(r.def.key) ? Browse.fetch(jf, r.def.key) : jf.fetchRow(r.def.key);
                // random rows: a cached row is never swapped for a new random draw while it is on screen
                String k = r.def.key;
                boolean random = k.equals("default") || k.equals("movTop") || k.equals("serTop") || k.equals("movDrama") || k.equals("serAction");
                if (cached == null || (!random && !fresh.equals(cached))) ui.post(() -> { if (g == gen) applyRow(slot, fresh); });
            } catch (Exception ignored) {}
        });
    }

    private void applyRow(int slot, String json) {
        if (destroyed) return;
        RowUi r = slots[slot];
        List<Jf.Item> items = Jf.parse(json);
        View had = act.getCurrentFocus();
        int hadIdx = r.foc.indexOf(had);
        if (Browse.sparse(r.def.key, items.size())) {
            int zi = zones().indexOf(r.zRow);
            if (r.section != null) { into.removeView(r.section); r.section = null; clear(r); }
            r.json = null; // the same titles later must show the row again
            if (hadIdx >= 0 && zi >= 0) zoner.focusFirst(zi < zones().size() ? zi : zi - 1); // the focused row vanished: the neighbouring one
            return;
        }
        clear(r);
        r.items = items;
        r.json = json;
        r.title = Jf.rowTitle(json, r.def.title);
        int gap = Ui.dp(Dim.GAP);
        if (r.section == null) {
            LinearLayout sec = new LinearLayout(act);
            sec.setOrientation(LinearLayout.VERTICAL);
            sec.setClipChildren(false);
            LinearLayout head = new LinearLayout(act);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.S1), Ui.dp(MARGIN), 0);
            r.titleView = Ui.text(act, r.title, Dim.T_ROW, Ui.TEXT, Ui.BOLD);
            r.titleView.setSingleLine(true);
            r.titleView.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(r.titleView, new LinearLayout.LayoutParams(0, -2, 1f));
            sec.addView(head, new LinearLayout.LayoutParams(-1, -2));
            r.scroller = new FocusRow(act, Ui.dp(MARGIN), Ui.dp(MARGIN));
            r.scroller.onMove = this::windowSoon;
            sec.addView(r.scroller, new LinearLayout.LayoutParams(-1, -2));
            r.section = sec;
            int at = 0;
            for (int i = 0; i < slot; i++) if (slots[i].section != null) at++;
            into.addView(sec, at, new LinearLayout.LayoutParams(-1, -2));
        } else {
            r.titleView.setText(r.title);
        }
        boolean top10 = r.def.key.startsWith("top10");
        for (Jf.Item it : items) {
            Cards.C c = r.def.landscape ? landscapeCard(it, gap, r.def.title) : Cards.poster(act, it, Dim.POSTER_W, Dim.POSTER_H, 0, false, gap);
            if (!r.def.landscape) wireOpen(c.focus, it);
            if (top10) { // rank numeral as an outline, the poster covers its right part (preview `.t10`: 250 px, overlap 30)
                r.scroller.items.addView(new PhoneRows.Numeral(act, items.indexOf(it) + 1, Dim.POSTER_H * 1.4f), new LinearLayout.LayoutParams(-2, Ui.dp(Dim.POSTER_H)));
                ((LinearLayout.LayoutParams) c.wrap.getLayoutParams()).leftMargin = -Ui.dp(30);
            }
            r.wraps.add(c.wrap);
            r.scroller.items.addView(c.wrap);
            r.pics.add(c.pic);
            r.foc.add(c.focus);
        }
        if (r.def.grid != null) { // more to see: the last card opens the whole list
            View end = endCard(r);
            r.wraps.add(end);
            r.scroller.items.addView(end);
            r.foc.add(end);
        }
        r.zRow.last = Math.min(r.zRow.last, r.foc.size() - 1);
        if (hadIdx >= 0 && hadIdx < r.foc.size()) r.foc.get(hadIdx).requestFocus(); // the row was rebuilt under the user's focus
        windowSoon();
    }

    /** Dark card at the end of a row: round "›" and "Alle anzeigen"; OK opens the grid. Same size as the row's cards. */
    private View endCard(RowUi r) {
        boolean land = r.def.landscape;
        int w = Ui.dp(land ? 208 : 120), h = Ui.dp(land ? 117 : 180);
        FrameLayout f = new FrameLayout(act);
        f.setClipChildren(false);
        f.setBackground(Ui.box(Ui.CARD, Dim.R_CARD, 0, 0));
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        IconView ch = new IconView(act, IconView.CHEVRON, 20);
        ch.setBackground(Ui.oval(0x26FFFFFF, 0, 0));
        col.addView(ch, new LinearLayout.LayoutParams(Ui.dp(Dim.U40), Ui.dp(Dim.U40)));
        TextView t = Ui.text(act, "Alle anzeigen", Dim.T_META, Ui.TEXT, Ui.MEDIUM);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = Ui.dp(Dim.S1);
        col.addView(t, tl);
        f.addView(col, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        Focus.make(f, Dim.R_CARD);
        Press.click(f, Focus.SCALE, .94f, () -> nav.openGrid(gridOf(r)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        f.setLayoutParams(lp);
        return f;
    }

    private Grid gridOf(RowUi r) {
        if (r.def.grid != null) return r.def.grid.copy(); // the grid screen changes sort/filter: never on the row's own spec
        Grid g = new Grid();
        g.title = r.title;
        g.staticJson = r.json;
        return g;
    }

    private void clear(RowUi r) {
        r.wraps.clear(); r.foc.clear(); r.pics.clear();
        if (r.scroller != null) r.scroller.items.removeAllViews();
    }

    /** OK opens the title page (a collection opens its films as a grid). */
    private void wireOpen(View f, Jf.Item it) {
        Press.click(f, Focus.SCALE, .94f, () -> openItem(it));
        f.setOnLongClickListener(v -> { itemMenu(it, "Weiterschauen"); return true; });
    }

    /** Long press (OK held) on a card: details, "Später ansehen", watched flag, "Aus Weiterschauen entfernen", favorite. */
    private void itemMenu(Jf.Item it, String row) {
        List<Overlays.Row> rows = new ArrayList<>();
        final boolean set = "BoxSet".equals(it.type);
        final String tid = Browse.laterId(it);
        rows.add(Overlays.Row.head(it.isEpisode() && it.series != null ? it.series : it.name));
        rows.add(new Overlays.Row("Details", null, () -> openItem(it)).first());
        if (!set) {
            final boolean later = Browse.isLater(jf, tid);
            rows.add(new Overlays.Row(later ? "Von der Merkliste nehmen" : "Merken", null, () -> exec(() -> {
                try { Browse.setLater(jf, tid, !later); ui.post(() -> { if (destroyed) return; android.widget.Toast.makeText(act, later ? "Entfernt" : "Zur Merkliste hinzugefügt", android.widget.Toast.LENGTH_SHORT).show(); reloadRows(Browse.LATER); }); } catch (Exception ignored) { failed(); }
            })));
            rows.add(new Overlays.Row(it.isPlayed ? "Als ungesehen markieren" : "Als gesehen markieren", null, () -> Overlays.all(act, nav, it, !it.isPlayed, () -> exec(() -> {
                try { jf.setPlayed(it.id, !it.isPlayed); it.isPlayed = !it.isPlayed; ui.post(() -> reloadRows("resume", Browse.STALE, Browse.NEW_EPS, "fav")); } catch (Exception ignored) { failed(); }
            }))));
            if (it.posTicks > 0) rows.add(new Overlays.Row("Aus " + row + " entfernen", null, () -> exec(() -> {
                try { Browse.clearProgress(jf, it.id); ui.post(() -> reloadRows("resume", Browse.STALE)); } catch (Exception ignored) { failed(); }
            })));
            rows.add(new Overlays.Row(it.isFav ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen", null, () -> exec(() -> {
                try { jf.setFavorite(tid, !it.isFav); it.isFav = !it.isFav; ui.post(() -> reloadRows("fav")); } catch (Exception ignored) { failed(); }
            })));
        }
        Overlays.menuAt(act, nav, rows);
    }

    private void openItem(Jf.Item it) {
        if ("Book".equals(it.type)) { BookReader.open(act, it.id); return; }
        if ("BoxSet".equals(it.type)) {
            Grid g = new Grid();
            g.title = it.name; g.parentId = it.id; g.sortBy = "PremiereDate"; g.ascending = true;
            nav.openGrid(g);
        } else nav.openDetail(it.id);
    }

    private Cards.C landscapeCard(Jf.Item it, int gap, String row) {
        String head = it.isEpisode() && it.series != null ? it.series : it.name;
        Cards.C c = Cards.landscape(act, it, Jf.landscape(it, Dim.WIDE_W * 2), Dim.WIDE_W, Dim.WIDE_H, head, subline(it), gap);
        // "Weiterschauen": OK plays at once from the resume position, long press opens the title page
        Press.click(c.focus, Focus.SCALE, .94f, () -> PlayerActivity.play(act, it.id, it.posTicks));
        c.focus.setOnLongClickListener(v -> { itemMenu(it, row); return true; });
        return c;
    }

    /** "S1 · E7 · Noch 10 Min." (episode) or "Noch 10 Min." (film). */
    static String subline(Jf.Item it) {
        List<String> parts = new ArrayList<>();
        if (it.isEpisode()) parts.add(it.episodeLabel(" · "));
        String rest = Cards.remaining(it);
        if (rest != null) parts.add(rest);
        else if (!it.isEpisode() && it.year > 0) parts.add(String.valueOf(it.year));
        return TextUtils.join(" · ", parts);
    }

    // ------------------------------------------------------------------ picture window (only what is near the screen)

    private final Runnable windowRun = this::runWindow;

    private void runWindow() {
        if (Img.hidden || destroyed) return;
        int h = page.getHeight(), w = page.getWidth(), y = page.getScrollY();
        if (h == 0) return;
        for (RowUi r : slots) {
            if (r.section == null) continue;
            int off = rowBox.getTop() - y, top = r.section.getTop() + off, bottom = r.section.getBottom() + off, x = r.scroller.getScrollX();
            for (int i = 0; i < r.wraps.size() && i < r.pics.size(); i++) {
                View card = r.wraps.get(i);
                RoundImage pic = r.pics.get(i);
                int cl = card.getLeft() - x, cr = card.getRight() - x;
                if (top < 2 * h && bottom > -h && cl < w * 1.5f && cr > -w / 2) Img.reload(pic);
                else if (top > 3 * h || bottom < -2 * h || cl > w * 2.5f || cr < -w * 1.5f) pic.release();
            }
        }
    }

    void windowSoon() { ui.removeCallbacks(windowRun); ui.post(windowRun); }

    /** Memory trim: pictures are dropped, the BlurHash previews stay. */
    @Override void trim() {
        for (RowUi r : slots) for (RoundImage p : r.pics) p.release();
        dropKept(); // built again when needed
    }

    // ------------------------------------------------------------------ D-pad zones: header, hero buttons, per row "Alle anzeigen" + cards

    @Override
    public List<Zoner.Zone> zones() {
        List<Zoner.Zone> out = new ArrayList<>();
        View f = act.getCurrentFocus();
        if (!headerZone.v.contains(f)) headerZone.last = header.tabView(tab);
        out.add(headerZone);
        {
            if (htxt.getVisibility() == VISIBLE) out.add(heroZone);
            else if (offline.getVisibility() == VISIBLE) out.add(retryZone);
            for (RowUi r : slots) if (r.section != null && !r.foc.isEmpty()) out.add(r.zRow);
        }
        return out;
    }

    @Override
    public void reveal(Zoner.Zone z, int idx, boolean vertical) {
        if (z == headerZone || z == heroZone || z == retryZone) {
            header.setHidden(false);
            if (vertical) page.glideTo(0);
            return;
        }
        RowUi r = (RowUi) z.tag;
        header.setHidden(true); // the text of the picture lies under the bar as soon as a row has the focus
        if (vertical) page.glideTo(rowBox.getTop() + r.section.getTop() - Ui.dp(ANCHOR));
        View card = r.wraps.get(idx);
        int at = r.scroller.items.indexOfChild(card);
        if (at > 0 && r.scroller.items.getChildAt(at - 1) instanceof PhoneRows.Numeral) card = r.scroller.items.getChildAt(at - 1); // Top 10: its number stays in the picture
        r.scroller.scrollToCard(card, Ui.dp(MARGIN));
    }

    /** BACK on the start page away from the hero: scroll up, show the bar, focus "Abspielen". False = already there (the app may close). */
    boolean backToTop() {
        View f = act.getCurrentFocus();
        if (tab != 0 || page.getScrollY() == 0 && (heroZone.v.contains(f) || headerZone.v.contains(f) || retryZone.v.contains(f))) return false;
        header.setHidden(false);
        page.glideTo(0);
        if (htxt.getVisibility() == VISIBLE) zoner.focus(heroZone, 0, true); else zoner.focusFirst(0);
        return true;
    }

    /** MENU on a focused card (or the hero): its long-press menu. False = nothing focused that has one. */
    @Override boolean menuOnFocus() {
        View f = act.getCurrentFocus();
        for (RowUi r : slots) {
            int i = r.foc.indexOf(f);
            if (i >= 0 && i < r.items.size()) { itemMenu(r.items.get(i), r.def.landscape ? r.def.title : "Weiterschauen"); return true; }
        }
        Jf.Item h = heroItem();
        if (h != null && heroZone.v.contains(f)) { itemMenu(h, "Weiterschauen"); return true; }
        return false;
    }

    @Override
    boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) navigated = true;
        return zoner.handleKey(e, act.getCurrentFocus());
    }
}
