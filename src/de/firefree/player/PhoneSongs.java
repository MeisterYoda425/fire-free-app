package de.firefree.player;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

/** "Lieder" of the phone's Musik tab: every song, sorted and filtered, in a recycling list that loads page by page. */
final class PhoneSongs extends FrameLayout {
    private final PhoneActivity a;
    private final AudioPlayer ap;
    private final ListView lv;
    private final LinearLayout chips;
    private final TextView status;
    private final Songs songs;
    private final Rows adapter = new Rows();
    final PhonePick pick;

    PhoneSongs(PhoneActivity a, int headPx) {
        super(a);
        this.a = a;
        ap = AudioPlayer.get(a, a.jf);

        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.VERTICAL);
        LinearLayout play = new LinearLayout(a);
        play.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), Ui.dp(P.S2));
        play.addView(big("Abspielen", false), new LinearLayout.LayoutParams(0, Ui.dp(P.CTA), 1f));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, Ui.dp(P.CTA), 1f);
        sl.leftMargin = Ui.dp(P.S2);
        play.addView(big("Zufall", true), sl);
        head.addView(play);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        chips = new LinearLayout(a);
        chips.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        hs.addView(chips, new FrameLayout.LayoutParams(-2, -2));
        head.addView(hs);
        status = Ui.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
        status.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S2), Ui.dp(P.EDGE), Ui.dp(P.S1));
        head.addView(status);

        lv = new ListView(a);
        lv.setDivider(null);
        lv.setSelector(new android.graphics.drawable.ColorDrawable(0));
        lv.setVerticalScrollBarEnabled(false);
        lv.setClipToPadding(false);
        lv.setPadding(0, headPx + Ui.dp(Dim.S0), 0, P.pageEnd());
        lv.addHeaderView(head, null, false);
        lv.setAdapter(adapter);
        addView(lv, new LayoutParams(-1, -1));

        songs = new Songs(a.jf, this::changed, this::fillChips);
        pick = new PhonePick(a, this, lv, songs.list, adapter::notifyDataSetChanged);
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int state) {
                if (state == SCROLL_STATE_TOUCH_SCROLL && songs.failed) songs.more(); // a swipe tries again
            }

            @Override public void onScroll(AbsListView v, int first, int visible, int count) {
                if (!songs.failed && songs.total >= 0 && first + visible > songs.list.size() - 50) songs.more();
            }
        });
        fillChips();
        songs.restart();
    }

    void scrollTop() { PhoneCommon.scrollTop(lv); }

    private void changed() {
        if (songs.list.isEmpty()) pick.end(); // new filter or sort: the marked positions are gone
        status.setText(songs.status());
        adapter.notifyDataSetChanged();
    }

    private View big(String label, boolean shuffle) {
        TextView t = Ui.text(a, label, P.T_BODY, shuffle ? Ui.TEXT : 0xFF000000, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(shuffle ? Glass.panel(P.CTA / 2f) : Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
        PhoneNowPlaying.tap(t, () -> songs.playAll(ap, shuffle, s -> PhoneTrackMenu.say(a, s)));
        return t;
    }

    private void fillChips() {
        chips.removeAllViews();
        for (int kind : songs.pills()) {
            boolean on = songs.active(kind);
            TextView p = Ui.text(a, songs.label(kind), P.T_META, on ? 0xFF000000 : 0xD9FFFFFF, Ui.BOLD);
            p.setGravity(Gravity.CENTER);
            p.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
            p.setBackground(on ? Ui.box(0xFFFFFFFF, 16, 0, 0) : Glass.panel(16));
            PhoneNowPlaying.tap(p, () -> {
                PhoneSheet s = PhoneSheet.of(a);
                java.util.List<String> names = songs.options(kind);
                for (int i = 0; i < names.size(); i++) {
                    final int k = i;
                    s.row(-1, names.get(i), null, () -> { songs.choose(kind, k); fillChips(); }).checked = i == songs.chosen(kind);
                }
                s.show();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(32));
            lp.rightMargin = Ui.dp(P.S1);
            chips.addView(p, lp);
        }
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
        final TextView name, sub, dur;
        int index;

        Row() {
            super(a);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
            pic = new RoundImage(a, Ui.dp(P.R_SMALL));
            addView(pic, new LayoutParams(Ui.dp(44), Ui.dp(44)));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(VERTICAL);
            name = MusicUi.text(a, "", P.T_BODY + 1, Ui.TEXT, Ui.MEDIUM);
            sub = MusicUi.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
            tx.addView(name, new LayoutParams(-1, -2));
            tx.addView(sub, new LayoutParams(-1, -2));
            LayoutParams xl = new LayoutParams(0, -2, 1f);
            xl.leftMargin = xl.rightMargin = Ui.dp(P.GAP);
            addView(tx, xl);
            dur = Ui.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
            addView(dur, new LayoutParams(-2, -2));
            setLayoutParams(new AbsListView.LayoutParams(-1, Ui.dp(56)));
            PhoneNowPlaying.tap(this, () -> {
                if (pick.active()) { pick.toggle(index); return; }
                AudioPlayer.Track cur = ap.current();
                if (cur != null && cur.id().equals(songs.list.get(index).id())) ap.toggle(); else songs.play(ap, index);
            });
            PhoneSwipe.queue(this, () -> {
                AudioPlayer.Track t = songs.list.get(index);
                if (ap.hasTrack()) ap.addToQueue(t); else songs.play(ap, index);
            });
            setOnLongClickListener(v -> {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                final int i = index;
                if (pick.active()) pick.toggle(i);
                else PhoneTrackMenu.show(a, songs.list.get(i), true, null, s -> s.row(PhoneNowIcon.QUEUE, "Auswählen", null, () -> pick.toggle(i)));
                return true;
            });
        }

        void bind(int i) {
            index = i;
            AudioPlayer.Track t = songs.list.get(i);
            Img.into(pic, MusicUi.pic(t.it, 44));
            name.setText(t.title);
            sub.setText(t.artist.isEmpty() ? t.album : t.album.isEmpty() ? t.artist : t.artist + " · " + t.album);
            dur.setText(t.runMs > 0 ? AudioLogic.clock(t.runMs) : "");
            pick.paint(this, i);
        }
    }
}
