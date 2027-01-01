package de.firefree.player;

import android.content.Context;
import android.graphics.Outline;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Episode view inside the player (like Moonfin): a glass sheet at the bottom with season chips and a horizontal row of the
 * season's episodes (still, "E5 · Titel", runtime, progress / watched). The video keeps running behind it. TV: up/down between
 * chips and episodes, left/right inside a row, OK plays (season chip: loads it), long OK / Menu / Info shows the overview,
 * Back closes. Phone: tap plays, long press shows the overview. Pictures are small (320 px) and dropped when the sheet closes.
 */
final class EpisodePanel {
    interface Host {
        void playEpisode(Jf.Item it);
        void episodesClosed();
        /** Runs a blocking job off the UI thread. */
        void bg(Runnable r);
        void post(Runnable r);
    }

    private static final int CARD_W = 208, CARD_H = 117, CHIP_H = 30;

    final FrameLayout view;
    private final Context ctx;
    private final boolean touch;
    private final Host host;
    private final Playback pb;
    private final String seriesId, currentId;
    private final LinearLayout chips, row;
    private final HorizontalScrollView chipScroll, rowScroll;
    private final TextView overview, status;
    private final List<Jf.Item> seasons = new ArrayList<>(), eps = new ArrayList<>();
    private final List<View> cards = new ArrayList<>(), chipViews = new ArrayList<>();
    private int zone = 1, selChip, selEp, gen, seasonGen; // zone 0 = season chips, 1 = episodes
    private boolean open;
    private String seasonId;

    EpisodePanel(Context c, Host h, Playback pb, String seriesId, String seasonId, String currentId) {
        ctx = c; host = h; this.pb = pb; this.seriesId = seriesId; this.seasonId = seasonId; this.currentId = currentId;
        touch = !PhoneActivity.isTv(c);
        view = new FrameLayout(c);
        view.setVisibility(View.GONE);
        if (touch) view.setOnClickListener(v -> close()); // a tap above the sheet closes it
        LinearLayout sheet = new LinearLayout(c);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Glass.sheet(Dim.R_PANEL));
        sheet.setPadding(0, Ui.dp(Dim.S2), 0, Ui.dp(Dim.S2));
        sheet.setClickable(true);
        chips = new LinearLayout(c);
        chips.setPadding(Ui.dp(Dim.EDGE), 0, Ui.dp(Dim.EDGE), 0);
        chipScroll = new HorizontalScrollView(c);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chipScroll.addView(chips);
        sheet.addView(chipScroll, new LinearLayout.LayoutParams(-1, Ui.dp(CHIP_H + Dim.S1)));
        row = new LinearLayout(c);
        row.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.EDGE), Ui.dp(Dim.S1));
        row.setClipToPadding(false); // the selected card grows into the padding
        rowScroll = new HorizontalScrollView(c);
        rowScroll.setHorizontalScrollBarEnabled(false);
        rowScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rowScroll.setClipToPadding(false);
        rowScroll.addView(row);
        LinearLayout.LayoutParams lr = new LinearLayout.LayoutParams(-1, -2);
        lr.topMargin = Ui.dp(Dim.S1);
        sheet.addView(rowScroll, lr);
        status = Ui.text(c, "Lade …", Dim.T_META, 0xFFB0B0B0, Ui.MEDIUM);
        Spinner.onLoadingText(status);
        status.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S2), 0, Ui.dp(Dim.S2));
        sheet.addView(status, new LinearLayout.LayoutParams(-1, -2));
        overview = Ui.text(c, "", Dim.T_META, 0xFFD0D0D6, Ui.REGULAR);
        overview.setMaxLines(3);
        overview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        overview.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.EDGE), 0);
        overview.setVisibility(View.GONE);
        sheet.addView(overview, new LinearLayout.LayoutParams(-1, -2));
        view.addView(sheet, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
    }

    boolean isOpen() { return open; }

    void show() {
        if (open) return;
        open = true;
        view.setVisibility(View.VISIBLE);
        view.setAlpha(0f);
        view.setTranslationY(Ui.dp(Dim.S4));
        view.animate().alpha(1f).translationY(0).setDuration(200).start();
        zone = 1;
        final int g = ++seasonGen; // own counter: loadSeason() below moves `gen`
        host.bg(() -> {
            List<Jf.Item> s;
            try { s = pb.seasons(seriesId); } catch (Exception e) { s = new ArrayList<>(); }
            final List<Jf.Item> fs = s;
            host.post(() -> { if (g == seasonGen && open) setSeasons(fs); });
        });
        loadSeason(seasonId);
    }

    void close() {
        if (!open) return;
        open = false;
        gen++;
        seasonGen++;
        view.animate().cancel();
        view.animate().alpha(0f).translationY(Ui.dp(Dim.S2)).setDuration(160).withEndAction(() -> {
            if (open) return;
            view.setVisibility(View.GONE);
            row.removeAllViews(); // the pictures go with the views
            chips.removeAllViews();
            cards.clear(); chipViews.clear(); eps.clear(); seasons.clear();
        }).start();
        overview.setVisibility(View.GONE);
        host.episodesClosed();
    }

    private void setSeasons(List<Jf.Item> l) {
        seasons.clear();
        seasons.addAll(l);
        chips.removeAllViews();
        chipViews.clear();
        for (int i = 0; i < l.size(); i++) {
            Jf.Item s = l.get(i);
            TextView t = Ui.text(ctx, s.episode == 0 ? "Extras" : s.name == null || s.name.isEmpty() ? "Staffel " + s.episode : s.name, Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(Dim.S2), 0, Ui.dp(Dim.S2), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(CHIP_H));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.S1);
            final int k = i;
            if (touch) t.setOnClickListener(v -> { selChip = k; pickSeason(); });
            chips.addView(t, lp);
            chipViews.add(t);
            if (s.id.equals(seasonId)) selChip = i;
        }
        paint();
    }

    private void pickSeason() {
        if (selChip < 0 || selChip >= seasons.size() || selChip >= chipViews.size()) return;
        String id = seasons.get(selChip).id;
        if (id.equals(seasonId) && !eps.isEmpty()) { zone = 1; paint(); return; }
        seasonId = id;
        loadSeason(id);
    }

    private void loadSeason(String id) {
        final int g = ++gen;
        row.removeAllViews();
        cards.clear();
        eps.clear();
        overview.setVisibility(View.GONE);
        status.setText("Lade …");
        status.setVisibility(View.VISIBLE);
        if (id == null) { status.setText("Keine Folgen gefunden"); return; }
        host.bg(() -> {
            List<Jf.Item> l;
            try { l = pb.episodes(seriesId, id); } catch (Exception e) { l = null; }
            final List<Jf.Item> fl = l;
            host.post(() -> { if (g == gen && open) setEpisodes(fl); });
        });
    }

    private void setEpisodes(List<Jf.Item> l) {
        if (l == null || l.isEmpty()) { status.setText(l == null ? "Folgen konnten nicht geladen werden" : "Keine Folgen"); return; }
        status.setVisibility(View.GONE);
        eps.addAll(l);
        selEp = 0;
        for (int i = 0; i < l.size(); i++) {
            Jf.Item it = l.get(i);
            if (it.id.equals(currentId)) selEp = i;
            View card = card(it, i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(CARD_W), -2);
            if (i > 0) lp.leftMargin = Ui.dp(Dim.GAP);
            row.addView(card, lp);
            cards.add(card);
        }
        zone = 1;
        paint();
        row.post(this::scrollToSel);
    }

    private View card(Jf.Item it, int i) {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        FrameLayout pic = new FrameLayout(ctx);
        pic.setClipToOutline(true);
        pic.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(Dim.R_SMALL)); }
        });
        pic.setBackgroundColor(0xFF2A2A2C);
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        pic.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        final int g = gen;
        Img.get(ctx, Jf.still(it, 320).url, () -> open && g == gen, b -> { if (b != null && open && g == gen) iv.setImageBitmap(b); });
        if (it.isPlayed) {
            TextView ck = Ui.text(ctx, "✓", Dim.T_META, 0xFF000000, Ui.BOLD);
            ck.setGravity(Gravity.CENTER);
            ck.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
            FrameLayout.LayoutParams lc = new FrameLayout.LayoutParams(Ui.dp(Dim.BADGE), Ui.dp(Dim.BADGE), Gravity.TOP | Gravity.END);
            lc.setMargins(0, Ui.dp(Dim.S1), Ui.dp(Dim.S1), 0);
            pic.addView(ck, lc);
        } else if (it.played > 0) {
            View bg = new View(ctx);
            bg.setBackgroundColor(0x66FFFFFF);
            pic.addView(bg, new FrameLayout.LayoutParams(-1, Ui.dp(Dim.NUDGE + 1), Gravity.BOTTOM));
            View f = new View(ctx);
            f.setBackgroundColor(0xFFFFFFFF);
            pic.addView(f, new FrameLayout.LayoutParams(Math.round(Ui.dp(CARD_W) * (float) Math.min(1, it.played / 100)), Ui.dp(Dim.NUDGE + 1), Gravity.BOTTOM | Gravity.START));
        }
        if (it.id.equals(currentId)) {
            TextView now = Ui.text(ctx, "Läuft", Dim.T_CAPTION, 0xFF000000, Ui.BOLD);
            now.setBackground(Ui.box(0xFFFFFFFF, Dim.R_TAG, 0, 0));
            now.setPadding(Ui.dp(Dim.S0 + 2), Ui.dp(1), Ui.dp(Dim.S0 + 2), Ui.dp(1));
            FrameLayout.LayoutParams ln = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            ln.setMargins(Ui.dp(Dim.S1), Ui.dp(Dim.S1), 0, 0);
            pic.addView(now, ln);
        }
        c.addView(pic, new LinearLayout.LayoutParams(-1, Ui.dp(CARD_H)));
        TextView t = Ui.text(ctx, (it.season == 0 ? "Extra" : "E" + it.episode) + " · " + it.name, Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lt = new LinearLayout.LayoutParams(-1, -2);
        lt.topMargin = Ui.dp(Dim.S1);
        c.addView(t, lt);
        long min = it.runTicks / 600_000_000L;
        String meta = min > 0 ? min + " Min." : "";
        if (!it.isPlayed && it.posTicks > 0 && it.runTicks > 0) meta += (meta.isEmpty() ? "" : " · ") + "noch " + Math.max(1, (it.runTicks - it.posTicks) / 600_000_000L) + " Min.";
        c.addView(Ui.text(ctx, meta, Dim.T_CAPTION, Dim.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        if (touch) {
            c.setOnClickListener(v -> { selEp = i; host.playEpisode(it); });
            c.setOnLongClickListener(v -> { selEp = i; paint(); toggleOverview(); return true; });
        }
        c.setPivotX(Ui.dp(CARD_W) / 2f);
        c.setPivotY(Ui.dp(CARD_H) / 2f);
        return c;
    }

    private void toggleOverview() {
        if (selEp < 0 || selEp >= eps.size()) return;
        String o = eps.get(selEp).overview;
        if (overview.getVisibility() == View.VISIBLE) { overview.setVisibility(View.GONE); return; }
        overview.setText(o == null || o.isEmpty() ? "Keine Beschreibung" : Jf.plain(o));
        overview.setVisibility(View.VISIBLE);
    }

    /** Selection: white chip / ring + slight zoom on the card (TV); the phone only shows the current season chip. */
    private void paint() {
        for (int i = 0; i < chipViews.size(); i++) {
            TextView t = (TextView) chipViews.get(i);
            boolean cur = i < seasons.size() && seasons.get(i).id.equals(seasonId), focus = !touch && zone == 0 && i == selChip;
            t.setBackground(focus ? Ui.box(0xFFFFFFFF, CHIP_H / 2f, 0, 0) : cur ? Glass.pill(CHIP_H) : null);
            t.setTextColor(focus ? 0xFF000000 : cur ? 0xFFFFFFFF : 0xFFB0B0B0);
        }
        for (int i = 0; i < cards.size(); i++) {
            View c = cards.get(i);
            boolean f = !touch && zone == 1 && i == selEp;
            View pic = ((LinearLayout) c).getChildAt(0);
            pic.setForeground(f ? Ui.box(0, Dim.R_SMALL, 0xFFFFFFFF, Ui.dp(Dim.RING)) : null);
            float s = f ? Dim.FOCUS_SCALE : 1f;
            if (c.getScaleX() != s) c.animate().scaleX(s).scaleY(s).setDuration(120).start();
        }
        if (overview.getVisibility() == View.VISIBLE && selEp >= 0 && selEp < eps.size()) {
            String o = eps.get(selEp).overview;
            overview.setText(o == null || o.isEmpty() ? "Keine Beschreibung" : Jf.plain(o));
        }
    }

    private static void glide(HorizontalScrollView v, int x) {
        Glide.x(v, Math.max(0, Math.min(x, v.getChildAt(0).getWidth() + v.getPaddingLeft() + v.getPaddingRight() - v.getWidth())));
    }

    private void scrollToSel() {
        if (zone == 1 && selEp >= 0 && selEp < cards.size()) {
            View c = cards.get(selEp);
            glide(rowScroll, c.getLeft() - (rowScroll.getWidth() - c.getWidth()) / 2);
        } else if (zone == 0 && selChip >= 0 && selChip < chipViews.size()) {
            View c = chipViews.get(selChip);
            glide(chipScroll, c.getLeft() - Ui.dp(Dim.EDGE));
        }
    }

    /** TV keys while the sheet is open; true = taken. `longPress`: OK held (key repeat). */
    boolean key(int k, boolean longPress) {
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) { close(); return true; }
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_INFO || ok && longPress && zone == 1) { toggleOverview(); return true; }
        if (k == KeyEvent.KEYCODE_DPAD_UP) { if (zone == 1 && !chipViews.isEmpty()) zone = 0; }
        else if (k == KeyEvent.KEYCODE_DPAD_DOWN) { if (zone == 0) zone = 1; else return true; } // stop at the last row: no accidental exit (TV-54)
        else if (k == KeyEvent.KEYCODE_DPAD_LEFT) { if (zone == 0) selChip = Math.max(0, selChip - 1); else selEp = Math.max(0, selEp - 1); }
        else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) { if (zone == 0) selChip = Math.max(0, Math.min(chipViews.size() - 1, selChip + 1)); else selEp = Math.max(0, Math.min(cards.size() - 1, selEp + 1)); }
        else if (ok) {
            if (zone == 0) pickSeason();
            else if (selEp >= 0 && selEp < eps.size()) host.playEpisode(eps.get(selEp));
            return true;
        } else return false;
        paint();
        scrollToSel();
        return true;
    }
}
