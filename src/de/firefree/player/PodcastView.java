package de.firefree.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * "Podcasts" page of the music screen, shared by TV (MusicView, D-pad via block()) and phone (PhoneMusic, touch). Chips: Abos | Suchen
 * (iTunes search or a pasted RSS link). A tap on a show opens its episodes (newest first, "Neu" badge, rest time); the first row there
 * subscribes / unsubscribes. A tap on an episode plays it (resumes), TV long OK / phone long tap flags it heard / not heard. A bar at
 * the bottom controls the playing episode: -30 s, play/pause, +30 s, speed, stop. Data: Podcasts, sound: PodcastPlayer.
 */
final class PodcastView extends LinearLayout implements PodcastPlayer.Listener {
    private static final int ICON = 48, ABOS = 0, SEARCH = 1;

    private final Activity a;
    private final boolean tv;
    private final AudioPlayer ap;
    private final PodcastPlayer pp;
    private final SoftScroll scroll;
    private final LinearLayout col;
    private final List<TextView> chips = new ArrayList<>();
    private final TextView msg;
    private final List<View> rows = new ArrayList<>();
    private final LinearLayout bar;
    private final RoundImage barPic;
    private final TextView barName, barSub, back, play, fwd, speed, stop;
    private final TextView[] barBtns;
    private final Dpad.Block block = new PodBlock();
    private int sel = ABOS, gen;
    private boolean started;
    private String query = "", barKey = "";
    private Podcasts.Sub open;            // the show whose episodes are listed (null = a show list)
    private PodcastLogic.Feed openFeed;

    private static final class Row {
        Podcasts.Sub show;
        PodcastLogic.Episode ep;
        TextView name, sub, badge;
    }

    PodcastView(Activity a, boolean tv, AudioPlayer ap) {
        super(a);
        this.a = a;
        this.tv = tv;
        this.ap = ap;
        pp = PodcastPlayer.get(a, ap);
        setOrientation(VERTICAL);
        setClipChildren(false);
        int edge = tv ? Dim.EDGE : P.EDGE;

        HorizontalScrollView chipScroll = new HorizontalScrollView(a);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout chipRow = new LinearLayout(a);
        chipRow.setOrientation(HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        chipRow.setPadding(Ui.dp(edge), Ui.dp(Dim.S1), Ui.dp(edge), Ui.dp(Dim.S1));
        chipScroll.addView(chipRow, new HorizontalScrollView.LayoutParams(-2, -1));
        String[] names = {"Abos", "Suchen"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = MusicUi.pill(a, names[i], false);
            Press.click(t, Focus.SCALE, .94f, () -> { if (idx == SEARCH) ask(); else showAbos(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.S1);
            chipRow.addView(t, lp);
            chips.add(t);
        }
        addView(chipScroll, new LayoutParams(-1, Ui.dp(Dim.CTRL + 2 * Dim.S1)));

        scroll = new SoftScroll(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        col = new LinearLayout(a);
        col.setOrientation(VERTICAL);
        col.setPadding(Ui.dp(edge), Ui.dp(Dim.S1), Ui.dp(edge), tv ? Ui.dp(Dim.S3) : P.pageEnd());
        scroll.addView(col, new ScrollView.LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, 0, 1f));

        msg = Ui.text(a, "", Dim.T_BODY, Dim.INK3, Ui.REGULAR);
        Spinner.onLoadingText(msg);
        msg.setVisibility(GONE);
        col.addView(msg, new LinearLayout.LayoutParams(-2, -2));

        // ---- playing bar: picture + titles above, buttons below
        bar = new LinearLayout(a);
        bar.setOrientation(VERTICAL);
        bar.setClipChildren(false);
        bar.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        bar.setBackground(Glass.panel(Dim.R_PANEL));
        bar.setVisibility(GONE);
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        barPic = new RoundImage(a, Ui.dp(Dim.R_SMALL));
        top.addView(barPic, new LinearLayout.LayoutParams(Ui.dp(ICON - 8), Ui.dp(ICON - 8)));
        LinearLayout tt = new LinearLayout(a);
        tt.setOrientation(VERTICAL);
        barName = Ui.text(a, "", Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
        barSub = Ui.text(a, "", Dim.T_META, MusicUi.INK2, Ui.REGULAR);
        for (TextView t : new TextView[] {barName, barSub}) { t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); tt.addView(t, new LayoutParams(-1, -2)); }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S1H);
        top.addView(tt, tl);
        bar.addView(top, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout btns = new LinearLayout(a);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        back = MusicUi.pill(a, "−30", false);
        play = MusicUi.pill(a, "Pause", false);
        fwd = MusicUi.pill(a, "+30", false);
        speed = MusicUi.pill(a, "1x", false);
        stop = MusicUi.pill(a, "Stopp", false);
        Press.click(back, Focus.SCALE, .94f, () -> pp.skipBy(-PodcastLogic.SKIP_MS));
        Press.click(play, Focus.SCALE, .94f, pp::toggle);
        Press.click(fwd, Focus.SCALE, .94f, () -> pp.skipBy(PodcastLogic.SKIP_MS));
        Press.click(speed, Focus.SCALE, .94f, pp::cycleSpeed);
        Press.click(stop, Focus.SCALE, .94f, () -> { pp.stop(); if (tv) focusFirst(); });
        barBtns = new TextView[] {back, play, fwd, speed, stop};
        for (int i = 0; i < barBtns.length; i++) {
            barBtns[i].setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(Dim.CTRL), 1f);
            if (i > 0) lp.leftMargin = Ui.dp(Dim.S1);
            btns.addView(barBtns[i], lp);
        }
        LinearLayout.LayoutParams bl2 = new LinearLayout.LayoutParams(-1, -2);
        bl2.topMargin = Ui.dp(Dim.S1);
        bar.addView(btns, bl2);
        LayoutParams bl = new LayoutParams(-1, -2);
        bl.leftMargin = Ui.dp(edge);
        bl.rightMargin = Ui.dp(edge);
        bl.bottomMargin = tv ? Ui.dp(Dim.S1H) : 0;
        addView(bar, bl);
    }

    Dpad.Block block() { return block; }

    void activate() {
        if (started) return;
        started = true;
        showAbos();
    }

    /** Phone: the chip row scrolls with the list and the page starts topPx down, so cards flow under the floating header. */
    void flowUnder(int topPx) {
        View chips = getChildAt(0);
        removeView(chips);
        int edge = col.getPaddingLeft();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTRL + 2 * Dim.S1));
        lp.leftMargin = lp.rightMargin = -edge; // the chip row has its own edge padding
        lp.bottomMargin = Ui.dp(Dim.S1);
        col.addView(chips, 0, lp);
        col.setPadding(edge, topPx, edge, col.getPaddingBottom());
    }

    void scrollTop() { scroll.glideTo(0); }

    void focusFirst() { chips.get(Math.min(sel, chips.size() - 1)).requestFocus(); }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); pp.addListener(this); sync(); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); pp.removeListener(this); }
    @Override public void podcastChanged() { sync(); }

    // ------------------------------------------------------------------ lists
    private void showAbos() {
        gen++;
        sel = ABOS;
        open = null;
        paintChips();
        List<Podcasts.Sub> l = Podcasts.subs(a);
        showShows(l, "Noch keine Abos. Über „Suchen“ einen Podcast finden oder einen RSS-Link einfügen.");
    }

    private void paintChips() { for (int k = 0; k < chips.size(); k++) MusicUi.style(chips.get(k), k == sel); }

    private void ask() {
        if (!(a instanceof PhoneActivity)) { TvKeyboard.ask(a, "Podcast oder RSS-Link", query, this::search); return; }
        EditText in = new EditText(a);
        in.setSingleLine(true);
        in.setText(query);
        in.setHint("Podcast oder RSS-Link");
        in.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        in.setTextColor(Ui.TEXT);
        in.setHintTextColor(Ui.INK3);
        TextView ttl = Ui.text(a, "Podcast suchen", Dim.T_BODY, Ui.TEXT, Ui.BOLD);
        ttl.setPadding(Ui.dp(Dim.S3), Ui.dp(Dim.S2), Ui.dp(Dim.S3), Ui.dp(Dim.S0));
        AlertDialog d = new AlertDialog.Builder(a, R.style.PlayerDialog).setCustomTitle(ttl).setView(in)
                .setPositiveButton("Suchen", (x, w) -> search(in.getText().toString())).setNegativeButton("Abbrechen", null).create();
        in.setOnEditorActionListener((v, id, e) -> { d.dismiss(); search(in.getText().toString()); return true; });
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        d.getWindow().setBackgroundDrawable(Ui.box(Ui.CARD, Dim.R_CARD, Ui.LINE, Math.max(1, Ui.dp(Dim.HAIR)))); // the app's own dark card instead of the grey system dialog
        d.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(Ui.TEXT);
        d.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(Ui.TEXT2);
    }

    private void search(String q) {
        q = q.trim();
        if (q.isEmpty()) return;
        query = q;
        if (q.startsWith("http://") || q.startsWith("https://")) { openShow(new Podcasts.Sub(q, "", "", "")); return; }
        final int g = ++gen;
        sel = SEARCH;
        open = null;
        paintChips();
        showShows(new ArrayList<>(), "Lädt …");
        Podcasts.search(q, l -> { if (g == gen) showShows(l == null ? new ArrayList<>() : l, l == null ? "Keine Verbindung." : "Nichts gefunden."); });
    }

    private void showShows(List<Podcasts.Sub> l, String empty) {
        clearRows();
        msg.setText(l.isEmpty() ? empty : "");
        msg.setVisibility(l.isEmpty() ? VISIBLE : GONE);
        for (Podcasts.Sub s : l) {
            Row h = new Row();
            h.show = s;
            View r = row(h, s.title, s.author, s.image, () -> openShow(s), null);
            col.addView(r, new LinearLayout.LayoutParams(-1, -2));
            rows.add(r);
        }
        if ("Keine Verbindung.".equals(empty) && l.isEmpty()) addRetry(() -> search(query));
        paintRows();
        scroll.scrollTo(0, 0);
    }

    /** "Erneut versuchen" under the message, one of the rows so the D-pad reaches it. */
    private void addRetry(Runnable again) {
        TextView t = MusicUi.pill(a, "Erneut versuchen", false);
        t.setTag(new Row());
        Press.click(t, Focus.SCALE, .94f, () -> { chips.get(sel).requestFocus(); again.run(); });
        col.addView(t, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL)));
        rows.add(t);
    }

    private void openShow(Podcasts.Sub s) {
        final int g = ++gen;
        open = s;
        openFeed = null;
        clearRows();
        msg.setText("Lädt …");
        msg.setVisibility(VISIBLE);
        Podcasts.feed(s.feed, f -> {
            if (g != gen) return;
            if (f == null) { msg.setText("Feed nicht erreichbar."); addRetry(() -> openShow(s)); return; }
            openFeed = f;
            open = new Podcasts.Sub(s.feed, s.title.isEmpty() ? f.title : s.title, s.author, s.image.isEmpty() ? f.image : s.image);
            showEpisodes();
        });
    }

    private void showEpisodes() {
        clearRows();
        msg.setVisibility(GONE);
        final Podcasts.Sub s = open;
        Row hd = new Row();
        hd.show = s;
        View head = row(hd, s.title, "", s.image, () -> { Podcasts.toggle(a, s); paintRows(); }, null);
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));
        rows.add(head);
        for (PodcastLogic.Episode e : openFeed.episodes) {
            Row h = new Row();
            h.ep = e;
            View r = row(h, e.title, "", s.image, () -> { pp.play(e, s.title, s.image); openNow(); }, () -> {
                Podcasts.setPlayed(a, e.key(), !Podcasts.played(a, e.key()));
                paintRows();
            });
            col.addView(r, new LinearLayout.LayoutParams(-1, -2));
            rows.add(r);
        }
        paintRows();
        scroll.scrollTo(0, 0);
        if (tv && !rows.isEmpty()) rows.get(Math.min(1, rows.size() - 1)).requestFocus();
    }

    private void clearRows() {
        for (View v : rows) col.removeView(v);
        rows.clear();
    }

    private View row(Row h, String title, String sub, String pic, Runnable tap, Runnable longTap) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setClipChildren(false);
        r.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        if (h.ep == null) { // shows and the header have a picture, an episode only text
            RoundImage im = new RoundImage(a, Ui.dp(Dim.R_SMALL));
            r.addView(im, new LinearLayout.LayoutParams(Ui.dp(ICON), Ui.dp(ICON)));
            loadPic(im, pic);
        }
        LinearLayout tt = new LinearLayout(a);
        tt.setOrientation(VERTICAL);
        h.name = Ui.text(a, title, Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
        h.sub = Ui.text(a, sub, Dim.T_META, MusicUi.INK2, Ui.REGULAR);
        h.name.setSingleLine(h.ep == null);
        h.name.setMaxLines(2);
        h.name.setEllipsize(TextUtils.TruncateAt.END);
        h.sub.setSingleLine(true);
        h.sub.setEllipsize(TextUtils.TruncateAt.END);
        tt.addView(h.name, new LayoutParams(-1, -2));
        tt.addView(h.sub, new LayoutParams(-1, -2));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        if (h.ep == null) tl.leftMargin = Ui.dp(Dim.S2);
        r.addView(tt, tl);
        h.badge = Ui.text(a, "Neu", Dim.T_META, Ui.TEXT, Ui.BOLD);
        h.badge.setVisibility(GONE);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
        bl.leftMargin = Ui.dp(Dim.S1);
        r.addView(h.badge, bl);
        r.setTag(h);
        if (tv) {
            Focus.make(r, Dim.R_CARD, 1.02f, true);
            Press.click(r, 1.02f, .97f, tap);
            if (longTap != null) r.setOnLongClickListener(x -> { longTap.run(); return true; });
        } else PhoneRows.tapRow(r, tap, longTap);
        return r;
    }

    private void loadPic(RoundImage pic, String url) {
        pic.setBackground(Ui.box(0xFF1C1C1E, Dim.R_SMALL, 0, 0));
        pic.setTag(url);
        pic.set(null, false);
        if (url == null || url.isEmpty()) return;
        Img.get(a, url, bm -> { if (bm != null && url.equals(pic.getTag())) pic.set(bm, false); });
    }

    private static void setText(TextView t, String s) { if (!t.getText().toString().equals(s)) t.setText(s); }

    /** Episode texts (date, length, rest, "Neu"), the playing row highlighted, the header's subscribe state. */
    private void paintRows() {
        PodcastLogic.Episode c = pp.current();
        long now = System.currentTimeMillis();
        for (View r : rows) {
            Row h = (Row) r.getTag();
            if (h.name == null) continue; // the retry button
            if (h.ep == null) {
                if (open != null && h.show == open) setText(h.sub, Podcasts.isSub(a, open.feed) ? "Abonniert · " + (a instanceof PhoneActivity ? "antippen" : "OK") + " zum Abbestellen" : "Abonnieren");
                else if (h.sub.getText().length() == 0 && h.show != null) setText(h.sub, h.show.author);
                continue;
            }
            PodcastLogic.Episode e = h.ep;
            long pos = Podcasts.pos(a, e.key());
            boolean played = Podcasts.played(a, e.key());
            boolean on = c != null && c.key().equals(e.key());
            if (on) pos = pp.position();
            StringBuilder b = new StringBuilder(PodcastLogic.dateLabel(e.date));
            String len = PodcastLogic.lengthLabel(e.durMs);
            if (played) b.append(b.length() > 0 ? " · " : "").append("Gehört");
            else if (pos > 10_000 && e.durMs > 0) b.append(b.length() > 0 ? " · " : "").append("noch ").append(PodcastLogic.lengthLabel(e.durMs - pos));
            else if (!len.isEmpty()) b.append(b.length() > 0 ? " · " : "").append(len);
            setText(h.sub, b.toString());
            h.badge.setVisibility(PodcastLogic.isNew(e, pos, played, now) ? VISIBLE : GONE);
            h.name.setAlpha(played && !on ? .55f : 1f);
            r.setBackground(on ? Glass.panel(Dim.R_CARD) : null);
        }
    }

    /** Starts it and opens the normal Now Playing, as music does. */
    private void openNow() {
        if (a instanceof PhoneActivity) ((PhoneActivity) a).openNowPlaying();
        else if (a instanceof MainActivity) ((MainActivity) a).openNowPlaying();
    }

    /** Rows follow the player; the mini player and Now Playing of the normal player replace the page's own bar. */
    private void sync() {
        PodcastLogic.Episode e = pp.current();
        bar.setVisibility(GONE);
        if (!tv) col.setPadding(col.getPaddingLeft(), col.getPaddingTop(), col.getPaddingRight(), P.pageEnd());
        paintRows();
    }

    // ------------------------------------------------------------------ D-pad (TV)
    private final class PodBlock extends Dpad.Block {
        @Override boolean owns(View v) { return chips.contains(v) || rows.contains(v) || java.util.Arrays.asList(barBtns).contains(v); }

        @Override boolean key(int dir, View f) {
            boolean horiz = dir == Dpad.LEFT || dir == Dpad.RIGHT;
            if (chips.contains(f)) {
                int i = chips.indexOf(f);
                if (horiz) { int n = i + (dir == Dpad.LEFT ? -1 : 1); if (n >= 0 && n < chips.size()) chips.get(n).requestFocus(); return true; }
                if (dir == Dpad.UP) return false; // out to the sub tabs
                if (!rows.isEmpty()) rows.get(0).requestFocus(); else if (bar.getVisibility() == VISIBLE) play.requestFocus();
                return true;
            }
            if (rows.contains(f)) {
                int i = rows.indexOf(f);
                if (dir == Dpad.UP) { if (i > 0) rows.get(i - 1).requestFocus(); else focusFirst(); }
                else if (dir == Dpad.DOWN) { if (i + 1 < rows.size()) rows.get(i + 1).requestFocus(); else if (bar.getVisibility() == VISIBLE) play.requestFocus(); }
                return true;
            }
            if (horiz) {
                int n = java.util.Arrays.asList(barBtns).indexOf(f) + (dir == Dpad.LEFT ? -1 : 1);
                if (n >= 0 && n < barBtns.length) barBtns[n].requestFocus();
                return true;
            }
            if (dir == Dpad.UP) { if (!rows.isEmpty()) rows.get(rows.size() - 1).requestFocus(); else focusFirst(); }
            return true;
        }

        @Override boolean enter(boolean fromTop, int col) { focusFirst(); return true; }
    }
}
