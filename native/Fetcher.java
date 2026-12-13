package de.fox.dealz;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** Holt Seiten: zuerst schnell per HTTP, sonst mit einem unsichtbaren Browser (für JavaScript-Shops und Schutzseiten). */
public class Fetcher {

    public static class Page {
        public int code = 0;
        public String body = "";
        public String url = "";
        public String error = null;
        public boolean browser = false;
    }

    static final String UA_MOBILE = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    static final String UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static Page http(String url, boolean desktop) {
        Page p = new Page();
        HttpURLConnection con = null;
        try {
            String next = url;
            for (int hop = 0; hop < 6; hop++) {
                con = (HttpURLConnection) new URL(next).openConnection();
                con.setInstanceFollowRedirects(false);
                con.setConnectTimeout(15000);
                con.setReadTimeout(25000);
                con.setRequestProperty("User-Agent", desktop ? UA_DESKTOP : UA_MOBILE);
                con.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/rss+xml,*/*;q=0.8");
                con.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.7");
                con.setRequestProperty("Accept-Encoding", "gzip");
                con.setRequestProperty("Cache-Control", "no-cache");
                try {
                    String ck = CookieManager.getInstance().getCookie(next);
                    if (ck != null && !ck.isEmpty()) con.setRequestProperty("Cookie", ck);
                } catch (Throwable ignored) {
                }
                int code = con.getResponseCode();
                saveCookies(next, con);
                String loc = con.getHeaderField("Location");
                if (code >= 300 && code < 400 && loc != null) {
                    next = new URL(new URL(next), loc).toString();
                    con.disconnect();
                    continue;
                }
                p.code = code;
                p.url = next;
                InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
                if (in == null) break;
                if ("gzip".equalsIgnoreCase(con.getContentEncoding())) in = new GZIPInputStream(in);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[32768];
                int n, total = 0;
                while ((n = in.read(buf)) != -1 && total < 6_000_000) {
                    bo.write(buf, 0, n);
                    total += n;
                }
                in.close();
                p.body = new String(bo.toByteArray(), charset(con.getContentType()));
                break;
            }
            if (p.code >= 400) p.error = "HTTP " + p.code;
        } catch (Exception e) {
            p.error = e.getClass().getSimpleName() + (e.getMessage() != null ? ": " + e.getMessage() : "");
        } finally {
            if (con != null) con.disconnect();
        }
        return p;
    }

    static void saveCookies(String url, HttpURLConnection con) {
        try {
            java.util.List<String> set = con.getHeaderFields().get("Set-Cookie");
            if (set == null) return;
            CookieManager cm = CookieManager.getInstance();
            for (String c : set) cm.setCookie(url, c);
        } catch (Throwable ignored) {
        }
    }

    static Charset charset(String ct) {
        try {
            if (ct != null) {
                Matcher m = Pattern.compile("charset=([\\w-]+)", Pattern.CASE_INSENSITIVE).matcher(ct);
                if (m.find()) return Charset.forName(m.group(1));
            }
        } catch (Exception ignored) {
        }
        return Charset.forName("UTF-8");
    }

    static final String GRAB_JS =
        "(function(){try{var d=document;" +
        "if(d.contentType&&/xml/.test(d.contentType)&&!/html/.test(d.contentType))return new XMLSerializer().serializeToString(d);" +
        "var pre=d.body&&d.body.children.length===1&&d.body.firstElementChild.tagName==='PRE'?d.body.innerText:'';" +
        "if(pre&&/^\\s*<\\?xml|<rss|<feed/.test(pre))return pre;" +
        "return '<!--u:'+location.href+'-->'+d.documentElement.outerHTML;}catch(e){return '';}})()";

    /**
     * Lädt die Seite in einem unsichtbaren Browser und gibt das fertige HTML zurück.
     * Nicht auf dem Haupt-Thread aufrufen.
     */
    @SuppressLint("SetJavaScriptEnabled")
    public static Page browser(Context ctx, String url, long waitMs, long timeoutMs) {
        final Page p = new Page();
        p.browser = true;
        p.url = url;
        final CountDownLatch done = new CountDownLatch(1);
        final Handler main = new Handler(Looper.getMainLooper());
        final WebView[] holder = new WebView[1];
        final long start = System.currentTimeMillis();
        main.post(() -> {
            try {
                WebView wv = new WebView(ctx.getApplicationContext());
                holder[0] = wv;
                WebSettings s = wv.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setBlockNetworkImage(true);
                s.setUserAgentString(UA_MOBILE);
                CookieManager.getInstance().setAcceptCookie(true);
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
                wv.layout(0, 0, 1080, 2400);
                final boolean[] started = new boolean[1];
                final Runnable[] poll = new Runnable[1];
                poll[0] = () -> {
                    if (done.getCount() == 0) return;
                    wv.evaluateJavascript(GRAB_JS, value -> {
                        try {
                            Object o = new JSONTokener(value).nextValue();
                            String html = o == null ? "" : o.toString();
                            if (html.length() > p.body.length() || html.length() > 2000) p.body = html;
                        } catch (Exception ignored) {
                        }
                        ShopParser.Info info = ShopParser.parse(p.body, url);
                        long el = System.currentTimeMillis() - start;
                        boolean feed = p.body.contains("<rss") || p.body.contains("<feed");
                        if (feed || (el > waitMs && (info.useful() || el > timeoutMs * 0.6)) || el > timeoutMs) done.countDown();
                        else main.postDelayed(poll[0], 1500);
                    });
                };
                wv.setWebViewClient(new WebViewClient() {
                    @Override
                    public void onPageFinished(WebView view, String u) {
                        p.url = u;
                        if (!started[0]) {
                            started[0] = true;
                            main.postDelayed(poll[0], 1500);
                        }
                    }
                });
                wv.loadUrl(url);
                main.postDelayed(() -> {
                    if (!started[0]) {
                        started[0] = true;
                        poll[0].run();
                    }
                }, 10000);
            } catch (Throwable e) {
                p.error = "Browser-Fehler: " + e.getClass().getSimpleName();
                done.countDown();
            }
        });
        try {
            done.await(timeoutMs + 8000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            p.error = "Abgebrochen";
        }
        main.post(() -> {
            if (holder[0] != null) {
                try {
                    holder[0].stopLoading();
                    holder[0].destroy();
                } catch (Throwable ignored) {
                }
            }
            try {
                CookieManager.getInstance().flush();
            } catch (Throwable ignored) {
            }
        });
        if (p.error == null && p.body.trim().isEmpty()) p.error = "Seite blieb leer";
        if (p.error == null) p.code = 200;
        return p;
    }
}
