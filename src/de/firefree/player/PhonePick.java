package de.firefree.player;

import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** Several songs marked in a phone list, and the bar with what to do with them. Positions, not ids: a playlist may hold a song twice. */
final class PhonePick {
    private final PhoneActivity a;
    private final FrameLayout host;
    private final ListView lv;
    private final List<AudioPlayer.Track> tracks; // the list the rows show
    private final Runnable redraw;
    private final TreeSet<Integer> at = new TreeSet<>();
    private View bar;
    private TextView count;
    private int pad;

    PhonePick(PhoneActivity a, FrameLayout host, ListView lv, List<AudioPlayer.Track> tracks, Runnable redraw) {
        this.a = a;
        this.host = host;
        this.lv = lv;
        this.tracks = tracks;
        this.redraw = redraw;
    }

    boolean active() { return bar != null; }

    /** Marks a bound row. Activated switches the swipe-to-queue off (PhoneSwipe). */
    void paint(View row, int i) {
        row.setActivated(active());
        row.setForeground(at.contains(i) ? new ColorDrawable(0x331ED760) : null);
    }

    void toggle(int i) {
        if (!at.remove(i)) at.add(i);
        if (at.isEmpty()) { end(); return; }
        if (bar == null) show();
        count.setText(at.size() + " markiert");
        redraw.run();
    }

    void end() {
        if (bar == null) return;
        at.clear();
        host.removeView(bar);
        bar = null;
        lv.setPadding(lv.getPaddingLeft(), lv.getPaddingTop(), lv.getPaddingRight(), pad);
        redraw.run();
    }

    private void show() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(P.S1), Ui.dp(P.S1), Ui.dp(P.S1), Ui.dp(P.S1));
        box.setBackground(Ui.box(0xF2141416, P.R_PANEL, 0x1FFFFFFF, Math.max(1, Ui.dp(1))));
        box.setClickable(true);
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        count = Ui.text(a, "", P.T_BODY, Ui.TEXT, Ui.BOLD);
        count.setPadding(Ui.dp(P.S1), 0, 0, 0);
        head.addView(count, new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(button("Fertig", this::end), new LinearLayout.LayoutParams(-2, Ui.dp(40)));
        box.addView(head);
        AudioPlayer ap = AudioPlayer.get(a, a.jf);
        LinearLayout row = null;
        String[] names = {"Abspielen", "Als Nächstes", "Warteschlange", "Zur Playlist"};
        for (int k = 0; k < names.length; k++) {
            final int what = k;
            if (k % 2 == 0) box.addView(row = new LinearLayout(a)); // two per line: the words stay whole
            row.addView(button(names[k], () -> {
                List<AudioPlayer.Track> l = new ArrayList<>();
                for (int i : at) if (i < tracks.size()) l.add(tracks.get(i));
                end();
                if (l.isEmpty()) return;
                if (what == 3) {
                    List<String> ids = new ArrayList<>();
                    for (AudioPlayer.Track t : l) ids.add(t.id());
                    PhoneTrackMenu.pickPlaylist(a, ids);
                } else if (what == 0 || !ap.hasTrack()) ap.playList(l, 0, false);
                else if (what == 1) {
                    for (int i = l.size() - 1; i >= 0; i--) ap.playNext(l.get(i)); // reversed: the first marked ends up next
                    PhoneTrackMenu.say(a, "Wird als Nächstes gespielt");
                } else {
                    ap.addAll(l);
                    PhoneTrackMenu.say(a, "Zur Warteschlange hinzugefügt");
                }
            }), new LinearLayout.LayoutParams(0, Ui.dp(44), 1f));
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lp.leftMargin = lp.rightMargin = Ui.dp(P.S3);
        lp.bottomMargin = P.pageEnd(); // above the mini player and the tab bar
        host.addView(box, lp);
        bar = box;
        pad = lv.getPaddingBottom();
        lv.setPadding(lv.getPaddingLeft(), lv.getPaddingTop(), lv.getPaddingRight(), pad + Ui.dp(144));
    }

    private TextView button(String s, Runnable r) {
        TextView t = Ui.text(a, s, P.T_META, Ui.TEXT, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(P.S1), 0, Ui.dp(P.S1), 0);
        PhoneNowPlaying.tap(t, r);
        return t;
    }
}
