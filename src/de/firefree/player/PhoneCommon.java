package de.firefree.player;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.widget.ListView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Helpers shared by the phone's music screens: playlist mosaic, scroll to top, prebuffering. */
final class PhoneCommon {
    private PhoneCommon() {}

    static void scrollTop(ListView lv) {
        if (lv.getFirstVisiblePosition() > 20) lv.setSelection(0); else lv.smoothScrollToPosition(0); // a long way would crawl
    }

    // ---- playlist mosaic: 2 x 2 of its first covers, composed once
    /** Composed mosaics, capped at 12 MB (two columns of big cards would otherwise keep every playlist's picture forever). */
    private static final android.util.LruCache<String, Bitmap> MOSAICS = new android.util.LruCache<String, Bitmap>(12 << 20) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };

    /** Mosaic of FfCovers (see PhoneMusic.withCovers); without covers the playlist's own picture, if it has one. */
    static void mosaic(android.app.Activity a, RoundImage into, JSONObject pl, int sizeDp) {
        JSONArray cv = pl.optJSONArray("FfCovers");
        String key = pl.optString("Id") + sizeDp;
        Bitmap have = MOSAICS.get(key);
        into.setTag(key);
        if (have != null) { into.set(have, false); return; }
        into.set(null, false);
        if (cv == null || cv.length() == 0) {
            Jf.Item it = Jf.item(pl);
            if (it.primaryTag != null) Img.into(into, MusicUi.pic(it, sizeDp * 2));
            return;
        }
        int n = Math.min(4, cv.length()), px = Ui.dp(sizeDp), half = px / 2; // `got` holds 4 (PH-54)
        final Bitmap[] got = new Bitmap[4];
        final int[] left = {n};
        for (int i = 0; i < n; i++) {
            final int k = i;
            JSONArray c = cv.optJSONArray(i);
            if (c == null) c = new JSONArray();
            String url = Jf.img(new Jf.Item(), c.optString(0), "Primary", c.optString(1), "maxHeight=" + half).url;
            Img.get(a, url, b -> {
                got[k] = b;
                if (--left[0] > 0) return;
                Bitmap out = Bitmap.createBitmap(px, px, Bitmap.Config.RGB_565);
                Canvas cvs = new Canvas(out);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                int gap = Math.max(1, Ui.dp(1));
                for (int j = 0; j < 4; j++) {
                    Bitmap src = got[n == 1 ? 0 : j % n];
                    if (src == null) continue;
                    int x = (j % 2) * half, y = (j / 2) * half;
                    cvs.drawBitmap(src, new android.graphics.Rect(0, 0, src.getWidth(), src.getHeight()),
                            new android.graphics.Rect(x + (j % 2 == 1 ? gap : 0), y + (j / 2 == 1 ? gap : 0), x + half - (j % 2 == 0 ? gap : 0), y + half - (j / 2 == 0 ? gap : 0)), p);
                }
                MOSAICS.put(key, out);
                if (key.equals(into.getTag())) into.set(out, true);
            });
        }
    }

    // ---- prebuffering
    private static final ExecutorService PRE = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-prebuffer"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); return t; });

    /**
     * ~2.5 s after the app started (PhoneActivity.build): track lists and first covers of the ~20 most recently used playlists / albums.
     * Without Wi-Fi only the first 8 (lists and covers). Anything younger than 10 minutes is skipped.
     */
    static void prebuffer(PhoneActivity a) {
        if (a.isDestroyed() || a.jf == null || !a.jf.connected()) return;
        final boolean wifi = DataCache.Droid.unmetered(a.jf.ctx);
        PRE.execute(() -> {
            long t0 = SystemClock.uptimeMillis();
            int n = 0;
            try {
                MusicApi api = new MusicApi(a.jf);
                DataCache dc = api.dc();
                List<JSONObject> lists = MusicApi.parse(dc.get(api.key("m", "m_lists")) == null ? "" : dc.get(api.key("m", "m_lists")));
                if (lists.isEmpty()) lists = api.playlists(PhoneMusic.LISTS_MAX);
                List<JSONObject> cand = new ArrayList<>();
                List<JSONObject> albums = MusicApi.parse(dc.get(api.key("m", "m_albums")) == null ? "" : dc.get(api.key("m", "m_albums")));
                for (JSONObject o : lists) { try { o.put("FfKind", PhoneAlbum.PLAYLIST); } catch (Exception ignored) {} cand.add(o); }
                for (JSONObject o : albums) { try { o.put("FfKind", PhoneAlbum.ALBUM); } catch (Exception ignored) {} if (PhoneMusic.played(a.jf, o) > 0) cand.add(o); } // an unplayed album is no candidate
                Collections.sort(cand, (x, y) -> Long.compare(PhoneMusic.recency(a.jf, y), PhoneMusic.recency(a.jf, x)));
                for (int c = 0; c < cand.size() && c < (wifi ? 20 : 8); c++) {
                    if (a.isDestroyed()) return;
                    JSONObject o = cand.get(c);
                    int kind = o.optInt("FfKind");
                    String id = o.optString("Id"), k = api.pageKey(kind, id);
                    if (!dc.fresh(k, 10 * 60_000L)) { dc.put(k, api.pageJson(kind, id)); n++; Thread.sleep(150); }
                    if (kind == PhoneAlbum.ALBUM) { String u = MusicUi.pic(Jf.item(o), 520).url; if (u != null) Img.get(a, u, b -> {}); continue; }
                    String json = dc.get(k);
                    if (json == null) continue;
                    List<JSONObject> t = MusicApi.items(new JSONObject(json).optJSONArray("t"));
                    for (int i = 0; i < t.size() && i < 8; i++) { String url = MusicUi.pic(Jf.item(t.get(i)), 88).url; if (url != null) Img.get(a, url, b -> {}); }
                }
            } catch (Exception ignored) {}
            DataCache.note("prebuffer", "lists" + n, SystemClock.uptimeMillis() - t0);
        });
    }
}
