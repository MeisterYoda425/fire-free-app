package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Small line icons (Lucide style, 24-unit grid, round caps, 1.5 dp stroke) drawn with Path/Canvas: no bitmaps. */
final class IconView extends View {
    static final int PEOPLE = 0, SEARCH = 1, USER = 2, PLUS = 3, INFO = 4, PLAY = 5, CHECK = 6, HEART = 7, DOTS = 8, BACK = 9, RESET = 10, CHEVRON = 11, SHUFFLE = 12, GEAR = 13, NOTE = 14, SERVER = 15, SIGNAL = 16, ALARM = 17, HOUSE = 18;

    private int kind;
    private final float iconPx;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();
    private int color = 0xFFF0F0F2;

    /** iconDp = edge length of the 24-unit grid (the glyph itself fills about 20 of the 24 units). */
    IconView(Context c, int kind, float iconDp) {
        super(c);
        this.kind = kind;
        this.iconPx = Ui.dp(iconDp);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(Ui.dp(Dim.HAIR * 1.5f));
    }

    private boolean filled;

    void setKind(int k) { if (k != kind) { kind = k; invalidate(); } }
    void setColor(int c) { color = c; invalidate(); }
    /** Solid variant (favorite heart that is on). */
    void setFilled(boolean f) { if (f != filled) { filled = f; invalidate(); } }

    @Override
    protected void onDraw(Canvas c) {
        float s = iconPx / 24f;
        c.save();
        c.translate((getWidth() - iconPx) / 2f, (getHeight() - iconPx) / 2f);
        c.scale(s, s);
        // the stroke width is set in px for the scaled canvas: undo the scale so it stays 1.5 dp
        p.setStrokeWidth(Ui.dp(Dim.HAIR * 1.5f) / s);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        switch (kind) {
            case PEOPLE:
                c.drawCircle(9, 7, 4, p);
                path.reset();
                path.moveTo(2, 21); path.lineTo(2, 19); path.quadTo(2, 15, 6, 15); path.lineTo(12, 15); path.quadTo(16, 15, 16, 19); path.lineTo(16, 21);
                c.drawPath(path, p);
                path.reset();
                r.set(12, 3, 20, 11);
                path.arcTo(r, -90, 180);
                c.drawPath(path, p);
                path.reset();
                path.moveTo(22, 21); path.lineTo(22, 19); path.quadTo(22, 16, 19, 15.1f);
                c.drawPath(path, p);
                break;
            case HOUSE:
                path.reset();
                // a house with the tree of the Home Assistant logo
                path.moveTo(12, 3); path.lineTo(20.5f, 11); path.lineTo(20.5f, 20.5f); path.lineTo(3.5f, 20.5f); path.lineTo(3.5f, 11); path.close();
                path.moveTo(12, 20.5f); path.lineTo(12, 10); path.moveTo(12, 18.6f); path.lineTo(8.2f, 14.8f); path.moveTo(12, 16.4f); path.lineTo(15.8f, 12.6f);
                path.addCircle(12, 9.6f, 0.8f, Path.Direction.CW); path.addCircle(8, 14.4f, 0.8f, Path.Direction.CW); path.addCircle(16, 12.4f, 0.8f, Path.Direction.CW);
                c.drawPath(path, p);
                break;
            case SEARCH:
                c.drawCircle(11, 11, 7, p);
                c.drawLine(21, 21, 16.2f, 16.2f, p);
                break;
            case USER:
                c.drawCircle(12, 8, 4, p);
                path.reset();
                path.moveTo(4, 21); path.lineTo(4, 19); path.quadTo(4, 15, 8, 15); path.lineTo(16, 15); path.quadTo(20, 15, 20, 19); path.lineTo(20, 21);
                c.drawPath(path, p);
                break;
            case PLUS:
                c.drawLine(12, 5, 12, 19, p);
                c.drawLine(5, 12, 19, 12, p);
                break;
            case INFO:
                c.drawCircle(12, 12, 9, p);
                c.drawLine(12, 16.5f, 12, 11.5f, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(12, 8, 1f, p);
                break;
            case PLAY:
                p.setStyle(Paint.Style.FILL);
                path.reset();
                path.moveTo(7, 4.5f); path.lineTo(20, 12); path.lineTo(7, 19.5f); path.close();
                c.drawPath(path, p);
                break;
            case CHECK:
                path.reset();
                path.moveTo(4.5f, 12.5f); path.lineTo(9.5f, 17.5f); path.lineTo(19.5f, 6.5f);
                c.drawPath(path, p);
                break;
            case HEART:
                path.reset();
                path.moveTo(12, 20.5f);
                path.cubicTo(6, 16, 2.5f, 12.5f, 2.5f, 8.5f);
                path.cubicTo(2.5f, 5.5f, 4.8f, 3.5f, 7.5f, 3.5f);
                path.cubicTo(9.5f, 3.5f, 11, 4.5f, 12, 6);
                path.cubicTo(13, 4.5f, 14.5f, 3.5f, 16.5f, 3.5f);
                path.cubicTo(19.2f, 3.5f, 21.5f, 5.5f, 21.5f, 8.5f);
                path.cubicTo(21.5f, 12.5f, 18, 16, 12, 20.5f);
                path.close();
                if (filled) p.setStyle(Paint.Style.FILL_AND_STROKE);
                c.drawPath(path, p);
                break;
            case DOTS:
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(5, 12, 1.5f, p);
                c.drawCircle(12, 12, 1.5f, p);
                c.drawCircle(19, 12, 1.5f, p);
                break;
            case BACK:
                path.reset();
                path.moveTo(14.5f, 5); path.lineTo(7.5f, 12); path.lineTo(14.5f, 19);
                c.drawPath(path, p);
                break;
            case CHEVRON:
                path.reset();
                path.moveTo(9.5f, 5); path.lineTo(16.5f, 12); path.lineTo(9.5f, 19);
                c.drawPath(path, p);
                break;
            case SHUFFLE:
                path.reset();
                path.moveTo(3, 7); path.lineTo(7, 7); path.cubicTo(12, 7, 12, 17, 17, 17); path.lineTo(21, 17);
                path.moveTo(3, 17); path.lineTo(7, 17); path.cubicTo(9, 17, 10, 15.5f, 10.8f, 14);
                path.moveTo(13.2f, 10); path.cubicTo(14, 8.5f, 15, 7, 17, 7); path.lineTo(21, 7);
                path.moveTo(18, 4); path.lineTo(21, 7); path.lineTo(18, 10);
                path.moveTo(18, 14); path.lineTo(21, 17); path.lineTo(18, 20);
                c.drawPath(path, p);
                break;
            case GEAR: // ring, hub and eight short teeth
                c.drawCircle(12, 12, 3, p);
                c.drawCircle(12, 12, 7, p);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    float cx = (float) Math.cos(a), sy = (float) Math.sin(a);
                    c.drawLine(12 + 7 * cx, 12 + 7 * sy, 12 + 9.6f * cx, 12 + 9.6f * sy, p);
                }
                break;
            case NOTE: // beamed note (Lucide "music")
                path.reset();
                path.moveTo(9, 18); path.lineTo(9, 5); path.lineTo(21, 3); path.lineTo(21, 16);
                c.drawPath(path, p);
                c.drawCircle(6, 18, 3, p);
                c.drawCircle(18, 16, 3, p);
                break;
            case SERVER: // two stacked rack units with status dots
                c.drawRoundRect(3, 3.5f, 21, 10, 2, 2, p);
                c.drawRoundRect(3, 14, 21, 20.5f, 2, 2, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(7, 6.75f, 1, p);
                c.drawCircle(7, 17.25f, 1, p);
                break;
            case SIGNAL: // four rising bars (cellular)
                c.drawLine(5, 20, 5, 16, p);
                c.drawLine(10, 20, 10, 12, p);
                c.drawLine(15, 20, 15, 8, p);
                c.drawLine(20, 20, 20, 4, p);
                break;
            case ALARM: // clock face, hands and two bells
                c.drawCircle(12, 13.5f, 7.5f, p);
                path.reset();
                path.moveTo(12, 9.5f); path.lineTo(12, 13.5f); path.lineTo(15, 15.5f);
                c.drawPath(path, p);
                c.drawLine(3, 6, 6.5f, 3, p);
                c.drawLine(21, 6, 17.5f, 3, p);
                break;
            case RESET:
                r.set(4, 4, 20, 20);
                c.drawArc(r, -60, -290, false, p);
                path.reset();
                path.moveTo(16.5f, 1.5f); path.lineTo(16.5f, 5.5f); path.lineTo(12.5f, 5.5f);
                c.drawPath(path, p);
                break;
            default:
        }
        c.restore();
    }
}
