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

/** Login: server address, then Quick Connect (code shown big, polled every 3 s). There is no password field. */
final class LoginView extends FrameLayout {
    private final Jf jf;
    private final Runnable done;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final EditText field;
    private final TextView status, codeLabel, code, hint;
    private final TextView go;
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

        field = new EditText(c);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setImeOptions(EditorInfo.IME_ACTION_GO);
        field.setText(jf.server());
        field.setHint("Serveradresse");
        field.setHintTextColor(0xFF6A6A6E);
        field.setTextColor(Ui.TEXT);
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.dp(Dim.T_BODY));
        field.setPadding(Ui.dp(Dim.S2), Ui.dp(Dim.U12), Ui.dp(Dim.S2), Ui.dp(Dim.U12));
        field.setBackground(border(false));
        field.setOnFocusChangeListener((v, f) -> v.setBackground(border(f)));
        TvKeyboard.bind((android.app.Activity) c, field);
        field.setOnEditorActionListener((v, a, e) -> { connect(); return true; });
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(-1, -2);
        fp.topMargin = Ui.dp(Dim.U36);
        col.addView(field, fp);

        go = Ui.text(c, "Verbinden", Dim.T_BODY, 0xFF000000, Ui.BOLD);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.box(0xFFFFFFFF, Dim.CTA / 2f, 0, 0));
        Focus.make(go, Dim.CTA / 2f);
        Press.click(go, Focus.SCALE, .94f, this::connect);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(Ui.dp(Dim.U180), Ui.dp(Dim.U44));
        gp.topMargin = Ui.dp(Dim.S2);
        col.addView(go, gp);

        status = Ui.text(c, "", Dim.T_META, Ui.TEXT2, Ui.REGULAR);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = Ui.dp(Dim.U18);
        col.addView(status, sp);

        codeLabel = Ui.text(c, "Dein Code", Dim.T_META, Ui.TEXT2, Ui.REGULAR);
        codeLabel.setVisibility(GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Ui.dp(Dim.U12);
        col.addView(codeLabel, lp);
        code = Ui.text(c, "", Dim.T_DISPLAY, Ui.TEXT, Ui.BOLD);
        code.setLetterSpacing(.12f);
        code.setVisibility(GONE);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.topMargin = Ui.dp(Dim.U6);
        col.addView(code, cp);
        hint = Ui.text(c, "In Jellyfin unter Quick Connect eingeben", Dim.T_META, Ui.TEXT2, Ui.REGULAR);
        hint.setVisibility(GONE);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.topMargin = Ui.dp(Dim.U14);
        col.addView(hint, hp);

        // a prefilled server (build-time default): the button is the quickest way on; otherwise the field
        post(() -> (field.getText().length() > 0 ? go : field).requestFocus());
    }

    private GradientDrawable border(boolean focused) {
        return Ui.box(Ui.CARD, Dim.R_CARD, focused ? 0xFFFFFFFF : Ui.LINE, focused ? Ui.dp(Dim.RING) : Ui.dp(Dim.HAIR));
    }

    private void say(String s) { status.setText(s); }

    private void connect() {
        if (busy) return;
        String in = field.getText().toString().trim();
        if (in.isEmpty()) { say("Bitte Serveradresse eingeben"); return; }
        busy = true;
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
                fail("Quick Connect ist auf dem Server nicht verfügbar");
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
