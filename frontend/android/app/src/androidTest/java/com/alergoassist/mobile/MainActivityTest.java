package com.alergoassist.mobile;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.security.NetworkSecurityPolicy;
import android.webkit.CookieManager;
import androidx.test.core.app.ActivityScenario;
import java.net.CookieHandler;
import org.junit.Test;

public class MainActivityTest {
    @Test
    public void initializesNativeHttpWithoutCookiesOrBridgeLogging() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                assertNull(CookieHandler.getDefault());
                assertFalse(CookieManager.getInstance().acceptCookie());
                assertFalse(activity.getBridge().getConfig().isLoggingEnabled());
                assertFalse(activity.getBridge().getConfig().isWebContentsDebuggingEnabled());
            });
        }
    }

    @Test
    public void restrictsDebugCleartextToEmulatorHost() {
        NetworkSecurityPolicy policy = NetworkSecurityPolicy.getInstance();
        assertTrue(policy.isCleartextTrafficPermitted("10.0.2.2"));
        assertFalse(policy.isCleartextTrafficPermitted("example.invalid"));
    }
}
