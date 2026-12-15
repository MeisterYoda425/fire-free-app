package de.firefree.player;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

/**
 * Focus look for every focusable view: scale up (ViewPropertyAnimator) and a 2 dp white ring drawn as the view's
 * foreground. No clipToOutline, no elevation, no shadow: the ring is one stroked round-rect.
 */
final class Focus {
    static final float SCALE = Dim.FOCUS_SCALE;
    static final int MS = 160;
    /** Ring and scale appear only after the first D-pad key (like the preview's .kb class); set by MainActivity. */
    static boolean kb;

    private Focus() {}

    /** Makes `v` focusable + clickable with the focus look. radiusDp = corner radius of the ring (>= half the height = pill). */
    static void make(View v, float radiusDp, float scale, boolean ring) {
        v.setFocusable(true);
        v.setClickable(true);
        Ring r = new Ring(radiusDp);
        if (ring) v.setForeground(r);
        v.setOnFocusChangeListener((x, has) -> {
            boolean look = has && kb;
            r.on = look;
            if (look) unclip(x);
            x.invalidate();
            x.animate().scaleX(look ? scale : 1f).scaleY(look ? scale : 1f).setDuration(MS).start();
        });
    }

    /** Re-applies the look to the focused view (the first arrow key switches it on). */
    static void refresh(View v) {
        if (v == null || v.getOnFocusChangeListener() == null) return;
        v.getOnFocusChangeListener().onFocusChange(v, v.isFocused());
    }

    static void make(View v, float radiusDp) { make(v, radiusDp, SCALE, true); }

    /** A focused card grows by SCALE: every parent up to the page scroller must let it draw past its own bounds, else the row
     *  cuts the top of the ring and the round corners off ("looks strangely cut out"). The vertical page scroller keeps clipping. */
    static void unclip(View v) {
        android.view.ViewParent p = v.getParent();
        for (int i = 0; i < 8 && p instanceof android.view.ViewGroup; i++, p = p.getParent()) {
            if (p instanceof android.widget.ScrollView) break;
            android.view.ViewGroup g = (android.view.ViewGroup) p;
            if (g.getClipChildren()) g.setClipChildren(false);
            if (g.getClipToPadding()) g.setClipToPadding(false);
        }
    }

    /** Cheap drawn ring: only the stroke, inside the bounds, so it needs no clipping. */
    static final class Ring extends Drawable {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final float radius, w;
        boolean on;

        Ring(float radiusDp) {
            radius = Ui.dp(radiusDp);
            w = Ui.dp(Dim.RING);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(w);
            p.setColor(0xFFFFFFFF);
        }

        @Override public void draw(Canvas c) {
            if (!on) return;
            r.set(getBounds());
            r.inset(w / 2f, w / 2f);
            c.drawRoundRect(r, radius, radius, p);
        }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
