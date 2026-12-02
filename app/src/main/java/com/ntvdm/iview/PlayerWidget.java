package com.ntvdm.iview;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.app.PendingIntent;
import android.graphics.Bitmap;
import android.widget.RemoteViews;

import java.util.List;

/**
 * Home screen widget: cover, title, artist and prev / play-pause / next. It shows what is playing,
 * or - when nothing is - the last played song, and its play button then starts it again.
 * The service calls {@link #refresh(Context)} whenever the playback state changes.
 */
public class PlayerWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        manager.updateAppWidget(appWidgetIds, build(context, false));
    }

    /** Redraws every placed widget; does nothing (and builds nothing) when there are none. */
    static void refresh(Context context) {
        update(context, PlayerWidget.class, false);
        update(context, PlayerWidgetHc.class, true);
        update(context, PlayerWidgetGb.class, false);
    }

    private static void update(Context context, Class<?> provider, boolean hc) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, provider));
            if (ids != null && ids.length > 0) {
                manager.updateAppWidget(ids, build(context, hc, provider == PlayerWidgetGb.class));
            }
        } catch (RuntimeException e) {
            L.w("Widget update failed", e);
        }
    }

    /** hc: the Honeycomb style widget (no playlists button), else the regular one; dark or light as set. */
    static RemoteViews build(Context context, boolean hc) {
        return build(context, hc, false);
    }

    static RemoteViews build(Context context, boolean hc, boolean gb) {
        boolean light = !gb && Settings.widgetLight(context, hc);
        int layout = gb ? R.layout.widget_player_gb : hc ? (light ? R.layout.widget_player_hc_light : R.layout.widget_player_hc)
                : (light ? R.layout.widget_player_light : R.layout.widget_player);
        boolean withPlaylists = !hc;
        HistoryStore.init(context);
        PlaybackService service = PlaybackService.get();
        Track track = service == null ? null : service.getTrack();
        boolean active = track != null;
        boolean playing = active && service.isPlaying();
        if (!active) {
            List<Track> recent = HistoryStore.recent();
            track = recent.isEmpty() ? null : recent.get(0);
        }

        RemoteViews views = new RemoteViews(context.getPackageName(), layout);
        if (track == null) {
            views.setTextViewText(R.id.w_title, context.getString(R.string.app_name));
            views.setTextViewText(R.id.w_author, context.getString(R.string.search_hint));
            views.setImageViewResource(R.id.w_art, gb ? R.drawable.gb_album_placeholder : R.mipmap.ic_launcher);
        } else {
            views.setTextViewText(R.id.w_title, track.title);
            views.setTextViewText(R.id.w_author, track.author);
            Bitmap art = ImageLoader.getCached(track.thumbSmall);
            if (art != null && !art.isRecycled()) {
                views.setImageViewBitmap(R.id.w_art, art);
            } else {
                views.setImageViewResource(R.id.w_art, gb ? R.drawable.gb_album_placeholder : R.mipmap.ic_launcher);
                ImageLoader.prefetch(track.thumbSmall);   // there next time the widget is redrawn
            }
        }
        if (gb) {
            views.setImageViewResource(R.id.w_play, playing ? R.drawable.gb_pause : R.drawable.gb_play);
        } else if (light) {
            views.setImageViewResource(R.id.w_play, playing ? R.drawable.hc_ic_pause_dark : R.drawable.hc_ic_play_dark);
        } else if (hc) {   // the Honeycomb style widget has its own icons
            views.setImageViewResource(R.id.w_play, playing ? R.drawable.hc_ic_pause : R.drawable.hc_ic_play);
        } else {
            views.setImageViewResource(R.id.w_play, playing
                    ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
        }

        views.setOnClickPendingIntent(R.id.w_prev,
                PlaybackService.controlIntent(context, 0, PlaybackService.ACTION_PREV));
        views.setOnClickPendingIntent(R.id.w_play,
                PlaybackService.controlIntent(context, 1, PlaybackService.ACTION_TOGGLE));
        views.setOnClickPendingIntent(R.id.w_next,
                PlaybackService.controlIntent(context, 2, PlaybackService.ACTION_NEXT));

        // Where the "like" button sits in the Play Music widget: our playlists.
        if (withPlaylists) {
            Intent lists = MainActivity.externalIntent(context, MainActivity.ACTION_OPEN_PLAYLISTS);
            views.setOnClickPendingIntent(R.id.w_playlists, PendingIntent.getActivity(context, 11, lists, 0));
        }

        // Tapping the cover / text opens the player while something plays, else the app.
        Intent open = MainActivity.externalIntent(context, active ? MainActivity.ACTION_OPEN_PLAYER : null);
        PendingIntent openIntent = PendingIntent.getActivity(context, 10, open, 0);
        views.setOnClickPendingIntent(R.id.w_art, openIntent);
        views.setOnClickPendingIntent(R.id.w_info, openIntent);
        return views;
    }
}
