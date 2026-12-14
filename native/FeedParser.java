package de.fox.dealz;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Liest RSS- und Atom-Feeds (z. B. mydealz) in eine einfache Liste. */
public class FeedParser {

    static final Pattern ITEM = Pattern.compile("<(item|entry)\\b[^>]*>([\\s\\S]*?)</\\1>", Pattern.CASE_INSENSITIVE);

    public static JSONArray parse(String xml) {
        JSONArray out = new JSONArray();
        if (xml == null) return out;
        Matcher m = ITEM.matcher(xml);
        while (m.find() && out.length() < 150) {
            String it = m.group(2);
            try {
                JSONObject o = new JSONObject();
                String title = text(tag(it, "title"));
                String link = text(tag(it, "link"));
                if (link.isEmpty()) link = ShopParser.first(it, "<link[^>]*href=[\"']([^\"']+)[\"']");
                String guid = text(tag(it, "guid"));
                if (guid.isEmpty()) guid = text(tag(it, "id"));
                if (guid.isEmpty()) guid = link.isEmpty() ? title : link;
                String desc = text(tag(it, "description"));
                if (desc.isEmpty()) desc = text(tag(it, "summary"));
                if (desc.isEmpty()) desc = text(tag(it, "content"));
                // mydealz / Pepper: <pepper:merchant name="Amazon" price="12,99€" />
                String merchant = ShopParser.decode(ShopParser.first(it, "<pepper:merchant[^>]*name=[\"']([^\"']*)[\"']"));
                double price = ShopParser.price(ShopParser.first(it, "<pepper:merchant[^>]*price=[\"']([^\"']*)[\"']"));
                if (price <= 0) price = ShopParser.price(ShopParser.first(title, "(?:für|ab|nur|for)\\s*(?:€\\s*)?(\\d[\\d.,]*)\\s*(?:€|eur)"));
                if (price <= 0) price = ShopParser.price(ShopParser.first(title, "(\\d[\\d.,]*)\\s*€"));
                String img = ShopParser.first(it, "<media:content[^>]*url=[\"']([^\"']+)[\"']");
                if (img.isEmpty()) img = ShopParser.first(it, "<enclosure[^>]*url=[\"']([^\"']+)[\"']");
                if (img.isEmpty()) img = ShopParser.first(ShopParser.decode(it), "<img[^>]*src=[\"'](https?:[^\"']+)[\"']");
                o.put("title", title);
                o.put("link", link);
                o.put("guid", guid);
                o.put("desc", desc.length() > 400 ? desc.substring(0, 400) : desc);
                o.put("shop", merchant);
                o.put("price", price);
                o.put("img", ShopParser.decode(img));
                o.put("date", text(tag(it, "pubDate")).isEmpty() ? text(tag(it, "updated")) : text(tag(it, "pubDate")));
                if (!title.isEmpty()) out.put(o);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    static final Pattern A = Pattern.compile("<a\\b[^>]*href=[\"']([^\"'#]+)[\"'][^>]*>([\\s\\S]{0,1500}?)</a>", Pattern.CASE_INSENSITIVE);
    static final Pattern PRODUCT_LINK = Pattern.compile("(/dp/[A-Z0-9]{10}|/p/|/product/|/produkt/|/artikel/|/item/|/itm/|-p-|/pd/|/de/product|/shop/|\\.html$|/[0-9]{6,})", Pattern.CASE_INSENSITIVE);

    /** Shop-Suchseite oder Kategorie: Produkte (Link + Name + Preis) einsammeln. */
    public static JSONArray fromPage(String html, String base) {
        JSONArray out = new JSONArray();
        if (html == null) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        // 1) schema.org ItemList
        Matcher m = ShopParser.LD.matcher(html);
        while (m.find()) {
            try {
                Object o = new org.json.JSONTokener(m.group(1).trim()).nextValue();
                collectList(o, out, seen, base, 0);
            } catch (Exception ignored) {
            }
        }
        if (out.length() >= 3) return out;
        // 2) Links mit Produkt-Muster
        boolean amazon = ShopParser.host(base).contains("amazon.");
        Matcher a = A.matcher(html);
        while (a.find() && out.length() < 80) {
            String href = ShopParser.decode(a.group(1)).trim();
            if (href.startsWith("javascript") || href.startsWith("mailto")) continue;
            String abs;
            try {
                abs = new java.net.URL(new java.net.URL(base), href).toString();
            } catch (Exception e) {
                continue;
            }
            if (!ShopParser.host(abs).equals(ShopParser.host(base))) continue;
            if (!PRODUCT_LINK.matcher(abs.split("\\?")[0]).find()) continue;
            String inner = a.group(2);
            String title = text(inner);
            if (title.length() < 12) {
                String t2 = ShopParser.first(a.group(0), "(?:title|aria-label)=[\"']([^\"']{12,})[\"']");
                if (!t2.isEmpty()) title = ShopParser.decode(t2);
            }
            if (title.length() < 12 || title.length() > 220) continue;
            String key = amazon && !ShopParser.asin(abs).isEmpty() ? ShopParser.asin(abs) : abs.split("\\?")[0];
            if (!seen.add(key)) continue;
            try {
                String img = ShopParser.first(inner, "<img[^>]*src=[\"'](https?:[^\"']+)[\"']");
                double price = ShopParser.price(ShopParser.first(html.substring(a.end(), Math.min(html.length(), a.end() + 800)).replaceAll("<[^>]+>", " "), "(\\d[\\d.,]*\\s*€|€\\s*\\d[\\d.,]*)"));
                out.put(new JSONObject().put("title", title).put("link", amazon && !ShopParser.asin(abs).isEmpty() ? "https://www." + ShopParser.host(abs) + "/dp/" + ShopParser.asin(abs) : abs)
                    .put("guid", key).put("price", price).put("img", img).put("shop", ShopParser.host(base)).put("desc", "").put("date", ""));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    static void collectList(Object o, JSONArray out, java.util.Set<String> seen, String base, int depth) {
        if (o == null || depth > 6 || out.length() >= 80) return;
        if (o instanceof JSONArray) {
            JSONArray arr = (JSONArray) o;
            for (int i = 0; i < arr.length(); i++) collectList(arr.opt(i), out, seen, base, depth + 1);
            return;
        }
        if (!(o instanceof JSONObject)) return;
        JSONObject j = (JSONObject) o;
        String type = String.valueOf(j.opt("@type"));
        if (type.contains("ItemList") || j.has("itemListElement")) {
            collectList(j.opt("itemListElement"), out, seen, base, depth + 1);
            return;
        }
        if (type.contains("ListItem") && j.has("item")) {
            Object it = j.opt("item");
            if (it instanceof JSONObject) collectList(it, out, seen, base, depth + 1);
            else if (j.has("url")) addItem(j.optString("name"), j.optString("url"), -1, "", out, seen, base);
            return;
        }
        if (type.contains("Product") || (j.has("url") && j.has("name"))) {
            double price = -1;
            Object of = j.opt("offers");
            if (of instanceof JSONArray) of = ((JSONArray) of).opt(0);
            if (of instanceof JSONObject) price = ShopParser.price(((JSONObject) of).optString("price", ((JSONObject) of).optString("lowPrice", "")));
            Object im = j.opt("image");
            if (im instanceof JSONArray) im = ((JSONArray) im).opt(0);
            addItem(j.optString("name"), j.optString("url"), price, im instanceof String ? (String) im : "", out, seen, base);
        }
        if (j.has("@graph")) collectList(j.opt("@graph"), out, seen, base, depth + 1);
    }

    static void addItem(String name, String url, double price, String img, JSONArray out, java.util.Set<String> seen, String base) {
        try {
            if (name == null || name.trim().isEmpty() || url == null || url.isEmpty()) return;
            String abs = new java.net.URL(new java.net.URL(base), url).toString();
            if (!seen.add(abs)) return;
            out.put(new JSONObject().put("title", ShopParser.clean(name)).put("link", abs).put("guid", abs).put("price", price).put("img", img)
                .put("shop", ShopParser.host(base)).put("desc", "").put("date", ""));
        } catch (Exception ignored) {
        }
    }

    static String tag(String s, String name) {
        Matcher m = Pattern.compile("<" + name + "\\b[^>]*?(?:/>|>([\\s\\S]*?)</" + name + ">)", Pattern.CASE_INSENSITIVE).matcher(s);
        if (!m.find()) return "";
        return m.group(1) == null ? "" : m.group(1);
    }

    static String text(String s) {
        if (s == null) return "";
        s = s.trim();
        Matcher c = Pattern.compile("^<!\\[CDATA\\[([\\s\\S]*?)\\]\\]>$").matcher(s);
        if (c.find()) s = c.group(1);
        s = ShopParser.decode(s);
        return s.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }
}
