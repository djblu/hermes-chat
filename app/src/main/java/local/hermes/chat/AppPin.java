package local.hermes.chat;

import android.content.SharedPreferences;
import java.util.Base64;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class AppPin {
    private static final String SALT = "pin-salt", HASH = "pin-hash";
    private static final String FAILURES = "pin-failures", RETRY_AT = "pin-retry-at";
    private final SharedPreferences state;

    AppPin(SharedPreferences state) { this.state = state; }

    boolean configured() { return state.contains(HASH); }

    static boolean valid(String pin) { return pin.matches("[0-9]{6,12}"); }

    synchronized void set(String pin) throws GeneralSecurityException {
        if (!valid(pin)) throw new GeneralSecurityException("Use 6 to 12 digits for the PIN.");
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        save(state.edit().putString(SALT, Base64.getEncoder().encodeToString(salt))
                .putString(HASH, Base64.getEncoder().encodeToString(derive(pin, salt)))
                .remove(FAILURES).remove(RETRY_AT));
    }

    synchronized void remove() throws GeneralSecurityException {
        save(state.edit().remove(SALT).remove(HASH).remove(FAILURES).remove(RETRY_AT));
    }

    synchronized String verify(String pin) throws GeneralSecurityException {
        long now = System.currentTimeMillis();
        long retryAt = state.getLong(RETRY_AT, 0);
        if (retryAt > now) return "Try again in " + ((retryAt - now + 999) / 1000) + " seconds.";
        if (!configured() || !valid(pin)) return "Enter your 6- to 12-digit PIN.";
        byte[] salt = Base64.getDecoder().decode(state.getString(SALT, ""));
        byte[] expected = Base64.getDecoder().decode(state.getString(HASH, ""));
        if (MessageDigest.isEqual(expected, derive(pin, salt))) {
            save(state.edit().remove(FAILURES).remove(RETRY_AT));
            return "";
        }
        int failures = Math.min(30, state.getInt(FAILURES, 0) + 1);
        long delay = failures < 5 ? 0 : Math.min(300000L, 30000L << Math.min(4, failures - 5));
        save(state.edit().putInt(FAILURES, failures).putLong(RETRY_AT, now + delay));
        return delay == 0 ? "Incorrect PIN." : "Incorrect PIN. Try again in " + (delay / 1000) + " seconds.";
    }

    private static void save(SharedPreferences.Editor editor) throws GeneralSecurityException {
        if (!editor.commit()) throw new GeneralSecurityException("Could not save the PIN setting.");
    }

    private static byte[] derive(String pin, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, 210000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }
}
