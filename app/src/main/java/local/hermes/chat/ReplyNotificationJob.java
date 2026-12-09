package local.hermes.chat;

import android.app.job.JobParameters;
import android.app.job.JobService;

public final class ReplyNotificationJob extends JobService {
    private Thread worker;

    @Override public boolean onStartJob(JobParameters params) {
        ReplyNotifications notifications = new ReplyNotifications(this);
        if (ReplyNotifications.appVisible || !notifications.hasPending()) return false;
        worker = new Thread(() -> {
            try {
                notifications.checkSavedConnection();
            } finally {
                runOnMainThread(params, Thread.currentThread());
            }
        }, "hermes-notification-check");
        worker.start();
        return true;
    }

    private void runOnMainThread(JobParameters params, Thread completed) {
        new android.os.Handler(getMainLooper()).post(() -> {
            if (worker != completed) return;
            worker = null;
            jobFinished(params, false);
        });
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (worker != null) worker.interrupt();
        worker = null;
        return true;
    }
}
