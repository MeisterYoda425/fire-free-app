package de.firefree.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Station lists from the public radio-browser.info API plus the favourites (SharedPreferences "radio"). Only this host is contacted and
 * only with a fixed User-Agent: no Jellyfin address, token or user data ever goes here. Lists stay in memory until the process ends.
 * All callbacks and the favourites run on the main thread.
 */
final class Radio {
    private Radio() {}

    interface Cb { void done(List<RadioLogic.Station> list, boolean ok); }

    private static final String BASE = "https://all.api.radio-browser.info/json/stations/search?order=clickcount&reverse=true&limit=60&hidebroken=true";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-radio-net"); t.setDaemon(true); return t; });
    private static final Map<String, List<RadioLogic.Station>> CACHE = new HashMap<>();

    /** Most listened stations of Germany. */
    static void top(Cb cb) { fetch(BASE + "&countrycode=DE", cb); }

    /** Name search, worldwide. */
    static void search(String name, Cb cb) { fetch(BASE + "&name=" + enc(name), cb); }

    /** Genre (radio-browser tag, lower case) in Germany. */
    static void tag(String tag, Cb cb) { fetch(BASE + "&countrycode=DE&tag=" + enc(tag), cb); }

    private static String enc(String s) {
        try { return URLEncoder.encode(s.trim(), "UTF-8"); } catch (Exception e) { return ""; }
    }

    private static void fetch(String url, Cb cb) {
        List<RadioLogic.Station> hit = CACHE.get(url);
        if (hit != null) { cb.done(hit, true); return; }
        IO.execute(() -> {
            List<RadioLogic.Station> l = null;
            for (int attempt = 0; attempt < 2 && l == null; attempt++) { // the "all" name hands out different servers: a second try often works
                try { l = RadioLogic.parse(get(url)); } catch (Exception ignored) {}
            }
            final List<RadioLogic.Station> res = l;
            MAIN.post(() -> {
                if (res != null && !res.isEmpty()) CACHE.put(url, res);
                cb.done(res == null ? new ArrayList<>() : res, res != null);
            });
        });
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", "FireFreePlayer/1.0");
        try {
            if (c.getResponseCode() != 200) throw new java.io.IOException("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) { return new String(Jf.readAll(in), "UTF-8"); }
        } finally { c.disconnect(); }
    }

    // ------------------------------------------------------------------ favourites
    private static List<RadioLogic.Station> favs;

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("radio", Context.MODE_PRIVATE); }

    static List<RadioLogic.Station> favs(Context c) {
        if (favs == null) favs = RadioLogic.parse(prefs(c).getString("fav", "[]"));
        return favs;
    }

    static boolean isFav(Context c, RadioLogic.Station s) { return RadioLogic.has(favs(c), s); }

    /** Adds / removes; returns true when the station is a favourite now. */
    static boolean toggleFav(Context c, RadioLogic.Station s) {
        favs = RadioLogic.toggle(favs(c), s);
        prefs(c).edit().putString("fav", RadioLogic.toJson(favs)).apply();
        return RadioLogic.has(favs, s);
    }
}
