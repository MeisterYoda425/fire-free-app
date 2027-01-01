package de.firefree.player;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Musik" page (preview frames "Fernseher · Musik", "· Alben"): header, sub tabs (Zuletzt gehört, Alben, Künstler, Playlists,
 * Hörbücher), the "Weiterhören" hero and rows, the album grid with A-Z bar, and the slim mini player at the bottom. Album, artist and
 * playlist pages open as overlays (AlbumView); "Läuft gerade" is NowPlayingView. D-pad moves through Dpad blocks.
 */
final class MusicView extends Screen implements AudioPlayer.Listener, AlbumView.Host {
    static final int SUB_RECENT = 0, SUB_ALBUMS = 1, SUB_ARTISTS = 2, SUB_SONGS = 3, SUB_LISTS = 4, SUB_VIDEOS = 5, SUB_BOOKS = 6, SUB_RADIO = 7, SUB_PODCASTS = 8;
    static final String[] SUBS = {"Übersicht", "Alben", "Künstler", "Lieder", "Playlists", "Musikvideos", "Hörbücher", "Radio", "Podcasts"};
    static final int TAB = 3; // "Musik" in Header.TABS
    private static final int MINI_COVER = Dim.MINI_H - 2 * Dim.S1;
    static final int HEAD_H = Dim.BAR_BOTTOM + Dim.S0 + Dim.CTRL + Dim.S1; // header bar, sub tabs row, small gap
    /** Header height on pages with sort pills: they sit on their own row under the sub tabs. */
    static final int HEAD_PILLS = HEAD_H + Dim.S1 + Dim.CTRL;
    private int headH = HEAD_H;

    /** Entry point for MainActivity: the music screen, opened on the first sub tab. */
    static MusicView create(Activity a, Jf jf, Nav nav) { return new MusicView(a, jf, nav, SUB_RECENT); }

    private final Activity act;
    final Jf jf;
    final Nav nav;
    final MusicApi api;
    final AudioPlayer ap;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-music-net"); t.setDaemon(true); return t; });
    /** Disk cache and the user's own actions: they never wait behind the lists `io` is loading (up to 24 requests for the playlists). */
    private final ExecutorService quick = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-music-quick"); t.setDaemon(true); return t; });

    private final MusicUi.Amb amb;
    private final Page page;
    private final AudiobookView books;
    private final RadioView radio;
    private final PodcastView podcasts;
    private Screen videos; // "Musikvideos": the 16:9 grid of LibraryView, built on first use, its header hidden under ours
    private final VideosBlock videosBlock = new VideosBlock();
    private final FrameLayout songsBox;
    private TvSongs songs;
    private Dpad.Block songsBlock;
    private List<Jf.Item> newVideos = new ArrayList<>();
    private final FrameLayout head;
    private final Header header;
    private final LinearLayout subBar, pills;
    private final List<TextView> subTabs = new ArrayList<>();
    private int subPending;
    private void subPause() { if (subPending != sub && act.getCurrentFocus() == subTabs.get(subPending)) selectSub(subPending); }
    private final Runnable subPauseR = this::subPause;
    private final Dpad.Line navLine = new Dpad.Line(), subLine = new Dpad.Line(), pillLine = new Dpad.Line(), miniLine = new Dpad.Line();
    private final Mini mini;
    private final View miniFade;
    private final TextView msg;
    private final FrameLayout detailHost;
    private AlbumView detail;
    private NowPlayingView np;
    private boolean resumed, destroyed, backDown;
    private int sub = -1;
    private List<Dpad.Block> blocks = new ArrayList<>();
    private View lastFocus;

    // content state
    private List<JSONObject> albums = new ArrayList<>(), artists = new ArrayList<>(), lists = new ArrayList<>(), recent = new ArrayList<>(), top = new ArrayList<>();
    private boolean albumsLoaded, artistsLoaded, listsLoaded, recentLoaded;
    private int albumSort, per = 6;
    private boolean compact;
    private Dpad.Lazy lazy;
    private AzBar az;
    private Dpad.Line heroLine;
    private Dpad.Rows rows;
    private final List<View> sections = new ArrayList<>();
    private View heroView;
    private int accent = 0xFF7A3A6E;

    MusicView(Activity a, Jf jf, Nav nav, int startSub) {
        super(a);
        act = a;
        this.jf = jf;
        this.nav = nav;
        api = new MusicApi(jf);
        ap = AudioPlayer.get(a, jf);
        setBackgroundColor(Ui.BG);
        setClipChildren(false);

        amb = new MusicUi.Amb(a);
        amb.setAlpha(0f);
        addView(amb, new LayoutParams(-1, -1));

        page = new Page(a);
        page.content.setPadding(0, 0, 0, Ui.dp(Dim.S3));
        page.viewport = true; // rows no longer scroll under the header and sub tabs (like LibraryView)
        LayoutParams pl = new LayoutParams(-1, -1);
        pl.topMargin = Ui.dp(HEAD_H);
        addView(page, pl);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> windowSoon());
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> windowSoon());

        books = new AudiobookView(a, jf, api, ap, nav, this::bookPill);
        books.setVisibility(GONE);
        LayoutParams bl = new LayoutParams(-1, -1);
        bl.topMargin = Ui.dp(HEAD_H);
        addView(books, bl);

        radio = new RadioView(a, true, ap);
        radio.setVisibility(GONE);
        LayoutParams rl = new LayoutParams(-1, -1);
        rl.topMargin = Ui.dp(HEAD_H);
        addView(radio, rl);

        podcasts = new PodcastView(a, true, ap);
        podcasts.setVisibility(GONE);
        LayoutParams pcl = new LayoutParams(-1, -1);
        pcl.topMargin = Ui.dp(HEAD_H);
        addView(podcasts, pcl);

        songsBox = new FrameLayout(a); // "Lieder" is built (and asks the server) when first opened
        songsBox.setVisibility(GONE);
        LayoutParams sgl = new LayoutParams(-1, -1);
        sgl.topMargin = Ui.dp(HEAD_H);
        addView(songsBox, sgl);

        msg = Ui.text(a, "", Dim.T_BODY, Dim.INK3, Ui.REGULAR);
        Spinner.onLoadingText(msg);
        msg.setVisibility(GONE);
        LayoutParams ml = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        ml.leftMargin = Ui.dp(Dim.EDGE);
        ml.topMargin = Ui.dp(headH + Dim.S4);
        addView(msg, ml);

        detailHost = new FrameLayout(a);
        detailHost.setVisibility(GONE);
        addView(detailHost, new LayoutParams(-1, -1));

        // ---- header: no strip of its own (the ambient backdrop runs up to the top edge), glass nav bar, glass sub tabs, sort pills
        head = new FrameLayout(a);
        head.setClipChildren(false);
        addView(head, new LayoutParams(-1, Ui.dp(HEAD_H), Gravity.TOP));
        header = new Header(a, false, TAB, new Header.Cb() {
            @Override public void tab(int i) { if (i == TAB) selectSub(SUB_RECENT); else if (nav != null) nav.goTab(i); }
            @Override public void search() { if (nav != null) nav.openSearch(); }
            @Override public void avatar() { if (nav != null) nav.showOverlay(Overlays.account(act, jf, nav)); }
            @Override public void back() {}
            @Override public boolean tabFocus(int i) { if (i == TAB) return true; if (nav != null) nav.goTab(i); return true; }
        });
        head.addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        header.bind(navLine.v);
        navLine.last = header.tabView(TAB);

        subBar = new LinearLayout(a);
        subBar.setOrientation(LinearLayout.HORIZONTAL);
        subBar.setGravity(Gravity.CENTER_VERTICAL);
        subBar.setPadding(Ui.dp(Dim.S0), Ui.dp(Dim.S0), Ui.dp(Dim.S0), Ui.dp(Dim.S0));
        subBar.setClipChildren(false);
        subBar.setBackground(Glass.pill(Dim.CTRL));
        LayoutParams sbl = new LayoutParams(-2, Ui.dp(Dim.CTRL), Gravity.TOP | Gravity.CENTER_HORIZONTAL); // centred under the main bar
        sbl.topMargin = Ui.dp(Dim.BAR_BOTTOM + Dim.S0);
        head.addView(subBar, sbl);
        for (int i = 0; i < SUBS.length; i++) {
            final int idx = i;
            TextView t = Ui.text(a, SUBS[i], Dim.T_TAB, 0xCCFFFFFF, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            t.setFocusable(true);
            t.setClickable(true);
            t.setOnFocusChangeListener((v, f) -> {
                float s = f && Focus.kb ? Focus.SCALE : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(Focus.MS).start();
                paintSub();
                ui.removeCallbacks(subPauseR);
                if (f && Focus.kb && idx != sub) { subPending = idx; ui.postDelayed(subPauseR, 200); } // like the main header: the page follows the focus once it rests
            });
            Press.click(t, Focus.SCALE, .94f, () -> selectSub(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL - 2 * Dim.S0));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.NUDGE);
            subBar.addView(t, lp);
            subTabs.add(t);
        }
        pills = new LinearLayout(a);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        pills.setGravity(Gravity.CENTER_VERTICAL);
        pills.setClipChildren(false);
        LayoutParams pil = new LayoutParams(-2, Ui.dp(Dim.CTRL), Gravity.TOP | Gravity.END); // own row under the sub tabs: next to them they would cover Radio / Podcasts
        pil.rightMargin = Ui.dp(Dim.EDGE);
        pil.topMargin = Ui.dp(HEAD_H);
        head.addView(pills, pil);

        // ---- mini player
        miniFade = new View(a);
        miniFade.setBackground(Ui.fade(GradientDrawable.Orientation.TOP_BOTTOM, 0x00000000, 0xD9000000, 0xFF000000));
        miniFade.setVisibility(GONE);
        addView(miniFade, new LayoutParams(-1, Ui.dp(Dim.MINI_H + Dim.S3), Gravity.BOTTOM));
        mini = new Mini(a);
        LayoutParams mlp = new LayoutParams(-1, Ui.dp(Dim.MINI_H), Gravity.BOTTOM);
        mlp.leftMargin = Ui.dp(Dim.EDGE);
        mlp.rightMargin = Ui.dp(Dim.EDGE);
        mlp.bottomMargin = Ui.dp(Dim.S1H);
        addView(mini, mlp);
        miniLine.v.add(mini.open);
        miniLine.v.add(mini.prev);
        miniLine.v.add(mini.play);
        miniLine.v.add(mini.next);

        selectSub(startSub);
        loadAll();
        syncMini();
    }

    // ------------------------------------------------------------------ lifecycle (Screen)
    @Override void resume() {
        resumed = true;
        ap.addListener(this);
        syncMini();
        ui.removeCallbacks(clock);
        ui.postDelayed(clock, 500);
        if (np != null) np.resume();
        if (sub == SUB_BOOKS) books.refresh();
        if (videos != null && sub == SUB_VIDEOS) videos.resume();
        windowSoon();
    }

    @Override void pause() {
        resumed = false;
        ap.removeListener(this);
        ui.removeCallbacks(clock);
        if (np != null) np.pause();
        if (videos != null) videos.pause();
        Press.reset();
    }

    @Override void destroy() {
        destroyed = true;
        ap.removeListener(this);
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        quick.shutdownNow();
        mosaics.clear();
        if (np != null) np.destroy();
        if (detail != null) detail.destroy();
        for (AlbumView a : stack) a.destroy(); // pages parked below the open one
        stack.clear();
        books.destroy();
        if (videos != null) videos.destroy();
    }

    @Override void trim() {
        Windowing.releaseAll(page.content);
        mosaics.clear();
        if (detail != null) detail.trim();
        for (AlbumView a : stack) a.trim();
        books.trim();
        if (videos != null) videos.trim();
    }

    @Override void rememberFocus() { View f = act.getCurrentFocus(); if (f != null) lastFocus = f; }

    @Override void restoreFocus() {
        if (lastFocus != null && lastFocus.isAttachedToWindow() && lastFocus.getVisibility() == VISIBLE) lastFocus.requestFocus(); else focusDefault();
    }

    @Override public void changed(int what) {
        if ((what & (AudioPlayer.TRACK | AudioPlayer.STATE)) != 0) syncMini();
        if (detail != null) detail.playingChanged();
        if (songs != null && (what & (AudioPlayer.TRACK | AudioPlayer.STATE)) != 0) songs.paint();
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!resumed || destroyed) return;
            mini.tick();
            ui.postDelayed(this, 500);
        }
    };

    // ------------------------------------------------------------------ data
    private interface Fetch { String get() throws Exception; }

    /** Disk cache first (instant), then the server; `apply` runs on the UI thread with the parsed items, once per differing answer. */
    private void load(String key, Fetch f, java.util.function.Consumer<List<JSONObject>> apply, Runnable fail) {
        quick.execute(() -> {
            String cached = jf.cachedRow(key);
            if (cached != null) { List<JSONObject> l = MusicApi.parse(cached); ui.post(() -> { if (!destroyed) apply.accept(l); }); }
            try { io.execute(() -> refresh(key, cached, f, apply, fail)); } catch (java.util.concurrent.RejectedExecutionException ignored) {} // closed meanwhile
        });
    }

    private void refresh(String key, String cached, Fetch f, java.util.function.Consumer<List<JSONObject>> apply, Runnable fail) {
        try {
            String fresh = f.get();
            if (!fresh.equals(cached)) {
                try { Jf.write(jf.cacheFile(key), fresh); } catch (Exception ignored) {}
                List<JSONObject> l = MusicApi.parse(fresh);
                ui.post(() -> { if (!destroyed) apply.accept(l); });
            }
        } catch (Exception e) {
            if (cached == null) ui.post(() -> { if (!destroyed && fail != null) fail.run(); });
        }
    }

    private static String pack(List<JSONObject> l) {
        try { return new JSONObject().put("Items", new JSONArray(l)).toString(); } catch (Exception e) { return "{}"; }
    }

    private boolean offline;

    private static boolean sameIds(List<JSONObject> a, List<JSONObject> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!PhoneMusic.same(a.get(i), b.get(i))) return false;
        return true;
    }

    private void loadAll() {
        load("m_recent", () -> pack(api.recentAlbums(16)), l -> { boolean same = sameIds(recent, l); recent = l; recentLoaded = true; if (sub == SUB_RECENT && !(same && heroView != null)) fillRecent(); }, () -> { offline = true; recentLoaded = true; if (sub == SUB_RECENT) fillRecent(); });
        load("m_albums2", api::allAlbumsJson, l -> { boolean same = sameIds(albums, l); albums = l; albumsLoaded = true; if (same) return; if (sub == SUB_ALBUMS) buildAlbums(); else if (sub == SUB_RECENT && recent.isEmpty()) fillRecent(); }, // only the hero without history uses them
                () -> { offline = true; albumsLoaded = true; if (sub == SUB_ALBUMS) buildAlbums(); });
        load("m_lists", () -> pack(withCovers(api.playlists(PhoneMusic.LISTS_MAX))), l -> { boolean same = sameIds(lists, l); lists = l; listsLoaded = true; if (same) return; if (sub == SUB_LISTS) buildLists(); else if (sub == SUB_RECENT) fillRecent(1); },
                () -> { listsLoaded = true; if (sub == SUB_LISTS) buildLists(); });
        load("m_top", () -> pack(api.topAlbums(10)), l -> { boolean same = sameIds(top, l); top = l; if (!same && sub == SUB_RECENT) fillRecent(3); }, null);
        Fresh.load(jf, api, l -> { if (destroyed || Fresh.same(fresh, l)) return; fresh = l; if (sub == SUB_RECENT) fillRecent(5); });
        io.execute(() -> { // newest music videos for the start page (an empty answer = no music videos = no row)
            try {
                List<Jf.Item> l = Jf.parse(jf.http("GET", "/Items?userId=" + jf.user() + "&IncludeItemTypes=MusicVideo&Recursive=true&SortBy=DateCreated&SortOrder=Descending&Limit=16&EnableUserData=false", null));
                ui.post(() -> { if (destroyed) return; newVideos = l; if (sub == SUB_RECENT) fillRecent(4); });
            } catch (Exception ignored) {}
        });
        load("m_artists", api::allArtistsJson, l -> { boolean same = sameIds(artists, l); artists = l; artistsLoaded = true; if (!same && sub == SUB_ARTISTS) buildArtists(); }, () -> { artistsLoaded = true; if (sub == SUB_ARTISTS) buildArtists(); });
    }

    /** Playlists with their first covers and "A, B und mehr" (from the first tracks) written into the JSON as FfCovers / FfArtists. */
    private List<JSONObject> withCovers(List<JSONObject> pl) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject p : pl) {
            try {
                List<JSONObject> head = api.playlistHead(p.optString("Id"));
                JSONArray covers = new JSONArray();
                List<String> seen = new ArrayList<>(), names = new ArrayList<>();
                for (JSONObject t : head) {
                    String al = t.optString("AlbumId"), tag = t.optString("AlbumPrimaryImageTag", "");
                    if (!al.isEmpty() && !tag.isEmpty() && !seen.contains(al) && covers.length() < 4) { seen.add(al); covers.put(new JSONArray().put(al).put(tag)); }
                    JSONArray ar = t.optJSONArray("Artists");
                    String n = ar != null && ar.length() > 0 ? ar.optString(0) : t.optString("AlbumArtist");
                    if (!n.isEmpty() && !names.contains(n)) names.add(n);
                }
                String line = names.isEmpty() ? "" : names.size() > 2 ? names.get(0) + ", " + names.get(1) + " und mehr" : TextUtils.join(", ", names);
                p.put("FfCovers", covers).put("FfArtists", line);
            } catch (Exception ignored) {}
            out.add(p);
        }
        return out;
    }

    // ------------------------------------------------------------------ sub tabs
    private void paintSub() {
        for (int i = 0; i < subTabs.size(); i++) {
            TextView t = subTabs.get(i);
            boolean on = i == sub, f = t.isFocused() && Focus.kb;
            t.setBackground(f ? Ui.box(0xFFFFFFFF, (Dim.CTRL - 2 * Dim.S0) / 2f, 0, 0) : on ? Ui.box(0x26FFFFFF, (Dim.CTRL - 2 * Dim.S0) / 2f, 0, 0) : null); // white only where the focus is
            t.setTextColor(f ? 0xFF000000 : on ? 0xFFFFFFFF : 0xCCFFFFFF);
        }
    }

    int backSub; // the part the launcher opened: BACK there leaves, as on the overview
    int sub() { return sub; }

    void selectSub(int i) {
        if (i == sub) { page.glideTo(0); return; }
        sub = i;
        subLine.last = i;
        paintSub();
        page.scrollTo(0, 0);
        msg.setVisibility(GONE);
        boolean b = i == SUB_BOOKS, v = i == SUB_VIDEOS, r = i == SUB_RADIO, pc = i == SUB_PODCASTS, so = i == SUB_SONGS;
        page.setVisibility(b || v || r || pc || so ? GONE : VISIBLE);
        songsBox.setVisibility(so ? VISIBLE : GONE);
        books.setVisibility(b ? VISIBLE : GONE);
        radio.setVisibility(r ? VISIBLE : GONE);
        podcasts.setVisibility(pc ? VISIBLE : GONE);
        showVideos(v);
        amb.animate().alpha(i == SUB_RECENT ? 1f : 0f).setDuration(200).start();
        pills.removeAllViews();
        pillLine.v.clear();
        subLine.v.clear();
        subLine.v.addAll(subTabs);
        setHeadH(HEAD_H);
        removeAz();
        page.content.removeAllViews();
        lazy = null;
        az = null;
        rows = null;
        heroLine = null;
        sections.clear();
        if (i == SUB_RECENT) { buildRecentShell(); fillRecent(); }
        else if (i == SUB_ALBUMS) { albumPills(); buildAlbums(); }
        else if (i == SUB_ARTISTS) buildArtists();
        else if (i == SUB_LISTS) buildLists();
        else if (i == SUB_BOOKS) books.activate();
        else if (i == SUB_RADIO) radio.activate();
        else if (i == SUB_PODCASTS) podcasts.activate();
        else if (so) openSongs();
        rebuildBlocks();
    }

    private void setHeadH(int h) {
        headH = h;
        head.getLayoutParams().height = Ui.dp(h);
        head.requestLayout();
        ((LayoutParams) page.getLayoutParams()).topMargin = Ui.dp(h);
        ((LayoutParams) books.getLayoutParams()).topMargin = Ui.dp(h);
        ((LayoutParams) radio.getLayoutParams()).topMargin = Ui.dp(h);
        ((LayoutParams) podcasts.getLayoutParams()).topMargin = Ui.dp(h);
        ((LayoutParams) songsBox.getLayoutParams()).topMargin = Ui.dp(h);
        ((LayoutParams) msg.getLayoutParams()).topMargin = Ui.dp(h + Dim.S4);
        page.requestLayout();
    }

    private void rebuildBlocks() {
        blocks = new ArrayList<>();
        blocks.add(navLine);
        blocks.add(subLine);
        if (!pillLine.v.isEmpty()) blocks.add(pillLine);
        if (sub == SUB_RECENT) { if (heroLine != null) blocks.add(heroLine); if (rows != null) blocks.add(rows); }
        else if (sub == SUB_BOOKS) blocks.add(books.block());
        else if (sub == SUB_VIDEOS) blocks.add(videosBlock);
        else if (sub == SUB_RADIO) blocks.add(radio.block());
        else if (sub == SUB_PODCASTS) blocks.add(podcasts.block());
        else if (sub == SUB_SONGS) blocks.add(songsBlock);
        else if (lazy != null) { blocks.add(lazy); }
        blocks.add(miniLine);
        subLine.last = Math.max(0, Math.min(subLine.last, subLine.v.size() - 1));
    }

    /** Pills of the Hörbücher page are created by AudiobookView and put into the header row. */
    private void bookPill(List<View> list) {
        pills.removeAllViews();
        setHeadH(HEAD_PILLS);
        pillLine.v.clear();
        for (View v : list) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
            if (pills.getChildCount() > 0) lp.leftMargin = Ui.dp(Dim.S1);
            pills.addView(v, lp);
            pillLine.v.add(v);
        }
        rebuildBlocks();
    }

    private void albumPills() {
        String[] names = {"Name A–Z", "Künstler", "Jahr", "Neu"};
        final List<TextView> ps = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView p = MusicUi.pill(act, names[i], i == albumSort);
            Press.click(p, Focus.SCALE, .94f, () -> {
                albumSort = idx;
                for (int k = 0; k < ps.size(); k++) MusicUi.style(ps.get(k), k == idx);
                buildAlbums();
                rebuildBlocks();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.S1);
            pills.addView(p, lp);
            ps.add(p);
            pillLine.v.add(p);
        }
        Ico g = new Ico(act, compact ? Ico.LIST : Ico.GRID, Dim.ICON);
        g.setBackground(MusicUi.pillBg(false));
        Focus.make(g, Dim.CTRL / 2f);
        Press.click(g, Focus.SCALE, .94f, () -> {
            compact = !compact;
            g.setKind(compact ? Ico.LIST : Ico.GRID);
            buildAlbums();
            rebuildBlocks();
        });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
        gp.leftMargin = Ui.dp(Dim.S1);
        pills.addView(g, gp);
        pillLine.v.add(g);
        setHeadH(HEAD_PILLS);
    }

    // ------------------------------------------------------------------ Lieder
    private void openSongs() {
        if (songs == null) {
            songs = new TvSongs(act, jf, ap, this::songFilters, t -> AlbumView.trackMenu(act, jf, this, t, new ArrayList<>(), null));
            songsBox.addView(songs, new LayoutParams(-1, -1));
            songsBlock = songs.block();
        } else if (songs.songs.failed) songs.songs.more();
        songPills();
    }

    /** Genres and libraries arrived: draw the pills again, the focus stays on the same place. */
    private void songFilters() {
        if (sub != SUB_SONGS || destroyed) return;
        int at = pillLine.v.indexOf(act.getCurrentFocus());
        songPills();
        rebuildBlocks();
        if (at >= 0 && at < pillLine.v.size()) pillLine.v.get(at).requestFocus();
    }

    private void songPills() {
        pills.removeAllViews();
        pillLine.v.clear();
        final Songs s = songs.songs;
        songPill("Abspielen", false, () -> s.playAll(ap, false, this::toast));
        songPill("Zufall", false, () -> s.playAll(ap, true, this::toast));
        for (int kind : s.pills()) songPill(s.label(kind), s.active(kind), () -> {
            if (nav == null) return;
            List<Overlays.Row> menu = new ArrayList<>();
            List<String> names = s.options(kind);
            final int at = pillLine.v.indexOf(act.getCurrentFocus());
            for (int i = 0; i < names.size(); i++) {
                final int k = i;
                menu.add(new Overlays.Row(names.get(i), i == s.chosen(kind) ? "✓" : null, () -> {
                    s.choose(kind, k);
                    ui.post(() -> { if (sub != SUB_SONGS || destroyed) return; songPills(); rebuildBlocks(); if (at >= 0 && at < pillLine.v.size()) pillLine.v.get(at).requestFocus(); });
                }));
            }
            nav.showOverlay(Overlays.menu(act, nav, menu, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
        });
        setHeadH(HEAD_PILLS);
    }

    private void songPill(String label, boolean on, Runnable click) {
        TextView p = MusicUi.pill(act, label, on);
        p.setMaxLines(1); // a long genre name must not push the last pill off the screen; setSingleLine scrolls the text and the focus ring with it
        p.setMaxWidth(Ui.dp(170));
        p.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Press.click(p, Focus.SCALE, .94f, click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
        if (!pillLine.v.isEmpty()) lp.leftMargin = Ui.dp(Dim.S1);
        pills.addView(p, lp);
        pillLine.v.add(p);
    }

    private void toast(String s) { android.widget.Toast.makeText(act, s, android.widget.Toast.LENGTH_SHORT).show(); }

    // ------------------------------------------------------------------ sub 0: Weiterhören + rows
    private void buildRecentShell() {
        // hero block (preview .wh): square cover, texts and three buttons
        FrameLayout wh = new FrameLayout(act);
        wh.setClipChildren(false);
        heroView = wh;
        page.content.addView(wh, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.SQUARE + Dim.S2)));
        heroLine = new Dpad.Line();
        heroLine.onEnter = () -> page.glideTo(0);
        heroLine.last = 1; // focus starts on "Abspielen", not the cover
        wh.setVisibility(GONE);

        rows = new Dpad.Rows(page, Ui.dp(Dim.S0), Ui.dp(Dim.EDGE));
        rows.moved = this::windowSoon;
        String[] titles = {"Zuletzt gehört", "Für dich", "Mixe", "Top 10 der Woche", "Neue Musikvideos", "Neu von deinen Künstlern"};
        for (String t : titles) {
            LinearLayout sec = new LinearLayout(act);
            sec.setOrientation(LinearLayout.VERTICAL);
            sec.setClipChildren(false);
            sec.setVisibility(GONE);
            TextView lab = Ui.text(act, t, Dim.T_ROW, Ui.TEXT, Ui.BOLD);
            lab.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.ROW_TITLE_GAP), Ui.dp(Dim.EDGE), 0);
            sec.addView(lab, new LinearLayout.LayoutParams(-1, -2));
            FocusRow fr = new FocusRow(act, Ui.dp(Dim.EDGE), Ui.dp(Dim.EDGE));
            fr.onMove = this::windowSoon;
            sec.addView(fr, new LinearLayout.LayoutParams(-1, -2));
            sections.add(sec);
        }
        for (int s : ORDER) page.content.addView(sections.get(s), new LinearLayout.LayoutParams(-1, -2));
    }

    private static final int[] ORDER = {0, 1, 5, 2, 3, 4}; // on the page, numbers of `titles`
    private List<FitLogic.Release> fresh = new ArrayList<>();

    private FocusRow rowOf(int s) { return (FocusRow) ((LinearLayout) sections.get(s)).getChildAt(1); }

    /** (Re)fills hero and rows from the loaded data; empty rows stay hidden. */
    private void fillRecent() { fillRecent(-1); }

    /** `only` >= 0: just that row has new data; the hero and the other rows stay as they are. */
    private void fillRecent(int only) {
        if (sub != SUB_RECENT || rows == null || destroyed) return;
        View focused = act.getCurrentFocus();
        int hi = heroLine.v.indexOf(focused), ri = -1; // where the focus was: hero button or card idx in a row (keyed by its section view)
        View hadSec = null;
        for (Dpad.Rows.R r : rows.rows) if (r.foc.indexOf(focused) >= 0) { hadSec = r.section; ri = r.foc.indexOf(focused); }
        for (int s = 0; s < sections.size(); s++) if (only < 0 || only == s) rowOf(s).items.removeAllViews();
        rows.rows.clear();

        // hero: the album played last, else a random one
        JSONObject hero = !recent.isEmpty() ? recent.get(0) : albums.isEmpty() ? null : albums.get((int) (Math.abs(jf.deviceId.hashCode()) % albums.size()));
        if (only < 0) {
            heroLine.v.clear();
            ((FrameLayout) heroView).removeAllViews();
            if (hero != null) buildHero(hero, !recent.isEmpty()); else heroView.setVisibility(GONE);
            fillAlbumRow(0, recent);
            fillMixesRow();
        }
        if (only < 0 || only == 1) fillMixRow();
        if (only < 0 || only == 3) fillTopRow();
        if (only < 0 || only == 4) fillVideoRow();
        if (only < 0 || only == 5) fillFreshRow();
        boolean any = hero != null || !lists.isEmpty() || !top.isEmpty() || !newVideos.isEmpty();
        for (int s = 0; s < sections.size(); s++) sections.get(s).setVisibility(rowOf(s).items.getChildCount() > 0 ? VISIBLE : GONE);
        for (int s : ORDER) {
            FocusRow fr = rowOf(s);
            if (fr.items.getChildCount() == 0) continue;
            Dpad.Rows.R r = new Dpad.Rows.R();
            r.section = sections.get(s);
            r.scroller = fr;
            for (int i = 0; i < fr.items.getChildCount(); i++) {
                View w = fr.items.getChildAt(i);
                r.wraps.add(w);
                r.foc.add((View) w.getTag());
            }
            rows.rows.add(r);
        }
        if (!any && recentLoaded && albumsLoaded) {
            msg.setText(offline ? "Keine Verbindung zum Server." : "Noch keine Musik vorhanden.");
            msg.setVisibility(VISIBLE);
        } else msg.setVisibility(GONE);
        rebuildBlocks();
        if (focused != null && !focused.isAttachedToWindow()) { // rebuilt under the user: same row, same card
            if (hi >= 0 && !heroLine.v.isEmpty()) heroLine.v.get(Math.min(hi, heroLine.v.size() - 1)).requestFocus();
            else if (hadSec != null) for (Dpad.Rows.R r : rows.rows) if (r.section == hadSec && !r.foc.isEmpty()) { r.foc.get(Math.min(ri, r.foc.size() - 1)).requestFocus(); break; }
        }
        View now = act.getCurrentFocus();
        if (now == null || !now.isAttachedToWindow()) focusDefault();
    }

    private void buildHero(JSONObject al, boolean resume) {
        FrameLayout wh = (FrameLayout) heroView;
        wh.setVisibility(VISIBLE);
        Jf.Item it = Jf.item(al);
        WhBg bg = new WhBg(act);
        // no strip behind "Weiterhören": the user found the dark box with a pixelated cover ugly; the hero sits on the page
        RoundImage heroCover = new RoundImage(act, Ui.dp(Dim.R_CARD));
        Img.into(heroCover, MusicUi.pic(it, Dim.SQUARE));
        FrameLayout cov = new FrameLayout(act);
        cov.setClipChildren(false);
        cov.addView(heroCover, new FrameLayout.LayoutParams(-1, -1));
        Focus.make(cov, Dim.R_CARD);
        Press.click(cov, Focus.SCALE, .94f, () -> openAlbum(al));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.dp(Dim.SQUARE), Ui.dp(Dim.SQUARE), Gravity.START | Gravity.CENTER_VERTICAL);
        cp.leftMargin = Ui.dp(Dim.EDGE);
        wh.addView(cov, cp);
        heroLine.v.add(cov);

        LinearLayout wi = new LinearLayout(act);
        wi.setOrientation(LinearLayout.VERTICAL);
        wi.setClipChildren(false);
        TextView k = MusicUi.text(act, resume ? "WEITERHÖREN" : "ENTDECKEN", Dim.T_META, 0xFF9A9AA2, Ui.BOLD);
        k.setLetterSpacing(.06f);
        wi.addView(k, new LinearLayout.LayoutParams(-1, -2));
        TextView t = MusicUi.text(act, it.name, Dim.T_EPISODE, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(Dim.S0);
        wi.addView(t, tl);
        wi.addView(MusicUi.text(act, it.artist == null ? "" : it.artist, Dim.T_LEAD, 0xFFD0D0D6, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        TextView m = MusicUi.text(act, AudioLogic.albumLine(it.year, al.optInt("ChildCount"), al.optLong("RunTimeTicks") / Lyrics.MS), Dim.T_META, 0xFF9A9AA2, Ui.REGULAR);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, -2);
        ml.topMargin = Ui.dp(Dim.S0);
        wi.addView(m, ml);
        LinearLayout btns = new LinearLayout(act);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        btns.setClipChildren(false);
        LinearLayout play = new LinearLayout(act);
        play.setGravity(Gravity.CENTER);
        play.setPadding(Ui.dp(Dim.S3), 0, Ui.dp(Dim.S3), 0);
        play.setBackground(Ui.box(0xFFFFFFFF, Dim.CTA / 2f, 0, 0));
        Ico pi = new Ico(act, Ico.PLAY, Dim.S2);
        pi.setColor(0xFF000000);
        play.addView(pi, new LinearLayout.LayoutParams(Ui.dp(Dim.S2), Ui.dp(Dim.S2)));
        TextView pt = Ui.text(act, "Abspielen", Dim.T_BODY, 0xFF000000, Ui.BOLD);
        LinearLayout.LayoutParams ptl = new LinearLayout.LayoutParams(-2, -2);
        ptl.leftMargin = Ui.dp(Dim.S1);
        play.addView(pt, ptl);
        Focus.make(play, Dim.CTA / 2f);
        Press.click(play, Focus.SCALE, .94f, () -> heroPlay(al, resume));
        btns.addView(play, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTA)));
        Ico sh = MusicUi.round(act, Ico.SHUFFLE, Dim.CTRL, Dim.ICON, false);
        Press.click(sh, Focus.SCALE, .94f, () -> playAlbum(al, true));
        Ico plus = MusicUi.round(act, Ico.PLUS, Dim.CTRL, Dim.ICON, false);
        Press.click(plus, Focus.SCALE, .94f, () -> queueAlbum(al, plus));
        for (View v : new View[] {sh, plus}) {
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
            rp.leftMargin = Ui.dp(Dim.S1);
            btns.addView(v, rp);
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.topMargin = Ui.dp(Dim.S1);
        wi.addView(btns, bp);
        FrameLayout.LayoutParams wl = new FrameLayout.LayoutParams(Ui.dp(Ui.W - (Dim.EDGE + Dim.SQUARE + Dim.S3) - Dim.EDGE), -2, Gravity.START | Gravity.CENTER_VERTICAL);
        wl.leftMargin = Ui.dp(Dim.EDGE + Dim.SQUARE + Dim.S3);
        wh.addView(wi, wl);
        heroLine.v.add(play);
        heroLine.v.add(sh);
        heroLine.v.add(plus);
        // accent + soft background from the cover (one 16x16 / 32x10 copy of it)
        final String url = MusicUi.pic(it, Dim.SQUARE).url;
        Img.get(act, url, b -> {
            if (b == null || destroyed) return;
            accent = MusicUi.accent(b);
            amb.set(accent);
            bg.set(MusicUi.tiny(b, 32, 10));
        });
    }

    private void fillAlbumRow(int s, List<JSONObject> list) {
        FocusRow fr = rowOf(s);
        for (JSONObject al : list) {
            Jf.Item it = Jf.item(al);
            Dpad.Cell c = MusicUi.card(act, it, Dim.SQUARE, Dim.R_CARD, it.name, it.artist);
            Press.click(c.foc, Focus.SCALE, .94f, () -> openAlbum(al)); held(c.foc, al);
            c.wrap.setTag(c.foc);
            fr.items.addView(c.wrap, cardLp(fr));
        }
    }

    private void fillFreshRow() {
        FocusRow fr = rowOf(5);
        for (FitLogic.Release r : fresh) {
            Dpad.Cell c = MusicUi.card(act, null, Dim.SQUARE, Dim.R_CARD, r.name, r.artist);
            if (!r.pic.isEmpty()) Img.into((RoundImage) ((FrameLayout) c.foc).getChildAt(0), new Jf.Pic(r.pic, null));
            TextView state = MusicUi.text(act, Fresh.line(r), Dim.T_CAPTION, Dim.INK3, Ui.REGULAR);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(Ui.dp(Dim.SQUARE), -2);
            sl.topMargin = Ui.dp(Dim.NUDGE);
            ((LinearLayout) c.wrap).addView(state, sl);
            c.foc.setContentDescription(r.name + " von " + r.artist + ", " + state.getText());
            Press.click(c.foc, Focus.SCALE, .94f, () -> { if (r.mine.isEmpty()) Fresh.sample(r, ap, state); else openAlbum(Fresh.album(r)); });
            c.wrap.setTag(c.foc);
            fr.items.addView(c.wrap, cardLp(fr));
        }
    }

    /** OK held on an album / artist / playlist / mix tile: play, shuffle, next, queue. */
    private void held(View v, JSONObject o) {
        v.setOnLongClickListener(x -> {
            if (o.has("Rule")) MusicExtras.ruleMenu(act, jf, nav, o.optString("Rule"), () -> openTile(o), this::rulesChanged);
            else AlbumView.tileMenu(act, jf, nav, ap, o, this::loadAll);
            return true;
        });
    }

    private LinearLayout.LayoutParams cardLp(FocusRow fr) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        if (fr.items.getChildCount() > 0) lp.leftMargin = Ui.dp(Dim.GAP);
        return lp;
    }

    private void fillMixRow() {
        FocusRow fr = rowOf(1);
        Dpad.Cell djCell = TvLibraryView.tile(act, MusicExtras.djItem(), Dim.SQUARE);
        Press.click(djCell.foc, Focus.SCALE, .94f, () -> MusicExtras.dj(act));
        djCell.wrap.setTag(djCell.foc);
        fr.items.addView(djCell.wrap, cardLp(fr));
        Dpad.Cell quizCell = TvLibraryView.tile(act, MusicExtras.quizItem(), Dim.SQUARE);
        Press.click(quizCell.foc, Focus.SCALE, .94f, () -> MusicExtras.quiz(act));
        quizCell.wrap.setTag(quizCell.foc);
        fr.items.addView(quizCell.wrap, cardLp(fr));
        addTile(fr, PhoneAlbum.mixItem(PhoneAlbum.WEEK));
        addTile(fr, PhoneAlbum.mixItem(PhoneAlbum.DAY));
        addTile(fr, PhoneAlbum.likedItem()); // pinned first, like the phone's library
        for (JSONObject pl : lists) {
            Dpad.Cell c = playlistCard(pl, Dim.SQUARE);
            Press.click(c.foc, Focus.SCALE, .94f, () -> openList(pl)); held(c.foc, pl);
            c.wrap.setTag(c.foc);
            fr.items.addView(c.wrap, cardLp(fr));
            if (fr.items.getChildCount() >= 15) break;
        }
    }

    private void addTile(FocusRow fr, JSONObject it) {
        Dpad.Cell c = TvLibraryView.tile(act, it, Dim.SQUARE);
        Press.click(c.foc, Focus.SCALE, .94f, () -> openTile(it)); held(c.foc, it);
        c.wrap.setTag(c.foc);
        fr.items.addView(c.wrap, cardLp(fr));
    }

    private void fillMixesRow() {
        FocusRow fr = rowOf(2);
        for (int i = 0; i < PhoneAlbum.FIXED; i++) addTile(fr, PhoneAlbum.mixItem(i));
    }

    private void fillTopRow() {
        FocusRow fr = rowOf(3);
        if (top.size() < 3) return; // a "top 10" of one or two albums is no chart
        int n = 0;
        for (JSONObject al : top) {
            Jf.Item it = Jf.item(al);
            LinearLayout wrap = new LinearLayout(act);
            wrap.setOrientation(LinearLayout.HORIZONTAL);
            wrap.setGravity(Gravity.BOTTOM);
            wrap.setClipChildren(false);
            OutlineNum num = new OutlineNum(act, String.valueOf(++n));
            wrap.addView(num, new LinearLayout.LayoutParams(num.widthPx(), Ui.dp(Dim.SQUARE)));
            Dpad.Cell c = MusicUi.card(act, it, Dim.SQUARE, Dim.R_CARD, null, null);
            Press.click(c.foc, Focus.SCALE, .94f, () -> openAlbum(al)); held(c.foc, al);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(Dim.SQUARE), Ui.dp(Dim.SQUARE));
            lp.leftMargin = -Ui.dp(Dim.S3);
            wrap.addView(c.wrap, lp);
            wrap.setTag(c.foc);
            fr.items.addView(wrap, cardLp(fr));
        }
    }

    /** "Neue Musikvideos": the newest videos as 16:9 cards; OK plays. */
    private void fillVideoRow() {
        FocusRow fr = rowOf(4);
        for (Jf.Item it : newVideos) {
            String a = it.artist == null ? "" : it.artist;
            String name = a.isEmpty() || it.name.contains(" - ") ? it.name : a + " - " + it.name;
            String sub = a + (it.year > 0 ? (a.isEmpty() ? "" : " · ") + it.year : "");
            Cards.C c = Cards.landscape(act, it, Jf.landscape(it, Dim.WIDE_W * 2), Dim.WIDE_W, Dim.WIDE_H, name, sub, Ui.dp(Dim.GAP));
            Press.click(c.focus, Focus.SCALE, .94f, () -> PlayerActivity.play(act, it.id, 0));
            c.wrap.setTag(c.focus);
            fr.items.addView(c.wrap);
        }
    }

    // ------------------------------------------------------------------ sub "Musikvideos"
    /** Shows (building it on first use) or hides the music video grid; leaving frees its pictures, coming back reloads the near ones. */
    private void showVideos(boolean on) {
        if (on && videos == null) {
            videos = LibraryView.musicVideos(act, jf, nav);
            LayoutParams lp = new LayoutParams(-1, -1);
            lp.topMargin = Ui.dp(HEAD_H - Dim.HEADER); // its own header sits under ours; its title and controls start below our strip
            addView(videos, indexOfChild(head), lp);
            ((LibraryView) videos).hideHeader();
            ((LibraryView) videos).embedded = true;
            if (resumed) videos.resume();
        }
        if (videos == null) return;
        boolean was = videos.getVisibility() == VISIBLE;
        videos.setVisibility(on ? VISIBLE : GONE);
        if (on && !was) videos.resume();
        else if (!on && was) videos.trim();
    }

    private boolean inVideos(View v) {
        for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) if (p == videos) return true;
        return false;
    }

    /** The music video grid as a D-pad block: arrows go to LibraryView's own zones; UP from its controls and DOWN past the last row leave. */
    private final class VideosBlock extends Dpad.Block {
        @Override boolean owns(View v) { return videos != null && inVideos(v); }
        @Override boolean usable() { return videos != null && videos.getVisibility() == VISIBLE; }
        @Override boolean enter(boolean fromTop, int col) {
            if (!usable()) return false;
            ((LibraryView) videos).focusStart();
            return true;
        }
        @Override boolean key(int dir, View f) {
            LibraryView lv = (LibraryView) videos;
            if (dir == Dpad.UP) {
                List<Zoner.Zone> z = lv.zones();
                if (z.get(0).v.contains(f) || z.get(1).v.contains(f)) return false; // controls: up to the sub tabs
                for (Zoner.Zone zz : z) { // header hidden here: the first shown zone's top line also leaves upwards, else focus would sit on nothing
                    boolean vis = false;
                    for (View v : zz.v) if (v.isShown()) vis = true;
                    if (!vis) continue;
                    int ix = zz.v.indexOf(f);
                    if (ix >= 0 && (zz.cols == Integer.MAX_VALUE || ix < zz.cols)) return false;
                    break;
                }
            }
            lv.handleKey(new KeyEvent(KeyEvent.ACTION_DOWN, dir));
            return !(dir == Dpad.DOWN && act.getCurrentFocus() == f); // nothing below: on to the mini player
        }
    }

    /** Playlist tile: a 2x2 mosaic of its first covers (one bitmap composed once), name and "A, B und mehr". */
    Dpad.Cell playlistCard(JSONObject pl, int size) {
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false);
        FrameLayout f = new FrameLayout(act);
        f.setClipChildren(false);
        RoundImage ri = new RoundImage(act, Ui.dp(Dim.R_CARD));
        f.addView(ri, new FrameLayout.LayoutParams(-1, -1));
        Focus.make(f, Dim.R_CARD);
        wrap.addView(f, new LinearLayout.LayoutParams(Ui.dp(size), Ui.dp(size)));
        String sub = pl.optString("FfArtists", "");
        if (sub.isEmpty()) { int n = pl.optInt("ChildCount"); sub = n > 0 ? n + (n == 1 ? " Titel" : " Titel") : ""; }
        MusicUi.caption(act, wrap, size, pl.optString("Name"), sub);
        mosaic(ri, pl, size);
        return new Dpad.Cell(wrap, f);
    }

    private final Map<String, Bitmap> mosaics = new HashMap<>();

    private void mosaic(RoundImage into, JSONObject pl, int sizeDp) {
        Jf.Item own = Jf.item(pl);
        if (own.primaryTag != null) { Img.into(into, MusicUi.pic(own, sizeDp)); return; } // the playlist's own picture wins
        JSONArray cv = pl.optJSONArray("FfCovers");
        String key = pl.optString("Id") + sizeDp;
        Bitmap have = mosaics.get(key);
        into.setTag(key);
        if (have != null) { into.set(have, false); return; }
        if (cv == null || cv.length() == 0) return;
        int n = cv.length(), px = Ui.dp(sizeDp), half = px / 2;
        final Bitmap[] got = new Bitmap[4];
        final int[] left = {n};
        for (int i = 0; i < n; i++) {
            final int k = i;
            JSONArray c = cv.optJSONArray(i);
            String url = Jf.img(new Jf.Item(), c.optString(0), "Primary", c.optString(1), "maxHeight=" + half).url;
            Img.get(act, url, b -> {
                got[k] = b;
                if (--left[0] > 0 || destroyed) return;
                Bitmap out = Bitmap.createBitmap(px, px, Bitmap.Config.RGB_565);
                Canvas cvs = new Canvas(out);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                int gap = Math.max(1, Ui.dp(Dim.HAIR));
                for (int j = 0; j < 4; j++) {
                    Bitmap src = got[n == 1 ? 0 : j % n];
                    if (src == null) continue;
                    int x = (j % 2) * half, y = (j / 2) * half;
                    cvs.drawBitmap(src, new android.graphics.Rect(0, 0, src.getWidth(), src.getHeight()),
                            new android.graphics.Rect(x + (j % 2 == 1 ? gap : 0), y + (j / 2 == 1 ? gap : 0), x + half - (j % 2 == 0 ? gap : 0), y + half - (j / 2 == 0 ? gap : 0)), p);
                }
                mosaics.put(key, out);
                if (key.equals(into.getTag())) into.set(out, true);
            });
        }
    }

    // ------------------------------------------------------------------ sub 1: album grid with A-Z bar
    /** Columns of the grids: as many cards of about the given size as fill the page width between the edges (the A-Z strip lives in the right edge band). */
    static int gridCols(int cardW) {
        return Math.max(1, Math.round((Ui.W - 2 * Dim.EDGE + Dim.GAP) / (float) (cardW + Dim.GAP)));
    }

    /** Card width for n columns: the cards stretch (or shrink) a little so the row ends exactly at the right edge. */
    static int gridSize(int n) {
        return (Ui.W - 2 * Dim.EDGE - (n - 1) * Dim.GAP) / n;
    }

    private void buildAlbums() {
        if (sub != SUB_ALBUMS) return;
        page.content.removeAllViews();
        removeAz();
        List<JSONObject> list = new ArrayList<>(albums);
        final Collator col = Collator.getInstance(Locale.GERMAN); // umlauts sort with their base letter, like AudioLogic.letter
        col.setStrength(Collator.SECONDARY); // case does not matter
        final Map<JSONObject, java.text.CollationKey> name = new HashMap<>(), by = new HashMap<>(); // worked out once per album, not at every comparison
        for (JSONObject x : list) { name.put(x, col.getCollationKey(x.optString("Name"))); if (albumSort == 1) by.put(x, col.getCollationKey(x.optString("AlbumArtist"))); }
        final Comparator<JSONObject> byName = (x, y) -> name.get(x).compareTo(name.get(y));
        if (albumSort == 0) Collections.sort(list, byName);
        else if (albumSort == 1) Collections.sort(list, (x, y) -> { int c = by.get(x).compareTo(by.get(y)); return c != 0 ? c : byName.compare(x, y); });
        else if (albumSort == 2) Collections.sort(list, (x, y) -> { int c = y.optInt("ProductionYear") - x.optInt("ProductionYear"); return c != 0 ? c : byName.compare(x, y); });
        else Collections.sort(list, (x, y) -> { int c = y.optString("DateCreated").compareTo(x.optString("DateCreated")); return c != 0 ? c : byName.compare(x, y); });
        final List<JSONObject> sorted = list;
        if (sorted.isEmpty()) {
            msg.setText(albumsLoaded ? (offline ? "Keine Verbindung zum Server." : "Keine Alben gefunden.") : "Lädt …");
            msg.setVisibility(VISIBLE);
            lazy = null;
            rebuildBlocks();
            return;
        }
        msg.setVisibility(GONE);
        per = gridCols(compact ? Dim.PERSON : Dim.SQUARE);
        final int size = gridSize(per);
        lazy = new Dpad.Lazy(act, page, sorted.size(), per, Ui.dp(Dim.S2 + size + Dim.CAPTION_H + Dim.ROW_GAP), Ui.dp(Dim.GAP), Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.MINI_H + Dim.S3), i -> {
            JSONObject al = sorted.get(i);
            Jf.Item it = Jf.item(al);
            Dpad.Cell c = MusicUi.card(act, it, size, Dim.R_CARD, it.name, albumSort == 2 && it.year > 0 ? it.artist + " · " + it.year : it.artist);
            c.wrap.setPadding(0, Ui.dp(Dim.S2), 0, 0);
            Press.click(c.foc, Focus.SCALE, .94f, () -> openAlbum(al)); held(c.foc, al);
            return c;
        });
        page.content.addView(lazy.host, new LinearLayout.LayoutParams(-1, -2));
        lazy.window();
        if (albumSort < 2) {
            final char[] first = new char[sorted.size()];
            final int[] firstIdx = new int[27];
            java.util.Arrays.fill(firstIdx, -1);
            for (int i = 0; i < sorted.size(); i++) {
                String key = sorted.get(i).optString(albumSort == 1 ? "AlbumArtist" : "Name");
                char ch = AudioLogic.letter(key);
                first[i] = ch;
                int li = ch == '#' ? 26 : ch - 'A';
                if (firstIdx[li] < 0) firstIdx[li] = i;
            }
            installAz(first, firstIdx);
        }
    }

    private void removeAz() {
        if (az != null) { removeView(az); az = null; }
    }

    private void installAz(char[] letterOf, int[] firstIdx) {
        az = new AzBar(act, firstIdx);
        LayoutParams lp = new LayoutParams(Ui.dp(Dim.AZ_W), -1, Gravity.END | Gravity.TOP);
        lp.rightMargin = Ui.dp(Dim.S3);
        lp.topMargin = Ui.dp(headH + Dim.S1);
        lp.bottomMargin = Ui.dp(Dim.S2);
        addView(az, indexOfChild(head), lp);
        az.setOnClickListener(v -> { if (lazy != null) lazy.focusIndex(az.target(firstIdx)); });
        final Dpad.Lazy lz = lazy;
        lz.onFocus = () -> { if (lz.last >= 0 && lz.last < letterOf.length) az.mark(letterOf[lz.last]); };
        lz.onRight = () -> { az.select(letterOf[Math.max(0, Math.min(lz.last, letterOf.length - 1))]); az.requestFocus(); };
        az.mark(letterOf[0]);
        azBlock.az = az;
        coverAz(); // the list came after a page was opened over it
        azBlock.firstIdx = firstIdx;
    }

    private final AzBlock azBlock = new AzBlock();

    /** The A-Z bar as a D-pad block: UP/DOWN scrub through letters (the grid follows), OK or LEFT go back to the grid at that letter. */
    private final class AzBlock extends Dpad.Block {
        AzBar az;
        int[] firstIdx;
        @Override boolean owns(View v) { return v == az; }
        @Override boolean usable() { return false; }
        @Override boolean enter(boolean fromTop, int col) { return false; }
        @Override boolean key(int dir, View f) {
            if (dir == Dpad.LEFT) { if (lazy != null) lazy.focusIndex(az.target(firstIdx)); return true; }
            if (dir == Dpad.UP || dir == Dpad.DOWN) {
                int i = az.step(dir == Dpad.UP ? -1 : 1);
                if (i >= 0 && lazy != null) lazy.scrollToIndex(i);
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ sub 2 / 3
    private void buildArtists() {
        if (sub != SUB_ARTISTS) return;
        page.content.removeAllViews();
        removeAz();
        if (artists.isEmpty()) {
            msg.setText(artistsLoaded ? (offline ? "Keine Verbindung zum Server." : "Keine Künstler gefunden.") : "Lädt …");
            msg.setVisibility(VISIBLE);
            lazy = null;
            rebuildBlocks();
            return;
        }
        msg.setVisibility(GONE);
        final List<JSONObject> list = artists;
        lazy = new Dpad.Lazy(act, page, list.size(), gridCols(Dim.SQUARE), Ui.dp(Dim.S2 + gridSize(gridCols(Dim.SQUARE)) + Dim.CAPTION_H + Dim.ROW_GAP), Ui.dp(Dim.GAP), Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.MINI_H + Dim.S3), i -> {
            JSONObject ar = list.get(i);
            Jf.Item it = Jf.item(ar);
            Dpad.Cell c = MusicUi.card(act, it, gridSize(gridCols(Dim.SQUARE)), Dim.R_CARD, it.name, null);
            c.wrap.setPadding(0, Ui.dp(Dim.S2), 0, 0);
            Press.click(c.foc, Focus.SCALE, .94f, () -> openArtist(ar)); held(c.foc, ar);
            return c;
        });
        page.content.addView(lazy.host, new LinearLayout.LayoutParams(-1, -2));
        lazy.window();
        char[] letters = new char[list.size()];
        int[] firstIdx = new int[27];
        java.util.Arrays.fill(firstIdx, -1);
        for (int i = 0; i < list.size(); i++) {
            char ch = AudioLogic.letter(list.get(i).optString("Name"));
            letters[i] = ch;
            int li = ch == '#' ? 26 : ch - 'A';
            if (firstIdx[li] < 0) firstIdx[li] = i;
        }
        rebuildBlocks();
        installAz(letters, firstIdx);
    }

    private void buildLists() {
        if (sub != SUB_LISTS) return;
        page.content.removeAllViews();
        removeAz();
        msg.setVisibility(GONE);
        final List<JSONObject> list = new ArrayList<>(); // Lieblingssongs pinned first, then the playlists, then the mixes
        list.add(PhoneAlbum.likedItem());
        list.add(PhoneAlbum.mixItem(PhoneAlbum.WEEK));
        list.add(PhoneAlbum.mixItem(PhoneAlbum.DAY));
        for (TasteLogic.Rule r : Taste.rules(jf)) list.add(Taste.ruleItem(r));
        list.add(MusicExtras.newRuleItem());
        list.addAll(lists);
        for (int m = 0; m < PhoneAlbum.FIXED; m++) list.add(PhoneAlbum.mixItem(m));
        lazy = new Dpad.Lazy(act, page, list.size(), gridCols(Dim.SQUARE), Ui.dp(Dim.S2 + gridSize(gridCols(Dim.SQUARE)) + Dim.CAPTION_H + Dim.ROW_GAP), Ui.dp(Dim.GAP), Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.MINI_H + Dim.S3), i -> {
            JSONObject pl = list.get(i);
            boolean add = MusicExtras.NEW_RULE_ID.equals(pl.optString("Id")), tile = add || pl.has("Mix") || "liked".equals(pl.optString("Id"));
            Dpad.Cell c = tile ? TvLibraryView.tile(act, pl, gridSize(gridCols(Dim.SQUARE))) : playlistCard(pl, gridSize(gridCols(Dim.SQUARE)));
            c.wrap.setPadding(0, Ui.dp(Dim.S2), 0, 0);
            Press.click(c.foc, Focus.SCALE, .94f, () -> { if (add) MusicExtras.newRule(act, jf, nav, this::rulesChanged); else if (tile) openTile(pl); else openList(pl); });
            if (!add) held(c.foc, pl);
            return c;
        });
        page.content.addView(lazy.host, new LinearLayout.LayoutParams(-1, -2));
        lazy.window();
        rebuildBlocks();
    }

    // ------------------------------------------------------------------ actions
    void playAlbum(JSONObject al, boolean shuffle) {
        final String id = al.optString("Id");
        quick.execute(() -> {
            try {
                List<AudioPlayer.Track> l = new ArrayList<>();
                for (JSONObject o : api.albumTracks(id)) l.add(AudioPlayer.Track.of(o));
                if (!l.isEmpty()) ui.post(() -> ap.playList(l, shuffle ? -1 : 0, shuffle));
            } catch (Exception ignored) {}
        });
    }

    private void queueAlbum(JSONObject al, Ico plus) {
        final String id = al.optString("Id");
        quick.execute(() -> {
            try {
                List<AudioPlayer.Track> l = new ArrayList<>();
                for (JSONObject o : api.albumTracks(id)) l.add(AudioPlayer.Track.of(o));
                ui.post(() -> {
                    ap.addAll(l);
                    plus.setKind(Ico.CHECK); // the button shows it worked for a moment
                    ui.postDelayed(() -> plus.setKind(Ico.PLUS), 1800);
                });
            } catch (Exception ignored) {}
        });
    }

    /** The automatic playlists were edited: the grid is built anew, the focus must not go with the old tiles. */
    private void rulesChanged() {
        buildLists();
        ui.post(this::restoreFocus);
    }

    @Override public Nav nav() { return nav; }
    @Override public int tab() { return TAB; }
    @Override public AudioPlayer ap() { return ap; }
    @Override public void openAlbum(JSONObject al) { openDetail(AlbumView.ALBUM, al); }
    @Override public void openArtist(JSONObject ar) { openDetail(AlbumView.ARTIST, ar); }
    void openList(JSONObject pl) { openDetail(AlbumView.PLAYLIST, pl); }
    /** Lieblingssongs / a mix (tiles of TvLibraryView.tile). */
    void openTile(JSONObject it) { openDetail(it.has("Mix") ? AlbumView.MIX : AlbumView.LIKED, it); }

    /** "Abspielen" of the Weiterhören hero: same album playing = pause / play; a paused saved queue just continues (no restart at track 1). */
    private void heroPlay(JSONObject al, boolean resume) {
        AudioPlayer.Track c = ap.current();
        if (c != null && al.optString("Id").equals(c.it.albumId)) ap.toggle();
        else if (c != null && resume && !ap.wantsPlay()) ap.play();
        else playAlbum(al, false);
    }

    private final List<AlbumView> stack = new ArrayList<>();

    private void openDetail(int kind, JSONObject item) {
        if (detail != null) { stack.add(detail); detailHost.removeView(detail); detail.parked(); } else tileFocus = act.getCurrentFocus();
        detail = new AlbumView(act, jf, api, ap, this, kind, item);
        detailHost.addView(detail, new FrameLayout.LayoutParams(-1, -1));
        detailHost.setVisibility(VISIBLE);
        head.setVisibility(GONE); // the detail page has its own header; ours (sub tabs) would cover its title
        detail.firstFocus();
        // the opaque detail page covers the list below: do not draw that in every frame; only once the focus has left it
        for (int i = 0; detail.hasFocus() && i < indexOfChild(detailHost); i++) { View v = getChildAt(i); if (v.getVisibility() == VISIBLE) { v.setVisibility(INVISIBLE); below.add(v); } }
        coverAz();
    }

    /** The letters lie above the detail page: away while it is open. */
    private void coverAz() { if (detail != null && az != null && az.getVisibility() == VISIBLE) { az.setVisibility(INVISIBLE); below.add(az); } }

    private View tileFocus; // what opened the first detail page
    private final List<View> below = new ArrayList<>(); // hidden while a detail page covers them

    /** Closes the top detail page (the one below it comes back). */
    @Override public void closeDetail() {
        if (detail == null) return;
        detailHost.removeView(detail);
        detail.destroy();
        detail = null;
        if (!stack.isEmpty()) {
            detail = stack.remove(stack.size() - 1);
            detailHost.addView(detail, new FrameLayout.LayoutParams(-1, -1));
            detail.restoreFocus();
        } else {
            for (View v : below) if (v.getVisibility() == INVISIBLE) v.setVisibility(VISIBLE);
            below.clear();
            windowSoon();
            detailHost.setVisibility(GONE);
            head.setVisibility(VISIBLE);
            if (tileFocus != null) lastFocus = tileFocus; // lastFocus may be a view of the page just closed
            tileFocus = null;
            restoreFocus();
        }
    }

    /** "Läuft gerade" while it is open, else null. */
    NowPlayingView playing() { return np; }

    private Runnable npBack; // the page "Läuft gerade" was opened from, when that was another tab

    void openNowPlaying(Runnable back) {
        openNowPlaying();
        if (np != null) npBack = back;
    }

    /** Back out of "Läuft gerade" (not on the way to an artist or album from it). */
    private void leaveNowPlaying() {
        Runnable back = npBack;
        closeNowPlaying();
        if (back != null) back.run();
    }

    void openNowPlaying() {
        if (np != null || !ap.hasTrack()) return;
        if (ap.current().isBook() && act instanceof MainActivity) { ((MainActivity) act).openNowPlaying(); return; } // audiobook: BookPlayerView
        rememberFocus();
        np = new NowPlayingView(act, jf, ap, api, this::leaveNowPlaying);
        np.beforeNav = this::closeNowPlaying;
        np.host = this;
        addView(np, new LayoutParams(-1, -1));
        if (resumed) np.resume();
        np.focusDefault();
        // the page below was still drawn in every frame of the visualizer and the lyrics, and its header kept bouncing; only after the focus has moved
        for (int i = 0; i < getChildCount(); i++) { View v = getChildAt(i); if (v != np && v.getVisibility() == VISIBLE) { v.setVisibility(INVISIBLE); under.add(v); } }
    }

    private final List<View> under = new ArrayList<>(); // hidden while Now Playing covers them

    private void closeNowPlaying() {
        npBack = null;
        if (np == null) return;
        for (View v : under) if (v.getVisibility() == INVISIBLE) v.setVisibility(VISIBLE); // one that was switched meanwhile keeps its new state
        under.clear();
        windowSoon();
        np.pause();
        np.destroy();
        removeView(np);
        np = null;
        if (sub == SUB_BOOKS) books.refresh(); // the player saved a new position meanwhile
        if (videos != null && sub == SUB_VIDEOS) videos.resume(); // its pictures are not loaded while it is covered
        restoreFocus();
    }

    // ------------------------------------------------------------------ mini player
    private void syncMini() {
        boolean on = false; // user wish 15.12.: the header's music pill is the only "now playing" display (OK or MENU opens the player)
        miniFade.setVisibility(on ? VISIBLE : GONE);
        mini.setVisibility(on ? VISIBLE : GONE);
        if (on) mini.bind(ap.current());
        mini.state();
        if (!on && miniLine.v.contains(act.getCurrentFocus())) focusDefault();
    }

    /** The slim "Läuft gerade" bar (preview .nb): cover, title with quality chip, artist, progress, previous / play / next. */
    private final class Mini extends FrameLayout {
        final LinearLayout open;
        final RoundImage cover;
        final TextView title, chip, artist;
        final MusicUi.Bar bar;
        final Ico prev, play, next;
        String shown = "";

        Mini(Activity a) {
            super(a);
            setClipChildren(false);
            setBackground(Glass.panel(Dim.R_PANEL));
            setVisibility(GONE);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);
            row.setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1H), 0);
            addView(row, new LayoutParams(-1, -1));
            open = new LinearLayout(a);
            open.setOrientation(LinearLayout.HORIZONTAL);
            open.setGravity(Gravity.CENTER_VERTICAL);
            open.setClipChildren(false);
            Focus.make(open, Dim.R_CARD);
            Press.click(open, Focus.SCALE, .97f, MusicView.this::openNowPlaying);
            row.addView(open, new LinearLayout.LayoutParams(0, Ui.dp(Dim.S4), 1f));
            cover = new RoundImage(a, Ui.dp(Dim.R_SMALL));
            open.addView(cover, new LinearLayout.LayoutParams(Ui.dp(MINI_COVER), Ui.dp(MINI_COVER)));
            LinearLayout tt = new LinearLayout(a);
            tt.setOrientation(LinearLayout.VERTICAL);
            LinearLayout trow = new LinearLayout(a);
            trow.setOrientation(LinearLayout.HORIZONTAL);
            trow.setGravity(Gravity.CENTER_VERTICAL);
            title = MusicUi.text(a, "", Dim.T_META, Ui.TEXT, Ui.MEDIUM);
            trow.addView(title, new LinearLayout.LayoutParams(-2, -2));
            chip = Ui.text(a, "", Dim.T_CAPTION, 0xFFD8D8DE, Ui.MEDIUM);
            chip.setSingleLine(true);
            chip.setPadding(Ui.dp(Dim.S0), 0, Ui.dp(Dim.S0), 0);
            chip.setBackground(Ui.box(0, Dim.R_TAG, 0x59FFFFFF, MusicUi.line()));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
            cl.leftMargin = Ui.dp(Dim.S1);
            trow.addView(chip, cl);
            tt.addView(trow, new LinearLayout.LayoutParams(-2, -2));
            artist = MusicUi.text(a, "", Dim.T_META, MusicUi.INK2, Ui.REGULAR);
            tt.addView(artist, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(Ui.dp(Dim.PANEL_W), -2);
            tl.leftMargin = Ui.dp(Dim.S1H);
            open.addView(tt, tl);
            bar = new MusicUi.Bar(a);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(0, Ui.dp(Dim.S0), 1f);
            bl.leftMargin = Ui.dp(Dim.S1H);
            bl.rightMargin = Ui.dp(Dim.S1H);
            open.addView(bar, bl);
            prev = MusicUi.round(a, Ico.PREV, Dim.CTRL, Dim.ICON, false);
            play = MusicUi.round(a, Ico.PAUSE, Dim.CTRL, Dim.ICON, true);
            next = MusicUi.round(a, Ico.NEXT, Dim.CTRL, Dim.ICON, false);
            Press.click(prev, Focus.SCALE, .94f, ap::prev);
            Press.click(play, Focus.SCALE, .94f, ap::toggle);
            Press.click(next, Focus.SCALE, .94f, ap::next);
            for (View v : new View[] {prev, play, next}) {
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
                rp.leftMargin = Ui.dp(Dim.S1);
                row.addView(v, rp);
            }
        }

        void bind(AudioPlayer.Track t) {
            if (t == null) return;
            String key = t.id() + t.badge();
            if (key.equals(shown)) return;
            shown = key;
            title.setText(t.title);
            artist.setText(t.artist);
            String b = t.badge();
            chip.setText(b);
            chip.setVisibility(b.isEmpty() ? GONE : VISIBLE);
            title.setMaxWidth(Ui.dp(b.isEmpty() ? Dim.PANEL_W : Dim.PANEL_W / 2));
            Img.into(cover, MusicUi.pic(t.it, MINI_COVER));
            Img.get(act, MusicUi.pic(t.it, MINI_COVER).url, bm -> { if (bm != null) bar.color(MusicUi.light(MusicUi.accent(bm))); });
        }

        void state() { play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY); }

        void tick() {
            if (getVisibility() != VISIBLE) return;
            long d = ap.durationMs();
            bar.set(d > 0 ? (float) ap.positionMs() / d : 0);
            state();
        }
    }

    // ------------------------------------------------------------------ focus + keys
    void focusDefault() {
        if (destroyed) return;
        View v = null;
        if (sub == SUB_RECENT && heroLine != null && !heroLine.v.isEmpty()) v = heroLine.v.get(Math.min(1, heroLine.v.size() - 1)); // "Abspielen"
        else if (sub == SUB_BOOKS) { books.focusFirst(); return; }
        else if (sub == SUB_RADIO) { radio.focusFirst(); return; }
        else if (sub == SUB_PODCASTS) { podcasts.focusFirst(); return; }
        else if (sub == SUB_SONGS && !songs.songs.list.isEmpty()) { songs.focusList(); return; }
        else if (sub == SUB_VIDEOS && videos != null) { ((LibraryView) videos).focusStart(); return; }
        else if (lazy != null && lazy.count > 0) { lazy.focusIndex(0); return; }
        if (v == null) v = subTabs.get(sub);
        v.requestFocus();
    }

    private void windowSoon() { ui.removeCallbacks(win); ui.post(win); }

    private final Runnable win = this::runWindow;

    private void runWindow() {
        if (destroyed || Img.hidden) return;
        if (lazy != null) { lazy.window(); Windowing.runTree(lazy.host, page); }
        if (rows != null && sub == SUB_RECENT) windowRows();
        if (sub == SUB_BOOKS) books.window();
        if (detail != null) detail.windowPics();
    }

    /** Rows of the first page: far-away cards drop their picture (the small ones keep their BlurHash). Few cards: cheap pass. */
    private void windowRows() {
        int w = page.getWidth(), h = page.getHeight(), y = page.getScrollY();
        if (h == 0) return;
        for (Dpad.Rows.R r : rows.rows) {
            int top = r.section.getTop() - y, bottom = r.section.getBottom() - y, x = r.scroller.getScrollX();
            for (View wrap : r.wraps) {
                int cl = wrap.getLeft() - x, cr = wrap.getRight() - x;
                boolean near = top < 2 * h && bottom > -h && cl < w * 1.5f && cr > -w / 2;
                RoundImage pic = firstImage(wrap);
                if (pic == null) continue;
                if (near) Img.reload(pic);
                else if (top > 3 * h || bottom < -2 * h || cl > w * 2.5f || cr < -w * 1.5f) pic.release();
            }
        }
    }

    private static RoundImage firstImage(View v) {
        if (v instanceof RoundImage) return (RoundImage) v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { RoundImage r = firstImage(g.getChildAt(i)); if (r != null) return r; }
        }
        return null;
    }

    @Override
    boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (np != null) return np.handleKey(e);
        if (detail != null && detail.sortKey(e)) return true;
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        // transport keys of the remote work everywhere on this screen while something is queued
        if (ap.hasTrack()) {
            switch (k) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: if (down && e.getRepeatCount() == 0) ap.toggle(); return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY: if (down) ap.play(); return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE: if (down) ap.pause(); return true;
                case KeyEvent.KEYCODE_MEDIA_NEXT: if (down) ap.next(); return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS: if (down) ap.prev(); return true;
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: if (down) ap.skipBy(ap.current().isBook() || ap.current().isPodcast() ? ap.bookSec() * 1000L : 10_000); return true;
                case KeyEvent.KEYCODE_MEDIA_REWIND: if (down) ap.skipBy(ap.current().isBook() || ap.current().isPodcast() ? -ap.bookSec() * 1000L : -10_000); return true;
                default:
            }
        }
        if (k == KeyEvent.KEYCODE_BACK) {
            if (down) {
                backDown = false;
                if (detail != null) { closeDetail(); backDown = true; }
                else if (sub == SUB_SONGS && songs.focused()) { songs.toTop(); pillLine.v.get(0).requestFocus(); backDown = true; } // back up to the filters
                else if (sub != SUB_RECENT && sub != backSub) { selectSub(SUB_RECENT); focusDefault(); backDown = true; }
                return backDown;
            }
            boolean r = backDown;
            backDown = false;
            return r;
        }
        if (sub == SUB_SONGS && detail == null && songs.focused()
                && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER)) return songs.ok(e);
        if (!Dpad.isArrow(k)) return false;
        if (!down) return true;
        View f = act.getCurrentFocus();
        List<Dpad.Block> use = detail != null ? withMini(detail.blocks()) : blocks;
        if (f == null || !f.isAttachedToWindow()) {
            if (detail != null) detail.firstFocus(); else focusDefault();
            return true;
        }
        if (az != null && f == az && detail == null) return azBlock.key(k, f);
        if (!Dpad.dispatch(use, k, f)) { if (detail != null) detail.firstFocus(); else focusDefault(); } // no block owns the focused view: back to a known spot
        return true;
    }

    private List<Dpad.Block> withMini(List<Dpad.Block> l) {
        List<Dpad.Block> r = new ArrayList<>(l);
        r.add(miniLine);
        return r;
    }

    // ------------------------------------------------------------------ small views
    /** Cover-tinted strip behind the hero (the preview's .whbg: a tiny copy of the cover scaled up, 30 % opacity, fading out downwards). */
    private static final class WhBg extends View {
        private Bitmap bm;
        private final android.graphics.Rect dst = new android.graphics.Rect();
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        WhBg(android.content.Context c) { super(c); }
        void set(Bitmap b) {
            if (b == null) return;
            // fade baked into the pixels: 30 % alpha, full for the top 30 % of the strip, then down to nothing
            Bitmap o = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888);
            for (int y = 0; y < b.getHeight(); y++) {
                float f = y / (float) (b.getHeight() - 1), a = f < .3f ? 1f : Math.max(0f, 1f - (f - .3f) / .7f);
                for (int x = 0; x < b.getWidth(); x++) {
                    int c = b.getPixel(x, y);
                    o.setPixel(x, y, ((int) (255 * .3f * a) << 24) | (c & 0xFFFFFF));
                }
            }
            bm = o;
            invalidate();
        }
        @Override protected void onDraw(Canvas c) {
            if (bm == null) return;
            dst.set(0, 0, getWidth(), getHeight());
            c.drawBitmap(bm, null, dst, p);
        }
    }

    /** Big outlined rank number of the "Top 10" row (stroke only, like the preview's -webkit-text-stroke). */
    private static final class OutlineNum extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String s;
        OutlineNum(android.content.Context c, String s) {
            super(c);
            this.s = s;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(Dim.RING));
            p.setColor(0x8CFFFFFF);
            p.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
            p.setTextSize(Ui.dp(Dim.RANK_TEXT));
            p.setLetterSpacing(-.06f);
            p.setStrokeJoin(Paint.Join.ROUND);
        }
        int widthPx() { return Math.round(p.measureText(s)) + Ui.dp(Dim.S0); }
        @Override protected void onDraw(Canvas c) { c.drawText(s, Ui.dp(Dim.NUDGE), getHeight() - Ui.dp(Dim.S0), p); }
    }

    /** Letter strip on the right of the album grid. UP/DOWN pick letters that exist; the letter of the focused card is marked. */
    static final class AzBar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean[] has = new boolean[27];
        private int on = -1, sel = -1;

        AzBar(android.content.Context c, int[] firstIdx) {
            super(c);
            first = firstIdx;
            for (int i = 0; i < 27; i++) has[i] = firstIdx[i] >= 0;
            setFocusable(true);
            setClickable(true);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(Ui.dp(Dim.T_CAPTION));
            p.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
            bg.setColor(0x33FFFFFF);
        }

        private static int idx(char c) { return c == '#' ? 26 : c - 'A'; }
        void mark(char c) { int i = idx(c); if (i != on) { on = i; invalidate(); } }
        void select(char c) { sel = idx(c); on = sel; invalidate(); }

        /** Moves the selection to the next existing letter up/down; returns the first item index of it, -1 when nothing moved. */
        int step(int d) {
            int i = sel < 0 ? on : sel;
            for (int n = i + d; n >= 0 && n < 27; n += d) if (has[n]) { sel = n; on = n; invalidate(); return first[n]; }
            return -1;
        }

        private final int[] first;

        /** Item index of the selected letter. */
        int target(int[] firstIdx) { int i = sel < 0 ? Math.max(0, on) : sel; return Math.max(0, firstIdx[i]); }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), step = h / 27f;
            for (int i = 0; i < 27; i++) {
                float cy = step * (i + .5f);
                if (i == on) {
                    bg.setColor(isFocused() ? 0x66FFFFFF : 0x33FFFFFF);
                    c.drawRoundRect(getWidth() / 2f - Ui.dp(Dim.AZ_W / 2f), cy - Ui.dp(Dim.S1), getWidth() / 2f + Ui.dp(Dim.AZ_W / 2f), cy + Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), bg);
                }
                p.setColor(i == on ? 0xFFFFFFFF : has[i] ? 0x99FFFFFF : 0x40FFFFFF);
                c.drawText(i == 26 ? "#" : String.valueOf((char) ('A' + i)), getWidth() / 2f, cy + Ui.dp(Dim.S0), p);
            }
        }

        @Override protected void onFocusChanged(boolean g, int d, android.graphics.Rect r) { super.onFocusChanged(g, d, r); invalidate(); }
    }
}
