package de.firefree.player;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.json.JSONObject;

/** Book files in app storage (filesDir/books/<id>.<ext>): download with the Jellyfin login, offline cache, EPUB unpacking, reading position. */
final class BookStore {
    private BookStore() {}

    static final class Unsupported extends IOException { Unsupported(String ext) { super(ext); } }

    interface Progress { /** @return false to cancel */ boolean on(long done, long total); }

    private static boolean supported(String ext) { return ext.equals("epub") || ext.equals("pdf") || ext.equals("cbz"); }

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "books");
        d.mkdirs();
        return d;
    }

    /** The downloaded file of book `id`, or null. */
    static File cached(Context c, String id) {
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) if (f.isFile() && f.getName().startsWith(id + ".") && supported(ext(f.getName()))) return f;
        return null;
    }

    static String ext(String name) { int i = name.lastIndexOf('.'); return i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT); }

    static String title(Context c, String id) { return c.getSharedPreferences("jf", Context.MODE_PRIVATE).getString("book_title_" + id, ""); }

    static String pos(Context c, String id) { return c.getSharedPreferences("jf", Context.MODE_PRIVATE).getString("book_pos_" + id, null); }

    static void setPos(Context c, String id, String p) { c.getSharedPreferences("jf", Context.MODE_PRIVATE).edit().putString("book_pos_" + id, p).apply(); }

    /** Downloads book `id` (blocking, not on the UI thread). Same request rules as Downloads: Authorization header only, no redirects. */
    static File fetch(Jf jf, String id, Progress p) throws Exception {
        JSONObject info = new JSONObject(jf.http("GET", "/Items/" + id + "?userId=" + jf.user(), null, 15000));
        String path = info.optString("Path", ""), ext = ext(path);
        if (ext.isEmpty() || ext.length() > 5) ext = info.optString("Container", "").toLowerCase(Locale.ROOT);
        if (!supported(ext)) throw new Unsupported(ext);
        String name = DownloadLogic.fileName(id, ext);
        if (name == null) throw new IOException("ungültige Kennung");
        jf.prefs.edit().putString("book_title_" + id, info.optString("Name", "")).apply();

        File dir = dir(jf.ctx), part = new File(dir, name + ".part"), fin = new File(dir, name);
        HttpURLConnection c = (HttpURLConnection) new URL(Jf.base + "/Items/" + id + "/Download").openConnection();
        c.setInstanceFollowRedirects(false); // a redirect would carry the Authorization header to another host
        c.setConnectTimeout(8000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Authorization", jf.auth());
        c.setRequestProperty("Accept-Encoding", "identity");
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            long total = c.getContentLengthLong(), done = 0;
            try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(part)) {
                byte[] buf = new byte[32768];
                for (int n; (n = in.read(buf)) > 0; ) {
                    o.write(buf, 0, n);
                    done += n;
                    if (!p.on(done, total)) { part.delete(); return null; }
                }
            }
        } catch (Exception e) { part.delete(); throw e; }
        finally { c.disconnect(); }
        fin.delete();
        if (!part.renameTo(fin)) throw new IOException("rename failed");
        return fin;
    }

    /** Unpacks an EPUB once into filesDir/books/<id>/ (marker file = complete); returns that folder. */
    static File unpack(File epub, File out) throws IOException {
        File ok = new File(out, ".ok");
        if (ok.exists()) return out;
        deleteTree(out);
        out.mkdirs();
        String root = out.getCanonicalPath() + File.separator;
        long sum = 0;
        try (ZipFile z = new ZipFile(epub)) {
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                File f = new File(out, e.getName());
                if (!f.getCanonicalPath().startsWith(root)) throw new IOException("bad entry"); // "../" in a name must not write outside
                if (e.isDirectory()) { f.mkdirs(); continue; }
                f.getParentFile().mkdirs();
                try (InputStream in = z.getInputStream(e); OutputStream o = new FileOutputStream(f)) {
                    byte[] buf = new byte[16384];
                    for (int n; (n = in.read(buf)) > 0; ) {
                        if ((sum += n) > 600L << 20) throw new IOException("too big"); // zip bomb guard
                        o.write(buf, 0, n);
                    }
                }
            }
        }
        ok.createNewFile();
        return out;
    }

    private static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteTree(c);
        f.delete();
    }
}
