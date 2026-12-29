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
 * The framework MediaBrowserService has no onSearch (only androidx MediaBrowserServiceCompat has): search is the voice path (onPlayFromSearch)
 * plus the browse node "q:<text>" that lists hits.
 */
public final class AutoService extends MediaBrowserService {
    private static final String ROOT = "root", RECENT = "recent", C_MIX = "c:mix", C_PL = "c:pl", C_AL = "c:al", C_ALZ = "c:alz", C_AR = "c:ar", C_POD = "c:pod";
    private static final String CS_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED", CS_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT",
            CS_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", CS_GROUP = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT";
    /** A browser (Android Auto, the System UI) has connected: the lyric line in the car (AudioPlayer) only runs after this. */
    static volatile boolean carSeen;
    private static final int LIST = 1, GRID = 2;
    private static final int BROWSABLE = MediaBrowser.MediaItem.FLAG_BROWSABLE, PLAYABLE = MediaBrowser.MediaItem.FLAG_PLAYABLE;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private Jf jf;

    @Override public void onCreate() {
        super.onCreate();
        jf = new Jf(this);
        try { setSessionToken(AudioPlayer.get(this, jf).token()); } catch (Exception ignored) {}
        if (jf.connected()) SearchIndex.Net.ensure(jf, false); // ready before the first search in the car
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
        try { if (jf.connected()) search(new MusicApi(jf), q, out); } catch (Exception e) { android.util.Log.w("ffauto", "search: " + e); }
        done.accept(out);
    }));

    private void children(String parent, java.util.function.Consumer<List<MediaBrowser.MediaItem>> result) {
        IO.execute(() -> {
            List<MediaBrowser.MediaItem> out = new ArrayList<>();
            try {
                if (!jf.connected()) { result.accept(out); return; }
                if (RECENT.equals(parent)) { recent(out); result.accept(out); return; }
                boolean on = online(jf); // 2.5 s at most, the answer is kept for 15 s
                if (ROOT.equals(parent)) {
                    if (!on) { // offline: only what is stored on the phone
                        out.add(item("dl", "Heruntergeladen", downloadedCount() + " Lieder", null, PLAYABLE));
                        out.add(item("dl:shuf", "Heruntergeladen, gemischt", null, null, PLAYABLE));
                        result.accept(out);
                        return;
                    }
                    out.add(item("liked", "Lieblingslieder", null, null, BROWSABLE));
                    out.add(item(C_PL, "Playlists", null, null, BROWSABLE, GRID));
                    out.add(item(C_AL, "Alben", "Zuletzt gespielt", null, BROWSABLE, GRID));
                    out.add(item(C_ALZ, "Alle Alben", "A bis Z", null, BROWSABLE, GRID));
                    out.add(item(C_AR, "Künstler", null, null, BROWSABLE, GRID));
                    out.add(item("books", "Hörbücher", null, null, BROWSABLE));
                    out.add(item("radio", "Radio", "Favoriten", null, BROWSABLE));
                    out.add(item(C_POD, "Podcasts", "Abonniert", null, BROWSABLE, GRID));
                    out.add(item(C_MIX, "Mixe", null, null, BROWSABLE));
                    out.add(item("dl", "Heruntergeladen", downloadedCount() + " Lieder", null, PLAYABLE));
                    out.add(item("dl:shuf", "Heruntergeladen, gemischt", null, null, PLAYABLE));
                } else if (!on) { // offline: nothing to fetch, answer at once with the (static) mixes or nothing
                    if (C_MIX.equals(parent)) mixes(out);
                } else if (C_MIX.equals(parent)) {
                    mixes(out);
                } else if (C_PL.equals(parent)) {
                    for (JSONObject o : new MusicApi(jf).playlists(AutoIds.CAP)) out.add(fromJson("pl:", o, AutoLogic.count(o.optInt("ChildCount")), BROWSABLE));
                } else if (C_AL.equals(parent)) {
                    for (JSONObject o : new MusicApi(jf).recentAlbums(40)) out.add(fromJson("al:", o, albumSub(o), BROWSABLE));
                } else if (C_ALZ.equals(parent)) {
                    for (JSONObject o : new MusicApi(jf).list("/Items?userId=" + jf.user() + "&IncludeItemTypes=MusicAlbum&Recursive=true&SortBy=SortName&Limit=" + AutoIds.CAP + jf.musicScope() + MusicApi.ART))
                        out.add(fromJson("al:", o, albumSub(o), BROWSABLE));
                } else if (C_AR.equals(parent)) {
                    for (JSONObject o : new MusicApi(jf).list("/Artists/AlbumArtists?userId=" + jf.user() + "&SortBy=SortName&Limit=" + AutoIds.CAP + jf.musicScope() + MusicApi.ART))
                        out.add(fromJson("ar:", o, null, BROWSABLE, "ar:" + o.optString("Id"), GRID, null));
                } else if (C_POD.equals(parent)) {
                    List<Podcasts.Sub> subs = Podcasts.subs(this);
                    for (int i = 0; i < subs.size(); i++) out.add(item("pod:" + i, subs.get(i).title, subs.get(i).author, ArtProvider.uri(subs.get(i).image), BROWSABLE));
                } else if (parent.startsWith("q:")) {
                    search(new MusicApi(jf), parent.substring(2), out);
                } else {
                    openList(parent, out);
                }
            } catch (Exception ignored) {}
            result.accept(out);
        });
    }

    private static void mixes(List<MediaBrowser.MediaItem> out) {
        for (int i = 0; i < PhoneAlbum.MIXES.length; i++) out.add(item("mix:" + i, PhoneAlbum.MIXES[i][0], PhoneAlbum.MIXES[i][1], null, PLAYABLE));
    }

    /** Children of a list node: "Alle abspielen" / "Zufällig" on top, then the tracks (at most CAP; tapping one plays the whole list from there). */
    private void openList(String list, List<MediaBrowser.MediaItem> out) throws Exception {
        MusicApi api = new MusicApi(jf);
        String kind = AutoIds.listKind(list), arg = AutoIds.listArg(list);
        if ("ar".equals(kind)) { // artist: play all / shuffle, then the albums
            out.add(item(AutoIds.all(list), "Alle abspielen", null, null, PLAYABLE));
            out.add(item(AutoIds.shuf(list), "Zufällig", null, null, PLAYABLE));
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
            out.add(item(AutoIds.all(list), "Alle abspielen", null, null, PLAYABLE));
            out.add(item(AutoIds.shuf(list), "Zufällig", null, null, PLAYABLE));
            List<JSONObject> t = tracksOf(api, list);
            boolean album = "al".equals(kind);
            for (int i = 0; i < t.size() && i < AutoIds.CAP; i++) {
                JSONObject o = t.get(i);
                String ar = AudioPlayer.Track.of(o).artist;
                if (album && ar.equals(o.optString("AlbumArtist"))) ar = null; // the album's own artist is not repeated per track
                out.add(fromJson(null, o, AutoLogic.trackSub(album ? o.optInt("IndexNumber") : 0, ar, o.optLong("RunTimeTicks")), PLAYABLE, AutoIds.track(i, list)));
            }
        }
    }

    private static List<JSONObject> tracksOf(MusicApi api, String list) throws Exception {
        String kind = AutoIds.listKind(list), arg = AutoIds.listArg(list);
        return "pl".equals(kind) ? api.playlistTracks(arg) : "al".equals(kind) ? api.albumTracks(arg) : "ar".equals(kind) ? api.artistTracks(arg)
                : "liked".equals(list) ? api.likedTracks() : new ArrayList<JSONObject>();
    }

    /** Search hits as browse items: playlists, albums, artists (open) and songs (play). */
    /** From the index on the phone (no request at all); the server is only asked while there is none yet or it finds nothing. */
    private void search(MusicApi api, String q, List<MediaBrowser.MediaItem> out) throws Exception {
        SearchIndex.Net.ensure(jf, false);
        SearchIndex ix = SearchIndex.Net.ready() ? SearchIndex.Net.CUR : null;
        String[] sp = AutoIds.spoken(q);
        if (sp[1] != null) { // "X von Y": that song first, then the artist
            List<JSONObject> t = ix == null ? null : hits(ix.titleBy(sp[0], sp[1], 10));
            songs(t == null || t.isEmpty() ? titleBy(api, jf, sp[0], sp[1]) : t, out);
            q = sp[1];
        } else q = sp[0];
        if (q.isEmpty()) return;
        List<JSONObject> pl = null, ar = null, al = null, so = null;
        if (ix != null) {
            pl = hits(ix.search(q, "Playlist", 8));
            ar = hits(ix.search(q, "MusicArtist", 8));
            al = hits(ix.search(q, "MusicAlbum", 10));
            so = hits(ix.search(q, "Audio", 25));
        }
        if (ix == null || pl.isEmpty() && ar.isEmpty() && al.isEmpty() && so.isEmpty()) {
            String enc = java.net.URLEncoder.encode(q, "UTF-8"), u = "/Items?userId=" + jf.user() + "&searchTerm=" + enc + "&Recursive=true&IncludeItemTypes=";
            pl = api.list(u + "Playlist&Limit=8&Fields=ChildCount" + MusicApi.ART);
            ar = api.list("/Artists/AlbumArtists?userId=" + jf.user() + "&searchTerm=" + enc + "&Limit=8" + jf.musicScope() + MusicApi.ART);
            al = api.list(u + "MusicAlbum&Limit=10" + jf.musicScope() + MusicApi.ART);
            so = api.list(u + "Audio&Limit=25" + jf.musicScope() + MusicApi.TRACKS);
        }
        for (JSONObject o : pl) out.add(fromJson("pl:", o, AutoLogic.count(o.optInt("ChildCount")), BROWSABLE, "pl:" + o.optString("Id"), 0, "Playlists"));
        for (JSONObject o : ar) out.add(fromJson("ar:", o, null, BROWSABLE, "ar:" + o.optString("Id"), GRID, "Künstler"));
        for (JSONObject o : al) out.add(fromJson("al:", o, albumSub(o), BROWSABLE, "al:" + o.optString("Id"), 0, "Alben"));
        songs(so, out);
    }

    private void songs(List<JSONObject> l, List<MediaBrowser.MediaItem> out) {
        for (JSONObject o : l)
            out.add(fromJson("s:", o, AutoLogic.trackSub(0, AudioPlayer.Track.of(o).artist, o.optLong("RunTimeTicks")), PLAYABLE, "s:" + o.optString("Id"), 0, "Lieder"));
    }

    private static List<JSONObject> hits(List<SearchIndex.E> es) throws Exception {
        List<JSONObject> l = new ArrayList<>();
        for (SearchIndex.E e : es) l.add(new JSONObject(e.json));
        return l;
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

    /** Downloaded songs as tracks (optionally the fuzzy hits of a query, else all), shuffled when asked. */
    private static List<AudioPlayer.Track> downloaded(android.content.Context c, String q, boolean shuffle) {
        SearchIndex ix = SearchIndex.Net.downloaded(c);
        List<SearchIndex.E> es = q == null || q.isEmpty() ? new ArrayList<>(ix.all) : ix.search(q, "Audio", 50);
        List<AudioPlayer.Track> out = new ArrayList<>();
        for (SearchIndex.E e : es) try { out.add(AudioPlayer.Track.of(new JSONObject(e.json))); } catch (Exception ignored) {}
        if (shuffle) java.util.Collections.shuffle(out);
        return out;
    }

    /** Cover as content URI (ArtProvider): never the Jellyfin token, never the server address. Null when the item has no picture. */
    private static String art(JSONObject o) {
        try {
            org.json.JSONObject tags = o.optJSONObject("ImageTags");
            if (!(tags != null && tags.length() > 0) && !o.has("AlbumPrimaryImageTag")) return null;
            Jf.Pic p = Jf.poster(Jf.item(o), 256);
            return p == null ? null : ArtProvider.uri(p.url);
        } catch (Exception e) { return null; }
    }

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
            if (hint != 0) { ex.putInt(CS_BROWSABLE, hint); ex.putInt(CS_PLAYABLE, LIST); } // grid of collections, but "Alle abspielen" and tracks stay a list
            if (group != null) ex.putString(CS_GROUP, group);
            b.setExtras(ex);
        }
        return new MediaBrowser.MediaItem(b.build(), flag);
    }

    /** Spoken text, else the structured fields of the Assistant request. */
    static String voiceQuery(String query, Bundle ex) {
        if (ex == null) return query;
        return AutoIds.voice(query, ex.getString("android.intent.extra.title"), ex.getString("android.intent.extra.playlist"),
                ex.getString("android.intent.extra.album"), ex.getString("android.intent.extra.artist"));
    }

    /** Songs whose title matches and whose artist contains `artist` (Jellyfin's search only knows the title). */
    private static List<JSONObject> titleBy(MusicApi api, Jf jf, String title, String artist) throws Exception {
        String a = artist.toLowerCase(java.util.Locale.ROOT);
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject o : api.list("/Items?userId=" + jf.user() + "&searchTerm=" + java.net.URLEncoder.encode(title, "UTF-8")
                + "&IncludeItemTypes=Audio&Recursive=true&Limit=40" + MusicApi.TRACKS)) {
            AudioPlayer.Track tr = AudioPlayer.Track.of(o);
            if (tr.artist != null && tr.artist.toLowerCase(java.util.Locale.ROOT).contains(a)) out.add(o);
        }
        return out;
    }

    /** Voice search ("Hey Google, spiel X auf Fire Free" / the Auto microphone): playlist, artist (shuffled), album, else matching songs.
     *  An empty query plays the random mix. */
    static void playSearch(AudioPlayer p, String query) {
        IO.execute(() -> {
            try {
                MusicApi api = new MusicApi(p.jf);
                String[] sp = AutoIds.spoken(query);
                String q = sp[0];
                List<JSONObject> t = null;
                boolean shuffle = false;
                if (sp[1] != null && online(p.jf)) { // "X von Y": that song, else the artist shuffled
                    t = titleBy(api, p.jf, sp[0], sp[1]);
                    if (t.isEmpty()) { t = null; q = sp[1]; }
                }
                if (!online(p.jf)) { // offline: the downloaded songs (fuzzy on title/artist/album; nothing said = all, shuffled)
                    List<AudioPlayer.Track> dl = downloaded(p.jf.ctx, q, q.isEmpty());
                    if (!dl.isEmpty()) new Handler(Looper.getMainLooper()).post(() -> p.playList(dl, 0, false));
                    return;
                }
                if (t == null) {
                SearchIndex.Net.ensure(p.jf, false);
                SearchIndex six = SearchIndex.Net.CUR;
                List<SearchIndex.E> top = six == null || q.isEmpty() ? new ArrayList<>() : six.search(q, null, 1);
                if (!top.isEmpty()) {
                    SearchIndex.E h = top.get(0);
                    if ("Audio".equals(h.type)) t = api.list("/Items?userId=" + p.jf.user() + "&Ids=" + h.id + MusicApi.TRACKS);
                    else if ("MusicArtist".equals(h.type)) { t = api.artistTracks(h.id); shuffle = true; }
                    else t = MusicApi.items(new JSONObject(api.pageJson("Playlist".equals(h.type) ? PhoneAlbum.PLAYLIST : PhoneAlbum.ALBUM, h.id)).optJSONArray("t"));
                }
                if (t != null && !t.isEmpty()) { /* index hit */ }
                else if (q.isEmpty()) t = MusicApi.items(new JSONObject(api.pageJson(PhoneAlbum.MIX, "mix:" + PhoneAlbum.MIXES[3][2])).optJSONArray("t"));
                else {
                    t = null;
                    String enc = java.net.URLEncoder.encode(q, "UTF-8"), u = "userId=" + p.jf.user();
                    List<JSONObject> hits = new ArrayList<>(api.list("/Items?" + u + "&searchTerm=" + enc + "&IncludeItemTypes=Playlist,MusicAlbum&Recursive=true&Limit=10"));
                    hits.addAll(api.list("/Artists/AlbumArtists?" + u + "&searchTerm=" + enc + "&Limit=5" + p.jf.musicScope()));
                    String[] names = new String[hits.size()], types = new String[hits.size()];
                    for (int i = 0; i < hits.size(); i++) { names[i] = hits.get(i).optString("Name"); types[i] = hits.get(i).optString("Type"); }
                    int b = AudioLogic.bestHit(names, types, q);
                    if (b >= 0) {
                        String id = hits.get(b).optString("Id"), ty = types[b];
                        if ("MusicArtist".equals(ty)) { t = api.artistTracks(id); shuffle = true; }
                        else t = MusicApi.items(new JSONObject(api.pageJson("Playlist".equals(ty) ? PhoneAlbum.PLAYLIST : PhoneAlbum.ALBUM, id)).optJSONArray("t"));
                    }
                    if (t == null || t.isEmpty()) t = api.list("/Items?" + u + "&searchTerm=" + enc + "&IncludeItemTypes=Audio&Recursive=true&Limit=50" + MusicApi.TRACKS);
                }
                }
                if (t == null || t.isEmpty()) return;
                List<AudioPlayer.Track> tracks = new ArrayList<>();
                for (JSONObject o : t) tracks.add(AudioPlayer.Track.of(o));
                final boolean sh = shuffle;
                new Handler(Looper.getMainLooper()).post(() -> p.playList(tracks, 0, sh));
            } catch (Exception ignored) {}
        });
    }

    private static void post(Runnable r) { new Handler(Looper.getMainLooper()).post(r); }

    /** Play key / media resumption: goes on with what was played last (the saved music queue, a station, an episode, a book). */
    static void resume(AudioPlayer p) {
        IO.execute(() -> {
            try {
                if (p.current() != null) { post(p::play); return; }
                String kind = p.jf.prefs.getString("last_kind", "music");
                if ("radio".equals(kind)) {
                    List<RadioLogic.Station> l = RadioLogic.parse(p.jf.prefs.getString("last_radio", "[]"));
                    if (!l.isEmpty()) post(() -> p.playRadio(l.get(0)));
                } else if ("podcast".equals(kind)) {
                    JSONObject o = new JSONObject(p.jf.prefs.getString("last_pod", "{}"));
                    PodcastLogic.Episode e = new PodcastLogic.Episode();
                    e.guid = o.optString("g"); e.title = o.optString("t"); e.url = o.optString("u"); e.durMs = o.optLong("d");
                    if (!e.url.isEmpty()) post(() -> p.playPodcast(e, o.optString("s"), o.optString("i")));
                } else if ("book".equals(kind) && !p.jf.prefs.getString("last_id", "").isEmpty()) {
                    playBook(p, p.jf.prefs.getString("last_id", ""));
                } else { // music: the queue file is restored a moment after the player is created
                    for (int i = 0; i < 40 && p.current() == null; i++) Thread.sleep(100);
                    if (p.current() != null) post(p::play);
                }
            } catch (Exception ignored) {}
        });
    }

    /** Audiobook from its saved place (same rules as the phone's list): files in reading order, resume at the saved file and position. */
    private static void playBook(AudioPlayer p, String id) throws Exception {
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
        if (parts.isEmpty()) return;
        for (AudioPlayer.Track t : parts) t.bookTotalMs = off;
        AudioLogic.BookPos bp = AudioLogic.BookPos.parse(p.jf.prefs.getString("bk_" + id, null));
        boolean again = bp != null && bp.finished(off);
        AudioPlayer.Track cur = p.current();
        if (!again && cur != null && id.equals(cur.bookId)) { post(p::play); return; }
        final int idx = bp == null || again ? 0 : Math.max(0, Math.min(bp.idx, parts.size() - 1));
        final long pos = bp == null || again ? 0 : bp.pos;
        post(() -> p.playList(parts, idx, false, pos));
    }

    static void play(AudioPlayer p, String mediaId) {
        IO.execute(() -> {
            try {
                MusicApi api = new MusicApi(p.jf);
                if ("last".equals(mediaId)) { resume(p); return; }
                if (mediaId.startsWith("dl")) {
                    List<AudioPlayer.Track> dl = downloaded(p.jf.ctx, null, "dl:shuf".equals(mediaId));
                    if (!dl.isEmpty()) post(() -> p.playList(dl, 0, false));
                    return;
                }
                AutoIds.P id = AutoIds.parse(mediaId);
                if (id.kind.equals("book")) { playBook(p, id.list); return; }
                int start = 0;
                boolean shuffle = false;
                List<JSONObject> t;
                if (id.kind.equals("mix")) t = MusicApi.items(new JSONObject(api.pageJson(PhoneAlbum.MIX, "mix:" + PhoneAlbum.MIXES[id.idx][2])).optJSONArray("t"));
                else if (id.kind.equals("s")) t = api.list("/Items?userId=" + p.jf.user() + "&Ids=" + id.list + MusicApi.TRACKS);
                else if (id.kind.equals("t") && AutoIds.listKind(id.list).equals("radio")) {
                    List<RadioLogic.Station> l = Radio.favs(p.jf.ctx);
                    if (id.idx < l.size()) post(() -> p.playRadio(l.get(id.idx)));
                    return;
                } else if (id.kind.equals("t") && AutoIds.listKind(id.list).equals("pod")) {
                    PodcastLogic.Feed f = feed(p.jf.ctx, AutoIds.listArg(id.list));
                    if (f == null || id.idx >= f.episodes.size()) return;
                    List<AudioPlayer.Track> eps = new ArrayList<>();
                    for (PodcastLogic.Episode e : f.episodes) eps.add(AudioPlayer.Track.podcast(e, f.title, f.image));
                    post(() -> p.playList(eps, id.idx, false));
                    return;
                } else if (id.kind.equals("t") || id.kind.equals("all") || id.kind.equals("shuf")) {
                    t = tracksOf(api, id.list);
                    start = id.kind.equals("t") ? id.idx : 0;
                    shuffle = id.kind.equals("shuf");
                } else t = tracksOf(api, mediaId);
                if (t == null || t.isEmpty()) return;
                List<AudioPlayer.Track> tracks = new ArrayList<>();
                for (JSONObject o : t) tracks.add(AudioPlayer.Track.of(o));
                final int st = start;
                final boolean sh = shuffle;
                post(() -> p.playList(tracks, st, sh));
            } catch (Exception ignored) {}
        });
    }

}
