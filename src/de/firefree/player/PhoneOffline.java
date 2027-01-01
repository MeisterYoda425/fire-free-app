package de.firefree.player;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import de.firefree.player.DownloadLogic.Entry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * Offline start page of the phone (opens by itself when the server cannot be reached, see PhoneActivity/PhoneMusic): built like the music
 * start page: a hero card (where you left off, else the last download), then rows of cover cards: Musik, Hörbücher, Filme, Serien, and a
 * line to the full Downloads page. Everything comes from the index and the stored pictures (Img finds them without a connection).
 */
final class PhoneOffline extends Screen implements Downloads.Listener {
    private final PhoneActivity a;
    private final LinearLayout col;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable rebuild = this::build;
    private boolean destroyed;
    private ScrollView sv;

    PhoneOffline(PhoneActivity a) {
        super(a);
        this.a = a;
        setBackgroundColor(Ui.BG);
        sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        sv.setClipToPadding(false);
        sv.setPadding(0, 0, 0, P.pageEnd());
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        addView(sv, new LayoutParams(-1, -1));

        Ico back = new Ico(a, Ico.LEFT, 22);
        back.setColor(0xFFFFFFFF);
        back.setBackground(Ui.oval(0x99000000, 0x1FFFFFFF, Math.max(1, Ui.dp(1))));
        PhoneNowPlaying.tap(back, a::back);
        LayoutParams bl = new LayoutParams(Ui.dp(40), Ui.dp(40), Gravity.TOP | Gravity.START);
        bl.leftMargin = Ui.dp(P.EDGE);
        bl.topMargin = P.top + Ui.dp(P.TOP_GAP);
        addView(back, bl);

        Downloads.addListener(this);
        Downloads.backfill(a);
        build();
    }

    @Override boolean handleKey(KeyEvent e) { return false; }
    @Override void resume() { build(); }
    @Override void destroy() { destroyed = true; ui.removeCallbacks(rebuild); Downloads.removeListener(this); }
    @Override public void changed() { if (!destroyed) { ui.removeCallbacks(rebuild); ui.postDelayed(rebuild, 1000); } }

    // ------------------------------------------------------------------ model

    private static AudioPlayer.Track track(Entry e) {
        try { return e.raw == null ? null : AudioPlayer.Track.of(new JSONObject(e.raw)); } catch (Exception ex) { return null; }
    }

    private static boolean isBook(Entry e) {
        try {
            org.json.JSONArray g = e.raw == null ? null : new JSONObject(e.raw).optJSONArray("Genres");
            for (int i = 0; g != null && i < g.length(); i++) if (DownloadLogic.isBookGenre(g.optString(i))) return true;
        } catch (Exception ignored) {}
        return false;
    }

    private static String pic(String id, int h) { return Jf.base + "/Items/" + id + "/Images/Primary?maxHeight=" + h + "&quality=80"; }

    /** Rebuilds the page and puts the scroll position back (PH-31). */
    private void build() {
        if (destroyed) return;
        final int sy = sv.getScrollY();
        doBuild();
        if (sy > 0) sv.post(() -> sv.scrollTo(0, sy));
    }

    private void doBuild() {
        col.removeAllViews();
        List<Entry> all = Downloads.done(a);
        long used = 0;
        for (Entry e : all) used += e.size;
        List<Entry> music = new ArrayList<>(), books = new ArrayList<>(), films = new ArrayList<>(), eps = new ArrayList<>();
        for (Entry e : all) { if (e.isAudio()) (isBook(e) ? books : music).add(e); else if (e.isEpisode()) eps.add(e); else films.add(e); }
        films.sort(DownloadLogic.VIDEO);

        LinearLayout hd = new LinearLayout(a);
        hd.setOrientation(LinearLayout.VERTICAL);
        hd.setPadding(Ui.dp(P.EDGE), P.top + Ui.dp(P.TOP_GAP + 52), Ui.dp(P.EDGE), Ui.dp(P.GAP));
        hd.addView(Ui.text(a, "Offline", P.T_PAGE, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = Ui.dp(Dim.S0);
        hd.addView(Ui.text(a, all.isEmpty() ? "Nichts auf dem Gerät" : "Keine Verbindung · " + all.size() + " Titel · " + DownloadLogic.size(used), P.T_BODY, Ui.INK3, Ui.REGULAR), sl);
        col.addView(hd, new LinearLayout.LayoutParams(-1, -2));

        hero(all, music, books, films, eps);

        if (!music.isEmpty()) albumRow("Musik", music);
        if (!books.isEmpty()) albumRow("Hörbücher", books);
        if (!films.isEmpty()) {
            List<Card> l = new ArrayList<>();
            for (Entry e : films) l.add(new Card(e.coverId, e.title, e.year > 0 ? String.valueOf(e.year) : "", () -> Downloads.playLocal(a, a.jf, e)));
            row("Filme", l, true);
        }
        if (!eps.isEmpty()) {
            List<Card> l = new ArrayList<>();
            for (Map.Entry<String, List<Entry>> g : DownloadLogic.bySeries(eps).entrySet()) {
                Entry f = g.getValue().get(0);
                int n = g.getValue().size();
                l.add(new Card(f.coverId, f.series == null ? "Serie" : f.series, n + (n == 1 ? " Folge" : " Folgen"), () -> a.push(new PhoneDownloads(a, "s" + g.getKey()))));
            }
            row("Serien", l, true);
        }
        // a line to the full page (sizes, queue, removing)
        LinearLayout tile = new LinearLayout(a);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
        tile.setBackground(Glass.panel(P.R_CARD));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(Ui.text(a, "Downloads verwalten", P.T_LEAD, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        tx.addView(Ui.text(a, DownloadLogic.size(used) + " auf diesem Gerät", P.T_META, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        tile.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        PhoneNowPlaying.tap(tile, () -> a.push(new PhoneDownloads(a, null)));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, Ui.dp(60));
        tl.leftMargin = tl.rightMargin = Ui.dp(P.EDGE);
        tl.topMargin = Ui.dp(P.S3);
        col.addView(tile, tl);
    }

    // ------------------------------------------------------------------ hero

    /** Where you left off (the song that was playing, if it is downloaded), else the album/film that was downloaded last. */
    private void hero(List<Entry> all, List<Entry> music, List<Entry> books, List<Entry> films, List<Entry> eps) {
        if (all.isEmpty()) return;
        List<Entry> audio = new ArrayList<>(music);
        audio.addAll(books);
        Entry pick = null;
        boolean resume = false;
        try {
            AudioPlayer.Track cur = AudioPlayer.get(a, a.jf).current();
            if (cur != null) for (Entry e : audio) if (e.id.equals(cur.id())) { pick = e; resume = true; break; }
        } catch (Throwable ignored) {}
        if (pick == null) for (Entry e : all) if (pick == null || e.date > pick.date) pick = e;
        final Entry h = pick;
        String title, sub;
        Runnable play;
        if (h.isAudio()) {
            List<Entry> album = null;
            for (List<Entry> g : DownloadLogic.byAlbum(audio).values()) for (Entry e : g) if (e == h) album = g;
            final List<Entry> tracks = album == null ? java.util.Collections.singletonList(h) : album;
            title = h.album == null || h.album.isEmpty() ? h.title : h.album;
            String who = h.albumArtist == null || h.albumArtist.isEmpty() ? h.artist : h.albumArtist;
            sub = (who == null ? "" : who) + (tracks.size() > 1 ? (who == null || who.isEmpty() ? "" : " · ") + tracks.size() + " Titel" : "");
            play = () -> playAlbum(tracks, Math.max(0, tracks.indexOf(h)));
        } else if (h.isEpisode()) {
            title = h.series == null ? h.title : h.series;
            sub = (h.season == 0 ? "Extra" : "S" + h.season + " E" + h.episode) + " · " + h.title;
            play = () -> Downloads.playLocal(a, a.jf, h);
        } else {
            title = h.title;
            sub = h.year > 0 ? String.valueOf(h.year) : "";
            play = () -> Downloads.playLocal(a, a.jf, h);
        }

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(P.S2), Ui.dp(P.S2), Ui.dp(P.S2), Ui.dp(P.S2));
        card.setBackground(Ui.box(0x14FFFFFF, P.R_PANEL, 0x14FFFFFF, Math.max(1, Ui.dp(1))));
        LinearLayout top = new LinearLayout(a);
        RoundImage cv = new RoundImage(a, Ui.dp(P.R_CARD));
        Img.into(cv, new Jf.Pic(pic(h.coverId, 320), null));
        top.addView(cv, new LinearLayout.LayoutParams(Ui.dp(116), Ui.dp(116)));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setGravity(Gravity.CENTER_VERTICAL);
        TextView k = MusicUi.text(a, resume ? "WEITERHÖREN" : "ZULETZT GELADEN", 11, 0xFF9A9AA2, Ui.BOLD);
        k.setLetterSpacing(.08f);
        tx.addView(k, new LinearLayout.LayoutParams(-1, -2));
        TextView t = Ui.text(a, title, P.T_ROW, Ui.TEXT, Ui.BOLD);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(Dim.S0);
        tx.addView(t, tl);
        tx.addView(MusicUi.text(a, sub, 14, 0xFFD0D0D6, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
        xl.leftMargin = Ui.dp(P.GAP);
        top.addView(tx, xl);
        card.addView(top, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout btn = new LinearLayout(a);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
        Ico pi = new Ico(a, Ico.PLAY, 16);
        pi.setColor(0xFF000000);
        btn.addView(pi, new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
        LinearLayout.LayoutParams ptl = new LinearLayout.LayoutParams(-2, -2);
        ptl.leftMargin = Ui.dp(P.S1);
        btn.addView(Ui.text(a, resume ? "Fortsetzen" : "Abspielen", P.T_LEAD, 0xFF000000, Ui.BOLD), ptl);
        PhoneNowPlaying.tap(btn, play);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, Ui.dp(P.CTA));
        bp.topMargin = Ui.dp(P.S2);
        card.addView(btn, bp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.leftMargin = lp.rightMargin = Ui.dp(P.EDGE);
        lp.bottomMargin = Ui.dp(P.S1);
        col.addView(card, lp);
    }

    private void playAlbum(List<Entry> tracks, int from) {
        List<AudioPlayer.Track> l = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < tracks.size(); i++) {
            AudioPlayer.Track t = track(tracks.get(i));
            if (t == null) continue;
            if (i == from) start = l.size();
            l.add(t);
        }
        if (!l.isEmpty()) AudioPlayer.get(a, a.jf).playList(l, start, false);
    }

    // ------------------------------------------------------------------ rows

    private static final class Card {
        final String coverId, l1, l2;
        final Runnable tap;
        Card(String coverId, String l1, String l2, Runnable tap) { this.coverId = coverId; this.l1 = l1; this.l2 = l2; this.tap = tap; }
    }

    private void albumRow(String label, List<Entry> tracks) {
        List<Card> l = new ArrayList<>();
        for (Map.Entry<String, List<Entry>> g : DownloadLogic.byAlbum(tracks).entrySet()) {
            List<Entry> ts = g.getValue();
            Entry f = ts.get(0);
            String who = f.albumArtist == null || f.albumArtist.isEmpty() ? f.artist : f.albumArtist;
            l.add(new Card(f.coverId, f.album == null || f.album.isEmpty() ? f.title : f.album, who == null ? "" : who, () -> playAlbum(ts, 0)));
        }
        row(label, l, false);
    }

    /** Same look as PhoneMusic.addRow: a heading and a sideways row of cover cards (square for music, poster for film and series). */
    private void row(String label, List<Card> cards, boolean poster) {
        TextView lab = Ui.text(a, label, P.T_ROW, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.leftMargin = Ui.dp(P.EDGE);
        ll.topMargin = Ui.dp(P.S3);
        col.addView(lab, ll);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout row = new LinearLayout(a);
        row.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), 0);
        hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
        int w = poster ? P.POSTER_W : P.SQUARE, h = poster ? P.POSTER_H : P.SQUARE;
        for (Card c : cards) {
            LinearLayout card = new LinearLayout(a);
            card.setOrientation(LinearLayout.VERTICAL);
            RoundImage ri = new RoundImage(a, Ui.dp(P.R_CARD));
            Img.into(ri, new Jf.Pic(pic(c.coverId, Ui.dp(h)), null));
            card.addView(ri, new LinearLayout.LayoutParams(Ui.dp(w), Ui.dp(h)));
            TextView t1 = MusicUi.text(a, c.l1, P.T_BODY - 1, Ui.TEXT, Ui.MEDIUM);
            LinearLayout.LayoutParams t1l = new LinearLayout.LayoutParams(Ui.dp(w), -2);
            t1l.topMargin = Ui.dp(P.S1);
            card.addView(t1, t1l);
            if (c.l2 != null && !c.l2.isEmpty()) card.addView(MusicUi.text(a, c.l2, P.T_CAPTION, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(Ui.dp(w), -2));
            PhoneNowPlaying.tap(card, c.tap);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
            if (row.getChildCount() > 0) cp.leftMargin = Ui.dp(P.GAP);
            row.addView(card, cp);
        }
        col.addView(hs, new LinearLayout.LayoutParams(-1, -2));
    }
}
