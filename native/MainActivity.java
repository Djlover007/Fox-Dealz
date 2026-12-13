package de.fox.dealz;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(DealzPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
