package de.firefree.player;

import android.os.Handler;
import android.os.Looper;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Album, artist or playlist page of the phone (not in the preview: derived from the TV page AlbumView, laid out like the other phone
 * pages). Cover, title, Abspielen / Zufall / +, for an artist a row of albums, then the track list; a tap plays the list from there.
 * Pushed with a.push(...); the back button at the top left pops it.
 */
final class PhoneAlbum extends Screen implements AudioPlayer.Listener {
    static final int ALBUM = 0, ARTIST = 1, PLAYLIST = 2, LIKED = 3, MIX = 4; // LIKED: "Lieblingslieder"; MIX: a smart mix (query in the id)

    /** Smart mixes like Symfonium: name, subtitle, Jellyfin query, two gradient colours. */
    static final String[][] MIXES = {
            {"Meistgehört", "Deine Dauerbrenner", "&Filters=IsPlayed&SortBy=PlayCount&SortOrder=Descending&Limit=100", "FFE0503A", "FFF2A65A"},
            {"Neu hinzugefügt", "Frisch in deiner Sammlung", "&SortBy=DateCreated&SortOrder=Descending&Limit=100", "FF1E8C6E", "FF7ED6B5"},
            {"Nie gehört", "Entdecke deine eigene Musik", "&Filters=IsUnplayed&SortBy=Random&Limit=100", "FF2B5BE0", "FF8FB0F5"},
            {"Zufallsmix", "100 Lieder, jedes Mal neu", "&SortBy=Random&Limit=100", "FF8A2BE0", "FFE07ACF"},
            {"Vergessene Perlen", "Lange nicht mehr gehört", "&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Ascending&Limit=100", "FF5A6270", "FFB8C0CC"},
            {"60er", "Sechziger-Mix", "&Years=1960,1961,1962,1963,1964,1965,1966,1967,1968,1969&SortBy=Random&Limit=100", "FFC97A1E", "FFF0C36A"},
            {"70er", "Siebziger-Mix", "&Years=1970,1971,1972,1973,1974,1975,1976,1977,1978,1979&SortBy=Random&Limit=100", "FFB5562B", "FFE8A06A"},
            {"80er", "Achtziger-Mix", "&Years=1980,1981,1982,1983,1984,1985,1986,1987,1988,1989&SortBy=Random&Limit=100", "FFD02E7A", "FF6A3BD6"},
            {"90er", "Neunziger-Mix", "&Years=1990,1991,1992,1993,1994,1995,1996,1997,1998,1999&SortBy=Random&Limit=100", "FF1E9AD0", "FF7A3BD6"},
            {"2000er", "Nullerjahre-Mix", "&Years=2000,2001,2002,2003,2004,2005,2006,2007,2008,2009&SortBy=Random&Limit=100", "FF2BB07A", "FF1E6BD0"},
            {"2010er", "Zehnerjahre-Mix", "&Years=2010,2011,2012,2013,2014,2015,2016,2017,2018,2019&SortBy=Random&Limit=100", "FFE0A82B", "FFE0503A"},
            {"2020er", "Das Neueste", "&Years=2020,2021,2022,2023,2024,2025,2026,2027,2028,2029&SortBy=Random&Limit=100", "FF00A8A8", "FF8A2BE0"},
            {"Mix der Woche", "Jeden Montag neu", "@week", "FF3A1C9E", "FF0FB5A8"}, // computed on the device (MusicApi.pageJson -> Taste.mix)
            {"Mix zur Tageszeit", "Passt zu jetzt", "@day", "FF9E1C5B", "FFE08A2B"},
    };

    static final int FIXED = 12, WEEK = 12, DAY = 13; // the plain queries, then the two computed ones

    /** The item that opens mix i. */
    static JSONObject mixItem(int i) {
        try { return new JSONObject().put("Id", "mix:" + MIXES[i][2]).put("Name", MIXES[i][0]).put("Type", "Playlist").put("Mix", i); } catch (Exception e) { return new JSONObject(); }
    }

    /** Quiet music for the launcher's "Sonntagmorgen"; not in MIXES, which every library page shows as tiles. */
    static JSONObject calmItem() {
        try { return mixItem(DAY).put("Id", "mix:@calm").put("Name", "Ruhige Musik"); } catch (Exception e) { return mixItem(DAY); }
    }

    static android.graphics.drawable.GradientDrawable mixTile(int i, float radiusPx) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[] {(int) Long.parseLong(MIXES[i][3], 16), (int) Long.parseLong(MIXES[i][4], 16)});
        g.setCornerRadius(radiusPx);
        return g;
    }

    /** The item that opens the Lieblingssongs page. */
    static JSONObject likedItem() {
        try { return new JSONObject().put("Id", "liked").put("Name", "Lieblingslieder").put("Type", "Playlist"); } catch (Exception e) { return new JSONObject(); }
    }

    final PhoneActivity a;
    private final AudioPlayer ap;
    private final MusicApi api;
    private final int kind;
    private final JSONObject item;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-pa-net"); t.setDaemon(true); return t; });
    private final MusicUi.Amb amb;
    private final ListView list;
    private final RoundImage cover;
    private final TextView meta, msg, tracksLabel;
    private final Ico plus;
    private final LinearLayout albumsSec, guestSec;
    private final List<AudioPlayer.Track> tracks = new ArrayList<>();
    private List<AudioPlayer.Track> own = new ArrayList<>(); // the server's order while `tracks` flows
    private boolean flowOn, asked, adding;
    private TextView flowB; // "Fließend"
    private LinearLayout foot; // "Passt dazu"
    private List<AudioPlayer.Track> fits = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private PhonePick pick;
    private boolean destroyed, shownOnce, coverSet;

    PhoneAlbum(PhoneActivity a, int kind, JSONObject item) {
        super(a);
        this.a = a;
        this.kind = kind;
        this.item = item;
        ap = AudioPlayer.get(a, a.jf);
        api = new MusicApi(a.jf);
        setBackgroundColor(Ui.BG);
        Jf.Item it = Jf.item(item);
        if (kind == PLAYLIST || kind == ALBUM || kind == ARTIST) PhoneMusic.markSeen(a.jf, it.id); // "Zuletzt" order of the Playlists tab and "Zuletzt verwendet" in the Bibliothek

        amb = new MusicUi.Amb(a);
        addView(amb, new LayoutParams(-1, Ui.dp(520), Gravity.TOP));

        list = new ListView(a) {
            @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) { return sort(this, e) || super.dispatchTouchEvent(e); }
        };
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(OVER_SCROLL_NEVER);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, P.pageEnd());
        pick = new PhonePick(a, this, list, tracks, adapter::notifyDataSetChanged);
        list.setCacheColorHint(0);
        addView(list, new LayoutParams(-1, -1));

        // ---- header (the first row of the list)
        LinearLayout hd = new LinearLayout(a);
        hd.setOrientation(LinearLayout.VERTICAL);
        hd.setGravity(Gravity.CENTER_HORIZONTAL);
        hd.setClipChildren(false);
        hd.setPadding(Ui.dp(P.EDGE), P.top + Ui.dp(P.TOP_GAP + 52), Ui.dp(P.EDGE), 0);
        int screenDp = Math.round(getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density);
        int cw = Math.min(screenDp - 2 * P.EDGE - 24, kind == ARTIST ? 200 : 260);
        cover = new RoundImage(a, Ui.dp(kind == ARTIST ? cw / 2f : 12));
        FrameLayout cbox = new FrameLayout(a);
        cbox.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        hd.addView(cbox, new LinearLayout.LayoutParams(Ui.dp(cw), Ui.dp(cw)));
        if (it.primaryTag != null || kind == ALBUM) {
            Jf.Pic pic = MusicUi.pic(it, cw * 2);
            Img.into(cover, pic);
            Img.get(a, pic.url, b -> { if (b != null && !destroyed) amb.set(MusicUi.accent(b)); });
        } else if (kind == ARTIST) { // no picture: initials on a round tile
            cbox.setBackground(Ui.oval(Ui.TILE, 0, 0));
            TextView ini = Ui.text(a, MusicUi.initials(it.name), 56, Ui.INK3, Ui.BOLD);
            ini.setGravity(Gravity.CENTER);
            cbox.addView(ini, new FrameLayout.LayoutParams(-1, -1));
        } else if (kind == LIKED) { // Spotify-like tile: violet gradient with a white heart
            cover.setVisibility(GONE); // the empty cover would paint grey over the gradient
            cbox.setBackground(likedTile(Ui.dp(12)));
            PhoneNowIcon h = new PhoneNowIcon(a, PhoneNowIcon.HEART, cw * .38f);
            h.setColor(0xFFFFFFFF);
            cbox.addView(h, new FrameLayout.LayoutParams(-1, -1));
        } else if (kind == MIX) { // gradient with the mix name, like Spotify's "Made for you" tiles
            cover.setVisibility(GONE);
            cbox.setBackground(mixTile(item.optInt("Mix"), Ui.dp(12)));
            TextView mt = Ui.text(a, it.name, 34, 0xFFFFFFFF, Ui.BOLD);
            mt.setGravity(Gravity.CENTER);
            cbox.addView(mt, new FrameLayout.LayoutParams(-1, -1));
        } // a playlist without a picture gets the first track's cover once the tracks are there
        TextView kindLabel = Ui.text(a, kind == ALBUM ? "ALBUM" : kind == ARTIST ? "KÜNSTLER" : "PLAYLIST", P.T_TAB, 0xFF9A9AA2, Ui.BOLD);
        if (kind == LIKED) kindLabel.setText("DEINE FAVORITEN");
        if (kind == MIX) kindLabel.setText("MIX FÜR DICH");
        kindLabel.setLetterSpacing(.08f);
        LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-2, -2);
        kl.topMargin = Ui.dp(P.S3);
        hd.addView(kindLabel, kl);
        TextView title = Ui.text(a, it.name, P.T_HERO, Ui.TEXT, Ui.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(Dim.S0);
        hd.addView(title, tl);
        if (kind == ALBUM && it.artist != null && !it.artist.isEmpty()) {
            TextView who = MusicUi.text(a, it.artist, 16, 0xFFD0D0D6, Ui.REGULAR);
            who.setGravity(Gravity.CENTER);
            hd.addView(who, new LinearLayout.LayoutParams(-1, -2));
        }
        meta = MusicUi.text(a, kind == ALBUM ? AudioLogic.albumLine(it.year, item.optInt("ChildCount"), item.optLong("RunTimeTicks") / Lyrics.MS) : "", P.T_META, 0xFF9A9AA2, Ui.REGULAR);
        meta.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, -2);
        ml.topMargin = Ui.dp(Dim.S0);
        hd.addView(meta, ml);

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
        LinearLayout.LayoutParams ptl = new LinearLayout.LayoutParams(-2, -2);
        ptl.leftMargin = Ui.dp(P.S1);
        play.addView(pt, ptl);
        PhoneNowPlaying.tap(play, () -> playAll(false));
        btns.addView(play, new LinearLayout.LayoutParams(0, Ui.dp(P.CTA), 1f));
        Ico sh = round(Ico.SHUFFLE);
        sh.setContentDescription("Zufall");
        if (listId() == null) PhoneNowPlaying.tap(sh, () -> playAll(true));
        else {
            shuffle = sh;
            MusicUi.shuffleLook(sh, ap.listMode(listId()));
            PhoneNowPlaying.tap(sh, () -> { ap.cycleListMode(listId(), s -> PhoneTrackMenu.say(a, s)); MusicUi.shuffleLook(sh, ap.listMode(listId())); });
        }
        plus = round(Ico.PLUS);
        plus.setContentDescription("Zur Warteschlange hinzufügen");
        PhoneNowPlaying.tap(plus, this::queueAll);
        View[] extra = {sh, plus};
        Ico edit = null;
        if (kind == ALBUM || kind == ARTIST) { // "Bearbeiten", only for an account that may
            Ico b = edit = round(Ico.MORE);
            b.setContentDescription("Bearbeiten");
            b.setVisibility(GONE);
            PhoneNowPlaying.tap(b, () -> ItemEdit.menu(a, it.id, it.name, kind == ALBUM ? "MusicAlbum" : "MusicArtist"));
            ItemEdit.ask(a.jf, () -> b.setVisibility(VISIBLE));
        }
        if (kind != ARTIST) { // download the whole album / playlist: arrow, progress ring, done
            DlButton dl = DlButton.button(a, 20);
            dl.setBackground(Glass.circle());
            dl.setContentDescription("Herunterladen");
            dl.bind(() -> DlButton.idsOf(downloadEntries()));
            PhoneNowPlaying.tap(dl, () -> DlButton.tap(a, it.name, downloadEntries()));
            extra = new View[] {sh, plus, dl};
            if (kind == PLAYLIST) {
                Ico more = round(Ico.MORE);
                more.setContentDescription("Playlist bearbeiten");
                PhoneNowPlaying.tap(more, () -> MusicExtras.playlist(a, a.jf, null, item, now -> {
                    if (destroyed) return;
                    a.back(); // the page is built from its playlist: shown anew, or gone with it
                    if (now != null) a.push(new PhoneAlbum(a, PLAYLIST, now));
                }));
                extra = new View[] {sh, plus, dl, more};
            }
        }
        if (edit != null) {
            extra = java.util.Arrays.copyOf(extra, extra.length + 1);
            extra[extra.length - 1] = edit;
        }
        for (View v : extra) {
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(P.CTA), Ui.dp(P.CTA));
            rp.leftMargin = Ui.dp(P.GAP);
            btns.addView(v, rp);
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = Ui.dp(P.S3);
        hd.addView(btns, bp);
        if (kind == PLAYLIST) {
            flowB = MusicUi.pill(a, "Fließend", false);
            flowB.setVisibility(GONE);
            PhoneNowPlaying.tap(flowB, () -> {
                Fits.flows(a.jf, ap, listId(), !flowOn);
                if (shuffle != null) MusicUi.shuffleLook(shuffle, ap.listMode(listId()));
                List<AudioPlayer.Track> l = flowOn ? own : new ArrayList<>(tracks);
                tracks.clear();
                tracks.addAll(l);
                flow();
                adapter.notifyDataSetChanged();
            });
            LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-2, Ui.dp(40));
            fl.topMargin = Ui.dp(P.S2);
            hd.addView(flowB, fl);
        }

        albumsSec = albumRow(hd, "Alben");
        guestSec = albumRow(hd, "Auftritte");

        tracksLabel = Ui.text(a, kind == ARTIST ? "Titel" : "", P.T_ROW, Ui.TEXT, Ui.BOLD);
        tracksLabel.setVisibility(kind == ARTIST ? VISIBLE : GONE);
        LinearLayout.LayoutParams tlb = new LinearLayout.LayoutParams(-1, -2);
        tlb.topMargin = Ui.dp(P.S3);
        hd.addView(tracksLabel, tlb);
        msg = Ui.text(a, "Lädt …", P.T_BODY, Ui.INK3, Ui.REGULAR);
        Spinner.onLoadingText(msg);
        msg.setVisibility(GONE); // only shown when the cache and the server are both slow (load())
        LinearLayout.LayoutParams msl = new LinearLayout.LayoutParams(-2, -2);
        msl.topMargin = Ui.dp(P.S3);
        hd.addView(msg, msl);
        list.addHeaderView(hd, null, false);
        foot = new LinearLayout(a);
        foot.setOrientation(LinearLayout.VERTICAL);
        list.addFooterView(foot, null, false);
        list.setAdapter(adapter);

        // ---- back button (floats over the list)
        Ico back = new Ico(a, Ico.LEFT, 22);
        back.setContentDescription("Zurück");
        back.setColor(0xFFFFFFFF);
        back.setBackground(Ui.oval(0x99000000, 0x1FFFFFFF, Math.max(1, Ui.dp(1))));
        PhoneNowPlaying.tap(back, a::back);
        LayoutParams bl = new LayoutParams(Ui.dp(40), Ui.dp(40), Gravity.TOP | Gravity.START);
        bl.leftMargin = Ui.dp(P.EDGE);
        bl.topMargin = P.top + Ui.dp(P.TOP_GAP);
        addView(back, bl);

        ap.addListener(this);
        load();
    }

    private Ico round(int kind) {
        Ico v = new Ico(a, kind, P.ICON);
        v.setBackground(Glass.circle());
        v.setColor(0xFFF0F0F2);
        return v;
    }

    @Override boolean handleKey(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_BACK || !pick.active()) return false;
        pick.end(); // Back ends the marking first
        return true;
    }

    @Override void destroy() {
        destroyed = true;
        ap.removeListener(this);
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        extra.shutdownNow();
    }

    @Override void resume() {
        adapter.notifyDataSetChanged();
        String done = ItemEdit.changed;
        if (done == null) return;
        if (done.equals(item.optString("Id"))) { // this album or artist: the page is built anew from the server's answer
            ItemEdit.changed = null;
            io.execute(() -> {
                try {
                    api.dc().remove(api.pageKey(kind, done));
                    JSONObject now = new JSONObject(a.jf.http("GET", "/Items/" + done + "?userId=" + a.jf.user(), null));
                    ui.post(() -> { if (destroyed || !isShown()) return; a.back(); a.push(new PhoneAlbum(a, kind, now)); });
                } catch (Exception ignored) { /* the old page stays */ }
            });
            return;
        }
        for (AudioPlayer.Track t : tracks) if (done.equals(t.id())) { // one of its songs
            ItemEdit.changed = null;
            api.dc().remove(api.pageKey(kind, item.optString("Id")));
            load();
            return;
        }
    }

    @Override public void changed(int what) {
        if (shuffle != null) MusicUi.shuffleLook(shuffle, ap.listMode(listId())); // changed in the player
        if (!destroyed && (what & (AudioPlayer.TRACK | AudioPlayer.STATE)) != 0) adapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------------ data
    /** Stored page first (instant), then the server in the background; a differing answer rebuilds the list in place (scroll position stays). */
    private void load() {
        final String id = item.optString("Id");
        final String key = api.pageKey(kind, id);
        ui.postDelayed(() -> { if (!destroyed && !shownOnce) msg.setVisibility(VISIBLE); }, 400);
        if (kind == MIX) { // a mix is fresh every time: no stored list that would be swapped out under the finger
            io.execute(() -> {
                try {
                    JSONObject o = new JSONObject(api.pageJson(kind, id));
                    List<JSONObject> t = MusicApi.items(o.optJSONArray("t"));
                    ui.post(() -> { if (!destroyed) show(t, new ArrayList<>()); });
                } catch (Exception e) {
                    ui.post(() -> {
                        if (destroyed) return;
                        msg.setText(Jf.netError(e) + " Erneut versuchen");
                        msg.setVisibility(VISIBLE);
                        PhoneRows.tap(msg, () -> { msg.setOnClickListener(null); msg.setText("Lädt …"); load(); }, null);
                    });
                }
            });
            return;
        }
        final int seen = edits;
        io.execute(() -> api.dc().swr(key, "page" + kind, kind == PLAYLIST || kind == LIKED || kind == MIX ? 45_000 : 10 * 60_000, () -> api.pageJson(kind, id), new DataCache.Sink() {
            @Override public void data(String json, boolean cached) {
                try {
                    JSONObject o = new JSONObject(json);
                    List<JSONObject> t = MusicApi.items(o.optJSONArray("t")), albums = MusicApi.items(o.optJSONArray("a"));
                    ui.post(() -> { if (!destroyed && edits == seen && dragFrom < 0) show(t, albums); }); // an answer from before a change would undo it on screen
                } catch (Exception ignored) {}
            }

            @Override public void fail(boolean hadCache) {
                if (hadCache) return;
                List<JSONObject> off = kind == ALBUM ? offlineTracks(a, id) : new ArrayList<JSONObject>();
                if (!off.isEmpty()) { ui.post(() -> { if (!destroyed) show(off, new ArrayList<>()); }); return; }
                ui.post(() -> { if (!destroyed) { msg.setText("Keine Verbindung zum Server."); msg.setVisibility(VISIBLE); } });
            }
        }));
    }

    /** No answer from the server and nothing stored: the downloaded tracks of this album (albums only), from the index. */
    static List<JSONObject> offlineTracks(android.content.Context a, String albumId) {
        List<JSONObject> out = new ArrayList<>();
        List<DownloadLogic.Entry> es = new ArrayList<>();
        for (DownloadLogic.Entry e : Downloads.done(a)) if (e.isAudio() && albumId.equals(e.albumId) && e.raw != null) es.add(e);
        es.sort(DownloadLogic.MUSIC);
        for (DownloadLogic.Entry e : es) try { out.add(new JSONObject(e.raw)); } catch (Exception ignored) {}
        return out;
    }

    private void show(List<JSONObject> t, List<JSONObject> albums) {
        shownOnce = true;
        pick.end();
        tracks.clear();
        long ms = 0;
        for (JSONObject o : t) { AudioPlayer.Track tr = AudioPlayer.Track.of(o); tracks.add(tr); ms += tr.runMs; }
        flow();
        Jf.Item it = Jf.item(item);
        if (kind == LIKED || kind == MIX) meta.setText(AudioLogic.albumLine(0, tracks.size(), ms));
        else if (kind == PLAYLIST) {
            meta.setText(AudioLogic.albumLine(0, tracks.size(), ms));
            if (it.primaryTag == null && !tracks.isEmpty() && !coverSet) {
                coverSet = true;
                Jf.Pic pic = MusicUi.pic(tracks.get(0).it, 520);
                Img.into(cover, pic);
                Img.get(a, pic.url, b -> { if (b != null && !destroyed) amb.set(MusicUi.accent(b)); });
            }
        } else if (kind == ARTIST) {
            meta.setText(albums.size() + (albums.size() == 1 ? " Album" : " Alben") + " · " + tracks.size() + " Titel");
            fillAlbums(albumsSec, albums);
            fillAlbums(guestSec, MusicApi.guestAlbums(item.optString("Name"), t, albums));
        } else if (meta.getText().length() == 0 || item.optInt("ChildCount") == 0) {
            meta.setText(AudioLogic.albumLine(it.year, tracks.size(), ms));
        }
        if (tracks.isEmpty()) { msg.setText(kind == LIKED ? "Noch keine Lieblingslieder. Tippe bei einem Lied auf das Herz." : kind == PLAYLIST ? "Diese Playlist ist leer." : "Keine Titel gefunden."); msg.setVisibility(VISIBLE); adapter.notifyDataSetChanged(); return; }
        msg.setVisibility(GONE);
        adapter.notifyDataSetChanged(); // same list object, so the scroll position and the highlighted playing track stay
        prefetchCovers();
        if (wish >= 0) { int w = wish; wish = -1; playAll(w == 1); }
        if (kind != PLAYLIST || asked) return;
        asked = true;
        List<AudioPlayer.Track> l = new ArrayList<>(tracks);
        extra.execute(() -> {
            Fits.measure(a.jf, l);
            ui.post(() -> {
                if (destroyed || dragFrom >= 0) return;
                boolean can = Fits.flowing(flowOn ? own : tracks) != null;
                flowB.setVisibility(can ? VISIBLE : GONE);
                if (can && !flowOn && !pick.active()) { flow(); adapter.notifyDataSetChanged(); }
            });
        });
        findFits();
    }
    private final ExecutorService extra = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-pa-extra"); t.setDaemon(true); return t; });

    /** Puts `tracks` into the flowing order when that is chosen and enough songs are measured. */
    private void flow() {
        own = new ArrayList<>(tracks);
        List<AudioPlayer.Track> l = kind == PLAYLIST && Fits.flows(a.jf, listId()) ? Fits.flowing(tracks) : null;
        flowOn = l != null;
        if (flowB != null) MusicUi.style(flowB, flowOn);
        if (l == null) return;
        tracks.clear();
        tracks.addAll(l);
    }

    private void findFits() {
        List<AudioPlayer.Track> l = new ArrayList<>(tracks);
        extra.execute(() -> {
            try {
                List<AudioPlayer.Track> r = Fits.find(a.jf, api, l);
                ui.post(() -> { if (!destroyed && !r.isEmpty()) { fits = r; drawFits(); } });
            } catch (Exception e) { android.util.Log.w("FireFree", "fits: " + e.getClass().getSimpleName()); } // the page works without it
        });
    }

    private void drawFits() {
        foot.removeAllViews();
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S3), Ui.dp(P.EDGE), Ui.dp(P.S1));
        head.addView(Ui.text(a, "Passt dazu", P.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView other = MusicUi.pill(a, "Andere vorschlagen", false);
        PhoneNowPlaying.tap(other, this::findFits);
        head.addView(other, new LinearLayout.LayoutParams(-2, Ui.dp(40)));
        foot.addView(head, new LinearLayout.LayoutParams(-1, -2));
        for (int i = 0; i < fits.size(); i++) {
            final int n = i;
            AudioPlayer.Track t = fits.get(i);
            LinearLayout r = new LinearLayout(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
            RoundImage pic = new RoundImage(a, Ui.dp(P.R_SMALL));
            Img.into(pic, MusicUi.pic(t.it, 88));
            r.addView(pic, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(LinearLayout.VERTICAL);
            tx.addView(MusicUi.text(a, t.title, P.T_BODY + 1, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
            tx.addView(MusicUi.text(a, t.artist, P.T_META, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
            xl.leftMargin = Ui.dp(P.GAP);
            r.addView(tx, xl);
            Ico add = round(Ico.PLUS);
            add.setContentDescription("„" + t.title + "“ zu dieser Playlist hinzufügen");
            PhoneNowPlaying.tap(add, () -> addFit(t));
            r.addView(add, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
            PhoneNowPlaying.tap(r, () -> ap.playList(new ArrayList<>(fits), n, false));
            foot.addView(r, new LinearLayout.LayoutParams(-1, Ui.dp(56)));
        }
    }

    private void addFit(AudioPlayer.Track t) {
        if (adding) return;
        adding = true;
        MusicApi.EDITS.execute(() -> {
            boolean ok = AlbumView.add(a, a.jf, item.optString("Id"), item.optString("Name"), java.util.Collections.singletonList(t.id()));
            ui.post(() -> {
                adding = false;
                if (destroyed || !ok) return;
                fits.remove(t);
                drawFits();
                load(); // with its place in the playlist
            });
        });
    }

    /** Covers of the rows below the first screen are fetched ahead (playlists and artists show one per row; an album has only its own). */
    private void prefetchCovers() {
        if (kind == ALBUM) return;
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < tracks.size() && seen.size() < 40; i++) {
            String url = MusicUi.pic(tracks.get(i).it, 88).url;
            if (url != null && seen.add(url) && i >= 8) Img.get(a, url, b -> {});
        }
    }

    private LinearLayout albumRow(LinearLayout hd, String title) {
        LinearLayout sec = new LinearLayout(a);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setClipChildren(false);
        sec.setVisibility(GONE);
        TextView al = Ui.text(a, title, P.T_ROW, Ui.TEXT, Ui.BOLD);
        sec.addView(al, new LinearLayout.LayoutParams(-1, -2));
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.topMargin = Ui.dp(P.GAP);
        hl.leftMargin = hl.rightMargin = -Ui.dp(P.EDGE); // the row runs to the screen edges
        sec.addView(hs, hl);
        row.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        LinearLayout.LayoutParams asl = new LinearLayout.LayoutParams(-1, -2);
        asl.topMargin = Ui.dp(P.S3);
        hd.addView(sec, asl);
        return sec;
    }

    private void fillAlbums(LinearLayout sec, List<JSONObject> albums) {
        LinearLayout row = (LinearLayout) ((HorizontalScrollView) sec.getChildAt(1)).getChildAt(0);
        row.removeAllViews();
        if (albums.isEmpty()) return;
        int size = 132;
        for (JSONObject al : albums) {
            Jf.Item it = Jf.item(al);
            LinearLayout card = new LinearLayout(a);
            card.setOrientation(LinearLayout.VERTICAL);
            RoundImage c = new RoundImage(a, Ui.dp(P.R_CARD));
            Img.into(c, MusicUi.pic(it, size * 2));
            card.addView(c, new LinearLayout.LayoutParams(Ui.dp(size), Ui.dp(size)));
            TextView n = MusicUi.text(a, it.name, P.T_BODY - 1, Ui.TEXT, Ui.MEDIUM);
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(Ui.dp(size), -2);
            nl.topMargin = Ui.dp(P.S1);
            card.addView(n, nl);
            String sub = it.year > 0 ? String.valueOf(it.year) : sec == guestSec ? it.artist : null;
            if (sub != null) card.addView(MusicUi.text(a, sub, P.T_CAPTION, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(Ui.dp(size), -2));
            PhoneNowPlaying.tap(card, () -> a.push(new PhoneAlbum(a, ALBUM, al)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (row.getChildCount() > 0) lp.leftMargin = Ui.dp(P.GAP);
            row.addView(card, lp);
        }
        sec.setVisibility(VISIBLE);
    }

    // ------------------------------------------------------------------ actions
    private int wish = -1; // Abspielen (0) / Zufall (1) tapped before the tracks arrived: runs when they are there

    /** Playlists and the liked songs remember how they are shuffled; null = an album, an artist, a mix. */
    private String listId() { return kind == LIKED ? "liked" : kind == PLAYLIST ? item.optString("Id") : null; }

    private Ico shuffle; // playlists only

    private void playAll(boolean shuffle) {
        if (tracks.isEmpty()) { wish = shuffle ? 1 : 0; PhoneTrackMenu.say(a, "Lädt noch …"); return; }
        if (listId() != null) ap.playFrom(listId(), new ArrayList<>(tracks), -1, s -> PhoneTrackMenu.say(a, s));
        else ap.playList(new ArrayList<>(tracks), shuffle ? -1 : 0, shuffle);
    }

    /** The tracks of this page as download entries (empty until the list is loaded). */
    private List<DownloadLogic.Entry> downloadEntries() {
        List<DownloadLogic.Entry> l = new ArrayList<>();
        for (AudioPlayer.Track t : tracks) l.add(Downloads.of(t));
        return l;
    }

    private void queueAll() {
        if (tracks.isEmpty()) { PhoneTrackMenu.say(a, "Lädt noch …"); return; }
        ap.addAll(new ArrayList<>(tracks));
        PhoneTrackMenu.say(a, "Zur Warteschlange hinzugefügt");
        plus.setKind(Ico.CHECK);
        ui.postDelayed(() -> plus.setKind(Ico.PLUS), 1800);
    }

    // ------------------------------------------------------------------ track list
    // ---- playlists: drag a song by the handle on the right
    private int dragFrom = -1, dragAt = -1, edits;
    private float dragY;
    private final Runnable dragScroll = new Runnable() {
        @Override public void run() {
            if (dragAt < 0) return;
            int edge = Ui.dp(110), by = dragY < edge ? -Ui.dp(9) : dragY > list.getHeight() - P.pageEnd() - Ui.dp(40) ? Ui.dp(9) : 0;
            if (by != 0) { list.scrollListBy(by); dragTo(); }
            list.postOnAnimation(this);
        }
    };

    private static String entryOf(AudioPlayer.Track t) { return t.raw == null ? "" : t.raw.optString("PlaylistItemId"); }

    /** The list sees the finger first, because its rows are reused and redrawn while a song moves. */
    private boolean sort(ListView l, android.view.MotionEvent e) {
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN: {
                if (kind != PLAYLIST || flowOn || pick.active() || e.getX() < l.getWidth() - Ui.dp(P.EDGE + 36)) return false;
                int i = l.pointToPosition(l.getWidth() / 2, (int) e.getY()) - l.getHeaderViewsCount();
                if (i < 0 || i >= tracks.size() || entryOf(tracks.get(i)).isEmpty()) return false;
                dragFrom = dragAt = i;
                dragY = e.getY();
                l.getParent().requestDisallowInterceptTouchEvent(true);
                l.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                adapter.notifyDataSetChanged();
                l.postOnAnimation(dragScroll);
                return true;
            }
            case android.view.MotionEvent.ACTION_MOVE:
                if (dragAt < 0) return false;
                dragY = e.getY();
                dragTo();
                return true;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL: {
                if (dragAt < 0) return false;
                int from = dragFrom, to = dragAt;
                dragFrom = dragAt = -1;
                adapter.notifyDataSetChanged();
                if (from != to) saveOrder(tracks.get(to), from, to);
                return true;
            }
            default: return dragAt >= 0;
        }
    }

    private void dragTo() {
        int i = list.pointToPosition(list.getWidth() / 2, (int) dragY) - list.getHeaderViewsCount();
        if (i < 0 || i >= tracks.size() || i == dragAt) return;
        tracks.add(i, tracks.remove(dragAt));
        dragAt = i;
        adapter.notifyDataSetChanged();
    }

    private void saveOrder(AudioPlayer.Track t, int from, int to) {
        final String id = item.optString("Id");
        edits++;
        MusicApi.EDITS.execute(() -> {
            try {
                api.movePlaylistEntry(id, entryOf(t), to);
                api.dc().remove(api.pageKey(kind, id));
            } catch (Exception e) {
                ui.post(() -> {
                    if (tracks.remove(t)) { tracks.add(Math.min(from, tracks.size()), t); adapter.notifyDataSetChanged(); }
                    PhoneTrackMenu.say(a, "Das darfst du hier nicht oder der Server antwortet nicht.");
                });
            }
        });
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return tracks.size(); }
        @Override public Object getItem(int i) { return tracks.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            Row r = v instanceof Row ? (Row) v : new Row();
            r.bind(tracks.get(i), i);
            return r;
        }
    }

    private final class Row extends LinearLayout {
        final FrameLayout lead;
        final TextView num, name, sub, dur;
        final Ico now;
        final DlButton saved;
        final RoundImage pic;
        PhoneNowIcon grip;
        int index;

        Row() {
            super(a);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
            boolean nums = kind == ALBUM;
            lead = new FrameLayout(a);
            num = Ui.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
            num.setGravity(Gravity.CENTER);
            lead.addView(num, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            now = new Ico(a, Ico.PLAY, 14);
            now.setVisibility(GONE);
            lead.addView(now, new FrameLayout.LayoutParams(-1, -1));
            pic = new RoundImage(a, Ui.dp(P.R_SMALL));
            if (nums) addView(lead, new LayoutParams(Ui.dp(28), Ui.dp(44)));
            else addView(pic, new LayoutParams(Ui.dp(44), Ui.dp(44)));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(VERTICAL);
            name = MusicUi.text(a, "", P.T_BODY + 1, Ui.TEXT, Ui.MEDIUM);
            sub = MusicUi.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
            tx.addView(name, new LayoutParams(-1, -2));
            tx.addView(sub, new LayoutParams(-1, -2));
            LayoutParams xl = new LayoutParams(0, -2, 1f);
            xl.leftMargin = Ui.dp(P.GAP);
            addView(tx, xl);
            saved = DlButton.mark(a, 16); // downloaded: small green check
            LayoutParams sdl = new LayoutParams(Ui.dp(16), Ui.dp(16));
            sdl.rightMargin = Ui.dp(P.S1);
            addView(saved, sdl);
            dur = Ui.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
            dur.setGravity(Gravity.END);
            addView(dur, new LayoutParams(-2, -2));
            if (kind == PLAYLIST) {
                grip = new PhoneNowIcon(a, PhoneNowIcon.HANDLE, 20);
                grip.setColor(0x99FFFFFF);
                grip.setContentDescription("Verschieben");
                LayoutParams gl = new LayoutParams(Ui.dp(28), Ui.dp(56));
                gl.leftMargin = Ui.dp(P.S1);
                addView(grip, gl);
            }
            setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, Ui.dp(56)));
            PhoneNowPlaying.tap(this, () -> {
                if (pick.active()) { pick.toggle(index); return; }
                AudioPlayer.Track cur = ap.current();
                if (cur != null && cur.id().equals(tracks.get(index).id())) { ap.toggle(); return; } // the playing row: pause / resume
                if (listId() != null) ap.playFrom(listId(), new ArrayList<>(tracks), index, s -> PhoneTrackMenu.say(a, s));
                else ap.playList(new ArrayList<>(tracks), index, ap.shuffle()); // keeps shuffle as it is
            });
            PhoneSwipe.queue(this, () -> { // swipe right = into the queue; with nothing playing it just plays
                AudioPlayer.Track t = tracks.get(index);
                if (ap.hasTrack()) ap.addToQueue(t); else ap.playList(new ArrayList<>(tracks), index, false);
            });
            setOnLongClickListener(v -> { // long press = the track menu (Als Nächstes, Warteschlange, Album, Künstler, Favorit, Radio)
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                if (pick.active()) { pick.toggle(index); return true; }
                final int at = index;
                AudioPlayer.Track t = tracks.get(index);
                String entry = kind != PLAYLIST || t.raw == null ? "" : t.raw.optString("PlaylistItemId");
                PhoneTrackMenu.show(a, t, true, null, s -> {
                    s.row(PhoneNowIcon.QUEUE, "Auswählen", null, () -> pick.toggle(at));
                    if (!entry.isEmpty()) s.row(PhoneNowIcon.CLOSE, "Aus dieser Playlist entfernen", null, () -> Overlays.confirm(a, a, "„" + t.title + "“ entfernen?", "Entfernen", () -> MusicApi.EDITS.execute(() -> {
                    try {
                        a.jf.http("DELETE", "/Playlists/" + item.optString("Id") + "/Items?entryIds=" + java.net.URLEncoder.encode(entry, "UTF-8"), null);
                        api.dc().remove(api.pageKey(kind, item.optString("Id")));
                        ui.post(() -> { edits++; dragFrom = dragAt = -1; own.remove(t); if (tracks.remove(t)) adapter.notifyDataSetChanged(); PhoneTrackMenu.say(a, "Aus der Playlist entfernt"); });
                    } catch (Exception e) { ui.post(() -> PhoneTrackMenu.say(a, "Das darfst du hier nicht oder der Server antwortet nicht.")); }
                })));
                });
                return true;
            });
        }

        void bind(AudioPlayer.Track t, int i) {
            pick.paint(this, i);
            index = i;
            if (grip != null) grip.setVisibility(flowOn ? GONE : VISIBLE); // places on the server are those of its own order
            setBackgroundColor(i == dragAt ? 0x26FFFFFF : 0);
            if (kind == ALBUM) num.setText(String.valueOf(t.it.episode > 0 ? t.it.episode : i + 1));
            else Img.into(pic, MusicUi.pic(t.it, 88));
            name.setText(t.title);
            String s = kind == ALBUM ? "" : t.artist.isEmpty() ? t.album : t.album.isEmpty() ? t.artist : t.artist + " · " + t.album;
            sub.setText(s);
            sub.setVisibility(s.isEmpty() ? GONE : VISIBLE);
            dur.setText(t.runMs > 0 ? AudioLogic.clock(t.runMs) : "");
            saved.bindOne(t.id());
            AudioPlayer.Track cur = ap.current();
            boolean on = cur != null && cur.id().equals(t.id());
            name.setTextColor(on ? 0xFFFFFFFF : Ui.TEXT);
            now.setVisibility(on && kind == ALBUM ? VISIBLE : GONE);
            num.setVisibility(on && kind == ALBUM ? INVISIBLE : VISIBLE);
        }
    }

    /** The violet Lieblingssongs gradient (also the tile in the library). */
    static android.graphics.drawable.GradientDrawable likedTile(float radiusPx) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[] {0xFF4B2BE0, 0xFF8E7CF0, 0xFFC4E8E0});
        g.setCornerRadius(radiusPx);
        return g;
    }
}
