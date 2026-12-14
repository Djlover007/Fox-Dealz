package de.fox.dealz;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Vollbild-Alarm: zeigt den Treffer groß an, auch über dem Sperrbildschirm. */
public class AlarmActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String title = getIntent().getStringExtra("title");
        String text = getIntent().getStringExtra("text");
        String url = getIntent().getStringExtra("url");
        boolean cart = getIntent().getBooleanExtra("cart", false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(60, 80, 60, 80);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] { 0xFFF05A28, 0xFFD63A3A, 0xFF8E2BD1 });
        root.setBackground(bg);

        TextView fox = new TextView(this);
        fox.setText("🦊⏰");
        fox.setTextSize(64);
        fox.setGravity(Gravity.CENTER);
        root.addView(fox);

        TextView t = new TextView(this);
        t.setText(title == null ? "Treffer!" : title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(30);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, 30, 0, 20);
        root.addView(t);

        TextView d = new TextView(this);
        d.setText(text == null ? "" : text);
        d.setTextColor(0xEEFFFFFF);
        d.setTextSize(18);
        d.setGravity(Gravity.CENTER);
        d.setPadding(0, 0, 0, 60);
        root.addView(d);

        double coMax = getIntent().getDoubleExtra("coMax", -1);
        if (coMax >= 0 && url != null) {
            root.addView(button("🛒 Checkout starten", 0xFFFFD23F, 0xFF5A4300, v -> {
                Checker.stopAlarm(this);
                startActivity(CheckoutActivity.intent(this, url, coMax));
                finish();
            }));
        }
        root.addView(button(cart && url != null && ShopParser.host(url).contains("amazon.") ? "🛒 Zum Warenkorb" : "Jetzt öffnen", 0xFFFFFFFF, 0xFFC2361F, v -> {
            Checker.stopAlarm(this);
            Checker.openLink(this, url, cart);
            finish();
        }));
        if (cart && url != null && ShopParser.host(url).contains("amazon.")) {
            root.addView(button("Produktseite", 0x33FFFFFF, Color.WHITE, v -> {
                Checker.stopAlarm(this);
                Checker.openLink(this, url, false);
                finish();
            }));
        }
        root.addView(button("Stopp", 0x33FFFFFF, Color.WHITE, v -> {
            Checker.stopAlarm(this);
            finish();
        }));
        setContentView(root);

        try {
            Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            long[] pat = { 0, 700, 400, 700, 400, 700 };
            if (Build.VERSION.SDK_INT >= 26) vib.vibrate(VibrationEffect.createWaveform(pat, -1));
            else vib.vibrate(pat, -1);
        } catch (Exception ignored) {
        }
    }

    Button button(String label, int bg, int fg, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(19);
        b.setTextColor(fg);
        GradientDrawable g = new GradientDrawable();
        g.setColor(bg);
        g.setCornerRadius(48);
        b.setBackground(g);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 160);
        lp.topMargin = 24;
        b.setLayoutParams(lp);
        return b;
    }

    @Override
    public void onBackPressed() {
        Checker.stopAlarm(this);
        super.onBackPressed();
    }
}
