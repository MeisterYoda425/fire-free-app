package de.firefree.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Pure logic of the music player (no Android): play queue, chapter math, time and quality texts. Self-test: java -ea AudioLogic. */
final class AudioLogic {
    private AudioLogic() {}

    static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;

    /** Play queue with optional shuffle. `items` keeps the listed order; `order` is the play order (a permutation of item indexes). */
    static final class Queue<T> {
        final List<T> items = new ArrayList<>();
        private int[] order = new int[0];
        private int pos = -1;
        boolean shuffle;
        int repeat = REPEAT_OFF;
        private final Random rnd;
        /** Smart shuffle: artist and album of an item (null = plain Fisher-Yates). */
        java.util.function.Function<T, String> artistOf, albumOf;
        /** Shuffle: 0 = not played lately, else the higher the more recent; those come later (null = no memory). */
        java.util.function.ToIntFunction<T> heard;

        Queue(Random rnd) { this.rnd = rnd; }

        int size() { return items.size(); }

        /** The items in play order and the place in it: what is saved so the queue survives an app restart. */
        List<T> inOrder() { List<T> l = new ArrayList<>(); for (int i : order) l.add(items.get(i)); return l; }
        int orderPos() { return pos; }

        /** Puts back a saved queue: `list` is already in play order, so the order is kept as it is (shuffle stays as a flag). */
        void restore(List<T> list, int at, boolean shuffled) {
            items.clear();
            items.addAll(list);
            order = new int[items.size()];
            for (int i = 0; i < order.length; i++) order[i] = i;
            pos = items.isEmpty() ? -1 : Math.max(0, Math.min(at, items.size() - 1));
            shuffle = shuffled;
        }
        boolean empty() { return items.isEmpty(); }
        /** Item index of the current track, -1 when empty. */
        int index() { return pos < 0 || pos >= order.length ? -1 : order[pos]; }
        T current() { int i = index(); return i < 0 ? null : items.get(i); }

        /** Item indexes in three groups: not played lately, played some time ago, played just now. The order inside a group stays. */
        private List<Integer> freshFirst(List<Integer> in) {
            if (heard == null) return in;
            int[] ages = in.stream().mapToInt(i -> heard.applyAsInt(items.get(i))).filter(x -> x > 0).sorted().toArray();
            if (ages.length == 0) return in;
            int mid = ages[ages.length / 2];
            List<Integer> r = new ArrayList<>(in);
            r.sort(java.util.Comparator.comparingInt(i -> { int x = heard.applyAsInt(items.get(i)); return x == 0 ? 0 : x < mid ? 1 : 2; })); // stable
            return r;
        }

        /** Replaces the queue; `start` is an item index and plays first (also when shuffled); -1 with shuffle: one not played lately. */
        void set(List<T> list, int start, boolean shuffle) {
            items.clear();
            items.addAll(list);
            this.shuffle = shuffle;
            if (items.isEmpty()) { order = new int[0]; pos = -1; return; }
            if (start < 0 && shuffle) start = any(-1);
            reorder(Math.max(0, Math.min(start, items.size() - 1)));
        }

        /** A random item index, one not played lately when there is one; never `not` (unless it is alone). */
        private int any(int not) {
            List<Integer> l = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) if (i != not) l.add(i);
            java.util.Collections.shuffle(l, rnd);
            return l.isEmpty() ? not : freshFirst(l).get(0);
        }

        /** New play order with item `first` at the front (shuffle: the rest mixed; else the listed order from `first`'s place). */
        private void reorder(int first) {
            int n = items.size();
            order = new int[n];
            if (!shuffle) {
                for (int i = 0; i < n; i++) order[i] = i;
                pos = first;
                return;
            }
            List<Integer> rest = new ArrayList<>();
            for (int i = 0; i < n; i++) if (i != first) rest.add(i);
            java.util.Collections.shuffle(rest, rnd);
            if (artistOf != null) {
                final List<T> it = items;
                rest = smartShuffle(rest, i -> key(artistOf, it.get(i)), i -> key(albumOf, it.get(i)), key(artistOf, items.get(first)), rnd);
            }
            rest = freshFirst(rest);
            order[0] = first;
            for (int i = 0; i < rest.size(); i++) order[i + 1] = rest.get(i);
            pos = 0;
        }

        void setShuffle(boolean on) {
            if (on == shuffle) return;
            int cur = index();
            shuffle = on;
            if (cur >= 0) reorder(cur);
        }

        /** Item index that plays after the current one, -1 at the end. `auto`: the track ran out (repeat-one replays it). */
        int peekNext(boolean auto) {
            if (pos < 0) return -1;
            if (auto && repeat == REPEAT_ONE) return order[pos];
            if (pos + 1 < order.length) return order[pos + 1];
            return repeat == REPEAT_ALL && !items.isEmpty() ? order[0] : -1;
        }

        /** Shuffled repeat-all on the last track: advance() reshuffles with a random start, so the old first track must not be pre-buffered. */
        boolean atShuffledWrap() { return shuffle && repeat == REPEAT_ALL && pos >= 0 && pos + 1 >= order.length; }

        /** Moves to the next track; false at the end (position stays). */
        boolean advance(boolean auto) {
            if (pos < 0) return false;
            if (auto && repeat == REPEAT_ONE) return true;
            if (pos + 1 < order.length) { pos++; return true; }
            if (repeat == REPEAT_ALL && !items.isEmpty()) {
                if (shuffle) {
                    // a new round starts at a random track (not the one just played), else every round opens with the same song
                    reorder(any(order[pos]));
                }
                pos = 0;
                return true;
            }
            return false;
        }

        /** Previous track; at the first one it stays (repeat-all: wraps to the last). */
        boolean back() {
            if (pos < 0) return false;
            if (pos > 0) { pos--; return true; }
            if (repeat == REPEAT_ALL && order.length > 1) { pos = order.length - 1; return true; }
            return false;
        }

        /** Makes item `i` the current one without changing the order of the others. */
        void jump(int i) {
            for (int k = 0; k < order.length; k++) if (order[k] == i) { pos = k; return; }
        }

        /** Plays `t` right after the current track. */
        void insertNext(T t) {
            items.add(t);
            int id = items.size() - 1;
            int[] n = new int[order.length + 1];
            int at = Math.min(pos + 1, order.length);
            System.arraycopy(order, 0, n, 0, at);
            n[at] = id;
            System.arraycopy(order, at, n, at + 1, order.length - at);
            order = n;
            if (pos < 0) pos = 0;
        }

        /** Plays `t` after everything that is queued. */
        void append(T t) {
            items.add(t);
            int[] n = java.util.Arrays.copyOf(order, order.length + 1);
            n[order.length] = items.size() - 1;
            order = n;
            if (pos < 0) pos = 0;
        }

        private static <T> String key(java.util.function.Function<T, String> f, T t) {
            if (f == null || t == null) return "";
            String k = f.apply(t);
            return k == null ? "" : k.trim().toLowerCase(java.util.Locale.ROOT);
        }

        /** Puts `t` at position `upPos` of upcoming() (0 = right after the current track; past the end = last): the undo of a remove. */
        void insertAt(int upPos, T t) {
            items.add(t);
            int id = items.size() - 1;
            int at = Math.max(pos + 1, Math.min(pos + 1 + Math.max(0, upPos), order.length));
            int[] n = new int[order.length + 1];
            System.arraycopy(order, 0, n, 0, at);
            n[at] = id;
            System.arraycopy(order, at, n, at + 1, order.length - at);
            order = n;
            if (pos < 0) pos = 0;
        }

        /** Removes every upcoming track (the current one and the played ones stay). */
        void clearUpcoming() {
            List<Integer> up = upcoming();
            java.util.Collections.sort(up, java.util.Collections.reverseOrder());
            for (int i : up) remove(i);
        }

        /** Item indexes after the current one, in play order. */
        List<Integer> upcoming() {
            List<Integer> r = new ArrayList<>();
            for (int k = pos + 1; k >= 1 && k < order.length; k++) r.add(order[k]);
            return r;
        }

        /** Removes item `i` (not the current one). */
        boolean remove(int i) {
            if (i == index() || i < 0 || i >= items.size()) return false;
            int cur = index();
            items.remove(i);
            int[] n = new int[order.length - 1];
            int w = 0;
            for (int v : order) if (v != i) n[w++] = v > i ? v - 1 : v;
            order = n;
            pos = -1;
            for (int k = 0; k < order.length; k++) if (order[k] == (cur > i ? cur - 1 : cur)) pos = k;
            return true;
        }
    }

    // ---- smart shuffle

    /**
     * Shuffle that spreads artists (and an artist's albums) over the list: each artist's songs sit at even distances with a random
     * offset and a little jitter (Spotify's "balanced shuffle"), the songs of one artist alternate between that artist's albums
     * the same way; a last pass swaps away any two neighbours of the same artist where a swap is possible. `in` is already shuffled
     * (Fisher-Yates), so equal keys keep a random order. `prevArtist` = artist of the track before the list (current track).
     */
    static List<Integer> smartShuffle(List<Integer> in, java.util.function.IntFunction<String> artist, java.util.function.IntFunction<String> album,
                                      String prevArtist, Random rnd) {
        int n = in.size();
        if (n < 3) return spreadFix(new ArrayList<>(in), artist, prevArtist);
        java.util.Map<String, List<Integer>> by = new java.util.LinkedHashMap<>();
        for (int i : in) by.computeIfAbsent(artist.apply(i), k -> new ArrayList<>()).add(i);
        final double[] at = new double[n];
        List<Integer> all = new ArrayList<>();
        java.util.Map<Integer, Double> place = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, List<Integer>> en : by.entrySet()) {
            List<Integer> songs = spreadAlbums(en.getValue(), album, rnd);
            int m = songs.size();
            // the artist that plays now does not start the list: its first song lands in the second half of its spacing
            double off = (en.getKey().equals(prevArtist) ? .5 + .5 * rnd.nextDouble() : rnd.nextDouble()) / m;
            for (int k = 0; k < m; k++) place.put(songs.get(k), off + (double) k / m + (rnd.nextDouble() - .5) * .2 / m);
            all.addAll(songs);
        }
        java.util.Collections.sort(all, (x, y) -> Double.compare(place.get(x), place.get(y)));
        return spreadFix(all, artist, prevArtist);
    }

    /** One artist's songs: albums take turns (each album's songs spread evenly), so two songs of one album rarely meet. */
    private static List<Integer> spreadAlbums(List<Integer> g, java.util.function.IntFunction<String> album, Random rnd) {
        if (g.size() < 3) return g;
        java.util.Map<String, List<Integer>> by = new java.util.LinkedHashMap<>();
        for (int i : g) by.computeIfAbsent(album.apply(i), k -> new ArrayList<>()).add(i);
        if (by.size() < 2) return g;
        java.util.Map<Integer, Double> place = new java.util.HashMap<>();
        for (List<Integer> a : by.values()) {
            double off = rnd.nextDouble() / a.size();
            for (int k = 0; k < a.size(); k++) place.put(a.get(k), off + (double) k / a.size());
        }
        List<Integer> r = new ArrayList<>(g);
        java.util.Collections.sort(r, (x, y) -> Double.compare(place.get(x), place.get(y)));
        return r;
    }

    /** Swaps a song away from a neighbour of the same artist when another place fits both songs (greedy, ends always). */
    private static List<Integer> spreadFix(List<Integer> l, java.util.function.IntFunction<String> artist, String prevArtist) {
        // one artist with more than half of the songs cannot be kept apart: leave the spread order (also keeps big lists fast)
        java.util.Map<String, Integer> count = new java.util.HashMap<>();
        int most = 0;
        for (int i : l) most = Math.max(most, count.merge(artist.apply(i), 1, Integer::sum));
        if (most > (l.size() + 1) / 2) return l;
        for (int i = 0; i < l.size(); i++) {
            if (!clash(l, i, artist, prevArtist)) continue;
            for (int d = 1; d < Math.min(l.size(), 200); d++) { // nearest places first, after and before
                int j = i + d, k = i - d;
                if (j < l.size() && swapOk(l, i, j, artist, prevArtist)) break;
                if (k >= 0 && swapOk(l, i, k, artist, prevArtist)) break;
                if (d <= 40 && j < l.size() && moveOk(l, i, j, artist, prevArtist)) break;
            }
        }
        return l;
    }

    /** Song at i has the same artist as the one before it (or as `prev` at the start). */
    private static boolean clash(List<Integer> l, int i, java.util.function.IntFunction<String> artist, String prev) {
        String b = i == 0 ? prev : artist.apply(l.get(i - 1));
        return b != null && b.equals(artist.apply(l.get(i)));
    }

    /** Moves the song at i to place j (shifting the others) when that leaves no clash anywhere near; else undoes it. */
    private static boolean moveOk(List<Integer> l, int i, int j, java.util.function.IntFunction<String> artist, String prev) {
        List<Integer> copy = new ArrayList<>(l);
        l.add(j, l.remove(i));
        for (int x = Math.max(0, Math.min(i, j) - 1); x <= Math.min(l.size() - 1, Math.max(i, j) + 1); x++)
            if (clash(l, x, artist, prev)) { l.clear(); l.addAll(copy); return false; }
        return true;
    }

    /** Swaps i and j when that leaves no clash around either place; else leaves the list as it was. */
    private static boolean swapOk(List<Integer> l, int i, int j, java.util.function.IntFunction<String> artist, String prev) {
        java.util.Collections.swap(l, i, j);
        int lo = Math.max(0, Math.min(i, j) - 1), hi = Math.min(l.size() - 1, Math.max(i, j) + 1);
        boolean ok = true;
        for (int x : new int[] {i, i + 1, j, j + 1}) if (x >= 0 && x < l.size() && x >= lo && x <= hi && clash(l, x, artist, prev)) { ok = false; break; }
        if (!ok) java.util.Collections.swap(l, i, j);
        return ok;
    }

    // ---- loudness (ReplayGain style, from Jellyfin's NormalizationGain / AlbumNormalizationGain in dB)

    static final int RG_OFF = 0, RG_TRACK = 1, RG_ALBUM = 2;

    /** Gain in dB for the mode: track mode prefers the track's value, album mode the album's; NaN = nothing known / off. */
    static double pickGain(int mode, double trackDb, double albumDb) {
        if (mode == RG_TRACK) return !Double.isNaN(trackDb) ? trackDb : albumDb;
        if (mode == RG_ALBUM) return !Double.isNaN(albumDb) ? albumDb : trackDb;
        return Double.NaN;
    }

    /**
     * Volume factor of the player for a gain (dB) plus pre-amp (dB, e.g. -6): 10^(dB/20), never above 1 (MediaPlayer cannot amplify:
     * loud tracks get quieter, quiet ones stay), never below 0.05; unknown gain = pre-amp alone; mode off = 1.
     */
    static float gainFactor(int mode, double gainDb, double preampDb) {
        if (mode == RG_OFF) return 1f;
        double db = (Double.isNaN(gainDb) || Double.isInfinite(gainDb) ? 0 : Math.max(-30, Math.min(30, gainDb))) + preampDb;
        return (float) Math.max(.05, Math.min(1, Math.pow(10, db / 20)));
    }

    // ---- chapters

    /** Index of the chapter that holds `posMs` (the last one that started); 0 before the first. */
    static int chapterAt(long[] startsMs, long posMs) {
        int r = 0;
        for (int i = 0; i < startsMs.length; i++) if (startsMs[i] <= posMs) r = i;
        return r;
    }

    /** Seek target of "back" in a chapter list: restart the chapter, or the one before when we are in its first 3 s. */
    static long chapterBack(long[] startsMs, long posMs) {
        int c = chapterAt(startsMs, posMs);
        if (posMs - startsMs[c] > 3000 || c == 0) return startsMs[c];
        return startsMs[c - 1];
    }

    // ---- audiobook resume record ("bk_<id>" in the prefs)

    /** Resume record of a book: file index, position in the file, position in the whole book, time, optional "finished" mark. */
    static final class BookPos {
        final int idx;
        final long pos, overall, ts;
        final boolean done;

        BookPos(int idx, long pos, long overall, long ts, boolean done) { this.idx = idx; this.pos = pos; this.overall = overall; this.ts = ts; this.done = done; }

        /** Reads "idx|pos|overall|ts" or "idx|pos|overall|ts|1"; null when there is none or it is damaged. */
        static BookPos parse(String s) {
            if (s == null) return null;
            String[] p = s.split("\\|");
            if (p.length < 4) return null;
            try {
                return new BookPos(Integer.parseInt(p[0]), Long.parseLong(p[1]), Long.parseLong(p[2]), Long.parseLong(p[3]), p.length > 4 && p[4].equals("1"));
            } catch (NumberFormatException e) { return null; }
        }

        /** Finished: marked, or within 30 s of the end of a book of known length. */
        boolean finished(long totalMs) { return done || (totalMs > 0 && overall >= totalMs - 30_000); }

        static String format(int idx, long pos, long overall, long ts, boolean done) {
            return idx + "|" + pos + "|" + overall + "|" + ts + (done ? "|1" : "");
        }

        @Override public String toString() { return format(idx, pos, overall, ts, done); }
    }

    // ---- playback speed

    static final float SPEED_MIN = .5f, SPEED_MAX = 2f, SPEED_STEP = .05f;

    /** Speed of music/audiobooks: rounded to steps of 0.05 and kept in 0.5..2.0; NaN/infinite/garbage = 1 (normal). */
    static float clampSpeed(float s) {
        if (Float.isNaN(s) || Float.isInfinite(s)) return 1f;
        float r = Math.round(s * 20f) / 20f;
        return Math.max(SPEED_MIN, Math.min(SPEED_MAX, r));
    }

    // ---- texts

    /** 192 s -> "3:12", 6130 s -> "1:42:10". */
    static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = s / 60 % 60, x = s % 60;
        return h > 0 ? h + ":" + (m < 10 ? "0" : "") + m + ":" + (x < 10 ? "0" : "") + x : m + ":" + (x < 10 ? "0" : "") + x;
    }

    /** "Noch 3 Std. 12 Min." / "Noch 40 Min." / "Noch 1 Min.". */
    static String left(long ms) {
        long min = Math.max(1, (ms + 59_999) / 60_000);
        long h = min / 60;
        return "Noch " + (h > 0 ? h + " Std. " + (min % 60 > 0 ? min % 60 + " Min." : "").trim() : min + " Min.").trim();
    }

    /** "2003 · 13 Titel · 36 Min." parts that are known (year 0, count 0, runMs 0 = unknown). */
    static String albumLine(int year, int tracks, long runMs) {
        StringBuilder sb = new StringBuilder();
        if (year > 0) sb.append(year);
        if (tracks > 0) sb.append(sb.length() > 0 ? " · " : "").append(tracks).append(" Titel");
        if (runMs > 0) sb.append(sb.length() > 0 ? " · " : "").append(Math.max(1, runMs / 60_000)).append(" Min.");
        return sb.toString();
    }

    /** "Tarkan, The Weeknd, Hikaru Utada und 18 weitere": the artists of a playlist, the most frequent first. */
    static String artistsLine(java.util.List<String> names) {
        java.util.Map<String, Integer> n = new java.util.LinkedHashMap<>();
        for (String s : names) if (s != null && !s.isEmpty()) { Integer c = n.get(s); n.put(s, c == null ? 1 : c + 1); }
        java.util.List<String> l = new java.util.ArrayList<>(n.keySet());
        java.util.Collections.sort(l, (a, b) -> n.get(b) - n.get(a)); // stable: equal counts keep the order of the list
        String out = String.join(", ", l.subList(0, Math.min(3, l.size())));
        return l.size() <= 3 ? out : out + " und " + (l.size() - 3) + (l.size() == 4 ? " weiterer" : " weitere");
    }

    /** The one quality all songs share, else "" (shown per song then). */
    static String sameQuality(java.util.List<String> badges) {
        for (String b : badges) if (!b.equals(badges.get(0))) return "";
        return badges.isEmpty() ? "" : badges.get(0);
    }

    /** The container alone does not say what is inside, and nothing else is known. */
    static boolean unsure(String container, String codec) {
        String k = container == null ? "" : container.toLowerCase(java.util.Locale.ROOT);
        return (codec == null || codec.isEmpty()) && (k.contains("mp4") || k.contains("m4a") || k.contains("m4b") || k.contains("mka") || k.contains("matroska"));
    }

    /** Short quality badge of the mini player and the cover page: "FLAC 24/96", "MP3 320", "AAC 256" (empty when nothing is known). */
    static String badge(String codec, int bits, int hz, int kbps) {
        if (codec == null || codec.isEmpty()) return "";
        String c = codec.toUpperCase(java.util.Locale.ROOT);
        if (c.equals("VORBIS")) c = "OGG";
        if (c.contains(",")) c = c.contains("M4A") ? "M4A" : ""; // "mov,mp4,m4a,…": a list of containers
        boolean lossless = c.equals("FLAC") || c.equals("ALAC") || c.startsWith("PCM") || c.equals("WAV") || c.equals("DSD");
        if (lossless && bits > 0 && hz > 0) {
            String k = hz % 1000 == 0 ? String.valueOf(hz / 1000) : String.format(java.util.Locale.ROOT, "%.1f", hz / 1000f);
            return c + " " + bits + "/" + k;
        }
        return kbps > 0 ? c + " " + kbps : c;
    }

    /** 2304000 bit/s -> "2.304 kbit/s" (German thousands dot). */
    static String kbits(long bps) {
        long k = Math.round(bps / 1000.0);
        String s = String.valueOf(k);
        return (k >= 1000 ? s.substring(0, s.length() - 3) + "." + s.substring(s.length() - 3) : s) + " kbit/s";
    }

    static String channels(int n) { return n == 1 ? "Mono" : n == 2 ? "Stereo" : n == 6 ? "5.1" : n == 8 ? "7.1" : n > 0 ? n + " Kanäle" : ""; }

    /** First letter of a sort key for the A-Z bar: A..Z, everything else "#". */
    static char letter(String s) {
        if (s == null) return '#';
        String t = java.text.Normalizer.normalize(s.trim(), java.text.Normalizer.Form.NFD);
        if (t.isEmpty()) return '#';
        char c = Character.toUpperCase(t.charAt(0));
        return c >= 'A' && c <= 'Z' ? c : '#';
    }

    private static boolean near(float a, float b) { return Math.abs(a - b) < 1e-4f; }

    /** Voice search: index of the best hit. An exact name (ignoring case, accents and punctuation) wins; otherwise the type order
     *  playlist, artist, album decides. -1 = nothing. */
    static int bestHit(String[] names, String[] types, String query) {
        String q = fold(query);
        int best = -1, bestScore = -1;
        for (int i = 0; i < names.length; i++) {
            int rank = "Playlist".equals(types[i]) ? 3 : "MusicArtist".equals(types[i]) ? 2 : "MusicAlbum".equals(types[i]) ? 1 : 0;
            if (rank == 0) continue;
            int score = (fold(names[i]).equals(q) ? 10 : 0) + rank;
            if (score > bestScore) { bestScore = score; best = i; }
        }
        return best;
    }

    /** Lower case, accents off, only letters and digits ("Don't Stop" -> "dontstop"). */
    static String fold(String s) {
        String n = java.text.Normalizer.normalize(s == null ? "" : s, java.text.Normalizer.Form.NFD).toLowerCase(java.util.Locale.ROOT);
        StringBuilder b = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) { char c = n.charAt(i); if (Character.isLetterOrDigit(c) && Character.getType(c) != Character.NON_SPACING_MARK) b.append(c); }
        return b.toString();
    }

    /** Band levels 0..1 from sound samples: low to high notes in even musical steps (45 Hz to 14 kHz), loudness evened out. */
    static final class Spectrum {
        private final int n, rate;
        private final float[] ring, re, im, win;
        private int head;
        private float peak = -50;

        /** `size` = window length, a power of two. */
        Spectrum(int size, int rate) {
            n = size;
            this.rate = rate;
            ring = new float[n]; re = new float[n]; im = new float[n]; win = new float[n];
            for (int i = 0; i < n; i++) win[i] = (float) (.5 - .5 * Math.cos(2 * Math.PI * i / n));
        }

        int size() { return n; }
        void clear() { java.util.Arrays.fill(ring, 0); }
        void add(float s) { ring[head] = s; head = (head + 1) & (n - 1); }

        void bands(float[] out) {
            for (int i = 0; i < n; i++) { re[i] = ring[(head + i) & (n - 1)] * win[i]; im[i] = 0; }
            fft();
            int m = out.length;
            float top = -200;
            double span = 14_000 / 45.0, octaves = Math.log(span) / Math.log(2);
            for (int b = 0; b < m; b++) {
                double lo = 45 * Math.pow(span, b / (double) m) * n / rate, hi = 45 * Math.pow(span, (b + 1) / (double) m) * n / rate, a = 0;
                if (hi - lo < 1) { double mid = (lo + hi) / 2; int k = (int) mid; a = mag(k) + (mag(k + 1) - mag(k)) * (mid - k); } // finer than the FFT
                else for (int k = (int) Math.ceil(lo); k <= hi; k++) a = Math.max(a, mag(k));
                out[b] = (float) (20 * Math.log10(a + 1e-7) + 4 * octaves * b / m); // music falls by about 4 dB per octave: without this only the bass moves
                top = Math.max(top, out[b]);
            }
            peak = Math.max(-50, Math.max(top, peak - .05f)); // quiet songs move as much as loud ones
            for (int b = 0; b < m; b++) out[b] = (float) Math.pow(Math.max(0, (out[b] - peak + 36) / 36), 1.4);
        }

        private double mag(int k) { return k >= n / 2 ? 0 : 4 * Math.hypot(re[k], im[k]) / n; }

        private void fft() {
            for (int i = 1, j = 0; i < n; i++) {
                int bit = n >> 1;
                for (; (j & bit) != 0; bit >>= 1) j ^= bit;
                j ^= bit;
                if (i < j) { float x = re[i]; re[i] = re[j]; re[j] = x; x = im[i]; im[i] = im[j]; im[j] = x; }
            }
            for (int len = 2; len <= n; len <<= 1) {
                double a = -2 * Math.PI / len;
                for (int k = 0; k < len / 2; k++) {
                    float wr = (float) Math.cos(a * k), wi = (float) Math.sin(a * k);
                    for (int i = k; i < n; i += len) {
                        int o = i + len / 2;
                        float xr = re[o] * wr - im[o] * wi, xi = re[o] * wi + im[o] * wr;
                        re[o] = re[i] - xr; im[o] = im[i] - xi; re[i] += xr; im[i] += xi;
                    }
                }
            }
        }
    }

    /** Beat for the visualizer: the bass clearly above its own recent average, at most every 250 ms. */
    static final class Beat {
        private float avg = .3f;
        private long at;

        boolean hit(float bass, long now) {
            boolean b = bass > .3f && bass > avg * 1.18f && now - at > 250;
            avg += (bass - avg) * .04f;
            if (b) at = now;
            return b;
        }
    }

    /** A stream "completed" more than 5 s before the known length: the connection dropped, the track is not finished. */
    /** The server is away while a song plays: pause before asking again (`tries` = questions so far), -1 = give up after about ten minutes. */
    static int waitMs(int tries) { return tries < 0 ? 2000 : tries < 4 ? 2000 << tries : tries < 24 ? 30_000 : -1; }

    /** From this question on (half a minute) a downloaded song further on is better than silence. */
    static final int WAIT_LOCAL = 4;

    static boolean earlyEnd(long posMs, long runMs) { return runMs > 15_000 && posMs >= 0 && runMs - posMs > 5_000; }

    /**
     * Clock of the lyrics: runs on between two readings of the player (every 120 ms, steps of 20-50 ms), but never ahead of a
     * player that does not move yet (loading, sound still starting), and waits instead of stepping back up to BACK_MS.
     */
    static final class SmoothClock {
        static final long READ_MS = 120, BACK_MS = 2000;
        private long anchor = -1, at, readAt, real = -1, shown = -1;
        private boolean moving;

        /** Seek or another song: the next value counts as it is. */
        void reset() { anchor = real = shown = -1; moving = false; }

        boolean due(long now) { return anchor < 0 || !moving || now - readAt >= READ_MS; }

        /** pos: the player's position, only used when due(now). */
        long at(long now, long pos, boolean playing, float speed) {
            if (due(now) || !playing) {
                long est = moving ? anchor + (long) ((now - at) * speed) : pos, d = pos - est;
                moving = playing && real >= 0 && pos > real;
                anchor = !moving || Math.abs(d) > 300 ? pos : est + d / 4; // drift correction spread over the next readings
                real = pos;
                at = readAt = now;
            }
            long v = moving ? anchor + (long) ((now - at) * speed) : anchor;
            return shown = v < shown && shown - v < BACK_MS ? shown : v;
        }
    }

    static final int LEVEL_MS = 40;

    /**
     * Loudness of a spoken 16-bit WAV per LEVEL_MS (0..1), for the light that moves with the voice. Quiet recordings are turned up in
     * place. Null when it is no such WAV (then it is not played).
     */
    static float[] speech(byte[] b) {
        if (b == null || b.length < 44 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F' || b[8] != 'W' || b[9] != 'A') return null;
        java.nio.ByteBuffer w = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int ch = 0, hz = 0, at = 12;
        while (at + 8 <= b.length) {
            int id = w.getInt(at), len = w.getInt(at + 4);
            at += 8;
            if (id == 0x20746d66 && at + 16 <= b.length) { // "fmt "
                ch = w.getShort(at + 2);
                hz = w.getInt(at + 4);
                if (w.getShort(at + 14) != 16) return null;
            } else if (id == 0x61746164) { // "data"; a streamed file does not know its length
                int end = len <= 0 || len > b.length - at ? b.length : at + len, n = (end - at) / 2;
                if (ch < 1 || ch > 2 || hz < 8000 || hz > 48_000 || n == 0) return null;
                int peak = 1;
                for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs(w.getShort(at + 2 * i)));
                float gain = Math.max(1, Math.min(4, 31_000f / peak));
                int step = hz * ch * LEVEL_MS / 1000;
                float[] out = new float[(n + step - 1) / step];
                float top = 1;
                for (int k = 0; k < out.length; k++) {
                    double sum = 0;
                    int to = Math.min(n, (k + 1) * step);
                    for (int i = k * step; i < to; i++) { short v = (short) (w.getShort(at + 2 * i) * gain); w.putShort(at + 2 * i, v); sum += (double) v * v; }
                    top = Math.max(top, out[k] = (float) Math.sqrt(sum / (to - k * step)));
                }
                for (int k = 0; k < out.length; k++) out[k] = (float) Math.sqrt(out[k] / top);
                return out;
            }
            if (len < 0 || len > b.length - at) return null;
            at += len + (len & 1);
        }
        return null;
    }

    private static final float SILENT = .12f; // of speech()'s levels

    /**
     * Where `chars.length` texts spoken in one go lie in the recording: [from, to) per text in steps of LEVEL_MS. The pauses between them
     * must stand out from all others and every piece must be about as long as its text, else null: never half a sentence.
     */
    static int[][] cuts(float[] levels, int[] chars) {
        int n = chars.length, a = 0, z = levels.length;
        while (a < z && levels[a] < SILENT) a++;
        while (z > a && levels[z - 1] < SILENT) z--;
        if (n == 0 || a == z) return null;
        java.util.List<int[]> gaps = new java.util.ArrayList<>();
        for (int i = a; i < z; i++) if (levels[i] < SILENT) { int s = i; while (levels[i] < SILENT) i++; gaps.add(new int[] {s, i}); }
        gaps.sort((x, y) -> (y[1] - y[0]) - (x[1] - x[0]));
        if (gaps.size() < n - 1) return null;
        int least = n == 1 ? 0 : gaps.get(n - 2)[1] - gaps.get(n - 2)[0], next = gaps.size() < n ? 0 : gaps.get(n - 1)[1] - gaps.get(n - 1)[0];
        if (n > 1 && (least < 400 / LEVEL_MS || least < next * 1.25f)) return null;
        java.util.List<int[]> at = new java.util.ArrayList<>(gaps.subList(0, n - 1));
        at.sort((x, y) -> x[0] - y[0]);
        int[][] r = new int[n][];
        float spoken = z - a, all = 0;
        for (int[] g : at) spoken -= g[1] - g[0];
        for (int c : chars) all += c + 8;
        for (int i = 0; i < n; i++) {
            int s = i == 0 ? a : at.get(i - 1)[1], e = i == n - 1 ? z : at.get(i)[0];
            float fit = (e - s) / spoken / ((chars[i] + 8) / all);
            if (fit < .5f || fit > 2) return null;
            r[i] = new int[] {Math.max(0, s - 2), Math.min(levels.length, e + 4)}; // soft beginnings and ends
        }
        return r;
    }

    /** The longest silences inside a recording in ms, for the log: how far apart pauses between and within sentences are. */
    static String gaps(float[] levels, int n) {
        java.util.List<Integer> l = new java.util.ArrayList<>();
        for (int i = 0, s = -1; i < levels.length; i++) {
            if (levels[i] >= SILENT) { if (s > 0) l.add((i - s) * LEVEL_MS); s = -1; } else if (s < 0) s = i;
        }
        l.sort(java.util.Collections.reverseOrder());
        return l.subList(0, Math.min(n, l.size())).toString();
    }

    /** Two WAVs of the same voice one after the other, with a short breath between them; null when their formats differ. */
    static byte[] join(byte[] a, byte[] b) {
        int[] x = data(a), y = data(b);
        if (x == null || y == null) return null;
        java.nio.ByteBuffer w = java.nio.ByteBuffer.wrap(a).order(java.nio.ByteOrder.LITTLE_ENDIAN), v = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        if (w.getInt(x[2] + 4) != v.getInt(y[2] + 4) || w.getShort(x[2] + 2) != v.getShort(y[2] + 2)) return null;
        int ch = w.getShort(x[2] + 2), hz = w.getInt(x[2] + 4), gap = hz * 3 / 10 * ch * 2, n = x[1] + gap + y[1];
        java.nio.ByteBuffer o = java.nio.ByteBuffer.allocate(44 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        o.put("RIFF".getBytes()).putInt(36 + n).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) ch).putInt(hz).putInt(hz * ch * 2)
                .putShort((short) (ch * 2)).putShort((short) 16).put("data".getBytes()).putInt(n).put(a, x[0], x[1]).put(new byte[gap]).put(b, y[0], y[1]);
        return o.array();
    }

    /** {start of the samples, bytes, start of the format} of a 16-bit WAV. */
    private static int[] data(byte[] b) {
        java.nio.ByteBuffer w = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int at = 12, f = 0; at + 8 <= b.length; ) {
            int id = w.getInt(at), len = w.getInt(at + 4);
            at += 8;
            if (id == 0x20746d66) f = at;
            else if (id == 0x61746164) return f == 0 ? null : new int[] {at, (len <= 0 || len > b.length - at ? b.length - at : len) & ~3, f};
            if (len < 0) return null;
            at += len + (len & 1);
        }
        return null;
    }

    /** A piece of a WAV that speech() has read, as a WAV of its own; `from` and `to` in steps of LEVEL_MS. */
    static byte[] piece(byte[] wav, int from, int to) {
        java.nio.ByteBuffer w = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int at = 12, ch = 1, hz = 24_000;
        for (; w.getInt(at) != 0x61746164; at += 8 + w.getInt(at + 4) + (w.getInt(at + 4) & 1)) if (w.getInt(at) == 0x20746d66) { ch = w.getShort(at + 10); hz = w.getInt(at + 12); }
        at += 8;
        int step = hz * ch * LEVEL_MS / 1000 * 2, a = Math.min(wav.length, at + from * step), len = (Math.min(wav.length, at + to * step) - a) & -2 * ch;
        return java.nio.ByteBuffer.allocate(44 + len).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x46464952).putInt(36 + len).putInt(0x45564157).putInt(0x20746d66).putInt(16)
                .putShort((short) 1).putShort((short) ch).putInt(hz).putInt(hz * ch * 2).putShort((short) (ch * 2)).putShort((short) 16).putInt(0x61746164).putInt(len).put(wav, a, len).array();
    }

    /** Levels of speech pieces and silences, in turn. */
    private static float[] talk(int... len) {
        int n = 0, k = 0;
        for (int l : len) n += l;
        float[] r = new float[n];
        for (int i = 0; i < len.length; i++) for (int j = 0; j < len[i]; j++) r[k++] = i % 2 == 0 ? .6f : .02f;
        return r;
    }

    private static void cutsTest() {
        int[] three = {92, 42, 67}; // characters; 100, 50 and 75 steps of speech
        int[][] c = cuts(talk(40, 9, 60, 30, 50, 28, 75), three);
        assert c.length == 3 && c[0][0] == 0 && c[0][1] == 113 && c[1][0] == 137 && c[1][1] == 193 && c[2][1] == 292 : java.util.Arrays.deepToString(c);
        assert cuts(talk(100, 30, 50, 9, 75), three) == null; // one pause is missing, a breath is none
        assert cuts(talk(40, 28, 60, 30, 50, 28, 75), three) == null; // a pause as long inside a sentence
        assert cuts(talk(20, 40, 80, 8, 50, 40, 75), three) == null; // clear pauses, but the pieces do not fit the texts
        assert cuts(talk(100), new int[] {50}).length == 1 && cuts(new float[50], three) == null;
        assert gaps(talk(40, 9, 60, 30, 50), 5).equals("[1200, 360]");
    }

    private static void speechTest() {
        cutsTest();
        int n = 24_000; // one second, the second half silent
        java.nio.ByteBuffer w = java.nio.ByteBuffer.allocate(44 + 2 * n).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        w.put("RIFF".getBytes()).putInt(36 + 2 * n).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1).putInt(24_000).putInt(48_000).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt(2 * n);
        for (int i = 0; i < n; i++) w.putShort((short) (i < n / 2 ? 10_000 * Math.sin(i * .05) : 0));
        float[] l = speech(w.array());
        assert l.length == 25 && l[3] > .9f && l[20] == 0;
        assert Math.abs(w.getShort(44 + 2 * 31)) > 25_000; // turned up
        byte[] p = piece(w.array(), 5, 15);
        assert p.length == 44 + 2 * 9600 && speech(p).length == 10 && p[44] == w.get(44 + 2 * 4800) && speech(piece(w.array(), 20, 99)).length == 5;
        w.putInt(40, -1); // streamed: length unknown
        byte[] two = join(p, p);
        assert two != null && two.length > 44 + 2 * (p.length - 44) && speech(two) != null && join(p, new byte[60]) == null;
        assert speech(w.array()).length == 25 && speech(new byte[100]) == null && speech(java.util.Arrays.copyOf(w.array(), 30)) == null;
    }

    /** Quadratic B-spline over the values, `per` steps from one to the next: out[(in.length - 1) * per + 1]. */
    static void smooth(float[] in, int per, float[] out) {
        for (int i = 0; i < out.length; i++) {
            int j = (i + per / 2) / per;
            float u = i / (float) per - j, a = in[Math.max(0, j - 1)], b = in[Math.min(in.length - 1, j)], d = in[Math.min(in.length - 1, j + 1)];
            out[i] = .5f * (.5f - u) * (.5f - u) * a + (.75f - u * u) * b + .5f * (.5f + u) * (.5f + u) * d;
        }
    }

    // ------------------------------------------------------------------ "Lieder": all songs, sorted and filtered
    static final String[] SONG_SORTS = {"Titel", "Künstler", "Album", "Jahr", "Gehört", "Dauer", "Zuletzt hinzugefügt"};
    private static final String[] SONG_BY = {"SortName", "AlbumArtist,Album,ParentIndexNumber,IndexNumber", "Album,ParentIndexNumber,IndexNumber",
            "ProductionYear", "PlayCount", "Runtime", "DateCreated"};
    static final String[] SONG_ONLY = {"Alle Lieder", "Favoriten", "Noch nie gehört", "Schon gehört"};
    private static final String[] ONLY_FILTER = {"", "IsFavorite", "IsUnplayed", "IsPlayed"};

    /** Direction a sort starts with: newest and most played first. */
    static boolean songDown(int sort) { return sort == 3 || sort == 4 || sort == 6; }

    /** Sort and filter part of the query; decade is its first year (0 = all), genre "" = all. */
    /** The server's genres as a person knows them, name -> the server's names for a query: "Pop; Rock" counts for both,
     *  spellings are one, broken tags are left out (genreGroups in logic.js). */
    static java.util.TreeMap<String, String> genreGroups(java.util.List<String> server) {
        java.util.Map<String, String> names = new java.util.HashMap<>(), raw = new java.util.HashMap<>();
        for (String g : server) {
            if (java.util.regex.Pattern.compile("[\\p{C}\uFFFD]").matcher(g).find()) continue;
            for (String part : g.split("[;,]")) {
                part = part.trim();
                if (part.isEmpty()) continue;
                String k = part.toLowerCase(java.util.Locale.ROOT), old = raw.get(k);
                if (old == null || !part.equals(k)) names.put(k, Character.toUpperCase(part.charAt(0)) + part.substring(1));
                if (old == null) raw.put(k, g); else if (!java.util.Arrays.asList(old.split("\\|")).contains(g)) raw.put(k, old + "|" + g);
            }
        }
        java.util.TreeMap<String, String> r = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String k : raw.keySet()) r.put(names.get(k), raw.get(k));
        return r;
    }

    static String songQuery(int sort, boolean down, int only, int decade, String genre, boolean random) {
        StringBuilder q = new StringBuilder("&SortBy=").append(random ? "Random" : SONG_BY[sort] + (sort == 0 ? "" : ",SortName"))
                .append("&SortOrder=").append(down ? "Descending" : "Ascending");
        if (only > 0) q.append("&Filters=").append(ONLY_FILTER[only]);
        if (!genre.isEmpty()) try { q.append("&Genres=").append(java.net.URLEncoder.encode(genre, "UTF-8").replace("+", "%20")); }
        catch (java.io.UnsupportedEncodingException e) { throw new AssertionError(e); }
        for (int i = 0; decade > 0 && i < 10; i++) q.append(i == 0 ? "&Years=" : ",").append(decade + i);
        return q.toString();
    }

    /** The ids that are not in `have`, in their order (adding to a playlist). */
    static List<String> notIn(List<String> ids, java.util.Collection<String> have) {
        java.util.Set<String> set = new java.util.HashSet<>(have);
        List<String> out = new ArrayList<>();
        for (String id : ids) if (!set.contains(id)) out.add(id);
        return out;
    }

    /** Heading of the question when songs are already in the playlist. */
    static String dupLine(int dup, int total) {
        return total == 1 ? "Das Lied ist schon drin" : dup == total ? "Alle " + total + " Lieder sind schon drin"
                : dup + " von " + total + " Liedern " + (dup == 1 ? "ist" : "sind") + " schon drin";
    }

    public static void main(String[] x) {
        assert dupLine(1, 1).equals("Das Lied ist schon drin") && dupLine(3, 3).startsWith("Alle 3") && dupLine(1, 5).equals("1 von 5 Liedern ist schon drin");
        assert genreGroups(java.util.Arrays.asList("Pop; Indie Rock", "pop", "x\u0019y", "R&B/Soul", "classic rock")).toString()
                .equals("{Classic rock=classic rock, Indie Rock=Pop; Indie Rock, Pop=Pop; Indie Rock|pop, R&B/Soul=R&B/Soul}");
        assert songQuery(0, false, 0, 0, "", false).equals("&SortBy=SortName&SortOrder=Ascending");
        assert songQuery(3, true, 1, 1990, "R&B Soul", false).equals("&SortBy=ProductionYear,SortName&SortOrder=Descending&Filters=IsFavorite&Genres=R%26B%20Soul&Years=1990,1991,1992,1993,1994,1995,1996,1997,1998,1999");
        assert songQuery(6, true, 0, 0, "", true).startsWith("&SortBy=Random&") && songDown(6) && !songDown(0);
        assert SONG_SORTS.length == SONG_BY.length && SONG_ONLY.length == ONLY_FILTER.length;
        assert notIn(java.util.Arrays.asList("a", "b", "c", "b"), java.util.Arrays.asList("b", "x")).equals(java.util.Arrays.asList("a", "c"));
        float[] sm = new float[9];
        smooth(new float[] {2, 2, 2}, 4, sm);
        for (float v : sm) assert Math.abs(v - 2) < 1e-5; // weights add up to 1
        smooth(new float[] {0, 4, 0}, 4, sm);
        assert Math.abs(sm[4] - 3) < 1e-5 && Math.abs(sm[2] - 2) < 1e-5 && Math.abs(sm[2] - sm[6]) < 1e-5 && sm[3] > sm[2];
        speechTest();
        Beat bt = new Beat();
        int beats = 0;
        for (int i = 0; i < 600; i++) if (bt.hit(i % 30 < 4 ? .9f : .3f, 1000 + i * 16)) beats++; // 20 kicks in 10 s
        assert beats == 20 : beats;
        bt = new Beat();
        for (int i = 0; i < 300; i++) assert !bt.hit(.25f, 1000 + i * 16); // quiet: no rings
        assert artistsLine(java.util.Arrays.asList("A", "B", "B", "", "C", "D", null, "E")).equals("B, A, C und 2 weitere");
        assert artistsLine(java.util.Arrays.asList("A", "B", "C", "D")).equals("A, B, C und 1 weiterer") && artistsLine(new java.util.ArrayList<>()).isEmpty();
        assert sameQuality(java.util.Arrays.asList("FLAC 16/44.1", "FLAC 16/44.1")).equals("FLAC 16/44.1") && sameQuality(java.util.Arrays.asList("AAC", "MP3")).isEmpty() && sameQuality(new java.util.ArrayList<>()).isEmpty();
        SmoothClock sc = new SmoothClock();
        long last = 0, pos = 0;
        for (long t = 0; t < 4000; t += 16) { // the sound starts after 700 ms and stalls from 2000 to 2600
            pos = t < 700 ? 0 : t < 2000 ? t - 700 : t < 2600 ? 1300 : t - 1300;
            long v = sc.at(t, pos / 40 * 40, true, 1f);
            assert v >= last && v <= pos + SmoothClock.READ_MS + 40 && v >= pos - 200 : t + ": " + v + " / " + pos;
            assert t >= 700 || v == 0;
            last = v;
        }
        sc.reset();
        assert sc.at(4000, 1500, true, 1f) == 1500 : "seek back";
        assert sc.at(4016, 90_000, false, 1f) == 90_000 && sc.at(4032, 10_000, false, 1f) == 10_000 : "far jumps are real";
        int waited = 0, asked = 0;
        for (; waitMs(asked) >= 0; asked++) { assert asked == 0 || waitMs(asked) >= waitMs(asked - 1); waited += waitMs(asked); }
        assert waitMs(0) == 2000 && waitMs(3) == 16_000 && waited > 9 * 60_000 && waited < 12 * 60_000 && WAIT_LOCAL < asked;
        assert earlyEnd(12 * 60_000L, 45 * 60_000L) && !earlyEnd(44 * 60_000L + 58_000L, 45 * 60_000L) && !earlyEnd(0, 0) && !earlyEnd(1000, 10_000);
        for (int hz : new int[] {60, 1000, 9000}) { // a tone shows up in its own place, nowhere else
            Spectrum s = new Spectrum(2048, 44100);
            float[] o = new float[48];
            s.bands(o);
            for (float lv : o) assert lv == 0 : "silence";
            for (int i = 0; i < 4096; i++) s.add((float) Math.sin(2 * Math.PI * hz * i / 44100) * .5f);
            s.bands(o);
            int best = 0, want = (int) (48 * Math.log(hz / 45.0) / Math.log(14_000 / 45.0));
            for (int b = 0; b < 48; b++) if (o[b] > o[best]) best = b;
            assert Math.abs(best - want) <= 3 && o[(want + 24) % 48] < .1f : hz + " Hz in band " + best;
        }
        {
            Spectrum s = new Spectrum(2048, 44100);
            float[] o = new float[48];
            for (int i = 0; i < 4096; i++) s.add((float) (Math.sin(2 * Math.PI * 100 * i / 44100) * .5 + Math.sin(2 * Math.PI * 5000 * i / 44100) * .05));
            s.bands(o);
            assert o[6] > .3f && o[39] > .5f : "soft high notes count as much as loud low ones: " + o[6] + " " + o[39];
        }
        assert fold("Don't Stöp!").equals("dontstop");
        assert bestHit(new String[] {"Linkin Park", "Linkin Park Mix"}, new String[] {"MusicArtist", "Playlist"}, "linkin park") == 0 : "exact name beats type";
        assert bestHit(new String[] {"Hybrid Theory", "Best of"}, new String[] {"MusicAlbum", "Playlist"}, "x") == 1 : "else playlist first";
        assert bestHit(new String[] {"a"}, new String[] {"Audio"}, "a") == -1;
        Queue<String> q = new Queue<>(new Random(7));
        List<String> l = new ArrayList<>(java.util.Arrays.asList("a", "b", "c", "d"));
        q.set(l, 1, false);
        assert q.current().equals("b") && q.peekNext(false) == 2 && q.upcoming().equals(java.util.Arrays.asList(2, 3));
        assert q.advance(false) && q.current().equals("c") && q.back() && q.current().equals("b");
        q.jump(3);
        assert q.current().equals("d") && q.peekNext(true) == -1 && !q.advance(true) && q.current().equals("d");
        q.repeat = REPEAT_ALL;
        assert q.peekNext(true) == 0 && q.advance(true) && q.current().equals("a");
        q.repeat = REPEAT_ONE;
        assert q.peekNext(true) == 0 && q.advance(true) && q.current().equals("a") && q.peekNext(false) == 1;
        q.repeat = REPEAT_OFF;
        // insert and append
        q.insertNext("n");
        assert q.peekNext(false) == 4 && q.items.get(4).equals("n");
        q.append("z");
        assert q.upcoming().equals(java.util.Arrays.asList(4, 1, 2, 3, 5));
        assert q.advance(false) && q.current().equals("n") && q.remove(5) && q.upcoming().equals(java.util.Arrays.asList(1, 2, 3));
        assert !q.remove(q.index());
        // shuffle keeps the current track first and every track once
        q.setShuffle(true);
        assert q.current().equals("n") && q.upcoming().size() == q.size() - 1;
        List<Integer> seen = new ArrayList<>(q.upcoming());
        seen.add(q.index());
        java.util.Collections.sort(seen);
        for (int i = 0; i < seen.size(); i++) assert seen.get(i) == i;
        q.setShuffle(false);
        assert q.current().equals("n") && q.index() == 4 && q.upcoming().isEmpty();
        // shuffled start track + repeat-all keeps playing after the last
        q.set(l, 2, true);
        assert q.current().equals("c") && q.size() == 4;
        q.repeat = REPEAT_ALL;
        int steps = 0;
        while (steps < 20 && q.advance(true)) steps++;
        assert steps == 20;
        // shuffled repeat-all: a new round never opens with the track just played
        q.set(l, 0, true);
        for (int r = 0; r < 50; r++) {
            while (q.pos + 1 < q.order.length) q.advance(true);
            int lastIdx = q.index();
            q.advance(true);
            assert q.index() != lastIdx && q.pos == 0;
        }
        // empty
        q.set(new ArrayList<String>(), 0, false);
        assert q.current() == null && q.peekNext(false) == -1 && !q.advance(false) && !q.back();
        // chapters
        long[] ch = {0, 60_000, 180_000};
        assert chapterAt(ch, 0) == 0 && chapterAt(ch, 59_999) == 0 && chapterAt(ch, 60_000) == 1 && chapterAt(ch, 999_999) == 2;
        assert chapterBack(ch, 100_000) == 60_000 && chapterBack(ch, 61_000) == 0 && chapterBack(ch, 1000) == 0;
        // texts
        assert clock(192_000).equals("3:12") && clock(6_130_000).equals("1:42:10") && clock(-5).equals("0:00");
        assert left(11_520_000).equals("Noch 3 Std. 12 Min.") && left(3_600_000).equals("Noch 1 Std.") && left(10).equals("Noch 1 Min.") && left(2_400_000).equals("Noch 40 Min.");
        assert albumLine(2003, 13, 36 * 60_000L).equals("2003 · 13 Titel · 36 Min.") && albumLine(0, 0, 0).isEmpty();
        assert badge("flac", 24, 96000, 0).equals("FLAC 24/96") && badge("flac", 16, 44100, 0).equals("FLAC 16/44.1");
        assert badge("mp3", 0, 0, 320).equals("MP3 320") && badge("", 0, 0, 0).isEmpty();
        assert badge("mov,mp4,m4a,3gp", 0, 0, 0).equals("M4A") && badge("eac3", 0, 0, 768).equals("EAC3 768");
        assert unsure("mov,mp4,m4a,3gp,3g2,mj2", null) && unsure("mka", "") && !unsure("mov,mp4,m4a", "eac3") && !unsure("flac", null) && !unsure(null, null);
        assert kbits(2_304_000).equals("2.304 kbit/s") && kbits(320_000).equals("320 kbit/s");
        assert letter("Äpfel") == 'A' && letter("zebra") == 'Z' && letter("1989") == '#' && letter("") == '#';
        // audiobook record
        BookPos bk = BookPos.parse("2|5000|65000|123");
        assert bk.idx == 2 && bk.pos == 5000 && bk.overall == 65000 && bk.ts == 123 && !bk.done && bk.toString().equals("2|5000|65000|123");
        bk = BookPos.parse(BookPos.format(0, 0, 9_000_000, 77, true));
        assert bk.done && bk.overall == 9_000_000 && bk.idx == 0;
        assert bk.finished(0) && !BookPos.parse("0|0|100000|1").finished(1_000_000) && BookPos.parse("0|0|980000|1").finished(1_000_000);
        assert BookPos.parse(null) == null && BookPos.parse("") == null && BookPos.parse("1|x|3|4") == null && BookPos.parse("1|2|3") == null;
        // speed: clamped to 0.5..2, steps of 0.05
        assert near(clampSpeed(1f), 1f) && near(clampSpeed(.3f), .5f) && near(clampSpeed(5f), 2f) && near(clampSpeed(-1f), .5f);
        assert near(clampSpeed(1.23f), 1.25f) && near(clampSpeed(1.22f), 1.2f) && near(clampSpeed(.53f), .55f) && near(clampSpeed(1.974f), 1.95f);
        assert near(clampSpeed(Float.NaN), 1f) && near(clampSpeed(Float.POSITIVE_INFINITY), 1f) && near(clampSpeed(2.03f), 2f);
        for (float f = 0f; f < 3f; f += .013f) { float c = clampSpeed(f); assert c >= SPEED_MIN && c <= SPEED_MAX && near(c * 20f, Math.round(c * 20f)) : f; }
        // loudness
        assert Double.isNaN(pickGain(RG_OFF, -3, -4)) && pickGain(RG_TRACK, -3, -4) == -3 && pickGain(RG_ALBUM, -3, -4) == -4;
        assert pickGain(RG_TRACK, Double.NaN, -4) == -4 && pickGain(RG_ALBUM, -3, Double.NaN) == -3 && Double.isNaN(pickGain(RG_ALBUM, Double.NaN, Double.NaN));
        assert near(gainFactor(RG_OFF, -20, -6), 1f) && near(gainFactor(RG_TRACK, 0, 0), 1f) && near(gainFactor(RG_TRACK, 6, 0), 1f);
        assert Math.abs(gainFactor(RG_TRACK, -6, 0) - .5012f) < 1e-3 && Math.abs(gainFactor(RG_ALBUM, -20, 0) - .1f) < 1e-3;
        assert Math.abs(gainFactor(RG_TRACK, 3, -6) - .7079f) < 1e-3 && Math.abs(gainFactor(RG_TRACK, Double.NaN, -6) - .5012f) < 1e-3;
        assert near(gainFactor(RG_TRACK, -80, 0), .1f * .1f * 10f * .5f) || gainFactor(RG_TRACK, -80, 0) >= .05f;
        // insertAt / clearUpcoming (undo of a swipe-remove, "Warteschlange leeren")
        q.set(new ArrayList<>(java.util.Arrays.asList("a", "b", "c", "d")), 1, false);
        assert q.remove(q.items.indexOf("c"));
        q.insertAt(0, "c");
        assert q.items.get(q.upcoming().get(0)).equals("c") && q.items.get(q.upcoming().get(1)).equals("d") && q.current().equals("b");
        q.insertAt(99, "z");
        assert q.items.get(q.upcoming().get(q.upcoming().size() - 1)).equals("z");
        q.clearUpcoming();
        assert q.upcoming().isEmpty() && q.current().equals("b") && q.items.contains("a") && !q.items.contains("z");
        // smart shuffle: a permutation, no two songs of one artist in a row when that is possible
        for (int seed = 0; seed < 300; seed++) {
            Random r = new Random(seed);
            List<String> songs = new ArrayList<>();
            for (int i = 0; i < 9; i++) songs.add("A|" + (i % 3) + "|" + i);   // artist A: 9 songs on 3 albums
            for (int i = 0; i < 6; i++) songs.add("B|0|" + i);
            for (int i = 0; i < 4; i++) songs.add("C|" + (i % 2) + "|" + i);
            for (int i = 0; i < 3; i++) songs.add("D|0|" + i);
            Queue<String> sq = new Queue<>(r);
            sq.artistOf = t -> t.split("\\|")[0];
            sq.albumOf = t -> t.split("\\|")[0] + t.split("\\|")[1];
            sq.set(songs, 0, true);
            List<Integer> up = sq.upcoming();
            assert up.size() == songs.size() - 1 && sq.current().equals(songs.get(0));
            java.util.Set<Integer> uniq = new java.util.HashSet<>(up);
            assert uniq.size() == up.size() && !uniq.contains(0);
            String prev = "A";
            for (int i : up) { String a = songs.get(i).split("\\|")[0]; assert !a.equals(prev) : "seed " + seed + " " + up; prev = a; }
        }
        // songs heard not long ago come after the others, none is lost
        Queue<String> hq = new Queue<>(new Random(5));
        hq.heard = t -> Math.max(0, "xcba".indexOf(t)); // a was played last
        for (int i = 0; i < 40; i++) {
            hq.set(java.util.Arrays.asList("a", "b", "c", "d", "e", "f"), -1, true);
            assert "def".contains(hq.current()) && hq.inOrder().get(3).equals("c") : hq.inOrder(); // starts with a new one, the oldest heard comes first
        }
        hq.set(java.util.Arrays.asList("a", "b", "c", "d", "e", "f"), 0, true);
        assert hq.inOrder().get(0).equals("a") && new java.util.HashSet<>(hq.inOrder().subList(1, 4)).equals(new java.util.HashSet<>(java.util.Arrays.asList("d", "e", "f")))
                && hq.inOrder().size() == 6 : hq.inOrder();
        // one artist dominates: still ends, still a permutation
        for (int seed = 0; seed < 50; seed++) {
            List<String> songs = new ArrayList<>();
            for (int i = 0; i < 12; i++) songs.add("A|0|" + i);
            songs.add("B|0|0");
            Queue<String> sq = new Queue<>(new Random(seed));
            sq.artistOf = t -> t.split("\\|")[0];
            sq.set(songs, 3, true);
            assert sq.upcoming().size() == 12 && new java.util.HashSet<>(sq.upcoming()).size() == 12;
        }
        // big library: 5000 songs of 60 artists stay quick
        List<String> big = new ArrayList<>();
        for (int i = 0; i < 5000; i++) big.add((i * 7 % 60) + "|" + (i % 5) + "|" + i);
        Queue<String> bq = new Queue<>(new Random(1));
        bq.artistOf = t -> t.substring(0, t.indexOf('|'));
        long t0 = System.nanoTime();
        bq.set(big, 0, true);
        assert bq.upcoming().size() == 4999 && (System.nanoTime() - t0) < 1_500_000_000L : (System.nanoTime() - t0) / 1e6 + " ms";
        System.out.println("AudioLogic OK");
    }
}
