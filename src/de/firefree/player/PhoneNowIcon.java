package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Line icons of the phone music screens that Ico does not have (24 grid, stroke 1.8, like the symbols of the preview). */
final class PhoneNowIcon extends View {
    static final int DOTS = 0, LYRICS = 1, VIZ = 2, QUEUE = 3, INFO = 4, CLOSE = 5, BOOK = 6,
            HEART = 7, ALBUM = 8, ARTIST = 9, RADIO = 10, TIMER = 11, NEXT_UP = 12, HANDLE = 13, PLUS = 14, CHECK = 15, CAST = 16, SPEED = 17, EQ = 18, VIDEO = 19;

    private int kind;
    private final float iconPx;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private int color = 0xFFF0F0F2;
    private boolean filled;

    PhoneNowIcon(Context c, int kind, float iconDp) {
        super(c);
        this.kind = kind;
        iconPx = Ui.dp(iconDp);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
    }

    void setColor(int c) { if (c != color) { color = c; invalidate(); } }
    /** Solid variant (the favourite heart that is on). */
    void setFilled(boolean f) { if (f != filled) { filled = f; invalidate(); } }

    @Override
    protected void onDraw(Canvas c) {
        float s = iconPx / 24f;
        c.save();
        c.translate((getWidth() - iconPx) / 2f, (getHeight() - iconPx) / 2f);
        c.scale(s, s);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f);
        path.reset();
        switch (kind) {
            case DOTS:
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(5, 12, 1.5f, p);
                c.drawCircle(12, 12, 1.5f, p);
                c.drawCircle(19, 12, 1.5f, p);
                break;
            case LYRICS:
                path.moveTo(5, 3); path.lineTo(19, 3); path.quadTo(21, 3, 21, 5); path.lineTo(21, 15); path.quadTo(21, 17, 19, 17);
                path.lineTo(7, 17); path.lineTo(3, 21); path.lineTo(3, 5); path.quadTo(3, 3, 5, 3); path.close();
                c.drawPath(path, p);
                break;
            case VIZ:
                c.drawLine(4, 10, 4, 14, p); c.drawLine(8, 6, 8, 18, p); c.drawLine(12, 3, 12, 21, p);
                c.drawLine(16, 7, 16, 17, p); c.drawLine(20, 10, 20, 14, p);
                break;
            case QUEUE:
                c.drawLine(3, 6, 16, 6, p); c.drawLine(3, 12, 16, 12, p); c.drawLine(3, 18, 11, 18, p);
                path.moveTo(17, 15); path.lineTo(21, 18); path.lineTo(17, 21); path.close();
                c.drawPath(path, p);
                break;
            case INFO:
                c.drawCircle(12, 12, 9, p);
                c.drawLine(12, 11, 12, 17, p);
                c.drawLine(12, 7.5f, 12, 8, p);
                break;
            case CLOSE:
                c.drawLine(6, 6, 18, 18, p); c.drawLine(18, 6, 6, 18, p);
                break;
            case HEART:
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
            case ALBUM:
                c.drawCircle(12, 12, 9, p);
                c.drawCircle(12, 12, 2.5f, p);
                break;
            case ARTIST:
                c.drawCircle(12, 8, 4, p);
                path.moveTo(4, 21);
                path.cubicTo(4, 16.5f, 8, 14.5f, 12, 14.5f);
                path.cubicTo(16, 14.5f, 20, 16.5f, 20, 21);
                c.drawPath(path, p);
                break;
            case RADIO:
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(12, 12, 2, p);
                p.setStyle(Paint.Style.STROKE);
                c.drawArc(6.5f, 6.5f, 17.5f, 17.5f, 135, 90, false, p);
                c.drawArc(6.5f, 6.5f, 17.5f, 17.5f, -45, 90, false, p);
                c.drawArc(2.5f, 2.5f, 21.5f, 21.5f, 135, 90, false, p);
                c.drawArc(2.5f, 2.5f, 21.5f, 21.5f, -45, 90, false, p);
                break;
            case TIMER:
                c.drawCircle(12, 12, 9, p);
                path.moveTo(12, 7); path.lineTo(12, 12); path.lineTo(15.5f, 14);
                c.drawPath(path, p);
                break;
            case NEXT_UP:
                path.moveTo(5, 5); path.lineTo(14, 12); path.lineTo(5, 19); path.close();
                c.drawPath(path, p);
                c.drawLine(18.5f, 5, 18.5f, 19, p);
                break;
            case HANDLE:
                c.drawLine(5, 8, 19, 8, p); c.drawLine(5, 12, 19, 12, p); c.drawLine(5, 16, 19, 16, p);
                break;
            case PLUS:
                c.drawLine(12, 5, 12, 19, p); c.drawLine(5, 12, 19, 12, p);
                break;
            case CHECK:
                path.moveTo(4.5f, 12.5f); path.lineTo(9.5f, 17.5f); path.lineTo(19.5f, 6.5f);
                c.drawPath(path, p);
                break;
            case CAST: // screen with three waves in the corner (Chromecast-like)
                path.moveTo(2, 8); path.lineTo(2, 6); path.quadTo(2, 5, 3, 5); path.lineTo(21, 5); path.quadTo(22, 5, 22, 6); path.lineTo(22, 18); path.quadTo(22, 19, 21, 19); path.lineTo(14, 19);
                c.drawPath(path, p);
                c.drawArc(-2.5f, 14f, 7.5f, 24f, -90, 90, false, p);
                c.drawArc(-6.5f, 10f, 11.5f, 28f, -90, 90, false, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(2.5f, 19, 1.3f, p);
                break;
            case SPEED: // gauge with a needle
                c.drawArc(3, 5, 21, 23, 200, 140, false, p);
                c.drawLine(12, 14, 16.5f, 9, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(12, 14, 1.6f, p);
                break;
            case EQ: // three sliders
                c.drawLine(6, 4, 6, 20, p); c.drawLine(12, 4, 12, 20, p); c.drawLine(18, 4, 18, 20, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(6, 14, 2.4f, p); c.drawCircle(12, 8, 2.4f, p); c.drawCircle(18, 16, 2.4f, p);
                break;
            case VIDEO: // screen with a play triangle (music video)
                c.drawRoundRect(2, 5, 22, 19, 2.5f, 2.5f, p);
                path.reset(); path.moveTo(10, 9); path.lineTo(15.5f, 12); path.lineTo(10, 15); path.close();
                p.setStyle(Paint.Style.FILL);
                c.drawPath(path, p);
                break;
            default: // BOOK: chapters
                c.drawLine(9, 6, 21, 6, p); c.drawLine(9, 12, 21, 12, p); c.drawLine(9, 18, 21, 18, p);
                c.drawPoint(4.5f, 6, p); c.drawPoint(4.5f, 12, p); c.drawPoint(4.5f, 18, p);
        }
        c.restore();
    }
}
