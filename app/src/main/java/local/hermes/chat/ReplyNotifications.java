package local.hermes.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.service.notification.StatusBarNotification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

final class ReplyNotifications {
    static final Object CONNECTION_LOCK = new Object();
    static volatile HermesApi activeConnection;
    static volatile boolean appVisible;
    private static volatile String viewedChat;
    private static final AtomicInteger SUBMITTING = new AtomicInteger();

    private static final Object STATE_LOCK = new Object();
    private static final String CHANNEL = "hermes_replies";
    private static final int JOB = 9120;
    private static final long INTERVAL = 15 * 60 * 1000L;
    private static final long MAX_AGE = 2 * 24 * 60 * 60 * 1000L;
    private final Context context;
    private final SharedPreferences state;
    private final NotificationManager manager;

    ReplyNotifications(Context context) {
        this.context = context.getApplicationContext();
        state = context.getSharedPreferences("reply-notifications", Context.MODE_PRIVATE);
        manager = context.getSystemService(NotificationManager.class);
    }

    boolean enabled() { return state.getBoolean("enabled", false); }

    void setEnabled(boolean enabled) {
        state.edit().putBoolean("enabled", enabled).apply();
        if (enabled) {
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "Hermes replies", NotificationManager.IMPORTANCE_DEFAULT));
            schedule();
        } else {
            clearPending();
            context.getSystemService(JobScheduler.class).cancel(JOB);
            context.stopService(new Intent(context, LiveReplyService.class));
            manager.cancelAll();
        }
    }

    void schedule() {
        if (!enabled() || !manager.areNotificationsEnabled()) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(JOB) != null) return;
        scheduler.schedule(new JobInfo.Builder(JOB, new ComponentName(context, ReplyNotificationJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(INTERVAL).setPersisted(true).build());
    }

    void startSending() {
        SUBMITTING.incrementAndGet();
        if (!enabled() || !manager.areNotificationsEnabled()) return;
        try {
            context.startForegroundService(new Intent(context, LiveReplyService.class));
        } catch (IllegalStateException | SecurityException ignored) {
            // Android may refuse a foreground start if the UI has just moved to the background.
            schedule();
        }
    }

    void finishedSending() { SUBMITTING.decrementAndGet(); }

    boolean needsLiveCheck() {
        return enabled() && manager.areNotificationsEnabled() && (SUBMITTING.get() > 0 || hasPending());
    }

    void viewing(HermesApi client, String owner, String session) {
        viewedChat = client == null || session.isEmpty() ? null : key(client, owner, session);
    }

    PendingIntent openApp() {
        Intent open = new Intent(context, ChatActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE);
    }

    void clearPending() {
        SharedPreferences.Editor edit = state.edit();
        for (String key : state.getAll().keySet()) if (key.startsWith("turn/")) edit.remove(key);
        edit.apply();
    }

    static String digest(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private String key(HermesApi client, String owner, String session) {
        return "turn/" + client.accountKey() + "/" + owner + "/" + session;
    }

    void track(HermesApi client, String owner, String session, long userRow, long watermark,
               String prompt, String title) {
        if (!enabled()) return;
        JSONObject turn = HermesApi.json("profile", owner, "session", session, "userRow", userRow,
                "watermark", watermark, "promptHash", digest(prompt), "sent", System.currentTimeMillis(),
                "title", title);
        synchronized (STATE_LOCK) {
            if (enabled()) state.edit().putString(key(client, owner, session), turn.toString()).apply();
        }
    }

    void complete(HermesApi client, String owner, String session, boolean replied) {
        complete(client, owner, session, replied, "");
    }

    void complete(HermesApi client, String owner, String session, boolean replied, String title) {
        if (client == null) return;
        String key = key(client, owner, session);
        complete(key, state.getString(key, null), replied, title);
    }

    void completeWithServerTitle(HermesApi client, String owner, String session) {
        if (client == null) return;
        String key = key(client, owner, session);
        String expected = state.getString(key, null);
        if (expected != null) complete(key, expected, true, serverTitle(client, owner, session));
    }

    private String serverTitle(HermesApi client, String owner, String session) {
        try { return client.sessionTitle(session, owner); }
        catch (Exception ignored) { return ""; }
    }

    private void complete(String key, String expected, boolean replied, String title) {
        synchronized (STATE_LOCK) {
            if (expected == null || !expected.equals(state.getString(key, null))) return;
            state.edit().remove(key).apply();
            if (!replied || (appVisible && key.equals(viewedChat)) || !enabled()
                    || !manager.areNotificationsEnabled()) return;
            if (title.trim().isEmpty()) {
                try { title = new JSONObject(expected).optString("title", ""); }
                catch (Exception ignored) { title = ""; }
            }
            title = title.trim();
            int count = 1;
            for (StatusBarNotification active : manager.getActiveNotifications()) {
                if (active.getId() == 1 && key.equals(active.getTag())) {
                    count += Math.max(1, active.getNotification().number);
                    break;
                }
            }
            String suffix = count > 1 ? " (" + count + ")" : "";
            Notification publicNotice = new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_reply_notification)
                    .setContentTitle("Hermes replied" + suffix)
                    .setContentIntent(openApp()).setAutoCancel(true).build();
            Notification notice = new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_reply_notification)
                    .setContentTitle((title.isEmpty() ? "Hermes replied" : title) + suffix)
                    .setContentText(title.isEmpty() ? "Open Hermes Chat to read the reply." : "Hermes replied")
                    .setNumber(count)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setPublicVersion(publicNotice)
                    .setContentIntent(openApp()).setAutoCancel(true).build();
            manager.notify(key, 1, notice);
        }
    }

    boolean hasPending() {
        if (!enabled() || !manager.areNotificationsEnabled()) return false;
        return state.getAll().keySet().stream().anyMatch(key -> key.startsWith("turn/"));
    }

    boolean checkSavedConnection() {
        try {
            HermesApi shared = activeConnection;
            if (shared != null) return check(shared);
            synchronized (CONNECTION_LOCK) {
                if (Thread.currentThread().isInterrupted()) return false;
                shared = activeConnection;
                if (shared != null) return check(shared);
                JSONObject login = new Credentials(context).load();
                if (login == null) return false;
                File dir = login.optBoolean("tailnet") ? new File(context.getNoBackupFilesDir(), "tailnet") : null;
                try (HermesApi client = new HermesApi(login.getString("url"), login.getString("username"),
                        login.getString("password"), dir, "", null)) {
                    client.login();
                    return check(client);
                }
            }
        } catch (Exception error) {
            return false;
        }
    }

    private boolean check(HermesApi client) {
        String prefix = "turn/" + client.accountKey() + "/";
        for (Map.Entry<String, ?> entry : state.getAll().entrySet()) {
            if (Thread.currentThread().isInterrupted() || !enabled()) return false;
            if (!entry.getKey().startsWith(prefix) || !(entry.getValue() instanceof String)) continue;
            String encoded = (String) entry.getValue();
            try {
                JSONObject turn = new JSONObject(encoded);
                if (System.currentTimeMillis() - turn.getLong("sent") > MAX_AGE) {
                    complete(entry.getKey(), encoded, false, "");
                    continue;
                }
                JSONObject history = client.history(turn.getString("session"), turn.getString("profile"), 0);
                if (TurnTranscript.hasReplyForHash(history.getJSONArray("messages"), turn.getLong("userRow"),
                        turn.getLong("watermark"), turn.getString("promptHash"))) {
                    complete(entry.getKey(), encoded, true,
                            serverTitle(client, turn.getString("profile"), turn.getString("session")));
                }
            } catch (HermesApi.HttpError error) {
                if (error.code == 404) complete(entry.getKey(), encoded, false, "");
                else return false;
            } catch (Exception error) {
                return false;
            }
        }
        return true;
    }
}
