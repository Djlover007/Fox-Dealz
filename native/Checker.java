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
    static final Object LOCK = new Object();
    static final Object LOCK_SAVE = new Object();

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
            } catch (Exception e) {
                status = "Fehler: " + e.getMessage();
            } finally {
                running = false;
                if (status.startsWith("Prüfe") || status.startsWith("Lese")) status = "";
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
                    for (String k : new String[] { "price", "currency", "avail", "lastCheck", "lastOk", "error", "hist", "how", "fails", "lastAlert" })
                        if (p.has(k)) o.put(k, p.get(k));
                        else o.remove(k);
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
        ShopParser.Info info = null;
        String err = null;
        String finalUrl = url;
        boolean amazon = ShopParser.host(url).contains("amazon.");
        if (!"browser".equals(mode)) {
            Fetcher.Page pg = Fetcher.http(url, amazon);
            info = ShopParser.parse(pg.body, pg.url.isEmpty() ? url : pg.url);
            finalUrl = pg.url.isEmpty() ? url : pg.url;
            if (pg.error != null && !info.useful()) err = pg.error;
            if (amazon && !info.useful() && !info.blocked) {
                Fetcher.Page m = Fetcher.http(url, false);
                ShopParser.Info i2 = ShopParser.parse(m.body, url);
                if (i2.useful()) info = i2;
            }
        }
        if ((info == null || !info.useful()) && ("browser".equals(mode) || browserFallback)) {
            Fetcher.Page pg = Fetcher.browser(c, url, 5000, 35000);
            ShopParser.Info i2 = ShopParser.parse(pg.body, url);
            if (i2.useful() || info == null) {
                info = i2;
                info.how = (info.how.isEmpty() ? "seite" : info.how) + "+browser";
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

    static void checkProduct(Context c, JSONObject p, JSONObject s) {
        try {
            long now = System.currentTimeMillis();
            p.put("lastCheck", now);
            String url = p.optString("url");
            ShopParser.Info info = fetchInfo(c, url, p.optString("mode", "auto"), s.optBoolean("browserFallback", true));
            if (!info.useful()) {
                String why = info.how.startsWith("fehler:") ? info.how.substring(7) : "";
                if (why.equals("blockiert")) why = "Shop blockt den Abruf (Captcha/Bot-Schutz)";
                else if (why.equals("nichts")) why = "Preis und Lager nicht gefunden";
                p.put("error", why);
                p.put("fails", p.optInt("fails") + 1);
                return;
            }
            p.put("error", "");
            p.put("fails", 0);
            p.put("lastOk", now);
            p.put("how", info.how);
            if (p.optString("name").isEmpty() && !info.name.isEmpty()) p.put("name", info.name);
            if (p.optString("img").isEmpty() && !info.img.isEmpty()) p.put("img", info.img);

            double prevPrice = p.optDouble("price", -1);
            String prevAvail = p.optString("avail", "");
            double price = info.price > 0 ? info.price : prevPrice;
            String av = info.avail;
            p.put("price", price);
            p.put("currency", info.currency);
            p.put("avail", av);

            // Preisverlauf: neuer Punkt bei Änderung, sonst höchstens alle 6 Stunden
            JSONArray hist = p.optJSONArray("hist");
            if (hist == null) hist = new JSONArray();
            JSONArray last = hist.length() > 0 ? hist.optJSONArray(hist.length() - 1) : null;
            boolean changed = last == null || Math.abs(last.optDouble(1, -1) - price) > 0.001 || !av.equals(last.optString(2));
            if (changed || now - last.optLong(0) > 6 * 3600_000L) {
                hist.put(new JSONArray().put(now).put(price).put(av));
                while (hist.length() > 400) hist.remove(0);
            }
            p.put("hist", hist);

            // Treffer?
            StringBuilder why = new StringBuilder();
            String kind = "";
            boolean isAvail = avail(av);
            if (p.optBoolean("restock", true) && "out".equals(prevAvail) && isAvail) {
                why.append("pre".equals(av) ? "Vorbestellbar! " : "Wieder lieferbar! ");
                kind = "restock";
            }
            double target = p.optDouble("target", 0);
            if (target > 0 && price > 0 && price <= target + 0.001 && !"out".equals(av)) {
                boolean before = prevPrice > 0 && prevPrice <= target + 0.001 && !"out".equals(prevAvail) && !prevAvail.isEmpty();
                if (!before) {
                    why.append("Zielpreis erreicht! ");
                    if (kind.isEmpty()) kind = "price";
                }
            }
            if (p.optBoolean("drop", false) && prevPrice > 0 && price > 0 && price < prevPrice - 0.009 && !"out".equals(av)) {
                why.append("Preis gesunken (vorher ").append(money(prevPrice)).append(") ");
                if (kind.isEmpty()) kind = "drop";
            }
            if (why.length() > 0) {
                p.put("lastAlert", now);
                String title = why.toString().trim();
                String name = p.optString("name", ShopParser.host(url));
                String text = name + (price > 0 ? " – " + money(price) : "");
                boolean cart = p.optBoolean("cart", true);
                addHit(c, kind, title, name, url, price, ShopParser.host(url), p.optString("img"), p.optString("id"));
                notifyHit(c, title, text, url, cart, s);
                discord(s, "🦊 **" + title + "**\n" + text + "\n" + url);
                if (p.optBoolean("auto", false) && appVisible) openLink(c, url, cart);
            }
        } catch (Exception e) {
            try {
                p.put("error", "Fehler: " + e.getMessage());
            } catch (Exception ignored) {
            }
        }
    }

    // ---------------- Feeds ----------------

    static void checkFeed(Context c, JSONObject f, JSONArray keywords, JSONObject s) {
        try {
            f.put("lastCheck", System.currentTimeMillis());
            String url = f.optString("url");
            Fetcher.Page pg = Fetcher.http(url, false);
            JSONArray items = FeedParser.parse(pg.body);
            if (items.length() == 0 && s.optBoolean("browserFallback", true)) {
                Fetcher.Page b = Fetcher.browser(c, url, 1500, 25000);
                JSONArray i2 = FeedParser.parse(b.body);
                if (i2.length() > 0) {
                    items = i2;
                    pg = b;
                }
            }
            if (items.length() == 0) {
                f.put("error", pg.error != null ? pg.error : "Keine Einträge gefunden");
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
                boolean all = f.optBoolean("all", false);
                if (kw == null && !all) continue;
                if (alerts >= 8) continue;
                alerts++;
                String title = kw != null ? "🔔 " + kw.optString("q") : "🆕 " + f.optString("name");
                double price = it.optDouble("price", -1);
                String text = it.optString("title") + (price > 0 ? " – " + money(price) : "");
                String link = it.optString("link");
                addHit(c, "feed", title, it.optString("title"), link, price, it.optString("shop").isEmpty() ? f.optString("name") : it.optString("shop"), it.optString("img"), kw != null ? kw.optString("id") : fid);
                notifyHit(c, title, text, link, false, s);
                discord(s, "🦊 **" + title + "**\n" + text + "\n" + link);
                if (kw != null && kw.optBoolean("auto", false) && appVisible) openLink(c, link, false);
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
            if (open != null) b.setContentIntent(PendingIntent.getActivity(c, id * 3, open, flags));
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
