package de.firefree.player;

import android.view.KeyEvent;

/** Start page of the phone ("Handy · Start"): hero with swipe, then rows (Weiterschauen, Weil du X gesehen hast, Neu, Favoriten, Empfohlen). */
final class PhoneHome extends Screen {
    final PhoneActivity a;
    private final PhoneRows.Feed feed;

    PhoneHome(PhoneActivity a) {
        super(a);
        this.a = a;
        feed = new PhoneRows.Feed(a, PhoneRows.homeRows(), "wheel");
        addView(feed, new LayoutParams(-1, -1));
    }

    void scrollTop() { feed.scrollTop(); }

    @Override void resume() { feed.resume(); }
    @Override void pause() { feed.pause(); }
    @Override void destroy() { feed.destroy(); }
    @Override void trim() { feed.trim(); }
    @Override boolean handleKey(KeyEvent e) { return false; }
}
