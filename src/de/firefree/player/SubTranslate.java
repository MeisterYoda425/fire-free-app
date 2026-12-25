package de.firefree.player;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Deutsch (übersetzt)": a text track block by block through Gemini, from the current position on, then the rest. Times stay;
 * only the line texts go out. Finished lines are kept in the app cache per title and track, so nothing is translated twice.
 * Its own thread (waits after a 429 must not block the player); interrupt() ends it.
 */
final class SubTranslate extends Thread {
    private static final int BLOCK = 80;

    interface Source { List<PlayerLogic.Cue> load() throws Exception; }
    /** Both on this thread: the listener posts to the UI itself. */
    interface Listener {
        void cues(List<PlayerLogic.Cue> cues);
        /** `working`: it goes on, not a failure. */
        void note(String text, boolean working);
    }

    private final Source source;
    private final String key, id;
    private final File dir;
    private final java.util.function.LongSupplier pos;
    private final Listener to;

    /** `id`: item, media source and track (only used to name the cache file). */
    SubTranslate(Source source, String key, String id, File cacheDir, java.util.function.LongSupplier pos, Listener to) {
        super("ff-subxlat");
        setDaemon(true);
        this.source = source;
        this.key = key;
        this.id = id;
        this.dir = new File(cacheDir, "subxlat");
        this.pos = pos;
        this.to = to;
    }

    @Override public void run() {
        List<PlayerLogic.Cue> src;
        try { src = source.load(); } catch (Exception e) { to.note("Untertitel konnten nicht geladen werden", false); return; }
        if (src.isEmpty()) return;
        Map<Integer, String> done = new HashMap<>();
        File file = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(id.getBytes(StandardCharsets.UTF_8));
            for (PlayerLogic.Cue c : src) md.update((c.start + " " + c.text + "\n").getBytes(StandardCharsets.UTF_8)); // another file in the same slot is not this one
            file = new File(dir, new java.math.BigInteger(1, md.digest()).toString(16) + ".json");
            if (file.isFile()) {
                JSONObject o = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                for (java.util.Iterator<String> k = o.keys(); k.hasNext(); ) { String n = k.next(); done.put(Integer.parseInt(n), o.getString(n)); }
            }
        } catch (Exception e) { done.clear(); }

        boolean[] blocks = new boolean[(src.size() + BLOCK - 1) / BLOCK];
        for (int b = 0; b < blocks.length; b++) {
            blocks[b] = true;
            for (int i = b * BLOCK; i < Math.min(src.size(), (b + 1) * BLOCK); i++) blocks[b] &= done.containsKey(i);
        }
        show(src, done);
        boolean told = false;
        int failed = 0; // blocks in a row without an answer
        for (int b; !isInterrupted() && (b = AiLogic.nextBlock(src, blocks, pos.getAsLong(), BLOCK)) >= 0; blocks[b] = true) {
            if (!told) { to.note("Untertitel werden übersetzt …", true); told = true; }
            int from = b * BLOCK, n = Math.min(src.size(), from + BLOCK) - from;
            try {
                String[] t = block(src, from, n);
                if (t == null) t = block(src, from, n); // wrong number of lines: once more, then the original stays
                if (t == null) continue;
                for (int i = 0; i < n; i++) done.put(from + i, t[i]);
                failed = 0;
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                // a refused key or an exhausted quota ends it; a blocked passage or a timeout only leaves this block in the original
                String s = String.valueOf(e.getMessage());
                if (s.endsWith(" key") || s.contains("HTTP 403") || s.contains("HTTP 429") || ++failed >= 3) {
                    to.note(Ai.why(e) + " · Rest bleibt im Original", false);
                    return;
                }
                continue;
            }
            if (isInterrupted()) return;
            save(file, done);
            show(src, done);
        }
    }

    private void show(List<PlayerLogic.Cue> src, Map<Integer, String> done) {
        List<PlayerLogic.Cue> out = new ArrayList<>(src.size());
        for (int i = 0; i < src.size(); i++) {
            PlayerLogic.Cue c = src.get(i);
            out.add(new PlayerLogic.Cue(c.start, c.end, done.getOrDefault(i, c.text)));
        }
        to.cues(out);
    }

    /** null = not exactly one answer per line. */
    private String[] block(List<PlayerLogic.Cue> src, int from, int count) throws Exception {
        JSONArray in = new JSONArray();
        for (int i = 0; i < count; i++) in.put(new JSONObject().put("n", i).put("t", src.get(from + i).text));
        String prompt = "Übersetze diese Untertitelzeilen eines Films natürlich ins Deutsche. Für JEDE Eingabezeile genau ein Objekt mit derselben Nummer n "
                + "und der Übersetzung t; nichts zusammenlegen, nichts teilen, nichts erklären. Zeilenumbrüche innerhalb einer Zeile beibehalten." + Ai.DATA + in;
        JSONArray a;
        String answer = Ai.gemini(key, prompt, Ai.array(Ai.object("n", Ai.type("INTEGER"), "t", Ai.type("STRING"))), 60_000, 20_000, 60_000);
        try { a = new JSONArray(answer); } catch (org.json.JSONException e) { return null; }
        List<Integer> n = new ArrayList<>();
        List<String> t = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            n.add(o == null ? -1 : o.optInt("n", -1));
            t.add(o == null ? null : o.optString("t"));
        }
        return AiLogic.map(count, n, t);
    }

    private void save(File file, Map<Integer, String> done) {
        if (file == null) return;
        try {
            dir.mkdirs();
            JSONObject o = new JSONObject();
            for (Map.Entry<Integer, String> e : done.entrySet()) o.put(String.valueOf(e.getKey()), e.getValue());
            File tmp = new File(file.getPath() + ".tmp");
            Files.write(tmp.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            android.util.Log.w(Playback.TAG, "subtitle cache not written: " + e.getClass().getSimpleName());
        }
    }
}
