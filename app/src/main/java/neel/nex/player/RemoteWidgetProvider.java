package neel.nex.player;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.widget.RemoteViews;

/** AJ: NexRemote home-screen widget. No buttons: the whole
 *  soft-rounded widget is one tap target that redirects to
 *  the existing Remote pad for its selected saved TV. Works
 *  on Android <=11 and 12+ through plain RemoteViews. Only
 *  the TV host's SHA-256 tag is stored per widget, never IP. */
public abstract class RemoteWidgetProvider extends AppWidgetProvider {
    static final String EXTRA_WIDGET_ID = "nexremote_widget_id";
    static final String EXTRA_OPEN = "nexremote_widget_open";
    private static final String PREFS = "nexremote_widgets";
    private static final String KEY_PREFIX = "tv_tag_";

    static void saveSelection(Context ctx, int id,
                              RemoteStoreChunk.Tv tv) {
        prefs(ctx).edit().putString(KEY_PREFIX + id,
                RemoteIdentityChunk.hostTag(tv.host)).apply();
    }
    static String selectionTag(Context ctx, int id) {
        return prefs(ctx).getString(KEY_PREFIX + id, "");
    }
    static RemoteStoreChunk.Tv selectedTv(Context ctx, int id) {
        String tag = selectionTag(ctx, id);
        if (tag.isEmpty()) return null;
        for (RemoteStoreChunk.Tv tv : RemoteStoreChunk.list(ctx)) {
            if (tag.equals(RemoteIdentityChunk.hostTag(tv.host))) return tv;
        }
        return null;
    }
    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(
                PREFS, Context.MODE_PRIVATE);
    }
    /** AU: 0-7 = the eight frosted showcase designs. */
    abstract int style();
    static final Class<?>[] PROVIDERS = {
            RemoteWidgetWarmProvider.class,
            RemoteWidgetWarmDotsProvider.class,
            RemoteWidgetWarmBlobProvider.class,
            RemoteWidgetCoralProvider.class, RemoteWidgetSageProvider.class,
            RemoteWidgetOceanProvider.class,
            RemoteWidgetLavenderProvider.class,
            RemoteWidgetCharcoalProvider.class};
    private static final int[] STYLE_LAYOUTS = {
            R.layout.widget_nexremote_warm_arcs_compact,
            R.layout.widget_nexremote_warm_dots_compact,
            R.layout.widget_nexremote_warm_blob_compact,
            R.layout.widget_nexremote_coral_compact,
            R.layout.widget_nexremote_sage_compact,
            R.layout.widget_nexremote_ocean_compact,
            R.layout.widget_nexremote_lavender_compact,
            R.layout.widget_nexremote_charcoal_compact};
    static int styleOf(AppWidgetManager mgr, int id) {
        try {
            android.appwidget.AppWidgetProviderInfo info =
                    mgr.getAppWidgetInfo(id);
            if (info == null || info.provider == null) return 0;
            for (int i = 0; i < PROVIDERS.length; i++) {
                if (PROVIDERS[i].getName().equals(
                        info.provider.getClassName())) return i;
            }
        } catch (Exception ignored) {}
        return 0;
    }
    static void updateOne(Context ctx, AppWidgetManager mgr, int id) {
        int style = styleOf(mgr, id);
        Bundle opt = mgr.getAppWidgetOptions(id);
        // AS: options carry both orientations: portrait size is
        // minWidth x maxHeight, landscape is maxWidth x minHeight.
        // The old minWidth x minHeight pair matched neither, so
        // the background bitmap aspect was wrong and the launcher
        // cropped the top-right pattern / flattened the wave.
        boolean landscape = ctx.getResources().getConfiguration()
                .orientation == Configuration.ORIENTATION_LANDSCAPE;
        int w = opt != null ? opt.getInt(landscape
                ? AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH
                : AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180) : 180;
        int h = opt != null ? opt.getInt(landscape
                ? AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
                : AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110) : 110;
        if (w <= 0) w = 180;
        if (h <= 0) h = 110;
        // AU: fixed size, one compact layout per design.
        RemoteViews views = new RemoteViews(ctx.getPackageName(),
                STYLE_LAYOUTS[Math.max(0, Math.min(style,
                        STYLE_LAYOUTS.length - 1))]);
        // AR: exact-size background bitmap for this placed size.
        views.setImageViewBitmap(R.id.widgetNexRemoteBg,
                RemoteWidgetBgChunk.render(ctx, style, w, h));
        RemoteStoreChunk.Tv tv = selectedTv(ctx, id);
        views.setTextViewText(R.id.widgetNexRemoteTv, tv != null ? tv.label()
                : ctx.getString(R.string.widget_nexremote_choose_tv));
        Intent open = new Intent(ctx, RemoteWidgetConfigActivity.class);
        open.putExtra(EXTRA_WIDGET_ID, id);
        open.putExtra(EXTRA_OPEN, true);
        open.setData(Uri.parse("nexremote://widget/" + id));
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widgetNexRemoteRoot, pi);
        mgr.updateAppWidget(id, views);
    }
    static void updateAll(Context ctx) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            for (Class<?> cls : PROVIDERS) {
                int[] ids = mgr.getAppWidgetIds(
                        new ComponentName(ctx, cls));
                for (int id : ids) updateOne(ctx, mgr, id);
            }
        } catch (Exception ignored) {}
    }
    @Override public void onUpdate(Context ctx,
            AppWidgetManager mgr, int[] ids) {
        for (int id : ids) updateOne(ctx, mgr, id);
    }
    @Override public void onAppWidgetOptionsChanged(Context ctx,
            AppWidgetManager mgr, int id, Bundle newOptions) {
        // AK: existing widgets resize live; re-render scaled.
        updateOne(ctx, mgr, id);
    }
    @Override public void onDeleted(Context ctx, int[] ids) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        for (int id : ids) e.remove(KEY_PREFIX + id);
        e.apply();
    }
}
