package com.ntvdm.iview;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** Gingerbread-style widget, sharing the existing playback renderer. */
public class PlayerWidgetGb extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        manager.updateAppWidget(appWidgetIds, PlayerWidget.build(context, false, true));
    }
}
