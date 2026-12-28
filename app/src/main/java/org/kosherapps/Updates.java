package org.kosherapps;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.icu.util.HebrewCalendar;
import android.os.Build;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/** Looks for updates twice a day, and tells about them or installs them, as chosen in the settings. */
public final class Updates extends JobService {
    /** Pref "auto". */
    static final int OFF = 0, TELL = 1, INSTALL = 2;
    static final int PROGRESS = 1, NEWS = 2;
    private static final int JOB = 1;
    private volatile boolean stopped;

    /** Android itself can update without asking only from Android 12. */
    static boolean canInstallAlone() {
        return Build.VERSION.SDK_INT >= 31;
    }

    static int choice(Context c) {
        return Phone.prefs(c).getInt("auto", TELL);
    }

    static void schedule(Context c, boolean again) {
        JobScheduler s = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (choice(c) == OFF) {
            s.cancel(JOB);
            return;
        }
        if (!again) for (JobInfo j : s.getAllPendingJobs()) if (j.getId() == JOB) return;
        boolean wifi = Phone.prefs(c).getBoolean("wifi", true);
        s.schedule(new JobInfo.Builder(JOB, new ComponentName(c, Updates.class)).setPeriodic(12 * 3600_000L).setPersisted(true)
                .setRequiredNetworkType(wifi ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY).build());
    }

    /** The apps on the phone that the list has a newer one of. Not on the main thread. */
    static List<App> find(Context c) {
        List<App> all = new ArrayList<>();
        for (App a : Catalog.get(c).apps) if (!a.play && Phone.problem(c, a) == null && Phone.state(c, a) == Phone.OLD) all.add(a);
        return all;
    }

    @Override
    public boolean onStartJob(JobParameters p) {
        if (rest(Calendar.getInstance())) return false;
        stopped = false;
        new Thread(() -> {
            try {
                work();
            } finally {
                jobFinished(p, false);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters p) {
        stopped = true;
        for (Installer.Job j : Installer.jobs.values()) if (j.step == Installer.DOWNLOADING) j.stop = true;
        return false;
    }

    private void work() {
        try {
            Catalog.refresh(this);
        } catch (IOException e) {
            // the list we have
        }
        List<App> all = find(this);
        if (choice(this) == INSTALL && canInstallAlone() && Phone.mayInstall(this)) {
            for (App a : all) {
                if (stopped) return;
                Installer.Job old = Installer.jobs.get(a.id), j = new Installer.Job(a);
                if (old != null && old.busy()) continue;
                Installer.jobs.put(a.id, j);
                Installer.run(this, j);
            }
            // Android's answers come within moments; an app it asks about tells so by itself
            return;
        }
        if (all.isEmpty()) return;
        // The same news is told once
        StringBuilder names = new StringBuilder(), key = new StringBuilder();
        for (App a : all) {
            names.append(names.length() > 0 ? ", " : "").append(a.name);
            key.append(a.sha256);
        }
        if (key.toString().equals(Phone.prefs(this).getString("told", ""))) return;
        Phone.prefs(this).edit().putString("told", key.toString()).apply();
        tell(this, all.size() == 1 ? "1 app has an update" : all.size() + " apps have updates", names.toString());
    }

    /** Shabbos and Yom Tov (two days, as outside Israel), from 2 o'clock the day before: nothing is done by itself. */
    static boolean rest(Calendar now) {
        if (restDay(now)) return true;
        if (now.get(Calendar.HOUR_OF_DAY) < 14) return false;
        Calendar next = (Calendar) now.clone();
        next.add(Calendar.DAY_OF_MONTH, 1);
        return restDay(next);
    }

    private static boolean restDay(Calendar d) {
        if (d.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY) return true;
        if (Build.VERSION.SDK_INT < 24) return false;       // Android has no Hebrew calendar before 7
        Calendar noon = Calendar.getInstance(TimeZone.getTimeZone("GMT"));
        noon.clear();
        noon.set(d.get(Calendar.YEAR), d.get(Calendar.MONTH), d.get(Calendar.DAY_OF_MONTH), 12, 0);
        HebrewCalendar h = new HebrewCalendar(android.icu.util.TimeZone.GMT_ZONE);
        h.setTimeInMillis(noon.getTimeInMillis());
        int day = h.get(HebrewCalendar.DAY_OF_MONTH);
        switch (h.get(HebrewCalendar.MONTH)) {
            case HebrewCalendar.TISHRI: return day <= 2 || day == 10 || day == 15 || day == 16 || day == 22 || day == 23;
            case HebrewCalendar.NISAN: return day == 15 || day == 16 || day == 21 || day == 22;
            case HebrewCalendar.SIVAN: return day == 6 || day == 7;
            default: return false;
        }
    }

    // --- notifications

    static NotificationManager manager(Context c) {
        return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    @SuppressWarnings("deprecation")
    static Notification.Builder builder(Context c, String channel) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            boolean quiet = channel.equals("progress");
            manager(c).createNotificationChannel(new NotificationChannel(channel, quiet ? "Downloads" : "Updates",
                    quiet ? NotificationManager.IMPORTANCE_LOW : NotificationManager.IMPORTANCE_DEFAULT));
            b = new Notification.Builder(c, channel);
        } else {
            b = new Notification.Builder(c);
        }
        Intent open = new Intent(c, StoreActivity.class).putExtra("mine", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return b.setSmallIcon(R.drawable.ic_bag).setContentIntent(PendingIntent.getActivity(c, 0, open, flags));
    }

    static void tell(Context c, String title, String text) {
        manager(c).notify(NEWS, builder(c, "updates").setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true).build());
    }
}
