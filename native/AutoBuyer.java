package de.fox.dealz;

import android.annotation.SuppressLint;
import android.content.Context;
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

    @SuppressLint("SetJavaScriptEnabled")
    public static void start(Context ctx, String id, String name, String url, double max, String img) {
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

        Checker.status = "🛒 Auto-Kauf: " + name;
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
            wv.layout(0, 0, 1080, 2400);

            final Runnable[] tick = new Runnable[1];
            final Runnable end = () -> {
                try {
                    wv.stopLoading();
                    wv.destroy();
                } catch (Throwable ignored) {
                }
                CookieManager.getInstance().flush();
            };
            tick[0] = () -> {
                if (done[0]) return;
                long el = System.currentTimeMillis() - t0;
                if (el > 4 * 60_000L) {
                    done[0] = true;
                    finish(c, id, name, url, img, ordered[0], false, total[0], ordered[0] ? "Kauf-Knopf gedrückt, aber keine Bestätigung erkannt – bitte Bestellungen im Shop prüfen" : "Zeit abgelaufen (" + lastMsg[0] + ")");
                    end.run();
                    return;
                }
                String cfg;
                try {
                    cfg = new JSONObject().put("shop", shop).put("stage", stage[0]).put("max", max).put("cartUrl", cartUrl).put("auto", true)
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
                        finish(c, id, name, url, img, true, true, total[0], "Bestellt");
                        end.run();
                        return;
                    }
                    if ("ordered".equals(st)) {
                        ordered[0] = true;
                        h.postDelayed(tick[0], 2500);
                        return;
                    }
                    if ("abort".equals(st)) {
                        done[0] = true;
                        finish(c, id, name, url, img, ordered[0], false, total[0], lastMsg[0]);
                        end.run();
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

    static void finish(Context c, String id, String name, String url, String img, boolean clicked, boolean confirmed, double total, String msg) {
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
