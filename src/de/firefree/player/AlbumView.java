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
    static final int ALBUM = 0, ARTIST = 1, PLAYLIST = 2;

    private final Activity act;
    private final Jf jf;
    private final MusicApi api;
    private final AudioPlayer ap;
    private final MusicView host;
    private final int kind;
    private final JSONObject item;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-album-net"); t.setDaemon(true); return t; });
    private final Page page;
    private final Header header;
    private final Dpad.Line headLine = new Dpad.Line(), heroLine = new Dpad.Line();
    private final Dpad.Rows rows;
    private final LinearLayout heroBox;
    private final TextView title, who, meta, msg, listLabel;
    private final RoundImage cover;
    private final Ico plus;
    private final LinearLayout albumsSec;
    private Dpad.Lazy lazy;
    private final List<AudioPlayer.Track> tracks = new ArrayList<>();
    private boolean destroyed;
    private View lastFocus;

    AlbumView(Activity a, Jf jf, MusicApi api, AudioPlayer ap, MusicView host, int kind, JSONObject item) {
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

        page = new Page(a);
        page.content.setPadding(0, 0, 0, Ui.dp(Dim.MINI_CLEAR));
        addView(page, new LayoutParams(-1, -1));
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> windowPics());

        View top = new View(a);
        page.content.addView(top, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.HEADER)));

        // ---- hero
        FrameLayout hero = new FrameLayout(a);
        hero.setClipChildren(false);
        page.content.addView(hero, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.SQUARE + Dim.S4)));
        Jf.Item it = Jf.item(item);
        cover = new RoundImage(a, Ui.dp(kind == ARTIST ? Dim.SQUARE / 2f : Dim.R_PANEL));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.dp(Dim.SQUARE), Ui.dp(Dim.SQUARE), Gravity.START | Gravity.CENTER_VERTICAL);
        cp.leftMargin = Ui.dp(Dim.EDGE);
        hero.addView(cover, cp);
        loadCover(it);
        heroBox = new LinearLayout(a);
        heroBox.setOrientation(LinearLayout.VERTICAL);
        heroBox.setClipChildren(false);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(Ui.dp(Ui.W - (Dim.EDGE + Dim.SQUARE + Dim.S3) - Dim.EDGE), -2, Gravity.START | Gravity.CENTER_VERTICAL);
        hp.leftMargin = Ui.dp(Dim.EDGE + Dim.SQUARE + Dim.S3);
        hero.addView(heroBox, hp);
        TextView kindLabel = MusicUi.text(a, kind == ALBUM ? "ALBUM" : kind == ARTIST ? "KÜNSTLER" : "PLAYLIST", Dim.T_META, 0xFF9A9AA2, Ui.BOLD);
        kindLabel.setLetterSpacing(.06f);
        heroBox.addView(kindLabel, new LinearLayout.LayoutParams(-1, -2));
        title = MusicUi.text(a, it.name, Dim.T_PAGE, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(Dim.S0);
        heroBox.addView(title, tl);
        who = MusicUi.text(a, kind == ALBUM && it.artist != null ? it.artist : "", Dim.T_LEAD, 0xFFD6D6DC, Ui.REGULAR);
        heroBox.addView(who, new LinearLayout.LayoutParams(-1, -2));
        meta = MusicUi.text(a, kind == ALBUM ? AudioLogic.albumLine(it.year, item.optInt("ChildCount"), item.optLong("RunTimeTicks") / Lyrics.MS) : "", Dim.T_META, 0xFF9A9AA2, Ui.REGULAR);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, -2);
        ml.topMargin = Ui.dp(Dim.S0);
        heroBox.addView(meta, ml);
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
        TextView pt = Ui.text(a, "Abspielen", Dim.T_BODY, 0xFF000000, Ui.BOLD);
        LinearLayout.LayoutParams ptl = new LinearLayout.LayoutParams(-2, -2);
        ptl.leftMargin = Ui.dp(Dim.S1);
        play.addView(pt, ptl);
        Focus.make(play, Dim.CTA / 2f);
        Press.click(play, Focus.SCALE, .94f, () -> playAll(false));
        btns.addView(play, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTA)));
        Ico sh = MusicUi.round(a, Ico.SHUFFLE, Dim.CTRL, Dim.ICON, false);
        Press.click(sh, Focus.SCALE, .94f, () -> playAll(true));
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
        heroLine.onEnter = () -> page.smoothScrollTo(0, 0);

        // ---- artist: albums row
        rows = new Dpad.Rows(page, Ui.dp(Dim.HEADER + Dim.S2), Ui.dp(Dim.EDGE));
        albumsSec = new LinearLayout(a);
        albumsSec.setOrientation(LinearLayout.VERTICAL);
        albumsSec.setClipChildren(false);
        albumsSec.setVisibility(GONE);
        TextView al = Ui.text(a, "Alben", Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        al.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.ROW_TITLE_GAP), Ui.dp(Dim.EDGE), 0);
        albumsSec.addView(al, new LinearLayout.LayoutParams(-1, -2));
        FocusRow fr = new FocusRow(a, Ui.dp(Dim.EDGE), Ui.dp(Dim.EDGE));
        fr.items.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S3), Ui.dp(Dim.EDGE), Ui.dp(Dim.S3));
        albumsSec.addView(fr, new LinearLayout.LayoutParams(-1, -2));
        page.content.addView(albumsSec, new LinearLayout.LayoutParams(-1, -2));

        listLabel = Ui.text(a, "Titel", Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        listLabel.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.EDGE), Ui.dp(Dim.S1));
        listLabel.setVisibility(GONE);
        page.content.addView(listLabel, new LinearLayout.LayoutParams(-1, -2));

        msg = Ui.text(a, "Lädt …", Dim.T_BODY, MusicUi.INK3, Ui.REGULAR);
        msg.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), 0, 0);
        page.content.addView(msg, new LinearLayout.LayoutParams(-1, -2));

        // ---- header with a back button
        header = new Header(a, true, MusicView.TAB, new Header.Cb() {
            @Override public void tab(int i) { if (i == MusicView.TAB) host.closeDetail(); else if (host.nav != null) host.nav.goTab(i); }
            @Override public void search() { if (host.nav != null) host.nav.openSearch(); }
            @Override public void avatar() { if (host.nav != null) host.nav.showOverlay(Overlays.account(act, jf, host.nav)); }
            @Override public void back() { host.closeDetail(); }
        });
        addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        headLine.v.addAll(header.focusables);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> { header.setScrolled(y > Ui.dp(Dim.S4)); windowPics(); });

        load();
    }

    private void loadCover(Jf.Item it) {
        if (kind == PLAYLIST && it.primaryTag == null) { // no own picture: the first track's album cover (set when the tracks are there)
            return;
        }
        Img.into(cover, MusicUi.pic(it, Dim.SQUARE));
    }

    // ------------------------------------------------------------------ data
    private void load() {
        final String id = item.optString("Id");
        io.execute(() -> {
            try {
                List<JSONObject> t = kind == ALBUM ? api.albumTracks(id) : kind == PLAYLIST ? api.playlistTracks(id) : api.artistTracks(id);
                List<JSONObject> albums = kind == ARTIST ? api.artistAlbums(id) : new ArrayList<JSONObject>();
                ui.post(() -> { if (!destroyed) show(t, albums); });
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed) { msg.setText("Keine Verbindung zum Server."); } });
            }
        });
    }

    private void show(List<JSONObject> t, List<JSONObject> albums) {
        tracks.clear();
        long ms = 0;
        for (JSONObject o : t) { AudioPlayer.Track tr = AudioPlayer.Track.of(o); tracks.add(tr); ms += tr.runMs; }
        if (kind == PLAYLIST) {
            meta.setText(AudioLogic.albumLine(0, tracks.size(), ms));
            Jf.Item it = Jf.item(item);
            if (it.primaryTag == null && !tracks.isEmpty()) Img.into(cover, MusicUi.pic(tracks.get(0).it, Dim.SQUARE));
        } else if (kind == ARTIST) {
            meta.setText(albums.size() + (albums.size() == 1 ? " Album" : " Alben") + " · " + tracks.size() + " Titel");
            who.setText("");
        } else if (meta.getText().length() == 0 || item.optInt("ChildCount") == 0) {
            Jf.Item it = Jf.item(item);
            meta.setText(AudioLogic.albumLine(it.year, tracks.size(), ms));
        }
        if (kind == ARTIST) fillAlbums(albums);
        msg.setVisibility(GONE);
        if (tracks.isEmpty()) {
            msg.setText(kind == PLAYLIST ? "Diese Playlist ist leer." : "Keine Titel gefunden.");
            msg.setVisibility(VISIBLE);
            return;
        }
        listLabel.setVisibility(kind == ARTIST ? VISIBLE : GONE);
        final boolean showAlbum = kind != ALBUM;
        final boolean nums = kind == ALBUM;
        lazy = new Dpad.Lazy(act, page, tracks.size(), 1, Ui.dp(Dim.S4 + Dim.S1), 0, Ui.dp(Dim.EDGE), Ui.dp(Dim.HEADER + Dim.S3), Ui.dp(Dim.MINI_H + Dim.S3), i -> {
            TrackRow r = new TrackRow(act, tracks.get(i), i, nums, showAlbum);
            Press.click(r, 1f, .97f, () -> ap.playList(new ArrayList<>(tracks), i, false));
            return new Dpad.Cell(r, r);
        });
        page.content.addView(lazy.host, new LinearLayout.LayoutParams(-1, -2));
        lazy.window();
        View f = act.getCurrentFocus();
        if (f == null || !f.isAttachedToWindow()) firstFocus();
    }

    private void fillAlbums(List<JSONObject> albums) {
        if (albums.isEmpty()) return;
        FocusRow fr = (FocusRow) albumsSec.getChildAt(1);
        Dpad.Rows.R r = new Dpad.Rows.R();
        r.section = albumsSec;
        r.scroller = fr;
        for (JSONObject al : albums) {
            Jf.Item it = Jf.item(al);
            Dpad.Cell c = MusicUi.card(act, it, Dim.SQUARE, Dim.R_CARD, it.name, it.year > 0 ? String.valueOf(it.year) : null);
            Press.click(c.foc, Focus.SCALE, .94f, () -> host.openAlbum(al));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (fr.items.getChildCount() > 0) lp.leftMargin = Ui.dp(Dim.GAP);
            fr.items.addView(c.wrap, lp);
            r.wraps.add(c.wrap);
            r.foc.add(c.foc);
        }
        rows.rows.clear();
        rows.rows.add(r);
        albumsSec.setVisibility(VISIBLE);
    }

    // ------------------------------------------------------------------ actions
    private void playAll(boolean shuffle) {
        if (tracks.isEmpty()) return;
        ap.playList(new ArrayList<>(tracks), shuffle ? (int) (Math.random() * tracks.size()) : 0, shuffle);
    }

    private void queueAll() {
        if (tracks.isEmpty()) return;
        ap.addAll(new ArrayList<>(tracks));
        plus.setKind(Ico.CHECK);
        ui.postDelayed(() -> plus.setKind(Ico.PLUS), 1800);
    }

    // ------------------------------------------------------------------ host interface
    List<Dpad.Block> blocks() {
        List<Dpad.Block> l = new ArrayList<>();
        l.add(headLine);
        l.add(heroLine);
        if (rows.usable()) l.add(rows);
        if (lazy != null) l.add(lazy);
        return l;
    }

    void firstFocus() { heroLine.v.get(0).requestFocus(); }

    void restoreFocus() {
        if (lastFocus != null && lastFocus.isAttachedToWindow()) lastFocus.requestFocus(); else firstFocus();
    }

    /** Another page opens on top: remember where focus was. */
    void parked() { View f = act.getCurrentFocus(); if (f != null) lastFocus = f; }

    void playingChanged() {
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
        final TextView num, name, sub, dur;
        final Eq eq;
        final int index;
        final boolean numbers;

        TrackRow(Activity a, AudioPlayer.Track t, int index, boolean numbers, boolean album) {
            super(a);
            this.t = t;
            this.index = index;
            this.numbers = numbers;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S2), 0);
            setFocusable(true);
            setClickable(true);
            setOnFocusChangeListener((v, f) -> setBackground(f && Focus.kb ? Ui.box(0x26FFFFFF, Dim.R_CARD, 0, 0) : null));
            FrameLayout lead = new FrameLayout(a);
            num = Ui.text(a, numbers ? String.valueOf(t.it.episode > 0 ? t.it.episode : index + 1) : "", Dim.T_META, MusicUi.INK3, Ui.REGULAR);
            num.setGravity(Gravity.CENTER);
            lead.addView(num, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            eq = new Eq(a);
            eq.setVisibility(GONE);
            lead.addView(eq, new FrameLayout.LayoutParams(Ui.dp(Dim.ICON), Ui.dp(Dim.ICON), Gravity.CENTER));
            addView(lead, new LayoutParams(Ui.dp(numbers ? Dim.CTRL : Dim.S0), Ui.dp(Dim.CTRL)));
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
            String s = album ? (t.artist.isEmpty() ? t.album : t.album.isEmpty() ? t.artist : t.artist + " · " + t.album) : "";
            sub = MusicUi.text(a, s, Dim.T_META, MusicUi.INK3, Ui.REGULAR);
            if (!s.isEmpty()) tx.addView(sub, new LayoutParams(-1, -2));
            LayoutParams xl = new LayoutParams(0, -2, 1f);
            xl.leftMargin = Ui.dp(Dim.S1H);
            addView(tx, xl);
            dur = Ui.text(a, t.runMs > 0 ? AudioLogic.clock(t.runMs) : "", Dim.T_META, MusicUi.INK3, Ui.REGULAR);
            dur.setGravity(Gravity.END);
            addView(dur, new LayoutParams(Ui.dp(Dim.S4), -2));
            refresh();
        }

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
