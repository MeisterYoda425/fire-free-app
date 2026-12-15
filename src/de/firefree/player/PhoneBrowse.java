package de.firefree.player;

import android.view.KeyEvent;

/** Filme / Serien tab: hero + rows like the TV tabs 1 and 2 (Filme also has the Sammlungen row), "Alle" next to a row title opens the grid. */
final class PhoneBrowse extends Screen {
    final PhoneActivity a;
    private final PhoneRows.Feed feed;

    PhoneBrowse(PhoneActivity a, boolean series) {
        super(a);
        this.a = a;
        feed = new PhoneRows.Feed(a, PhoneRows.browseRows(series), series ? "wheelSeries" : "wheelMovie");
        addView(feed, new LayoutParams(-1, -1));
    }

    void scrollTop() { feed.scrollTop(); }

    @Override void resume() { feed.resume(); }
    @Override void pause() { feed.pause(); }
    @Override void destroy() { feed.destroy(); }
    @Override void trim() { feed.trim(); }
    @Override boolean handleKey(KeyEvent e) { return false; }
}
