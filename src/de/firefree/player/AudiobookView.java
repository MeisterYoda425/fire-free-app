package de.firefree.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Hörbücher" (preview frame "Fernseher · Hörbücher"): one row per book with cover, "Gelesen von …", chapter and time left, progress
 * bar and "Fortsetzen bei h:mm:ss". OK starts at the saved position (kept locally per book and by Jellyfin for one-file books).
 * Books: items of type AudioBook, or the top level of a library whose name contains "Hörbuch"; a folder is a book made of files
 * (the files are its chapters), a one-file book uses the chapters stored in the file.
 * Not part of the music preview: the sort menu offers four orders; "Angefangen" shows only books that were started and not finished.
 */
final class AudiobookView extends FrameLayout {
    /** A book card: cover (half a poster) plus padding; the row. */
    private static final int COVER_H = Dim.POSTER_H / 2, ROW_H = COVER_H + 2 * Dim.S1 + Dim.S0;
    static final String[] SORTS = {"Zuletzt gehört", "Titel A–Z", "Autor A–Z", "Neu hinzugefügt"};

    /** What the list shows per book. */
    static final class Book {
        JSONObject raw;
        String id, title, author, narrator;
        long totalMs, overallMs, lastTs;
        int index, chapters, chapterNow;
        boolean multi;
        long posMs;

        boolean started() { return overallMs > 0; }
        boolean finished() { return totalMs > 0 && overallMs >= totalMs - 30_000; }
        float frac() { return totalMs > 0 ? Math.min(1f, (float) overallMs / totalMs) : 0f; }
    }

    private final Activity act;
    private final Jf jf;
    private final MusicApi api;
    private final AudioPlayer ap;
    private final Nav nav;
    private final java.util.function.Consumer<List<View>> pillSink;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-books-net"); t.setDaemon(true); return t; });
    private final Page page;
    private final TextView msg;
    private final Dpad.Line empty = new Dpad.Line();
    private Dpad.Lazy lazy;
    private final Dpad.Block block = new BooksBlock();
    private List<Book> all = new ArrayList<>(), shown = new ArrayList<>();
    private int sort;
    private boolean onlyStarted, loaded, offline, destroyed, activated;
    private TextView sortPill, startedPill;
    private View sortHolder;

    AudiobookView(Activity a, Jf jf, MusicApi api, AudioPlayer ap, Nav nav, java.util.function.Consumer<List<View>> pillSink) {
        super(a);
        act = a;
        this.jf = jf;
        this.api = api;
        this.ap = ap;
        this.nav = nav;
        this.pillSink = pillSink;
        setClipChildren(false);
        page = new Page(a);
        page.viewport = true;
        page.content.setPadding(0, 0, 0, Ui.dp(Dim.MINI_CLEAR));
        addView(page, new LayoutParams(-1, -1));
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> window());
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> window());
        msg = Ui.text(a, "", Dim.T_BODY, MusicUi.INK3, Ui.REGULAR);
        Spinner.onLoadingText(msg);
        msg.setVisibility(GONE);
        LayoutParams ml = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        ml.leftMargin = Ui.dp(Dim.EDGE);
        ml.topMargin = Ui.dp(Dim.S4);
        addView(msg, ml);
    }

    Dpad.Block block() { return block; }

    /** The block the page hands to the D-pad logic: the list, or nothing while there is no book. */
    private final class BooksBlock extends Dpad.Block {
        @Override boolean owns(View v) { return lazy != null && lazy.owns(v); }
        @Override boolean usable() { return lazy != null && lazy.usable(); }
        @Override boolean key(int dir, View f) { return lazy != null && lazy.key(dir, f); }
        @Override boolean enter(boolean fromTop, int col) { return lazy != null && lazy.enter(fromTop, col); }
    }

    void focusFirst() { if (lazy != null && lazy.count > 0) lazy.focusIndex(0); }

    /** Lazy rows bind, pictures near the screen load. */
    void window() {
        if (lazy != null) lazy.window();
        Windowing.runTree(page.content, page);
    }

    /** Trim FULL: every picture goes (the tag stays, window() brings the near ones back). */
    void trim() { Windowing.releaseAll(page.content); }

    void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
    }

    /** The sub tab was selected (or the screen came back): header pills, data. */
    void activate() {
        if (!activated) { activated = true; buildPills(); }
        pillSink.accept(pillViews());
        if (!loaded) { msg.setText("Lädt …"); msg.setVisibility(VISIBLE); }
        refresh();
    }

    private List<View> pillViews() {
        List<View> l = new ArrayList<>();
        l.add(sortHolder);
        l.add(startedPill);
        return l;
    }

    // ------------------------------------------------------------------ pills
    private void buildPills() {
        LinearLayout sp = new LinearLayout(act);
        sp.setOrientation(LinearLayout.HORIZONTAL);
        sp.setGravity(Gravity.CENTER);
        sp.setPadding(Ui.dp(Dim.S2), 0, Ui.dp(Dim.S1H), 0);
        sp.setBackground(MusicUi.pillBg(false));
        sortPill = Ui.text(act, SORTS[0], Dim.T_META, 0xD9FFFFFF, Ui.BOLD);
        sp.addView(sortPill, new LinearLayout.LayoutParams(-2, -2));
        Ico ch = new Ico(act, Ico.DOWN, Dim.S1H);
        ch.setColor(0xD9FFFFFF);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(Dim.S1H), Ui.dp(Dim.S1H));
        cl.leftMargin = Ui.dp(Dim.S0);
        sp.addView(ch, cl);
        Focus.make(sp, Dim.CTRL / 2f);
        Press.click(sp, Focus.SCALE, .94f, this::sortMenu);
        sortHolder = sp;
        startedPill = MusicUi.pill(act, "Angefangen", false);
        Press.click(startedPill, Focus.SCALE, .94f, () -> { onlyStarted = !onlyStarted; MusicUi.style(startedPill, onlyStarted); rebuild(); });
    }

    private void sortMenu() {
        if (nav == null) return;
        List<Overlays.Row> rows = new ArrayList<>();
        for (int i = 0; i < SORTS.length; i++) {
            final int k = i;
            rows.add(new Overlays.Row(SORTS[i], null, () -> { sort = k; sortPill.setText(SORTS[k]); rebuild(); }).checked(i == sort));
        }
        int[] loc = new int[2];
        sortHolder.getLocationInWindow(loc);
        int leftDp = Math.round(loc[0] / (float) Ui.dp(Dim.HAIR)); // one dp in px
        nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, leftDp, 0, MusicView.HEAD_PILLS, Dim.MENU_MAX_H));
    }

    // ------------------------------------------------------------------ data
    /** Reads the books (cache first, then the server) and the saved positions. */
    void refresh() {
        io.execute(() -> {
            String cached = jf.cachedRow("m_books");
            if (cached != null) { List<Book> l = toBooks(jf, MusicApi.parse(cached)); ui.post(() -> apply(l, false)); }
            try {
                List<JSONObject> raw = api.books();
                String json = new JSONObject().put("Items", new JSONArray(raw)).toString();
                try { Jf.write(jf.cacheFile("m_books"), json); } catch (Exception ignored) {}
                List<Book> l = toBooks(jf, raw);
                ui.post(() -> apply(l, false));
            } catch (Exception e) {
                if (cached == null) ui.post(() -> apply(new ArrayList<Book>(), true));
            }
        });
    }

    /** Book rows from list items plus the saved positions (also used by PhoneMusic). */
    static List<Book> toBooks(Jf jf, List<JSONObject> raws) {
        List<Book> out = new ArrayList<>();
        for (JSONObject o : raws) {
            Book b = new Book();
            b.raw = o;
            b.id = o.optString("Id");
            b.title = o.optString("Name");
            String type = o.optString("Type");
            b.multi = !(type.equals("AudioBook") || type.equals("Audio"));
            b.author = o.optString("AlbumArtist", "");
            JSONArray ar = o.optJSONArray("Artists");
            String a0 = ar != null && ar.length() > 0 ? ar.optString(0) : "";
            if (!a0.isEmpty() && !a0.equals(b.author)) b.narrator = a0; else if (b.author.isEmpty()) b.author = a0;
            b.totalMs = o.optLong("RunTimeTicks") / Lyrics.MS;
            JSONArray ch = o.optJSONArray("Chapters");
            long[] starts = new long[0];
            if (ch != null && ch.length() > 1) {
                starts = new long[ch.length()];
                for (int i = 0; i < starts.length; i++) starts[i] = ch.optJSONObject(i).optLong("StartPositionTicks") / Lyrics.MS;
            }
            b.chapters = b.multi ? o.optInt("ChildCount") : starts.length;
            // position: our own record, else what Jellyfin kept for a one-file book
            AudioLogic.BookPos bp = AudioLogic.BookPos.parse(jf.prefs.getString("bk_" + b.id, null));
            long pos = 0, overall = 0, ts = 0;
            int idx = 0;
            if (bp != null) {
                idx = bp.idx; pos = bp.pos; overall = bp.done && b.totalMs > 0 ? b.totalMs : bp.overall; ts = bp.ts;
            } else if (!b.multi) {
                JSONObject ud = o.optJSONObject("UserData");
                if (ud != null) { pos = ud.optLong("PlaybackPositionTicks") / Lyrics.MS; overall = pos; ts = MusicApi.date(ud.optString("LastPlayedDate")); }
            }
            b.index = idx;
            b.posMs = pos;
            b.overallMs = overall;
            b.lastTs = ts;
            if (!b.multi && starts.length > 0) b.chapterNow = AudioLogic.chapterAt(starts, pos); else b.chapterNow = Math.min(idx, Math.max(0, b.chapters - 1));
            out.add(b);
        }
        return out;
    }

    private void apply(List<Book> l, boolean fail) {
        if (destroyed) return;
        loaded = true;
        offline = fail;
        all = l;
        rebuild();
    }

    private void rebuild() {
        List<Book> l = new ArrayList<>();
        for (Book b : all) if (!onlyStarted || (b.started() && !b.finished())) l.add(b);
        switch (sort) {
            case 1: Collections.sort(l, (x, y) -> x.title.compareToIgnoreCase(y.title)); break;
            case 2: Collections.sort(l, (x, y) -> { int c = x.author.compareToIgnoreCase(y.author); return c != 0 ? c : x.title.compareToIgnoreCase(y.title); }); break;
            case 3: Collections.sort(l, (x, y) -> y.raw.optString("DateCreated").compareTo(x.raw.optString("DateCreated"))); break;
            default: Collections.sort(l, (x, y) -> { int c = Long.compare(y.lastTs, x.lastTs); return c != 0 ? c : x.title.compareToIgnoreCase(y.title); });
        }
        shown = l;
        int had = lazy != null && lazy.owns(act.getCurrentFocus()) ? lazy.last : -1; // the list is rebuilt under the user's focus
        page.content.removeAllViews();
        lazy = null;
        if (l.isEmpty()) {
            msg.setText(!loaded ? "Lädt …" : offline ? "Keine Verbindung zum Server." : onlyStarted ? "Kein angefangenes Hörbuch." : "Keine Hörbücher gefunden.");
            msg.setVisibility(VISIBLE);
            return;
        }
        msg.setVisibility(GONE);
        final List<Book> fl = l;
        lazy = new Dpad.Lazy(act, page, fl.size(), 1, Ui.dp(ROW_H + Dim.S1H), 0, Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.MINI_H + Dim.S3), i -> row(fl.get(i)));
        page.content.addView(new View(act), new LinearLayout.LayoutParams(-1, Ui.dp(Dim.S1H)));
        page.content.addView(lazy.host, new LinearLayout.LayoutParams(-1, -2));
        lazy.window();
        if (had >= 0) lazy.focusIndex(had);
    }

    // ------------------------------------------------------------------ one row
    private Dpad.Cell row(Book b) {
        FrameLayout wrap = new FrameLayout(act);
        wrap.setClipChildren(false);
        wrap.setPadding(0, 0, 0, Ui.dp(Dim.S1H));
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setClipChildren(false);
        r.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S2), Ui.dp(Dim.S1));
        r.setBackground(Ui.box(0x0AFFFFFF, Dim.R_PANEL, 0x12FFFFFF, MusicUi.line()));
        Jf.Item it = Jf.item(b.raw);
        RoundImage c = new RoundImage(act, Ui.dp(Dim.R_TAG));
        Img.into(c, Jf.poster(it, Ui.dp(COVER_H)));
        r.addView(c, new LinearLayout.LayoutParams(Ui.dp(Dim.POSTER_W / 2), Ui.dp(COVER_H)));
        LinearLayout tx = new LinearLayout(act);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setClipChildren(false);
        tx.addView(MusicUi.text(act, b.title, Dim.T_LEAD, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        String who = b.narrator != null ? "Gelesen von " + b.narrator : b.author;
        if (!who.isEmpty()) {
            LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2);
            wl.topMargin = Ui.dp(Dim.NUDGE);
            tx.addView(MusicUi.text(act, who, Dim.T_META, MusicUi.INK3, Ui.REGULAR), wl);
        }
        List<String> parts = new ArrayList<>();
        if (b.chapters > 1) parts.add(b.started() && !b.finished() ? "Kapitel " + (b.chapterNow + 1) + " von " + b.chapters : b.chapters + " Kapitel");
        if (b.totalMs > 0) parts.add(b.finished() ? "Gehört" : AudioLogic.left(b.totalMs - b.overallMs));
        if (!parts.isEmpty()) {
            LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-1, -2);
            kl.topMargin = Ui.dp(Dim.S0);
            tx.addView(MusicUi.text(act, android.text.TextUtils.join(" · ", parts), Dim.T_META, 0xFFC8C8CE, Ui.REGULAR), kl);
        }
        if (b.started() && b.totalMs > 0) {
            MusicUi.Bar bar = new MusicUi.Bar(act);
            bar.set(b.frac());
            bar.color(0xFFFFFFFF);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.S0));
            bl.topMargin = Ui.dp(Dim.S1);
            tx.addView(bar, bl);
        }
        LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
        xl.leftMargin = Ui.dp(Dim.S2);
        r.addView(tx, xl);
        String go = b.finished() ? "Erneut hören" : b.started() ? "Fortsetzen bei " + AudioLogic.clock(b.overallMs) : "Anhören";
        TextView g = Ui.text(act, go, Dim.T_META, Ui.TEXT, Ui.BOLD);
        g.setPadding(Ui.dp(Dim.S2), Ui.dp(Dim.S1), Ui.dp(Dim.S2), Ui.dp(Dim.S1));
        g.setBackground(Ui.box(0x1FFFFFFF, Dim.CTRL / 2f, 0, 0));
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-2, -2);
        gl.leftMargin = Ui.dp(Dim.S1H);
        r.addView(g, gl);
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(Ui.dp(Ui.W - 2 * Dim.EDGE), Ui.dp(ROW_H));
        wrap.addView(r, rp);
        Focus.make(r, Dim.R_PANEL, 1.02f, true);
        Press.click(r, 1.02f, .97f, () -> play(b));
        return new Dpad.Cell(wrap, r);
    }

    // ------------------------------------------------------------------ playback
    /** Starts (or resumes) the book. A finished book starts again from the beginning. */
    void play(Book b) {
        // The list was read at page load: the saved record is newer (the player writes it while the book runs).
        AudioLogic.BookPos bp = AudioLogic.BookPos.parse(jf.prefs.getString("bk_" + b.id, null));
        final boolean again = bp != null ? bp.finished(b.totalMs) : b.finished();
        AudioPlayer.Track cur = ap.current();
        if (!again && cur != null && b.id.equals(cur.bookId)) { ap.play(); openPlayer(); return; } // already loaded: just go on
        final int bi = bp != null ? bp.idx : b.index;
        final long bpos = bp != null ? bp.pos : b.posMs;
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
                if (parts.isEmpty()) { ui.post(() -> showNote("Dieses Hörbuch enthält keine Dateien.")); return; }
                int idx = again ? 0 : Math.max(0, Math.min(bi, parts.size() - 1));
                long pos = again ? 0 : bpos;
                ui.post(() -> { if (!destroyed) { ap.playList(parts, idx, false, pos); openPlayer(); } });
            } catch (Exception e) {
                ui.post(() -> showNote("Keine Verbindung zum Server."));
            }
        });
    }

    /** The audiobook player (BookPlayerView) opens as soon as a book starts. */
    private void openPlayer() { if (act instanceof MainActivity) ((MainActivity) act).openNowPlaying(); }

    private void showNote(String s) {
        msg.setText(s);
        msg.setVisibility(VISIBLE);
        ui.postDelayed(() -> { if (lazy != null) msg.setVisibility(GONE); }, 3000);
    }
}
