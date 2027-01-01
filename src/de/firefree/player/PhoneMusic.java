package de.firefree.player;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Musik tab of the phone. Sub tabs as a horizontal pill row: Zuletzt gehört (Weiterhören hero + rows), Alben, Künstler, Playlists
 * (grids with an A-Z strip at the right edge), Musikvideos (16:9 grid), Hörbücher (rows with "Fortsetzen bei"). Only the Start page of
 * the phone has a preview frame; the rest is derived from the TV page MusicView and laid out in the same style. Data and cache keys are
 * the TV's (m_recent, m_albums, m_artists, m_lists, m_top, m_books). Every grid is a platform ListView with one row per line of cards,
 * so thousands of albums stay cheap.
 */
final class PhoneMusic extends Screen {
    static final int SUB_RECENT = 0, SUB_ALBUMS = 1, SUB_ARTISTS = 2, SUB_SONGS = 3, SUB_LISTS = 4, SUB_VIDEOS = 5, SUB_BOOKS = 6, SUB_RADIO = 7, SUB_PODCASTS = 8;
    private static final int GAP = P.BLOCK;

    final PhoneActivity a;
    private final Jf jf;
    private final MusicApi api;
    private final AudioPlayer ap;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-pm-net"); t.setDaemon(true); return t; });
    private final MusicUi.Amb amb;
    private final LinearLayout pillBox;
    private final HorizontalScrollView pillScroll;
    private final FrameLayout content;
    private final TextView msg;
    private final List<TextView> pills = new ArrayList<>();
    private final View[] views = new View[9];
    private final float density;
    private final int headPx; // floating header (title row + sub tab pills): pages start below it and scroll under it
    private final int screenDp;
    private boolean destroyed, offline;
    private int sub = -1, albumSort, videoSort, accent = 0xFF7A3A6E;
    private long recentAt;

    private List<JSONObject> recent = new ArrayList<>(), albums = new ArrayList<>(), artists = new ArrayList<>(), lists = new ArrayList<>(), top = new ArrayList<>(), videos = new ArrayList<>(), newVideos = new ArrayList<>();
    private List<AudiobookView.Book> allBooks = new ArrayList<>();
    private boolean recentLoaded, albumsLoaded, artistsLoaded, listsLoaded, videosLoaded, booksLoaded;
    private int bookSort;
    private boolean onlyStarted;

    // views that refresh when data arrives
    private LinearLayout recentBox;
    private GridPane albumGrid, artistGrid, listGrid, videoGrid;
    private ListView bookList;
    private BookAdapter bookAdapter;
    private List<AudiobookView.Book> shownBooks = new ArrayList<>();

    PhoneMusic(PhoneActivity a) {
        super(a);
        this.a = a;
        jf = a.jf;
        api = new MusicApi(jf);
        ap = AudioPlayer.get(a, jf);
        density = getResources().getDisplayMetrics().density;
        screenDp = Math.round(getResources().getDisplayMetrics().widthPixels / density);
        setBackgroundColor(Ui.BG);

        amb = new MusicUi.Amb(a);
        amb.setAlpha(0f);
        addView(amb, new LayoutParams(-1, Ui.dp(520), Gravity.TOP));

        // content fills the page; every sub page pads its scrolling view by headPx, so cards flow under the header like on Start
        headPx = P.top + Ui.dp(P.TOP_GAP + 44 + 8 + P.CTRL + 12);
        content = new FrameLayout(a);
        addView(content, new LayoutParams(-1, -1));
        // scrim behind the header (not clickable: touches reach the content below)
        View scrim = new View(a);
        scrim.setBackground(Glass.fade(true));
        addView(scrim, new LayoutParams(-1, headPx + Ui.dp(28), Gravity.TOP));

        // ---- header: title + search
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        LayoutParams hl = new LayoutParams(-1, Ui.dp(44), Gravity.TOP);
        hl.topMargin = P.top + Ui.dp(P.TOP_GAP);
        addView(head, hl);
        TextView title = Ui.text(a, "Musik", P.T_PAGE, Ui.TEXT, Ui.BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams hol = new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL));
        hol.rightMargin = Ui.dp(P.S1);
        head.addView(HomeUi.door(a), hol);
        DlButton dlb = DlButton.button(a, 20); // "Downloads" page: what is stored for offline use
        dlb.setBackground(Glass.circle());
        dlb.setContentDescription("Downloads");
        PhoneRows.tap(dlb, () -> a.push(new PhoneDownloads(a, null)), null);
        LinearLayout.LayoutParams dll = new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL));
        dll.rightMargin = Ui.dp(P.S1);
        head.addView(dlb, dll);
        View av = PhoneSettings.avatar(a, jf, P.CTRL); // same top-right pair as Start / Filme / Serien: profile + settings, search
        PhoneRows.tap(av, a::openSettings, null);
        LinearLayout.LayoutParams avl = new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL));
        avl.rightMargin = Ui.dp(P.S1);
        head.addView(av, avl);
        View search = PhoneRows.roundButton(a, IconView.SEARCH, 0);
        PhoneRows.tap(search, a::openSearch, null);
        head.addView(search, new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL)));

        // ---- sub tab pills
        pillScroll = new HorizontalScrollView(a);
        pillScroll.setHorizontalScrollBarEnabled(false);
        pillScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        pillBox = new LinearLayout(a);
        pillBox.setOrientation(LinearLayout.HORIZONTAL);
        pillBox.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        pillScroll.addView(pillBox, new FrameLayout.LayoutParams(-2, -1));
        LayoutParams pl = new LayoutParams(-1, Ui.dp(P.CTRL), Gravity.TOP);
        pl.topMargin = P.top + Ui.dp(P.TOP_GAP + 44 + 8);
        addView(pillScroll, pl);
        for (int i = 0; i < MusicView.SUBS.length; i++) {
            final int idx = i;
            TextView p = pill(MusicView.SUBS[i], false);
            PhoneNowPlaying.tap(p, () -> selectSub(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -1);
            if (i > 0) lp.leftMargin = Ui.dp(P.S1);
            pillBox.addView(p, lp);
            pills.add(p);
        }

        msg = Ui.text(a, "", P.T_BODY, Ui.INK3, Ui.REGULAR);
        Spinner.onLoadingText(msg);
        msg.setVisibility(GONE);
        LayoutParams ml = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        ml.leftMargin = Ui.dp(P.EDGE);
        ml.topMargin = headPx + Ui.dp(P.S4);
        content.addView(msg, ml);

        selectSub(SUB_RECENT);
    }

    // ------------------------------------------------------------------ Screen
    @Override boolean handleKey(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_BACK || sub != SUB_SONGS || !((PhoneSongs) views[sub]).pick.active()) return false;
        ((PhoneSongs) views[sub]).pick.end(); // Back ends the marking first
        return true;
    }

    /** Re-tap of the active tab: the visible page back to its top. */
    void scrollTop() {
        View v = sub >= 0 ? views[sub] : null;
        if (v instanceof ScrollView) ((ScrollView) v).smoothScrollTo(0, 0);
        else if (v instanceof GridPane) PhoneCommon.scrollTop(((GridPane) v).lv);
        else if (v instanceof PhoneSongs) ((PhoneSongs) v).scrollTop();
        else if (sub == SUB_BOOKS && bookList != null) PhoneCommon.scrollTop(bookList);
        else if (v instanceof RadioView) ((RadioView) v).scrollTop();
        else if (v instanceof PodcastView) ((PodcastView) v).scrollTop();
    }

    private int edits = MusicExtras.listEdits;

    private void listsEdited() { edits = MusicExtras.listEdits; loadLists(false); }

    @Override void resume() {
        if (edits != MusicExtras.listEdits) listsEdited();
        if (sub == SUB_RECENT && recentLoaded && SystemClock.uptimeMillis() - recentAt > 30_000) loadRecent();
    }

    @Override void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    // ------------------------------------------------------------------ small builders
    private static android.graphics.drawable.Drawable pillBg(boolean on) {
        return on ? Ui.box(0xFFFFFFFF, P.CTRL / 2f, 0, 0) : Glass.panel(P.CTRL / 2f);
    }

    private TextView pill(String s, boolean on) {
        TextView t = Ui.text(a, s, P.T_META, on ? 0xFF000000 : 0xD9FFFFFF, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
        t.setBackground(pillBg(on));
        return t;
    }

    private static void stylePill(TextView t, boolean on) {
        t.setBackground(pillBg(on));
        t.setTextColor(on ? 0xFF000000 : 0xD9FFFFFF);
    }

    private Ico round(int kind) {
        Ico v = new Ico(a, kind, P.ICON);
        v.setBackground(Glass.circle());
        v.setColor(0xFFF0F0F2);
        return v;
    }

    /** Row of sort pills (the first `on` is white), `pick` gets the index. */
    private HorizontalScrollView sortRow(String[] names, int on, java.util.function.IntConsumer pick, TextView... extras) {
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout row = new LinearLayout(a);
        row.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        final List<TextView> ps = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView p = pill(names[i], i == on);
            PhoneNowPlaying.tap(p, () -> { for (int k = 0; k < ps.size(); k++) stylePill(ps.get(k), k == idx); pick.accept(idx); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(32));
            if (i > 0) lp.leftMargin = Ui.dp(P.S1);
            row.addView(p, lp);
            ps.add(p);
        }
        for (TextView x : extras) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(32));
            lp.leftMargin = Ui.dp(P.S1);
            row.addView(x, lp);
        }
        hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
        return hs;
    }

    /**
     * Scrolls a chip row only as far as needed so the chip is fully visible with the page edge as margin, plus a peek of its
     * neighbour (so the row still reads as scrollable). A chip that is already fully visible does not move the row: no chip ends up
     * cut in half at the left edge.
     */
    static void revealChip(HorizontalScrollView hs, View chip) {
        int w = hs.getWidth(), x = hs.getScrollX(), margin = Ui.dp(P.EDGE + P.S3);
        if (w == 0) return;
        int l = chip.getLeft(), r = chip.getRight(), to = x;
        if (l - x < Ui.dp(P.EDGE)) to = l - margin;
        else if (r - x > w - Ui.dp(P.EDGE)) to = r + margin - w;
        if (l < margin) to = 0; // first chips: back to the very start, the page edge padding stays
        if (to != x) hs.smoothScrollTo(Math.max(0, to), 0);
    }

    private int dpOf(int px) { return Math.max(1, Math.round(px / density)); }

    private void showMsg(String s) {
        ((FrameLayout.LayoutParams) msg.getLayoutParams()).topMargin = headPx + Ui.dp(sub == SUB_ALBUMS || sub == SUB_LISTS || sub == SUB_VIDEOS || sub == SUB_BOOKS ? 46 : P.S4);
        msg.setText(s);
        msg.setVisibility(s == null || s.isEmpty() ? GONE : VISIBLE);
    }

    // ------------------------------------------------------------------ data
    /** Maximum age of a stored answer before the server is asked again (the stored one is shown at once either way). */
    private static long ttl(String key) {
        switch (key) {
            case "m_recent": return 30_000;
            case "m_lists": return 2 * 60_000;
            case "m_top": return 5 * 60_000;
            case "m_newvideos": return 5 * 60_000;
            default: return 10 * 60_000; // albums, artists, videos, books change rarely
        }
    }

    /** Stored answer first (instant, any age, per user), then the server in the background; apply runs on the UI thread, again only for a differing answer. */
    private void load(String key, DataCache.Fetch f, java.util.function.Consumer<List<JSONObject>> apply, Runnable fail) {
        final String k = api.key("m", key);
        io.execute(() -> api.dc().swr(k, key, ttl(key), f, new DataCache.Sink() {
            @Override public void data(String json, boolean cached) {
                List<JSONObject> l = MusicApi.parse(json);
                ui.post(() -> { if (!destroyed) apply.accept(l); });
            }

            @Override public void fail(boolean hadCache) {
                if (!hadCache) ui.post(() -> { if (!destroyed && fail != null) fail.run(); });
            }
        }));
    }

    /** "Lädt …" only if nothing is there after a moment (a stored list shows up well before): never a flash of the empty page. */
    private void lazyMsg(int forSub, java.util.function.BooleanSupplier empty) {
        ui.postDelayed(() -> { if (!destroyed && sub == forSub && empty.getAsBoolean()) showMsg("Lädt …"); }, 450);
    }

    static String pack(List<JSONObject> l) {
        try { return new JSONObject().put("Items", new JSONArray(l)).toString(); } catch (Exception e) { return "{}"; }
    }

    /** Same entry with the same name and picture: nothing to draw again. */
    static boolean same(JSONObject x, JSONObject y) {
        return x.optString("Id").equals(y.optString("Id")) && x.optString("Name").equals(y.optString("Name")) && x.optString("ImageTags").equals(y.optString("ImageTags"));
    }

    private static boolean sameIds(List<JSONObject> x, List<JSONObject> y) {
        if (x.size() != y.size()) return false;
        for (int i = 0; i < x.size(); i++) if (!same(x.get(i), y.get(i))) return false;
        return true;
    }

    private void loadRecent() {
        recentAt = SystemClock.uptimeMillis();
        load("m_recent", () -> pack(api.recentAlbums(16)), l -> { boolean same = sameIds(recent, l); recent = l; recentLoaded = true; if (!same || recentBox.getChildCount() == 0) fillRecent(); },
                () -> { offline = true; recentLoaded = true; fillRecent(); });
        loadLists(false);
        load("m_top", () -> pack(api.topAlbums(10)), l -> { boolean same = sameIds(top, l); top = l; if (!same) fillRecent(); }, null);
        Fresh.load(jf, api, l -> { if (Fresh.same(fresh, l)) return; fresh = l; fillRecent(); });
        load("m_newvideos", () -> raw("/Items?userId=" + jf.user() + "&IncludeItemTypes=MusicVideo&Recursive=true&SortBy=DateCreated&SortOrder=Descending&Limit=16&EnableUserData=false&EnableImageTypes=Primary,Thumb,Backdrop&ImageTypeLimit=1"),
                l -> { boolean same = sameIds(newVideos, l); newVideos = l; if (!same) fillRecent(); }, null);
        if (!albumsLoaded) loadAlbums(); // fallback hero when nothing was played yet
    }

    private void loadAlbums() {
        load("m_albums2", api::allAlbumsJson, l -> { boolean same = sameIds(albums, l); albums = l; albumsLoaded = true; if (same) return; if (albumGrid != null) refreshAlbums(); if (sub == SUB_RECENT) fillRecent(); },
                () -> { offline = true; albumsLoaded = true; if (albumGrid != null) refreshAlbums(); });
    }

    private void loadArtists() {
        load("m_artists", api::allArtistsJson, l -> { boolean same = sameIds(artists, l); artists = l; artistsLoaded = true; if (!same && artistGrid != null) refreshArtists(); },
                () -> { offline = true; artistsLoaded = true; if (artistGrid != null) refreshArtists(); });
    }

    private void loadLists(boolean show) {
        load("m_lists", () -> pack(withCovers(api, api.playlists(LISTS_MAX))), l -> { boolean same = sameIds(lists, l); lists = l; listsLoaded = true; if (same) return; if (listGrid != null) refreshLists(); if (sub == SUB_RECENT) fillRecent(); },
                () -> { listsLoaded = true; if (listGrid != null) refreshLists(); });
    }

    /** First tracks of a playlist, from the cache while younger than 30 min (the overview refresh then needs one request instead of 25). */
    private static List<JSONObject> head(MusicApi api, String id) throws Exception {
        String k = api.key("head", id);
        DataCache dc = api.dc();
        String s = dc.get(k);
        if (s != null && dc.fresh(k, 30 * 60_000L)) return MusicApi.parse(s);
        List<JSONObject> h = api.playlistHead(id);
        dc.put(k, pack(h));
        return h;
    }

    /** Playlists with their first covers and "A, B und mehr" written into the JSON as FfCovers / FfArtists. */
    static List<JSONObject> withCovers(MusicApi api, List<JSONObject> pl) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject p : pl) {
            try {
                List<JSONObject> head = head(api, p.optString("Id"));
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
                // running time: the playlist's own value, else the sum of its cached track page (prebuffered / opened before)
                long ticks = p.optLong("RunTimeTicks", p.optLong("CumulativeRunTimeTicks"));
                if (ticks <= 0) {
                    String page = api.dc().get(api.pageKey(PhoneAlbum.PLAYLIST, p.optString("Id")));
                    if (page != null) for (JSONObject t : MusicApi.items(new JSONObject(page).optJSONArray("t"))) ticks += t.optLong("RunTimeTicks");
                }
                if (ticks > 0) p.put("FfMs", ticks / Lyrics.MS);
            } catch (Exception ignored) {}
            out.add(p);
        }
        return out;
    }

    private void loadVideos() {
        load("m_videos", () -> raw("/Items?userId=" + jf.user() + "&IncludeItemTypes=MusicVideo&Recursive=true&SortBy=SortName&Limit=3000&Fields=DateCreated&EnableUserData=false&EnableImageTypes=Primary,Thumb,Backdrop&ImageTypeLimit=1"),
                l -> { videos = l; videosLoaded = true; offline = false; if (videoGrid != null) refreshVideos(); },
                () -> { videosLoaded = true; offline = true; if (videoGrid != null) refreshVideos(); });
    }

    /** Raw answer of a query as {"Items":[..]} text (what the cache stores). */
    private String raw(String path) throws Exception { return pack(api.list(path)); }

    private void loadBooks() {
        final String k = api.key("m", "m_books");
        io.execute(() -> api.dc().swr(k, "m_books", ttl("m_books"), () -> pack(api.books()), new DataCache.Sink() {
            @Override public void data(String json, boolean cached) {
                List<AudiobookView.Book> l = AudiobookView.toBooks(jf, MusicApi.parse(json));
                ui.post(() -> applyBooks(l, false));
            }

            @Override public void fail(boolean hadCache) {
                if (!hadCache) ui.post(() -> applyBooks(new ArrayList<AudiobookView.Book>(), true));
            }
        }));
    }

    // ------------------------------------------------------------------ sub tabs
    private void selectSub(int i) {
        if (i == sub) return;
        sub = i;
        for (int k = 0; k < pills.size(); k++) stylePill(pills.get(k), k == i);
        final TextView ap0 = pills.get(i);
        pillScroll.post(() -> revealChip(pillScroll, ap0));
        for (int k = 0; k < views.length; k++) if (views[k] != null) views[k].setVisibility(k == i ? VISIBLE : GONE);
        showMsg("");
        boolean first = views[i] == null;
        if (first) {
            views[i] = build(i);
            content.addView(views[i], 0, new FrameLayout.LayoutParams(-1, -1));
        }
        views[i].setVisibility(VISIBLE);
        amb.animate().alpha(i == SUB_RECENT ? 1f : 0f).setDuration(250).start();
        if (!first) return;
        switch (i) {
            case SUB_RECENT: loadRecent(); break;
            case SUB_ALBUMS: if (albumsLoaded) refreshAlbums(); else { lazyMsg(i, () -> !albumsLoaded); loadAlbums(); } break;
            case SUB_ARTISTS: loadArtists(); lazyMsg(i, () -> !artistsLoaded); break;
            case SUB_LISTS: if (listsLoaded) refreshLists(); else { lazyMsg(i, () -> !listsLoaded); loadLists(true); } break;
            case SUB_VIDEOS: loadVideos(); lazyMsg(i, () -> !videosLoaded); break;
            case SUB_SONGS: break; // loads itself
            case SUB_RADIO: ((RadioView) views[i]).activate(); break;
            case SUB_PODCASTS: ((PodcastView) views[i]).activate(); break;
            default: loadBooks(); lazyMsg(i, () -> !booksLoaded);
        }
    }

    private View build(int i) {
        switch (i) {
            case SUB_RECENT: {
                ScrollView sv = new ScrollView(a);
                sv.setVerticalScrollBarEnabled(false);
                sv.setOverScrollMode(OVER_SCROLL_NEVER);
                recentBox = new LinearLayout(a);
                recentBox.setOrientation(LinearLayout.VERTICAL);
                recentBox.setPadding(0, headPx, 0, P.pageEnd());
                sv.addView(recentBox, new FrameLayout.LayoutParams(-1, -2));
                return sv;
            }
            case SUB_ALBUMS:
                albumGrid = new GridPane(new String[] {"Name A–Z", "Künstler", "Jahr", "Neu"}, albumSort, k -> { albumSort = k; refreshAlbums(); }, true, false, 1f, (c, o) -> bindAlbum(c, o, false), o -> openAlbum(o));
                return albumGrid;
            case SUB_ARTISTS:
                artistGrid = new GridPane(null, 0, null, true, true, 1f, (c, o) -> bindAlbum(c, o, true), o -> a.push(new PhoneAlbum(a, PhoneAlbum.ARTIST, o)));
                return artistGrid;
            case SUB_LISTS:
                listGrid = new GridPane(LIST_SORTS, listSort, k -> { listSort = k; refreshLists(); }, false, false, 1f, this::bindList, o -> a.push(new PhoneAlbum(a, PhoneAlbum.PLAYLIST, o)), 2);
                listGrid.hold = o -> MusicExtras.playlist(a, jf, null, o, x -> listsEdited());
                listHead = new LinearLayout(a);
                listHead.setOrientation(LinearLayout.VERTICAL);
                listGrid.lv.addHeaderView(listHead, null, false);
                return listGrid;
            case SUB_VIDEOS:
                videoGrid = new GridPane(new String[] {"Name A–Z", "Neu", "Künstler"}, videoSort, k -> { videoSort = k; refreshVideos(); }, false, false, 9f / 16f, this::bindVideo, o -> playVideos(videoShown, Math.max(0, videoShown.indexOf(o))));
                LinearLayout mix = new LinearLayout(a);
                mix.setGravity(Gravity.CENTER);
                mix.setBackground(Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
                Ico mi = new Ico(a, Ico.SHUFFLE, 18);
                mi.setColor(0xFF000000);
                mix.addView(mi, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18)));
                TextView mt = Ui.text(a, "Alle zufällig abspielen", P.T_LEAD, 0xFF000000, Ui.BOLD);
                mt.setPadding(Ui.dp(P.S1), 0, 0, 0);
                mix.addView(mt);
                PhoneNowPlaying.tap(mix, () -> { List<JSONObject> l = new ArrayList<>(videoShown); Collections.shuffle(l); playVideos(l, 0); });
                LinearLayout mh = new LinearLayout(a);
                mh.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), Ui.dp(P.S2));
                mh.addView(mix, new LinearLayout.LayoutParams(-1, Ui.dp(P.CTA)));
                videoGrid.lv.addHeaderView(mh, null, false);
                return videoGrid;
            case SUB_SONGS:
                return new PhoneSongs(a, headPx);
            case SUB_RADIO:
                { RadioView rv = new RadioView(a, false, ap); rv.flowUnder(headPx); return rv; }
            case SUB_PODCASTS:
                { PodcastView pv = new PodcastView(a, false, ap); pv.flowUnder(headPx); return pv; }
            default:
                return buildBooks();
        }
    }

    /** DJ, Mix der Woche, Mix zur Tageszeit: three tiles side by side under the hero. */
    private View forYou() {
        LinearLayout row = new LinearLayout(a);
        row.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0); // the card above brings the gap
        row.setBaselineAligned(false); // different text sizes: else the DJ tile sits higher
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[] {0xFF00C2A8, 0xFF7B2FF7});
        g.setCornerRadius(Ui.dp(P.R_CARD));
        row.addView(tile("DJ", 30, g, () -> MusicExtras.dj(a)), new LinearLayout.LayoutParams(0, Ui.dp(104), 1f));
        for (int i : new int[] {PhoneAlbum.WEEK, PhoneAlbum.DAY}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(104), 1f);
            lp.leftMargin = Ui.dp(GAP);
            row.addView(tile(PhoneAlbum.MIXES[i][0], P.T_BODY, PhoneAlbum.mixTile(i, Ui.dp(P.R_CARD)), () -> a.push(new PhoneAlbum(a, PhoneAlbum.MIX, PhoneAlbum.mixItem(i)))), lp);
        }
        return row;
    }

    /** Quiz and driving mode, side by side under the tiles. */
    private View pills() {
        LinearLayout row = new LinearLayout(a);
        row.setPadding(Ui.dp(P.EDGE), Ui.dp(GAP), Ui.dp(P.EDGE), 0);
        row.addView(tile("Quiz", P.T_BODY, Ui.box(0xFF1C1C1E, P.R_CARD, 0, 0), () -> MusicExtras.quiz(a)), new LinearLayout.LayoutParams(0, Ui.dp(P.CTA), 1f));
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, Ui.dp(P.CTA), 1f);
        l.leftMargin = Ui.dp(GAP);
        row.addView(tile("Fahrmodus", P.T_BODY, Ui.box(0xFF1C1C1E, P.R_CARD, 0, 0), a::openDrive), l);
        return row;
    }

    private View tile(String label, float size, android.graphics.drawable.Drawable bg, Runnable tap) {
        TextView t = Ui.text(a, label, size, 0xFFFFFFFF, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(P.S1), 0, Ui.dp(P.S1), 0);
        t.setBackground(bg);
        PhoneNowPlaying.tap(t, tap);
        return t;
    }

    // ------------------------------------------------------------------ Zuletzt gehört
    private void fillRecent() {
        if (recentBox == null || destroyed) return;
        recentBox.removeAllViews();
        JSONObject hero = !recent.isEmpty() ? recent.get(0) : albums.isEmpty() ? null : albums.get(Math.abs(jf.deviceId.hashCode()) % albums.size());
        if (hero != null) recentBox.addView(heroCard(hero, !recent.isEmpty()), heroLp());
        boolean any = hero != null;
        if (jf.connected() && !offline) { recentBox.addView(forYou()); recentBox.addView(pills()); any = true; }
        any |= addRow("Zuletzt gehört", recent, 0);
        any |= addRow("Für dich", lists, 1);
        any |= freshRow();
        if (jf.connected() && !offline) { // Klang-Reise, right under "Für dich": the same 22 dp above and below as between two rows
            LinearLayout.LayoutParams jl = heroLp();
            jl.topMargin = Ui.dp(P.S3);
            jl.bottomMargin = 0;
            recentBox.addView(PhoneJourney.card(a), jl);
            any = true;
        }
        if (top.size() >= 3) any |= addRow("Top 10 der Woche", top, 2);
        if (jf.connected() && !offline) { // the year review: a line right under the hero, always reachable
            LinearLayout.LayoutParams yl = heroLp();
            recentBox.addView(PhoneYear.card(a, false), hero != null ? 1 : 0, yl);
            any = true;
        }
        any |= addRow("Neue Musikvideos", newVideos, 3);
        if (!any && recentLoaded && albumsLoaded) showMsg(offline ? "Keine Verbindung zum Server." : "Noch keine Musik vorhanden."); else showMsg("");
        // downloaded music: a line at the top (always when something is stored); without a connection the page opens by itself, once
        long used = Downloads.usedBytes(a);
        if (used > 0 || Downloads.queuedCount(a) > 0) {
            LinearLayout tile = new LinearLayout(a);
            tile.setGravity(Gravity.CENTER_VERTICAL);
            tile.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
            tile.setBackground(Glass.panel(P.R_PANEL));
            DlButton ic = DlButton.button(a, 20);
            ic.setColor(0xFF1ED760);
            tile.addView(ic, new LinearLayout.LayoutParams(Ui.dp(28), Ui.dp(28)));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(LinearLayout.VERTICAL);
            tx.addView(Ui.text(a, offline ? "Offline verfügbar" : "Heruntergeladen", P.T_LEAD, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
            tx.addView(Ui.text(a, DownloadLogic.size(used) + " auf diesem Gerät", P.T_META, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams txl = new LinearLayout.LayoutParams(0, -2, 1f);
            txl.leftMargin = Ui.dp(P.GAP);
            tile.addView(tx, txl);
            PhoneNowPlaying.tap(tile, () -> a.push(new PhoneDownloads(a, null)));
            LinearLayout.LayoutParams tl = heroLp();
            tl.height = Ui.dp(60);
            recentBox.addView(tile, 0, tl);
            if (offline && !any && used > 0 && !PhoneDownloads.autoShown) {
                PhoneDownloads.autoShown = true;
                ui.post(() -> { if (!destroyed) a.push(new PhoneOffline(a)); });
            }
        }
    }

    private LinearLayout.LayoutParams heroLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.leftMargin = lp.rightMargin = Ui.dp(P.EDGE);
        lp.bottomMargin = Ui.dp(P.BLOCK);
        return lp;
    }

    private View heroCard(JSONObject al, boolean resume) {
        Jf.Item it = Jf.item(al);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(P.S2), Ui.dp(P.S2), Ui.dp(P.S2), Ui.dp(P.S2));
        card.setBackground(Ui.box(0x14FFFFFF, P.R_PANEL, 0x14FFFFFF, Math.max(1, Ui.dp(1))));
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        RoundImage cv = new RoundImage(a, Ui.dp(P.R_CARD));
        Jf.Pic pic = MusicUi.pic(it, 240);
        Img.into(cv, pic);
        top.addView(cv, new LinearLayout.LayoutParams(Ui.dp(116), Ui.dp(116)));
        Img.get(a, pic.url, b -> { if (b != null && !destroyed) { accent = MusicUi.accent(b); amb.set(accent); } });
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setGravity(Gravity.CENTER_VERTICAL);
        TextView k = MusicUi.text(a, resume ? "WEITERHÖREN" : "ENTDECKEN", 11, 0xFF9A9AA2, Ui.BOLD);
        k.setLetterSpacing(.08f);
        tx.addView(k, new LinearLayout.LayoutParams(-1, -2));
        TextView t = Ui.text(a, it.name, P.T_ROW, Ui.TEXT, Ui.BOLD);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(Dim.S0);
        tx.addView(t, tl);
        tx.addView(MusicUi.text(a, it.artist == null ? "" : it.artist, 14, 0xFFD0D0D6, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, -2);
        ml.topMargin = Ui.dp(Dim.S0);
        tx.addView(MusicUi.text(a, AudioLogic.albumLine(it.year, al.optInt("ChildCount"), al.optLong("RunTimeTicks") / Lyrics.MS), 12, 0xFF9A9AA2, Ui.REGULAR), ml);
        LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
        xl.leftMargin = Ui.dp(P.GAP);
        top.addView(tx, xl);
        PhoneNowPlaying.tap(top, () -> openAlbum(al));
        card.addView(top, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout play = new LinearLayout(a);
        play.setGravity(Gravity.CENTER);
        play.setBackground(Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
        Ico pi = new Ico(a, Ico.PLAY, 16);
        pi.setColor(0xFF000000);
        play.addView(pi, new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
        TextView pt = Ui.text(a, "Abspielen", P.T_LEAD, 0xFF000000, Ui.BOLD);
        Runnable paint = () -> {
            AudioPlayer.Track c = ap.current();
            boolean same = c != null && al.optString("Id").equals(c.it.albumId);
            pi.setKind(same && ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
            pt.setText(same ? (ap.wantsPlay() ? "Pause" : "Fortsetzen") : "Abspielen");
        };
        paint.run();
        LinearLayout.LayoutParams ptl = new LinearLayout.LayoutParams(-2, -2);
        ptl.leftMargin = Ui.dp(P.S1);
        play.addView(pt, ptl);
        PhoneNowPlaying.tap(play, () -> heroPlay(al, paint));
        btns.addView(play, new LinearLayout.LayoutParams(0, Ui.dp(P.CTA), 1f));
        Ico sh = round(Ico.SHUFFLE);
        PhoneNowPlaying.tap(sh, () -> playAlbum(al, true));
        Ico plus = round(Ico.PLUS);
        PhoneNowPlaying.tap(plus, () -> queueAlbum(al, plus));
        for (View v : new View[] {sh, plus}) {
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(P.CTA), Ui.dp(P.CTA));
            rp.leftMargin = Ui.dp(P.GAP);
            btns.addView(v, rp);
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = Ui.dp(P.S2);
        card.addView(btns, bp);
        return card;
    }

    /** kind 0 albums, 1 playlists, 2 top albums (with rank), 3 music videos. Returns whether the row has cards. */
    private List<FitLogic.Release> fresh = new ArrayList<>();

    private boolean freshRow() {
        if (fresh.isEmpty() || offline) return false;
        TextView lab = Ui.text(a, "Neu von deinen Künstlern", P.T_ROW, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.leftMargin = Ui.dp(P.EDGE);
        ll.topMargin = Ui.dp(P.S3);
        recentBox.addView(lab, ll);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout row = new LinearLayout(a);
        row.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), 0);
        hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
        for (FitLogic.Release r : fresh) {
            LinearLayout card = new LinearLayout(a);
            card.setOrientation(LinearLayout.VERTICAL);
            RoundImage ri = new RoundImage(a, Ui.dp(P.R_CARD));
            if (!r.pic.isEmpty()) Img.into(ri, new Jf.Pic(r.pic, null));
            card.addView(ri, new LinearLayout.LayoutParams(Ui.dp(P.SQUARE), Ui.dp(P.SQUARE)));
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(Ui.dp(P.SQUARE), -2);
            tl.topMargin = Ui.dp(P.S1);
            card.addView(MusicUi.text(a, r.name, P.T_BODY - 1, Ui.TEXT, Ui.MEDIUM), tl);
            card.addView(MusicUi.text(a, r.artist, P.T_CAPTION, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(Ui.dp(P.SQUARE), -2));
            TextView state = MusicUi.text(a, Fresh.line(r), P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            card.addView(state, new LinearLayout.LayoutParams(Ui.dp(P.SQUARE), -2));
            PhoneNowPlaying.tap(card, () -> { if (r.mine.isEmpty()) Fresh.sample(r, ap, state); else openAlbum(Fresh.album(r)); });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
            if (row.getChildCount() > 0) cp.leftMargin = Ui.dp(GAP);
            row.addView(card, cp);
        }
        recentBox.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        return true;
    }

    private boolean addRow(String label, List<JSONObject> list, int kind) {
        if (list.isEmpty()) return false;
        TextView lab = Ui.text(a, label, P.T_ROW, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.leftMargin = Ui.dp(P.EDGE);
        ll.topMargin = Ui.dp(P.S3);
        recentBox.addView(lab, ll);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), 0);
        hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
        int n = 0;
        for (JSONObject o : list) {
            if (kind == 1 && n >= 12) break;
            Jf.Item it = Jf.item(o);
            int w = kind == 3 ? 200 : P.SQUARE, h = kind == 3 ? 113 : P.SQUARE;
            LinearLayout card = new LinearLayout(a);
            card.setOrientation(LinearLayout.VERTICAL);
            FrameLayout holder = new FrameLayout(a);
            RoundImage ri = new RoundImage(a, Ui.dp(P.R_CARD));
            holder.addView(ri, new FrameLayout.LayoutParams(-1, -1));
            String l1 = it.name, l2 = it.artist;
            if (kind == 1) {
                mosaic(ri, o, w);
                l2 = o.optString("FfArtists", "");
                if (l2.isEmpty()) { int c = o.optInt("ChildCount"); l2 = c > 0 ? c + " Titel" : ""; }
            } else if (kind == 3) {
                Img.into(ri, Jf.landscape(it, Ui.dp(w)));
                String ar = it.artist == null ? "" : it.artist;
                l1 = ar.isEmpty() || it.name.contains(" - ") ? it.name : ar + " - " + it.name;
                l2 = ar + (it.year > 0 ? (ar.isEmpty() ? "" : " · ") + it.year : "");
            } else Img.into(ri, MusicUi.pic(it, h));
            if (kind == 2) {
                TextView rank = Ui.text(a, String.valueOf(n + 1), P.T_META, 0xFFFFFFFF, Ui.BOLD);
                rank.setGravity(Gravity.CENTER);
                rank.setBackground(Ui.box(0xCC000000, P.R_CARD, 0, 0));
                holder.addView(rank, new FrameLayout.LayoutParams(Ui.dp(24), Ui.dp(20), Gravity.TOP | Gravity.START));
                ((FrameLayout.LayoutParams) rank.getLayoutParams()).setMargins(Ui.dp(P.S1), Ui.dp(P.S1), 0, 0);
            }
            if (kind != 3) { // small play button on the cover: starts the album / playlist without opening it
                Ico pp = new Ico(a, Ico.PLAY, 14);
                pp.setColor(0xFFFFFFFF);
                pp.setPadding(Ui.dp(P.S1), Ui.dp(P.S1), Ui.dp(P.S1), Ui.dp(P.S1));
                pp.setBackground(Ui.oval(0xB3000000, 0, 0));
                final int pk = kind == 1 ? PhoneAlbum.PLAYLIST : PhoneAlbum.ALBUM;
                PhoneNowPlaying.tap(pp, () -> playItem(o, pk, false));
                FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(Ui.dp(34), Ui.dp(34), Gravity.BOTTOM | Gravity.END);
                pl.setMargins(0, 0, Ui.dp(P.S1), Ui.dp(P.S1));
                holder.addView(pp, pl);
            }
            card.addView(holder, new LinearLayout.LayoutParams(Ui.dp(w), Ui.dp(h)));
            TextView t1 = MusicUi.text(a, l1, P.T_BODY - 1, Ui.TEXT, Ui.MEDIUM);
            LinearLayout.LayoutParams t1l = new LinearLayout.LayoutParams(Ui.dp(w), -2);
            t1l.topMargin = Ui.dp(P.S1);
            card.addView(t1, t1l);
            if (l2 != null && !l2.isEmpty()) card.addView(MusicUi.text(a, l2, P.T_CAPTION, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(Ui.dp(w), -2));
            final int fk = kind;
            PhoneNowPlaying.tap(card, () -> { if (fk == 1) a.push(new PhoneAlbum(a, PhoneAlbum.PLAYLIST, o)); else if (fk == 3) playVideos(newVideos, Math.max(0, newVideos.indexOf(o))); else openAlbum(o); });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
            if (row.getChildCount() > 0) cp.leftMargin = Ui.dp(GAP);
            row.addView(card, cp);
            n++;
        }
        recentBox.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        return true;
    }

    // ------------------------------------------------------------------ actions
    void openAlbum(JSONObject al) { a.push(new PhoneAlbum(a, PhoneAlbum.ALBUM, al)); }

    private void playAlbum(JSONObject al, boolean shuffle) { playItem(al, PhoneAlbum.ALBUM, shuffle); }

    /** Plays an album or playlist without opening it; tracks from the page cache when there, else from the server. */
    private boolean itemBusy;

    private void playItem(JSONObject al, int kind, boolean shuffle) {
        if (itemBusy) return; // double tap (PH-51)
        itemBusy = true;
        final String id = al.optString("Id");
        markSeen(jf, id); // "Zuletzt verwendet" in the Bibliothek
        io.execute(() -> {
            try {
                String cached = api.dc().get(api.pageKey(kind, id));
                List<JSONObject> t = cached != null ? MusicApi.items(new JSONObject(cached).optJSONArray("t")) : kind == PhoneAlbum.PLAYLIST ? api.playlistTracks(id) : api.albumTracks(id);
                List<AudioPlayer.Track> l = new ArrayList<>();
                for (JSONObject o : t) l.add(AudioPlayer.Track.of(o));
                ui.post(() -> { itemBusy = false; if (!l.isEmpty()) ap.playList(l, shuffle ? -1 : 0, shuffle); });
            } catch (Exception ignored) { ui.post(() -> { itemBusy = false; PhoneTrackMenu.say(a, "Konnte nicht geladen werden"); }); }
        });
    }

    /** Hero button: the album is already in the queue (also the restored one) = play/pause there, else start it. */
    private void heroPlay(JSONObject al, Runnable paint) {
        AudioPlayer.Track c = ap.current();
        if (c != null && al.optString("Id").equals(c.it.albumId)) { ap.toggle(); paint.run(); }
        else { playAlbum(al, false); }
    }

    private void queueAlbum(JSONObject al, Ico plus) {
        final String id = al.optString("Id");
        io.execute(() -> {
            try {
                List<AudioPlayer.Track> l = new ArrayList<>();
                for (JSONObject o : api.albumTracks(id)) l.add(AudioPlayer.Track.of(o));
                ui.post(() -> {
                    ap.addAll(l);
                    plus.setKind(Ico.CHECK);
                    ui.postDelayed(() -> plus.setKind(Ico.PLUS), 1800);
                });
            } catch (Exception ignored) { ui.post(() -> PhoneTrackMenu.say(a, "Konnte nicht geladen werden")); }
        });
    }

    // ------------------------------------------------------------------ grids
    private interface Bind { void bind(Cell c, JSONObject o); }
    private interface Open { void open(JSONObject o); }

    /** One card of a grid: picture (or initials) and two caption lines. */
    private final class Cell extends LinearLayout {
        final FrameLayout holder;
        final RoundImage img;
        final TextView ini, t1, t2;
        JSONObject item;

        Cell(int wPx, float aspect, boolean round) {
            super(a);
            setOrientation(VERTICAL);
            if (round) setGravity(Gravity.CENTER_HORIZONTAL);
            holder = new FrameLayout(a);
            img = new RoundImage(a, round ? wPx / 2f : Ui.dp(aspect < 1f ? 10 : P.R_CARD));
            holder.addView(img, new FrameLayout.LayoutParams(-1, -1));
            ini = Ui.text(a, "", P.T_PAGE, Ui.INK3, Ui.BOLD);
            ini.setGravity(Gravity.CENTER);
            ini.setVisibility(GONE);
            holder.addView(ini, new FrameLayout.LayoutParams(-1, -1));
            addView(holder, new LayoutParams(wPx, Math.round(wPx * aspect)));
            t1 = MusicUi.text(a, "", P.T_META, Ui.TEXT, Ui.MEDIUM);
            t2 = MusicUi.text(a, "", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            if (round) { t1.setGravity(Gravity.CENTER); t2.setGravity(Gravity.CENTER); }
            LayoutParams l1 = new LayoutParams(wPx, -2);
            l1.topMargin = Ui.dp(P.S1);
            addView(t1, l1);
            addView(t2, new LayoutParams(wPx, -2));
            holder.setBackground(round ? Ui.oval(Ui.TILE, 0, 0) : Ui.box(Ui.TILE, aspect < 1f ? 10 : P.R_CARD, 0, 0));
        }

        /** Picture of a music item, or its initials when it has none. */
        void pic(Jf.Item it, int sizeDp) {
            if (it.primaryTag == null && it.albumTag == null) {
                img.setTag(null);
                img.set(null, false);
                ini.setText(MusicUi.initials(it.name));
                ini.setVisibility(VISIBLE);
            } else {
                ini.setVisibility(GONE);
                Img.into(img, MusicUi.pic(it, sizeDp));
            }
        }
    }

    /** A grid page: optional sort pills on top, ListView with one row per line of cards, optional A-Z strip at the right edge. */
    private final class GridPane extends LinearLayout {
        final ListView lv;
        final int cols, cardPx, gapPx;
        final float aspect;
        final boolean round;
        final Bind binder;
        final Open opener;
        Open hold; // long press on a card
        AzStrip az;
        List<JSONObject> items = new ArrayList<>();
        char[] letters = new char[0];
        int[] firstIdx = new int[27];
        final GridAdapter adapter = new GridAdapter();

        GridPane(String[] sorts, int sortOn, java.util.function.IntConsumer onSort, boolean strip, boolean round, float aspect, Bind binder, Open opener) {
            this(sorts, sortOn, onSort, strip, round, aspect, binder, opener, 0);
        }

        /** fixCols > 0: exactly that many columns (bigger, calmer cards). */
        GridPane(String[] sorts, int sortOn, java.util.function.IntConsumer onSort, boolean strip, boolean round, float aspect, Bind binder, Open opener, int fixCols) {
            super(a);
            setOrientation(VERTICAL);
            this.round = round;
            this.aspect = aspect;
            this.binder = binder;
            this.opener = opener;
            int stripDp = strip ? 30 : P.EDGE;
            float target = aspect < 1f ? 160 : 128;
            int availDp = screenDp - P.EDGE - stripDp;
            cols = fixCols > 0 ? fixCols : Math.max(2, Math.round((availDp + GAP) / (target + GAP)));
            gapPx = Ui.dp(GAP);
            cardPx = (Ui.dp(availDp) - gapPx * (cols - 1)) / cols;
            lv = new ListView(a);
            lv.setDivider(null);
            lv.setSelector(new android.graphics.drawable.ColorDrawable(0));
            lv.setVerticalScrollBarEnabled(false);
            lv.setOverScrollMode(OVER_SCROLL_NEVER);
            lv.setClipToPadding(false);
            lv.setCacheColorHint(0);
            lv.setPadding(0, headPx, 0, P.pageEnd());
            if (sorts != null) { // scrolls with the list, so it flows under the header too
                LinearLayout sw = new LinearLayout(a);
                sw.setPadding(0, 0, 0, Ui.dp(P.S1));
                sw.addView(sortRow(sorts, sortOn, onSort), new LinearLayout.LayoutParams(-1, Ui.dp(32)));
                lv.addHeaderView(sw, null, false);
            }
            lv.setAdapter(adapter);
            FrameLayout box = new FrameLayout(a);
            box.addView(lv, new FrameLayout.LayoutParams(-1, -1));
            if (strip) {
                az = new AzStrip(a);
                FrameLayout.LayoutParams zl = new FrameLayout.LayoutParams(Ui.dp(26), -1, Gravity.END);
                zl.rightMargin = Ui.dp(P.GAP); // clear of the system back-gesture edge (PH-50)
                zl.bottomMargin = P.bottom + Ui.dp(P.BAR_SIDE + P.BAR_H + P.MINI_GAP + P.MINI_H + 4);
                zl.topMargin = headPx;
                box.addView(az, zl);
                az.onPick = i -> lv.setSelectionFromTop(lv.getHeaderViewsCount() + Math.max(0, firstIdx[i]) / cols, 0);
                lv.setOnScrollListener(new AbsListView.OnScrollListener() {
                    @Override public void onScrollStateChanged(AbsListView v, int s) {}
                    @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                        int idx = Math.max(0, first - lv.getHeaderViewsCount()) * cols;
                        if (az != null && idx >= 0 && idx < letters.length) az.mark(letters[idx]);
                    }
                });
            }
            addView(box, new LinearLayout.LayoutParams(-1, 0, 1f));
        }

        /** keyField != null: the strip follows that name field (items must be sorted by it). */
        void set(List<JSONObject> l, String keyField) {
            items = l;
            letters = new char[l.size()];
            java.util.Arrays.fill(firstIdx, -1);
            for (int i = 0; keyField != null && i < l.size(); i++) {
                char ch = AudioLogic.letter(l.get(i).optString(keyField));
                letters[i] = ch;
                int li = ch == '#' ? 26 : ch - 'A';
                if (firstIdx[li] < 0) firstIdx[li] = i;
            }
            if (az != null) {
                az.setVisibility(keyField == null || l.isEmpty() ? GONE : VISIBLE);
                az.set(firstIdx);
                if (!l.isEmpty() && keyField != null) az.mark(letters[0]);
            }
            adapter.notifyDataSetChanged();
        }

        private final class GridAdapter extends BaseAdapter {
            @Override public int getCount() { return (items.size() + cols - 1) / cols; }
            @Override public Object getItem(int i) { return null; }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int row, View v, ViewGroup parent) {
                LinearLayout r;
                if (v instanceof LinearLayout) r = (LinearLayout) v;
                else {
                    r = new LinearLayout(a);
                    r.setOrientation(HORIZONTAL);
                    r.setPadding(Ui.dp(P.EDGE), 0, 0, Ui.dp(P.S2));
                    r.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
                    for (int c = 0; c < cols; c++) {
                        final Cell cell = new Cell(cardPx, aspect, round);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardPx, -2);
                        if (c > 0) lp.leftMargin = gapPx;
                        r.addView(cell, lp);
                        PhoneNowPlaying.tap(cell, () -> { if (cell.item != null) opener.open(cell.item); });
                        if (hold != null) cell.setOnLongClickListener(x -> { if (cell.item != null) hold.open(cell.item); return true; });
                    }
                }
                for (int c = 0; c < cols; c++) {
                    Cell cell = (Cell) r.getChildAt(c);
                    int i = row * cols + c;
                    if (i >= items.size()) { cell.setVisibility(INVISIBLE); cell.item = null; continue; }
                    cell.setVisibility(VISIBLE);
                    cell.item = items.get(i);
                    binder.bind(cell, cell.item);
                }
                return r;
            }
        }
    }

    /** A-Z strip: touch or drag scrubs through the letters that exist; the list jumps there. */
    private static final class AzStrip extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean[] has = new boolean[27];
        private int on = -1;
        java.util.function.IntConsumer onPick;

        AzStrip(android.content.Context c) {
            super(c);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(Ui.dp(10));
            p.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            bg.setColor(0x33FFFFFF);
        }

        void set(int[] first) { for (int i = 0; i < 27; i++) has[i] = first[i] >= 0; invalidate(); }
        void mark(char c) { int i = c == '#' ? 26 : c - 'A'; if (i != on) { on = i; invalidate(); } }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                int i = Math.max(0, Math.min(26, (int) (e.getY() / getHeight() * 27)));
                int k = i;
                while (k < 27 && !has[k]) k++;      // the next letter that exists, else the one before
                if (k >= 27) { k = i; while (k > 0 && !has[k]) k--; }
                if (has[k]) { on = k; invalidate(); if (onPick != null) onPick.accept(k); }
            }
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), step = h / 27f;
            for (int i = 0; i < 27; i++) {
                float cy = step * (i + .5f);
                if (i == on) c.drawRoundRect(getWidth() / 2f - Ui.dp(11), cy - step * .5f, getWidth() / 2f + Ui.dp(11), cy + step * .5f, Ui.dp(8), Ui.dp(8), bg);
                p.setColor(i == on ? 0xFFFFFFFF : has[i] ? 0x99FFFFFF : 0x40FFFFFF);
                c.drawText(i == 26 ? "#" : String.valueOf((char) ('A' + i)), getWidth() / 2f, cy + Ui.dp(3.5f), p);
            }
        }
    }

    // ---- albums / artists / playlists / videos
    private void bindAlbum(Cell c, JSONObject o, boolean artist) {
        Jf.Item it = Jf.item(o);
        c.t1.setText(it.name);
        if (artist) c.t2.setText("");
        else c.t2.setText(albumSort == 2 && it.year > 0 ? it.artist + " · " + it.year : it.artist == null ? "" : it.artist);
        c.pic(it, dpOf(c.holder.getLayoutParams().width));
    }

    private void bindList(Cell c, JSONObject pl) {
        c.t1.setText(pl.optString("Name"));
        c.t2.setText(plLine(pl));
        c.ini.setVisibility(GONE);
        mosaic(c.img, pl, dpOf(c.holder.getLayoutParams().width));
    }

    private void bindVideo(Cell c, JSONObject o) {
        Jf.Item it = Jf.item(o);
        String ar = it.artist == null ? "" : it.artist;
        c.t1.setText(ar.isEmpty() || it.name.contains(" - ") ? it.name : ar + " - " + it.name);
        c.t2.setText(ar + (it.year > 0 ? (ar.isEmpty() ? "" : " · ") + it.year : ""));
        c.ini.setVisibility(GONE);
        Img.into(c.img, Jf.landscape(it, c.holder.getLayoutParams().width));
    }

    private void refreshAlbums() {
        if (albumGrid == null) return;
        List<JSONObject> list = new ArrayList<>(albums);
        Collections.sort(list, (x, y) -> {
            if (albumSort == 1) { int c = x.optString("AlbumArtist").compareToIgnoreCase(y.optString("AlbumArtist")); if (c != 0) return c; }
            else if (albumSort == 2) { int c = y.optInt("ProductionYear") - x.optInt("ProductionYear"); if (c != 0) return c; }
            else if (albumSort == 3) { int c = y.optString("DateCreated").compareTo(x.optString("DateCreated")); if (c != 0) return c; }
            return x.optString("Name").compareToIgnoreCase(y.optString("Name"));
        });
        albumGrid.set(list, albumSort >= 2 ? null : albumSort == 1 ? "AlbumArtist" : "Name");
        if (sub == SUB_ALBUMS) showMsg(list.isEmpty() ? (!albumsLoaded ? "Lädt …" : offline ? "Keine Verbindung zum Server." : "Keine Alben gefunden.") : "");
    }

    private void refreshArtists() {
        if (artistGrid == null) return;
        artistGrid.set(artists, "Name");
        if (sub == SUB_ARTISTS) showMsg(artists.isEmpty() ? (!artistsLoaded ? "Lädt …" : offline ? "Keine Verbindung zum Server." : "Keine Künstler gefunden.") : "");
    }

    private void refreshLists() {
        if (listGrid == null) return;
        List<JSONObject> sorted = new ArrayList<>(lists);
        Collections.sort(sorted, (x, y) -> {
            if (listSort == 0) { int c = Long.compare(recency(y), recency(x)); if (c != 0) return c; }
            else if (listSort == 2) { int c = y.optInt("ChildCount") - x.optInt("ChildCount"); if (c != 0) return c; }
            return x.optString("Name").compareToIgnoreCase(y.optString("Name"));
        });
        listGrid.set(sorted, null);
        fillListHead();
        if (sub == SUB_LISTS) showMsg(lists.isEmpty() ? (!listsLoaded ? "Lädt …" : offline ? "Keine Verbindung zum Server." : "Keine Playlists vorhanden.") : "");
    }

    // ---- Playlists tab: sort chips, the automatic lists, then all lists in two columns
    static final int LISTS_MAX = 100;
    private static final String[] LIST_SORTS = {"Zuletzt", "A–Z", "Anzahl Titel"};
    private int listSort;
    private LinearLayout listHead;

    /** Opened on this phone (PhoneAlbum stamps it) or played as a whole according to the server, else 0. */
    static long played(Jf jf, JSONObject pl) {
        JSONObject ud = pl.optJSONObject("UserData");
        long server = ud == null ? 0 : MusicApi.date(ud.optString("LastPlayedDate"));
        return Math.max(server, jf.prefs.getLong(SEEN + pl.optString("Id"), 0));
    }

    /** "Zuletzt" order: last played, then the newest created. */
    static long recency(Jf jf, JSONObject pl) {
        long p = played(jf, pl);
        return p > 0 ? p : MusicApi.date(pl.optString("DateCreated")) / 1000; // created ranks below anything played
    }

    private long recency(JSONObject pl) { return recency(jf, pl); }

    private static final String SEEN = "plseen_";

    static void markSeen(Jf jf, String id) { if (id != null) jf.prefs.edit().putLong(SEEN + id, System.currentTimeMillis()).apply(); }

    /** "24 Titel · 1 Std. 32 Min." (parts that are unknown are left out). */
    static String plLine(JSONObject pl) {
        int n = pl.optInt("ChildCount");
        long min = pl.optLong("FfMs") / 60_000;
        StringBuilder b = new StringBuilder();
        if (n > 0) b.append(n).append(" Titel");
        if (min > 0) b.append(b.length() > 0 ? " · " : "").append(min >= 60 ? (min / 60) + " Std." + (min % 60 > 0 ? " " + (min % 60) + " Min." : "") : min + " Min.");
        return b.toString();
    }

    private void fillListHead() {
        if (listHead == null) return;
        listHead.removeAllViews();
        fillAuto();
    }

    /** Automatic playlists (rules kept on the phone): a row of tiles, the last one makes a new one. */
    private void fillAuto() {
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout r = new LinearLayout(a);
        r.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S1), Ui.dp(P.EDGE), Ui.dp(P.S3));
        hs.addView(r, new FrameLayout.LayoutParams(-2, -2));
        for (TasteLogic.Rule rule : Taste.rules(jf)) {
            JSONObject o = Taste.ruleItem(rule);
            View t = tile(rule.name, P.T_BODY, PhoneAlbum.mixTile(o.optInt("Mix"), Ui.dp(P.R_CARD)), () -> a.push(new PhoneAlbum(a, PhoneAlbum.MIX, o)));
            t.setOnLongClickListener(v -> { MusicExtras.ruleMenu(a, jf, null, rule.id, null, this::fillListHead); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(P.SQUARE), Ui.dp(72));
            lp.rightMargin = Ui.dp(GAP);
            r.addView(t, lp);
        }
        r.addView(tile("+ Auto-Playlist", P.T_META, Glass.panel(Ui.dp(P.R_CARD)), () -> MusicExtras.newRule(a, jf, null, this::fillListHead)),
                new LinearLayout.LayoutParams(Ui.dp(P.SQUARE), Ui.dp(72)));
        listHead.addView(hs, new LinearLayout.LayoutParams(-1, -2));
    }

    private List<JSONObject> videoShown = new ArrayList<>(); // as sorted on the page: a tapped video goes on with the one after it
    private void playVideos(List<JSONObject> l, int at) {
        List<Jf.Item> q = new ArrayList<>();
        for (JSONObject o : l) q.add(Jf.item(o));
        PlayerActivity.playQueue(a, q, at);
    }

    private void refreshVideos() {
        if (videoGrid == null) return;
        List<JSONObject> list = new ArrayList<>(videos);
        Collections.sort(list, (x, y) -> {
            if (videoSort == 1) { int c = y.optString("DateCreated").compareTo(x.optString("DateCreated")); if (c != 0) return c; }
            else if (videoSort == 2) {
                JSONArray ax = x.optJSONArray("Artists"), ay = y.optJSONArray("Artists");
                int c = (ax != null && ax.length() > 0 ? ax.optString(0) : "").compareToIgnoreCase(ay != null && ay.length() > 0 ? ay.optString(0) : "");
                if (c != 0) return c;
            }
            return x.optString("Name").compareToIgnoreCase(y.optString("Name"));
        });
        videoShown = list;
        videoGrid.set(list, null);
        if (sub == SUB_VIDEOS) showMsg(list.isEmpty() ? (!videosLoaded ? "Lädt …" : offline ? "Keine Verbindung zum Server." : "Keine Musikvideos gefunden.") : "");
    }

    private void mosaic(RoundImage into, JSONObject pl, int sizeDp) { PhoneCommon.mosaic(a, into, pl, sizeDp); }

    // ------------------------------------------------------------------ audiobooks
    private View buildBooks() {
        final TextView started = pill("Angefangen", false);
        LinearLayout sw = new LinearLayout(a);
        sw.setPadding(0, 0, 0, Ui.dp(P.S1));
        sw.addView(sortRow(AudiobookView.SORTS, bookSort, k -> { bookSort = k; rebuildBooks(); }, started), new LinearLayout.LayoutParams(-1, Ui.dp(32)));
        PhoneNowPlaying.tap(started, () -> { onlyStarted = !onlyStarted; stylePill(started, onlyStarted); rebuildBooks(); });
        bookList = new ListView(a);
        bookList.setDivider(null);
        bookList.setSelector(new android.graphics.drawable.ColorDrawable(0));
        bookList.setVerticalScrollBarEnabled(false);
        bookList.setOverScrollMode(OVER_SCROLL_NEVER);
        bookList.setClipToPadding(false);
        bookList.setCacheColorHint(0);
        bookList.setPadding(0, headPx, 0, P.pageEnd());
        bookList.addHeaderView(sw, null, false);
        bookAdapter = new BookAdapter();
        bookList.setAdapter(bookAdapter);
        return bookList;
    }

    private void applyBooks(List<AudiobookView.Book> l, boolean fail) {
        if (destroyed) return;
        booksLoaded = true;
        offline = fail;
        allBooks = l;
        rebuildBooks();
    }

    private void rebuildBooks() {
        List<AudiobookView.Book> l = new ArrayList<>();
        for (AudiobookView.Book b : allBooks) if (!onlyStarted || (b.started() && !b.finished())) l.add(b);
        switch (bookSort) {
            case 1: Collections.sort(l, (x, y) -> x.title.compareToIgnoreCase(y.title)); break;
            case 2: Collections.sort(l, (x, y) -> { int c = x.author.compareToIgnoreCase(y.author); return c != 0 ? c : x.title.compareToIgnoreCase(y.title); }); break;
            case 3: Collections.sort(l, (x, y) -> y.raw.optString("DateCreated").compareTo(x.raw.optString("DateCreated"))); break;
            default: Collections.sort(l, (x, y) -> { int c = Long.compare(y.lastTs, x.lastTs); return c != 0 ? c : x.title.compareToIgnoreCase(y.title); });
        }
        shownBooks = l;
        if (bookAdapter != null) bookAdapter.notifyDataSetChanged();
        if (sub == SUB_BOOKS) showMsg(l.isEmpty() ? (!booksLoaded ? "Lädt …" : offline ? "Keine Verbindung zum Server." : onlyStarted ? "Kein angefangenes Hörbuch." : "Keine Hörbücher gefunden.") : "");
    }

    private final class BookAdapter extends BaseAdapter {
        @Override public int getCount() { return shownBooks.size(); }
        @Override public Object getItem(int i) { return shownBooks.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            FrameLayout w = v instanceof FrameLayout ? (FrameLayout) v : new FrameLayout(a);
            w.removeAllViews();
            w.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), Ui.dp(P.S1));
            w.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            w.addView(bookRow(shownBooks.get(i)), new FrameLayout.LayoutParams(-1, -2));
            return w;
        }
    }

    private View bookRow(AudiobookView.Book b) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(Ui.dp(P.GAP), Ui.dp(P.S1), Ui.dp(P.GAP), Ui.dp(P.S1));
        r.setBackground(Ui.box(0x0AFFFFFF, P.R_PANEL, 0x12FFFFFF, Math.max(1, Ui.dp(1))));
        Jf.Item it = Jf.item(b.raw);
        RoundImage c = new RoundImage(a, Ui.dp(P.R_SMALL));
        Img.into(c, Jf.poster(it, Ui.dp(200)));
        r.addView(c, new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(96)));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(a, b.title, P.T_LEAD, Ui.TEXT, Ui.BOLD);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        tx.addView(t, new LinearLayout.LayoutParams(-1, -2));
        String who = b.narrator != null ? "Gelesen von " + b.narrator : b.author;
        if (!who.isEmpty()) tx.addView(MusicUi.text(a, who, P.T_META, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        List<String> parts = new ArrayList<>();
        if (b.chapters > 1) parts.add(b.started() && !b.finished() ? "Kapitel " + (b.chapterNow + 1) + " von " + b.chapters : b.chapters + " Kapitel");
        if (b.totalMs > 0) parts.add(b.finished() ? "Gehört" : AudioLogic.left(b.totalMs - b.overallMs));
        if (!parts.isEmpty()) {
            LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-1, -2);
            kl.topMargin = Ui.dp(Dim.S0);
            tx.addView(MusicUi.text(a, TextUtils.join(" · ", parts), P.T_META, 0xFFD0D0D6, Ui.REGULAR), kl);
        }
        if (b.started() && b.totalMs > 0) {
            MusicUi.Bar bar = new MusicUi.Bar(a);
            bar.set(b.frac());
            bar.color(0xFFFFFFFF);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Ui.dp(3));
            bl.topMargin = Ui.dp(P.S1);
            tx.addView(bar, bl);
        }
        String go = b.finished() ? "Erneut hören" : b.started() ? "Fortsetzen bei " + AudioLogic.clock(b.overallMs) : "Anhören";
        TextView g = Ui.text(a, go, P.T_META, Ui.TEXT, Ui.BOLD);
        g.setPadding(Ui.dp(P.GAP), Ui.dp(P.S1), Ui.dp(P.GAP), Ui.dp(P.S1));
        g.setBackground(Ui.box(0x1FFFFFFF, 16, 0, 0));
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-2, -2);
        gl.topMargin = Ui.dp(P.GAP);
        tx.addView(g, gl);
        LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
        xl.leftMargin = Ui.dp(P.GAP);
        r.addView(tx, xl);
        PhoneNowPlaying.tap(r, () -> playBook(b, r));
        return r;
    }

    /** Starts (or resumes) the book; a finished book starts again from the beginning. */
    private boolean bookBusy;

    private void playBook(AudiobookView.Book b, View row) {
        if (bookBusy) return; // a second tap while the first one still loads must not start the book twice
        // The list was read at page load: the saved record is newer (the player writes it while the book runs).
        AudioLogic.BookPos bp = AudioLogic.BookPos.parse(jf.prefs.getString("bk_" + b.id, null));
        final boolean again = bp != null ? bp.finished(b.totalMs) : b.finished();
        AudioPlayer.Track cur = ap.current();
        if (!again && cur != null && b.id.equals(cur.bookId)) { ap.play(); a.openNowPlaying(); return; } // already loaded: just go on (in the book player)
        final int bi = bp != null ? bp.idx : b.index;
        final long bpos = bp != null ? bp.pos : b.posMs;
        bookBusy = true;
        row.setAlpha(.5f);
        final Runnable done = () -> { bookBusy = false; row.setAlpha(1f); };
        io.execute(() -> {
            try {
                List<AudioPlayer.Track> parts = new ArrayList<>();
                if (b.multi) {
                    long off = 0;
                    List<JSONObject> files = api.bookFiles(b.id);
                    for (int i = 0; i < files.size(); i++) {
                        AudioPlayer.Track t = AudioPlayer.Track.of(files.get(i));
                        t.bookId = b.id;
                        t.bookIndex = i;
                        t.bookOffsetMs = off;
                        off += t.runMs;
                        parts.add(t);
                    }
                    for (AudioPlayer.Track t : parts) t.bookTotalMs = off;
                } else {
                    AudioPlayer.Track t = AudioPlayer.Track.of(api.detail(b.id)); // the list is lean: media source and chapters come now
                    t.bookId = b.id;
                    t.bookTotalMs = t.runMs;
                    parts.add(t);
                }
                if (parts.isEmpty()) { ui.post(() -> { done.run(); PhoneTrackMenu.say(a, "Dieses Hörbuch enthält keine Dateien."); }); return; }
                int idx = again ? 0 : Math.max(0, Math.min(bi, parts.size() - 1));
                long pos = again ? 0 : bpos;
                ui.post(() -> { done.run(); if (!destroyed) { ap.playList(parts, idx, false, pos); a.openNowPlaying(); } }); // opens the book player
            } catch (Exception e) {
                ui.post(() -> { done.run(); PhoneTrackMenu.say(a, "Das Hörbuch konnte nicht geladen werden."); });
            }
        });
    }

    private void note(String s) {
        showMsg(s);
        ui.postDelayed(() -> { if (sub == SUB_BOOKS && !shownBooks.isEmpty()) showMsg(""); }, 3000);
    }
}
