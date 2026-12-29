package com.alergoassist.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONException;
import org.json.JSONObject;

final class RefreshTokenStore {
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final String RECORD = "credential";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final String keyAlias;
    private final SharedPreferences preferences;

    RefreshTokenStore(Context context, String namespace) {
        keyAlias = namespace + ".aes";
        preferences = context.getSharedPreferences(namespace, Context.MODE_PRIVATE);
    }

    JSONObject read() throws Exception {
        try {
            String encoded = preferences.getString(RECORD, null);
            if (encoded == null) return null;

            SecretKey key = (SecretKey) keyStore().getKey(keyAlias, null);
            if (key == null) {
                clear();
                return null;
            }
            byte[] record = Base64.decode(encoded, Base64.NO_WRAP);
            if (record.length <= IV_BYTES + TAG_BITS / Byte.SIZE) {
                throw new IllegalArgumentException("Invalid encrypted credential");
            }
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, record, 0, IV_BYTES));
            byte[] decoded = cipher.doFinal(record, IV_BYTES, record.length - IV_BYTES);
            return new JSONObject(new String(decoded, StandardCharsets.UTF_8));
        } catch (AEADBadTagException | KeyPermanentlyInvalidatedException | IllegalArgumentException |
                 ClassCastException | JSONException invalidated) {
            clear();
            return null;
        }
    }

    void write(String refreshToken, long sessionExpiresAt) throws Exception {
        if (refreshToken == null || !refreshToken.matches("[A-Za-z0-9_-]{43}") || sessionExpiresAt <= 0) {
            throw new IllegalArgumentException("Invalid refresh credential");
        }
        JSONObject credential = new JSONObject()
                .put("refreshToken", refreshToken)
                .put("sessionExpiresAt", sessionExpiresAt);

        SecretKey key = (SecretKey) keyStore().getKey(keyAlias, null);
        if (key == null) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
            generator.init(new KeyGenParameterSpec.Builder(keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build());
            key = generator.generateKey();
        }
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        byte[] ciphertext = cipher.doFinal(credential.toString().getBytes(StandardCharsets.UTF_8));
        byte[] record = Arrays.copyOf(iv, iv.length + ciphertext.length);
        System.arraycopy(ciphertext, 0, record, iv.length, ciphertext.length);
        if (!preferences.edit().putString(RECORD, Base64.encodeToString(record, Base64.NO_WRAP)).commit()) {
            throw new IllegalStateException("Could not persist encrypted credential");
        }
    }

    void clear() throws Exception {
        try {
            keyStore().deleteEntry(keyAlias);
        } finally {
            if (!preferences.edit().remove(RECORD).commit()) {
                throw new IllegalStateException("Could not erase encrypted credential");
            }
        }
    }

    private static KeyStore keyStore() throws Exception {
        KeyStore store = KeyStore.getInstance(ANDROID_KEYSTORE);
        store.load(null);
        return store;
    }
}
