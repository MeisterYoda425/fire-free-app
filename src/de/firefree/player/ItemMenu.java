package de.firefree.player;

import android.app.Activity;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/** TV item menu (MENU / long press OK on a poster or episode row): details, "Später ansehen", watched flag, favorite. HomeView has its own with row reloads. */
final class ItemMenu {
    private ItemMenu() {}

    private interface Job { void run() throws Exception; }

    static void show(Activity act, Nav nav, Jf jf, Jf.Item it, Runnable changed) {
        List<Overlays.Row> rows = new ArrayList<>();
        final boolean set = "BoxSet".equals(it.type);
        final String tid = Browse.laterId(it);
        rows.add(Overlays.Row.head(it.isEpisode() && it.series != null ? it.series : it.name));
        rows.add(new Overlays.Row("Details", null, () -> {
            if ("Book".equals(it.type)) { BookReader.open(act, it.id); return; }
            if (set) {
                Grid g = new Grid();
                g.title = it.name; g.parentId = it.id; g.sortBy = "PremiereDate"; g.ascending = true;
                nav.openGrid(g);
            } else nav.openDetail(it.id);
        }).first());
        if (!set) {
            final boolean later = Browse.isLater(jf, tid);
            rows.add(new Overlays.Row(later ? "Von der Merkliste nehmen" : "Merken", null,
                    () -> bg(act, () -> Browse.setLater(jf, tid, !later), later ? "Entfernt" : "Zur Merkliste hinzugefügt", changed)));
            rows.add(new Overlays.Row(it.isPlayed ? "Als ungesehen markieren" : "Als gesehen markieren", null,
                    () -> Overlays.all(act, nav, it, !it.isPlayed, () -> bg(act, () -> { jf.setPlayed(it.id, !it.isPlayed); it.isPlayed = !it.isPlayed; }, it.isPlayed ? "Als ungesehen markiert" : "Als gesehen markiert", changed))));
            rows.add(new Overlays.Row(it.isFav ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen", null,
                    () -> bg(act, () -> { jf.setFavorite(tid, !it.isFav); it.isFav = !it.isFav; }, it.isFav ? "Aus Favoriten entfernt" : "Zu Favoriten hinzugefügt", changed)));
        }
        Overlays.menuAt(act, nav, rows);
    }

    private static void bg(Activity act, Job j, String done, Runnable changed) {
        Thread t = new Thread(() -> {
            try {
                j.run();
                act.runOnUiThread(() -> { Toast.makeText(act, done, Toast.LENGTH_SHORT).show(); if (changed != null) changed.run(); });
            } catch (Exception e) {
                act.runOnUiThread(() -> Toast.makeText(act, "Das hat nicht geklappt", Toast.LENGTH_SHORT).show());
            }
        }, "ff-item");
        t.setDaemon(true);
        t.start();
    }
}
