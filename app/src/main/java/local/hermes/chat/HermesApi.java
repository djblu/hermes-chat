package local.hermes.chat;

import android.content.ContentResolver;
import android.net.Uri;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.EOFException;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProtocolException;
import java.net.SocketException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import okhttp3.*;
import okio.BufferedSink;
import org.json.*;

final class HermesApi implements AutoCloseable {
    static final MediaType JSON = MediaType.parse("application/json");
    private final OkHttpClient client;
    private final HttpUrl base;
    private final TailnetTunnel tunnel;
    private final String origin;
    private final String username, password;
    private volatile boolean closed;

    HermesApi(String address, String username, String password) throws IOException {
        this(address, username, password, null, "", null);
    }

    HermesApi(String address, String username, String password, File tailnetState, String authKey,
              Consumer<String> onTailnetLogin) throws IOException {
        String value = address.trim();
        if (!value.contains("://")) value = "http://" + value;
        base = HttpUrl.parse(value);
        if (base == null || !base.username().isEmpty() || !base.password().isEmpty()
                || base.query() != null || base.fragment() != null) {
            throw new IOException("Enter a valid HTTP or HTTPS server URL.");
        }
        origin = base.newBuilder().encodedPath("/").build().toString().replaceFirst("/$", "");
        this.username = username;
        this.password = password;
        tunnel = tailnetState == null ? null : TailnetTunnel.start(tailnetState, base, authKey, onTailnetLogin);
        OkHttpClient.Builder builder = new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .connectTimeout(10, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(90, TimeUnit.SECONDS).pingInterval(25, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false).cookieJar(new CookieJar() {
                    private final List<Cookie> cookies = new ArrayList<>();
                    public synchronized void saveFromResponse(HttpUrl url, List<Cookie> incoming) {
                        for (Cookie cookie : incoming) {
                            cookies.removeIf(c -> c.name().equals(cookie.name())
                                    && c.domain().equals(cookie.domain()) && c.path().equals(cookie.path()));
                            if (cookie.expiresAt() > System.currentTimeMillis()) cookies.add(cookie);
                        }
                    }
                    public synchronized List<Cookie> loadForRequest(HttpUrl url) {
                        List<Cookie> matched = new ArrayList<>();
                        for (Cookie cookie : cookies) {
                            if (cookie.expiresAt() > System.currentTimeMillis() && cookie.matches(url)) {
                                matched.add(cookie);
                            }
                        }
                        return matched;
                    }
                });
        if (tunnel != null) builder.proxy(Proxy.NO_PROXY).socketFactory(tunnel.sockets())
                .dns(host -> Collections.singletonList(InetAddress.getByAddress(new byte[]{127, 0, 0, 1})));
        client = builder.build();
    }

    String address() { return base.toString(); }

    String accountKey() {
        try {
            byte[] identity = (address() + "\n" + username).getBytes(StandardCharsets.UTF_8);
            return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(identity),
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    static JSONObject json(Object... pairs) {
        JSONObject result = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        } catch (JSONException error) { throw new IllegalArgumentException(error); }
        return result;
    }

    static final class HttpError extends IOException {
        final int code;
        HttpError(int code, String message) { super(message); this.code = code; }
    }

    private HttpUrl url(String path) {
        return HttpUrl.get(base.toString().replaceFirst("/$", "") + path);
    }

    private Request request(String path, RequestBody body) {
        Request.Builder request = new Request.Builder().url(url(path))
                .header("Origin", origin).header("Accept", "application/json");
        return (body == null ? request.get() : request.post(body)).build();
    }

    private JSONObject execute(Request request) throws Exception {
        if (closed) throw new IOException("Connection closed.");
        try (Response response = client.newCall(request).execute()) {
            String body = response.body() == null ? "" : response.body().string();
            if (!response.isSuccessful()) {
                String detail = "";
                try {
                    Object value = new JSONObject(body).opt("detail");
                    if (value instanceof String) detail = (String) value;
                } catch (JSONException ignored) { }
                if (response.code() == 401 && request.url().encodedPath().endsWith("/password-login")) {
                    detail = "Check your Hermes username and password.";
                }
                throw new HttpError(response.code(), detail.isEmpty()
                        ? "Hermes returned HTTP " + response.code() + "." : detail);
            }
            try { return new JSONObject(body); }
            catch (JSONException error) { throw new IOException("This URL did not return a Hermes API response."); }
        }
    }

    void login() throws Exception {
        execute(request("/auth/password-login", RequestBody.create(JSON,
                json("provider", "basic", "username", username, "password", password).toString())));
    }

    JSONObject call(String path, RequestBody body) throws Exception {
        return call(request(path, body));
    }

    private JSONObject call(Request request) throws Exception {
        try { return executeReadRetry(request); }
        catch (HttpError error) {
            if (error.code != 401) throw error;
            login();
            return executeReadRetry(request);
        }
    }

    private JSONObject executeReadRetry(Request request) throws Exception {
        try {
            return execute(request);
        } catch (IOException error) {
            if (closed || Thread.currentThread().isInterrupted() || !request.method().equals("GET")
                    || !droppedStream(error)) throw error;
            return execute(request);
        }
    }

    static boolean droppedStream(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof EOFException) return true;
            String detail = cause.getMessage();
            if (detail == null) continue;
            if (cause instanceof ProtocolException && detail.startsWith("unexpected end of stream")) return true;
            if (cause instanceof SocketException && (detail.contains("Connection reset")
                    || detail.contains("Broken pipe"))) return true;
        }
        return false;
    }

    JSONObject sessions(int offset) throws Exception {
        String params = "?limit=50&archived=include&order=recent&offset=" + offset;
        try { return call("/api/profiles/sessions" + params, null); }
        catch (HttpError error) {
            if (error.code != 404 && error.code != 405) throw error;
            return call("/api/sessions" + params, null);
        }
    }

    void deleteSession(String id, String profile) throws Exception {
        String path = "/api/sessions/" + Uri.encode(id);
        String owner = "?profile=" + Uri.encode(profile);
        String deletePath = path + owner;
        JSONObject snapshot = null;
        try {
            snapshot = call(path + "/mutation-snapshot" + owner, null);
        } catch (HttpError error) {
            // Older dashboards accept DELETE without a mutation snapshot.
            if (error.code != 404 && error.code != 405) throw error;
        }
        if (snapshot != null) {
            if (!snapshot.getBoolean("exists")) return;
            deletePath += "&request_id=" + UUID.randomUUID()
                    + "&expected_revision=" + snapshot.getLong("runtime_revision");
            if (!snapshot.isNull("runtime_generation")) {
                deletePath += "&expected_generation=" + snapshot.getLong("runtime_generation");
            }
        }
        JSONObject result = call(request(deletePath, null).newBuilder().delete().build());
        if (!result.optBoolean("ok")) throw new IOException("Hermes did not confirm deletion.");
    }

    String sessionTitle(String id, String profile) throws Exception {
        JSONObject detail = call("/api/sessions/" + Uri.encode(id) + "?profile=" + Uri.encode(profile), null);
        return detail.isNull("title") ? "" : detail.optString("title", "").trim();
    }

    JSONObject history(String id, String profile, int offset) throws Exception {
        return call("/api/sessions/" + Uri.encode(id) + "/messages?limit=40&order=latest"
                + "&inline_images=false&include_compacted=true&offset=" + offset
                + "&profile=" + Uri.encode(profile), null);
    }

    JSONObject upload(ContentResolver resolver, Uri uri, String name, String mime, String profile) throws Exception {
        RequestBody file = new RequestBody() {
            public MediaType contentType() { return MediaType.parse(mime); }
            public void writeTo(BufferedSink sink) throws IOException {
                try (InputStream input = resolver.openInputStream(uri)) {
                    if (input == null) throw new IOException("Could not open " + name + ".");
                    byte[] buffer = new byte[65536];
                    long total = 0;
                    for (int count; (count = input.read(buffer)) != -1;) {
                        total += count;
                        if (total > 16L * 1024 * 1024) throw new IOException("File exceeds 16 MiB: " + name);
                        sink.write(buffer, 0, count);
                    }
                }
            }
        };
        MultipartBody body = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", name, file).build();
        return call("/api/chat/file-upload?profile=" + Uri.encode(profile), body);
    }

    static String imageBytes(ContentResolver resolver, Uri uri, String name) throws IOException {
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("Could not open " + name + ".");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            for (int count; (count = input.read(buffer)) != -1;) {
                if (bytes.size() + count > 25 * 1024 * 1024) {
                    throw new IOException("Image exceeds 25 MiB: " + name);
                }
                bytes.write(buffer, 0, count);
            }
            return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
        }
    }

    interface Events {
        void event(JSONObject event);
        void disconnected();
        default void clarification(Clarification clarification) { }
    }

    Gateway connect(String profile, Events events) throws Exception {
        RequestBody empty = RequestBody.create(null, new byte[0]);
        JSONObject ticket;
        try {
            ticket = call("/api/webapp/socket-ticket?socket=gateway&profile=" + Uri.encode(profile), empty);
        } catch (HttpError error) {
            if (error.code != 404 && error.code != 405) throw error;
            ticket = call("/api/auth/ws-ticket", empty);
        }
        String path = "/api/ws?profile=" + Uri.encode(profile) + "&ticket="
                + Uri.encode(ticket.getString("ticket"));
        Gateway gateway = new Gateway(events);
        gateway.socket = client.newWebSocket(request(path, null), gateway);
        try {
            gateway.ready.get(25, TimeUnit.SECONDS);
            return gateway;
        } catch (Exception error) {
            gateway.close();
            throw readable(error);
        }
    }

    private static Exception readable(Exception error) {
        if (error.getCause() instanceof IOException) return (IOException) error.getCause();
        if (error instanceof java.util.concurrent.TimeoutException) return new IOException("Hermes did not respond in time.");
        return error;
    }

    @Override public void close() {
        if (ReplyNotifications.activeConnection == this) ReplyNotifications.activeConnection = null;
        closed = true;
        client.dispatcher().cancelAll();
        client.connectionPool().evictAll();
        if (tunnel != null) tunnel.close();
    }

    static final class Gateway extends WebSocketListener {
        private final Events events;
        private final AtomicInteger next = new AtomicInteger();
        private final ConcurrentHashMap<Integer, CompletableFuture<JSONObject>> pending = new ConcurrentHashMap<>();
        private final CompletableFuture<Void> ready = new CompletableFuture<>();
        private volatile WebSocket socket;
        private volatile boolean sessionAuthority;
        private volatile boolean closed;

        Gateway(Events events) { this.events = events; }

        @Override public void onMessage(WebSocket socket, String wire) {
            try {
                JSONObject msg = new JSONObject(wire);
                JSONObject event = msg.optJSONObject("params");
                if ("event".equals(msg.optString("method")) && event != null) {
                    if ("gateway.ready".equals(event.optString("type"))) {
                        JSONObject capabilities = event.optJSONObject("payload");
                        sessionAuthority = capabilities != null && capabilities.optBoolean("session_authority");
                        ready.complete(null);
                    } else events.event(event);
                    return;
                }
                if (msg.has("method") && !msg.isNull("id")) {
                    Clarification clarification = Clarification.request(msg);
                    if (clarification != null) events.clarification(clarification);
                    else socket.send(json("jsonrpc", "2.0", "id", msg.opt("id"), "error",
                            json("code", -32601, "message", "Unsupported request")).toString());
                    return;
                }
                CompletableFuture<JSONObject> waiting = pending.remove(msg.optInt("id", -1));
                if (waiting == null) return;
                JSONObject error = msg.optJSONObject("error");
                if (error != null) waiting.completeExceptionally(new IOException(
                        error.optString("message", "Hermes rejected the request.")));
                else {
                    JSONObject result = msg.optJSONObject("result");
                    if (result == null) waiting.completeExceptionally(new IOException("Invalid Hermes RPC response."));
                    else waiting.complete(result);
                }
            } catch (JSONException ignored) { }
        }

        JSONObject commands(String profile, String session) throws Exception {
            JSONObject params = json("profile", profile);
            if (!session.isEmpty()) params.put("session_id", session);
            return rpc("commands.catalog", params);
        }

        JSONObject slash(String session, String command) throws Exception {
            return rpc("slash.exec", json("session_id", session, "command", command));
        }

        JSONObject dispatchSkill(String session, String name, String args) throws Exception {
            return rpc("command.dispatch", json("session_id", session, "name", name.substring(1), "arg", args));
        }

        JSONObject interrupt(String session, long generation) throws Exception {
            JSONObject params = json("session_id", session);
            if (sessionAuthority) {
                if (generation < 0) throw new IOException("Wait for Hermes to start the turn before using /stop.");
                params.put("execution_generation", generation);
            }
            return rpc("session.interrupt", params);
        }

        void enableServerQuestions() throws Exception {
            rpc("client.capabilities", json("server_requests", true));
        }

        void respond(Clarification prompt, JSONObject answers) throws Exception {
            if (prompt.canonical) {
                rpc("clarify.respond", json("session_id", prompt.session,
                        "prompt_id", prompt.id, "execution_generation", prompt.generation,
                        "answer", answers.isNull(prompt.id.toString()) ? "" : answers.optString(prompt.id.toString())));
            } else if (closed || !socket.send(json("jsonrpc", "2.0", "id", prompt.id,
                    "result", json("answers", answers, "outcome", "submitted")).toString())) {
                throw new IOException("The chat connection closed before the answer was sent.");
            }
        }

        JSONObject createSession(String profile, String requestId) throws Exception {
            return rpc("session.create", json("profile", profile, "follow_profile_config", true,
                    "source", sessionAuthority ? "gui" : "desktop",
                    sessionAuthority ? "request_id" : "idempotency_key", requestId));
        }

        JSONObject submit(String sessionId, String text, JSONArray images) throws Exception {
            JSONObject params = json("session_id", sessionId, "text", text);
            if (sessionAuthority) {
                params.put("submission_id", UUID.randomUUID().toString());
                if (images.length() > 0) params.put("attachments", images);
            }
            // Legacy image.attach_bytes already queued the images for this turn.
            return rpc("prompt.submit", params);
        }

        JSONObject rpc(String method, JSONObject params) throws Exception {
            int id = next.incrementAndGet();
            CompletableFuture<JSONObject> waiting = new CompletableFuture<>();
            pending.put(id, waiting);
            try {
                if (closed || !socket.send(json("jsonrpc", "2.0", "id", id,
                        "method", method, "params", params).toString())) {
                    throw new IOException("Chat connection closed.");
                }
                return waiting.get(60, TimeUnit.SECONDS);
            } catch (Exception error) { throw readable(error); }
            finally { pending.remove(id); }
        }

        private void ended(IOException error) {
            ready.completeExceptionally(error);
            for (CompletableFuture<JSONObject> waiting : pending.values()) {
                waiting.completeExceptionally(error);
            }
            if (!closed) events.disconnected();
            closed = true;
        }

        @Override public void onFailure(WebSocket ws, Throwable error, Response response) {
            ended(new IOException(response == null ? "Chat connection lost."
                    : "Hermes refused the chat connection (HTTP " + response.code() + ")."));
        }

        @Override public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(1000, null);
            ended(new IOException(reason.isEmpty() ? "Hermes closed the chat connection." : reason));
        }

        boolean isClosed() { return closed; }

        void close() {
            closed = true;
            if (socket != null) socket.cancel();
            ended(new IOException("Chat connection closed."));
        }
    }
}
