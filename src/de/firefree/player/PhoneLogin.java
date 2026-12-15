package de.firefree.player;

import android.content.Context;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;

/**
 * Phone login like the TV's LoginView: server field (prefilled as there), "Verbinden", then the Quick Connect code large in
 * the middle while the server waits for approval (polled every 3 s); then `done.run()`. No password is ever typed, shown or logged.
 */
final class PhoneLogin extends FrameLayout {
    private final PhoneActivity a;
    private final Jf jf;
    private final Runnable done;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScrollView sv;
    private final LinearLayout col;
    private final EditText field;
    private final TextView go, status, codeLabel, code, hint, other;
    private volatile int gen; // bumped to stop a running poll
    private volatile boolean cancelled;
    private boolean busy;
    private int lastPad;

    /** Press feedback for touch (a quick dip) plus the click through Press.click; shared by the phone pages of this agent. */
    static void tap(View v, Runnable r) {
        v.setOnTouchListener((x, e) -> {
            int m = e.getActionMasked();
            if (m == MotionEvent.ACTION_DOWN) x.animate().scaleX(.95f).scaleY(.95f).setDuration(90).start();
            else if (m == MotionEvent.ACTION_UP || m == MotionEvent.ACTION_CANCEL) x.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
            return false;
        });
        Press.click(v, 1f, .94f, r);
    }

    PhoneLogin(PhoneActivity a, Runnable done) {
        super(a);
        this.a = a;
        this.jf = a.jf;
        this.done = done;
        setBackgroundColor(Ui.BG);

        sv = new ScrollView(a);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        addView(sv, new LayoutParams(-1, -1));

        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        sv.addView(col, new ScrollView.LayoutParams(-1, -2));

        col.addView(new Logo(a, 40), new LinearLayout.LayoutParams(-2, -2));

        field = new EditText(a);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setImeOptions(EditorInfo.IME_ACTION_GO);
        field.setText(jf.server());
        field.setHint("Serveradresse");
        field.setHintTextColor(Ui.INK3);
        field.setTextColor(Ui.TEXT);
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.dp(P.T_BODY + 1));
        field.setIncludeFontPadding(false);
        field.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
        field.setBackground(Ui.box(Ui.CARD, P.R_CARD, Ui.LINE, Math.max(1, Ui.dp(1))));
        field.setOnEditorActionListener((v, act, e) -> { connect(); return true; });
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(-1, Ui.dp(52));
        fp.topMargin = Ui.dp(P.S4 + P.S2);
        fp.leftMargin = fp.rightMargin = Ui.dp(P.EDGE);
        col.addView(field, fp);

        go = Ui.text(a, "Verbinden", P.T_BODY, 0xFF000000, Ui.BOLD);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
        tap(go, this::connect);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, Ui.dp(P.CTA));
        gp.topMargin = Ui.dp(P.S2);
        gp.leftMargin = gp.rightMargin = Ui.dp(P.EDGE);
        col.addView(go, gp);

        status = Ui.text(a, "", P.T_META, Ui.TEXT2, Ui.REGULAR);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = Ui.dp(P.S2);
        sp.leftMargin = sp.rightMargin = Ui.dp(P.EDGE);
        col.addView(status, sp);

        codeLabel = Ui.text(a, "Dein Code", P.T_BODY, Ui.TEXT2, Ui.REGULAR);
        codeLabel.setVisibility(GONE);
        col.addView(codeLabel, new LinearLayout.LayoutParams(-2, -2));
        code = Ui.text(a, "", 52, Ui.TEXT, Ui.BOLD);
        code.setLetterSpacing(.14f);
        code.setVisibility(GONE);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.topMargin = Ui.dp(P.S1);
        col.addView(code, cp);
        hint = Ui.text(a, "In Jellyfin unter Quick Connect eingeben", P.T_META, Ui.TEXT2, Ui.REGULAR);
        hint.setGravity(Gravity.CENTER);
        hint.setVisibility(GONE);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.topMargin = Ui.dp(P.S2);
        col.addView(hint, hp);

        other = Ui.text(a, "Anderer Server", P.T_META, Ui.TEXT, Ui.MEDIUM);
        other.setGravity(Gravity.CENTER);
        other.setPadding(Ui.dp(P.S3), Ui.dp(P.S1), Ui.dp(P.S3), Ui.dp(P.S1));
        other.setBackground(Ui.box(0xFF1C1C1E, 20, 0x1FFFFFFF, Math.max(1, Ui.dp(1))));
        other.setVisibility(GONE);
        tap(other, this::showForm);
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(-2, -2);
        op.topMargin = Ui.dp(P.S4);
        col.addView(other, op);

        place(false);
        // keep the field above the keyboard: whatever of this page the keyboard covers becomes bottom padding of the scroller
        getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            Rect r = new Rect();
            getWindowVisibleDisplayFrame(r);
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            int over = Math.max(0, loc[1] + getHeight() - r.bottom);
            if (over != lastPad) { lastPad = over; sv.setPadding(0, 0, 0, over); }
        });
        // a prefilled server: just press the button; otherwise the field asks for the keyboard
        if (field.getText().length() == 0) post(() -> { field.requestFocus(); showKeyboard(); });
    }

    /** Vertical placement: form near the top, code in the middle of the screen. */
    private void place(boolean codeMode) {
        col.setGravity(Gravity.CENTER_HORIZONTAL | (codeMode ? Gravity.CENTER_VERTICAL : Gravity.TOP));
        col.setPadding(0, P.top + Ui.dp(codeMode ? P.S3 : 72), 0, Ui.dp(P.S4) + P.bottom);
    }

    private void showKeyboard() {
        InputMethodManager m = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.showSoftInput(field, 0);
    }

    private void hideKeyboard() {
        InputMethodManager m = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.hideSoftInputFromWindow(field.getWindowToken(), 0);
        field.clearFocus();
    }

    private void say(String s) { status.setText(s); }

    private void showCode(String c) {
        field.setVisibility(GONE);
        go.setVisibility(GONE);
        status.setVisibility(GONE);
        codeLabel.setVisibility(VISIBLE);
        code.setText(c);
        code.setVisibility(VISIBLE);
        hint.setVisibility(VISIBLE);
        other.setVisibility(VISIBLE);
        place(true);
    }

    /** Back to the server field (also after an error). */
    private void showForm() {
        gen++;
        busy = false;
        field.setVisibility(VISIBLE);
        go.setVisibility(VISIBLE);
        status.setVisibility(VISIBLE);
        codeLabel.setVisibility(GONE);
        code.setVisibility(GONE);
        hint.setVisibility(GONE);
        other.setVisibility(GONE);
        place(false);
    }

    private void connect() {
        if (busy) return;
        String in = field.getText().toString().trim();
        if (in.isEmpty()) { say("Bitte Serveradresse eingeben"); return; }
        busy = true;
        hideKeyboard();
        say("Verbinde …");
        final int my = ++gen;
        Thread t = new Thread(() -> {
            String secret, url;
            int sg; // server generation of this Quick Connect
            try {
                url = Jf.probe(in); // taken over only once Quick Connect answered (quickConnectStart)
            } catch (Exception e) {
                fail(my, "Server nicht erreichbar");
                return;
            }
            try {
                JSONObject qc = jf.quickConnectStart(url);
                secret = qc.getString("Secret");
                sg = qc.optInt("FfGen");
                String c = qc.getString("Code");
                ui.post(() -> { if (my == gen && !cancelled) showCode(c); });
            } catch (Exception e) {
                fail(my, "Quick Connect ist auf dem Server nicht verfügbar");
                return;
            }
            int misses = 0;
            while (!cancelled && my == gen) {
                try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
                if (cancelled || my != gen) return;
                try {
                    if (jf.quickConnectDone(secret, sg)) { ui.post(() -> { if (!cancelled) done.run(); }); return; }
                    misses = 0;
                } catch (Exception e) {
                    if (++misses >= 4) { fail(my, "Code abgelaufen"); return; }
                }
            }
        }, "ff-login");
        t.setDaemon(true);
        t.start();
    }

    private void fail(int my, String msg) {
        ui.post(() -> {
            if (my != gen || cancelled) return;
            showForm();
            say(msg);
        });
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelled = true;
        ui.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }
}
