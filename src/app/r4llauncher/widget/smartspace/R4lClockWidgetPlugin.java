package app.r4llauncher.widget.smartspace;

import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.content.Intent;
import android.view.LayoutInflater;
import android.view.View;

import app.r4llauncher.settings.SettingsClockFragment;

import com.android.launcher3.R;
import com.android.launcher3.settings.SettingsActivity;
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo;
import com.android.systemui.plugins.CustomWidgetPlugin;

/**
 * CustomWidgetPlugin that provides the r4l.launcher clock + date widget
 * for the first screen of the home.
 */
public class R4lClockWidgetPlugin implements CustomWidgetPlugin {

    private final Context mContext;

    public R4lClockWidgetPlugin(Context context) {
        mContext = context;
    }

    @Override
    public void onViewCreated(AppWidgetHostView parent) {
        parent.removeAllViews();
        View clockView = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.r4l_clock_widget, parent, false);
        parent.addView(clockView);
    }

    @Override
    public boolean useLivePreview() {
        return true;
    }

    @Override
    public View createPreviewView(Context context) {
        View view = LayoutInflater.from(context)
                .inflate(R.layout.r4l_clock_widget, null, false);
        if (view instanceof R4lClockView r4lClock) r4lClock.refreshClockFormat();
        return view;
    }

    @Override
    public void updateWidgetInfo(AppWidgetProviderInfo info, Context context) {
        info.label = context.getString(R.string.smartspace_mode_clock);
        if (info instanceof LauncherAppWidgetProviderInfo wpi) {
            wpi.forceResizableX = true;
            wpi.forceResizableY = true;
            // 99 is just unrealistically wide enough in order to always pick the workspace width
            wpi.spanX = 99;
            wpi.spanY = 1;
            wpi.minSpanX = 3;
            wpi.minSpanY = 1;
        }
        info.minResizeWidth = 250;
        info.minResizeHeight = 48;
        info.minWidth = 250;
        info.minHeight = 48;
        info.resizeMode = AppWidgetProviderInfo.RESIZE_HORIZONTAL | AppWidgetProviderInfo.RESIZE_VERTICAL;
        info.icon = R.drawable.ic_pref_smartspace_clock;
    }

    @Override
    public Intent getConfigureIntent(Context context) {
        return new Intent(context, SettingsActivity.class)
                .putExtra(SettingsActivity.EXTRA_FRAGMENT, SettingsClockFragment.class.getName());
    }
}
