package de.firefree.player;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** "Fragen" above the paused player: three choices, then the answer. Back or a tap outside closes it (onDismiss resumes). */
final class AskDialog extends Dialog {
    interface Answer { String get(String question); } // blocking

    private final Activity act;
    private final boolean touch, music;
    private final Answer answer;
    private final LinearLayout col;
    private KiLight light;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** `music`: a music video, there is no plot to ask about. */
    AskDialog(Activity a, boolean touch, boolean music, Answer answer) {
        super(a, android.R.style.Theme_DeviceDefault_NoActionBar);
        this.act = a;
        this.touch = touch;
        this.answer = answer;
        this.music = music;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(Dim.U14), Ui.dp(Dim.U12), Ui.dp(Dim.U14), Ui.dp(Dim.U12));
        col.setBackground(Glass.menu(Dim.R_PANEL));
        setContentView(col);
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(0));
        w.setDimAmount(.6f);
        w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setLayout(Math.min(Ui.dp(520), a.getResources().getDisplayMetrics().widthPixels - Ui.dp(32)), -2);
        w.setGravity(Gravity.CENTER);
        setCanceledOnTouchOutside(true);
        choices();
    }

    private void choices() {
        head("Fragen");
        if (music) {
            row("Worum geht es in dem Lied?", () -> ask("Worum geht es in diesem Lied?"));
            row("Wer macht diese Musik?", () -> ask("Wer macht diese Musik? Stelle den Künstler kurz vor."));
            row("Was klingt ähnlich?", () -> ask("Welche Künstler oder Lieder klingen ähnlich?"));
        } else {
            row("Wer ist das nochmal?", () -> ask("Wer ist gerade zu sehen oder zu hören, und woher kenne ich diese Figur?"));
            row("Was ist bisher passiert?", () -> ask("Was ist bisher passiert? Fasse kurz zusammen."));
        }
        if (touch) {
            EditText in = new EditText(act);
            in.setHint("Eigene Frage …");
            in.setHintTextColor(Ui.INK3);
            in.setTextColor(Ui.TEXT);
            in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(Dim.T_BODY));
            in.setSingleLine(true);
            in.setImeOptions(EditorInfo.IME_ACTION_SEND);
            in.setBackground(Ui.box(Ui.CARD, Dim.R_CARD, 0, 0));
            in.setPadding(Ui.dp(Dim.U12), 0, Ui.dp(Dim.U12), 0);
            in.setOnEditorActionListener((v, id, e) -> { own(in.getText().toString()); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.FIELD));
            lp.topMargin = Ui.dp(Dim.U8);
            col.addView(in, lp);
        } else {
            row("Eigene Frage …", () -> TvKeyboard.ask(act, "Deine Frage", "", this::own));
        }
        if (col.getChildCount() > 1) col.getChildAt(1).requestFocus();
    }

    private void own(String q) { if (!q.trim().isEmpty() && isShowing()) ask(q.trim()); }

    private void ask(String q) {
        col.removeAllViews();
        head("Fragen");
        light.set(LoopLogic.THINK);
        TextView t = Ui.text(act, "Einen Moment …", Dim.T_BODY, Ui.TEXT, Ui.REGULAR);
        t.setLineSpacing(0, 1.2f);
        ScrollView sv = new ScrollView(act); // focused: up and down on the remote scroll a long answer
        sv.setFocusable(true);
        sv.setFocusableInTouchMode(true);
        sv.addView(t, new FrameLayout.LayoutParams(-1, -2));
        int max = Math.round(act.getResources().getDisplayMetrics().heightPixels * .6f);
        col.addView(sv, new LinearLayout.LayoutParams(-1, -2));
        sv.requestFocus();
        new Thread(() -> {
            String a = answer.get(q);
            ui.post(() -> {
                if (!isShowing()) return;
                t.setText(a);
                light.answered();
                t.post(() -> { if (t.getHeight() > max) { sv.getLayoutParams().height = max; sv.requestLayout(); } });
            });
        }, "ff-ask").start();
    }

    private void head(String s) {
        TextView h = Ui.text(act, s, Dim.T_CAPTION, Ui.INK3, Ui.BOLD);
        h.setPadding(Ui.dp(Dim.U12), 0, 0, Ui.dp(Dim.U8));
        h.setGravity(Gravity.CENTER_VERTICAL);
        if (light == null) light = KiLight.beside(h, 24, LoopLogic.SIGN, false); else light.to(h, false);
        col.addView(h, new LinearLayout.LayoutParams(-1, -2));
    }

    private void row(String label, Runnable run) {
        TextView r = Ui.text(act, label, Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(Dim.U12), 0, Ui.dp(Dim.U12), 0);
        r.setFocusable(true);
        r.setOnFocusChangeListener((v, f) -> v.setBackground(f ? Ui.box(0x1AFFFFFF, Dim.R_CARD, 0, 0) : null));
        r.setOnClickListener(v -> run.run());
        col.addView(r, new LinearLayout.LayoutParams(-1, Ui.dp(touch ? 48 : Dim.U38)));
    }
}
