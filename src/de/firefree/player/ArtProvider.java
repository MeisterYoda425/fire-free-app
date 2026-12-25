package de.firefree.player;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cover art for Android Auto as content://de.firefree.player.art/<key>. Only addresses that AutoService registered are served
 * (no arbitrary fetch through this exported provider); the image is downloaded once into the cache folder. No token, no server address in the URI.
 */
public final class ArtProvider extends ContentProvider {
    static final String AUTH = "de.firefree.player.art";
    private static final ConcurrentHashMap<String, String> URLS = new ConcurrentHashMap<>();

    /** Registers an image address and returns the content URI Auto may load (null for null / non-http). */
    static String uri(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return null;
        String k = key(url);
        URLS.put(k, url);
        return "content://" + AUTH + "/" + k;
    }

    private static final ConcurrentHashMap<String, File> FILES = new ConcurrentHashMap<>();

    /** A file the app itself wrote (share picture, in the cache folder) as a content URI for the share sheet. */
    /** Writes the picture into the cache and opens Android's share sheet; call it off the UI thread. */
    static void share(android.app.Activity a, android.graphics.Bitmap bmp, String name, String title) {
        File dir = new File(a.getCacheDir(), "year");
        dir.mkdirs();
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        File f = new File(dir, name);
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o); } catch (Exception ex) { return; }
        a.runOnUiThread(() -> {
            if (a.isFinishing()) return;
            Uri u = file(f);
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND).setType("image/png").putExtra(android.content.Intent.EXTRA_STREAM, u);
            i.setClipData(android.content.ClipData.newRawUri("", u));
            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try { a.startActivity(android.content.Intent.createChooser(i, title)); } catch (Exception ignored) {}
        });
    }

    static Uri file(File f) {
        String k = key(f.getAbsolutePath() + f.lastModified());
        FILES.put(k, f);
        return Uri.parse("content://" + AUTH + "/" + k);
    }

    private static String key(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) { return Integer.toHexString(s.hashCode()); }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String k = uri.getLastPathSegment(), url = k == null ? null : URLS.get(k);
        File own = k == null ? null : FILES.get(k);
        if (own != null && own.exists()) return ParcelFileDescriptor.open(own, ParcelFileDescriptor.MODE_READ_ONLY);
        if (url == null) throw new FileNotFoundException();
        File dir = new File(getContext().getCacheDir(), "img"); // the app's picture cache: trimmed by Img, emptied by "Cache leeren"
        dir.mkdirs();
        File f = new File(dir, k);
        if (!f.exists()) {
            File tmp = new File(dir, k + ".tmp" + Thread.currentThread().getId()); // the car asks for one cover several times at once
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(6000); c.setReadTimeout(8000);
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] b = new byte[8192]; int n; long tot = 0;
                    while ((n = in.read(b)) > 0) { tot += n; if (tot > 3_000_000) throw new java.io.IOException("too big"); out.write(b, 0, n); }
                }
                if (!tmp.renameTo(f)) throw new java.io.IOException("rename");
            } catch (Exception e) { tmp.delete(); throw new FileNotFoundException(); }
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return FILES.containsKey(String.valueOf(u.getLastPathSegment())) ? "image/png" : "image/*"; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
