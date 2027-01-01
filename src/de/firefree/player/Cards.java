package de.firefree.player;

import android.app.Activity;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The card shapes of the preview: poster (2:3), landscape card with progress bar, round person photo. */
final class Cards {
    private Cards() {}

    static final class C {
        View wrap;      // direct child of the row
        View focus;     // the focusable picture
        RoundImage pic;
        Jf.Item item;
    }

    // the phone shows the same cards, from closer
    private static int caption(Activity a) { return a instanceof PhoneActivity ? P.T_CAPTION : Dim.T_CAPTION; }
    private static int quiet(Activity a) { return a instanceof PhoneActivity ? Ui.INK3 : Dim.INK3; }

    /** White pill with a number (unwatched episodes), top right of a poster. */
    static View count(Activity a, int n) {
        TextView t = Ui.text(a, String.valueOf(n), Dim.T_TAG, 0xFF000000, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1), 0);
        t.setBackground(Ui.box(0xFFFFFFFF, Dim.R_SMALL, 0, 0));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, Ui.dp(Dim.BADGE), Gravity.TOP | Gravity.END);
        lp.topMargin = Ui.dp(Dim.S1);
        lp.rightMargin = Ui.dp(Dim.S1);
        t.setLayoutParams(lp);
        return t;
    }

    /** Small age-rating sticker (green 12, blue 16 ...) bottom right. */
    static View fsk(Activity a, String rating, int rightDp) {
        String label = ShowLogic.fsk(rating);
        if (label == null) return null;
        String n = label.substring(4);
        int bg = n.equals("0") ? 0xFFF2F2F2 : n.equals("6") ? 0xFFF5D33A : n.equals("12") ? 0xFF4CC05A : n.equals("16") ? 0xFF4A90E2 : 0xFFE5483F;
        TextView t = Ui.text(a, n, Dim.T_TAG, bg == 0xFF4A90E2 || bg == 0xFFE5483F ? 0xFFFFFFFF : 0xFF000000, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(Ui.dp(Dim.BADGE));
        t.setPadding(Ui.dp(Dim.S0), 0, Ui.dp(Dim.S0), 0);
        t.setBackground(Ui.box(bg, Dim.R_TAG, 0, 0));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, Ui.dp(Dim.BADGE), Gravity.BOTTOM | Gravity.END);
        lp.bottomMargin = Ui.dp(Dim.S0);
        lp.rightMargin = Ui.dp(rightDp);
        t.setLayoutParams(lp);
        return t;
    }

    /** White check disc ("seen"), bottom right. */
    static View seen(Activity a) {
        IconView v = new IconView(a, IconView.CHECK, 11);
        v.setColor(0xFF000000);
        v.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(Dim.BADGE), Ui.dp(Dim.BADGE), Gravity.BOTTOM | Gravity.END);
        lp.bottomMargin = Ui.dp(Dim.S0);
        lp.rightMargin = Ui.dp(Dim.S0);
        v.setLayoutParams(lp);
        return v;
    }

    /**
     * Poster card. captionMode 0 = no caption, 1 = title (13/600) + year (12) like "Ähnliche Titel", 2 = grid (12/600 + 10).
     * rightMarginPx = gap to the next card.
     */
    static C poster(Activity a, Jf.Item it, float wDp, float hDp, int captionMode, boolean stickers, int rightMarginPx) {
        C c = new C();
        c.item = it;
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false);
        wrap.setLayoutParams(lp(Ui.dp(wDp), -2, rightMarginPx));
        FrameLayout f = new FrameLayout(a);
        f.setClipChildren(false);
        RoundImage img = new RoundImage(a, Ui.dp(Dim.R_CARD));
        f.addView(img, new FrameLayout.LayoutParams(-1, -1));
        img.film = it;
        Img.later(img, Jf.poster(it, Math.min(1080, Ui.dp(hDp))));
        if ("Series".equals(it.type) && it.unplayed > 0) f.addView(count(a, it.unplayed));
        if (stickers) {
            if (it.isPlayed) f.addView(seen(a));
            View k = fsk(a, it.rating, it.isPlayed ? 26 : 5);
            if (k != null) f.addView(k);
        }
        Focus.make(f, Dim.R_CARD);
        wrap.addView(f, new LinearLayout.LayoutParams(Ui.dp(wDp), Ui.dp(hDp)));
        if (captionMode > 0) {
            TextView t = Ui.text(a, it.name, captionMode == 1 ? Dim.T_META : caption(a), Ui.TEXT, Ui.MEDIUM);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
            tl.topMargin = Ui.dp(captionMode == 1 ? 11 : 7);
            wrap.addView(t, tl);
            String below = !it.isEpisode() ? it.year > 0 ? String.valueOf(it.year) : null : it.series == null ? it.episodeLabel(" · ") : it.episodeLabel(" · ") + " · " + it.name;
            if (it.isEpisode() && it.series != null) t.setText(it.series); // its own title alone says little
            if (below != null) {
                TextView y = Ui.text(a, below, caption(a), quiet(a), Ui.REGULAR);
                y.setSingleLine(true);
                y.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams yl = new LinearLayout.LayoutParams(-1, -2);
                yl.topMargin = Ui.dp(captionMode == 1 ? 2 : 1);
                wrap.addView(y, yl);
            }
        }
        c.wrap = wrap;
        c.focus = f;
        c.pic = img;
        return c;
    }

    /** Bonus-row card of a theme song (Jf.themeSongs JSON): the title's wide art, darkened, with a music note on it. */
    static C song(Activity a, org.json.JSONObject s, float wDp, float hDp, int picW, int rightMarginPx) {
        Jf.Item it = Jf.item(s);
        org.json.JSONObject ow = s.optJSONObject("FfOwner");
        C c = landscape(a, it, Jf.landscape(ow == null ? it : Jf.item(ow), picW), wDp, hDp, it.name, ThemeLogic.songSub(it.runTicks), rightMarginPx);
        View dim = new View(a);
        dim.setBackground(Ui.box(0x99000000, Dim.R_CARD, 0, 0));
        ((FrameLayout) c.focus).addView(dim, new FrameLayout.LayoutParams(-1, -1));
        IconView n = new IconView(a, IconView.NOTE, 30);
        n.setColor(0xFFFFFFFF);
        ((FrameLayout) c.focus).addView(n, new FrameLayout.LayoutParams(-1, -1));
        return c;
    }

    /** 16:9 card with a progress bar and two caption lines ("Weiterschauen"). pic = which picture to show. */
    static C landscape(Activity a, Jf.Item it, Jf.Pic pic, float wDp, float hDp, String top, String sub, int rightMarginPx) {
        C c = new C();
        c.item = it;
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false);
        wrap.setLayoutParams(lp(Ui.dp(wDp), -2, rightMarginPx));
        FrameLayout f = new FrameLayout(a);
        f.setClipChildren(false);
        RoundImage img = new RoundImage(a, Ui.dp(Dim.R_CARD));
        f.addView(img, new FrameLayout.LayoutParams(-1, -1));
        Img.later(img, pic);
        float frac = it.runTicks > 0 && it.posTicks > 0 ? Math.min(1f, it.posTicks / (float) it.runTicks) : (float) (it.played / 100.0);
        if (frac > 0.005f) {
            int tw = Ui.dp(wDp - 20);
            View track = new View(a);
            track.setBackground(Ui.box(0x40FFFFFF, Dim.R_BAR, 0, 0));
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(tw, Ui.dp(Dim.U3), Gravity.BOTTOM | Gravity.START);
            tl.leftMargin = Ui.dp(Dim.S1H);
            tl.bottomMargin = Ui.dp(Dim.S1);
            f.addView(track, tl);
            View fill = new View(a);
            fill.setBackground(Ui.box(0xFFFFFFFF, Dim.R_BAR, 0, 0));
            FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(Math.max(Ui.dp(Dim.U3), Math.round(tw * frac)), Ui.dp(Dim.U3), Gravity.BOTTOM | Gravity.START);
            fl.leftMargin = Ui.dp(Dim.S1H);
            fl.bottomMargin = Ui.dp(Dim.S1);
            f.addView(fill, fl);
        }
        Focus.make(f, Dim.R_CARD);
        wrap.addView(f, new LinearLayout.LayoutParams(Ui.dp(wDp), Ui.dp(hDp)));
        if (top != null) {
            TextView t = Ui.text(a, top, Dim.T_META, Ui.TEXT, Ui.MEDIUM);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
            tl.topMargin = Ui.dp(Dim.S1H);
            wrap.addView(t, tl);
        }
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(a, sub, caption(a), quiet(a), Ui.REGULAR);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
            sl.topMargin = Ui.dp(Dim.RING);
            wrap.addView(s, sl);
        }
        c.wrap = wrap;
        c.focus = f;
        c.pic = img;
        return c;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, int right) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h);
        l.rightMargin = right;
        return l;
    }

    /** "Noch 10 Min." / "Weniger als 1 Min." for a started item, else null. */
    static String remaining(Jf.Item it) {
        if (it.runTicks <= 0 || it.posTicks <= 0) return null;
        long left = (it.runTicks - it.posTicks) / 600_000_000L;
        long leftTicks = it.runTicks - it.posTicks;
        if (leftTicks < 600_000_000L) return "Weniger als 1 Min.";
        return "Noch " + Ui.duration(Math.max(1, left));
    }
}
