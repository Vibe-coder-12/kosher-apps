package org.kosherapps;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One app in the list, as catalog.json gives it. */
final class App {
    String id, name, other, maker, section, about, pkg;
    /** Google Play has it; there is no file for the store to download. */
    boolean play;
    /** Known to work with the keys of a phone without a touch screen. */
    boolean keypad;
    String url, version, sha256, cert, icon;
    long code, size;
    int min, target;
    final List<String> abis = new ArrayList<>(), permissions = new ArrayList<>(), features = new ArrayList<>(), notes = new ArrayList<>();

    static App from(JSONObject o) throws JSONException {
        App a = new App();
        a.id = o.getString("id");
        if (!a.id.matches("[a-z0-9-]{1,60}")) throw new JSONException("bad id");       // it becomes a file name
        a.name = o.getString("name");
        a.other = o.optString("other");
        a.maker = o.getString("maker");
        a.section = o.getString("section");
        a.about = o.getString("about");
        a.pkg = o.getString("package");
        a.play = o.optBoolean("play");
        a.keypad = o.optBoolean("keypad");
        fill(a.notes, o.optJSONArray("notes"));
        if (a.play) return a;
        a.url = o.getString("url");
        if (!Net.allowed(a.url)) throw new JSONException("not a place to download from");
        a.version = o.getString("version");
        a.sha256 = o.getString("sha256");
        a.cert = o.getString("cert");
        a.icon = o.optString("icon");
        a.code = o.getLong("code");
        a.size = o.getLong("size");
        a.min = o.getInt("min");
        a.target = o.getInt("target");
        fill(a.abis, o.optJSONArray("abis"));
        fill(a.permissions, o.optJSONArray("permissions"));
        fill(a.features, o.optJSONArray("features"));
        return a;
    }

    private static void fill(List<String> to, JSONArray from) throws JSONException {
        for (int i = 0; from != null && i < from.length(); i++) to.add(from.getString(i));
    }

    /** Every word typed must be somewhere in the name, the maker, the section or the description. */
    boolean matches(String typed) {
        String all = plain(name + " " + other + " " + maker + " " + section + " " + about);
        for (String w : plain(typed).split("\\s+")) if (!all.contains(w)) return false;
        return true;
    }

    /** Small letters, and the same spelling for words that are written in several ways. */
    private static String plain(String s) {
        s = s.toLowerCase(Locale.ROOT).replaceAll("[\u0591-\u05C7'\"\u05F3\u05F4\u2019]", "").replaceAll("[-:,.()/]", " ");
        return s.replace("tehilim", "tehillim").replace("sidur", "siddur").replace("shabbat", "shabbos").replace("parasha", "parsha")
                .replace("parshah", "parsha").replace("brocho", "bracha").replace("berachah", "bracha").replace("yartzeit", "yahrzeit")
                .replace("yortzeit", "yahrzeit").replace("shiurs", "shiurim").replace("kashrut", "kashrus").trim();
    }

    /** Whether version a is later than b: 1.10 is later than 1.9. */
    static boolean later(String a, String b) {
        String[] x = a.split("[^0-9]+"), y = (b == null ? "" : b).split("[^0-9]+");
        List<Long> p = numbers(x), q = numbers(y);
        for (int i = 0; i < Math.max(p.size(), q.size()); i++) {
            long m = i < p.size() ? p.get(i) : 0, n = i < q.size() ? q.get(i) : 0;
            if (m != n) return m > n;
        }
        return false;
    }

    private static List<Long> numbers(String[] parts) {
        List<Long> all = new ArrayList<>();
        for (String s : parts) if (!s.isEmpty() && s.length() < 18) all.add(Long.parseLong(s));
        return all;
    }

    String sizeText() {
        double mb = size / 1048576.0;
        return mb < 1 ? Math.max(1, size / 1024) + " KB" : mb < 10 ? String.format(Locale.UK, "%.1f MB", mb) : Math.round(mb) + " MB";
    }
}
