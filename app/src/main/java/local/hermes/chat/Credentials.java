package local.hermes.chat;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.util.Base64;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

final class Credentials {
    private static final String ALIAS = "hermes-lan-credentials";
    private final AtomicFile file;

    Credentials(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), "credentials"));
    }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    JSONObject load() throws Exception {
        if (!file.getBaseFile().exists()) return null;
        JSONObject encrypted = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(),
                new GCMParameterSpec(128, Base64.decode(encrypted.getString("iv"), Base64.NO_WRAP)));
        byte[] bytes = cipher.doFinal(Base64.decode(encrypted.getString("data"), Base64.NO_WRAP));
        return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
    }

    void save(JSONObject credentials) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] bytes = cipher.doFinal(credentials.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject encrypted = HermesApi.json("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP),
                "data", Base64.encodeToString(bytes, Base64.NO_WRAP));
        FileOutputStream out = file.startWrite();
        try {
            out.write(encrypted.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (Exception error) {
            file.failWrite(out);
            throw error;
        }
    }

    void clear() { file.delete(); }
}
