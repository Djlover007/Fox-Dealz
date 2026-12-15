package de.fox.dealz;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.NumberFormat;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Herz der App: prüft Produkte und Deal-Feeds, merkt sich Preise und meldet Treffer. */
public class Checker {

    static final String PREFS = "fox-dealz";
    static final String CH_HIT = "treffer";
    static final String CH_QUIET = "treffer-leise";
    static final String CH_ALARM = "alarm-laut";
    static final int ALARM_ID = 999;
    static final Object LOCK = new Object();
    static final Object LOCK_SAVE = new Object();
    /** Werte, die die Überwachung misst (die App überschreibt sie beim Speichern nicht). */
    public static final String[] MEASURED = { "price", "currency", "avail", "rawAvail", "lastCheck", "lastOk", "error", "hist", "how", "fails", "lastAlert", "log", "note",
        "seller", "shipper", "variantFound", "eu_p", "euBest", "euBestP", "euLast", "whPrice", "whCond", "whSeller", "whLast", "coLast", "autoBuyDone", "autoBuyFails", "buyMsg", "buyLast", "buyStart", "buySnap", "idPrice", "idUrl", "idLast", "dropWarm" };
    static final java.util.Set<String> KEEP = new java.util.HashSet<>(java.util.Arrays.asList("autoBuyDone", "autoBuyFails", "buyMsg", "buyLast", "buyStart", "buySnap"));

    /** Wird aufgerufen, wenn sich Daten geändert haben (App aktualisiert dann die Anzeige). */
    public static volatile Runnable onChange;
    /** true, solange die App im Vordergrund ist (dann darf sie Links direkt öffnen). */
    public static volatile boolean appVisible = false;
    public static volatile boolean running = false;
    public static volatile String status = "";

    // ---------------- Speicher ----------------

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static JSONArray arr(Context c, String key) {
        try {
            return new JSONArray(prefs(c).getString(key, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static JSONObject obj(Context c, String key) {
        try {
            return new JSONObject(prefs(c).getString(key, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static void put(Context c, String key, Object v) {
        prefs(c).edit().putString(key, v.toString()).apply();
    }

    public static JSONObject settings(Context c) {
        JSONObject s = obj(c, "settings");
        try {
            if (!s.has("bg")) s.put("bg", "work");
            if (!s.has("prodMin")) s.put("prodMin", 5);
            if (!s.has("feedMin")) s.put("feedMin", 2);
            if (!s.has("sound")) s.put("sound", true);
            if (!s.has("browserFallback")) s.put("browserFallback", true);
            if (!s.has("browser")) s.put("browser", "");
            if (!s.has("amazonApp")) s.put("amazonApp", false);
            if (!s.has("discord")) s.put("discord", "");
        } catch (Exception ignored) {
        }
        return s;
    }

    static JSONArray feeds(Context c) {
        if (!prefs(c).contains("feeds")) {
            JSONArray d = new JSONArray();
            try {
                d.put(new JSONObject().put("id", "mydealz-new").put("name", "mydealz – Neu").put("url", "https://www.mydealz.de/rss/new").put("on", true).put("all", false));
                d.put(new JSONObject().put("id", "mydealz-hot").put("name", "mydealz – Hot").put("url", "https://www.mydealz.de/rss/hot").put("on", true).put("all", false));
                d.put(new JSONObject().put("id", "dealdoktor").put("name", "DealDoktor").put("url", "https://www.dealdoktor.de/feed/").put("on", false).put("all", false));
            } catch (Exception ignored) {
            }
            put(c, "feeds", d);
            return d;
        }
        return arr(c, "feeds");
    }

    public static JSONObject state(Context c) {
        JSONObject o = new JSONObject();
        try {
            o.put("products", arr(c, "products"));
            o.put("feeds", feeds(c));
            o.put("keywords", arr(c, "keywords"));
            o.put("hits", arr(c, "hits"));
            o.put("feedItems", obj(c, "feedItems"));
            o.put("settings", settings(c));
            o.put("running", running);
            o.put("status", status);
            o.put("lastRun", prefs(c).getLong("lastRun", 0));
            o.put("service", MonitorService.isOn);
            o.put("logins", obj(c, "logins"));
            o.put("probes", obj(c, "probes"));
            o.put("probing", prefs(c).getBoolean("probing", false));
        } catch (Exception ignored) {
        }
        return o;
    }

    static void changed() {
        Runnable r = onChange;
        if (r != null) {
            try {
                r.run();
            } catch (Exception ignored) {
            }
        }
    }

    // ---------------- Durchlauf ----------------

    /**
     * @param force alles sofort prüfen (Knopf „Jetzt prüfen“)
     * @param onlyId nur dieses Produkt/diesen Feed prüfen (oder null)
     */
    public static void run(Context ctx, boolean force, String onlyId) {
        Context c = ctx.getApplicationContext();
        synchronized (LOCK) {
            running = true;
            changed();
            PowerManager.WakeLock wl = null;
            try {
                PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "foxdealz:check");
                wl.acquire(10 * 60 * 1000L);
            } catch (Exception ignored) {
            }
            try {
                JSONObject s = settings(c);
                long now = System.currentTimeMillis();
                long prodEvery = Math.max(1, s.optInt("prodMin", 5)) * 60_000L;
                long feedEvery = Math.max(1, s.optInt("feedMin", 2)) * 60_000L;

                JSONArray products = arr(c, "products");
                for (int i = 0; i < products.length(); i++) {
                    JSONObject p = products.optJSONObject(i);
                    if (p == null) continue;
                    if (onlyId != null && !onlyId.equals(p.optString("id"))) continue;
                    if (onlyId == null && !p.optBoolean("on", true)) continue;
                    long every = p.optInt("every", 0) > 0 ? p.optInt("every") * 60_000L : prodEvery;
                    boolean drop = inDrop(p, now);
                    if (drop) {
                        every = Math.max(10, p.optInt("dropSec", 15)) * 1000L;
                        if (p.optLong("dropWarm", 0) != p.optLong("dropAt", 0)) {
                            // Vorwärmen: Anmeldung beim Shop prüfen, bevor es losgeht
                            p.put("dropWarm", p.optLong("dropAt", 0));
                            try {
                                JSONObject lg = checkLogin(c, ShopParser.host(p.optString("url")));
                                if ("out".equals(lg.optString("s")) && (p.optBoolean("autoBuy", false) || p.optBoolean("co", false)))
                                    notifyAlarm(c, "Drop gleich – nicht angemeldet!", ShopParser.host(p.optString("url")) + ": bitte im Shop-Browser anmelden", p.optString("url"), false, -1);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    if (!force && now - p.optLong("lastCheck", 0) < every - 15_000) continue;
                    status = "Prüfe " + shortName(p);
                    changed();
                    checkProduct(c, p, s);
                    // nach jedem Produkt speichern, damit die Anzeige mitläuft (Liste frisch lesen, falls die App geändert hat)
                    mergeProduct(c, p);
                    changed();
                }

                JSONArray feeds = feeds(c);
                JSONArray keywords = arr(c, "keywords");
                for (int i = 0; i < feeds.length(); i++) {
                    JSONObject f = feeds.optJSONObject(i);
                    if (f == null) continue;
                    if (onlyId != null && !onlyId.equals(f.optString("id"))) continue;
                    if (onlyId == null && !f.optBoolean("on", true)) continue;
                    if (!force && now - f.optLong("lastCheck", 0) < feedEvery - 15_000) continue;
                    status = "Lese " + f.optString("name");
                    changed();
                    checkFeed(c, f, keywords, s);
                    mergeFeed(c, f);
                    changed();
                }
                prefs(c).edit().putLong("lastRun", System.currentTimeMillis()).apply();
                if (onlyId == null) loginRoutine(c, false);
            } catch (Exception e) {
                status = "Fehler: " + e.getMessage();
            } finally {
                running = false;
                if (status.startsWith("Prüfe") || status.startsWith("Lese")) status = "";
                try {
                    DealzWidget.updateAll(c);
                } catch (Throwable ignored) {
                }
                if (wl != null && wl.isHeld()) wl.release();
                changed();
            }
        }
    }

    static String shortName(JSONObject p) {
        String n = p.optString("name");
        if (n.isEmpty()) n = ShopParser.host(p.optString("url"));
        return n.length() > 40 ? n.substring(0, 40) + "…" : n;
    }

    static void mergeProduct(Context c, JSONObject p) {
        synchronized (LOCK_SAVE) {
            mergeProductLocked(c, p);
        }
    }

    static void mergeProductLocked(Context c, JSONObject p) {
        JSONArray list = arr(c, "products");
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o != null && p.optString("id").equals(o.optString("id"))) {
                try {
                    // Einstellungen aus der App behalten, Messwerte vom Durchlauf übernehmen
                    for (String k : MEASURED) {
                        if (KEEP.contains(k)) {
                            // Kauf-Markierungen nie zurücksetzen (Schutz vor Doppelkauf)
                            if (p.has(k) && !o.has(k)) o.put(k, p.get(k));
                            continue;
                        }
                        if (p.has(k)) o.put(k, p.get(k));
                        else o.remove(k);
                    }
                    if (o.optString("name").isEmpty()) o.put("name", p.optString("name"));
                    if (o.optString("img").isEmpty()) o.put("img", p.optString("img"));
                    list.put(i, o);
                } catch (Exception ignored) {
                }
                put(c, "products", list);
                return;
            }
        }
    }

    /** Kaufstart sofort dauerhaft speichern (falls die App mittendrin beendet wird). */
    static void markBuyStart(Context c, String id, long t) {
        synchronized (LOCK_SAVE) {
            JSONArray list = arr(c, "products");
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o != null && id.equals(o.optString("id"))) {
                    try {
                        o.put("buyStart", t);
                        list.put(i, o);
                    } catch (Exception ignored) {
                    }
                }
            }
            put(c, "products", list);
        }
    }

    static void mergeFeed(Context c, JSONObject f) {
        JSONArray list = feeds(c);
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o != null && f.optString("id").equals(o.optString("id"))) {
                try {
                    o.put("lastCheck", f.optLong("lastCheck"));
                    o.put("error", f.optString("error"));
                    o.put("count", f.optInt("count"));
                    list.put(i, o);
                } catch (Exception ignored) {
                }
                put(c, "feeds", list);
                return;
            }
        }
    }

    // ---------------- Produkt ----------------

    public static ShopParser.Info fetchInfo(Context c, String url, String mode, boolean browserFallback) {
        return fetchInfo(c, url, mode, browserFallback, "");
    }

    public static ShopParser.Info fetchInfo(Context c, String url, String mode, boolean browserFallback, String variant) {
        ShopParser.Info info = null;
        String err = null;
        String finalUrl = url;
        boolean amazon = ShopParser.host(url).contains("amazon.");
        if (!"browser".equals(mode)) {
            Fetcher.Page pg = Fetcher.http(url, amazon);
            finalUrl = pg.url.isEmpty() ? url : pg.url;
            info = ShopParser.parse(pg.body, finalUrl, variant);
            if (pg.error != null && !info.useful()) err = pg.error;
            if (amazon && !info.useful() && !info.blocked) {
                Fetcher.Page m = Fetcher.http(url, false);
                ShopParser.Info i2 = ShopParser.parse(m.body, url, variant);
                if (i2.useful()) info = i2;
            }
        }
        if ((info == null || !info.useful()) && ("browser".equals(mode) || browserFallback)) {
            Fetcher.Page pg = Fetcher.browser(c, url, 5000, 35000);
            ShopParser.Info i2 = ShopParser.parse(pg.body, pg.url.isEmpty() ? url : pg.url, variant);
            if (i2.useful() || info == null) {
                info = i2;
                info.how = (info.how.isEmpty() ? "seite" : info.how) + "+browser";
                if (!pg.url.isEmpty()) finalUrl = pg.url;
            }
            if (pg.error != null && !i2.useful()) err = pg.error;
        }
        if (info == null) info = new ShopParser.Info();
        info.url = finalUrl;
        if (!info.useful()) info.how = err != null ? "fehler:" + err : info.blocked ? "fehler:blockiert" : "fehler:nichts";
        return info;
    }

    static boolean avail(String a) {
        return "in".equals(a) || "pre".equals(a);
    }

    static void log(JSONObject p, boolean ok, String how, String msg, double price, String av) {
        try {
            JSONArray l = p.optJSONArray("log");
            if (l == null) l = new JSONArray();
            l.put(new JSONArray().put(System.currentTimeMillis()).put(ok ? 1 : 0).put(how == null ? "" : how).put(msg == null ? "" : msg).put(price).put(av == null ? "" : av));
            while (l.length() > 15) l.remove(0);
            p.put("log", l);
        } catch (Exception ignored) {
        }
    }

    static String lc(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    static void checkProduct(Context c, JSONObject p, JSONObject s) {
        try {
            long now = System.currentTimeMillis();
            p.put("lastCheck", now);
            String url = p.optString("url");
            boolean amazon = ShopParser.host(url).contains("amazon.");
            ShopParser.Info info = fetchInfo(c, url, p.optString("mode", "auto"), s.optBoolean("browserFallback", true), p.optString("variant", ""));
            if (!info.useful()) {
                String why = info.how.startsWith("fehler:") ? info.how.substring(7) : "";
                if (why.equals("blockiert")) why = "Shop blockt den Abruf (Captcha/Bot-Schutz)";
                else if (why.equals("nichts")) why = "Preis und Lager nicht gefunden";
                p.put("error", why);
                p.put("fails", p.optInt("fails") + 1);
                log(p, false, info.how, why, -1, "");
                return;
            }
            p.put("error", "");
            p.put("fails", 0);
            p.put("lastOk", now);
            p.put("how", info.how);
            if (p.optString("name").isEmpty() && !info.name.isEmpty()) p.put("name", info.name);
            if (p.optString("img").isEmpty() && !info.img.isEmpty()) p.put("img", info.img);
            p.put("seller", info.seller);
            p.put("shipper", info.shipper);
            p.put("variantFound", info.variant);

            double prevPrice = p.optDouble("price", -1);
            String prevAvail = p.optString("avail", "");
            double price = info.price > 0 ? info.price : prevPrice;
            String av = info.avail;
            String note = "";
            if (amazon && avail(av)) {
                boolean bySeller = lc(info.seller).contains("amazon");
                boolean byShip = lc(info.shipper).contains("amazon") || bySeller;
                if (p.optBoolean("amzOnly", false) && !info.seller.isEmpty() && !bySeller) {
                    av = "out";
                    note = "Nur Drittanbieter: " + info.seller;
                } else if (p.optBoolean("fba", false) && !info.shipper.isEmpty() && !byShip) {
                    av = "out";
                    note = "Kein Versand durch Amazon (" + info.shipper + ")";
                }
            }
            if ("nicht gefunden".equals(info.variant)) note = "Variante „" + p.optString("variant") + "“ nicht gefunden";
            p.put("note", note);
            p.put("rawAvail", info.avail);
            p.put("price", price);
            p.put("currency", info.currency);
            p.put("avail", av);
            log(p, true, info.how, note, price, av);

            JSONArray hist = p.optJSONArray("hist");
            if (hist == null) hist = new JSONArray();
            JSONArray last = hist.length() > 0 ? hist.optJSONArray(hist.length() - 1) : null;
            boolean changed = last == null || Math.abs(last.optDouble(1, -1) - price) > 0.001 || !av.equals(last.optString(2));
            if (changed || now - last.optLong(0) > 6 * 3600_000L) {
                hist.put(new JSONArray().put(now).put(price).put(av));
                while (hist.length() > 400) hist.remove(0);
            }
            p.put("hist", hist);

            StringBuilder why = new StringBuilder();
            String kind = "";
            boolean isAvail = avail(av);
            if ("queue".equals(av) && !"queue".equals(prevAvail) && p.optBoolean("restock", true)) {
                why.append("Warteschlange offen! ");
                kind = "queue";
            }
            if (p.optBoolean("restock", true) && ("out".equals(prevAvail) || "queue".equals(prevAvail)) && isAvail) {
                why.append("pre".equals(av) ? "Vorbestellbar! " : "Wieder lieferbar! ");
                kind = "restock";
            }
            double target = p.optDouble("target", 0);
            if (target > 0 && price > 0 && price <= target + 0.001 && isAvail) {
                boolean before = prevPrice > 0 && prevPrice <= target + 0.001 && avail(prevAvail);
                if (!before) {
                    why.append("Zielpreis erreicht! ");
                    if (kind.isEmpty()) kind = "price";
                }
            }
            if (p.optBoolean("drop", false) && prevPrice > 0 && price > 0 && price < prevPrice - 0.009 && isAvail) {
                why.append("Preis gesunken (vorher ").append(money(prevPrice)).append(") ");
                if (kind.isEmpty()) kind = "drop";
            }
            if (why.length() > 0) {
                p.put("lastAlert", now);
                String name = p.optString("name", ShopParser.host(url));
                // Auto-Kauf: vollautomatisch im Hintergrund (nur mit Limit, nur einmal)
                boolean autoBuy = p.optBoolean("autoBuy", false) && p.optLong("autoBuyDone", 0) == 0 && p.optDouble("coMax", 0) > 0
                    && isAvail && ("restock".equals(kind) || "price".equals(kind)) && !AutoBuyer.busy(p.optString("id"))
                    && now - p.optLong("buyStart", 0) > 15 * 60_000L;
                if (autoBuy) {
                    String name0 = p.optString("name", ShopParser.host(url));
                    addHit(c, kind, why.toString().trim() + " → Auto-Kauf startet", name0, url, price, ShopParser.host(url), p.optString("img"), p.optString("id"), false);
                    discord(s, "🦊 **Auto-Kauf startet**\n" + name0 + (price > 0 ? " – " + money(price) : "") + "\n" + url);
                    p.put("buyStart", now);
                    markBuyStart(c, p.optString("id"), now);
                    AutoBuyer.start(c, p.optString("id"), name0, url, p.optDouble("coMax", 0), p.optString("img"));
                    p.put("lastAlert", now);
                } else {
                double coMax = -1;
                if (p.optBoolean("co", false) && !"drop".equals(kind) && now - p.optLong("coLast", 0) > 10 * 60_000L) {
                    coMax = p.optDouble("coMax", 0);
                    if (coMax <= 0 && target > 0) coMax = target + 15;
                    if (coMax < 0) coMax = 0;
                    p.put("coLast", now);
                }
                alert(c, s, kind, why.toString().trim(), name, name + (price > 0 ? " – " + money(price) : ""), url, price, ShopParser.host(url), p.optString("img"),
                    p.optString("id"), p.optBoolean("cart", true), p.optBoolean("loud", false) || coMax >= 0, p.optBoolean("fav", false), p.optBoolean("auto", false), coMax);
                }
            }

            if (!inDrop(p, now)) {
                if (amazon && p.optBoolean("eu", false)) euCompare(c, p, s);
                if (amazon && p.optBoolean("wh", false)) warehouse(c, p, s);
                if (s.optBoolean("idealo", true) && now - p.optLong("idLast", 0) > 6 * 3600_000L) idealo(p);
            }
        } catch (Exception e) {
            try {
                p.put("error", "Fehler: " + e.getMessage());
                log(p, false, "fehler", e.getMessage(), -1, "");
            } catch (Exception ignored) {
            }
        }
    }

    // ---------------- Drop-Modus ----------------

    public static boolean inDrop(JSONObject p, long now) {
        long at = p.optLong("dropAt", 0);
        if (at <= 0 || !p.optBoolean("on", true)) return false;
        return now >= at - 5 * 60_000L && now <= at + Math.max(5, p.optInt("dropLen", 30)) * 60_000L;
    }

    public static boolean anyDrop(Context c) {
        JSONArray list = arr(c, "products");
        long now = System.currentTimeMillis();
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.optJSONObject(i);
            if (p != null && inDrop(p, now)) return true;
        }
        return false;
    }

    // ---------------- idealo ----------------

    static void idealo(JSONObject p) {
        try {
            p.put("idLast", System.currentTimeMillis());
            String name = p.optString("name").replaceAll("[|\\[\\]()]", " ").trim();
            if (name.length() < 4) return;
            if (name.length() > 70) name = name.substring(0, 70);
            String url = "https://www.idealo.de/preisvergleich/MainSearchProductCategory.html?q=" + java.net.URLEncoder.encode(name, "UTF-8");
            Fetcher.Page pg = Fetcher.http(url, true);
            String html = pg.body;
            int i = html.indexOf("/preisvergleich/OffersOfProduct/");
            if (i < 0) {
                p.put("idPrice", -1);
                p.put("idUrl", url);
                return;
            }
            String link = ShopParser.first(html.substring(Math.max(0, i - 10)), "(/preisvergleich/OffersOfProduct/[^\"'\\s>]+)");
            String area = html.substring(i, Math.min(html.length(), i + 4000)).replaceAll("<[^>]+>", " ");
            double v = ShopParser.price(ShopParser.first(area, "(\\d{1,3}(?:\\.\\d{3})*,\\d{2})\\s*€"));
            p.put("idPrice", v);
            p.put("idUrl", link.isEmpty() ? url : "https://www.idealo.de" + link);
        } catch (Exception ignored) {
        }
    }

    // ---------------- Anmelde-Check ----------------

    static String accountUrl(String host) {
        if (host.startsWith("amazon.")) return "https://www." + host + "/gp/css/homepage.html";
        if (host.equals("mediamarkt.de")) return "https://www.mediamarkt.de/de/myaccount";
        if (host.equals("saturn.de")) return "https://www.saturn.de/de/myaccount";
        if (host.equals("otto.de")) return "https://www.otto.de/user/";
        if (host.endsWith("playstation.com")) return "https://direct.playstation.com/de-de/my-account";
        return null;
    }

    /** Prüft, ob du beim Shop noch angemeldet bist: s = ok / out / ? */
    public static JSONObject checkLogin(Context c, String host) {
        JSONObject r = new JSONObject();
        try {
            r.put("t", System.currentTimeMillis());
            String acc = accountUrl(host);
            if (acc == null) return r.put("s", "?").put("msg", "Für diesen Shop gibt es keinen Anmelde-Check");
            Fetcher.Page pg = Fetcher.http(acc, host.startsWith("amazon."));
            String fin = (pg.url == null ? "" : pg.url).toLowerCase(Locale.ROOT);
            String low = pg.body == null ? "" : pg.body.toLowerCase(Locale.ROOT);
            boolean loginPage = fin.contains("/ap/signin") || fin.contains("/login") || fin.contains("/signin") || fin.contains("/anmelden") || fin.contains("account.sony.com")
                || fin.contains("/auth") || fin.contains("/sso") || low.contains("type=\"password\"") || low.contains("type='password'");
            if (pg.code == 0 || pg.code >= 400 || ShopParser.looksBlocked(low)) r.put("s", "?").put("msg", pg.error != null ? pg.error : "Shop hat die Prüfung blockiert");
            else if (loginPage) r.put("s", "out").put("msg", "Nicht angemeldet");
            else r.put("s", "ok").put("msg", "Angemeldet");
            r.put("url", acc);
        } catch (Exception e) {
            try {
                r.put("s", "?").put("msg", e.getMessage());
            } catch (Exception ignored) {
            }
        }
        synchronized (LOCK_SAVE) {
            JSONObject all = obj(c, "logins");
            try {
                JSONObject old = all.optJSONObject(host);
                if (old != null && old.has("warned")) r.put("warned", old.optLong("warned"));
                all.put(host, r);
            } catch (Exception ignored) {
            }
            put(c, "logins", all);
        }
        return r;
    }

    /** Shops, bei denen Auto-Kauf oder Checkout eingeschaltet ist. */
    public static Set<String> buyHosts(Context c) {
        Set<String> hosts = new HashSet<>();
        JSONArray list = arr(c, "products");
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.optJSONObject(i);
            if (p != null && p.optBoolean("on", true) && (p.optBoolean("autoBuy", false) || p.optBoolean("co", false))) hosts.add(ShopParser.host(p.optString("url")));
        }
        return hosts;
    }

    /** Alle 6 Stunden (oder sofort mit force) prüfen und bei Abmeldung warnen. */
    public static JSONObject loginRoutine(Context c, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - prefs(c).getLong("loginLast", 0) < 6 * 3600_000L) return obj(c, "logins");
        prefs(c).edit().putLong("loginLast", now).apply();
        for (String h : buyHosts(c)) {
            JSONObject r = checkLogin(c, h);
            if ("out".equals(r.optString("s")) && (force || now - r.optLong("warned", 0) > 20 * 3600_000L)) {
                notifyHit(c, "🔑 Bei " + h + " abgemeldet", "Auto-Kauf/Checkout klappt so nicht. Bitte im Shop-Browser neu anmelden.", accountUrl(h), false, settings(c));
                synchronized (LOCK_SAVE) {
                    JSONObject all = obj(c, "logins");
                    try {
                        all.getJSONObject(h).put("warned", now);
                    } catch (Exception ignored) {
                    }
                    put(c, "logins", all);
                }
            }
        }
        return obj(c, "logins");
    }

    static final String[] EU = { "amazon.de", "amazon.fr", "amazon.it", "amazon.es", "amazon.nl" };
    static final String[] EU_NAME = { "🇩🇪 DE", "🇫🇷 FR", "🇮🇹 IT", "🇪🇸 ES", "🇳🇱 NL" };

    static long slowEvery(JSONObject s) {
        return Math.max(30, s.optInt("prodMin", 5)) * 60_000L;
    }

    /** Dasselbe Produkt auf Amazon in anderen EU-Ländern prüfen und das günstigste melden. */
    static void euCompare(Context c, JSONObject p, JSONObject s) throws Exception {
        long now = System.currentTimeMillis();
        if (now - p.optLong("euLast", 0) < slowEvery(s) - 15_000) return;
        p.put("euLast", now);
        String asin = ShopParser.asin(p.optString("url"));
        if (asin.isEmpty()) return;
        String own = ShopParser.host(p.optString("url"));
        JSONObject eu = new JSONObject();
        double best = -1;
        String bestC = "";
        for (int i = 0; i < EU.length; i++) {
            ShopParser.Info in;
            if (EU[i].equals(own)) {
                in = new ShopParser.Info();
                in.price = p.optDouble("price", -1);
                in.avail = p.optString("avail");
                in.seller = p.optString("seller");
            } else {
                Fetcher.Page pg = Fetcher.http("https://www." + EU[i] + "/dp/" + asin, true);
                in = ShopParser.parse(pg.body, pg.url.isEmpty() ? "https://www." + EU[i] : pg.url);
                ShopParser.amazonSeller(pg.body, in);
                Thread.sleep(1200);
            }
            if (p.optBoolean("amzOnly", false) && avail(in.avail) && !in.seller.isEmpty() && !lc(in.seller).contains("amazon")) in.avail = "out";
            eu.put(EU[i], new JSONObject().put("n", EU_NAME[i]).put("p", in.price).put("a", in.blocked ? "?" : in.avail).put("s", in.seller));
            if (avail(in.avail) && in.price > 0 && (best < 0 || in.price < best)) {
                best = in.price;
                bestC = EU[i];
            }
        }
        p.put("eu_p", eu);
        String prevBest = p.optString("euBest", "");
        double prevBestP = p.optDouble("euBestP", -1);
        p.put("euBest", bestC);
        p.put("euBestP", best);
        double base = avail(p.optString("avail")) ? p.optDouble("price", -1) : -1;
        double pct = p.optDouble("euPct", 5);
        double target = p.optDouble("target", 0);
        boolean cheaper = !bestC.isEmpty() && !bestC.equals(own) && (base <= 0 || best <= base * (1 - pct / 100.0)) && (target <= 0 || best <= target + 0.001);
        boolean isNew = !bestC.equals(prevBest) || prevBestP <= 0 || best < prevBestP - 0.009;
        if (cheaper && isNew) {
            int idx = java.util.Arrays.asList(EU).indexOf(bestC);
            String name = p.optString("name");
            String link = "https://www." + bestC + "/dp/" + asin;
            alert(c, s, "eu", "Günstiger in " + EU_NAME[idx] + "!", name, name + " – " + money(best) + (base > 0 ? " (hier " + money(base) + ")" : ""), link, best, bestC,
                p.optString("img"), p.optString("id"), true, p.optBoolean("loud", false), p.optBoolean("fav", false), false);
        }
    }

    /** Amazon Warehouse / Gebraucht: günstigstes Angebot aus der Angebotsliste. */
    static void warehouse(Context c, JSONObject p, JSONObject s) throws Exception {
        long now = System.currentTimeMillis();
        if (now - p.optLong("whLast", 0) < slowEvery(s) - 15_000) return;
        p.put("whLast", now);
        String asin = ShopParser.asin(p.optString("url"));
        String host = ShopParser.host(p.optString("url"));
        if (asin.isEmpty()) return;
        String filters = java.net.URLEncoder.encode("{\"all\":true,\"usedLikeNew\":true,\"usedVeryGood\":true,\"usedGood\":true,\"usedAcceptable\":true}", "UTF-8");
        Fetcher.Page pg = Fetcher.http("https://www." + host + "/gp/aod/ajax/?asin=" + asin + "&pc=dp&isonlyrenderofferlist=true&pageno=1&filters=" + filters, true);
        JSONObject best = WarehouseParser.best(pg.body);
        if (best == null) {
            Fetcher.Page pg2 = Fetcher.http("https://www." + host + "/gp/offer-listing/" + asin + "/?f_used=true", true);
            best = WarehouseParser.best(pg2.body);
        }
        double prev = p.optDouble("whPrice", -1);
        if (best == null) {
            p.put("whPrice", -1);
            p.put("whCond", "");
            return;
        }
        double wp = best.optDouble("price", -1);
        p.put("whPrice", wp);
        p.put("whCond", best.optString("cond"));
        p.put("whSeller", best.optString("seller"));
        double max = p.optDouble("whMax", 0);
        if (wp > 0 && (max <= 0 || wp <= max + 0.001) && (prev <= 0 || wp < prev - 0.009)) {
            String name = p.optString("name");
            alert(c, s, "warehouse", "Gebraucht/Warehouse: " + money(wp), name, name + " – " + best.optString("cond") + " · " + best.optString("seller"),
                "https://www." + host + "/dp/" + asin + "?aod=1", wp, host, p.optString("img"), p.optString("id"), false, p.optBoolean("loud", false), p.optBoolean("fav", false), false);
        }
    }

    // ---------------- Feeds ----------------

    static void checkFeed(Context c, JSONObject f, JSONArray keywords, JSONObject s) {
        try {
            f.put("lastCheck", System.currentTimeMillis());
            String url = f.optString("url");
            boolean page = "page".equals(f.optString("type"));
            Fetcher.Page pg = Fetcher.http(url, ShopParser.host(url).contains("amazon."));
            JSONArray items = page ? FeedParser.fromPage(pg.body, pg.url.isEmpty() ? url : pg.url) : FeedParser.parse(pg.body);
            if (items.length() == 0 && (page || s.optBoolean("browserFallback", true))) {
                Fetcher.Page b = Fetcher.browser(c, url, page ? 6000 : 1500, 30000);
                JSONArray i2 = page ? FeedParser.fromPage(b.body, url) : FeedParser.parse(b.body);
                if (i2.length() > 0) {
                    items = i2;
                    pg = b;
                }
            }
            if (items.length() == 0) {
                f.put("error", pg.error != null ? pg.error : page ? "Keine Produkte auf der Seite erkannt" : "Keine Einträge gefunden");
                return;
            }
            f.put("error", "");
            f.put("count", items.length());

            String fid = f.optString("id");
            JSONObject seenAll = obj(c, "seen");
            JSONArray seenArr = seenAll.optJSONArray(fid);
            boolean first = seenArr == null;
            Set<String> seen = new HashSet<>();
            if (seenArr != null) for (int i = 0; i < seenArr.length(); i++) seen.add(seenArr.optString(i));

            int alerts = 0;
            for (int i = items.length() - 1; i >= 0; i--) {
                JSONObject it = items.optJSONObject(i);
                String g = it.optString("guid");
                if (seen.contains(g)) continue;
                seen.add(g);
                if (seenArr == null) seenArr = new JSONArray();
                seenArr.put(g);
                if (first) continue; // beim ersten Lesen nicht alles auf einmal melden
                JSONObject kw = match(keywords, it, fid);
                boolean all = f.optBoolean("all", page);
                if (kw == null && !all) continue;
                if (alerts >= 8) continue;
                alerts++;
                String title = kw != null ? "🔔 " + kw.optString("q") : (page ? "🆕 Neu bei " : "🆕 ") + f.optString("name");
                double price = it.optDouble("price", -1);
                String text = it.optString("title") + (price > 0 ? " – " + money(price) : "");
                String link = it.optString("link");
                alert(c, s, "feed", title, it.optString("title"), text, link, price, it.optString("shop").isEmpty() ? f.optString("name") : it.optString("shop"), it.optString("img"),
                    kw != null ? kw.optString("id") : fid, false, kw != null ? kw.optBoolean("loud", false) : f.optBoolean("loud", false),
                    kw != null ? kw.optBoolean("important", false) : f.optBoolean("important", false), kw != null && kw.optBoolean("auto", false));
            }
            if (seenArr != null) {
                while (seenArr.length() > 800) seenArr.remove(0);
                seenAll.put(fid, seenArr);
                put(c, "seen", seenAll);
            }
            JSONObject fi = obj(c, "feedItems");
            JSONArray keep = new JSONArray();
            for (int i = 0; i < Math.min(40, items.length()); i++) keep.put(items.opt(i));
            fi.put(fid, keep);
            put(c, "feedItems", fi);
        } catch (Exception e) {
            try {
                f.put("error", "Fehler: " + e.getMessage());
            } catch (Exception ignored) {
            }
        }
    }

    // ---------------- Melden ----------------

    /** Ruhezeit: zwischen quietFrom und quietTo nur wichtige Treffer melden. */
    public static boolean quietNow(JSONObject s) {
        if (s == null || !s.optBoolean("quietOn", false)) return false;
        int from = mins(s.optString("quietFrom", "22:00")), to = mins(s.optString("quietTo", "07:00"));
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int now = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
        if (from == to) return false;
        return from < to ? now >= from && now < to : now >= from || now < to;
    }

    static int mins(String hhmm) {
        try {
            String[] a = hhmm.split(":");
            return Integer.parseInt(a[0].trim()) * 60 + Integer.parseInt(a[1].trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static void alert(Context c, JSONObject s, String kind, String title, String name, String text, String url, double price, String shop, String img, String ref,
                      boolean cart, boolean loud, boolean important, boolean auto) {
        alert(c, s, kind, title, name, text, url, price, shop, img, ref, cart, loud, important, auto, -1);
    }

    /** coMax >= 0: Checkout-Assistent anbieten bzw. starten (0 = ohne Preislimit). */
    static void alert(Context c, JSONObject s, String kind, String title, String name, String text, String url, double price, String shop, String img, String ref,
                      boolean cart, boolean loud, boolean important, boolean auto, double coMax) {
        boolean quiet = quietNow(s) && !important;
        addHit(c, kind, title, name, url, price, shop, img, ref, quiet);
        if (coMax >= 0 && appVisible && !CheckoutActivity.open) {
            try {
                c.startActivity(CheckoutActivity.intent(c, url, coMax));
                auto = false;
            } catch (Exception ignored) {
            }
        }
        if (!quiet) {
            if (loud) notifyAlarm(c, title, text, url, cart, coMax);
            else notifyHit(c, title, text, url, cart, s, coMax);
            discord(s, "🦊 **" + title + "**\n" + text + "\n" + url);
            if (auto && appVisible) openLink(c, url, cart);
        }
    }

    /**
     * Suchbegriffe: alle Wörter müssen vorkommen, "-wort" schließt aus, "a|b" heißt a oder b.
     * Beispiel: "ps5 pro -controller -hülle"
     */
    public static JSONObject match(JSONArray keywords, JSONObject it, String feedId) {
        String hay = (it.optString("title") + " " + it.optString("shop") + " " + it.optString("desc")).toLowerCase(Locale.GERMANY);
        String titleShop = (it.optString("title") + " " + it.optString("shop")).toLowerCase(Locale.GERMANY);
        for (int i = 0; i < keywords.length(); i++) {
            JSONObject k = keywords.optJSONObject(i);
            if (k == null || !k.optBoolean("on", true)) continue;
            String feeds = k.optString("feeds", "");
            if (!feeds.isEmpty() && !("," + feeds + ",").contains("," + feedId + ",")) continue;
            if (wordsMatch(k.optString("q"), k.optBoolean("desc", false) ? hay : titleShop)) {
                double max = k.optDouble("max", 0);
                double price = it.optDouble("price", -1);
                if (max > 0 && price > 0 && price > max + 0.001) continue;
                return k;
            }
        }
        return null;
    }

    public static boolean wordsMatch(String q, String hay) {
        String[] parts = q.toLowerCase(Locale.GERMANY).trim().split("\\s+");
        boolean any = false;
        for (String w : parts) {
            if (w.isEmpty()) continue;
            if (w.startsWith("-") && w.length() > 1) {
                if (hay.contains(w.substring(1))) return false;
                continue;
            }
            boolean ok = false;
            for (String alt : w.split("\\|")) if (!alt.isEmpty() && hay.contains(alt)) ok = true;
            if (!ok) return false;
            any = true;
        }
        return any;
    }

    // ---------------- Treffer, Meldungen, Öffnen ----------------

    static void addHit(Context c, String kind, String title, String name, String url, double price, String shop, String img, String ref) {
        addHit(c, kind, title, name, url, price, shop, img, ref, false);
    }

    static void addHit(Context c, String kind, String title, String name, String url, double price, String shop, String img, String ref, boolean quiet) {
        try {
            JSONArray hits = arr(c, "hits");
            JSONObject h = new JSONObject();
            h.put("t", System.currentTimeMillis());
            h.put("kind", kind);
            h.put("title", title);
            h.put("name", name);
            h.put("url", url);
            h.put("price", price);
            h.put("shop", shop);
            h.put("img", img);
            h.put("ref", ref);
            if (quiet) h.put("quiet", true);
            JSONArray out = new JSONArray();
            out.put(h);
            for (int i = 0; i < hits.length() && out.length() < 200; i++) out.put(hits.opt(i));
            put(c, "hits", out);
        } catch (Exception ignored) {
        }
    }

    static String money(double v) {
        NumberFormat nf = NumberFormat.getCurrencyInstance(Locale.GERMANY);
        return nf.format(v);
    }

    public static void channels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CH_HIT) == null) {
            NotificationChannel ch = new NotificationChannel(CH_HIT, "Treffer (mit Ton)", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Restock, Zielpreis und Keyword-Treffer");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[] { 0, 300, 150, 300, 150, 600 });
            ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CH_QUIET) == null) {
            NotificationChannel ch = new NotificationChannel(CH_QUIET, "Treffer (leise)", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CH_ALARM) == null) {
            NotificationChannel ch = new NotificationChannel(CH_ALARM, "Lauter Alarm", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Klingelt wie ein Wecker, bis du reagierst");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[] { 0, 800, 400, 800, 400, 800 });
            ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            ch.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(MonitorService.CH) == null) {
            NotificationChannel ch = new NotificationChannel(MonitorService.CH, "Überwachung läuft", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    public static boolean notificationsAllowed(Context c) {
        return NotificationManagerCompat.from(c).areNotificationsEnabled();
    }

    static int nid = (int) (System.currentTimeMillis() % 100000);

    public static boolean notifyHit(Context c, String title, String text, String url, boolean cart, JSONObject s) {
        return notifyHit(c, title, text, url, cart, s, -1);
    }

    public static boolean notifyHit(Context c, String title, String text, String url, boolean cart, JSONObject s, double coMax) {
        try {
            channels(c);
            if (!notificationsAllowed(c)) return false;
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            int id = ++nid;
            Intent open = linkIntent(c, url, false);
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, s != null && !s.optBoolean("sound", true) ? CH_QUIET : CH_HIT)
                .setSmallIcon(android.R.drawable.stat_notify_more)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setAutoCancel(true)
                .setColor(0xFFF28C28);
            if (coMax >= 0) {
                PendingIntent co = PendingIntent.getActivity(c, id * 3 + 50000, CheckoutActivity.intent(c, url, coMax), flags);
                b.setContentIntent(co);
                b.addAction(0, "🛒 Checkout", co);
            } else if (open != null) b.setContentIntent(PendingIntent.getActivity(c, id * 3, open, flags));
            Intent cartI = cart ? linkIntent(c, url, true) : null;
            if (cartI != null && ShopParser.host(url).contains("amazon.")) b.addAction(0, "🛒 Warenkorb", PendingIntent.getActivity(c, id * 3 + 1, cartI, flags));
            Intent app = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            if (app != null) b.addAction(0, "🦊 App", PendingIntent.getActivity(c, id * 3 + 2, app, flags));
            NotificationManagerCompat.from(c).notify(id, b.build());
            return true;
        } catch (SecurityException e) {
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** Lauter Alarm: Vollbild (wenn erlaubt) und Ton, der sich wiederholt, bis du reagierst. */
    public static boolean notifyAlarm(Context c, String title, String text, String url, boolean cart) {
        return notifyAlarm(c, title, text, url, cart, -1);
    }

    public static boolean notifyAlarm(Context c, String title, String text, String url, boolean cart, double coMax) {
        try {
            channels(c);
            if (!notificationsAllowed(c)) return false;
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            Intent full = new Intent(c, AlarmActivity.class);
            full.putExtra("title", title).putExtra("text", text).putExtra("url", url).putExtra("cart", cart).putExtra("coMax", coMax);
            full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 4242, full, flags);
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, CH_ALARM)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("⏰ " + title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setColor(0xFFF05A28)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .setTimeoutAfter(3 * 60_000L);
            Intent open = linkIntent(c, url, false);
            if (open != null) b.addAction(0, "Öffnen", PendingIntent.getActivity(c, 4243, open, flags));
            android.app.Notification n = b.build();
            n.flags |= android.app.Notification.FLAG_INSISTENT;
            NotificationManagerCompat.from(c).notify(ALARM_ID, n);
            if (appVisible && !CheckoutActivity.open) {
                try {
                    c.startActivity(full);
                } catch (Exception ignored) {
                }
            }
            return true;
        } catch (Exception e) {
            return notifyHit(c, title, text, url, cart, null, coMax);
        }
    }

    public static void stopAlarm(Context c) {
        try {
            NotificationManagerCompat.from(c).cancel(ALARM_ID);
        } catch (Exception ignored) {
        }
    }

    /** Amazon: Warenkorb-Link (offizielles „In den Einkaufswagen“-Formular), sonst die Produktseite. */
    public static String cartUrl(String url) {
        String host = ShopParser.host(url);
        String asin = ShopParser.asin(url);
        if (host.contains("amazon.") && !asin.isEmpty()) return "https://www." + host + "/gp/aws/cart/add.html?ASIN.1=" + asin + "&Quantity.1=1";
        return url;
    }

    static final String AMAZON_APP = "com.amazon.mShop.android.shopping";

    static Intent linkIntent(Context c, String url, boolean cart) {
        if (url == null || url.isEmpty()) return null;
        String u = cart ? cartUrl(url) : url;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        JSONObject s = settings(c);
        PackageManager pm = c.getPackageManager();
        String pkg = "";
        if (s.optBoolean("amazonApp", false) && ShopParser.host(url).contains("amazon.") && !cart) pkg = AMAZON_APP;
        else pkg = s.optString("browser", "");
        if (!pkg.isEmpty()) {
            Intent t = new Intent(i).setPackage(pkg);
            if (t.resolveActivity(pm) != null) return t;
        }
        return i;
    }

    public static boolean openLink(Context c, String url, boolean cart) {
        try {
            Intent i = linkIntent(c, url, cart);
            if (i == null) return false;
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(cart ? cartUrl(url) : url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    public static void discord(JSONObject s, String text) {
        String hook = s == null ? "" : s.optString("discord", "");
        if (!hook.startsWith("https://discord.com/api/webhooks/") && !hook.startsWith("https://discordapp.com/api/webhooks/")) return;
        new Thread(() -> discordNow(hook, text)).start();
    }

    public static String discordNow(String hook, String text) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(hook).openConnection();
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setConnectTimeout(15000);
            con.setReadTimeout(15000);
            con.setRequestProperty("Content-Type", "application/json");
            byte[] body = new JSONObject().put("content", text.length() > 1900 ? text.substring(0, 1900) : text).put("username", "Fox Dealz").toString().getBytes("UTF-8");
            try (OutputStream os = con.getOutputStream()) {
                os.write(body);
            }
            int code = con.getResponseCode();
            return code >= 200 && code < 300 ? "ok" : "HTTP " + code;
        } catch (Exception e) {
            return e.getMessage();
        } finally {
            if (con != null) con.disconnect();
        }
    }
}
