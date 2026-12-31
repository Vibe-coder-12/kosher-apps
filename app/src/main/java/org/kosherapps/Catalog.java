package org.kosherapps;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The list of apps: one comes inside the store, and newer ones are downloaded. */
final class Catalog {
    static final String ADDRESS = "https://raw.githubusercontent.com/Vibe-coder-12/kosher-apps/main/app/src/main/assets/catalog.json";
    private static final int FORMAT = 1;

    final List<String> sections = new ArrayList<>();
    /** The kinds that a long section is divided into, by the section's name: each its name and a few words about it (or ""). */
    final Map<String, List<String[]>> groups = new LinkedHashMap<>();
    final List<App> apps = new ArrayList<>();
    /** Taken out because something harmful was found: only name, package and version. */
    final List<App> harmful = new ArrayList<>();
    String made = "";

    private static Catalog now;

    private Catalog(String text) throws JSONException {
        JSONObject o = new JSONObject(text);
        if (o.getInt("format") != FORMAT) throw new JSONException("made for another version of the store");
        made = o.getString("made");
        JSONArray s = o.getJSONArray("sections"), a = o.getJSONArray("apps");
        for (int i = 0; i < s.length(); i++) sections.add(s.getString(i));
        JSONObject g = o.optJSONObject("groups");
        for (String name : sections) {
            JSONArray of = g == null ? null : g.optJSONArray(name);
            if (of == null) continue;
            List<String[]> some = new ArrayList<>();
            for (int i = 0; i < of.length(); i++) some.add(new String[]{of.getJSONObject(i).getString("name"), of.getJSONObject(i).optString("say")});
            groups.put(name, some);
        }
        for (int i = 0; i < a.length(); i++) apps.add(App.from(a.getJSONObject(i)));
        JSONArray h = o.optJSONArray("harmful");
        for (int i = 0; h != null && i < h.length(); i++) {
            App x = new App();
            x.name = h.getJSONObject(i).getString("name");
            x.pkg = h.getJSONObject(i).getString("package");
            x.code = h.getJSONObject(i).getLong("code");
            x.version = h.getJSONObject(i).getString("version");
            harmful.add(x);
        }
        if (apps.isEmpty()) throw new JSONException("empty");
    }

    App of(String id) {
        for (App a : apps) if (a.id.equals(id)) return a;
        return null;
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), "catalog.json");
    }

    /** The newer of the saved list and the one inside the app. */
    static synchronized Catalog get(Context c) {
        if (now != null) return now;
        Catalog own = null, saved = null;
        try (InputStream in = c.getAssets().open("catalog.json")) {
            own = new Catalog(read(in));
        } catch (IOException | JSONException e) {
            throw new IllegalStateException(e);
        }
        try (InputStream in = new FileInputStream(file(c))) {
            saved = new Catalog(read(in));
        } catch (IOException | JSONException e) {
            // none, or not readable: the one inside
        }
        now = saved != null && saved.made.compareTo(own.made) >= 0 ? saved : own;
        return now;
    }

    /** Downloads the newest list. */
    static void refresh(Context c) throws IOException {
        byte[] b = Net.get(ADDRESS);
        Catalog fresh;
        try {
            fresh = new Catalog(new String(b, StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        synchronized (Catalog.class) {
            // An older one than we have is a leftover somewhere on the way
            if (fresh.made.compareTo(get(c).made) < 0) return;
            File part = new File(c.getFilesDir(), "catalog.part");
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(b);
            }
            if (!part.renameTo(file(c))) throw new IOException("could not be saved");
            now = fresh;
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 18);
        byte[] b = new byte[1 << 14];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
