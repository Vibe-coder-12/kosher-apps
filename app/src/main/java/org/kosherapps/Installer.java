package org.kosherapps;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Downloads an app's file, checks that it is the right one, and hands it to Android to install. */
final class Installer {
    static final int WAITING = 0, DOWNLOADING = 1, CHECKING = 2, INSTALLING = 3, ASKING = 4, DONE = 5, FAILED = 6;

    static final class Job {
        final App app;
        volatile int step = WAITING;
        volatile long done, all;
        volatile boolean stop;
        volatile String problem;
        /** Android's question, for when the store was not on the screen as it came. */
        volatile Intent question;

        Job(App a) {
            app = a;
            all = a.size;
        }

        boolean busy() {
            return step < DONE;
        }

        String text() {
            switch (step) {
                case WAITING: return "Waiting";
                case DOWNLOADING: return "Downloading, " + (all > 0 ? Math.min(100, done * 100 / all) : 0) + "%";
                case CHECKING: return "Checking the file";
                case INSTALLING: return "Installing";
                case ASKING: return "Android is asking whether to install it";
                case DONE: return "Installed";
                default: return problem;
            }
        }
    }

    /** By app id. */
    static final Map<String, Job> jobs = new ConcurrentHashMap<>();
    /** The open screen, told on the main thread when something changes. */
    static volatile Runnable screen;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService line = Executors.newSingleThreadExecutor();

    private Installer() { }

    static void changed() {
        Runnable r = screen;
        if (r == null) return;
        main.removeCallbacks(r);
        main.post(r);
    }

    static boolean busy() {
        for (Job j : jobs.values()) if (j.busy() && j.step != ASKING) return true;
        return false;
    }

    /** One after the other, in the background. */
    static void start(Context c, App a) {
        Job old = jobs.get(a.id);
        if (old != null && old.busy() && old.step != ASKING) return;
        Job j = new Job(a);
        jobs.put(a.id, j);
        changed();
        Context app = c.getApplicationContext();
        DownloadService.start(app);
        line.execute(() -> {
            run(app, j);
            DownloadService.update(app);
        });
    }

    static void stop(App a) {
        Job j = jobs.get(a.id);
        if (j == null) return;
        j.stop = true;
        if (j.step == WAITING || j.step == ASKING) jobs.remove(a.id, j);
        changed();
    }

    /** Not on the main thread. Ends when the file has been handed to Android; its answer comes to Answer. */
    static void run(Context c, Job j) {
        if (j.stop) return;
        App a = j.app;
        File dir = new File(c.getCacheDir(), "apk"), file = new File(dir, a.id + ".apk"), base = new File(dir, a.id + "-base.apk");
        dir.mkdirs();
        try {
            if (dir.getUsableSpace() < a.size * 5 / 2) throw new Problem("There is not enough space on the phone. Free up about " + Math.max(1, (a.size * 5 / 2 - dir.getUsableSpace()) >> 20) + " MB and try again.");
            j.step = DOWNLOADING;
            changed();
            long[] told = {0};
            boolean whole = Net.download(a.url, file, (done, all) -> {
                j.done = done;
                if (all > 0) j.all = all;
                long now = System.currentTimeMillis();
                if (now - told[0] > 400) {
                    told[0] = now;
                    changed();
                    DownloadService.update(c);
                }
                return !j.stop;
            });
            if (!whole || j.stop) {
                jobs.remove(a.id, j);
                return;
            }
            j.step = CHECKING;
            changed();
            if (!a.parts.isEmpty()) base(a, file, base);
            check(c, a, file, a.parts.isEmpty() ? file : base);
            j.step = INSTALLING;
            changed();
            hand(c, a, file);
        } catch (Problem e) {
            fail(j, e.getMessage());
        } catch (Net.Refused e) {
            fail(j, e.code == 404 ? "The developer has removed this file." : "The developer's website is not working at the moment. Try again later.");
        } catch (IOException e) {
            if (j.stop) jobs.remove(a.id, j);
            else fail(j, "The download failed. Check your internet connection and try again.");
        } catch (RuntimeException e) {
            fail(j, "This phone does not allow apps to be installed from here.");
        } finally {
            file.delete();
            base.delete();
            changed();
        }
    }

    private static final class Problem extends Exception {
        Problem(String s) {
            super(s);
        }
    }

    static void fail(Job j, String why) {
        j.problem = why;
        j.step = FAILED;
        changed();
    }

    /** Takes the base APK out of a bundle, to look at it. The list knows what is in this very file, not in another. */
    private static void base(App a, File file, File to) throws Problem, IOException {
        if (!Phone.hash(file).equals(a.sha256)) throw new Problem("The developer has just changed this file, and the new one has not been checked yet. Try again tomorrow.");
        try (ZipFile z = new ZipFile(file)) {
            for (App.Part p : a.parts) {
                if (!p.split.isEmpty()) continue;
                try (InputStream in = z.getInputStream(entry(z, p)); OutputStream out = new FileOutputStream(to)) {
                    copy(in, out);
                }
            }
        }
    }

    private static ZipEntry entry(ZipFile z, App.Part p) throws IOException {
        ZipEntry e = z.getEntry(p.file);
        if (e == null) throw new IOException("not in the bundle: " + p.file);
        return e;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[1 << 16];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
    }

    /** The right app, signed by the maker in the list, and not older than the one on the phone. */
    private static void check(Context c, App a, File whole, File file) throws Problem, IOException {
        PackageInfo i = c.getPackageManager().getPackageArchiveInfo(file.getPath(), 0);
        if (i == null) throw new Problem("The download was damaged. Try again.");
        if (!a.pkg.equals(i.packageName)) throw new Problem("Not installed, for your safety: the file is a different app from the one in the list.");
        if (!Phone.certificates(c, a.pkg, file).contains(a.cert)) throw new Problem("Not installed, for your safety: the file was not signed by the app's developer.");
        PackageInfo own = Phone.info(c, a.pkg);
        if (own != null && Phone.code(own) > Phone.code(i)) throw new Problem("Your phone already has a newer version.");
        // The maker's newest file may already be another than the one in the list: don't offer the listed one again
        String h = Phone.hash(whole);
        if (!h.equals(a.sha256)) Phone.prefs(c).edit().putString("skip:" + a.pkg, a.sha256).apply();
    }

    private static void hand(Context c, App a, File file) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(a.pkg);
        List<App.Part> parts = a.parts(Build.SUPPORTED_ABIS, c.getResources().getDisplayMetrics().densityDpi);
        long size = parts.isEmpty() ? file.length() : 0;
        if (size == 0) try (ZipFile z = new ZipFile(file)) {
            for (App.Part x : parts) size += entry(z, x).getSize();
        }
        p.setSize(size);
        if (Build.VERSION.SDK_INT >= 26) p.setInstallReason(PackageManager.INSTALL_REASON_USER);
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        if (Build.VERSION.SDK_INT >= 33) p.setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE);
        int id = pi.createSession(p);
        boolean sent = false;
        try (PackageInstaller.Session s = pi.openSession(id)) {
            if (parts.isEmpty()) {
                try (InputStream in = new FileInputStream(file)) {
                    write(s, "app", in, file.length());
                }
            } else try (ZipFile z = new ZipFile(file)) {        // Android checks that all of them belong together
                for (int i = 0; i < parts.size(); i++) {
                    ZipEntry e = entry(z, parts.get(i));
                    try (InputStream in = z.getInputStream(e)) {
                        write(s, "part" + i + ".apk", in, e.getSize());
                    }
                }
            }
            Intent answer = new Intent(c, Answer.class).putExtra("app", a.id);
            // Android writes its answer into the intent, so it has to be a mutable one
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(c, id, answer, flags).getIntentSender());
            sent = true;
        } finally {
            if (!sent) {
                try {
                    pi.abandonSession(id);
                } catch (RuntimeException e) {
                    // already gone
                }
            }
        }
    }

    private static void write(PackageInstaller.Session s, String name, InputStream in, long size) throws IOException {
        try (OutputStream out = s.openWrite(name, 0, size)) {
            copy(in, out);
            s.fsync(out);
        }
    }

    /** What Android says about an installation. */
    public static final class Answer extends BroadcastReceiver {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context c, Intent i) {
            String id = i.getStringExtra("app");
            if (id == null) return;
            Job j = jobs.get(id);
            if (j == null) {
                App a = Catalog.get(c).of(id);      // the store was closed in the meantime
                if (a == null) return;
                jobs.put(id, j = new Job(a));
            }
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            String more = String.valueOf(i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            switch (status) {
                case PackageInstaller.STATUS_PENDING_USER_ACTION:
                    j.question = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    j.step = ASKING;
                    if (screen != null) ask(c, j);
                    else Updates.tell(c, j.app.name + " is ready to install", "Open Kosher Apps to finish installing it");
                    break;
                case PackageInstaller.STATUS_SUCCESS:
                    j.step = DONE;
                    break;
                case PackageInstaller.STATUS_FAILURE_ABORTED:
                    jobs.remove(id, j);     // the person said no
                    break;
                case PackageInstaller.STATUS_FAILURE_STORAGE:
                    fail(j, "There is not enough space on the phone.");
                    break;
                case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                    fail(j, "Android says this app does not work on this phone.");
                    break;
                case PackageInstaller.STATUS_FAILURE_CONFLICT:
                    fail(j, "Your phone has a copy of this app from another source. Remove that copy first, then install this one.");
                    break;
                case PackageInstaller.STATUS_FAILURE_BLOCKED:
                    fail(j, "This phone does not allow this app to be installed.");
                    break;
                default:
                    fail(j, more.contains("UPDATE_INCOMPATIBLE") ? "Your phone has a copy of this app from another source. Remove that copy first, then install this one." : "Android could not install the app.");
            }
            changed();
            DownloadService.update(c);
        }
    }

    /** Shows Android's own question whether to install. */
    static void ask(Context c, Job j) {
        Intent q = j.question;
        if (q == null) return;
        try {
            c.startActivity(q.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            fail(j, "This phone does not allow apps to be installed from here.");
        }
    }
}
