package de.firefree.player;

import android.app.Activity;
import android.app.Dialog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

/**
 * The app's own keyboard on the TV. Amazon's one sometimes stays open and ignores Back, so no TV field calls it any more.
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

    private TvKeyboard(Activity a, EditText in, Runnable done) {
        this.act = a;
        this.in = in;
        digits = (in.getInputType() & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER;
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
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
            @Override public boolean onKeyDown(int k, KeyEvent e) { // a real keyboard types along
                if (k == KeyEvent.KEYCODE_DEL) { delete(); return true; }
                int c = e.getUnicodeChar();
                if (c >= ' ') { type(new String(Character.toChars(c))); return true; }
                return super.onKeyDown(k, e);
            }
        };
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(panel);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0)); // null would make the corners black
        w.setFormat(android.graphics.PixelFormat.TRANSLUCENT); // the theme's window is opaque: black corners
        w.setLayout(-2, -2);
        w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams p = w.getAttributes();
        p.y = Ui.dp(20);
        w.setAttributes(p);
        this.done = done;
        in.setSelection(in.length());
        fill();
        show();
        d.setOnDismissListener(x -> { if (open == this) open = null; });
        line.setVisibility(in.isAttachedToWindow() ? View.GONE : View.VISIBLE); // the field on the page shows the text already
        rows.post(() -> {
            int[] f = new int[2], k = new int[2];
            in.getLocationOnScreen(f);
            rows.getLocationOnScreen(k);
            if (f[1] + in.getHeight() > k[1]) line.setVisibility(View.VISIBLE); // unless the keys cover it
        });
        d.show();
        open = this;
        first().requestFocus();
    }

    private final Runnable done;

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
        line.setText(none ? in.getHint() : x.substring(0, at()) + "|" + x.substring(at()));
        line.setTextColor(none ? Ui.INK3 : Ui.TEXT);
    }

    private void finish() {
        d.dismiss();
        if (done != null) done.run();
        else if ((in.getImeOptions() & EditorInfo.IME_MASK_ACTION) > EditorInfo.IME_ACTION_NONE) in.onEditorAction(in.getImeOptions() & EditorInfo.IME_MASK_ACTION);
    }
}
