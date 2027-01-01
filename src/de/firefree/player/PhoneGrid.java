package de.firefree.player;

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
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Grid of a library query ("Alle"): title + "N Titel", segment Alle / Ungesehen / Gesehen / Favoriten, genre and sort as bottom
 * sheets, 3 poster columns (music videos: 2 columns of 16:9). Pages are fetched while scrolling. Like LibraryView on the TV.
 */
final class PhoneGrid extends Screen {
    private static final int PAGE = 60, GRID_GAP = 10;

    final PhoneActivity a;
    private final Jf jf;
    private final Grid spec;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final Page page;
    private final LinearLayout gridBox;
    private final TextView count, genrePill, sortPill, filterPill, azPill;
    private int first; // where the list starts: 0, or the first title of the chosen letter
    private final List<TextView> seg = new ArrayList<>();
    private final List<RoundImage> pics = new ArrayList<>();
    private final int cols, cellPx;
    private final float density;
    private final String viewKey;                 // pref per library: grid of posters or list
    private final List<Jf.Item> all = new ArrayList<>(); // everything loaded so far, so a view switch needs no new request
    private boolean listMode;
    private ViewIcon viewBtn;
    private int shown, segment, run;
    private int from; // where the next page starts on the server: child mode drops titles here, so `shown` is too small
    private boolean destroyed, loading, more;
    private LinearLayout line;

    PhoneGrid(PhoneActivity a, Grid spec) {
        super(a);
        this.a = a;
        this.jf = a.jf;
        this.spec = spec;
        setBackgroundColor(Ui.BG);
        density = a.getResources().getDisplayMetrics().density;
        cols = spec.video ? 2 : 3;
        viewKey = "pref_grid_list_" + (spec.parentId != null ? "set" : spec.personId != null ? "person" : spec.types.replace(',', '_'));
        listMode = !spec.video && jf.prefs.getBoolean(viewKey, false);
        cellPx = (PhoneRows.screenWidthPx(a) - 2 * Ui.dp(P.EDGE) - (cols - 1) * Ui.dp(GRID_GAP)) / cols;

        page = new Page(a);
        page.setFillViewport(false);
        addView(page, new LayoutParams(-1, -1));

        // ---- header block scrolls with the grid
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(Ui.dp(P.EDGE), P.top + Ui.dp(P.TOP_GAP + P.CTRL + 14), Ui.dp(P.EDGE), 0);
        page.content.addView(head, new LinearLayout.LayoutParams(-1, -2));
        TextView t = Ui.text(a, spec.title, P.T_PAGE, Ui.TEXT, Ui.BOLD);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(t, new LinearLayout.LayoutParams(-1, -2));
        count = Ui.text(a, "", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
        cl.topMargin = Ui.dp(Dim.S0);
        head.addView(count, cl);

        // segment pill row (full width, four equal parts)
        LinearLayout sg = new LinearLayout(a);
        sg.setOrientation(LinearLayout.HORIZONTAL);
        sg.setGravity(Gravity.CENTER_VERTICAL);
        sg.setPadding(Ui.dp(3), Ui.dp(3), Ui.dp(3), Ui.dp(3));
        sg.setBackground(Ui.box(Ui.BAR, P.CTRL / 2f, Ui.BAR_LINE, Math.max(1, Ui.dp(1))));
        for (int i = 0; i < LibraryView.SEG.length; i++) {
            final int idx = i;
            TextView s = Ui.text(a, LibraryView.SEG[i], P.T_CAPTION, 0xBFFFFFFF, Ui.BOLD);
            s.setGravity(Gravity.CENTER);
            s.setSingleLine(true);
            PhoneRows.tap(s, () -> { segment = idx; paintSeg(); reload(); }, null);
            sg.addView(s, new LinearLayout.LayoutParams(0, Ui.dp(P.CTRL - 6), 1f));
            seg.add(s);
        }
        LinearLayout.LayoutParams sgl = new LinearLayout.LayoutParams(-1, Ui.dp(P.CTRL));
        sgl.topMargin = Ui.dp(P.S2);
        head.addView(sg, sgl);
        paintSeg();

        // genre and sort: pills that open bottom sheets (a fixed list cannot be queried again: none); at the right: view switch + random play
        genrePill = pill("Genres");
        sortPill = pill("⇅ " + LibraryView.sortName(spec.sortBy, spec.ascending));
        boolean fixed = spec.staticJson != null;
        LinearLayout pr = new LinearLayout(a);
        pr.setOrientation(LinearLayout.HORIZONTAL);
        pr.setGravity(Gravity.CENTER_VERTICAL);
        if (!fixed) {
            if (spec.genre == null) {
                pr.addView(genrePill, new LinearLayout.LayoutParams(-2, Ui.dp(34)));
                PhoneRows.tap(genrePill, this::genreSheet, null);
            }
            LinearLayout.LayoutParams spl = new LinearLayout.LayoutParams(-2, Ui.dp(34));
            if (spec.genre == null) spl.leftMargin = Ui.dp(P.S1);
            pr.addView(sortPill, spl);
            PhoneRows.tap(sortPill, this::sortSheet, null);
        }
        pr.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
        if (!spec.video) {
            viewBtn = new ViewIcon(a);
            viewBtn.setList(listMode);
            LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(Ui.dp(34), Ui.dp(34));
            vl.leftMargin = Ui.dp(P.S1);
            pr.addView(viewBtn, vl);
            PhoneRows.tap(viewBtn, this::toggleView, null);
        }
        if (!spec.types.contains("BoxSet")) {
            View rnd = PhoneRows.roundButton(a, IconView.SHUFFLE, Ui.CARD);
            rnd.setContentDescription("Zufällig abspielen");
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(Ui.dp(34), Ui.dp(34));
            rl.leftMargin = Ui.dp(P.S1);
            pr.addView(rnd, rl);
            PhoneRows.tap(rnd, this::playRandom, null);
        }
        LinearLayout.LayoutParams prl = new LinearLayout.LayoutParams(-1, -2);
        prl.topMargin = Ui.dp(P.GAP);
        head.addView(pr, prl);
        filterPill = pill(Finder.label(spec));
        azPill = pill("A–Z");
        if (Finder.fits(spec)) {
            LinearLayout find = new LinearLayout(a);
            find.addView(filterPill, new LinearLayout.LayoutParams(-2, Ui.dp(34)));
            PhoneRows.tap(filterPill, () -> Finder.filter(a, a, spec, () -> { filterPill.setText(Finder.label(spec)); reload(); }), null);
            LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-2, Ui.dp(34));
            al.leftMargin = Ui.dp(P.S1);
            find.addView(azPill, al);
            PhoneRows.tap(azPill, this::letters, null);
            LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-1, -2);
            fl.topMargin = Ui.dp(P.S1);
            head.addView(find, fl);
        }

        gridBox = new LinearLayout(a);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        gridBox.setClipChildren(false);
        gridBox.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S2), Ui.dp(P.EDGE), P.pageEnd());
        page.content.addView(gridBox, new LinearLayout.LayoutParams(-1, -2));

        // round back button, fixed top left
        View back = PhoneRows.roundButton(a, IconView.BACK, 0xB31E1E20);
        FrameLayout.LayoutParams bl = new LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL), Gravity.TOP | Gravity.START);
        bl.leftMargin = Ui.dp(P.EDGE);
        bl.topMargin = P.top + Ui.dp(P.TOP_GAP);
        addView(back, bl);
        PhoneRows.tap(back, a::back, null);

        page.setOnScrollChangeListener((v, x, y, ox, oy) -> { windowSoon(); maybeMore(); });
        page.addOnLayoutChangeListener((v, l, tt, r, b, ol, ot, or, ob) -> windowSoon());
        reload();
        if (!fixed) io.execute(() -> { if (spec.video) jf.musicVideoGenres(true); else jf.genres(true); });
    }

    private TextView pill(String text) {
        TextView p = Ui.text(a, text, P.T_CAPTION, Ui.TEXT, Ui.MEDIUM);
        p.setGravity(Gravity.CENTER);
        p.setSingleLine(true);
        p.setPadding(Ui.dp(P.GAP), 0, Ui.dp(P.GAP), 0);
        p.setBackground(Ui.box(Ui.CARD, P.CTRL / 2f, Ui.LINE, Math.max(1, Ui.dp(1))));
        return p;
    }

    private void paintSeg() {
        for (int i = 0; i < seg.size(); i++) {
            TextView s = seg.get(i);
            boolean on = i == segment;
            s.setBackground(on ? Ui.box(0xFFFFFFFF, (P.CTRL - 6) / 2f, 0, 0) : null);
            s.setTextColor(on ? 0xFF000000 : 0xBFFFFFFF);
        }
    }

    private void genreSheet() {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(new Overlays.Row("Alle Genres", null, () -> { spec.genre = null; genrePill.setText("Genres"); reload(); }).checked(spec.genre == null));
        for (String g : spec.video ? jf.musicVideoGenres(false) : ShowLogic.menu(jf.genres(false))) {
            rows.add(new Overlays.Row(g, null, () -> { spec.genre = g; genrePill.setText(g); reload(); }).checked(g.equals(spec.genre)));
        }
        a.showOverlay(PhoneRows.sheet(a, "Genre", rows));
    }

    private void sortSheet() {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Sortieren"));
        rows.addAll(LibraryView.sortRows(spec, l -> { sortPill.setText("⇅ " + l); reload(); }));
        a.showOverlay(PhoneRows.sheet(a, null, rows));
    }

    // ------------------------------------------------------------------ data

    /** Starts over (new segment / genre / sort): the grid is emptied and the first page asked for. */
    private void reload() {
        first = 0;
        azPill.setText("A–Z");
        azPill.setVisibility("SortName".equals(spec.sortBy) ? VISIBLE : GONE);
        start();
    }

    /** The letters are asked for when wanted; the list then starts at the chosen one. */
    private void letters() {
        final int g = run;
        io.execute(() -> {
            try {
                List<int[]> l = jf.letters(spec, LibraryView.SEG_FILTER[segment]);
                ui.post(() -> { if (g == run && !destroyed && isShown() && !l.isEmpty()) Finder.letters(a, a, l, (c, i) -> { azPill.setText("Ab " + c); first = i; start(); }); });
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed) PhoneTrackMenu.say(a, "Keine Verbindung zum Server."); });
            }
        });
    }

    private void start() {
        run++;
        shown = 0;
        from = first;
        all.clear();
        pics.clear();
        gridBox.removeAllViews();
        line = null;
        more = false;
        loading = false;
        count.setText("");
        page.scrollTo(0, 0);
        fetch();
    }

    /** Cache key of one page of the current query (user, types, parent, person, genre, tag, search, sort, filter, window). */
    private String pageKey(int start, int limit) {
        String q = spec.types + "|" + spec.parentId + "|" + spec.personId + "|" + spec.genre + "|" + spec.tag + "|" + spec.search + "|" + spec.sortBy + "|"
                + spec.ascending + "|" + spec.minRating + "|" + LibraryView.SEG_FILTER[segment] + "|" + start + "|" + limit
                + (spec.resume ? "|resume" : "") + ShowLogic.find(spec.uhd, spec.decade, spec.audio); // the age is applied after the cache
        return DataCache.key(jf.user(), "grid", q);
    }

    private boolean cacheable() { return spec.staticJson == null && !"Random".equals(spec.sortBy); }

    /** Parses a page answer; for a fixed list the filter of the segment is applied here. */
    private Object[] parsePage(String json) throws Exception {
        List<Jf.Item> items = Finder.within(spec, Jf.parse(json));
        int tot = spec.staticJson != null ? items.size() : new JSONObject(json).optInt("TotalRecordCount", items.size());
        if (spec.staticJson != null) { // a fixed list: filter here
            List<Jf.Item> f = new ArrayList<>();
            for (Jf.Item it : items) if (segment == 0 || segment == 1 && !it.isPlayed || segment == 2 && it.isPlayed || segment == 3 && it.isFav) f.add(it);
            items = f;
            tot = f.size();
        }
        return new Object[] {items, tot};
    }

    @SuppressWarnings("unchecked")
    private void fetch() {
        if (loading) return;
        loading = true;
        final int g = run, start = from, limit = "Random".equals(spec.sortBy) ? 300 : PAGE;
        final String key0 = cacheable() ? pageKey(start, limit) : null;
        final String filter = LibraryView.SEG_FILTER[segment];
        io.execute(() -> {
            try {
                if (key0 == null) {
                    Object[] r = parsePage(jf.library(spec, filter, start, limit));
                    ui.post(() -> { if (g == run && !destroyed) add((List<Jf.Item>) r[0], (Integer) r[1]); });
                    return;
                }
                // stored page first (instant), the server in the background; a differing first page replaces the grid in place
                final boolean[] gotCache = {false};
                final int[] cachedCount = {0};
                final java.util.concurrent.atomic.AtomicBoolean freshSeen = new java.util.concurrent.atomic.AtomicBoolean();
                DataCache.of(jf.ctx.getFilesDir()).swr(key0, "grid", start == 0 ? 60_000 : 5 * 60_000, () -> jf.library(spec, filter, start, limit), new DataCache.Sink() {
                    @Override public void data(String json, boolean cached) {
                        try {
                            Object[] r = parsePage(json);
                            List<Jf.Item> items = (List<Jf.Item>) r[0];
                            int tot = (Integer) r[1];
                            // a cached answer that arrives after the fresh one must never overwrite it
                            if (cached) { gotCache[0] = true; cachedCount[0] = items.size(); ui.post(() -> { if (g == run && !destroyed && !freshSeen.get()) add(items, tot); }); }
                            else if (!gotCache[0]) { freshSeen.set(true); ui.post(() -> { if (g == run && !destroyed) add(items, tot); }); }
                            else if (start == first) { freshSeen.set(true); ui.post(() -> { if (g == run && !destroyed && shown <= cachedCount[0] && !loading) swap(items, tot); }); } // nothing appended meanwhile
                        } catch (Exception ignored) {}
                    }

                    @Override public void fail(boolean hadCache) {
                        if (!hadCache) ui.post(() -> { if (g == run && !destroyed) failed(); });
                    }
                });
            } catch (Exception e) {
                ui.post(() -> { if (g == run && !destroyed) failed(); });
            }
        });
    }

    /** Load error: a centred message with "Erneut versuchen" (first page: starts over, later page: asks for it again). */
    private View errBox;

    private void failed() {
        loading = false;
        count.setText("");
        if (errBox != null) gridBox.removeView(errBox); // one error box, however often the scroll asks again (PH-39)
        LinearLayout box = new LinearLayout(a);
        errBox = box;
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(Ui.text(a, "Konnte nicht geladen werden.", P.T_BODY, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        TextView retry = Ui.text(a, "Erneut versuchen", P.T_BODY, Ui.TEXT, Ui.BOLD);
        retry.setGravity(Gravity.CENTER);
        retry.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        retry.setBackground(Glass.panel(P.CTA / 2f));
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, Ui.dp(P.CTA));
        rl.topMargin = Ui.dp(P.S2);
        box.addView(retry, rl);
        PhoneRows.tap(retry, () -> { gridBox.removeView(box); if (shown == 0) reload(); else fetch(); }, null);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = Ui.dp(shown == 0 ? 80 : P.S2);
        gridBox.addView(box, bl);
    }

    /** The first page changed on the server: rebuild the grid from it, the scroll position stays. */
    private void swap(List<Jf.Item> items, int tot) {
        run++; // a next page still on its way belongs to the old list
        final int y = page.getScrollY();
        all.clear();
        pics.clear();
        gridBox.removeAllViews();
        line = null;
        shown = 0;
        from = first;
        add(items, tot);
        page.post(() -> page.scrollTo(0, y));
    }

    /** Loads the next page into the cache before the user gets there (fetch() then finds it stored). */
    private void prefetchNext() {
        if (!cacheable() || !more) return;
        final int g = run, start = from, limit = PAGE;
        final String filter = LibraryView.SEG_FILTER[segment], key = pageKey(start, limit);
        io.execute(() -> {
            try {
                DataCache dc = DataCache.of(jf.ctx.getFilesDir());
                if (g != run || destroyed || dc.fresh(key, 5 * 60_000L)) return;
                long t = android.os.SystemClock.uptimeMillis();
                dc.put(key, jf.library(spec, filter, start, limit));
                DataCache.note("prefetch", "grid", android.os.SystemClock.uptimeMillis() - t);
            } catch (Exception ignored) {}
        });
    }

    private void add(List<Jf.Item> items, int all0) {
        loading = false;
        from += PAGE;
        more = spec.staticJson == null && !"Random".equals(spec.sortBy) && from < all0;
        int tot = spec.fsk < RatingFilter.ALL ? shown + items.size() : all0; // the server cannot count by age
        count.setText(String.format(Locale.GERMANY, "%,d", tot) + " Titel");
        if (items.isEmpty() && shown == 0 && !more) {
            TextView e = Ui.text(a, "Keine Titel.", P.T_BODY, Ui.INK3, Ui.REGULAR);
            gridBox.addView(e, new LinearLayout.LayoutParams(-2, -2));
            return;
        }
        all.addAll(items);
        render(items);
        windowSoon();
        if (more && (shown < 24 || items.size() < cols)) fetch(); // a filtered page may hold too few to scroll on
        else prefetchNext();
    }

    /** Draws items as cards (3 columns) or as list rows, one after the other at the end of the grid. */
    private void render(List<Jf.Item> items) {
        float wDp = cellPx / density;
        for (Jf.Item it : items) {
            if (listMode) {
                gridBox.addView(listRow(it), new LinearLayout.LayoutParams(-1, -2));
                shown++;
                continue;
            }
            if (shown % cols == 0 || line == null) {
                line = new LinearLayout(a);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setClipChildren(false);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
                ll.topMargin = Ui.dp(shown == 0 ? 0 : 18);
                gridBox.addView(line, ll);
            }
            int gapX = shown % cols == cols - 1 ? 0 : Ui.dp(GRID_GAP);
            Cards.C c = spec.video ? videoCard(it, wDp, gapX) : Cards.poster(a, it, wDp, wDp * 1.5f, 2, true, gapX);
            PhoneRows.tap(c.focus, () -> open(it), null);
            line.addView(c.wrap);
            shown++;
            pics.add(c.pic);
        }
    }

    /** List row: small poster, title, "Jahr · Dauer · Bewertung", genres. */
    private View listRow(Jf.Item it) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(P.S1), 0, Ui.dp(P.S1));
        FrameLayout pf = new FrameLayout(a);
        RoundImage img = new RoundImage(a, Ui.dp(P.R_SMALL));
        pf.addView(img, new FrameLayout.LayoutParams(-1, -1));
        img.film = it;
        Img.later(img, Jf.poster(it, Math.min(1080, Ui.dp(96)))); // real height in px, not a fixed guess
        pics.add(img);
        if (it.isPlayed) pf.addView(Cards.seen(a));
        row.addView(pf, new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(96)));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = Ui.text(a, it.name, P.T_LEAD, Ui.TEXT, Ui.BOLD);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name, new LinearLayout.LayoutParams(-1, -2));
        List<String> meta = new ArrayList<>();
        if (it.year > 0) meta.add(String.valueOf(it.year));
        long min = it.runTicks / 600_000_000L;
        if (min > 0 && !"Series".equals(it.type)) meta.add(Ui.duration(min));
        if ("Series".equals(it.type) && it.unplayed > 0) meta.add(it.unplayed + " ungesehen");
        if (it.stars > 0) meta.add(Ui.stars(it.stars));
        if (!meta.isEmpty()) {
            TextView m = Ui.text(a, TextUtils.join(" · ", meta), P.T_CAPTION, Ui.META, Ui.REGULAR);
            LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, -2);
            ml.topMargin = Ui.dp(Dim.S0);
            col.addView(m, ml);
        }
        if (!it.genres.isEmpty()) {
            TextView g = Ui.text(a, TextUtils.join(", ", it.shownGenres().subList(0, Math.min(3, it.shownGenres().size()))), P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            g.setSingleLine(true);
            g.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, -2);
            gl.topMargin = Ui.dp(Dim.S0);
            col.addView(g, gl);
        }
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
        cl.leftMargin = Ui.dp(P.GAP);
        row.addView(col, cl);
        PhoneRows.tap(row, () -> open(it), null);
        return row;
    }

    private void toggleView() {
        listMode = !listMode;
        jf.prefs.edit().putBoolean(viewKey, listMode).apply();
        viewBtn.setList(listMode);
        shown = 0;
        line = null;
        pics.clear();
        gridBox.removeAllViews();
        render(new ArrayList<>(all));
        windowSoon();
    }

    /** "Zufällig abspielen": one random title of what is listed now (same filter, genre, search ...); a series plays its next episode. */
    private boolean picking; // a second tap while the pick loads is ignored
    private void playRandom() {
        if (picking) return;
        picking = true;
        PhoneTrackMenu.say(a, "Lädt …");
        final int seg = segment;
        io.execute(() -> {
            Jf.Item pick = null;
            try {
                List<Jf.Item> list;
                if (spec.staticJson != null) {
                    list = new ArrayList<>();
                    for (Jf.Item it : Jf.parse(spec.staticJson)) if (seg == 0 || seg == 1 && !it.isPlayed || seg == 2 && it.isPlayed || seg == 3 && it.isFav) list.add(it);
                } else {
                    Grid g = spec.copy();
                    g.sortBy = "Random"; g.ascending = true;
                    list = Finder.within(g, Jf.parse(jf.library(g, LibraryView.SEG_FILTER[seg], 0, g.fsk < RatingFilter.ALL ? 100 : 1)));
                }
                if (!list.isEmpty()) pick = list.get(new java.util.Random().nextInt(list.size()));
            } catch (Exception ignored) {}
            final Jf.Item it = pick;
            ui.post(() -> {
                picking = false;
                if (destroyed) return;
                if (it == null || "BoxSet".equals(it.type)) { PhoneTrackMenu.say(a, "Nichts zum Abspielen gefunden."); return; }
                if ("Series".equals(it.type)) Play.next(a, jf, a, it.id);
                else PlayerActivity.play(a, it.id, spec.video ? 0 : it.posTicks); // continues at the saved position (the "Fortsetzen / Von vorn" question annoyed)
            });
        });
    }

    /** Round switch button: shows the layout it switches TO (list lines in grid mode, 2x2 squares in list mode). */
    private static final class ViewIcon extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private boolean list;
        ViewIcon(android.content.Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(Ui.dp(1.5f));
            p.setColor(0xFFF0F0F2);
            setBackground(Ui.oval(Ui.CARD, 0x1FFFFFFF, Math.max(1, Ui.dp(1))));
            setContentDescription("Ansicht wechseln");
        }
        void setList(boolean l) { list = l; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), u = w / 34f, x0 = 10 * u, x1 = 24 * u;
            if (list) { // now a list: offer the grid
                float m = 17 * u, g = 2.2f * u;
                for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++) {
                    float l = i == 0 ? x0 : m + g, t = j == 0 ? x0 : m + g;
                    r.set(l, t, l + (m - g - x0), t + (m - g - x0));
                    c.drawRoundRect(r, 1.5f * u, 1.5f * u, p);
                }
            } else {
                for (int i = 0; i < 3; i++) { float y = (12 + i * 5) * u; c.drawLine(x0, y, x1, y, p); }
            }
        }
    }

    /** 16:9 card of a music video: "Künstler - Titel" and "Künstler · Jahr". */
    private Cards.C videoCard(Jf.Item it, float wDp, int gapX) {
        String ar = it.artist == null ? "" : it.artist;
        String name = ar.isEmpty() || it.name.contains(" - ") ? it.name : ar + " - " + it.name;
        String sub = ar + (it.year > 0 ? (ar.isEmpty() ? "" : " · ") + it.year : "");
        Cards.C c = Cards.landscape(a, it, Jf.landscape(it, Math.min(1080, Ui.dp(wDp))), wDp, wDp * 9f / 16f, name, sub, gapX);
        c.pic.cutBars(); // many video stills are 4:3 with black bars baked in
        return c;
    }

    private void maybeMore() {
        if (more && !loading && page.getScrollY() + page.getHeight() * 3 > page.content.getHeight()) fetch();
    }

    private void open(Jf.Item it) {
        if ("Book".equals(it.type)) { BookReader.open(a, it.id); return; } // ebooks open in the reader, not a detail page
        if (spec.video) { PlayerActivity.play(a, it.id, 0); return; }
        if ("BoxSet".equals(it.type)) {
            Grid g = new Grid();
            g.title = it.name; g.parentId = it.id; g.sortBy = "PremiereDate"; g.ascending = true;
            a.openGrid(g);
        } else a.openDetail(it.id);
    }

    // ------------------------------------------------------------------ picture window

    private final Runnable windowRun = this::runWindow;
    private void runWindow() { if (!destroyed) Windowing.run(pics, page); }
    private void windowSoon() { ui.removeCallbacks(windowRun); ui.post(windowRun); }

    @Override void resume() { windowSoon(); }
    @Override void trim() { for (RoundImage p : pics) p.release(); }
    @Override void destroy() { destroyed = true; ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    @Override boolean handleKey(KeyEvent e) { return false; }
}
