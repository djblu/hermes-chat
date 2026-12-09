package local.hermes.chat;

import android.app.Activity;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import java.util.function.Consumer;

final class AppBiometrics {
    private final Activity activity;
    private CancellationSignal pending;

    AppBiometrics(Activity activity) { this.activity = activity; }

    boolean supported() { return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R; }

    void authenticate(String title, Runnable success, Consumer<String> failure) {
        if (pending != null) return;
        if (!supported()) {
            failure.accept("Fingerprint lock requires Android 11 or later.");
            return;
        }
        BiometricManager manager = activity.getSystemService(BiometricManager.class);
        int strong = BiometricManager.Authenticators.BIOMETRIC_STRONG;
        if (manager == null || manager.canAuthenticate(strong) != BiometricManager.BIOMETRIC_SUCCESS) {
            failure.accept("A strong biometric is unavailable. Check your enrolled fingerprints in Android settings.");
            return;
        }
        CancellationSignal attempt = new CancellationSignal();
        pending = attempt;
        new BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setAllowedAuthenticators(strong)
                .setNegativeButton("Cancel", activity.getMainExecutor(), (dialog, which) -> {
                    if (pending != attempt) return;
                    cancel();
                    failure.accept("");
                })
                .build()
                .authenticate(attempt, activity.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        if (pending != attempt) return;
                        pending = null;
                        success.run();
                    }

                    @Override public void onAuthenticationError(int code, CharSequence message) {
                        if (pending != attempt) return;
                        pending = null;
                        failure.accept(code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                                || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED ? "" : message.toString());
                    }
                });
    }

    void cancel() {
        CancellationSignal attempt = pending;
        pending = null;
        if (attempt != null) attempt.cancel();
    }
}
