package org.kosherapps;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Keeps the store running while it downloads, also when another app is on the screen. */
public final class DownloadService extends Service {
    private static volatile DownloadService running;

    static void start(Context c) {
        Intent i = new Intent(c, DownloadService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (RuntimeException e) {
            // not from the background: then the download goes on as long as Android lets it
        }
    }

    /** Shows how far it is, or ends when nothing is left to do. */
    static void update(Context c) {
        DownloadService s = running;
        if (s == null) return;
        if (Installer.busy()) Updates.manager(c).notify(Updates.PROGRESS, s.notification());
        else s.end();
    }

    private Notification notification() {
        Notification.Builder b = Updates.builder(this, "progress").setOngoing(true).setOnlyAlertOnce(true).setContentTitle("Kosher Apps");
        for (Installer.Job j : Installer.jobs.values()) {
            if (j.step == Installer.DOWNLOADING) return b.setContentTitle(j.app.name).setContentText(j.text()).setProgress(100, (int) (j.all > 0 ? j.done * 100 / j.all : 0), false).build();
        }
        return b.setContentText("Installing").build();
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        running = this;
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(Updates.PROGRESS, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(Updates.PROGRESS, notification());
        } catch (RuntimeException e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!Installer.busy()) end();
        return START_NOT_STICKY;
    }

    @SuppressWarnings("deprecation")
    private void end() {
        running = null;
        stopForeground(true);
        stopSelf();
    }

    /** Android 15 allows only so many hours a day (compileSdk 34 doesn't know this method yet). */
    public void onTimeout(int id, int type) {
        end();
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }
}
