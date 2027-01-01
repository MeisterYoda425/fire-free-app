package de.firefree.player;

import android.media.MediaDescription;
import android.media.browse.MediaBrowser;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.media.MediaBrowserService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Android Auto / media browsers: browse tree over the existing MediaSession of AudioPlayer. Ids: see AutoIds.
 * Every collection (playlist, album, artist, Lieblingssongs, Hörbücher, Radio, Podcast) opens into its tracks; a track plays the whole list from there.
 * The root holds at most four tabs, all of them lists (Android Auto drops everything else): Start, Playlists, Bibliothek, Radio.
 * The framework MediaBrowserService has no onSearch (only androidx MediaBrowserServiceCompat has): AutoCompat answers it; spoken requests
 * come through onPlayFromSearch (playSearch). What a phrase means: AutoIds.ask, what it finds: SearchIndex.best.
 */
public final class AutoService extends MediaBrowserService {
    private static final String ROOT = "root", RECENT = "recent", HOME = "home", LIB = "lib", C_MIX = "c:mix", C_PL = "c:pl", C_AL = "c:al", C_ALZ = "c:alz", C_AR = "c:ar", C_POD = "c:pod";
    private static final String CS_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED", CS_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT",
            CS_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", CS_GROUP = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT";
    /** A browser (Android Auto, the System UI) has connected: the lyric line in the car (AudioPlayer) only runs after this. */
    static volatile boolean carSeen;
    private static final int LIST = 1, GRID = 2, TILES = 3; // TILES: also what plays at once is a tile
    private static final int BROWSABLE = MediaBrowser.MediaItem.FLAG_BROWSABLE, PLAYABLE = MediaBrowser.MediaItem.FLAG_PLAYABLE;
    private static final ExecutorService IO = Executors.newCachedThreadPool(); // a slow list must not hold up a search
    private static final java.util.concurrent.atomic.AtomicInteger ASKED = new java.util.concurrent.atomic.AtomicInteger(); // only the last request may start something
    private int tabs = 4;
    private android.net.ConnectivityManager.NetworkCallback net;
    private Jf jf;

    @Override public void onCreate() {
        super.onCreate();
        jf = new Jf(this);
        try { setSessionToken(AudioPlayer.get(this, jf).token()); } catch (Exception ignored) {}
        if (jf.connected()) { SearchIndex.Net.ensure(jf, false); books(jf); AudioPlayer.get(this, jf).car(false, ""); } // ready before the first search in the car
        net = new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(android.net.Network n) { if (!onlineVal) { onlineAt = 0; post(compat::changed); } } // the lists on screen were the offline ones
        };
        try { getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(net); } catch (Exception e) { net = null; }
    }

    @Override public void onDestroy() {
        if (net != null) try { getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(net); } catch (Exception ignored) {}
        super.onDestroy();
    }

    /** Only the system, ourselves, Android Auto and Google's Assistant may browse the library and start playback. */
    @Override public BrowserRoot onGetRoot(String pkg, int uid, Bundle hints) {
        if (!trusted(pkg, uid)) return null;
        Bundle ex = new Bundle();
        if (hints != null && hints.getBoolean(BrowserRoot.EXTRA_RECENT)) { // media resumption (System UI): one item, the last thing played
            ex.putBoolean(BrowserRoot.EXTRA_RECENT, true);
            return new BrowserRoot(RECENT, ex);
        }
        if (uid != android.os.Process.myUid()) carSeen = true;
        ex.putBoolean(CS_SUPPORTED, true);
        compat.offer(hints, ex);
        int max = hints == null ? 0 : hints.getInt("androidx.media.MediaBrowserCompat.Extras.KEY_ROOT_CHILDREN_LIMIT", 0);
        tabs = max > 0 ? Math.min(4, max) : 4;
        ex.putInt(CS_BROWSABLE, LIST);
        ex.putInt(CS_PLAYABLE, LIST);
        return new BrowserRoot(ROOT, ex);
    }

    private boolean trusted(String pkg, int uid) {
        if (uid == android.os.Process.myUid() || uid == android.os.Process.SYSTEM_UID || uid == 0) return true;
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            String[] owned = pm.getPackagesForUid(uid);
            if (pkg == null || owned == null || !java.util.Arrays.asList(owned).contains(pkg)) return false; // a caller cannot claim another app's name
            if (pkg.equals("com.google.android.projection.gearhead") || pkg.equals("com.google.android.googlequicksearchbox")) return true;
            int f = pm.getApplicationInfo(pkg, 0).flags;
            return (f & (android.content.pm.ApplicationInfo.FLAG_SYSTEM | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0; // SystemUI, Bluetooth, car head units shipped as system apps
        } catch (Exception e) { return false; }
    }

    @Override public void onLoadChildren(String parent, Result<List<MediaBrowser.MediaItem>> result) {
        result.detach();
        children(parent, result::sendResult);
    }

    /** Auto's search (keyboard / microphone) arrives over the compat messenger: playlists, artists, albums, songs. */
    private final AutoCompat compat = new AutoCompat(this::children, (q, done) -> IO.execute(() -> {
        List<MediaBrowser.MediaItem> out = new ArrayList<>();
        try { if (jf.connected()) search(q, out); } catch (Exception e) { android.util.Log.w("ffauto", "search: " + e); }
        done.accept(out);
    }));

    private void children(String parent, java.util.function.Consumer<List<MediaBrowser.MediaItem>> result) {
        IO.execute(() -> {
            List<MediaBrowser.MediaItem> out = new ArrayList<>();
            try {
                if (!jf.connected()) { result.accept(out); return; }
                if (RECENT.equals(parent)) { recent(out); result.accept(out); return; }
                if (ROOT.equals(parent)) {
                    out.add(item(HOME, "Start", null, res("home"), BROWSABLE, TILES));
                    out.add(item(C_PL, "Playlists", null, res("list"), BROWSABLE, GRID));
                    out.add(item(LIB, "Bibliothek", null, res("library"), BROWSABLE));
                    out.add(item("radio", "Radio", null, res("radio"), BROWSABLE, TILES));
                    result.accept(new ArrayList<>(out.subList(0, tabs)));
                    return;
                }
                boolean on = online(jf); // 2.5 s at most, the answer is kept for 15 s
                if (parent.equals("dl") || !on && (HOME.equals(parent) || LIB.equals(parent))) {
                    songList("dl", trackJson(SearchIndex.Net.downloaded(this).all), out);
                } else if (!on) { // nothing to fetch, answer at once with what is on the phone
                    out.add(item("dl", "Heruntergeladen", "Keine Verbindung zum Server", res("down"), BROWSABLE));
                } else if (HOME.equals(parent)) {
                    home(out);
                } else if (LIB.equals(parent)) {
                    out.add(item("liked", "Lieblingslieder", null, res("heart"), BROWSABLE));
                    out.add(item(C_ALZ, "Alben", null, res("album"), BROWSABLE));
                    out.add(item(C_AR, "Künstler", null, res("person"), BROWSABLE));
                    out.add(item("books", "Hörbücher", null, res("book"), BROWSABLE));
                    out.add(item(C_POD, "Podcasts", null, res("mic"), BROWSABLE, GRID));
                    out.add(item("dl", "Heruntergeladen", downloadedCount() + " Lieder", res("down"), BROWSABLE));
                } else if (C_MIX.equals(parent)) {
                    mixes(out);
                } else if (C_PL.equals(parent)) {
                    for (JSONObject o : new MusicApi(jf).playlists(AutoIds.CAP)) out.add(fromJson("pl:", o, AutoLogic.count(o.optInt("ChildCount")), BROWSABLE));
                } else if (C_AL.equals(parent)) {
                    for (JSONObject o : new MusicApi(jf).recentAlbums(40)) out.add(fromJson("al:", o, albumSub(o), BROWSABLE));
                } else if (parent.startsWith(C_ALZ)) {
                    letters(parent, C_ALZ, "MusicAlbum", "Alben", out);
                } else if (parent.startsWith(C_AR)) {
                    letters(parent, C_AR, "MusicArtist", "Künstler", out);
                } else if (C_POD.equals(parent)) {
                    List<Podcasts.Sub> subs = Podcasts.subs(this);
                    for (int i = 0; i < subs.size(); i++) out.add(item("pod:" + i, subs.get(i).title, subs.get(i).author, ArtProvider.uri(subs.get(i).image), BROWSABLE));
                } else if (parent.startsWith("q:")) {
                    search(parent.substring(2), out);
                } else {
                    openList(parent, out);
                }
            } catch (Exception e) { android.util.Log.w("ffauto", "list: " + e); }
            result.accept(out);
        });
    }

    /** The first tab: on with it, the DJ, own favourites, then what was heard lately. */
    private void home(List<MediaBrowser.MediaItem> out) throws Exception {
        String t = jf.prefs.getString("last_title", ""), pic = jf.prefs.getString("last_art", ""), g = "Für dich";
        if (!t.isEmpty()) out.add(item("last", t, "Weiterhören", pic.isEmpty() ? res("play") : ArtProvider.uri(pic), PLAYABLE, 0, g));
        out.add(item("dj", "DJ", "Wählt Musik für dich aus", res("dj"), PLAYABLE, 0, g));
        out.add(item("liked", "Lieblingslieder", null, res("heart"), BROWSABLE, 0, g));
        out.add(item(C_MIX, "Mixe", null, res("shuffle"), BROWSABLE, 0, g));
        try {
            for (JSONObject o : new MusicApi(jf).recentAlbums(12)) out.add(fromJson("al:", o, albumSub(o), BROWSABLE, "al:" + o.optString("Id"), 0, "Zuletzt gehört"));
        } catch (Exception e) { android.util.Log.w("ffauto", "recent: " + e); } // the tiles above work without it
    }

    /** All albums / artists: a car shows only so many rows, so a big library opens by first letter. From the index on the phone, else the first ones of the server. */
    private void letters(String parent, String node, String type, String what, List<MediaBrowser.MediaItem> out) throws Exception {
        SearchIndex.Net.ensure(jf, false);
        SearchIndex.Net.await(2500);
        boolean album = "MusicAlbum".equals(type);
        if (!SearchIndex.Net.ready()) {
            String u = album ? "/Items?IncludeItemTypes=MusicAlbum&Recursive=true&" : "/Artists/AlbumArtists?";
            for (JSONObject o : new MusicApi(jf).list(u + "userId=" + jf.user() + "&SortBy=SortName&Limit=" + AutoIds.CAP + jf.musicScope() + MusicApi.ART)) out.add(found(o, type, null));
            return;
        }
        java.util.TreeMap<String, List<SearchIndex.E>> by = new java.util.TreeMap<>();
        int n = 0;
        for (SearchIndex.E e : SearchIndex.Net.CUR.all) if (type.equals(e.type)) { by.computeIfAbsent(AutoLogic.initial(e.name), k -> new ArrayList<>()).add(e); n++; }
        String one = parent.length() > node.length() ? parent.substring(node.length() + 1) : null;
        if (one == null && n > 60) {
            for (java.util.Map.Entry<String, List<SearchIndex.E>> l : by.entrySet()) out.add(item(node + ":" + l.getKey(), l.getKey(), l.getValue().size() + " " + what, null, BROWSABLE, GRID));
            return;
        }
        for (java.util.Map.Entry<String, List<SearchIndex.E>> l : by.entrySet()) {
            if (one != null && !one.equals(l.getKey())) continue;
            l.getValue().sort((x, y) -> x.nj.compareTo(y.nj));
            for (SearchIndex.E e : l.getValue()) if (out.size() < AutoIds.CAP) // shortcut: a letter ends at CAP rows, split it further when a library needs it
                out.add(found(new JSONObject(e.json), type, null));
        }
    }

    private static void mixes(List<MediaBrowser.MediaItem> out) {
        for (int i = 0; i < PhoneAlbum.MIXES.length; i++) out.add(item("mix:" + i, PhoneAlbum.MIXES[i][0], PhoneAlbum.MIXES[i][1], null, PLAYABLE));
    }

    private static List<JSONObject> trackJson(List<SearchIndex.E> es) throws Exception {
        List<JSONObject> l = new ArrayList<>();
        for (SearchIndex.E e : es) l.add(new JSONObject(e.json));
        return l;
    }

    /** Children of a list node: "Alle abspielen" / "Zufällig" on top, then the tracks (at most CAP; tapping one plays the whole list from there). */
    private void openList(String list, List<MediaBrowser.MediaItem> out) throws Exception {
        MusicApi api = new MusicApi(jf);
        String kind = AutoIds.listKind(list), arg = AutoIds.listArg(list);
        if ("ar".equals(kind)) { // artist: play all / shuffle, then the albums
            out.add(item(AutoIds.all(list), "Alle abspielen", null, res("play"), PLAYABLE));
            out.add(item(AutoIds.shuf(list), "Zufällig", null, res("shuffle"), PLAYABLE));
            List<JSONObject> als = api.artistAlbums(arg);
            for (int pass = 0; pass < 2; pass++) // two groups, each contiguous: albums, then singles / EPs
                for (JSONObject o : als) {
                    if (AutoLogic.single(o.optInt("ChildCount")) != (pass == 1) || out.size() >= AutoIds.CAP) continue;
                    out.add(fromJson("al:", o, AutoLogic.albumSub(AutoLogic.count(o.optInt("ChildCount")), o.optInt("ProductionYear")), BROWSABLE, "al:" + o.optString("Id"), 0, pass == 1 ? "Singles & EPs" : "Alben"));
                }
        } else if ("books".equals(kind)) {
            for (JSONObject o : api.books()) { if (out.size() >= AutoIds.CAP) break; out.add(fromJson("book:", o, o.optString("AlbumArtist"), PLAYABLE)); }
        } else if ("radio".equals(kind)) {
            List<RadioLogic.Station> l = Radio.favs(this);
            for (int i = 0; i < l.size() && i < AutoIds.CAP; i++) out.add(item(AutoIds.track(i, list), l.get(i).name, l.get(i).sub(), ArtProvider.uri(l.get(i).favicon), PLAYABLE));
        } else if ("pod".equals(kind)) {
            PodcastLogic.Feed f = feed(this, arg);
            if (f != null) for (int i = 0; i < f.episodes.size() && i < 100; i++) out.add(item(AutoIds.track(i, list), f.episodes.get(i).title, f.title, null, PLAYABLE));
        } else {
            songList(list, tracksOf(api, list), out);
        }
    }

    private static void songList(String list, List<JSONObject> t, List<MediaBrowser.MediaItem> out) {
        if (t.isEmpty()) return;
        out.add(item(AutoIds.all(list), "Alle abspielen", AutoLogic.count(t.size()), res("play"), PLAYABLE));
        out.add(item(AutoIds.shuf(list), "Zufällig", null, res("shuffle"), PLAYABLE));
        boolean album = list.startsWith("al:");
        for (int i = 0; i < t.size() && i < AutoIds.CAP; i++) {
            JSONObject o = t.get(i);
            String ar = AudioPlayer.Track.of(o).artist;
            if (album && ar.equals(o.optString("AlbumArtist"))) ar = null; // the album's own artist is not repeated per track
            out.add(fromJson(null, o, AutoLogic.trackSub(album ? o.optInt("IndexNumber") : 0, ar, o.optLong("RunTimeTicks")), PLAYABLE, AutoIds.track(i, list)));
        }
    }

    private static List<JSONObject> tracksOf(MusicApi api, String list) throws Exception {
        String kind = AutoIds.listKind(list), arg = AutoIds.listArg(list);
        return "pl".equals(kind) ? api.playlistTracks(arg) : "al".equals(kind) ? api.albumTracks(arg) : "ar".equals(kind) ? api.artistTracks(arg)
                : "liked".equals(list) ? api.likedTracks() : "dl".equals(list) ? trackJson(SearchIndex.Net.downloaded(api.jf.ctx).all) : new ArrayList<JSONObject>();
    }

    // ---- search: music from the index on the phone (no request at all), radio, podcasts and books beside it; the server only when both find nothing
    private static java.util.concurrent.Future<List<JSONObject>> books;
    private static long booksAt;

    private static synchronized java.util.concurrent.Future<List<JSONObject>> books(Jf jf) {
        if (books == null || System.currentTimeMillis() - booksAt > 10 * 60_000L) { booksAt = System.currentTimeMillis(); books = Jf.beside(() -> new MusicApi(jf).books()); }
        return books;
    }

    /** Favourite stations, podcasts and audiobooks; the ids are media ids. */
    private static SearchIndex more(Jf jf) {
        SearchIndex ix = new SearchIndex();
        try {
            List<RadioLogic.Station> st = Radio.favs(jf.ctx);
            for (int i = 0; i < st.size(); i++) ix.add(extra(AutoIds.track(i, "radio"), st.get(i).name, "", "Radio", st.get(i).favicon));
            List<Podcasts.Sub> pods = Podcasts.subs(jf.ctx);
            for (int i = 0; i < pods.size(); i++) ix.add(extra("pod:" + i, pods.get(i).title, pods.get(i).author, "Podcast", pods.get(i).image));
            for (JSONObject o : books(jf).get(1500, TimeUnit.MILLISECONDS)) ix.add(new SearchIndex.E("book:" + o.optString("Id"), o.optString("Name"), "", o.optString("AlbumArtist"), "AudioBook", 0, o.toString()));
        } catch (Exception e) { android.util.Log.w("ffauto", "more: " + e); if (e instanceof java.util.concurrent.ExecutionException) booksAt = 0; } // failed: asked again next time
        return ix;
    }

    private static SearchIndex.E extra(String id, String name, String by, String type, String pic) throws Exception {
        return new SearchIndex.E(id, name, "", by, type, 0, new JSONObject().put("Name", name).put("AlbumArtist", by).put("pic", pic == null ? "" : pic).toString());
    }

    /** What was meant, over both indexes; null = nothing. */
    private static SearchIndex.E best(SearchIndex music, SearchIndex more, AutoIds.Ask a) {
        SearchIndex.E b = music == null ? null : music.best(a), m = more.best(a);
        String k = SearchIndex.key(a.whole);
        return b == null || m != null && (m.type.equals(a.type) || m.nj.equals(k) && !b.nj.equals(k)) ? m : b;
    }

    private static SearchIndex index(Jf jf, long ms) {
        SearchIndex.Net.ensure(jf, false);
        SearchIndex.Net.await(ms);
        return SearchIndex.Net.ready() ? SearchIndex.Net.CUR : null;
    }

    private static final String[][] GROUPS = {{"MusicArtist", "Künstler"}, {"Audio", "Lieder"}, {"MusicAlbum", "Alben"}, {"Playlist", "Playlists"}, {"Radio", "Radio"}, {"Podcast", "Podcasts"}, {"AudioBook", "Hörbücher"}};

    /** Typed (or spoken) search as a list: the best hit plays at once, below it one group per kind, the best fitting first. */
    private void search(String q, List<MediaBrowser.MediaItem> out) throws Exception {
        AutoIds.Ask a = AutoIds.ask(q, null, null, null, null, null, null);
        if (a.whole.isEmpty() || "dj".equals(a.type) || "liked".equals(a.type)) { home(out); return; }
        SearchIndex ix = online(jf) ? index(jf, 2000) : SearchIndex.Net.downloaded(this), more = more(jf);
        SearchIndex.E top = best(ix, more, a);
        if (top != null) out.add(hit(top));
        List<List<SearchIndex.E>> groups = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<Integer> rank = new ArrayList<>();
        for (String[] g : GROUPS) {
            SearchIndex in = "Radio".equals(g[0]) || "Podcast".equals(g[0]) || "AudioBook".equals(g[0]) ? more : ix;
            if (in == null) continue;
            int max = "Audio".equals(g[0]) ? 10 : "MusicAlbum".equals(g[0]) ? 6 : 4;
            java.util.LinkedHashSet<SearchIndex.E> l = new java.util.LinkedHashSet<>();
            if (a.artist != null) { // "X von Y": that one, then more by Y
                l.addAll(in.titleBy(a.title, a.artist, g[0], max));
                l.addAll(in.heard(a.artist, g[0], max));
            } else l.addAll(in.heard(a.title, g[0], max));
            if (l.isEmpty()) continue;
            SearchIndex.E first = l.iterator().next();
            int r = (g[0].equals(a.type) ? 10_000 : 0) + SearchIndex.score(SearchIndex.words(a.title), first), at = 0;
            while (at < rank.size() && rank.get(at) >= r) at++;
            List<SearchIndex.E> few = new ArrayList<>(l);
            groups.add(at, few.subList(0, Math.min(max, few.size()))); names.add(at, g[1]); rank.add(at, r);
        }
        for (int i = 0; i < groups.size(); i++) for (SearchIndex.E e : groups.get(i)) if (e != top || !"Audio Radio AudioBook".contains(e.type)) // plays already as the first row
            out.add(e.id.contains(":") ? extraItem(e, names.get(i)) : found(new JSONObject(e.json), e.type, names.get(i)));
        if (!out.isEmpty() || !online(jf)) return;
        for (JSONObject o : onServer(new MusicApi(jf), jf, a.title)) out.add(found(o, o.optString("Type"), null));
    }

    /** Asked only without an index or when it finds nothing: artists, playlists and albums, songs. */
    private static List<JSONObject> onServer(MusicApi api, Jf jf, String q) throws Exception {
        String u = "userId=" + jf.user() + "&searchTerm=" + java.net.URLEncoder.encode(q, "UTF-8");
        List<JSONObject> l = new ArrayList<>(api.list("/Artists/AlbumArtists?" + u + "&Limit=5" + jf.musicScope() + MusicApi.ART));
        l.addAll(api.list("/Items?" + u + "&IncludeItemTypes=Playlist,MusicAlbum&Recursive=true&Limit=10" + MusicApi.ART));
        l.addAll(api.list("/Items?" + u + "&IncludeItemTypes=Audio&Recursive=true&Limit=25" + MusicApi.TRACKS));
        return l;
    }

    /** A hit of the library as a row: collections open, songs play. */
    private static MediaBrowser.MediaItem found(JSONObject o, String type, String group) {
        String id = o.optString("Id");
        if ("Playlist".equals(type)) return fromJson(null, o, AutoLogic.count(o.optInt("ChildCount")), BROWSABLE, "pl:" + id, 0, group);
        if ("MusicArtist".equals(type)) return fromJson(null, o, null, BROWSABLE, "ar:" + id, GRID, group);
        if ("MusicAlbum".equals(type)) return fromJson(null, o, albumSub(o), BROWSABLE, "al:" + id, 0, group);
        return fromJson(null, o, AutoLogic.trackSub(0, AudioPlayer.Track.of(o).artist, o.optLong("RunTimeTicks")), PLAYABLE, "s:" + id, 0, group);
    }

    private static MediaBrowser.MediaItem extraItem(SearchIndex.E e, String group) throws Exception {
        JSONObject o = new JSONObject(e.json);
        return item(e.id, e.name, e.artist, "AudioBook".equals(e.type) ? art(o) : ArtProvider.uri(o.optString("pic")), "Podcast".equals(e.type) ? BROWSABLE : PLAYABLE, 0, group);
    }

    /** The first row: one tap plays it. */
    private static MediaBrowser.MediaItem hit(SearchIndex.E e) throws Exception {
        JSONObject o = new JSONObject(e.json);
        String g = "Bester Treffer";
        switch (e.type) {
            case "MusicArtist": return fromJson(null, o, "Künstler · zufällig abspielen", PLAYABLE, AutoIds.shuf("ar:" + e.id), 0, g);
            case "MusicAlbum": return fromJson(null, o, e.artist.isEmpty() ? "Album" : "Album · " + e.artist, PLAYABLE, AutoIds.all("al:" + e.id), 0, g);
            case "Playlist": return fromJson(null, o, "Playlist abspielen", PLAYABLE, AutoIds.all("pl:" + e.id), 0, g);
            case "Podcast": return item(AutoIds.track(0, e.id), e.name, "Neueste Folge", ArtProvider.uri(o.optString("pic")), PLAYABLE, 0, g);
            case "Audio": return found(o, e.type, g);
            default: return extraItem(e, g);
        }
    }

    /** Media resumption: exactly one playable item, what was played last. */
    private void recent(List<MediaBrowser.MediaItem> out) {
        String t = jf.prefs.getString("last_title", "");
        if (t.isEmpty()) return;
        String art = jf.prefs.getString("last_art", "");
        out.add(item("last", t, jf.prefs.getString("last_sub", ""), art.isEmpty() ? null : ArtProvider.uri(art), PLAYABLE));
    }

    private static PodcastLogic.Feed feed(android.content.Context c, String idx) {
        try {
            List<Podcasts.Sub> subs = Podcasts.subs(c);
            Podcasts.Sub s = subs.get(Integer.parseInt(idx));
            final PodcastLogic.Feed[] r = new PodcastLogic.Feed[1];
            CountDownLatch l = new CountDownLatch(1);
            Podcasts.feed(s.feed, f -> { r[0] = f; l.countDown(); });
            l.await(15, TimeUnit.SECONDS);
            return r[0];
        } catch (Exception e) { return null; }
    }

    private static volatile long onlineAt;
    private static volatile boolean onlineVal = true;

    /** Server reachable? A real network failure counts as offline, an HTTP error does not. Cached for 15 s, 2.5 s read timeout. */
    static boolean online(Jf jf) {
        long n = System.currentTimeMillis();
        if (n - onlineAt < 15_000) return onlineVal;
        boolean ok;
        try { jf.http("GET", "/System/Info/Public", null, 2500); ok = true; } catch (java.io.IOException e) { ok = false; } catch (Exception e) { ok = true; }
        onlineAt = n;
        onlineVal = ok;
        return ok;
    }

    private int downloadedCount() { return SearchIndex.Net.downloaded(this).all.size(); }

    /** Cover as content URI (ArtProvider): never the Jellyfin token, never the server address. Null when the item has no picture. */
    private static String art(JSONObject o) {
        try {
            org.json.JSONObject tags = o.optJSONObject("ImageTags");
            if (!(tags != null && tags.length() > 0) && !o.has("AlbumPrimaryImageTag")) return null;
            Jf.Pic p = Jf.poster(Jf.item(o), 256);
            return p == null ? null : ArtProvider.uri(p.url);
        } catch (Exception e) { return null; }
    }

    /** One of the app's own white symbols (Auto colours them). */
    private static String res(String name) { return "android.resource://de.firefree.player/drawable/ic_a_" + name; }

    private static MediaBrowser.MediaItem fromJson(String prefix, JSONObject o, String sub, int flag) { return fromJson(prefix, o, sub, flag, prefix + o.optString("Id")); }

    private static MediaBrowser.MediaItem fromJson(String prefix, JSONObject o, String sub, int flag, String id) { return fromJson(prefix, o, sub, flag, id, 0, null); }

    private static MediaBrowser.MediaItem fromJson(String prefix, JSONObject o, String sub, int flag, String id, int hint, String group) {
        return item(id, o.optString("Name"), sub, art(o), flag, hint, group);
    }

    /** "Künstler · 2019" */
    private static String albumSub(JSONObject o) { return AutoLogic.albumSub(o.optString("AlbumArtist"), o.optInt("ProductionYear")); }

    private static MediaBrowser.MediaItem item(String id, String title, String sub, String icon, int flag) { return item(id, title, sub, icon, flag, 0); }

    /** hint (browsable nodes only): how the children are shown, LIST or GRID; 0 = the root's default. */
    private static MediaBrowser.MediaItem item(String id, String title, String sub, String icon, int flag, int hint) { return item(id, title, sub, icon, flag, hint, null); }

    /** group: Android Auto's section title (CONTENT_STYLE_GROUP_TITLE_HINT); items of one group must follow each other. */
    private static MediaBrowser.MediaItem item(String id, String title, String sub, String icon, int flag, int hint, String group) {
        MediaDescription.Builder b = new MediaDescription.Builder().setMediaId(id).setTitle(title);
        if (sub != null && !sub.isEmpty()) b.setSubtitle(sub);
        if (icon != null) b.setIconUri(Uri.parse(icon));
        if (hint != 0 || group != null) {
            Bundle ex = new Bundle();
            if (hint != 0) { ex.putInt(CS_BROWSABLE, hint == TILES ? GRID : hint); ex.putInt(CS_PLAYABLE, hint == TILES ? GRID : LIST); } // grid of collections, but "Alle abspielen" and tracks stay a list
            if (group != null) ex.putString(CS_GROUP, group);
            b.setExtras(ex);
        }
        return new MediaBrowser.MediaItem(b.build(), flag);
    }

    private static void post(Runnable r) { new Handler(Looper.getMainLooper()).post(r); }

    // ---- starting something: every request gets a number, only the newest may start; the car sees "lädt" at once and a reason when nothing comes
    private interface Job { boolean run(int g) throws Exception; }

    private static void ask(AudioPlayer p, String none, Job j) {
        final int g = ASKED.incrementAndGet();
        post(() -> { if (g == ASKED.get()) p.car(true, ""); });
        IO.execute(() -> {
            String why = none;
            try { if (j.run(g)) return; } catch (Exception e) {
                android.util.Log.w("ffauto", "play: " + e);
                why = online(p.jf) ? "Das hat nicht geklappt. Bitte noch einmal versuchen." : "Keine Verbindung zum Server.";
            }
            final String note = why;
            post(() -> { if (g == ASKED.get()) p.car(false, note); });
        });
    }

    private static boolean start(AudioPlayer p, int g, Runnable r) {
        post(() -> { if (g == ASKED.get()) { r.run(); p.car(false, ""); } });
        return true;
    }

    private static boolean start(AudioPlayer p, int g, List<JSONObject> t, int at, boolean shuffle) {
        if (t == null || t.isEmpty()) return false;
        List<AudioPlayer.Track> tracks = new ArrayList<>();
        for (JSONObject o : t) tracks.add(AudioPlayer.Track.of(o));
        return start(p, g, () -> p.playList(tracks, at, shuffle));
    }

    /** "Hey Google, spiel X auf Fire Free" / the microphone in the car. ex: the Assistant's own reading of the phrase. */
    static void playSearch(AudioPlayer p, String query, Bundle ex) {
        Bundle x = ex == null ? new Bundle() : ex;
        AutoIds.Ask a = AutoIds.ask(query, x.getString("android.intent.extra.focus"), x.getString("android.intent.extra.title"), x.getString("android.intent.extra.playlist"),
                x.getString("android.intent.extra.album"), x.getString("android.intent.extra.artist"), x.getString("android.intent.extra.genre"));
        ask(p, a.whole.isEmpty() ? "Noch keine Musik da." : "Nichts gefunden zu \u201e" + a.whole + "\u201c.", g -> find(p, g, a));
    }

    private static boolean find(AudioPlayer p, int g, AutoIds.Ask a) throws Exception {
        MusicApi api = new MusicApi(p.jf);
        boolean any = "any".equals(a.type);
        if (any && p.current() != null) return start(p, g, p::play);
        if (!online(p.jf)) { // the songs on the phone; nothing named = all of them, shuffled
            SearchIndex dl = SearchIndex.Net.downloaded(p.jf.ctx);
            if (any || "liked".equals(a.type) || "dj".equals(a.type)) return start(p, g, trackJson(dl.all), 0, true);
            List<SearchIndex.E> l = a.artist == null ? dl.heard(a.title, "Audio", 50) : dl.titleBy(a.title, a.artist, "Audio", 50);
            return start(p, g, trackJson(l.isEmpty() && a.artist != null ? dl.heard(a.artist, "Audio", 50) : l), 0, false);
        }
        if ("dj".equals(a.type)) return playId(p, g, "dj");
        if ("liked".equals(a.type)) return start(p, g, api.likedTracks(), 0, true);
        if (any) return resume(p, g) || playId(p, g, "mix:3"); // "spiel Musik": on with what was heard last
        if ("genre".equals(a.type) && start(p, g, genre(api, p.jf, a.title), 0, false)) return true;
        String k = AudioLogic.fold(a.whole);
        for (int i = 0; i < PhoneAlbum.MIXES.length; i++) {
            String m = AudioLogic.fold(PhoneAlbum.MIXES[i][0]);
            if (k.equals(m) || k.equals(m + "musik") || k.equals("musikausden" + m + "n")) return playId(p, g, "mix:" + i);
        }
        SearchIndex ix = index(p.jf, 3000);
        SearchIndex.E b = best(ix, more(p.jf), a);
        if (b != null) {
            String id = b.id;
            switch (b.type) {
                case "Audio": id = "s:" + id; break;
                case "MusicArtist": id = AutoIds.shuf("ar:" + id); break;
                case "MusicAlbum": id = AutoIds.all("al:" + id); break;
                case "Playlist": id = AutoIds.all("pl:" + id); break;
                case "Podcast": id = AutoIds.track(0, id); break;
                default: break; // radio, book: a media id already
            }
            if (playId(p, g, id)) return true;
        }
        if (start(p, g, genre(api, p.jf, a.title), 0, false)) return true;
        List<JSONObject> l = onServer(api, p.jf, a.artist != null ? a.artist : a.title), songs = new ArrayList<>();
        String[] names = new String[l.size()], types = new String[l.size()];
        for (int i = 0; i < names.length; i++) { names[i] = l.get(i).optString("Name"); types[i] = l.get(i).optString("Type"); if ("Audio".equals(types[i])) songs.add(l.get(i)); }
        int at = AudioLogic.bestHit(names, types, a.artist != null ? a.artist : a.title);
        if (at >= 0 && playId(p, g, "MusicArtist".equals(types[at]) ? AutoIds.shuf("ar:" + l.get(at).optString("Id")) : AutoIds.all(("Playlist".equals(types[at]) ? "pl:" : "al:") + l.get(at).optString("Id")))) return true;
        return start(p, g, songs, 0, false);
    }

    private static List<JSONObject> genre(MusicApi api, Jf jf, String name) throws Exception {
        return api.list("/Items?userId=" + jf.user() + "&IncludeItemTypes=Audio&Recursive=true&SortBy=Random&Limit=100&Genres=" + java.net.URLEncoder.encode(name, "UTF-8") + jf.musicScope() + MusicApi.TRACKS);
    }

    /** Play key / media resumption: goes on with what was played last (the saved music queue, a station, an episode, a book). */
    static void resume(AudioPlayer p) { ask(p, "Noch nichts gehört.", g -> resume(p, g)); }

    private static boolean resume(AudioPlayer p, int g) throws Exception {
        if (p.current() != null) return start(p, g, p::play);
        String kind = p.jf.prefs.getString("last_kind", "music");
        if ("radio".equals(kind)) {
            List<RadioLogic.Station> l = RadioLogic.parse(p.jf.prefs.getString("last_radio", "[]"));
            return !l.isEmpty() && start(p, g, () -> p.playRadio(l.get(0)));
        }
        if ("podcast".equals(kind)) {
            JSONObject o = new JSONObject(p.jf.prefs.getString("last_pod", "{}"));
            PodcastLogic.Episode e = new PodcastLogic.Episode();
            e.guid = o.optString("g"); e.title = o.optString("t"); e.url = o.optString("u"); e.durMs = o.optLong("d");
            return !e.url.isEmpty() && start(p, g, () -> p.playPodcast(e, o.optString("s"), o.optString("i")));
        }
        if ("book".equals(kind) && !p.jf.prefs.getString("last_id", "").isEmpty()) return playBook(p, g, p.jf.prefs.getString("last_id", ""));
        for (int i = 0; i < 40 && p.current() == null; i++) Thread.sleep(100); // music: the queue file is restored a moment after the player is created
        return p.current() != null && start(p, g, p::play);
    }

    /** Audiobook from its saved place (same rules as the phone's list): files in reading order, resume at the saved file and position. */
    private static boolean playBook(AudioPlayer p, int g, String id) throws Exception {
        MusicApi api = new MusicApi(p.jf);
        JSONObject d = api.detail(id);
        String type = d.optString("Type");
        boolean multi = !(type.equals("AudioBook") || type.equals("Audio"));
        List<AudioPlayer.Track> parts = new ArrayList<>();
        long off = 0;
        if (multi) {
            List<JSONObject> files = api.bookFiles(id);
            for (int i = 0; i < files.size(); i++) {
                AudioPlayer.Track t = AudioPlayer.Track.of(files.get(i));
                t.bookId = id; t.bookIndex = i; t.bookOffsetMs = off; off += t.runMs;
                parts.add(t);
            }
        } else {
            AudioPlayer.Track t = AudioPlayer.Track.of(d);
            t.bookId = id; off = t.runMs;
            parts.add(t);
        }
        if (parts.isEmpty()) return false;
        for (AudioPlayer.Track t : parts) t.bookTotalMs = off;
        AudioLogic.BookPos bp = AudioLogic.BookPos.parse(p.jf.prefs.getString("bk_" + id, null));
        boolean again = bp != null && bp.finished(off);
        AudioPlayer.Track cur = p.current();
        if (!again && cur != null && id.equals(cur.bookId)) return start(p, g, p::play);
        final int idx = bp == null || again ? 0 : Math.max(0, Math.min(bp.idx, parts.size() - 1));
        final long pos = bp == null || again ? 0 : bp.pos;
        return start(p, g, () -> p.playList(parts, idx, false, pos));
    }

    static void play(AudioPlayer p, String mediaId) { ask(p, "Hier ist nichts zum Abspielen.", g -> playId(p, g, mediaId)); }

    /** Starts what a media id stands for; false = nothing there. */
    private static boolean playId(AudioPlayer p, int g, String mediaId) throws Exception {
        MusicApi api = new MusicApi(p.jf);
        if ("last".equals(mediaId)) return resume(p, g);
        if ("dj".equals(mediaId)) return start(p, g, () -> { Dj d = Dj.of(p.jf.ctx, p.jf); if (d.active()) p.play(); else d.start(); });
        if ("dl".equals(mediaId) || "dl:shuf".equals(mediaId)) return start(p, g, trackJson(SearchIndex.Net.downloaded(p.jf.ctx).all), 0, "dl:shuf".equals(mediaId)); // ids of an older version, kept by the car
        AutoIds.P id = AutoIds.parse(mediaId);
        switch (id.kind) {
            case "book": return playBook(p, g, id.list);
            case "mix": return start(p, g, MusicApi.items(new JSONObject(api.pageJson(PhoneAlbum.MIX, "mix:" + PhoneAlbum.MIXES[id.idx][2])).optJSONArray("t")), 0, false);
            case "s": return start(p, g, api.list("/Items?userId=" + p.jf.user() + "&Ids=" + id.list + MusicApi.TRACKS), 0, false);
            case "t": case "all": case "shuf": break;
            default: return start(p, g, tracksOf(api, mediaId), 0, false);
        }
        if ("radio".equals(id.list)) {
            List<RadioLogic.Station> l = Radio.favs(p.jf.ctx);
            return id.idx < l.size() && start(p, g, () -> p.playRadio(l.get(id.idx)));
        }
        if ("pod".equals(AutoIds.listKind(id.list))) {
            PodcastLogic.Feed f = feed(p.jf.ctx, AutoIds.listArg(id.list));
            if (f == null || id.idx >= f.episodes.size()) return false;
            List<AudioPlayer.Track> eps = new ArrayList<>();
            for (PodcastLogic.Episode e : f.episodes) eps.add(AudioPlayer.Track.podcast(e, f.title, f.image));
            return start(p, g, () -> p.playList(eps, id.idx, false));
        }
        return start(p, g, tracksOf(api, id.list), id.idx, "shuf".equals(id.kind));
    }
}
