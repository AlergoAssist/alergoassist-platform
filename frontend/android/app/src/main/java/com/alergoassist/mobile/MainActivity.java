package com.alergoassist.mobile;

import android.os.Bundle;
import android.webkit.CookieManager;
import com.getcapacitor.BridgeActivity;
import java.net.CookieHandler;

public class MainActivity extends BridgeActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(RefreshTokenStorePlugin.class);
        super.onCreate(savedInstanceState);
        // Capacitor installs a WebView-backed CookieHandler while initializing the bridge.
        CookieHandler.setDefault(null);
        CookieManager.getInstance().setAcceptCookie(false);
    }
}
