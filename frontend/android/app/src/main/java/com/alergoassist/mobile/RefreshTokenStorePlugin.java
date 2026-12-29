package com.alergoassist.mobile;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import org.json.JSONObject;

@CapacitorPlugin(name = "RefreshTokenStore")
public class RefreshTokenStorePlugin extends Plugin {
    private RefreshTokenStore store;

    @Override
    public void load() {
        store = new RefreshTokenStore(getContext(), "alergoassist.refresh");
    }

    @PluginMethod
    public void read(PluginCall call) {
        try {
            JSONObject credential = store.read();
            JSObject result = new JSObject();
            if (credential != null) result.put("credential", credential);
            call.resolve(result);
        } catch (Exception failure) {
            rejectUnavailable(call);
        }
    }

    @PluginMethod
    public void write(PluginCall call) {
        try {
            store.write(call.getString("refreshToken"), call.getData().getLong("sessionExpiresAt"));
            call.resolve();
        } catch (Exception failure) {
            rejectUnavailable(call);
        }
    }

    @PluginMethod
    public void clear(PluginCall call) {
        try {
            store.clear();
            call.resolve();
        } catch (Exception failure) {
            rejectUnavailable(call);
        }
    }

    private static void rejectUnavailable(PluginCall call) {
        call.reject("Secure session storage is unavailable", "SECURE_STORAGE_UNAVAILABLE");
    }
}
