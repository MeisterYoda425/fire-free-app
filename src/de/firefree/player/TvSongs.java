package de.firefree.player;

import android.app.Activity;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

/**
 * "Lieder" on the TV: a count line over a recycling list. The list holds the focus itself and marks the selected row,
 * so only a screenful of views exists however long the library is. The remote comes in through block() and ok().
 */
final class TvSongs extends FrameLayout {
    private final Activity a;
    private final AudioPlayer ap;
    private final java.util.function.Consumer<AudioPlayer.Track> menu;
    private final TextView status;
    private final ListView lv;
    private final Rows adapter = new Rows();
    final Songs songs;
    private int sel;
    private boolean okDown;

    TvSongs(Activity a, Jf jf, AudioPlayer ap, Runnable filtersKnown, java.util.function.Consumer<AudioPlayer.Track> menu) {
        super(a);
        this.a = a;
        this.ap = ap;
        this.menu = menu;
        status = Ui.text(a, "", Dim.T_META, MusicUi.INK3, Ui.REGULAR);
        status.setPadding(Ui.dp(Dim.EDGE + Dim.S1), 0, 0, 0);
        addView(status, new LayoutParams(-1, Ui.dp(Dim.S3)));
        lv = new ListView(a);
        lv.setDivider(null);
        lv.setSelector(new android.graphics.drawable.ColorDrawable(0));
        lv.setVerticalScrollBarEnabled(false);
        lv.setFocusable(true);
        lv.setClipToPadding(false);
        lv.setPadding(Ui.dp(Dim.EDGE), 0, Ui.dp(Dim.EDGE), Ui.dp(Dim.MINI_H + Dim.S3));
        lv.setAdapter(adapter);
        lv.setOnFocusChangeListener((v, f) -> { okDown = false; paint(); });
        LayoutParams lp = new LayoutParams(-1, -1);
        lp.topMargin = Ui.dp(Dim.S3);
        addView(lv, lp);
        songs = new Songs(jf, this::changed, filtersKnown);
        songs.restart();
    }

    private void changed() {
        if (songs.list.isEmpty()) { sel = 0; lv.setSelection(0); }
        status.setText(songs.status());
        adapter.notifyDataSetChanged();
    }

    boolean focused() { return lv.hasFocus(); }

    void focusList() { if (!songs.list.isEmpty()) lv.requestFocus(); }

    void toTop() {
        sel = 0;
        lv.setSelection(0);
        paint();
    }

    /** Background of the selected row and the colour of the playing one, for the rows on screen. */
    void paint() {
        for (int i = 0; i < lv.getChildCount(); i++) if (lv.getChildAt(i) instanceof Row) ((Row) lv.getChildAt(i)).paint();
    }

    private boolean move(int d) {
        int n = sel + d;
        if (n < 0) return false;
        if (n >= songs.list.size()) {
            if (songs.complete()) return false;
            songs.more(); // the next page is on its way: stay
            return true;
        }
        sel = n;
        int rowH = Ui.dp(Dim.S4 + Dim.S1), room = lv.getHeight() - lv.getPaddingBottom();
        View row = lv.getChildAt(n - lv.getFirstVisiblePosition());
        if (row == null || row.getTop() < 0 || row.getBottom() > room) lv.setSelectionFromTop(n, d > 0 ? Math.max(0, room - rowH) : 0);
        paint();
        if (!songs.failed && n > songs.list.size() - 50) songs.more();
        return true;
    }

    /** OK: released = play (the playing song: pause), held = the song's menu. */
    boolean ok(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) okDown = true;
            else if (okDown && sel < songs.list.size()) { okDown = false; menu.accept(songs.list.get(sel)); }
        } else if (okDown && sel < songs.list.size()) {
            okDown = false;
            AudioPlayer.Track cur = ap.current();
            if (cur != null && cur.id().equals(songs.list.get(sel).id())) ap.toggle(); else songs.play(ap, sel);
        }
        return true;
    }

    Dpad.Block block() {
        return new Dpad.Block() {
            @Override boolean owns(View v) { return v == lv; }
            @Override boolean usable() { return !songs.list.isEmpty(); }
            @Override boolean enter(boolean fromTop, int col) {
                if (songs.list.isEmpty()) return false;
                lv.requestFocus();
                return true;
            }
            @Override boolean key(int dir, View f) {
                if (dir == Dpad.UP) return move(-1);
                if (dir == Dpad.DOWN) return move(1);
                return true;
            }
        };
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return songs == null ? 0 : songs.list.size(); }
        @Override public Object getItem(int i) { return songs.list.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Row r = v instanceof Row ? (Row) v : new Row();
            r.bind(i);
            return r;
        }
    }

    private final class Row extends LinearLayout {
        final RoundImage pic;
        final TextView name, artist, album, year, plays, dur;
        int index;

        Row() {
            super(a);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1H), 0);
            pic = new RoundImage(a, Ui.dp(Dim.R_SMALL));
            addView(pic, new LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL)));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(VERTICAL);
            name = MusicUi.text(a, "", Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
            artist = MusicUi.text(a, "", Dim.T_META, MusicUi.INK3, Ui.REGULAR);
            tx.addView(name, new LayoutParams(-1, -2));
            tx.addView(artist, new LayoutParams(-1, -2));
            LayoutParams xl = new LayoutParams(0, -2, 3f);
            xl.leftMargin = xl.rightMargin = Ui.dp(Dim.S2);
            addView(tx, xl);
            album = MusicUi.text(a, "", Dim.T_META, MusicUi.INK3, Ui.REGULAR);
            addView(album, new LayoutParams(0, -2, 2f));
            year = column(56);
            plays = column(40);
            dur = column(56);
            setLayoutParams(new AbsListView.LayoutParams(-1, Ui.dp(Dim.S4 + Dim.S1)));
        }

        private TextView column(int dp) {
            TextView t = Ui.text(a, "", Dim.T_META, MusicUi.INK3, Ui.REGULAR);
            t.setGravity(Gravity.END);
            addView(t, new LayoutParams(Ui.dp(dp), -2));
            return t;
        }

        void bind(int i) {
            index = i;
            AudioPlayer.Track t = songs.list.get(i);
            Img.into(pic, MusicUi.pic(t.it, Dim.CTRL));
            name.setText(t.title);
            artist.setText(t.artist);
            album.setText(t.album);
            year.setText(t.it.year > 0 ? String.valueOf(t.it.year) : "");
            org.json.JSONObject ud = t.raw == null ? null : t.raw.optJSONObject("UserData");
            int n = ud == null ? 0 : ud.optInt("PlayCount");
            plays.setText(n > 0 ? String.valueOf(n) : "");
            dur.setText(t.runMs > 0 ? AudioLogic.clock(t.runMs) : "");
            paint();
        }

        void paint() {
            setBackground(index == sel && lv.hasFocus() ? Ui.box(0x33FFFFFF, Dim.R_CARD, 0, 0) : null);
            AudioPlayer.Track cur = ap.current();
            name.setTextColor(cur != null && index < songs.list.size() && cur.id().equals(songs.list.get(index).id()) ? 0xFF1ED760 : Ui.TEXT);
        }
    }
}
