/* Fox Dealz – Checkout-Assistent.
 * Wird von CheckoutActivity in die Shop-Seite geladen. Legt das Produkt in den Warenkorb,
 * geht zur Kasse und markiert am Ende den Kauf-Knopf. Er klickt NIE selbst auf den letzten
 * Knopf ("zahlungspflichtig bestellen" / "Jetzt kaufen").
 */
(function () {
  if (window.__foxCo) return;

  var FINAL = /zahlungspflichtig\s+(bestellen|kaufen|buchen)|kostenpflichtig\s+bestellen|kaufen und bezahlen|bestellen und bezahlen|bestellung abschicken|bestellung absenden|jetzt bezahlen|place (your )?order|ordine con obbligo|commander avec obligation|comprar ahora/i;
  var BUY_NOW = /^(jetzt kaufen|buy now|kaufen)$/i;
  var ADD = /in den warenkorb|in den einkaufswagen|zum warenkorb hinzufügen|add to (cart|basket)|in den korb|aggiungi al carrello|ajouter au panier|añadir a la cesta/i;
  var TO_CART = /zum warenkorb|warenkorb anzeigen|zum einkaufswagen|view (cart|basket)|go to (cart|basket)/i;
  var TO_CHECKOUT = /zur kasse|weiter zur kasse|kasse gehen|checkout|proceed to (checkout|retail checkout)|sicher zur kasse|procedi all'ordine|passer la commande|tramitar pedido/i;
  var NEXT = /^weiter\b|weiter zu|weiter zur|zur zahlung|zur übersicht|zur bestellübersicht|bestellung prüfen|übersicht prüfen|fortfahren|^continue|diese adresse verwenden|adresse verwenden|use this address|use this payment|diese zahlungsart verwenden|zahlungsart übernehmen|speichern und weiter/i;
  var AVOID = /abmelden|logout|entfernen|löschen|remove|delete|gutschein|coupon|geschenk|gift|newsletter|merkliste|wunschzettel|wishlist|abbrechen|cancel|zurück|back to/i;

  var SHOPS = {
    amazon: { add: ["#add-to-cart-button", "input[name='submit.add-to-cart']"], cart: ["#sc-buy-box-ptc-button input", "input[name='proceedToRetailCheckout']", "#sc-buy-box-ptc-button", "#hlb-ptc-btn-native", "a[href*='/checkout/entry']", "#attach-sidesheet-checkout-button input"],
      final: ["#submitOrderButtonId input", "input[name='placeYourOrder1']", "#placeOrder", "#bottomSubmitOrderButtonId input", "#turbo-checkout-pyo-button", "input[name='placeYourOrder']"] },
    mediamarkt: { add: ["[data-test='a2c-Button']", "button[data-test*='add-to-cart']", "#pdp-add-to-cart-button"], cart: ["[data-test*='checkout-continue']", "[data-test='checkout-button']"], final: ["[data-test*='checkout-submit']", "[data-test='place-order-button']"] },
    otto: { add: ["[data-qa='addToBasket']", "button.js_pdp_addToBasket", "#js_pdp_addToBasket"], cart: ["[data-qa='basketCheckoutButton']", "a[href*='/order/checkout']"], final: ["[data-qa='submitOrder']", "#submitOrderButton"] },
    playstation: { add: ["button.add-to-cart", "[data-js='add-to-cart']", "button[aria-label*='Warenkorb']"], cart: ["a[href*='checkout']", "button.checkout"], final: [] },
    generic: { add: [], cart: [], final: [] }
  };

  function vis(el) {
    if (!el || !el.getBoundingClientRect) return false;
    var r = el.getBoundingClientRect(), st = window.getComputedStyle(el);
    if (r.width < 2 || r.height < 2 || st.visibility === "hidden" || st.display === "none" || st.opacity === "0") return false;
    if (el.disabled || el.getAttribute("aria-disabled") === "true" || /\bdisabled\b/.test(el.className || "")) return false;
    return true;
  }
  function txt(el) { return String(el.innerText || el.value || el.getAttribute("aria-label") || el.getAttribute("title") || "").replace(/\s+/g, " ").trim(); }
  function q(sel) { try { return [].slice.call(document.querySelectorAll(sel)).filter(vis); } catch (e) { return []; } }
  function firstSel(list) { for (var i = 0; i < (list || []).length; i++) { var a = q(list[i]); if (a.length) return a[0]; } return null; }
  function clickables() { return q("button, a, input[type=submit], input[type=button], [role=button]"); }
  function byText(re, not) {
    var els = clickables();
    for (var i = 0; i < els.length; i++) {
      var t = txt(els[i]);
      if (!t || t.length > 80) continue;
      if (re.test(t) && !(not && not.test(t)) && !AVOID.test(t)) return els[i];
    }
    return null;
  }
  function recently(el) { var t = +(el.getAttribute("data-foxco") || 0); return Date.now() - t < 6000; }
  function click(el) {
    el.setAttribute("data-foxco", String(Date.now()));
    try { el.scrollIntoView({ block: "center" }); } catch (e) {}
    el.click();
  }
  function money(s) {
    s = String(s).replace(/ /g, " ");
    var m = s.match(/(\d{1,3}(?:[.\s]\d{3})*,\d{2}|\d+,\d{2}|\d{1,3}(?:,\d{3})*\.\d{2})/);
    if (!m) return 0;
    var n = m[1].replace(/\s/g, "");
    n = /,\d{2}$/.test(n) ? n.replace(/\./g, "").replace(",", ".") : n.replace(/,/g, "");
    return parseFloat(n) || 0;
  }
  /** Gesamtbetrag auf der Bestellübersicht (größter Betrag in Zeilen mit „Gesamt/Summe/Total“). */
  function total() {
    var lines = String(document.body ? document.body.innerText : "").split(/\n+/), best = 0;
    for (var i = 0; i < lines.length; i++) {
      if (!/gesamt|summe|zu zahlen|order total|total|bestellwert|importo totale/i.test(lines[i])) continue;
      if (/ersparnis|gespart|you save|rabatt/i.test(lines[i])) continue;
      var chunk = lines[i] + " " + (lines[i + 1] || "") + " " + (lines[i + 2] || "");
      var re = /(\d{1,3}(?:[.\s]\d{3})*,\d{2}|\d+,\d{2}|\d{1,3}(?:,\d{3})*\.\d{2})\s*(€|eur)|(€|eur)\s*(\d{1,3}(?:[.\s]\d{3})*,\d{2}|\d+,\d{2}|\d+\.\d{2})/gi, m;
      while ((m = re.exec(chunk))) { var v = money(m[1] || m[4]); if (v > best) best = v; }
    }
    return best;
  }
  function highlight(el) {
    try { el.scrollIntoView({ block: "center", behavior: "smooth" }); } catch (e) {}
    if (el.getAttribute("data-foxfinal")) return;
    el.setAttribute("data-foxfinal", "1");
    var st = document.createElement("style");
    st.textContent = "@keyframes foxpulse{0%,100%{box-shadow:0 0 0 4px #ffd23f,0 0 0 10px rgba(255,210,63,.35)}50%{box-shadow:0 0 0 6px #ffd23f,0 0 0 18px rgba(255,210,63,.15)}}[data-foxfinal]{animation:foxpulse 1s infinite!important;outline:3px solid #f05a28!important;outline-offset:2px!important;position:relative;z-index:2147483000}";
    document.head.appendChild(st);
  }
  function inFrames(list) {
    var fr = document.querySelectorAll("iframe");
    for (var i = 0; i < fr.length; i++) {
      try {
        var d = fr[i].contentDocument;
        if (!d) continue;
        for (var j = 0; j < list.length; j++) { var e = d.querySelector(list[j]); if (e && !e.disabled) return e; }
      } catch (e) {}
    }
    return null;
  }
  function finalButton(cfg) {
    var shop = SHOPS[cfg.shop] || SHOPS.generic;
    var el = firstSel(shop.final) || inFrames(shop.final);
    if (el) return el;
    var els = clickables();
    for (var i = 0; i < els.length; i++) {
      var t = txt(els[i]);
      if (!t || t.length > 60) continue;
      if (FINAL.test(t)) return els[i];
      if (cfg.stage === "checkout" && BUY_NOW.test(t) && /checkout|kasse|buy|order|bestell|purchase/i.test(location.href)) return els[i];
    }
    return null;
  }
  function blocked() {
    var low = String((document.title || "") + " " + location.href).toLowerCase();
    if (/queue-it|warteschlange|waiting room/.test(low)) return "Warteschlange – bitte warten, es geht danach automatisch weiter";
    if (q("#captchacharacters, input[name*=captcha i], iframe[src*=captcha], iframe[src*=recaptcha], iframe[src*=hcaptcha], .g-recaptcha, #px-captcha").length) return "Bitte Captcha lösen – danach geht es automatisch weiter";
    if (q("input[type=password]").length) return "Bitte anmelden – danach geht es automatisch weiter";
    return "";
  }
  function soldOut() {
    var t = String(document.body ? document.body.innerText : "").toLowerCase().slice(0, 20000);
    return /derzeit nicht verfügbar|ausverkauft|nicht vorrätig|sold out|currently unavailable|nicht mehr verfügbar/.test(t) && !byText(ADD);
  }

  window.__foxCo = {
    step: function (cfg) {
      try {
        var shop = SHOPS[cfg.shop] || SHOPS.generic;
        var url = location.href;

        // 0) Nach dem Kauf: Bestätigung erkennen
        if (cfg.ordered) {
          var body = String(document.body ? document.body.innerText : "").slice(0, 30000);
          if (/vielen dank|danke für (ihre|deine) bestellung|bestellung (ist )?(eingegangen|aufgegeben|bestätigt|abgeschlossen)|bestellung wurde|order placed|thank you for your order|bestellbestätigung|grazie, ordine effettuato|merci, votre commande/i.test(body)) return { state: "confirmed", msg: "Bestellung bestätigt" };
          var b0 = blocked();
          if (b0) return { state: "abort", msg: "Nach dem Kauf-Klick: " + b0 };
          return { state: "working", msg: "Warte auf Bestellbestätigung …" };
        }

        // 1) Am Ziel? Kauf-Knopf markieren, Preis prüfen – nie selbst klicken.
        if (cfg.stage !== "product" || cfg.shop === "generic") {
          var fin = cfg.stage === "product" ? null : finalButton(cfg);
          if (fin) {
            var t = total();
            if (cfg.max > 0 && t > cfg.max + 0.009) return { state: "abort", total: t, msg: "Gesamtbetrag " + t.toFixed(2).replace(".", ",") + " € liegt über deinem Limit von " + cfg.max.toFixed(2).replace(".", ",") + " € – NICHT kaufen!" };
            if (cfg.auto) {
              if (!(cfg.max > 0)) return { state: "abort", total: t, msg: "Auto-Kauf braucht ein Preislimit" };
              if (!(t > 0)) return { state: "abort", total: t, msg: "Gesamtbetrag nicht lesbar – Auto-Kauf abgebrochen" };
              if (!fin.getAttribute("data-foxbuy")) {
                fin.setAttribute("data-foxbuy", "1");
                try { fin.scrollIntoView({ block: "center" }); } catch (e) {}
                fin.click();
                return { state: "ordered", total: t, msg: "Kauf-Knopf gedrückt (" + t.toFixed(2).replace(".", ",") + " €)" };
              }
              return { state: "working", total: t, msg: "Warte auf Bestellbestätigung …" };
            }
            highlight(fin);
            return { state: "final", total: t, msg: (t > 0 ? "Gesamt " + t.toFixed(2).replace(".", ",") + " € – " : "⚠️ Gesamtbetrag nicht erkannt, Preis genau prüfen! ") + "Bitte prüfen und selbst auf „" + txt(fin) + "“ tippen" };
          }
        }

        // 2) Hindernisse, die du selbst lösen musst
        var b = blocked();
        if (b) return { state: cfg.auto ? "abort" : "wait", msg: b };

        // 3) Schritte
        if (cfg.stage === "amzadd") {
          var onAdd = /aws\/cart\/add/.test(url);
          if (!onAdd && /\/cart|\/gp\/huc|smart-wagon|\/gp\/cart/.test(url)) return { state: "working", stage: "cart", msg: "Im Warenkorb" };
          var add = firstSel(["input[name='add']", "form[action*='cart/add'] input[type=submit]", "form[action*='cart/add'] button", "input[value='Weiter']", "input[value='Continue']", "#a-autoid-0 input"]) || byText(/^weiter$|^continue$|^fortfahren$|in den einkaufswagen|add to cart/i);
          if (!add) { var hid = document.querySelector("form[action*='cart/add'] input[name='add'], input[name='add']"); if (hid) add = hid; }
          if (add && !recently(add)) { click(add); return { state: "working", stage: "cart", msg: "In den Einkaufswagen gelegt" }; }
          var f = document.querySelector("form[action*='cart/add']");
          if (f && !f.getAttribute("data-foxco")) { f.setAttribute("data-foxco", "1"); f.submit(); return { state: "working", stage: "cart", msg: "In den Einkaufswagen gelegt" }; }
          return { state: "working", msg: "Warte auf Amazon …" };
        }

        if (cfg.stage === "product") {
          if (soldOut()) return { state: "wait", msg: "Seite zeigt „nicht verfügbar“ – warte auf Lager …", reload: true };
          if (cfg.buyNow) {
            var bn = firstSel(["#buy-now-button", "input[name='submit.buy-now']"]);
            if (bn && !recently(bn)) { click(bn); return { state: "working", stage: "checkout", msg: "Sofortkauf geöffnet" }; }
          }
          var a2c = firstSel(shop.add) || byText(ADD);
          if (a2c && !recently(a2c)) { click(a2c); return { state: "working", stage: "added", msg: "In den Warenkorb gelegt" }; }
          return { state: "working", msg: "Suche „In den Warenkorb“ …" };
        }

        if (cfg.stage === "added") {
          var go = byText(TO_CHECKOUT, FINAL) || byText(TO_CART);
          if (go && !recently(go)) { click(go); return { state: "working", stage: /kasse|checkout/i.test(txt(go)) ? "checkout" : "cart", msg: "Weiter zum Warenkorb" }; }
          if (cfg.cartUrl) return { state: "working", stage: "cart", nav: cfg.cartUrl, msg: "Öffne Warenkorb" };
          return { state: "working", msg: "Warte auf Warenkorb …" };
        }

        if (cfg.stage === "cart") {
          var co = firstSel(shop.cart) || byText(TO_CHECKOUT, FINAL);
          if (co && !recently(co)) { click(co); return { state: "working", stage: "checkout", msg: "Zur Kasse" }; }
          if (/checkout|kasse|\/buy\/|order/i.test(url) && !/cart|basket|warenkorb/i.test(url)) return { state: "working", stage: "checkout", msg: "Kasse geöffnet" };
          return { state: "working", msg: "Suche „Zur Kasse“ …" };
        }

        if (cfg.stage === "checkout") {
          var nx = byText(NEXT, FINAL);
          if (nx && !recently(nx)) { click(nx); return { state: "working", msg: "Weiter: " + txt(nx) }; }
          return { state: cfg.auto ? "working" : "wait", msg: "Bitte Adresse/Zahlungsart prüfen und auf „Weiter“ tippen" };
        }
        return { state: "working", msg: "…" };
      } catch (e) {
        return { state: "wait", msg: "Fehler im Assistenten: " + e.message };
      }
    }
  };
})();
