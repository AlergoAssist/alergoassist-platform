package com.alergoassist.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import androidx.test.platform.app.InstrumentationRegistry;
import java.security.KeyStore;
import org.junit.After;
import org.junit.Test;

public class RefreshTokenStoreTest {
    private static final String NAMESPACE = "alergoassist.refresh.test";
    private static final String TOKEN = "A".repeat(43);
    private static final long EXPIRES_AT = 4_071_000_000_000L;

    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final RefreshTokenStore store = new RefreshTokenStore(context, NAMESPACE);
    private final SharedPreferences preferences = context.getSharedPreferences(NAMESPACE, Context.MODE_PRIVATE);

    @After
    public void clearFixture() throws Exception {
        store.clear();
    }

    @Test
    public void encryptsWithFreshIvAndRestoresFromAnotherInstance() throws Exception {
        store.write(TOKEN, EXPIRES_AT);
        String encrypted = preferences.getString("credential", "");
        assertFalse(encrypted.contains(TOKEN));
        RefreshTokenStore reopened = new RefreshTokenStore(context, NAMESPACE);
        assertEquals(TOKEN, reopened.read().getString("refreshToken"));
        assertEquals(EXPIRES_AT, reopened.read().getLong("sessionExpiresAt"));
        reopened.write(TOKEN, EXPIRES_AT);
        assertNotEquals(encrypted, preferences.getString("credential", ""));
        reopened.clear();
        assertNull(store.read());
        assertFalse(preferences.contains("credential"));
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        assertFalse(keys.containsAlias(NAMESPACE + ".aes"));
    }

    @Test
    public void discardsTamperedCiphertext() throws Exception {
        store.write(TOKEN, EXPIRES_AT);
        byte[] encrypted = Base64.decode(preferences.getString("credential", ""), Base64.NO_WRAP);
        encrypted[encrypted.length - 1] ^= 1;
        preferences.edit().putString("credential", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit();
        assertNull(store.read());
        assertFalse(preferences.contains("credential"));
    }
}
