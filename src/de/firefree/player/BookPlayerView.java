package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Audiobook player for the TV (D-pad): big cover, book, current chapter with its progress, time left in the book, back / forward by
 * the user's seconds, previous / next chapter, speed, sleep timer (also "Ende des Kapitels"), bookmarks and the chapter list.
 * Pushed on the back stack by MainActivity.openNowPlaying() instead of the music "Läuft gerade" while a book is loaded.
 * The static helpers at the top are shared with PhoneBookPlayer. Resume point and Jellyfin reports are AudioPlayer's own (bk_<id>).
 */
final class BookPlayerView extends Screen implements AudioPlayer.Listener {
    // ------------------------------------------------------------------ shared helpers (TV + phone)
    /** Flat chapter list of the loaded book (all files in queue order). */
    static List<BookPlayerLogic.Ch> chapters(AudioPlayer ap) {
        List<AudioPlayer.Track> f = ap.q.items;
        int n = f.size();
        long[][] cm = new long[n][];
        String[][] nm = new String[n][];
        String[] ti = new String[n];
        long[] off = new long[n];
        for (int i = 0; i < n; i++) {
            AudioPlayer.Track t = f.get(i);
            cm[i] = t.chapMs;
            nm[i] = t.chapName;
            ti[i] = t.title == null ? "" : t.title;
            off[i] = t.bookOffsetMs;
        }
        return BookPlayerLogic.chapters(cm, nm, ti, off);
    }

    /** Changes when files or their chapters change (the full item answer fills the chapters in later). */
    static int signature(AudioPlayer ap) {
        int s = ap.q.items.size();
        for (AudioPlayer.Track t : ap.q.items) s = s * 31 + t.chapMs.length + 1;
        return s;
    }

    static long total(AudioPlayer.Track t) { return t.bookTotalMs > 0 ? t.bookTotalMs : t.runMs; }

    static long bookPos(AudioPlayer ap, AudioPlayer.Track t) { return t.bookOffsetMs + ap.smoothPositionMs(); }

    static String bookTitle(AudioPlayer ap, AudioPlayer.Track t) { return BookPlayerLogic.bookTitle(ap.q.size() > 1, t.title, t.album); }

    static String author(AudioPlayer.Track t) { return t.artist == null || t.artist.isEmpty() ? "" : t.artist; }

    /** Plays from `bookMs` of the whole book: a seek in the file that plays now, else the queue restarts at the right file. */
    static void jumpTo(AudioPlayer ap, long bookMs) {
        List<AudioPlayer.Track> items = ap.q.items;
        long[] off = new long[items.size()];
        for (int i = 0; i < off.length; i++) off[i] = items.get(i).bookOffsetMs;
        if (off.length == 0) return;
        int f = BookPlayerLogic.fileAt(off, bookMs);
        long fm = Math.max(0, bookMs - off[f]);
        if (f == ap.q.index()) ap.seekTo(fm); else ap.playList(new ArrayList<>(items), f, false, fm);
    }

    static String marksKey(String bookId) { return "bkm_" + bookId; }

    static List<BookPlayerLogic.Mark> marks(Jf jf, String bookId) { return BookPlayerLogic.fromJson(jf.prefs.getString(marksKey(bookId), null)); }

    static void saveMarks(Jf jf, String bookId, List<BookPlayerLogic.Mark> l) {
        if (l.isEmpty()) jf.prefs.edit().remove(marksKey(bookId)).apply(); else jf.prefs.edit().putString(marksKey(bookId), BookPlayerLogic.toJson(l)).apply();
    }

    /** Sets a bookmark at the playing position ("Kapitel X · mm:ss"); false when there is one within 2 s already. */
    static boolean addMark(Jf jf, AudioPlayer ap, List<BookPlayerLogic.Ch> chs) {
        AudioPlayer.Track t = ap.current();
        if (t == null || !t.isBook()) return false;
        long pos = t.bookOffsetMs + ap.positionMs();
        List<BookPlayerLogic.Mark> old = marks(jf, t.bookId);
        List<BookPlayerLogic.Mark> now = BookPlayerLogic.add(old, new BookPlayerLogic.Mark(pos, BookPlayerLogic.markLabel(chs, BookPlayerLogic.chapterAt(chs, pos), pos)));
        if (now == old) return false;
        saveMarks(jf, t.bookId, now);
        return true;
    }

    // ------------------------------------------------------------------ view
    private static final int COL = 380, COVER = 190, ROW = 42;
    private static final android.graphics.Typeface BOLD_TF = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD),
            MEDIUM_TF = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL);
    private final Activity act;
    private final Jf jf;
    private final AudioPlayer ap;
    private final Runnable onClose;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final RoundImage cover;
    private final TextView title, author, chap, tcur, tleft, remain, speedBtn, sleepBtn, markBtn, tabChap, tabMark;
    private final Bar bar;
    private final Ico back, prev, play, next, fwd;
    private final List<View> ctl = new ArrayList<>(), opts = new ArrayList<>(), tabs = new ArrayList<>();
    private final List<List<View>> rows = new ArrayList<>();
    private final SoftScroll scroll;
    private final LinearLayout listBox;
    private List<BookPlayerLogic.Ch> chs = new ArrayList<>();
    private List<BookPlayerLogic.Mark> marks = new ArrayList<>();
    private String bookId = "";
    private int sig, curCh = -2, shownSec = -1;
    private boolean resumed, destroyed, closing, marksTab;

    BookPlayerView(Activity a, Jf jf, AudioPlayer ap, Runnable onClose) {
        super(a);
        act = a;
        this.jf = jf;
        this.ap = ap;
        this.onClose = onClose;
        setBackgroundColor(Ui.BG);
        setClipChildren(false);

        cover = new RoundImage(a, Ui.dp(Dim.R_PANEL));
        LayoutParams cp = new LayoutParams(Ui.dp(COVER), Ui.dp(COVER));
        cp.leftMargin = Ui.dp(Dim.EDGE);
        cp.topMargin = Ui.dp(Dim.S3);
        addView(cover, cp);

        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setClipChildren(false);
        LayoutParams ip = new LayoutParams(Ui.dp(COL), -2);
        ip.leftMargin = Ui.dp(Dim.EDGE);
        ip.topMargin = Ui.dp(Dim.S3 + COVER + Dim.S1);
        addView(info, ip);
        title = Ui.text(a, "", Dim.T_EPISODE, Ui.TEXT, Ui.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        title.setMarqueeRepeatLimit(-1);
        title.setSelected(true);
        info.addView(title, new LinearLayout.LayoutParams(-1, -2));
        author = Ui.text(a, "", Dim.T_LEAD, 0xFFD0D0D6, Ui.REGULAR);
        author.setSingleLine(true);
        author.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Ui.dp(Dim.NUDGE);
        info.addView(author, al);
        chap = Ui.text(a, "", Dim.T_ROW, 0xFFFFFFFF, Ui.BOLD);
        chap.setSingleLine(true);
        chap.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams chl = new LinearLayout.LayoutParams(-1, -2);
        chl.topMargin = Ui.dp(Dim.S1);
        info.addView(chap, chl);
        bar = new Bar(a);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.S0 + Dim.NUDGE));
        bl.topMargin = Ui.dp(Dim.S1);
        info.addView(bar, bl);
        LinearLayout times = new LinearLayout(a);
        tcur = Ui.text(a, "0:00", Dim.T_META, 0xFFD0D0D6, Ui.REGULAR);
        tleft = Ui.text(a, "0:00", Dim.T_META, 0xFFD0D0D6, Ui.REGULAR);
        tleft.setGravity(Gravity.END);
        times.addView(tcur, new LinearLayout.LayoutParams(0, -2, 1f));
        times.addView(tleft, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(Dim.S0);
        info.addView(times, tl);
        remain = Ui.text(a, "", Dim.T_LEAD, 0xFFFFFFFF, Ui.MEDIUM);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
        rl.topMargin = Ui.dp(Dim.S0);
        info.addView(remain, rl);

        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        LinearLayout.LayoutParams rw = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTA + Dim.S1));
        rw.topMargin = Ui.dp(Dim.S2);
        info.addView(row, rw);
        back = new Ico(a, Ico.BACK, Dim.ICON_CTA + 6);
        prev = new Ico(a, Ico.PREV, Dim.ICON_CTA + 2);
        play = new Ico(a, Ico.PAUSE, Dim.ICON_CTA + 4);
        next = new Ico(a, Ico.NEXT, Dim.ICON_CTA + 2);
        fwd = new Ico(a, Ico.FWD, Dim.ICON_CTA + 6);
        back.setLabel(String.valueOf(ap.bookSec()));
        fwd.setLabel(String.valueOf(ap.bookSec()));
        play.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
        play.setColor(0xFF000000);
        for (View v : new View[] {back, prev, play, next, fwd}) {
            boolean big = v == play;
            int sz = big ? Dim.CTA + Dim.S1 : Dim.CTRL + Dim.S1;
            Focus.make(v, sz / 2f);
            FrameLayout cell = new FrameLayout(a);
            cell.setClipChildren(false);
            cell.addView(v, new FrameLayout.LayoutParams(Ui.dp(sz), Ui.dp(sz), Gravity.CENTER));
            row.addView(cell, new LinearLayout.LayoutParams(0, -1, big ? 1.3f : 1f));
            ctl.add(v);
        }
        Press.click(back, Focus.SCALE, .94f, () -> ap.skipBy(-ap.bookSec() * 1000L));
        Press.click(prev, Focus.SCALE, .94f, ap::prev);
        Press.click(play, Focus.SCALE, .94f, ap::toggle);
        Press.click(next, Focus.SCALE, .94f, ap::next);
        Press.click(fwd, Focus.SCALE, .94f, () -> ap.skipBy(ap.bookSec() * 1000L));

        LinearLayout orow = new LinearLayout(a);
        orow.setOrientation(LinearLayout.HORIZONTAL);
        orow.setClipChildren(false);
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTRL));
        ol.topMargin = Ui.dp(Dim.S1);
        info.addView(orow, ol);
        speedBtn = opt(orow, "Tempo", () -> AudioPanels.tvSpeed(act, ap));
        sleepBtn = opt(orow, "Timer", () -> AudioPanels.tvSleep(act, ap));
        markBtn = opt(orow, "Lesezeichen", this::setMark);

        // ---- right: tabs and the list
        LinearLayout tabRow = new LinearLayout(a);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setClipChildren(false);
        LayoutParams tr = new LayoutParams(-1, Ui.dp(Dim.CTRL));
        tr.leftMargin = Ui.dp(Dim.EDGE + COL + Dim.S3);
        tr.rightMargin = Ui.dp(Dim.EDGE);
        tr.topMargin = Ui.dp(Dim.S3);
        addView(tabRow, tr);
        tabChap = tab(tabRow, "Kapitel", false);
        tabMark = tab(tabRow, "Lesezeichen", true);
        scroll = new SoftScroll(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        scroll.setClipChildren(false);
        listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox, new FrameLayout.LayoutParams(-1, -2));
        LayoutParams sp = new LayoutParams(-1, -1);
        sp.leftMargin = tr.leftMargin;
        sp.rightMargin = tr.rightMargin;
        sp.topMargin = Ui.dp(Dim.S3 + Dim.CTRL + Dim.S1);
        sp.bottomMargin = Ui.dp(Dim.S3);
        addView(scroll, sp);
    }

    private TextView opt(LinearLayout row, String s, Runnable go) {
        TextView t = MusicUi.pill(act, s, false);
        t.setSingleLine(true);
        t.setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        if (!opts.isEmpty()) lp.leftMargin = Ui.dp(Dim.S1);
        row.addView(t, lp);
        Press.click(t, Focus.SCALE, .96f, go);
        opts.add(t);
        return t;
    }

    private TextView tab(LinearLayout row, String s, boolean marks) {
        TextView t = MusicUi.pill(act, s, !marks);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -1);
        if (!tabs.isEmpty()) lp.leftMargin = Ui.dp(Dim.S1);
        row.addView(t, lp);
        Press.click(t, Focus.SCALE, .96f, () -> showTab(marks));
        tabs.add(t);
        return t;
    }

    // ------------------------------------------------------------------ lifecycle
    @Override void resume() {
        resumed = true;
        ap.addListener(this);
        ui.removeCallbacks(clock);
        bind(true);
        ui.post(clock);
        if (act.getCurrentFocus() == null || !act.getCurrentFocus().isAttachedToWindow()) play.requestFocus();
    }

    @Override void pause() {
        resumed = false;
        ap.removeListener(this);
        ui.removeCallbacks(clock);
    }

    @Override void destroy() {
        destroyed = true;
        pause();
        ui.removeCallbacksAndMessages(null);
    }

    @Override void restoreFocus() { play.requestFocus(); }

    @Override public void changed(int what) {
        if (destroyed) return;
        bind(false);
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!resumed || destroyed) return;
            tick(false);
            ui.postDelayed(this, 200);
        }
    };

    private void close() {
        if (closing || destroyed) return;
        closing = true;
        onClose.run();
    }

    /** Track / queue changed: texts, cover, lists. A book that ended (or music that took over) closes the screen. */
    private void bind(boolean first) {
        AudioPlayer.Track t = ap.current();
        if (t == null || !t.isBook()) { close(); return; }
        play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
        int s = signature(ap);
        boolean newBook = !t.bookId.equals(bookId);
        if (newBook || s != sig || first) {
            bookId = t.bookId;
            sig = s;
            chs = chapters(ap);
            curCh = -2;
            title.setText(bookTitle(ap, t));
            author.setText(author(t));
            if (newBook || first) Img.into(cover, MusicUi.pic(t.it, COVER));
            marks = marks(jf, bookId);
            buildList();
        }
        tick(true);
    }

    private void tick(boolean force) {
        AudioPlayer.Track t = ap.current();
        if (t == null || !t.isBook() || chs.isEmpty()) return;
        long pos = bookPos(ap, t), tot = total(t);
        int ci = BookPlayerLogic.chapterAt(chs, pos);
        if (ci != curCh) {
            curCh = ci;
            chap.setText(BookPlayerLogic.chapterName(chs, ci) + (chs.size() > 1 ? "  ·  " + (ci + 1) + " / " + chs.size() : ""));
            paintCurrent();
            if (!marksTab && !rowFocused()) scrollTo(ci);
            force = true;
        }
        bar.set(BookPlayerLogic.chapterFrac(chs, ci, tot, pos));
        int sec = (int) (pos / 1000);
        if (sec == shownSec && !force) return;
        shownSec = sec;
        long cs = chs.get(ci).bookMs, ce = BookPlayerLogic.chapterEnd(chs, ci, tot);
        tcur.setText(AudioLogic.clock(pos - cs));
        tleft.setText("−" + AudioLogic.clock(Math.max(0, ce - pos)));
        remain.setText(tot > 0 ? BookPlayerLogic.left(tot - pos) : "");
        speedBtn.setText("Tempo " + AudioPanels.speedText(ap.speed()));
        sleepBtn.setText(ap.sleepMode() == 0 ? "Timer" : AudioPanels.sleepState(ap));
        play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
    }

    // ------------------------------------------------------------------ lists
    private void showTab(boolean m) {
        marksTab = m;
        MusicUi.style(tabChap, !m);
        MusicUi.style(tabMark, m);
        buildList();
    }

    private void buildList() {
        listBox.removeAllViews();
        rows.clear();
        chViews.clear();
        tabMark.setText(marks.isEmpty() ? "Lesezeichen" : "Lesezeichen (" + marks.size() + ")");
        tabChap.setText(chs.size() > 1 ? "Kapitel (" + chs.size() + ")" : "Kapitel");
        if (marksTab) {
            if (marks.isEmpty()) {
                TextView e = Ui.text(act, "Noch kein Lesezeichen. Mit „Lesezeichen“ links setzt du eins an der aktuellen Stelle.", Dim.T_BODY + 2, 0xFFD0D0D6, Ui.REGULAR);
                e.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S1), Ui.dp(Dim.S1H), 0);
                listBox.addView(e, new LinearLayout.LayoutParams(-1, -2));
            }
            for (int i = 0; i < marks.size(); i++) listBox.addView(markRow(i), new LinearLayout.LayoutParams(-1, Ui.dp(ROW)));
        } else {
            for (int i = 0; i < Math.min(chs.size(), 600); i++) listBox.addView(chapterRow(i), new LinearLayout.LayoutParams(-1, Ui.dp(ROW)));
            paintCurrent();
            scroll.post(() -> scrollTo(Math.max(0, curCh)));
        }
    }

    private final List<View> chViews = new ArrayList<>();

    private View chapterRow(int i) {
        BookPlayerLogic.Ch c = chs.get(i);
        LinearLayout r = row();
        TextView n = Ui.text(act, BookPlayerLogic.chapterName(chs, i), Dim.T_BODY + 2, 0xFFF0F0F2, Ui.MEDIUM);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(Ui.text(act, AudioLogic.clock(c.bookMs), Dim.T_META + 1, 0xFFD0D0D6, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        Press.click(r, 1f, .97f, () -> jumpTo(ap, c.bookMs));
        r.setOnFocusChangeListener((v, f) -> paintRow(v, i == curCh));
        chViews.add(r);
        rows.add(java.util.Collections.singletonList(r));
        return r;
    }

    private View markRow(int i) {
        BookPlayerLogic.Mark m = marks.get(i);
        LinearLayout r = row();
        TextView n = Ui.text(act, m.label, Dim.T_BODY + 2, 0xFFF0F0F2, Ui.MEDIUM);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(Ui.text(act, AudioLogic.clock(m.bookMs), Dim.T_META + 1, 0xFFD0D0D6, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        Press.click(r, 1f, .97f, () -> jumpTo(ap, m.bookMs));
        r.setOnFocusChangeListener((v, f) -> paintRow(v, false));
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.addView(r, new LinearLayout.LayoutParams(0, -1, 1f));
        TextView del = MusicUi.pill(act, "Löschen", false);
        del.setSingleLine(true);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL - 4));
        dl.leftMargin = Ui.dp(Dim.S1);
        wrap.addView(del, dl);
        Press.click(del, Focus.SCALE, .96f, () -> Overlays.confirm(act, (Nav) act, "Lesezeichen löschen?", "Löschen", () -> {
            List<BookPlayerLogic.Mark> l = new ArrayList<>(marks);
            l.remove(m);
            saveMarks(jf, bookId, l);
            marks = l;
            buildList();
            if (!rows.isEmpty()) rows.get(Math.min(i, rows.size() - 1)).get(0).requestFocus(); else tabs.get(1).requestFocus();
        }));
        List<View> rv = new ArrayList<>();
        rv.add(r);
        rv.add(del);
        rows.add(rv);
        return wrap;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
        r.setFocusable(true);
        r.setClickable(true);
        return r;
    }

    /** Current chapter: light fill and a white text; focused: stronger fill (high contrast on the LCD). */
    private void paintRow(View r, boolean cur) {
        r.setBackground(r.isFocused() && Focus.kb ? Ui.box(0x59FFFFFF, Dim.R_CARD, 0, 0) : cur ? Ui.box(0x2EFFFFFF, Dim.R_CARD, 0, 0) : null);
        if (r instanceof LinearLayout && ((LinearLayout) r).getChildAt(0) instanceof TextView) {
            TextView n = (TextView) ((LinearLayout) r).getChildAt(0);
            n.setTypeface(cur ? BOLD_TF : MEDIUM_TF);
            n.setTextColor(cur ? 0xFFFFFFFF : 0xFFF0F0F2);
        }
    }

    private void paintCurrent() {
        if (marksTab) return;
        for (int i = 0; i < chViews.size(); i++) paintRow(chViews.get(i), i == curCh);
    }

    private boolean rowFocused() {
        View f = act.getCurrentFocus();
        for (List<View> r : rows) if (r.contains(f)) return true;
        return false;
    }

    private void scrollTo(int i) {
        int y = Math.max(0, Ui.dp(ROW) * i - scroll.getHeight() / 2 + Ui.dp(ROW) / 2);
        scroll.glideTo(y);
    }

    private void keep(View v) {
        View row = v;
        while (row.getParent() != listBox && row.getParent() instanceof View) row = (View) row.getParent();
        int top = row.getTop() - scroll.getScrollY(), bottom = row.getBottom() - scroll.getScrollY(), h = scroll.getHeight();
        if (top < 0) scroll.glideTo(row.getTop() - Ui.dp(Dim.S1));
        else if (bottom > h) scroll.glideTo(row.getBottom() - h + Ui.dp(Dim.S1));
    }

    private void setMark() {
        boolean ok = addMark(jf, ap, chs);
        marks = marks(jf, bookId);
        if (marksTab) buildList(); else tabMark.setText("Lesezeichen (" + marks.size() + ")");
        markBtn.setText(ok ? "Gesetzt" : "Schon gesetzt");
        ui.postDelayed(() -> { if (!destroyed) markBtn.setText("Lesezeichen"); }, 1600);
    }

    // ------------------------------------------------------------------ keys
    @Override boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (k) { // BACK is left to the activity (pops this page)
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: if (down && e.getRepeatCount() == 0) ap.toggle(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY: if (down) ap.play(); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: if (down) ap.pause(); return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT: if (down) ap.next(); return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: if (down) ap.prev(); return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: if (down) ap.skipBy(ap.bookSec() * 1000L); return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND: if (down) ap.skipBy(-ap.bookSec() * 1000L); return true;
            default:
        }
        if (!Dpad.isArrow(k)) return false;
        if (!down) return true;
        View f = act.getCurrentFocus();
        if (f == null || !f.isAttachedToWindow()) { play.requestFocus(); return true; }
        if (ctl.contains(f)) {
            int i = ctl.indexOf(f);
            if (k == Dpad.LEFT && i > 0) ctl.get(i - 1).requestFocus();
            else if (k == Dpad.RIGHT) { if (i < ctl.size() - 1) ctl.get(i + 1).requestFocus(); else tabs.get(marksTab ? 1 : 0).requestFocus(); }
            else if (k == Dpad.DOWN) opts.get(Math.min(opts.size() - 1, i * opts.size() / ctl.size())).requestFocus();
        } else if (opts.contains(f)) {
            int i = opts.indexOf(f);
            if (k == Dpad.LEFT && i > 0) opts.get(i - 1).requestFocus();
            else if (k == Dpad.RIGHT) { if (i < opts.size() - 1) opts.get(i + 1).requestFocus(); else tabs.get(marksTab ? 1 : 0).requestFocus(); }
            else if (k == Dpad.UP) ctl.get(Math.min(ctl.size() - 1, i * ctl.size() / opts.size() + 1)).requestFocus();
        } else if (tabs.contains(f)) {
            int i = tabs.indexOf(f);
            if (k == Dpad.LEFT) { if (i > 0) tabs.get(i - 1).requestFocus(); else play.requestFocus(); }
            else if (k == Dpad.RIGHT) { if (i < tabs.size() - 1) tabs.get(i + 1).requestFocus(); }
            else if (k == Dpad.UP) play.requestFocus(); // up from the tabs: the control row
            else if (k == Dpad.DOWN && !rows.isEmpty()) {
                List<View> r = rows.get(marksTab ? 0 : Math.max(0, Math.min(curCh, rows.size() - 1)));
                r.get(0).requestFocus();
                keep(r.get(0));
            }
        } else { // list
            int ri = -1, ci = 0;
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).contains(f)) { ri = i; ci = rows.get(i).indexOf(f); break; }
            if (ri < 0) { play.requestFocus(); return true; }
            List<View> r = rows.get(ri);
            if (k == Dpad.UP) { if (ri > 0) focusRow(ri - 1, ci); else tabs.get(marksTab ? 1 : 0).requestFocus(); }
            else if (k == Dpad.DOWN) { if (ri < rows.size() - 1) focusRow(ri + 1, ci); }
            else if (k == Dpad.RIGHT) { if (ci + 1 < r.size()) r.get(ci + 1).requestFocus(); }
            else if (ci > 0) r.get(ci - 1).requestFocus();
            else play.requestFocus();
        }
        return true;
    }

    private void focusRow(int ri, int col) {
        List<View> r = rows.get(ri);
        View v = r.get(Math.min(col, r.size() - 1));
        v.requestFocus();
        keep(v);
    }

    // ------------------------------------------------------------------ views
    /** Chapter progress: 6 dp track with a white fill. */
    private static final class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;
        Bar(Context c) { super(c); }
        void set(float f) { if (Math.abs(f - frac) < .0004f) return; frac = f; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setColor(0x40FFFFFF);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            p.setColor(0xFFFFFFFF);
            r.set(0, 0, Math.max(h, w * frac), h);
            c.drawRoundRect(r, h / 2, h / 2, p);
        }
    }
}
