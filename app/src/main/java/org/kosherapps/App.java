package org.kosherapps;

import android.os.Build;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** One app in the list, as catalog.json gives it. */
final class App {
    String id, name, other, maker, section, about, pkg;
    /** Google Play has it; there is no file for the store to download. */
    boolean play;
    /** The app comes from Google Play, whether or not the store can install it directly. */
    boolean fromPlay;
    /** The file was re-packaged from an App Bundle; it may not work on every phone. */
    boolean merged;
    /** Known to work with the keys of a phone without a touch screen. */
    boolean keypad;
    /** Whose work the app is built on, if the maker says so. */
    String credit;
    /** The day the newest version came out, such as 2026-12-28. */
    String released;
    /** The day it came into the store; empty for those that were there from the beginning. */
    String added;
    /** The day its file was scanned for harmful things; empty if it wasn't. `partly`: too large to be scanned to the end. */
    String scanned = "";
    boolean partly;
    /** Whose code for adverts and for counting is in it, and "accessibility", "device-admin", "notification-listener". */
    final List<String> ads = new ArrayList<>(), counts = new ArrayList<>(), services = new ArrayList<>();
    /** The maker's own website, if the file comes from there and not from GitHub. */
    String site;
    String url, version, sha256, cert, icon;
    long code, size;
    int min, target;
    final List<String> abis = new ArrayList<>(), permissions = new ArrayList<>(), features = new ArrayList<>(), notes = new ArrayList<>();
    /** What it does, line by line, and what its maker wrote about the newest version. */
    /** What it is, finer than the section: "Siddurim", "Zmanim". For the similar apps. */
    final List<String> kinds = new ArrayList<>();
    /** The phones its maker made it for, such as "Qin F21"; "Qin" alone is every Qin. */
    final List<String> phones = new ArrayList<>();
    final List<String> more = new ArrayList<>(), news = new ArrayList<>();

    /** A bundle (XAPK, APKM, APKS or ZIP): the APK files in it; empty for an ordinary APK. */
    final List<Part> parts = new ArrayList<>();
    /** The SHA-256 of the file that will be on the phone: for a bundle, of the base APK in it. */
    String base;

    /** One of the APK files in a bundle. Without a split name it is the base, which every phone needs. */
    static final class Part {
        String file, split, abi;
        int dpi;
    }

    /** What is searched, each with the one before it; made when first needed. */
    private String[] sounds;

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
        a.fromPlay = o.optBoolean("play");
        a.play = a.fromPlay && !o.optBoolean("direct");     // both: stores before 211 can't download it
        a.merged = o.optBoolean("merged");
        a.site = o.optString("site");
        a.keypad = o.optBoolean("keypad");
        a.credit = o.optString("credit");
        a.released = o.optString("released");
        a.added = o.optString("added");
        fill(a.kinds, o.optJSONArray("kinds"));
        fill(a.phones, o.optJSONArray("phones"));
        fill(a.notes, o.optJSONArray("notes"));
        fill(a.more, o.optJSONArray("more"));
        fill(a.news, o.optJSONArray("news"));
        if (a.play) return a;
        a.scanned = o.optString("scanned");
        a.partly = o.optBoolean("partly");
        fill(a.ads, o.optJSONArray("ads"));
        fill(a.counts, o.optJSONArray("counts"));
        fill(a.services, o.optJSONArray("services"));
        a.cert = o.getString("cert");
        a.icon = o.optString("icon");
        fill(a.permissions, o.optJSONArray("permissions"));
        fill(a.features, o.optJSONArray("features"));
        a.file(o);
        // Some makers have one file for newer phones and another for older ones
        if (!a.fits() && o.has("second")) {
            a.file(o.getJSONObject("second"));
            if (!a.fits()) a.file(o);
        }
        return a;
    }

    private void file(JSONObject o) throws JSONException {
        url = o.getString("url");
        if (!Net.allowed(url)) throw new JSONException("not a place to download from");
        version = o.getString("version");
        sha256 = o.getString("sha256");
        code = o.getLong("code");
        size = o.getLong("size");
        min = o.getInt("min");
        target = o.getInt("target");
        abis.clear();
        fill(abis, o.optJSONArray("abis"));
        base = o.optString("base", sha256);
        parts.clear();
        JSONArray all = o.optJSONArray("parts");
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONObject x = all.getJSONObject(i);
            Part p = new Part();
            p.file = x.getString("file");
            p.split = x.optString("split");
            p.abi = x.optString("abi");
            p.dpi = x.optInt("dpi");
            parts.add(p);
        }
    }

    /**
     * The files of the bundle that a phone needs: the base, all that is for every phone (also the languages), one
     * kind of processor, and one screen density, the nearest that is not too coarse.
     */
    List<Part> parts(String[] phone, int dpi) {
        String abi = "";
        for (int i = phone.length - 1; i >= 0; i--) for (Part p : parts) if (p.abi.equals(phone[i])) abi = phone[i];
        int best = 0;
        for (Part p : parts) {
            if (p.dpi == 0) continue;
            if (best == 0 || (best < dpi ? p.dpi > best : p.dpi >= dpi && p.dpi < best)) best = p.dpi;
        }
        List<Part> some = new ArrayList<>();
        for (Part p : parts) if ((p.abi.isEmpty() || p.abi.equals(abi)) && (p.dpi == 0 || p.dpi == best)) some.add(p);
        return some;
    }

    /** Whether it is made for this phone's kind of processor. */
    boolean fits() {
        return abis.isEmpty() || !Collections.disjoint(abis, Arrays.asList(Build.SUPPORTED_ABIS));
    }

    /** The maker's page that the file comes from: "somebody/some-app". */
    String page() {
        String[] p = url.split("/");
        return p[3] + "/" + p[4];
    }

    private static void fill(List<String> to, JSONArray from) throws JSONException {
        for (int i = 0; from != null && i < from.length(); i++) to.add(from.getString(i));
    }

    /**
     * How well it fits what was typed, 0 the best: every word is in the name (0), also with the maker (1), also with
     * the section and the description (2), or also with the details (3). -1: not found.
     */
    int match(String typed) {
        String[] words = sound(typed).split(" ");
        if (sounds == null) {
            sounds = new String[]{name + " " + other, maker, section + " " + TextUtils.join(" ", kinds) + " " + about, credit + " " + TextUtils.join(" ", phones) + " " + TextUtils.join(" ", more)};
            for (int i = 0; i < sounds.length; i++) {
                String s = sound(sounds[i]);
                sounds[i] = (i == 0 ? "" : sounds[i - 1] + " ") + s + " " + thin(s);
            }
        }
        for (int i = 0; i < sounds.length; i++) {
            boolean every = true;
            for (String w : words) every &= sounds[i].contains(w) || sounds[i].contains(thin(w));
            if (every) return i;
        }
        return -1;
    }

    /** Small letters, and the same spelling for what is written in several ways: Tehilim, Tehillim; CalJ, Kalj. */
    private static String sound(String s) {
        s = s.toLowerCase(Locale.ROOT).replaceAll("[\u0591-\u05C7'\"\u05F3\u05F4\u2019]", "").replaceAll("[-:,.()/\\s]+", " ");
        s = s.replace("shabbat", "shabbos").replace("shabat", "shabbos").replace("parasha", "parsha").replace("parshah", "parsha")
                .replace("brocho", "bracha").replace("berachah", "bracha").replace("yartzeit", "yahrzeit").replace("yortzeit", "yahrzeit")
                .replace("shiurs", "shiurim").replace("kashrut", "kashrus");
        return s.replace("ck", "k").replace("ch", "h").replace("kh", "h").replace("c", "k").replace("ph", "f").replace("tz", "z")
                .replace("ts", "z").replace("w", "v").replace("y", "i").replaceAll("([a-z])\\1+", "$1").trim();
    }

    /** Hebrew words without vov and yud, which some write and some leave out. Short words stay as they are. */
    private static String thin(String s) {
        StringBuilder all = new StringBuilder();
        for (String w : s.split(" ")) {
            String t = w.matches("[\u05D0-\u05EA]+") ? w.replaceAll("[\u05D5\u05D9]", "") : w;
            all.append(all.length() > 0 ? " " : "").append(t.length() < 3 ? w : t);
        }
        return all.toString();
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
