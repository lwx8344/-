package com.roadtrip.china;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;
import com.capacitorjs.plugins.geolocation.GeolocationPlugin;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(GeolocationPlugin.class);
        registerPlugin(LanSyncPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
