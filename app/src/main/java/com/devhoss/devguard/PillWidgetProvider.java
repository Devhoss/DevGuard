package com.devhoss.devguard;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.os.Bundle;

public class PillWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        Widgets.updateAll(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        // Rotating the home screen gives the widget a new cell; rebuild for that size.
        // Rotating or resizing changes only this instance: rebuild it from the new options.
        Widgets.updateWidget(context, appWidgetManager, appWidgetId, R.layout.widget_pill, newOptions);
    }
}
