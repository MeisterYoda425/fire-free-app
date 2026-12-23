package de.firefree.player;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * The one glass material of the app (phone and TV), modelled on the frosted grey of Apple TV: semi-transparent #2A2A2E, a faint
 * sheen that fades out downwards and a rim that is brightest along the top edge. No real blur (a live blur costs a full-screen
 * pass per frame on a Fire TV); over a picture the translucency reads as glass, over black as the calm tvOS grey.
 * Everything is drawn from two shaders built once per size change, so a glass bar costs no more than a rounded rectangle.
 */
final class Glass extends Drawable {
    /** Bars, pills, round buttons, the mini player: #2A2A2E at 72 %. */
    static final int FILL = 0xB82A2A2E;
    /** Sheets, menus and dialogs carry text lists over busy content: same grey, nearly opaque. */
    static final int FILL_SHEET = 0xF2242427;
    /** Rim at the top edge (8 % white) and along the sides/bottom (4 %). */
    static final int HI = 0x14FFFFFF, RIM = 0x0AFFFFFF;
    /** Sheen inside, at the top. */
    static final int SHEEN = 0x0CFFFFFF;
    /** Pressed / focused row inside a glass panel. */
    static final int ROW_ON = 0x1AFFFFFF;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), sheen = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] radii; // px, 8 values (x/y per corner); null = oval
    private final boolean bottomLineOnly;
    private final Path path = new Path(), line = new Path();
    private final RectF r = new RectF();
    private int alpha = 255;
    private final int baseFill;

    private Glass(int color, float[] radii, boolean bottomLineOnly) {
        this.radii = radii;
        this.bottomLineOnly = bottomLineOnly;
        fill.setColor(color);
        baseFill = fill.getAlpha();
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1, Ui.dp(1) / 2f + .5f));
    }

    /** Rounded glass, all corners radiusDp (a pill: height / 2). */
    static Glass panel(float radiusDp) { float p = Ui.dp(radiusDp); return new Glass(FILL, new float[] {p, p, p, p, p, p, p, p}, false); }

    /** Pill of the given height in dp. */
    static Glass pill(float heightDp) { return panel(heightDp / 2f); }

    /** Phone tab bar and mini player: nearly opaque, titles scrolling under them must not show through. */
    static Glass dock(float heightDp) { return menu(heightDp / 2f); }

    /** Black fade behind floating controls: solid at one edge, gone at the other, no visible border. */
    static Drawable fade(boolean top) {
        return new android.graphics.drawable.GradientDrawable(top ? android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM
                : android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, top ? new int[] {0xE6000000, 0xE6000000, 0xE6000000, 0xCC000000, 0} // dark over the whole bar, soft only below it
                : new int[] {0xE6000000, 0xE6000000, 0x99000000, 0});
    }

    /** Round glass button. */
    static Glass circle() { return new Glass(FILL, null, false); }

    /** Sheet from the bottom: top corners rounded, nearly opaque. */
    static Glass sheet(float radiusDp) { float p = Ui.dp(radiusDp); return new Glass(FILL_SHEET, new float[] {p, p, p, p, 0, 0, 0, 0}, false); }

    /** Menu / dialog panel: all corners, nearly opaque. */
    static Glass menu(float radiusDp) { float p = Ui.dp(radiusDp); return new Glass(FILL_SHEET, new float[] {p, p, p, p, p, p, p, p}, false); }

    /** Full-width bar under the status bar: no corners, only a hairline along the bottom edge. */
    static Glass bar() { return new Glass(FILL, new float[8], true); }

    @Override protected void onBoundsChange(Rect b) {
        r.set(b);
        path.reset();
        if (radii == null) path.addOval(r, Path.Direction.CW); else path.addRoundRect(r, radii, Path.Direction.CW);
        float h = Math.max(1, b.height());
        sheen.setShader(new LinearGradient(0, b.top, 0, b.top + h * .6f, SHEEN, 0, Shader.TileMode.CLAMP));
        if (bottomLineOnly) {
            line.reset();
            float y = b.bottom - rim.getStrokeWidth() / 2f;
            line.moveTo(b.left, y);
            line.lineTo(b.right, y);
            rim.setShader(null);
            rim.setColor(HI);
        } else {
            float s = rim.getStrokeWidth() / 2f;
            r.inset(s, s);
            line.reset();
            if (radii == null) line.addOval(r, Path.Direction.CW); else line.addRoundRect(r, radii, Path.Direction.CW);
            rim.setShader(new LinearGradient(0, b.top, 0, b.top + Math.min(h, Ui.dp(24)), HI, RIM, Shader.TileMode.CLAMP));
        }
    }

    @Override public void draw(Canvas c) {
        if (getBounds().isEmpty()) return;
        c.drawPath(path, fill);
        c.drawPath(path, sheen);
        c.drawPath(line, rim);
    }

    @Override public void setAlpha(int a) {
        if (a == alpha) return;
        alpha = a;
        fill.setAlpha(Math.round(baseFill * a / 255f));
        sheen.setAlpha(a);
        rim.setAlpha(a);
        invalidateSelf();
    }


    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter cf) { fill.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override public void getOutline(android.graphics.Outline o) {
        Rect b = getBounds();
        if (radii == null) o.setOval(b);
        else if (radii[0] == radii[4]) o.setRoundRect(b, radii[0]);
        else o.setRect(b);
    }
}
