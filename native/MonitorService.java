package de.fox.dealz;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

import org.json.JSONArray;

/** Dauerüberwachung: läuft als Vordergrund-Dienst mit kleiner Dauer-Meldung, prüft alle 30 Sekunden, was fällig ist. */
public class MonitorService extends Service {

    static final String CH = "dienst";
    static final int ID = 4711;
    static final long TICK = 30_000L;
    public static volatile boolean isOn = false;

    private HandlerThread thread;
    private Handler handler;

    public static void start(Context c) {
        Intent i = new Intent(c, MonitorService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    public static void stop(Context c) {
        try {
            c.stopService(new Intent(c, MonitorService.class));
        } catch (Exception ignored) {
        }
    }

    /** Startet/stoppt Dienst und WorkManager passend zur Einstellung. */
    public static void apply(Context c) {
        String bg = Checker.settings(c).optString("bg", "work");
        if ("service".equals(bg)) start(c);
        else stop(c);
        CheckWorker.schedule(c, "work".equals(bg) || "service".equals(bg));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Checker.channels(this);
        thread = new HandlerThread("fox-dealz-monitor");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    Notification build() {
        int n = Checker.arr(this, "products").length();
        int k = Checker.arr(this, "keywords").length();
        Intent app = getPackageManager().getLaunchIntentForPackage(getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return new NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("🦊 Fox Dealz überwacht")
            .setContentText(n + " Produkte · " + k + " Suchbegriffe")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(app != null ? PendingIntent.getActivity(this, 1, app, flags) : null)
            .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID, build());
        } catch (Exception e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!isOn) {
            isOn = true;
            handler.post(tick);
        }
        Checker.changed();
        return START_STICKY;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!isOn) return;
            try {
                Checker.run(MonitorService.this, false, null);
                android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
                nm.notify(ID, build());
            } catch (Exception ignored) {
            }
            if (isOn) handler.postDelayed(this, Checker.anyDrop(MonitorService.this) ? 8_000L : TICK);
        }
    };

    @Override
    public void onDestroy() {
        isOn = false;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        Checker.changed();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
