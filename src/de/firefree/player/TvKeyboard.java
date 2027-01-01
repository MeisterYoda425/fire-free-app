package de.firefree.player;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.app.Activity;
import android.app.Dialog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

/**
 * The app's own keyboard on the TV. Amazon's one sometimes stays open and ignores Back, so it is never seen.
 * It writes straight into the field (live search sees every letter); Back always closes it.
 */
final class TvKeyboard {
    private static final String[] LETTERS = {"1234567890ß", "qwertzuiopü", "asdfghjklöä", "yxcvbnm,.-@"};
    private static final String[] SIGNS = {"1234567890°", "!?\"§$%&/()=", "+*#'~:;_<>|", "[]{}\\^`´€@…"};
    private static final String[] DIGITS = {"123", "456", "789", "0"};
    private static final int KEY_W = 56, KEY_H = 36, GAP = 4;

    private final Activity act;
    private final EditText in;
    private final Dialog d;
    private final LinearLayout rows;
    private final TextView line;
    private final boolean digits;
    private boolean caps, signs;
    private static TvKeyboard open;

    /** Closes the open one (also one on standby) without taking the text over; the page has its focus back at once. */
    static void close() {
        TvKeyboard k = open;
        if (k == null) return;
        open = null;
        k.d.dismiss();
        if (k.voice) k.quiet();
    }

    /** OK on `in` opens this keyboard instead of the system's. */
    static void bind(Activity a, EditText in) {
        in.setShowSoftInputOnFocus(false);
        in.setOnClickListener(v -> new TvKeyboard(a, in, null));
    }

    /** Asks for one line of text without a field on the page. */
    static void ask(Activity a, String hint, String text, Consumer<String> done) {
        EditText in = new EditText(a);
        in.setHint(hint);
        in.setText(text);
        new TvKeyboard(a, in, () -> done.accept(in.getText().toString()));
    }

    /** Text from the phone: fills the open keyboard and confirms. A PIN or password field takes nothing from outside. False = no keyboard is open. */
    static boolean put(String text) {
        TvKeyboard k = open;
        if (k == null) return false;
        if (!k.digits && !(k.in.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod)) { k.in.setText(text); k.finish(); }
        return true;
    }

    /**
     * Nothing to see, but the Alexa key already dictates: Fire OS gives spoken words only to an open keyboard of Amazon's, anything else starts Alexa.
     * Opens behind a picture of the page while nobody presses a key; the first key takes it away and does what it does on the page.
     * A `field` that has the focus takes the words itself (new ones replace the old), otherwise they go to `said`. Stays open after a dictation: a gap would start Alexa.
     */
    static void standby(Activity a, EditText field, Consumer<String> said) {
        View v = a.getWindow().getDecorView();
        if (open != null || !a.hasWindowFocus() || !amazon(a) || v.getWidth() == 0) return;
        long wait = lightUntil - android.os.SystemClock.uptimeMillis();
        if (wait > 0) { v.postDelayed(() -> standby(a, field, said), wait); return; } // the light is still on its way over the page
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(v.getWidth(), v.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        try {
            android.view.PixelCopy.request(a.getWindow(), b, ok -> {
                if (ok != android.view.PixelCopy.SUCCESS || open != null || !a.hasWindowFocus()) return;
                if (field.isFocused()) { new TvKeyboard(a, field, null, b).home = field; field.setHighlightColor(0); field.selectAll(); return; }
                EditText in = new EditText(a);
                new TvKeyboard(a, in, () -> said.accept(in.getText().toString()), b).home = field;
            }, new android.os.Handler(android.os.Looper.getMainLooper()));
        } catch (IllegalArgumentException ignored) {} // the window has no surface
    }

    private static long lightUntil;
    private boolean idle; // on standby
    private EditText home; // opened as standby for this field of the page
    private final LinearLayout panel;

    private boolean idleKey(KeyEvent e) {
        int k = e.getKeyCode();
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER, down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (ear.state != Ear.OFF && k != KeyEvent.KEYCODE_BACK) return true; // it listens
        if (ok && down && !e.isLongPress()) return true; // short or long: known when it is released or held
        if (!ok && !down) return true;
        if (back == null && e.getUnicodeChar() >= ' ') { // a real keyboard types along
            in.getText().replace(Math.max(0, in.getSelectionStart()), Math.max(0, in.getSelectionEnd()), new String(Character.toChars(e.getUnicodeChar())));
            return true;
        }
        if (ok && back == null) { // the field itself: the keys come up
            idle = false;
            panel.setVisibility(View.VISIBLE);
            in.setSelection(in.length());
            show();
            first().requestFocus();
            return true;
        }
        leave(); // the key needs the page's focus now
        if (k == KeyEvent.KEYCODE_BACK) act.onBackPressed();
        else if (!ok) act.dispatchKeyEvent(e);
        else if (down) back.performLongClick();
        else { act.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, k)); act.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, k)); }
        return true;
    }

    private TvKeyboard(Activity a, EditText in, Runnable done) { this(a, in, done, null); }

    private TvKeyboard(Activity a, EditText in, Runnable done, android.graphics.Bitmap page0) {
        this.act = a;
        this.in = in;
        idle = page0 != null;
        digits = (in.getInputType() & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER;
        panel = new LinearLayout(a);
        if (idle) panel.setVisibility(View.INVISIBLE);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H));
        panel.setBackground(Glass.menu(30)); // one frame like the bar at the top, the keys inside have none
        line = Ui.text(a, "", Dim.T_ROW, Ui.TEXT, Ui.MEDIUM);
        line.setSingleLine(true);
        line.setEllipsize(TextUtils.TruncateAt.START); // the end is where the typing happens
        line.setGravity(Gravity.CENTER);
        panel.addView(line, new LinearLayout.LayoutParams(Ui.dp((KEY_W + GAP) * (digits ? 5 : 11)), Ui.dp(34)));
        rows = new LinearLayout(a);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.addView(rows, new LinearLayout.LayoutParams(-2, -2));
        d = new Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar) {
            @Override public boolean dispatchKeyEvent(KeyEvent e) {
                int k = e.getKeyCode();
                return !idle || k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE ? super.dispatchKeyEvent(e) : idleKey(e);
            }
            @Override public boolean onKeyDown(int k, KeyEvent e) { // a real keyboard types along
                if (k == KeyEvent.KEYCODE_DEL) { delete(); return true; }
                int c = e.getUnicodeChar();
                if (c >= ' ') { type(new String(Character.toChars(c))); return true; }
                return super.onKeyDown(k, e);
            }
        };
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        voice = voice();
        FrameLayout page = voice ? new FrameLayout(a) : null;
        if (voice) {
            page.setBackgroundColor(0xFF000000); // never lets Amazon's keyboard shine through
            shot = new ImageView(a);
            shot.setScaleType(ImageView.ScaleType.FIT_XY);
            if (idle) shot.setImageBitmap(seen = page0);
            page.addView(shot, new FrameLayout.LayoutParams(-1, -1));
            FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            at.bottomMargin = Ui.dp(20);
            page.addView(panel, at);
            page.addView(ear = new Ear(), new FrameLayout.LayoutParams(-1, -1));
            d.setContentView(page);
        } else d.setContentView(panel);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0)); // null would make the corners black
        w.setFormat(android.graphics.PixelFormat.TRANSLUCENT); // the theme's window is opaque: black corners
        w.setLayout(voice ? -1 : -2, voice ? -1 : -2);
        if (voice) w.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM); // has the keys, but lies above Amazon's keyboard and leaves it connected to `in`
        w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams p = w.getAttributes();
        p.y = voice ? 0 : Ui.dp(20);
        w.setAttributes(p);
        if (idle) w.setWindowAnimations(0);
        this.done = done;
        in.setSelection(in.length());
        fill();
        show();
        d.setOnDismissListener(x -> {
            if (open == this) open = null;
            if (!voice) return;
            quiet();
            act.getWindow().getDecorView().getViewTreeObserver().removeOnPreDrawListener(drawn);
        });
        boolean onPage = in.isAttachedToWindow();
        line.setVisibility(onPage ? View.GONE : View.VISIBLE); // the field on the page shows the text already
        rows.post(() -> {
            int[] f = new int[2], k = new int[2];
            in.getLocationOnScreen(f);
            rows.getLocationOnScreen(k);
            if (f[1] + in.getHeight() > k[1]) line.setVisibility(View.VISIBLE); // unless the keys cover it
        });
        if (voice) listen(onPage);
        d.show();
        open = this;
        if (!idle) first().requestFocus();
    }

    private final Runnable done;

    // ---- the Alexa key: Fire OS hands spoken words only to Amazon's keyboard. So that one is open underneath, covered by a
    // picture of the page, and writes into the same field.
    private final boolean voice;
    private ImageView shot;
    private View back; // had the focus before a field was put on the page for this
    private boolean copying, again;
    private android.graphics.Bitmap seen, spare;
    private Ear ear;
    private final TextWatcher heard = new TextWatcher() {
        @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void afterTextChanged(Editable e) { line.post(TvKeyboard.this::show); ear.heard(); }
    };
    private final Runnable last = this::copy;
    /** Asked before the page draws, so the copy is one step behind: once it rests, another one brings the last change. */
    private final ViewTreeObserver.OnPreDrawListener drawn = () -> { copy(); shot.removeCallbacks(last); shot.postDelayed(last, 80); return true; };

    private boolean voice() {
        return amazon(act) && !digits
                && !(in.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
    }

    private static boolean amazon(Activity a) {
        String ime = android.provider.Settings.Secure.getString(a.getContentResolver(), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
        return android.os.Build.VERSION.SDK_INT >= 26 && ime != null && ime.startsWith("com.amazon.tv.ime/");
    }

    private InputMethodManager imm() { return (InputMethodManager) act.getSystemService(android.content.Context.INPUT_METHOD_SERVICE); }

    private void listen(boolean onPage) {
        if (!onPage) {
            back = act.getCurrentFocus();
            in.setAlpha(0);
            act.addContentView(in, new FrameLayout.LayoutParams(1, 1));
        }
        in.addTextChangedListener(heard);
        in.requestFocus();
        if (!idle || onPage) live(); // otherwise the picture stays as it was, with the focus where the user left it
        AudioManager am = (AudioManager) act.getSystemService(android.content.Context.AUDIO_SERVICE);
        ear.session = ear.newest(am.getActiveRecordingConfigurations());
        am.registerAudioRecordingCallback(ear.mic, null);
        if (seen != null) amazonUp(); else shot.postDelayed(this::amazonUp, 400);
    }

    /** Never what was said, only how long it is. */
    private void log(String s) { if (!voice) return; android.util.Log.i("ffear", s + " len=" + in.length() + " idle=" + idle + " page=" + (back == null) + " open=" + (open == this)); }

    private boolean asked;

    /** Amazon's keyboard comes up only once our picture is on the screen, otherwise it is seen for a moment. */
    private void amazonUp() {
        if (asked) return;
        asked = true;
        shot.postDelayed(() -> { if (open == this) imm().showSoftInput(in, 0); }, 60);
    }

    /** Lets go of the page at once, but keeps covering Amazon's keyboard until that has gone. */
    private void leave() {
        log("leave");
        if (!voice) { d.dismiss(); return; }
        quiet();
        panel.setVisibility(View.INVISIBLE);
        Window w = d.getWindow();
        w.setWindowAnimations(0);
        w.setFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        live(); // the page already moves on underneath
        shot.postDelayed(() -> { if (!act.isDestroyed()) d.dismiss(); }, 350);
    }

    private void live() {
        ViewTreeObserver o = act.getWindow().getDecorView().getViewTreeObserver();
        o.removeOnPreDrawListener(drawn);
        o.addOnPreDrawListener(drawn);
        copy();
    }

    /** The page as it looks now (without any keyboard) behind the keys, in full size; live search results stay visible. */
    private void copy() {
        if (copying) { again = true; return; }
        View v = act.getWindow().getDecorView();
        if (v.getWidth() == 0) return;
        copying = true;
        android.graphics.Bitmap old = spare; // two pictures take turns: one is shown, the other is filled
        android.graphics.Bitmap b = old != null && old.getWidth() == v.getWidth() && old.getHeight() == v.getHeight() ? old
                : android.graphics.Bitmap.createBitmap(v.getWidth(), v.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        try {
            android.view.PixelCopy.request(act.getWindow(), b, ok -> {
                if (ok == android.view.PixelCopy.SUCCESS) { spare = seen; seen = b; shot.setImageBitmap(b); amazonUp(); }
                shot.postDelayed(() -> { copying = false; if (again && d.isShowing()) { again = false; copy(); } }, quiet ? 16 : ear != null && ear.flying ? 40 : 100); // each one is 8 MB to the GPU and holds up the flight; the last change always gets its picture
            }, new android.os.Handler(android.os.Looper.getMainLooper()));
        } catch (IllegalArgumentException e) { copying = false; } // the window has no surface yet
    }

    /** Shows in place of the keys that the remote is listening. Fire OS tells every app when a microphone goes on and off (not what is said). */
    private final class Ear extends View {
        static final int OFF = 0, LISTENS = 1, THINKS = 2;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int state;
        private boolean words;
        private final Runnable end = () -> { if (open == TvKeyboard.this && in.length() > 0) finish(); }, giveUp = () -> state(OFF);
        final AudioManager.AudioRecordingCallback mic = new AudioManager.AudioRecordingCallback() {
            @Override public void onRecordingConfigChanged(java.util.List<AudioRecordingConfiguration> l) {
                int top = newest(l);
                boolean on = false;
                for (AudioRecordingConfiguration c : l) on |= c.getClientAudioSessionId() == session;
                if (top > session) { session = top; words = false; removeCallbacks(end); removeCallbacks(giveUp); state(LISTENS); }
                else if (!on && state == LISTENS) { state(THINKS); if (words) postDelayed(end, 350); else postDelayed(giveUp, 1500); }
            }
        };

        /** Only the recording that began last counts: Alexa sometimes leaves an old one running for good. Numbers only go up. */
        int session;
        int newest(java.util.List<AudioRecordingConfiguration> l) {
            int top = 0;
            for (AudioRecordingConfiguration c : l) if (c.getClientAudioSource() == MediaRecorder.AudioSource.VOICE_RECOGNITION) top = Math.max(top, c.getClientAudioSessionId());
            return top;
        }

        Ear() {
            super(act);
            if (KiLayer.factor(act) > 1.01f) KiLayer.prepare();
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(Ui.dp(16));
            p.setTypeface(line.getTypeface());
            setVisibility(GONE);
        }

        /** Spoken words arrived: once the microphone is off the keyboard confirms by itself. */
        void heard() {
            log("text");
            if (state == OFF) return;
            words = true;
            veil(0);
            removeCallbacks(giveUp);
            removeCallbacks(end);
            if (state == LISTENS) state(THINKS); // words only come once the listening is over
            postDelayed(end, 350);
        }

        void state(int s) {
            state = s;
            log("state " + s);
            if (s == OFF) { removeCallbacks(end); removeCallbacks(giveUp); if (!flying) { veil(-1); fresh(); } }
            if (idle) panel.setVisibility(INVISIBLE);
            if (s != OFF) setVisibility(VISIBLE); // it goes by itself once the page is back
            panel.animate().alpha(s == OFF ? 1 : 0).setDuration(160);
            if (s != OFF) announceForAccessibility(s == LISTENS ? "Ich höre zu" : "Einen Moment");
            invalidate();
        }

        /** No box and no keys while it listens: the page sinks into real black below the field, and the light floats there. */
        @Override protected void onDraw(Canvas c) {
            long now = android.view.animation.AnimationUtils.currentAnimationTimeMillis();
            float step = Math.min(50, now - drawnAt) / (state == OFF ? 650f : 200f); // there before the light, gone after it has left
            drawnAt = now;
            dark = Math.max(0, Math.min(1, dark + (state == OFF ? -step : step)));
            if (spoken != null) { // the picture of the page is a few frames behind: the letters are written here until it has them
                c.save();
                c.clipRect(wordsX, 0, wordsX + writer.written() * wordsWide, getHeight());
                c.drawText(spoken, wordsX, wordsY, pen);
                c.restore();
            }
            if (state == OFF && dark == 0 && spoken == null) { post(() -> { if (state == OFF) setVisibility(GONE); }); return; }
            int w = getWidth(), h = getHeight(), top = Math.round(h * .39f), a = Math.round(255 * dark * dark * (3 - 2 * dark));
            EditText field = onPage() ? in : home;
            if (field != null && field.isShown()) { field.getLocationOnScreen(at); top = at[1] + field.getHeight() + Ui.dp(8); } // never over the field itself
            sink.setBounds(0, top, w, top + Ui.dp(86));
            sink.setAlpha(a);
            sink.draw(c);
            p.setColor(a << 24);
            c.drawRect(0, top + Ui.dp(86), w, h, p);
            if (state == OFF ? dark > 0 || spoken != null : dark < 1) invalidate();
            if (state == OFF) return;
            radius = Math.max(h * .06f, Math.min(h * .161f, (h * .9f - top) / 3)); // smaller below a field that sits low
            light.place(w / 2f, Math.max(h * .668f, top + 1.5f * radius), radius);
            light.set(state == LISTENS ? LoopLogic.LISTEN : LoopLogic.THINK);
            if (light.raised()) light.draw(c);
            else { // room for the flight as well; shortcut: a text that ends right of it loses the tip of the light, widen it when anybody dictates that much
                int over = field != null && field.isShown() ? Math.max(0, at[1] - Ui.dp(8)) : top;
                FrameLayout.LayoutParams room = new FrameLayout.LayoutParams(Math.min(w, Math.round(w / 2f + 2.6f * radius)), Math.round(h * .95f) - over);
                room.topMargin = over;
                KiLight mine = light;
                post(() -> { if (state != OFF && mine == light) mine.raise((android.view.ViewGroup) getParent(), room, 0, over); });
            }
            p.setColor(a << 24 | 0xF0F0F2);
            c.drawText(state == LISTENS ? "Ich höre zu …" : "Einen Moment …", w / 2f, h * .95f, p);
        }
        private float radius;
        private String spoken; // being written by `writer`
        private KiLight writer;
        private Paint pen;
        private float wordsX, wordsY, wordsWide;
        private float dark; // how far the page has sunk
        private long drawnAt;
        private final android.graphics.drawable.GradientDrawable sink = Ui.fade(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, 0, 0x28000000, 0x80000000, 0xD7000000, 0xFF000000);
        private final int[] at = new int[2];

        private KiLight light;
        { fresh(); }
        /** The next time it comes as a spark again. Fire OS gives apps no sound from the remote: it lives by itself, calmly. */
        private void fresh() {
            if (light != null && !light.flying()) light.lower();
            light = new KiLight(act, LoopLogic.SMALL, () -> 0f);
            light.setCallback(this);
        }
        @Override protected boolean verifyDrawable(android.graphics.drawable.Drawable d) { return d == light || super.verifyDrawable(d); }

        /** The words are in the field of the page: the light follows them there, above the page, while the search already runs. */
        void leave() {
            if (state == OFF || !onPage() || in.getLayout() == null) return;
            lightUntil = android.os.SystemClock.uptimeMillis() + KiLight.FLIGHT;
            View page = act.getWindow().getDecorView();
            int[] f = new int[2], own = new int[2];
            in.getLocationOnScreen(f);
            page.getLocationOnScreen(at);
            getLocationOnScreen(own);
            android.graphics.Rect b = light.getBounds();
            light.place(b.exactCenterX() + own[0] - at[0], b.exactCenterY() + own[1] - at[1], radius);
            float wide = Math.min(in.getWidth() - in.getTotalPaddingLeft() - in.getTotalPaddingRight(), in.getLayout().getLineWidth(0));
            if (home == null) dark = 0; // the light flies on the page itself, seen through its picture
            light.fly(home != null ? (View) shot.getParent() : page, f[0] - at[0] + in.getTotalPaddingLeft(), f[1] - at[1] + in.getHeight() / 2f + in.getTextSize() * .72f, wide);
            flying = true;
            KiLight mine = light;
            if (home != null && in.getLayout().getLineCount() == 1) {
                pen = new Paint(in.getPaint());
                pen.setColor(in.getCurrentTextColor());
                wordsX = f[0] - own[0] + in.getTotalPaddingLeft();
                wordsY = f[1] - own[1] + in.getBaseline();
                wordsWide = wide;
                writer = mine;
                spoken = in.getText().toString();
                postDelayed(() -> { if (writer == mine) spoken = null; }, KiLight.FLIGHT);
            }
            fresh(); // the next dictation may start while this one still flies
            new Runnable() {
                @Override public void run() {
                    float w = mine.written();
                    if (w >= 1 || !in.isShown() || in.getLayout() == null) { flying = false; veil(-1); return; }
                    veil(w == 0 ? 0 : in.getLayout().getOffsetForHorizontal(0, in.getScrollX() + w * wide));
                    page.postOnAnimation(this);
                }
            }.run();
            page.postDelayed(() -> { flying = false; veil(-1); }, 1200); // whatever happens, the text is there
        }

        private boolean flying;
        private int veiled = -1;
        private final android.text.style.ForegroundColorSpan clear = new android.text.style.ForegroundColorSpan(0);

        /** The words are in the field at once, but unseen from letter `from` on until the light has written them; -1 = all in sight. */
        private void veil(int from) {
            Editable t = in.getText();
            if (from < 0 || !onPage() || !Press.motion(in)) { t.removeSpan(clear); veiled = -1; return; }
            if (from == veiled && t.getSpanEnd(clear) == t.length()) return;
            veiled = from;
            if (from >= t.length()) t.removeSpan(clear); else t.setSpan(clear, from, t.length(), android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        }

        private boolean onPage() { return in.getAlpha() > 0 && in.isShown(); }
    }

    /** Amazon's keyboard goes with ours; it sometimes ignores the first request. */
    private void quiet() {
        if (quiet) return;
        quiet = true;
        if (open == this) open = null;
        View v = act.getWindow().getDecorView();
        in.removeTextChangedListener(heard);
        ((AudioManager) act.getSystemService(android.content.Context.AUDIO_SERVICE)).unregisterAudioRecordingCallback(ear.mic);
        ear.state(Ear.OFF);
        android.os.IBinder t = v.getWindowToken();
        Runnable hide = () -> { if (open == null) imm().hideSoftInputFromWindow(t, 0); };
        hide.run();
        v.postDelayed(hide, 300);
        v.postDelayed(hide, 1000);
        if (in.getAlpha() > 0) return; // a field of the page
        ((android.view.ViewGroup) in.getParent()).removeView(in);
        if (back != null && !back.isAttachedToWindow()) back = home; // the results took its place
        if (back != null) back.requestFocus();
    }

    private boolean quiet;

    private View first() { return ((LinearLayout) rows.getChildAt(digits ? 0 : 1)).getChildAt(0); }

    private void fill() {
        rows.removeAllViews();
        for (String r : digits ? DIGITS : signs ? SIGNS : LETTERS) {
            LinearLayout l = row();
            for (int i = 0; i < r.length(); i++) {
                String c = r.substring(i, i + 1), k = caps && !c.equals("ß") ? c.toUpperCase(java.util.Locale.GERMAN) : c;
                key(l, k, 1, () -> { type(k); if (caps) { caps = false; refill(l, k); } });
            }
        }
        LinearLayout l = row();
        if (!digits) {
            key(l, caps ? "abc" : "ABC", 1.5f, () -> { caps = !caps; signs = false; again(0); });
            key(l, signs ? "abc" : "#+=", 1.5f, () -> { signs = !signs; caps = false; again(1); });
            key(l, "←", 1, () -> move(-1)).setContentDescription("Im Text nach links");
            key(l, "→", 1, () -> move(1)).setContentDescription("Im Text nach rechts");
            key(l, "Leerzeichen", 2, () -> type(" "));
        }
        key(l, "Löschen", digits ? 2.5f : 2, this::delete).setOnLongClickListener(v -> { in.setText(""); show(); return true; });
        key(l, "Fertig", digits ? 2.5f : 2, this::finish);
    }

    private void again(int focus) {
        fill();
        ((LinearLayout) rows.getChildAt(rows.getChildCount() - 1)).getChildAt(focus).requestFocus();
    }

    /** After one capital the small letters are back, the focus stays on its key. */
    private void refill(LinearLayout l, String k) {
        int y = rows.indexOfChild(l), x = l.indexOfChild(l.getFocusedChild());
        fill();
        ((LinearLayout) rows.getChildAt(y)).getChildAt(Math.max(0, x)).requestFocus();
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(act);
        rows.addView(l, new LinearLayout.LayoutParams(-2, -2));
        return l;
    }

    private TextView key(LinearLayout l, String label, float units, Runnable r) {
        TextView t = Ui.text(act, label, Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) t.setDefaultFocusHighlightEnabled(false); // else a grey shade stays for a moment
        t.setOnFocusChangeListener((v, f) -> {
            t.setBackground(f ? Ui.box(0xFFFFFFFF, KEY_H / 2f, 0, 0) : null);
            t.setTextColor(f ? 0xFF000000 : Ui.TEXT);
        });
        t.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(units * KEY_W + (units - 1) * GAP), Ui.dp(KEY_H));
        p.setMargins(Ui.dp(GAP / 2f), Ui.dp(GAP / 2f), Ui.dp(GAP / 2f), Ui.dp(GAP / 2f));
        l.addView(t, p);
        return t;
    }

    private int at() { return Math.max(0, Math.min(in.getSelectionEnd(), in.length())); }

    private void move(int by) {
        Editable t = in.getText();
        in.setSelection(by < 0 ? TextUtils.getOffsetBefore(t, at()) : TextUtils.getOffsetAfter(t, at()));
        show();
    }

    private void type(String s) {
        int i = at();
        in.getText().insert(i, s);
        in.setSelection(Math.min(i + s.length(), in.length())); // a length limit may have refused it
        show();
    }

    private void delete() {
        Editable t = in.getText();
        int i = at();
        if (i > 0) t.delete(TextUtils.getOffsetBefore(t, i), i);
        show();
    }

    private void show() {
        CharSequence t = in.getText();
        boolean none = t.length() == 0;
        String x = in.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod ? "•".repeat(t.length()) : t.toString();
        android.text.SpannableString typed = new android.text.SpannableString(x.substring(0, at()) + "|" + x.substring(at()));
        typed.setSpan(new android.text.style.ForegroundColorSpan(Logo.ORANGE), at(), at() + 1, 0);
        line.setText(none ? in.getHint() : typed);
        line.setTextColor(none ? Dim.INK3 : Ui.TEXT);
    }

    private void finish() {
        log("finish");
        if (voice) ear.leave();
        if (home != null) {
            idle = true;
            ear.state(Ear.OFF);
            if (in == home) in.selectAll(); else { done.run(); in.setText(""); }
            live();
            return;
        }
        leave();
        if (done != null) done.run();
        else if ((in.getImeOptions() & EditorInfo.IME_MASK_ACTION) > EditorInfo.IME_ACTION_NONE) in.onEditorAction(in.getImeOptions() & EditorInfo.IME_MASK_ACTION);
    }
}
