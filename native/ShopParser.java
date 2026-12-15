package de.fox.dealz;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Liest Name, Bild, Preis und Verfügbarkeit aus einer Shop-Seite.
 * Reihenfolge: Amazon-Sonderfall → schema.org JSON-LD → Meta-Tags → Text.
 * Funktioniert so bei den meisten Shops ohne eigene Regeln.
 */
public class ShopParser {

    public static class Info {
        public String name = "";
        public String img = "";
        public double price = -1;
        public String currency = "EUR";
        /** in = lieferbar, out = ausverkauft, pre = Vorbestellung, ? = unklar */
        public String avail = "?";
        public boolean blocked = false;
        public String how = "";
        public String url = "";
        /** Amazon: wer verkauft / wer versendet */
        public String seller = "";
        public String shipper = "";
        /** Warteschlange (Queue-it o. Ä.) ist gerade aktiv */
        public boolean queue = false;
        public JSONArray variants = new JSONArray();
        public String variant = "";

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("img", img);
                o.put("price", price);
                o.put("currency", currency);
                o.put("avail", avail);
                o.put("blocked", blocked);
                o.put("how", how);
                o.put("url", url);
                o.put("seller", seller);
                o.put("shipper", shipper);
                o.put("queue", queue);
                o.put("variants", variants);
                o.put("variant", variant);
            } catch (Exception ignored) {
            }
            return o;
        }

        boolean useful() {
            return price > 0 || !"?".equals(avail) || queue;
        }
    }

    public static Info parse(String html, String url) {
        return parse(html, url, "");
    }

    public static Info parse(String html, String url, String variantWanted) {
        Info info = new Info();
        if (html == null) html = "";
        String low = html.toLowerCase(Locale.ROOT);
        String host = host(url);

        if (looksBlocked(low)) info.blocked = true;

        // Warteschlange (z. B. PlayStation Direct bei Drops)
        if (host.contains("queue-it") || low.contains("you are now in line") || low.contains("in der warteschlange")
            || low.contains("<title>queue-it") || low.contains("sie sind jetzt in der warteschlange")) {
            info.queue = true;
            info.avail = "queue";
            info.how = "queue";
            if (info.name.isEmpty()) info.name = clean(first(html, "<title[^>]*>([\\s\\S]*?)</title>"));
            info.blocked = false;
            return info;
        }

        if (host.contains("amazon.")) {
            amazon(html, low, info);
            amazonSeller(html, info);
        }

        if (info.price <= 0 || "?".equals(info.avail) || info.name.isEmpty() || (variantWanted != null && !variantWanted.isEmpty())) jsonLd(html, info);
        pickVariant(info, variantWanted);
        meta(html, info);
        hostRules(host, low, info);
        if ("?".equals(info.avail) || info.price <= 0) stateScan(html, info);
        if ("?".equals(info.avail)) info.avail = availFromText(low);
        if (info.name.isEmpty()) info.name = clean(first(html, "<title[^>]*>([\\s\\S]*?)</title>"));
        if (info.useful()) info.blocked = false;
        return info;
    }

    // ---------------- Amazon ----------------

    static void amazon(String html, String low, Info info) {
        info.how = "amazon";
        String t = clean(first(html, "id=\"productTitle\"[^>]*>([\\s\\S]*?)</span>"));
        if (!t.isEmpty()) info.name = t;
        String img = first(html, "\"hiRes\":\"(https:[^\"]+)\"");
        if (img.isEmpty()) img = first(html, "id=\"landingImage\"[^>]*?src=\"(https:[^\"]+)\"");
        if (img.isEmpty()) img = first(html, "data-old-hires=\"(https:[^\"]+)\"");
        if (!img.isEmpty()) info.img = img;

        // Preis aus dem Hauptbereich (corePrice…), nicht aus Zubehör-Kacheln weiter unten
        int core = indexOfAny(html, "id=\"corePriceDisplay_desktop_feature_div\"", "id=\"corePrice_feature_div\"", "id=\"corePrice_desktop\"", "id=\"apex_desktop\"", "id=\"apex_offerDisplay_desktop\"");
        String area = core >= 0 ? html.substring(core, Math.min(html.length(), core + 6000)) : "";
        String p = first(area, "class=\"a-offscreen\">([^<]+)<");
        if (p.isEmpty()) p = first(html, "\"priceAmount\":([0-9.]+)");
        if (p.isEmpty()) p = first(html, "id=\"priceblock_ourprice\"[^>]*>([^<]+)<");
        if (p.isEmpty()) p = first(html, "id=\"priceblock_dealprice\"[^>]*>([^<]+)<");
        double v = price(p);
        if (v > 0) info.price = v;

        int a = html.indexOf("id=\"availability\"");
        String av = a >= 0 ? clean(html.substring(a, Math.min(html.length(), a + 1500)).replaceAll("<[^>]+>", " ")).toLowerCase(Locale.ROOT) : "";
        boolean cartBtn = low.contains("id=\"add-to-cart-button\"") || low.contains("id=\"buy-now-button\"");
        if (av.contains("nicht verfügbar") || av.contains("currently unavailable") || av.contains("non disponibile") || av.contains("actuellement indisponible") || av.contains("no disponible")) info.avail = "out";
        else if (av.contains("vorbestell") || av.contains("pre-order") || av.contains("noch nicht erschienen")) info.avail = "pre";
        else if (cartBtn) info.avail = "in";
        else if (!av.isEmpty()) info.avail = av.contains("auf lager") || av.contains("in stock") ? "in" : "?";
        if (low.contains("id=\"outofstock\"") && !cartBtn) info.avail = "out";
        if (!cartBtn && info.price <= 0 && low.contains("id=\"outofstock")) info.avail = "out";
    }

    /** Amazon: Verkäufer und Versender aus der Kaufbox lesen. */
    static void amazonSeller(String html, Info info) {
        String seller = "", ship = "";
        int m = html.indexOf("id=\"merchantInfoFeature_feature_div\"");
        if (m >= 0) seller = clean(first(html.substring(m, Math.min(html.length(), m + 2500)), "offer-display-feature-text-message\"[^>]*>([\\s\\S]*?)</span>"));
        int f = html.indexOf("id=\"fulfillerInfoFeature_feature_div\"");
        if (f >= 0) ship = clean(first(html.substring(f, Math.min(html.length(), f + 2500)), "offer-display-feature-text-message\"[^>]*>([\\s\\S]*?)</span>"));
        if (seller.isEmpty()) seller = clean(first(html, "tabular-attribute-name=\"(?:Verkäufer|Verkauft von|Sold by|Venditore|Vendeur|Vendido por)\"[\\s\\S]{0,800}?tabular-buybox-text-message[^>]*>([\\s\\S]*?)</span>"));
        if (ship.isEmpty()) ship = clean(first(html, "tabular-attribute-name=\"(?:Versender|Versand|Ships from|Spedizione|Expéditeur|Enviado desde)\"[\\s\\S]{0,800}?tabular-buybox-text-message[^>]*>([\\s\\S]*?)</span>"));
        if (seller.isEmpty()) {
            String mi = clean(first(html, "id=\"merchant-info\"[^>]*>([\\s\\S]{0,800}?)</div>")).toLowerCase(Locale.ROOT);
            if (mi.contains("verkauf und versand durch amazon") || mi.contains("ships from and sold by amazon")) {
                seller = "Amazon";
                ship = "Amazon";
            } else if (!mi.isEmpty()) {
                seller = clean(first(html, "id=\"sellerProfileTriggerId\"[^>]*>([^<]+)<"));
                if (mi.contains("versand durch amazon") || mi.contains("fulfilled by amazon")) ship = "Amazon";
            }
        }
        if (seller.length() > 60) seller = seller.substring(0, 60);
        if (ship.length() > 60) ship = ship.substring(0, 60);
        info.seller = seller;
        info.shipper = ship;
    }

    /** Feste Regeln für bekannte Shops (Text auf der Seite). */
    static void hostRules(String host, String low, Info info) {
        String[] out = null, in = null;
        if (host.contains("mediamarkt.") || host.contains("saturn.")) {
            out = new String[] { "dieser artikel ist aktuell nicht verfügbar", "online ausverkauft", "artikel ist leider nicht mehr verfügbar", "derzeit nicht online verfügbar", "nicht mehr lieferbar" };
            in = new String[] { "in den warenkorb", "lieferung bis", "sofort lieferbar" };
        } else if (host.contains("playstation.com")) {
            out = new String[] { "nicht vorrätig", "ausverkauft", "out of stock", "derzeit nicht verfügbar", "zurzeit nicht verfügbar", "currently unavailable", "kommt bald" };
            in = new String[] { "in den warenkorb", "add to cart", "jetzt kaufen" };
        } else if (host.contains("nintendo.")) {
            out = new String[] { "derzeit nicht verfügbar", "ausverkauft", "nicht vorrätig" };
            in = new String[] { "in den warenkorb", "jetzt kaufen" };
        } else if (host.contains("lidl.") || host.contains("kaufland.") || host.contains("aldi")) {
            out = new String[] { "online nicht verfügbar", "ausverkauft", "nicht mehr verfügbar", "leider ausverkauft" };
            in = new String[] { "in den warenkorb" };
        } else if (host.contains("otto.de")) {
            out = new String[] { "ausverkauft", "nicht mehr lieferbar", "derzeit nicht lieferbar" };
            in = new String[] { "in den warenkorb", "lieferbar" };
        } else if (host.contains("galaxus.") || host.contains("digitec.")) {
            out = new String[] { "derzeit nicht lieferbar", "kein liefertermin", "nicht mehr lieferbar" };
            in = new String[] { "in den warenkorb", "sofort lieferbar", "morgen geliefert" };
        } else if (host.contains("alternate.") || host.contains("cyberport.") || host.contains("notebooksbilliger.") || host.contains("proshop.") || host.contains("computeruniverse.")) {
            out = new String[] { "nicht lieferbar", "nicht verfügbar", "ausverkauft", "kein liefertermin" };
            in = new String[] { "auf lager", "sofort lieferbar", "in den warenkorb" };
        } else if (host.contains("ebay.")) {
            out = new String[] { "dieses angebot wurde beendet", "artikel ist nicht mehr verfügbar", "ausverkauft" };
            in = new String[] { "sofort-kaufen", "in den warenkorb" };
        }
        if (out == null) return;
        String body = visible(low);
        boolean o = false, i = false;
        for (String x : out) if (body.contains(x)) o = true;
        for (String x : in) if (body.contains(x)) i = true;
        if (o && !i) info.avail = "out";
        else if (i && !o && "?".equals(info.avail)) info.avail = "in";
        if (info.how.isEmpty()) info.how = "regel";
    }

    static final Pattern STATE_BOOL = Pattern.compile("\"(isInStock|inStock|is_in_stock|isAvailable|isBuyable|purchasable|orderable|addToCartEnabled|isSoldOut|soldOut|outOfStock)\"\\s*:\\s*(true|false)");
    static final Pattern STATE_STR = Pattern.compile("\"(stockStatus|stock_status|availabilityStatus|onlineStatus|availabilityType|deliveryStatus|stockState|inventoryStatus|availability)\"\\s*:\\s*\"([A-Za-z_:/.]+)\"");
    static final Pattern STATE_PRICE = Pattern.compile("\"(salePrice|currentPrice|finalPrice|sellingPrice|priceAmount|grossPrice|price_gross)\"\\s*:\\s*\"?(\\d+(?:\\.\\d{1,2})?)\"?");

    /** Seiten mit eingebauten Daten (Next.js, Vue …): typische Lager- und Preisfelder zählen. */
    static void stateScan(String html, Info info) {
        int in = 0, out = 0, pre = 0;
        Matcher m = STATE_BOOL.matcher(html);
        int n = 0;
        while (m.find() && n++ < 200) {
            String k = m.group(1).toLowerCase(Locale.ROOT);
            boolean v = "true".equals(m.group(2));
            boolean negative = k.contains("soldout") || k.contains("outofstock");
            if (v != negative) in++;
            else out++;
        }
        m = STATE_STR.matcher(html);
        n = 0;
        while (m.find() && n++ < 200) {
            String v = m.group(2).toUpperCase(Locale.ROOT).replace("HTTPS://SCHEMA.ORG/", "").replace("HTTP://SCHEMA.ORG/", "");
            if (v.contains("PRE")) pre++;
            else if (v.contains("OUT") || v.contains("SOLD") || v.equals("NONE") || v.contains("UNAVAILABLE") || v.contains("NOT_AVAILABLE") || v.contains("OFFLINE") || v.contains("DISCONTINUED")) out++;
            else if (v.contains("IN_STOCK") || v.contains("INSTOCK") || v.contains("AVAILABLE") || v.contains("IN_WAREHOUSE") || v.contains("ONLINE") || v.contains("LIMITED")) in++;
        }
        if ("?".equals(info.avail) && in + out + pre > 0) {
            if (pre > in && pre > out) info.avail = "pre";
            else if (in > out) info.avail = "in";
            else if (out > in) info.avail = "out";
            if (!"?".equals(info.avail) && info.how.isEmpty()) info.how = "daten";
        }
        if (info.price <= 0) {
            Matcher p = STATE_PRICE.matcher(html);
            if (p.find()) {
                double v = price(p.group(2));
                if (v > 0) info.price = v;
            }
        }
    }

    static String visible(String low) {
        return low.replaceAll("<script[\\s\\S]*?</script>", " ").replaceAll("<style[\\s\\S]*?</style>", " ").replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ");
    }

    // ---------------- schema.org ----------------

    static final Pattern LD = Pattern.compile("<script[^>]*type=[\"']application/ld\\+json[\"'][^>]*>([\\s\\S]*?)</script>", Pattern.CASE_INSENSITIVE);

    static void jsonLd(String html, Info info) {
        Matcher m = LD.matcher(html);
        while (m.find()) {
            String raw = m.group(1).trim();
            if (raw.startsWith("<!--")) raw = raw.replaceAll("^<!--|-->$", "").trim();
            try {
                Object o = new JSONTokener(raw).nextValue();
                JSONObject prod = findProduct(o, 0);
                if (prod != null) {
                    readProduct(prod, info);
                    if (info.useful()) {
                        if (info.how.isEmpty()) info.how = "schema";
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    static JSONObject findProduct(Object o, int depth) {
        if (o == null || depth > 6) return null;
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                JSONObject r = findProduct(a.opt(i), depth + 1);
                if (r != null) return r;
            }
            return null;
        }
        if (!(o instanceof JSONObject)) return null;
        JSONObject j = (JSONObject) o;
        String type = String.valueOf(j.opt("@type"));
        if (type.contains("Product") || type.contains("ProductGroup")) return j;
        if (j.has("@graph")) return findProduct(j.opt("@graph"), depth + 1);
        if (j.has("mainEntity")) return findProduct(j.opt("mainEntity"), depth + 1);
        return null;
    }

    static void readProduct(JSONObject p, Info info) {
        if (info.name.isEmpty()) info.name = clean(p.optString("name"));
        if (info.img.isEmpty()) {
            Object im = p.opt("image");
            if (im instanceof JSONArray && ((JSONArray) im).length() > 0) im = ((JSONArray) im).opt(0);
            if (im instanceof JSONObject) im = ((JSONObject) im).optString("url", ((JSONObject) im).optString("contentUrl"));
            if (im instanceof String && ((String) im).startsWith("http")) info.img = (String) im;
        }
        Object offers = p.opt("offers");
        JSONArray vars = p.optJSONArray("hasVariant");
        if (vars != null) {
            for (int i = 0; i < vars.length() && info.variants.length() < 60; i++) {
                JSONObject v = vars.optJSONObject(i);
                if (v != null) addVariant(info, v.optString("name"), v.optString("sku"), v.opt("offers"), v.optString("url"));
            }
            if (offers == null && vars.length() > 0 && vars.optJSONObject(0) != null) offers = vars.optJSONObject(0).opt("offers");
        }
        double best = -1;
        String avail = "?";
        JSONArray list = new JSONArray();
        if (offers instanceof JSONArray) list = (JSONArray) offers;
        else if (offers instanceof JSONObject) {
            JSONObject of = (JSONObject) offers;
            if (of.optJSONArray("offers") != null) list = of.optJSONArray("offers");
            else list.put(of);
        }
        for (int i = 0; i < list.length(); i++) {
            JSONObject of = list.optJSONObject(i);
            if (of == null) continue;
            double v = price(of.optString("price", ""));
            if (v <= 0) v = price(of.optString("lowPrice", ""));
            if (v <= 0 && of.optJSONObject("priceSpecification") != null) v = price(of.optJSONObject("priceSpecification").optString("price", ""));
            String a = availOf(of.optString("availability", ""));
            if ("in".equals(a) || "pre".equals(a)) {
                if (!"in".equals(avail)) avail = a;
            } else if ("?".equals(avail) && "out".equals(a)) avail = "out";
            if (v > 0 && (best < 0 || v < best) && !"out".equals(a)) best = v;
            else if (v > 0 && best < 0 && i == list.length() - 1) best = v;
            String cur = of.optString("priceCurrency", "");
            if (!cur.isEmpty()) info.currency = cur;
        }
        if (info.price <= 0 && best > 0) info.price = best;
        if ("?".equals(info.avail)) info.avail = avail;
    }

    static void addVariant(Info info, String name, String sku, Object offers, String url) {
        try {
            JSONObject of = offers instanceof JSONArray ? ((JSONArray) offers).optJSONObject(0) : offers instanceof JSONObject ? (JSONObject) offers : null;
            double v = of == null ? -1 : price(of.optString("price", of.optString("lowPrice", "")));
            String a = of == null ? "?" : availOf(of.optString("availability", ""));
            if (url.isEmpty() && of != null) url = of.optString("url", "");
            info.variants.put(new JSONObject().put("name", clean(name)).put("sku", sku).put("price", v).put("avail", a).put("url", url));
        } catch (Exception ignored) {
        }
    }

    /** Gewünschte Variante (z. B. "2 TB" oder "schwarz") aus der Liste wählen. */
    static void pickVariant(Info info, String wanted) {
        if (wanted == null || wanted.trim().isEmpty() || info.variants.length() == 0) return;
        String[] words = wanted.toLowerCase(Locale.ROOT).trim().split("\\s+");
        for (int i = 0; i < info.variants.length(); i++) {
            JSONObject v = info.variants.optJSONObject(i);
            String hay = (v.optString("name") + " " + v.optString("sku")).toLowerCase(Locale.ROOT);
            boolean ok = true;
            for (String w : words) if (!hay.contains(w)) ok = false;
            if (ok) {
                info.variant = v.optString("name");
                if (v.optDouble("price", -1) > 0) info.price = v.optDouble("price", -1);
                info.avail = v.optString("avail", "?");
                return;
            }
        }
        info.variant = "nicht gefunden";
    }

    static String availOf(String s) {
        String a = s.toLowerCase(Locale.ROOT);
        if (a.contains("outofstock") || a.contains("soldout") || a.contains("discontinued") || a.contains("outofstock")) return "out";
        if (a.contains("preorder") || a.contains("presale")) return "pre";
        if (a.contains("instock") || a.contains("limitedavailability") || a.contains("onlineonly") || a.contains("instoreonly") || a.contains("backorder")) return "in";
        return "?";
    }

    // ---------------- Meta-Tags ----------------

    static void meta(String html, Info info) {
        if (info.name.isEmpty()) info.name = clean(metaContent(html, "og:title"));
        if (info.img.isEmpty()) {
            String im = metaContent(html, "og:image");
            if (im.startsWith("//")) im = "https:" + im;
            if (im.startsWith("http")) info.img = im;
        }
        if (info.price <= 0) {
            double v = price(metaContent(html, "product:price:amount"));
            if (v <= 0) v = price(metaContent(html, "og:price:amount"));
            if (v <= 0) v = price(first(html, "itemprop=[\"']price[\"'][^>]*content=[\"']([^\"']+)[\"']"));
            if (v <= 0) v = price(first(html, "content=[\"']([0-9.,]+)[\"'][^>]*itemprop=[\"']price[\"']"));
            if (v > 0) {
                info.price = v;
                if (info.how.isEmpty()) info.how = "meta";
            }
        }
        if ("?".equals(info.avail)) {
            String a = metaContent(html, "product:availability");
            if (a.isEmpty()) a = metaContent(html, "og:availability");
            if (a.isEmpty()) a = first(html, "itemprop=[\"']availability[\"'][^>]*(?:content|href)=[\"']([^\"']+)[\"']");
            if (!a.isEmpty()) {
                String al = a.toLowerCase(Locale.ROOT).replace(" ", "");
                if (al.equals("instock") || al.contains("schema.org/instock") || al.equals("in_stock") || al.equals("available")) info.avail = "in";
                else if (al.contains("outofstock") || al.equals("out_of_stock") || al.equals("oos")) info.avail = "out";
                else if (al.contains("preorder")) info.avail = "pre";
            }
        }
    }

    static String metaContent(String html, String prop) {
        String q = Pattern.quote(prop);
        String v = first(html, "<meta[^>]+(?:property|name)=[\"']" + q + "[\"'][^>]*content=[\"']([^\"']*)[\"']");
        if (v.isEmpty()) v = first(html, "<meta[^>]+content=[\"']([^\"']*)[\"'][^>]*(?:property|name)=[\"']" + q + "[\"']");
        return decode(v);
    }

    // ---------------- Text ----------------

    static String availFromText(String low) {
        String body = low.replaceAll("<script[\\s\\S]*?</script>", " ").replaceAll("<style[\\s\\S]*?</style>", " ").replaceAll("<[^>]+>", " ");
        String[] out = { "ausverkauft", "nicht verfügbar", "derzeit nicht lieferbar", "nicht mehr lieferbar", "online nicht verfügbar", "sold out", "out of stock", "currently unavailable", "nicht auf lager" };
        String[] in = { "in den warenkorb", "add to cart", "sofort lieferbar", "auf lager", "jetzt kaufen", "lieferbar in" };
        int o = 0, i = 0;
        for (String s : out) if (body.contains(s)) o++;
        for (String s : in) if (body.contains(s)) i++;
        if (o > 0 && i == 0) return "out";
        if (i > 0 && o == 0) return "in";
        return "?";
    }

    public static boolean looksBlocked(String low) {
        return low.contains("validatecaptcha") || low.contains("api-services-support@amazon") || low.contains("cf-chl-") || low.contains("challenge-platform")
            || low.contains("access denied") && low.length() < 20000 || low.contains("px-captcha") || low.contains("captcha-delivery.com") || low.contains("_incapsula_");
    }

    // ---------------- Hilfen ----------------

    /** "1.299,99 €", "€1,299.99", "1299.99", "12,-" → Zahl */
    public static double price(String s) {
        if (s == null) return -1;
        s = decode(s).replace(" ", " ").trim();
        Matcher m = Pattern.compile("(\\d{1,3}(?:[.,'\\s]\\d{3})+(?:[.,]\\d{1,2})?|\\d+(?:[.,]\\d{1,2})?)").matcher(s);
        if (!m.find()) return -1;
        String n = m.group(1).replace(" ", "").replace("'", "");
        int lc = n.lastIndexOf(','), ld = n.lastIndexOf('.');
        if (lc >= 0 && ld >= 0) {
            if (lc > ld) n = n.replace(".", "").replace(',', '.');
            else n = n.replace(",", "");
        } else if (lc >= 0) {
            n = n.length() - lc - 1 == 3 ? n.replace(",", "") : n.replace(',', '.');
        } else if (ld >= 0 && n.length() - ld - 1 == 3 && n.indexOf('.') != ld) {
            n = n.replace(".", "");
        } else if (ld >= 0 && n.length() - ld - 1 == 3 && n.length() > 4 && n.matches("\\d{1,3}\\.\\d{3}")) {
            n = n.replace(".", "");
        }
        try {
            double v = Double.parseDouble(n);
            return v > 0 && v < 10_000_000 ? v : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    public static String host(String url) {
        try {
            String h = new java.net.URL(url).getHost().toLowerCase(Locale.ROOT);
            return h.startsWith("www.") ? h.substring(4) : h;
        } catch (Exception e) {
            return "";
        }
    }

    /** Amazon-ASIN aus der Adresse (…/dp/B0XXXXXXX…) */
    public static String asin(String url) {
        String a = first(url, "/(?:dp|gp/product|gp/aw/d|product)/([A-Z0-9]{10})");
        return a;
    }

    static int indexOfAny(String s, String... keys) {
        for (String k : keys) {
            int i = s.indexOf(k);
            if (i >= 0) return i;
        }
        return -1;
    }

    static String first(String s, String re) {
        if (s == null || s.isEmpty()) return "";
        Matcher m = Pattern.compile(re, Pattern.CASE_INSENSITIVE).matcher(s);
        return m.find() ? m.group(1) : "";
    }

    static String clean(String s) {
        if (s == null) return "";
        return decode(s.replaceAll("<[^>]+>", " ")).replaceAll("\\s+", " ").trim();
    }

    static String decode(String s) {
        if (s == null) return "";
        s = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&#039;", "'").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&euro;", "€").replace("&#8364;", "€");
        Matcher m = Pattern.compile("&#(x?[0-9a-fA-F]+);").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String g = m.group(1);
            int c;
            try {
                c = g.startsWith("x") || g.startsWith("X") ? Integer.parseInt(g.substring(1), 16) : Integer.parseInt(g);
            } catch (Exception e) {
                c = '?';
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(c))));
        }
        m.appendTail(sb);
        return s.isEmpty() ? s : sb.toString();
    }
}
