package de.firefree.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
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
 * Podcast data: search in the public iTunes Search API, RSS feeds, subscriptions and per-episode position / played flag (SharedPreferences
 * "podcast"). Only the podcast hosts are contacted, with a fixed User-Agent: no Jellyfin address, token or user data goes here.
 * Callbacks and prefs on the main thread.
 */
final class Podcasts {
    private Podcasts() {}

    interface Cb<T> { void done(T result); } // result null = failed

    static final class Sub {
        final String feed, title, author, image;
        Sub(String feed, String title, String author, String image) { this.feed = feed; this.title = title; this.author = author; this.image = image; }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-podcast-net"); t.setDaemon(true); return t; });
    private static final Map<String, PodcastLogic.Feed> CACHE = new HashMap<>();

    /** iTunes search (Germany), at most 25 shows. */
    static void search(String term, Cb<List<Sub>> cb) {
        IO.execute(() -> {
            List<Sub> out = null;
            try {
                String url = "https://itunes.apple.com/search?media=podcast&country=DE&limit=25&term=" + URLEncoder.encode(term.trim(), "UTF-8");
                JSONArray r = new JSONObject(get(url)).optJSONArray("results");
                out = new ArrayList<>();
                for (int i = 0; r != null && i < r.length(); i++) {
                    JSONObject o = r.getJSONObject(i);
                    String feed = o.optString("feedUrl");
                    if (!feed.startsWith("http")) continue;
                    String img = o.optString("artworkUrl600", o.optString("artworkUrl100"));
                    out.add(new Sub(feed, o.optString("collectionName", o.optString("trackName")), o.optString("artistName"), img));
                }
            } catch (Exception ignored) {}
            final List<Sub> res = out;
            MAIN.post(() -> cb.done(res));
        });
    }

    /** Loads and parses a feed (cached in memory until the process ends). */
    static void feed(String url, Cb<PodcastLogic.Feed> cb) {
        PodcastLogic.Feed hit = CACHE.get(url);
        if (hit != null) { cb.done(hit); return; }
        IO.execute(() -> {
            PodcastLogic.Feed f = null;
            try { f = PodcastLogic.parse(get(url)); } catch (Exception ignored) {}
            final PodcastLogic.Feed res = f != null && !f.episodes.isEmpty() ? f : null;
            MAIN.post(() -> { if (res != null) CACHE.put(url, res); cb.done(res); });
        });
    }

    /** GET with up to 5 redirects (also http -> https, which HttpURLConnection does not follow itself), at most 8 MB. */
    private static String get(String url) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "FireFreePlayer/1.0");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                url = new URL(new URL(url), c.getHeaderField("Location")).toString();
                c.disconnect();
                continue;
            }
            if (code != 200) throw new java.io.IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0 && b.size() < 8_000_000) b.write(buf, 0, n);
                return new String(b.toByteArray(), "UTF-8");
            } finally { c.disconnect(); }
        }
        throw new java.io.IOException("redirects");
    }

    // ------------------------------------------------------------------ subscriptions + progress
    private static List<Sub> subs;

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("podcast", Context.MODE_PRIVATE); }

    static List<Sub> subs(Context c) {
        if (subs == null) {
            subs = new ArrayList<>();
            try {
                JSONArray a = new JSONArray(prefs(c).getString("subs", "[]"));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    subs.add(new Sub(o.getString("f"), o.optString("t"), o.optString("a"), o.optString("i")));
                }
            } catch (Exception ignored) {}
        }
        return subs;
    }

    static boolean isSub(Context c, String feed) {
        for (Sub s : subs(c)) if (s.feed.equals(feed)) return true;
        return false;
    }

    /** Subscribes / unsubscribes; returns true when subscribed now. */
    static boolean toggle(Context c, Sub s) {
        List<Sub> l = subs(c);
        boolean was = isSub(c, s.feed);
        if (was) l.removeIf(x -> x.feed.equals(s.feed)); else l.add(0, s);
        JSONArray a = new JSONArray();
        try { for (Sub x : l) a.put(new JSONObject().put("f", x.feed).put("t", x.title).put("a", x.author).put("i", x.image)); } catch (Exception ignored) {}
        prefs(c).edit().putString("subs", a.toString()).apply();
        return !was;
    }

    static long pos(Context c, String key) { return prefs(c).getLong("p:" + key, 0); }
    static boolean played(Context c, String key) { return prefs(c).getBoolean("d:" + key, false); }

    static void setPos(Context c, String key, long ms) { prefs(c).edit().putLong("p:" + key, Math.max(0, ms)).apply(); }

    static void setPlayed(Context c, String key, boolean on) {
        SharedPreferences.Editor e = prefs(c).edit().putBoolean("d:" + key, on);
        if (on) e.putLong("p:" + key, 0);
        e.apply();
    }
}
