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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Android Auto / media browsers: browse tree over the existing MediaSession of AudioPlayer.
 * Media ids: "mix:<i>", "pl:<id>", "al:<id>", "liked"; every collection is playable as a whole.
 */
public final class AutoService extends MediaBrowserService {
    private static final String ROOT = "root", C_MIX = "c:mix", C_PL = "c:pl", C_AL = "c:al";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private Jf jf;

    @Override public void onCreate() {
        super.onCreate();
        jf = new Jf(this);
        try { setSessionToken(AudioPlayer.get(this, jf).token()); } catch (Exception ignored) {}
    }

    /** Only the system, ourselves, Android Auto and Google's Assistant may browse the library and start playback. */
    @Override public BrowserRoot onGetRoot(String pkg, int uid, Bundle hints) {
        return trusted(pkg, uid) ? new BrowserRoot(ROOT, null) : null;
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
        IO.execute(() -> {
            List<MediaBrowser.MediaItem> out = new ArrayList<>();
            try {
                if (!jf.connected()) { result.sendResult(out); return; }
                MusicApi api = new MusicApi(jf);
                boolean on = online(jf); // 2.5 s at most, the answer is kept for 15 s
                if (ROOT.equals(parent)) {
                    if (!on) { // offline: only what is stored on the phone
                        out.add(item("dl", "Heruntergeladen", downloadedCount() + " Songs", null, MediaBrowser.MediaItem.FLAG_PLAYABLE));
                        out.add(item("dl:shuf", "Heruntergeladen, gemischt", null, null, MediaBrowser.MediaItem.FLAG_PLAYABLE));
                        result.sendResult(out);
                        return;
                    }
                    out.add(item(C_MIX, "Mixe", null, null, MediaBrowser.MediaItem.FLAG_BROWSABLE));
                    out.add(item(C_PL, "Playlists", null, null, MediaBrowser.MediaItem.FLAG_BROWSABLE));
                    out.add(item(C_AL, "Alben", "Zuletzt gespielt", null, MediaBrowser.MediaItem.FLAG_BROWSABLE));
                    out.add(item("liked", "Lieblingssongs", null, null, MediaBrowser.MediaItem.FLAG_PLAYABLE));
                    out.add(item("dl", "Heruntergeladen", downloadedCount() + " Songs", null, MediaBrowser.MediaItem.FLAG_PLAYABLE));
                    out.add(item("dl:shuf", "Heruntergeladen, gemischt", null, null, MediaBrowser.MediaItem.FLAG_PLAYABLE));
                } else if (!on) { // offline: nothing to fetch, answer at once with the (static) mixes or nothing
                    if (C_MIX.equals(parent)) for (int i = 0; i < PhoneAlbum.MIXES.length; i++) out.add(item("mix:" + i, PhoneAlbum.MIXES[i][0], PhoneAlbum.MIXES[i][1], null, MediaBrowser.MediaItem.FLAG_PLAYABLE));
                } else if (C_MIX.equals(parent)) {
                    for (int i = 0; i < PhoneAlbum.MIXES.length; i++)
                        out.add(item("mix:" + i, PhoneAlbum.MIXES[i][0], PhoneAlbum.MIXES[i][1], null, MediaBrowser.MediaItem.FLAG_PLAYABLE));
                } else if (C_PL.equals(parent)) {
                    for (JSONObject o : api.playlists(100)) out.add(fromJson("pl:", o, null));
                } else if (C_AL.equals(parent)) {
                    for (JSONObject o : api.recentAlbums(40)) out.add(fromJson("al:", o, o.optString("AlbumArtist")));
                }
            } catch (Exception ignored) {}
            result.sendResult(out);
        });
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

    private static MediaBrowser.MediaItem fromJson(String prefix, JSONObject o, String sub) {
        String icon = null;
        try { Jf.Pic p = Jf.poster(Jf.item(o), 256); if (p != null && o.has("ImageTags")) icon = p.url; } catch (Exception ignored) {} // plain image URL, never a token
        return item(prefix + o.optString("Id"), o.optString("Name"), sub, icon, MediaBrowser.MediaItem.FLAG_PLAYABLE);
    }

    private static MediaBrowser.MediaItem item(String id, String title, String sub, String icon, int flag) {
        MediaDescription.Builder b = new MediaDescription.Builder().setMediaId(id).setTitle(title);
        if (sub != null && !sub.isEmpty()) b.setSubtitle(sub);
        if (icon != null) b.setIconUri(Uri.parse(icon));
        return new MediaBrowser.MediaItem(b.build(), flag);
    }

    /** Called from the session callback (onPlayFromMediaId): fetch the collection off the main thread, then start it. */
    /** Voice search ("Hey Google, spiel X auf Fire Free" / the Auto microphone): playlist, artist (shuffled), album, else matching songs.
     *  An empty query plays the random mix. */
    static void playSearch(AudioPlayer p, String query) {
        IO.execute(() -> {
            try {
                MusicApi api = new MusicApi(p.jf);
                String q = query == null ? "" : query.trim();
                List<JSONObject> t = null;
                boolean shuffle = false;
                if (!online(p.jf)) { // offline: the downloaded songs (fuzzy on title/artist/album; nothing said = all, shuffled)
                    List<AudioPlayer.Track> dl = downloaded(p.jf.ctx, q, q.isEmpty());
                    if (!dl.isEmpty()) new Handler(Looper.getMainLooper()).post(() -> p.playList(dl, 0, false));
                    return;
                }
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
                if (t == null || t.isEmpty()) return;
                List<AudioPlayer.Track> tracks = new ArrayList<>();
                for (JSONObject o : t) tracks.add(AudioPlayer.Track.of(o));
                final boolean sh = shuffle;
                new Handler(Looper.getMainLooper()).post(() -> p.playList(tracks, 0, sh));
            } catch (Exception ignored) {}
        });
    }

    static void play(AudioPlayer p, String mediaId) {
        IO.execute(() -> {
            try {
                MusicApi api = new MusicApi(p.jf);
                int kind; String id;
                if (mediaId.startsWith("dl")) {
                    List<AudioPlayer.Track> dl = downloaded(p.jf.ctx, null, "dl:shuf".equals(mediaId));
                    if (!dl.isEmpty()) new Handler(Looper.getMainLooper()).post(() -> p.playList(dl, 0, false));
                    return;
                }
                if (mediaId.startsWith("mix:")) { kind = PhoneAlbum.MIX; id = "mix:" + PhoneAlbum.MIXES[Integer.parseInt(mediaId.substring(4))][2]; }
                else if (mediaId.startsWith("pl:")) { kind = PhoneAlbum.PLAYLIST; id = mediaId.substring(3); }
                else if (mediaId.startsWith("al:")) { kind = PhoneAlbum.ALBUM; id = mediaId.substring(3); }
                else if ("liked".equals(mediaId)) { kind = PhoneAlbum.LIKED; id = "liked"; }
                else return;
                List<JSONObject> t = MusicApi.items(new JSONObject(api.pageJson(kind, id)).optJSONArray("t"));
                List<AudioPlayer.Track> tracks = new ArrayList<>();
                for (JSONObject o : t) tracks.add(AudioPlayer.Track.of(o));
                new Handler(Looper.getMainLooper()).post(() -> p.playList(tracks, 0, false));
            } catch (Exception ignored) {}
        });
    }
}
