package de.firefree.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * "Alle anzeigen" (preview f-alle): title with count, segment Alle / Ungesehen / Gesehen / Favoriten, Genres and sort menus,
 * and a grid of 8 posters per line with title and year. OK on a poster opens its title page.
 */
final class LibraryView extends Screen implements Zoner.Host {
    static final int MARGIN = Dim.EDGE, PAGE = 80;
    static final String[] SEG = {"Alle", "Ungesehen", "Gesehen", "Favoriten"}, SEG_FILTER = {"", "IsUnplayed", "IsPlayed", "IsFavorite"};
    /** One row per sort + direction: {label, Jellyfin SortBy, ascending}. */
    static final Object[][] SORTS = {{"Titel A–Z", "SortName", true}, {"Titel Z–A", "SortName", false}, {"Zuletzt hinzugefügt", "DateCreated", false},
            {"Zuerst hinzugefügt", "DateCreated", true}, {"Neueste zuerst", "PremiereDate", false}, {"Älteste zuerst", "PremiereDate", true},
            {"Beste Bewertung", "CommunityRating", false}, {"Längste zuerst", "Runtime", false}, {"Kürzeste zuerst", "Runtime", true}, {"Zufällig", "Random", false}};

    private final Activity act;
    private final Jf jf;
    private final Nav nav;
    private final Grid spec;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final Zoner zoner = new Zoner(this);

    private final Page page;
    private final Header header;
    private final TextView count, genrePill, sortPill, filterPill, azPill;
    private int first; // where the list starts: 0, or the first title of the chosen letter
    private boolean jumped;
    private final List<TextView> seg = new ArrayList<>();
    private final Zoner.Zone headerZone = new Zoner.Zone("header"), ctlZone = new Zoner.Zone("ctl"), gridZone;
    private final int cols;
    private final Zoner.Zone shuffleZone = new Zoner.Zone("shuffle"), retryZone = new Zoner.Zone("retry");
    private TextView retry; // shown when the first page could not be loaded
    private final LinearLayout gridBox;
    private final List<RoundImage> pics = new ArrayList<>();
    private final List<Jf.Item> shown = new ArrayList<>();
    private int segment, total, run;
    private boolean destroyed, loading, more;
    private LinearLayout line;
    private View savedFocus;
    private boolean navigated;
    boolean embedded; // inside the Musik page: never pull the focus off its sub tabs when the grid has loaded

    /**
     * Music video grid (4 columns of wide cards, shuffle button) as a screen of its own. Entry point for the Musik page:
     * `Screen s = LibraryView.musicVideos(act, jf, nav);` then show it like any other screen (its header highlights Musik).
     */
    static Screen musicVideos(Activity a, Jf jf, Nav nav) {
        Grid g = new Grid();
        g.title = "Musikvideos"; g.types = "MusicVideo"; g.video = true; g.tab = 3; g.sortBy = "Random";
        return new LibraryView(a, jf, nav, g);
    }

    LibraryView(Activity a, Jf jf, Nav nav, Grid spec) {
        super(a);
        this.act = a;
        this.jf = jf;
        this.nav = nav;
        this.spec = spec;
        cols = Dim.cols(spec.video ? Dim.WIDE_W : Dim.POSTER_W);
        gridZone = new Zoner.Zone("grid").cols(cols);
        setBackgroundColor(Ui.BG);
        setClipChildren(false);

        page = new Page(a);
        page.setFillViewport(false);
        page.viewport = true; // cards disappear at the top edge instead of sliding under the title and filter row
        FrameLayout.LayoutParams pp = new LayoutParams(-1, -1);
        pp.topMargin = Ui.dp(Dim.U166);
        addView(page, pp);
        gridBox = new LinearLayout(a);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        gridBox.setClipChildren(false);
        gridBox.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.S1H), Ui.dp(MARGIN), Ui.dp(Dim.U60));
        page.content.addView(gridBox, new LinearLayout.LayoutParams(-1, -2));

        // title block and controls (fixed, below the header)
        TextView t = Ui.text(a, spec.title, Dim.T_PAGE, Ui.TEXT, Ui.BOLD);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        final float titlePx = t.getTextSize();
        t.setMaxWidth(Ui.dp(Dim.U400));
        LayoutParams tl = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        tl.leftMargin = Ui.dp(MARGIN);
        tl.topMargin = Ui.dp(Dim.U106);
        addView(t, tl);
        count = Ui.text(a, "", Dim.T_CAPTION, Dim.INK3, Ui.REGULAR);
        LayoutParams cl = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        cl.leftMargin = Ui.dp(MARGIN);
        cl.topMargin = Ui.dp(Dim.U143);
        addView(count, cl);

        LinearLayout ctl = new LinearLayout(a);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.setClipChildren(false);
        LayoutParams ql = new LayoutParams(-2, Ui.dp(Dim.U36), Gravity.TOP | Gravity.END);
        ql.rightMargin = Ui.dp(MARGIN);
        ql.topMargin = Ui.dp(Dim.U110);
        addView(ctl, ql);
        ctl.addOnLayoutChangeListener((v, l, tt, r, b, ol, ot, or, ob) -> { // a long title ends before the pills
            if (l != ol) t.post(() -> {
                int room = Math.max(0, Math.min(Ui.dp(Dim.U400), l - Ui.dp(MARGIN + Dim.S2)));
                t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, titlePx);
                float need = t.getPaint().measureText(spec.title);
                if (need > room) t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, titlePx * Math.max(2 / 3f, room / need * .98f));
                t.setMaxWidth(room);
            });
        });
        LinearLayout sg = new LinearLayout(a);
        sg.setOrientation(LinearLayout.HORIZONTAL);
        sg.setGravity(Gravity.CENTER_VERTICAL);
        sg.setClipChildren(false);
        sg.setPadding(Ui.dp(Dim.U3), Ui.dp(Dim.U3), Ui.dp(Dim.U3), Ui.dp(Dim.U3));
        sg.setBackground(Ui.box(Ui.BAR, Dim.CTRL / 2f, Ui.BAR_LINE, Math.max(1, Ui.dp(Dim.HAIR))));
        for (int i = 0; i < SEG.length; i++) {
            final int idx = i;
            TextView s = Ui.text(a, SEG[i], Dim.T_CAPTION, 0xBFFFFFFF, Ui.BOLD);
            s.setGravity(Gravity.CENTER);
            s.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            s.setFocusable(true);
            s.setClickable(true);
            s.setOnFocusChangeListener((v, f) -> { float sc = f && Focus.kb ? Focus.SCALE : 1f; v.animate().scaleX(sc).scaleY(sc).setDuration(Focus.MS).start(); paintSeg(); });
            Press.click(s, Focus.SCALE, .94f, () -> { segment = idx; paintSeg(); reload(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U26));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.RING);
            sg.addView(s, lp);
            seg.add(s);
            ctlZone.v.add(s);
        }
        ctl.addView(sg, new LinearLayout.LayoutParams(-2, -2));
        genrePill = pill("Genres");
        sortPill = pill("\u21C5 " + sortName(spec.sortBy, spec.ascending));
        boolean fixed = spec.staticJson != null; // a fixed list cannot be re-queried: no genre / sort menus
        if (!fixed && spec.genre == null) {
            ctl.addView(genrePill, pillLp());
            ctlZone.v.add(genrePill);
            Press.click(genrePill, Focus.SCALE, .94f, this::genreMenu);
        }
        if (!fixed) {
            ctl.addView(sortPill, pillLp());
            ctlZone.v.add(sortPill);
            Press.click(sortPill, Focus.SCALE, .94f, this::sortMenu);
        }
        filterPill = pill(Finder.label(spec));
        azPill = pill("A–Z");
        if (Finder.fits(spec)) {
            ctl.addView(filterPill, pillLp());
            ctlZone.v.add(filterPill);
            Press.click(filterPill, Focus.SCALE, .94f, () -> Finder.filter(act, nav, spec, () -> { filterPill.setText(Finder.label(spec)); reload(); }));
            ctl.addView(azPill, pillLp());
            Press.click(azPill, Focus.SCALE, .94f, this::letters);
        }
        paintSeg();
        ctlZone.skipDown(); // header DOWN lands on the first poster; the filters are one UP from the grid
        retry = pill("Erneut versuchen");
        retry.setVisibility(GONE);
        addView(retry, new LayoutParams(-2, Ui.dp(Dim.U36), Gravity.CENTER));
        retryZone.v.add(retry);
        Press.click(retry, Focus.SCALE, .94f, () -> { retry.setVisibility(GONE); if (shown.isEmpty()) reload(); else fetch(); });
        if (spec.video) { // round white shuffle button, bottom right: plays the music videos in random order
            IconView sh = new IconView(a, IconView.SHUFFLE, 22);
            sh.setColor(0xFF000000);
            sh.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
            Focus.make(sh, Dim.SHUFFLE / 2f);
            Press.click(sh, Focus.SCALE, .94f, this::shuffle);
            LayoutParams sl = new LayoutParams(Ui.dp(Dim.SHUFFLE), Ui.dp(Dim.SHUFFLE), Gravity.BOTTOM | Gravity.END);
            sl.rightMargin = Ui.dp(MARGIN);
            sl.bottomMargin = Ui.dp(Dim.S3);
            addView(sh, sl);
            shuffleZone.v.add(sh);
        }

        header = new Header(a, false, spec.tab, new Header.Cb() {
            @Override public void tab(int i) { nav.goTab(i); }
            @Override public boolean tabFocus(int i) { nav.goTab(i); return true; }
            @Override public void search() { nav.openSearch(); }
            @Override public void avatar() { nav.showOverlay(Overlays.account(act, jf, nav)); }
            @Override public void back() { nav.back(); }
        });
        addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        header.bind(headerZone.v);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> { windowSoon(); maybeMore(); });
        page.addOnLayoutChangeListener((v, l, tt, r, b, ol, ot, or, ob) -> windowSoon());
        reload();
        if (spec.staticJson == null) io.execute(() -> { if (spec.video) jf.musicVideoGenres(true); else jf.genres(true); });
    }

    /** Inside another page (MusicView "Musikvideos"): that page's header is the one shown, ours would peek through below it. */
    void hideHeader() { header.setVisibility(INVISIBLE); }

    private TextView pill(String text) {
        TextView p = Ui.text(act, text, Dim.T_CAPTION, Ui.TEXT, Ui.MEDIUM);
        p.setGravity(Gravity.CENTER);
        p.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
        p.setBackground(Ui.box(Ui.CARD, Dim.CTRL / 2f, Ui.LINE, Math.max(1, Ui.dp(Dim.HAIR))));
        Focus.make(p, Dim.CTRL / 2f);
        return p;
    }

    private LinearLayout.LayoutParams pillLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U32));
        lp.leftMargin = Ui.dp(Dim.S1);
        return lp;
    }

    private void paintSeg() {
        for (int i = 0; i < seg.size(); i++) {
            TextView s = seg.get(i);
            boolean on = i == segment, f = s.isFocused() && Focus.kb;
            s.setBackground(on ? Ui.box(0xFFFFFFFF, Dim.CTRL / 2f, 0, 0) : f ? Ui.box(0x38FFFFFF, Dim.CTRL / 2f, 0, 0) : null);
            s.setTextColor(on ? 0xFF000000 : f ? 0xFFFFFFFF : 0xBFFFFFFF);
        }
    }

    static String sortName(String key, boolean asc) {
        String any = null;
        for (Object[] s : SORTS) if (s[1].equals(key)) { if ((Boolean) s[2] == asc) return (String) s[0]; if (any == null) any = (String) s[0]; }
        return any != null ? any : (String) SORTS[2][0];
    }

    /** The sort rows (single choice over sort + direction) shared by TV and phone; `done` runs after the choice was stored in spec. */
    static List<Overlays.Row> sortRows(Grid spec, java.util.function.Consumer<String> done) {
        List<Overlays.Row> rows = new ArrayList<>();
        for (Object[] s : SORTS) {
            final String label = (String) s[0];
            rows.add(new Overlays.Row(label, null, () -> { spec.sortBy = (String) s[1]; spec.ascending = (Boolean) s[2]; done.accept(label); })
                    .checked(label.equals(sortName(spec.sortBy, spec.ascending))));
        }
        return rows;
    }

    private void genreMenu() {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Genre"));
        rows.add(new Overlays.Row("Alle Genres", null, () -> { spec.genre = null; genrePill.setText("Genres"); reload(); }).checked(spec.genre == null));
        for (String g : spec.video ? jf.musicVideoGenres(false) : ShowLogic.menu(jf.genres(false))) {
            rows.add(new Overlays.Row(g, null, () -> { spec.genre = g; genrePill.setText(g); reload(); }).checked(g.equals(spec.genre)));
        }
        nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, -1, MARGIN, 148, 300));
    }

    private void sortMenu() {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Sortieren"));
        rows.addAll(sortRows(spec, l -> { sortPill.setText("\u21C5 " + l); reload(); }));
        nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, -1, MARGIN, 148, 340));
    }

    // ------------------------------------------------------------------ data

    /** Starts over (new segment / genre / sort): the grid is cleared and the first page asked for. */
    private int from; // where the next page starts on the server: child mode drops titles here, so shown.size() is too small

    private void reload() {
        first = 0;
        jumped = false;
        azPill.setText("A–Z");
        boolean az = Finder.fits(spec) && "SortName".equals(spec.sortBy);
        azPill.setVisibility(az ? VISIBLE : GONE);
        ctlZone.v.remove(azPill);
        if (az) ctlZone.v.add(azPill);
        start();
    }

    /** The letters are asked for when wanted; the list then starts at the chosen one. */
    private void letters() {
        final int g = run;
        io.execute(() -> {
            try {
                List<int[]> l = jf.letters(spec, SEG_FILTER[segment]);
                ui.post(() -> { if (g == run && !destroyed && isShown() && azPill.isFocused() && !l.isEmpty()) Finder.letters(act, nav, l, (c, i) -> { azPill.setText("Ab " + c); first = i; jumped = true; start(); }); });
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed) android.widget.Toast.makeText(act, "Keine Verbindung zum Server.", android.widget.Toast.LENGTH_SHORT).show(); });
            }
        });
    }

    private void start() {
        run++;
        shown.clear();
        gridZone.v.clear();
        pics.clear();
        gridBox.removeAllViews();
        line = null;
        total = 0;
        from = first;
        more = false;
        loading = false;
        retry.setVisibility(GONE);
        count.setText("");
        page.scrollTo(0, 0);
        fetch();
    }

    private void fetch() {
        if (loading) return;
        loading = true;
        final int g = run, start = from;
        io.execute(() -> {
            try {
                String json = jf.library(spec, SEG_FILTER[segment], start, "Random".equals(spec.sortBy) ? 300 : PAGE);
                List<Jf.Item> items = Finder.within(spec, Jf.parse(json));
                int tot = spec.staticJson != null ? items.size() : new JSONObject(json).optInt("TotalRecordCount", items.size());
                if (spec.staticJson != null) { // a fixed list: filter here
                    List<Jf.Item> f = new ArrayList<>();
                    for (Jf.Item it : items) if (segment == 0 || segment == 1 && !it.isPlayed || segment == 2 && it.isPlayed || segment == 3 && it.isFav) f.add(it);
                    items = f;
                    tot = f.size();
                }
                final List<Jf.Item> fi = items;
                final int ft = tot;
                ui.post(() -> { if (g == run && !destroyed) add(fi, ft); });
            } catch (Exception e) {
                ui.post(() -> {
                    if (g != run || destroyed) return;
                    loading = false;
                    boolean first = shown.isEmpty();
                    if (first) count.setText("Konnte nicht geladen werden.");
                    // later page: the same pill sits at the bottom, one DOWN from the last poster
                    LayoutParams rp = (LayoutParams) retry.getLayoutParams();
                    rp.gravity = first ? Gravity.CENTER : Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                    rp.bottomMargin = first ? 0 : Ui.dp(Dim.S3);
                    retry.setLayoutParams(rp);
                    retry.setVisibility(VISIBLE);
                    if (first && !navigated && !embedded) retry.requestFocus();
                });
            }
        });
    }

    private void add(List<Jf.Item> items, int all) {
        loading = false;
        int tot = all;
        from += PAGE;
        if (spec.fsk < RatingFilter.ALL) tot = shown.size() + items.size(); // the server cannot count these
        total = tot;
        retry.setVisibility(GONE);
        more = spec.staticJson == null && !"Random".equals(spec.sortBy) && from < all;
        count.setText(items.isEmpty() && shown.isEmpty() && !more ? "Keine Titel." : String.format(java.util.Locale.GERMANY, "%,d", tot) + " Titel");
        int gap = Ui.dp(Dim.GAP);
        for (Jf.Item it : items) {
            if (shown.size() % cols == 0 || line == null) {
                line = new LinearLayout(act);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setClipChildren(false);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
                ll.topMargin = Ui.dp(shown.isEmpty() ? 0 : 26);
                gridBox.addView(line, ll);
            }
            int gapX = shown.size() % cols == cols - 1 ? 0 : gap;
            Cards.C c = spec.video ? videoCard(it, gapX) : Cards.poster(act, it, Dim.fit(Dim.POSTER_W), Dim.fit(Dim.POSTER_W) * 3 / 2, 2, true, gapX);
            Press.click(c.focus, Focus.SCALE, .94f, () -> open(it));
            if (!spec.video) c.focus.setOnLongClickListener(v -> { menu(it); return true; });
            line.addView(c.wrap);
            shown.add(it);
            gridZone.v.add(c.focus);
            pics.add(c.pic);
        }
        windowSoon();
        if ((!navigated && !embedded || jumped) && !gridZone.v.isEmpty() && shown.size() == items.size()) { jumped = false; zoner.focus(gridZone, 0, false); } // first page: the first poster
        if (more && (shown.size() < 40 || items.size() < cols)) fetch(); // a filtered page may hold too few to scroll on
    }

    /** 16:9 card of a music video: "Künstler - Titel" and "Künstler · Jahr". */
    private Cards.C videoCard(Jf.Item it, int gapX) {
        String a = it.artist == null ? "" : it.artist;
        String name = a.isEmpty() || it.name.contains(" - ") ? it.name : a + " - " + it.name;
        String sub = (a.isEmpty() ? "" : a) + (it.year > 0 ? (a.isEmpty() ? "" : " · ") + it.year : "");
        Cards.C c = Cards.landscape(act, it, Jf.landscape(it, Dim.WIDE_W * 2), Dim.fit(Dim.WIDE_W), Dim.fit(Dim.WIDE_W) * Dim.WIDE_H / Dim.WIDE_W, name, sub, gapX);
        c.pic.cutBars(); // many video stills are 4:3 with black bars baked in
        return c;
    }

    private void menu(Jf.Item it) { ItemMenu.show(act, nav, jf, it, null); }

    /** MENU on a focused poster: its item menu. */
    @Override boolean menuOnFocus() {
        int i = gridZone.v.indexOf(act.getCurrentFocus());
        if (spec.video || i < 0 || i >= shown.size()) return false;
        menu(shown.get(i));
        return true;
    }

    private boolean shuffling;
    private void shuffle() {
        if (shuffling) return; // a second OK while the first pick loads would start two players
        shuffling = true;
        ui.postDelayed(() -> shuffling = false, 1500);
        shuffleVideos(act, jf, null);
    }

    /** Plays music videos in random order; `first` (an id, may be null) is the one to begin with. */
    static void shuffleVideos(Activity act, Jf jf, String first) {
        android.widget.Toast.makeText(act, "Lädt …", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                Grid g = new Grid();
                g.types = "MusicVideo"; g.sortBy = "Random";
                List<Jf.Item> l = new ArrayList<>(Jf.parse(jf.library(g, "", 0, 200))); // shortcut: 200 at random, enough for a day of videos
                if (first != null) {
                    l.removeIf(x -> x.id.equalsIgnoreCase(first));
                    l.addAll(0, Jf.parse(jf.http("GET", "/Items?userId=" + jf.user() + "&IncludeItemTypes=MusicVideo&Ids=" + first, null, 15000)));
                }
                act.runOnUiThread(() -> { if (!act.isDestroyed()) PlayerActivity.playQueue(act, l, 0); });
            } catch (Exception e) {
                act.runOnUiThread(() -> android.widget.Toast.makeText(act, "Die Musikvideos ließen sich nicht laden", android.widget.Toast.LENGTH_LONG).show());
            }
        }, "ff-videos").start();
    }

    private void maybeMore() {
        if (more && !loading && page.getScrollY() + page.getHeight() * 2 > gridBox.getHeight()) fetch();
    }

    private void open(Jf.Item it) {
        if ("Book".equals(it.type)) { BookReader.open(act, it.id); return; }
        if (spec.video) { PlayerActivity.playQueue(act, shown, Math.max(0, shown.indexOf(it))); return; }
        if ("BoxSet".equals(it.type)) {
            Grid g = new Grid();
            g.title = it.name; g.parentId = it.id; g.sortBy = "PremiereDate"; g.ascending = true;
            nav.openGrid(g);
        } else nav.openDetail(it.id);
    }

    // ------------------------------------------------------------------ picture window, zones

    private final Runnable windowRun = this::runWindow;
    private void runWindow() { Windowing.run(pics, page); }
    void windowSoon() { ui.removeCallbacks(windowRun); ui.post(windowRun); }

    @Override void trim() { for (RoundImage p : pics) p.release(); }
    @Override void pause() { Press.reset(); }
    @Override void resume() { windowSoon(); }
    @Override void destroy() { destroyed = true; ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    @Override void rememberFocus() { savedFocus = act.getCurrentFocus(); }
    @Override void restoreFocus() {
        if (savedFocus != null && savedFocus.isAttachedToWindow() && savedFocus.getVisibility() == VISIBLE) savedFocus.requestFocus();
        else zoner.focusFirst(1);
    }

    /** First focus after opening: the first poster (the controls are one arrow key up). */
    void focusStart() { if (!gridZone.v.isEmpty()) zoner.focus(gridZone, 0, false); else zoner.focusFirst(1); }

    @Override
    public List<Zoner.Zone> zones() {
        List<Zoner.Zone> out = new ArrayList<>();
        if (!headerZone.v.contains(act.getCurrentFocus())) headerZone.last = header.tabView(spec.tab);
        out.add(headerZone);
        out.add(ctlZone);
        out.add(gridZone);
        if (retry.getVisibility() == VISIBLE) out.add(retryZone);
        if (spec.video) out.add(shuffleZone);
        return out;
    }

    @Override
    public void reveal(Zoner.Zone z, int idx, boolean vertical) {
        if (z == shuffleZone) return;
        if (z != gridZone) { if (vertical) page.glideTo(0); return; }
        View v = z.v.get(idx);
        View card = v;
        int top = 0;
        while (card != page.content) { top += card.getTop(); card = (View) card.getParent(); }
        int y = page.getScrollY(), h = page.getHeight();
        if (top - y < Ui.dp(Dim.U16)) page.glideTo(Math.max(0, top - Ui.dp(Dim.U16))); // room for the scaled card + ring above the first line
        else if (top + v.getHeight() + Ui.dp(Dim.U40) - y > h) page.glideTo(top + v.getHeight() + Ui.dp(Dim.U40) - h);
        maybeMore();
    }

    @Override
    boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) navigated = true;
        return zoner.handleKey(e, act.getCurrentFocus());
    }
}
