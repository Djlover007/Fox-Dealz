package de.fox.dealz;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Liest eine PlayStation-Übersichtsseite (z. B. „Alle PS5 kaufen“) und sammelt die Produkte. */
public class PsCatalog {
    static final Pattern A = Pattern.compile("<a\\b[^>]*href=[\"']([^\"'#]+)[\"'][^>]*>([\\s\\S]{0,4000}?)</a>", Pattern.CASE_INSENSITIVE);
    static final Pattern SKU = Pattern.compile("(PSD\\d{3}-[A-Z0-9_]+-[A-Z0-9]+|\\b\\d{10}\\b)");

    public static JSONObject scan(Context c, String url) {
        JSONObject r = new JSONObject();
        JSONArray items = new JSONArray();
        String err = "", dbg = "";
        try {
            Fetcher.Page pg = Fetcher.http(url, false);
            items = extract(pg.body, pg.url == null || pg.url.isEmpty() ? url : pg.url);
            dbg = "Direkt: " + (pg.body == null ? 0 : pg.body.length() / 1024) + " KB" + (pg.error != null ? " (" + pg.error + ")" : "");
            if (items.length() == 0) {
                Fetcher.Page b = Fetcher.browser(c, url, 12000, 40000);
                items = extract(b.body, url);
                dbg += " · Browser: " + (b.body == null ? 0 : b.body.length() / 1024) + " KB" + (b.body != null && b.body.contains("/product/") ? ", Produktlinks da" : ", keine Produktlinks");
                if (items.length() == 0) err = b.error != null ? b.error : (pg.error != null ? pg.error : "Keine Produkte auf der Seite erkannt");
            }
        } catch (Throwable e) {
            err = "Fehler: " + e.getClass().getSimpleName();
        }
        try {
            r.put("items", items);
            r.put("error", err);
            r.put("debug", dbg);
        } catch (Exception ignored) {
        }
        return r;
    }

    static final Pattern PROD_URL = Pattern.compile("(?:https?://(?:www\\.|direct\\.)?playstation\\.com)?(/[a-z]{2}-[a-z]{2}/[a-z0-9-]+(?:/[a-z0-9-]+)*/product/[a-z0-9-]+/?)", Pattern.CASE_INSENSITIVE);
    static final Pattern GROUP_URL = Pattern.compile("(?:https?://(?:www\\.)?playstation\\.com)?(/[a-z]{2}-[a-z]{2}/ps5/[a-z0-9-]*(?:console|bundle|edition|portal|dualsense|controller|pro)[a-z0-9-]*/?)(?=[\"'?#\\s])", Pattern.CASE_INSENSITIVE);

    /** Produktseiten stehen auf playstation.com als …/ps5/<gruppe>/product/<name>/ – im HTML oder in eingebetteten Daten. */
    static void byUrlPattern(String html, String base, JSONArray out, Set<String> seen) {
        String h = html.replace("\\/", "/").replace("\\u002F", "/").replace("&#x2F;", "/");
        java.util.TreeMap<Integer, Integer> starts = new java.util.TreeMap<>();
        for (Pattern pat : new Pattern[] { PROD_URL, GROUP_URL }) {
            Matcher x = pat.matcher(h);
            while (x.find()) starts.put(x.start(), x.end());
        }
        for (Pattern pat : new Pattern[] { PROD_URL, GROUP_URL }) {
            Matcher m = pat.matcher(h);
            while (m.find() && out.length() < 150) {
                String p = m.group(1);
                if (!p.endsWith("/")) p = p + "/";
                if (p.contains("shop-all")) continue;
                String abs = "https://www.playstation.com" + p;
                if (!seen.add(abs)) continue;
                int at = m.start();
                java.util.Map.Entry<Integer, Integer> pe = starts.lowerEntry(at);
                Integer next = starts.higherKey(at);
                int from = at, to = Math.min(next == null ? h.length() : next, Math.min(h.length(), m.end() + 1500));
                String around = h.substring(from, Math.max(from, to));
                String title = "";
                Matcher a = Pattern.compile("<a\\b[^>]*href=[\"'][^\"']*" + Pattern.quote(p.substring(0, p.length() - 1)) + "/?[\"'][^>]*>([\\s\\S]{0,3000}?)</a>", Pattern.CASE_INSENSITIVE).matcher(h);
                if (a.find()) {
                    title = clean(a.group(1));
                    if (title.length() < 6) {
                        String t2 = ShopParser.first(a.group(0), "(?:title|aria-label|alt)=[\"']([^\"']{6,})[\"']");
                        if (!t2.isEmpty()) title = ShopParser.decode(t2);
                    }
                }
                title = trimTitle(title);
                if (title.length() < 6 || title.length() > 200) title = fromSlug(p);
                double price = ShopParser.price(ShopParser.first(clean(around), "(\\d[\\d.,]*\\s*€|€\\s*\\d[\\d.,]*)"));
                Matcher sk = SKU.matcher(around);
                String img = ShopParser.first(around, "<img[^>]*src=[\"'](https?:[^\"']+)[\"']");
                try {
                    out.put(new JSONObject().put("title", title).put("link", abs).put("price", price).put("img", img).put("sku", sk.find() ? sk.group(1) : "").put("avail", "?"));
                } catch (Exception ignored) {
                }
            }
        }
    }

    static String fromSlug(String p) {
        String[] seg = p.replaceAll("/+$", "").split("/");
        String last = seg[seg.length - 1];
        String group = seg.length >= 3 && "product".equals(seg[seg.length - 2]) ? seg[seg.length - 3] : "";
        String t = cap(last);
        if (!group.isEmpty()) t = cap(group.replace("model-group-slim", "").replace("console", "konsole")) + " – " + t;
        return t.replace("Ps5", "PS5").replace("Ps ", "PS ").trim();
    }

    static String cap(String slug) {
        StringBuilder b = new StringBuilder();
        for (String w : slug.split("-")) {
            if (w.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    static String trimTitle(String title) {
        return title.replaceAll("\\s*(€\\s*)?\\d[\\d.,]*\\s*(€|EUR).*$", "").replaceAll("(?i)\\s*(in den warenkorb|jetzt kaufen|zurzeit nicht verfügbar|kommt bald|mehr erfahren|angebot)\\s*$", "").trim();
    }

    public static JSONArray extract(String html, String base) {
        JSONArray out = new JSONArray();
        if (html == null || html.isEmpty()) return out;
        Set<String> seen = new HashSet<>();
        byUrlPattern(html, base, out, seen);
        if (out.length() > 0) return out;
        String baseHost = ShopParser.host(base);
        String basePath = path(base);
        Matcher a = A.matcher(html);
        while (a.find() && out.length() < 120) {
            String href = ShopParser.decode(a.group(1)).trim();
            if (href.startsWith("javascript") || href.startsWith("mailto")) continue;
            String abs;
            try {
                abs = new java.net.URL(new java.net.URL(base), href).toString();
            } catch (Exception e) {
                continue;
            }
            String h = ShopParser.host(abs);
            if (!h.endsWith("playstation.com")) continue;
            String p = path(abs);
            if (p.equals(basePath) || p.contains("shop-all") || p.contains("/support") || p.contains("/legal") || p.contains("/games/")) continue;
            String[] seg = p.split("/");
            int n = 0;
            for (String s : seg) if (!s.isEmpty()) n++;
            if (n < 3) continue;
            String inner = a.group(2);
            String around = html.substring(Math.max(0, a.start() - 1500), Math.min(html.length(), a.end() + 1500));
            double price = ShopParser.price(ShopParser.first(around.replaceAll("<[^>]+>", " "), "(\\d[\\d.,]*\\s*€|€\\s*\\d[\\d.,]*)"));
            Matcher sk = SKU.matcher(around);
            String sku = sk.find() ? sk.group(1) : "";
            boolean product = price > 0 || !sku.isEmpty() || h.startsWith("direct.");
            if (!product) continue;
            String title = clean(inner);
            if (title.length() < 6) {
                String t2 = ShopParser.first(a.group(0), "(?:title|aria-label)=[\"']([^\"']{6,})[\"']");
                if (!t2.isEmpty()) title = ShopParser.decode(t2);
            }
            if (title.length() < 6) {
                String alt = ShopParser.first(inner, "alt=[\"']([^\"']{6,})[\"']");
                if (!alt.isEmpty()) title = ShopParser.decode(alt);
            }
            title = title.replaceAll("\\s*(€\\s*)?\\d[\\d.,]*\\s*(€|EUR).*$", "").replaceAll("(?i)\\s*(in den warenkorb|jetzt kaufen|zurzeit nicht verfügbar|kommt bald|mehr erfahren).*$", "").trim();
            if (title.length() < 6 || title.length() > 200) continue;
            String key = abs.split("[?#]")[0];
            if (!seen.add(key)) continue;
            String low = clean(around).toLowerCase(java.util.Locale.ROOT);
            String avail = "?";
            if (low.contains("nicht verfügbar") || low.contains("ausverkauft") || low.contains("nicht vorrätig") || low.contains("kommt bald")) avail = "out";
            else if (low.contains("in den warenkorb") || low.contains("jetzt kaufen")) avail = "in";
            String img = ShopParser.first(inner, "<img[^>]*src=[\"'](https?:[^\"']+)[\"']");
            try {
                out.put(new JSONObject().put("title", title).put("link", key).put("price", price).put("img", img).put("sku", sku).put("avail", avail));
            } catch (Exception ignored) {
            }
        }
        if (out.length() == 0) {
            JSONArray f = FeedParser.fromPage(html, base);
            for (int i = 0; i < f.length(); i++) {
                JSONObject j = f.optJSONObject(i);
                if (j == null) continue;
                try {
                    out.put(new JSONObject().put("title", j.optString("title")).put("link", j.optString("link")).put("price", j.optDouble("price", 0)).put("img", j.optString("img")).put("sku", "").put("avail", "?"));
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    static String path(String u) {
        try {
            String p = new java.net.URL(u).getPath();
            return p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
        } catch (Exception e) {
            return "";
        }
    }

    static String clean(String s) {
        if (s == null) return "";
        s = s.replaceAll("<(script|style)[\\s\\S]*?</\\1>", " ");
        return ShopParser.decode(s.replaceAll("<[^>]+>", " ")).replaceAll("\\s+", " ").trim();
    }
}
