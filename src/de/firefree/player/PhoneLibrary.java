package de.firefree.player;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * "Bibliothek" tab of the phone, like Spotify's "Your Library": chip "Alle" (default: playlists, albums and artists in one list, the last
 * used first) and optional filters (Playlists, Alben, Künstler; Filme and Serien = the Merkliste; Mediatheken; Mixe), a sort switch,
 * a local filter field, "+" for a new playlist, pinned on top Lieblingssongs and Heruntergeladen. Music lists come from the same cache
 * as the Musik tab (stored answer first, so chip switches are instant and offline works). A tap opens the page, a long press a menu,
 * a swipe to the right queues.
 */
final class PhoneLibrary extends Screen {
    private static final String[] FILTERS = {"Alle", "Playlists", "Alben", "Künstler", "Lieblingsfilme", "Lieblingsserien", "Mediatheken", "Mixe"};
    private static final int F_ALL = 0, F_LISTS = 1, F_ALBUMS = 2, F_ARTISTS = 3, F_MOVIES = 4, F_SERIES = 5, F_VIEWS = 6, F_MIX = 7;
    private static final String KIND = "FfKind";
    private final PhoneActivity a;
    private final MusicApi api;
    private final AudioPlayer ap;
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-lib-net"); t.setDaemon(true); return t; });
    private final List<JSONObject> items = new ArrayList<>();
    private final Map<Integer, List<JSONObject>> src = new HashMap<>(); // music lists by kind (PhoneAlbum.PLAYLIST / ALBUM / ARTIST)
    private final Set<Integer> bad = new HashSet<>();                    // kinds whose request failed without a stored answer
    private List<JSONObject> video = new ArrayList<>();                  // Filme / Serien / Mediatheken
    private boolean videoFailed, videoLoaded;
    private final List<TextView> chips = new ArrayList<>();
    private final List<Integer> pins = new ArrayList<>();                // 0 = Lieblingssongs, 1 = Heruntergeladen
    private final TextView sortBtn, msg;
    private final EditText fld;
    private final ListView list;
    private final Adapter adapter = new Adapter();
    private int filter, gen;
    private boolean byName, failed, destroyed;
    private String query = "";

    PhoneLibrary(PhoneActivity a) {
        super(a);
        this.a = a;
        api = new MusicApi(a.jf);
        ap = AudioPlayer.get(a, a.jf);
        setBackgroundColor(Ui.BG);
        byName = a.jf.prefs.getBoolean("lib_byname", false); // the chip is not remembered: the Bibliothek always starts at "Alle"

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        LayoutParams cl = new LayoutParams(-1, -1);
        cl.topMargin = P.top + Ui.dp(P.TOP_GAP);
        addView(col, cl);

        // ---- header: title, filter, new playlist
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        head.addView(Ui.text(a, "Bibliothek", P.T_PAGE, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams hol = new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL));
        hol.rightMargin = Ui.dp(P.S1);
        if (a.getResources().getConfiguration().screenWidthDp >= 340) head.addView(HomeUi.door(a), hol);
        View av = PhoneSettings.avatar(a, a.jf, P.CTRL); // profile + settings, like the other tabs
        PhoneRows.tap(av, a::openSettings, null);
        LinearLayout.LayoutParams avl = new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL));
        avl.rightMargin = Ui.dp(P.S1);
        head.addView(av, avl);
        View find = PhoneRows.roundButton(a, IconView.SEARCH, 0);
        find.setContentDescription("In der Bibliothek filtern");
        PhoneRows.tap(find, this::toggleFilterField, null);
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL));
        fl.rightMargin = Ui.dp(P.S1);
        head.addView(find, fl);
        FrameLayout plus = new FrameLayout(a);
        PhoneNowIcon pi = new PhoneNowIcon(a, PhoneNowIcon.PLUS, 20);
        pi.setColor(0xFFF0F0F2);
        plus.addView(pi, new FrameLayout.LayoutParams(-1, -1));
        plus.setBackground(Glass.circle());
        plus.setContentDescription("Neue Playlist");
        PhoneRows.tap(plus, () -> PhoneTrackMenu.newPlaylist(a, new ArrayList<>(), () -> setFilter(F_LISTS)), null);
        head.addView(plus, new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL)));
        col.addView(head, new LinearLayout.LayoutParams(-1, Ui.dp(P.CTA)));

        // ---- local filter field (hidden until the magnifier is tapped)
        fld = new EditText(a);
        fld.setSingleLine(true);
        fld.setHint("In der Bibliothek filtern");
        fld.setHintTextColor(Ui.INK3);
        fld.setTextColor(Ui.TEXT);
        fld.setTextSize(P.T_BODY);
        fld.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
        fld.setBackground(Glass.panel(P.CTRL / 2f));
        fld.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        fld.setVisibility(GONE);
        fld.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int af) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { query = e.toString().trim().toLowerCase(Locale.ROOT); rebuild(true); }
        });
        LinearLayout.LayoutParams fdl = new LinearLayout.LayoutParams(-1, Ui.dp(P.CTRL));
        fdl.leftMargin = fdl.rightMargin = Ui.dp(P.EDGE);
        fdl.topMargin = Ui.dp(P.GAP);
        col.addView(fld, fdl);

        // ---- filter chips + sort
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        for (int i = 0; i < FILTERS.length; i++) {
            final int idx = i;
            TextView t = pill(FILTERS[i]);
            PhoneRows.tap(t, () -> setFilter(idx == filter && idx != F_VIEWS ? F_VIEWS : idx), null); // the active chip again = back to "Mediatheken"
            chips.add(t); // chips stay indexed by filter id
        }
        int[] order = {F_VIEWS, F_ALL, F_LISTS, F_ALBUMS, F_ARTISTS, F_MIX, F_MOVIES, F_SERIES}; // the real libraries first, not behind the scroll edge
        for (int i = 0; i < order.length; i++) {
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, Ui.dp(P.CTRL - 4));
            if (i > 0) l.leftMargin = Ui.dp(P.S1);
            row.addView(chips.get(order[i]), l);
        }
        hs.addView(row);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.topMargin = Ui.dp(P.S2);
        col.addView(hs, hl);

        sortBtn = Ui.text(a, "", P.T_META, 0xD9FFFFFF, Ui.MEDIUM);
        sortBtn.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), Ui.dp(Dim.S0));
        PhoneRows.tap(sortBtn, () -> { byName = !byName; a.jf.prefs.edit().putBoolean("lib_byname", byName).apply(); rebuild(true); }, null);
        col.addView(sortBtn, new LinearLayout.LayoutParams(-2, -2));

        FrameLayout body = new FrameLayout(a);
        list = new ListView(a);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        list.setPadding(0, Ui.dp(Dim.S0), 0, P.bottom + Ui.dp(P.BAR_SIDE + P.BAR_H + P.MINI_GAP + P.MINI_H + 16));
        list.setAdapter(adapter);
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));
        msg = Ui.text(a, "", P.T_BODY, Ui.INK3, Ui.REGULAR);
        msg.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams ml = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        ml.topMargin = Ui.dp(260);
        body.addView(msg, ml);
        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));

        ItemEdit.ask(a.jf, null);
        setFilter(F_VIEWS); // the page opens on the real libraries
    }

    private TextView pill(String s) {
        TextView t = Ui.text(a, s, P.T_META, 0xD9FFFFFF, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
        return t;
    }

    private void toggleFilterField() {
        InputMethodManager imm = (InputMethodManager) a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (fld.getVisibility() == VISIBLE) {
            fld.setText("");
            fld.setVisibility(GONE);
            if (imm != null) imm.hideSoftInputFromWindow(fld.getWindowToken(), 0);
        } else {
            fld.setVisibility(VISIBLE);
            fld.requestFocus();
            if (imm != null) imm.showSoftInput(fld, 0);
        }
    }

    /** Re-tap of the active tab. */
    void scrollTop() { PhoneCommon.scrollTop(list); }

    // ------------------------------------------------------------------ data
    private void setFilter(int f) {
        if (f == filter && f == F_VIEWS && gen > 0) return;
        filter = f;
        for (int i = 0; i < chips.size(); i++) {
            boolean on = i == f;
            chips.get(i).setBackground(on ? Ui.box(0xFFFFFFFF, P.CTRL / 2f, 0, 0) : Glass.panel(P.CTRL / 2f));
            chips.get(i).setTextColor(on ? 0xFF000000 : 0xD9FFFFFF);
        }
        items.clear(); // the adapter must never count rows of the previous chip
        pins.clear();
        failed = false;
        video = new ArrayList<>(); // not the previous chip's rows
        videoFailed = false;
        adapter.notifyDataSetChanged();
        msg.setText("");
        gen++;
        load();
        rebuild(true);
    }

    private void load() {
        if (filter <= F_ARTISTS) {
            if (filter == F_ALL || filter == F_LISTS) loadMusic(PhoneAlbum.PLAYLIST);
            if (filter == F_ALL || filter == F_ALBUMS) loadMusic(PhoneAlbum.ALBUM);
            if (filter == F_ALL || filter == F_ARTISTS) loadMusic(PhoneAlbum.ARTIST);
        } else if (filter == F_MIX) {
            video = new ArrayList<>();
            for (int i = 0; i < PhoneAlbum.MIXES.length; i++) { JSONObject m = PhoneAlbum.mixItem(i); try { m.put(KIND, PhoneAlbum.MIX); } catch (Exception ignored) {} video.add(m); }
            videoLoaded = true;
            videoFailed = false;
        } else loadVideo();
    }

    /** Stored answer first (same keys as the Musik tab), then the server when it is not fresh. */
    private void loadMusic(final int kind) {
        final String key = kind == PhoneAlbum.PLAYLIST ? "m_lists" : kind == PhoneAlbum.ALBUM ? "m_albums2" : "m_artists";
        final DataCache.Fetch f = kind == PhoneAlbum.PLAYLIST ? () -> PhoneMusic.pack(PhoneMusic.withCovers(api, api.playlists(PhoneMusic.LISTS_MAX)))
                : kind == PhoneAlbum.ALBUM ? api::allAlbumsJson : api::allArtistsJson;
        io.execute(() -> api.dc().swr(api.key("m", key), key, kind == PhoneAlbum.PLAYLIST ? 2 * 60_000 : 10 * 60_000, f, new DataCache.Sink() {
            @Override public void data(String json, boolean cached) {
                List<JSONObject> l = MusicApi.parse(json);
                for (JSONObject o : l) try { o.put(KIND, kind); } catch (Exception ignored) {}
                post(() -> { if (destroyed) return; src.put(kind, l); bad.remove(kind); rebuild(false); });
            }

            @Override public void fail(boolean hadCache) {
                if (!hadCache) post(() -> { if (destroyed) return; bad.add(kind); rebuild(false); });
            }
        }));
    }

    private void loadVideo() {
        final int g = gen, f = filter;
        videoLoaded = false;
        io.execute(() -> {
            List<JSONObject> got;
            try {
                String u = "userId=" + a.jf.user();
                if (f == F_VIEWS) got = api.list("/UserViews?" + u);
                else got = api.list("/Items?" + u + "&IncludeItemTypes=" + (f == F_MOVIES ? "Movie" : "Series")
                        + "&Recursive=true&Filters=IsFavorite&Fields=ProductionYear,DateCreated" + MusicApi.ART);
            } catch (Exception e) { got = null; }
            final List<JSONObject> r = got;
            post(() -> {
                if (destroyed || g != gen) return;
                video = new ArrayList<>();
                if (r != null) for (JSONObject o : r) if (f != F_VIEWS || !("livetv".equals(o.optString("CollectionType")) || "music".equals(o.optString("CollectionType")) && Jf.playlistStore(o.optString("Name")))) video.add(o); // no live TV player; a playlist store is reached through its playlists
                videoFailed = r == null;
                videoLoaded = true;
                rebuild(false);
            });
        });
    }

    /** The downloaded albums, when the server cannot be reached and no list is stored. */
    private List<JSONObject> offlineAlbums() {
        Map<String, JSONObject> m = new LinkedHashMap<>();
        for (DownloadLogic.Entry e : Downloads.done(a)) {
            if (!e.isAudio() || e.albumId == null || m.containsKey(e.albumId)) continue;
            try {
                String tag = e.raw == null ? "" : new JSONObject(e.raw).optString("AlbumPrimaryImageTag", "");
                JSONObject o = new JSONObject().put("Id", e.albumId).put("Name", e.album == null ? "" : e.album).put("AlbumArtist", e.albumArtist == null ? "" : e.albumArtist)
                        .put("Type", "MusicAlbum").put(KIND, PhoneAlbum.ALBUM);
                if (!tag.isEmpty()) o.put("ImageTags", new JSONObject().put("Primary", tag));
                m.put(e.albumId, o);
            } catch (Exception ignored) {}
        }
        return new ArrayList<>(m.values());
    }

    /** Builds the visible rows from the loaded lists: filter field, sort, pinned rows, retry row. */
    private void rebuild(boolean toTop) {
        boolean music = filter <= F_ARTISTS, pending = false;
        List<JSONObject> base = new ArrayList<>();
        failed = false;
        if (music) {
            int[] kinds = filter == F_ALL ? new int[] {PhoneAlbum.PLAYLIST, PhoneAlbum.ALBUM, PhoneAlbum.ARTIST}
                    : new int[] {filter == F_LISTS ? PhoneAlbum.PLAYLIST : filter == F_ALBUMS ? PhoneAlbum.ALBUM : PhoneAlbum.ARTIST};
            for (int k : kinds) {
                List<JSONObject> l = src.get(k);
                if (l != null) base.addAll(l);
                else if (bad.contains(k)) {
                    failed = true;
                    if (k == PhoneAlbum.ALBUM) base.addAll(offlineAlbums());
                } else pending = true;
            }
        } else { base.addAll(video); failed = videoFailed; pending = !videoLoaded; }
        items.clear();
        for (JSONObject o : base) if (query.isEmpty() || o.optString("Name").toLowerCase(Locale.ROOT).contains(query) || o.optString("AlbumArtist").toLowerCase(Locale.ROOT).contains(query)) items.add(o);
        final boolean name = byName;
        if (music) Collections.sort(items, (x, y) -> {
            if (!name) { int c = Long.compare(PhoneMusic.recency(a.jf, y), PhoneMusic.recency(a.jf, x)); if (c != 0) return c; }
            return x.optString("Name").compareToIgnoreCase(y.optString("Name"));
        });
        else if (filter == F_MOVIES || filter == F_SERIES) Collections.sort(items, (x, y) -> name ? x.optString("Name").compareToIgnoreCase(y.optString("Name"))
                : y.optString("DateCreated").compareTo(x.optString("DateCreated")));
        pins.clear();
        if (matches("lieblingslieder lieblingssongs") && (filter == F_ALL || filter == F_LISTS)) pins.add(0);
        if (matches("heruntergeladen")) pins.add(1);
        if (filter == F_ALL && matches("dein jahr")) pins.add(2);
        boolean merk = filter == F_MOVIES || filter == F_SERIES;
        sortBtn.setText("↕  " + (merk ? "Favoriten · " + (byName ? "alphabetisch" : "zuletzt hinzugefügt") : byName ? "Alphabetisch" : "Zuletzt verwendet"));
        sortBtn.setVisibility(filter == F_VIEWS || filter == F_MIX ? GONE : VISIBLE);
        msg.setText(!items.isEmpty() || pending || failed ? "" : !query.isEmpty() ? "Nichts gefunden." : merk ? "Noch keine Favoriten.\nTippe bei einem Titel auf das Herz." : "Hier ist noch nichts.");
        adapter.notifyDataSetChanged();
        if (toTop) list.setSelection(0); // a new filter or sort starts at the top; a refresh keeps the place
    }

    private boolean matches(String pinnedName) { return query.isEmpty() || pinnedName.contains(query); }

    // ------------------------------------------------------------------ menu and actions of music rows
    /** Tracks of an album / playlist / artist / mix: the stored page, else the server (an album also from the downloads). */
    private boolean tracksBusy; // main thread: a second tap while the tracks load is ignored
    private void withTracks(JSONObject o, int kind, Consumer<List<AudioPlayer.Track>> done) {
        if (tracksBusy) return;
        tracksBusy = true;
        PhoneTrackMenu.say(a, "Lädt …");
        final String id = o.optString("Id");
        io.execute(() -> {
            List<AudioPlayer.Track> l = new ArrayList<>();
            try {
                String k = api.pageKey(kind, id), json = kind == PhoneAlbum.MIX ? null : api.dc().get(k); // a mix is fresh every time
                if (json == null) { json = api.pageJson(kind, id); if (kind != PhoneAlbum.MIX) api.dc().put(k, json); }
                for (JSONObject t : MusicApi.items(new JSONObject(json).optJSONArray("t"))) l.add(AudioPlayer.Track.of(t));
            } catch (Exception e) {
                if (kind == PhoneAlbum.ALBUM) for (JSONObject t : PhoneAlbum.offlineTracks(a, id)) l.add(AudioPlayer.Track.of(t));
            }
            post(() -> { tracksBusy = false; if (destroyed) return; if (l.isEmpty()) PhoneTrackMenu.say(a, "Keine Verbindung zum Server."); else done.accept(l); });
        });
    }

    private void play(JSONObject o, int kind, boolean shuffle) {
        PhoneMusic.markSeen(a.jf, o.optString("Id"));
        withTracks(o, kind, l -> ap.playList(l, shuffle ? -1 : 0, shuffle));
    }

    private void enqueue(JSONObject o, int kind) {
        withTracks(o, kind, l -> { ap.addAll(l); PhoneTrackMenu.say(a, "Zur Warteschlange hinzugefügt"); });
    }

    /** Long press: Abspielen, Zufällig, Als Nächstes, Zur Warteschlange, Herunterladen. */
    private void menu(JSONObject o, int kind) {
        String name = o.optString("Name");
        PhoneSheet s = PhoneSheet.of(a).header(kind == PhoneAlbum.LIKED || kind == PhoneAlbum.MIX ? null : Jf.item(o), name,
                kind == PhoneAlbum.ALBUM ? "Album" : kind == PhoneAlbum.ARTIST ? "Künstler" : kind == PhoneAlbum.MIX ? "Mix" : "Playlist");
        s.row(-1, "Abspielen", null, () -> play(o, kind, false));
        s.row(-1, "Zufällig", null, () -> play(o, kind, true));
        s.row(PhoneNowIcon.NEXT_UP, "Als Nächstes", null, () -> withTracks(o, kind, l -> {
            if (!ap.hasTrack()) ap.playList(l, 0, false);
            else for (int i = l.size() - 1; i >= 0; i--) ap.playNext(l.get(i)); // reversed: the first track ends up next
            PhoneTrackMenu.say(a, "Wird als Nächstes gespielt");
        }));
        s.row(PhoneNowIcon.QUEUE, "Zur Warteschlange", null, () -> enqueue(o, kind));
        if (kind != PhoneAlbum.ARTIST) s.row(PhoneSheet.DL, "Herunterladen", null, () -> withTracks(o, kind, l -> {
            List<DownloadLogic.Entry> es = new ArrayList<>();
            for (AudioPlayer.Track t : l) es.add(Downloads.of(t));
            DlButton.tap(a, name, es);
        }));
        if (ItemEdit.may && (kind == PhoneAlbum.ALBUM || kind == PhoneAlbum.ARTIST))
            s.row(-1, "Bearbeiten", null, () -> ItemEdit.menu(a, o.optString("Id"), name, kind == PhoneAlbum.ALBUM ? "MusicAlbum" : "MusicArtist"));
        s.show();
    }

    // ------------------------------------------------------------------ list
    private int offset() { return pins.size() + (failed ? 1 : 0); }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return offset() + items.size(); }
        @Override public Object getItem(int i) { return null; }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { // 1 = rows that queue on swipe (music), 0 = the rest
            if (i < pins.size()) return pins.get(i) == 0 ? 1 : 0;
            if (i < offset()) return 0;
            return items.get(i - offset()).optInt(KIND, -1) >= 0 ? 1 : 0;
        }
        @Override public View getView(int i, View v, ViewGroup parent) {
            Row r = v instanceof Row ? (Row) v : new Row(getItemViewType(i) == 1);
            if (i < pins.size()) { if (pins.get(i) == 0) r.bindLiked(); else if (pins.get(i) == 1) r.bindDownloads(); else r.bindYear(); }
            else if (i < offset()) r.bindRetry();
            else r.bind(items.get(i - offset()));
            return r;
        }
    }

    /** One library row: 64 dp cover (round for artists), name, "Playlist · 12 Titel" / "Album · Interpret" / "Künstler". */
    private final class Row extends LinearLayout {
        final RoundImage cover = new RoundImage(a, Ui.dp(P.R_SMALL));
        final FrameLayout tile = new FrameLayout(a);
        final TextView name = Ui.text(a, "", P.T_LEAD, Ui.TEXT, Ui.MEDIUM), sub = Ui.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
        Runnable open, hold, queue;

        Row(boolean swipe) {
            super(a);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(P.EDGE), Ui.dp(P.S1), Ui.dp(P.EDGE), Ui.dp(P.S1));
            tile.addView(cover, new FrameLayout.LayoutParams(-1, -1));
            addView(tile, new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(64)));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(VERTICAL);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tx.addView(name);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
            sl.topMargin = Ui.dp(Dim.S0);
            tx.addView(sub, sl);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
            tl.leftMargin = Ui.dp(P.GAP);
            addView(tx, tl);
            PhoneRows.tapRow(this, () -> { if (open != null) open.run(); }, swipe ? () -> { if (hold != null) hold.run(); } : null);
            if (swipe) PhoneSwipe.queue(this, () -> { if (queue != null) queue.run(); });
        }

        private void reset() {
            while (tile.getChildCount() > 1) tile.removeViewAt(1);
            tile.setBackground(null);
            cover.set(null, false);
            cover.setVisibility(VISIBLE);
            open = hold = queue = null;
        }

        private void width(int dp) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) tile.getLayoutParams();
            lp.width = Ui.dp(dp);
            tile.setLayoutParams(lp);
        }

        /** Open, long press and swipe of a music row. */
        private void wire(JSONObject o, int kind) {
            open = () -> a.push(new PhoneAlbum(a, kind, o));
            hold = () -> menu(o, kind);
            queue = () -> enqueue(o, kind);
        }

        void bindLiked() {
            reset();
            width(64);
            cover.setVisibility(GONE); // the empty cover would paint grey over the tile
            tile.setBackground(PhoneAlbum.likedTile(Ui.dp(P.R_SMALL)));
            PhoneNowIcon h = new PhoneNowIcon(a, PhoneNowIcon.HEART, 26);
            h.setColor(0xFFFFFFFF);
            tile.addView(h, new FrameLayout.LayoutParams(-1, -1));
            name.setText("Lieblingslieder");
            sub.setText("Playlist · deine Favoriten");
            wire(PhoneAlbum.likedItem(), PhoneAlbum.LIKED);
        }

        void bindYear() {
            reset();
            width(64);
            cover.setVisibility(GONE);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[] {0xFFFF6A2B, 0xFF3A1708});
            g.setCornerRadius(Ui.dp(P.R_SMALL));
            tile.setBackground(g);
            TextView t = Ui.text(a, String.valueOf(YearLogic.showYear(java.util.Calendar.getInstance())).substring(2), 22, 0xFFFFFFFF, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            tile.addView(t, new FrameLayout.LayoutParams(-1, -1));
            name.setText("Dein Jahr " + YearLogic.showYear(java.util.Calendar.getInstance()));
            sub.setText("Rückblick auf Filme, Serien und Musik");
            open = () -> PhoneYear.open(a);
        }

        void bindDownloads() {
            reset();
            width(filter == F_VIEWS ? 96 : 64);
            cover.setVisibility(GONE);
            tile.setBackground(Ui.box(0xFF1E6B45, P.R_SMALL, 0, 0));
            PhoneNowIcon d = new PhoneNowIcon(a, PhoneNowIcon.CHECK, 24);
            d.setColor(0xFFFFFFFF);
            tile.addView(d, new FrameLayout.LayoutParams(-1, -1));
            name.setText("Heruntergeladen");
            sub.setText("Offline verfügbar");
            open = () -> a.push(new PhoneDownloads(a, null));
        }

        /** "Keine Verbindung" with a tap to try again. */
        void bindRetry() {
            reset();
            width(filter == F_VIEWS ? 96 : 64);
            cover.setVisibility(GONE);
            tile.setBackground(Glass.panel(P.R_SMALL));
            TextView t = Ui.text(a, "↻", P.T_HERO, Ui.TEXT, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            tile.addView(t, new FrameLayout.LayoutParams(-1, -1));
            name.setText("Keine Verbindung zum Server");
            sub.setText("Erneut versuchen");
            open = () -> { failed = false; bad.clear(); videoFailed = false; load(); rebuild(false); };
        }

        void bind(JSONObject o) {
            reset();
            Jf.Item it = Jf.item(o);
            int kind = o.optInt(KIND, -1);
            if (kind == PhoneAlbum.MIX) { bindMix(o); wire(o, kind); return; }
            if (kind < 0) { bindVideo(o, it); return; }
            width(64);
            cover.setRadius(kind == PhoneAlbum.ARTIST ? Ui.dp(32) : Ui.dp(P.R_SMALL));
            if (kind == PhoneAlbum.PLAYLIST) PhoneCommon.mosaic(a, cover, o, 64); // own picture, else the first covers like the Musik tab
            else Img.into(cover, MusicUi.pic(it, 192));
            name.setText(it.name);
            if (kind == PhoneAlbum.PLAYLIST) sub.setText("Playlist · " + o.optInt("ChildCount") + " Titel");
            else if (kind == PhoneAlbum.ALBUM) sub.setText("Album · " + o.optString("AlbumArtist", ""));
            else sub.setText("Künstler");
            wire(o, kind);
        }

        private void bindMix(JSONObject o) {
            width(64);
            int i = o.optInt("Mix");
            cover.setVisibility(GONE);
            tile.setBackground(PhoneAlbum.mixTile(i, Ui.dp(P.R_SMALL)));
            TextView t = Ui.text(a, PhoneAlbum.MIXES[i][0], P.T_TAB, 0xFFFFFFFF, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            tile.addView(t, new FrameLayout.LayoutParams(-1, -1));
            name.setText(PhoneAlbum.MIXES[i][0]);
            sub.setText("Mix · " + PhoneAlbum.MIXES[i][1]);
        }

        /** Filme / Serien (Merkliste) open the detail page; a library opens its grid (music: the Musik tab). */
        private void bindVideo(JSONObject o, Jf.Item it) {
            width(filter == F_VIEWS ? 96 : 48); // films and series show their 2:3 poster, libraries a 16:9 picture
            cover.setRadius(Ui.dp(P.R_SMALL));
            Img.into(cover, MusicUi.pic(it, 192));
            name.setText(it.name);
            if (filter == F_VIEWS) {
                String ct = o.optString("CollectionType", "");
                sub.setText("Mediathek");
                open = () -> {
                    String n = it.name.toLowerCase(java.util.Locale.ROOT);
                    if (ct.equals("playlists")) { setFilter(F_LISTS); return; }
                    // music, books and radio plays: the Musik tab (its Hörbücher section lists books and radio plays)
                    if (ct.equals("music") || ct.equals("books") || n.contains("hörspiel") || n.contains("hörbuch")) { a.goTab(3); return; }
                    Grid g = new Grid();
                    g.title = it.name;
                    g.parentId = it.id;
                    g.types = ct.equals("movies") ? "Movie" : ct.equals("tvshows") ? "Series" : ct.equals("boxsets") ? "BoxSet"
                            : ct.equals("musicvideos") ? "MusicVideo" : "Movie,Series,Video";
                    g.video = ct.equals("musicvideos");
                    a.openGrid(g);
                };
            } else {
                int y = o.optInt("ProductionYear");
                sub.setText((filter == F_MOVIES ? "Film" : "Serie") + (y > 0 ? " · " + y : ""));
                open = () -> { if ("Book".equals(it.type)) BookReader.open(a, it.id); else a.openDetail(it.id); };
            }
        }
    }

    @Override boolean handleKey(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && e.getAction() == KeyEvent.ACTION_DOWN && fld.getVisibility() == VISIBLE) { toggleFilterField(); return true; }
        return false;
    }

    // a new playlist, changed favourites or a just opened album show up (stored answer first, the server only when it is stale)
    @Override void resume() { if (filter <= F_ARTISTS) load(); else if (filter != F_MIX) loadVideo(); }
    @Override void destroy() { destroyed = true; io.shutdownNow(); }
}
