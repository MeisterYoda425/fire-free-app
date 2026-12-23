package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** TV panel that asks for a 4-digit PIN (child mode). `check` gets the digits and returns an error text (shown, field cleared), or null = accepted: the panel closes, then done gets the digits. */
final class PinDialog {
    /** LEFT/RIGHT in an overlay: true = swallow it (a button, or the text edge of the field) so the focus cannot leave the overlay. */
    static boolean sideKey(int k, List<View> foc, View cur) {
        if (foc.isEmpty() || cur != foc.get(0) || !(cur instanceof EditText)) return true;
        EditText t = (EditText) cur;
        return k == KeyEvent.KEYCODE_DPAD_LEFT ? t.getSelectionStart() <= 0 : t.getSelectionEnd() >= t.length();
    }

    private PinDialog() {}

    static void ask(Activity act, Nav nav, String title, String sub, Function<String, String> check, java.util.function.Consumer<String> done) {
        final List<View> foc = new ArrayList<>();
        Overlay o = new Overlay(act) {
            @Override boolean handleKey(KeyEvent e) {
                int k = e.getKeyCode();
                if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (e.getAction() == KeyEvent.ACTION_DOWN) {
                        int i = foc.indexOf(act.getCurrentFocus()) + (k == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                        if (i >= 0 && i < foc.size()) foc.get(i).requestFocus();
                    }
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) return PinDialog.sideKey(k, foc, act.getCurrentFocus());
                return false;
            }
            @Override View first() { return foc.isEmpty() ? null : foc.get(0); }
        };
        o.setBackgroundColor(0xCC000000);
        o.setClickable(true);
        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(Ui.dp(Dim.S3), Ui.dp(Dim.S3), Ui.dp(Dim.S3), Ui.dp(Dim.S3));
        panel.setBackground(Glass.menu(Dim.R_PANEL));
        panel.addView(Ui.text(act, title, Dim.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        if (sub != null) {
            TextView s = Ui.text(act, sub, Dim.T_CAPTION, Ui.INK3, Ui.REGULAR);
            s.setLineSpacing(0, 1.25f);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
            sl.topMargin = Ui.dp(Dim.U6);
            panel.addView(s, sl);
        }
        EditText in = new EditText(act);
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        in.setFilters(new InputFilter[] {new InputFilter.LengthFilter(4)});
        in.setSingleLine(true);
        in.setGravity(Gravity.CENTER);
        in.setHint("4 Ziffern");
        in.setHintTextColor(Ui.INK3);
        in.setTextColor(Ui.TEXT);
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(Dim.T_ROW));
        in.setIncludeFontPadding(false);
        in.setBackground(Ui.box(0xFF000000, Dim.FIELD / 2f, 0xFFFFFFFF, 0));
        in.setOnFocusChangeListener((v, f) -> in.setBackground(Ui.box(0xFF000000, Dim.FIELD / 2f, 0xFFFFFFFF, f && Focus.kb ? Math.max(1, Ui.dp(Dim.RING)) : 0)));
        in.setOnClickListener(v -> ((InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE)).showSoftInput(in, 0));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.FIELD));
        il.topMargin = Ui.dp(Dim.S2);
        panel.addView(in, il);
        foc.add(in);
        TextView err = Ui.text(act, "", Dim.T_CAPTION, 0xFFFF6B6B, Ui.MEDIUM);
        err.setVisibility(View.GONE);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.topMargin = Ui.dp(Dim.U8);
        panel.addView(err, el);
        Runnable close = () -> {
            InputMethodManager im = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null) im.hideSoftInputFromWindow(in.getWindowToken(), 0);
            nav.closeOverlay();
        };
        for (int i = 0; i < 2; i++) {
            final boolean ok = i == 0;
            TextView b = Ui.text(act, ok ? "Weiter" : "Abbrechen", Dim.T_BODY, ok ? 0xFF000000 : Ui.TEXT, Ui.BOLD);
            b.setGravity(Gravity.CENTER);
            b.setBackground(Ui.box(ok ? 0xFFFFFFFF : 0xFF2A2A2C, Dim.CTA / 2f, 0, 0));
            Focus.make(b, Dim.CTA / 2f);
            Press.click(b, Focus.SCALE, .94f, () -> {
                if (!ok) { close.run(); return; }
                String e = check.apply(in.getText().toString().trim());
                if (e == null) { close.run(); done.accept(in.getText().toString().trim()); }
                else { err.setText(e); err.setVisibility(View.VISIBLE); in.setText(""); }
            });
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTA));
            bl.topMargin = Ui.dp(Dim.S1);
            panel.addView(b, bl);
            foc.add(b);
        }
        o.addView(panel, new android.widget.FrameLayout.LayoutParams(Ui.dp(Dim.U400), -2, Gravity.CENTER));
        nav.showOverlay(o);
    }
}
