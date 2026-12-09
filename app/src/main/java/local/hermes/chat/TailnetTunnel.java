package local.hermes.chat;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.function.Consumer;
import javax.net.SocketFactory;
import okhttp3.HttpUrl;

final class TailnetTunnel implements AutoCloseable {
    private final InetSocketAddress loopback;
    private final byte[] secretBytes;
    private final int port;
    private boolean closed;
    private static volatile Consumer<String> loginLink;

    private TailnetTunnel(int port, String secret) {
        this.port = port;
        loopback = new InetSocketAddress("127.0.0.1", port);
        secretBytes = secret.getBytes(StandardCharsets.US_ASCII);
    }

    static synchronized TailnetTunnel start(File directory, HttpUrl url, String authKey,
                                             Consumer<String> onLogin) throws IOException {
        String host = url.host();
        String target = (host.contains(":") ? "[" + host + "]" : host) + ":" + url.port();
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        char[] chars = new char[64];
        String alphabet = "0123456789abcdef";
        for (int i = 0; i < random.length; i++) {
            int value = random[i] & 255;
            chars[2 * i] = alphabet.charAt(value >>> 4);
            chars[2 * i + 1] = alphabet.charAt(value & 15);
        }
        String secret = new String(chars);
        try {
            System.loadLibrary("hermestailnet");
            loginLink = onLogin;
            int port = startNative(directory.getAbsolutePath(), authKey, target, secret);
            if (port == -3) throw new IOException("Tailscale sign-in cancelled.");
            if (port == -2) throw new IOException("Tailscale sign-in did not complete. Check your internet connection and device approval, then try again.");
            if (port < 1) throw new IOException("Could not start the embedded Tailscale connection.");
            return new TailnetTunnel(port, secret);
        } catch (UnsatisfiedLinkError error) {
            throw new IOException("Embedded Tailscale is unavailable on this Android device.", error);
        } finally {
            loginLink = null;
        }
    }

    private static void onLoginURL(String url) {
        Consumer<String> callback = loginLink;
        HttpUrl link = HttpUrl.parse(url);
        if (callback != null && link != null && link.isHttps() && "login.tailscale.com".equals(link.host())
                && link.username().isEmpty() && link.password().isEmpty() && link.port() == 443) {
            callback.accept(link.toString());
        }
    }

    static void cancelLogin() {
        if (loginLink != null) cancelNative();
    }

    // Called by tsnet's Android network monitor. Android exposes this list through Java.
    private static String networkInterfaces() throws IOException {
        StringBuilder output = new StringBuilder();
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface entry = interfaces.nextElement();
            int flags = (entry.isUp() ? 1 | 32 : 0) | (entry.supportsMulticast() ? 4 : 0)
                    | (entry.isLoopback() ? 8 : 0) | (entry.isPointToPoint() ? 16 : 0);
            output.append(entry.getIndex()).append('\t').append(entry.getMTU()).append('\t')
                    .append(flags).append('\t').append(entry.getName());
            for (InterfaceAddress link : entry.getInterfaceAddresses()) {
                String host = link.getAddress().getHostAddress().split("%", 2)[0];
                output.append('\t').append(host).append('/').append(link.getNetworkPrefixLength());
            }
            output.append('\n');
        }
        return output.toString();
    }

    private static native int startNative(String directory, String authKey, String target, String secret);
    private static native void stopNative(int port);
    private static native void cancelNative();

    SocketFactory sockets() {
        return new SocketFactory() {
            @Override public Socket createSocket() {
                return new Socket(Proxy.NO_PROXY) {
                    @Override public void connect(SocketAddress ignored, int timeout) throws IOException {
                        try {
                            super.connect(loopback, timeout);
                            int originalTimeout = getSoTimeout();
                            setSoTimeout(10000);
                            getOutputStream().write(secretBytes);
                            if (getInputStream().read() != 1) {
                                throw new IOException("Hermes is unreachable over Tailscale. Check its address and tailnet access.");
                            }
                            setSoTimeout(originalTimeout);
                        } catch (IOException error) {
                            close();
                            throw error;
                        }
                    }
                };
            }

            private Socket connected() throws IOException {
                Socket socket = createSocket();
                socket.connect(loopback, 10000);
                return socket;
            }

            @Override public Socket createSocket(String host, int port) throws IOException { return connected(); }
            @Override public Socket createSocket(InetAddress host, int port) throws IOException { return connected(); }
            @Override public Socket createSocket(String host, int port, InetAddress local, int localPort)
                    throws IOException { return connected(); }
            @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort)
                    throws IOException { return connected(); }
        };
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        stopNative(port);
    }
}
