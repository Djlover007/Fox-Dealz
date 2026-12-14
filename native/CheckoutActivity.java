package de.fox.dealz;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * Checkout-Assistent: legt das Produkt in den Warenkorb, geht zur Kasse und markiert den Kauf-Knopf.
 * Den letzten Klick („zahlungspflichtig bestellen“) macht immer der Nutzer selbst.
 */
public class CheckoutActivity extends Activity {

    public static volatile boolean open = false;

    WebView web;
    TextView status, limit;
    LinearLayout bar;
    final Handler h = new Handler(Looper.getMainLooper());
    String engine = "";
    String shop = "generic", stage = "product", cartUrl = "";
    double max = 0;
    long started = 0;
    boolean finished = false;
    int working = 0;
    int stageTicks = 0;
    String lastStage = "";
    String productUrl = "";

    static String shopOf(String host) {
        if (host.contains("amazon.")) return "amazon";
        if (host.contains("mediamarkt.") || host.contains("saturn.")) return "mediamarkt";
        if (host.contains("otto.de")) return "otto";
        if (host.contains("playstation.com")) return "playstation";
        return "generic";
    }

    static String cartOf(String host) {
        if (host.contains("mediamarkt.")) return "https://www." + host + "/de/checkout";
        if (host.contains("saturn.")) return "https://www." + host + "/de/checkout";
        if (host.contains("otto.de")) return "https://www.otto.de/order/basket";
        if (host.contains("playstation.com")) return "https://direct.playstation.com/de-de/cart";
        return "";
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        open = true;
        Checker.stopAlarm(this);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String url = getIntent().getStringExtra("url");
        max = getIntent().getDoubleExtra("max", 0);
        String host = ShopParser.host(url == null ? "" : url);
        shop = shopOf(host);
        cartUrl = cartOf(host);
        String start = url;
        productUrl = url == null ? "" : url;
        if ("amazon".equals(shop)) {
            String asin = ShopParser.asin(url);
            if (!asin.isEmpty()) {
                start = "https://www." + host + "/gp/aws/cart/add.html?ASIN.1=" + asin + "&Quantity.1=1";
                stage = "amzadd";
                productUrl = "https://www." + host + "/dp/" + asin;
                cartUrl = "https://www." + host + "/gp/cart/view.html";
            }
        }
        engine = loadEngine();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Color.parseColor("#0f0d0c"));

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(28, 18, 20, 16);
        bar.setBackgroundColor(Color.parseColor("#F05A28"));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("🛒 Checkout-Assistent");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button again = new Button(this);
        again.setText("↻");
        again.setOnClickListener(v -> {
            finished = false;
            working = 0;
            started = System.currentTimeMillis();
            schedule(300);
        });
        top.addView(again);
        Button stop = new Button(this);
        stop.setText("Schließen");
        stop.setOnClickListener(v -> finish());
        top.addView(stop);
        bar.addView(top);
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(15);
        status.setText("Starte …");
        bar.addView(status);
        limit = new TextView(this);
        limit.setTextColor(0xDDFFFFFF);
        limit.setTextSize(12);
        limit.setText((max > 0 ? "Limit inkl. Versand: " + Checker.money(max) + " · " : "") + "Fox Dealz klickt nie selbst auf „Kaufen“.");
        bar.addView(limit);
        root.addView(bar);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(Fetcher.UA_MOBILE);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String u) {
                schedule(900);
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        started = System.currentTimeMillis();
        web.loadUrl(start);
        schedule(4000);
    }

    String loadEngine() {
        try (InputStream in = getAssets().open("public/checkout.js")) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    final Runnable tick = this::step;

    void schedule(long ms) {
        h.removeCallbacks(tick);
        if (!finished) h.postDelayed(tick, ms);
    }

    void setStatus(String msg, int color) {
        status.setText(msg);
        bar.setBackgroundColor(color);
    }

    void step() {
        if (finished || web == null) return;
        if (System.currentTimeMillis() - started > 6 * 60_000L) {
            setStatus("Zeit abgelaufen – mach bitte selbst weiter oder tippe ↻", 0xFF6B5B55);
            finished = true;
            return;
        }
        String cfg;
        try {
            cfg = new JSONObject().put("shop", shop).put("stage", stage).put("max", max).put("cartUrl", cartUrl).toString();
        } catch (Exception e) {
            cfg = "{}";
        }
        String js = engine + "\n;JSON.stringify(window.__foxCo ? window.__foxCo.step(" + cfg + ") : {state:'wait',msg:'Seite lädt …'});";
        web.evaluateJavascript(js, value -> {
            try {
                Object o = new JSONTokener(value).nextValue();
                JSONObject r = new JSONObject(o == null ? "{}" : o.toString());
                handle(r);
            } catch (Exception e) {
                schedule(1500);
            }
        });
    }

    void handle(JSONObject r) {
        String state = r.optString("state", "working");
        String msg = r.optString("msg", "");
        if (r.has("stage")) stage = r.optString("stage");
        if (stage.equals(lastStage)) stageTicks++;
        else {
            stageTicks = 0;
            lastStage = stage;
        }
        // Amazon: klappt die Warenkorb-Seite nicht, über die Produktseite gehen
        if ("amzadd".equals(stage) && stageTicks > 6 && !productUrl.isEmpty()) {
            stage = "product";
            stageTicks = 0;
            setStatus("⏳ Versuche es über die Produktseite …", 0xFFF05A28);
            web.loadUrl(productUrl);
            return;
        }
        if ("final".equals(state)) {
            finished = true;
            setStatus("✅ " + msg, 0xFF1F9D55);
            buzz();
            return;
        }
        if ("abort".equals(state)) {
            finished = true;
            setStatus("⛔ " + msg, 0xFFD64545);
            buzz();
            return;
        }
        if ("wait".equals(state)) {
            setStatus("✋ " + msg, 0xFFC27C0E);
            if (r.optBoolean("reload", false)) {
                h.postDelayed(() -> {
                    if (!finished) web.reload();
                }, 8000);
                return;
            }
            schedule(1500);
            return;
        }
        if (r.has("nav")) {
            setStatus("⏳ " + msg, 0xFFF05A28);
            web.loadUrl(r.optString("nav"));
            return;
        }
        working++;
        setStatus("⏳ " + msg, 0xFFF05A28);
        schedule(working > 40 ? 3000 : 1300);
    }

    void buzz() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE));
            else v.vibrate(400);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        open = false;
        h.removeCallbacksAndMessages(null);
        CookieManager.getInstance().flush();
        if (web != null) web.destroy();
        web = null;
        super.onDestroy();
    }

    /** Checkout aus App, Alarm oder Meldung starten. */
    public static android.content.Intent intent(Context c, String url, double max) {
        android.content.Intent i = new android.content.Intent(c, CheckoutActivity.class);
        i.putExtra("url", url);
        i.putExtra("max", max);
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return i;
    }
}
