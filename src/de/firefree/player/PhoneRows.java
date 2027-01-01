package de.firefree.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared parts of the phone start / Filme / Serien pages: row definitions, the swipe hero, rows of cards, the bottom sheet
 * and the long-press menu. PhoneHome and PhoneBrowse are thin screens around one Feed.
 */
final class PhoneRows {
    private PhoneRows() {}

    static final int HERO_MS = 8000;

    // ------------------------------------------------------------------ row definitions (same keys and titles as the TV pages)

    static final class RowDef {
        final String key, title;
        final boolean landscape;
        final Grid grid; // target of "Alle"; null = no such link
        RowDef(String key, String title, boolean landscape, Grid grid) { this.key = key; this.title = title; this.landscape = landscape; this.grid = grid; }
    }

    private static Grid grid(String title, String types, String sort, boolean asc) {
        Grid g = new Grid();
        g.title = title; g.types = types; g.sortBy = sort; g.ascending = asc;
        return g;
    }

    static RowDef[] homeRows() {
        return new RowDef[] {
            new RowDef("resume", "Weiterschauen", true, null),
            new RowDef(Browse.LATER, "Merkliste", false, null), // hidden while empty
            new RowDef(Top10.rowKey(true), "Top 10 Filme dieser Woche", false, null),
            new RowDef(Top10.rowKey(false), "Top 10 Serien dieser Woche", false, null),
            new RowDef("sim", "Weil du etwas gesehen hast", false, null),
            new RowDef("newMovies", "Neu bei Filmen", false, grid("Filme", "Movie", "DateCreated", false)),
            new RowDef("newSeries", "Neu bei Serien", false, grid("Serien", "Series", "DateCreated", false)),
            new RowDef(Browse.STALE, "Liegen geblieben", true, null), // hidden while empty
            new RowDef("fav", "Favoriten", false, null),
            new RowDef("default", "Empfohlen für dich", false, null)};
    }

    static RowDef[] browseRows(boolean series) {
        if (!series) {
            Grid drama = grid("Drama", "Movie", "SortName", true), top = grid("Hoch bewertet", "Movie", "CommunityRating", false), sets = grid("Sammlungen", "BoxSet", "SortName", true);
            drama.genre = "Drama";
            top.minRating = 7.5;
            return new RowDef[] {
                new RowDef("newMovies", "Kürzlich hinzugefügt", false, grid("Filme", "Movie", "DateCreated", false)),
                new RowDef(Top10.rowKey(true), "Top 10 Filme dieser Woche", false, null),
                new RowDef("movSim", "Weil du etwas gesehen hast", false, null),
                new RowDef("movDrama", "Drama für dich", false, drama),
                new RowDef("movTop", "Hoch bewertet", false, top),
                new RowDef("movSets", "Sammlungen", false, sets)};
        }
        Grid action = grid("Action", "Series", "SortName", true), top = grid("Hoch bewertet", "Series", "CommunityRating", false);
        action.genre = Jf.ACTION;
        top.minRating = 7.5;
        return new RowDef[] {
            new RowDef(Top10.rowKey(false), "Top 10 Serien dieser Woche", false, null),
            new RowDef("newSeries", "Kürzlich hinzugefügt", false, grid("Serien", "Series", "DateCreated", false)),
            new RowDef("serSim", "Weil du etwas gesehen hast", false, null),
            new RowDef("serTop", "Hoch bewertet", false, top),
            new RowDef("serAction", "Action", false, action)};
    }

    // ------------------------------------------------------------------ small helpers

    /** Touch feedback for a card or button: dips to 96 % while the finger is down; click and optional long press. */
    static void tap(View v, Runnable click, Runnable hold) {
        v.setFocusable(false);
        v.setClickable(true);
        v.setOnClickListener(x -> PhoneLogin.run(v, click));
        Reach.of(v);
        if (hold != null) v.setOnLongClickListener(x -> { x.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); hold.run(); return true; });
        v.setOnTouchListener((x, e) -> {
            int m = e.getActionMasked();
            if (m == MotionEvent.ACTION_DOWN) x.animate().scaleX(.96f).scaleY(.96f).setDuration(110).start();
            else if (m == MotionEvent.ACTION_UP || m == MotionEvent.ACTION_CANCEL) x.animate().scaleX(1f).scaleY(1f).setDuration(160).start();
            return false;
        });
    }

    /** Full-width row: a soft highlight while pressed (a shrinking row looks like a glitch). Click and optional long press. */
    static void tapRow(View v, Runnable click, Runnable hold) {
        v.setFocusable(false);
        v.setClickable(true);
        v.setOnClickListener(x -> click.run());
        if (hold != null) v.setOnLongClickListener(x -> { x.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); hold.run(); return true; });
        pressTint(v);
    }

    /** Pressed-state highlight as the view's foreground (leaves the background and touch listener alone, so PhoneSwipe still works). */
    static void pressTint(View v) {
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[] {android.R.attr.state_pressed}, new android.graphics.drawable.ColorDrawable(0x1FFFFFFF));
        s.addState(new int[0], new android.graphics.drawable.ColorDrawable(0));
        v.setForeground(s);
    }

    /** Round 36 dp button with a line icon on a translucent disc. */
    static View roundButton(Activity a, int icon, int fill) {
        IconView v = new IconView(a, icon, P.ICON);
        v.setColor(0xFFF0F0F2);
        v.setBackground(Glass.circle()); // one glass for every round button (fill kept in the signature for callers)
        return v;
    }

    static int screenWidthPx(Activity a) { return a.getResources().getDisplayMetrics().widthPixels; }

    // ------------------------------------------------------------------ bottom sheet

    /** Bottom sheet with rows (Overlays.Row: header rows, checked rows, colors); a tap on a row closes it and runs the action. */
    static Overlay sheet(PhoneActivity a, String title, List<Overlays.Row> rows) { return sheet(a, title, rows, null); }

    /** `top`: a view above the rows (may be null). */
    static Overlay sheet(PhoneActivity a, String title, List<Overlays.Row> rows, View top) {
        Overlay o = new Overlay(a) {
            @Override boolean handleKey(KeyEvent e) { return false; }
            @Override View first() { return null; }
        };
        o.setBackgroundColor(P.SCRIM);
        o.setAlpha(0f);
        o.setClickable(true);
        o.setOnClickListener(v -> a.closeOverlay());

        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        panel.setBackground(Glass.sheet(P.R_SHEET));

        View handle = new View(a);
        handle.setBackground(Ui.box(0x33FFFFFF, 2, 0, 0));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(Ui.dp(36), Ui.dp(4));
        hl.gravity = Gravity.CENTER_HORIZONTAL;
        hl.topMargin = Ui.dp(P.GAP);
        panel.addView(handle, hl);
        if (title != null) {
            TextView t = Ui.text(a, title, P.T_ROW, Ui.TEXT, Ui.BOLD);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), Ui.dp(P.S1));
            panel.addView(t, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, Ui.dp(P.S1), 0, 0);
        if (top != null) col.addView(top, new LinearLayout.LayoutParams(-1, -2));
        for (Overlays.Row row : rows) {
            if (row.header) {
                TextView h = Ui.text(a, row.label, P.T_CAPTION, Ui.INK3, Ui.BOLD);
                h.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), Ui.dp(Dim.S0));
                col.addView(h, new LinearLayout.LayoutParams(-1, -2));
                continue;
            }
            LinearLayout line = new LinearLayout(a);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
            StateListDrawable sl = new StateListDrawable();
            sl.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(0x1AFFFFFF));
            sl.addState(new int[0], new ColorDrawable(Color.TRANSPARENT));
            line.setBackground(sl);
            TextView t = Ui.text(a, row.label, P.T_LEAD, row.color, Ui.MEDIUM);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            if (row.small != null) line.addView(Ui.text(a, row.small, P.T_CAPTION, Ui.INK3, Ui.MEDIUM), new LinearLayout.LayoutParams(-2, -2));
            if (row.checked) line.addView(new IconView(a, IconView.CHECK, 20), new LinearLayout.LayoutParams(Ui.dp(24), Ui.dp(24)));
            line.setClickable(true);
            line.setOnClickListener(v -> { a.closeOverlay(); if (row.action != null) row.action.run(); });
            col.addView(line, new LinearLayout.LayoutParams(-1, Ui.dp(52)));
        }
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        int maxH = Math.round(a.getResources().getDisplayMetrics().heightPixels * .55f);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        panel.addView(new CappedHeight(a, sv, maxH), sp);
        panel.setPadding(0, 0, 0, P.bottom + Ui.dp(P.S1));

        o.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        panel.setTranslationY(a.getResources().getDisplayMetrics().heightPixels);
        o.post(() -> {
            o.animate().alpha(1f).setDuration(180).start();
            panel.animate().translationY(0).setDuration(240).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        });
        return o;
    }

    /** Wrapper that caps its child's height (a ScrollView inside a wrap_content panel). */
    private static final class CappedHeight extends FrameLayout {
        private final int max;
        CappedHeight(android.content.Context c, View child, int max) {
            super(c);
            this.max = max;
            addView(child, new LayoutParams(-1, -2));
        }
        @Override protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
        }
    }

    // ------------------------------------------------------------------ the page: hero + rows

    static final class Feed extends FrameLayout {
        private static final class RowUi {
            final RowDef def;
            String title, json;
            View section;
            TextView titleView;
            HorizontalScrollView scroller;
            LinearLayout items;
            final List<RoundImage> pics = new ArrayList<>();
            List<Jf.Item> list = new ArrayList<>();
            RowUi(RowDef d) { def = d; title = d.title; }
        }

        private static final class Prep { Bitmap bg, logo; }

        private final PhoneActivity a;
        private final Jf jf;
        private final String wheelKey;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
        private final ExecutorService heroExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "ff-hero");
            t.setDaemon(true);
            return t;
        });
        private final Page page;
        private final HeroBox hero;
        private final ImageView heroBack, heroTop, logoView;
        private final TrailerBg trailer; // local trailer over the hero picture while the hero rests on a title
        private final LinearLayout htxt;
        private final TextView title, meta, playText;
        private final Dots dots;
        private final List<Jf.Item> heroItems = new ArrayList<>();
        private RowUi[] slots;
        private final RowDef[] baseDefs;
        private String rowsPref = ""; // pref_rows the shown rows were built from
        private int ratingSeen = RatingFilter.ALL; // age limit the shown rows were filtered with
        private final List<RoundImage> winList = new ArrayList<>();
        private final RefreshDot dot;
        private final int slop;
        private float px0, py0;
        private boolean pullArmed, pulling, refreshing;
        private int pending;
        private long refreshAt;
        private int heroCur = -1, heroFails;
        private boolean playBusy;
        private long heroTry;
        private boolean heroLoading, resumed, destroyed;
        private long loadedAt;

        Feed(PhoneActivity act, RowDef[] defs, String wheelKey) {
            super(act);
            this.a = act;
            this.jf = act.jf;
            RatingFilter.init(jf);
            ratingSeen = RatingFilter.max;
            this.wheelKey = wheelKey;
            baseDefs = defs;
            if ("wheel".equals(wheelKey)) { // start page: order + visibility from the settings
                rowsPref = jf.prefs.getString(RowPrefs.PREF, "");
                defs = RowPrefs.arrange(rowsPref, defs, d -> d.key).toArray(new RowDef[0]);
            }
            setBackgroundColor(Ui.BG);

            page = new Page(act);
            addView(page, new LayoutParams(-1, -1));

            // ---- hero: full width, 470 dp, runs up under the status bar
            hero = new HeroBox(act);
            page.content.addView(hero, new LinearLayout.LayoutParams(-1, Ui.dp(P.HERO_H)));
            heroBack = new ImageView(act);
            heroBack.setScaleType(ImageView.ScaleType.FIT_XY);
            hero.addView(heroBack, new LayoutParams(-1, -1));
            heroTop = new ImageView(act);
            heroTop.setScaleType(ImageView.ScaleType.FIT_XY);
            heroTop.setAlpha(0f);
            hero.addView(heroTop, new LayoutParams(-1, -1));

            htxt = new LinearLayout(act);
            htxt.setOrientation(LinearLayout.VERTICAL);
            htxt.setVisibility(INVISIBLE);
            LayoutParams tp = new LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.START);
            tp.leftMargin = tp.rightMargin = Ui.dp(P.EDGE);
            tp.bottomMargin = Ui.dp(P.S3);
            hero.addView(htxt, tp);
            trailer = new TrailerBg(act, jf, true, true);
            hero.addView(trailer.box, hero.indexOfChild(htxt), new LayoutParams(-1, -1));

            logoView = new ImageView(act);
            logoView.setScaleType(ImageView.ScaleType.FIT_XY);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(Ui.dp(P.HERO_LOGO_W), Ui.dp(P.HERO_LOGO_H));
            htxt.addView(logoView, ll);
            title = Ui.text(act, "", P.T_HERO, Ui.TEXT, Ui.BOLD);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            htxt.addView(title, new LinearLayout.LayoutParams(-1, -2));
            meta = Ui.text(act, "", P.T_META, Ui.META, Ui.REGULAR);
            meta.setMaxLines(2); // no ellipsize: it would turn the FSK BoxSpan into "[OBJ]"
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, -2);
            mp.topMargin = Ui.dp(P.GAP);
            htxt.addView(meta, mp);

            LinearLayout btns = new LinearLayout(act);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            btns.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
            bp.topMargin = Ui.dp(P.S2);
            htxt.addView(btns, bp);

            LinearLayout pill = new LinearLayout(act);
            pill.setOrientation(LinearLayout.HORIZONTAL);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(Ui.dp(28), 0, Ui.dp(28), 0);
            pill.setBackground(Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
            IconView pi = new IconView(act, IconView.PLAY, 16);
            pi.setColor(0xFF000000);
            pill.addView(pi, new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
            playText = Ui.text(act, "Abspielen", P.T_LEAD, 0xFF000000, Ui.BOLD);
            LinearLayout.LayoutParams ptp = new LinearLayout.LayoutParams(-2, -2);
            ptp.leftMargin = Ui.dp(P.S1);
            pill.addView(playText, ptp);
            btns.addView(pill, new LinearLayout.LayoutParams(-2, Ui.dp(P.CTA)));
            tap(pill, () -> { Jf.Item it = heroItem(); if (it != null) playFresh(it); }, null);

            IconView info = new IconView(act, IconView.INFO, 18);
            info.setBackground(Glass.circle());
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.dp(P.CTA), Ui.dp(P.CTA));
            ip.leftMargin = Ui.dp(P.S1);
            btns.addView(info, ip);
            tap(info, () -> { Jf.Item it = heroItem(); if (it != null) a.openDetail(it.id); }, null);
            if ("wheelMovie".equals(wheelKey)) { // Filme tab: "Überrasch mich" = a random unwatched film
                IconView sur = new IconView(act, IconView.SHUFFLE, 18);
                sur.setBackground(Glass.circle());
                sur.setContentDescription("Überrasch mich");
                LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.dp(P.CTA), Ui.dp(P.CTA));
                sp.leftMargin = Ui.dp(P.S1);
                btns.addView(sur, sp);
                tap(sur, () -> io.execute(() -> {
                    try { Jf.Item it = jf.surprise("", 0); if (it != null) ui.post(() -> a.openDetail(it.id)); } catch (Exception ignored) {}
                }), null);
            }

            dots = new Dots(act);
            LayoutParams dlp = new LayoutParams(Ui.dp(140), Ui.dp(8), Gravity.BOTTOM | Gravity.END);
            dlp.rightMargin = Ui.dp(P.EDGE);
            dlp.bottomMargin = Ui.dp(36);
            hero.addView(dots, dlp);

            // ---- row sections are inserted here; the tail keeps the last row clear of the bar and mini player
            LinearLayout tail = new LinearLayout(act);
            tail.setOrientation(LinearLayout.VERTICAL);
            if (PhoneYear.season()) { // "Dein Jahr" only around the turn of the year (always reachable in Bibliothek)
                LinearLayout.LayoutParams yl = new LinearLayout.LayoutParams(-1, -2);
                yl.leftMargin = yl.rightMargin = Ui.dp(P.EDGE);
                yl.topMargin = Ui.dp(P.S3);
                tail.addView(PhoneYear.card(a, true), yl);
                PhoneYear.secure(a);
            }
            tail.addView(new View(act), new LinearLayout.LayoutParams(-1, P.pageEnd()));
            page.content.addView(tail, new LinearLayout.LayoutParams(-1, -2));

            // ---- glass bar behind the top bar: invisible over the hero, fades in once the rows scroll up under the status bar
            topGlass = new View(act); // user: no bar behind the top icons; so only the soft fade of the Musik tab, else titles run through the clock
            topGlass.setBackground(Glass.fade(true));
            topGlass.setAlpha(0f);
            addView(topGlass, new LayoutParams(-1, P.topBar() + Ui.dp(28), Gravity.TOP));

            // ---- top bar: wordmark left, avatar (settings) and round search button right (above everything), the same on every tab
            FrameLayout top = new FrameLayout(act);
            Logo logo = new Logo(act, 18);
            top.addView(logo, new LayoutParams(-2, -2, Gravity.CENTER_VERTICAL | Gravity.START));
            View search = roundButton(act, IconView.SEARCH, 0x1FFFFFFF);
            top.addView(search, new LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL), Gravity.CENTER_VERTICAL | Gravity.END));
            tap(search, a::openSearch, null);
            { // round user button (profile + settings) left of the search button
                View av = PhoneSettings.avatar(act, jf, P.CTRL);
                LayoutParams alp = new LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL), Gravity.CENTER_VERTICAL | Gravity.END);
                alp.rightMargin = Ui.dp(P.CTRL + 8);
                top.addView(av, alp);
                tap(av, a::openSettings, null);
            }
            PhoneNowIcon remote = new PhoneNowIcon(act, PhoneNowIcon.CAST, 20);
            remote.setColor(0xFFF0F0F2);
            remote.setBackground(Glass.circle());
            remote.setContentDescription("Fernbedienung");
            LayoutParams rlp = new LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL), Gravity.CENTER_VERTICAL | Gravity.END);
            rlp.rightMargin = 2 * Ui.dp(P.CTRL + 8);
            top.addView(remote, rlp);
            tap(remote, () -> PhoneRemote.open(a), null);
            LayoutParams hlp = new LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL), Gravity.CENTER_VERTICAL | Gravity.END);
            hlp.rightMargin = 3 * Ui.dp(P.CTRL + 8);
            top.addView(HomeUi.door(a), hlp);
            LayoutParams topLp = new LayoutParams(-1, Ui.dp(P.CTRL), Gravity.TOP);
            topLp.topMargin = P.top + Ui.dp(P.TOP_GAP);
            topLp.leftMargin = topLp.rightMargin = Ui.dp(P.EDGE);
            addView(top, topLp);

            dot = new RefreshDot(act);
            LayoutParams dotLp = new LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            dotLp.topMargin = P.top + Ui.dp(P.TOP_GAP);
            dot.setTranslationY(dotHidden());
            dot.setAlpha(0f);
            addView(dot, dotLp);
            slop = ViewConfiguration.get(act).getScaledTouchSlop();

            slots = new RowUi[defs.length];
            for (int i = 0; i < defs.length; i++) slots[i] = new RowUi(defs[i]);
            page.setOnScrollChangeListener((v, x, y, ox, oy) -> { glassAt(y); windowSoon(); });
            page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> windowSoon());

            heroTry = System.currentTimeMillis();
            loadHeroItems();
            for (int i = 0; i < slots.length && i < 2; i++) loadRow(i);
            ui.post(() -> { for (int i = 2; i < slots.length; i++) loadRow(i); });
            loadedAt = System.currentTimeMillis();
        }

        private View topGlass;

        /** Glass bar alpha for scroll position y: 0 while the hero is under the bar, 1 once the rows reach it (fades over one bar height). */
        private void glassAt(int y) {
            int bar = P.topBar(), start = Ui.dp(P.HERO_H - 100) - 2 * bar; // 100: the hero's buttons are dimmed before they reach the wordmark
            float f = Math.max(0f, Math.min(1f, (y - start) / (float) bar));
            if (topGlass.getAlpha() != f) topGlass.setAlpha(f);
        }

        // ---------------------------------------------------------------- lifecycle

        void scrollTop() { page.glideTo(0); }

        void resume() {
            resumed = true;
            boolean ratingChanged = ratingSeen != RatingFilter.max;
            if (ratingChanged || wheelKey.equals("wheel") && !rowsPref.equals(jf.prefs.getString(RowPrefs.PREF, ""))) { // re-ordered / hidden or the age limit changed in the settings: new sections
                ratingSeen = RatingFilter.max;
                if (wheelKey.equals("wheel")) rowsPref = jf.prefs.getString(RowPrefs.PREF, "");
                if (ratingChanged) { // the hero was drawn from unfiltered data too
                    heroItems.clear(); heroCur = -1; heroFails = 0;
                    String hc = jf.cachedRow(wheelKey);
                    if (hc != null) setHeroItems(hc);
                }
                for (RowUi r : slots) { for (RoundImage p : r.pics) p.release(); if (r.section != null) page.content.removeView(r.section); }
                RowDef[] defs = wheelKey.equals("wheel") ? RowPrefs.arrange(rowsPref, baseDefs, d -> d.key).toArray(new RowDef[0]) : baseDefs;
                slots = new RowUi[defs.length];
                for (int i = 0; i < defs.length; i++) slots[i] = new RowUi(defs[i]);
                for (int i = 0; i < slots.length && i < 2; i++) loadRow(i);
                ui.post(() -> { for (int i = 2; i < slots.length; i++) loadRow(i); });
                loadedAt = System.currentTimeMillis();
            }
            if (heroItems.isEmpty() && System.currentTimeMillis() - heroTry > 5000) { heroTry = System.currentTimeMillis(); loadHeroItems(); } // the first load failed: try again on return (PH-7)
            ui.removeCallbacks(heroTick);
            if (heroItems.size() > 1) ui.postDelayed(heroTick, HERO_MS);
            if (heroCur >= 0) startTrailer(heroCur);
            if (heroBack.getDrawable() == null && heroCur >= 0 && !heroLoading) loadHero(heroCur); // pictures were dropped by trim()
            if (System.currentTimeMillis() - loadedAt > 20000) { // back from the player / another page: progress and favorites changed
                loadedAt = System.currentTimeMillis();
                refresh("resume", Browse.STALE, "fav", Browse.LATER, Browse.NEW_EPS);
            }
            windowSoon();
        }

        void pause() {
            resumed = false;
            trailer.stop();
            ui.removeCallbacks(heroTick);
        }

        void destroy() {
            destroyed = true;
            trailer.stop();
            ui.removeCallbacksAndMessages(null);
            io.shutdownNow();
            heroExec.shutdownNow();
        }

        void trim() {
            for (RowUi r : slots) for (RoundImage p : r.pics) p.release();
            heroBack.setImageDrawable(null);
            heroTop.setImageDrawable(null);
            heroTop.setAlpha(0f);
        }

        // ---------------------------------------------------------------- hero

        /** The hero row may be cached: ask the server for the current resume position before playing a film or episode. */
        private void playFresh(Jf.Item it) {
            if ("Series".equals(it.type)) { Play.item(a, jf, a, it); return; }
            if (playBusy) return; // two taps must not start two playbacks (PH-9)
            playBusy = true;
            io.execute(() -> {
                try {
                    Jf.Item f = Jf.item(new org.json.JSONObject(jf.detail(it.id)).getJSONArray("Items").getJSONObject(0));
                    it.posTicks = f.posTicks;
                } catch (Exception ignored) {}
                ui.post(() -> { playBusy = false; if (!destroyed) Play.item(a, jf, a, it); });
            });
        }

        private Jf.Item heroItem() { return heroCur >= 0 && heroCur < heroItems.size() ? heroItems.get(heroCur) : null; }

        private void loadHeroItems() {
            String cached = jf.cachedRow(wheelKey);
            if (cached != null) setHeroItems(cached);
            io.execute(() -> {
                try {
                    String fresh = jf.fetchRow(wheelKey); // refreshes the disk cache; a shown hero is not swapped under the user
                    if (cached == null) ui.post(() -> setHeroItems(fresh));
                } catch (Exception ignored) {}
            });
        }

        private void setHeroItems(String json) {
            if (destroyed || !heroItems.isEmpty()) return;
            for (Jf.Item it : Jf.parse(json)) if (it.backdropTag != null && heroItems.size() < 5) heroItems.add(it);
            if (heroItems.isEmpty()) return;
            dots.set(heroItems.size(), 0);
            loadHero(0);
        }

        private final Runnable heroTick = new Runnable() {
            @Override public void run() {
                if (destroyed || !resumed) return;
                boolean seen = getVisibility() == VISIBLE && page.getScrollY() < Ui.dp(P.HERO_H) / 2; // nobody sees it scrolled away: no decoding for it
                if (seen && heroItems.size() > 1 && !heroLoading && TrailerLogic.heroMayRotate(trailer.busy()) && jf.prefs.getBoolean(PhoneSettings.HERO_AUTOPLAY, true)) loadHero((heroCur + 1) % heroItems.size());
                ui.postDelayed(this, HERO_MS);
            }
        };

        /** Swipe on the hero: next (+1) or previous (-1) title; the 8 s clock starts over. */
        private void step(int dir) {
            if (heroItems.size() < 2 || heroLoading || heroCur < 0) return;
            loadHero((heroCur + dir + heroItems.size()) % heroItems.size());
            ui.removeCallbacks(heroTick);
            if (resumed) ui.postDelayed(heroTick, HERO_MS);
        }

        private void loadHero(int idx) {
            heroLoading = true;
            Jf.Item it = heroItems.get(idx);
            Prep p = new Prep();
            AtomicInteger left = new AtomicInteger(2);
            Runnable check = () -> { if (left.decrementAndGet() == 0) ui.post(() -> showHero(idx, p)); };
            int wPx = Math.min(screenWidthPx(a), 1100), hPx = Math.round(wPx * (float) Ui.dp(P.HERO_H) / screenWidthPx(a));
            Img.get(a, Jf.backdrop(it, Math.min(2560, screenWidthPx(a))).url, src -> {
                if (src == null || destroyed) { check.run(); return; }
                heroExec.execute(() -> {
                    try { p.bg = scrim(src, wPx, hPx); } catch (Throwable ignored) {}
                    check.run();
                });
            });
            Jf.Pic lg = Jf.logo(it);
            if (lg == null) check.run();
            else Img.get(a, lg.url, b -> { p.logo = b; check.run(); });
        }

        /** Trailer of the hero title after the dwell time; it stops at once when the hero changes or scrolls away. */
        private void startTrailer(int idx) {
            if (idx < 0 || idx >= heroItems.size()) return;
            trailer.start(heroItems.get(idx).id, () -> resumed && !destroyed && heroCur == idx && getVisibility() == VISIBLE && page.getScrollY() < Ui.dp(P.HERO_H) / 2);
        }

        private void showHero(int idx, Prep p) {
            heroLoading = false;
            if (destroyed || idx >= heroItems.size()) return;
            if (p.bg == null) { // picture failed: try the next ones a few times, then wait for the next tick
                if (heroCur < 0 && ++heroFails < heroItems.size()) loadHero((idx + 1) % heroItems.size());
                return;
            }
            Jf.Item it = heroItems.get(idx);
            boolean first = heroCur < 0 || heroBack.getDrawable() == null;
            heroCur = idx;
            startTrailer(idx);
            dots.set(heroItems.size(), idx);
            Runnable swap = () -> {
                if (p.logo != null) {
                    float s = Math.min(Ui.dp(P.HERO_LOGO_H) / (float) p.logo.getHeight(), Ui.dp(P.HERO_LOGO_W) / (float) p.logo.getWidth());
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) logoView.getLayoutParams();
                    lp.width = Math.max(1, Math.round(p.logo.getWidth() * s));
                    lp.height = Math.max(1, Math.round(p.logo.getHeight() * s));
                    logoView.setLayoutParams(lp);
                    logoView.setImageBitmap(p.logo);
                    logoView.setVisibility(VISIBLE);
                    title.setVisibility(GONE);
                } else {
                    logoView.setImageDrawable(null);
                    logoView.setVisibility(GONE);
                    title.setText(it.name);
                    title.setVisibility(VISIBLE);
                }
                meta.setText(HomeView.metaLine(it));
                playText.setText(it.posTicks > 0 ? "Fortsetzen" : "Abspielen"); // an unstarted episode is "Abspielen", like on the title page
            };
            if (first) {
                heroBack.setImageBitmap(p.bg);
                swap.run();
                htxt.setVisibility(VISIBLE);
                if (resumed) { ui.removeCallbacks(heroTick); ui.postDelayed(heroTick, HERO_MS); }
            } else {
                // crossfade: the old picture stays opaque below the fading new one, the text fades out and back in
                htxt.animate().cancel();
                heroTop.animate().cancel();
                heroTop.setImageBitmap(p.bg);
                heroTop.setAlpha(0f);
                htxt.animate().alpha(0f).setDuration(200).start();
                heroTop.animate().alpha(1f).setDuration(320).withEndAction(() -> {
                    heroBack.setImageBitmap(p.bg);
                    heroTop.setAlpha(0f);
                    heroTop.setImageDrawable(null);
                    swap.run();
                    htxt.animate().alpha(1f).setDuration(200).start();
                }).start();
            }
        }

        // ---------------------------------------------------------------- rows

        private void loadRow(int slot) {
            RowUi r = slots[slot];
            String cached = jf.cachedRow(ck(r.def.key));
            if (cached != null) applyRow(slot, cached);
            fetch(slot, cached);
        }

        /** "Weiterschauen" is the merged Resume + NextUp row with its own cache file (the TV page keeps the plain one). */
        private String ck(String key) { return key.equals("resume") ? "phresume" : key; }

        private String fetchKey(String key) throws Exception {
            if (key.equals("resume")) return PhoneNextUp.fetch(jf);
            if (key.equals(Top10.rowKey(true))) return Top10.row(jf, true);
            if (key.equals(Top10.rowKey(false))) return Top10.row(jf, false);
            if (Browse.isExtra(key)) return Browse.fetch(jf, key);
            return jf.fetchRow(key);
        }

        private void fetch(int slot, String cached) {
            RowUi r = slots[slot];
            io.execute(() -> {
                try {
                    String fresh = fetchKey(r.def.key);
                    String k = r.def.key; // random rows: a cached row is never swapped for a new draw while it is on screen
                    boolean random = k.equals("default") || k.equals("movTop") || k.equals("serTop") || k.equals("movDrama") || k.equals("serAction");
                    if (cached == null || (!random && !fresh.equals(cached))) ui.post(() -> { if (slot < slots.length && slots[slot] == r) applyRow(slot, fresh); }); // slots may have been rebuilt meanwhile (PH-8)
                } catch (Exception e) { android.util.Log.w("ffrows", r.def.key + ": " + e.getMessage()); } // message only: TMDB errors carry no URL
            });
        }

        /** Asks the server again for these rows (after a long-press action, or when the page comes back). */
        void refresh(String... keys) {
            for (int i = 0; i < slots.length; i++) {
                for (String k : keys) if (slots[i].def.key.equals(k)) fetch(i, slots[i].json); // unchanged rows stay as they are
            }
        }

        private void applyRow(int slot, String json) {
            if (destroyed) return;
            RowUi r = slots[slot];
            List<Jf.Item> items = Jf.parse(json);
            if (Browse.sparse(r.def.key, items.size())) {
                if (r.section != null) { page.content.removeView(r.section); r.section = null; }
                r.pics.clear();
                r.json = null; // the same titles later must show the row again
                return;
            }
            r.list = items;
            r.json = json;
            r.title = Jf.rowTitle(json, r.def.title);
            if (r.section == null) {
                LinearLayout sec = new LinearLayout(a);
                sec.setOrientation(LinearLayout.VERTICAL);
                sec.setClipChildren(false);
                LinearLayout head = new LinearLayout(a);
                head.setOrientation(LinearLayout.HORIZONTAL);
                head.setGravity(Gravity.CENTER_VERTICAL);
                head.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S1), Ui.dp(P.EDGE), 0);
                r.titleView = Ui.text(a, r.title, P.T_ROW, Ui.TEXT, Ui.BOLD);
                r.titleView.setSingleLine(true);
                r.titleView.setEllipsize(TextUtils.TruncateAt.END);
                head.addView(r.titleView, new LinearLayout.LayoutParams(0, -2, 1f));
                if (r.def.grid != null) { // visible way to the whole list
                    LinearLayout all = new LinearLayout(a);
                    all.setOrientation(LinearLayout.HORIZONTAL);
                    all.setGravity(Gravity.CENTER_VERTICAL);
                    all.setPadding(Ui.dp(P.GAP), Ui.dp(P.S1), 0, Ui.dp(P.S1));
                    all.addView(Ui.text(a, "Alle", P.T_META, Ui.INK3, Ui.MEDIUM), new LinearLayout.LayoutParams(-2, -2));
                    IconView ch = new IconView(a, IconView.CHEVRON, 16);
                    ch.setColor(Ui.INK3);
                    all.addView(ch, new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
                    tap(all, () -> a.openGrid(gridOf(r)), null);
                    head.addView(all, new LinearLayout.LayoutParams(-2, -2));
                }
                sec.addView(head, new LinearLayout.LayoutParams(-1, -2));
                r.scroller = new HorizontalScrollView(a);
                r.scroller.setHorizontalScrollBarEnabled(false);
                r.scroller.setOverScrollMode(OVER_SCROLL_NEVER);
                r.scroller.setClipChildren(false);
                r.scroller.setClipToPadding(false);
                r.scroller.setOnScrollChangeListener((v, x, y, ox, oy) -> windowSoon());
                r.items = new LinearLayout(a);
                r.items.setOrientation(LinearLayout.HORIZONTAL);
                r.items.setClipChildren(false);
                r.items.setPadding(Ui.dp(P.EDGE), Ui.dp(P.BLOCK), Ui.dp(P.EDGE - P.GAP), Ui.dp(P.S3 - 6));
                r.scroller.addView(r.items, new FrameLayout.LayoutParams(-2, -2));
                sec.addView(r.scroller, new LinearLayout.LayoutParams(-1, -2));
                r.section = sec;
                int at = 1;
                for (int i = 0; i < slot; i++) if (slots[i].section != null) at++;
                page.content.addView(sec, at, new LinearLayout.LayoutParams(-1, -2));
            } else {
                r.titleView.setText(r.title);
            }
            r.items.removeAllViews();
            r.pics.clear();
            int gap = Ui.dp(P.GAP);
            for (Jf.Item it : items) {
                Cards.C c;
                if (r.def.landscape) {
                    String head = it.isEpisode() && it.series != null ? it.series : it.name;
                    c = Cards.landscape(a, it, Jf.landscape(it, Math.min(1080, Ui.dp(P.WIDE_W))), P.WIDE_W, P.WIDE_H, head, HomeView.subline(it), gap);
                    tap(c.focus, () -> Play.item(a, jf, a, it), () -> menu(it, it.posTicks > 0 ? r.def.title : null));
                } else if (r.def.key.startsWith("top10")) {
                    c = Cards.poster(a, it, P.POSTER_W, P.POSTER_H, 0, false, gap);
                    tap(c.focus, () -> open(it), () -> menu(it, null));
                    r.items.addView(new Numeral(a, r.list.indexOf(it) + 1, 170), new LinearLayout.LayoutParams(-2, Ui.dp(P.POSTER_H)));
                    ((LinearLayout.LayoutParams) c.wrap.getLayoutParams()).leftMargin = -Ui.dp(NUM_OVERLAP); // the poster covers the right part of the numeral
                } else {
                    c = Cards.poster(a, it, P.POSTER_W, P.POSTER_H, 0, false, gap);
                    tap(c.focus, () -> open(it), () -> menu(it, null));
                }
                r.items.addView(c.wrap);
                r.pics.add(c.pic);
            }
            windowSoon();
        }

        private Grid gridOf(RowUi r) {
            if (r.def.grid != null) return r.def.grid.copy(); // the grid screen changes sort/filter: never on the row's own spec
            Grid g = new Grid();
            g.title = r.title;
            g.staticJson = r.json;
            return g;
        }

        private void open(Jf.Item it) {
            if ("BoxSet".equals(it.type)) {
                Grid g = new Grid();
                g.title = it.name; g.parentId = it.id; g.sortBy = "PremiereDate"; g.ascending = true;
                a.openGrid(g);
            } else if ("Book".equals(it.type)) BookReader.open(a, it.id);
            else a.openDetail(it.id);
        }

        // ---------------------------------------------------------------- pull to refresh

        private int dotHidden() { return -(P.top + Ui.dp(P.TOP_GAP + P.CTRL + 8)); }
        private int dotShown() { return Ui.dp(54); }
        private int pullNeed() { return Ui.dp(64); }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: px0 = e.getX(); py0 = e.getY(); pullArmed = !refreshing && page.getScrollY() == 0; pulling = false; break;
                case MotionEvent.ACTION_MOVE:
                    if (pullArmed && !pulling) {
                        float dy = e.getY() - py0, dx = Math.abs(e.getX() - px0);
                        if (dy > slop && dy > dx) pulling = true; // only a clear downward drag from the very top
                    }
                    break;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: pullArmed = false; break;
                default: break;
            }
            return pulling;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!pulling) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    float pull = Math.max(0f, (e.getY() - py0 - slop) * .55f);
                    float f = Math.min(1f, pull / pullNeed());
                    dot.setAlpha(Math.min(1f, f * 1.6f));
                    dot.setTranslationY(dotHidden() + (dotShown() - dotHidden()) * f);
                    dot.setProgress(f);
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    float pull = Math.max(0f, (e.getY() - py0 - slop) * .55f);
                    pulling = false;
                    if (pull >= pullNeed()) reloadAll(); else hideDot();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL: pulling = false; hideDot(); return true;
                default: return true;
            }
        }

        private void hideDot() {
            dot.stopSpin();
            dot.animate().alpha(0f).translationY(dotHidden()).setDuration(220).setInterpolator(new AccelerateInterpolator()).start();
        }

        /** Asks the server again for the hero and every row; the indicator spins until all answered (or 8 s). */
        void reloadAll() {
            if (destroyed || refreshing) return;
            refreshing = true;
            refreshAt = System.currentTimeMillis();
            pending = slots.length + 1;
            dot.animate().cancel();
            dot.setAlpha(1f);
            dot.setTranslationY(dotShown());
            dot.startSpin();
            try {
                io.execute(() -> {
                    String f = null;
                    try { f = jf.fetchRow(wheelKey); } catch (Exception ignored) {}
                    final String fresh = f;
                    ui.post(() -> {
                        if (destroyed) return;
                        if (fresh != null) { heroItems.clear(); heroCur = -1; heroFails = 0; setHeroItems(fresh); }
                        oneDone();
                    });
                });
                for (int i = 0; i < slots.length; i++) {
                    final int slot = i;
                    io.execute(() -> {
                        String f = null;
                        try { f = fetchKey(slots[slot].def.key); } catch (Exception ignored) {}
                        final String fresh = f;
                        ui.post(() -> {
                            if (destroyed) return;
                            if (fresh != null) applyRow(slot, fresh);
                            oneDone();
                        });
                    });
                }
            } catch (RuntimeException rejected) { refreshing = false; hideDot(); return; }
            ui.postDelayed(endRefresh, 8000);
        }

        private void oneDone() { if (--pending <= 0) { ui.removeCallbacks(endRefresh); ui.postDelayed(endRefresh, Math.max(0, 700 - (System.currentTimeMillis() - refreshAt))); } }

        private final Runnable endRefresh = () -> { if (destroyed) return; refreshing = false; pending = 0; hideDot(); };

        // ---------------------------------------------------------------- long-press menu

        private void failed() { a.runOnUiThread(() -> PhoneTrackMenu.say(a, "Das hat nicht geklappt")); }

        private void menu(Jf.Item it, String resumeRow) {
            List<Overlays.Row> rows = new ArrayList<>();
            final String favId = it.isEpisode() && it.seriesId != null ? it.seriesId : it.id;
            rows.add(new Overlays.Row("Details", null, () -> {
                if ("BoxSet".equals(it.type)) open(it); else a.openDetail(it.isEpisode() && it.seriesId != null ? it.seriesId : it.id);
            }));
            if (!"BoxSet".equals(it.type)) {
                rows.add(new Overlays.Row(it.isFav ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen", null, () -> {
                    boolean want = !it.isFav;
                    io.execute(() -> { try { jf.setFavorite(favId, want); it.isFav = want; ui.post(() -> refresh("fav")); } catch (Exception ignored) { failed(); } });
                }));
                rows.add(new Overlays.Row(it.isPlayed ? "Als ungesehen markieren" : "Als gesehen markieren", null, () -> {
                    boolean want = !it.isPlayed;
                    Overlays.all(a, a, it, want, () -> io.execute(() -> { try { jf.setPlayed(it.id, want); it.isPlayed = want; ui.post(() -> refresh("resume", Browse.STALE, "fav", Browse.NEW_EPS)); } catch (Exception ignored) { failed(); } }));
                }));
            }
            if (!"BoxSet".equals(it.type)) {
                final boolean later = Browse.isLater(jf, Browse.laterId(it));
                rows.add(new Overlays.Row(later ? "Von der Merkliste nehmen" : "Merken", null, () -> io.execute(() -> {
                    try { Browse.setLater(jf, Browse.laterId(it), !later); ui.post(() -> { PhoneTrackMenu.say(a, later ? "Entfernt" : "Zur Merkliste hinzugefügt"); refresh(Browse.LATER); }); } catch (Exception ignored) { failed(); }
                })));
            }
            if (resumeRow != null) {
                rows.add(new Overlays.Row("Aus " + resumeRow + " entfernen", null, () -> io.execute(() -> {
                    try { Browse.clearProgress(jf, it.id); ui.post(() -> refresh("resume", Browse.STALE)); } catch (Exception ignored) { failed(); }
                })));
            }
            a.showOverlay(sheet(a, it.isEpisode() && it.series != null ? it.series : it.name, rows));
        }

        /** Resets the resume position, which takes the title out of "Weiterschauen". */
        private void clearProgress(String id) throws Exception {
            String body = "{\"PlaybackPositionTicks\":0}";
            try { jf.http("POST", "/UserItems/" + id + "/UserData?userId=" + jf.user(), body); }
            catch (Exception first) { jf.http("POST", "/Users/" + jf.user() + "/Items/" + id + "/UserData", body); }
        }

        // ---------------------------------------------------------------- picture window

        private final Runnable windowRun = this::runWindow;
        private void windowSoon() { ui.removeCallbacks(windowRun); ui.post(windowRun); }

        private void runWindow() {
            if (destroyed || Img.hidden) return;
            winList.clear();
            for (RowUi r : slots) if (r.section != null) winList.addAll(r.pics);
            Windowing.run(winList, page);
        }
    }

    static final int NUM_OVERLAP = 30; // dp the poster covers of its numeral (preview: margin-right -30px)

    /** Huge rank numeral drawn only as an outline (preview `.t10 b`: 170 px, weight 800, tracking -.06em, 2 px grey stroke), baseline at the bottom. */
    static final class Numeral extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String s;
        private final float wantPx;
        private final float stroke;
        private final android.graphics.Rect bounds = new android.graphics.Rect();
        private int w;
        Numeral(android.content.Context c, int n, float sizeDp) {
            super(c);
            s = String.valueOf(n);
            wantPx = Ui.dp(sizeDp);
            stroke = Math.max(2, Ui.dp(2.5f));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(0x8CFFFFFF);
            p.setTypeface(android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL));
            p.setLetterSpacing(-.06f);
            fit(Math.round(wantPx));
        }
        /** Text size so the digits (with outline) fit into `h` px, width measured from the real glyph bounds. */
        private void fit(int h) {
            p.setTextSize(100f);
            android.graphics.Rect r = new android.graphics.Rect();
            p.getTextBounds("0123456789", 0, 10, r);
            float tall = Math.max(1, r.height()) / 100f;
            p.setTextSize(Math.min(wantPx, Math.max(1, h - 2 * stroke - Ui.dp(2)) / tall));
            p.getTextBounds(s, 0, s.length(), bounds);
            w = bounds.width() + (int) Math.ceil(2 * stroke) + Ui.dp(4);
        }
        @Override protected void onMeasure(int wm, int hm) {
            int h = MeasureSpec.getSize(hm);
            fit(h);
            setMeasuredDimension(w, h);
        }
        @Override protected void onDraw(Canvas c) {
            // left edge of the real glyph at stroke + 2 dp, bottom of the glyph (round digits overshoot) stroke + 1 dp above the bottom
            c.drawText(s, -bounds.left + stroke + Ui.dp(2), getHeight() - bounds.bottom - stroke - Ui.dp(1), p);
        }
    }

    /** Round pull-to-refresh indicator: an arc that grows while pulling and spins while loading. */
    private static final class RefreshDot extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float progress;
        private android.animation.ObjectAnimator spin;
        RefreshDot(android.content.Context c) {
            super(c);
            fill.setColor(0xF01C1C1E);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeCap(Paint.Cap.ROUND);
            arc.setStrokeWidth(Ui.dp(2.5f));
            arc.setColor(0xFFFFFFFF);
            setBackground(null);
        }
        void setProgress(float f) { progress = f; setRotation(f * 200f); invalidate(); }
        void startSpin() {
            progress = .8f;
            if (spin != null) spin.cancel();
            spin = android.animation.ObjectAnimator.ofFloat(this, ROTATION, 0f, 360f);
            spin.setDuration(900);
            spin.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            spin.setInterpolator(new android.view.animation.LinearInterpolator());
            spin.start();
            invalidate();
        }
        void stopSpin() { if (spin != null) { spin.cancel(); spin = null; } }
        @Override protected void onDetachedFromWindow() { stopSpin(); super.onDetachedFromWindow(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), cx = w / 2f, rad = w / 2f - Ui.dp(1);
            c.drawCircle(cx, cx, rad, fill);
            float in = w * .3f;
            r.set(in, in, w - in, w - in);
            c.drawArc(r, -90, Math.max(20f, progress * 300f), false, arc);
        }
    }

    // ------------------------------------------------------------------ hero container with horizontal swipe

    private static final class HeroBox extends FrameLayout {
        private float x0, y0;
        private boolean horiz;
        private final int slop, need;

        HeroBox(android.content.Context c) {
            super(c);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
            need = Ui.dp(48);
        }

        private Feed feed() { return (Feed) getParent().getParent().getParent(); } // content -> Page -> Feed

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: x0 = e.getX(); y0 = e.getY(); horiz = false; break;
                case MotionEvent.ACTION_MOVE:
                    if (!horiz && Math.abs(e.getX() - x0) > slop && Math.abs(e.getX() - x0) > Math.abs(e.getY() - y0)) {
                        horiz = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    break;
                default: break;
            }
            return false;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: x0 = e.getX(); y0 = e.getY(); horiz = false; return true;
                case MotionEvent.ACTION_MOVE:
                    if (!horiz && Math.abs(e.getX() - x0) > slop && Math.abs(e.getX() - x0) > Math.abs(e.getY() - y0)) {
                        horiz = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                case MotionEvent.ACTION_UP: {
                    float dx = e.getX() - x0;
                    if (horiz && Math.abs(dx) > need) feed().step(dx < 0 ? 1 : -1);
                    horiz = false;
                    return true;
                }
                case MotionEvent.ACTION_CANCEL: horiz = false; return true;
                default: return true;
            }
        }
    }

    /** Page dots at the hero's right: the active one is a short bar (5 dp dots, 22 dp bar, gap 6). */
    private static final class Dots extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private int n, cur;
        Dots(android.content.Context c) { super(c); }
        void set(int n, int cur) { this.n = n; this.cur = cur; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float dot = Ui.dp(5), bar = Ui.dp(22), gap = Ui.dp(6), x = getWidth(), y = getHeight() / 2f;
            for (int i = n - 1; i >= 0; i--) {
                float w = i == cur ? bar : dot;
                p.setColor(i == cur ? 0xFFFFFFFF : 0x4DFFFFFF);
                r.set(x - w, y - dot / 2, x, y + dot / 2);
                c.drawRoundRect(r, dot / 2, dot / 2, p);
                x -= w + gap;
            }
        }
    }

    /**
     * Phone hero picture: backdrop cropped to the content (no black bars) and to the portrait hero (object-position 50 % 28 %),
     * black fade from the bottom (preview: #000 at 2 %, .78 at 24 %, 0 at 62 %) and a light shade under the status bar.
     */
    static Bitmap scrim(Bitmap src, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        android.graphics.Rect r = Img.content(src);
        float s = Math.max(w / (float) r.width(), h / (float) r.height());
        float dw = r.width() * s, dh = r.height() * s, top = (h - dh) * .28f;
        c.drawBitmap(src, r, new RectF((w - dw) / 2, top, (w + dw) / 2, top + dh), new Paint(Paint.FILTER_BITMAP_FLAG));
        Paint g = new Paint();
        g.setDither(true);
        g.setShader(new LinearGradient(0, h, 0, 0, new int[] {0xFF000000, 0xFF000000, 0xC7000000, 0x00000000},
                new float[] {0f, .02f, .24f, .62f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, g);
        float th = h * .30f; // shade under the status bar and top bar
        g.setShader(new LinearGradient(0, 0, 0, th, Img.TOP_SHADE, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, th, g);
        return out;
    }
}
