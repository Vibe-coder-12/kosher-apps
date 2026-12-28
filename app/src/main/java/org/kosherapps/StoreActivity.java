package org.kosherapps;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The one screen: four tabs (Apps, Makers, My apps, Settings) and the pages that open from them. No adverts, no
 * links and no web pages; an app that only Google Play has is opened in Google Play.
 *
 * Keys: 2/8 or up/down move, 4/6 or left/right change tab, OK/5 chooses, 1/3 jump five rows, 0 looks for
 * newer versions, # searches, Menu opens the settings, Back goes back.
 */
public class StoreActivity extends Activity {
    private static final int BG = Color.rgb(0x12, 0x1A, 0x26);
    private static final int CARD = Color.rgb(0x1F, 0x2B, 0x3D);
    private static final int ACCENT = Color.rgb(0x3D, 0x8B, 0xFD);
    private static final int LIGHT = Color.rgb(0x7F, 0xB5, 0xFF);
    private static final int TEXT = Color.WHITE;
    private static final int DIM = Color.rgb(0xA8, 0xB4, 0xC4);
    private static final int WARM = Color.rgb(0xFF, 0xC8, 0x3D);
    private static final int GREEN = Color.rgb(0x6F, 0xD6, 0x8F);

    static final int APPS = 0, MAKERS = 1, MINE = 2, SETTINGS = 3, SECTION = 4, DETAILS = 5, SEARCH = 6, ABOUT = 7, MORE = 8, MAKER = 9;
    private static final String[] TABS = {"Apps", "Makers", "My apps", "Settings"};
    private static final String ALL = "All apps, A to Z", KEYPAD = "Good with a keypad", PLAY = "Only in Google Play";
    private static final long STALE = 6 * 3600_000L;

    /** A page that was left to open another one, to come back to the same place. */
    private static final class Place {
        int page, row, y;
        String section, app;
    }

    private Catalog catalog;
    private int page = APPS;
    private String section, open;       // the open section or maker, and the id of the open app
    private final Deque<Place> path = new ArrayDeque<>();
    /** Phone.state by app id; empty until it has been worked out. */
    private volatile Map<String, Integer> states = new HashMap<>();
    private final Map<String, Bitmap> icons = new HashMap<>();
    private boolean looking;
    private String news = "";
    /** Chosen to install before Android allowed the store to: goes on when the person comes back. */
    private String waiting;

    private TextView title, state;
    private final Button[] tabs = new Button[TABS.length];
    private View tabBar;
    private EditText box;
    private ScrollView scroll;
    private LinearLayout list;
    private int drawnSteps;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private final Runnable searchNow = () -> {
        if (page == SEARCH) draw(false);
    };
    private final Runnable jobsChanged = this::jobsChanged;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        catalog = Catalog.get(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        build();
        Updates.schedule(this, false);
        PackageInfo own = Phone.info(this, getPackageName());
        if (own != null && Phone.prefs(this).getLong("own", 0) != Phone.code(own)) {    // a new store: get the newest list too
            Phone.prefs(this).edit().putLong("own", Phone.code(own)).remove("looked").apply();
        }
        tab(getIntent().getBooleanExtra("mine", false) ? MINE : APPS);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra("mine", false)) tab(MINE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Installer.screen = jobsChanged;
        catalog = Catalog.get(this);
        Updates.manager(this).cancel(Updates.NEWS);
        if (waiting != null) {
            App a = catalog.of(waiting);
            waiting = null;
            if (a != null && Phone.mayInstall(this)) Installer.start(this, a);
        }
        check();
        if (System.currentTimeMillis() - Phone.prefs(this).getLong("looked", 0) > STALE) look();
        draw(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        Installer.screen = null;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        background.shutdown();
    }

    // --- what is on the phone, and the newest list

    /** Works out again which apps are on the phone and which have an update. */
    private void check() {
        if (background.isShutdown()) return;
        Catalog c = catalog;
        background.execute(() -> {
            Map<String, Integer> all = new HashMap<>();
            for (App a : c.apps) all.put(a.id, Phone.state(this, a));
            handler.post(() -> {
                if (all.equals(states)) return;
                states = all;
                draw(true);
            });
        });
    }

    private int stateOf(App a) {
        Integer s = states.get(a.id);
        return s != null ? s : Phone.info(this, a.pkg) == null ? Phone.NONE : Phone.NEWEST;
    }

    private void look() {
        if (looking || background.isShutdown()) return;
        looking = true;
        news = "Looking for newer versions";
        header();
        background.execute(() -> {
            boolean good;
            try {
                Catalog.refresh(this);
                Phone.prefs(this).edit().putLong("looked", System.currentTimeMillis()).apply();
                good = true;
            } catch (IOException e) {
                good = false;
            }
            final boolean ok = good;
            handler.post(() -> {
                looking = false;
                news = ok ? "" : "Could not get the newest list";
                catalog = Catalog.get(this);
                check();
                draw(true);
            });
        });
    }

    private void jobsChanged() {
        if (isFinishing()) return;
        int steps = 0;
        for (Installer.Job j : Installer.jobs.values()) steps = steps * 31 + j.app.id.hashCode() * 7 + j.step;
        if (steps != drawnSteps) {
            drawnSteps = steps;
            check();
            draw(true);
            return;
        }
        // Only the percentage: written into the rows that are there, or the screen would flicker
        for (Installer.Job j : Installer.jobs.values()) {
            View t = list.findViewWithTag("text:" + j.app.id), b = list.findViewWithTag("bar:" + j.app.id);
            if (t != null) ((TextView) t).setText(j.text());
            if (b != null) ((ProgressBar) b).setProgress(j.all > 0 ? (int) (j.done * 100 / j.all) : 0);
        }
    }

    // --- installing

    private void install(App a) {
        if (!Phone.mayInstall(this)) {
            new AlertDialog.Builder(this).setTitle("One thing first")
                    .setMessage(Build.VERSION.SDK_INT >= 26
                            ? "Android asks you to allow Kosher Apps to install apps. On the next screen, switch on \u201cAllow from this source\u201d, then come back here."
                            : "Android asks you to allow apps from outside Google Play. On the next screen, switch on \u201cUnknown sources\u201d, then come back here.")
                    .setPositiveButton("Settings", (d, i) -> {
                        waiting = a.id;
                        try {
                            startActivity(Phone.permissionPage(this));
                        } catch (ActivityNotFoundException | SecurityException e) {
                            waiting = null;
                            say("This phone has no such setting. Whoever set up the phone may have switched off installing apps.");
                        }
                    }).setNegativeButton("Cancel", null).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !Phone.prefs(this).getBoolean("asked", false)) {
            Phone.prefs(this).edit().putBoolean("asked", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        Installer.start(this, a);
    }

    private void openApp(App a) {
        Intent i = getPackageManager().getLaunchIntentForPackage(a.pkg);
        try {
            if (i != null) startActivity(i);
            else say("This app has nothing to open.");
        } catch (ActivityNotFoundException | SecurityException e) {
            say("This app could not be opened.");
        }
    }

    private void remove(App a) {
        try {
            startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)));
        } catch (ActivityNotFoundException | SecurityException e) {
            say("This phone does not allow removing apps.");
        }
    }

    private void openPlay(App a) {
        String s = Phone.store(this);
        try {
            if (s != null) startActivity(Phone.page(s, a.pkg));
        } catch (ActivityNotFoundException | SecurityException e) {
            say("Google Play could not be opened.");
        }
    }

    private void say(String s) {
        new AlertDialog.Builder(this).setMessage(s).setPositiveButton("OK", null).show();
    }

    // --- the parts that stay

    private void build() {
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(6), dp(4), dp(6), 0);

        LinearLayout top = row();
        LinearLayout names = column();
        names.setPadding(dp(8), dp(2), dp(4), dp(2));
        title = line("", 18, TEXT, true);
        state = line("", 12, DIM);
        names.addView(title);
        names.addView(state);
        top.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(icon(R.drawable.ic_search, "Search", v -> search()), new LinearLayout.LayoutParams(dp(44), dp(44)));
        top.addView(icon(R.drawable.ic_refresh, "Look for newer versions", v -> look()), new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(top);

        LinearLayout bar = row();
        bar.setBackground(round(CARD, 18));
        bar.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < TABS.length; i++) {
            final int t = i;
            Button b = new Button(this);
            b.setText(TABS[i]);
            b.setAllCaps(false);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, getResources().getConfiguration().screenWidthDp < 300 ? 12 : 14);
            b.setSingleLine(true);
            b.setPadding(0, 0, 0, 0);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setStateListAnimator(null);
            b.setFocusable(false);      // the keys 4/6 and left/right change tab
            b.setOnClickListener(v -> tab(t));
            tabs[i] = b;
            bar.addView(b, new LinearLayout.LayoutParams(0, dp(34), new float[]{0.8f, 1.05f, 1.45f, 1.15f}[i]));
        }
        tabBar = bar;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(3);
        root.addView(bar, lp);

        box = new EditText(this);
        box.setHint("Name, maker or subject");
        box.setSingleLine(true);
        box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setTextColor(TEXT);
        box.setHintTextColor(DIM);
        box.setPadding(dp(12), dp(8), dp(12), dp(8));
        box.setBackground(selectable(8));
        box.setOnEditorActionListener((v, action, ev) -> {
            hideKeyboard();
            select(firstRow());
            return true;
        });
        box.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence t, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence t, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable t) {
                handler.removeCallbacks(searchNow);
                handler.postDelayed(searchNow, 200);
            }
        });
        lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(3);
        root.addView(box, lp);

        scroll = new ScrollView(this);
        scroll.setFocusable(false);
        list = column();
        list.setPadding(0, dp(4), 0, dp(8));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    // --- moving between pages

    private void tab(int to) {
        path.clear();
        page = to;
        hideKeyboard();
        draw(false);
    }

    /** Opens a page over the one that is showing. */
    private void go(int to, String what) {
        Place p = new Place();
        p.page = page;
        p.section = section;
        p.app = open;
        p.row = list.indexOfChild(list.getFocusedChild());
        p.y = scroll.getScrollY();
        path.push(p);
        page = to;
        if (to == SECTION || to == MAKER) section = what;
        if (to == DETAILS || to == MORE) open = what;
        hideKeyboard();
        draw(false);
    }

    private void search() {
        if (page == SEARCH) return;
        go(SEARCH, null);
        box.setText("");
        box.requestFocus();
        InputMethodManager m = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        box.post(() -> m.showSoftInput(box, InputMethodManager.SHOW_IMPLICIT));
    }

    private boolean back() {
        if (path.isEmpty()) {
            if (page == APPS) return false;
            tab(APPS);
            return true;
        }
        Place p = path.pop();
        page = p.page;
        section = p.section;
        open = p.app;
        hideKeyboard();
        draw(false);
        View v = p.row >= 0 && p.row < list.getChildCount() ? list.getChildAt(p.row) : null;
        scroll.post(() -> {
            scroll.scrollTo(0, p.y);
            if (v != null && v.isFocusable()) v.requestFocus();
        });
        return true;
    }

    @Override
    public void onBackPressed() {
        if (!back()) moveTaskToBack(true);
    }

    // --- drawing

    private void draw(boolean keep) {
        View had = list.getFocusedChild();
        int row = list.indexOfChild(had), y = scroll.getScrollY();
        Object tag = had == null ? null : had.getTag();
        box.setVisibility(page == SEARCH ? View.VISIBLE : View.GONE);
        tabBar.setVisibility(page == SEARCH || page == DETAILS || page == MORE ? View.GONE : View.VISIBLE);
        int under = page < TABS.length ? page : path.isEmpty() ? APPS : path.peekLast().page;
        for (int i = 0; i < tabs.length; i++) {
            boolean on = i == under;
            tabs[i].setTextColor(on ? TEXT : DIM);
            tabs[i].setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            tabs[i].setBackground(on ? round(ACCENT, 15) : new ColorDrawable(Color.TRANSPARENT));
        }
        int updates = updates().size();
        tabs[MINE].setText(updates == 0 ? TABS[MINE] : TABS[MINE] + " (" + updates + ")");
        header();
        // Without this the search box would take the selection while the rows are changed
        list.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        boolean typing = box.hasFocus() && page == SEARCH;
        list.removeAllViews();
        switch (page) {
            case APPS: drawSections(); break;
            case MINE: drawMine(); break;
            case SETTINGS: drawSettings(); break;
            case SECTION: drawSection(); break;
            case MAKER: drawApps(by(section), "Nothing"); break;
            case MAKERS: drawMakers(); break;
            case MORE: drawMore(); break;
            case SEARCH: drawSearch(); break;
            case ABOUT: drawAbout(); break;
            default: drawDetails();
        }
        if (typing) return;
        View to = null;
        if (keep && tag != null) to = list.findViewWithTag(tag);       // the same row, wherever it is now
        if (to == null && keep && row >= 0 && row < list.getChildCount()) to = list.getChildAt(row);
        if (to == null || !to.isFocusable()) to = firstRow();
        if (to != null) to.requestFocus();
        final int at = keep ? y : 0;
        scroll.scrollTo(0, at);
        scroll.post(() -> scroll.scrollTo(0, at));
    }

    private View firstRow() {
        for (int i = 0; i < list.getChildCount(); i++) if (list.getChildAt(i).isFocusable()) return list.getChildAt(i);
        return null;
    }

    private void header() {
        App a = catalog.of(open);
        boolean one = (page == DETAILS || page == MORE) && a != null;
        title.setText(page == SECTION || page == MAKER ? section : one ? a.name : page == ABOUT ? "About" : page == SEARCH ? "Search"
                : "Kosher Apps");
        String s = one ? "by " + a.maker : page == MAKER ? "All of their apps in this list" : page == MAKERS ? makers().size() + " makers, by name" : shown().size() + " apps, list of " + date(catalog.made);
        state.setText(news.isEmpty() || one ? s : news);
    }

    private static String date(String iso) {
        String[] m = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"}, p = iso.split("-");
        try {
            return Integer.parseInt(p[2]) + " " + m[Integer.parseInt(p[1]) - 1] + " " + p[0];
        } catch (RuntimeException e) {
            return iso;
        }
    }

    /** Whether the apps that only Google Play has are among the others; if not, they have a section of their own. */
    private boolean mixed() {
        return Phone.prefs(this).getBoolean("play", Phone.store(this) != null);
    }

    /** Those in the ordinary sections: without the ones that don't fit, if chosen so. */
    private List<App> shown() {
        boolean all = Phone.prefs(this).getBoolean("unfit", true), play = mixed();
        List<App> some = new ArrayList<>();
        for (App a : catalog.apps) if (a.play ? play : all || Phone.problem(this, a) == null) some.add(a);
        return some;
    }

    /** Those that only Google Play has, when they are not among the others. */
    private List<App> apart() {
        List<App> some = new ArrayList<>();
        if (!mixed()) for (App a : catalog.apps) if (a.play) some.add(a);
        return byName(some);
    }

    private List<App> inSection(String name) {
        if (name.equals(PLAY)) return apart();
        List<App> some = new ArrayList<>();
        for (App a : shown()) if (name.equals(ALL) || (name.equals(KEYPAD) ? a.keypad : a.section.equals(name))) some.add(a);
        return byName(some);
    }

    private static List<App> byName(List<App> some) {
        Collections.sort(some, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return some;
    }

    private List<App> by(String maker) {
        List<App> some = new ArrayList<>();
        for (App a : catalog.apps) if (a.maker.equals(maker)) some.add(a);
        return byName(some);
    }

    private List<App> updates() {
        List<App> some = new ArrayList<>();
        for (App a : catalog.apps) if (!a.play && stateOf(a) == Phone.OLD && Phone.problem(this, a) == null) some.add(a);
        return byName(some);
    }

    private void drawSections() {
        for (String s : catalog.sections) section(s);
        heading("More lists");
        for (String s : new String[]{KEYPAD, ALL, PLAY}) section(s);
    }

    private void section(String name) {
        int n = inSection(name).size();
        if (n > 0) counted(name, n, v -> go(SECTION, name));
    }

    /** A row with a name and how many there are. */
    private void counted(String name, int n, View.OnClickListener click) {
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(12), dp(10), dp(12), dp(10));
        c.setTag("row:" + name);
        c.addView(text(name, 16, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(text(String.valueOf(n), 14, DIM, false));
        c.setOnClickListener(click);
        add(c);
    }

    /** All the makers, by name (those that begin with a number last), with how many apps each has here. */
    private Map<String, Integer> makers() {
        Map<String, Integer> all = new TreeMap<>((a, b) -> {
            boolean x = Character.isDigit(a.charAt(0)), y = Character.isDigit(b.charAt(0));
            return x == y ? a.compareToIgnoreCase(b) : x ? 1 : -1;
        });
        for (App a : catalog.apps) {
            Integer n = all.get(a.maker);
            all.put(a.maker, n == null ? 1 : n + 1);
        }
        return all;
    }

    private void drawMakers() {
        for (Map.Entry<String, Integer> m : makers().entrySet()) counted(m.getKey(), m.getValue(), v -> go(MAKER, m.getKey()));
    }

    private void drawSection() {
        if (!section.equals(PLAY)) {
            drawApps(inSection(section), "");
            return;
        }
        note(Phone.store(this) == null ? "The makers of these give them only through Google Play, which is not on this phone, so they can't be installed from here."
                : "The makers of these give them only through Google Play. Choosing one opens it there.");
        String now = "";
        for (String s : catalog.sections) {
            for (App a : apart()) {
                if (!a.section.equals(s)) continue;
                if (!now.equals(s)) heading(now = s);
                app(a);
            }
        }
    }

    /** The apps that fit the phone first. */
    private void drawApps(List<App> some, String none) {
        List<App> unfit = new ArrayList<>(), play = new ArrayList<>();
        int n = 0;
        for (App a : some) {
            if (a.play && Phone.problem(this, a) != null) play.add(a);
            else if (Phone.problem(this, a) != null) unfit.add(a);
            else {
                app(a);
                n++;
            }
        }
        if (!unfit.isEmpty()) heading("Not for this phone");
        for (App a : unfit) app(a);
        if (!play.isEmpty()) heading(PLAY);
        for (App a : play) app(a);
        if (n + unfit.size() + play.size() == 0) note(none);
    }

    /** One app in a list. */
    private void app(App a) {
        Installer.Job j = Installer.jobs.get(a.id);
        String why = Phone.problem(this, a);
        int s = stateOf(a);
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setTag("app:" + a.id);
        c.addView(picture(a, 40));
        LinearLayout t = column();
        t.setPadding(dp(10), 0, 0, 0);
        t.addView(line(a.name, 16, why == null ? TEXT : DIM, true));
        t.addView(line("by " + a.maker, 12, LIGHT));
        TextView under;
        if (j != null && j.step != Installer.DONE) {
            under = line(j.text(), 12, j.step == Installer.FAILED ? WARM : LIGHT);
            under.setTag("text:" + a.id);
        } else if (a.play && s == Phone.NONE) under = line("Google Play", 12, DIM);
        else if (why != null) under = line(why, 12, DIM);
        else if (s == Phone.OLD) under = line("Update ready", 12, WARM);
        else if (s != Phone.NONE) under = line("On your phone", 12, GREEN);
        else under = line(a.sizeText(), 12, DIM);
        t.addView(under);
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        c.setOnClickListener(v -> go(DETAILS, a.id));
        add(c);
    }

    /** The app's own icon, or its first letter. */
    private View picture(App a, int size) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(size), dp(size));
        Bitmap b = icons.get(a.id);
        if (b == null && a.icon != null && !a.icon.isEmpty()) {
            try {
                byte[] raw = Base64.decode(a.icon, Base64.DEFAULT);
                b = BitmapFactory.decodeByteArray(raw, 0, raw.length);
            } catch (IllegalArgumentException e) {
                b = null;
            }
            if (b != null) icons.put(a.id, b);
        }
        if (b != null) {
            ImageView v = new ImageView(this);
            v.setImageBitmap(b);
            v.setLayoutParams(lp);
            return v;
        }
        TextView t = text(a.name.substring(0, 1), size / 2, TEXT, true);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER);
        int[] colors = {0xFF2F6FB5, 0xFF2E8B68, 0xFF8A5BB5, 0xFFB5682F, 0xFF3A7F8C, 0xFFA8475E};
        t.setBackground(round(colors[(a.id.hashCode() & 0x7fffffff) % colors.length], size / 5));
        t.setLayoutParams(lp);
        return t;
    }

    private void drawMine() {
        List<App> old = updates(), rest = new ArrayList<>(), busy = new ArrayList<>();
        for (App a : catalog.apps) {
            Installer.Job j = Installer.jobs.get(a.id);
            if (old.contains(a)) continue;
            if (j != null && j.step != Installer.DONE) busy.add(a);
            else if (stateOf(a) != Phone.NONE) rest.add(a);
        }
        byName(rest);
        if (!busy.isEmpty()) heading("Installing");
        for (App a : busy) app(a);
        if (!old.isEmpty()) {
            heading(old.size() == 1 ? "1 update" : old.size() + " updates");
            if (old.size() > 1) add(button("Update all", v -> {
                if (!Phone.mayInstall(this)) install(old.get(0));
                else for (App a : old) Installer.start(this, a);
            }));
            for (App a : old) app(a);
        }
        if (!rest.isEmpty()) heading(old.isEmpty() ? "On your phone, nothing to update" : "On your phone");
        for (App a : rest) app(a);
        if (old.isEmpty() && rest.isEmpty() && busy.isEmpty()) note("Apps from the list that are on your phone show here, with their updates.");
    }

    private void drawDetails() {
        App a = catalog.of(open);
        if (a == null) {
            note("This app is no longer in the list.");
            return;
        }
        Installer.Job j = Installer.jobs.get(a.id);
        String why = Phone.problem(this, a);
        int s = stateOf(a);
        PackageInfo own = Phone.info(this, a.pkg);

        LinearLayout top = row();
        top.setPadding(dp(8), dp(6), dp(8), dp(8));
        top.addView(picture(a, 56));
        LinearLayout t = column();
        t.setPadding(dp(12), 0, 0, 0);
        t.addView(text(a.name, 18, TEXT, true));
        if (a.other != null && !a.other.isEmpty()) {
            TextView o = text(a.other, 14, LIGHT, false);
            o.setTextDirection(View.TEXT_DIRECTION_LTR);        // beside the icon, not at the far side
            t.addView(o, new LinearLayout.LayoutParams(-2, -2));
        }
        t.addView(text("Made by " + a.maker, 14, LIGHT, true));
        t.addView(text(a.section, 12, DIM, false));
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        list.addView(top);

        // What can be done
        if (j != null && j.step != Installer.DONE) {
            LinearLayout c = card();
            c.setTag("job:" + a.id);
            TextView x = text(j.text(), 14, j.step == Installer.FAILED ? WARM : TEXT, true);
            x.setTag("text:" + a.id);
            c.addView(x);
            if (j.step == Installer.DOWNLOADING) {
                ProgressBar b = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                b.setMax(100);
                b.setProgress(j.all > 0 ? (int) (j.done * 100 / j.all) : 0);
                b.setProgressTintList(ColorStateList.valueOf(ACCENT));
                b.setTag("bar:" + a.id);
                c.addView(b);
            }
            add(c);
            if (j.step == Installer.ASKING) add(button("Answer Android's question", v -> Installer.ask(this, j)));
            if (j.step <= Installer.DOWNLOADING) add(button("Stop", v -> Installer.stop(a)));
        }
        boolean free = j == null || !j.busy();
        if (a.play) {
            if (own != null) {
                add(button("Open", v -> openApp(a)));
                if (Phone.store(this) != null) add(button("See it in Google Play", v -> openPlay(a)));
                add(button("Remove", v -> remove(a)));
            } else if (why == null) add(button("Get it in Google Play", v -> openPlay(a)));
        } else if (free) {
            if (why == null && s == Phone.OLD) add(button("Update", v -> install(a)));
            if (why == null && s == Phone.NONE) add(button(j != null && j.step == Installer.FAILED ? "Try again" : "Install", v -> install(a)));
            if (own != null && !a.pkg.equals(getPackageName())) {
                add(button("Open", v -> openApp(a)));
                add(button("Remove", v -> remove(a)));
            }
        }

        // Whether it fits
        LinearLayout c = card();
        c.setTag("fit");
        c.addView(text(why != null ? "Not for this phone" : a.play ? "From Google Play" : "Fits this phone", 15, why == null ? GREEN : WARM, true));
        StringBuilder b = new StringBuilder(why == null ? "" : why);
        if (why == null && a.play) b.append("Google Play shows whether it fits this phone");
        if (s == Phone.OTHER) line(b, "The one on your phone came from another place, such as Google Play, and has to be updated there");
        for (String w : Phone.warnings(this, a)) line(b, w);
        for (String n : a.notes) line(b, n);
        if (a.keypad && why == null) line(b, "Works with the keys of a keypad phone");
        if (b.length() > 0) c.addView(text(b.toString(), 13, DIM, false));
        add(c);

        c = card();
        c.setTag("about");
        c.addView(text(a.about, 14, TEXT, false));
        add(c);

        if (!a.play || !a.more.isEmpty()) {
            List<String> in = new ArrayList<>();
            if (!a.more.isEmpty()) in.add("what it does");
            if (!a.news.isEmpty()) in.add("what is new");
            if (!a.play) in.add("where it comes from");
            c = action("More details", sentence(in), v -> go(MORE, a.id));
            c.setTag("more");
            add(c);
        }
        int others = by(a.maker).size() - 1;
        String credit = a.credit == null ? "" : a.credit;
        if (others > 0) {
            c = action("Made by " + a.maker, credit, v -> go(MAKER, a.maker));
            c.addView(text(others == 1 ? "See their other app" : "See their " + others + " other apps", 13, LIGHT, false));
        } else if (!credit.isEmpty()) {
            c = card();
            c.addView(text("Made by " + a.maker, 16, TEXT, true));
            c.addView(text(credit, 12, DIM, false));
        } else c = null;
        if (c != null) {
            c.setTag("maker");
            add(c);
        }

        List<String[]> all = new ArrayList<>();
        if (!a.play) {
            all.add(new String[]{"Version", a.version});
            all.add(new String[]{"Size", a.sizeText()});
            all.add(new String[]{"Needs", "Android " + Phone.android(a.min) + " or newer"});
        }
        if (own != null) all.add(new String[]{"On your phone", own.versionName == null ? "Yes" : own.versionName});
        if (!all.isEmpty()) facts(all);

        if (!a.play) {
            c = card();
            c.setTag("may");
            c.addView(text("It can ask to use", 12, DIM, false));
            c.addView(text(permissions(a), 14, TEXT, false));
            add(c);
        }
    }

    /** What there is to tell about an app, over what its own page has. */
    private void drawMore() {
        App a = catalog.of(open);
        if (a == null) {
            note("This app is no longer in the list.");
            return;
        }
        lines("What it does", a.more);
        lines("New in version " + a.version + ", in the maker's words", a.news);
        heading("The app");
        List<String[]> all = new ArrayList<>();
        if (!a.play) {
            all.add(new String[]{"Version", a.version});
            if (!a.released.isEmpty()) all.add(new String[]{"Came out", date(a.released)});
            all.add(new String[]{"Size", a.sizeText()});
            all.add(new String[]{"Needs", "Android " + Phone.android(a.min) + " or newer"});
        }
        all.add(new String[]{"Without a touch screen", a.keypad ? "Works with keys" : "Not known"});
        facts(all);
        note("Made by " + a.maker + (a.credit.isEmpty() ? "" : "\n" + a.credit) + "\nComes from " + (a.play ? "Google Play" : "the maker's page on GitHub: " + a.page())
                + "\nAndroid's name for it: " + a.pkg);
    }

    private void lines(String name, List<String> all) {
        if (all.isEmpty()) return;
        heading(name);
        LinearLayout c = card();
        c.setTag("lines:" + name);
        for (String s : all) {
            TextView t = text("\u2022 " + s, 14, TEXT, false);
            t.setPadding(0, dp(2), 0, dp(3));
            c.addView(t);
        }
        add(c);
    }

    private static void line(StringBuilder b, String s) {
        b.append(b.length() > 0 ? "\n" : "").append(s);
    }

    /** Only what a person would want to know. */
    private static String permissions(App a) {
        String[][] names = {{"INTERNET", "the internet"}, {"ACCESS_BACKGROUND_LOCATION", "your location, also when it is closed"},
                {"ACCESS_FINE_LOCATION", "your location"}, {"ACCESS_COARSE_LOCATION", "your location"}, {"READ_CONTACTS", "your contacts"},
                {"READ_CALENDAR", "your calendar"}, {"WRITE_CALENDAR", "your calendar"}, {"CAMERA", "the camera"}, {"RECORD_AUDIO", "the microphone"},
                {"READ_EXTERNAL_STORAGE", "your files"}, {"WRITE_EXTERNAL_STORAGE", "your files"}, {"READ_SMS", "your messages"},
                {"READ_CALL_LOG", "your calls"}, {"REQUEST_INSTALL_PACKAGES", "installing apps (such as its own updates)"},
                {"SYSTEM_ALERT_WINDOW", "showing over other apps"}, {"POST_NOTIFICATIONS", "notifications"}};
        List<String> all = new ArrayList<>();
        for (String[] n : names) {
            if (!a.permissions.contains(n[0]) || all.contains(n[1])) continue;
            if (n[1].equals("your location") && all.contains("your location, also when it is closed")) continue;
            all.add(n[1]);
        }
        return all.isEmpty() ? "Nothing" : sentence(all);
    }

    private static String sentence(List<String> parts) {
        String s = TextUtils.join(", ", parts);
        return s.substring(0, 1).toUpperCase(Locale.UK) + s.substring(1);
    }

    private void drawSearch() {
        String typed = box.getText().toString().trim();
        if (typed.isEmpty()) {
            note("Search in English or Hebrew.");
            return;
        }
        List<List<App>> found = new ArrayList<>();
        for (int i = 0; i < 4; i++) found.add(new ArrayList<>());
        List<App> all = shown();
        all.addAll(apart());
        for (App a : all) {
            int m = a.match(typed);
            if (m >= 0) found.get(m).add(a);
        }
        List<App> some = new ArrayList<>();
        for (List<App> f : found) some.addAll(f);
        drawApps(some, "Nothing found");
    }

    private void drawSettings() {
        String[] names = {"Off", "Tell me", Updates.canInstallAlone() ? "Install them" : "Tell me"};
        String[] under = {"Only when you look in My apps", "A notification when there are updates",
                "Updates by itself the apps that were installed from here, where Android allows it"};
        int now = Updates.choice(this);
        if (!Updates.canInstallAlone()) now = Math.min(now, Updates.TELL);
        final int chosen = now;
        LinearLayout c = action("Automatic updates: " + names[now], under[now] + (Updates.canInstallAlone() ? "" : ". On this phone Android asks before each update"), v -> {
            Phone.prefs(this).edit().putInt("auto", (chosen + 1) % (Updates.canInstallAlone() ? 3 : 2)).apply();
            Updates.schedule(this, true);
            draw(true);
        });
        c.setTag("set:auto");
        add(c);
        setting("Look for updates", "wifi", true, "On Wi-Fi only", "On mobile data too", "Not on Shabbos or Yom Tov");
        setting("Apps that don't fit this phone", "unfit", true, "Shown", "Hidden", "");
        setting("Apps from Google Play", "play", Phone.store(this) != null, "With the others", "In a section of their own", Phone.store(this) != null ? "" : "This phone has no Google Play");
        if (!Phone.mayInstall(this)) {
            c = action("Allow installing apps", "Android has not allowed the store to install apps yet", v -> {
                try {
                    startActivity(Phone.permissionPage(this));
                } catch (ActivityNotFoundException | SecurityException e) {
                    say("This phone has no such setting. Whoever set up the phone may have switched off installing apps.");
                }
            });
            c.setTag("set:allow");
            add(c);
        }
        c = action("About", "", v -> go(ABOUT, null));
        c.setTag("set:about");
        add(c);
    }

    private void setting(String name, String pref, boolean first, String yes, String no, String under) {
        boolean on = Phone.prefs(this).getBoolean(pref, first);
        LinearLayout c = action(name + ": " + (on ? yes : no), under, v -> {
            Phone.prefs(this).edit().putBoolean(pref, !on).apply();
            if (pref.equals("wifi")) Updates.schedule(this, true);
            draw(true);
        });
        c.setTag("set:" + pref);
        add(c);
    }

    private void drawAbout() {
        PackageInfo own = Phone.info(this, getPackageName());
        note("Kosher Apps " + (own == null ? "" : own.versionName) + "\nA store of heimish apps, and apps made to suit a frum home. No adverts, no links and no browser.");
        note("Where the apps come from: the store downloads each app straight from the page where its maker publishes it, and installs it only if it is signed by that maker. Apps that only Google Play has are opened there.");
        note("The apps belong to their makers, whose names are on each one, and who have not approved this store. Being in the list is not a hechsher: nobody has checked every zman, halacha or text in them. For halacha, ask your Rav.");
        note("Keys: 2 and 8 move, 4 and 6 change tab, 5 or OK opens, 1 and 3 jump, 0 looks for newer versions, # searches, Menu opens the settings.");
    }

    // --- pieces

    private void add(View v) {
        v.setFocusable(true);
        v.setFocusableInTouchMode(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(4);
        list.addView(v, lp);
    }

    private View button(String name, View.OnClickListener click) {
        TextView t = text(name, 16, TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(9), dp(12), dp(9));
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = (GradientDrawable) round(ACCENT, 10);
        on.setStroke(dp(2), TEXT);
        s.addState(new int[]{android.R.attr.state_focused}, on);
        s.addState(new int[]{android.R.attr.state_pressed}, on);
        s.addState(new int[]{}, round(name.equals("Remove") || name.equals("Stop") ? CARD : Color.rgb(0x2A, 0x5F, 0xAE), 10));
        t.setBackground(s);
        t.setTag("button:" + name);
        t.setOnClickListener(click);
        return t;
    }

    private View icon(int drawable, String name, View.OnClickListener click) {
        ImageView v = new ImageView(this);
        v.setImageResource(drawable);
        v.setImageTintList(ColorStateList.valueOf(DIM));
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setContentDescription(name);
        v.setOnClickListener(click);
        v.setFocusable(false);      // each has its key: # and 0
        return v;
    }

    private void heading(String s) {
        TextView t = text(s, 13, LIGHT, true);
        t.setPadding(dp(8), dp(6), dp(8), dp(4));
        list.addView(t);
    }

    private void note(String s) {
        TextView t = text(s, 13, DIM, false);
        t.setPadding(dp(10), dp(8), dp(10), dp(8));
        t.setBackground(selectable(10, BG));
        add(t);
    }

    /** Names and values, two in a line. */
    private void facts(List<String[]> all) {
        LinearLayout c = card();
        c.setPadding(dp(10), dp(4), dp(10), dp(4));
        for (int i = 0; i < all.size(); i += 2) {
            LinearLayout r = row();
            for (int j = i; j < i + 2; j++) {
                LinearLayout one = column();
                one.setPadding(0, dp(3), 0, dp(3));
                if (j < all.size()) {
                    one.addView(text(all.get(j)[0], 11, DIM, false));
                    one.addView(text(all.get(j)[1], 15, TEXT, true));
                }
                r.addView(one, new LinearLayout.LayoutParams(0, -2, 1));
            }
            c.addView(r);
        }
        add(c);
    }

    private LinearLayout action(String name, String under, View.OnClickListener click) {
        LinearLayout c = card();
        c.setPadding(dp(12), dp(6), dp(12), dp(6));
        c.addView(text(name, 16, TEXT, true));
        if (!under.isEmpty()) c.addView(text(under, 12, DIM, false));
        c.setOnClickListener(click);
        return c;
    }

    private LinearLayout card() {
        LinearLayout c = column();
        c.setBackground(selectable(10));
        c.setPadding(dp(10), dp(8), dp(10), dp(8));
        return c;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setBaselineAligned(false);
        return l;
    }

    private TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private TextView line(String s, int size, int color) {
        return line(s, size, color, false);
    }

    private TextView line(String s, int size, int color, boolean bold) {
        TextView t = text(s, size, color, bold);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private Drawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private Drawable selectable(int radius) {
        return selectable(radius, CARD);
    }

    /** A card with a blue outline when the keys have selected it. */
    private Drawable selectable(int radius, int color) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = (GradientDrawable) round(CARD, radius);
        on.setStroke(dp(2), ACCENT);
        s.addState(new int[]{android.R.attr.state_focused}, on);
        s.addState(new int[]{android.R.attr.state_pressed}, on);
        s.addState(new int[]{}, round(color, radius));
        return s;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void hideKeyboard() {
        InputMethodManager m = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        m.hideSoftInputFromWindow(box.getWindowToken(), 0);
    }

    // --- the keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean typing = page == SEARCH && box.hasFocus();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN, first = down && e.getRepeatCount() == 0;
        int move = k == KeyEvent.KEYCODE_DPAD_UP ? -1 : k == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
        if (!typing && k == KeyEvent.KEYCODE_2) move = -1;
        if (!typing && k == KeyEvent.KEYCODE_8) move = 1;
        if (move != 0) {
            if (down) move(move);
            return true;
        }
        if (typing) return super.dispatchKeyEvent(e);
        switch (k) {
            case KeyEvent.KEYCODE_5: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: {
                View v = list.getFocusedChild();
                if (first && v == null) move(1);
                else if (first && v.hasOnClickListeners()) v.performClick();
                return true;
            }
            case KeyEvent.KEYCODE_4: case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_6: case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (first && page < TABS.length) tab((page + (k == KeyEvent.KEYCODE_4 || k == KeyEvent.KEYCODE_DPAD_LEFT ? TABS.length - 1 : 1)) % TABS.length);
                return true;
            case KeyEvent.KEYCODE_1: case KeyEvent.KEYCODE_3:
                if (down) for (int i = 0; i < 5; i++) move(k == KeyEvent.KEYCODE_1 ? -1 : 1);
                return true;
            case KeyEvent.KEYCODE_0:
                if (first) look();
                return true;
            case KeyEvent.KEYCODE_POUND: case KeyEvent.KEYCODE_SEARCH:
                if (!down) search();        // when let go, or the # would be typed in the box
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (first) tab(page == SETTINGS ? APPS : SETTINGS);
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    /** To the next row; a row taller than the screen is scrolled through first. */
    private void move(int by) {
        View now = list.getFocusedChild();
        if (page == SEARCH && box.hasFocus()) {
            if (by > 0 && firstRow() != null) {
                hideKeyboard();
                select(firstRow());
            }
            return;
        }
        if (now == null) {
            select(firstRow());
            return;
        }
        int height = scroll.getHeight(), y = scroll.getScrollY(), step = height / 2;
        if (by > 0 && now.getBottom() > y + height || by < 0 && now.getTop() < y) {
            scroll.smoothScrollBy(0, by * Math.min(step, by > 0 ? now.getBottom() - y - height + dp(8) : y - now.getTop() + dp(8)));
            return;
        }
        for (int i = list.indexOfChild(now) + by; i >= 0 && i < list.getChildCount(); i += by) {
            if (list.getChildAt(i).isFocusable()) {
                select(list.getChildAt(i));
                return;
            }
        }
        if (by < 0 && page == SEARCH) box.requestFocus();
        else scroll.smoothScrollTo(0, by < 0 ? 0 : list.getHeight());
    }

    private void select(View v) {
        if (v == null) return;
        // A touch takes the selection away, and Android gives it back only for its own arrow keys
        if (!v.requestFocus()) {
            v.setFocusableInTouchMode(true);
            v.requestFocus();
        }
        int height = scroll.getHeight(), y = scroll.getScrollY();
        int top = v.getTop() - dp(26), bottom = v.getBottom() + dp(8);      // with a heading above it
        if (top < y || v.getHeight() + dp(34) > height) scroll.smoothScrollTo(0, Math.max(0, top));
        else if (bottom > y + height) scroll.smoothScrollTo(0, bottom - height);
    }
}
