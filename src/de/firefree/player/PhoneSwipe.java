package de.firefree.player;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

/** Swipe a row to the right to add it to the queue (like Spotify): the row's content follows the finger,
 *  a label shows behind it, past the threshold it fires once on release. A tap still works as before.
 *  remove(): the same to the left, for the Warteschlange (the row slides out and closes up). */
final class PhoneSwipe {
    private PhoneSwipe() {}

    /** A touch within 24 dp of the left/right screen edge belongs to the system back gesture. */
    private static boolean edge(View v, float rawX) {
        int w = v.getResources().getDisplayMetrics().widthPixels, m = Ui.dp(24);
        return rawX < m || rawX > w - m;
    }

    static void queue(ViewGroup row, Runnable onQueue) {
        Label bg = new Label();
        row.setBackground(bg);
        int slop = ViewConfiguration.get(row.getContext()).getScaledTouchSlop();
        int max = Ui.dp(170), fire = Ui.dp(96);
        float[] st = new float[3]; // downX, downY, dragging (0/1)
        row.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    st[0] = e.getRawX(); st[1] = e.getRawY(); st[2] = edge(v, st[0]) || row.isActivated() ? -1 : 0; // -1: starts at the screen edge (system back gesture)
                    v.animate().scaleX(.97f).scaleY(.97f).setDuration(80).start();
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (st[2] < 0) return false;
                    float dx = e.getRawX() - st[0], dy = e.getRawY() - st[1];
                    if (st[2] == 0) {
                        if (Math.abs(dy) > slop) { release(row); return false; } // a vertical scroll: leave it to the list
                        if (dx > slop && dx > Math.abs(dy) * 2) {
                            st[2] = 1;
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                            MotionEvent c = MotionEvent.obtain(e); c.setAction(MotionEvent.ACTION_CANCEL);
                            v.onTouchEvent(c); c.recycle(); // no click and no pressed state after a swipe
                            v.animate().scaleX(1f).scaleY(1f).setDuration(80).start();
                        } else return false;
                    }
                    float x = Math.min(max, Math.max(0, dx - slop));
                    move(row, x);
                    boolean armed = x >= fire;
                    if (armed != bg.armed) { bg.armed = armed; if (armed) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); }
                    bg.progress = x / fire;
                    bg.invalidateSelf();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean drag = st[2] == 1;
                    st[2] = 0;
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                    if (!drag) return false;
                    boolean go = bg.armed && e.getActionMasked() == MotionEvent.ACTION_UP;
                    if (go) { onQueue.run(); bg.done = true; }
                    for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).animate().translationX(0).setDuration(220).start();
                    v.postDelayed(() -> { bg.armed = false; bg.done = false; bg.progress = 0; bg.invalidateSelf(); }, go ? 700 : 220);
                    return true;
                }
            }
            return false;
        });
    }

    /** Swipe a row to the left to remove it: "Entfernen" shows behind it; past the threshold the row slides out, closes up and `onRemove` runs. */
    static void remove(ViewGroup row, Runnable onRemove) {
        Label bg = new Label();
        bg.text = "Entfernen"; bg.right = true; bg.armColor = 0xFFFF6B6B;
        row.setBackground(bg);
        int slop = ViewConfiguration.get(row.getContext()).getScaledTouchSlop();
        int max = Ui.dp(170), fire = Ui.dp(96);
        float[] st = new float[3];
        row.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    st[0] = e.getRawX(); st[1] = e.getRawY(); st[2] = edge(v, st[0]) ? -1 : 0; // -1: starts at the screen edge (system back gesture)
                    v.animate().scaleX(.97f).scaleY(.97f).setDuration(80).start();
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (st[2] < 0) return false;
                    float dx = st[0] - e.getRawX(), dy = e.getRawY() - st[1]; // dx > 0 = to the left
                    if (st[2] == 0) {
                        if (Math.abs(dy) > slop) { release(row); return false; }
                        if (dx > slop && dx > Math.abs(dy) * 2) {
                            st[2] = 1;
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                            MotionEvent c = MotionEvent.obtain(e); c.setAction(MotionEvent.ACTION_CANCEL);
                            v.onTouchEvent(c); c.recycle();
                            v.animate().scaleX(1f).scaleY(1f).setDuration(80).start();
                        } else return false;
                    }
                    float x = Math.min(max, Math.max(0, dx - slop));
                    move(row, -x);
                    boolean armed = x >= fire;
                    if (armed != bg.armed) { bg.armed = armed; if (armed) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); }
                    bg.progress = x / fire;
                    bg.invalidateSelf();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean drag = st[2] == 1;
                    st[2] = 0;
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                    if (!drag) return false;
                    boolean go = bg.armed && e.getActionMasked() == MotionEvent.ACTION_UP;
                    if (go) {
                        for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).animate().translationX(-row.getWidth()).alpha(0f).setDuration(160).start();
                        int h = row.getHeight();
                        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(h, 0);
                        va.setStartDelay(120);
                        va.setDuration(140);
                        va.addUpdateListener(an -> {
                            ViewGroup.LayoutParams lp = row.getLayoutParams();
                            if (lp == null) return;
                            lp.height = (int) an.getAnimatedValue();
                            row.setLayoutParams(lp);
                        });
                        va.addListener(new android.animation.AnimatorListenerAdapter() {
                            @Override public void onAnimationEnd(android.animation.Animator an) {
                                onRemove.run();
                                row.postDelayed(() -> { // removal failed or the row was recycled: bring it back instead of leaving a zero-height row (PH-23)
                                    ViewGroup.LayoutParams l2 = row.getLayoutParams();
                                    if (l2 == null || l2.height != 0) return;
                                    l2.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                                    row.setLayoutParams(l2);
                                    for (int i = 0; i < row.getChildCount(); i++) { View c = row.getChildAt(i); c.setTranslationX(0); c.setAlpha(1f); }
                                    bg.armed = false; bg.progress = 0; bg.invalidateSelf();
                                }, 600);
                            }
                        });
                        va.start();
                        return true;
                    }
                    bg.armed = false;
                    for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).animate().translationX(0).setDuration(220).start();
                    v.postDelayed(() -> { bg.progress = 0; bg.invalidateSelf(); }, 220);
                    return true;
                }
            }
            return false;
        });
    }

    private static void move(ViewGroup row, float x) {
        for (int i = 0; i < row.getChildCount(); i++) { View c = row.getChildAt(i); c.animate().cancel(); c.setTranslationX(x); }
    }

    private static void release(ViewGroup row) { row.animate().scaleX(1f).scaleY(1f).setDuration(140).start(); }

    /** "＋ Warteschlange" behind the row, brighter once far enough; "✓ Hinzugefügt" right after. */
    private static final class Label extends Drawable {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float progress; boolean armed, done;
        String text = "＋ Warteschlange"; boolean right; int armColor = 0xFF1ED760;
        Label() { p.setTextSize(Ui.dp(P.T_META)); p.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)); }
        @Override public void draw(Canvas c) {
            if (progress <= 0 && !done) return;
            float a = done ? 1f : Math.min(1f, progress);
            p.setColor(armed || done ? armColor : 0xFFB0B0B0);
            p.setAlpha((int) (255 * a));
            float y = getBounds().exactCenterY() - (p.descent() + p.ascent()) / 2f;
            String s = done ? "✓ Hinzugefügt" : text;
            float x = right ? getBounds().right - Ui.dp(P.EDGE) - p.measureText(s) : getBounds().left + Ui.dp(P.EDGE);
            c.drawText(s, x, y, p);
        }
        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
