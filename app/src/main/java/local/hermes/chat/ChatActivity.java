package local.hermes.chat;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.inputmethod.InputMethodManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.*;
import java.io.IOException;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.*;

public final class ChatActivity extends Activity {
    private static final int BACKGROUND = 0xff000000, SURFACE = 0xff0d0804, FIELD = 0xff170e06;
    private static final int INK = 0xfff4eadc, MUTED = 0xffc5ab8b, ACCENT = 0xffffa530;
    private static final int LINE = 0xffa95d18, SUBTLE_LINE = 0xff663b18;
    private static final int PICK = 21, DICTATE = 22, NOTIFICATIONS = 23;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<JSONObject> sessions = new ArrayList<>();
    private final Set<String> seenSessions = new HashSet<>();
    private final List<Attachment> attachments = new ArrayList<>();
    private final List<Message> messages = new ArrayList<>();
    private Credentials credentials;
    private AppBiometrics biometrics;
    private SharedPreferences appSecurity;
    private AppPin appPin;
    private final ExecutorService pinWorker = Executors.newSingleThreadExecutor();
    private AlertDialog pinDialog;
    private int securityEpoch;
    private FrameLayout contentFrame;
    private LinearLayout lockScreen;
    private TextView lockStatus;
    private AlertDialog deleteDialog;
    private boolean locked;
    private ReplyNotifications notifications;
    private CheckBox notificationOption;
    private VoiceOutput voiceOutput;
    private boolean dictatedDraft, speakReply;
    private LinearLayout tailnetActions;
    private String tailnetLoginUrl;
    private SharedPreferences readPositions;
    private long unreadSince;
    private boolean foreground;
    private final Map<String, Integer> unreadCounts = new HashMap<>();
    private final Map<String, String> unreadVersions = new HashMap<>();
    private final Runnable unreadPoll = this::pollUnread;
    private final Runnable scrollToLatest = this::alignLastMessage;
    private final ViewTreeObserver.OnGlobalLayoutListener composerLayout = this::resizeComposer;
    private boolean followLatest;
    private volatile HermesApi api;
    private volatile HermesApi.Gateway gateway;
    private volatile String liveId = "";
    private volatile String storedId = "";
    private String createRequestId;
    private TextView chatTitle;
    private JSONObject session;
    private LinearLayout root, attachmentBar;
    private ListView list;
    private BaseAdapter adapter;
    private TextView status;
    private Button sendButton, attachButton, pageButton;
    private EditText composer;
    private ListView slashPicker;
    private BaseAdapter slashAdapter;
    private final List<String> slashMatches = new ArrayList<>();
    private Map<String, String> slashCommands;
    private Set<String> slashSkills;
    private boolean loadingCommands, commandRunning, commandsLoaded;
    private long activeGeneration = -1;
    private volatile int viewVersion;
    private int screen, sessionOffset, historyOffset;
    private final Map<String, Clarification> questions = new LinkedHashMap<>();
    private Button questionButton;
    private AlertDialog questionDialog;
    private String displayedQuestion;
    private boolean busy, deletingSession, sending, waitingForReply;
    private Message stream;
    private final List<JSONObject> earlyEvents = new ArrayList<>();
    private String admissionId = "";
    private int replyCheck;
    private long turnUserRow, transcriptWatermark;
    private String submittedText = "";

    interface Work<T> { T run() throws Exception; }
    interface Result<T> { void accept(T value); }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(BACKGROUND);
        getWindow().setNavigationBarColor(BACKGROUND);
        credentials = new Credentials(this);
        biometrics = new AppBiometrics(this);
        appSecurity = getSharedPreferences("app-security", MODE_PRIVATE);
        appPin = new AppPin(appSecurity);
        contentFrame = new FrameLayout(this);
        setContentView(contentFrame);
        protectRecents();
        notifications = new ReplyNotifications(this);
        notifications.schedule();
        voiceOutput = new VoiceOutput(this, () -> {
            if (screen == 2 && foreground) Toast.makeText(this, "Android text-to-speech is unavailable.", Toast.LENGTH_SHORT).show();
        });
        if (appLockEnabled()) lockApp();
        else showSavedConnection();
    }

    private void showSavedConnection() {
        try {
            JSONObject savedLogin = credentials.load();
            loginScreen(savedLogin);
            if (savedLogin != null) connect(savedLogin, "");
        } catch (Exception error) {
            loginScreen(null);
            showStatus("Saved login could not be opened. Sign in again.");
        }
    }

    private void run(Work<?> action, Result<Object> done, Result<Exception> failed) {
        int version = viewVersion;
        worker.execute(() -> {
            try {
                Object result = action.run();
                runOnUiThread(() -> { if (version == viewVersion && !isDestroyed()) done.accept(result); });
            } catch (Exception error) {
                runOnUiThread(() -> { if (version == viewVersion && !isDestroyed()) failed.accept(error); });
            }
        });
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private GradientDrawable outline(int background, int color) {
        GradientDrawable shape = rounded(background, 5);
        shape.setStroke(dp(1), color);
        return shape;
    }

    private void divider(LinearLayout parent, int color, int top, int bottom) {
        View line = new View(this);
        line.setBackgroundColor(color);
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(1));
        params.topMargin = dp(top);
        params.bottomMargin = dp(bottom);
        parent.addView(line, params);
    }

    private TextView label(String text, int size, int color) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }

    private Button button(String text, boolean primary, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(new ColorStateList(new int[][]{
                {-android.R.attr.state_enabled}, {}
        }, new int[]{0xffa38463, primary ? BACKGROUND : ACCENT}));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x38ffb757),
                outline(primary ? ACCENT : SURFACE, LINE), null));
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setMinHeight(dp(46));
        b.setMinimumHeight(dp(46));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void startScreen(int page) {
        if (root != null) {
            root.removeCallbacks(unreadPoll);
            if (screen == 2) root.getViewTreeObserver().removeOnGlobalLayoutListener(composerLayout);
        }
        if (list != null) list.removeCallbacks(scrollToLatest);
        screen = page;
        if (page != 2) notifications.viewing(null, "", "");
        viewVersion++;
        replyCheck++;
        busy = false;
        root = column();
        root.setBackgroundColor(BACKGROUND);
        root.setPadding(dp(16), dp(12), dp(16), dp(10));
        if (contentFrame.getChildCount() > 0 && contentFrame.getChildAt(0) != lockScreen) {
            contentFrame.removeViewAt(0);
        }
        contentFrame.addView(root, 0, new FrameLayout.LayoutParams(-1, -1));
        root.setVisibility(locked ? View.GONE : View.VISIBLE);
        status = label("", 13, ACCENT);
        status.setTypeface(Typeface.MONOSPACE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(0, dp(8), 0, dp(8));
        status.setVisibility(View.GONE);
    }

    private void showStatus(String text) {
        status.setText(text);
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void error(Exception error) {
        String message = error.getLocalizedMessage();
        showStatus(message == null || message.isEmpty() ? "Could not complete the request." : message);
    }

    private EditText input(String value, int type) {
        EditText input = new EditText(this);
        input.setInputType(type);
        input.setText(value);
        input.setTextColor(INK);
        input.setHintTextColor(MUTED);
        input.setTextSize(16);
        input.setBackground(outline(FIELD, LINE));
        input.setPadding(dp(12), dp(11), dp(12), dp(11));
        input.setMinHeight(dp(46));
        input.setSaveEnabled(false);
        return input;
    }

    private void field(LinearLayout layout, String name, EditText input) {
        TextView label = label(name, 14, ACCENT);
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        label.setPadding(0, dp(15), 0, dp(6));
        layout.addView(label);
        layout.addView(input, -1, -2);
    }

    private void loginScreen(JSONObject saved) {
        startScreen(0);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        root.addView(scroll, -1, -1);
        LinearLayout holder = column();
        holder.setGravity(Gravity.CENTER);
        scroll.addView(holder, -1, -2);
        LinearLayout form = column();
        int width = Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(460));
        holder.addView(form, new LinearLayout.LayoutParams(width, -2));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.hermes_mark);
        logo.setPadding(dp(9), dp(9), dp(9), dp(9));
        logo.setBackground(rounded(getColor(R.color.hermes_logo_background), 16));
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams logoSize = new LinearLayout.LayoutParams(dp(72), dp(72));
        logoSize.bottomMargin = dp(12);
        form.addView(logo, logoSize);
        TextView title = label("Hermes Chat", 34, INK);
        title.setTypeface(null, Typeface.BOLD);
        form.addView(title);
        divider(form, LINE, 12, 1);
        EditText address = input(saved == null ? "" : saved.optString("url"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("http://192.168.1.50:9120");
        EditText user = input(saved == null ? "" : saved.optString("username"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText pass = input(saved == null ? "" : saved.optString("password"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        address.setSingleLine();
        user.setSingleLine();
        pass.setSingleLine();
        pass.setTransformationMethod(PasswordTransformationMethod.getInstance());
        field(form, "URL", address);
        field(form, "Username", user);
        field(form, "Password", pass);
        CheckBox tailnet = new CheckBox(this);
        tailnet.setText("Use embedded Tailscale");
        tailnet.setTextColor(INK);
        tailnet.setChecked(saved != null && saved.optBoolean("tailnet"));
        form.addView(tailnet, -1, -2);
        LinearLayout enrollment = column();
        form.addView(enrollment, -1, -2);
        EditText authKey = input("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        authKey.setSingleLine();
        authKey.setTransformationMethod(PasswordTransformationMethod.getInstance());
        field(enrollment, "Tailscale auth key (optional)", authKey);
        tailnetLoginUrl = null;
        tailnetActions = new LinearLayout(this);
        tailnetActions.addView(button("Open Tailscale sign-in", false, this::openTailnetLogin));
        tailnetActions.addView(button("Cancel", false, TailnetTunnel::cancelLogin));
        tailnetActions.setVisibility(View.GONE);
        form.addView(tailnetActions);
        enrollment.setVisibility(tailnet.isChecked() ? View.VISIBLE : View.GONE);
        tailnet.setOnCheckedChangeListener((view, checked) ->
                enrollment.setVisibility(checked ? View.VISIBLE : View.GONE));
        notificationOption = new CheckBox(this);
        notificationOption.setText("Reply notifications");
        notificationOption.setTextColor(INK);
        notificationOption.setChecked(notifications.enabled());
        form.addView(notificationOption, -1, -2);
        if (biometrics.supported()) {
            boolean enabled = fingerprintLockEnabled();
            Button fingerprint = button(enabled ? "Turn off fingerprint lock" : "Turn on fingerprint lock",
                    false, () -> changeFingerprintLock(!fingerprintLockEnabled()));
            form.addView(fingerprint, -1, -2);
        }
        if (appLockEnabled()) {
            boolean hasPin = appPin.configured();
            form.addView(button(hasPin ? "Change backup PIN" : "Set backup PIN", false,
                    () -> authenticateSettings(this::setPinDialog)), -1, -2);
            if (hasPin) form.addView(button("Remove backup PIN", false,
                    () -> authenticateSettings(() -> savePin(null))), -1, -2);
        }
        notificationOption.setOnCheckedChangeListener((view, checked) -> {
            if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
            } else notifications.setEnabled(checked);
        });
        form.addView(status);
        Button signIn = button("Sign in", true, () -> connect(HermesApi.json(
                "url", address.getText().toString(), "username", user.getText().toString().trim(),
                "password", pass.getText().toString(), "tailnet", tailnet.isChecked()),
                tailnet.isChecked() ? authKey.getText().toString().trim() : ""));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(14);
        form.addView(signIn, params);
        if (saved != null) {
            Button forget = button("Forget saved login", false, () -> {
                if (busy) return;
                credentials.clear();
                notifications.clearPending();
                loginScreen(null);
            });
            LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-1, -2);
            margin.topMargin = dp(8);
            form.addView(forget, margin);
        }
    }

    private void connect(JSONObject login, String authKey) {
        if (busy) return;
        if (login.optString("url").trim().isEmpty()) {
            showStatus("Enter your Hermes server URL.");
            return;
        }
        if (login.optString("username").isEmpty() || login.optString("password").isEmpty()) {
            showStatus("Enter your Hermes username and password.");
            return;
        }
        busy = true;
        boolean tailnet = login.optBoolean("tailnet");
        int version = viewVersion;
        showStatus(tailnet ? "Connecting to Tailscale…" : "Signing in…");
        run(() -> {
            synchronized (ReplyNotifications.CONNECTION_LOCK) {
                File tailnetState = tailnet ? new File(getNoBackupFilesDir(), "tailnet") : null;
                HermesApi next = new HermesApi(login.getString("url"), login.getString("username"),
                        login.getString("password"), tailnetState, authKey, url -> runOnUiThread(() -> {
                            if (isDestroyed() || version != viewVersion || url.equals(tailnetLoginUrl)) return;
                            tailnetLoginUrl = url;
                            tailnetActions.setVisibility(View.VISIBLE);
                            showStatus("Finish signing in to Tailscale in your browser, then return here.");
                            if (foreground && !locked) openTailnetLogin();
                        }));
                try {
                    next.login();
                    login.put("url", next.address());
                    credentials.save(login);
                    if (Thread.currentThread().isInterrupted()) {
                        throw new IOException("Connection closed.");
                    }
                    ReplyNotifications.activeConnection = next;
                    return next;
                } catch (Exception failure) {
                    next.close();
                    throw failure;
                }
            }
        }, result -> {
            api = (HermesApi) result;
            readPositions = getSharedPreferences("read-" + api.accountKey(), MODE_PRIVATE);
            unreadSince = readPositions.getLong("firstUse", 0);
            if (unreadSince == 0) {
                unreadSince = System.currentTimeMillis();
                readPositions.edit().putLong("firstUse", unreadSince).apply();
            }
            unreadCounts.clear();
            unreadVersions.clear();
            sessionsScreen(true);
        }, failure -> {
            tailnetLoginUrl = null;
            tailnetActions.setVisibility(View.GONE);
            busy = false;
            error(failure);
        });
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != NOTIFICATIONS) return;
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        notifications.setEnabled(granted);
        if (!granted && screen == 0) {
            notificationOption.setChecked(false);
            showStatus("Allow notifications in Android settings to receive reply alerts.");
        }
    }

    private void openTailnetLogin() {
        if (tailnetLoginUrl == null) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(tailnetLoginUrl))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (android.content.ActivityNotFoundException error) {
            showStatus("No browser is available for Tailscale sign-in.");
        }
    }

    private LinearLayout header(String heading, String back, Runnable action) {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(bar, -1, -2);
        if (back != null) {
            Button backButton = button("←", false, action);
            backButton.setTextSize(22);
            backButton.setContentDescription(back);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(46), -2);
            params.rightMargin = dp(12);
            bar.addView(backButton, params);
        }
        TextView title = label(heading, 23, INK);
        title.setMaxLines(2);
        title.setTypeface(null, Typeface.BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        divider(root, LINE, 10, 2);
        return bar;
    }

    private void makeList() {
        list = new ListView(this);
        list.setDivider(null);
        list.setClipToPadding(false);
        list.setPadding(0, dp(5), 0, dp(5));
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void sessionsScreen(boolean refresh) {
        startScreen(1);
        LinearLayout bar = header("Chats", null, null);
        Button newChat = button("+", true, () -> {
            if (!deletingSession) {
                chatScreen(HermesApi.json("profile", "default", "title", "New chat"));
            }
        });
        newChat.setContentDescription("New chat");
        bar.addView(newChat, new LinearLayout.LayoutParams(dp(46), -2));
        root.addView(status);
        makeList();
        adapter = new Rows() {
            public int getCount() { return sessions.size(); }
            public Object getItem(int position) { return sessions.get(position); }
            public View getView(int position, View recycled, ViewGroup parent) {
                JSONObject row = sessions.get(position);
                String info = profile(row) + (row.optBoolean("archived") ? " · Archived" : "");
                return sessionCard(title(row), info, unreadCounts.getOrDefault(sessionKey(row), 0));
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((a, v, position, id) -> {
            if (!deletingSession) chatScreen(sessions.get(position));
        });
        list.setOnItemLongClickListener((a, v, position, id) -> {
            if (!busy) confirmDelete(sessions.get(position));
            return true;
        });
        LinearLayout controls = new LinearLayout(this);
        root.addView(controls, -1, -2);
        controls.addView(button("Refresh", false, () -> loadSessions(true)));
        pageButton = button("Load more", false, () -> loadSessions(false));
        LinearLayout.LayoutParams more = new LinearLayout.LayoutParams(-2, -2);
        more.leftMargin = dp(8);
        controls.addView(pageButton, more);
        controls.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1));
        LinearLayout.LayoutParams connectionSize = new LinearLayout.LayoutParams(-2, -2);
        connectionSize.leftMargin = dp(8);
        controls.addView(button("Connection", false, this::connectionSettings), connectionSize);
        if (refresh) loadSessions(true);
        scheduleUnread(1500);
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        ReplyNotifications.appVisible = !locked;
        if (locked) {
            if (!appLockEnabled()) showUnlockedApp();
            else if (fingerprintLockEnabled()) lockScreen.post(this::unlockApp);
        } else if (screen == 2) showQuestion();
        scheduleUnread(1500);
    }

    @Override protected void onStop() {
        foreground = false;
        ReplyNotifications.appVisible = false;
        biometrics.cancel();
        securityEpoch++;
        if (pinDialog != null) pinDialog.dismiss();
        if (appLockEnabled()) lockApp();
        voiceOutput.stop();
        if (root != null) root.removeCallbacks(unreadPoll);
        super.onStop();
    }

    private boolean fingerprintLockEnabled() {
        return appSecurity.getBoolean("fingerprint-lock", false);
    }

    private boolean appLockEnabled() { return fingerprintLockEnabled() || appPin.configured(); }

    private void protectRecents() {
        boolean protect = appLockEnabled();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!protect);
        } else if (protect) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    private void changeFingerprintLock(boolean enable) {
        if (busy || locked) return;
        Runnable change = () -> {
            if (!foreground || locked) return;
            if (!appSecurity.edit().putBoolean("fingerprint-lock", enable).commit()) {
                showStatus("Could not save the fingerprint lock setting.");
                return;
            }
            protectRecents();
            connectionSettings();
        };
        if (enable) {
            biometrics.authenticate("Turn on fingerprint lock", change,
                    message -> { if (!message.isEmpty()) showStatus(message); });
        } else authenticateSettings(change);
    }

    private void authenticateSettings(Runnable next) {
        if (busy || locked || pinDialog != null) return;
        if (!appPin.configured()) {
            biometrics.authenticate("Confirm app lock settings", next,
                    message -> { if (!message.isEmpty()) showStatus(message); });
        } else {
            enterPin("Confirm app lock settings", next, fingerprintLockEnabled());
        }
    }

    private EditText pinField(String hint) {
        EditText field = input("", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        field.setSingleLine();
        field.setTransformationMethod(PasswordTransformationMethod.getInstance());
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(12)});
        field.setHint(hint);
        return field;
    }

    private LinearLayout pinFields() {
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(10), dp(22), dp(4));
        return fields;
    }

    private void enterPin(String title, Runnable next, boolean offerFingerprint) {
        if (!foreground || pinDialog != null) return;
        LinearLayout fields = pinFields();
        EditText pin = pinField("Enter PIN");
        fields.addView(pin, -1, -2);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(title).setView(fields)
                .setNegativeButton("Cancel", null).setPositiveButton("Continue", null);
        if (offerFingerprint) {
            builder.setNeutralButton("Fingerprint", (view, which) -> biometrics.authenticate(
                    title, next, message -> { if (!message.isEmpty()) showStatus(message); }));
        }
        AlertDialog dialog = pinDialog = builder.create();
        dialog.setOnDismissListener(view -> { if (pinDialog == dialog) pinDialog = null; });
        dialog.show();
        Button submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        submit.setOnClickListener(view -> {
            String supplied = pin.getText().toString();
            int epoch = securityEpoch;
            submit.setEnabled(false);
            pinWorker.execute(() -> {
                String issue;
                try { issue = appPin.verify(supplied); }
                catch (Exception failure) { issue = "Could not verify the PIN."; }
                String result = issue;
                runOnUiThread(() -> {
                    if (pinDialog != dialog || epoch != securityEpoch || !foreground) return;
                    if (result.isEmpty()) {
                        dialog.dismiss();
                        next.run();
                    } else {
                        submit.setEnabled(true);
                        pin.setError(result);
                    }
                });
            });
        });
    }

    private void setPinDialog() {
        if (!foreground || locked || pinDialog != null) return;
        LinearLayout fields = pinFields();
        EditText pin = pinField("New PIN (6 to 12 digits)");
        EditText confirmation = pinField("Confirm PIN");
        fields.addView(pin, -1, -2);
        fields.addView(confirmation, -1, -2);
        AlertDialog dialog = pinDialog = new AlertDialog.Builder(this).setTitle("Set backup PIN").setView(fields)
                .setNegativeButton("Cancel", null).setPositiveButton("Save PIN", null).create();
        dialog.setOnDismissListener(view -> { if (pinDialog == dialog) pinDialog = null; });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = pin.getText().toString();
            if (!AppPin.valid(value)) pin.setError("Use 6 to 12 digits.");
            else if (!value.equals(confirmation.getText().toString())) confirmation.setError("The PINs differ.");
            else {
                dialog.dismiss();
                savePin(value);
            }
        });
    }

    private void savePin(String value) {
        int epoch = securityEpoch;
        pinWorker.execute(() -> {
            try {
                if (value == null) appPin.remove();
                else appPin.set(value);
                runOnUiThread(() -> {
                    if (!foreground || locked || epoch != securityEpoch || isDestroyed()) return;
                    protectRecents();
                    connectionSettings();
                    showStatus(value == null ? "Backup PIN removed." : "Backup PIN saved.");
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (foreground && !locked && epoch == securityEpoch && !isDestroyed()) {
                        showStatus("Could not save the backup PIN setting.");
                    }
                });
            }
        });
    }

    private void lockApp() {
        if (locked) return;
        locked = true;
        if (questionDialog != null) questionDialog.dismiss();
        if (deleteDialog != null) deleteDialog.dismiss();
        if (root != null) {
            InputMethodManager keyboard = getSystemService(InputMethodManager.class);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(root.getWindowToken(), 0);
            root.setVisibility(View.GONE);
        }
        lockScreen = column();
        lockScreen.setGravity(Gravity.CENTER);
        lockScreen.setPadding(dp(24), dp(24), dp(24), dp(24));
        lockScreen.setBackgroundColor(BACKGROUND);
        TextView title = label("Hermes Chat is locked", 24, INK);
        title.setGravity(Gravity.CENTER);
        lockScreen.addView(title, -1, -2);
        lockStatus = label("", 14, ACCENT);
        lockStatus.setGravity(Gravity.CENTER);
        lockStatus.setPadding(0, dp(12), 0, dp(12));
        lockScreen.addView(lockStatus, -1, -2);
        if (fingerprintLockEnabled()) lockScreen.addView(button("Unlock with fingerprint", true, this::unlockApp));
        if (appPin.configured()) lockScreen.addView(button("Use PIN", false,
                () -> enterPin("Unlock Hermes Chat", this::showUnlockedApp, false)));
        contentFrame.addView(lockScreen, new FrameLayout.LayoutParams(-1, -1));
    }

    private void unlockApp() {
        if (!locked || !foreground || isFinishing()) return;
        lockStatus.setText("");
        biometrics.authenticate("Unlock Hermes Chat", this::showUnlockedApp, message -> lockStatus.setText(message));
    }

    private void showUnlockedApp() {
        if (!foreground || !locked) return;
        locked = false;
        ReplyNotifications.appVisible = true;
        contentFrame.removeView(lockScreen);
        lockScreen = null;
        if (root == null) showSavedConnection();
        else {
            root.setVisibility(View.VISIBLE);
            if (screen == 2) showQuestion();
            else if (screen == 1) scheduleUnread(1000);
        }
    }

    private void scheduleUnread(long delay) {
        if (!foreground || screen != 1 || root == null) return;
        root.removeCallbacks(unreadPoll);
        root.postDelayed(unreadPoll, delay);
    }

    private void pollUnread() {
        if (!foreground || screen != 1 || api == null) return;
        if (busy) {
            scheduleUnread(3000);
            return;
        }
        HermesApi client = api;
        SharedPreferences positions = readPositions;
        long since = unreadSince;
        int limit = Math.max(50, sessionOffset);
        Map<String, String> versions = new HashMap<>(unreadVersions);
        Map<String, Integer> counts = new HashMap<>(unreadCounts);
        run(() -> {
            Map<String, JSONObject> candidates = new LinkedHashMap<>();
            for (int offset = 0; offset < limit;) {
                JSONObject page = client.sessions(offset);
                JSONArray rows = page.getJSONArray("sessions");
                for (int index = 0; index < rows.length(); index++) {
                    JSONObject row = rows.optJSONObject(index);
                    if (row != null && !id(row).isEmpty()) candidates.putIfAbsent(sessionKey(row), row);
                }
                offset += Math.max(1, page.optInt("limit", 50));
                if (offset >= page.optInt("total", offset)) break;
            }
            for (Map.Entry<String, JSONObject> entry : candidates.entrySet()) {
                String key = entry.getKey();
                JSONObject row = entry.getValue();
                double activity = Math.max(row.optDouble("last_active", 0), row.optDouble("started_at", 0));
                long readId = positions.getLong(key, 0);
                String revision = activity + "/" + row.optLong("message_count") + "/" + readId;
                if (revision.equals(versions.get(key))) continue;
                if (readId == 0 && activity > 0 && activity * 1000 <= since) {
                    versions.put(key, revision);
                    continue;
                }
                try {
                    int count = 0;
                    for (int offset = 0; count < 100;) {
                        JSONArray rows = client.history(id(row), profile(row), offset).getJSONArray("messages");
                        count += UnreadReplies.count(rows, readId, since);
                        if (rows.length() < 40 || !UnreadReplies.after(rows.getJSONObject(0), readId, since)) break;
                        offset += rows.length();
                    }
                    counts.put(key, count);
                    versions.put(key, revision);
                } catch (HermesApi.HttpError error) {
                    if (error.code != 404) throw error;
                    counts.remove(key);
                    versions.remove(key);
                }
            }
            return candidates;
        }, result -> {
            @SuppressWarnings("unchecked")
            Map<String, JSONObject> candidates = (Map<String, JSONObject>) result;
            boolean changed = !unreadCounts.equals(counts);
            for (int i = 0; i < sessions.size(); i++) {
                JSONObject previous = sessions.get(i);
                JSONObject latest = candidates.get(sessionKey(previous));
                if (latest != null && !title(previous).equals(title(latest))) {
                    sessions.set(i, latest);
                    changed = true;
                }
            }
            for (Map.Entry<String, JSONObject> entry : candidates.entrySet()) {
                String key = entry.getKey();
                if (counts.getOrDefault(key, 0) > 0 && seenSessions.add(key)) {
                    sessions.add(entry.getValue());
                    changed = true;
                }
            }
            unreadCounts.putAll(counts);
            unreadVersions.putAll(versions);
            if (changed) adapter.notifyDataSetChanged();
            scheduleUnread(10000);
        }, failure -> scheduleUnread(10000));
    }

    private void confirmDelete(JSONObject row) {
        deleteDialog = new AlertDialog.Builder(this)
                .setTitle("Delete this chat?")
                .setMessage("“" + title(row) + "” will be permanently deleted from Hermes.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Yes, delete", (dialog, which) -> deleteSession(row))
                .show();
    }

    private void deleteSession(JSONObject row) {
        if (busy) return;
        busy = deletingSession = true;
        showStatus("Deleting chat…");
        HermesApi client = api;
        run(() -> {
            client.deleteSession(id(row), profile(row));
            return null;
        }, ignored -> {
            sessions.remove(row);
            String key = sessionKey(row);
            seenSessions.remove(key);
            readPositions.edit().remove(key).apply();
            notifications.complete(client, profile(row), id(row), false);
            unreadCounts.remove(key);
            unreadVersions.remove(key);
            adapter.notifyDataSetChanged();
            busy = deletingSession = false;
            loadSessions(true);
        }, failure -> {
            busy = deletingSession = false;
            error(failure);
        });
    }

    private void connectionSettings() {
        if (deletingSession) return;
        if (api != null) api.close();
        api = null;
        sessions.clear();
        seenSessions.clear();
        try { loginScreen(credentials.load()); }
        catch (Exception failure) { loginScreen(null); error(failure); }
    }

    private void loadSessions(boolean refresh) {
        if (busy) return;
        busy = true;
        int offset = refresh ? 0 : sessionOffset;
        showStatus("Loading sessions…");
        HermesApi client = api;
        run(() -> client.sessions(offset), result -> {
            JSONObject page = (JSONObject) result;
            if (refresh) {
                sessions.clear();
                seenSessions.clear();
            }
            JSONArray rows = page.optJSONArray("sessions");
            if (rows != null) for (int index = 0; index < rows.length(); index++) {
                JSONObject row = rows.optJSONObject(index);
                if (row != null && !id(row).isEmpty() && seenSessions.add(profile(row) + "/" + id(row))) {
                    sessions.add(row);
                }
            }
            sessionOffset = offset + page.optInt("limit", 50);
            pageButton.setVisibility(sessionOffset < page.optInt("total", 0) ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
            busy = false;
            JSONArray errors = page.optJSONArray("errors");
            showStatus(errors != null && errors.length() > 0 ? "Some Hermes profiles could not be loaded."
                    : sessions.isEmpty() ? "No sessions found." : "");
        }, failure -> {
            busy = false;
            if (HermesApi.droppedStream(failure)) {
                showStatus("The connection to Hermes was interrupted. Tap Refresh to try again.");
            } else error(failure);
        });
    }

    private static String value(JSONObject row, String key, String fallback) {
        String text = row.optString(key, "");
        return row.isNull(key) || text.trim().isEmpty() ? fallback : text;
    }

    private static String id(JSONObject row) { return value(row, "id", value(row, "session_id", "")); }
    private static String profile(JSONObject row) { return value(row, "profile", "default"); }
    private static String sessionKey(JSONObject row) { return profile(row) + "/" + id(row); }
    private static String title(JSONObject row) { return value(row, "title", value(row, "preview", "Untitled session")); }

    private abstract static class Rows extends BaseAdapter {
        public long getItemId(int position) { return position; }
    }

    private View sessionCard(String title, String profile, int unread) {
        LinearLayout outer = column();
        outer.setPadding(0, dp(4), 0, dp(4));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(outline(SURFACE, SUBTLE_LINE));
        outer.addView(row, -1, -2);

        LinearLayout labels = column();
        TextView heading = label(title, 16, INK);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setMaxLines(2);
        labels.addView(heading);
        TextView detail = label(profile, 12, MUTED);
        detail.setPadding(0, dp(3), 0, 0);
        labels.addView(detail);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        if (unread > 0) {
            TextView badge = label(unread > 99 ? "(99+)" : "(" + unread + ")", 15, ACCENT);
            badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            badge.setPadding(dp(10), 0, 0, 0);
            badge.setContentDescription(unread + (unread == 1 ? " unread reply" : " unread replies"));
            row.addView(badge, -2, -2);
        }
        return outer;
    }

    private View messageRow(Message message) {
        LinearLayout outer = column();
        outer.setPadding(0, dp(5), 0, dp(5));
        LinearLayout content = column();
        if (message.own) content.setBackground(rounded(0xe6ffa530, 5));
        content.setPadding(dp(11), dp(7), dp(8), dp(9));
        outer.addView(content, -1, -2);
        TextView heading = label(message.author, 13, message.own ? BACKGROUND : ACCENT);
        heading.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        content.addView(heading);
        if (!message.text.isEmpty()) {
            TextView detail = label(message.text, 15, message.own ? BACKGROUND : INK);
            detail.setTypeface(Typeface.MONOSPACE);
            detail.setLineSpacing(dp(3), 1f);
            detail.setTextIsSelectable(true);
            detail.setPadding(0, dp(5), 0, 0);
            content.addView(detail);
        }
        return outer;
    }

    private void chatScreen(JSONObject row) {
        startScreen(2);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        session = row;
        storedId = id(row);
        notifications.viewing(api, profile(row), storedId);
        createRequestId = storedId.isEmpty() ? UUID.randomUUID().toString() : null;
        historyOffset = 0;
        transcriptWatermark = 0;
        sending = waitingForReply = false;
        dictatedDraft = speakReply = false;
        slashCommands = SlashCommands.menu(null);
        slashSkills = java.util.Collections.emptySet();
        slashMatches.clear();
        loadingCommands = commandRunning = commandsLoaded = false;
        activeGeneration = -1;
        stream = null;
        attachments.clear();
        messages.clear();
        LinearLayout bar = header(title(row), "Back to chats", this::leaveChat);
        chatTitle = (TextView) bar.getChildAt(bar.getChildCount() - 1);
        chatTitle.setTextSize(17.25f);
        makeList();
        followLatest = true;
        list.addOnLayoutChangeListener((view, l, t, r, bottom, oldL, oldT, oldR, oldBottom) -> {
            if (followLatest && (bottom - t != oldBottom - oldT || r - l != oldR - oldL)) bottom();
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {
                if (state == SCROLL_STATE_TOUCH_SCROLL) {
                    followLatest = false;
                    list.removeCallbacks(scrollToLatest);
                } else if (state == SCROLL_STATE_IDLE && !view.canScrollVertically(1)) {
                    followLatest = true;
                }
            }

            @Override public void onScroll(AbsListView view, int first, int visible, int total) { }
        });
        pageButton = button("Load earlier messages", false, () -> {
            followLatest = false;
            list.removeCallbacks(scrollToLatest);
            loadHistory(false);
        });
        list.addHeaderView(pageButton, null, false);
        pageButton.setVisibility(View.GONE);
        adapter = new Rows() {
            public int getCount() { return messages.size(); }
            public Object getItem(int position) { return messages.get(position); }
            public View getView(int position, View recycled, ViewGroup parent) {
                Message message = messages.get(position);
                return messageRow(message);
            }
        };
        list.setAdapter(adapter);

        divider(root, LINE, 2, 4);
        root.addView(status);
        questionButton = button("Answer Hermes", true, this::showQuestion);
        questionButton.setVisibility(View.GONE);
        root.addView(questionButton, -1, -2);
        HorizontalScrollView selected = new HorizontalScrollView(this);
        selected.setHorizontalScrollBarEnabled(false);
        attachmentBar = new LinearLayout(this);
        selected.addView(attachmentBar);
        root.addView(selected, -1, -2);

        composer = input("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composer.setHint("Message");
        composer.setTypeface(Typeface.MONOSPACE);
        composer.setGravity(Gravity.TOP | Gravity.START);
        composer.setLines(1);
        composer.setVerticalScrollBarEnabled(true);
        composer.setHorizontallyScrolling(false);
        composer.setOnFocusChangeListener((view, focused) -> {
            resizeComposer();
            updateSlashPicker(false);
        });
        LinearLayout.LayoutParams input = new LinearLayout.LayoutParams(-1, -2);
        input.topMargin = dp(8);
        addSlashPicker();
        root.addView(composer, input);
        composer.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateSlashPicker(true);
                updateSend();
            }
            @Override public void afterTextChanged(Editable text) { }
        });

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams controlSize = new LinearLayout.LayoutParams(-1, -2);
        controlSize.topMargin = dp(8);
        root.addView(controls, controlSize);
        attachButton = button("+", false, this::pickAttachments);
        attachButton.setContentDescription("Add files or pictures");
        controls.addView(attachButton, dp(46), -2);
        Button dictate = button("Speak", false, this::dictate);
        dictate.setContentDescription("Dictate a message");
        LinearLayout.LayoutParams speakSize = new LinearLayout.LayoutParams(0, -2, 1);
        speakSize.leftMargin = dp(8);
        controls.addView(dictate, speakSize);
        sendButton = button("Send", true, this::send);
        LinearLayout.LayoutParams sendSize = new LinearLayout.LayoutParams(0, -2, 1);
        sendSize.leftMargin = dp(8);
        controls.addView(sendButton, sendSize);

        root.getViewTreeObserver().addOnGlobalLayoutListener(composerLayout);
        list.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN && composer.hasFocus()) {
                root.requestFocus();
                InputMethodManager keyboard = getSystemService(InputMethodManager.class);
                if (keyboard != null) keyboard.hideSoftInputFromWindow(composer.getWindowToken(), 0);
            }
            return false;
        });
        if (createRequestId == null) {
            loadHistory(true);
            if (row.optBoolean("is_active")) {
                int version = viewVersion;
                HermesApi client = api;
                run(() -> attachChat(client, profile(row), null, version), ignored -> {}, ignored -> {});
            }
        }
    }

    private void addSlashPicker() {
        slashPicker = new ListView(this);
        slashPicker.setBackground(outline(SURFACE, LINE));
        slashPicker.setDivider(null);
        slashPicker.setVisibility(View.GONE);
        slashAdapter = new Rows() {
            public int getCount() { return slashMatches.size(); }
            public Object getItem(int position) { return slashMatches.get(position); }
            public View getView(int position, View recycled, ViewGroup parent) {
                String command = slashMatches.get(position);
                LinearLayout row = column();
                row.setPadding(dp(12), dp(6), dp(12), dp(6));
                row.setMinimumHeight(dp(48));
                TextView commandLabel = label(command, 15, ACCENT);
                commandLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                row.addView(commandLabel);
                TextView description = label(slashCommands.get(command), 12, INK);
                description.setMaxLines(2);
                row.addView(description);
                return row;
            }
        };
        slashPicker.setAdapter(slashAdapter);
        slashPicker.setOnItemClickListener((parent, row, position, id) -> {
            String command = slashMatches.get(position);
            composer.setText(command + " ");
            composer.setSelection(composer.length());
            slashPicker.setVisibility(View.GONE);
        });
        root.addView(slashPicker, new LinearLayout.LayoutParams(-1, dp(120)));
    }

    private void updateSlashPicker(boolean fetch) {
        String prefix = composer.hasFocus() ? SlashCommands.prefix(composer.getText().toString()) : null;
        slashMatches.clear();
        if (prefix != null) for (String name : slashCommands.keySet()) {
            if (name.startsWith(prefix)) slashMatches.add(name);
        }
        slashAdapter.notifyDataSetChanged();
        slashPicker.setVisibility(slashMatches.isEmpty() ? View.GONE : View.VISIBLE);
        if (fetch && prefix != null && !commandsLoaded && !loadingCommands) loadSlashCommands();
        if (slashMatches.isEmpty()) return;
        ViewGroup.LayoutParams size = slashPicker.getLayoutParams();
        int height = dp(Math.min(3, slashMatches.size()) * 48 + 6);
        if (root.getHeight() > 0) height = Math.min(height, Math.max(dp(48), root.getHeight() / 3));
        if (size.height != height) {
            size.height = height;
            slashPicker.setLayoutParams(size);
        }
    }

    private void loadSlashCommands() {
        loadingCommands = true;
        HermesApi client = api;
        String owner = profile(session);
        run(() -> {
            HermesApi.Gateway live = gateway;
            if (live != null && !live.isClosed()) return live.commands(owner, liveId);
            HermesApi.Gateway catalog = client.connect(owner, new HermesApi.Events() {
                public void event(JSONObject event) { }
                public void disconnected() { }
            });
            try { return catalog.commands(owner, ""); }
            finally { catalog.close(); }
        }, result -> {
            loadingCommands = false;
            commandsLoaded = true;
            JSONObject catalog = (JSONObject) result;
            slashCommands = SlashCommands.menu(catalog);
            slashSkills = SlashCommands.skills(catalog);
            updateSlashPicker(false);
        }, failure -> loadingCommands = false);
    }

    private void resizeComposer() {
        int lines = 1;
        if (composer.hasFocus() && keyboardVisible()) {
            int height = root.getHeight();
            int lineHeight = Math.max(1, composer.getLineHeight());
            boolean pickingCommand = slashPicker != null && slashPicker.getVisibility() == View.VISIBLE;
            lines = pickingCommand ? (height > dp(300) ? 2 : 1)
                    : height == 0 ? 5 : Math.max(3, Math.min(7, height * 35 / (100 * lineHeight)));
        }
        if (composer.getMinLines() != lines) composer.setLines(lines);
    }

    private boolean keyboardVisible() {
        WindowInsets insets = root.getRootWindowInsets();
        if (insets != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return insets.isVisible(WindowInsets.Type.ime());
            }
            if (insets.getSystemWindowInsetBottom() - insets.getStableInsetBottom() > dp(80)) {
                return true;
            }
        }
        // Older Android versions can resize the window without reporting an IME inset.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || isInMultiWindowMode()) return false;
        Rect visible = new Rect();
        root.getWindowVisibleDisplayFrame(visible);
        Point display = new Point();
        getWindowManager().getDefaultDisplay().getSize(display);
        return !visible.isEmpty() && display.y - visible.bottom > dp(100);
    }

    private static final class Message {
        final String author;
        final boolean own;
        String text;
        Message(String author, String text, boolean own) {
            this.author = author;
            this.text = text;
            this.own = own;
        }
    }

    private static List<Message> transcript(JSONArray rows) {
        List<Message> result = new ArrayList<>();
        if (rows == null) return result;
        for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.optJSONObject(index);
            if (row == null || "hidden".equals(row.optString("display_kind"))) continue;
            String role = row.optString("role");
            if (!"assistant".equals(role) && !"user".equals(role)) continue;
            Object content = row.opt("display_content");
            if (content == null || content == JSONObject.NULL) content = row.opt("content");
            String text = content instanceof String ? (String) content : "";
            if (content instanceof JSONArray) {
                JSONArray blocks = (JSONArray) content;
                StringBuilder parts = new StringBuilder();
                for (int i = 0; i < blocks.length(); i++) {
                    JSONObject block = blocks.optJSONObject(i);
                    if (block == null) continue;
                    String piece = value(block, "text", "");
                    if (piece.isEmpty() && block.optString("type").contains("image")) piece = "[Image]";
                    if (!piece.isEmpty()) {
                        if (parts.length() > 0) parts.append('\n');
                        parts.append(piece);
                    }
                }
                text = parts.toString();
            }
            if (!text.isEmpty()) result.add(new Message("user".equals(role) ? "You" : "Hermes",
                    text, "user".equals(role)));
        }
        return result;
    }

    private void loadHistory(boolean latest) {
        if (busy) return;
        busy = true;
        if (!latest || messages.isEmpty()) showStatus(latest ? "Loading conversation…" : "Loading earlier messages…");
        updateSend();
        int offset = latest ? 0 : historyOffset;
        int first = list.getFirstVisiblePosition();
        int top = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        String sessionId = storedId, owner = profile(session);
        HermesApi client = api;
        run(() -> client.history(sessionId, owner, offset), result -> {
            JSONObject page = (JSONObject) result;
            JSONArray rows = page.optJSONArray("messages");
            List<Message> older = transcript(rows);
            if (latest) {
                if (!waitingForReply && turnError.isEmpty() && speakReply) {
                    readReply(TurnTranscript.reply(rows, turnUserRow, transcriptWatermark, submittedText));
                }
                transcriptWatermark = TurnTranscript.newestId(rows);
                String key = owner + "/" + sessionId;
                long readId = readPositions.getLong(key, 0);
                if (transcriptWatermark > readId) {
                    readPositions.edit().putLong(key, transcriptWatermark).apply();
                }
                unreadCounts.remove(key);
                unreadVersions.remove(key);
                messages.clear();
            }
            messages.addAll(0, older);
            int count = rows == null ? 0 : rows.length();
            historyOffset = offset + count;
            pageButton.setVisibility(count == 40 ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
            if (latest) bottom();
            else list.setSelectionFromTop(first + older.size(), top);
            busy = false;
            showStatus(messages.isEmpty() ? "No messages yet." : "");
            updateSend();
        }, failure -> { busy = false; error(failure); updateSend(); });
    }

    private void bottom() {
        list.removeCallbacks(scrollToLatest);
        if (followLatest) list.post(scrollToLatest);
    }

    private void alignLastMessage() {
        if (screen != 2 || !followLatest || messages.isEmpty() || list.getHeight() == 0) return;
        int last = list.getCount() - 1;
        int width = Math.max(1, list.getWidth() - list.getPaddingLeft() - list.getPaddingRight());
        View row = adapter.getView(messages.size() - 1, null, list);
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int viewport = list.getHeight() - list.getPaddingTop() - list.getPaddingBottom();
        list.setSelectionFromTop(last, viewport - row.getMeasuredHeight());
    }

    private void updateSend() {
        String command = SlashCommands.name(composer.getText().toString().trim());
        sendButton.setEnabled(!busy && !sending && !commandRunning
                && (!waitingForReply || "/stop".equals(command)));
        attachButton.setEnabled(!sending);
        pageButton.setEnabled(!busy && !sending && !waitingForReply);
    }

    private static final class Attachment {
        final Uri uri;
        final String name, mime;
        Attachment(Uri uri, String name, String mime) { this.uri = uri; this.name = name; this.mime = mime; }
        boolean image() { return mime.startsWith("image/"); }
    }

    private void pickAttachments() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(picker, PICK); }
        catch (android.content.ActivityNotFoundException error) { showStatus("No file picker is available."); }
    }

    private void dictate() {
        if (sending || waitingForReply) return;
        voiceOutput.stop();
        Intent speech = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        try { startActivityForResult(speech, DICTATE); }
        catch (android.content.ActivityNotFoundException error) {
            showStatus("No Android speech recognizer is available.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == DICTATE) {
            if (result != RESULT_OK || data == null || screen != 2) return;
            List<String> choices = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (choices == null || choices.isEmpty() || choices.get(0).trim().isEmpty()) {
                showStatus("No speech was recognized.");
                return;
            }
            if (composer.length() > 0) composer.append(" ");
            composer.append(choices.get(0).trim());
            dictatedDraft = true;
            return;
        }
        if (request != PICK || result != RESULT_OK || data == null || screen != 2) return;
        ClipData items = data.getClipData();
        if (items != null) {
            for (int index = 0; index < items.getItemCount(); index++) addAttachment(items.getItemAt(index).getUri());
        } else if (data.getData() != null) addAttachment(data.getData());
        renderAttachments();
    }

    private void addAttachment(Uri uri) {
        for (Attachment existing : attachments) if (existing.uri.equals(uri)) return;
        String name = "Attachment";
        try (Cursor row = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (row != null && row.moveToFirst() && row.getString(0) != null) name = row.getString(0);
        } catch (RuntimeException ignored) { }
        String mime = getContentResolver().getType(uri);
        attachments.add(new Attachment(uri, name, mime == null ? "application/octet-stream" : mime));
    }

    private void renderAttachments() {
        attachmentBar.removeAllViews();
        for (Attachment file : attachments) {
            Button remove = button(file.name + " ×", false, () -> {
                if (sending) return;
                attachments.remove(file);
                renderAttachments();
            });
            remove.setContentDescription("Remove " + file.name);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.setMargins(0, 0, dp(7), dp(6));
            attachmentBar.addView(remove, params);
        }
    }

    private HermesApi.Gateway attachChat(HermesApi client, String owner, String requestId, int version)
            throws Exception {
        if (version != viewVersion) throw new IOException("Chat closed.");
        HermesApi.Gateway connection = gateway;
        if (connection == null || connection.isClosed()) {
            liveId = "";
            connection = client.connect(owner, new HermesApi.Events() {
                public void event(JSONObject event) {
                    runOnUiThread(() -> { if (version == viewVersion) handleEvent(event); });
                }

                public void clarification(Clarification question) {
                    runOnUiThread(() -> { if (version == viewVersion) offerQuestion(question); });
                }

                public void disconnected() {
                    runOnUiThread(() -> {
                        if (version != viewVersion || sending) return;
                        if (waitingForReply) showStatus("Live updates disconnected. Checking for a reply…");
                    });
                }
            });
            if (version != viewVersion) {
                connection.close();
                throw new IOException("Chat closed.");
            }
            gateway = connection;
            try { connection.enableServerQuestions(); }
            catch (IOException ignored) { /* Older gateways can still accept chat messages. */ }
        }
        if (liveId.isEmpty()) {
            boolean creating = storedId.isEmpty();
            if (version != viewVersion) {
                connection.close();
                throw new IOException("Chat closed.");
            }
            JSONObject snapshot = creating ? connection.createSession(owner, requestId)
                    : connection.rpc("session.resume", HermesApi.json("session_id", storedId,
                            "profile", owner, "omit_messages", true));
            if (version != viewVersion) {
                connection.close();
                throw new IOException("Chat closed.");
            }
            liveId = snapshot.getString("session_id");
            if (creating) {
                storedId = value(snapshot, "stored_session_id", liveId);
                notifications.viewing(client, owner, storedId);
            } else {
                JSONArray open = snapshot.optJSONArray("open_requests");
                if (open == null && !snapshot.has("prompts")) {
                    try {
                        open = connection.rpc("session.events.since", HermesApi.json(
                                "session_id", liveId, "last_seen", Long.MAX_VALUE)).optJSONArray("open_requests");
                    } catch (IOException ignored) { /* Older gateways may not replay questions. */ }
                }
                JSONArray requests = open, pending = snapshot.optJSONArray("prompts");
                String runtime = liveId;
                runOnUiThread(() -> {
                    if (version != viewVersion) return;
                    if (requests != null) for (int i = 0; i < requests.length(); i++) {
                        JSONObject row = requests.optJSONObject(i);
                        if (row != null) offerQuestion(Clarification.request(row));
                    }
                    if (pending != null) for (int i = 0; i < pending.length(); i++) {
                        JSONObject row = pending.optJSONObject(i);
                        if (row != null && "clarify".equals(row.optString("kind"))) {
                            offerQuestion(Clarification.canonical(runtime, row));
                        }
                    }
                });
            }
        }
        return connection;
    }

    private void offerQuestion(Clarification question) {
        if (question == null || screen != 2) return;
        if (!liveId.isEmpty() && !liveId.equals(question.session) && !storedId.equals(question.session)) return;
        if (questions.putIfAbsent(question.key(), question) == null) {
            questionButton.setVisibility(View.VISIBLE);
            showQuestion();
        }
    }

    private void showQuestion() {
        if (!foreground || locked || questions.isEmpty() || questionDialog != null || screen != 2) return;
        Clarification prompt = questions.values().iterator().next();
        if (gateway == null || gateway.isClosed()) {
            HermesApi client = api;
            String owner = profile(session);
            int version = viewVersion;
            run(() -> attachChat(client, owner, null, version), ignored -> showQuestion(), this::error);
            return;
        }
        LinearLayout fields = column();
        fields.setPadding(dp(22), 0, dp(22), dp(8));
        List<EditText> entries = new ArrayList<>();
        List<java.util.function.Supplier<String>> selections = new ArrayList<>();
        for (Clarification.Question question : prompt.questions) {
            TextView text = label(question.text, 16, INK);
            text.setPadding(0, dp(10), 0, dp(5));
            fields.addView(text);
            List<CheckBox> checks = new ArrayList<>();
            RadioGroup radios = new RadioGroup(this);
            if (!question.choices.isEmpty()) {
                if (!question.multiple) fields.addView(radios);
                for (String choice : question.choices) {
                    if (question.multiple) {
                        CheckBox check = new CheckBox(this);
                        check.setText(choice);
                        fields.addView(check, -1, -2);
                        checks.add(check);
                    } else {
                        RadioButton radio = new RadioButton(this);
                        radio.setId(View.generateViewId());
                        radio.setText(choice);
                        radios.addView(radio, -1, -2);
                    }
                }
            }
            EditText entry = input("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            entry.setHint(question.choices.isEmpty() ? "Your answer" : "Or type your own answer");
            fields.addView(entry, -1, -2);
            entries.add(entry);
            selections.add(() -> {
                String custom = entry.getText().toString().trim();
                if (question.multiple) {
                    JSONArray selected = new JSONArray();
                    for (CheckBox option : checks) if (option.isChecked()) selected.put(option.getText().toString());
                    if (!custom.isEmpty()) selected.put(custom);
                    return selected.length() == 0 ? "" : selected.toString();
                }
                if (!custom.isEmpty()) return custom;
                RadioButton selected = radios.findViewById(radios.getCheckedRadioButtonId());
                return selected == null ? "" : selected.getText().toString();
            });
        }
        fields.setFocusableInTouchMode(true);
        fields.requestFocus();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields, -1, -2);
        displayedQuestion = prompt.key();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Hermes has a question")
                .setView(scroll).setNegativeButton("Later", null)
                .setNeutralButton("Skip", (view, which) -> answerQuestion(prompt, new JSONObject()))
                .setPositiveButton("Send answer", null).create();
        questionDialog = dialog;
        dialog.setOnDismissListener(view -> {
            if (questionDialog == dialog) {
                questionDialog = null;
                displayedQuestion = null;
            }
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            JSONObject answers = new JSONObject();
            boolean any = false;
            for (int i = 0; i < selections.size(); i++) {
                String selected = selections.get(i).get();
                if (!selected.isEmpty()) any = true;
                try { answers.put(prompt.questions.get(i).id, selected.isEmpty() ? JSONObject.NULL : selected); }
                catch (JSONException failure) { error(failure); return; }
            }
            if (!any) {
                entries.get(0).setError("Choose or enter an answer, or tap Skip.");
                return;
            }
            dialog.dismiss();
            answerQuestion(prompt, answers);
        });
    }

    private void answerQuestion(Clarification prompt, JSONObject answers) {
        HermesApi.Gateway connection = gateway;
        if (connection == null || connection.isClosed()) {
            showStatus("Chat disconnected. Tap Answer Hermes to reconnect.");
            return;
        }
        run(() -> {
            connection.respond(prompt, answers);
            return null;
        }, ignored -> removeQuestion(prompt.key()), this::error);
    }

    private void removeQuestion(String key) {
        if (questions.remove(key) == null) return;
        if (key.equals(displayedQuestion) && questionDialog != null) questionDialog.dismiss();
        questionButton.setVisibility(questions.isEmpty() ? View.GONE : View.VISIBLE);
        showQuestion();
    }

    private void send() {
        if (busy || sending || commandRunning) return;
        String typed = composer.getText().toString().trim();
        String command = SlashCommands.name(typed);
        if (command != null) {
            if (loadingCommands && !slashCommands.containsKey(command)) {
                showStatus("Hermes is still loading slash commands.");
                return;
            }
            sendCommand(command, typed);
        } else if (!waitingForReply) sendMessage(typed);
    }

    private void sendCommand(String command, String typed) {
        if (!slashCommands.containsKey(command)) {
            showStatus("That slash command isn’t available in this chat.");
            return;
        }
        if (!attachments.isEmpty()) {
            showStatus("Remove attachments before running a slash command.");
            return;
        }
        if ("/new".equals(command) || "/stop".equals(command)) {
            if (!typed.equals(command)) {
                showStatus("Use " + command + " without arguments.");
                return;
            }
            if ("/new".equals(command)) {
                closeGateway();
                chatScreen(HermesApi.json("profile", profile(session), "title", "New chat"));
                return;
            }
            if (!waitingForReply || gateway == null || gateway.isClosed()) {
                showStatus("There’s no connected response to stop.");
                return;
            }
            runCommand(command, typed, true, false);
        } else if (!waitingForReply) {
            boolean skill = slashSkills.contains(command);
            if (storedId.isEmpty() && !skill) {
                showStatus("Send a first message before running this command.");
                return;
            }
            runCommand(command, typed, false, skill);
        }
    }

    private void runCommand(String command, String typed, boolean stop, boolean skill) {
        commandRunning = true;
        updateSend();
        showStatus(stop ? "Stopping response…" : "Running command…");
        HermesApi client = api;
        String owner = profile(session);
        int version = viewVersion;
        run(() -> {
            HermesApi.Gateway connection = attachChat(client, owner, createRequestId, version);
            if (stop) return connection.interrupt(liveId, activeGeneration);
            if (skill) return connection.dispatchSkill(liveId, command, typed.substring(command.length()).trim());
            return connection.slash(liveId, typed);
        }, result -> {
            commandRunning = false;
            JSONObject reply = (JSONObject) result;
            if (composer.getText().toString().trim().equals(typed)) composer.setText("");
            if (stop) {
                showStatus("not_interrupted".equals(reply.optString("status"))
                        ? "Hermes has already finished." : "Stop requested.");
            } else {
                String type = value(reply, "type", "");
                String prompt = value(reply, "message", "");
                if (("skill".equals(type) || "send".equals(type)) && !prompt.isEmpty()) {
                    sendMessage(prompt, skill ? typed : prompt);
                    return;
                }
                if ("prefill".equals(type) && !prompt.isEmpty()) composer.setText(prompt);
                String output = value(reply, "output", value(reply, "notice", ""));
                if (!output.isEmpty()) {
                    messages.add(new Message("Hermes", output, false));
                    followLatest = true;
                    adapter.notifyDataSetChanged();
                    bottom();
                }
                showStatus(output.isEmpty() && type.isEmpty() ? "Command completed." : "");
            }
            updateSend();
        }, failure -> {
            commandRunning = false;
            error(failure);
            updateSend();
        });
    }

    private void sendMessage(String typed) { sendMessage(typed, typed); }

    private void sendMessage(String typed, String displayed) {
        List<Attachment> selected = new ArrayList<>(attachments);
        if (typed.isEmpty() && selected.isEmpty()) return;
        boolean voiceTurn = dictatedDraft && !typed.isEmpty();
        voiceOutput.stop();
        String owner = profile(session), requestId = createRequestId;
        long beforeSend = transcriptWatermark;
        String titleAtSend = currentNotificationTitle();
        int version = viewVersion;
        HermesApi client = api;
        sending = true;
        activeGeneration = -1;
        admissionId = "";
        earlyEvents.clear();
        updateSend();
        showStatus(selected.isEmpty() ? "Sending…" : "Uploading attachments…");
        notifications.startSending();
        run(() -> {
            try {
                attachChat(client, owner, requestId, version);
                JSONArray images = new JSONArray();
                List<String> text = new ArrayList<>();
                for (Attachment file : selected) {
                    JSONObject attached;
                    if (file.image()) {
                        attached = gateway.rpc("image.attach_bytes", HermesApi.json("session_id", liveId,
                                "content_base64", HermesApi.imageBytes(getContentResolver(), file.uri, file.name),
                                "filename", file.name));
                        if (attached.optBoolean("attached")) {
                            images.put(HermesApi.json("path", attached.getString("path"),
                                    "mime", value(attached, "mime", file.mime)));
                        }
                    } else {
                        JSONObject staged = client.upload(getContentResolver(), file.uri, file.name, file.mime, owner);
                        JSONObject params = HermesApi.json("session_id", liveId, "name", file.name);
                        if (staged.has("staged_upload")) params.put("staged_upload", staged.getJSONObject("staged_upload"));
                        else params.put("path", staged.getString("path"));
                        attached = gateway.rpc("file.attach", params);
                        if (attached.optBoolean("attached")) text.add(attached.getString("ref_text"));
                    }
                    if (!attached.optBoolean("attached")) {
                        throw new IOException(value(attached, "message", "Could not attach " + file.name + "."));
                    }
                }
                if (!typed.isEmpty()) text.add(typed);
                if (text.isEmpty()) text.add("What do you see in this image?");
                String prompt = String.join("\n\n", text);
                JSONObject receipt = gateway.submit(liveId, prompt, images);
                String state = receipt.optString("status");
                if (!receipt.optBoolean("voice_stopped") && !"busy".equals(state)
                        && !"rejected".equals(state) && !"error".equals(state)) {
                    notifications.track(client, owner, storedId, receipt.optLong("user_row_id"),
                            beforeSend, prompt, titleAtSend);
                }
                return new Submitted(receipt, prompt);
            } finally {
                notifications.finishedSending();
            }
        }, result -> {
            Submitted submitted = (Submitted) result;
            JSONObject receipt = submitted.receipt;
            sending = false;
            String state = receipt.optString("status");
            if ("busy".equals(state) || "rejected".equals(state) || "error".equals(state)) {
                showStatus(value(receipt, "message", "Hermes could not accept the message. Try again when the agent is idle."));
                updateSend();
                return;
            }
            composer.setText("");
            dictatedDraft = false;
            speakReply = voiceTurn;
            attachments.clear();
            renderAttachments();
            String names = "";
            for (Attachment file : selected) names += "\n" + file.name;
            Message sent = new Message("You", (displayed + names).trim(), true);
            messages.add(sent);
            followLatest = true;
            adapter.notifyDataSetChanged();
            bottom();
            admissionId = value(receipt, "admission_id", "");
            activeGeneration = receipt.optLong("execution_generation", -1);
            turnUserRow = receipt.optLong("user_row_id");
            submittedText = submitted.prompt;
            waitingForReply = true;
            if ("terminal".equals(state) || receipt.optBoolean("voice_stopped")) {
                if (receipt.optBoolean("voice_stopped")) notifications.complete(api, owner, storedId, false);
                finishTurn();
            }
            else {
                if (gateway == null || gateway.isClosed()) {
                    showStatus("Live updates disconnected. Checking for a reply…");
                } else {
                    showStatus("queued".equals(state) ? "Message queued…" : "Message sent. Waiting for Hermes…");
                }
                for (JSONObject event : earlyEvents) handleEvent(event);
                if (waitingForReply) scheduleReplyCheck(++replyCheck, 0);
            }
            earlyEvents.clear();
            updateSend();
        }, failure -> {
            sending = false;
            waitingForReply = false;
            error(failure);
            updateSend();
        });
        turnError = "";
        stream = null;
    }

    private static final class Submitted {
        final JSONObject receipt;
        final String prompt;
        Submitted(JSONObject receipt, String prompt) {
            this.receipt = receipt;
            this.prompt = prompt;
        }
    }

    private void scheduleReplyCheck(int check, int attempts) {
        root.postDelayed(() -> {
            if (check != replyCheck || !waitingForReply || isDestroyed()) return;
            String stored = storedId, owner = profile(session), prompt = submittedText;
            long userRow = turnUserRow, watermark = transcriptWatermark;
            HermesApi client = api;
            run(() -> client.history(stored, owner, 0), result -> {
                if (check != replyCheck || !waitingForReply) return;
                JSONArray rows = ((JSONObject) result).optJSONArray("messages");
                String reply = TurnTranscript.reply(rows, userRow, watermark, prompt);
                if (!reply.isEmpty()) {
                    readReply(reply);
                    finishTurn();
                } else {
                    if (attempts >= 6 && (gateway == null || gateway.isClosed())) {
                        showStatus("Live updates disconnected. Still checking the saved conversation…");
                    }
                    scheduleReplyCheck(check, attempts + 1);
                }
            }, failure -> {
                if (check != replyCheck || !waitingForReply) return;
                if (gateway == null || gateway.isClosed()) {
                    showStatus("Could not check the conversation. Retrying…");
                }
                scheduleReplyCheck(check, attempts + 1);
            });
        }, attempts < 6 ? 5000 : 15000);
    }

    private String turnError = "";

    private void handleEvent(JSONObject event) {
        String eventType = event.optString("type");
        JSONObject questionPayload = event.optJSONObject("payload");
        if (questionPayload != null) {
            if ("clarify.request".equals(eventType)) {
                offerQuestion(Clarification.canonical(event.optString("session_id"), questionPayload));
                return;
            }
            if ("clarify.settled".equals(eventType)) {
                removeQuestion("prompt/" + questionPayload.optString("prompt_id"));
                return;
            }
            if ("request.cancel".equals(eventType) && "clarify".equals(questionPayload.optString("method"))) {
                removeQuestion("request/" + questionPayload.optString("id"));
                return;
            }
        }
        if ("session.title".equals(event.optString("type"))) {
            JSONObject payload = event.optJSONObject("payload");
            if (payload != null
                    && (storedId.equals(payload.optString("session_id"))
                    || liveId.equals(event.optString("session_id")))) {
                String generated = value(payload, "title", "");
                if (!generated.isEmpty()) chatTitle.setText(generated);
            }
            return;
        }
        if ((!sending && !waitingForReply) || !liveId.equals(event.optString("session_id"))) return;
        if (sending) {
            earlyEvents.add(event);
            return;
        }
        String eventAdmission = event.optString("admission_id", "");
        if (!admissionId.isEmpty() && !eventAdmission.isEmpty() && !admissionId.equals(eventAdmission)) return;
        if ("session.replay_gap".equals(event.optString("type"))) {
            showStatus("Some live updates were missed. Checking for a saved reply…");
            return;
        }
        JSONObject payload = event.optJSONObject("payload");
        if (payload == null) return;
        String type = event.optString("type");
        if ("message.start".equals(type)) {
            activeGeneration = event.optLong("execution_generation", activeGeneration);
            showStatus("Hermes is working…");
        } else if ("tool.start".equals(type)) {
            showStatus("Hermes is running " + value(payload, "name", "a tool") + "…");
        } else if ("tool.complete".equals(type)) {
            showStatus("Hermes is working…");
        } else if ("status.update".equals(type)) {
            String detail = value(payload, "text", "");
            if (!detail.isEmpty()) showStatus(detail);
        } else if ("error".equals(type)) {
            turnError = value(payload, "message", "Hermes could not finish the reply.");
            finishTurn();
        } else if ("message.delta".equals(type)) {
            String piece = value(payload, "text", "");
            if (piece.isEmpty()) return;
            if (stream == null) {
                stream = new Message("Hermes", "", false);
                messages.add(stream);
            }
            stream.text += piece;
            adapter.notifyDataSetChanged();
            bottom();
        } else if ("message.complete".equals(type)) {
            if ("error".equals(payload.optString("status"))) {
                turnError = value(payload, "text", "Hermes could not finish the reply.");
            }
            if (payload.optBoolean("paused")) {
                showStatus("Hermes paused this turn. Checking for a saved reply…");
                return;
            }
            if (!sending) {
                if (turnError.isEmpty()) readReply(value(payload, "text", stream == null ? "" : stream.text));
                finishTurn();
            }
        }
    }

    private void readReply(String reply) {
        if (!speakReply || reply.isEmpty()) return;
        speakReply = false;
        if (foreground && !locked) voiceOutput.speak(reply);
    }

    private String currentNotificationTitle() {
        String title = chatTitle.getText().toString().trim();
        return "Untitled session".equals(title) || (createRequestId != null && "New chat".equals(title))
                ? "" : title;
    }

    private void finishTurn() {
        String title = currentNotificationTitle();
        String owner = profile(session), id = storedId;
        if (turnError.isEmpty() && !foreground && title.isEmpty() && notifications.enabled()) {
            HermesApi client = api;
            worker.execute(() -> notifications.completeWithServerTitle(client, owner, id));
        } else {
            notifications.complete(api, owner, id, turnError.isEmpty(), title);
        }
        waitingForReply = false;
        replyCheck++;
        if (!turnError.isEmpty()) {
            if (stream == null) messages.add(new Message("Hermes", turnError, false));
            else stream.text = turnError;
            adapter.notifyDataSetChanged();
            bottom();
            showStatus("Hermes reported an error.");
            updateSend();
        } else loadHistory(true);
    }

    private void leaveChat() {
        if (sending || commandRunning) {
            showStatus("Wait for the current request to finish sending.");
            return;
        }
        voiceOutput.stop();
        closeGateway();
        sessionsScreen(true);
    }

    private void closeGateway() {
        questions.clear();
        if (questionDialog != null) questionDialog.dismiss();
        HermesApi.Gateway connection = gateway;
        gateway = null;
        liveId = "";
        if (connection != null) connection.close();
    }

    @Override public void onBackPressed() {
        if (locked) {
            super.onBackPressed();
            return;
        }
        if (screen == 2) leaveChat();
        else if (screen == 1) connectionSettings();
        else if (!busy) super.onBackPressed();
    }

    @Override protected void onDestroy() {
        viewVersion++;
        biometrics.cancel();
        closeGateway();
        if (api != null) api.close();
        TailnetTunnel.cancelLogin();
        voiceOutput.close();
        pinWorker.shutdownNow();
        worker.shutdownNow();
        super.onDestroy();
    }
}
