package de.firefree.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Minimal Jellyfin client (API of server 10.9+/12.x). All network calls block: call them off the main thread. */
final class Jf {
    static final String FIELDS = "&Fields=Overview,Genres,RemoteTrailers,LocalTrailerCount,OfficialRating&EnableImageTypes=Primary,Backdrop,Thumb,Logo&ImageTypeLimit=1";

    final Context ctx;
    final SharedPreferences prefs;
    final String deviceId;

    Jf(Context c) {
        ctx = c.getApplicationContext();
        prefs = ctx.getSharedPreferences("jf", Context.MODE_PRIVATE);
        base = prefs.getString("server", Local.DEFAULT_SERVER);
        RatingFilter.max = prefs.getInt(RatingFilter.PREF, RatingFilter.ALL); // child mode holds from the first parse, not only after a home screen ran init()
        deviceId = "firefree-" + Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
        Sync.watch(this);
    }

    /** Server address: typed in "Jellyfin verbinden", else the optional build-time default (player\app\jellyfin.local). */
    static volatile String base = Local.DEFAULT_SERVER; // image URLs are built in static helpers
    String server() { return base; }
    static String normalize(String url) { return ServerProbe.normalize(url); }
    static String probe(String candidate) throws Exception { return ServerProbe.probe(candidate); }

    /** Counts address changes: a Quick Connect that was started on another server must not write its token (quickConnectDone). */
    private static int serverGen;
    private static final Object SERVER_LOCK = new Object();

    /** Takes over a probed address. A different server never inherits the old one's token, user or cached rows. Returns the server generation. */
    int adoptServer(String url) {
        synchronized (SERVER_LOCK) {
            String u = normalize(url);
            if (!u.equalsIgnoreCase(base)) {
                serverGen++;
                prefs.edit().remove("token").remove("user").remove("sid").remove("first401").apply();
                forgetAccountData();
            }
            base = u;
            prefs.edit().putString("server", u).apply();
            return serverGen;
        }
    }

    boolean connected() { return prefs.getString("token", null) != null; }
    String user() { return prefs.getString("user", ""); }
    /** Display name of the signed-in user (kept at login), or "". */
    String userName() { return prefs.getString("userName", ""); }
    /** Signs out: only the session goes. Audiobook positions (bk_*) and settings stay, they belong to the device. */
    void logout() { synchronized (SERVER_LOCK) { serverGen++; dropSession(); base = Local.DEFAULT_SERVER; } }

    private void dropSession() {
        prefs.edit().remove("token").remove("user").remove("userName").remove("sid").remove("first401").apply();
        forgetAccountData();
    }

    /** Account or server change: the old account's start rows, saved queue and music-video list must not show for the next one. */
    private volatile String musicScope;

    /** "&ParentId=<music library>" when the only other music libraries are playlist stores (e.g. "Playlist-Songs"):
     *  their albums then show only through the playlists, not under Alben/Künstler/Zuletzt gehört. "" = no filter. */
    String musicScope() {
        String s = musicScope;
        if (s != null) return s;
        try {
            JSONArray v = new JSONObject(http("GET", "/UserViews?userId=" + user(), null)).optJSONArray("Items");
            List<String> keep = new ArrayList<>();
            int music = 0;
            for (int i = 0; v != null && i < v.length(); i++) {
                JSONObject o = v.getJSONObject(i);
                if (!"music".equals(o.optString("CollectionType"))) continue;
                music++;
                if (!playlistStore(o.optString("Name"))) keep.add(o.optString("Id"));
            }
            // shortcut: several real music libraries next to a playlist store get no filter (the API takes one ParentId); split the query if that ever exists
            s = keep.size() == 1 && music > 1 ? "&ParentId=" + keep.get(0) : "";
        } catch (Exception e) { return ""; } // not cached: asked again next time
        musicScope = s;
        return s;
    }

    /** Ids of the playlist stores that musicScope() leaves out: the search must know their songs all the same. */
    List<String> playlistStores() throws Exception {
        List<String> ids = new ArrayList<>();
        JSONArray v = new JSONObject(http("GET", "/UserViews?userId=" + user(), null)).optJSONArray("Items");
        for (int i = 0; v != null && i < v.length(); i++) {
            JSONObject o = v.getJSONObject(i);
            if ("music".equals(o.optString("CollectionType")) && playlistStore(o.optString("Name"))) ids.add(o.optString("Id"));
        }
        return ids;
    }

    static boolean playlistStore(String libraryName) { return libraryName.toLowerCase(java.util.Locale.ROOT).contains("playlist"); }

    private void forgetAccountData() {
        musicScope = null;
        ItemEdit.may = false; // the next account has to show its right first
        File[] old = ctx.getFilesDir().listFiles((d, n) -> (n.startsWith("row_") && n.endsWith(".json")) || n.equals("box_index.json") || n.startsWith("queue.json"));
        if (old != null) for (File f : old) f.delete();
        prefs.edit().remove("q_pos").remove("genres").remove("mvGenres").remove("mvCount").apply();
        mvAll = null;
        ResumeWidget.update(ctx); // the home screen shows nothing of the old account
    }

    /**
     * Called (on a worker thread) once after the token was revoked and the session dropped automatically. The activities set it to
     * show the login; the server address stays, so the user only has to approve a new Quick Connect code.
     */
    static volatile Runnable onSignedOut;

    /** Name in the Jellyfin dashboard and in "Abspielen auf ...": the device model, not always "Fire TV". */
    static final String DEVICE = deviceName(android.os.Build.MODEL);

    /** Name other devices see (remote list, Jellyfin dashboard): Amazon's model codes (AFT…) mean nothing to people. */
    static String deviceName(String model) {
        return model.startsWith("AFT") ? "Fire TV" : model.replace("\"", "");
    }

    String auth() { return auth(true); }

    /** `withToken` false for a server that is not trusted yet (Quick Connect candidate): another server's token must not leave. */
    String auth(boolean withToken) {
        String t = withToken ? prefs.getString("token", null) : null;
        return "MediaBrowser Client=\"Fire Free Player\", Device=\"" + DEVICE + "\", DeviceId=\"" + deviceId + "\", Version=\"1.0\""
                + (t != null ? ", Token=\"" + t + "\"" : "");
    }

    // ---- Rows: path per row key; the raw JSON is cached on disk so the UI can draw before the network answers.
    String rowPath(String key) {
        String u = "userId=" + user();
        switch (key) {
            case "resume": return "/UserItems/Resume?" + u + "&Limit=60&IncludeItemTypes=Movie,Episode" + FIELDS;
            case "next":   return "/Shows/NextUp?" + u + "&Limit=40&EnableResumable=false" + FIELDS.replace("&Fields=", "&Fields=DateCreated,");
            case "latest": return "/Items/Latest?" + u + "&Limit=20&IncludeItemTypes=Movie,Series" + FIELDS;
            case "fav":    return "/Items?" + u + "&Filters=IsFavorite&IncludeItemTypes=Movie,Series&Recursive=true"
                                + "&SortBy=DateCreated&SortOrder=Descending&Limit=20" + FIELDS;
            case "newMovies": return "/Items?" + u + "&IncludeItemTypes=Movie&Recursive=true&SortBy=DateCreated&SortOrder=Descending&Limit=20" + FIELDS;
            case "newSeries": return "/Items?" + u + "&IncludeItemTypes=Series&Recursive=true&SortBy=DateCreated&SortOrder=Descending&Limit=20" + FIELDS;
            case "movTop":  return "/Items?" + u + "&IncludeItemTypes=Movie&Recursive=true&MinCommunityRating=7.5&SortBy=Random&Limit=20" + FIELDS;
            case "serTop":  return "/Items?" + u + "&IncludeItemTypes=Series&Recursive=true&MinCommunityRating=7.5&SortBy=Random&Limit=20" + FIELDS;
            case "movDrama": return "/Items?" + u + "&IncludeItemTypes=Movie&Recursive=true&Genres=Drama&SortBy=Random&Limit=20" + FIELDS;
            case "serAction": return "/Items?" + u + "&IncludeItemTypes=Series&Recursive=true&Genres=" + ACTION + "&SortBy=Random&Limit=20" + FIELDS;
            case "movSets": return "/Items?" + u + "&IncludeItemTypes=BoxSet&Recursive=true&SortBy=SortName&Limit=30" + FIELDS;
            case "wheelMovie": return "/Items?" + u + "&IncludeItemTypes=Movie&Recursive=true&SortBy=Random&ImageTypes=Backdrop&Limit=40" + FIELDS;
            case "wheelSeries": return "/Items?" + u + "&IncludeItemTypes=Series&Recursive=true&SortBy=Random&ImageTypes=Backdrop&Limit=40" + FIELDS;
            case "upcoming": return "/Shows/Upcoming?" + u + "&Limit=24" + FIELDS;
            case "music":  return "/Items?" + u + "&IncludeItemTypes=MusicAlbum&Recursive=true&SortBy=Random&Limit=16" + musicScope() + FIELDS;
            // wheel: a fresh random draw from the whole library on every refresh (no visible row), so the wheel
            // doesn't keep cycling the same newest/suggested titles
            case "wheel":  return "/Items?" + u + "&IncludeItemTypes=Movie,Series&Recursive=true&SortBy=Random"
                                + "&ImageTypes=Backdrop&Limit=40" + FIELDS;
            case "ambient": return "/Items?" + u + "&IncludeItemTypes=Movie,Series&Recursive=true&SortBy=Random&ImageTypes=Backdrop&Limit=30"; // idle screen, no row
            default:       return "/Items?" + u + "&IncludeItemTypes=Movie,Series&Recursive=true&SortBy=Random"
                                + "&Filters=IsUnplayed&Limit=16" + FIELDS;
        }
    }

    /**
     * "Weil du X gesehen hast": titles similar to the last watched film/series. The answer is a normal row plus FfTitle (the
     * caption, kept in the cached JSON). Empty Items when nothing was watched yet.
     */
    String simRow(String types) throws Exception {
        JSONArray last = new JSONObject(http("GET", "/Items?userId=" + user() + "&IncludeItemTypes=" + types
                + "&Recursive=true&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Descending&Limit=1&EnableImages=false", null)).optJSONArray("Items");
        if (last == null || last.length() == 0) return new JSONObject().put("Items", new JSONArray()).toString();
        JSONObject l = last.getJSONObject(0);
        boolean ep = "Episode".equals(l.optString("Type"));
        String id = ep ? l.optString("SeriesId") : l.optString("Id"), name = ep ? l.optString("SeriesName") : l.optString("Name");
        JSONObject sim = new JSONObject(http("GET", "/Items/" + id + "/Similar?userId=" + user() + "&Limit=20" + FIELDS, null));
        return sim.put("FfTitle", "Weil du " + name + " gesehen hast").toString();
    }

    /** Caption stored with a row (FfTitle), or `def`. */
    static String rowTitle(String json, String def) {
        try { return new JSONObject(json).optString("FfTitle", def); } catch (Exception e) { return def; }
    }

    /** Genres of the series "Action" row (Jellyfin: pipe separated, URL encoded). */
    static final String ACTION = "Action%7CAction%20%26%20Adventure";

    String fetchRow(String key) throws Exception {
        // "Weiterschauen" also holds the next episode of a series (NextUp), the same row as on the phone
        String json = key.equals("resume") ? PhoneNextUp.fetch(this) : key.equals("sim") ? simRow("Movie,Episode") : key.equals("movSim") ? simRow("Movie") : key.equals("serSim") ? simRow("Episode")
                : key.equals("sets") ? boxSets() : key.equals("musicRecent") ? playedAlbums("DatePlayed") : key.equals("musicTop") ? playedAlbums("PlayCount") : http("GET", rowPath(key), null);
        json = withoutMusicVideos(json);
        if (cacheable(json, cacheFile(key))) write(cacheFile(key), json);
        return json;
    }

    /** Only a parseable answer goes into the row cache, and an empty one never replaces a cache that still has titles. */
    private static boolean cacheable(String json, File f) {
        JSONArray a;
        try { a = new JSONObject(json).optJSONArray("Items"); } catch (Exception e) { return false; }
        if (a != null && a.length() > 0) return true;
        try { JSONArray old = f.exists() ? new JSONObject(read(f)).optJSONArray("Items") : null; return old == null || old.length() == 0; }
        catch (Exception e) { return true; } // the old cache is damaged: anything parseable is better
    }

    /** Music videos belong to their own page only: drop them from every start page row (server filter is not trusted). */
    static String withoutMusicVideos(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONArray a = o.optJSONArray("Items");
            if (a == null) return json;
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (!"MusicVideo".equals(a.getJSONObject(i).optString("Type"))) out.put(a.getJSONObject(i));
            if (out.length() == a.length()) return json;
            o.put("Items", out);
            return o.toString();
        } catch (Exception e) { return json; }
    }

    /**
     * Albums of the latest / most played tracks, as the same {"Items":[...]} a normal row has. The server cannot sort
     * albums by play date, so the tracks are asked first and then their albums by id (re-sorted: Ids come back unordered).
     */
    String playedAlbums(String sortBy) throws Exception {
        JSONArray tracks = new JSONObject(http("GET", "/Items?userId=" + user() + "&IncludeItemTypes=Audio&Recursive=true" + musicScope() + "&Filters=IsPlayed"
                + "&SortBy=" + sortBy + "&SortOrder=Descending&Limit=60", null)).optJSONArray("Items");
        List<String> ids = new ArrayList<>();
        for (int i = 0; tracks != null && i < tracks.length() && ids.size() < 16; i++) {
            String a = tracks.getJSONObject(i).optString("AlbumId");
            if (!a.isEmpty() && !ids.contains(a)) ids.add(a);
        }
        JSONArray out = new JSONArray();
        if (!ids.isEmpty()) {
            JSONArray got = new JSONObject(http("GET", "/Items?userId=" + user() + "&Ids=" + android.text.TextUtils.join(",", ids) + FIELDS, null)).getJSONArray("Items");
            for (String id : ids)
                for (int i = 0; i < got.length(); i++) if (got.getJSONObject(i).optString("Id").equals(id)) out.put(got.getJSONObject(i));
        }
        return new JSONObject().put("Items", out).toString();
    }

    /**
     * "Filmreihen": collections with at least one watched and one unwatched film. One card per collection = its next unwatched
     * film, with "2 von 4 gesehen" as caption (field FfCaption, kept in the cached JSON). 1 request for the collections plus
     * one per collection queried (at most 20 are queried, at most 12 cards come out; the caller refreshes this row rarely), so at most 21 requests.
     */
    String boxSets() throws Exception {
        JSONArray sets = new JSONObject(http("GET", "/Items?userId=" + user() + "&IncludeItemTypes=BoxSet&Recursive=true&SortBy=DateLastContentAdded&SortOrder=Descending&Limit=40&Fields=ChildCount", null)).optJSONArray("Items");
        JSONArray out = new JSONArray();
        JSONObject index = new JSONObject(); // film id -> [collection id, name]: the detail page finds a film's collection without asking
        int asked = 0;
        for (int i = 0; sets != null && i < sets.length() && out.length() < 12 && asked < 20; i++) {
            JSONObject set = sets.getJSONObject(i);
            if (set.optInt("ChildCount", 2) < 2) continue; // a one-film collection has nothing "next"
            asked++;
            JSONArray kids = new JSONObject(http("GET", "/Items?userId=" + user() + "&ParentId=" + set.getString("Id")
                    + "&IncludeItemTypes=Movie&SortBy=PremiereDate,ProductionYear,SortName" + FIELDS, null)).optJSONArray("Items");
            for (int j = 0; kids != null && j < kids.length(); j++)
                index.put(kids.getJSONObject(j).optString("Id"), new JSONArray().put(set.getString("Id")).put(set.optString("Name")));
            int seen = 0, total = kids == null ? 0 : kids.length();
            JSONObject next = null;
            for (int j = 0; j < total; j++) {
                JSONObject m = kids.getJSONObject(j);
                JSONObject ud = m.optJSONObject("UserData");
                if (ud != null && ud.optBoolean("Played")) seen++; else if (next == null) next = m;
            }
            if (seen == 0 || next == null) continue;
            out.put(next.put("FfCaption", seen + " von " + total + " gesehen"));
        }
        try { write(new File(ctx.getFilesDir(), "box_index.json"), index.toString()); } catch (Exception ignored) {}
        return new JSONObject().put("Items", out).toString();
    }

    /** [collection id, name] of the collection a film belongs to (from the last "Filmreihen" refresh), or null. */
    String[] collectionOf(String filmId) {
        try {
            JSONArray a = new JSONObject(read(new File(ctx.getFilesDir(), "box_index.json"))).optJSONArray(filmId);
            return a == null ? null : new String[] {a.getString(0), a.optString(1)};
        } catch (Exception e) {
            return null;
        }
    }

    // ---- detail page: one full item, similar titles, seasons, next episode, collection members
    static final String DETAIL_FIELDS = "&Fields=Overview,Genres,People,RemoteTrailers,LocalTrailerCount,Taglines,OfficialRating,MediaStreams,Studios,Tags,PremiereDate,ChildCount&EnableImageTypes=Primary,Backdrop,Thumb,Logo&ImageTypeLimit=1";

    /** The full item as {"Items":[...]} (People, Genres, Overview), one request. */
    String detail(String id) throws Exception { return http("GET", "/Items?userId=" + user() + "&Ids=" + id + DETAIL_FIELDS, null); }
    /** Episodes of a season (all fields the episode list needs), one request. */
    String episodes(String seriesId, String seasonId) throws Exception {
        return http("GET", "/Shows/" + seriesId + "/Episodes?userId=" + user() + "&IsMissing=false&SeasonId=" + seasonId + FIELDS + "&Fields=PremiereDate", null);
    }
    /** Aired episodes of a season that the server knows but has no file for ("Folge 7 fehlt"); `real` = the episodes that are there. Only for showing. */
    List<Item> missingEpisodes(String seriesId, String seasonId, List<Item> real) throws Exception {
        List<int[]> have = new ArrayList<>();
        int season = 0;
        for (Item e : real) if (e.season > 0) { season = e.season; have.add(new int[] {e.episode, e.episodeEnd}); }
        List<Item> out = new ArrayList<>();
        if (season == 0) return out;
        // the season's children first: /Shows/../Episodes leaves missing ones out unless the user's server setting shows them
        String tail = "&IsMissing=true&EnableImages=false&EnableUserData=false&Fields=PremiereDate";
        JSONArray a = new JSONObject(http("GET", "/Items?userId=" + user() + "&ParentId=" + seasonId + "&IncludeItemTypes=Episode" + tail, null)).optJSONArray("Items");
        if (a == null || a.length() == 0) a = new JSONObject(http("GET", "/Shows/" + seriesId + "/Episodes?userId=" + user() + "&SeasonId=" + seasonId + tail, null)).optJSONArray("Items");
        for (int i = 0; a != null && i < a.length(); i++) {
            Item m = item(a.getJSONObject(i));
            if (!"Virtual".equals(a.getJSONObject(i).optString("LocationType")) || m.season != season) continue;
            if (!PlayerLogic.missing(m.season, m.episode, m.premiere, System.currentTimeMillis(), have)) continue;
            have.add(new int[] {m.episode, 0}); // listed twice by the server: shown once
            out.add(m);
        }
        java.util.Collections.sort(out, (x, y) -> x.episode - y.episode);
        return out;
    }

    /** Where a missing episode belongs in the shown list (`skip` = an episode that is not listed). */
    static int missingAt(List<Item> shown, String skip, Item m) {
        int at = 0, end = 0;
        for (Item e : shown) {
            if (e.id.equals(skip)) continue;
            end++;
            if (e.season == m.season && e.episode < m.episode) at = end;
        }
        return at;
    }

    /** Local trailers and bonus videos of a title: JSON arrays of items. */
    String bonus(String id) throws Exception {
        JSONArray out = new JSONArray();
        try { JSONArray a = new JSONArray(http("GET", "/Items/" + id + "/LocalTrailers?userId=" + user(), null)); for (int i = 0; i < a.length(); i++) out.put(a.get(i)); } catch (Exception ignored) {}
        try { JSONArray a = new JSONArray(http("GET", "/Items/" + id + "/SpecialFeatures?userId=" + user(), null)); for (int i = 0; i < a.length(); i++) out.put(a.get(i)); } catch (Exception ignored) {}
        return new JSONObject().put("Items", out).toString();
    }

    /** Sets the favorite flag; tries the current route, then the older one. */
    void setFavorite(String id, boolean on) throws Exception { flag("UserFavoriteItems", "FavoriteItems", id, on); }
    void setPlayed(String id, boolean on) throws Exception { flag("UserPlayedItems", "PlayedItems", id, on); }

    private void flag(String route, String old, String id, boolean on) throws Exception {
        String m = on ? "POST" : "DELETE";
        try { http(m, "/" + route + "/" + id + "?userId=" + user(), null); }
        catch (Exception first) { http(m, "/Users/" + user() + "/" + old + "/" + id, null); }
        PhoneNextUp.changed();
    }

    /** One more play of a song at `ms` (server clock, UTC): with a date Jellyfin raises PlayCount by one and stores the date as last played. */
    void songPlayed(String user, String id, long ms) throws Exception {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        http("POST", "/UserPlayedItems/" + id + "?userId=" + user + "&datePlayed=" + f.format(new java.util.Date(ms)), null);
    }

    /** One page of a library grid; the answer carries TotalRecordCount. filter = "", IsUnplayed, IsPlayed or IsFavorite. */
    String library(Grid g, String filter, int start, int limit) throws Exception {
        if (g.staticJson != null) return g.staticJson;
        return http("GET", query(g, filter, start, limit) + FIELDS, null);
    }

    /** Which letters a list sorted by title has and where each begins, counted like the pages of library(). */
    List<int[]> letters(Grid g, String filter) throws Exception {
        org.json.JSONArray l = new JSONObject(http("GET", query(g, filter, 0, 20000) + "&Fields=SortName&EnableImages=false&EnableUserData=false&EnableTotalRecordCount=false", null)).getJSONArray("Items");
        List<String> names = new ArrayList<>();
        for (int i = 0; i < l.length(); i++) names.add(l.getJSONObject(i).optString("SortName", l.getJSONObject(i).optString("Name")));
        return ShowLogic.letters(names);
    }

    private String query(Grid g, String filter, int start, int limit) throws Exception {
        StringBuilder q = new StringBuilder("/Items?userId=" + user() + "&IncludeItemTypes=" + g.types + "&Recursive=true&SortBy=" + g.sortBy
                + "&SortOrder=" + (g.ascending ? "Ascending" : "Descending") + "&StartIndex=" + start + "&Limit=" + limit);
        if (g.parentId != null) q.append("&ParentId=").append(g.parentId);
        if (g.personId != null) q.append("&PersonIds=").append(g.personId);
        if (g.genre != null) q.append("&Genres=").append(g.genre.contains("%") ? g.genre : URLEncoder.encode(g.video ? g.genre : String.join("|", ShowLogic.raw(g.genre)), "UTF-8"));
        if (g.tag != null) q.append("&Tags=").append(URLEncoder.encode(g.tag, "UTF-8"));
        if (g.search != null) q.append("&searchTerm=").append(URLEncoder.encode(g.search, "UTF-8"));
        if (g.minRating > 0) q.append("&MinCommunityRating=").append(g.minRating);
        String f = (filter == null ? "" : filter) + (g.resume ? (filter == null || filter.isEmpty() ? "" : ",") + "IsResumable" : "");
        if (!f.isEmpty()) q.append("&Filters=").append(f);
        return q.append(ShowLogic.find(g.uhd, g.decade, g.audio)).toString();
    }

    /** Runs a request beside the caller's own one; get() brings the answer or the error. */
    static <T> java.util.concurrent.Future<T> beside(java.util.concurrent.Callable<T> c) {
        java.util.concurrent.FutureTask<T> t = new java.util.concurrent.FutureTask<>(c);
        new Thread(t, "ff-beside").start();
        return t;
    }

    String similar(String id) throws Exception { return http("GET", "/Items/" + id + "/Similar?userId=" + user() + "&Limit=14" + FIELDS, null); }
    String seasons(String seriesId) throws Exception { return http("GET", "/Shows/" + seriesId + "/Seasons?userId=" + user() + "&IsMissing=false" + FIELDS, null); }
    /** The episode to go on with. Jellyfin sorts an OVA without a number first: it only counts when no regular episode is left. */
    String nextUp(String seriesId) throws Exception {
        String json = http("GET", "/Shows/NextUp?userId=" + user() + "&SeriesId=" + seriesId + "&Limit=1" + FIELDS, null);
        JSONObject n = new JSONObject(json).getJSONArray("Items").optJSONObject(0);
        if (n == null || n.optInt("ParentIndexNumber") > 0 || n.optJSONObject("UserData") != null && n.optJSONObject("UserData").optLong("PlaybackPositionTicks") > 0) return json;
        org.json.JSONArray all = new JSONObject(http("GET", "/Shows/" + seriesId + "/Episodes?userId=" + user() + "&IsMissing=false" + FIELDS, null)).getJSONArray("Items");
        for (int i = 0; i < all.length(); i++) {
            JSONObject e = all.getJSONObject(i), u = e.optJSONObject("UserData");
            if (e.optInt("ParentIndexNumber") > 0 && (u == null || !u.optBoolean("Played"))) return new JSONObject().put("Items", new org.json.JSONArray().put(e)).toString();
        }
        return json;
    }
    String collection(String setId) throws Exception {
        return http("GET", "/Items?userId=" + user() + "&ParentId=" + setId + "&IncludeItemTypes=Movie&SortBy=PremiereDate,ProductionYear,SortName" + FIELDS, null);
    }


    String cachedRow(String key) {
        try { return read(cacheFile(key)); } catch (Exception e) { return null; }
    }

    String search(String term, boolean music) throws Exception {
        String types = "&IncludeItemTypes=Movie,Series,Episode" + (music ? ",MusicAlbum,MusicArtist,Audio" : "") + "&Recursive=true";
        String r = http("GET", "/Items?userId=" + user() + "&searchTerm=" + URLEncoder.encode(term, "UTF-8") + types + "&Limit=30" + FIELDS, null);
        JSONArray items = new JSONObject(r).optJSONArray("Items");
        SearchIndex ix = SearchIndex.Net.CUR;
        List<String> ids = ix == null ? new ArrayList<>() : ix.films(term, 20); // the server finds only literal parts of a title
        if (!ids.isEmpty()) try {
            java.util.LinkedHashMap<String, JSONObject> m = new java.util.LinkedHashMap<>();
            for (String id : ids) m.put(id, null); // keeps the order of the index
            JSONArray near = new JSONObject(http("GET", "/Items?userId=" + user() + "&ids=" + String.join(",", ids) + FIELDS, null)).optJSONArray("Items");
            for (JSONArray a : new JSONArray[] {near, items}) for (int k = 0; a != null && k < a.length(); k++) m.put(a.getJSONObject(k).optString("Id"), a.getJSONObject(k));
            JSONArray all = new JSONArray();
            for (JSONObject o : m.values()) if (o != null) all.put(o);
            if (all.length() > 0) return new JSONObject().put("Items", all).put("TotalRecordCount", all.length()).toString();
        } catch (Exception ignored) {} // then the server's own hits
        String word = MusicVideoMatch.longestWord(term), want = MusicVideoMatch.compact(term);
        if (items != null && items.length() > 0 || word.length() < 3 || want.equals(MusicVideoMatch.compact(word))) return r;
        // nothing for the whole phrase ("i dont want to be a hero" vs "I Don't Want..."): ask for its longest word, keep what
        // contains the phrase once spaces and punctuation are ignored
        JSONArray wide = new JSONObject(http("GET", "/Items?userId=" + user() + "&searchTerm=" + URLEncoder.encode(word, "UTF-8") + types
                + "&Limit=200" + FIELDS, null)).optJSONArray("Items");
        JSONArray keep = new JSONArray();
        for (int k = 0; wide != null && k < wide.length() && keep.length() < 30; k++) {
            JSONObject o = wide.getJSONObject(k);
            if (MusicVideoMatch.compact(o.optString("Name")).contains(want)) keep.put(o);
        }
        return new JSONObject().put("Items", keep).put("TotalRecordCount", keep.length()).toString();
    }

    /** Genre names of films and series, cached in prefs ("|"-separated) for the search page and "Überrasch mich". */
    List<String> genres(boolean refresh) {
        List<String> out = new ArrayList<>();
        try {
            if (refresh) {
                JSONArray a = new JSONObject(http("GET", "/Genres?userId=" + user() + "&IncludeItemTypes=Movie,Series&SortBy=SortName", null)).optJSONArray("Items");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; a != null && i < a.length(); i++) sb.append(i > 0 ? "|" : "").append(a.getJSONObject(i).optString("Name"));
                prefs.edit().putString("genres", sb.toString()).apply();
            }
        } catch (Exception ignored) {}
        String g = prefs.getString("genres", "");
        if (!g.isEmpty()) out.addAll(java.util.Arrays.asList(g.split("[|]")));
        return out;
    }

    /** One random unplayed film, optionally of a genre and a length class (0 any, 1 under 90 min, 2 90 to 150, 3 over 150); null if none fits. */
    Item surprise(String genre, int len) throws Exception {
        String q = "/Items?userId=" + user() + "&IncludeItemTypes=Movie&Recursive=true&SortBy=Random&Filters=IsUnplayed&Limit=60" + FIELDS
                + (genre.isEmpty() ? "" : "&Genres=" + URLEncoder.encode(genre, "UTF-8"));
        for (Item it : parse(http("GET", q, null))) {
            long min = it.runTicks / 600_000_000L;
            if (len == 0 || it.runTicks == 0 || (len == 1 ? min < 90 : len == 2 ? min >= 90 && min <= 150 : min > 150)) return it;
        }
        return null;
    }

    /** Sessions of this user that are playing something right now (any device), newest first. */
    List<JSONObject> playing() throws Exception {
        JSONArray a = new JSONArray(http("GET", "/Sessions?ControllableByUserId=" + user() + "&ActiveWithinSeconds=90", null));
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) if (a.getJSONObject(i).optJSONObject("NowPlayingItem") != null) out.add(a.getJSONObject(i));
        return out;
    }

    /** Synced lyrics of a track as raw JSON, or null (none, or the server answers 404). */
    String lyrics(String audioId) {
        String local = Downloads.lyricsLocal(audioId); // stored with the download
        if (local != null) return local;
        try { return http("GET", "/Audio/" + audioId + "/Lyrics", null); } catch (Exception e) { return null; }
    }

    /** All music videos (optionally of one genre) without pictures or user data: ids, title, artist, year. */
    List<Item> musicVideos(String genre) throws Exception {
        return parse(http("GET", "/Items?userId=" + user() + "&IncludeItemTypes=MusicVideo&Recursive=true&Limit=3000&EnableImages=false&EnableUserData=false"
                + (genre == null || genre.isEmpty() ? "" : "&Genres=" + URLEncoder.encode(genre, "UTF-8")), null));
    }

    /** The library's music video of a song (Spotify-like button in "Läuft gerade"), null if there is none. The list of all
     *  music videos is loaded once (10 min): the server's SearchTerm misses "Don't" for "dont", so matching happens here. */
    Item musicVideoFor(String title, String artist) throws Exception {
        if (MusicVideoMatch.term(title).length() < 2) return null;
        JSONArray a = mvAll;
        if (a == null || System.currentTimeMillis() - mvAt > 600_000) {
            a = new JSONObject(http("GET", "/Items?userId=" + user() + "&IncludeItemTypes=MusicVideo&Recursive=true&Limit=5000"
                    + "&Fields=Artists&EnableImages=false&EnableUserData=false", null, 15_000)).optJSONArray("Items");
            mvAll = a;
            mvAt = System.currentTimeMillis();
        }
        for (int k = 0; a != null && k < a.length(); k++) {
            JSONObject o = a.getJSONObject(k);
            JSONArray ar = o.optJSONArray("Artists");
            StringBuilder arts = new StringBuilder();
            for (int n = 0; ar != null && n < ar.length(); n++) arts.append(' ').append(ar.optString(n));
            if (MusicVideoMatch.matches(o.optString("Name"), arts.toString(), title, artist)) return item(o);
        }
        String w = MusicVideoMatch.longestWord(MusicVideoMatch.songTitle(title));
        StringBuilder near = new StringBuilder();
        for (int k = 0; a != null && k < a.length() && near.length() < 300; k++) {
            String n = a.getJSONObject(k).optString("Name");
            if (MusicVideoMatch.norm(n).contains(w)) near.append(" | ").append(n);
        }
        android.util.Log.i("ffmusicvideo", (a == null ? 0 : a.length()) + " videos, none fits; with \"" + w + "\":" + near);
        return null;
    }
    private static volatile JSONArray mvAll;
    private static volatile long mvAt;

    /** Genre names of the music videos, cached in prefs ("|"-separated). */
    List<String> musicVideoGenres(boolean refresh) {
        List<String> out = new ArrayList<>();
        try {
            if (refresh) {
                JSONArray a = new JSONObject(http("GET", "/Genres?userId=" + user() + "&IncludeItemTypes=MusicVideo&SortBy=SortName", null)).optJSONArray("Items");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; a != null && i < a.length(); i++) sb.append(i > 0 ? "|" : "").append(a.getJSONObject(i).optString("Name"));
                prefs.edit().putString("mvGenres", sb.toString()).apply();
            }
        } catch (Exception ignored) {}
        String g = prefs.getString("mvGenres", "");
        if (!g.isEmpty()) out.addAll(java.util.Arrays.asList(g.split("[|]")));
        return out;
    }


    /** Server time estimate and the report age from a session's LastPlaybackCheckIn, for the lyrics clock. */
    static long ageMs(String checkIn, long serverNowMs) {
        try {
            String s = checkIn.replace("Z", "");
            int dot = s.indexOf('.');
            String frac = dot < 0 ? "000" : (s.substring(dot + 1) + "000").substring(0, 3);
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.ROOT);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            long t = f.parse(dot < 0 ? s : s.substring(0, dot)).getTime() + Integer.parseInt(frac);
            return Math.max(0, Math.min(15_000, serverNowMs - t));
        } catch (Exception e) { return 0; }
    }

    void playPause(String sessionId) throws Exception { http("POST", "/Sessions/" + sessionId + "/Playing/PlayPause", null); }

    /** Stream URL of the title's theme song (theme.mp3 next to the media), or null if it has none. */
    String themeSongUrl(String itemId) {
        try {
            JSONArray a = new JSONObject(http("GET", "/Items/" + itemId + "/ThemeSongs?userId=" + user() + "&inheritFromParent=true", null))
                    .optJSONArray("Items");
            return a == null || a.length() == 0 ? null : server() + "/Audio/" + a.getJSONObject(0).getString("Id") + "/stream?static=true";
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * All theme songs of a title (inherited from the series for episodes/seasons) as Audio item JSON, empty on any error. Each song gets
     * the owning title as Album/AlbumArtist/AlbumId (+ its poster tag) so the audio player shows that poster, its Name is made readable
     * (ThemeLogic.songTitle), and "FfOwner" carries the title's own JSON (backdrop for the card).
     */
    JSONArray themeSongs(String itemId) {
        JSONArray out = new JSONArray();
        try {
            JSONObject r = new JSONObject(http("GET", "/Items/" + itemId + "/ThemeSongs?userId=" + user() + "&inheritFromParent=true", null));
            JSONArray a = r.optJSONArray("Items");
            if (a == null || a.length() == 0) return out;
            String owner = r.optString("OwnerId", "");
            if (owner.isEmpty()) owner = itemId;
            JSONObject oj = new JSONObject(http("GET", "/Items/" + owner + "?userId=" + user(), null));
            JSONObject tags = oj.optJSONObject("ImageTags");
            String tag = tags == null ? null : tags.optString("Primary", null), on = oj.optString("Name");
            for (int i = 0; i < a.length(); i++) {
                JSONObject s = a.getJSONObject(i);
                s.remove("ImageTags"); s.remove("PrimaryImageTag"); // the poster of the title, never the file's embedded cover
                s.put("Name", ThemeLogic.songTitle(s.optString("Name"), on));
                s.put("Album", on).put("AlbumArtist", on).put("AlbumId", owner).put("FfOwner", oj);
                if (tag != null && !tag.isEmpty()) s.put("AlbumPrimaryImageTag", tag);
                out.put(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ---- Quick Connect: initiate -> user approves code in Jellyfin -> exchange secret for token.
    /**
     * Starts Quick Connect on the probed address `url` without touching the active server. Only when the server answered is the
     * address taken over (and the old server's session dropped). The answer carries "FfGen" for quickConnectDone.
     */
    JSONObject quickConnectStart(String url) throws Exception {
        String u = normalize(url);
        JSONObject qc = new JSONObject(httpAt(u, "POST", "/QuickConnect/Initiate", null, 8000));
        return qc.put("FfGen", adoptServer(u));
    }

    /** Writes the token only if the server is still the one Quick Connect was started on (generation `gen`). */
    boolean quickConnectDone(String secret, int gen) throws Exception {
        JSONObject s = new JSONObject(http("GET", "/QuickConnect/Connect?secret=" + secret, null));
        if (!s.optBoolean("Authenticated")) return false;
        JSONObject r = new JSONObject(http("POST", "/Users/AuthenticateWithQuickConnect",
                new JSONObject().put("Secret", secret).toString()));
        synchronized (SERVER_LOCK) {
            if (gen != serverGen) throw new Exception("server changed");
            ItemEdit.may = false;
            prefs.edit().putString("token", r.getString("AccessToken"))
                    .putString("userName", r.getJSONObject("User").optString("Name"))
                    .putString("user", r.getJSONObject("User").getString("Id")).apply();
        }
        return true;
    }

    /** Password login (fallback when Quick Connect is off). The password goes only into the JSON body and is never logged or stored. */
    void login(String url, String user, String pw) throws Exception {
        String u = normalize(url);
        JSONObject r = new JSONObject(httpAt(u, "POST", "/Users/AuthenticateByName",
                new JSONObject().put("Username", user).put("Pw", pw).toString(), 8000));
        adoptServer(u); // only now: a mistyped password keeps the login of the old server
        ItemEdit.may = false;
        prefs.edit().putString("token", r.getString("AccessToken"))
                .putString("userName", r.getJSONObject("User").optString("Name"))
                .putString("user", r.getJSONObject("User").getString("Id")).apply();
    }

    /** What to say when login() failed. */
    /** What went wrong with a request, in words: a slow server is not a missing one. */
    static String netError(Exception e) {
        return e instanceof java.net.SocketTimeoutException ? "Der Server antwortet gerade zu langsam." : String.valueOf(e.getMessage()).startsWith("HTTP ") ? "Der Server meldet einen Fehler." : "Keine Verbindung zum Server.";
    }

    static String loginError(Exception e) { return "HTTP 401".equals(e.getMessage()) ? "Name oder Passwort stimmt nicht" : "Anmeldung nicht möglich, bitte später noch einmal"; }

    /** Quick Connect is switched off there (Initiate answers 401); anything else is a trouble with the connection. */
    static boolean quickConnectOff(Exception e) { return "HTTP 401".equals(e.getMessage()) || "HTTP 404".equals(e.getMessage()); }

    /** Server clock minus ours (from the Date header of the last answer, second resolution). */
    static volatile long serverSkew;

    String http(String method, String path, String body) throws Exception { return http(method, path, body, 8000); }

    String http(String method, String path, String body, int readMs) throws Exception { return httpAt(server(), method, path, body, readMs); }

    /** One request to `srv` (normally the active server; Quick Connect asks a candidate before it is taken over). */
    private String httpAt(String srv, String method, String path, String body, int readMs) throws Exception {
        if (srv.isEmpty()) throw new Exception("no server");
        long asked = android.os.SystemClock.elapsedRealtime();
        HttpURLConnection c = (HttpURLConnection) new URL(srv + path).openConnection();
        c.setInstanceFollowRedirects(false); // Java would re-send Authorization (token) to wherever a redirect points
        c.setConnectTimeout(4000);
        c.setReadTimeout(readMs);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", auth(srv.equals(base)));
        c.setRequestProperty("Accept", "application/json");
        if (body != null) {
            c.setDoOutput(true);
            int pic = body.startsWith("data:image/") ? body.indexOf(";base64,") : -1; // a picture goes as bare base64 with its own type
            c.setRequestProperty("Content-Type", pic > 0 ? body.substring(5, pic) : "application/json");
            if (pic > 0) body = body.substring(pic + 8);
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        } else if (method.equals("POST")) {
            c.setFixedLengthStreamingMode(0);
        }
        int code;
        try { code = c.getResponseCode(); }
        catch (java.io.IOException e) {
            if (android.util.Log.isLoggable("ffnet", android.util.Log.DEBUG))
                android.util.Log.d("ffnet", method + " " + path.split("\\?")[0] + " failed after " + (android.os.SystemClock.elapsedRealtime() - asked) + " ms: " + e.getClass().getSimpleName());
            throw e;
        }
        long answered = android.os.SystemClock.elapsedRealtime();
        if (c.getDate() > 0) { serverSkew = c.getDate() - System.currentTimeMillis(); }
        if (code == 401 && srv.equals(base) && !path.startsWith("/QuickConnect") && !path.startsWith("/Users/Authenticate")) { // a wrong password says nothing about the session
            // A lone 401 can be a server restart or the reverse proxy. Only a 401 that is still there a minute
            // later means the token was really revoked; then the session goes (the address stays) and the login shows.
            boolean dropped = false;
            synchronized (SERVER_LOCK) { // several worker threads can see the 401 at once: drop and tell only once
                if (prefs.getString("token", null) != null) {
                    long first = prefs.getLong("first401", 0), now = System.currentTimeMillis();
                    if (first == 0) prefs.edit().putLong("first401", now).apply();
                    else if (now - first > 60_000) { dropSession(); dropped = true; }
                }
            }
            Runnable r = onSignedOut;
            if (dropped && r != null) r.run();
        } else if (code < 300 && prefs.contains("first401")) {
            prefs.edit().remove("first401").apply();
        }
        if (code >= 300) { c.disconnect(); throw new Exception("HTTP " + code); } // the socket is freed at once, not at the next GC
        try (InputStream in = c.getInputStream()) {
            byte[] b = readAll(in);
            if (android.util.Log.isLoggable("ffnet", android.util.Log.DEBUG)) // "setprop log.tag.ffnet DEBUG": where waiting comes from
                android.util.Log.d("ffnet", method + " " + path.split("\\?")[0] + " server " + (answered - asked) + " read " + (android.os.SystemClock.elapsedRealtime() - answered) + " ms, " + b.length / 1024 + " KB");
            return new String(b, StandardCharsets.UTF_8);
        }
    }

    // ---- Items
    static final class Item {
        String id, name, type, series, seriesId, overview, artist, albumId, albumTag, caption;
        boolean isAlbum() { return "MusicAlbum".equals(type); }
        /** Music is square art: album, artist, track. */
        boolean isSquare() { return isAlbum() || "MusicArtist".equals(type) || "Audio".equals(type); }
        int season, episode, episodeEnd, year; // episodeEnd: last number of a double episode, else 0
        long runTicks, posTicks;
        double played, stars;
        boolean isPlayed, isFav;
        String primaryTag, thumbTag, backdropTag, parentBackdropId, parentBackdropTag, parentThumbId, parentThumbTag, seriesPrimaryTag;
        String logoTag, parentLogoId, parentLogoTag, remoteTrailer, rating, seasonId, premiere, endDate, tagline;
        int unplayed, childCount;
        int localTrailers;
        final List<String> genres = new ArrayList<>();
        JSONObject blurs;
        boolean isEpisode() { return "Episode".equals(type); }
        /** "S1 E2" (sep " "), "S1 · E2" (sep " · "); specials live in season 0 and are called "Extra". */
        /** The genres to show: the short German list for films and series, music keeps its own. */
        List<String> shownGenres() { return "Movie".equals(type) || "Series".equals(type) || "BoxSet".equals(type) || isEpisode() ? ShowLogic.genres(genres) : genres; }

        String episodeLabel(String sep) { return season == 0 ? "Extra" : "S" + season + sep + "E" + episode; }

        /** BlurHash for an image (type + tag), or any hash of that type if the tag is unknown. */
        String blur(String type, String tag) {
            JSONObject m = blurs == null ? null : blurs.optJSONObject(type);
            if (m == null) return null;
            if (tag != null && m.has(tag)) return m.optString(tag);
            java.util.Iterator<String> k = m.keys();
            return k.hasNext() ? m.optString(k.next()) : null;
        }
    }

    /** Seasons of a series; extras (OVAs, specials: number 0 or none) come last. */
    static List<Item> seasonList(String json) {
        List<Item> l = parse(json);
        l.sort((a, b) -> Boolean.compare(a.episode == 0, b.episode == 0)); // stable: the seasons keep their order
        return l;
    }

    static List<Item> parse(String json) {
        List<Item> out = new ArrayList<>();
        if (json == null) return out;
        try {
            JSONArray a = json.trim().startsWith("[") ? new JSONArray(json) : new JSONObject(json).optJSONArray("Items");
            for (int i = 0; a != null && i < a.length(); i++) { try { out.add(item(a.getJSONObject(i))); } catch (Exception bad) { /* one odd item must not drop the list */ } }
        } catch (Exception ignored) {}
        return RatingFilter.filter(out); // child mode (pref_max_rating): drops what is above the limit
    }

    static Item item(JSONObject o) {
        Item it = new Item();
        it.id = o.optString("Id");
        it.name = o.optString("Name");
        it.type = o.optString("Type");
        it.series = o.optString("SeriesName", null);
        it.artist = o.optString("AlbumArtist", null);
        if (it.artist == null || it.artist.isEmpty()) { // music videos carry only "Artists"
            JSONArray ar = o.optJSONArray("Artists");
            it.artist = ar != null && ar.length() > 0 ? ar.optString(0) : it.artist;
        }
        JSONArray gn = o.optJSONArray("Genres");
        for (int i = 0; gn != null && i < gn.length(); i++) it.genres.add(gn.optString(i));
        it.seriesId = o.optString("SeriesId", null);
        it.albumId = o.optString("AlbumId", null);
        it.albumTag = o.optString("AlbumPrimaryImageTag", null);
        it.overview = plain(o.optString("Overview", ""));
        it.caption = o.optString("FfCaption", null);
        it.rating = o.optString("OfficialRating", null);
        it.seasonId = o.optString("SeasonId", null);
        it.premiere = o.optString("PremiereDate", null);
        it.endDate = o.optString("EndDate", null);
        it.childCount = o.optInt("ChildCount");
        JSONArray tl = o.optJSONArray("Taglines");
        if (tl != null && tl.length() > 0) it.tagline = tl.optString(0);
        it.stars = o.optDouble("CommunityRating", 0);
        it.season = o.optInt("ParentIndexNumber");
        it.episode = o.optInt("IndexNumber");
        it.episodeEnd = o.optInt("IndexNumberEnd");
        it.year = o.optInt("ProductionYear");
        it.runTicks = o.optLong("RunTimeTicks");
        JSONObject ud = o.optJSONObject("UserData");
        if (ud != null) {
            it.played = ud.optDouble("PlayedPercentage", 0);
            it.posTicks = ud.optLong("PlaybackPositionTicks");
            it.isPlayed = ud.optBoolean("Played");
            it.isFav = ud.optBoolean("IsFavorite");
            it.unplayed = ud.optInt("UnplayedItemCount");
        }
        JSONObject tags = o.optJSONObject("ImageTags");
        if (tags != null) {
            it.primaryTag = tags.optString("Primary", null);
            it.thumbTag = tags.optString("Thumb", null);
            it.logoTag = tags.optString("Logo", null);
        }
        it.parentLogoId = o.optString("ParentLogoItemId", null);
        it.parentLogoTag = o.optString("ParentLogoImageTag", null);
        JSONArray b = o.optJSONArray("BackdropImageTags");
        if (b != null && b.length() > 0) it.backdropTag = b.optString(0);
        JSONArray pb = o.optJSONArray("ParentBackdropImageTags");
        if (pb != null && pb.length() > 0) { it.parentBackdropId = o.optString("ParentBackdropItemId", null); it.parentBackdropTag = pb.optString(0); }
        it.parentThumbId = o.optString("ParentThumbItemId", null);
        it.parentThumbTag = o.optString("ParentThumbImageTag", null);
        it.seriesPrimaryTag = o.optString("SeriesPrimaryImageTag", null);
        it.blurs = o.optJSONObject("ImageBlurHashes");
        it.localTrailers = o.optInt("LocalTrailerCount");
        JSONArray rt = o.optJSONArray("RemoteTrailers");
        if (rt != null && rt.length() > 0) { JSONObject r0 = rt.optJSONObject(0); if (r0 != null) it.remoteTrailer = r0.optString("Url", null); }
        return it;
    }

    // ---- Image URLs, sized by the server so the TV only decodes what it shows,
    // plus the BlurHash Jellyfin sends with every item, for an instant blurred preview.
    static final class Pic {
        final String url, hash;
        Pic(String url, String hash) { this.url = url; this.hash = hash; }
    }

    static Pic img(Item it, String id, String type, String tag, String size) {
        return new Pic(base + "/Items/" + id + "/Images/" + type + "?" + size + "&quality=80" + (tag != null && !tag.isEmpty() ? "&tag=" + tag : ""), it.blur(type, tag));
    }

    /** Wide card art. Episodes use the series' title art, not the episode still. */
    static Pic landscape(Item it, int w) {
        String s = "maxWidth=" + w;
        if (it.isEpisode()) {
            if (it.parentThumbId != null) return img(it, it.parentThumbId, "Thumb", it.parentThumbTag, s);
            if (it.parentBackdropId != null) return img(it, it.parentBackdropId, "Backdrop", it.parentBackdropTag, s);
            if (it.seriesId != null) return img(it, it.seriesId, "Backdrop", null, s);
        }
        if (it.thumbTag != null) return img(it, it.id, "Thumb", it.thumbTag, s);
        if (it.backdropTag != null) return img(it, it.id, "Backdrop", it.backdropTag, s);
        if (it.parentThumbId != null) return img(it, it.parentThumbId, "Thumb", it.parentThumbTag, s);
        if (it.parentBackdropId != null) return img(it, it.parentBackdropId, "Backdrop", it.parentBackdropTag, s);
        return img(it, it.id, "Primary", it.primaryTag, s);
    }

    /** Episode still (16:9), else the wide art. */
    static Pic still(Item it, int w) {
        if (it.primaryTag != null) return img(it, it.id, "Primary", it.primaryTag, "maxWidth=" + w);
        return landscape(it, w);
    }

    /** Photo of a person (cast member), by id and tag. */
    static String person(String id, String tag) { return base + "/Items/" + id + "/Images/Primary?maxHeight=128&quality=80" + (tag == null ? "" : "&tag=" + tag); }

    static Pic poster(Item it, int h) {
        if (it.primaryTag == null && it.albumId != null && it.albumTag != null) return img(it, it.albumId, "Primary", it.albumTag, "maxHeight=" + h); // a track shows its album's cover
        if (it.isEpisode() && it.seriesId != null && it.seriesPrimaryTag != null)
            return img(it, it.seriesId, "Primary", it.seriesPrimaryTag, "maxHeight=" + h);
        return img(it, it.id, "Primary", it.primaryTag, "maxHeight=" + h);
    }

    /** Title logo (transparent PNG) of the movie/series, or null. */
    static Pic logo(Item it) {
        String s = "maxHeight=320&maxWidth=900";
        if (it.logoTag != null) return img(it, it.id, "Logo", it.logoTag, s);
        if (it.parentLogoId != null) return img(it, it.parentLogoId, "Logo", it.parentLogoTag, s);
        return null;
    }

    /** Big background: always the whole series' / movie's art, never an episode still. */
    static Pic backdrop(Item it, int w) {
        if (it.isEpisode() && it.seriesId != null)
            return img(it, it.parentBackdropId != null ? it.parentBackdropId : it.seriesId, "Backdrop", it.parentBackdropTag, "maxWidth=" + w);
        if (it.backdropTag != null) return img(it, it.id, "Backdrop", it.backdropTag, "maxWidth=" + w);
        if (it.parentBackdropId != null) return img(it, it.parentBackdropId, "Backdrop", it.parentBackdropTag, "maxWidth=" + w);
        return landscape(it, w);
    }

    // ---- small IO helpers
    /** Overviews may carry HTML (entities like &ndash;, <br>, <i>): plain text for the UI. */
    static String plain(String s) {
        if (s == null || s.indexOf('&') < 0 && s.indexOf('<') < 0) return s;
        return android.text.Html.fromHtml(s.replace("\n", "<br>"), android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim();
    }

    File cacheFile(String key) { return new File(ctx.getFilesDir(), "row_" + key + ".json"); }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    static String read(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) { return new String(readAll(in), StandardCharsets.UTF_8); }
    }

    private static final java.util.concurrent.atomic.AtomicLong TMP_SEQ = new java.util.concurrent.atomic.AtomicLong();

    /** Writes a temp file next to `f` and renames it over `f`: a reader (or a crash) never sees half a file. */
    static void write(File f, String s) throws Exception {
        File tmp = new File(f.getParentFile(), f.getName() + "." + TMP_SEQ.incrementAndGet() + ".tmp"); // own name per writer: rows refresh on several threads
        try {
            try (OutputStream o = new FileOutputStream(tmp)) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
            if (!tmp.renameTo(f)) throw new Exception("rename failed");
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }
}
