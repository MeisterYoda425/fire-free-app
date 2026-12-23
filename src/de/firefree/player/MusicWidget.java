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
import android.graphics.RectF;
import android.os.Build;
import android.widget.RemoteViews;

/** Home-screen widget: cover, title, artist, prev / play-pause / next. Call MusicWidget.update(ctx) when the track or play state changes. */
public final class MusicWidget extends AppWidgetProvider {
    private static Bitmap lastSrc, lastRound; // the rounded copy is only redrawn when the cover changes

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { update(c); }

    @Override public void onEnabled(Context c) { update(c); }

    static void update(Context c) {
        try {
            Context app = c.getApplicationContext();
            AppWidgetManager m = AppWidgetManager.getInstance(app);
            int[] ids = m.getAppWidgetIds(new ComponentName(app, MusicWidget.class));
            if (ids == null || ids.length == 0) return; // no widget placed: nothing to do (cheap, called on every state change)
            AudioPlayer p = AudioPlayer.peek();
            AudioPlayer.Track t = p == null ? null : p.current();
            RemoteViews v = new RemoteViews(app.getPackageName(), R.layout.widget_music);
            v.setTextViewText(R.id.w_title, t == null ? "Fire Free" : t.title);
            String who = t == null ? "Nichts spielt" : t.isBook() && t.artist.isEmpty() ? t.album : t.artist;
            v.setTextViewText(R.id.w_artist, who);
            v.setImageViewBitmap(R.id.w_cover, round(p == null ? null : p.cover()));
            v.setImageViewResource(R.id.w_play, p != null && p.wantsPlay() ? R.drawable.ic_w_pause : R.drawable.ic_w_play);
            v.setOnClickPendingIntent(R.id.w_prev, act(app, AudioService.A_PREV, 101));
            v.setOnClickPendingIntent(R.id.w_play, act(app, AudioService.A_TOGGLE, 102));
            v.setOnClickPendingIntent(R.id.w_next, act(app, AudioService.A_NEXT, 103));
            Intent open = new Intent(app, PhoneActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("openNowPlaying", true);
            PendingIntent pi = PendingIntent.getActivity(app, 104, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            v.setOnClickPendingIntent(R.id.w_root, pi);
            v.setOnClickPendingIntent(R.id.w_cover, pi);
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }

    /** Same intents as the media notification (AudioService actions). */
    private static PendingIntent act(Context c, String a, int code) {
        Intent i = new Intent(c, AudioService.class).setAction(a);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return Build.VERSION.SDK_INT >= 26 ? PendingIntent.getForegroundService(c, code, i, fl) : PendingIntent.getService(c, code, i, fl);
    }

    /** RemoteViews cannot clip to an outline, so the corners are drawn into the bitmap. No cover = a dark tile. */
    private static Bitmap round(Bitmap src) {
        if (src != null && src == lastSrc && lastRound != null) return lastRound;
        int n = 160;
        Bitmap out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF r = new RectF(0, 0, n, n);
        if (src == null) { pt.setColor(0xFF2A2A2C); cv.drawRoundRect(r, 24, 24, pt); }
        else {
            int s = Math.min(src.getWidth(), src.getHeight());
            android.graphics.Rect from = new android.graphics.Rect((src.getWidth() - s) / 2, (src.getHeight() - s) / 2, (src.getWidth() + s) / 2, (src.getHeight() + s) / 2);
            cv.drawRoundRect(r, 24, 24, pt);
            pt.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN));
            cv.drawBitmap(src, from, r, pt);
        }
        lastSrc = src;
        lastRound = out;
        return out;
    }
}
