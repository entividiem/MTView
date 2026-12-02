package com.ntvdm.iview;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.LinkedList;
import java.util.List;

/**
 * Downloads songs one after another in the background (own foreground service, so it keeps going
 * when the app is closed). Finished songs are played from the file instead of streamed.
 */
public class DownloadService extends Service {
    private static final int NOTIFICATION_ID = 1338;
    private static final String CHANNEL_ID = "iview_downloads";
    private static final String ACTION_CANCEL = "com.ntvdm.iview.DOWNLOAD_CANCEL";
    private static final int MAX_ATTEMPTS = 3;
    private static final long MIN_SIZE = 10 * 1024;   // anything smaller is an error page, not audio

    // All guarded by QUEUE unless volatile.
    private static final LinkedList<Track> QUEUE = new LinkedList<Track>();
    private static Track current;
    private static boolean running;
    private static int doneCount;
    private static int failedCount;
    private static int totalCount;
    private static volatile boolean cancelled;

    private final Handler handler = new Handler();
    private int lastStartId;
    private long lastNotify;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    /** Adds the songs that are not downloaded or queued yet. Returns how many were queued. */
    static int enqueue(Context context, List<Track> tracks) {
        DownloadStore.init(context);
        int added = 0;
        synchronized (QUEUE) {
            for (int i = 0; i < tracks.size(); i++) {
                Track t = tracks.get(i);
                if (DownloadStore.has(t.videoId) || isQueuedLocked(t.videoId)) {
                    continue;
                }
                QUEUE.add(t);
                totalCount++;
                added++;
            }
        }
        if (added > 0) {
            context.getApplicationContext().startService(
                    new Intent(context.getApplicationContext(), DownloadService.class));
        }
        return added;
    }

    private static boolean isQueuedLocked(String videoId) {
        if (current != null && current.videoId.equals(videoId)) {
            return true;
        }
        for (int i = 0; i < QUEUE.size(); i++) {
            if (QUEUE.get(i).videoId.equals(videoId)) {
                return true;
            }
        }
        return false;
    }

    static void clearUnusedDownloadFiles(Context context) {
        DownloadStore.init(context);
        synchronized (QUEUE) {
            if (!running && current == null) DownloadStore.clearStaleParts();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Http.init(this);
        DownloadStore.init(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            synchronized (QUEUE) {
                QUEUE.clear();
                cancelled = true;
            }
        }
        startForeground(NOTIFICATION_ID, buildNotification(currentTitle(), -1, ""));
        synchronized (QUEUE) {
            if (!running) {
                running = true;
                cancelled = false;
                new Thread(new Worker(), "iview-download").start();
            }
        }
        return START_NOT_STICKY;
    }

    private String currentTitle() {
        synchronized (QUEUE) {
            return current != null ? current.title : getString(R.string.downloads_title);
        }
    }

    // ------------------------------------------------------------------ worker

    private final class Worker implements Runnable {
        @Override
        public void run() {
            acquireLocks();
            try {
                while (true) {
                    Track t;
                    synchronized (QUEUE) {
                        t = cancelled ? null : QUEUE.poll();
                        if (t == null) {
                            running = false;
                            break;
                        }
                        current = t;
                    }
                    updateNotification(t, -1, true);
                    boolean ok = false;
                    try {
                        ok = downloadOne(t);
                    } catch (RuntimeException e) {
                        L.e("Unexpected error while downloading " + t.videoId, e);
                    }
                    synchronized (QUEUE) {
                        current = null;
                        if (ok) {
                            doneCount++;
                        } else if (!cancelled) {
                            failedCount++;
                        }
                    }
                }
            } finally {
                releaseLocks();
            }
            handler.post(new Runnable() {
                @Override
                public void run() {
                    finish();
                }
            });
        }
    }

    private void finish() {
        int done;
        int failed;
        synchronized (QUEUE) {
            if (running) {
                return;   // new songs were queued meanwhile; the new worker carries on
            }
            done = doneCount;
            failed = failedCount;
            doneCount = 0;
            failedCount = 0;
            totalCount = 0;
            cancelled = false;
        }
        stopForeground(true);
        if (done > 0 || failed > 0) {
            String text = failed == 0
                    ? getString(R.string.download_finished, songs(done))
                    : getString(R.string.download_finished_failed, songs(done), failed);
            Toast.makeText(this, text, Toast.LENGTH_LONG).show();
        }
        stopSelf(lastStartId);
    }

    private String songs(int n) {
        return getResources().getQuantityString(R.plurals.song_count, n, n);
    }

    private boolean downloadOne(Track t) {
        File part = DownloadStore.partFile(t.videoId);
        String avoid = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS && !cancelled; attempt++) {
            String base = null;
            try {
                YtApi.Resolved r = YtApi.resolveAudioUrl(t, avoid);
                base = r.base;
                final Track track = t;
                Http.Progress progress = new Http.Progress() {
                    @Override
                    public boolean onProgress(long done, long total) {
                        if (cancelled) {
                            return false;
                        }
                        int percent = total > 0 ? (int) (done * 100 / total) : -1;
                        updateNotification(track, percent, false);
                        return true;
                    }
                };
                String type;
                try {
                    type = Http.download(r.url, part, progress);
                } catch (IOException e) {
                    if (r.altUrl == null || cancelled) {
                        throw e;
                    }
                    L.i("Retrying the download with the unmodified stream URL");
                    type = Http.download(r.altUrl, part, progress);
                }
                if (part.length() < MIN_SIZE) {
                    throw new IOException("downloaded file is too small (" + part.length() + " bytes)");
                }
                File dest = DownloadStore.newFile(t, DownloadStore.extensionFor(type), part.getParentFile());
                if (!part.renameTo(dest)) {
                    throw new IOException("could not move the finished download into place");
                }
                DownloadStore.add(t, dest);
                L.i("Downloaded " + t.videoId + " (" + dest.length() + " bytes)");
                return true;
            } catch (IOException e) {
                L.w("Download of " + t.videoId + " failed (attempt " + (attempt + 1) + ")", e);
                part.delete();
                if (base != null) {
                    avoid = base;
                }
            }
        }
        part.delete();
        return false;
    }

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iview-download");
            wakeLock.acquire();
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock("iview-download");
                wifiLock.acquire();
            }
        } catch (RuntimeException e) {
            L.w("Could not take the download wake locks", e);
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (RuntimeException e) {
            L.w("Could not release the download wake locks", e);
        }
        wakeLock = null;
        wifiLock = null;
    }

    // ------------------------------------------------------------ notification

    /** At most once a second (and always for a new song), the system gets slow otherwise. */
    private void updateNotification(Track t, int percent, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastNotify < 1000) {
            return;
        }
        lastNotify = now;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(t.title, percent, null));
        }
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String title, int percent, String textOrNull) {
        String text = textOrNull;
        if (text == null) {
            synchronized (QUEUE) {
                text = getString(R.string.download_progress, doneCount + failedCount + 1, totalCount);
            }
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                MainActivity.externalIntent(this, MainActivity.ACTION_OPEN_PLAYLISTS), 0);
        if (Build.VERSION.SDK_INT >= 14) {
            return Api14.build(this, title, text, percent, open);
        }
        Notification n = new Notification(android.R.drawable.stat_sys_download, title,
                System.currentTimeMillis());
        try {
            java.lang.reflect.Method m = n.getClass().getMethod("setLatestEventInfo", Context.class,
                    CharSequence.class, CharSequence.class, PendingIntent.class);
            m.invoke(n, this, title, text + (percent >= 0 ? " (" + percent + "%)" : ""), open);
        } catch (Exception e) {
            L.w("setLatestEventInfo not available", e);
        }
        n.flags |= Notification.FLAG_ONGOING_EVENT;
        return n;
    }

    private static final class Api14 {
        @SuppressWarnings("deprecation")
        static Notification build(Context context, String title, String text, int percent, PendingIntent open) {
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? Api26.builder(context) : new Notification.Builder(context);
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(open)
                    .setOngoing(true)
                    .setProgress(100, Math.max(percent, 0), percent < 0);
            if (Build.VERSION.SDK_INT >= 16) {
                Intent cancel = new Intent(context, DownloadService.class).setAction(ACTION_CANCEL);
                b.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        context.getString(R.string.download_cancel),
                        PendingIntent.getService(context, 1, cancel, 0));
                return b.build();
            }
            return b.getNotification();
        }
    }

    /** Own class so older Android versions never load the API 26 types. */
    private static final class Api26 {
        static Notification.Builder builder(Context context) {
            NotificationManager nm =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW));
            }
            return new Notification.Builder(context, CHANNEL_ID);
        }
    }
}
