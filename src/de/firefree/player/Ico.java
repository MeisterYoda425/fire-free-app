package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Transport, list and video-player (OSD) icons (24-unit grid, drawn with Path; no bitmaps). Same look as IconView. */
final class Ico extends View {
    static final int PLAY = 0, PAUSE = 1, PREV = 2, NEXT = 3, SHUFFLE = 4, REPEAT = 5, REPEAT_ONE = 6, GRID = 7, LIST = 8,
            PLUS = 9, CHECK = 10, DOWN = 11, BACK = 12, FWD = 13, LEFT = 14;
    /** Video player OSD (thinner 1.6 stroke, see osd()). */
    static final int CC = 20, REW = 21, FWD10 = 22, SPEED = 23, CHAPTERS = 24, SOUND = 25, SLIDERS = 26, OSD_PLAY = 27, OSD_PAUSE = 28,
            VOLUME = 29, FULL = 30, SHRINK = 31, SEARCH = 32, EPISODES = 33, MORE = 34, SMART = 35;

    private int kind;
    private final float iconPx;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();
    private int color = 0xFFF0F0F2;
    private float stroke = 1.8f;
    private String label = "";

    Ico(Context c, int kind, float iconDp) {
        super(c);
        this.kind = kind;
        iconPx = Ui.dp(iconDp);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
    }

    /** An OSD icon: 1.6 dp stroke. */
    static Ico osd(Context c, int kind, float iconDp) {
        Ico i = new Ico(c, kind, iconDp);
        i.stroke = 1.6f;
        return i;
    }

    void setColor(int c) { if (c != color) { color = c; invalidate(); } }
    void setKind(int k) { if (k != kind) { kind = k; invalidate(); } }
    /** Number inside BACK/FWD ("15", "30"). */
    void setLabel(String s) { label = s; invalidate(); }

    private void fill() { p.setStyle(Paint.Style.FILL); }

    @Override
    protected void onDraw(Canvas c) {
        float s = iconPx / 24f;
        c.save();
        c.translate((getWidth() - iconPx) / 2f, (getHeight() - iconPx) / 2f);
        c.scale(s, s);
        p.setStrokeWidth(Ui.dp(stroke) / s); // stays the same dp whatever the scale
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        path.reset();
        switch (kind) {
            case PLAY:
                fill();
                path.moveTo(7, 4.5f); path.lineTo(20, 12); path.lineTo(7, 19.5f); path.close();
                c.drawPath(path, p);
                break;
            case PAUSE:
                fill();
                r.set(6, 4.5f, 10, 19.5f); c.drawRoundRect(r, 1, 1, p);
                r.set(14, 4.5f, 18, 19.5f); c.drawRoundRect(r, 1, 1, p);
                break;
            case PREV:
                fill();
                r.set(5, 5, 7.2f, 19); c.drawRoundRect(r, 1, 1, p);
                path.moveTo(19, 5.5f); path.lineTo(9, 12); path.lineTo(19, 18.5f); path.close();
                c.drawPath(path, p);
                break;
            case NEXT:
                fill();
                r.set(16.8f, 5, 19, 19); c.drawRoundRect(r, 1, 1, p);
                path.moveTo(5, 5.5f); path.lineTo(15, 12); path.lineTo(5, 18.5f); path.close();
                c.drawPath(path, p);
                break;
            case SMART: // the shuffle arrows with a spark
                path.moveTo(12, 1.5f); path.lineTo(13, 4); path.lineTo(15.5f, 5); path.lineTo(13, 6); path.lineTo(12, 8.5f); path.lineTo(11, 6); path.lineTo(8.5f, 5); path.lineTo(11, 4); path.close();
                c.drawPath(path, p);
                path.reset(); // and on with the arrows
            case SHUFFLE:
                path.moveTo(3, 7); path.lineTo(7, 7); path.cubicTo(13, 7, 11, 17, 17, 17); path.lineTo(20, 17);
                c.drawPath(path, p);
                path.reset();
                path.moveTo(3, 17); path.lineTo(7, 17); path.cubicTo(9, 17, 9.8f, 15.2f, 10.6f, 13.6f);
                c.drawPath(path, p);
                path.reset();
                path.moveTo(13.4f, 10.4f); path.cubicTo(14.2f, 8.8f, 15, 7, 17, 7); path.lineTo(20, 7);
                c.drawPath(path, p);
                arrow(c, 17.5f, 4.5f, 20.5f, 7, 17.5f, 9.5f);
                arrow(c, 17.5f, 14.5f, 20.5f, 17, 17.5f, 19.5f);
                break;
            case REPEAT:
            case REPEAT_ONE:
                path.moveTo(4, 11); path.lineTo(4, 10); path.quadTo(4, 7, 7, 7); path.lineTo(19, 7);
                c.drawPath(path, p);
                path.reset();
                path.moveTo(20, 13); path.lineTo(20, 14); path.quadTo(20, 17, 17, 17); path.lineTo(5, 17);
                c.drawPath(path, p);
                arrow(c, 16.5f, 4, 19.5f, 7, 16.5f, 10);
                arrow(c, 7.5f, 14, 4.5f, 17, 7.5f, 20);
                if (kind == REPEAT_ONE) {
                    p.setStrokeWidth(Ui.dp(stroke - .4f) / s); // a bit finer than the icon stroke
                    c.drawLine(12, 9.8f, 12, 14.4f, p);
                    c.drawLine(10.8f, 10.6f, 12, 9.8f, p);
                }
                break;
            case GRID:
                for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++) {
                    r.set(4 + i * 9, 4 + j * 9, 11 + i * 9, 11 + j * 9);
                    c.drawRoundRect(r, 1.6f, 1.6f, p);
                }
                break;
            case LIST:
                for (int i = 0; i < 3; i++) {
                    c.drawLine(9, 6 + i * 6, 20, 6 + i * 6, p);
                    c.drawPoint(4.5f, 6 + i * 6, p);
                }
                break;
            case PLUS:
                c.drawLine(12, 5, 12, 19, p);
                c.drawLine(5, 12, 19, 12, p);
                break;
            case CHECK:
                path.moveTo(5, 12.5f); path.lineTo(10, 17.5f); path.lineTo(19.5f, 7);
                c.drawPath(path, p);
                break;
            case DOWN:
                path.moveTo(6, 9.5f); path.lineTo(12, 15.5f); path.lineTo(18, 9.5f);
                c.drawPath(path, p);
                break;
            case LEFT:
                path.moveTo(15, 5); path.lineTo(8, 12); path.lineTo(15, 19);
                c.drawPath(path, p);
                break;
            case BACK:
            case FWD: { // circular arrow with the seconds inside
                boolean f = kind == FWD;
                r.set(4, 4.5f, 20, 20.5f);
                path.arcTo(r, f ? -60 : 240, f ? 300 : -300);
                c.drawPath(path, p);
                if (f) arrow(c, 14, 1.8f, 17.2f, 4.8f, 14, 7.8f);
                else arrow(c, 10, 1.8f, 6.8f, 4.8f, 10, 7.8f);
                break;
            }
            case CC:
                r.set(3, 5, 21, 19); c.drawRoundRect(r, 3, 3, p);
                c.drawLine(7, 12, 10, 12, p); c.drawLine(13, 12, 17, 12, p); c.drawLine(7, 15.5f, 13, 15.5f, p);
                break;
            case REW:
                r.set(5, 5, 19, 19);
                path.arcTo(r, 180, -313.3f); c.drawPath(path, p);
                path.reset(); path.moveTo(4, 4); path.lineTo(4, 8); path.lineTo(8, 8); c.drawPath(path, p);
                ten(c);
                break;
            case FWD10:
                r.set(5, 5, 19, 19);
                path.arcTo(r, 0, 313.3f); c.drawPath(path, p);
                path.reset(); path.moveTo(20, 4); path.lineTo(20, 8); path.lineTo(16, 8); c.drawPath(path, p);
                ten(c);
                break;
            case SPEED:
                r.set(4, 9, 20, 25);
                path.arcTo(r, 180, 180); c.drawPath(path, p);
                c.drawLine(12, 17, 16, 12, p);
                break;
            case CHAPTERS:
                r.set(3, 5, 10, 11); c.drawRoundRect(r, 1.5f, 1.5f, p);
                r.set(3, 14, 10, 20); c.drawRoundRect(r, 1.5f, 1.5f, p);
                c.drawLine(13, 8, 21, 8, p); c.drawLine(13, 17, 21, 17, p);
                break;
            case SOUND:
                c.drawLine(4, 12, 6, 12, p); c.drawLine(8, 8, 8, 16, p); c.drawLine(12, 5, 12, 19, p); c.drawLine(16, 8, 16, 16, p); c.drawLine(20, 12, 20.01f, 12, p);
                break;
            case SLIDERS:
                c.drawLine(4, 7, 9, 7, p); c.drawLine(19, 7, 20, 7, p); c.drawLine(4, 12, 7, 12, p); c.drawLine(13, 12, 20, 12, p);
                c.drawLine(4, 17, 11, 17, p); c.drawLine(21, 17, 21.01f, 17, p);
                c.drawCircle(16, 7, 2, p); c.drawCircle(10, 12, 2, p); c.drawCircle(18, 17, 2, p);
                break;
            case OSD_PLAY:
                fill();
                path.moveTo(7, 4.5f); path.lineTo(20, 12); path.lineTo(7, 19.5f); path.close(); c.drawPath(path, p);
                break;
            case OSD_PAUSE:
                fill();
                r.set(6.5f, 5, 10, 19); c.drawRoundRect(r, 1, 1, p);
                r.set(14, 5, 17.5f, 19); c.drawRoundRect(r, 1, 1, p);
                break;
            case VOLUME:
                path.moveTo(4, 10); path.lineTo(4, 14); path.lineTo(7, 14); path.lineTo(12, 18); path.lineTo(12, 6); path.lineTo(7, 10); path.close(); c.drawPath(path, p);
                r.set(12, 8, 20, 16); c.drawArc(r, -50, 100, false, p);
                r.set(10.5f, 4, 26.5f, 20); c.drawArc(r, -50, 100, false, p);
                break;
            case FULL:
                corner(c, 4, 9, 4, 4, 9, 4); corner(c, 20, 9, 20, 4, 15, 4); corner(c, 4, 15, 4, 20, 9, 20); corner(c, 20, 15, 20, 20, 15, 20);
                break;
            case SHRINK:
                corner(c, 9, 4, 9, 9, 4, 9); corner(c, 15, 4, 15, 9, 20, 9); corner(c, 9, 20, 9, 15, 4, 15); corner(c, 15, 20, 15, 15, 20, 15);
                break;
            case SEARCH:
                c.drawCircle(11, 11, 6.5f, p); c.drawLine(16, 16, 21, 21, p);
                break;
            case EPISODES: // stacked cards: a front card and two edges behind it
                r.set(3, 9, 21, 20); c.drawRoundRect(r, 2, 2, p);
                c.drawLine(5, 6, 19, 6, p); c.drawLine(7.5f, 3.5f, 16.5f, 3.5f, p);
                break;
            case MORE:
                fill();
                c.drawCircle(5.5f, 12, 1.6f, p); c.drawCircle(12, 12, 1.6f, p); c.drawCircle(18.5f, 12, 1.6f, p);
                break;
            default:
        }
        if ((kind == BACK || kind == FWD) && !label.isEmpty()) {
            tp.setColor(color);
            tp.setTextSize(7.5f);
            c.drawText(label, 12, 15, tp);
        }
        c.restore();
    }

    private void corner(Canvas c, float x1, float y1, float x2, float y2, float x3, float y3) {
        path.reset(); path.moveTo(x1, y1); path.lineTo(x2, y2); path.lineTo(x3, y3); c.drawPath(path, p);
    }

    /** The "10" inside the 10-second arrows: a 1 and a 0. */
    private void ten(Canvas c) {
        if (!label.isEmpty()) { tp.setColor(color); tp.setTextSize(7.5f); c.drawText(label, 12, 15, tp); return; }
        c.drawLine(10, 10, 10, 15, p);
        path.reset(); path.moveTo(13, 10); path.lineTo(15, 10); path.lineTo(15, 15); path.lineTo(13, 15); path.close();
        c.drawPath(path, p);
    }

    /** Open arrow head: three points a-b-c drawn as a polyline. */
    private void arrow(Canvas c, float ax, float ay, float bx, float by, float cx, float cy) {
        c.drawLine(ax, ay, bx, by, p);
        c.drawLine(bx, by, cx, cy, p);
    }
}
