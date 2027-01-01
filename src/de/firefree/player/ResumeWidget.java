package de.firefree.player;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Home-screen widget "Weiterschauen": up to three titles of the phone's row, tap plays on. It draws from the stored row
 * (row_phresume.json); whoever writes or deletes that file calls update(). Pictures go in as bitmaps, never as addresses.
 */
public final class ResumeWidget extends AppWidgetProvider {
    private static final Executor ONE = Executors.newSingleThreadExecutor(); // in order: "signed out" is never overtaken by an older drawing

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { // placed, and every 30 minutes
        final PendingResult r = goAsync();
        final Context app = c.getApplicationContext();
        update(app); // the stored row at once
        Img.POOL.execute(() -> {
            fetch(app);
            ONE.execute(r::finish);
        });
    }

    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle o) { update(c); }

    /** The server has just taken a stop report. */
    static void played(Context c) {
        Context app = c.getApplicationContext();
        if (ids(app).length == 0) return;
        Img.POOL.execute(() -> fetch(app));
    }

    /** No Jf without a login: its constructor sets the shared server address, which signing out has just reset. */
    private static boolean signedIn(Context app) { return app.getSharedPreferences("jf", Context.MODE_PRIVATE).getString("token", null) != null; }

    private static void fetch(Context app) {
        try {
            if (!signedIn(app)) return;
            Jf jf = new Jf(app);
            if (jf.connected()) PhoneNextUp.fetch(jf); // writes the row, which draws the widget
        } catch (Exception ignored) { /* offline: the stored row stays */ }
    }

    static void update(Context c) {
        Context app = c.getApplicationContext();
        if (ids(app).length == 0) return; // no widget placed
        ONE.execute(() -> {
            try { draw(app); } catch (Exception ignored) {}
        });
    }

    private static int[] ids(Context app) {
        try {
            int[] ids = AppWidgetManager.getInstance(app).getAppWidgetIds(new ComponentName(app, ResumeWidget.class));
            return ids == null ? new int[0] : ids;
        } catch (Exception e) { return new int[0]; }
    }

    private static void draw(Context app) throws Exception {
        AppWidgetManager m = AppWidgetManager.getInstance(app);
        boolean in = signedIn(app);
        List<Jf.Item> l = new java.util.ArrayList<>();
        if (in) {
            java.io.File f = new Jf(app).cacheFile("phresume");
            if (f.exists()) l = Jf.parse(Jf.read(f));
        }
        for (int id : ids(app)) {
            int h = m.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT); // portrait
            int rows = rows(h);
            RemoteViews v = new RemoteViews(app.getPackageName(), R.layout.widget_resume);
            v.setViewVisibility(R.id.r_head, h > 0 && h < 110 ? View.GONE : View.VISIBLE);
            v.removeAllViews(R.id.r_list);
            v.setViewVisibility(R.id.r_empty, l.isEmpty() ? View.VISIBLE : View.GONE);
            v.setTextViewText(R.id.r_empty, in ? "Nichts angefangen" : "Nicht angemeldet");
            v.setOnClickPendingIntent(R.id.r_root, open(app, null, 0, 200));
            for (int i = 0; i < Math.min(rows, l.size()); i++) {
                Jf.Item it = l.get(i);
                RemoteViews row = new RemoteViews(app.getPackageName(), R.layout.widget_resume_row);
                boolean ep = it.isEpisode() && it.series != null;
                row.setTextViewText(R.id.r_title, ep ? it.series : it.name);
                row.setTextViewText(R.id.r_sub, ep ? "S" + it.season + ":E" + it.episode + " · " + it.name : it.year > 0 ? String.valueOf(it.year) : "Film");
                Jf.Pic pic = ep ? Jf.still(it, 320) : Jf.landscape(it, 320);
                row.setImageViewBitmap(R.id.r_pic, tile(Img.load(app, pic.url, new int[1])));
                row.setViewVisibility(R.id.r_bar, it.posTicks > 0 ? View.VISIBLE : View.INVISIBLE); // a next episode has no progress yet
                row.setProgressBar(R.id.r_bar, 100, (int) it.played, false);
                row.setOnClickPendingIntent(R.id.r_row, open(app, it.id, it.posTicks, 201 + i));
                v.addView(R.id.r_list, row);
            }
            if (signedIn(app) != in) return; // signed out while the pictures loaded: the next drawing is already queued
            m.updateAppWidget(id, v);
        }
    }

    /** Rows that fit a height in dp (header 40, row 62); 0 = the launcher has not said yet. */
    static int rows(int h) { return h <= 0 ? 2 : Math.max(1, Math.min(3, (h - 40) / 62)); }

    private static PendingIntent open(Context c, String id, long ticks, int code) {
        Intent i = new Intent(c, PhoneActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (id != null) i.setAction(MainActivity.OPEN).setData(Uri.parse("firefree-resume:" + id))
                .putExtra("id", id).putExtra("play", true).putExtra("resume", true).putExtra("startTicks", ticks);
        return PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 16:9, centre cut, rounded corners drawn in (RemoteViews cannot clip). No picture = a dark tile. */
    private static Bitmap tile(Bitmap src) {
        Bitmap out = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setColor(0xFF2A2A2C);
        cv.drawRoundRect(new RectF(0, 0, 192, 108), 16, 16, p);
        if (src == null) return out;
        int w = Math.min(src.getWidth(), src.getHeight() * 16 / 9), h = w * 9 / 16, x = (src.getWidth() - w) / 2, y = (src.getHeight() - h) / 2;
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN));
        cv.drawBitmap(src, new Rect(x, y, x + w, y + h), new Rect(0, 0, 192, 108), p);
        return out;
    }
}
