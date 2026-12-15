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

    static final String[] MEASURED = Checker.MEASURED;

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

    /** PlayStation-Übersichtsseite lesen und alle Produkte zurückgeben. */
    @PluginMethod
    public void scanCatalog(PluginCall call) {
        String url = call.getString("url");
        if (url == null) {
            call.reject("url fehlt");
            return;
        }
        new Thread(() -> resolveJson(call, PsCatalog.scan(getContext(), url))).start();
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
        r.put("fullScreen", fullScreenOk(getContext()));
        r.put("rechnung", getContext().getPackageManager().getLaunchIntentForPackage(RECHNUNG_PKG) != null);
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
                    con.setRequestProperty("User-Agent", "FoxDealz-Update");
                    int code = con.getResponseCode();
                    if (code >= 300 && code < 400 && con.getHeaderField("Location") != null) {
                        next = new URL(new URL(next), con.getHeaderField("Location")).toString();
                        con.disconnect();
                        continue;
                    }
                    if (code != 200) throw new Exception("HTTP " + code);
                    break;
                }
                if (apk.exists()) apk.delete();
                try (InputStream in = con.getInputStream(); FileOutputStream out = new FileOutputStream(apk)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                }
                if (apk.length() < 1_000_000) throw new Exception("Download unvollständig (" + apk.length() / 1024 + " KB)");
                Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", apk);
                Intent install = new Intent(Intent.ACTION_VIEW);
                install.setDataAndType(uri, "application/vnd.android.package-archive");
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                android.app.Activity act = getActivity();
                if (act != null) act.runOnUiThread(() -> {
                    try {
                        act.startActivity(install);
                    } catch (Exception ex) {
                        getContext().startActivity(install);
                    }
                });
                else getContext().startActivity(install);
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

    // ---------------- Neu: Fehlersuche, Drucken, Fox Rechnung, Alarm ----------------

    /** Lädt die Seite frisch und teilt sie als HTML-Datei (zum Schicken an Claude). */
    @PluginMethod
    public void debugPage(PluginCall call) {
        String url = call.getString("url", "");
        String mode = call.getString("mode", "auto");
        String note = call.getString("note", "");
        new Thread(() -> {
            try {
                boolean amazon = ShopParser.host(url).contains("amazon.");
                Fetcher.Page pg = "browser".equals(mode) ? Fetcher.browser(getContext(), url, 5000, 35000) : Fetcher.http(url, amazon);
                ShopParser.Info info = ShopParser.parse(pg.body, url);
                if (!info.useful() && !pg.browser) {
                    Fetcher.Page b = Fetcher.browser(getContext(), url, 5000, 35000);
                    if (b.body.length() > 500) {
                        pg = b;
                        info = ShopParser.parse(b.body, url);
                    }
                }
                File dir = new File(getContext().getCacheDir(), "debug");
                dir.mkdirs();
                String host = ShopParser.host(url).replaceAll("[^a-z0-9.-]", "");
                File f = new File(dir, "FoxDealz-" + (host.isEmpty() ? "seite" : host) + ".html");
                String head = "<!-- Fox Dealz Fehlersuche\nURL: " + url + "\nEndadresse: " + pg.url + "\nHTTP: " + pg.code + (pg.browser ? " (Browser)" : "") + "\nFehler: " + pg.error
                    + "\nErkannt: " + info.toJson().toString().replace("--", "- -") + "\nNotiz: " + note.replace("--", "- -") + "\n-->\n";
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write((head + pg.body).getBytes("UTF-8"));
                }
                Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", f);
                Intent sh = new Intent(Intent.ACTION_SEND);
                sh.setType("text/html");
                sh.putExtra(Intent.EXTRA_STREAM, uri);
                sh.putExtra(Intent.EXTRA_TEXT, "Fox Dealz erkennt diese Seite nicht richtig: " + url + (note.isEmpty() ? "" : "\n" + note));
                sh.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                Intent ch = Intent.createChooser(sh, "Seite an Claude schicken");
                ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                getContext().startActivity(ch);
                JSObject r = new JSObject();
                r.put("size", f.length());
                r.put("info", JSObject.fromJSONObject(info.toJson()));
                call.resolve(r);
            } catch (Exception e) {
                call.reject("Fehler: " + e.getMessage());
            }
        }).start();
    }

    private android.webkit.WebView printView;

    /** HTML als PDF speichern/drucken (Android-Druckdialog → „Als PDF speichern“). */
    @PluginMethod
    public void printHtml(PluginCall call) {
        String html = call.getString("html", "");
        String name = call.getString("name", "Fox Dealz Bericht");
        getActivity().runOnUiThread(() -> {
            try {
                android.webkit.WebView wv = new android.webkit.WebView(getActivity());
                printView = wv;
                wv.setWebViewClient(new android.webkit.WebViewClient() {
                    @Override
                    public void onPageFinished(android.webkit.WebView view, String u) {
                        android.print.PrintManager pm = (android.print.PrintManager) getActivity().getSystemService(android.content.Context.PRINT_SERVICE);
                        pm.print(name, view.createPrintDocumentAdapter(name), new android.print.PrintAttributes.Builder().setMediaSize(android.print.PrintAttributes.MediaSize.ISO_A4).build());
                        call.resolve();
                    }
                });
                wv.loadDataWithBaseURL("https://fox.dealz/", html, "text/html", "UTF-8", null);
            } catch (Exception e) {
                call.reject(e.getMessage());
            }
        });
    }

    static final String RECHNUNG_PKG = "de.foxrechnung.app";

    /** Verkauf als Rechnungsentwurf an Fox Rechnung schicken. */
    @PluginMethod
    public void sendToRechnung(PluginCall call) {
        JSObject r = new JSObject();
        try {
            if (getContext().getPackageManager().getLaunchIntentForPackage(RECHNUNG_PKG) == null) {
                r.put("installed", false);
                call.resolve(r);
                return;
            }
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setClassName(RECHNUNG_PKG, RECHNUNG_PKG + ".MainActivity");
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, "FOXDEALZ:" + call.getString("json", "{}"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            r.put("installed", true);
            call.resolve(r);
        } catch (Exception e) {
            call.reject("Fox Rechnung ließ sich nicht öffnen: " + e.getMessage());
        }
    }

    @PluginMethod
    public void testAlarm(PluginCall call) {
        boolean ok = Checker.notifyAlarm(getContext(), "Test-Alarm", "So klingt der laute Alarm 🦊", "https://www.amazon.de", false);
        JSObject r = new JSObject();
        r.put("shown", ok);
        call.resolve(r);
    }

    @PluginMethod
    public void askFullScreen(PluginCall call) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                Intent i = new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", Uri.parse("package:" + getContext().getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            }
        } catch (Exception e) {
            openNotificationSettings();
        }
        call.resolve();
    }

    static boolean fullScreenOk(android.content.Context c) {
        if (Build.VERSION.SDK_INT < 34) return true;
        try {
            return c.getSystemService(android.app.NotificationManager.class).canUseFullScreenIntent();
        } catch (Exception e) {
            return true;
        }
    }

    /** Checkout-Assistent von Hand starten (auch zum Testen: er klickt nie selbst auf „Kaufen“). */
    @PluginMethod
    public void startCheckout(PluginCall call) {
        try {
            getContext().startActivity(CheckoutActivity.intent(getContext(), call.getString("url", ""), call.getDouble("max", 0.0)));
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    /** Auto-Kauf für ein Produkt wieder scharf schalten. */
    @PluginMethod
    public void resetAutoBuy(PluginCall call) {
        String id = call.getString("id", "");
        try {
            synchronized (Checker.LOCK_SAVE) {
                JSONArray list = Checker.arr(getContext(), "products");
                for (int i = 0; i < list.length(); i++) {
                    JSONObject p = list.optJSONObject(i);
                    if (p != null && id.equals(p.optString("id"))) {
                        p.remove("autoBuyDone");
                        p.remove("autoBuyFails");
                        p.remove("buyMsg");
                        p.remove("buyStart");
                        list.put(i, p);
                    }
                }
                Checker.put(getContext(), "products", list);
            }
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    // ---------------- Anmelde-Check & Probelauf ----------------

    @PluginMethod
    public void checkLogins(PluginCall call) {
        new Thread(() -> {
            try {
                JSONArray hosts = call.getArray("hosts");
                if (hosts != null && hosts.length() > 0) {
                    for (int i = 0; i < hosts.length(); i++) Checker.checkLogin(getContext(), hosts.getString(i));
                } else Checker.loginRoutine(getContext(), true);
                resolveJson(call, Checker.obj(getContext(), "logins"));
            } catch (Exception e) {
                call.reject(e.getMessage());
            }
        }).start();
    }

    /** Probelauf: je Eintrag bis zum Kauf-Knopf (kauft nie). Läuft nacheinander im Hintergrund. */
    @PluginMethod
    public void probeShops(PluginCall call) {
        try {
            JSONArray list = call.getArray("list");
            if (list == null || list.length() == 0) {
                call.reject("Keine Produkte zum Testen");
                return;
            }
            Checker.prefs(getContext()).edit().putBoolean("probing", true).apply();
            probeNext(list, 0);
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    private void probeNext(JSONArray list, int i) {
        android.content.Context c = getContext();
        if (i >= list.length()) {
            Checker.prefs(c).edit().putBoolean("probing", false).apply();
            Checker.changed();
            Checker.notifyHit(c, "🧪 Probelauf fertig", "Ergebnis in Fox Dealz › ⚙️ › Shops prüfen", "", false, Checker.settings(c));
            return;
        }
        JSONObject it = list.optJSONObject(i);
        String url = it.optString("url"), host = ShopParser.host(url);
        Checker.checkLogin(c, host);
        AutoBuyer.start(c, "probe-" + host, it.optString("name", host), url, it.optDouble("max", 0), "", true, (ok, msg, stage, snap) -> {
            synchronized (Checker.LOCK_SAVE) {
                JSONObject all = Checker.obj(c, "probes");
                try {
                    all.put(host, new JSONObject().put("ok", ok).put("msg", msg).put("stage", stage).put("snap", snap == null ? "" : snap)
                        .put("t", System.currentTimeMillis()).put("name", it.optString("name", host)).put("url", url));
                } catch (Exception ignored) {
                }
                Checker.put(c, "probes", all);
            }
            Checker.changed();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> probeNext(list, i + 1), 2000);
        });
    }

    /** Schnappschuss (Bild oder Seite) als Daten-URL bzw. Text lesen. */
    @PluginMethod
    public void readSnap(PluginCall call) {
        try {
            File f = new File(call.getString("path", ""));
            if (!f.exists() || !f.getCanonicalPath().startsWith(getContext().getCacheDir().getCanonicalPath())) {
                call.reject("Schnappschuss nicht mehr vorhanden");
                return;
            }
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0, n;
                while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            }
            JSObject r = new JSObject();
            if (f.getName().endsWith(".jpg")) r.put("img", "data:image/jpeg;base64," + android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP));
            else r.put("html", true);
            r.put("path", f.getAbsolutePath());
            call.resolve(r);
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    /** Datei aus dem Cache teilen (z. B. Schnappschuss an Claude schicken). */
    @PluginMethod
    public void sharePath(PluginCall call) {
        try {
            File f = new File(call.getString("path", ""));
            if (!f.exists()) {
                call.reject("Datei fehlt");
                return;
            }
            shareFileObj(f, f.getName().endsWith(".jpg") ? "image/jpeg" : "text/html", call.getString("text", "Fox Dealz"));
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    private void shareFileObj(File f, String mime, String text) {
        Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", f);
        Intent sh = new Intent(Intent.ACTION_SEND);
        sh.setType(mime);
        sh.putExtra(Intent.EXTRA_STREAM, uri);
        sh.putExtra(Intent.EXTRA_TEXT, text);
        sh.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent ch = Intent.createChooser(sh, "Teilen");
        ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        getContext().startActivity(ch);
    }

    // ---------------- Dateien: Sicherung ----------------

    /** Text als Datei teilen (z. B. Sicherung nach Google Drive). */
    @PluginMethod
    public void shareFile(PluginCall call) {
        try {
            File dir = new File(getContext().getCacheDir(), "share");
            dir.mkdirs();
            File f = new File(dir, call.getString("name", "FoxDealz.json").replaceAll("[^A-Za-z0-9._ -]", "_"));
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(call.getString("text", "").getBytes("UTF-8"));
            }
            shareFileObj(f, call.getString("mime", "application/json"), call.getString("name", "Fox Dealz"));
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    /** Text in „Downloads/FoxDealz“ speichern. */
    @PluginMethod
    public void saveDownload(PluginCall call) {
        String name = call.getString("name", "FoxDealz.json").replaceAll("[^A-Za-z0-9._ -]", "_");
        byte[] data;
        try {
            data = call.getString("text", "").getBytes("UTF-8");
        } catch (Exception e) {
            call.reject(e.getMessage());
            return;
        }
        try {
            String where;
            if (Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json");
                v.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/FoxDealz");
                v.put(android.provider.MediaStore.Downloads.IS_PENDING, 1);
                android.content.ContentResolver cr = getContext().getContentResolver();
                Uri u = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (u == null) throw new Exception("Speichern nicht möglich");
                try (java.io.OutputStream os = cr.openOutputStream(u)) {
                    os.write(data);
                }
                v.clear();
                v.put(android.provider.MediaStore.Downloads.IS_PENDING, 0);
                cr.update(u, v, null, null);
                where = "Downloads/FoxDealz/" + name;
            } else {
                File dir = new File(getContext().getExternalFilesDir(null), "Sicherungen");
                dir.mkdirs();
                File f = new File(dir, name);
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(data);
                }
                where = f.getAbsolutePath();
            }
            JSObject r = new JSObject();
            r.put("where", where);
            call.resolve(r);
        } catch (Exception e) {
            call.reject("Sicherung fehlgeschlagen: " + e.getMessage());
        }
    }

    // ---------------- Barcode ----------------

    @PluginMethod
    public void scanBarcode(PluginCall call) {
        try {
            com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions opts = new com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_EAN_13, com.google.mlkit.vision.barcode.common.Barcode.FORMAT_EAN_8,
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_UPC_A, com.google.mlkit.vision.barcode.common.Barcode.FORMAT_UPC_E,
                    com.google.mlkit.vision.barcode.common.Barcode.FORMAT_CODE_128, com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
                .enableAutoZoom().build();
            com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(getActivity(), opts).startScan()
                .addOnSuccessListener(b -> {
                    JSObject r = new JSObject();
                    r.put("code", b.getRawValue());
                    call.resolve(r);
                })
                .addOnCanceledListener(() -> call.reject("Abgebrochen"))
                .addOnFailureListener(e -> call.reject("Scanner: " + e.getMessage()));
        } catch (Throwable e) {
            call.reject("Scanner nicht verfügbar: " + e.getMessage());
        }
    }

    /** EAN → Produkt bei Amazon finden (erster Treffer). */
    @PluginMethod
    public void findByEan(PluginCall call) {
        String code = call.getString("code", "").replaceAll("[^0-9A-Za-z]", "");
        new Thread(() -> {
            JSObject r = new JSObject();
            try {
                Fetcher.Page pg = Fetcher.http("https://www.amazon.de/s?k=" + code, true);
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("data-asin=\"([A-Z0-9]{10})\"[\\s\\S]{0,4000}?<h2[^>]*>([\\s\\S]*?)</h2>").matcher(pg.body);
                if (m.find()) {
                    r.put("url", "https://www.amazon.de/dp/" + m.group(1));
                    r.put("name", ShopParser.clean(m.group(2)));
                }
                r.put("code", code);
                call.resolve(r);
            } catch (Exception e) {
                r.put("code", code);
                call.resolve(r);
            }
        }).start();
    }
}
