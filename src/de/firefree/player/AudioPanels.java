package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * The sound panels of "Läuft gerade": playback speed ("1,0×"), the equalizer with loudness matching ("Klang") and, on the TV, the
 * sleep timer. Phone: bottom sheets with sliders (horizontal for the speed, vertical per equalizer band). TV: a panel on the right
 * with rows whose value LEFT / RIGHT changes and OK toggles. Everything goes through AudioPlayer (setSpeed, setGain, fx, sleep*).
 */
final class AudioPanels {
    private AudioPanels() {}

    /** 1.0 -> "1,0×", 1.25 -> "1,25×". */
    static String speedText(float s) {
        int h = Math.round(s * 100);
        return (h % 10 == 0 ? String.format(Locale.GERMAN, "%.1f", s) : String.format(Locale.GERMAN, "%.2f", s)) + "×";
    }

    static final float[] PRESETS = {.8f, 1f, 1.25f, 1.5f, 2f};
    private static final String[] GAIN_NAMES = {"Aus", "Titel", "Album"};

    // ================================================================== phone

    /** Bottom sheet frame like PhoneSheet (scrim, glass, slide-in); `fill` adds the content. */
    private static void phoneSheet(PhoneActivity a, String title, String sub, java.util.function.Consumer<LinearLayout> fill) {
        Overlay o = new Overlay(a) {
            @Override boolean handleKey(KeyEvent e) { return false; }
            @Override View first() { return null; }
        };
        o.setBackgroundColor(P.SCRIM);
        o.setAlpha(0f);
        o.setClickable(true);
        o.setOnClickListener(v -> a.closeOverlay());
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        panel.setBackground(Glass.sheet(P.R_SHEET));
        View handle = new View(a);
        handle.setBackground(Ui.box(0x33FFFFFF, 2, 0, 0));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(Ui.dp(36), Ui.dp(4));
        hl.gravity = Gravity.CENTER_HORIZONTAL;
        hl.topMargin = Ui.dp(Dim.S1);
        panel.addView(handle, hl);
        TextView t = Ui.text(a, title, P.T_ROW, Ui.TEXT, Ui.BOLD);
        t.setPadding(Ui.dp(P.EDGE), Ui.dp(Dim.S1H), Ui.dp(P.EDGE), 0);
        panel.addView(t, new LinearLayout.LayoutParams(-1, -2));
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(a, sub, P.T_META, Ui.INK3, Ui.REGULAR);
            s.setPadding(Ui.dp(P.EDGE), Ui.dp(Dim.NUDGE), Ui.dp(P.EDGE), 0);
            panel.addView(s, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(P.EDGE), Ui.dp(Dim.S1H), Ui.dp(P.EDGE), Ui.dp(Dim.S1));
        fill.accept(col);
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        final int maxH = Math.round(a.getResources().getDisplayMetrics().heightPixels * .75f);
        panel.addView(new FrameLayout(a) {
            { addView(sv, new LayoutParams(-1, -2)); }
            @Override protected void onMeasure(int w, int h) { super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)); }
        }, new LinearLayout.LayoutParams(-1, -2));
        panel.setPadding(0, 0, 0, P.bottom + Ui.dp(P.S1));
        o.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        panel.setTranslationY(a.getResources().getDisplayMetrics().heightPixels);
        a.showOverlay(o);
        o.post(() -> {
            o.animate().alpha(1f).setDuration(180).start();
            panel.animate().translationY(0).setDuration(240).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        });
    }

    private static TextView label(Context c, String s) {
        TextView t = Ui.text(c, s, P.T_META, Ui.INK3, Ui.MEDIUM);
        t.setPadding(0, Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1));
        return t;
    }

    /** Row of pill chips; `on` says which is active, a tap runs pick(i) and repaints. */
    private static HorizontalScrollView chips(Context c, String[] names, java.util.function.IntPredicate on, IntConsumer pick) {
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(row);
        Runnable[] paint = new Runnable[1];
        paint[0] = () -> {
            for (int i = 0; i < row.getChildCount(); i++) {
                TextView t = (TextView) row.getChildAt(i);
                boolean b = on.test(i);
                t.setBackground(b ? Ui.box(0xFFFFFFFF, 16, 0, 0) : Ui.box(0x1FFFFFFF, 16, 0, 0));
                t.setTextColor(b ? 0xFF000000 : 0xFFF0F0F2);
            }
        };
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            TextView t = Ui.text(c, names[i], P.T_BODY, 0xFFF0F0F2, Ui.MEDIUM);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            PhoneNowPlaying.tap(t, () -> { t.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); pick.accept(k); paint[0].run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(32));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.S1);
            row.addView(t, lp);
        }
        paint[0].run();
        hs.setTag(paint[0]);
        return hs;
    }

    /** A line with a label and a switch-like pill on the right ("An" / "Aus"). */
    private static View toggle(Context c, String name, java.util.function.BooleanSupplier get, java.util.function.Consumer<Boolean> set) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(Ui.text(c, name, Dim.T_LEAD, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(0, -2, 1f));
        Switch sw = new Switch(c, get.getAsBoolean());
        r.addView(sw, new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(28)));
        PhoneNowPlaying.tap(r, () -> { boolean v = !get.getAsBoolean(); set.accept(v); sw.set(v); r.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); });
        r.setMinimumHeight(Ui.dp(48));
        return r;
    }

    /** Speed sheet: big value, slider 0.5..2.0 in steps of 0.05 (a tick at 1.0), presets, "Tonhöhe beibehalten". */
    static void phoneSpeed(PhoneActivity a, AudioPlayer ap) {
        AudioPlayer.Track t = ap.current();
        boolean book = t != null && t.isBook();
        phoneSheet(a, book ? "Hörbuch-Tempo" : "Wiedergabetempo", book ? "Gilt für alle Hörbücher" : "Gilt für die ganze Musik", col -> {
            TextView big = Ui.text(a, speedText(ap.speed()), Dim.T_TITLE, Ui.TEXT, Ui.BOLD);
            big.setGravity(Gravity.CENTER);
            col.addView(big, new LinearLayout.LayoutParams(-1, -2));
            Slider sl = new Slider(a, false, AudioLogic.SPEED_MIN, AudioLogic.SPEED_MAX, AudioLogic.SPEED_STEP, 1f);
            sl.value = ap.speed();
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, Ui.dp(44));
            sp.topMargin = Ui.dp(Dim.S1);
            col.addView(sl, sp);
            LinearLayout ends = new LinearLayout(a);
            ends.addView(Ui.text(a, "0,5×", P.T_CAPTION, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(0, -2, 1f));
            TextView e2 = Ui.text(a, "2,0×", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            e2.setGravity(Gravity.END);
            ends.addView(e2, new LinearLayout.LayoutParams(0, -2, 1f));
            col.addView(ends, new LinearLayout.LayoutParams(-1, -2));
            String[] names = new String[PRESETS.length];
            for (int i = 0; i < names.length; i++) names[i] = speedText(PRESETS[i]);
            col.addView(label(a, "Schnellwahl"));
            HorizontalScrollView ch = chips(a, names, i -> Math.abs(ap.speed() - PRESETS[i]) < .001f, i -> {
                ap.setSpeed(PRESETS[i], ap.keepPitch());
                sl.value = ap.speed();
                sl.invalidate();
                big.setText(speedText(ap.speed()));
            });
            col.addView(ch, new LinearLayout.LayoutParams(-1, -2));
            sl.listener = v -> {
                ap.setSpeed(v, ap.keepPitch());
                big.setText(speedText(ap.speed()));
                ((Runnable) ch.getTag()).run();
            };
            View pitch = toggle(a, "Tonhöhe beibehalten", ap::keepPitch, on -> ap.setSpeed(ap.speed(), on));
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
            pl.topMargin = Ui.dp(Dim.S1H);
            col.addView(pitch, pl);
        });
    }

    /** "Klang": equalizer (system presets + "Eigene" with a vertical slider per band, bass), loudness matching, smart shuffle. */
    static void phoneSound(PhoneActivity a, AudioPlayer ap) {
        phoneSheet(a, "Klang", null, col -> {
            AudioFx fx = ap.fx;
            if (fx != null && fx.supported()) {
                col.addView(toggle(a, "Equalizer", fx::on, fx::setOn));
                int np = fx.presetCount();
                String[] names = new String[np + 1];
                for (int i = 0; i < np; i++) names[i] = fx.presetName(i);
                names[np] = "Eigene";
                LinearLayout bands = new LinearLayout(a);
                List<Slider> sliders = new ArrayList<>();
                List<TextView> values = new ArrayList<>();
                Runnable readBands = () -> {
                    for (int b = 0; b < sliders.size(); b++) {
                        sliders.get(b).value = fx.level(b);
                        sliders.get(b).invalidate();
                        values.get(b).setText(db(fx.level(b)));
                    }
                };
                HorizontalScrollView pc = chips(a, names, i -> fx.on() && (i == np ? fx.preset() < 0 : fx.preset() == i), i -> {
                    if (i == np) fx.setBand(0, fx.level(0)); else fx.usePreset(i);
                    readBands.run();
                });
                col.addView(label(a, "Voreinstellung"));
                col.addView(pc, new LinearLayout.LayoutParams(-1, -2));
                // bands: vertical sliders side by side
                int[] r = fx.range();
                bands.setOrientation(LinearLayout.HORIZONTAL);
                for (int b = 0; b < fx.bands(); b++) {
                    final int band = b;
                    LinearLayout c = new LinearLayout(a);
                    c.setOrientation(LinearLayout.VERTICAL);
                    c.setGravity(Gravity.CENTER_HORIZONTAL);
                    TextView v = Ui.text(a, db(fx.level(b)), P.T_CAPTION, 0xFFF0F0F2, Ui.MEDIUM);
                    v.setGravity(Gravity.CENTER);
                    c.addView(v, new LinearLayout.LayoutParams(-1, -2));
                    Slider s = new Slider(a, true, r[0], r[1], 50, 0);
                    s.value = fx.level(b);
                    s.listener = val -> {
                        fx.setBand(band, Math.round(val));
                        v.setText(db(Math.round(val)));
                        ((Runnable) pc.getTag()).run();
                    };
                    c.addView(s, new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(170)));
                    TextView n = Ui.text(a, fx.bandName(b), P.T_CAPTION, Ui.INK3, Ui.REGULAR);
                    n.setGravity(Gravity.CENTER);
                    c.addView(n, new LinearLayout.LayoutParams(-1, -2));
                    bands.addView(c, new LinearLayout.LayoutParams(0, -2, 1f));
                    sliders.add(s);
                    values.add(v);
                }
                LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
                bl.topMargin = Ui.dp(Dim.S1H);
                col.addView(bands, bl);
                if (fx.bassSupported()) {
                    col.addView(label(a, "Bass"));
                    Slider bs = new Slider(a, false, 0, 1000, 50, 0);
                    bs.value = fx.bass();
                    bs.listener = v -> fx.setBass(Math.round(v));
                    col.addView(bs, new LinearLayout.LayoutParams(-1, Ui.dp(40)));
                }
            }
            col.addView(label(a, "Lautstärke angleichen"));
            col.addView(chips(a, GAIN_NAMES, i -> ap.gainMode() == i, i -> ap.setGain(i, ap.preampDb())), new LinearLayout.LayoutParams(-1, -2));
            TextView hint = Ui.text(a, "Gleicht laute und leise Titel an (Werte von Jellyfin). Album hält die Abstufung innerhalb eines Albums.", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            hint.setPadding(0, Ui.dp(Dim.S1), 0, 0);
            col.addView(hint, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
            tl.topMargin = Ui.dp(Dim.S1);
            col.addView(toggle(a, "Leiser angleichen (−6 dB)", () -> ap.preampDb() < -.5f, on -> ap.setGain(ap.gainMode(), on ? -6f : 0f)), tl);
            col.addView(toggle(a, "Zufall mischt Künstler", ap::smartShuffle, ap::setSmartShuffle), new LinearLayout.LayoutParams(-1, -2));
        });
    }

    /** "+3,5 dB" from millibel. */
    static String db(int mB) {
        float d = mB / 100f;
        return (d > 0 ? "+" : d < 0 ? "−" : "") + String.format(Locale.GERMAN, Math.abs(d) % 1 == 0 ? "%.0f" : "%.1f", Math.abs(d)) + " dB";
    }

    /** Slider: horizontal or vertical, steps, snaps to `detent` (haptic tick when it lands there). */
    static final class Slider extends View {
        interface Listener { void moved(float v); }
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final boolean vertical;
        private final float min, max, step, detent;
        float value;
        Listener listener;
        private boolean down;

        Slider(Context c, boolean vertical, float min, float max, float step, float detent) {
            super(c);
            this.vertical = vertical;
            this.min = min;
            this.max = max;
            this.step = step;
            this.detent = detent;
        }

        private float frac() { return Math.max(0, Math.min(1, (value - min) / (max - min))); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), th = Ui.dp(down ? 6 : 4), knob = Ui.dp(down ? 11 : 9), f = frac();
            p.setColor(0x33FFFFFF);
            if (vertical) {
                float x = w / 2f, top = knob, bot = h - knob, y = bot - (bot - top) * f;
                r.set(x - th / 2, top, x + th / 2, bot);
                c.drawRoundRect(r, th / 2, th / 2, p);
                float zy = bot - (bot - top) * Math.max(0, Math.min(1, (detent - min) / (max - min)));
                p.setColor(0x66FFFFFF);
                c.drawRect(x - Ui.dp(7), zy - .5f * Ui.dp(1), x + Ui.dp(7), zy + .5f * Ui.dp(1), p); // the 0 dB mark
                p.setColor(0xFFFFFFFF);
                r.set(x - th / 2, Math.min(y, zy), x + th / 2, Math.max(y, zy));
                c.drawRoundRect(r, th / 2, th / 2, p);
                c.drawCircle(x, y, knob, p);
            } else {
                float y = h / 2f, l = knob, rr = w - knob, x = l + (rr - l) * f;
                r.set(l, y - th / 2, rr, y + th / 2);
                c.drawRoundRect(r, th / 2, th / 2, p);
                float dx = l + (rr - l) * Math.max(0, Math.min(1, (detent - min) / (max - min)));
                p.setColor(0x80FFFFFF);
                c.drawCircle(dx, y, Ui.dp(2.5f), p); // the 1.0× mark
                p.setColor(0xFFFFFFFF);
                r.set(l, y - th / 2, x, y + th / 2);
                c.drawRoundRect(r, th / 2, th / 2, p);
                c.drawCircle(x, y, knob, p);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    down = true;
                    // fall through
                case MotionEvent.ACTION_MOVE: {
                    float knob = Ui.dp(9), f = vertical ? 1f - (e.getY() - knob) / Math.max(1, getHeight() - 2 * knob) : (e.getX() - knob) / Math.max(1, getWidth() - 2 * knob);
                    float v = min + Math.max(0, Math.min(1, f)) * (max - min);
                    v = Math.round(v / step) * step;
                    if (Math.abs(v - detent) < step * .9f) v = detent; // a little stickiness at 1.0× / 0 dB
                    v = Math.max(min, Math.min(max, v));
                    if (Math.abs(v - value) > step / 4) {
                        boolean hit = Math.abs(v - detent) < 1e-4 && Math.abs(value - detent) > 1e-4;
                        value = v;
                        if (hit) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        if (listener != null) listener.moved(v);
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    down = false;
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }
    }

    /** Small on/off pill (iOS-like): green when on. */
    static final class Switch extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float pos;
        private boolean on;
        Switch(Context c, boolean on) { super(c); this.on = on; pos = on ? 1 : 0; }
        void set(boolean b) {
            on = b;
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(pos, b ? 1 : 0).setDuration(160);
            va.addUpdateListener(x -> { pos = (float) x.getAnimatedValue(); invalidate(); });
            va.start();
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setColor(blend(0x33FFFFFF, 0xFF1ED760, pos));
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            p.setColor(0xFFFFFFFF);
            float k = h / 2 - Ui.dp(2);
            c.drawCircle(h / 2 + (w - h) * pos, h / 2, k, p);
        }
        private static int blend(int a, int b, float t) {
            int aa = a >>> 24, ar = a >> 16 & 255, ag = a >> 8 & 255, ab = a & 255;
            int ba = b >>> 24, br = b >> 16 & 255, bg = b >> 8 & 255, bb = b & 255;
            return Math.round(aa + (ba - aa) * t) << 24 | Math.round(ar + (br - ar) * t) << 16 | Math.round(ag + (bg - ag) * t) << 8 | Math.round(ab + (bb - ab) * t);
        }
    }

    // ================================================================== TV

    /** One row of a TV panel: LEFT / RIGHT call step(-1 / +1) (null = no stepping), OK runs ok (null = step(+1)). */
    static final class Item {
        final String label;
        final Supplier<String> value;
        final IntConsumer step;
        final Runnable ok;
        Item(String label, Supplier<String> value, IntConsumer step, Runnable ok) { this.label = label; this.value = value; this.step = step; this.ok = ok; }
    }

    /** Panel on the right edge (glass, like the TV menus): up/down moves, LEFT/RIGHT changes the value, Back closes. */
    static void tvPanel(Activity act, String title, List<Item> items) {
        Nav nav = (Nav) act;
        List<View> rows = new ArrayList<>();
        List<TextView> vals = new ArrayList<>();
        final boolean[] armed = {false};
        Runnable refresh = () -> { for (int i = 0; i < items.size(); i++) if (items.get(i).value != null) vals.get(i).setText(arrows(items.get(i))); };
        Overlay o = new Overlay(act) {
            @Override boolean handleKey(KeyEvent e) {
                int k = e.getKeyCode();
                boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
                View f = act.getCurrentFocus();
                int i = rows.indexOf(f);
                if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (down) { int j = (i < 0 ? 0 : i) + (k == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1); if (j >= 0 && j < rows.size()) rows.get(j).requestFocus(); }
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (down && i >= 0 && items.get(i).step != null) { items.get(i).step.accept(k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1); refresh.run(); }
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
                    if (down) { armed[0] = true; return true; } // the key-up of the press that opened the panel must not run row 0
                    if (armed[0] && i >= 0) {
                        armed[0] = false; Item it = items.get(i); if (it.ok != null) it.ok.run(); else if (it.step != null) it.step.accept(1); refresh.run(); }
                    return true;
                }
                return false;
            }
            @Override View first() { return rows.isEmpty() ? null : rows.get(0); }
        };
        o.setBackgroundColor(0x66000000);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H));
        TextView h = Ui.text(act, title, Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        h.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S0), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H));
        col.addView(h, new LinearLayout.LayoutParams(-1, -2));
        for (Item it : items) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            TextView l = Ui.text(act, it.label, Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
            l.setSingleLine(true);
            row.addView(l, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView v = Ui.text(act, it.value == null ? "" : arrows(it), Dim.T_BODY, 0xFFD0D0D6, Ui.MEDIUM);
            row.addView(v, new LinearLayout.LayoutParams(-2, -2));
            row.setFocusable(true);
            row.setClickable(true);
            row.setOnFocusChangeListener((x, f) -> x.setBackground(f ? Ui.box(0x26FFFFFF, Dim.R_CARD, 0, 0) : null));
            col.addView(row, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.U38)));
            rows.add(row);
            vals.add(v);
        }
        ScrollView sv = new ScrollView(act);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        sv.setBackground(Glass.menu(Dim.R_PANEL));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(Dim.U400 - Dim.U60), -2, Gravity.END | Gravity.CENTER_VERTICAL);
        lp.rightMargin = Ui.dp(Dim.EDGE);
        o.addView(sv, lp);
        o.setAlpha(0f);
        nav.showOverlay(o);
        o.animate().alpha(1f).setDuration(160).start();
    }

    private static String arrows(Item it) { String v = it.value.get(); return it.step != null ? "‹  " + v + "  ›" : v; }

    private static int idxOf(float[] a, float v) { int b = 0; for (int i = 0; i < a.length; i++) if (Math.abs(a[i] - v) < Math.abs(a[b] - v)) b = i; return b; }

    /** TV: speed (LEFT/RIGHT in 0.05 steps, OK = next preset) and the pitch switch. */
    static void tvSpeed(Activity act, AudioPlayer ap) {
        AudioPlayer.Track t = ap.current();
        boolean book = t != null && t.isBook();
        List<Item> l = new ArrayList<>();
        l.add(new Item(book ? "Hörbuch-Tempo" : "Tempo", () -> speedText(ap.speed()), d -> ap.setSpeed(ap.speed() + d * AudioLogic.SPEED_STEP, ap.keepPitch()),
                () -> ap.setSpeed(PRESETS[(idxOf(PRESETS, ap.speed()) + 1) % PRESETS.length], ap.keepPitch())));
        for (float p : PRESETS) l.add(new Item(speedText(p), () -> Math.abs(ap.speed() - p) < .001f ? "✓" : "", null, () -> ap.setSpeed(p, ap.keepPitch())));
        l.add(new Item("Tonhöhe beibehalten", () -> ap.keepPitch() ? "An" : "Aus", d -> ap.setSpeed(ap.speed(), !ap.keepPitch()), null));
        tvPanel(act, book ? "Hörbuch-Tempo" : "Wiedergabetempo", l);
    }

    /** TV: equalizer, bands, bass, loudness matching, pre-amp, smart shuffle. */
    static void tvSound(Activity act, AudioPlayer ap) {
        List<Item> l = new ArrayList<>();
        AudioFx fx = ap.fx;
        if (fx != null && fx.supported()) {
            int np = fx.presetCount();
            l.add(new Item("Equalizer", () -> fx.on() ? "An" : "Aus", d -> fx.setOn(!fx.on()), null));
            l.add(new Item("Voreinstellung", () -> fx.preset() < 0 || fx.preset() >= np ? "Eigene" : fx.presetName(fx.preset()), d -> {
                int p = fx.preset() < 0 ? np : fx.preset(), n = (p + d + np + 1) % (np + 1);
                if (n == np) fx.setBand(0, fx.level(0)); else fx.usePreset(n);
            }, null));
            for (int b = 0; b < fx.bands(); b++) {
                final int band = b;
                l.add(new Item(fx.bandName(b), () -> db(fx.level(band)), d -> { int[] r = fx.range(); fx.setBand(band, Math.max(r[0], Math.min(r[1], fx.level(band) + d * 100))); }, null));
            }
            if (fx.bassSupported()) l.add(new Item("Bass", () -> Math.round(fx.bass() / 10f) + " %", d -> fx.setBass(fx.bass() + d * 100), null));
        }
        l.add(new Item("Lautstärke angleichen", () -> GAIN_NAMES[ap.gainMode()], d -> ap.setGain((ap.gainMode() + d + 3) % 3, ap.preampDb()), null));
        l.add(new Item("Leiser angleichen (−6 dB)", () -> ap.preampDb() < -.5f ? "An" : "Aus", d -> ap.setGain(ap.gainMode(), ap.preampDb() < -.5f ? 0f : -6f), null));
        l.add(new Item("Zufall mischt Künstler", () -> ap.smartShuffle() ? "An" : "Aus", d -> ap.setSmartShuffle(!ap.smartShuffle()), null));
        tvPanel(act, "Klang", l);
    }

    /** TV: sleep timer (the default from the settings is marked), "Ende des Titels" / "Ende des Kapitels", off. */
    static void tvSleep(Activity act, AudioPlayer ap) {
        AudioPlayer.Track t = ap.current();
        boolean book = t != null && t.isBook();
        int def = ap.defaultSleepMinutes();
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Einschlaftimer · " + sleepState(ap)));
        for (int m : sleepChoices(def)) rows.add(new Overlays.Row(m + " Minuten", null, () -> ap.sleepIn(m)).checked(ap.sleepMode() == 0 && m == def));
        if (book && t.chapMs.length > 0) rows.add(new Overlays.Row("Ende des Kapitels", null, ap::sleepAtEndOfChapter).checked(ap.sleepMode() == 3));
        rows.add(new Overlays.Row(book ? "Ende der Datei" : "Ende des Titels", null, ap::sleepAtEndOfTrack).checked(ap.sleepMode() == 2));
        if (ap.sleepMode() != 0) rows.add(new Overlays.Row("Timer ausschalten", null, ap::cancelSleep).color(0xFFFF6B6B).first());
        Overlay o = Overlays.menu(act, (Nav) act, rows, Dim.U280, -1, Dim.EDGE, Dim.S4 + Dim.S2, Dim.U400);
        ((Nav) act).showOverlay(o);
    }

    /** The choices of the sleep timer: 15/30/45/60 plus the default from the settings (e.g. 10 or 90) in its place. */
    static int[] sleepChoices(int def) {
        int[] base = {15, 30, 45, 60};
        if (def <= 0) return base;
        for (int b : base) if (b == def) return base;
        int[] r = new int[5];
        int w = 0;
        boolean put = false;
        for (int b : base) { if (!put && def < b) { r[w++] = def; put = true; } r[w++] = b; }
        if (!put) r[w] = def;
        return r;
    }

    /** "Aus", "noch 12:30", "Ende des Titels", "Ende des Kapitels". */
    static String sleepState(AudioPlayer ap) {
        int m = ap.sleepMode();
        return m == 0 ? "Aus" : m == 2 ? "Ende des Titels" : m == 3 ? "Ende des Kapitels" : "noch " + AudioLogic.clock(ap.sleepLeftMs() + 999);
    }
}
