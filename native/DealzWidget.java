package de.fox.dealz;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.RemoteViews;

import androidx.work.Data;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.WorkManager;

import org.json.JSONArray;
import org.json.JSONObject;

/** Startbildschirm-Widget: letzte Treffer und „Jetzt prüfen“. */
public class DealzWidget extends AppWidgetProvider {

    static final String ACTION_CHECK = "de.fox.dealz.WIDGET_CHECK";

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        updateAll(c);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        if (ACTION_CHECK.equals(i.getAction())) {
            Checker.status = "Prüft …";
            Checker.running = true;
            updateAll(c);
            Checker.running = false;
            try {
                OneTimeWorkRequest.Builder b = new OneTimeWorkRequest.Builder(CheckWorker.class).setInputData(new Data.Builder().putBoolean("force", true).build());
                if (Build.VERSION.SDK_INT >= 31) b.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST);
                WorkManager.getInstance(c).enqueue(b.build());
            } catch (Exception ignored) {
            }
        }
    }

    static String ago(long t) {
        if (t <= 0) return "noch nie";
        long m = (System.currentTimeMillis() - t) / 60000;
        if (m < 1) return "gerade eben";
        if (m < 60) return "vor " + m + " Min.";
        if (m < 1440) return "vor " + (m / 60) + " Std.";
        return "vor " + (m / 1440) + " Tg.";
    }

    public static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, DealzWidget.class));
        if (ids == null || ids.length == 0) return;
        String pkg = c.getPackageName();
        int layout = c.getResources().getIdentifier("widget_dealz", "layout", pkg);
        if (layout == 0) return;
        RemoteViews v = new RemoteViews(pkg, layout);
        JSONArray products = Checker.arr(c, "products");
        int in = 0;
        for (int i = 0; i < products.length(); i++) {
            String a = products.optJSONObject(i) == null ? "" : products.optJSONObject(i).optString("avail");
            if ("in".equals(a) || "pre".equals(a)) in++;
        }
        long last = Checker.prefs(c).getLong("lastRun", 0);
        v.setTextViewText(id(c, "w_status"), Checker.running ? "⏳ prüft …" : products.length() + " Produkte · " + in + " lieferbar · " + ago(last));
        JSONArray hits = Checker.arr(c, "hits");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(3, hits.length()); i++) {
            JSONObject h = hits.optJSONObject(i);
            if (h == null) continue;
            if (sb.length() > 0) sb.append("\n");
            String n = h.optString("name");
            if (n.length() > 38) n = n.substring(0, 38) + "…";
            double p = h.optDouble("price", -1);
            sb.append("• ").append(n).append(p > 0 ? "  " + Checker.money(p) : "").append("  ").append(ago(h.optLong("t")));
        }
        v.setTextViewText(id(c, "w_hits"), sb.length() == 0 ? "Noch keine Treffer" : sb.toString());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent app = c.getPackageManager().getLaunchIntentForPackage(pkg);
        if (app != null) v.setOnClickPendingIntent(id(c, "w_root"), PendingIntent.getActivity(c, 7001, app, flags));
        Intent chk = new Intent(c, DealzWidget.class).setAction(ACTION_CHECK);
        v.setOnClickPendingIntent(id(c, "w_check"), PendingIntent.getBroadcast(c, 7002, chk, flags));
        m.updateAppWidget(ids, v);
    }

    static int id(Context c, String name) {
        return c.getResources().getIdentifier(name, "id", c.getPackageName());
    }
}
