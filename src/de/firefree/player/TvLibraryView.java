package de.firefree.player;

import android.app.Activity;
import android.content.Context;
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
 * "Bibliothek" of the TV, after the phone's PhoneLibrary: chips (Alle, Playlists, Alben, Künstler, Filme, Serien, Mediatheken, Mixe)
 * over one grid of cards; Lieblingssongs is pinned first on Alle / Playlists. Albums, artists, playlists and mixes open as AlbumView
 * pages on top (this screen is their AlbumView.Host). Filme / Serien are the favourites, Mediatheken the Jellyfin libraries.
 * Header tab: TAB (the 5th tab, "Bibliothek"); see the hook in the report of the author.
 */
final class TvLibraryView extends Screen implements AudioPlayer.Listener, AlbumView.Host {
    static final int TAB = 4;
    private static final String[] CHIPS = {"Alle", "Playlists", "Alben", "Künstler", "Filme", "Serien", "Mediatheken", "Mixe"};
    private static final int[] ORDER = {6, 0, 1, 2, 3, 7, 4, 5}; // VIEWS, ALL, LISTS, ALBUMS, ARTISTS, MIXES, MOVIES, SERIES (as in PhoneLibrary)
    private static int pos(int id) { for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == id) return i; return 0; }
    private static final int ALL = 0, LISTS = 1, ALBUMS = 2, ARTISTS = 3, MOVIES = 4, SERIES = 5, VIEWS = 6, MIXES = 7;

    static TvLibraryView create(Activity a, Jf jf, Nav nav) { return new TvLibraryView(a, jf, nav); }

    /** Square gradient tile of Lieblingssongs (heart) and the mixes (name inside) with a caption under it; the focus view is the tile. */
    /** Pseudo item "Neue Playlist" (first tile after Lieblingssongs on the Playlists chip). */
    private static final String NEW_ID = "newplaylist";

    static Dpad.Cell tile(Context c, JSONObject it, int size) {
        boolean mix = it.has("Mix"), quiz = MusicExtras.QUIZ_ID.equals(it.optString("Id")), dj = quiz || MusicExtras.DJ_ID.equals(it.optString("Id")), rule = MusicExtras.NEW_RULE_ID.equals(it.optString("Id"));
        boolean add = NEW_ID.equals(it.optString("Id")) || rule;
        LinearLayout wrap = new LinearLayout(c);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false);
        FrameLayout f = new FrameLayout(c);
        f.setClipChildren(false);
        float r = Ui.dp(Dim.R_CARD);
        String name = it.optString("Name");
        if (mix) {
            f.setBackground(PhoneAlbum.mixTile(it.optInt("Mix"), r));
            TextView t = Ui.text(c, name, Dim.T_LEAD, 0xFFFFFFFF, Ui.BOLD);
            t.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H));
            f.addView(t, new FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM | Gravity.START));
        } else if (dj) {
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, quiz ? new int[] {0xFFFF9F1C, 0xFFE5383B} : new int[] {0xFF00C2A8, 0xFF7B2FF7});
            g.setCornerRadius(r);
            f.setBackground(g);
            TextView t = Ui.text(c, name, 56, 0xFFFFFFFF, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            f.addView(t, new FrameLayout.LayoutParams(-1, -1));
        } else {
            f.setBackground(add ? Glass.panel(r) : PhoneAlbum.likedTile(r));
            IconView h = new IconView(c, add ? IconView.PLUS : IconView.HEART, 48);
            h.setColor(0xFFFFFFFF);
            h.setFilled(!add);
            f.addView(h, new FrameLayout.LayoutParams(-1, -1));
        }
        Focus.make(f, Dim.R_CARD);
        wrap.addView(f, new LinearLayout.LayoutParams(Ui.dp(size), Ui.dp(size)));
        MusicUi.caption(c, wrap, size, name, it.has("Sub") ? it.optString("Sub") : mix ? "Mix · " + PhoneAlbum.MIXES[it.optInt("Mix")][1] : add ? "Playlist anlegen" : "Deine Favoriten");
        return new Dpad.Cell(wrap, f);
    }

    private final Activity act;
    private final Jf jf;
    private final Nav nav;
    private final MusicApi api;
    private final AudioPlayer ap;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-lib-net"); t.setDaemon(true); return t; });
    private final Page page;
    private final FrameLayout head, detailHost;
    private final LinearLayout bar;
    private final TextView msg;
    private final List<TextView> chips = new ArrayList<>();
    private final Dpad.Line navLine = new Dpad.Line(), chipLine = new Dpad.Line();
    private final List<AlbumView> stack = new ArrayList<>();
    private List<Dpad.Block> blocks = new ArrayList<>();
    private List<JSONObject> items = new ArrayList<>();
    private Dpad.Lazy lazy;
    private AlbumView detail;
    private int filter, pending, gen;
    private boolean resumed, destroyed, backDown, failed; // failed: OK on the chosen filter asks again
    private View lastFocus;

    private void follow() { if (pending != filter && act.getCurrentFocus() == chips.get(pending)) select(pending); }
    private final Runnable followR = this::follow;

    private TvLibraryView(Activity a, Jf jf, Nav nav) {
        super(a);
        act = a;
        this.jf = jf;
        this.nav = nav;
        api = new MusicApi(jf);
        ap = AudioPlayer.get(a, jf);
        setBackgroundColor(Ui.BG);
        setClipChildren(false);
        filter = Math.max(0, Math.min(CHIPS.length - 1, jf.prefs.getInt("tvlib_filter", 0)));

        page = new Page(a);
        page.viewport = true;
        page.content.setPadding(0, 0, 0, Ui.dp(Dim.MINI_CLEAR));
        LayoutParams pl = new LayoutParams(-1, -1);
        pl.topMargin = Ui.dp(MusicView.HEAD_H);
        addView(page, pl);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> windowSoon());
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> windowSoon());

        msg = Ui.text(a, "", Dim.T_BODY, Dim.INK3, Ui.REGULAR);
        Spinner.onLoadingText(msg);
        msg.setVisibility(GONE);
        LayoutParams ml = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        ml.leftMargin = Ui.dp(Dim.EDGE);
        ml.topMargin = Ui.dp(MusicView.HEAD_H + Dim.S4);
        addView(msg, ml);

        detailHost = new FrameLayout(a);
        detailHost.setVisibility(GONE);
        addView(detailHost, new LayoutParams(-1, -1));

        head = new FrameLayout(a);
        head.setClipChildren(false);
        addView(head, new LayoutParams(-1, Ui.dp(MusicView.HEAD_H), Gravity.TOP));
        Header header = new Header(a, false, TAB, new Header.Cb() {
            @Override public void tab(int i) { if (i != TAB && nav != null) nav.goTab(i); }
            @Override public void search() { if (nav != null) nav.openSearch(); }
            @Override public void avatar() { if (nav != null) nav.showOverlay(Overlays.account(act, jf, nav)); }
            @Override public void back() {}
            @Override public boolean tabFocus(int i) { if (i == TAB) return true; if (nav != null) nav.goTab(i); return true; }
        });
        head.addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        navLine.v.addAll(header.focusables);
        navLine.last = header.tabView(TAB);
        header.bind(navLine.v); // the "now playing" button appears and goes

        bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(Dim.S0), Ui.dp(Dim.S0), Ui.dp(Dim.S0), Ui.dp(Dim.S0));
        bar.setClipChildren(false);
        bar.setBackground(Glass.pill(Dim.CTRL));
        LayoutParams bl = new LayoutParams(-2, Ui.dp(Dim.CTRL), Gravity.TOP | Gravity.CENTER_HORIZONTAL); // centred under the main bar
        bl.topMargin = Ui.dp(Dim.BAR_BOTTOM + Dim.S0);
        head.addView(bar, bl);
        for (int i = 0; i < CHIPS.length; i++) {
            final int idx = i;
            TextView t = Ui.text(a, CHIPS[i], Dim.T_TAB, 0xCCFFFFFF, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            t.setFocusable(true);
            t.setClickable(true);
            t.setOnFocusChangeListener((v, f) -> {
                float s = f && Focus.kb ? Focus.SCALE : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(Focus.MS).start();
                paint();
                ui.removeCallbacks(followR);
                if (f && Focus.kb && idx != filter) { pending = idx; ui.postDelayed(followR, 200); } // the grid follows the focus once it rests
            });
            Press.click(t, Focus.SCALE, .94f, () -> select(idx == filter && idx != VIEWS && !failed ? VIEWS : idx)); // the active chip again = back to "Mediatheken", like the phone
            chips.add(t); // chips stay indexed by filter id
        }
        for (int i = 0; i < ORDER.length; i++) { // shown like the phone: the real libraries first
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL - 2 * Dim.S0));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.NUDGE);
            bar.addView(chips.get(ORDER[i]), lp);
            chipLine.v.add(chips.get(ORDER[i]));
        }
        chipLine.last = pos(filter);
        blocks.add(navLine); // arrow keys work while the first load is still running
        blocks.add(chipLine);
        paint();
        load();
    }

    // ------------------------------------------------------------------ lifecycle
    @Override void resume() {
        resumed = true;
        ap.addListener(this);
        windowSoon();
    }

    @Override void pause() { resumed = false; ap.removeListener(this); Press.reset(); }

    @Override void destroy() {
        destroyed = true;
        ap.removeListener(this);
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        if (detail != null) detail.destroy();
        for (AlbumView v : stack) v.destroy();
        stack.clear();
    }

    @Override void trim() {
        Windowing.releaseAll(page.content);
        if (detail != null) detail.trim();
        for (AlbumView v : stack) v.trim();
    }

    @Override void rememberFocus() { View f = act.getCurrentFocus(); if (f != null) lastFocus = f; }

    @Override void restoreFocus() {
        if (lastFocus != null && lastFocus.isAttachedToWindow() && lastFocus.getVisibility() == VISIBLE) lastFocus.requestFocus(); else focusDefault();
    }

    @Override public void changed(int what) { if (detail != null) detail.playingChanged(); }

    // ------------------------------------------------------------------ chips + data
    private void paint() {
        for (int i = 0; i < chips.size(); i++) {
            TextView t = chips.get(i);
            boolean on = i == filter, f = t.isFocused() && Focus.kb;
            t.setBackground(f ? Ui.box(0xFFFFFFFF, (Dim.CTRL - 2 * Dim.S0) / 2f, 0, 0) : on ? Ui.box(0x26FFFFFF, (Dim.CTRL - 2 * Dim.S0) / 2f, 0, 0) : null); // white only where the focus is
            t.setTextColor(f ? 0xFF000000 : on ? 0xFFFFFFFF : 0xCCFFFFFF);
        }
    }

    private void select(int i) {
        if (i == filter && !failed) { page.glideTo(0); return; }
        filter = i;
        chipLine.last = pos(i);
        jf.prefs.edit().putInt("tvlib_filter", i).apply();
        paint();
        page.scrollTo(0, 0);
        load();
    }

    private void place(boolean middle) {
        LayoutParams l = (LayoutParams) msg.getLayoutParams();
        l.gravity = middle ? Gravity.CENTER : Gravity.TOP | Gravity.START;
        l.leftMargin = middle ? 0 : Ui.dp(Dim.EDGE);
        l.topMargin = middle ? 0 : Ui.dp(MusicView.HEAD_H + Dim.S4);
        msg.setLayoutParams(l);
    }

    private void load() {
        final int g = ++gen, f = filter;
        place(false);
        msg.setText("Lädt …");
        msg.setVisibility(VISIBLE);
        io.execute(() -> {
            List<JSONObject> got = new ArrayList<>();
            boolean ok = true;
            try {
                String u = "userId=" + jf.user(), art = MusicApi.ART, newest = "&SortBy=DateCreated&SortOrder=Descending";
                if (f == ALL || f == LISTS) {
                    got.add(PhoneAlbum.likedItem());
                    got.addAll(api.list("/Items?" + u + "&IncludeItemTypes=Playlist&Recursive=true&MediaTypes=Audio&Fields=ChildCount,DateCreated" + newest + (f == ALL ? "&Limit=12" : "") + art));
                }
                if (f == ALL) got.addAll(api.recentAlbums(12)); // what was played last
                else if (f == ALBUMS) got.addAll(api.list("/Items?" + u + "&IncludeItemTypes=MusicAlbum&Recursive=true&Limit=3000&Fields=DateCreated" + jf.musicScope() + newest + art));
                else if (f == ARTISTS) got.addAll(api.list("/Artists/AlbumArtists?" + u + "&Limit=3000&SortBy=SortName" + jf.musicScope() + art));
                else if (f == MOVIES || f == SERIES)
                    got.addAll(api.list("/Items?" + u + "&IncludeItemTypes=" + (f == MOVIES ? "Movie" : "Series") + "&Recursive=true&Filters=IsFavorite&Fields=ProductionYear" + newest + art));
                else if (f == VIEWS) {
                    for (JSONObject o : api.list("/UserViews?" + u)) {
                        String ct = o.optString("CollectionType");
                        if ("livetv".equals(ct) || "music".equals(ct) && Jf.playlistStore(o.optString("Name"))) continue; // no live TV; a playlist store is reached through its playlists
                        got.add(o);
                    }
                } else if (f == MIXES) for (int i = 0; i < PhoneAlbum.MIXES.length; i++) got.add(PhoneAlbum.mixItem(i));
            } catch (Exception e) { ok = false; }
            final boolean fine = ok;
            ui.post(() -> { if (!destroyed && g == gen) show(got, fine); });
        });
    }

    private void show(List<JSONObject> list, boolean ok) {
        if (filter == LISTS && ok) {
            try { list.add(Math.min(1, list.size()), new JSONObject().put("Id", NEW_ID).put("Name", "Neue Playlist")); } catch (Exception ignored) {}
        }
        items = list;
        failed = !ok;
        page.content.removeAllViews();
        lazy = null;
        boolean liked = filter == ALL || filter == LISTS;
        if (list.isEmpty() || (liked && list.size() == 1 && !ok)) {
            place(!list.isEmpty()); // never over the liked tile
            msg.setText(!ok ? "Keine Verbindung zum Server.\nOK auf dem gewählten Filter lädt neu." : filter == MOVIES || filter == SERIES ? "Noch keine Favoriten.\nMarkiere einen Titel mit dem Herz." : "Hier ist noch nichts.");
            msg.setVisibility(VISIBLE);
        } else msg.setVisibility(GONE);
        if (!list.isEmpty()) {
            final int per = MusicView.gridCols(Dim.SQUARE), size = MusicView.gridSize(per);
            lazy = new Dpad.Lazy(act, page, list.size(), per, Ui.dp(Dim.S2 + size + Dim.CAPTION_H + Dim.ROW_GAP), Ui.dp(Dim.GAP), Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.MINI_H + Dim.S3), i -> card(list.get(i), size));
            page.content.addView(lazy.host, new LinearLayout.LayoutParams(-1, -2));
            lazy.window();
        }
        blocks = new ArrayList<>();
        blocks.add(navLine);
        blocks.add(chipLine);
        if (lazy != null) blocks.add(lazy);
        View f = act.getCurrentFocus();
        if (f == null || !f.isAttachedToWindow()) focusDefault();
    }

    private Dpad.Cell card(JSONObject o, int size) {
        String type = o.optString("Type"), name = o.optString("Name");
        boolean tile = o.has("Mix") || "liked".equals(o.optString("Id")) || NEW_ID.equals(o.optString("Id"));
        Jf.Item it = Jf.item(o);
        String sub = null;
        if (type.equals("Playlist")) { int n = o.optInt("ChildCount"); sub = "Playlist" + (n > 0 ? " · " + n + " Titel" : ""); }
        else if (type.equals("MusicAlbum")) sub = it.artist;
        else if (type.equals("Movie") || type.equals("Series")) sub = it.year > 0 ? String.valueOf(it.year) : null;
        Dpad.Cell c = tile ? tile(act, o, size) : MusicUi.card(act, it, size, Dim.R_CARD, name, sub);
        c.wrap.setPadding(0, Ui.dp(Dim.S2), 0, 0);
        Press.click(c.foc, Focus.SCALE, .94f, () -> open(o));
        if (AlbumView.kindOf(o) >= 0) c.foc.setOnLongClickListener(x -> { AlbumView.tileMenu(act, jf, nav, ap, o, this::load); return true; });
        return c;
    }

    private void open(JSONObject o) {
        String type = o.optString("Type"), id = o.optString("Id");
        if (NEW_ID.equals(id)) AlbumView.newPlaylist(act, jf, new ArrayList<>(), this::load);
        else if (o.has("Mix")) openDetail(AlbumView.MIX, o);
        else if ("liked".equals(id)) openDetail(AlbumView.LIKED, o);
        else if (type.equals("Playlist")) openDetail(AlbumView.PLAYLIST, o);
        else if (type.equals("MusicAlbum")) openDetail(AlbumView.ALBUM, o);
        else if (type.equals("MusicArtist")) openDetail(AlbumView.ARTIST, o);
        else if (type.equals("Movie") || type.equals("Series")) nav.openDetail(id);
        else { // a library
            Grid g = new Grid();
            String ct = o.optString("CollectionType");
            g.title = o.optString("Name");
            g.parentId = id;
            g.types = ct.equals("tvshows") ? "Series" : ct.equals("music") ? "MusicAlbum" : ct.equals("movies") ? "Movie" : "Movie,Series";
            g.sortBy = "SortName";
            g.ascending = true;
            nav.openGrid(g);
        }
    }

    // ------------------------------------------------------------------ album pages (AlbumView.Host)
    @Override public Nav nav() { return nav; }
    @Override public int tab() { return TAB; }
    @Override public AudioPlayer ap() { return ap; }
    @Override public void openAlbum(JSONObject al) { openDetail(AlbumView.ALBUM, al); }
    @Override public void openArtist(JSONObject ar) { openDetail(AlbumView.ARTIST, ar); }

    private void openDetail(int kind, JSONObject item) {
        if (detail != null) { stack.add(detail); detailHost.removeView(detail); detail.parked(); } else { rememberFocus(); tileFocus = lastFocus; }
        detail = new AlbumView(act, jf, api, ap, this, kind, item);
        detailHost.addView(detail, new FrameLayout.LayoutParams(-1, -1));
        detailHost.setVisibility(VISIBLE);
        head.setVisibility(GONE); // the page has its own header
        detail.firstFocus();
    }

    private View tileFocus; // what opened the first detail page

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
            detailHost.setVisibility(GONE);
            head.setVisibility(VISIBLE);
            if (tileFocus != null) lastFocus = tileFocus; // lastFocus may be a view of the page just closed
            restoreFocus();
        }
    }

    // ------------------------------------------------------------------ focus + keys
    private void focusDefault() {
        if (destroyed) return;
        if (lazy != null && lazy.count > 0) lazy.focusIndex(0); else chips.get(filter).requestFocus();
    }

    private void windowSoon() { ui.removeCallbacks(win); ui.post(win); }

    private void runWindow() {
        if (destroyed || Img.hidden) return;
        if (lazy != null) { lazy.window(); Windowing.runTree(lazy.host, page); }
        if (detail != null) detail.windowPics();
    }

    private final Runnable win = this::runWindow;

    @Override
    boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (k == KeyEvent.KEYCODE_BACK) {
            if (down) { backDown = detail != null; if (backDown) closeDetail(); return backDown; }
            boolean r = backDown;
            backDown = false;
            return r;
        }
        if (!Dpad.isArrow(k)) return false;
        if (!down) return true;
        View f = act.getCurrentFocus();
        if (f == null || !f.isAttachedToWindow()) { if (detail != null) detail.firstFocus(); else focusDefault(); return true; }
        return Dpad.dispatch(detail != null ? detail.blocks() : blocks, k, f) || true;
    }
}
