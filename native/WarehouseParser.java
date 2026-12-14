package de.fox.dealz;

import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Liest gebrauchte Angebote (Amazon Warehouse u. a.) aus der Amazon-Angebotsliste. */
public class WarehouseParser {

    static final Pattern OFFER = Pattern.compile("id=\"aod-offer\"[\\s\\S]*?(?=id=\"aod-offer\"|$)");

    public static JSONObject best(String html) {
        if (html == null || html.isEmpty()) return null;
        JSONObject best = null;
        Matcher m = OFFER.matcher(html);
        int n = 0;
        while (m.find() && n++ < 40) {
            String o = m.group();
            if (o.length() > 20000) o = o.substring(0, 20000);
            String cond = ShopParser.clean(ShopParser.first(o, "id=\"aod-offer-heading\"[^>]*>([\\s\\S]*?)</div>"));
            String cl = cond.toLowerCase(Locale.ROOT);
            if (cond.isEmpty() || cl.startsWith("neu") || cl.startsWith("new") || cl.startsWith("nuovo") || cl.startsWith("neuf") || cl.startsWith("nuevo")) continue;
            double price = ShopParser.price(ShopParser.first(o, "class=\"a-offscreen\">([^<]+)<"));
            if (price <= 0) price = ShopParser.price(ShopParser.first(o, "aod-offer-price[\\s\\S]{0,600}?a-price-whole\">([^<]+)<"));
            if (price <= 0) continue;
            String seller = ShopParser.clean(ShopParser.first(o, "id=\"aod-offer-soldBy\"[\\s\\S]{0,800}?<(?:a|span)[^>]*class=\"a-(?:size-small a-link-normal|size-small a-color-base)\"[^>]*>([^<]+)<"));
            if (seller.isEmpty()) seller = ShopParser.clean(ShopParser.first(o, "id=\"aod-offer-soldBy\"([\\s\\S]{0,800}?)</div>\\s*</div>")).replaceAll("^(Verkäufer|Sold by|Verkauft von)\\s*", "");
            if (seller.length() > 50) seller = seller.substring(0, 50);
            if (best == null || price < best.optDouble("price", 1e9)) {
                try {
                    best = new JSONObject().put("price", price).put("cond", cond.replaceAll("\\s+", " ")).put("seller", seller);
                } catch (Exception ignored) {
                }
            }
        }
        if (best != null) return best;
        // Alte Angebotsliste / Produktseite: "Gebraucht ab 123,45 €"
        String used = ShopParser.first(html, "(?:Gebraucht|Used|Usato|D'occasion|Usado)[^<]{0,40}?(?:ab|from|da|à partir de|desde)\\s*([0-9][0-9.,]*\\s*€|€\\s*[0-9][0-9.,]*)");
        double p = ShopParser.price(used);
        if (p > 0) {
            try {
                return new JSONObject().put("price", p).put("cond", "Gebraucht").put("seller", "");
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}
