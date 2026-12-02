package com.ntvdm.iview;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.widget.RemoteViews;

/**
 * The playback notification, one flavour per Android generation:
 * <ul>
 * <li>5.0+ : system media style, prev / play-pause / next visible in the collapsed view</li>
 * <li>4.0 - 4.4 : custom view with thumbnail and prev / play-pause / next / close buttons that
 *     are visible without expanding (system action buttons only show when expanded)</li>
 * <li>2.3 - 3.x : plain notification that opens the player</li>
 * </ul>
 */
final class PlayerNotification {
    static final int ID = 1337;
    private static final String CHANNEL_ID = "iview_playback";

    /**
     * Android 4.0 - 4.4: true = standard system layout (system progress bar; the buttons are only
     * in the expanded view, 4.1+), false = custom layout with the buttons in the collapsed view.
     */
    static final boolean STANDARD_4X = true;

    private PlayerNotification() {
    }

    /** @param art small thumbnail or null
     *  @param progressPermille how far the song is, 0 - 1000, or -1 for no progress bar */
    static Notification build(Context context, Track track, boolean playing, Bitmap art,
                              PendingIntent open, PendingIntent prev, PendingIntent toggle,
                              PendingIntent next, PendingIntent stop, Object sessionToken,
                              int progressPermille, long when, boolean ongoing) {
        int sdk = Build.VERSION.SDK_INT;
        if (sdk >= 21) {
            return Api21.build(context, track, playing, art, open, prev, toggle, next, stop,
                    sessionToken, progressPermille, when, ongoing);
        }
        if (sdk >= 14 && STANDARD_4X) {
            return Api14.standard(context, track, playing, art, open, prev, toggle, next, stop,
                    progressPermille, when, ongoing);
        }
        if (sdk >= 14) {
            return Api14.customView(context, track, playing, art, open, prev, toggle, next, stop,
                    progressPermille, when, ongoing);
        }
        return plain(context, track, open);
    }

    // ------------------------------------------------------------ 4.0 - 4.4

    private static final class Api14 {
        /** System layout with the system progress bar; actions appear when expanded (4.1+). */
        @SuppressWarnings("deprecation")
        private static Notification standard(Context context, Track track, boolean playing, Bitmap art,
                                             PendingIntent open, PendingIntent prev, PendingIntent toggle,
                                             PendingIntent next, PendingIntent stop,
                                             int progressPermille, long when, boolean ongoing) {
            Notification.Builder b = new Notification.Builder(context)
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle(track.title)
                    .setContentText(track.author)
                    .setContentIntent(open)
                    .setWhen(when)
                    .setOngoing(ongoing);
            if (!ongoing) {
                b.setDeleteIntent(stop);   // swiping a paused player away closes it
            }
            if (art != null && !art.isRecycled()) {
                b.setLargeIcon(art);
            }
            if (progressPermille >= 0) {
                b.setProgress(1000, progressPermille, false);
            }
            if (Build.VERSION.SDK_INT >= 16) {
                b.setPriority(Notification.PRIORITY_LOW);
                b.addAction(android.R.drawable.ic_media_previous, "Previous", prev);
                b.addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "Pause" : "Play", toggle);
                b.addAction(android.R.drawable.ic_media_next, "Next", next);   // Close: swipe it while paused
                return b.build();
            }
            return b.getNotification();
        }

        @SuppressWarnings("deprecation")
        private static Notification customView(Context context, Track track, boolean playing, Bitmap art,
                                               PendingIntent open, PendingIntent prev, PendingIntent toggle,
                                               PendingIntent next, PendingIntent stop,
                                               int progressPermille, long when, boolean ongoing) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.notification_player);
            views.setTextViewText(R.id.n_title, track.title);
            views.setTextViewText(R.id.n_author, track.author);
            if (art != null && !art.isRecycled()) {
                views.setImageViewBitmap(R.id.n_art, art);
            }
            views.setImageViewResource(R.id.n_play, playing
                    ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
            if (progressPermille >= 0) {
                views.setViewVisibility(R.id.n_progress, android.view.View.VISIBLE);
                views.setProgressBar(R.id.n_progress, 1000, progressPermille, false);
            }
            views.setOnClickPendingIntent(R.id.n_prev, prev);
            views.setOnClickPendingIntent(R.id.n_play, toggle);
            views.setOnClickPendingIntent(R.id.n_next, next);
            views.setOnClickPendingIntent(R.id.n_close, stop);

            Notification.Builder b = new Notification.Builder(context)
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContent(views)
                    .setContentIntent(open)
                    .setWhen(when)   // fixed, so every re-post of the progress is an identical update
                    .setOngoing(ongoing);
            if (!ongoing) {
                b.setDeleteIntent(stop);
            }
            if (Build.VERSION.SDK_INT >= 16) {
                b.setPriority(Notification.PRIORITY_LOW);
                return b.build();
            }
            return b.getNotification();
        }
    }

    // ------------------------------------------------------------ 2.3 - 3.x

    @SuppressWarnings("deprecation")
    private static Notification plain(Context context, Track track, PendingIntent open) {
        Notification notification = new Notification(
                android.R.drawable.ic_media_play, track.title, System.currentTimeMillis());
        try {
            java.lang.reflect.Method method = notification.getClass().getMethod(
                    "setLatestEventInfo", Context.class, CharSequence.class,
                    CharSequence.class, PendingIntent.class);
            method.invoke(notification, context, track.title, track.author, open);
        } catch (Exception e) {
            L.w("setLatestEventInfo not available", e);
        }
        notification.flags |= Notification.FLAG_ONGOING_EVENT;
        return notification;
    }

    // ----------------------------------------------------------------- 5.0+

    /** Own class so older Android versions never load the API 21+ types. */
    @SuppressWarnings("deprecation")
    private static final class Api21 {
        static Notification build(Context context, Track track, boolean playing, Bitmap art,
                                  PendingIntent open, PendingIntent prev, PendingIntent toggle,
                                  PendingIntent next, PendingIntent stop, Object sessionToken,
                                  int progressPermille, long when, boolean ongoing) {
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? Api26.builder(context) : new Notification.Builder(context);
            b.setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle(track.title)
                    .setContentText(track.author)
                    .setContentIntent(open)
                    .setOngoing(ongoing)
                    .setDeleteIntent(ongoing ? null : stop)
                    .setWhen(when)
                    .setShowWhen(false)
                    .setPriority(Notification.PRIORITY_LOW)
                    .setCategory(Notification.CATEGORY_TRANSPORT)
                    .setVisibility(Notification.VISIBILITY_PUBLIC);   // shown on the lock screen
            if (art != null && !art.isRecycled()) {
                b.setLargeIcon(art);
            }
            if (progressPermille >= 0) {
                b.setProgress(1000, progressPermille, false);
            }
            b.addAction(android.R.drawable.ic_media_previous, "Previous", prev);
            b.addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                    playing ? "Pause" : "Play", toggle);
            b.addAction(android.R.drawable.ic_media_next, "Next", next);
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close", stop);
            // The session token makes the system show the controls (and cover) on the lock screen.
            Notification.MediaStyle style = new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2);
            if (sessionToken instanceof android.media.session.MediaSession.Token) {
                style.setMediaSession((android.media.session.MediaSession.Token) sessionToken);
            }
            b.setStyle(style);
            return b.build();
        }
    }

    /** Notification channel (required from Android 8). */
    private static final class Api26 {
        static Notification.Builder builder(Context context) {
            NotificationManager nm =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW));
            }
            return new Notification.Builder(context, CHANNEL_ID);
        }
    }
}
