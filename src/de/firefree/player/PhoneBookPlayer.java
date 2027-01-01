package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Audiobook player for the phone (same content as BookPlayerView): cover, book, current chapter with a seekable chapter bar, time left,
 * previous / back / play / forward / next, speed, sleep timer, bookmarks and the chapter list below, all in one scrolling page.
 * Swipe down (at the top of the page) closes it. Opened by PhoneActivity.openNowPlaying() while a book is loaded.
 */
final class PhoneBookPlayer extends Screen implements AudioPlayer.Listener {
    private final PhoneActivity a;
    private final Jf jf;
    private final AudioPlayer ap;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final int slop;
    private final ScrollView sv;
    private final RoundImage cover;
    private final TextView title, author, chapNo, chap, tcur, tleft, remain, speedBtn, sleepBtn, tabChap, tabMark;
    private final Seek seek;
    private final Ico play;
    private final LinearLayout listBox, tabRow;
    private List<BookPlayerLogic.Ch> chs = new ArrayList<>();
    private List<BookPlayerLogic.Mark> marks = new ArrayList<>();
    private final List<View> chViews = new ArrayList<>();
    private String bookId = "";
    private int sig, curCh = -2, shownSec = -1;
    private boolean resumed, destroyed, closing, marksTab, dragging, fromSeek;
    private float dy0, dx0;

    PhoneBookPlayer(PhoneActivity a) {
        super(a);
        this.a = a;
        jf = a.jf;
        ap = AudioPlayer.get(a, jf);
        slop = ViewConfiguration.get(a).getScaledTouchSlop();
        setBackgroundColor(0xFF000000);
        setClickable(true);

        sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        addView(sv, new LayoutParams(-1, -1));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(P.EDGE), P.top + Ui.dp(P.TOP_GAP + 44 + 8), Ui.dp(P.EDGE), P.bottom + Ui.dp(P.S3));
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));

        int side = Math.min(a.getResources().getDisplayMetrics().widthPixels - 2 * Ui.dp(P.EDGE), Ui.dp(300));
        cover = new RoundImage(a, Ui.dp(P.R_PANEL));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(side, side);
        cl.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(cover, cl);
        title = Ui.text(a, "", P.T_HERO, Ui.TEXT, Ui.BOLD);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(P.S3);
        col.addView(title, tl);
        author = Ui.text(a, "", P.T_ROW, 0xFFD0D0D6, Ui.REGULAR);
        author.setSingleLine(true);
        author.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Ui.dp(Dim.NUDGE);
        col.addView(author, al);

        chapNo = Ui.text(a, "", P.T_META, Ui.INK3, Ui.MEDIUM);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
        nl.topMargin = Ui.dp(P.S3);
        col.addView(chapNo, nl);
        chap = Ui.text(a, "", P.T_ROW, 0xFFFFFFFF, Ui.BOLD);
        chap.setMaxLines(2);
        chap.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.topMargin = Ui.dp(Dim.NUDGE);
        col.addView(chap, hl);
        seek = new Seek(a);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, Ui.dp(28));
        sl.topMargin = Ui.dp(P.S1);
        col.addView(seek, sl);
        LinearLayout times = new LinearLayout(a);
        tcur = Ui.text(a, "0:00", P.T_META, 0xFFB0B0B0, Ui.REGULAR);
        tleft = Ui.text(a, "0:00", P.T_META, 0xFFB0B0B0, Ui.REGULAR);
        tleft.setGravity(Gravity.END);
        times.addView(tcur, new LinearLayout.LayoutParams(0, -2, 1f));
        times.addView(tleft, new LinearLayout.LayoutParams(0, -2, 1f));
        col.addView(times, new LinearLayout.LayoutParams(-1, -2));
        remain = Ui.text(a, "", P.T_LEAD, 0xFFFFFFFF, Ui.MEDIUM);
        remain.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
        rl.topMargin = Ui.dp(P.S1);
        col.addView(remain, rl);

        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rw = new LinearLayout.LayoutParams(-1, Ui.dp(72));
        rw.topMargin = Ui.dp(P.S2);
        col.addView(row, rw);
        Ico prev = new Ico(a, Ico.PREV, 28), back = new Ico(a, Ico.BACK, 34), fwd = new Ico(a, Ico.FWD, 34), next = new Ico(a, Ico.NEXT, 28);
        play = new Ico(a, Ico.PAUSE, 30);
        back.setLabel(String.valueOf(ap.bookSec()));
        fwd.setLabel(String.valueOf(ap.bookSec()));
        play.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
        play.setColor(0xFF000000);
        View[] bs = {prev, back, play, fwd, next};
        Runnable[] go = {ap::prev, () -> ap.skipBy(-ap.bookSec() * 1000L), ap::toggle, () -> ap.skipBy(ap.bookSec() * 1000L), ap::next};
        for (int i = 0; i < bs.length; i++) {
            int sz = bs[i] == play ? 68 : 52;
            FrameLayout cell = new FrameLayout(a);
            cell.addView(bs[i], new FrameLayout.LayoutParams(Ui.dp(sz), Ui.dp(sz), Gravity.CENTER));
            row.addView(cell, new LinearLayout.LayoutParams(0, -1, 1f));
            PhoneNowPlaying.tap(bs[i], go[i]);
        }

        LinearLayout orow = new LinearLayout(a);
        orow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-1, Ui.dp(40));
        ol.topMargin = Ui.dp(P.S2);
        col.addView(orow, ol);
        speedBtn = chip(orow, "Tempo", false, () -> AudioPanels.phoneSpeed(a, ap));
        sleepBtn = chip(orow, "Timer", false, this::showSleep);
        chip(orow, "+ Lesezeichen", false, this::setMark);

        tabRow = new LinearLayout(a);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tr = new LinearLayout.LayoutParams(-1, Ui.dp(36));
        tr.topMargin = Ui.dp(P.S4);
        col.addView(tabRow, tr);
        tabChap = chip(tabRow, "Kapitel", true, () -> showTab(false));
        tabMark = chip(tabRow, "Lesezeichen", false, () -> showTab(true));
        listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.topMargin = Ui.dp(P.S1);
        col.addView(listBox, ll);

        // ---- top bar: close (swipe down does the same)
        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        // full width from the screen top, opaque: the scrolled page slides under the status bar and title, not over them
        LayoutParams bp = new LayoutParams(-1, P.top + Ui.dp(P.TOP_GAP + 44 + 12), Gravity.TOP);
        bar.setPadding(Ui.dp(P.S1), P.top + Ui.dp(P.TOP_GAP), Ui.dp(P.S1), Ui.dp(P.GAP));
        bar.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF000000, 0xFF000000, 0xFF000000, 0x00000000}));
        addView(bar, bp);
        Ico down = new Ico(a, Ico.DOWN, 26);
        down.setColor(0xFFF0F0F2);
        PhoneNowPlaying.tap(down, this::closeNow);
        bar.addView(down, new LinearLayout.LayoutParams(Ui.dp(48), -1));
        TextView tt = Ui.text(a, "Hörbuch", P.T_META, 0xFFF0F0F2, Ui.MEDIUM);
        tt.setGravity(Gravity.CENTER);
        bar.addView(tt, new LinearLayout.LayoutParams(0, -2, 1f));
        bar.addView(new View(a), new LinearLayout.LayoutParams(Ui.dp(48), 1));
    }

    private TextView chip(LinearLayout row, String s, boolean on, Runnable go) {
        TextView t = Ui.text(getContext(), s, P.T_BODY, on ? 0xFF000000 : 0xFFF0F0F2, Ui.MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(Ui.box(on ? 0xFFFFFFFF : 0x1FFFFFFF, P.CTA / 2f, 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        if (row.getChildCount() > 0) lp.leftMargin = Ui.dp(P.S1);
        row.addView(t, lp);
        PhoneNowPlaying.tap(t, go);
        return t;
    }

    private void styleTab(TextView t, boolean on) {
        t.setBackground(Ui.box(on ? 0xFFFFFFFF : 0x1FFFFFFF, P.CTA / 2f, 0, 0));
        t.setTextColor(on ? 0xFF000000 : 0xFFF0F0F2);
    }

    // ------------------------------------------------------------------ lifecycle
    @Override void resume() {
        resumed = true;
        a.chrome(false);
        ap.addListener(this);
        ui.removeCallbacks(clock);
        bind(true);
        ui.post(clock);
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
        a.chrome(true); // PhoneActivity.pop() only brings the bar back for its own full-screen pages
    }

    @Override boolean handleKey(KeyEvent e) { return false; }

    private void closeNow() {
        if (closing || destroyed) return;
        closing = true;
        a.back();
    }

    @Override public void changed(int what) {
        if (!destroyed) bind(false);
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!resumed || destroyed) return;
            tick(false);
            ui.postDelayed(this, 250);
        }
    };

    private void bind(boolean first) {
        AudioPlayer.Track t = ap.current();
        if (t == null || !t.isBook()) { closeNow(); return; }
        play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
        int s = BookPlayerView.signature(ap);
        boolean newBook = !t.bookId.equals(bookId);
        if (newBook || s != sig || first) {
            bookId = t.bookId;
            sig = s;
            chs = BookPlayerView.chapters(ap);
            curCh = -2;
            title.setText(BookPlayerView.bookTitle(ap, t));
            author.setText(BookPlayerView.author(t));
            if (newBook || first) Img.into(cover, MusicUi.pic(t.it, 300));
            marks = BookPlayerView.marks(jf, bookId);
            buildList();
        }
        tick(true);
    }

    private void tick(boolean force) {
        AudioPlayer.Track t = ap.current();
        if (t == null || !t.isBook() || chs.isEmpty()) return;
        long pos = BookPlayerView.bookPos(ap, t), tot = BookPlayerView.total(t);
        int ci = BookPlayerLogic.chapterAt(chs, pos);
        if (ci != curCh) {
            curCh = ci;
            chapNo.setText("Kapitel " + (ci + 1) + (chs.size() > 1 ? " von " + chs.size() : ""));
            chap.setText(BookPlayerLogic.chapterName(chs, ci));
            paintCurrent();
            force = true;
        }
        if (!dragging) seek.set(BookPlayerLogic.chapterFrac(chs, ci, tot, pos));
        int sec = (int) (pos / 1000);
        if (sec == shownSec && !force) return;
        shownSec = sec;
        long cs = chs.get(ci).bookMs, ce = BookPlayerLogic.chapterEnd(chs, ci, tot);
        if (!dragging) { tcur.setText(AudioLogic.clock(pos - cs)); tleft.setText("−" + AudioLogic.clock(Math.max(0, ce - pos))); }
        remain.setText(tot > 0 ? BookPlayerLogic.left(tot - pos) : "");
        speedBtn.setText("Tempo " + AudioPanels.speedText(ap.speed()));
        sleepBtn.setText(ap.sleepMode() == 0 ? "Timer" : AudioPanels.sleepState(ap));
        play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
    }

    // ------------------------------------------------------------------ lists
    private void showTab(boolean m) {
        marksTab = m;
        styleTab(tabChap, !m);
        styleTab(tabMark, m);
        buildList();
        if (!m) listBox.post(() -> { if (curCh >= 0) sv.smoothScrollTo(0, Math.max(0, tabRow.getTop() + Ui.dp(52) * curCh - Ui.dp(100))); });
    }

    private void buildList() {
        listBox.removeAllViews();
        chViews.clear();
        tabMark.setText(marks.isEmpty() ? "Lesezeichen" : "Lesezeichen (" + marks.size() + ")");
        tabChap.setText(chs.size() > 1 ? "Kapitel (" + chs.size() + ")" : "Kapitel");
        if (marksTab) {
            if (marks.isEmpty()) {
                TextView e = Ui.text(a, "Noch kein Lesezeichen. Mit „+ Lesezeichen“ merkst du dir die aktuelle Stelle.", P.T_BODY, Ui.INK3, Ui.REGULAR);
                e.setPadding(Ui.dp(Dim.S0), Ui.dp(P.S2), Ui.dp(Dim.S0), 0);
                listBox.addView(e, new LinearLayout.LayoutParams(-1, -2));
            }
            for (int i = 0; i < marks.size(); i++) listBox.addView(markRow(marks.get(i)), new LinearLayout.LayoutParams(-1, Ui.dp(P.ROW_H)));
        } else {
            for (int i = 0; i < Math.min(chs.size(), 600); i++) listBox.addView(chapterRow(i), new LinearLayout.LayoutParams(-1, Ui.dp(P.ROW_H)));
            paintCurrent();
            if (chs.size() > 600) {
                TextView h = Ui.text(a, "Kapitel 1\u2013600 von " + chs.size(), P.T_META, Ui.INK3, Ui.REGULAR);
                h.setGravity(Gravity.CENTER);
                listBox.addView(h, new LinearLayout.LayoutParams(-1, Ui.dp(P.ROW_H)));
            }
        }
    }

    private LinearLayout row(String name, long ms) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(P.S1), 0, Ui.dp(P.S1), 0);
        TextView n = Ui.text(a, name, P.T_LEAD, 0xFFF0F0F2, Ui.MEDIUM);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView t = Ui.text(a, AudioLogic.clock(ms), P.T_META, Ui.INK3, Ui.REGULAR);
        t.setPadding(Ui.dp(P.S1), 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(-2, -2));
        PhoneNowPlaying.tap(r, () -> BookPlayerView.jumpTo(ap, ms));
        return r;
    }

    private View chapterRow(int i) {
        LinearLayout r = row(BookPlayerLogic.chapterName(chs, i), chs.get(i).bookMs);
        chViews.add(r);
        return r;
    }

    private View markRow(BookPlayerLogic.Mark m) {
        LinearLayout r = row(m.label, m.bookMs);
        PhoneNowIcon x = new PhoneNowIcon(a, PhoneNowIcon.CLOSE, 18);
        x.setColor(0xFFB0B0B0);
        x.setPadding(Ui.dp(P.GAP), 0, Ui.dp(P.GAP), 0);
        PhoneNowPlaying.tap(x, () -> { // no deleting by a stray tap: ask first
            List<Overlays.Row> ask = new ArrayList<>();
            ask.add(new Overlays.Row("Lesezeichen löschen", null, () -> {
                List<BookPlayerLogic.Mark> l = new ArrayList<>(marks);
                l.remove(m);
                BookPlayerView.saveMarks(jf, bookId, l);
                marks = l;
                buildList();
            }).color(0xFFFF6B6B));
            ask.add(new Overlays.Row("Abbrechen", null, null));
            a.showOverlay(PhoneRows.sheet(a, "\u201e" + m.label + "\u201c löschen?", ask));
        });
        r.addView(x, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        return r;
    }

    private void paintCurrent() {
        if (marksTab) return;
        for (int i = 0; i < chViews.size(); i++) {
            LinearLayout r = (LinearLayout) chViews.get(i);
            boolean cur = i == curCh;
            r.setBackground(cur ? Ui.box(0x26FFFFFF, P.R_CARD, 0, 0) : null);
            ((TextView) r.getChildAt(0)).setTextColor(cur ? 0xFFFFFFFF : 0xFFF0F0F2);
            ((TextView) r.getChildAt(0)).setTypeface(android.graphics.Typeface.create(cur ? "sans-serif" : "sans-serif-medium", cur ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        }
    }

    private void setMark() {
        boolean ok = BookPlayerView.addMark(jf, ap, chs);
        marks = BookPlayerView.marks(jf, bookId);
        buildList();
        PhoneTrackMenu.say(a, ok ? "Lesezeichen gesetzt" : "Hier ist schon eins");
    }

    private String sleepLine() {
        int m = ap.sleepMode();
        if (m == 0) return "Der Timer ist aus.";
        long left = ap.sleepLeftMs() + 999;
        return m == 2 ? "Pausiert am Ende der Datei, noch " + AudioLogic.clock(left)
                : m == 3 ? "Pausiert am Ende des Kapitels, noch " + AudioLogic.clock(left) : "Pausiert in " + AudioLogic.clock(left);
    }

    private void showSleep() {
        PhoneSheet s = PhoneSheet.of(a).header(null, "Einschlaftimer", "").live(this::sleepLine);
        int def = ap.defaultSleepMinutes();
        s.row(PhoneNowIcon.BOOK, "Ende des Kapitels", null, () -> { ap.sleepAtEndOfChapter(); PhoneTrackMenu.say(a, "Pausiert am Ende des Kapitels"); }).checked(ap.sleepMode() == 3);
        for (int min : AudioPanels.sleepChoices(def))
            s.row(PhoneNowIcon.TIMER, min + " Minuten", min == def && ap.sleepMode() == 0 ? "Standard" : null, () -> { ap.sleepIn(min); PhoneTrackMenu.say(a, "Pausiert in " + min + " Minuten"); })
                    .checked(min == def && ap.sleepMode() == 0);
        s.row(PhoneNowIcon.TIMER, "Ende der Datei", null, () -> { ap.sleepAtEndOfTrack(); PhoneTrackMenu.say(a, "Pausiert am Ende der Datei"); }).checked(ap.sleepMode() == 2);
        if (ap.sleepMode() != 0) s.row(PhoneNowIcon.CLOSE, "Timer ausschalten", null, () -> { ap.cancelSleep(); PhoneTrackMenu.say(a, "Einschlaftimer aus"); }).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
        s.show();
    }

    // ------------------------------------------------------------------ swipe down closes
    private boolean onSeek(MotionEvent e) {
        int[] loc = new int[2];
        seek.getLocationOnScreen(loc);
        return e.getRawY() >= loc[1] - Ui.dp(12) && e.getRawY() <= loc[1] + seek.getHeight() + Ui.dp(12);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: dx0 = e.getRawX(); dy0 = e.getRawY(); fromSeek = onSeek(e); drag = false; break;
            case MotionEvent.ACTION_MOVE: {
                float dy = e.getRawY() - dy0, dx = e.getRawX() - dx0;
                if (!fromSeek && !drag && dy > slop * 2 && dy > Math.abs(dx) * 1.6f && !sv.canScrollVertically(-1)) { drag = true; dy0 = e.getRawY() - slop; }
                break;
            }
            default:
        }
        return drag;
    }

    private boolean drag;

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!drag) return super.onTouchEvent(e);
        float dy = Math.max(0, e.getRawY() - dy0);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: setTranslationY(dy); setAlpha(1f - Math.min(.6f, dy / (getHeight() * 1.2f))); break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                drag = false;
                if (e.getActionMasked() == MotionEvent.ACTION_UP && dy > Ui.dp(120)) closeNow();
                else animate().translationY(0).alpha(1f).setDuration(180).start();
                break;
            default:
        }
        return true;
    }

    // ------------------------------------------------------------------ chapter bar (drag = jump inside the chapter)
    private final class Seek extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;
        Seek(Context c) { super(c); }
        void set(float f) { if (Math.abs(f - frac) < .0004f) return; frac = f; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = Ui.dp(dragging ? 8 : 5), y = (getHeight() - h) / 2f;
            p.setColor(0x40FFFFFF);
            r.set(0, y, w, y + h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            p.setColor(0xFFFFFFFF);
            r.set(0, y, Math.max(h, w * frac), y + h);
            c.drawRoundRect(r, h / 2, h / 2, p);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (chs.isEmpty() || curCh < 0) return true;
            getParent().requestDisallowInterceptTouchEvent(true);
            float f = Math.max(0f, Math.min(1f, e.getX() / Math.max(1, getWidth())));
            AudioPlayer.Track t = ap.current();
            if (t == null) return true;
            long cs = chs.get(curCh).bookMs, len = BookPlayerLogic.chapterEnd(chs, curCh, BookPlayerView.total(t)) - cs;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_MOVE:
                    dragging = true;
                    set(f);
                    tcur.setText(AudioLogic.clock((long) (f * len)));
                    tleft.setText("−" + AudioLogic.clock((long) ((1 - f) * len)));
                    invalidate();
                    break;
                case MotionEvent.ACTION_UP:
                    dragging = false;
                    BookPlayerView.jumpTo(ap, cs + (long) (f * len));
                    shownSec = -1;
                    invalidate();
                    break;
                case MotionEvent.ACTION_CANCEL: dragging = false; invalidate(); break;
                default:
            }
            return true;
        }
    }
}
