package de.firefree.player;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Choice and paging of the "Lieder" page, shared by phone and TV. The choice lives as long as the app; UI thread only. */
final class Songs {
    static final int SORT = 0, GENRE = 1, DECADE = 2, ONLY = 3, LIB = 4;
    static final int PAGE = 200, QUEUE_MAX = 1000;
    private static int sort, only, decade;
    private static boolean down, albumsOnly;
    private static String genre = "";

    final List<AudioPlayer.Track> list = new ArrayList<>();
    int total = -1; // -1: nothing answered yet
    boolean failed;
    boolean hasStores; // a playlist library exists, so "Bibliothek" has something to choose
    private final List<String> genres = new ArrayList<>();
    private static java.util.Map<String, String> genreNames = new java.util.HashMap<>(); // shown -> the server's
    private final Jf jf;
    private final MusicApi api;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable changed, filtersKnown;
    private int run;
    private boolean busy;

    /** changed: list, total or failed differ; filtersKnown: genres and libraries arrived. */
    Songs(Jf jf, Runnable changed, Runnable filtersKnown) {
        this.jf = jf;
        this.api = new MusicApi(jf);
        this.changed = changed;
        this.filtersKnown = filtersKnown;
        new Thread(() -> {
            List<String> g = new ArrayList<>();
            try { for (JSONObject o : api.genres()) g.add(o.optString("Name")); } catch (Exception ignored) {}
            boolean stores = !jf.musicScope().isEmpty();
            java.util.TreeMap<String, String> names = AudioLogic.genreGroups(g);
            ui.post(() -> { genreNames = names; genres.clear(); genres.addAll(names.keySet()); hasStores = stores; filtersKnown.run(); });
        }, "ff-songs").start();
    }

    /** From the top, after a filter or sort change: answers still on the way are dropped. */
    void restart() {
        run++;
        busy = false;
        failed = false;
        total = -1;
        list.clear();
        changed.run();
        more();
    }

    boolean complete() { return total >= 0 && list.size() >= total; }

    /** Next page; one request at a time, after an error the same page again. */
    void more() {
        if (busy || complete()) return;
        busy = true;
        failed = false;
        final int g = run, start = list.size();
        final String q = query(false);
        final boolean al = albumsOnly;
        new Thread(() -> {
            List<AudioPlayer.Track> got = new ArrayList<>();
            int n = -1;
            try {
                JSONObject o = api.songs(q, al, start, PAGE);
                for (JSONObject t : MusicApi.items(o.optJSONArray("Items"))) got.add(AudioPlayer.Track.of(t));
                n = o.optInt("TotalRecordCount");
            } catch (Exception ignored) {}
            final int count = n;
            ui.post(() -> {
                if (g != run) return;
                busy = false;
                if (count < 0) failed = true;
                else { list.addAll(got); total = got.isEmpty() ? list.size() : count; }
                changed.run();
            });
        }, "ff-songs").start();
    }

    private static String query(boolean random) { return AudioLogic.songQuery(sort, down, only, decade, genreNames.getOrDefault(genre, genre), random); }

    /** The row tapped: the queue is the loaded list around it, at most QUEUE_MAX. */
    void play(AudioPlayer ap, int i) {
        if (i < 0 || i >= list.size()) return;
        int from = Math.max(0, i - PAGE), to = Math.min(list.size(), from + QUEUE_MAX);
        ap.playList(new ArrayList<>(list.subList(from, to)), i - from, ap.shuffle());
    }

    /** "Abspielen" / "Zufall": asks the server, so it is not only what has been scrolled into view. */
    void playAll(AudioPlayer ap, boolean shuffle, Consumer<String> say) {
        final String q = query(shuffle);
        final boolean al = albumsOnly;
        new Thread(() -> {
            List<AudioPlayer.Track> l = new ArrayList<>();
            String error = null;
            try { for (JSONObject t : MusicApi.items(api.songs(q, al, 0, QUEUE_MAX).optJSONArray("Items"))) l.add(AudioPlayer.Track.of(t)); }
            catch (Exception e) { error = "Keine Verbindung zum Server."; }
            final String err = error != null ? error : l.isEmpty() ? "Keine Lieder gefunden." : null;
            ui.post(() -> { if (err != null) say.accept(err); else ap.playList(l, 0, shuffle); });
        }, "ff-songs").start();
    }

    /** Line above the list. */
    String status() {
        if (failed) return "Der Server antwortet nicht.";
        if (total < 0) return "Lädt …";
        return total == 0 ? "Keine Lieder gefunden." : total == 1 ? "1 Lied" : total + " Lieder";
    }

    // ---- the pills: what each shows, its choices, which one is on

    int[] pills() { return hasStores ? new int[] {SORT, GENRE, DECADE, ONLY, LIB} : new int[] {SORT, GENRE, DECADE, ONLY}; }

    String label(int kind) {
        switch (kind) {
            case SORT: return AudioLogic.SONG_SORTS[sort] + (down ? " ↓" : " ↑");
            case GENRE: return genre.isEmpty() ? "Genre" : genre;
            case DECADE: return decade == 0 ? "Jahrzehnt" : decade + "er";
            case ONLY: return only == 0 ? "Auswahl" : AudioLogic.SONG_ONLY[only];
            default: return albumsOnly ? "Nur Alben" : "Bibliothek";
        }
    }

    boolean active(int kind) { return kind == GENRE ? !genre.isEmpty() : kind == DECADE ? decade > 0 : kind == ONLY ? only > 0 : kind == LIB && albumsOnly; }

    List<String> options(int kind) {
        List<String> l = new ArrayList<>();
        switch (kind) {
            case SORT: java.util.Collections.addAll(l, AudioLogic.SONG_SORTS); break;
            case GENRE: l.add("Alle Genres"); l.addAll(genres); break;
            case DECADE:
                l.add("Alle Jahre");
                for (int y = thisDecade(); y >= 1950; y -= 10) l.add(y + "er");
                break;
            case ONLY: java.util.Collections.addAll(l, AudioLogic.SONG_ONLY); break;
            default: l.add("Alle Lieder"); l.add("Nur Alben");
        }
        return l;
    }

    private static int thisDecade() { return Calendar.getInstance().get(Calendar.YEAR) / 10 * 10; }

    int chosen(int kind) {
        switch (kind) {
            case SORT: return sort;
            case GENRE: return genre.isEmpty() ? 0 : genres.indexOf(genre) + 1;
            case DECADE: return decade == 0 ? 0 : (thisDecade() - decade) / 10 + 1;
            case ONLY: return only;
            default: return albumsOnly ? 1 : 0;
        }
    }

    /** The same sort again turns its direction round. */
    void choose(int kind, int i) {
        switch (kind) {
            case SORT: down = i == sort ? !down : AudioLogic.songDown(i); sort = i; break;
            case GENRE: genre = i == 0 ? "" : genres.get(i - 1); break;
            case DECADE: decade = i == 0 ? 0 : thisDecade() - (i - 1) * 10; break;
            case ONLY: only = i; break;
            default: albumsOnly = i == 1;
        }
        restart();
    }
}
