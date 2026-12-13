package de.fox.dealz;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Nach Neustart des Handys die Überwachung wieder anwerfen. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        try {
            MonitorService.apply(c.getApplicationContext());
        } catch (Exception ignored) {
        }
    }
}
