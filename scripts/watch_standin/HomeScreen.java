package io.github.yyan115.opentune.standin;

import android.app.Activity;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.res.Resources;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Stands in for a home screen that shows the widget of the player. Android builds the widget here from what the player sent, as a launcher does, and a
 * tap on it starts the player from outside the app. The shell gives the stand-in the right to show widgets with "appwidget grantbind".
 */
public class HomeScreen extends Activity {
    private static final String WIDGET = "io.github.yyan115.opentune.playback.NowPlayingWidget";
    private static View shown;
    private AppWidgetHost host;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        AppWidgetManager widgets = AppWidgetManager.getInstance(this);
        host = new AppWidgetHost(getApplicationContext(), 1);
        int widget = host.allocateAppWidgetId();
        if (!widgets.bindAppWidgetIdIfAllowed(widget, new ComponentName(getIntent().getStringExtra("app"), WIDGET))) return;
        AppWidgetHostView view = host.createView(getApplicationContext(), widget, widgets.getAppWidgetInfo(widget));
        float density = getResources().getDisplayMetrics().density;
        FrameLayout screen = new FrameLayout(this);
        screen.addView(view, new FrameLayout.LayoutParams((int) (300 * density), (int) (100 * density), Gravity.CENTER));
        setContentView(screen);
        shown = view;
    }

    @Override
    protected void onStart() {
        super.onStart();
        host.startListening();
    }

    @Override
    protected void onStop() {
        super.onStop();
        host.stopListening();
    }

    /** The middle of the play button of the widget on the screen, as "x y", or "none" while a tap would not reach it. */
    static String playButton() {
        View button = shown == null ? null : named(shown, "widget_play");
        if (button == null || button.getWidth() == 0 || !button.hasWindowFocus()) return "none";
        int[] corner = new int[2];
        button.getLocationOnScreen(corner);
        return (corner[0] + button.getWidth() / 2) + " " + (corner[1] + button.getHeight() / 2);
    }

    private static View named(View view, String name) {
        try {
            if (view.getId() != View.NO_ID && name.equals(view.getResources().getResourceEntryName(view.getId()))) return view;
        } catch (Resources.NotFoundException ignored) {
            // A view of the host has a number without a name.
        }
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int index = 0; index < group.getChildCount(); index++) {
            View found = named(group.getChildAt(index), name);
            if (found != null) return found;
        }
        return null;
    }
}
