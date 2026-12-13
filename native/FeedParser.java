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
