package de.firefree.player;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/** Jellyfin queries of the music and audiobook screens. Every method blocks: call them off the main thread. */
final class MusicApi {
    static final String ART = "&EnableImageTypes=Primary&ImageTypeLimit=1";
    /** Lists of any length. Without MediaSources: those cost the server about 17 ms per song (856 songs: 17 s instead of 3), past our timeout. */
    static final String TRACKS = "&Fields=Genres" + ART;
    /** A few songs with codec, bit rate and size: an album, the songs already chosen. */
    static final String DETAILS = "&Fields=MediaSources,Genres" + ART;

    final Jf jf;

    /** Playlist changes one after the other, also when the page closes meanwhile: every move counts from the order before it. */
    static final java.util.concurrent.ExecutorService EDITS = java.util.concurrent.Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-playlist"); t.setDaemon(true); return t; });

    MusicApi(Jf jf) { this.jf = jf; }

    private String u() { return "userId=" + jf.user(); }

    /** Items of a query as JSON objects (also for {"Items":[..]} answers). */
    List<JSONObject> list(String path) throws Exception {
        String s = jf.http("GET", path, null);
        JSONArray a = s.trim().startsWith("[") ? new JSONArray(s) : new JSONObject(s).optJSONArray("Items");
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
        return out;
    }

    static List<JSONObject> parse(String json) {
        List<JSONObject> out = new ArrayList<>();
        try {
            JSONArray a = new JSONObject(json).optJSONArray("Items");
            for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
        } catch (Exception ignored) {}
        return out;
    }

    // ---- cache: one document per album / artist / playlist page, shared by PhoneAlbum and the prebuffering in PhoneMusic
    DataCache dc() { return DataCache.of(jf.ctx.getFilesDir()); }

    /** Cache key of a request type for the signed-in user. */
    String key(String type, String arg) { return DataCache.key(jf.user(), type, arg); }

    /** Cache key of a page (kind = PhoneAlbum.ALBUM / ARTIST / PLAYLIST). */
    String pageKey(int kind, String id) { return key("page" + kind, id); }

    /** Page document {"t":[tracks],"a":[albums of an artist]}: what PhoneAlbum shows, fetched as one unit. */
    String pageJson(int kind, String id) throws Exception {
        List<JSONObject> t = kind == PhoneAlbum.ALBUM ? albumTracks(id) : kind == PhoneAlbum.PLAYLIST ? playlistTracks(id)
                : kind == PhoneAlbum.LIKED ? likedTracks()
                : kind == PhoneAlbum.MIX && id.startsWith("mix:@") ? Taste.mix(this, jf, id.substring(5))
                : kind == PhoneAlbum.MIX ? Taste.once(list("/Items?" + u() + "&IncludeItemTypes=Audio&Recursive=true" + (id.startsWith("mix:") ? id.substring(4) : "") + TRACKS)) // id = "mix:" + query
                : artistTracks(id);
        if (kind == PhoneAlbum.MIX && id.contains("SortBy=Random")) // often skipped songs to the end, none is dropped
            java.util.Collections.sort(t, java.util.Comparator.comparingInt(o -> Taste.holdBack(jf, o.optString("Id")) ? 1 : 0));
        List<JSONObject> al = kind == PhoneAlbum.ARTIST ? artistAlbums(id) : new ArrayList<JSONObject>();
        return new JSONObject().put("t", new JSONArray(t)).put("a", new JSONArray(al)).toString();
    }

    static List<JSONObject> items(JSONArray a) {
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
        return out;
    }

    // ---- albums, artists, playlists
    static final int PAGE = 200;
    /** Lean list answers: Id, Name, AlbumArtist, year and image tags come with every item anyway; no user data, no extra fields. */
    private static final String LEAN = "&EnableUserData=false" + ART;

    /** All albums by name, fetched in pages of 200 and joined into one {"Items":[..]} document (the caller caches that raw JSON). */
    String allAlbumsJson() throws Exception {
        return pages("/Items?" + u() + "&IncludeItemTypes=MusicAlbum&Recursive=true&SortBy=SortName&Fields=DateCreated" + jf.musicScope() + LEAN);
    }

    /** One page of the "Lieder" list: {"Items":[..],"TotalRecordCount":n}. Without albumsOnly the playlist libraries count too. */
    JSONObject songs(String query, boolean albumsOnly, int start, int limit) throws Exception {
        return new JSONObject(jf.http("GET", "/Items?" + u() + "&IncludeItemTypes=Audio&Recursive=true" + TRACKS + query
                + (albumsOnly ? jf.musicScope() : "") + "&StartIndex=" + start + "&Limit=" + limit, null));
    }

    List<JSONObject> genres() throws Exception { return list("/MusicGenres?" + u() + "&SortBy=SortName"); }

    /** Item ids of everything in a playlist. */
    List<String> playlistIds(String id) throws Exception {
        List<String> ids = new ArrayList<>();
        for (JSONObject o : list("/Playlists/" + id + "/Items?" + u() + "&EnableImages=false&EnableUserData=false")) ids.add(o.optString("Id"));
        return ids;
    }

    String allArtistsJson() throws Exception { return artistsJson(jf.musicScope()); }

    /** scope "": also the artists whose songs only live in a playlist store. */
    String artistsJson(String scope) throws Exception {
        return pages("/Artists/AlbumArtists?" + u() + "&SortBy=SortName" + scope + LEAN);
    }

    /** StartIndex/Limit loop: no single huge answer, the server never builds the whole library in one request. */
    private String pages(String path) throws Exception {
        JSONArray all = new JSONArray();
        int total = Integer.MAX_VALUE;
        for (int start = 0; start < total; start += PAGE) {
            JSONObject o = new JSONObject(jf.http("GET", path + "&StartIndex=" + start + "&Limit=" + PAGE, null));
            JSONArray a = o.optJSONArray("Items");
            if (a == null || a.length() == 0) break;
            for (int i = 0; i < a.length(); i++) all.put(a.get(i));
            total = o.optInt("TotalRecordCount", all.length());
            if (a.length() < PAGE) break;
        }
        return new JSONObject().put("Items", all).toString();
    }

    /** Albums of the most recently played tracks (newest first), with child count and running time. */
    List<JSONObject> recentAlbums(int limit) throws Exception {
        List<JSONObject> tracks = list("/Items?" + u() + "&IncludeItemTypes=Audio&Recursive=true&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Descending&Limit=80&EnableImages=false" + jf.musicScope());
        List<String> ids = new ArrayList<>();
        for (JSONObject t : tracks) {
            String a = t.optString("AlbumId");
            if (!a.isEmpty() && !ids.contains(a) && ids.size() < limit) ids.add(a);
        }
        return albumsById(ids);
    }

    /** Albums whose tracks were played in the last 7 days, most distinct tracks first (Jellyfin has no weekly chart of its own). */
    List<JSONObject> topAlbums(int limit) throws Exception {
        List<JSONObject> tracks = list("/Items?" + u() + "&IncludeItemTypes=Audio&Recursive=true&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Descending&Limit=400&EnableImages=false" + jf.musicScope());
        long since = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
        Map<String, Integer> n = new LinkedHashMap<>();
        for (JSONObject t : tracks) {
            JSONObject ud = t.optJSONObject("UserData");
            long when = ud == null ? 0 : date(ud.optString("LastPlayedDate"));
            String a = t.optString("AlbumId");
            if (when < since || a.isEmpty()) continue;
            Integer c = n.get(a);
            n.put(a, c == null ? 1 : c + 1);
        }
        List<String> ids = new ArrayList<>(n.keySet());
        java.util.Collections.sort(ids, (x, y) -> n.get(y) - n.get(x)); // stable: ties keep the newest first
        if (ids.size() > limit) ids = ids.subList(0, limit);
        List<JSONObject> got = albumsById(ids);
        return got;
    }

    private List<JSONObject> albumsById(List<String> ids) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        if (ids.isEmpty()) return out;
        List<JSONObject> got = list("/Items?" + u() + "&Ids=" + android.text.TextUtils.join(",", ids) + "&Fields=ChildCount" + ART);
        for (String id : ids) for (JSONObject o : got) if (o.optString("Id").equals(id)) out.add(o);
        return out;
    }

    static long date(String iso) {
        try {
            if (iso == null || iso.length() < 19) return 0;
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = f.parse(iso.substring(0, 19));
            return d == null ? 0 : d.getTime();
        } catch (Exception e) { return 0; }
    }

    List<JSONObject> playlists(int limit) throws Exception {
        return list("/Items?" + u() + "&IncludeItemTypes=Playlist&Recursive=true&MediaTypes=Audio&SortBy=SortName&Limit=" + limit + "&Fields=ChildCount,DateCreated" + ART);
    }

    /** First tracks of a playlist: the 2x2 cover mosaic and the "A, B und mehr" line come from them. */
    List<JSONObject> playlistHead(String id) throws Exception {
        return list("/Playlists/" + id + "/Items?" + u() + "&Limit=12&EnableImages=false");
    }

    // ---- tracks
    List<JSONObject> albumTracks(String albumId) throws Exception {
        return list("/Items?" + u() + "&ParentId=" + albumId + "&IncludeItemTypes=Audio&SortBy=ParentIndexNumber,IndexNumber,SortName" + DETAILS);
    }

    /** Spotify's "Liked Songs": the favourite tracks, newest first. */
    List<JSONObject> likedTracks() throws Exception {
        return list("/Items?" + u() + "&IncludeItemTypes=Audio&Recursive=true&Filters=IsFavorite&SortBy=DateCreated&SortOrder=Descending" + TRACKS /* no musicScope: a heart counts in every music library, also the playlist stores */);
    }

    /** New audio playlist of this user with the given tracks (may be empty); returns its id. */
    String createPlaylist(String name, List<String> ids) throws Exception {
        JSONObject b = new JSONObject().put("Name", name).put("UserId", jf.user()).put("MediaType", "Audio").put("Ids", new JSONArray(ids));
        return new JSONObject(jf.http("POST", "/Playlists", b.toString())).optString("Id");
    }

    /** Appends tracks to a playlist. */
    void addToPlaylist(String playlistId, List<String> ids) throws Exception {
        for (int i = 0; i < ids.size(); i += 100) // the URL stays short (Kestrel caps the request line at about 8 KB)
            jf.http("POST", "/Playlists/" + playlistId + "/Items?ids=" + String.join(",", ids.subList(i, Math.min(ids.size(), i + 100))) + "&" + u(), "");
    }

    /** Puts one entry of a playlist (its PlaylistItemId, not the song id: a song can be in twice) at position `to`. */
    void movePlaylistEntry(String playlistId, String entry, int to) throws Exception {
        jf.http("POST", "/Playlists/" + playlistId + "/Items/" + java.net.URLEncoder.encode(entry, "UTF-8") + "/Move/" + to, "");
    }

    List<JSONObject> playlistTracks(String id) throws Exception {
        return list("/Playlists/" + id + "/Items?" + u() + TRACKS);
    }

    List<JSONObject> artistAlbums(String artistId) throws Exception {
        return list("/Items?" + u() + "&AlbumArtistIds=" + artistId + "&IncludeItemTypes=MusicAlbum&Recursive=true" + jf.musicScope() + "&SortBy=ProductionYear,SortName&SortOrder=Descending,Ascending&Fields=ChildCount" + ART);
    }

    /** The albums of others an artist can be heard on, from the artist's songs: the server's own answer to that has gaps. */
    static List<JSONObject> guestAlbums(String artist, List<JSONObject> songs, List<JSONObject> own) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JSONObject o : own) seen.add(o.optString("Id"));
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject t : songs) {
            String id = t.optString("AlbumId"), pic = t.optString("AlbumPrimaryImageTag");
            if (id.isEmpty() || artist.equalsIgnoreCase(t.optString("AlbumArtist")) || !seen.add(id)) continue; // own ones missing from `own` come from a playlist store
            try {
                JSONObject al = new JSONObject().put("Id", id).put("Type", "MusicAlbum").put("Name", t.optString("Album")).put("AlbumArtist", t.optString("AlbumArtist"));
                if (!pic.isEmpty()) al.put("ImageTags", new JSONObject().put("Primary", pic));
                out.add(al);
            } catch (org.json.JSONException ignored) {} // only thrown for a null key
        }
        return out;
    }

    /** All tracks of an artist, page by page (no cut at a fixed count). */
    List<JSONObject> artistTracks(String artistId) throws Exception {
        return parse(pages("/Items?" + u() + "&ArtistIds=" + artistId + "&IncludeItemTypes=Audio&Recursive=true&SortBy=Album,ParentIndexNumber,IndexNumber,SortName" + TRACKS));
    }

    /** One item with all fields (MediaSources, MediaStreams, Chapters). */
    JSONObject detail(String id) throws Exception {
        return new JSONObject(jf.http("GET", "/Items/" + id + "?" + u(), null));
    }

    // ---- audiobooks
    /**
     * Audiobooks: items of type AudioBook anywhere, plus the top level of every library whose name contains "hörbuch" or "audiobook".
     * A folder-like entry (album, folder) is a book made of files; an AudioBook or Audio item is a one-file book.
     * The list is lean (no chapters, no media sources: those come with detail() / bookFiles() when a book is opened). Errors are thrown,
     * so the caller never caches a half list.
     */
    List<JSONObject> books() throws Exception {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        String f = "&Fields=ChildCount,Genres,DateCreated" + ART;
        for (JSONObject o : list("/Items?" + u() + "&IncludeItemTypes=AudioBook&Recursive=true&SortBy=SortName" + f)) out.put(o.optString("Id"), o);
        for (JSONObject v : list("/UserViews?" + u())) {
            String n = v.optString("Name", "").toLowerCase(Locale.ROOT);
            if (!(n.contains("hörbuch") || n.contains("hoerbuch") || n.contains("audiobook") || n.contains("hörspiel"))) continue;
            for (JSONObject o : list("/Items?" + u() + "&ParentId=" + v.optString("Id") + "&SortBy=SortName" + f)) {
                String t = o.optString("Type");
                if (t.equals("Audio") || t.equals("AudioBook") || t.equals("MusicAlbum") || t.equals("Folder") || t.equals("Book") || t.equals("CollectionFolder"))
                    out.putIfAbsent(o.optString("Id"), o);
            }
        }
        return new ArrayList<>(out.values());
    }

    /** Files of a folder-like book, in reading order. */
    List<JSONObject> bookFiles(String bookId) throws Exception {
        return list("/Items?" + u() + "&ParentId=" + bookId + "&Recursive=true&IncludeItemTypes=Audio,AudioBook&SortBy=ParentIndexNumber,IndexNumber,SortName&Fields=MediaSources,Chapters" + ART);
    }
}
