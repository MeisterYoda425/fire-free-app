package de.firefree.player;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.View;
import org.json.JSONObject;

/** An album, artist or playlist page on its own (TV), opened from the search: Back returns to the results. */
final class AlbumScreen extends Screen implements AlbumView.Host, AudioPlayer.Listener {
    private final MainActivity act;
    private final AudioPlayer ap;
    private final AlbumView page;

    AlbumScreen(MainActivity a, Jf jf, int kind, JSONObject item) {
        super(a);
        act = a;
        ap = AudioPlayer.get(a, jf);
        page = new AlbumView(a, jf, new MusicApi(jf), ap, this, kind, item);
        setBackgroundColor(Ui.BG);
        addView(page, new LayoutParams(-1, -1));
        ap.addListener(this);
    }

    void firstFocus() { page.firstFocus(); }
    void playWhenLoaded() { page.playWhenLoaded(); }

    @Override public Nav nav() { return act; }
    @Override public int tab() { return 3; } // Musik
    @Override public AudioPlayer ap() { return ap; }
    @Override public void closeDetail() { act.back(); }
    @Override public void openAlbum(JSONObject al) { act.openMusic(AlbumView.ALBUM, al); }
    @Override public void openArtist(JSONObject ar) { act.openMusic(AlbumView.ARTIST, ar); }
    @Override public void changed(int what) { page.playingChanged(); }

    @Override void rememberFocus() { page.parked(); }
    @Override void restoreFocus() { page.restoreFocus(); }
    @Override void trim() { page.trim(); }
    @Override void resume() { page.windowPics(); }
    @Override void destroy() { ap.removeListener(this); page.destroy(); }

    @Override
    boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (!Dpad.isArrow(k)) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        View f = act.getCurrentFocus();
        if (f == null || !f.isAttachedToWindow()) page.firstFocus(); else Dpad.dispatch(page.blocks(), k, f);
        return true;
    }
}
