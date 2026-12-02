package com.ntvdm.iview;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** The alternative widget (Honeycomb music widget look). All the work is done in {@link PlayerWidget}. */
public class PlayerWidgetHc extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        manager.updateAppWidget(appWidgetIds, PlayerWidget.build(context, true));
    }
}
