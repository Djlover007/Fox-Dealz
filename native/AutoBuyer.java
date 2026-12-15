package de.fox.dealz;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;

/**
 * Auto-Kauf im Hintergrund: unsichtbarer Browser mit deinen Shop-Anmeldungen.
 * Kauft nur, wenn der Gesamtbetrag lesbar ist und unter deinem Limit liegt. Pro Produkt einmal.
 */
public class AutoBuyer {

    static final Set<String> active = new HashSet<>();

    public static boolean busy(String id) {
        synchronized (active) {
            return active.contains(id);
        }
    }

    static String engine(Context c) {
        try (InputStream in = c.getAssets().open("public/checkout.js")) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    interface Stop {
        void accept(boolean good, String[] info);
    }

    /** Ergebnis eines Probelaufs. */
    public interface Done {
        void done(boolean ok, String msg, String stage, String snap);
    }

    public static void start(Context ctx, String id, String name, String url, double max, String img) {
        start(ctx, id, name, url, max, img, false, null);
    }

    /**
     * @param probe true = Probelauf: bis zum Kauf-Knopf, nie klicken, Ergebnis an cb
     */
    @SuppressLint("SetJavaScriptEnabled")
    public static void start(Context ctx, String id, String name, String url, double max, String img, boolean probe, Done cb) {
        synchronized (active) {
            if (active.contains(id)) return;
            active.add(id);
        }
        final Context c = ctx.getApplicationContext();
        lastMax = max;
        final Handler h = new Handler(Looper.getMainLooper());
        final String eng = engine(c);
        final String host = ShopParser.host(url);
        final String shop = CheckoutActivity.shopOf(host);
        final boolean amazon = "amazon".equals(shop);
        final String asin = amazon ? ShopParser.asin(url) : "";
        final String[] stage = { amazon && !asin.isEmpty() ? "product" : "product" };
        final String start = amazon && !asin.isEmpty() ? "https://www." + host + "/dp/" + asin : url;
        final String cartUrl = amazon ? "https://www." + host + "/gp/cart/view.html" : CheckoutActivity.cartOf(host);
        final long t0 = System.currentTimeMillis();
        final boolean[] ordered = { false };
        final boolean[] done = { false };
        final double[] total = { 0 };
        final int[] ticks = { 0 };
        final String[] lastMsg = { "" };

        Checker.status = (probe ? "🧪 Probelauf: " : "🛒 Auto-Kauf: ") + name;
        Checker.changed();

        h.post(() -> {
            final WebView wv;
            try {
                wv = new WebView(c);
            } catch (Throwable e) {
                finish(c, id, name, url, img, false, false, 0, "Browser ließ sich nicht starten");
                return;
            }
            WebSettings s = wv.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setUserAgentString(Fetcher.UA_MOBILE);
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
            try {
                wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            } catch (Throwable ignored) {
            }
            wv.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2200, View.MeasureSpec.EXACTLY));
            wv.layout(0, 0, 1080, 2200);

            final Runnable[] tick = new Runnable[1];
            final Runnable end = () -> {
                try {
                    wv.stopLoading();
                    wv.destroy();
                } catch (Throwable ignored) {
                }
                CookieManager.getInstance().flush();
            };
            // Abschluss: bei Problemen Schnappschuss (Bild + Seite) sichern, dann aufräumen
            final Stop stop = (good, info) -> {
                // info: { msg, kind } kind = confirmed | clicked | fail | probe-ok | probe-fail
                String kind = info[1];
                boolean needSnap = !"confirmed".equals(kind) && !"probe-ok".equals(kind);
                Runnable after = () -> {
                    String snap = info.length > 2 ? info[2] : "";
                    if (probe) {
                        synchronized (active) {
                            active.remove(id);
                        }
                        Checker.status = "";
                        if (cb != null) cb.done("probe-ok".equals(kind), info[0], stage[0], snap);
                    } else {
                        finish(c, id, name, url, img, "clicked".equals(kind) || "confirmed".equals(kind), "confirmed".equals(kind), total[0], info[0], snap);
                    }
                    end.run();
                };
                if (!needSnap) {
                    after.run();
                    return;
                }
                wv.evaluateJavascript("(function(){try{return '<!--'+location.href+'-->'+document.documentElement.outerHTML}catch(e){return ''}})()", html -> {
                    String path = "";
                    try {
                        File dir = new File(c.getCacheDir(), "debug");
                        dir.mkdirs();
                        String base = "kauf-" + id.replaceAll("[^A-Za-z0-9]", "");
                        try {
                            Object o = new JSONTokener(html).nextValue();
                            try (FileOutputStream out = new FileOutputStream(new File(dir, base + ".html"))) {
                                out.write(String.valueOf(o).getBytes("UTF-8"));
                            }
                        } catch (Exception ignored) {
                        }
                        Bitmap bmp = Bitmap.createBitmap(1080, 2200, Bitmap.Config.ARGB_8888);
                        Canvas cv = new Canvas(bmp);
                        cv.drawColor(Color.WHITE);
                        wv.draw(cv);
                        Bitmap small = Bitmap.createScaledBitmap(bmp, 540, 1100, true);
                        if (!blank(small)) {
                            File f = new File(dir, base + ".jpg");
                            try (FileOutputStream out = new FileOutputStream(f)) {
                                small.compress(Bitmap.CompressFormat.JPEG, 70, out);
                            }
                            path = f.getAbsolutePath();
                        } else {
                            path = new File(dir, base + ".html").getAbsolutePath();
                        }
                    } catch (Throwable ignored) {
                    }
                    String[] withSnap = { info[0], info[1], path };
                    String snap = path;
                    if (probe) {
                        synchronized (active) {
                            active.remove(id);
                        }
                        Checker.status = "";
                        if (cb != null) cb.done(false, info[0], stage[0], snap);
                    } else {
                        finish(c, id, name, url, img, "clicked".equals(kind), false, total[0], info[0], snap);
                    }
                    end.run();
                });
            };
            tick[0] = () -> {
                if (done[0]) return;
                long el = System.currentTimeMillis() - t0;
                if (el > 4 * 60_000L) {
                    done[0] = true;
                    stop.accept(false, new String[] { ordered[0] ? "Kauf-Knopf gedrückt, aber keine Bestätigung erkannt – bitte Bestellungen im Shop prüfen" : "Zeit abgelaufen (" + lastMsg[0] + ")", ordered[0] ? "clicked" : (probe ? "probe-fail" : "fail") });
                    return;
                }
                String cfg;
                try {
                    cfg = new JSONObject().put("shop", shop).put("stage", stage[0]).put("max", max).put("cartUrl", cartUrl).put("auto", !probe)
                        .put("buyNow", amazon).put("ordered", ordered[0]).toString();
                } catch (Exception e) {
                    cfg = "{}";
                }
                wv.evaluateJavascript(eng + "\n;JSON.stringify(window.__foxCo ? window.__foxCo.step(" + cfg + ") : {state:'working',msg:'lädt'});", value -> {
                    if (done[0]) return;
                    JSONObject r;
                    try {
                        Object o = new JSONTokener(value).nextValue();
                        r = new JSONObject(o == null ? "{}" : o.toString());
                    } catch (Exception e) {
                        r = new JSONObject();
                    }
                    String st = r.optString("state", "working");
                    lastMsg[0] = r.optString("msg", "");
                    if (r.has("stage")) stage[0] = r.optString("stage");
                    if (r.optDouble("total", 0) > 0) total[0] = r.optDouble("total", 0);
                    ticks[0]++;
                    if ("confirmed".equals(st)) {
                        done[0] = true;
                        stop.accept(true, new String[] { "Bestellt", "confirmed" });
                        return;
                    }
                    if (probe && "final".equals(st)) {
                        done[0] = true;
                        stop.accept(true, new String[] { "Bis zum Kauf-Knopf gekommen" + (total[0] > 0 ? " (" + Checker.money(total[0]) + ")" : ""), "probe-ok" });
                        return;
                    }
                    if (probe && "wait".equals(st) && !r.optBoolean("reload", false)) {
                        done[0] = true;
                        stop.accept(false, new String[] { lastMsg[0], "probe-fail" });
                        return;
                    }
                    if ("ordered".equals(st)) {
                        ordered[0] = true;
                        h.postDelayed(tick[0], 2500);
                        return;
                    }
                    if ("abort".equals(st)) {
                        done[0] = true;
                        stop.accept(false, new String[] { lastMsg[0], probe ? "probe-fail" : ordered[0] ? "clicked" : "fail" });
                        return;
                    }
                    if (r.has("nav")) {
                        wv.loadUrl(r.optString("nav"));
                        return;
                    }
                    // Amazon: Sofortkauf klappt nicht → über den Warenkorb
                    if (amazon && "product".equals(stage[0]) && ticks[0] == 8 && !asin.isEmpty()) {
                        stage[0] = "amzadd";
                        wv.loadUrl("https://www." + host + "/gp/aws/cart/add.html?ASIN.1=" + asin + "&Quantity.1=1");
                        return;
                    }
                    if ("wait".equals(st) && r.optBoolean("reload", false)) {
                        h.postDelayed(() -> {
                            if (!done[0]) wv.reload();
                        }, 6000);
                        return;
                    }
                    h.postDelayed(tick[0], 1300);
                });
            };
            wv.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String u) {
                    h.removeCallbacks(tick[0]);
                    h.postDelayed(tick[0], 1200);
                }
            });
            wv.loadUrl(start);
            h.postDelayed(tick[0], 6000);
        });
    }

    static double lastMax = 0;

    static boolean blank(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(), first = b.getPixel(w / 2, h / 2), same = 0, n = 0;
        for (int y = h / 10; y < h; y += h / 10)
            for (int x = w / 10; x < w; x += w / 10) {
                n++;
                if (b.getPixel(x, y) == first) same++;
            }
        return same >= n - 1;
    }

    static void finish(Context c, String id, String name, String url, String img, boolean clicked, boolean confirmed, double total, String msg) {
        finish(c, id, name, url, img, clicked, confirmed, total, msg, "");
    }

    static void finish(Context c, String id, String name, String url, String img, boolean clicked, boolean confirmed, double total, String msg, String snap) {
        synchronized (active) {
            active.remove(id);
        }
        Checker.status = "";
        JSONObject s = Checker.settings(c);
        try {
            synchronized (Checker.LOCK_SAVE) {
                JSONArray list = Checker.arr(c, "products");
                for (int i = 0; i < list.length(); i++) {
                    JSONObject p = list.optJSONObject(i);
                    if (p == null || !id.equals(p.optString("id"))) continue;
                    long now = System.currentTimeMillis();
                    p.put("buyMsg", (confirmed ? "✅ " : clicked ? "⚠️ " : "⛔ ") + msg + (total > 0 ? " · " + Checker.money(total) : ""));
                    p.put("buyLast", now);
                    p.put("buySnap", snap == null ? "" : snap);
                    if (clicked) {
                        p.put("autoBuyDone", now); // nie zweimal kaufen
                    } else {
                        int f = p.optInt("autoBuyFails") + 1;
                        p.put("autoBuyFails", f);
                        if (f >= 3) p.put("autoBuyDone", now);
                    }
                    list.put(i, p);
                    break;
                }
                Checker.put(c, "products", list);
            }
        } catch (Exception ignored) {
        }
        if (confirmed) {
            Checker.addHit(c, "bought", "🛒 Gekauft!", name, url, total, ShopParser.host(url), img, id, false);
            Checker.notifyHit(c, "🛒 Gekauft: " + name, (total > 0 ? Checker.money(total) + " · " : "") + "Bestellung bestätigt", url, false, s);
            Checker.discord(s, "🦊 **Auto-Kauf erfolgreich**\n" + name + (total > 0 ? " – " + Checker.money(total) : "") + "\n" + url);
        } else if (clicked) {
            Checker.addHit(c, "bought", "🛒 Kauf-Knopf gedrückt – bitte prüfen", name, url, total, ShopParser.host(url), img, id, false);
            Checker.notifyAlarm(c, "Auto-Kauf: bitte prüfen", name + " – " + msg, url, false, -1);
        } else {
            Checker.notifyAlarm(c, "Auto-Kauf gestoppt", name + " – " + msg + ". Tippe auf „Checkout starten“, um selbst weiterzumachen.", url, false, lastMax);
        }
        Checker.changed();
    }
}
