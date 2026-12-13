package de.fox.dealz;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

@CapacitorPlugin(
    name = "FoxDealz",
    permissions = { @Permission(strings = { Manifest.permission.POST_NOTIFICATIONS }, alias = "notifications") }
)
public class DealzPlugin extends Plugin {

    private String pendingShare = null;

    @Override
    public void load() {
        Checker.channels(getContext());
        Checker.appVisible = true;
        Checker.onChange = () -> {
            notifyListeners("changed", new JSObject());
        };
        try {
            pendingShare = sharedText(getActivity().getIntent());
        } catch (Exception ignored) {
        }
        MonitorService.apply(getContext());
    }

    @Override
    protected void handleOnResume() {
        Checker.appVisible = true;
        notifyListeners("changed", new JSObject());
    }

    @Override
    protected void handleOnPause() {
        Checker.appVisible = false;
    }

    @Override
    protected void handleOnNewIntent(Intent intent) {
        String t = sharedText(intent);
        if (t != null) {
            JSObject o = new JSObject();
            o.put("text", t);
            notifyListeners("shared", o);
        }
    }

    static String sharedText(Intent i) {
        if (i == null) return null;
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            String t = i.getStringExtra(Intent.EXTRA_TEXT);
            if (t == null) t = i.getStringExtra(Intent.EXTRA_SUBJECT);
            return t;
        }
        if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) return i.getData().toString();
        return null;
    }

    private void resolveJson(PluginCall call, JSONObject o) {
        try {
            call.resolve(JSObject.fromJSONObject(o));
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    @PluginMethod
    public void getShared(PluginCall call) {
        JSObject o = new JSObject();
        o.put("text", pendingShare);
        pendingShare = null;
        call.resolve(o);
    }

    @PluginMethod
    public void getState(PluginCall call) {
        resolveJson(call, Checker.state(getContext()));
    }

    static final String[] MEASURED = { "price", "currency", "avail", "lastCheck", "lastOk", "error", "hist", "how", "fails", "lastAlert" };

    /** Speichert die Produktliste aus der App; Messwerte (Preisverlauf usw.) bleiben aus dem Speicher erhalten. */
    @PluginMethod
    public void saveProducts(PluginCall call) {
        try {
            JSONArray in = call.getArray("list");
            synchronized (Checker.LOCK_SAVE) {
                JSONArray old = Checker.arr(getContext(), "products");
                JSONArray out = new JSONArray();
                for (int i = 0; i < in.length(); i++) {
                    JSONObject p = in.getJSONObject(i);
                    if (!p.optBoolean("fresh", false)) {
                        for (int j = 0; j < old.length(); j++) {
                            JSONObject o = old.optJSONObject(j);
                            if (o != null && o.optString("id").equals(p.optString("id"))) {
                                for (String k : MEASURED) if (o.has(k)) p.put(k, o.get(k));
                                break;
                            }
                        }
                    }
                    p.remove("fresh");
                    out.put(p);
                }
                Checker.put(getContext(), "products", out);
            }
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    @PluginMethod
    public void saveFeeds(PluginCall call) {
        try {
            JSONArray in = call.getArray("list");
            JSONArray old = Checker.feeds(getContext());
            for (int i = 0; i < in.length(); i++) {
                JSONObject f = in.getJSONObject(i);
                for (int j = 0; j < old.length(); j++) {
                    JSONObject o = old.optJSONObject(j);
                    if (o != null && o.optString("id").equals(f.optString("id")) && o.optString("url").equals(f.optString("url"))) {
                        for (String k : new String[] { "lastCheck", "error", "count" }) if (o.has(k)) f.put(k, o.get(k));
                    }
                }
            }
            Checker.put(getContext(), "feeds", in);
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    @PluginMethod
    public void saveKeywords(PluginCall call) {
        try {
            Checker.put(getContext(), "keywords", call.getArray("list"));
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    @PluginMethod
    public void setSettings(PluginCall call) {
        JSObject s = call.getObject("settings");
        if (s == null) {
            call.reject("settings fehlt");
            return;
        }
        Checker.put(getContext(), "settings", s);
        MonitorService.apply(getContext());
        call.resolve();
    }

    @PluginMethod
    public void clearHits(PluginCall call) {
        Checker.put(getContext(), "hits", new JSONArray());
        call.resolve();
    }

    @PluginMethod
    public void checkNow(PluginCall call) {
        String id = call.getString("id");
        new Thread(() -> {
            Checker.run(getContext(), true, id);
            resolveJson(call, Checker.state(getContext()));
        }).start();
    }

    /** Neue Adresse vorab prüfen: Name, Bild, Preis, Lager. */
    @PluginMethod
    public void preview(PluginCall call) {
        String url = call.getString("url");
        String mode = call.getString("mode", "auto");
        if (url == null) {
            call.reject("url fehlt");
            return;
        }
        new Thread(() -> {
            ShopParser.Info info = Checker.fetchInfo(getContext(), url, mode, true);
            JSONObject o = info.toJson();
            try {
                o.put("ok", !info.how.startsWith("fehler:"));
                o.put("shop", ShopParser.host(url));
                o.put("cart", Checker.cartUrl(url));
            } catch (Exception ignored) {
            }
            resolveJson(call, o);
        }).start();
    }

    @PluginMethod
    public void openUrl(PluginCall call) {
        boolean ok = Checker.openLink(getContext(), call.getString("url", ""), Boolean.TRUE.equals(call.getBoolean("cart", false)));
        JSObject r = new JSObject();
        r.put("ok", ok);
        call.resolve(r);
    }

    /** Shop im App-Browser öffnen: Cookie-Banner wegklicken, Captcha lösen oder anmelden. Die Cookies nutzt danach auch die Überwachung. */
    @PluginMethod
    public void openInApp(PluginCall call) {
        Intent i = new Intent(getContext(), ShopBrowserActivity.class);
        i.putExtra("url", call.getString("url", "https://www.amazon.de"));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i);
        call.resolve();
    }

    @PluginMethod
    public void browsers(PluginCall call) {
        String[][] list = { { "com.android.chrome", "Chrome" }, { "com.kiwibrowser.browser", "Kiwi" }, { "com.sec.android.app.sbrowser", "Samsung Internet" },
            { "org.mozilla.firefox", "Firefox" }, { "com.brave.browser", "Brave" }, { "com.microsoft.emmx", "Edge" }, { "com.opera.browser", "Opera" } };
        JSONArray out = new JSONArray();
        PackageManager pm = getContext().getPackageManager();
        for (String[] b : list) {
            Intent t = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).setPackage(b[0]);
            if (t.resolveActivity(pm) != null) {
                try {
                    out.put(new JSONObject().put("pkg", b[0]).put("name", b[1]));
                } catch (Exception ignored) {
                }
            }
        }
        boolean amazon = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.amazon.de")).setPackage(Checker.AMAZON_APP).resolveActivity(pm) != null;
        JSObject r = new JSObject();
        r.put("list", out);
        r.put("amazonApp", amazon);
        call.resolve(r);
    }

    @PluginMethod
    public void testNotification(PluginCall call) {
        boolean ok = Checker.notifyHit(getContext(), "🦊 Fox Dealz", "Benachrichtigungen funktionieren!", "https://www.mydealz.de", false, Checker.settings(getContext()));
        JSObject r = new JSObject();
        r.put("shown", ok);
        call.resolve(r);
    }

    @PluginMethod
    public void testDiscord(PluginCall call) {
        String hook = call.getString("hook", "");
        new Thread(() -> {
            JSObject r = new JSObject();
            r.put("result", Checker.discordNow(hook, "🦊 Fox Dealz: Test – Discord ist verbunden!"));
            call.resolve(r);
        }).start();
    }

    @PluginMethod
    public void status(PluginCall call) {
        JSObject r = new JSObject();
        r.put("notifications", Checker.notificationsAllowed(getContext()));
        boolean battery = true;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) getContext().getSystemService(android.content.Context.POWER_SERVICE);
                battery = pm.isIgnoringBatteryOptimizations(getContext().getPackageName());
            }
        } catch (Exception ignored) {
        }
        r.put("battery", battery);
        r.put("service", MonitorService.isOn);
        call.resolve(r);
    }

    @PluginMethod
    public void askNotifications(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notifications") != PermissionState.GRANTED) {
            requestPermissionForAlias("notifications", call, "notificationsCallback");
        } else {
            if (!Checker.notificationsAllowed(getContext())) openNotificationSettings();
            status(call);
        }
    }

    @PermissionCallback
    private void notificationsCallback(PluginCall call) {
        if (!Checker.notificationsAllowed(getContext())) openNotificationSettings();
        status(call);
    }

    private void openNotificationSettings() {
        try {
            Intent i = new Intent("android.settings.APP_NOTIFICATION_SETTINGS");
            i.putExtra("android.provider.extra.APP_PACKAGE", getContext().getPackageName());
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Exception ignored) {
        }
    }

    /** Akku-Optimierung ausschalten, damit Android die Überwachung nicht schlafen legt. */
    @PluginMethod
    public void askBattery(PluginCall call) {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getContext().getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (Exception ignored) {
            }
        }
        call.resolve();
    }

    @PluginMethod
    public void shareText(PluginCall call) {
        Intent s = new Intent(Intent.ACTION_SEND);
        s.setType("text/plain");
        s.putExtra(Intent.EXTRA_TEXT, call.getString("text", ""));
        s.putExtra(Intent.EXTRA_SUBJECT, call.getString("title", "Fox Dealz"));
        Intent ch = Intent.createChooser(s, call.getString("title", "Teilen"));
        ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(ch);
        call.resolve();
    }

    /** Lädt die neue APK herunter und öffnet den Android-Installationsdialog. */
    @PluginMethod
    public void installUpdate(PluginCall call) {
        String url = call.getString("url");
        if (url == null) {
            call.reject("url fehlt");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getContext().getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getContext().getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (Exception ignored) {
            }
            JSObject r = new JSObject();
            r.put("needsPermission", true);
            call.resolve(r);
            return;
        }
        new Thread(() -> {
            HttpURLConnection con = null;
            try {
                File dir = new File(getContext().getCacheDir(), "updates");
                dir.mkdirs();
                File apk = new File(dir, "Fox-Dealz.apk");
                String next = url;
                for (int hop = 0; hop < 6; hop++) {
                    con = (HttpURLConnection) new URL(next).openConnection();
                    con.setInstanceFollowRedirects(false);
                    con.setConnectTimeout(20000);
                    con.setReadTimeout(60000);
                    int code = con.getResponseCode();
                    if (code >= 300 && code < 400 && con.getHeaderField("Location") != null) {
                        next = new URL(new URL(next), con.getHeaderField("Location")).toString();
                        con.disconnect();
                        continue;
                    }
                    if (code != 200) throw new Exception("HTTP " + code);
                    break;
                }
                try (InputStream in = con.getInputStream(); FileOutputStream out = new FileOutputStream(apk)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                }
                Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", apk);
                Intent install = new Intent(Intent.ACTION_VIEW);
                install.setDataAndType(uri, "application/vnd.android.package-archive");
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(install);
                JSObject r = new JSObject();
                r.put("started", true);
                call.resolve(r);
            } catch (Exception e) {
                call.reject("Update fehlgeschlagen: " + e.getMessage());
            } finally {
                if (con != null) con.disconnect();
            }
        }).start();
    }
}
