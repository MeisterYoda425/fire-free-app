package de.firefree.player;

import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Bibliothek" tab of the phone, like Spotify's "Your Library": filter chips (Playlists, Alben, Künstler; Filme and Serien =
 * the favourites, the watchlist; Mediatheken = the Jellyfin libraries), a sort switch
 * (Neu / A–Z), "+" for a new playlist, pinned on top Lieblingssongs and Heruntergeladen, then one row per item
 * (square cover, round for artists). A tap opens the album / artist / playlist page.
 */
final class PhoneLibrary extends Screen {
    private static final String[] FILTERS = {"Playlists", "Alben", "Künstler", "Filme", "Serien", "Mediatheken", "Mixe"};
    private static final int F_MOVIES = 3, F_SERIES = 4, F_VIEWS = 5, F_MIX = 6;
    private final PhoneActivity a;
    private final MusicApi api;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<JSONObject> items = new ArrayList<>();
    private final List<TextView> chips = new ArrayList<>();
    private final TextView sortBtn, msg;
    private final ListView list;
    private final Adapter adapter = new Adapter();
    private int filter, gen;
    private boolean byName;
    private boolean destroyed;

    PhoneLibrary(PhoneActivity a) {
        super(a);
        this.a = a;
        api = new MusicApi(a.jf);
        setBackgroundColor(Ui.BG);
        filter = Math.max(0, Math.min(FILTERS.length - 1, a.jf.prefs.getInt("lib_filter", 0)));
        byName = a.jf.prefs.getBoolean("lib_byname", false);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        LayoutParams cl = new LayoutParams(-1, -1);
        cl.topMargin = P.top + Ui.dp(P.TOP_GAP);
        addView(col, cl);

        // ---- header: title, sort, new playlist
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        head.addView(Ui.text(a, "Bibliothek", P.T_PAGE, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(0, -2, 1f));
        FrameLayout plus = new FrameLayout(a);
        PhoneNowIcon pi = new PhoneNowIcon(a, PhoneNowIcon.PLUS, 20);
        pi.setColor(0xFFF0F0F2);
        plus.addView(pi, new FrameLayout.LayoutParams(-1, -1));
        plus.setBackground(Glass.circle());
        plus.setContentDescription("Neue Playlist");
        PhoneRows.tap(plus, () -> PhoneTrackMenu.newPlaylist(a, new ArrayList<>(), () -> { setFilter(0); }), null);
        head.addView(plus, new LinearLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL)));
        col.addView(head, new LinearLayout.LayoutParams(-1, Ui.dp(44)));

        // ---- filter chips + sort
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        for (int i = 0; i < FILTERS.length; i++) {
            final int idx = i;
            TextView t = pill(FILTERS[i]);
            PhoneRows.tap(t, () -> setFilter(idx), null);
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, Ui.dp(P.CTRL - 4));
            if (i > 0) l.leftMargin = Ui.dp(8);
            row.addView(t, l);
            chips.add(t);
        }
        hs.addView(row);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.topMargin = Ui.dp(14);
        col.addView(hs, hl);

        sortBtn = Ui.text(a, "", P.T_META, 0xD9FFFFFF, Ui.MEDIUM);
        sortBtn.setPadding(Ui.dp(P.EDGE), Ui.dp(12), Ui.dp(P.EDGE), Ui.dp(4));
        PhoneRows.tap(sortBtn, () -> { byName = !byName; a.jf.prefs.edit().putBoolean("lib_byname", byName).apply(); load(); }, null);
        col.addView(sortBtn, new LinearLayout.LayoutParams(-2, -2));

        FrameLayout body = new FrameLayout(a);
        list = new ListView(a);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        list.setPadding(0, Ui.dp(4), 0, P.bottom + Ui.dp(P.BAR_SIDE + P.BAR_H + P.MINI_GAP + P.MINI_H + 16));
        list.setAdapter(adapter);
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));
        msg = Ui.text(a, "", P.T_BODY, Ui.INK3, Ui.REGULAR);
        msg.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams ml = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        ml.topMargin = Ui.dp(260);
        body.addView(msg, ml);
        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));

        setFilter(filter);
    }

    private TextView pill(String s) {
        TextView t = Ui.text(a, s, P.T_META, 0xD9FFFFFF, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(16), 0, Ui.dp(16), 0);
        return t;
    }

    private void setFilter(int f) {
        filter = f;
        a.jf.prefs.edit().putInt("lib_filter", f).apply();
        for (int i = 0; i < chips.size(); i++) {
            boolean on = i == f;
            chips.get(i).setBackground(on ? Ui.box(0xFFFFFFFF, P.CTRL / 2f, 0, 0) : Glass.panel(P.CTRL / 2f));
            chips.get(i).setTextColor(on ? 0xFF000000 : 0xD9FFFFFF);
        }
        load();
    }

    private void load() { load(true); }

    private void load(boolean toTop) {
        sortBtn.setText(byName ? "\u2195  Alphabetisch" : "\u2195  Zuletzt hinzugefügt");
        sortBtn.setVisibility(filter == F_VIEWS || filter == F_MIX ? GONE : VISIBLE);
        final int g = ++gen, f = filter;
        final boolean name = byName;
        msg.setText("");
        io.execute(() -> {
            List<JSONObject> got;
            try {
                String sort = name ? "&SortBy=SortName&SortOrder=Ascending" : "&SortBy=DateCreated&SortOrder=Descending";
                String u = "userId=" + a.jf.user();
                if (f == 0) got = api.list("/Items?" + u + "&IncludeItemTypes=Playlist&Recursive=true&MediaTypes=Audio&Fields=ChildCount,DateCreated" + sort + MusicApi.ART);
                else if (f == 1) got = api.list("/Items?" + u + "&IncludeItemTypes=MusicAlbum&Recursive=true&Limit=3000&Fields=DateCreated" + sort + MusicApi.ART);
                else if (f == 2) got = api.list("/Artists/AlbumArtists?" + u + "&Limit=3000&Fields=DateCreated" + sort + MusicApi.ART);
                else if (f == F_VIEWS) got = api.list("/UserViews?" + u);
                else if (f == F_MIX) { got = new ArrayList<>(); for (int i = 0; i < PhoneAlbum.MIXES.length; i++) got.add(PhoneAlbum.mixItem(i)); }
                else got = api.list("/Items?" + u + "&IncludeItemTypes=" + (f == F_MOVIES ? "Movie" : "Series")
                        + "&Recursive=true&Filters=IsFavorite&Fields=ProductionYear,DateCreated" + sort + MusicApi.ART);
            } catch (Exception e) { got = null; }
            final List<JSONObject> r = got;
            post(() -> {
                if (destroyed || g != gen) return;
                items.clear();
                if (r != null) for (JSONObject o : r) if (f != F_VIEWS || !"livetv".equals(o.optString("CollectionType"))) items.add(o); // no live TV player
                msg.setText(r == null ? "Keine Verbindung zum Server." : !r.isEmpty() || f == 0 ? ""
                        : f == F_MOVIES || f == F_SERIES ? "Deine Merkliste ist leer.\nTippe bei einem Titel auf das Herz." : "Hier ist noch nichts.");
                adapter.notifyDataSetChanged();
                if (toTop) list.setSelection(0); // a new filter or sort starts at the top; a refresh keeps the place
            });
        });
    }

    // pinned rows (Playlists filter only): Lieblingssongs, Heruntergeladen
    private int pinned() { return filter == 0 ? 2 : 0; }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return pinned() + items.size(); }
        @Override public Object getItem(int i) { return null; }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            Row r = v instanceof Row ? (Row) v : new Row();
            if (i < pinned()) {
                if (i == 0) r.bindLiked();
                else r.bindDownloads();
            } else r.bind(items.get(i - pinned()));
            return r;
        }
    }

    /** One library row: 64 dp cover (round for artists), name, "Playlist · 12 Titel" / "Album · Interpret" / "Künstler". */
    private final class Row extends LinearLayout {
        final RoundImage cover = new RoundImage(a, Ui.dp(6));
        final FrameLayout tile = new FrameLayout(a);
        final TextView name = Ui.text(a, "", P.T_BODY + 1, Ui.TEXT, Ui.MEDIUM), sub = Ui.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
        Runnable open;

        Row() {
            super(a);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(P.EDGE), Ui.dp(6), Ui.dp(P.EDGE), Ui.dp(6));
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
            sl.topMargin = Ui.dp(3);
            tx.addView(sub, sl);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
            tl.leftMargin = Ui.dp(14);
            addView(tx, tl);
            PhoneRows.tap(this, () -> { if (open != null) open.run(); }, null);
        }

        private void reset() {
            while (tile.getChildCount() > 1) tile.removeViewAt(1);
            tile.setBackground(null);
            cover.set(null, false);
            cover.setVisibility(VISIBLE);
        }

        void bindLiked() {
            reset();
            square();
            cover.setVisibility(GONE); // the empty cover would paint grey over the tile
            tile.setBackground(PhoneAlbum.likedTile(Ui.dp(6)));
            PhoneNowIcon h = new PhoneNowIcon(a, PhoneNowIcon.HEART, 26);
            h.setColor(0xFFFFFFFF);
            tile.addView(h, new FrameLayout.LayoutParams(-1, -1));
            name.setText("Lieblingssongs");
            sub.setText("Playlist · deine Favoriten");
            open = () -> a.push(new PhoneAlbum(a, PhoneAlbum.LIKED, PhoneAlbum.likedItem()));
        }

        void bindDownloads() {
            reset();
            square();
            cover.setVisibility(GONE);
            tile.setBackground(Ui.box(0xFF1E6B45, 6, 0, 0));
            PhoneNowIcon d = new PhoneNowIcon(a, PhoneNowIcon.CHECK, 24);
            d.setColor(0xFFFFFFFF);
            tile.addView(d, new FrameLayout.LayoutParams(-1, -1));
            name.setText("Heruntergeladen");
            sub.setText("Offline verfügbar");
            open = () -> a.push(new PhoneDownloads(a, null));
        }

        void bind(JSONObject o) {
            reset();
            Jf.Item it = Jf.item(o);
            boolean artist = filter == 2, poster = filter == F_MOVIES || filter == F_SERIES;
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) tile.getLayoutParams();
            lp.width = Ui.dp(poster ? 48 : filter == F_VIEWS ? 96 : 64); // films and series show their 2:3 poster, libraries a 16:9 picture
            tile.setLayoutParams(lp);
            if (filter == F_MIX) { bindMix(o); return; }
            if (filter >= F_MOVIES) { bindVideo(o, it); return; }
            cover.setRadius(artist ? Ui.dp(32) : Ui.dp(6));
            Img.into(cover, MusicUi.pic(it, 192));
            name.setText(it.name);
            if (filter == 0) { int n = o.optInt("ChildCount"); sub.setText("Playlist · " + n + " Titel"); }
            else if (filter == 1) sub.setText("Album · " + o.optString("AlbumArtist", ""));
            else sub.setText("Künstler");
            final int kind = filter == 0 ? PhoneAlbum.PLAYLIST : filter == 1 ? PhoneAlbum.ALBUM : PhoneAlbum.ARTIST;
            open = () -> a.push(new PhoneAlbum(a, kind, o));
        }

        private void bindMix(JSONObject o) {
            int i = o.optInt("Mix");
            cover.setVisibility(GONE);
            tile.setBackground(PhoneAlbum.mixTile(i, Ui.dp(6)));
            TextView t = Ui.text(a, PhoneAlbum.MIXES[i][0], 11, 0xFFFFFFFF, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            tile.addView(t, new FrameLayout.LayoutParams(-1, -1));
            name.setText(PhoneAlbum.MIXES[i][0]);
            sub.setText("Mix \u00b7 " + PhoneAlbum.MIXES[i][1]);
            open = () -> a.push(new PhoneAlbum(a, PhoneAlbum.MIX, o));
        }

        private void square() {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) tile.getLayoutParams();
            lp.width = Ui.dp(64);
            tile.setLayoutParams(lp);
        }

        /** Filme / Serien (watchlist) open the detail page; a library opens its grid (music: the Musik tab). */
        private void bindVideo(JSONObject o, Jf.Item it) {
            cover.setRadius(Ui.dp(6));
            Img.into(cover, MusicUi.pic(it, 192));
            name.setText(it.name);
            if (filter == F_VIEWS) {
                String ct = o.optString("CollectionType", "");
                sub.setText("Mediathek");
                open = () -> {
                    String n = it.name.toLowerCase(java.util.Locale.ROOT);
                    if (ct.equals("playlists")) { setFilter(0); return; }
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
                sub.setText((filter == F_MOVIES ? "Film" : "Serie") + (y > 0 ? " \u00b7 " + y : ""));
                open = () -> a.openDetail(it.id);
            }
        }
    }

    @Override boolean handleKey(KeyEvent e) { return false; }
    @Override void resume() { if (filter == 0) load(false); } // a new playlist or changed favourites show up
    @Override void destroy() { destroyed = true; io.shutdownNow(); }
}
