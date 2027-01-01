package de.firefree.player;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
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
 * Album, artist or playlist page (opens over the music page; not in the preview, built from its blocks: hero with cover and the
 * three round/pill buttons, a "Alben" row for artists, and the track list in the look of the queue rows). OK on a track plays the
 * list from that track.
 */
final class AlbumView extends FrameLayout {
    /** What the page needs of its screen (MusicView or TvLibraryView): navigation, the player, closing and opening further pages. */
    interface Host {
        Nav nav();
        /** Header tab this page belongs to (MusicView 3, TvLibraryView 4). */
        int tab();
        AudioPlayer ap();
        void closeDetail();
        void openAlbum(JSONObject al);
        void openArtist(JSONObject ar);
    }

    static final int ALBUM = 0, ARTIST = 1, PLAYLIST = 2, LIKED = 3, MIX = 4; // same numbers as PhoneAlbum (MusicApi.pageJson)

    private final Activity act;
    private final Jf jf;
    private final MusicApi api;
    private final AudioPlayer ap;
    private final Host host;
    private final int kind;
    private final JSONObject item;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-album-net"); t.setDaemon(true); return t; });
    private final Page page;
    private final Header header;
    private final Dpad.Line headLine = new Dpad.Line(), heroLine = new Dpad.Line();
    private final Dpad.Rows rows;
    private final LinearLayout heroBox;
    private final TextView title, who, meta, info, msg, listLabel;
    private final MusicUi.Amb amb;
    private LinearLayout cols; // the column titles above the songs
    private final RoundImage cover;
    private final Ico plus;
    private final LinearLayout albumsSec, guestSec;
    private Dpad.Lazy lazy;
    private final List<AudioPlayer.Track> tracks = new ArrayList<>();
    private List<AudioPlayer.Track> own = new ArrayList<>(); // the server's order while `tracks` flows
    private boolean flowOn, asked;
    private TextView flowB; // "Fließend"
    private Ico shuf;
    private LinearLayout fitsBox;
    private List<AudioPlayer.Track> fits = new ArrayList<>();
    private final List<Dpad.Line> fitLines = new ArrayList<>();
    private boolean destroyed;
    private JSONObject details; // genres and description, loaded after the songs
    private View lastFocus;

    AlbumView(Activity a, Jf jf, MusicApi api, AudioPlayer ap, Host host, int kind, JSONObject item) {
        super(a);
        act = a;
        this.jf = jf;
        this.api = api;
        this.ap = ap;
        this.host = host;
        this.kind = kind;
        this.item = item;
        setBackgroundColor(Ui.BG);
        setClipChildren(false);

        amb = new MusicUi.Amb(a); // glow in the colour of the cover
        amb.setAlpha(0f);
        addView(amb, new LayoutParams(-1, -1));

        page = new Page(a);
        page.content.setPadding(0, 0, 0, Ui.dp(Dim.MINI_CLEAR));
        addView(page, new LayoutParams(-1, -1));
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> windowPics());

        View top = new View(a);
        page.content.addView(top, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.HEADER)));

        // ---- hero
        FrameLayout hero = new FrameLayout(a);
        hero.setClipChildren(false);
        page.content.addView(hero, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.COVER_PAGE + Dim.S4)));
        Jf.Item it = Jf.item(item);
        cover = new RoundImage(a, Ui.dp(kind == ARTIST ? Dim.COVER_PAGE / 2f : Dim.R_PANEL));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.dp(Dim.COVER_PAGE), Ui.dp(Dim.COVER_PAGE), Gravity.START | Gravity.CENTER_VERTICAL);
        cp.leftMargin = Ui.dp(Dim.EDGE);
        hero.addView(cover, cp);
        loadCover(it);
        heroBox = new LinearLayout(a);
        heroBox.setOrientation(LinearLayout.VERTICAL);
        heroBox.setClipChildren(false);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(Ui.dp(Ui.W - (Dim.EDGE + Dim.COVER_PAGE + Dim.S3) - Dim.EDGE), -2, Gravity.START | Gravity.CENTER_VERTICAL);
        hp.leftMargin = Ui.dp(Dim.EDGE + Dim.COVER_PAGE + Dim.S3);
        hero.addView(heroBox, hp);
        TextView kindLabel = MusicUi.text(a, kind == ALBUM ? "ALBUM" : kind == ARTIST ? "KÜNSTLER" : kind == MIX ? "MIX" : "PLAYLIST", Dim.T_META, 0xFF9A9AA2, Ui.BOLD);
        kindLabel.setLetterSpacing(.06f);
        heroBox.addView(kindLabel, new LinearLayout.LayoutParams(-1, -2));
        title = MusicUi.text(a, it.name, Dim.T_PAGE, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(Dim.S0);
        heroBox.addView(title, tl);
        who = MusicUi.text(a, kind == ALBUM && it.artist != null ? it.artist : "", Dim.T_LEAD, 0xFFD0D0D6, Ui.REGULAR);
        heroBox.addView(who, new LinearLayout.LayoutParams(-1, -2));
        meta = MusicUi.text(a, kind == ALBUM ? AudioLogic.albumLine(it.year, item.optInt("ChildCount"), item.optLong("RunTimeTicks") / Lyrics.MS) : "", Dim.T_META, 0xFF9A9AA2, Ui.REGULAR);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, -2);
        ml.topMargin = Ui.dp(Dim.S0);
        heroBox.addView(meta, ml);
        info = Ui.text(a, "", Dim.T_META, Dim.INK3, Ui.REGULAR); // genre, quality, description
        info.setMaxLines(2);
        info.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.setVisibility(GONE);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dp(Dim.HERO_TEXT_W + Dim.SQUARE), -2);
        il.topMargin = Ui.dp(Dim.S0);
        heroBox.addView(info, il);
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        btns.setClipChildren(false);
        LinearLayout play = new LinearLayout(a);
        play.setGravity(Gravity.CENTER);
        play.setPadding(Ui.dp(Dim.S3), 0, Ui.dp(Dim.S3), 0);
        play.setBackground(Ui.box(0xFFFFFFFF, Dim.CTA / 2f, 0, 0));
        Ico pi = new Ico(a, Ico.PLAY, Dim.S2);
        pi.setColor(0xFF000000);
        play.addView(pi, new LinearLayout.LayoutParams(Ui.dp(Dim.S2), Ui.dp(Dim.S2)));
        TextView pt = playText = Ui.text(a, "Abspielen", Dim.T_BODY, 0xFF000000, Ui.BOLD);
        LinearLayout.LayoutParams ptl = new LinearLayout.LayoutParams(-2, -2);
        ptl.leftMargin = Ui.dp(Dim.S1);
        play.addView(pt, ptl);
        Focus.make(play, Dim.CTA / 2f);
        Press.click(play, Focus.SCALE, .94f, () -> playAll(false));
        btns.addView(play, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTA)));
        Ico sh = MusicUi.round(a, Ico.SHUFFLE, Dim.CTRL, Dim.ICON, false);
        if (listId() == null) Press.click(sh, Focus.SCALE, .94f, () -> playAll(true));
        else {
            MusicUi.shuffleLook(sh, ap.listMode(listId()));
            Press.click(sh, Focus.SCALE, .94f, () -> { ap.cycleListMode(listId(), s -> say(a, s)); MusicUi.shuffleLook(sh, ap.listMode(listId())); });
        }
        shuf = sh;
        plus = MusicUi.round(a, Ico.PLUS, Dim.CTRL, Dim.ICON, false);
        Press.click(plus, Focus.SCALE, .94f, this::queueAll);
        for (View v : new View[] {sh, plus}) {
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
            rp.leftMargin = Ui.dp(Dim.S1);
            btns.addView(v, rp);
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.topMargin = Ui.dp(Dim.S2);
        heroBox.addView(btns, bp);
        heroLine.v.add(play);
        heroLine.v.add(sh);
        heroLine.v.add(plus);
        if (kind == PLAYLIST) {
            flowB = MusicUi.pill(a, "Fließend", false);
            flowB.setVisibility(GONE);
            Press.click(flowB, Focus.SCALE, .94f, () -> {
                if (moving >= 0) return;
                Fits.flows(jf, ap, listId(), !flowOn);
                MusicUi.shuffleLook(shuf, ap.listMode(listId()));
                rebuild();
            });
            LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
            fl.leftMargin = Ui.dp(Dim.S1);
            btns.addView(flowB, fl);
            heroLine.v.add(flowB);
        }
        heroLine.onEnter = () -> page.glideTo(0);

        // ---- artist: albums row
        rows = new Dpad.Rows(page, Ui.dp(Dim.HEADER + Dim.S2), Ui.dp(Dim.EDGE));
        albumsSec = albumRow("Alben");
        guestSec = albumRow("Auftritte");

        listLabel = Ui.text(a, "Titel", Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        listLabel.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.EDGE), Ui.dp(Dim.S1));
        listLabel.setVisibility(GONE);
        page.content.addView(listLabel, new LinearLayout.LayoutParams(-1, -2));

        msg = Ui.text(a, "Lädt …", Dim.T_BODY, Dim.INK3, Ui.REGULAR);
        Spinner.onLoadingText(msg);
        msg.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), 0, 0);
        page.content.addView(msg, new LinearLayout.LayoutParams(-1, -2));

        // ---- header with a back button
        header = new Header(a, true, host.tab(), new Header.Cb() {
            @Override public void tab(int i) { if (i == host.tab()) host.closeDetail(); else if (host.nav() != null) host.nav().goTab(i); }
            @Override public void search() { if (host.nav() != null) host.nav().openSearch(); }
            @Override public void avatar() { if (host.nav() != null) host.nav().showOverlay(Overlays.account(act, jf, host.nav())); }
            @Override public void back() { host.closeDetail(); }
        });
        addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        header.bind(headLine.v);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> { header.setHidden(y > Ui.dp(Dim.S4)); windowPics(); });

        load();
    }

    private void loadCover(Jf.Item it) {
        if (kind == MIX) { cover.setForeground( /* over its grey placeholder */ PhoneAlbum.mixTile(item.optInt("Mix"), Ui.dp(Dim.R_PANEL))); return; }
        if (kind >= PLAYLIST && it.primaryTag == null) { // no own picture: the first track's album cover (set when the tracks are there)
            return;
        }
        coverPic(MusicUi.pic(it, Dim.COVER_PAGE));
    }

    private void coverPic(Jf.Pic pic) {
        Img.into(cover, pic);
        if (pic != null) Img.get(act, pic.url, b -> {
            if (b == null || destroyed) return;
            amb.set(MusicUi.accent(b));
            amb.animate().alpha(1f).setDuration(400);
        });
    }

    /** Second text line of the head: what the songs and the server know about this album or playlist. */
    private void facts(JSONObject d) {
        List<String> parts = new ArrayList<>(), names = new ArrayList<>(), badges = new ArrayList<>();
        for (AudioPlayer.Track t : tracks) { names.add(t.artist); badges.add(t.badge()); }
        if (kind != ALBUM && kind != ARTIST) who.setText(AudioLogic.artistsLine(names));
        org.json.JSONArray g = d == null ? null : d.optJSONArray("Genres");
        for (int i = 0; g != null && i < Math.min(3, g.length()); i++) parts.add(g.optString(i));
        String q = AudioLogic.sameQuality(badges), about = d == null ? "" : d.optString("Overview").replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
        if (!q.isEmpty()) parts.add(q);
        String s = String.join(" · ", parts);
        if (!about.isEmpty() && !about.equals("null")) s += (s.isEmpty() ? "" : "\n") + about;
        info.setText(s);
        info.setMaxLines(about.isEmpty() ? 1 : 3);
        info.setVisibility(s.isEmpty() ? GONE : VISIBLE);
    }

    /** One cell of the song table: fixed width, so every row lines up. */
    private TextView cell(LinearLayout row, String s, int dp, boolean end) {
        TextView v = MusicUi.text(act, s, Dim.T_META, Dim.INK3, Ui.REGULAR);
        if (end) v.setGravity(Gravity.END);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Ui.dp(dp), -2);
        l.leftMargin = Ui.dp(Dim.S2);
        row.addView(v, l);
        return v;
    }

    private LinearLayout columnTitles() {
        LinearLayout c = new LinearLayout(act);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S2), Ui.dp(Dim.S1));
        TextView n = MusicUi.text(act, "#", Dim.T_META, Dim.INK3, Ui.REGULAR);
        n.setGravity(Gravity.CENTER);
        c.addView(n, new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), -2));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S1H);
        c.addView(MusicUi.text(act, "Titel", Dim.T_META, Dim.INK3, Ui.REGULAR), tl);
        if (kind != ALBUM) cell(c, "Album", Dim.COL_ALBUM, false);
        cell(c, "Qualität", Dim.COL_QUALITY, false);
        cell(c, "Dauer", Dim.COL_TIME, true);
        return c;
    }

    // ------------------------------------------------------------------ data
    private TextView playText;
    private boolean failed; // nothing came: the play button asks again

    private void load() {
        final String id = item.optString("Id");
        io.execute(() -> {
            try {
                List<JSONObject> t = kind == ALBUM ? api.albumTracks(id) : kind == PLAYLIST ? api.playlistTracks(id) : kind >= LIKED ? MusicApi.items(new JSONObject(api.pageJson(kind, id)).optJSONArray("t")) : api.artistTracks(id);
                List<JSONObject> albums = kind == ARTIST ? api.artistAlbums(id) : new ArrayList<JSONObject>();
                ui.post(() -> { if (!destroyed) show(t, albums); });
                if (kind == ALBUM || kind == PLAYLIST) try {
                    JSONObject d = api.detail(id);
                    ui.post(() -> { if (!destroyed) facts(details = d); });
                } catch (Exception ignored) {} // the page works without it
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed) { failed = true; msg.setText(Jf.netError(e)); playText.setText("Erneut versuchen"); } });
            }
        });
    }

    private void show(List<JSONObject> t, List<JSONObject> albums) {
        tracks.clear();
        long ms = 0;
        for (JSONObject o : t) { AudioPlayer.Track tr = AudioPlayer.Track.of(o); tracks.add(tr); ms += tr.runMs; }
        flow();
        if (kind >= PLAYLIST) {
            meta.setText(AudioLogic.albumLine(0, tracks.size(), ms));
            Jf.Item it = Jf.item(item);
            if (kind != MIX && it.primaryTag == null && !tracks.isEmpty()) coverPic(MusicUi.pic(tracks.get(0).it, Dim.COVER_PAGE));
        } else if (kind == ARTIST) {
            meta.setText(albums.size() + (albums.size() == 1 ? " Album" : " Alben") + " · " + tracks.size() + " Titel");
            who.setText("");
        } else if (meta.getText().length() == 0 || item.optInt("ChildCount") == 0) {
            Jf.Item it = Jf.item(item);
            meta.setText(AudioLogic.albumLine(it.year, tracks.size(), ms));
        }
        if (kind == ARTIST) {
            rows.rows.clear();
            fillAlbums(albumsSec, albums);
            fillAlbums(guestSec, MusicApi.guestAlbums(item.optString("Name"), t, albums));
        }
        msg.setVisibility(GONE);
        if (tracks.isEmpty()) {
            msg.setText(kind == LIKED ? "Noch keine Lieblingslieder." : kind == PLAYLIST ? "Diese Playlist ist leer." : "Keine Titel gefunden.");
            msg.setVisibility(VISIBLE);
            return;
        }
        if (autoLists == ap.lists) playAll(false);
        autoLists = -1;
        facts(details);
        listLabel.setVisibility(kind == ARTIST ? VISIBLE : GONE);
        if (cols == null) {
            cols = columnTitles();
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
            cl.leftMargin = cl.rightMargin = Ui.dp(Dim.EDGE);
            page.content.addView(cols, cl);
        }
        final boolean showAlbum = kind != ALBUM;
        boolean all = kind == ALBUM; // one song without a number: count the rows instead
        for (AudioPlayer.Track t1 : tracks) all &= t1.it.episode > 0;
        final boolean nums = all;
        lazy = new Dpad.Lazy(act, page, tracks.size(), 1, Ui.dp(Dim.S4 + Dim.S1), 0, Ui.dp(Dim.EDGE), Ui.dp(Dim.HEADER + Dim.S3), Ui.dp(Dim.MINI_H + Dim.S3), i -> {
            TrackRow r = new TrackRow(act, tracks.get(i), i, nums, showAlbum, 0);
            Press.click(r, 1f, .97f, () -> { if (listId() != null) ap.playFrom(listId(), new ArrayList<>(tracks), i, s -> say(act, s)); else ap.playList(new ArrayList<>(tracks), i, false); });
            r.setOnLongClickListener(v -> { trackMenu(act, jf, host, tracks.get(i), listRows(i), null); return true; }); // OK held
            return new Dpad.Cell(r, r);
        });
        page.content.addView(lazy.host, fitsBox == null ? -1 : page.content.indexOfChild(fitsBox), new LinearLayout.LayoutParams(-1, -2));
        lazy.window();
        View f = act.getCurrentFocus();
        if (f == null || !f.isAttachedToWindow()) firstFocus();
        if (kind != PLAYLIST || asked) return;
        asked = true;
        List<AudioPlayer.Track> l = new ArrayList<>(tracks);
        io.execute(() -> {
            Fits.measure(jf, l);
            ui.post(() -> {
                if (destroyed || moving >= 0) return;
                boolean can = Fits.flowing(flowOn ? own : tracks) != null;
                flowB.setVisibility(can ? VISIBLE : GONE);
                if (can && !flowOn && Fits.flows(jf, listId())) rebuild();
            });
        });
        findFits();
    }

    /** Puts `tracks` into the flowing order when that is chosen and enough songs are measured. */
    private void flow() {
        own = new ArrayList<>(tracks);
        List<AudioPlayer.Track> l = kind == PLAYLIST && Fits.flows(jf, listId()) ? Fits.flowing(tracks) : null;
        flowOn = l != null;
        if (flowB != null) MusicUi.style(flowB, flowOn);
        if (l == null) return;
        tracks.clear();
        tracks.addAll(l);
    }

    // ------------------------------------------------------------------ "Passt dazu"
    private void findFits() {
        List<AudioPlayer.Track> l = new ArrayList<>(tracks);
        io.execute(() -> {
            try {
                List<AudioPlayer.Track> r = Fits.find(jf, api, l);
                ui.post(() -> { if (!destroyed && !r.isEmpty()) { fits = r; drawFits(-1); } });
            } catch (Exception e) { android.util.Log.w("FireFree", "fits: " + e.getClass().getSimpleName()); } // the page works without it
        });
    }

    /** `at` >= 0: the focus goes to the plus of that line, -2: to "Andere vorschlagen". */
    private void drawFits(int at) {
        if (fitsBox == null) {
            fitsBox = new LinearLayout(act);
            fitsBox.setOrientation(LinearLayout.VERTICAL);
            fitsBox.setClipChildren(false);
            fitsBox.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S3), Ui.dp(Dim.EDGE), Ui.dp(Dim.MINI_H + Dim.S3));
            page.content.addView(fitsBox, new LinearLayout.LayoutParams(-1, -2));
        }
        fitsBox.removeAllViews();
        fitLines.clear();
        LinearLayout head = fitLine();
        head.addView(Ui.text(act, "Passt dazu", Dim.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView other = MusicUi.pill(act, "Andere vorschlagen", false);
        Press.click(other, Focus.SCALE, .94f, () -> { refocus = true; findFits(); });
        head.addView(other, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL)));
        fitLines.get(0).add(other);
        for (int i = 0; i < fits.size(); i++) {
            final int n = i;
            AudioPlayer.Track t = fits.get(i);
            LinearLayout line = fitLine();
            TrackRow r = new TrackRow(act, t, i, false, true, Dim.CTRL + Dim.S1);
            Press.click(r, 1f, .97f, () -> ap.playList(new ArrayList<>(fits), n, false));
            r.setOnLongClickListener(v -> { trackMenu(act, jf, host, t, null, null); return true; });
            line.addView(r, new LinearLayout.LayoutParams(0, -1, 1f));
            Ico add = MusicUi.round(act, Ico.PLUS, Dim.CTRL, Dim.ICON, false);
            add.setContentDescription("„" + t.title + "“ zu dieser Playlist hinzufügen");
            Press.click(add, Focus.SCALE, .94f, () -> addFit(t, n));
            LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
            al.leftMargin = Ui.dp(Dim.S1);
            line.addView(add, al);
            fitLines.get(n + 1).add(r).add(add);
            r.refresh();
        }
        if (refocus || at >= 0) {
            Dpad.Line to = fitLines.get(refocus ? 0 : Math.min(at + 1, fitLines.size() - 1));
            to.v.get(to.v.size() - 1).requestFocus();
        }
        refocus = false;
    }
    private boolean refocus, adding;

    private LinearLayout fitLine() {
        LinearLayout line = new LinearLayout(act);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setClipChildren(false);
        fitsBox.addView(line, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.S4 + Dim.S1)));
        Dpad.Line d = new Dpad.Line();
        d.onEnter = () -> page.glideTo(Math.max(0, fitsBox.getTop() + line.getTop() - page.getHeight() / 2));
        fitLines.add(d);
        return line;
    }

    private void addFit(AudioPlayer.Track t, int n) {
        if (adding) return;
        adding = true;
        final String id = item.optString("Id");
        MusicApi.EDITS.execute(() -> {
            boolean ok = add(act, jf, id, item.optString("Name"), java.util.Collections.singletonList(t.id()));
            List<JSONObject> l = null;
            if (ok) try { l = api.playlistTracks(id); } catch (Exception e) { /* the page shows it next time */ }
            List<JSONObject> now = l;
            ui.post(() -> {
                adding = false;
                if (destroyed || !ok) return;
                fits.remove(t);
                drawFits(n);
                if (now == null || moving >= 0) return;
                if (lazy != null) page.content.removeView(lazy.host);
                lazy = null;
                show(now, new ArrayList<>());
            });
        });
    }

    private LinearLayout albumRow(String title) {
        LinearLayout sec = new LinearLayout(act);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setClipChildren(false);
        sec.setVisibility(GONE);
        TextView al = Ui.text(act, title, Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        al.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.ROW_TITLE_GAP), Ui.dp(Dim.EDGE), 0);
        sec.addView(al, new LinearLayout.LayoutParams(-1, -2));
        FocusRow fr = new FocusRow(act, Ui.dp(Dim.EDGE), Ui.dp(Dim.EDGE));
        fr.items.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S3), Ui.dp(Dim.EDGE), Ui.dp(Dim.S3));
        sec.addView(fr, new LinearLayout.LayoutParams(-1, -2));
        page.content.addView(sec, new LinearLayout.LayoutParams(-1, -2));
        return sec;
    }

    private void fillAlbums(LinearLayout sec, List<JSONObject> albums) {
        if (albums.isEmpty()) return;
        FocusRow fr = (FocusRow) sec.getChildAt(1);
        Dpad.Rows.R r = new Dpad.Rows.R();
        r.section = sec;
        r.scroller = fr;
        for (JSONObject al : albums) {
            Jf.Item it = Jf.item(al);
            Dpad.Cell c = MusicUi.card(act, it, Dim.SQUARE, Dim.R_CARD, it.name, it.year > 0 ? String.valueOf(it.year) : sec == guestSec ? it.artist : null);
            Press.click(c.foc, Focus.SCALE, .94f, () -> host.openAlbum(al));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (fr.items.getChildCount() > 0) lp.leftMargin = Ui.dp(Dim.GAP);
            fr.items.addView(c.wrap, lp);
            r.wraps.add(c.wrap);
            r.foc.add(c.foc);
        }
        rows.rows.add(r);
        sec.setVisibility(VISIBLE);
    }

    // ------------------------------------------------------------------ actions
    /** Playlists and the liked songs remember how they are shuffled; null = an album, an artist, a mix. */
    private String listId() { return kind == LIKED ? "liked" : kind == PLAYLIST ? item.optString("Id") : null; }

    private int autoLists = -1; // >= 0: plays once loaded, unless another list was started meanwhile (AudioPlayer.lists)

    void playWhenLoaded() { autoLists = ap.lists; }

    private void playAll(boolean shuffle) {
        if (failed) { failed = false; playText.setText("Abspielen"); msg.setText("Lädt …"); load(); return; }
        if (tracks.isEmpty()) return;
        if (listId() != null) ap.playFrom(listId(), new ArrayList<>(tracks), -1, s -> say(act, s));
        else ap.playList(new ArrayList<>(tracks), shuffle ? -1 : 0, shuffle);
    }

    // ------------------------------------------------------------------ playlists: move and remove songs
    private int moving = -1, moveFrom; // the song picked up: up/down carry it, OK drops it, back puts it back
    private boolean dropArmed; // the OK that picked it up is still being released

    private List<Overlays.Row> listRows(int i) {
        final AudioPlayer.Track t = tracks.get(i);
        final String entry = kind != PLAYLIST || t.raw == null ? "" : t.raw.optString("PlaylistItemId"), id = item.optString("Id");
        if (entry.isEmpty()) return null;
        List<Overlays.Row> l = new ArrayList<>();
        if (!flowOn) l.add(new Overlays.Row("Verschieben", null, () -> ui.post(() -> { // places on the server are those of its own order
            if (lazy == null || lazy.cells[i] == null) return;
            moving = moveFrom = i;
            dropArmed = false;
            lazy.moved(i, i);
        })));
        l.add(new Overlays.Row("Aus dieser Playlist entfernen", null, () -> Overlays.confirm(act, host.nav(), "„" + t.title + "“ entfernen?", "Entfernen", () -> MusicApi.EDITS.execute(() -> {
            try {
                jf.http("DELETE", "/Playlists/" + id + "/Items?entryIds=" + java.net.URLEncoder.encode(entry, "UTF-8"), null);
                api.dc().remove(api.pageKey(PLAYLIST, id));
                ui.post(() -> {
                    if (!destroyed && tracks.remove(t)) { own.remove(t); rebuild(); }
                });
            } catch (Exception e) { ui.post(() -> say(act, "Das darfst du hier nicht oder der Server antwortet nicht.")); }
        }))));
        return l;
    }

    /** Builds the list again from `tracks`; a song being carried is put down where it is. */
    private void rebuild() {
        moving = -1;
        List<JSONObject> l = new ArrayList<>();
        for (AudioPlayer.Track x : flowOn ? own : tracks) l.add(x.raw);
        View had = act.getCurrentFocus();
        page.content.removeView(lazy.host);
        lazy = null;
        show(l, new ArrayList<>());
        if (had == null || !had.isAttachedToWindow()) firstFocus(); else had.requestFocus();
    }

    private void carry(int to) {
        if (to < 0 || to >= tracks.size()) return;
        int from = moving;
        java.util.Collections.swap(tracks, from, to);
        moving = to;
        lazy.moved(from, to);
    }

    /** Keys while a song is picked up. */
    boolean sortKey(android.view.KeyEvent e) {
        if (moving < 0) return false;
        int k = e.getKeyCode();
        boolean down = e.getAction() == android.view.KeyEvent.ACTION_DOWN, ok = k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER;
        if (down && k == android.view.KeyEvent.KEYCODE_DPAD_UP) carry(moving - 1);
        else if (down && k == android.view.KeyEvent.KEYCODE_DPAD_DOWN) carry(moving + 1);
        else if (down && (ok || k == android.view.KeyEvent.KEYCODE_BACK) && e.getRepeatCount() == 0) dropArmed = true;
        else if (!down && dropArmed && k == android.view.KeyEvent.KEYCODE_BACK) { while (moving != moveFrom) carry(moving + (moving < moveFrom ? 1 : -1)); drop(); }
        else if (!down && dropArmed && ok) drop();
        return true;
    }

    private void drop() {
        final int to = moving, from = moveFrom;
        final AudioPlayer.Track t = tracks.get(to);
        final String id = item.optString("Id");
        moving = -1;
        lazy.moved(to, to);
        if (to != from) MusicApi.EDITS.execute(() -> {
            try {
                api.movePlaylistEntry(id, t.raw.optString("PlaylistItemId"), to);
                api.dc().remove(api.pageKey(PLAYLIST, id));
            } catch (Exception e) {
                ui.post(() -> {
                    if (!destroyed && tracks.remove(t)) { tracks.add(Math.min(from, tracks.size()), t); rebuild(); } // the server kept the old order
                    say(act, "Das darfst du hier nicht oder der Server antwortet nicht.");
                });
            }
        });
    }

    private void queueAll() {
        if (tracks.isEmpty()) return;
        ap.addAll(new ArrayList<>(tracks));
        plus.setKind(Ico.CHECK);
        ui.postDelayed(() -> plus.setKind(Ico.PLUS), 1800);
    }

    // ------------------------------------------------------------------ track menu (like PhoneTrackMenu)
    private static void say(Activity a, String s) { android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_SHORT).show(); }

    private static List<AudioPlayer.Track> one(AudioPlayer.Track t) { List<AudioPlayer.Track> l = new ArrayList<>(); l.add(t); return l; }

    /** Menu of one track (OK held on a track row, "···" of Läuft gerade). `extra` rows come first; `beforeNav` runs before a page opens. */
    static void trackMenu(Activity act, Jf jf, Host host, AudioPlayer.Track t, List<Overlays.Row> extra, Runnable beforeNav) {
        final Nav nav = host.nav();
        if (nav == null) return;
        final AudioPlayer ap = host.ap();
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head(t.title));
        if (extra != null) rows.addAll(extra);
        if (t.isExternal()) { nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H)); return; } // radio / podcast: fake id, no Jellyfin actions
        rows.add(new Overlays.Row("Als Nächstes abspielen", null, () -> { if (ap.hasTrack()) ap.playNext(t); else ap.playList(one(t), 0, false); say(act, "Wird als Nächstes gespielt"); }));
        rows.add(new Overlays.Row("Zur Warteschlange hinzufügen", null, () -> { if (ap.hasTrack()) ap.addToQueue(t); else ap.playList(one(t), 0, false); say(act, "Zur Warteschlange hinzugefügt"); }));
        final String albumId = t.it.albumId, artistId = PhoneTrackMenu.artistId(t);
        if (albumId != null && !albumId.isEmpty()) rows.add(new Overlays.Row("Zum Album", null, () -> open(act, jf, host, ALBUM, albumId, beforeNav)));
        if (artistId != null) rows.add(new Overlays.Row("Zum Künstler", null, () -> open(act, jf, host, ARTIST, artistId, beforeNav)));
        rows.add(new Overlays.Row(PhoneFav.is(t) ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen", null, () -> PhoneFav.toggle(act, jf, t)));
        rows.add(new Overlays.Row("Zur Playlist hinzufügen", null, () -> pickPlaylist(act, jf, nav, java.util.Collections.singletonList(t.id()))));
        rows.add(new Overlays.Row("Radio starten", null, () -> radio(act, jf, ap, t)));
        nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
    }

    /** Fetches the album / artist item, then opens its page on the music screen. */
    private static void open(Activity act, Jf jf, Host host, int kind, String id, Runnable before) {
        new Thread(() -> {
            try {
                JSONObject o = new MusicApi(jf).detail(id);
                act.runOnUiThread(() -> { if (act.isDestroyed()) return; if (before != null) before.run(); if (kind == ALBUM) host.openAlbum(o); else host.openArtist(o); });
            } catch (Exception e) { act.runOnUiThread(() -> say(act, "Keine Verbindung zum Server.")); }
        }, "ff-menu").start();
    }

    private static void radio(Activity act, Jf jf, AudioPlayer ap, AudioPlayer.Track seed) {
        say(act, "Radio wird gestartet …");
        new Thread(() -> {
            List<AudioPlayer.Track> out = one(seed);
            try {
                java.util.Set<String> seen = new java.util.HashSet<>();
                seen.add(seed.id());
                for (JSONObject o : new MusicApi(jf).list("/Items/" + seed.id() + "/InstantMix?userId=" + jf.user() + "&Limit=50" + MusicApi.TRACKS))
                    if (seen.add(o.optString("Id"))) out.add(AudioPlayer.Track.of(o));
            } catch (Exception ignored) {}
            act.runOnUiThread(() -> { if (out.size() < 2) say(act, "Für diesen Titel gibt es kein Radio."); else if (!act.isDestroyed()) ap.playList(out, 0, false); });
        }, "ff-menu").start();
    }

    static void pickPlaylist(Activity act, Jf jf, Nav nav, List<String> ids) {
        new Thread(() -> {
            List<JSONObject> pl;
            try { pl = new MusicApi(jf).playlists(300); } catch (Exception e) { act.runOnUiThread(() -> say(act, "Keine Verbindung zum Server.")); return; }
            act.runOnUiThread(() -> {
                if (act.isDestroyed()) return;
                List<Overlays.Row> rows = new ArrayList<>();
                rows.add(Overlays.Row.head("Zur Playlist hinzufügen"));
                rows.add(new Overlays.Row("Neue Playlist", "+", () -> newPlaylist(act, jf, ids, null)));
                if (pl.isEmpty()) rows.add(new Overlays.Row("Keine Playlist vorhanden", null, null));
                for (JSONObject o : pl) {
                    final String id = o.optString("Id"), name = o.optString("Name");
                    rows.add(new Overlays.Row(name, o.optInt("ChildCount") + "", () -> addTo(act, jf, nav, id, name, ids)));
                }
                nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
            });
        }, "ff-menu").start();
    }

    /** Adds to a playlist; asks first when songs are already in it. */
    private static void addTo(Activity act, Jf jf, Nav nav, String id, String name, List<String> ids) {
        new Thread(() -> {
            try {
                List<String> fresh = AudioLogic.notIn(ids, new MusicApi(jf).playlistIds(id));
                int dup = ids.size() - fresh.size();
                if (dup == 0) { add(act, jf, id, name, ids); return; }
                act.runOnUiThread(() -> {
                    if (act.isDestroyed()) return;
                    List<Overlays.Row> rows = new ArrayList<>();
                    rows.add(Overlays.Row.head(AudioLogic.dupLine(dup, ids.size())));
                    if (!fresh.isEmpty()) rows.add(new Overlays.Row("Überspringen", null, () -> new Thread(() -> add(act, jf, id, name, fresh), "ff-menu").start()));
                    rows.add(new Overlays.Row("Trotzdem hinzufügen", null, () -> new Thread(() -> add(act, jf, id, name, ids), "ff-menu").start()));
                    rows.add(new Overlays.Row("Abbrechen", null, () -> {}));
                    nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
                });
            } catch (Exception e) { act.runOnUiThread(() -> say(act, "Hinzufügen hat nicht geklappt.")); }
        }, "ff-menu").start();
    }

    /** Off the main thread. */
    static boolean add(Activity act, Jf jf, String id, String name, List<String> ids) {
        try {
            MusicApi api = new MusicApi(jf);
            api.addToPlaylist(id, ids);
            api.dc().remove(api.pageKey(PLAYLIST, id));
            act.runOnUiThread(() -> say(act, "Zu \u201e" + name + "\u201c hinzugefügt"));
            return true;
        } catch (Exception e) { act.runOnUiThread(() -> say(act, "Hinzufügen hat nicht geklappt.")); return false; }
    }

    /** Asks for a name and creates a playlist with the tracks (ids may be empty); `done` runs on the main thread afterwards. */
    static android.app.Dialog asking; // the only dialog of the TV pages that is no TvKeyboard

    static void newPlaylist(Activity act, Jf jf, List<String> ids, Runnable done) {
        android.widget.EditText in = new android.widget.EditText(act);
        in.setHint("Name der Playlist");
        in.setSingleLine(true);
        int pad = Ui.dp(20);
        FrameLayout box = new FrameLayout(act);
        box.setPadding(pad, Ui.dp(Dim.S1), pad, 0);
        box.addView(in);
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(act, R.style.PlayerDialog)
                .setTitle("Neue Playlist").setView(box).setNegativeButton("Abbrechen", null).setPositiveButton("Erstellen", null).create();
        dlg.setOnDismissListener(x -> asking = null);
        asking = dlg;
        dlg.show();
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> { // set after show(): an empty name keeps the dialog open
            String name = in.getText().toString().trim();
            if (name.isEmpty()) { in.setError("Bitte einen Namen eingeben"); in.requestFocus(); return; }
            dlg.dismiss();
            new Thread(() -> {
                try {
                    MusicApi api = new MusicApi(jf);
                    api.createPlaylist(name, ids);
                    api.dc().remove(api.key("m", "m_lists"));
                    act.runOnUiThread(() -> { say(act, "Playlist \u201e" + name + "\u201c erstellt"); if (done != null) done.run(); });
                } catch (Exception e) { act.runOnUiThread(() -> say(act, "Erstellen hat nicht geklappt.")); }
            }, "ff-menu").start();
        });
        in.requestFocus();
    }

    /** The page kind of a tile's item (-1 = not a music tile). */
    static int kindOf(JSONObject o) {
        String type = o.optString("Type");
        if (o.has("Mix")) return MIX;
        if ("liked".equals(o.optString("Id"))) return LIKED;
        return type.equals("Playlist") ? PLAYLIST : type.equals("MusicAlbum") ? ALBUM : type.equals("MusicArtist") ? ARTIST : -1;
    }

    private static boolean tilesBusy; // main thread: a second press while the tracks load would start twice

    private static void withTracks(Activity act, Jf jf, JSONObject o, int kind, java.util.function.Consumer<List<AudioPlayer.Track>> done) {
        if (tilesBusy) return;
        tilesBusy = true;
        say(act, "Lädt …");
        final String id = o.optString("Id");
        new Thread(() -> {
            List<AudioPlayer.Track> l = new ArrayList<>();
            try {
                MusicApi api = new MusicApi(jf);
                String k = api.pageKey(kind, id), json = kind == MIX ? null : api.dc().get(k); // a mix is fresh every time
                if (json == null) { json = api.pageJson(kind, id); if (kind != MIX) api.dc().put(k, json); }
                for (JSONObject t : MusicApi.items(new JSONObject(json).optJSONArray("t"))) l.add(AudioPlayer.Track.of(t));
            } catch (Exception ignored) { /* empty list = message below */ }
            act.runOnUiThread(() -> { tilesBusy = false; if (act.isDestroyed()) return; if (l.isEmpty()) say(act, "Keine Verbindung zum Server."); else done.accept(l); });
        }, "ff-menu").start();
    }

    /** OK held on an album / artist / playlist / mix tile (like the phone's library menu): play, shuffle, next, queue. */
    static void tileMenu(Activity act, Jf jf, Nav nav, AudioPlayer ap, JSONObject o, Runnable edited) {
        final int kind = kindOf(o);
        if (kind < 0 || nav == null) return;
        final String name = o.optString("Name");
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head(name.isEmpty() ? "Lieblingslieder" : name));
        rows.add(new Overlays.Row("Abspielen", null, () -> withTracks(act, jf, o, kind, l -> { PhoneMusic.markSeen(jf, o.optString("Id")); ap.playList(l, 0, false); })));
        rows.add(new Overlays.Row("Zufällig", null, () -> withTracks(act, jf, o, kind, l -> { PhoneMusic.markSeen(jf, o.optString("Id")); ap.playList(l, (int) (Math.random() * l.size()), true); })));
        rows.add(new Overlays.Row("Als Nächstes", null, () -> withTracks(act, jf, o, kind, l -> {
            if (!ap.hasTrack()) ap.playList(l, 0, false);
            else for (int i = l.size() - 1; i >= 0; i--) ap.playNext(l.get(i)); // reversed: the first track ends up next
            say(act, "Wird als Nächstes gespielt");
        })));
        rows.add(new Overlays.Row("Zur Warteschlange", null, () -> withTracks(act, jf, o, kind, l -> { ap.addAll(l); say(act, "Zur Warteschlange hinzugefügt"); })));
        if (kind == PLAYLIST) rows.add(new Overlays.Row("Bearbeiten", null, () -> MusicExtras.playlist(act, jf, nav, o, x -> edited.run())));
        nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
    }

    // ------------------------------------------------------------------ host interface
    List<Dpad.Block> blocks() {
        List<Dpad.Block> l = new ArrayList<>();
        l.add(headLine);
        l.add(heroLine);
        if (rows.usable()) l.add(rows);
        if (lazy != null) l.add(lazy);
        l.addAll(fitLines);
        return l;
    }

    void firstFocus() { heroLine.v.get(0).requestFocus(); }

    void restoreFocus() {
        if (lastFocus != null && lastFocus.isAttachedToWindow()) lastFocus.requestFocus(); else firstFocus();
    }

    /** Another page opens on top: remember where focus was. */
    void parked() { View f = act.getCurrentFocus(); if (f != null) lastFocus = f; }

    void playingChanged() {
        for (Dpad.Line l : fitLines) if (l.v.get(0) instanceof TrackRow) ((TrackRow) l.v.get(0)).refresh();
        if (lazy == null) return;
        for (Dpad.Cell c : lazy.cells) if (c != null && c.foc instanceof TrackRow) ((TrackRow) c.foc).refresh();
    }

    /** Lazy rows bind, pictures near the screen load, far ones (and everything after a trim) are dropped. */
    void windowPics() {
        if (lazy != null) lazy.window();
        Windowing.runTree(page.content, page);
    }

    void trim() { Windowing.releaseAll(page.content); }

    void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    // ------------------------------------------------------------------ one track line
    private final class TrackRow extends LinearLayout {
        final AudioPlayer.Track t;
        final TextView num, name, sub;
        final Eq eq;
        final int index;
        final boolean numbers;
        final int room;

        /** `room`: dp left free at the end of the row for a button, which then stands in the column of the length. */
        TrackRow(Activity a, AudioPlayer.Track t, int index, boolean numbers, boolean album, int room) {
            super(a);
            this.room = room;
            this.t = t;
            this.index = index;
            this.numbers = numbers;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S2), 0);
            setFocusable(true);
            setClickable(true);
            setOnFocusChangeListener((v, f) -> setBackground(f && Focus.kb ? Ui.box(index == moving ? 0x40FFFFFF : 0x26FFFFFF, Dim.R_CARD, 0, 0) : null));
            FrameLayout lead = new FrameLayout(a);
            num = Ui.text(a, String.valueOf(numbers && t.it.episode > 0 ? t.it.episode : index + 1), Dim.T_META, Dim.INK3, Ui.REGULAR);
            num.setGravity(Gravity.CENTER);
            lead.addView(num, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            eq = new Eq(a);
            eq.setVisibility(GONE);
            lead.addView(eq, new FrameLayout.LayoutParams(Ui.dp(Dim.ICON), Ui.dp(Dim.ICON), Gravity.CENTER));
            addView(lead, new LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL)));
            if (!numbers) { // playlist / artist lists show the small cover instead of a number
                RoundImage c = MusicUi.cover(a, t.it, Dim.CTRL, Dim.R_SMALL);
                LayoutParams cl = new LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
                cl.leftMargin = Ui.dp(Dim.S1);
                addView(c, cl);
            }
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(VERTICAL);
            name = MusicUi.text(a, t.title, Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
            tx.addView(name, new LayoutParams(-1, -2));
            String s = album || !t.artist.equals(AlbumView.this.who.getText().toString()) ? t.artist : ""; // an album names only guests
            sub = MusicUi.text(a, s, Dim.T_META, Dim.INK3, Ui.REGULAR);
            if (!s.isEmpty()) tx.addView(sub, new LayoutParams(-1, -2));
            LayoutParams xl = new LayoutParams(0, -2, 1f);
            xl.leftMargin = Ui.dp(Dim.S1H);
            addView(tx, xl);
            if (album) cell(this, t.album, Dim.COL_ALBUM, false);
            cell(this, t.badge(), Dim.COL_QUALITY, false);
            cell(this, t.runMs > 0 && room == 0 ? AudioLogic.clock(t.runMs) : "", Dim.COL_TIME - room, true);
            refresh();
        }

        @Override protected void onMeasure(int w, int h) { super.onMeasure(MeasureSpec.makeMeasureSpec(Ui.dp(Ui.W - 2 * Dim.EDGE - room), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Ui.dp(Dim.S4), MeasureSpec.EXACTLY)); } // all rows equally long

        void refresh() {
            AudioPlayer.Track cur = ap.current();
            boolean now = cur != null && cur.id().equals(t.id());
            eq.setVisibility(now ? VISIBLE : GONE);
            eq.run(now && ap.wantsPlay());
            num.setVisibility(now ? INVISIBLE : VISIBLE);
            name.setTextColor(now ? 0xFFFFFFFF : Ui.TEXT);
        }
    }

    /** Three small bars that move while this track plays (drawn, 8 frames per second). */
    private static final class Eq extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean on;
        private final Runnable step = new Runnable() { @Override public void run() { if (!on) return; invalidate(); postDelayed(this, 125); } };
        Eq(android.content.Context c) { super(c); p.setColor(0xFFFFFFFF); }
        void run(boolean go) { if (go == on) { invalidate(); return; } on = go; removeCallbacks(step); if (go) post(step); invalidate(); }
        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(step); }
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (on) post(step); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), bw = w / 5f;
            long t = android.os.SystemClock.uptimeMillis();
            for (int i = 0; i < 3; i++) {
                float f = on ? .3f + .7f * (float) Math.abs(Math.sin(t / 260.0 + i * 1.7)) : .35f;
                c.drawRoundRect(i * 2 * bw, h * (1 - f), i * 2 * bw + bw, h, bw / 2, bw / 2, p);
            }
        }
    }
}
