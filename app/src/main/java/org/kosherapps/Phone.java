package org.kosherapps;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What this phone is, which apps are on it, and whether an app fits it. */
final class Phone {
    static final int NONE = 0, NEWEST = 1, OLD = 2, OTHER = 3;

    private Phone() { }

    /** The names in the list (`phones`) that mean this phone: its model, then its whole family. */
    static List<String> names() {
        return names(Build.MANUFACTURER + " " + Build.BRAND, Build.MODEL);
    }

    static List<String> names(String maker, String model) {
        String by = " " + maker.toLowerCase(Locale.ROOT) + " ", m = model.toLowerCase(Locale.ROOT).replaceAll("[ _-]+", " ").trim();
        List<String> all = new ArrayList<>();
        // Other companies have an F21 too
        if (m.matches("((duo)?qin )?f ?2[0-9]( ?(pro|s|plus))*( ?\\+)?") && !by.matches(".* (casio|oppo|hisense|orbys|realme|zte) .*")) {
            all.add("Qin F" + m.replaceAll("^\\D*(2[0-9]).*", "$1"));
            all.add("Qin");
        } else if (m.matches("(duo)?qin( .*)?") || by.matches(".* (duo)?qin.*")) {
            if (m.matches("(.* )?(qin )?1 ?s.*")) all.add("Qin 1s");
            all.add("Qin");
        } else if (m.matches("(.* )?4058[a-z]?( .*)?")) {
            all.add("TCL Flip 2");
            all.add("TCL Flip");
        } else if (m.matches("(.* )?(t408dl|4056[a-z]?)( .*)?") || by.contains(" tcl ") && m.contains("flip")) {
            all.add("TCL Flip");
        } else if (by.contains("kyocera")) {
            if (m.matches(".*e481[01].*")) all.add("Kyocera DuraXV Extreme");
            if (m.matches(".*e483[0-9].*")) all.add("Kyocera DuraXE Epic");
            if (m.matches(".*a20[23]kc.*")) all.add("Kyocera DIGNO Keitai 4");
        } else if (m.matches("(sonim )?xp5(s|800).*")) all.add("Sonim XP5s");
        else if (m.matches("(sonim )?xp3 ?(plus|9[0-9]{2}).*")) all.add("Sonim XP3plus");
        else if (by.contains(" tiq ") || m.startsWith("tiq ") && m.contains("m5")) all.add("TIQ M5");
        else if (by.contains(" dumber") || m.startsWith("dumber")) all.add("Dumber Mini");
        else if (by.contains(" doov ") && m.contains("r77")) all.add("Doov R77");
        else if (m.contains("kompakt")) all.add("Mudita Kompakt");
        return all;
    }

    /** Whether the maker made it for this phone. */
    static boolean madeFor(App a) {
        return !Collections.disjoint(a.phones, names());
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("store", Context.MODE_PRIVATE);
    }

    static PackageInfo info(Context c, String pkg) {
        try {
            return c.getPackageManager().getPackageInfo(pkg, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    static long code(PackageInfo i) {
        return Build.VERSION.SDK_INT >= 28 ? i.getLongVersionCode() : i.versionCode;
    }

    /**
     * NONE: not on the phone. NEWEST. OLD: the list has a newer one. OTHER: on the phone, but signed by
     * someone else than the one in the list (often: installed from Google Play), so Android won't update it from here.
     */
    static int state(Context c, App a) {
        PackageInfo i = info(c, a.pkg);
        if (i == null) return NONE;
        if (a.play) return NEWEST;      // Google Play looks after it
        if (!certificates(c, a.pkg, null).contains(a.cert)) return OTHER;
        long code = code(i);
        if (a.code != code) return a.code > code ? OLD : NEWEST;
        if (App.later(a.version, i.versionName)) return OLD;
        if (App.later(i.versionName == null ? "" : i.versionName, a.version)) return NEWEST;
        // Some makers never change the version numbers: then the file itself is compared
        String key = "skip:" + a.pkg;
        if (a.sha256.equals(prefs(c).getString(key, ""))) return NEWEST;
        String own = hash(c, i);
        return own == null || own.equals(a.base) ? NEWEST : OLD;
    }

    /** The SHA-256 of an installed app's file. Kept, as it takes a moment. */
    private static String hash(Context c, PackageInfo i) {
        SharedPreferences p = prefs(c);
        String key = "hash:" + i.packageName, saved = p.getString(key, "");
        String when = i.lastUpdateTime + " ";
        if (saved.startsWith(when)) return saved.substring(when.length());
        try {
            String h = hash(new File(i.applicationInfo.sourceDir));
            p.edit().putString(key, when + h).apply();
            return h;
        } catch (IOException e) {
            return null;
        }
    }

    static String hash(File f) throws IOException {
        MessageDigest d = sha256();
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
        }
        return hex(d.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    /** The certificates (SHA-256) that signed an installed app, or a file if one is given. */
    @SuppressWarnings("deprecation")
    static Set<String> certificates(Context c, String pkg, File file) {
        PackageManager m = c.getPackageManager();
        Signature[] all = null;
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                int flag = PackageManager.GET_SIGNING_CERTIFICATES;
                PackageInfo i = file == null ? m.getPackageInfo(pkg, flag) : m.getPackageArchiveInfo(file.getPath(), flag);
                if (i != null && i.signingInfo != null) all = i.signingInfo.getApkContentsSigners();
            }
            if (all == null) {      // older, and Android 9 and 10 don't always tell it about a file
                int flag = PackageManager.GET_SIGNATURES;
                PackageInfo i = file == null ? m.getPackageInfo(pkg, flag) : m.getPackageArchiveInfo(file.getPath(), flag);
                if (i != null) all = i.signatures;
            }
        } catch (PackageManager.NameNotFoundException e) {
            // no such app
        }
        Set<String> found = new HashSet<>();
        if (all != null) for (Signature s : all) found.add(hex(sha256().digest(s.toByteArray())));
        return found;
    }

    /** Why the app can't be installed on this phone, or null if it fits. */
    static String problem(Context c, App a) {
        if (a.play) return store(c) == null && info(c, a.pkg) == null ? "It is only in Google Play, which this phone does not have." : null;
        if (a.min > Build.VERSION.SDK_INT) return "Needs Android " + android(a.min) + " or newer. This phone has Android " + Build.VERSION.RELEASE + ".";
        if (!a.fits()) return "It was not made for the type of processor in this phone (" + Build.SUPPORTED_ABIS[0] + ").";
        return null;
    }

    /** What may not work well, though the app can be installed. */
    static List<String> warnings(Context c, App a) {
        List<String> all = new ArrayList<>();
        PackageManager m = c.getPackageManager();
        if (!m.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) && !a.keypad && !a.play) all.add("It may need a touch screen, which this phone does not have.");
        for (String f : a.features) if (!m.hasSystemFeature(f)) all.add("Part of it uses " + part(f) + ", which this phone does not have.");
        return all;
    }

    static String android(int sdk) {
        String[] names = {"5", "5.1", "6", "7", "7.1", "8", "8.1", "9", "10", "11", "12", "12L"};     // from 21
        return sdk < 21 ? "4" : sdk - 21 < names.length ? names[sdk - 21] : String.valueOf(sdk - 20);
    }

    /** Google Play, or Aurora Store, which opens the same pages; null if the phone has neither. */
    static String store(Context c) {
        for (String s : new String[]{"com.android.vending", "com.aurora.store"}) {
            try {
                ApplicationInfo i = c.getPackageManager().getApplicationInfo(s, 0);
                if (i.enabled && page(s, "x").resolveActivity(c.getPackageManager()) != null) return s;
            } catch (PackageManager.NameNotFoundException e) {
                // the next
            }
        }
        return null;
    }

    static Intent page(String store, String pkg) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg)).setPackage(store).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** Whether Android lets the store install apps. */
    @SuppressWarnings("deprecation")
    static boolean mayInstall(Context c) {
        if (Build.VERSION.SDK_INT >= 26) return c.getPackageManager().canRequestPackageInstalls();
        return Settings.Secure.getInt(c.getContentResolver(), Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1;
    }

    static Intent permissionPage(Context c) {
        if (Build.VERSION.SDK_INT < 26) return new Intent(Settings.ACTION_SECURITY_SETTINGS);
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
    }

    private static String part(String feature) {
        switch (feature.substring(feature.lastIndexOf('.') + 1)) {
            case "telephony": return "phone calls or a SIM card";
            case "nfc": return "NFC";
            case "bluetooth": return "Bluetooth";
            default: return "a " + feature.substring(feature.lastIndexOf('.') + 1);
        }
    }
}
