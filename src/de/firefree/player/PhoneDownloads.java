package de.firefree.player;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import de.firefree.player.DownloadLogic.Entry;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * "Downloads" page of the phone: what is stored for offline use, in the sections Musik (albums, tap = tracks), Filme and Serien (series,
 * tap = episodes), the running queue, the two download settings (video quality, only on Wi-Fi), the storage used and "Alle entfernen".
 * Works without a connection: names, sizes and covers come from the index and the local files. Reached from the music tab.
 */
final class PhoneDownloads extends Screen implements Downloads.Listener {
    /** Offline start: the page opens by itself once per run when the music tab finds no server (see PhoneMusic). */
    static boolean autoShown;

    private static final int H = 0, S = 1, G = 2, C = 3, N = 4;

    /** One line of the list. */
    private static final class M {
        int kind;
        String key;
        CharSequence title, sub, right;
        Entry cover;
        int color = Ui.TEXT;
        boolean expanded, num;
        Runnable tap, more, hold;
    }

    private final PhoneActivity a;
    private final List<M> rows = new ArrayList<>();
    private final Set<String> open = new HashSet<>();
    private final ListView list;
    private final TextView subtitle;
    private final Adapter adapter = new Adapter();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-dl-pic"); t.setDaemon(true); return t; });
    private final android.util.LruCache<String, Bitmap> pics = new android.util.LruCache<>(48);
    private boolean destroyed;
    // progress events come many times a second: rebuild at most every 500 ms (trailing call keeps the last state)
    private final android.os.Handler tick = new android.os.Handler(android.os.Looper.getMainLooper());
    private long lastBuild;
    private boolean pending;
    private final Runnable rebuildNow = () -> { pending = false; if (!destroyed) rebuild(); };

    PhoneDownloads(PhoneActivity a, String expandAlbumId) {
        super(a);
        this.a = a;
        setBackgroundColor(Ui.BG);
        if (expandAlbumId != null) open.add(expandAlbumId);

        list = new ListView(a);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(OVER_SCROLL_NEVER);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, P.pageEnd());
        addView(list, new LayoutParams(-1, -1));

        LinearLayout hd = new LinearLayout(a);
        hd.setOrientation(LinearLayout.VERTICAL);
        hd.setPadding(Ui.dp(P.EDGE), P.top + Ui.dp(P.TOP_GAP + 52), Ui.dp(P.EDGE), Ui.dp(P.S1));
        hd.addView(Ui.text(a, "Downloads", P.T_PAGE, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        subtitle = Ui.text(a, "", P.T_BODY, Ui.INK3, Ui.REGULAR);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = Ui.dp(Dim.S0);
        hd.addView(subtitle, sl);
        list.addHeaderView(hd, null, false);
        list.setAdapter(adapter);

        Ico back = new Ico(a, Ico.LEFT, 22);
        back.setColor(0xFFFFFFFF);
        back.setBackground(Ui.oval(0x99000000, 0x1FFFFFFF, Math.max(1, Ui.dp(1))));
        PhoneNowPlaying.tap(back, a::back);
        LayoutParams bl = new LayoutParams(Ui.dp(40), Ui.dp(40), Gravity.TOP | Gravity.START);
        bl.leftMargin = Ui.dp(P.EDGE);
        bl.topMargin = P.top + Ui.dp(P.TOP_GAP);
        addView(back, bl);

        Downloads.addListener(this);
        Downloads.backfill(a); // pictures and lyrics of downloads from before they were stored
        rebuild();
    }

    @Override boolean handleKey(KeyEvent e) { return false; }

    @Override void destroy() {
        destroyed = true;
        tick.removeCallbacks(rebuildNow);
        Downloads.removeListener(this);
        io.shutdownNow();
    }

    @Override void resume() { rebuild(); SmartDownloads.sync(a, false); }

    @Override public void changed() {
        if (destroyed || pending) return;
        pending = true;
        long wait = Math.max(0, lastBuild + 500 - android.os.SystemClock.uptimeMillis());
        tick.postDelayed(rebuildNow, wait);
    }

    // ------------------------------------------------------------------ model

    private static M head(String t, String right) {
        M m = new M();
        m.kind = H;
        m.title = t;
        m.right = right;
        return m;
    }

    private static String size(List<Entry> l) {
        long n = 0;
        for (Entry e : l) n += e.size;
        return DownloadLogic.size(n);
    }

    private void rebuild() {
        lastBuild = android.os.SystemClock.uptimeMillis();
        rows.clear();
        List<Entry> all = Downloads.done(a);
        int queued = Downloads.queuedCount(a);
        long used = 0;
        for (Entry e : all) used += e.size;
        subtitle.setText(all.isEmpty() && queued == 0 ? "Nichts auf dem Gerät" : all.size() + " Titel" + " · " + DownloadLogic.size(used) + " belegt");

        if (queued > 0) {
            Downloads.Agg g = Downloads.queueStatus(a);
            M m = new M();
            m.kind = S;
            m.title = "Lädt herunter · noch " + queued;
            m.sub = g.waiting != null ? g.waiting : g.frac > 0 ? Math.round(g.frac * 100) + " %" : "Wird vorbereitet …";
            m.right = "Abbrechen";
            m.color = 0xFF1ED760;
            m.tap = () -> { // row() returns the row, not the sheet: show() has to be called on the sheet itself (it was missing: nothing opened)
                PhoneSheet s = PhoneSheet.of(a).header(null, "Downloads", queued + " in der Warteschlange");
                s.row(PhoneNowIcon.CLOSE, "Alle laufenden Downloads abbrechen", null, () -> Downloads.cancelQueue(a)).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
                s.row(PhoneNowIcon.CLOSE, "Abbrechen", null, () -> {});
                s.show();
            };
            rows.add(m);
        }
        M q = new M();
        q.kind = S;
        q.title = "Videoqualität";
        q.right = DownloadLogic.qualityName(Downloads.quality(a));
        q.tap = this::qualitySheet;
        rows.add(q);
        M w = new M();
        w.kind = S;
        w.title = "Nur über WLAN";
        w.right = Downloads.wifiOnly(a) ? "An" : "Aus";
        w.tap = () -> { Downloads.setWifiOnly(a, !Downloads.wifiOnly(a)); rebuild(); };
        rows.add(w);
        M am = new M();
        am.kind = S;
        am.title = "Musik automatisch laden";
        am.right = SmartDownloads.music(a) ? "Bis " + SmartDownloads.musicGb(a) + " GB" : "Aus";
        am.tap = () -> {
            PhoneSheet s = PhoneSheet.of(a).header(null, "Musik automatisch laden", "Viel Gehörtes, nur im WLAN");
            s.row(-1, "Aus", null, () -> { SmartDownloads.setMusic(a, false, SmartDownloads.musicGb(a)); rebuild(); }).checked(!SmartDownloads.music(a));
            for (int gb : new int[] {1, 2, 5, 10})
                s.row(-1, "Bis " + gb + " GB", null, () -> { SmartDownloads.setMusic(a, true, gb); rebuild(); }).checked(SmartDownloads.music(a) && SmartDownloads.musicGb(a) == gb);
            s.show();
        };
        rows.add(am);

        List<Entry> music = new ArrayList<>(), films = new ArrayList<>(), eps = new ArrayList<>();
        for (Entry e : all) { if (e.isAudio()) music.add(e); else if (e.isEpisode()) eps.add(e); else films.add(e); }
        films.sort(DownloadLogic.VIDEO);

        if (!music.isEmpty()) {
            rows.add(head("Musik", music.size() + " Titel · " + size(music)));
            for (Map.Entry<String, List<Entry>> g : DownloadLogic.byAlbum(music).entrySet()) addAlbum(g.getKey(), g.getValue());
        }
        if (!films.isEmpty()) {
            rows.add(head("Filme", films.size() + " · " + size(films)));
            for (Entry e : films) {
                M m = new M();
                m.kind = G;
                m.cover = e;
                m.title = e.title;
                m.sub = (e.year > 0 ? e.year + " · " : "") + DownloadLogic.size(e.size) + (e.quality > 0 ? " · " + DownloadLogic.qualityName(e.quality) : "");
                m.tap = () -> Downloads.playLocal(a, a.jf, e);
                m.more = () -> entrySheet(e, e.title);
                rows.add(m);
            }
        }
        if (!eps.isEmpty()) {
            rows.add(head("Serien", eps.size() + (eps.size() == 1 ? " Folge" : " Folgen") + " · " + size(eps)));
            for (Map.Entry<String, List<Entry>> g : DownloadLogic.bySeries(eps).entrySet()) addSeries(g.getKey(), g.getValue());
        }
        if (all.isEmpty() && queued == 0) {
            M m = new M();
            m.kind = N;
            m.title = "Hier erscheint, was du für unterwegs lädst: Alben, Playlists, Filme und Serienfolgen. Tippe dazu auf den Pfeil nach unten.";
            rows.add(m);
        }
        if (!all.isEmpty()) {
            M m = new M();
            m.kind = S;
            m.title = "Alle Downloads entfernen";
            m.color = 0xFFFF6B6B;
            m.tap = () -> { // the sheet was never shown (no show() call), so neither button could be tapped
                PhoneSheet s = PhoneSheet.of(a).header(null, "Alle Downloads entfernen?", DownloadLogic.size(Downloads.usedBytes(a)) + " werden frei");
                s.row(PhoneNowIcon.CLOSE, "Alles entfernen", null, () -> Downloads.removeAll(a)).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
                s.row(PhoneNowIcon.CLOSE, "Abbrechen", null, () -> {}); // a tap closes the sheet first, then runs nothing
                s.show();
            };
            rows.add(m);
        }
        adapter.notifyDataSetChanged();
    }

    private void addAlbum(String key, List<Entry> tracks) {
        Entry first = tracks.get(0);
        boolean on = open.contains(key);
        M m = new M();
        m.kind = G;
        m.key = key;
        m.cover = first;
        m.title = first.album == null || first.album.isEmpty() ? "Einzeltitel" : first.album;
        String who = first.albumArtist == null || first.albumArtist.isEmpty() ? first.artist : first.albumArtist;
        m.sub = (who == null || who.isEmpty() ? "" : who + " · ") + tracks.size() + " Titel" + " · " + size(tracks);
        m.expanded = on;
        m.tap = () -> { if (!open.remove(key)) open.add(key); rebuild(); };
        m.more = () -> {
            PhoneSheet s = PhoneSheet.of(a).header(null, String.valueOf(m.title), String.valueOf(m.sub));
            s.row(PhoneNowIcon.NEXT_UP, "Abspielen", null, () -> play(tracks, 0, false));
            s.row(PhoneNowIcon.QUEUE, "Zufällig abspielen", null, () -> play(tracks, -1, true));
            s.row(PhoneNowIcon.CLOSE, "Download entfernen", null, () -> Downloads.remove(a, DlButton.idsOf(tracks))).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
            s.show();
        };
        rows.add(m);
        if (!on) return;
        for (int i = 0; i < tracks.size(); i++) {
            final int idx = i;
            Entry e = tracks.get(i);
            M c = new M();
            c.kind = C;
            c.num = true;
            c.title = e.title;
            c.sub = (e.track > 0 ? e.track + " · " : "") + DownloadLogic.size(e.size) + (e.runMs > 0 ? " · " + AudioLogic.clock(e.runMs) : "");
            c.tap = () -> play(tracks, idx, false);
            c.hold = () -> { AudioPlayer.Track t = track(e); if (t != null) PhoneTrackMenu.show(a, t, true, null, null); };
            c.more = () -> entrySheet(e, e.title);
            rows.add(c);
        }
    }

    private void addSeries(String key, List<Entry> eps) {
        Entry first = eps.get(0);
        boolean on = open.contains("s" + key);
        M m = new M();
        m.kind = G;
        m.cover = first;
        m.title = first.series == null ? "Serie" : first.series;
        m.sub = eps.size() + (eps.size() == 1 ? " Folge" : " Folgen") + " · " + size(eps);
        m.expanded = on;
        m.tap = () -> { if (!open.remove("s" + key)) open.add("s" + key); rebuild(); };
        m.more = () -> {
            PhoneSheet s = PhoneSheet.of(a).header(null, String.valueOf(m.title), String.valueOf(m.sub));
            s.row(PhoneNowIcon.CLOSE, "Alle Folgen entfernen", null, () -> Downloads.remove(a, DlButton.idsOf(eps))).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
            s.show();
        };
        rows.add(m);
        if (!on) return;
        for (Entry e : eps) {
            M c = new M();
            c.kind = C;
            c.title = (e.season == 0 ? "Extra" : "S" + e.season + " E" + e.episode) + " · " + e.title;
            c.sub = DownloadLogic.size(e.size) + (e.quality > 0 ? " · " + DownloadLogic.qualityName(e.quality) : "");
            c.tap = () -> Downloads.playLocal(a, a.jf, e);
            c.more = () -> entrySheet(e, e.title);
            rows.add(c);
        }
    }

    private void entrySheet(Entry e, String name) {
        PhoneSheet s = PhoneSheet.of(a).header(null, name, DownloadLogic.size(e.size));
        s.row(PhoneNowIcon.CLOSE, "Download entfernen", null, () -> Downloads.remove(a, java.util.Collections.singletonList(e.id))).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
        s.show();
    }

    private void qualitySheet() {
        int cur = Downloads.quality(a);
        PhoneSheet s = PhoneSheet.of(a).header(null, "Videoqualität", "Für neue Downloads");
        for (int q : new int[] {DownloadLogic.Q720, DownloadLogic.Q1080, DownloadLogic.ORIGINAL}) {
            s.row(-1, DownloadLogic.qualityName(q), null, () -> { Downloads.setQuality(a, q); rebuild(); }).checked(q == cur);
        }
        s.show();
    }

    private AudioPlayer.Track track(Entry e) {
        try { return e.raw == null ? null : AudioPlayer.Track.of(new JSONObject(e.raw)); } catch (Exception ex) { return null; }
    }

    private void play(List<Entry> tracks, int from, boolean shuffle) {
        List<AudioPlayer.Track> l = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < tracks.size(); i++) {
            AudioPlayer.Track t = track(tracks.get(i));
            if (t == null) continue;
            if (i == from) start = l.size();
            l.add(t);
        }
        if (l.isEmpty()) return;
        AudioPlayer.get(a, a.jf).playList(l, start, shuffle);
    }

    // ------------------------------------------------------------------ list

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            Line l = v instanceof Line ? (Line) v : new Line();
            l.bind(rows.get(i));
            return l;
        }
    }

    private final class Line extends LinearLayout {
        final RoundImage pic;
        final TextView num, title, sub, right;
        final IconView more;
        String picKey;

        Line() {
            super(a);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE - 8), 0);
            num = Ui.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
            pic = new RoundImage(a, Ui.dp(P.R_SMALL));
            addView(pic, new LayoutParams(Ui.dp(52), Ui.dp(52)));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(VERTICAL);
            title = MusicUi.text(a, "", P.T_BODY + 1, Ui.TEXT, Ui.MEDIUM);
            sub = MusicUi.text(a, "", P.T_META, Ui.INK3, Ui.REGULAR);
            tx.addView(title, new LayoutParams(-1, -2));
            tx.addView(sub, new LayoutParams(-1, -2));
            LayoutParams xl = new LayoutParams(0, -2, 1f);
            xl.leftMargin = Ui.dp(P.GAP);
            addView(tx, xl);
            right = Ui.text(a, "", P.T_BODY, Ui.INK3, Ui.MEDIUM);
            LayoutParams rl = new LayoutParams(-2, -2);
            rl.rightMargin = Ui.dp(P.S1);
            addView(right, rl);
            more = new IconView(a, IconView.DOTS, 18);
            more.setColor(0xFFB0B0B0);
            more.setPadding(Ui.dp(P.S1), Ui.dp(P.S1), Ui.dp(P.S1), Ui.dp(P.S1));
            addView(more, new LayoutParams(Ui.dp(40), Ui.dp(40)));
        }

        void bind(M m) {
            boolean grp = m.kind == G, child = m.kind == C, head = m.kind == H, note = m.kind == N;
            setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, head ? Ui.dp(56) : note ? -2 : Ui.dp(grp ? 68 : child ? 52 : 56)));
            setPadding(Ui.dp(child ? P.EDGE + 20 : P.EDGE), head ? Ui.dp(P.GAP) : 0, Ui.dp(P.EDGE - 8), 0);
            pic.setVisibility(grp ? VISIBLE : GONE);
            if (grp) setPic(m.cover);
            title.setText(m.title);
            title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(head ? P.T_ROW : P.T_BODY + 1));
            title.setTextColor(head ? Ui.TEXT : m.color);
            title.setTypeface(null, head ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            title.setSingleLine(!note);
            sub.setText(m.sub == null ? "" : m.sub);
            sub.setVisibility(m.sub == null || m.sub.length() == 0 ? GONE : VISIBLE);
            right.setText(m.right == null ? "" : m.right);
            right.setVisibility(m.right == null ? GONE : VISIBLE);
            right.setTextColor(head ? Ui.INK3 : m.kind == S && m.title.toString().startsWith("Lädt") ? 0xFF1ED760 : Ui.INK3);
            more.setVisibility(m.more != null ? VISIBLE : GONE);
            PhoneNowPlaying.tap(more, m.more == null ? () -> {} : m.more);
            if (m.tap != null) { setClickable(true); PhoneNowPlaying.tap(this, m.tap); } else { setClickable(false); setOnClickListener(null); setOnTouchListener(null); }
            if (m.hold != null) setOnLongClickListener(v -> { m.hold.run(); return true; }); else setOnLongClickListener(null);
        }

        private void setPic(Entry e) {
            File f = e == null ? null : Downloads.cover(a, e);
            String key = f == null ? null : f.getAbsolutePath();
            picKey = key;
            if (key == null) { pic.set(null, false); return; }
            Bitmap b = pics.get(key);
            if (b != null) { pic.set(b, false); return; }
            pic.set(null, false);
            io.execute(() -> {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 2;
                Bitmap bm = BitmapFactory.decodeFile(key, o);
                if (bm == null) return;
                pics.put(key, bm);
                post(() -> { if (!destroyed && key.equals(picKey)) pic.set(bm, false); });
            });
        }
    }
}
