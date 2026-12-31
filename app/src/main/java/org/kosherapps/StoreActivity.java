package org.kosherapps;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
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
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The one screen: four tabs (Apps, New, My apps, Settings) and the pages that open from them. No adverts, no
 * links and no web pages; an app that only Google Play has is opened in Google Play.
 *
 * Keys: 2/8 or up/down move, 4/6 or left/right move sideways, and at the side change tab, OK/5 chooses, 1/3 jump five rows, 0 looks for
 * newer versions, # searches, * opens the page to choose which apps are shown, Menu opens the settings, Back goes back.
 */
public class StoreActivity extends Activity {
    private static final int WHITE = Color.WHITE;      // on blue, and on the coloured pictures
    /** From one colour to the other: the top of the page, what can be pressed, and the news of updates. */
    private static final int[] TOP = {0xFF24385A, 0xFF2E556D}, PRESS = {0xFF2F62E0, 0xFF6A45DB}, BANNER = {0xFFB4470F, 0xFFC02F62};
    private static final int PALE = 0xFFD5DFEA;      // small writing on those
    /** The colours, dark or light: LIGHT is for small headings, QUIET lies under "Open", SHADE is a card's shadow. */
    private int BG, CARD, ACCENT, LIGHT, TEXT, DIM, WARM, GREEN, QUIET, SHADE;
    /** Rubik, which has Hebrew letters too. */
    private static Typeface plain, strong;

    static final int APPS = 0, MINE = 1, SETTINGS = 2, SECTION = 3, DETAILS = 4, SEARCH = 5, ABOUT = 6, MORE = 7, MAKERS = 8,
            MAKER = 9, KIND = 10, FRESH = 11, FILTER = 12, GROUP = 13;
    private static final String[] TABS = {"Apps", "My apps", "Settings"};
    private static final int[] TAB_ICONS = {R.drawable.ic_apps, R.drawable.ic_mine, R.drawable.ic_options};
    private static final String ALL = "All apps, A to Z", KEYPAD = "Works with a keypad", PLAY = "Needs Google Play",
            MAKER_LIST = "Developers", NEW = "New", FILTERS = "Choose apps";
    private static final long STALE = 6 * 3600_000L;
    private static final int MOST_NEW = 40;
    /** The first and the last line of a section that is divided: everything in it, and what fits none of its groups. */
    private static final String EVERY = "All", OTHER = "Other";
    /** A section with no more apps than this is shown as one list, even if it could be divided. */
    private static final int SHORT = 6;

    /** A page that was left to open another one, to come back to the same place. */
    private static final class Place {
        int page, row, y;
        String section, group, app;
        Set<String> filter;
    }

    private Catalog catalog;
    private int page = APPS;
    private String section, group, open;       // the open section or maker, the group in the section, and the id of the open app
    private final Deque<Place> path = new ArrayDeque<>();
    /** Phone.state by app id; empty until it has been worked out. */
    private volatile Map<String, Integer> states = new HashMap<>();
    private final Map<String, Bitmap> icons = new HashMap<>();
    /** What was chosen on the page "Which apps to show": all of it has to be true of an app. It holds for every list until it is taken off, or the store is closed. */
    private final Set<String> filter = new LinkedHashSet<>();
    private static final String KEYS = "Works with a keypad", MADE = "Made for this phone", FITS = "Works on this phone", ABSENT = "Not installed yet", OFFLINE = "Does not use the internet",
            SMALL = "Smaller than 10 MB", HERE = "Installs from this store", ONLY_PLAY = "Needs Google Play";
    private boolean looking;
    private String news = "";
    /** Chosen to install before Android allowed the store to: goes on when the person comes back. */
    private String waiting;

    private TextView title, state;
    private View back, refresh, pill;
    private ImageView seek;
    private final LinearLayout[] tabs = new LinearLayout[TABS.length];
    /** The rows and tiles that can be chosen, in the order they are on the page. */
    private final List<View> spots = new ArrayList<>();
    /** The size of the screen in dp. */
    private int wide, high;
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
        news = "Checking for updates\u2026";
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
                news = ok ? "" : "Could not update the list";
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
            new AlertDialog.Builder(this).setTitle("Allow installing apps")
                    .setMessage(Build.VERSION.SDK_INT >= 26
                            ? "Android needs your permission before Kosher Apps can install apps. On the next screen, switch on \u201cAllow from this source\u201d, then come back here."
                            : "Android needs your permission to install apps from outside Google Play. On the next screen, switch on \u201cUnknown sources\u201d, then come back here.")
                    .setPositiveButton("Settings", (d, i) -> {
                        waiting = a.id;
                        try {
                            startActivity(Phone.permissionPage(this));
                        } catch (ActivityNotFoundException | SecurityException e) {
                            waiting = null;
                            say("This phone does not have that setting. Installing apps may have been blocked by whoever set up the phone.");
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
            else say("This app has no screen to open.");
        } catch (ActivityNotFoundException | SecurityException e) {
            say("This app could not be opened.");
        }
    }

    private void remove(App a) {
        try {
            startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)));
        } catch (ActivityNotFoundException | SecurityException e) {
            say("This phone does not allow apps to be removed.");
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

    private void colors(boolean light) {
        setTheme(light ? android.R.style.Theme_Material_Light_NoActionBar : android.R.style.Theme_Material_NoActionBar);
        BG = light ? 0xFFF1F3FB : 0xFF10131F;
        CARD = light ? 0xFFFFFFFF : 0xFF1E2437;
        ACCENT = light ? 0xFF4A5CF0 : 0xFF8AA0FF;
        LIGHT = light ? 0xFF3F4FD6 : 0xFF9DB2FF;
        TEXT = light ? 0xFF1A1F36 : WHITE;
        DIM = light ? 0xFF5B6380 : 0xFFABB4CF;
        WARM = light ? 0xFF955400 : 0xFFFFC83D;
        GREEN = light ? 0xFF17773F : 0xFF6FD68F;
        QUIET = light ? 0xFFE6E9FC : 0xFF333C5C;
        SHADE = light ? 0x1F29347A : 0x66000000;
        getWindow().setStatusBarColor(TOP[0]);
        getWindow().setNavigationBarColor(light && Build.VERSION.SDK_INT < 26 ? 0xFF34455F : BG);       // an older Android has only white signs
        getWindow().setBackgroundDrawable(new ColorDrawable(BG));
        getWindow().getDecorView().setSystemUiVisibility(light && Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        if (plain == null) {
            plain = Typeface.createFromAsset(getAssets(), "fonts/regular.ttf");
            strong = Typeface.createFromAsset(getAssets(), "fonts/bold.ttf");
        }
    }

    private void build() {
        colors(Phone.prefs(this).getBoolean("light", false));
        wide = getResources().getConfiguration().screenWidthDp;
        high = getResources().getConfiguration().screenHeightDp;
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        LinearLayout page = column();
        int side = dp(roomy() ? 12 : 6);
        page.setPadding(side, 0, side, 0);
        LinearLayout head = column();
        head.setPadding(side, dp(roomy() ? 8 : 2), side, dp(roomy() ? 12 : 6));
        GradientDrawable sky = fade(TOP, 0);
        float bow = dp(roomy() ? 24 : 16);
        sky.setCornerRadii(new float[]{0, 0, 0, 0, bow, bow, bow, bow});
        head.setBackground(sky);
        root.addView(head);
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout top = row();
        back = icon(R.drawable.ic_back, "Back", v -> back());
        top.addView(back, new LinearLayout.LayoutParams(dp(wide < 300 ? 32 : 40), dp(44)));
        LinearLayout names = column();
        names.setPadding(dp(6), dp(2), dp(4), dp(2));
        title = line("", roomy() ? 23 : wide < 300 ? 16 : 18, WHITE, true);
        state = line("", 12, PALE);
        names.addView(title);
        names.addView(state);
        top.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        seek = (ImageView) icon(R.drawable.ic_search, "Search", v -> search());
        refresh = icon(R.drawable.ic_refresh, "Check for updates", v -> look());
        seek.setScaleType(ImageView.ScaleType.FIT_CENTER);
        seek.setPadding(dp(10), dp(10), dp(10), dp(10));
        seek.setBackground(round(0x33FFFFFF, 24));
        top.addView(seek, new LinearLayout.LayoutParams(dp(seekSize()), dp(seekSize())));
        top.addView(refresh, new LinearLayout.LayoutParams(dp(44), dp(44)));
        head.addView(top);

        LinearLayout bar = row();
        bar.setBackground(round(0x33FFFFFF, 20));
        bar.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < TABS.length; i++) {
            final int t = i;
            LinearLayout b = row();
            b.setGravity(Gravity.CENTER);
            ImageView v = new ImageView(this);
            v.setImageResource(TAB_ICONS[i]);
            int size = dp(roomy() ? 18 : 14);
            b.addView(v, new LinearLayout.LayoutParams(size, size));
            if (wide < 300) v.setVisibility(View.GONE);      // no room for both
            TextView name = line(TABS[i], roomy() && wide >= 380 ? 14 : 12, PALE);
            name.setPadding(dp(wide < 300 ? 0 : roomy() ? 5 : 4), 0, 0, 0);
            b.addView(name, new LinearLayout.LayoutParams(-2, -2));
            b.setFocusable(false);      // the keys 4/6 and left/right change tab
            b.setOnClickListener(x -> tab(t));
            tabs[i] = b;
            bar.addView(b, new LinearLayout.LayoutParams(-2, dp(roomy() ? 38 : 28), 1));       // the room left over is shared out
        }
        tabBar = bar;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(roomy() ? 4 : 2);
        head.addView(bar, lp);

        LinearLayout find = row();      // on a large screen; on a small one the magnifier is enough
        find.setBackground(round(WHITE, 28));
        find.setPadding(dp(14), 0, dp(14), 0);
        ImageView glass = new ImageView(this);
        glass.setImageResource(R.drawable.ic_search);
        glass.setImageTintList(ColorStateList.valueOf(0xFF5B6380));
        find.addView(glass, new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView hint = text("Search for an app", 18, 0xFF5B6380, false);
        hint.setPadding(dp(10), 0, 0, 0);
        find.addView(hint);
        find.setOnClickListener(v -> search());
        find.setFocusable(false);
        pill = find;
        lp = new LinearLayout.LayoutParams(-1, dp(56));
        lp.topMargin = dp(10);
        head.addView(find, lp);

        box = new EditText(this);
        box.setHint("App, developer or subject");
        box.setSingleLine(true);
        if (Build.VERSION.SDK_INT >= 26) box.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setTextColor(TEXT);
        box.setHintTextColor(DIM);
        box.setPadding(dp(12), dp(8), dp(12), dp(8));
        box.setTypeface(plain);
        box.setBackground(selectable(12));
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
        lp.topMargin = dp(6);
        page.addView(box, lp);

        scroll = new ScrollView(this);
        scroll.setFocusable(false);
        list = column();
        list.setPadding(0, dp(6), 0, dp(8));
        scroll.addView(list);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);

        // On keypad phones the system navigation bar wastes space: the physical keys do the same thing
        if (!roomy() && getResources().getConfiguration().keyboard == Configuration.KEYBOARD_12KEY) {
            getWindow().getDecorView().setSystemUiVisibility(
                getWindow().getDecorView().getSystemUiVisibility()
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    /** A smartphone's screen, and not a small one with keys under it. */
    private boolean roomy() {
        return wide >= 340 && high >= 520;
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
        p.group = group;
        p.app = open;
        p.filter = new LinkedHashSet<>(filter);
        p.row = spots.indexOf(current());
        p.y = scroll.getScrollY();
        path.push(p);
        page = to;
        if (to == SECTION || to == MAKER || to == KIND) section = what;
        if (to == GROUP) group = what;
        if (to == DETAILS || to == MORE) open = what;
        hideKeyboard();
        draw(false);
    }

    private void search() {
        if (page == SEARCH) {
            box.requestFocus();
            return;
        }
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
        group = p.group;
        open = p.app;
        hideKeyboard();
        draw(false);
        if (!p.filter.equals(filter)) return true;      // another choice of apps: the page from its top
        View v = p.row >= 0 && p.row < spots.size() ? spots.get(p.row) : null;
        scroll.post(() -> {
            scroll.scrollTo(0, p.y);
            if (v != null) v.requestFocus();
        });
        return true;
    }

    @Override
    public void onBackPressed() {
        if (!back()) moveTaskToBack(true);
    }

    // --- drawing

    private void draw(boolean keep) {
        View had = current();
        int row = spots.indexOf(had), y = scroll.getScrollY();
        Object tag = had == null ? null : had.getTag();
        boolean home = page < TABS.length;
        box.setVisibility(page == SEARCH ? View.VISIBLE : View.GONE);
        pill.setVisibility(page == APPS && roomy() ? View.VISIBLE : View.GONE);
        back.setVisibility(home ? View.GONE : View.VISIBLE);
        seek.setVisibility(page == SEARCH || page == APPS && roomy() ? View.GONE : View.VISIBLE);
        refresh.setVisibility(home ? View.VISIBLE : View.GONE);
        tabBar.setVisibility(home || page == SECTION || page == MAKERS || page == MAKER || page == KIND || page == GROUP || page == FRESH || page == FILTER ? View.VISIBLE : View.GONE);
        int under = under(), updates = updates().size();
        for (int i = 0; i < tabs.length; i++) {
            boolean on = i == under;
            ((ImageView) tabs[i].getChildAt(0)).setImageTintList(ColorStateList.valueOf(on ? 0xFF2A4A66 : PALE));
            TextView name = (TextView) tabs[i].getChildAt(1);
            name.setText(i == MINE && updates > 0 ? TABS[i] + " (" + updates + ")" : TABS[i]);
            name.setTextColor(on ? 0xFF1F3350 : i == MINE && updates > 0 ? 0xFFFFDC73 : PALE);
            name.setTypeface(on ? strong : plain);
            tabs[i].setBackground(on ? round(WHITE, 17) : new ColorDrawable(Color.TRANSPARENT));
        }
        header();
        // Without this the search box would take the selection while the rows are changed
        list.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        boolean typing = box.hasFocus() && page == SEARCH;
        list.removeAllViews();
        spots.clear();
        switch (page) {
            case APPS: drawSections(); break;
            case FRESH: drawFresh(); break;
            case MINE: drawMine(); break;
            case SETTINGS: drawSettings(); break;
            case SECTION: drawSection(); break;
            case MAKER: case KIND: case GROUP:
                filterRow();
                drawApps(passed(all(page)), NONE);
                break;
            case MAKERS: drawMakers(); break;
            case MORE: drawMore(); break;
            case FILTER: drawFilter(); break;
            case SEARCH: drawSearch(); break;
            case ABOUT: drawAbout(); break;
            default: drawDetails();
        }
        if (typing) return;
        View to = null;
        if (keep && tag != null) to = list.findViewWithTag(tag);       // the same row, wherever it is now
        if (to == null && keep && row >= 0 && row < spots.size()) to = spots.get(row);
        if (to == null || !to.isFocusable()) to = firstRow();
        if (to != null) to.requestFocus();
        final int at = keep ? y : 0;
        // Stops a movement that is still going on: Android does so for the second of two that come quickly
        scroll.smoothScrollBy(0, 0);
        scroll.smoothScrollBy(0, 0);
        scroll.scrollTo(0, at);
        scroll.post(() -> scroll.scrollTo(0, at));
    }

    /** The tab that the page belongs to. */
    private int under() {
        return page < TABS.length ? page : path.isEmpty() ? APPS : path.peekLast().page;
    }

    private View firstRow() {
        if (spots.isEmpty()) return null;
        return spots.size() > 1 && "filter".equals(spots.get(0).getTag()) ? spots.get(1) : spots.get(0);       // the first app, not the filter above it
    }

    /** What the keys have selected, or null. */
    private View current() {
        View v = list.findFocus();
        return spots.contains(v) ? v : null;
    }

    private int seekSize() {
        return wide < 300 ? 42 : 48;
    }

    private void header() {
        App a = catalog.of(open);
        boolean one = (page == DETAILS || page == MORE) && a != null;
        title.setText(page == SECTION || page == MAKER || page == KIND ? section : page == GROUP ? group.equals(EVERY) ? section : group : one ? a.name : page == ABOUT ? "About" : page == SEARCH ? "Search"
                : page == MAKERS ? MAKER_LIST : page == APPS ? "Kosher Apps" : page == FRESH ? "New in the store" : page == FILTER ? "Which apps to show" : TABS[page]);
        String s = one ? "by " + a.maker : page == SECTION || page == MAKER || page == KIND || page == GROUP ? some(all(page).size(), passed(all(page)).size()) : page == FILTER ? "Showing " + some(shown().size(), passed(shown()).size()) : page == FRESH ? (fresh().isEmpty() ? "None yet" : count(fresh().size()) + ", newest first") : page == MAKERS ? makers().size() + " developers, A to Z" : some(shown().size(), passed(shown()).size()) + (room() < 280 || !filter.isEmpty() ? "" : ", updated " + date(catalog.made));
        state.setText(news.isEmpty() || one ? s : news);
        // A long name gets smaller letters rather than being cut
        float size = roomy() ? 23 : wide < 300 ? 16 : 18, taken = (roomy() ? 24 : 12) + 12;
        if (back.getVisibility() == View.VISIBLE) taken += wide < 300 ? 32 : 40;
        if (seek.getVisibility() == View.VISIBLE) taken += seekSize();
        if (refresh.getVisibility() == View.VISIBLE) taken += 44;
        do title.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        while (title.getPaint().measureText(title.getText().toString()) > dp(Math.round(wide - taken - 6)) && --size >= 12);
    }

    private static String count(int n) {
        return n == 1 ? "1 app" : n + " apps";
    }

    private static String some(int all, int passed) {
        return passed == all ? count(all) : passed + " of " + count(all);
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
        boolean all = Phone.prefs(this).getBoolean("unfit", true), play = mixed() || filter.contains(ONLY_PLAY);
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

    /** Those of one group in the open section. An app of two kinds is in both. */
    private List<App> inGroup(String name) {
        if (name.equals(EVERY)) return inSection(section);
        List<String> names = new ArrayList<>();
        List<String[]> groups = catalog.groups.get(section);
        if (groups != null) for (String[] g : groups) names.add(g[0]);
        List<App> some = new ArrayList<>();
        for (App a : inSection(section)) if (name.equals(OTHER) ? Collections.disjoint(a.kinds, names) : a.kinds.contains(name)) some.add(a);
        return some;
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

    /** All of one kind, such as siddurim; the kinds are finer than the sections. */
    private List<App> kind(String name) {
        List<App> some = new ArrayList<>();
        for (App a : catalog.apps) if (kinds(a).contains(name)) some.add(a);
        return byName(some);
    }

    private static List<String> kinds(App a) {
        return a.kinds.isEmpty() ? Collections.singletonList(a.section) : a.kinds;
    }

    /** Those that came into the store lately, the newest first. */
    private List<App> fresh() {
        List<App> some = new ArrayList<>();
        for (App a : byName(passed(shown()))) if (!a.added.isEmpty()) some.add(a);
        Collections.sort(some, (a, b) -> b.added.compareTo(a.added));       // those of one day stay by name
        return some.size() > MOST_NEW ? some.subList(0, MOST_NEW) : some;
    }

    private void drawFresh() {
        if (!filter.isEmpty()) filterRow();
        String now = "";
        for (App a : fresh()) {
            if (!a.added.equals(now)) heading("Added " + date(now = a.added));
            app(a);
        }
        if (now.isEmpty()) note(!filter.isEmpty() ? NONE : "There are no new apps yet. When an app is added to the store, it will appear here.");
    }

    private List<App> updates() {
        List<App> some = new ArrayList<>();
        for (App a : catalog.apps) if (!a.play && stateOf(a) == Phone.OLD && Phone.problem(this, a) == null) some.add(a);
        return byName(some);
    }

    /** Apps on this phone in which the scan found something harmful. */
    private void harmful() {
        for (App a : catalog.harmful) {
            PackageInfo own = Phone.info(this, a.pkg);
            if (own == null || Phone.code(own) != a.code) continue;
            LinearLayout c = card();
            c.setTag("harmful:" + a.pkg);
            c.addView(text("Please remove " + a.name, 15, WARM, true));
            c.addView(text("The safety scan found something harmful in version " + a.version + ", which is on your phone. We have taken it out of the store.", 13, TEXT, false));
            c.addView(text("Remove", 14, LIGHT, true));
            c.setBackground(selectable(14));
            c.setOnClickListener(v -> remove(a));
            add(c);
        }
    }

    private void drawSections() {
        harmful();
        if (!filter.isEmpty()) filterRow();
        int n = updates().size();
        if (n > 0) {
            LinearLayout c = card();
            c.setOrientation(LinearLayout.HORIZONTAL);
            c.setGravity(Gravity.CENTER_VERTICAL);
            c.setBackground(selectable(14, BANNER));
            c.setPadding(dp(14), dp(roomy() ? 12 : 8), dp(14), dp(roomy() ? 14 : 10));
            c.setTag("updates");
            c.addView(text(n == 1 ? "1 update available" : n + " updates available", 15, WHITE, true), new LinearLayout.LayoutParams(0, -2, 1));
            c.addView(text("Show", 14, WHITE, true));
            c.setOnClickListener(v -> tab(MINE));
            add(c);
            if (roomy()) ((LinearLayout.LayoutParams) c.getLayoutParams()).bottomMargin = dp(8);
        }
        List<View> tiles = new ArrayList<>();
        for (String s : catalog.sections) section(tiles, s);
        if (tiles.isEmpty()) note(NONE);
        grid(tiles);
        heading("More lists");
        tiles = new ArrayList<>();
        for (String s : new String[]{KEYPAD, ALL}) section(tiles, s);
        tiles.add(tile(MAKER_LIST, makers().size() + " in all", v -> go(MAKERS, null)));
        int fresh = fresh().size();
        tiles.add(tile(NEW, fresh == 0 ? filter.isEmpty() ? "Nothing yet" : "None of these" : count(fresh), v -> go(FRESH, null)));
        section(tiles, PLAY);
        tiles.add(tile(FILTERS, "Flip phone, size", v -> go(FILTER, null)));
        grid(tiles);
    }

    private void section(List<View> to, String name) {
        if (name.equals(PLAY) && filter.contains(ONLY_PLAY)) return;      // then they are in the sections
        int n = passed(inSection(name)).size();
        if (n > 0) to.add(tile(name, count(n), v -> go(SECTION, name)));
    }

    /** The picture and the two colours of a category (a fourth number: only the picture is coloured); one that is new in the list gets the plain ones. */
    private static int[] look(String name) {
        switch (name) {
            case "Siddur and Tehillim": return new int[]{R.drawable.cat_siddur, 0xFF2F6FDB, 0xFF2A4BB0};
            case "Zmanim and Luach": return new int[]{R.drawable.cat_zmanim, 0xFFB26A08, 0xFF94470F};
            case "Torah and Shiurim": return new int[]{R.drawable.cat_torah, 0xFF8350D0, 0xFF5B35A5};
            case "Kashrus": return new int[]{R.drawable.cat_kashrus, 0xFF1F8450, 0xFF12633F};
            case "News and Radio": return new int[]{R.drawable.cat_news, 0xFFCB4545, 0xFF9C2B47};
            case "Music": return new int[]{R.drawable.cat_music, 0xFFC23F88, 0xFF8E2F87};
            case "Phone and Keyboard": return new int[]{R.drawable.cat_phone, 0xFF10808F, 0xFF0E5C78};
            case "Maps and Travel": return new int[]{R.drawable.cat_maps, 0xFFC05518, 0xFF9B3420};
            case "Tools": return new int[]{R.drawable.cat_tools, 0xFF5D6B85, 0xFF414C68};
            case KEYPAD: return new int[]{R.drawable.cat_keypad, 0xFF10808F, 0xFF0E5C78, 0};
            case ALL: return new int[]{R.drawable.cat_all, 0xFF2F6FDB, 0xFF2A4BB0, 0};
            case MAKER_LIST: return new int[]{R.drawable.cat_makers, 0xFF8350D0, 0xFF5B35A5, 0};
            case NEW: return new int[]{R.drawable.ic_new, 0xFFC23F88, 0xFF8E2F87, 0};
            case FILTERS: return new int[]{R.drawable.ic_filter, 0xFFC05518, 0xFF9B3420, 0};
            case PLAY: return new int[]{R.drawable.cat_play, 0xFF1F8450, 0xFF12633F, 0};
            default: return new int[]{R.drawable.cat_other, 0xFF5D6B85, 0xFF414C68};
        }
    }

    /** A category: its picture, its name and how much is in it. */
    private View tile(String name, String under, View.OnClickListener click) {
        int size = roomy() ? 40 : 32;
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        int[] look = look(name), colors = {look[1], look[2]};
        boolean full = look.length == 3;
        c.setBackground(full ? selectable(16, colors) : selectable(16));
        c.setPadding(dp(roomy() ? 10 : 7), dp(roomy() ? 12 : 5), dp(6), dp(roomy() ? 15 : 8));
        c.setMinimumHeight(dp(roomy() ? 74 : columns() == 1 ? 42 : 54));
        c.setTag("row:" + name);
        ImageView v = new ImageView(this);
        v.setImageResource(look[0]);
        v.setPadding(dp(size / 5), dp(size / 5), dp(size / 5), dp(size / 5));
        v.setBackground(full ? round(0x33FFFFFF, size / 3) : fade(colors, size / 3));
        c.addView(v, new LinearLayout.LayoutParams(dp(size), dp(size)));
        LinearLayout t = column();
        t.setPadding(dp(roomy() ? 10 : 8), 0, 0, 0);
        TextView n = text(name, roomy() || columns() == 1 ? 15 : 13, full ? WHITE : TEXT, true);
        n.setMaxLines(2);
        n.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(n);
        t.addView(line(under, roomy() ? 12 : 11, full ? 0xFFF0F2FF : DIM));
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        c.setOnClickListener(click);
        return c;
    }

    /** On a small screen, or with large writing, a name goes on over the next lines. */
    private static TextView more(TextView t) {
        t.setSingleLine(false);
        t.setMaxLines(3);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** The width of the screen as the writing sees it: less with the phone's large letters. */
    private int room() {
        return Math.round(wide / getResources().getConfiguration().fontScale);
    }

    private int columns() {
        return room() >= 600 ? 3 : room() >= 280 ? 2 : 1;
    }

    /** Puts tiles beside each other, as many as the screen has room for. */
    private void grid(List<View> tiles) {
        int columns = columns(), gap = dp(roomy() ? 4 : 2);
        for (int i = 0; i < tiles.size(); i += columns) {
            LinearLayout r = new LinearLayout(this);
            r.setBaselineAligned(false);
            for (int j = i; j < i + columns; j++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);     // all as high as the highest
                lp.setMargins(j == i ? 0 : gap, 0, j == i + columns - 1 ? 0 : gap, 0);
                r.addView(j < tiles.size() ? spot(tiles.get(j)) : new View(this), lp);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = 2 * gap;
            list.addView(r, lp);
        }
    }

    /** A developer, with the names of the apps. */
    private void maker(String name, List<App> apps) {
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setTag("row:" + name);
        LinearLayout t = column();
        t.addView(line(name, 16, TEXT, true));
        List<String> names = new ArrayList<>();
        for (App a : byName(apps)) names.add(a.name);
        t.addView(line(TextUtils.join(", ", names), 12, DIM));
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView n = text(String.valueOf(apps.size()), 14, DIM, false);
        n.setPadding(dp(8), 0, dp(4), 0);
        c.addView(n);
        c.setOnClickListener(v -> go(MAKER, name));
        add(c);
    }

    /** All the makers, by name (those that begin with a number last), with their apps. */
    private Map<String, List<App>> makers() {
        Map<String, List<App>> all = new TreeMap<>((a, b) -> {
            boolean x = Character.isDigit(a.charAt(0)), y = Character.isDigit(b.charAt(0));
            return x == y ? a.compareToIgnoreCase(b) : x ? 1 : -1;
        });
        for (App a : filter.isEmpty() ? catalog.apps : passed(everything())) {
            List<App> some = all.get(a.maker);
            if (some == null) all.put(a.maker, some = new ArrayList<>());
            some.add(a);
        }
        return all;
    }

    private void drawMakers() {
        if (!filter.isEmpty()) filterRow();
        String now = "";
        for (Map.Entry<String, List<App>> m : makers().entrySet()) {
            char c = Character.toUpperCase(m.getKey().charAt(0));
            String s = Character.isLetter(c) ? String.valueOf(c) : "0 to 9";
            if (!s.equals(now)) heading(now = s);
            maker(m.getKey(), m.getValue());
        }
    }

    /** The groups of a long section, to choose one. False: it is short, or not divided. */
    private boolean drawGroups() {
        int all = passed(inSection(section)).size();
        List<String[]> groups = new ArrayList<>();
        if (all > SHORT && catalog.groups.containsKey(section)) groups.addAll(catalog.groups.get(section));
        groups.add(new String[]{OTHER, "What fits none of these"});
        List<View> rows = new ArrayList<>();
        for (String[] g : groups) {
            int n = passed(inGroup(g[0])).size();
            if (n > 0 && n < all) rows.add(group(g[0], g[1], n));
        }
        if (rows.size() < 2) return false;
        add(group(EVERY, "", all));
        for (View v : rows) add(v);
        return true;
    }

    private View group(String name, String say, int n) {
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(12), dp(roomy() ? 12 : 6), dp(12), dp(roomy() ? 15 : 9));
        c.setTag("group:" + name);
        LinearLayout t = column();
        t.addView(more(text(name, 16, TEXT, true)));
        if (!say.isEmpty()) t.addView(more(text(say, 12, DIM, false)));
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView many = text(room() < 280 ? String.valueOf(n) : count(n), 13, DIM, false);
        many.setPadding(dp(8), 0, 0, 0);
        c.addView(many);
        c.setOnClickListener(v -> go(GROUP, name));
        return c;
    }

    private void drawSection() {
        filterRow();
        if (!section.equals(PLAY)) {
            if (!drawGroups()) drawApps(passed(inSection(section)), NONE);
            return;
        }
        note(Phone.store(this) == null ? "These apps need Google Play to download. This phone does not have Google Play, so they cannot be installed on it."
                : "These apps need Google Play to download. Choose one to open it there.");
        String now = "";
        for (String s : catalog.sections) {
            for (App a : passed(apart())) {
                if (!a.section.equals(s)) continue;
                if (!now.equals(s)) heading(now = s);
                app(a);
            }
        }
        if (now.isEmpty()) note(NONE);
    }

    // --- the filter

    private static final String NONE = "No apps here match what you chose. Press \"Showing\" at the top to change it.";

    /** Everything on a page with a list, before the filter. */
    private List<App> all(int page) {
        return page == MAKER ? by(section) : page == KIND ? kind(section) : page == GROUP ? inGroup(group) : page == SEARCH ? found() : page == SECTION ? inSection(section) : inSection(ALL);
    }

    /** All the lists together. */
    private List<App> everything() {
        List<App> all = shown();
        if (!mixed() && !filter.contains(ONLY_PLAY)) all.addAll(apart());
        return all;
    }

    private List<App> passed(List<App> some) {
        List<App> all = new ArrayList<>();
        for (App a : some) if (passes(a)) all.add(a);
        return all;
    }

    /** About an app in Google Play the list knows neither what it uses nor its size, so it doesn't pass those. */
    private boolean passes(App a) {
        for (String f : filter) {
            boolean ok;
            switch (f) {
                case KEYS: ok = a.keypad; break;
                case MADE: ok = Phone.madeFor(a); break;
                case FITS: ok = Phone.problem(this, a) == null; break;
                case ABSENT: ok = Phone.info(this, a.pkg) == null; break;
                case OFFLINE: ok = !a.play && !a.permissions.contains("INTERNET"); break;
                case SMALL: ok = !a.play && a.size < 10_000_000; break;
                case HERE: ok = !a.play; break;
                default: ok = a.play;
            }
            if (!ok) return false;
        }
        return true;
    }

    /** The first row of a list: which apps are shown. It opens the page to choose them. */
    private void filterRow() {
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setTag("filter");
        c.setPadding(dp(12), dp(roomy() ? 9 : 5), dp(12), dp(roomy() ? 12 : 8));
        ImageView v = new ImageView(this);
        v.setImageResource(R.drawable.ic_filter);
        v.setImageTintList(ColorStateList.valueOf(filter.isEmpty() ? DIM : LIGHT));
        c.addView(v, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView t = more(text("Showing: " + (filter.isEmpty() ? "all apps" : TextUtils.join(", ", filter)), 14, filter.isEmpty() ? DIM : LIGHT, !filter.isEmpty()));
        t.setPadding(dp(10), 0, 0, 0);
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        c.setOnClickListener(x -> go(FILTER, null));
        add(c);
    }

    private void drawFilter() {
        heading("Show only");
        int made = 0;
        for (App a : catalog.apps) if (Phone.madeFor(a)) made++;
        String phone = made > 0 ? Phone.names().get(0) : Build.MODEL;
        if (made > 0) add(option(MADE, "Your phone: " + phone, filter.contains(MADE), false, v -> flip(MADE)));
        for (String f : new String[]{KEYS, FITS, ABSENT, OFFLINE, SMALL}) {
            String under = f.equals(KEYS) ? "For flip phones and others with keys" : "";
            add(option(f, under, filter.contains(f), false, v -> flip(f)));
        }
        if (made == 0) note("No app in the store was made specially for your phone (" + phone + ").");
        heading("Where to get them");
        boolean here = filter.contains(HERE), play = filter.contains(ONLY_PLAY);
        add(option("Anywhere", "", !here && !play, true, v -> flip(null)));
        add(option(HERE, "", here, true, v -> flip(HERE)));
        add(option(ONLY_PLAY, "", play, true, v -> flip(ONLY_PLAY)));
        if (!filter.isEmpty()) add(button("Show all apps again", v -> {
            filter.clear();
            draw(false);
        }));
    }

    private void flip(String f) {
        if (f == null || f.equals(HERE) || f.equals(ONLY_PLAY)) {
            filter.remove(HERE);
            filter.remove(ONLY_PLAY);
            if (f != null) filter.add(f);
        } else if (!filter.remove(f)) filter.add(f);
        draw(true);
    }

    /** A line that can be chosen: a box to tick, or one of several of which one is on. */
    private LinearLayout option(String name, String under, boolean on, boolean one, View.OnClickListener click) {
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setTag("option:" + name);
        c.setMinimumHeight(dp(roomy() ? 54 : 40));
        c.setPadding(dp(12), dp(roomy() ? 8 : 5), dp(12), dp(roomy() ? 11 : 8));
        LinearLayout t = column();
        t.addView(text(name, 15, TEXT, false));
        if (!under.isEmpty()) t.addView(text(under, 12, DIM, false));
        t.setPadding(0, 0, dp(10), 0);
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout mark = row();
        View knob = new View(this);
        if (one) {
            GradientDrawable ring = round(Color.TRANSPARENT, 10);
            ring.setStroke(dp(2), on ? ACCENT : DIM);
            mark.setBackground(ring);
            mark.setGravity(Gravity.CENTER);
            knob.setBackground(round(on ? ACCENT : Color.TRANSPARENT, 5));
            mark.addView(knob, new LinearLayout.LayoutParams(dp(10), dp(10)));
            c.addView(mark, new LinearLayout.LayoutParams(dp(20), dp(20)));
        } else {
            GradientDrawable box = round(on ? ACCENT : Color.TRANSPARENT, 5);
            box.setStroke(dp(2), on ? ACCENT : DIM);
            mark.setBackground(box);
            mark.setGravity(Gravity.CENTER);
            if (on) {
                ImageView tick = new ImageView(this);
                tick.setImageResource(R.drawable.ic_check);
                tick.setImageTintList(ColorStateList.valueOf(BG));
                mark.addView(tick, new LinearLayout.LayoutParams(dp(18), dp(18)));
            }
            c.addView(mark, new LinearLayout.LayoutParams(dp(22), dp(22)));
        }
        c.setContentDescription(name + (on ? ": on" : ": off"));
        c.setOnClickListener(click);
        return c;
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
        if (!unfit.isEmpty()) heading("Do not work on this phone");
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
        c.addView(picture(a, roomy() ? 52 : 40));
        LinearLayout t = column();
        t.setPadding(dp(roomy() ? 12 : 10), 0, 0, 0);
        t.addView(more(line(a.name, 16, why == null ? TEXT : DIM, true)));
        t.addView(line("by " + a.maker, 12, LIGHT));
        TextView under;
        if (j != null && j.step != Installer.DONE) {
            under = more(line(j.text(), 12, j.step == Installer.FAILED ? WARM : LIGHT));
            under.setTag("text:" + a.id);
        } else if (a.play && s == Phone.NONE) under = line("From Google Play", 12, DIM);
        else if (why != null) under = more(line(why.split("\\. ")[0], 12, DIM));
        else if (s == Phone.OLD) under = line("Update available", 12, WARM);
        else if (s != Phone.NONE) under = line("Installed", 12, GREEN);
        else under = line(roomy() ? a.about : a.sizeText(), 12, DIM);
        t.addView(under);
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (roomy()) quick(c, a, why, s, j != null && j.step != Installer.DONE);
        c.setOnClickListener(v -> go(DETAILS, a.id));
        add(c);
    }

    /** For a finger: what can be done with an app straight from the list. With keys it is on the app's page. */
    private void quick(LinearLayout row, App a, String why, int s, boolean busy) {
        if (busy) return;
        boolean own = s != Phone.NONE && getPackageManager().getLaunchIntentForPackage(a.pkg) != null && !a.pkg.equals(getPackageName());
        String name = !a.play && why == null && s == Phone.OLD ? "Update" : own ? "Open" : a.play || why != null || s != Phone.NONE ? null : "Install";
        if (name == null) return;
        TextView b = text(name, 13, name.equals("Open") ? LIGHT : WHITE, true);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setBackground(name.equals("Open") ? round(QUIET, 16) : fade(PRESS, 16));
        b.setTag("quick:" + a.id);
        b.setFocusable(false);
        b.setOnClickListener(v -> {
            if (name.equals("Open")) openApp(a);
            else install(a);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(8);
        row.addView(b, lp);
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
        TextView t = text(a.name.substring(0, 1), size / 2, WHITE, true);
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
        if (!rest.isEmpty()) heading(old.isEmpty() ? "Installed and up to date" : "Up to date");
        for (App a : rest) app(a);
        if (old.isEmpty() && rest.isEmpty() && busy.isEmpty()) note("None of the apps in this store are on your phone yet. When you install one, it will appear here, together with its updates.");
    }

    private void drawDetails() {
        App a = catalog.of(open);
        if (a == null) {
            note("This app is no longer in the store.");
            return;
        }
        Installer.Job j = Installer.jobs.get(a.id);
        String why = Phone.problem(this, a);
        int s = stateOf(a);
        PackageInfo own = Phone.info(this, a.pkg);

        int[] look = look(a.section);
        LinearLayout top = row();
        top.setBackground(shaded(fade(new int[]{look[1], look[2]}, 18)));
        top.setPadding(dp(roomy() ? 14 : 10), dp(roomy() ? 14 : 8), dp(10), dp(roomy() ? 17 : 11));
        LinearLayout plate = row();      // under the icon: many are dark, or have clear corners
        plate.setPadding(dp(5), dp(5), dp(5), dp(5));
        plate.setBackground(round(0x40FFFFFF, roomy() ? 18 : 14));
        plate.addView(picture(a, roomy() ? 70 : 50));
        top.addView(plate);
        LinearLayout t = column();
        t.setPadding(dp(12), 0, 0, 0);
        t.addView(text(a.name, roomy() ? 21 : 18, WHITE, true));
        if (a.other != null && !a.other.isEmpty()) {
            TextView o = text(a.other, 14, WHITE, false);
            o.setTextDirection(View.TEXT_DIRECTION_LTR);        // beside the icon, not at the far side
            t.addView(o, new LinearLayout.LayoutParams(-2, -2));
        }
        t.addView(text("Developer: " + a.maker, 14, WHITE, true));
        t.addView(text(a.section, 12, 0xFFF0F2FF, false));
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams under = new LinearLayout.LayoutParams(-1, -2);
        under.bottomMargin = dp(6);
        list.addView(top, under);

        if (own == null) important("Important: read this first", a.notes);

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
            if (j.step == Installer.ASKING) add(button("Continue installing", v -> Installer.ask(this, j)));
            if (j.step <= Installer.DOWNLOADING) add(button("Stop", v -> Installer.stop(a)));
        }
        boolean free = j == null || !j.busy();
        if (a.play) {
            if (own != null) {
                add(button("Open", v -> openApp(a)));
                if (Phone.store(this) != null) add(button("Open in Google Play", v -> openPlay(a)));
                add(button("Remove", v -> remove(a)));
            } else if (why == null) add(button("Get it from Google Play", v -> openPlay(a)));
        } else if (free) {
            if (why == null && s == Phone.OLD) add(button("Update", v -> install(a)));
            if (why == null && s == Phone.NONE) add(button(j != null && j.step == Installer.FAILED ? "Try again" : "Install", v -> install(a)));
            if (why == null && (s == Phone.NONE || s == Phone.OLD) && a.fromPlay && a.merged)
                note("This app was re-packaged from Google Play and may not work on every phone. If it does not, try getting it from Google Play.");
            if (a.fromPlay && a.merged && own == null && why == null) {
                if (Phone.store(this) != null) add(button("Get it from Google Play", v -> openPlay(a)));
                else note("This phone does not have Google Play.");
            }
            if (own != null && !a.pkg.equals(getPackageName())) {
                add(button("Open", v -> openApp(a)));
                add(button("Remove", v -> remove(a)));
            }
        }

        LinearLayout c = card();
        c.setTag("about");
        c.addView(text(a.about, 14, TEXT, false));
        add(c);

        // Whether it fits
        List<String> say = new ArrayList<>();
        if (why != null) say.add(why);
        else if (a.play) say.add("This app needs Google Play. Google Play will tell you whether it works on this phone.");
        if (s == Phone.OTHER) say.add("The copy on your phone came from another source, such as Google Play. Update it there.");
        say.addAll(Phone.warnings(this, a));
        if (a.keypad && why == null) say.add("It can be used with a keypad, without a touch screen.");
        info("fit", why != null ? "Does not work on this phone" : a.play ? "Needs Google Play" : "Works on this phone", why == null ? GREEN : WARM, say);

        if (own != null) important("Important to know", a.notes);

        if (!a.play || !a.more.isEmpty()) {
            List<String> in = new ArrayList<>();
            if (!a.more.isEmpty()) in.add("features");
            if (!a.news.isEmpty()) in.add("what's new");
            if (!a.play) in.add("where it is downloaded from");
            c = action("More details", sentence(in), v -> go(MORE, a.id));
            c.setTag("more");
            add(c);
        }
        int others = by(a.maker).size() - 1;
        String credit = a.credit == null ? "" : a.credit;
        if (others > 0) {
            c = action("Developer: " + a.maker, credit, v -> go(MAKER, a.maker));
            c.addView(text(others == 1 ? "See 1 more app by this developer" : "See " + others + " more apps by this developer", 13, LIGHT, false));
        } else if (!credit.isEmpty()) {
            c = card();
            c.addView(text("Developer: " + a.maker, 16, TEXT, true));
            c.addView(text(credit, 12, DIM, false));
        } else c = null;
        if (c != null) {
            c.setTag("maker");
            add(c);
        }

        similar(a);

        List<String[]> all = new ArrayList<>();
        if (!a.play) {
            all.add(new String[]{"Version", a.version});
            all.add(new String[]{"Size", a.sizeText()});
            all.add(new String[]{"Works on", "Android " + Phone.android(a.min) + " or newer"});
        }
        if (own != null) all.add(new String[]{"Installed version", own.versionName == null ? "Not known" : own.versionName});
        if (!all.isEmpty()) facts(all);

        say = new ArrayList<>();
        boolean clean = !a.play && !a.scanned.isEmpty();
        if (a.play) say.add("This store only scans the apps that it installs itself. Apps that need Google Play are checked there.");
        else if (!clean) say.add("This app is waiting for its scan.");
        else {
            say.add("Checked on " + date(a.scanned) + " for viruses and spyware.");
            if (a.partly) say.add("The app is very large, so some parts could not be checked.");
            if (!a.ads.isEmpty()) say.add("It may show adverts (" + TextUtils.join(", ", a.ads) + ").");
            if (!a.counts.isEmpty()) say.add("It may send information about how you use it to " + TextUtils.join(", ", a.counts) + ".");
        }
        info("scan", clean ? "Safety scan: nothing harmful found" : a.play ? "Safety scan: not checked by this store" : "Safety scan: not done yet", clean ? GREEN : DIM, say);

        if (!a.play) {
            say = permissions(a);
            info("may", say.isEmpty() ? "Needs no special access" : "What this app can use", TEXT, say);
        }
    }

    /** The way to the others of the same kind, with the icons of a few. */
    private void similar(App a) {
        boolean first = true;
        for (String k : kinds(a)) {
            List<App> others = kind(k);
            others.remove(a);
            if (others.isEmpty()) continue;
            if (first) heading("Similar apps");
            first = false;
            LinearLayout c = action(k, others.size() == 1 ? "1 other" : others.size() + " others", v -> go(KIND, k));
            c.setTag("kind:" + k);
            LinearLayout icons = row();
            icons.setPadding(0, dp(5), 0, dp(2));
            int size = roomy() ? 36 : 26, room = (wide - (roomy() ? 60 : 44)) / (size + 8), n = 0;
            for (int with = 1; with >= 0; with--) {        // those with an icon of their own first
                for (App o : others) {
                    if (n >= room || (o.icon == null || o.icon.isEmpty() ? 0 : 1) != with) continue;
                    View p = picture(o, size);
                    ((LinearLayout.LayoutParams) p.getLayoutParams()).rightMargin = dp(8);
                    icons.addView(p);
                    n++;
                }
            }
            c.addView(icons);
            add(c);
        }
    }

    /** What there is to tell about an app, over what its own page has. */
    private void drawMore() {
        App a = catalog.of(open);
        if (a == null) {
            note("This app is no longer in the store.");
            return;
        }
        lines("Features", a.more);
        lines("What's new in version " + a.version, a.news);
        if (!a.news.isEmpty()) foot("Written by the developer.");
        heading("App information");
        List<String[]> all = new ArrayList<>();
        if (!a.play) {
            all.add(new String[]{"Version", a.version});
            if (!a.released.isEmpty()) all.add(new String[]{"Released", date(a.released)});
            all.add(new String[]{"Size", a.sizeText()});
            all.add(new String[]{"Works on", "Android " + Phone.android(a.min) + " or newer"});
        }
        if (!a.phones.isEmpty()) all.add(new String[]{"Made for", TextUtils.join(", ", a.phones)});
        all.add(new String[]{"Keypad phones", a.keypad ? "Yes" : "Not known"});
        facts(all);
        heading("Where it comes from");
        LinearLayout c = card();
        c.setTag("from");
        named(c, "Developer", a.maker);
        if (!a.credit.isEmpty()) named(c, "Credits", a.credit);
        named(c, "Downloaded from", a.fromPlay ? "Google Play" : a.site.isEmpty() ? "The developer's page on GitHub: " + a.page() : "The developer's website: " + a.site);
        named(c, "Package name (Android's name for the app)", a.pkg);
        add(c);
    }

    /** A small name with what belongs to it under it. */
    private void named(LinearLayout to, String name, String what) {
        TextView t = text(name, 12, DIM, false);
        t.setPadding(0, dp(3), 0, 0);
        to.addView(t);
        t = text(what, 14, TEXT, true);
        t.setPadding(0, 0, 0, dp(3));
        to.addView(t);
    }

    /** A card with a title and sentences under it; several get a dot each. */
    private void info(String tag, String title, int color, List<String> say) {
        LinearLayout c = card();
        c.setTag(tag);
        c.addView(text(title, roomy() ? 17 : 15, color, true));
        points(c, say);
        add(c);
    }

    /** What to know about an app, such as adverts: a coloured bar with a warning sign, then the points. */
    private void important(String title, List<String> say) {
        if (say.isEmpty()) return;
        int ink = Phone.prefs(this).getBoolean("light", false) ? WHITE : 0xFF1A1D2B;
        LinearLayout c = card(), bar = row();
        c.setTag("notes");
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(5), dp(8), dp(5));
        bar.setBackground(round(WARM, 9));
        ImageView v = new ImageView(this);
        v.setImageResource(R.drawable.ic_important);
        v.setImageTintList(ColorStateList.valueOf(ink));
        bar.addView(v, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView t = text(title, roomy() ? 16 : 14, ink, true);
        t.setPadding(dp(8), 0, 0, 0);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams under = new LinearLayout.LayoutParams(-1, -2);
        under.bottomMargin = dp(3);
        c.addView(bar, under);
        points(c, say);
        add(c);
    }

    private void points(LinearLayout c, List<String> say) {
        for (String s : say) {
            LinearLayout r = row();
            r.setGravity(Gravity.TOP);
            if (say.size() > 1) r.addView(text("\u2022", 14, LIGHT, true), new LinearLayout.LayoutParams(dp(13), -2));
            r.addView(text(s, 14, TEXT, false), new LinearLayout.LayoutParams(0, -2, 1));
            r.setPadding(0, dp(3), 0, dp(1));
            c.addView(r);
        }
    }

    /** A small line that belongs to the card above it; the keys pass it by. */
    private void foot(String s) {
        TextView t = text(s, 12, DIM, false);
        t.setPadding(dp(12), 0, dp(12), dp(6));
        list.addView(t);
    }

    private void lines(String name, List<String> all) {
        if (all.isEmpty()) return;
        heading(name);
        LinearLayout c = card();
        c.setTag("lines:" + name);
        points(c, all);
        add(c);
    }

    /** Only what a person would want to know. */
    private static List<String> permissions(App a) {
        String always = "Your location, even when the app is closed", place = "Your location", texts = "Your text messages", calls = "Your call history",
                files = "Your files", calendar = "Your calendar";
        String[][] names = {{"INTERNET", "The internet"}, {"ACCESS_BACKGROUND_LOCATION", always}, {"ACCESS_FINE_LOCATION", place},
                {"ACCESS_COARSE_LOCATION", place}, {"READ_CONTACTS", "Your contacts"}, {"READ_CALENDAR", calendar}, {"WRITE_CALENDAR", calendar},
                {"CAMERA", "The camera"}, {"RECORD_AUDIO", "The microphone"}, {"READ_EXTERNAL_STORAGE", files}, {"WRITE_EXTERNAL_STORAGE", files},
                {"MANAGE_EXTERNAL_STORAGE", files}, {"READ_SMS", texts}, {"RECEIVE_SMS", texts}, {"SEND_SMS", "Sending text messages"},
                {"READ_CALL_LOG", calls}, {"CALL_PHONE", "Making phone calls"}, {"REQUEST_INSTALL_PACKAGES", "Installing apps, such as its own updates"},
                {"SYSTEM_ALERT_WINDOW", "Showing on top of other apps"}, {"POST_NOTIFICATIONS", "Sending you notifications"}};
        List<String> all = new ArrayList<>();
        for (String[] n : names) {
            if (!a.permissions.contains(n[0]) || all.contains(n[1]) || n[1].equals(place) && all.contains(always)) continue;
            all.add(n[1]);
        }
        if (a.services.contains("accessibility")) all.add("Accessibility: seeing and pressing what is on the screen");
        if (a.services.contains("notification-listener")) all.add("Reading your notifications");
        if (a.services.contains("device-admin")) all.add("Controlling the phone, such as locking it");
        return all;
    }

    private static String sentence(List<String> parts) {
        String s = TextUtils.join(", ", parts);
        return s.substring(0, 1).toUpperCase(Locale.UK) + s.substring(1);
    }

    private void drawSearch() {
        String typed = box.getText().toString().trim();
        if (typed.isEmpty()) {
            note("Type an app's name, a developer or a subject, in English or Hebrew.");
            return;
        }
        filterRow();
        drawApps(passed(found()), filter.isEmpty() ? "No apps found. Try another word or spelling." : "None of the apps you chose to show match. Press \"Showing\" to change that, or try another word.");
    }

    /** What the typed words find, the best first. */
    private List<App> found() {
        String typed = box.getText().toString().trim();
        if (typed.isEmpty()) return new ArrayList<>();
        List<List<App>> found = new ArrayList<>();
        for (int i = 0; i < 4; i++) found.add(new ArrayList<>());
        List<App> all = shown();
        if (!filter.contains(ONLY_PLAY)) all.addAll(apart());
        for (App a : all) {
            int m = a.match(typed);
            if (m >= 0) found.get(m).add(a);
        }
        List<App> some = new ArrayList<>();
        for (List<App> f : found) some.addAll(f);
        return some;
    }

    private void drawSettings() {
        String[] names = {"Off", "Notify me", "Install automatically"};
        String[] under = {"Updates are only shown in My apps.", "You get a notification when an app has an update.",
                "Apps that you installed from this store are updated without asking, where Android allows it."};
        int now = Updates.choice(this);
        if (!Updates.canInstallAlone()) now = Math.min(now, Updates.TELL);
        final int chosen = now;
        LinearLayout c = choice("App updates", names[now], under[now] + (Updates.canInstallAlone() ? "" : " On this phone, Android asks you before each update."), v -> {
            Phone.prefs(this).edit().putInt("auto", (chosen + 1) % (Updates.canInstallAlone() ? 3 : 2)).apply();
            Updates.schedule(this, true);
            draw(true);
        });
        c.setTag("set:auto");
        add(c);
        boolean light = Phone.prefs(this).getBoolean("light", false);
        c = choice("Colours", light ? "Light" : "Dark", light ? "Dark text on a light background." : "Light text on a dark background.", v -> {
            Phone.prefs(this).edit().putBoolean("light", !light).apply();
            build();
            draw(false);
            select(list.findViewWithTag("set:light"));
        });
        c.setTag("set:light");
        add(c);
        setting("Check for updates using", "wifi", true, "Wi-Fi only", "Wi-Fi or mobile data", "The store does not check by itself on Shabbos or Yom Tov.");
        setting("Apps that do not work on this phone", "unfit", true, "Shown", "Hidden", "");
        setting("Apps that need Google Play", "play", Phone.store(this) != null, "Shown with the other apps", "In a separate list", Phone.store(this) != null ? "" : "This phone does not have Google Play, so these apps cannot be installed on it.");
        if (!Phone.mayInstall(this)) {
            c = action("Allow installing apps", "Android has not given this store permission to install apps yet.", v -> {
                try {
                    startActivity(Phone.permissionPage(this));
                } catch (ActivityNotFoundException | SecurityException e) {
                    say("This phone does not have that setting. Installing apps may have been blocked by whoever set up the phone.");
                }
            });
            c.setTag("set:allow");
            add(c);
        }
        c = action("About Kosher Apps", "How the store works, safety and keypad shortcuts", v -> go(ABOUT, null));
        c.setTag("set:about");
        add(c);
    }

    private void setting(String name, String pref, boolean first, String yes, String no, String under) {
        boolean on = Phone.prefs(this).getBoolean(pref, first);
        LinearLayout c = choice(name, on ? yes : no, under, v -> {
            Phone.prefs(this).edit().putBoolean(pref, !on).apply();
            if (pref.equals("wifi")) Updates.schedule(this, true);
            draw(true);
        });
        c.setTag("set:" + pref);
        add(c);
    }

    private void drawAbout() {
        PackageInfo own = Phone.info(this, getPackageName());
        LinearLayout top = row();
        top.setTag("about:top");
        top.setBackground(shaded(fade(new int[]{0xFF2F6FDB, 0xFF2A4BB0}, 18)));
        top.setPadding(dp(14), dp(roomy() ? 16 : 10), dp(14), dp(roomy() ? 19 : 13));
        ImageView v = new ImageView(this);
        v.setImageResource(R.drawable.ic_bag);
        int size = dp(roomy() ? 52 : 38);
        top.addView(v, new LinearLayout.LayoutParams(size, size));
        LinearLayout t = column();
        t.setPadding(dp(12), 0, 0, 0);
        t.addView(text("Kosher Apps", roomy() ? 24 : 20, WHITE, true));
        t.addView(text("Version " + (own == null ? "" : own.versionName), 14, WHITE, false));
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        add(top);

        info("about:what", "What is this store?", LIGHT, Arrays.asList("An app store for the frum community, with apps made by heimish developers and apps adapted for a frum home.",
                "The store itself has no adverts, no links and no browser."));
        info("about:from", "Where do the apps come from?", LIGHT, Arrays.asList("Each app is downloaded directly from the page where its developer publishes it.",
                "Before installing, the store checks that the file really is from that developer.", "Apps that need Google Play to download open there."));
        info("about:safe", "Are the apps checked?", LIGHT, Arrays.asList("Every app that this store installs is scanned for viruses and spyware before it is added and again every week.",
                "Each app's page shows its result and what the app can use."));
        info("about:more", "Further information", LIGHT, Arrays.asList("Nobody has checked every zman, halacha or text in the apps. For halacha, ask your Rav.",
                "Each app belongs to its developer, whose name is on the app's page. The developers have not approved or sponsored this store.",
                "The store does not check for updates by itself on Shabbos or Yom Tov."));

        LinearLayout c = card();
        c.setTag("about:keys");
        c.addView(text("Keypad shortcuts", roomy() ? 17 : 15, LIGHT, true));
        String[][] keys = {{"2  8", "Up and down"}, {"4  6", "Left and right, or change tab"}, {"4", "Go back, on an app's page"}, {"5  OK", "Open or choose"},
                {"1  3", "Jump up or down 5 rows"}, {"0", "Check for updates"}, {"#", "Search"}, {"*", "Choose which apps to show"}, {"Menu", "Settings"}};
        for (String[] k : keys) {
            LinearLayout r = row();
            r.setPadding(0, dp(3), 0, dp(3));
            TextView key = text(k[0], 14, TEXT, true);
            key.setGravity(Gravity.CENTER);
            key.setPadding(dp(4), dp(3), dp(4), dp(3));
            key.setBackground(round(QUIET, 8));
            r.addView(key, new LinearLayout.LayoutParams(dp(58), -2));
            TextView does = text(k[1], 14, TEXT, false);
            does.setPadding(dp(10), 0, 0, 0);
            r.addView(does, new LinearLayout.LayoutParams(0, -2, 1));
            c.addView(r);
        }
        add(c);
    }

    // --- pieces

    /** Makes something one of those that the keys can select. */
    private View spot(View v) {
        v.setFocusable(true);
        v.setFocusableInTouchMode(false);
        spots.add(v);
        return v;
    }

    private void add(View v) {
        spot(v);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(4);
        list.addView(v, lp);
    }

    private View button(String name, View.OnClickListener click) {
        boolean quiet = name.equals("Remove") || name.equals("Stop") || name.equals("Show all apps again");
        TextView t = text(name, 16, TEXT, true);
        t.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_focused}, {android.R.attr.state_pressed}, {}}, new int[]{WHITE, WHITE, quiet ? TEXT : WHITE}));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(9), dp(12), dp(12));
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = fade(PRESS, 14);
        on.setStroke(dp(3), TEXT);
        s.addState(new int[]{android.R.attr.state_focused}, shaded(on));
        s.addState(new int[]{android.R.attr.state_pressed}, shaded(on));
        s.addState(new int[]{}, shaded(quiet ? round(CARD, 14) : fade(PRESS, 14)));
        t.setBackground(s);
        t.setTag("button:" + name);
        t.setOnClickListener(click);
        return t;
    }

    private View icon(int drawable, String name, View.OnClickListener click) {
        ImageView v = new ImageView(this);
        v.setImageResource(drawable);
        v.setImageTintList(ColorStateList.valueOf(WHITE));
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
        t.setBackground(selectable(10, null));
        add(t);
    }

    /** Names and values, two in a line. */
    private void facts(List<String[]> all) {
        LinearLayout c = card();
        c.setPadding(dp(10), dp(4), dp(10), dp(7));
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

    /** A setting: its name, what is chosen, and what that means. Only two colours: white, and grey for what it means. */
    private LinearLayout choice(String name, String chosen, String under, View.OnClickListener click) {
        LinearLayout c = card(), line = row(), t = column();
        c.setPadding(dp(12), dp(6), dp(12), dp(9));
        t.addView(text(name, 16, TEXT, true));
        t.addView(text(chosen, 15, TEXT, false));
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        // Looks like a button, so that it is clear that the row can be pressed
        TextView b = text("Change", 13, WHITE, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(11), dp(6), dp(11), dp(6));
        b.setBackground(round(0xFF3F57D6, 14));
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-2, -2);
        at.leftMargin = dp(8);
        line.addView(b, at);
        c.addView(line);
        if (!under.isEmpty()) c.addView(text(under, 12, DIM, false));
        c.setOnClickListener(click);
        return c;
    }

    private LinearLayout action(String name, String under, View.OnClickListener click) {
        LinearLayout c = card();
        c.setPadding(dp(12), dp(6), dp(12), dp(9));
        c.addView(text(name, 16, TEXT, true));
        if (!under.isEmpty()) c.addView(text(under, 12, DIM, false));
        c.setOnClickListener(click);
        return c;
    }

    private LinearLayout card() {
        LinearLayout c = column();
        c.setBackground(selectable(14));
        c.setPadding(dp(10), dp(8), dp(10), dp(11));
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
        t.setTypeface(bold ? strong : plain);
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

    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    /** From one colour to another, from the left top to the right bottom. */
    private GradientDrawable fade(int[] colors, int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        d.setCornerRadius(dp(radius));
        return d;
    }

    /** With a soft shadow under it, drawn here so that it is the same on every Android; it takes 3 dp at the bottom. */
    private Drawable shaded(GradientDrawable front) {
        GradientDrawable far = round(SHADE & 0xFFFFFF | (SHADE >>> 25) << 24, 0), near = round(SHADE, 0);
        float radius = Build.VERSION.SDK_INT >= 24 ? front.getCornerRadius() : dp(14);
        far.setCornerRadius(radius);
        near.setCornerRadius(radius);
        LayerDrawable d = new LayerDrawable(new Drawable[]{far, near, front});
        d.setLayerInset(0, 0, dp(3), 0, 0);
        d.setLayerInset(1, dp(1), dp(2), dp(1), dp(1));
        d.setLayerInset(2, 0, 0, 0, dp(3));
        return d;
    }

    private Drawable selectable(int radius) {
        return selectable(radius, new int[]{CARD, CARD});
    }

    /** A card with an outline when the keys have selected it. Without colours: nothing to see until then. */
    private Drawable selectable(int radius, int[] colors) {
        StateListDrawable s = new StateListDrawable();
        boolean own = colors != null && colors[0] != CARD;
        GradientDrawable on = own ? fade(colors, radius) : round(CARD, radius);
        on.setStroke(dp(own ? 3 : 2), own ? TEXT : ACCENT);
        s.addState(new int[]{android.R.attr.state_focused}, shaded(on));
        s.addState(new int[]{android.R.attr.state_pressed}, shaded(on));
        s.addState(new int[]{}, colors == null ? new ColorDrawable(Color.TRANSPARENT) : shaded(fade(colors, radius)));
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
        if (k >= KeyEvent.KEYCODE_NUMPAD_0 && k <= KeyEvent.KEYCODE_NUMPAD_9) k += KeyEvent.KEYCODE_0 - KeyEvent.KEYCODE_NUMPAD_0;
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
                View v = current();
                if (first && v == null) move(1);
                else if (first && v.hasOnClickListeners()) v.performClick();
                return true;
            }
            case KeyEvent.KEYCODE_4: case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_6: case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (first) sideways(k == KeyEvent.KEYCODE_4 || k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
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
            case KeyEvent.KEYCODE_STAR:
                if (!down && (page == APPS || page == SECTION || page == MAKER || page == KIND || page == GROUP || page == MAKERS || page == FRESH)) go(FILTER, null);
                return true;
            case KeyEvent.KEYCODE_SOFT_LEFT:        // flip phones: the keys under the screen, and the "clear" key
                if (!down) search();
                return true;
            case KeyEvent.KEYCODE_CLEAR: case KeyEvent.KEYCODE_DEL:
                if (first) back();
                return true;
            case KeyEvent.KEYCODE_SOFT_RIGHT:
            case KeyEvent.KEYCODE_MENU:
                if (first) tab(page == SETTINGS ? APPS : SETTINGS);
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    /** To the tile beside this one; where there is none, to the next tab. On an app's page, which has no tabs: left goes back. */
    private void sideways(int by) {
        View now = current();
        int i = spots.indexOf(now) + by;
        if (now != null && now.getParent() != list && i >= 0 && i < spots.size() && spots.get(i).getParent() == now.getParent()) select(spots.get(i));
        else if (tabBar.getVisibility() == View.VISIBLE) tab((under() + by + TABS.length) % TABS.length);
        else if (by < 0) back();
    }

    /** The row of the page that something is in. */
    private View line(View v) {
        return v.getParent() == list ? v : (View) v.getParent();
    }

    /** To the next row; a row taller than the screen is scrolled through first. */
    private void move(int by) {
        View now = current();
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
        View row = line(now);
        if (row.getHeight() > height - dp(34) && (by > 0 && row.getBottom() > y + height || by < 0 && row.getTop() < y)) {
            scroll.smoothScrollBy(0, by * Math.min(step, by > 0 ? row.getBottom() - y - height + dp(8) : y - row.getTop() + dp(8)));
            return;
        }
        for (int i = spots.indexOf(now) + by; i >= 0 && i < spots.size(); i += by) {
            View next = line(spots.get(i));
            if (next == row) continue;
            int column = row == now ? 0 : ((ViewGroup) row).indexOfChild(now);      // the same column, if that row has it
            while (by > 0 && column > 0 && i + 1 < spots.size() && line(spots.get(i + 1)) == next) {
                i++;
                column--;
            }
            if (by < 0) while (next != spots.get(i) && ((ViewGroup) next).indexOfChild(spots.get(i)) > column) i--;
            select(spots.get(i));
            return;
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
        View row = line(v);
        int top = row.getTop() - dp(26), bottom = row.getBottom() + dp(8);      // with a heading above it
        if (top < y || v.getHeight() + dp(34) > height) scroll.smoothScrollTo(0, Math.max(0, top));
        else if (bottom > y + height) scroll.smoothScrollTo(0, bottom - height);
    }
}
