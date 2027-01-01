package de.firefree.player;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;

/** Login: server address, then Quick Connect (code shown big, polled every 3 s); name and password only where Quick Connect is off. The password is never stored or logged. */
final class LoginView extends FrameLayout {
    private final Jf jf;
    private final Runnable done;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final EditText field, userF, pwF;
    private final TextView status, codeLabel, code, hint;
    private final TextView go, pwGo;
    private String pwUrl;
    private volatile boolean cancelled;
    private boolean busy;

    LoginView(Context c, Jf jf, Runnable done) {
        super(c);
        this.jf = jf;
        this.done = done;
        setBackgroundColor(Ui.BG);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        addView(col, new LayoutParams(Ui.dp(Dim.LOGIN_W), -2, Gravity.CENTER));

        col.addView(new Logo(c, 56), new LinearLayout.LayoutParams(-2, -2));

        field = input(col, "Serveradresse", InputType.TYPE_TEXT_VARIATION_URI, Dim.U36, this::connect);
        field.setText(jf.server());
        go = button(col, "Verbinden", this::connect);

        status = Ui.text(c, "", Dim.T_META, Ui.TEXT2, Ui.REGULAR);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = Ui.dp(Dim.S2);
        col.addView(status, sp);

        userF = input(col, "Benutzername", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, Dim.S2, this::pwNext);
        pwF = input(col, "Passwort", InputType.TYPE_TEXT_VARIATION_PASSWORD, Dim.S1H, this::passwordLogin); // the type hides it, also in the line of the keyboard
        pwGo = button(col, "Anmelden", this::passwordLogin);
        showPassword(null);

        codeLabel = Ui.text(c, "Dein Code", Dim.T_META, Ui.TEXT2, Ui.REGULAR);
        codeLabel.setVisibility(GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Ui.dp(Dim.S1H);
        col.addView(codeLabel, lp);
        code = Ui.text(c, "", Dim.T_DISPLAY, Ui.TEXT, Ui.BOLD);
        code.setLetterSpacing(.12f);
        code.setVisibility(GONE);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.topMargin = Ui.dp(Dim.S1);
        col.addView(code, cp);
        hint = Ui.text(c, "In Jellyfin: Profil › Quick Connect", Dim.T_META, Ui.TEXT2, Ui.REGULAR);
        hint.setVisibility(GONE);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.topMargin = Ui.dp(Dim.S1H);
        col.addView(hint, hp);

        // a prefilled server (build-time default): the button is the quickest way on; otherwise the field
        post(() -> (field.getText().length() > 0 ? go : field).requestFocus());
    }

    private GradientDrawable border(boolean focused) {
        return Ui.box(Ui.CARD, Dim.R_CARD, focused ? 0xFFFFFFFF : Ui.LINE, focused ? Ui.dp(Dim.RING) : Ui.dp(Dim.HAIR));
    }

    private EditText input(LinearLayout col, String hint, int type, int top, Runnable go) {
        EditText f = new EditText(getContext());
        f.setSingleLine(true);
        f.setInputType(InputType.TYPE_CLASS_TEXT | type);
        f.setImeOptions(EditorInfo.IME_ACTION_GO);
        f.setHint(hint);
        f.setHintTextColor(Dim.INK3);
        f.setTextColor(Ui.TEXT);
        f.setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.dp(Dim.T_BODY));
        f.setPadding(Ui.dp(Dim.S2), Ui.dp(Dim.S1H), Ui.dp(Dim.S2), Ui.dp(Dim.S1H));
        f.setBackground(border(false));
        f.setOnFocusChangeListener((v, on) -> v.setBackground(border(on)));
        TvKeyboard.bind((android.app.Activity) getContext(), f);
        f.setOnEditorActionListener((v, a, e) -> { go.run(); return true; });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = Ui.dp(top);
        col.addView(f, p);
        return f;
    }

    private TextView button(LinearLayout col, String label, Runnable r) {
        TextView t = Ui.text(getContext(), label, Dim.T_BODY, 0xFF000000, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.box(0xFFFFFFFF, Dim.CTA / 2f, 0, 0));
        Focus.make(t, Dim.CTA / 2f);
        Press.click(t, Focus.SCALE, .94f, r);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(Dim.U180), Ui.dp(Dim.U44));
        p.topMargin = Ui.dp(Dim.S2);
        col.addView(t, p);
        return t;
    }

    /** Quick Connect is off on the server `url`: name and password instead. null = hidden again. */
    private void showPassword(String url) {
        pwUrl = url;
        int v = url == null ? GONE : VISIBLE;
        userF.setVisibility(v);
        pwF.setVisibility(v);
        pwGo.setVisibility(v);
        if (url == null) { pwF.setText(""); return; }
        busy = false;
        say("Quick Connect ist auf dem Server aus. Mit Passwort anmelden:");
        userF.requestFocus();
    }

    private void pwNext() { pwF.requestFocus(); }

    private void passwordLogin() {
        if (busy || pwUrl == null) return;
        final String u = userF.getText().toString().trim(), pw = pwF.getText().toString(), url = pwUrl;
        if (u.isEmpty()) { say("Bitte Benutzername eingeben"); userF.requestFocus(); return; }
        busy = true;
        say("Melde an …");
        Thread t = new Thread(() -> {
            try {
                jf.login(url, u, pw);
                ui.post(() -> { if (!cancelled) { pwF.setText(""); done.run(); } });
            } catch (Exception e) {
                ui.post(() -> { busy = false; say(Jf.loginError(e)); });
            }
        }, "ff-login-pw");
        t.setDaemon(true);
        t.start();
    }

    private void say(String s) { status.setText(s); }

    private void connect() {
        if (busy) return;
        String in = field.getText().toString().trim();
        if (in.isEmpty()) { say("Bitte Serveradresse eingeben"); return; }
        busy = true;
        if (pwUrl != null) { go.requestFocus(); showPassword(null); }
        codeLabel.setVisibility(GONE);
        code.setVisibility(GONE);
        hint.setVisibility(GONE);
        say("Verbinde …");
        Thread t = new Thread(() -> {
            String secret, url;
            int sg; // server generation of this Quick Connect
            try {
                url = Jf.probe(in); // taken over only once Quick Connect answered (quickConnectStart)
            } catch (Exception e) {
                fail("Server nicht erreichbar");
                return;
            }
            try {
                JSONObject qc = jf.quickConnectStart(url);
                secret = qc.getString("Secret");
                sg = qc.optInt("FfGen");
                String c = qc.getString("Code");
                ui.post(() -> { say(""); codeLabel.setVisibility(VISIBLE); code.setText(c); code.setVisibility(VISIBLE); hint.setVisibility(VISIBLE); });
            } catch (Exception e) {
                if (Jf.quickConnectOff(e)) ui.post(() -> showPassword(url)); else fail("Server nicht erreichbar");
                return;
            }
            int misses = 0;
            final long dl = System.currentTimeMillis() + 9 * 60_000L; // Jellyfin drops a code after ~10 min: stop polling and say so (TV-45)
            while (!cancelled) {
                if (System.currentTimeMillis() > dl) { fail("Code abgelaufen"); return; }
                try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
                if (cancelled) return;
                try {
                    if (jf.quickConnectDone(secret, sg)) { ui.post(done); return; }
                    misses = 0;
                } catch (Exception e) {
                    if (++misses >= 4) { fail("Code abgelaufen"); return; }
                }
            }
        }, "ff-login");
        t.setDaemon(true);
        t.start();
    }

    private void fail(String msg) {
        ui.post(() -> {
            busy = false;
            codeLabel.setVisibility(GONE);
            code.setVisibility(GONE);
            hint.setVisibility(GONE);
            say(msg);
        });
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelled = true;
        super.onDetachedFromWindow();
    }
}
