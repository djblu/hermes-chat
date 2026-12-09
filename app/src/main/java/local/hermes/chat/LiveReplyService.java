package local.hermes.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;

public final class LiveReplyService extends Service {
    private static final String CHANNEL = "hermes_live";
    private static final int WAITING = 9121;
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private Thread worker;
    private int latestStart;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        latestStart = startId;
        ReplyNotifications notifications = new ReplyNotifications(this);
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Waiting for Hermes", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder waiting = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_reply_notification)
                .setContentTitle("Waiting for Hermes")
                .setContentIntent(notifications.openApp())
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            waiting.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED);
        }
        startForeground(WAITING, waiting.build());
        if (worker == null) watch(notifications);
        return START_STICKY;
    }

    private void watch(ReplyNotifications notifications) {
        worker = new Thread(() -> {
            int failures = 0;
            try {
                while (notifications.needsLiveCheck()) {
                    if (notifications.hasPending()) {
                        failures = notifications.checkSavedConnection() ? 0 : Math.min(3, failures + 1);
                    }
                    if (!notifications.needsLiveCheck()) break;
                    Thread.sleep(3000L << failures);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                Thread completed = Thread.currentThread();
                main.post(() -> {
                    if (worker != completed) return;
                    worker = null;
                    if (notifications.needsLiveCheck()) watch(notifications);
                    else stopSelfResult(latestStart);
                });
            }
        }, "hermes-live-reply");
        worker.start();
    }

    @Override public void onDestroy() {
        if (worker != null) worker.interrupt();
        worker = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
