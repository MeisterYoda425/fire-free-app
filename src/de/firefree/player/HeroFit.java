package de.firefree.player;

import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Keeps a bottom-anchored hero text block below the header: shrinks the logo first, then the description to 2 lines. */
final class HeroFit {
    /** Free space between the header bottom and the block's top edge (dp, before scaling). */
    private static final int MIN_LOGO = 28;

    private HeroFit() {}

    static void attach(LinearLayout block, ImageView logo, TextView desc, int bottomMarginDp) {
        block.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            View host = (View) block.getParent();
            if (host == null || host.getHeight() == 0) return;
            int avail = host.getHeight() - Ui.dp(bottomMarginDp) - Ui.dp(Dim.BAR_BOTTOM + Dim.S3);
            if (b - t <= avail) return;
            block.post(() -> shrink(logo, desc));
        });
    }

    /** Sets the logo to fit 360 x 110 dp (aspect kept) and restores the full description height. */
    static void setLogo(ImageView logo, TextView desc, int bw, int bh) {
        float s = Math.min(Ui.dp(Dim.LOGO_W) / (float) bw, Ui.dp(Dim.LOGO_H) / (float) bh);
        ViewGroup.LayoutParams lp = logo.getLayoutParams();
        lp.width = Math.max(1, Math.round(bw * s));
        lp.height = Math.max(1, Math.round(bh * s));
        logo.setLayoutParams(lp);
        desc.setMaxLines(3);
    }

    private static void shrink(ImageView logo, TextView desc) {
        ViewGroup.LayoutParams lp = logo.getLayoutParams();
        if (logo.getVisibility() == View.VISIBLE && lp.height > Ui.dp(Dim.LOGO_MIN)) {
            lp.width = Math.round(lp.width * .85f);
            lp.height = Math.round(lp.height * .85f);
            logo.setLayoutParams(lp);
        } else if (desc.getMaxLines() > 2) {
            desc.setMaxLines(2);
        } else if (logo.getVisibility() == View.VISIBLE && lp.height > Ui.dp(MIN_LOGO)) {
            lp.width = Math.round(lp.width * .85f);
            lp.height = Math.round(lp.height * .85f);
            logo.setLayoutParams(lp);
        }
    }
}
