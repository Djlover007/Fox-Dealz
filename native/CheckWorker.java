package de.fox.dealz;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.TimeUnit;

/** Sparmodus: Android weckt die App etwa alle 15 Minuten (auch wenn sie geschlossen ist). */
public class CheckWorker extends Worker {

    static final String WORK = "fox-dealz-check";

    public CheckWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void schedule(Context c, boolean on) {
        try {
            WorkManager wm = WorkManager.getInstance(c);
            if (!on) {
                wm.cancelUniqueWork(WORK);
                return;
            }
            Constraints cons = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
            PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(CheckWorker.class, 15, TimeUnit.MINUTES).setConstraints(cons).build();
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req);
        } catch (Exception ignored) {
        }
    }

    @NonNull
    @Override
    public androidx.work.ForegroundInfo getForegroundInfo() {
        Checker.channels(getApplicationContext());
        android.app.Notification n = new androidx.core.app.NotificationCompat.Builder(getApplicationContext(), MonitorService.CH)
            .setSmallIcon(android.R.drawable.ic_popup_sync).setContentTitle("🦊 Fox Dealz prüft …").build();
        if (android.os.Build.VERSION.SDK_INT >= 34) return new androidx.work.ForegroundInfo(4712, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        return new androidx.work.ForegroundInfo(4712, n);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        if (getInputData().getBoolean("force", false)) {
            try {
                Checker.run(c, true, null);
            } catch (Exception ignored) {
            }
            return Result.success();
        }
        String bg = Checker.settings(c).optString("bg", "work");
        if ("off".equals(bg)) return Result.success();
        // Läuft der Dauer-Dienst, nur nachsehen, ob er noch lebt
        if ("service".equals(bg)) {
            if (!MonitorService.isOn) MonitorService.start(c);
            return Result.success();
        }
        try {
            Checker.run(c, false, null);
        } catch (Exception ignored) {
        }
        return Result.success();
    }
}
