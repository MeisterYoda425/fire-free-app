package de.firefree.player;

import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Typed settings editor on top of a JSON object from the server (user policy, server / encoding / network configuration, library options).
 * Rows come from an AdminLogic field spec; only keys the server really sent are shown. Saving posts the freshly loaded object with only the
 * changed keys replaced (so unknown keys of other server versions survive). Pure parts (parsing, diffing, self-protection): AdminLogic.
 */
final class AdminForm {
    private final PhoneAdmin p;
    private final List<AdminLogic.Field> fields;
    private JSONObject json;
    private final Map<String, Object> orig = new LinkedHashMap<>(), work = new LinkedHashMap<>();
    private final Map<String, TextView> vals = new HashMap<>();
    private final boolean self; // the signed-in admin: IsAdministrator / IsDisabled are locked
    private final String path, warn;
    private final java.util.function.Function<JSONObject, String> bodyOf;
    private TextView saveBtn;
    Runnable onSaved;

    AdminForm(PhoneAdmin p, List<AdminLogic.Field> fields, JSONObject json, String path, java.util.function.Function<JSONObject, String> bodyOf, String warn, boolean self) {
        this.p = p;
        this.fields = fields;
        this.json = json;
        this.path = path;
        this.bodyOf = bodyOf;
        this.warn = warn;
        this.self = self;
        load();
    }

    private void load() {
        orig.clear();
        work.clear();
        for (AdminLogic.Field f : fields) if (!f.type.equals("h") && (json.has(f.key) || f.nullable || f.key.equals("MaxParentalRating"))) orig.put(f.key, read(f)); // the server leaves out nulls
        work.putAll(orig);
    }

    boolean dirty() { return !AdminLogic.changed(orig, work).isEmpty(); }

    private Object read(AdminLogic.Field f) {
        Object v = json.opt(f.key);
        boolean list = f.type.equals("l") || f.type.equals("m") || f.type.equals("f");
        if (v == null || v == JSONObject.NULL) return f.type.equals("p") ? "" : list ? new ArrayList<String>() : null;
        if (v instanceof JSONArray) {
            List<String> l = new ArrayList<>();
            for (int i = 0; i < ((JSONArray) v).length(); i++) l.add(((JSONArray) v).optString(i));
            return l;
        }
        if (v instanceof Boolean) return v;
        if (v instanceof Number) {
            if (f.type.equals("p")) return String.valueOf(((Number) v).longValue());
            return f.type.equals("d") ? (Object) Double.valueOf(((Number) v).doubleValue()) : (Object) Long.valueOf(((Number) v).longValue());
        }
        return String.valueOf(v);
    }

    private Object toJson(AdminLogic.Field f, Object v) {
        if (v == null) return JSONObject.NULL;
        if (v instanceof List) {
            JSONArray a = new JSONArray();
            for (Object x : (List<?>) v) a.put(x);
            return a;
        }
        if (f.type.equals("p")) {
            String s = (String) v;
            Object o = json.opt(f.key);
            if (s.isEmpty()) return o instanceof String ? "" : JSONObject.NULL;
            if (o instanceof Number || f.key.equals("MaxParentalRating")) { try { return Long.parseLong(s); } catch (NumberFormatException e) { return JSONObject.NULL; } }
            return s;
        }
        return v;
    }

    private boolean locked(AdminLogic.Field f) { return self && (f.key.equals("IsAdministrator") || f.key.equals("IsDisabled")); }

    private String show(AdminLogic.Field f) {
        Object v = work.get(f.key);
        if (f.type.equals("m") || f.type.equals("f")) {
            List<?> l = (List<?>) v;
            if (l.isEmpty()) return f.type.equals("f") ? "Keine" : "–";
            List<String> n = new ArrayList<>();
            for (Object x : l) n.add(f.nameOf(String.valueOf(x)));
            return String.join(", ", n);
        }
        return AdminLogic.fmtValue(f, v);
    }

    /** Builds the cards into the page (p.into) and the save button below. */
    void render() {
        LinearLayout c = null;
        for (int i = 0; i < fields.size(); i++) {
            AdminLogic.Field f = fields.get(i);
            if (f.type.equals("h")) {
                boolean any = false; // a heading only if a field below it is there
                for (int k = i + 1; k < fields.size() && !fields.get(k).type.equals("h"); k++) any |= orig.containsKey(fields.get(k).key);
                if (!any) { c = null; i = skipGroup(i); continue; }
                p.note(f.label, Ui.INK3);
                c = p.card();
                continue;
            }
            if (!orig.containsKey(f.key)) continue;
            if (c == null) c = p.card();
            row(c, f);
        }
        if (c == null) p.note("Der Server hat keine Einstellungen geliefert.", Ui.INK3);
        saveBtn = p.button("Speichern", true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, PhoneAdmin.d(P.CTA));
        lp.topMargin = PhoneAdmin.d(P.S2);
        p.body.addView(saveBtn, lp);
        PhoneRows.tap(saveBtn, this::save, null);
        paintSave();
    }

    private int skipGroup(int i) {
        int k = i + 1;
        while (k < fields.size() && !fields.get(k).type.equals("h")) k++;
        return k - 1;
    }

    private void paintSave() { if (saveBtn != null) saveBtn.setAlpha(dirty() ? 1f : .4f); }

    private void row(LinearLayout c, AdminLogic.Field f) {
        if (c.getChildCount() > 0) p.divider(c);
        LinearLayout r = new LinearLayout(p.a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(PhoneAdmin.d(P.S2), PhoneAdmin.d(Dim.S1H), PhoneAdmin.d(P.S2), PhoneAdmin.d(Dim.S1H));
        TextView t = Ui.text(p.a, f.label, P.T_LEAD, locked(f) ? Ui.INK3 : Ui.TEXT, Ui.MEDIUM);
        t.setLineSpacing(0, 1.15f);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView v = Ui.text(p.a, "", P.T_META, Ui.INK3, Ui.REGULAR);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(PhoneAdmin.d(150));
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-2, -2);
        vl.leftMargin = PhoneAdmin.d(Dim.S1H);
        r.addView(v, vl);
        vals.put(f.key, v);
        paint(f);
        if (!locked(f)) PhoneRows.tapRow(r, () -> edit(f), null);
        c.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    private void paint(AdminLogic.Field f) {
        TextView v = vals.get(f.key);
        if (v == null) return;
        boolean b = f.type.equals("b");
        v.setText(show(f));
        v.setTextColor(b && Boolean.TRUE.equals(work.get(f.key)) ? 0xFF1ED760 : Ui.INK3);
        if (!AdminLogic.changed(orig, java.util.Collections.singletonMap(f.key, work.get(f.key))).isEmpty()) v.setTextColor(0xFFFFB454); // changed, not saved yet
        paintSave();
    }

    private void set(AdminLogic.Field f, Object v) { work.put(f.key, v); paint(f); }

    private void edit(AdminLogic.Field f) {
        switch (f.type) {
            case "b": set(f, !Boolean.TRUE.equals(work.get(f.key))); break;
            case "p": {
                List<Overlays.Row> rows = new ArrayList<>();
                String cur = String.valueOf(work.get(f.key));
                for (int i = 0; i < f.vals.length; i++) {
                    final String val = f.vals[i];
                    rows.add(new Overlays.Row(f.names[i], null, () -> set(f, val)).checked(val.equals(cur)));
                }
                p.a.showOverlay(PhoneRows.sheet(p.a, f.label, rows));
                break;
            }
            case "m": case "f": pickMany(f); break;
            default: {
                Object cur = work.get(f.key);
                String init = cur == null ? "" : cur instanceof List ? String.join(", ", ((List<?>) cur).toArray(new String[0])) : String.valueOf(cur);
                int it = f.type.equals("i") ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED
                        : f.type.equals("d") ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED : InputType.TYPE_CLASS_TEXT;
                boolean text = f.key.equals("Overview");
                p.prompt(f.label, "", init, text ? it | InputType.TYPE_TEXT_FLAG_MULTI_LINE : it, text ? 20_000 : 1024, "Übernehmen", txt -> {
                    String[] err = {null};
                    AdminLogic.parseValue(f, txt, err);
                    if (err[0] != null) return err[0];
                    if ((f.key.equals("ServerName") || f.key.equals("Name")) && txt.trim().isEmpty()) return "Der Name darf nicht leer sein";
                    return null;
                }, txt -> {
                    Object v = AdminLogic.parseValue(f, txt, new String[1]);
                    if (v == null && f.type.equals("s") && !(orig.get(f.key) == null)) v = ""; // an emptied text stays "" where the server had text
                    set(f, v);
                });
            }
        }
    }

    private void pickMany(AdminLogic.Field f) {
        @SuppressWarnings("unchecked") List<String> cur = new ArrayList<>((List<String>) work.get(f.key));
        List<Overlays.Row> rows = new ArrayList<>();
        if (f.vals.length == 0) rows.add(Overlays.Row.head("Keine Einträge vorhanden"));
        for (int i = 0; i < f.vals.length; i++) {
            final String val = f.vals[i];
            boolean on = false;
            for (String x : cur) on |= AdminLogic.normId(x).equals(AdminLogic.normId(val));
            final boolean was = on;
            rows.add(new Overlays.Row(f.names[i], null, () -> {
                List<String> n = new ArrayList<>();
                for (String x : cur) if (!AdminLogic.normId(x).equals(AdminLogic.normId(val))) n.add(x);
                if (!was) n.add(val);
                set(f, n);
                pickMany(f); // stays open for the next one
            }).checked(on));
        }
        rows.add(new Overlays.Row("Fertig", null, null).color(0xFF1ED760));
        p.a.showOverlay(PhoneRows.sheet(p.a, f.label, rows));
    }

    private void save() {
        List<String> ch = AdminLogic.changed(orig, work);
        if (ch.isEmpty()) { PhoneTrackMenu.say(p.a, "Keine Änderungen"); return; }
        Runnable go = this::post;
        if (warn != null) p.confirm("Änderungen speichern?", warn, "Speichern", go); else go.run();
    }

    private void post() {
        AdminLogic.protectSelf(work, self && work.containsKey("IsAdministrator"));
        final List<String> ch = AdminLogic.changed(orig, work);
        final Map<String, Object> snap = new LinkedHashMap<>(work);
        try {
            final JSONObject out = new JSONObject(json.toString());
            for (String k : ch) for (AdminLogic.Field f : fields) if (f.key.equals(k)) out.put(k, toJson(f, snap.get(k)));
            final String body = bodyOf.apply(out);
            p.act("POST", path, body, "Gespeichert", () -> {
                json = out;
                load();
                for (AdminLogic.Field f : fields) paint(f);
                if (onSaved != null) onSaved.run();
            });
        } catch (Exception e) { PhoneTrackMenu.say(p.a, "Fehlgeschlagen"); }
    }
}
