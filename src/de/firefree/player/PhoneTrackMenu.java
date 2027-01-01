package de.firefree.player;

import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The menu of one track (long press on a row, the ··· of Läuft gerade), like Spotify: Als Nächstes abspielen, Zur Warteschlange hinzufügen,
 * Zum Album, Zum Künstler, Favorit, Radio starten. The caller can add rows (remove from the queue, sleep timer) and a hook that runs
 * before a page is opened (Läuft gerade closes itself first). Network calls run on a worker thread.
 */
final class PhoneTrackMenu {
    private PhoneTrackMenu() {}

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-menu"); t.setDaemon(true); return t; });

    /** Artist id of a track from its item JSON, null when the list query did not carry it. */
    static String artistId(AudioPlayer.Track t) {
        if (t.raw == null) return null;
        for (String key : new String[] {"ArtistItems", "AlbumArtists"}) {
            JSONArray ar = t.raw.optJSONArray(key);
            if (ar != null && ar.length() > 0 && ar.optJSONObject(0) != null && !ar.optJSONObject(0).optString("Id").isEmpty()) return ar.optJSONObject(0).optString("Id");
        }
        return null;
    }

    /**
     * @param beforeNav runs on the main thread right before Zum Album / Zum Künstler push their page (may be null)
     * @param extra     adds more rows after the standard ones (may be null)
     * @param trackRows false: only the extra rows (audiobooks have no album, artist or favourite)
     */
    static void show(PhoneActivity a, AudioPlayer.Track t, boolean trackRows, Runnable beforeNav, Consumer<PhoneSheet> extra) {
        AudioPlayer ap = AudioPlayer.get(a, a.jf);
        PhoneSheet s = PhoneSheet.of(a).header(t.isExternal() ? null : t.it, t.title, t.artist.isEmpty() ? t.album : t.artist);
        ItemEdit.ask(a.jf, null); // known by the next long press at the latest
        if (t.isRadio()) {
            java.util.List<String> kept = RadioPlayer.kept(a.jf);
            if (t.title != null && !t.title.isEmpty() && !t.title.equals(t.artist)) s.row(PhoneNowIcon.PLUS, "Lied merken", t.title, () -> {
                RadioPlayer.keep(a.jf, t.title, true);
                say(a, "Lied gemerkt");
            });
            if (!kept.isEmpty()) s.row(PhoneNowIcon.QUEUE, "Gemerkte Lieder", kept.size() + " Titel", () -> showRadioSongs(a, beforeNav));
        }
        if (trackRows && !t.isExternal()) { // radio / podcast: fake id, no album, artist, favourite, playlist or download
            s.row(PhoneNowIcon.NEXT_UP, "Als Nächstes abspielen", null, () -> {
                if (ap.hasTrack()) ap.playNext(t); else single(ap, t);
                say(a, "Wird als Nächstes gespielt");
            });
            s.row(PhoneNowIcon.QUEUE, "Zur Warteschlange hinzufügen", null, () -> {
                if (ap.hasTrack()) ap.addToQueue(t); else single(ap, t);
                say(a, "Zur Warteschlange hinzugefügt");
            });
            String albumId = t.it.albumId, artistId = artistId(t);
            if (albumId != null && !albumId.isEmpty()) s.row(PhoneNowIcon.ALBUM, "Zum Album", null, () -> open(a, PhoneAlbum.ALBUM, albumId, beforeNav));
            if (artistId != null) s.row(PhoneNowIcon.ARTIST, "Zum Künstler", null, () -> open(a, PhoneAlbum.ARTIST, artistId, beforeNav));
            boolean fav = PhoneFav.is(t);
            s.row(PhoneNowIcon.HEART, fav ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen", null, () -> PhoneFav.toggle(a, a.jf, t))
                    .filled(fav).iconColor(fav ? 0xFF1ED760 : 0xFFD0D0D6);
            s.row(PhoneNowIcon.PLUS, "Zur Playlist hinzufügen", null, () -> pickPlaylist(a, java.util.Collections.singletonList(t.id())));
            s.row(PhoneNowIcon.RADIO, "Radio starten", null, () -> radio(a, t));
            int dl = Downloads.agg(a, t.id()).state;
            if (dl == DownloadLogic.DONE) s.row(PhoneNowIcon.CLOSE, "Download entfernen", null, () -> Downloads.remove(a, java.util.Collections.singletonList(t.id())));
            else if (dl != DownloadLogic.NONE) s.row(PhoneNowIcon.CLOSE, "Download abbrechen", null, () -> Downloads.remove(a, java.util.Collections.singletonList(t.id())));
            else s.row(PhoneSheet.DL, "Herunterladen", null, () -> DlButton.start(a, t.title, java.util.Collections.singletonList(Downloads.of(t))));
            if (dl != DownloadLogic.NONE) DlButton.keepRow(a, s, java.util.Collections.singletonList(t.id()));
            if (ItemEdit.may && "Audio".equals(t.it.type)) s.row(-1, "Angaben bearbeiten", null, () -> {
                if (beforeNav != null) beforeNav.run();
                a.push(new PhoneAdmin(a, PhoneAdmin.ITEM, t.id(), t.title));
            });
        }
        if (t.video()) s.row(PhoneNowIcon.NEXT_UP, "Video ansehen", null, () -> {
            List<Jf.Item> l = new ArrayList<>();
            int at = 0;
            boolean cur = ap.current() != null && ap.current().id().equals(t.id());
            for (AudioPlayer.Track x : ap.q.inOrder()) if (x.video()) { if (x.id().equals(t.id())) at = l.size(); l.add(x.it); }
            if (l.isEmpty()) l.add(t.it);
            long pos = cur ? ap.positionMs() : 0;
            ap.pause();
            PlayerActivity.playQueue(a, l, at, pos);
        });
        if (extra != null) extra.accept(s);
        s.show();
    }

    private static void single(AudioPlayer ap, AudioPlayer.Track t) {
        List<AudioPlayer.Track> l = new ArrayList<>();
        l.add(t);
        ap.playList(l, 0, false);
    }

    static void say(PhoneActivity a, String s) { Toast.makeText(a, s, Toast.LENGTH_SHORT).show(); }

    /** Fetches the album / artist item, then opens its page. */
    private static void open(PhoneActivity a, int kind, String id, Runnable beforeNav) {
        IO.execute(() -> {
            try {
                JSONObject o = new MusicApi(a.jf).detail(id);
                a.runOnUiThread(() -> {
                    if (a.isDestroyed()) return;
                    if (beforeNav != null) beforeNav.run();
                    a.push(new PhoneAlbum(a, kind, o));
                });
            } catch (Exception e) {
                a.runOnUiThread(() -> say(a, "Keine Verbindung zum Server."));
            }
        });
    }

    /** Radio: the track itself, then Jellyfin's instant mix (similar tracks) from the server. */
    static void radio(PhoneActivity a, AudioPlayer.Track seed) {
        say(a, "Radio wird gestartet …");
        IO.execute(() -> {
            List<AudioPlayer.Track> out = new ArrayList<>();
            out.add(seed);
            try {
                List<JSONObject> mix = new MusicApi(a.jf).list("/Items/" + seed.id() + "/InstantMix?userId=" + a.jf.user() + "&Limit=50&Fields=MediaSources,Genres" + MusicApi.ART);
                java.util.Set<String> seen = new java.util.HashSet<>();
                seen.add(seed.id());
                for (JSONObject o : mix) if (seen.add(o.optString("Id"))) out.add(AudioPlayer.Track.of(o));
            } catch (Exception ignored) {}
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                if (out.size() < 2) { say(a, "Für diesen Titel gibt es kein Radio."); return; }
                AudioPlayer.get(a, a.jf).playList(out, 0, false);
            });
        });
    }

    /** Spotify's "Zur Playlist hinzufügen": a sheet with "Neue Playlist" and the user's playlists. */
    static void pickPlaylist(PhoneActivity a, java.util.List<String> ids) {
        IO.execute(() -> {
            java.util.List<org.json.JSONObject> pl;
            MusicApi mapi = new MusicApi(a.jf);
            String cached = mapi.dc().get(mapi.key("m", "m_lists")); // the Musik tab's list: no request per tap
            pl = cached == null ? new ArrayList<>() : MusicApi.parse(cached);
            java.util.Collections.sort(pl, (x, y) -> Long.compare(PhoneMusic.recency(a.jf, y), PhoneMusic.recency(a.jf, x))); // recently used first
            if (pl.isEmpty()) try { pl = mapi.playlists(300); } catch (Exception e) { a.runOnUiThread(() -> say(a, "Keine Verbindung zum Server.")); return; }
            final java.util.List<org.json.JSONObject> list = pl;
            a.runOnUiThread(() -> {
                PhoneSheet s = PhoneSheet.of(a);
                s.row(PhoneNowIcon.PLUS, "Neue Playlist", null, () -> newPlaylist(a, ids));
                for (org.json.JSONObject o : list) {
                    final String id = o.optString("Id"), name = o.optString("Name");
                    int n = o.optInt("ChildCount");
                    s.row(PhoneNowIcon.QUEUE, name, n + " Titel", () -> addTo(a, id, name, ids));
                }
                s.show();
            });
        });
    }

    /** Adds to a playlist; asks first when songs are already in it. */
    private static void addTo(PhoneActivity a, String id, String name, java.util.List<String> ids) {
        IO.execute(() -> {
            try {
                java.util.List<String> fresh = AudioLogic.notIn(ids, new MusicApi(a.jf).playlistIds(id));
                int dup = ids.size() - fresh.size();
                if (dup == 0) { add(a, id, name, ids); return; }
                a.runOnUiThread(() -> {
                    PhoneSheet s = PhoneSheet.of(a).header(null, AudioLogic.dupLine(dup, ids.size()), name);
                    if (!fresh.isEmpty()) s.row(PhoneNowIcon.PLUS, "Überspringen", null, () -> IO.execute(() -> add(a, id, name, fresh)));
                    s.row(PhoneNowIcon.QUEUE, "Trotzdem hinzufügen", null, () -> IO.execute(() -> add(a, id, name, ids)));
                    s.row(PhoneNowIcon.CLOSE, "Abbrechen", null, () -> {});
                    s.show();
                });
            } catch (Exception e) { a.runOnUiThread(() -> say(a, "Hinzufügen hat nicht geklappt.")); }
        });
    }

    /** Off the main thread. */
    private static void add(PhoneActivity a, String id, String name, java.util.List<String> ids) {
        try {
            MusicApi api = new MusicApi(a.jf);
            api.addToPlaylist(id, ids);
            api.dc().remove(api.pageKey(PhoneAlbum.PLAYLIST, id)); // the playlist page shows the new track at once
            a.runOnUiThread(() -> say(a, "Zu \u201e" + name + "\u201c hinzugefügt"));
        } catch (Exception e) { a.runOnUiThread(() -> say(a, "Hinzufügen hat nicht geklappt.")); }
    }

    private static void showRadioSongs(PhoneActivity a, Runnable beforeNav) {
        PhoneSheet s = PhoneSheet.of(a);
        for (String x : RadioPlayer.kept(a.jf)) s.row(PhoneNowIcon.RADIO, x, null, () -> {
            PhoneSheet o = PhoneSheet.of(a);
            o.row(PhoneNowIcon.QUEUE, "In Fire Free suchen", x, () -> { if (beforeNav != null) beforeNav.run(); a.searchFor(x); });
            o.row(PhoneNowIcon.CLOSE, "Aus der Liste entfernen", null, () -> { RadioPlayer.keep(a.jf, x, false); say(a, "Entfernt"); });
            o.show();
        });
        s.show();
    }

    /** Administrators: puts a film or series into a collection. */
    static void pickCollection(PhoneActivity a, String itemId) {
        IO.execute(() -> {
            try {
                org.json.JSONArray l = new org.json.JSONObject(a.jf.http("GET", collections(a.jf), null)).optJSONArray("Items");
                a.runOnUiThread(() -> {
                    PhoneSheet s = PhoneSheet.of(a);
                    s.row(PhoneNowIcon.PLUS, "Neue Sammlung", null, () -> askName(a, "Neue Sammlung", "Name der Sammlung", n -> collect(a.jf, newCollection(n, itemId), n, m -> a.runOnUiThread(() -> say(a, m)))));
                    for (int i = 0; l != null && i < l.length(); i++) {
                        org.json.JSONObject o = l.optJSONObject(i);
                        s.row(PhoneNowIcon.ALBUM, o.optString("Name"), null, () -> collect(a.jf, "/Collections/" + o.optString("Id") + "/Items?ids=" + itemId, o.optString("Name"), m -> a.runOnUiThread(() -> say(a, m))));
                    }
                    s.show();
                });
            } catch (Exception e) { a.runOnUiThread(() -> say(a, "Keine Verbindung zum Server.")); }
        });
    }

    static String collections(Jf jf) { return "/Items?userId=" + jf.user() + "&Recursive=true&IncludeItemTypes=BoxSet&SortBy=SortName&EnableImages=false"; }
    static String newCollection(String name, String itemId) { return "/Collections?name=" + android.net.Uri.encode(name) + "&ids=" + itemId; }

    /** `say` gets the result, on a background thread. */
    static void collect(Jf jf, String path, String name, Consumer<String> say) {
        IO.execute(() -> {
            String m;
            try { jf.http("POST", path, null); m = "Zu „" + name + "“ hinzugefügt"; } catch (Exception e) { m = "Hinzufügen hat nicht geklappt."; }
            say.accept(m);
        });
    }

    /** Asks for a name and creates a playlist with the tracks (ids may be empty). */
    static void newPlaylist(PhoneActivity a, java.util.List<String> ids) { newPlaylist(a, ids, null); }

    static void newPlaylist(PhoneActivity a, java.util.List<String> ids, Runnable done) {
        askName(a, "Neue Playlist", "Name der Playlist", name -> IO.execute(() -> {
            try { MusicApi mapi = new MusicApi(a.jf); mapi.createPlaylist(name, ids); mapi.dc().remove(mapi.key("m", "m_lists")); a.runOnUiThread(() -> { say(a, "Playlist \u201e" + name + "\u201c erstellt"); if (done != null) done.run(); }); }
            catch (Exception e) { a.runOnUiThread(() -> say(a, "Erstellen hat nicht geklappt.")); }
        }));
    }

    /** One line of text in a dialog; an empty one keeps it open. */
    static void askName(PhoneActivity a, String title, String hint, java.util.function.Consumer<String> ok) { askLine(a, title, hint, "Erstellen", ok); }

    static void askLine(PhoneActivity a, String title, String hint, String button, java.util.function.Consumer<String> ok) {
        android.widget.EditText in = new android.widget.EditText(a);
        in.setHint(hint);
        in.setSingleLine(true);
        int pad = Ui.dp(20);
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        box.setPadding(pad, Ui.dp(P.S1), pad, 0);
        box.addView(in);
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(a, R.style.PlayerDialog)
                .setTitle(title).setView(box)
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton(button, null).create(); // listener set after show(): an empty name keeps the dialog open
        dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dlg.show();
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = in.getText().toString().trim();
            if (name.isEmpty()) { in.setError("Bitte etwas eingeben"); in.requestFocus(); return; }
            dlg.dismiss();
            ok.accept(name);
        });
        in.requestFocus();
    }
}
