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
 * "Radio" page of the music screen, shared by TV (MusicView, D-pad via block()) and phone (PhoneMusic, touch). A chip row (Favoriten,
 * Beliebt, genres, Suche) picks the list, one row per station below, a bar with the playing station at the bottom. TV: OK plays, long
 * OK toggles the favourite. Phone: tap plays, heart toggles. Data: Radio, sound: RadioPlayer.
 */
final class RadioView extends LinearLayout implements RadioPlayer.Listener {
    private static final String[] CHIPS = {"Favoriten", "Beliebt", "Pop", "Rock", "Hits", "News", "Jazz", "Klassik", "Elektronik", "Suche"};
    private static final String[] TAGS = {null, null, "pop", "rock", "hits", "news", "jazz", "classical", "electronic"}; // radio-browser tags
    private static final int POP = 1, SEARCH = 9;
    private static final int ICON = 48;

    private final Activity a;
    private final boolean tv;
    private final AudioPlayer ap;
    private final RadioPlayer rp;
    private final SoftScroll scroll;
    private final LinearLayout col;
    private final HorizontalScrollView chipScroll;
    private final List<TextView> chips = new ArrayList<>();
    private final TextView msg;
    private final List<View> rows = new ArrayList<>();
    private List<RadioLogic.Station> shown = new ArrayList<>();
    private final LinearLayout bar;
    private final RoundImage barPic;
    private final TextView barName, barSub, stop, sleep;
    private final IconView barFav;
    private final Dpad.Block block = new RadioBlock();
    private int sel = -1, gen;
    private String query = "", barKey = "";
    private boolean started;

    private static final class Row {
        RadioLogic.Station s;
        TextView name;
        IconView heart;
    }

    RadioView(Activity a, boolean tv, AudioPlayer ap) {
        super(a);
        this.a = a;
        this.tv = tv;
        this.ap = ap;
        rp = RadioPlayer.get(a, ap);
        setOrientation(VERTICAL);
        setClipChildren(false);
        int edge = tv ? Dim.EDGE : P.EDGE;

        chipScroll = new HorizontalScrollView(a);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout chipRow = new LinearLayout(a);
        chipRow.setOrientation(HORIZONTAL);
        chipRow.setGravity(tv ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        chipScroll.setFillViewport(tv); // centred like the bars above
        chipRow.setPadding(Ui.dp(edge), Ui.dp(Dim.S1), Ui.dp(edge), Ui.dp(Dim.S1));
        chipScroll.addView(chipRow, new HorizontalScrollView.LayoutParams(-2, -1));
        if (!tv) { // phone: alarm clock page (not one of the list chips)
            TextView w = MusicUi.pill(a, "Wecker", false);
            Press.click(w, Focus.SCALE, .94f, () -> PhoneAlarm.open(a, ap));
            chipRow.addView(w, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL)));
        }
        for (int i = 0; i < CHIPS.length; i++) {
            final int idx = i;
            TextView t = MusicUi.pill(a, CHIPS[i], false);
            Press.click(t, Focus.SCALE, .94f, () -> { if (idx == SEARCH) ask(); else select(idx); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
            if (i > 0 || !tv) lp.leftMargin = Ui.dp(Dim.S1);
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

        // ---- playing bar
        bar = new LinearLayout(a);
        bar.setOrientation(HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        bar.setBackground(Glass.panel(Dim.R_PANEL));
        bar.setVisibility(GONE);
        barPic = new RoundImage(a, Ui.dp(Dim.R_SMALL));
        bar.addView(barPic, new LinearLayout.LayoutParams(Ui.dp(ICON - 8), Ui.dp(ICON - 8)));
        LinearLayout tt = new LinearLayout(a);
        tt.setOrientation(VERTICAL);
        barName = Ui.text(a, "", Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
        barSub = Ui.text(a, "", Dim.T_META, MusicUi.INK2, Ui.REGULAR);
        for (TextView t : new TextView[] {barName, barSub}) { t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); tt.addView(t, new LayoutParams(-1, -2)); }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S1H);
        bar.addView(tt, tl);
        sleep = MusicUi.pill(a, "Timer", false);
        Press.click(sleep, Focus.SCALE, .94f, () -> rp.sleepIn(AlarmLogic.nextSleep(rp.sleepMin())));
        LinearLayout.LayoutParams zl = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
        zl.leftMargin = Ui.dp(Dim.S1);
        bar.addView(sleep, zl);
        stop = MusicUi.pill(a, "Stopp", false);
        Press.click(stop, Focus.SCALE, .94f, () -> { rp.stop(); if (tv) focusFirst(); });
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
        sl.leftMargin = Ui.dp(Dim.S1);
        bar.addView(stop, sl);
        barFav = new IconView(a, IconView.HEART, Dim.ICON);
        barFav.setColor(0xFFF0F0F2);
        barFav.setBackground(Glass.circle());
        Focus.make(barFav, Dim.CTRL / 2f);
        Press.click(barFav, Focus.SCALE, .94f, () -> { if (rp.current() != null) toggle(rp.current()); });
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
        fl.leftMargin = Ui.dp(Dim.S1);
        bar.addView(barFav, fl);
        LayoutParams bl = new LayoutParams(-1, -2);
        bl.leftMargin = Ui.dp(edge);
        bl.rightMargin = Ui.dp(edge);
        bl.bottomMargin = tv ? Ui.dp(Dim.S1H) : 0;
        addView(bar, bl);
    }

    Dpad.Block block() { return block; }

    /** The page was opened: loads the first list once (favourites when there are some, else the top stations). */
    void activate() {
        if (started) return;
        started = true;
        select(Radio.favs(a).isEmpty() ? POP : 0);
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

    void focusFirst() { chips.get(Math.max(0, Math.min(sel, chips.size() - 1))).requestFocus(); }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); rp.addListener(this); sync(); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); rp.removeListener(this); }
    @Override public void radioChanged() { sync(); }

    // ------------------------------------------------------------------ lists
    private void select(int i) {
        sel = i;
        final int g = ++gen;
        for (int k = 0; k < chips.size(); k++) MusicUi.style(chips.get(k), k == i);
        if (i == 0) { showList(Radio.favs(a), "Noch keine Favoriten."); return; }
        showList(new ArrayList<>(), "Lädt …");
        Radio.Cb cb = (l, ok) -> { if (g == gen) showList(l, ok ? "Keine Sender gefunden." : "Keine Verbindung."); };
        if (i == POP) Radio.top(cb);
        else if (i == SEARCH) Radio.search(query, cb);
        else Radio.tag(TAGS[i], cb);
    }

    private void ask() {
        if (!(a instanceof PhoneActivity)) { TvKeyboard.ask(a, "Sender oder Stichwort", query, this::search); return; }
        EditText in = new EditText(a);
        in.setSingleLine(true);
        in.setText(query);
        in.setHint("Sender oder Stichwort");
        in.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        in.setTextColor(Ui.TEXT);
        in.setHintTextColor(Ui.INK3);
        TextView ttl = Ui.text(a, "Radio suchen", Dim.T_BODY, Ui.TEXT, Ui.BOLD);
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
        chips.get(SEARCH).setText("„" + q + "“");
        select(SEARCH);
    }

    private void showList(List<RadioLogic.Station> l, String empty) {
        for (View v : rows) col.removeView(v);
        rows.clear();
        shown = l;
        msg.setText(l.isEmpty() ? empty : "");
        msg.setVisibility(l.isEmpty() ? VISIBLE : GONE);
        for (RadioLogic.Station s : l) {
            View r = row(s);
            col.addView(r, new LinearLayout.LayoutParams(-1, -2));
            rows.add(r);
        }
        if ("Keine Verbindung.".equals(empty) && l.isEmpty()) addRetry();
        paintRows();
    }

    /** "Erneut versuchen" under the message, one of the rows so the D-pad reaches it. */
    private void addRetry() {
        TextView t = MusicUi.pill(a, "Erneut versuchen", false);
        t.setTag(new Row());
        Press.click(t, Focus.SCALE, .94f, () -> { chips.get(sel).requestFocus(); select(sel); });
        col.addView(t, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL)));
        rows.add(t);
    }

    private View row(RadioLogic.Station s) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setClipChildren(false);
        r.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        RoundImage pic = new RoundImage(a, Ui.dp(Dim.R_SMALL));
        r.addView(pic, new LinearLayout.LayoutParams(Ui.dp(ICON), Ui.dp(ICON)));
        loadPic(pic, s.favicon);
        LinearLayout tt = new LinearLayout(a);
        tt.setOrientation(VERTICAL);
        Row h = new Row();
        h.s = s;
        h.name = Ui.text(a, s.name, Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
        TextView sub = Ui.text(a, s.sub(), Dim.T_META, MusicUi.INK2, Ui.REGULAR);
        for (TextView t : new TextView[] {h.name, sub}) { t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); tt.addView(t, new LayoutParams(-1, -2)); }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S2);
        r.addView(tt, tl);
        h.heart = new IconView(a, IconView.HEART, tv ? Dim.ICON : P.ICON);
        h.heart.setColor(0xFFF0F0F2);
        r.addView(h.heart, new LinearLayout.LayoutParams(Ui.dp(tv ? Dim.CTRL : 44), Ui.dp(tv ? Dim.CTRL : 44)));
        r.setTag(h);
        if (tv) {
            Focus.make(r, Dim.R_CARD, 1.02f, true);
            Press.click(r, 1.02f, .97f, () -> { rp.play(s); openNow(); });
            r.setOnLongClickListener(x -> { toggle(s); return true; });
        } else {
            PhoneRows.tapRow(r, () -> { rp.play(s); openNow(); }, () -> toggle(s));
            PhoneRows.tap(h.heart, () -> toggle(s), null);
        }
        return r;
    }

    private void loadPic(RoundImage pic, String url) {
        pic.setBackground(Ui.box(0xFF1C1C1E, Dim.R_SMALL, 0, 0));
        pic.setTag(url);
        pic.set(null, false);
        if (url.isEmpty()) return;
        Img.get(a, url, bm -> { if (bm != null && url.equals(pic.getTag())) pic.set(bm, false); });
    }

    private void toggle(RadioLogic.Station s) {
        View f = a.getCurrentFocus();
        int at = rows.indexOf(f);
        Radio.toggleFav(a, s);
        if (sel == 0) { // the favourites list itself changes: rebuild, the focus stays near where it was
            showList(Radio.favs(a), "Noch keine Favoriten.");
            if (at >= 0) (rows.isEmpty() ? chips.get(0) : rows.get(Math.min(at, rows.size() - 1))).requestFocus();
        }
        sync();
    }

    /** Playing row highlighted, hearts up to date. */
    private void paintRows() {
        RadioLogic.Station c = rp.current();
        for (View r : rows) {
            Row h = (Row) r.getTag();
            if (h.s == null) continue; // the retry button
            boolean on = c != null && c.key().equals(h.s.key());
            r.setBackground(on ? Glass.panel(Dim.R_CARD) : null);
            h.heart.setFilled(Radio.isFav(a, h.s));
        }
    }

    /** Starts it and opens the normal Now Playing, as music does. */
    private void openNow() {
        if (a instanceof PhoneActivity) ((PhoneActivity) a).openNowPlaying();
        else if (a instanceof MainActivity) ((MainActivity) a).openNowPlaying();
    }

    /** Rows follow the player; the mini player and Now Playing of the normal player replace the page's own bar. */
    private void sync() {
        RadioLogic.Station s = rp.current();
        bar.setVisibility(GONE);
        if (!tv) col.setPadding(col.getPaddingLeft(), col.getPaddingTop(), col.getPaddingRight(), P.pageEnd());
        paintRows();
    }

    // ------------------------------------------------------------------ D-pad (TV)
    private final class RadioBlock extends Dpad.Block {
        @Override boolean owns(View v) { return chips.contains(v) || rows.contains(v) || v == sleep || v == stop || v == barFav; }

        @Override boolean key(int dir, View f) {
            boolean horiz = dir == Dpad.LEFT || dir == Dpad.RIGHT;
            if (chips.contains(f)) {
                int i = chips.indexOf(f);
                if (horiz) { int n = i + (dir == Dpad.LEFT ? -1 : 1); if (n >= 0 && n < chips.size()) chips.get(n).requestFocus(); return true; }
                if (dir == Dpad.UP) return false; // out to the sub tabs
                if (!rows.isEmpty()) rows.get(0).requestFocus(); else if (bar.getVisibility() == VISIBLE) stop.requestFocus();
                return true;
            }
            if (rows.contains(f)) {
                int i = rows.indexOf(f);
                if (dir == Dpad.UP) { if (i > 0) rows.get(i - 1).requestFocus(); else focusFirst(); }
                else if (dir == Dpad.DOWN) { if (i + 1 < rows.size()) rows.get(i + 1).requestFocus(); else if (bar.getVisibility() == VISIBLE) stop.requestFocus(); }
                return true;
            }
            if (horiz) { // the bar: Timer <-> Stopp <-> Favorit
                View[] o = {sleep, stop, barFav};
                int n = (f == sleep ? 0 : f == stop ? 1 : 2) + (dir == Dpad.LEFT ? -1 : 1);
                if (n >= 0 && n < 3) o[n].requestFocus();
                return true;
            }
            if (dir == Dpad.UP) { if (!rows.isEmpty()) rows.get(rows.size() - 1).requestFocus(); else focusFirst(); }
            return true;
        }

        @Override boolean enter(boolean fromTop, int col) { focusFirst(); return true; }
    }
}
