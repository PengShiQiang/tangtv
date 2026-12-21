package com.fongmi.android.tv.setting;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import com.fongmi.android.tv.service.ProxyVpnService;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.web.HomeWebController;
import com.github.catvod.bean.Proxy;
import com.github.catvod.crawler.SpiderDebug;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Routes WebView traffic through the app proxy.
 *
 * <p>WebView has its own network stack and ignores OkHttp's ProxySelector. AndroidX WebKit's
 * ProxyController can point WebView at an HTTP proxy. Plain HTTP proxies without credentials
 * are used directly; SOCKS and authenticated proxies go through a loopback HTTP proxy which
 * adds credentials and forwards CONNECT tunnels/plain HTTP through the configured upstream.
 *
 * <p>All WebView APIs are deferred until a WebView actually exists: touching WebViewFeature
 * or ProxyController from Application.onCreate can break WebView provider initialization on
 * some devices.
 */
public final class WebViewProxyBridge {

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int CONNECT_TIMEOUT_MS = 15000;

    private static volatile Upstream desired;
    private static volatile boolean desiredInitialized;
    private static boolean webViewReady;
    private static boolean overrideRequested;
    private static boolean overrideActive;
    private static String currentRule = "";
    private static String pendingKey = "";
    private static String appliedKey = "";
    private static BridgeServer server;

    private WebViewProxyBridge() {
    }

    public static void apply() {
        // Proxy feature removed: always make sure WebView is direct and any old loopback bridge is stopped.
        desired = null;
        desiredInitialized = true;
        runOnMain(WebViewProxyBridge::reconcile);
    }

    public static void onWebViewReady() {
        runOnMain(() -> {
            webViewReady = true;
            reconcile();
        });
    }

    private static void runOnMain(Runnable runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) runnable.run();
        else MAIN.post(runnable);
    }

    private static void reconcile() {
        if (!desiredInitialized) return;
        Upstream upstream = desired;
        if (upstream == null) {
            stopServer();
            pendingKey = "";
            if (overrideRequested || overrideActive) {
                overrideRequested = false;
                overrideActive = false;
                currentRule = "";
                appliedKey = "";
                clearOverride();
            }
            return;
        }
        if (!webViewReady) return;
        String key = upstream.key();
        boolean bridge = !upstream.direct();
        if (key.equals(appliedKey) && overrideActive && (!bridge || (server != null && server.isRunning()))) return;
        if (key.equals(pendingKey)) return;

        String rule;
        if (!bridge) {
            stopServer();
            rule = upstream.ruleHost() + ":" + upstream.port;
        } else {
            if (server == null || !server.isRunning()) {
                try {
                    BridgeServer created = new BridgeServer(upstream);
                    created.start();
                    server = created;
                } catch (Throwable e) {
                    SpiderDebug.log("proxy", "webview local proxy start failed error=%s", e.toString());
                    stopServer();
                    return;
                }
            } else {
                server.setUpstream(upstream);
            }
            rule = "127.0.0.1:" + server.port();
        }
        if (!supported()) {
            SpiderDebug.log("proxy", "webview proxy override unsupported; webview will use system proxy only");
            stopServer();
            return;
        }
        if (overrideActive && rule.equals(currentRule)) {
            // Same local/remote proxy endpoint, only upstream credentials/SOCKS target changed.
            appliedKey = key;
            pendingKey = "";
            try {
                ImgUtil.clearFailed();
            } catch (Throwable ignored) {
            }
            HomeWebController.requestReloadForNetworkChange();
            return;
        }
        pendingKey = key;
        applyOverride(rule, key);
    }

    private static boolean supported() {
        try {
            return WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE);
        } catch (Throwable e) {
            SpiderDebug.log("proxy", "webview proxy feature check failed error=%s", e.toString());
            return false;
        }
    }

    private static void applyOverride(String rule, String key) {
        overrideRequested = true;
        try {
            ProxyConfig config = new ProxyConfig.Builder()
                    .addProxyRule(rule)
                    .addBypassRule("localhost")
                    .addBypassRule("127.0.0.1")
                    .build();
            ProxyController.getInstance().setProxyOverride(config, command -> MAIN.post(command), () -> {
                pendingKey = "";
                appliedKey = key;
                currentRule = rule;
                overrideActive = true;
                overrideRequested = false;
                try {
                    ImgUtil.clearFailed();
                } catch (Throwable ignored) {
                }
                SpiderDebug.log("proxy", "webview proxy override applied rule=%s", rule);
                HomeWebController.requestReloadForNetworkChange();
            });
        } catch (Throwable e) {
            pendingKey = "";
            overrideRequested = false;
            SpiderDebug.log("proxy", "webview proxy override failed error=%s", e.toString());
        }
    }

    private static void clearOverride() {
        if (!supported()) return;
        try {
            ProxyController.getInstance().clearProxyOverride(command -> MAIN.post(command), () -> {
                try {
                    ImgUtil.clearFailed();
                } catch (Throwable ignored) {
                }
                SpiderDebug.log("proxy", "webview proxy override cleared");
                HomeWebController.requestReloadForNetworkChange();
            });
        } catch (Throwable e) {
            SpiderDebug.log("proxy", "webview proxy override clear failed error=%s", e.toString());
        }
    }

    private static void stopServer() {
        BridgeServer old = server;
        server = null;
        if (old != null) old.close();
    }

    private static Upstream pickUpstream(List<Proxy> rules) {
        if (rules == null || rules.isEmpty()) return null;
        Proxy chosen = null;
        for (Proxy item : rules) {
            if (item.getHosts().contains("*")) {
                chosen = item;
                break;
            }
        }
        if (chosen == null) {
            for (Proxy item : rules) {
                if (!item.getHosts().isEmpty()) {
                    chosen = item;
                    break;
                }
            }
        }
        if (chosen == null) return null;
        for (String value : chosen.getUrls()) {
            try {
                Uri uri = Uri.parse(value.trim());
                String scheme = uri.getScheme();
                String host = uri.getHost();
                int port = uri.getPort();
                if (TextUtils.isEmpty(scheme) || TextUtils.isEmpty(host) || port <= 0) continue;
                String lower = scheme.toLowerCase(Locale.ROOT);
                boolean socks = lower.startsWith("socks");
                boolean http = lower.startsWith("http");
                if (!socks && !http) continue;
                String userInfo = uri.getUserInfo();
                String basic = null;
                if (!TextUtils.isEmpty(userInfo)) {
                    basic = Base64.encodeToString(userInfo.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                }
                return new Upstream(socks, host, port, userInfo, basic);
            } catch (Throwable e) {
                SpiderDebug.log("proxy", "webview upstream parse failed error=%s", e.toString());
            }
        }
        return null;
    }

    private static final class Upstream {

        final boolean socks;
        final String host;
        final int port;
        final String userInfo;
        final String basicAuth;

        Upstream(boolean socks, String host, int port, String userInfo, String basicAuth) {
            this.socks = socks;
            this.host = host;
            this.port = port;
            this.userInfo = userInfo;
            this.basicAuth = basicAuth;
        }

        boolean direct() {
            return !socks && TextUtils.isEmpty(userInfo);
        }

        String ruleHost() {
            return host.indexOf(':') >= 0 ? "[" + host + "]" : host;
        }

        String key() {
            String auth = TextUtils.isEmpty(userInfo) ? "" : "#" + Integer.toHexString(userInfo.hashCode());
            return (socks ? "socks://" : "http://") + host + ":" + port + auth;
        }

        Socket openTunnel(String targetHost, int targetPort) throws IOException {
            if (socks) {
                java.net.Proxy proxy = new java.net.Proxy(java.net.Proxy.Type.SOCKS,
                        InetSocketAddress.createUnresolved(host, port));
                Socket socket = new Socket(proxy);
                try {
                    socket.connect(InetSocketAddress.createUnresolved(targetHost, targetPort), CONNECT_TIMEOUT_MS);
                    socket.setSoTimeout(0);
                    return socket;
                } catch (IOException e) {
                    closeQuietly(socket);
                    throw e;
                }
            }
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                socket.setSoTimeout(CONNECT_TIMEOUT_MS);
                OutputStream out = socket.getOutputStream();
                InputStream in = socket.getInputStream();
                StringBuilder request = new StringBuilder();
                String authority = targetHost.indexOf(':') >= 0 ? "[" + targetHost + "]" : targetHost;
                request.append("CONNECT ").append(authority).append(':').append(targetPort).append(" HTTP/1.1\r\n");
                request.append("Host: ").append(authority).append(':').append(targetPort).append("\r\n");
                request.append("Proxy-Connection: Keep-Alive\r\n");
                if (!TextUtils.isEmpty(basicAuth)) {
                    request.append("Proxy-Authorization: Basic ").append(basicAuth).append("\r\n");
                }
                request.append("\r\n");
                out.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                String status = readLine(in);
                if (!isSuccessfulConnect(status)) {
                    throw new IOException("upstream CONNECT failed: " + status);
                }
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    // drain CONNECT response headers
                }
                socket.setSoTimeout(0);
                return socket;
            } catch (IOException e) {
                closeQuietly(socket);
                throw e;
            }
        }
    }

    private static final class BridgeServer {

        private final ServerSocket serverSocket;
        private final ExecutorService workers;
        private final Thread acceptThread;
        private volatile Upstream upstream;
        private volatile boolean running = true;

        BridgeServer(Upstream upstream) throws IOException {
            this.upstream = upstream;
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            AtomicInteger index = new AtomicInteger();
            workers = Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "wv-proxy-" + index.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });
            acceptThread = new Thread(this::acceptLoop, "wv-proxy-accept");
            acceptThread.setDaemon(true);
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        boolean isRunning() {
            return running && !serverSocket.isClosed();
        }

        void setUpstream(Upstream value) {
            upstream = value;
        }

        void start() {
            acceptThread.start();
        }

        void close() {
            running = false;
            closeQuietly(serverSocket);
            workers.shutdownNow();
        }

        private void acceptLoop() {
            while (running) {
                try {
                    Socket client = serverSocket.accept();
                    client.setTcpNoDelay(true);
                    workers.execute(() -> handle(client));
                } catch (IOException e) {
                    if (running) SpiderDebug.log("proxy", "webview local proxy accept failed error=%s", e.toString());
                } catch (Throwable e) {
                    if (running) SpiderDebug.log("proxy", "webview local proxy worker reject error=%s", e.toString());
                }
            }
        }

        private void handle(Socket client) {
            Socket upstreamSocket = null;
            try {
                client.setSoTimeout(30000);
                InputStream clientIn = client.getInputStream();
                OutputStream clientOut = client.getOutputStream();
                String requestLine = readLine(clientIn);
                if (TextUtils.isEmpty(requestLine)) return;
                String[] parts = requestLine.split(" ");
                if (parts.length < 3) {
                    writeError(clientOut, "400 Bad Request");
                    return;
                }
                String method = parts[0];
                String target = parts[1];
                String version = parts[2];
                List<String> headers = new ArrayList<>();
                String line;
                while ((line = readLine(clientIn)) != null && !line.isEmpty()) {
                    headers.add(line);
                }
                Upstream current = upstream;
                if (current == null) {
                    writeError(clientOut, "502 Bad Gateway");
                    return;
                }
                if ("CONNECT".equalsIgnoreCase(method)) {
                    HostPort destination = HostPort.parse(target, 443);
                    if (destination == null) {
                        writeError(clientOut, "400 Bad Request");
                        return;
                    }
                    upstreamSocket = current.openTunnel(destination.host, destination.port);
                    clientOut.write("HTTP/1.1 200 Connection Established\r\nProxy-Agent: ChengyingTV\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    clientOut.flush();
                    relay(client, clientIn, clientOut, upstreamSocket);
                    return;
                }
                handlePlainHttp(client, clientIn, clientOut, current, method, target, version, headers);
            } catch (Throwable e) {
                SpiderDebug.log("proxy", "webview local proxy relay failed error=%s", e.toString());
            } finally {
                closeQuietly(upstreamSocket);
                closeQuietly(client);
            }
        }

        private void handlePlainHttp(Socket client, InputStream clientIn, OutputStream clientOut, Upstream current,
                                     String method, String target, String version, List<String> headers) throws IOException {
            String absolute = target;
            HostPort destination = null;
            if (absolute.startsWith("http://") || absolute.startsWith("https://")) {
                URI uri = URI.create(absolute);
                String host = uri.getHost();
                int port = uri.getPort() > 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
                if (!TextUtils.isEmpty(host)) destination = new HostPort(host, port);
            }
            String hostHeader = headerValue(headers, "Host");
            if (destination == null) {
                HostPort fromHeader = HostPort.parse(hostHeader, 80);
                if (fromHeader != null) destination = fromHeader;
            }
            if (destination == null) {
                writeError(clientOut, "400 Bad Request");
                return;
            }
            boolean absoluteTarget = target.startsWith("http://") || target.startsWith("https://");
            Socket upstreamSocket;
            String requestTarget;
            if (current.socks) {
                upstreamSocket = current.openTunnel(destination.host, destination.port);
                if (absoluteTarget) {
                    URI uri = URI.create(target);
                    String path = uri.getRawPath();
                    if (TextUtils.isEmpty(path)) path = "/";
                    if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
                    requestTarget = path;
                } else {
                    requestTarget = target;
                }
            } else if (absoluteTarget) {
                upstreamSocket = new Socket();
                upstreamSocket.connect(new InetSocketAddress(current.host, current.port), CONNECT_TIMEOUT_MS);
                requestTarget = target;
            } else {
                upstreamSocket = current.openTunnel(destination.host, destination.port);
                requestTarget = target;
            }
            try {
                OutputStream upOut = upstreamSocket.getOutputStream();
                InputStream upIn = upstreamSocket.getInputStream();
                StringBuilder head = new StringBuilder();
                head.append(method).append(' ').append(requestTarget).append(' ').append(version).append("\r\n");
                boolean hasHost = false;
                for (String raw : headers) {
                    String lower = raw.toLowerCase(Locale.ROOT);
                    if (lower.startsWith("proxy-connection:") || lower.startsWith("proxy-authorization:") || lower.startsWith("connection:")) continue;
                    if (lower.startsWith("host:")) hasHost = true;
                    head.append(raw).append("\r\n");
                }
                if (!hasHost) head.append("Host: ").append(destination.host).append(':').append(destination.port).append("\r\n");
                if (!current.socks && absoluteTarget && !TextUtils.isEmpty(current.basicAuth)) {
                    head.append("Proxy-Authorization: Basic ").append(current.basicAuth).append("\r\n");
                }
                head.append("Connection: close\r\n\r\n");
                upOut.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
                upOut.flush();
                copyRequestBody(headers, clientIn, upOut);
                upOut.flush();
                upstreamSocket.setSoTimeout(0);
                copyStream(upIn, clientOut);
                clientOut.flush();
            } finally {
                closeQuietly(upstreamSocket);
            }
        }

        private void relay(Socket client, InputStream clientIn, OutputStream clientOut, Socket upstreamSocket) {
            try {
                client.setSoTimeout(0);
                upstreamSocket.setSoTimeout(0);
                InputStream upIn = upstreamSocket.getInputStream();
                OutputStream upOut = upstreamSocket.getOutputStream();
                Thread responsePump = new Thread(() -> {
                    try {
                        copyStream(upIn, clientOut);
                        clientOut.flush();
                    } catch (Throwable ignored) {
                    } finally {
                        closeQuietly(client);
                        closeQuietly(upstreamSocket);
                    }
                }, "wv-proxy-down");
                responsePump.setDaemon(true);
                responsePump.start();
                try {
                    copyStream(clientIn, upOut);
                    upOut.flush();
                } catch (Throwable ignored) {
                } finally {
                    try {
                        upstreamSocket.shutdownOutput();
                    } catch (Throwable ignored) {
                    }
                    closeQuietly(upstreamSocket);
                }
                responsePump.join(1000);
            } catch (Throwable ignored) {
            }
        }

        private void writeError(OutputStream out, String status) {
            try {
                out.write(("HTTP/1.1 " + status + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isSuccessfulConnect(String status) {
        if (status == null) return false;
        String[] parts = status.trim().split("\\s+");
        return parts.length >= 2 && parts[0].toUpperCase(Locale.ROOT).startsWith("HTTP/") && parts[1].startsWith("2");
    }

    private static void copyRequestBody(List<String> headers, InputStream in, OutputStream out) throws IOException {
        long contentLength = -1;
        boolean chunked = false;
        for (String raw : headers) {
            int colon = raw.indexOf(':');
            if (colon < 0) continue;
            String name = raw.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = raw.substring(colon + 1).trim();
            if ("content-length".equals(name)) {
                try {
                    contentLength = Long.parseLong(value);
                } catch (Exception ignored) {
                }
            } else if ("transfer-encoding".equals(name) && value.toLowerCase(Locale.ROOT).contains("chunked")) {
                chunked = true;
            }
        }
        if (contentLength > 0) {
            byte[] buffer = new byte[16 * 1024];
            long remaining = contentLength;
            while (remaining > 0) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) break;
                out.write(buffer, 0, read);
                remaining -= read;
            }
        } else if (chunked) {
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) break;
                out.write((sizeLine + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                int semi = sizeLine.indexOf(';');
                String sizeText = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
                long size;
                try {
                    size = Long.parseLong(sizeText, 16);
                } catch (Exception e) {
                    break;
                }
                if (size <= 0) {
                    String trailer;
                    while ((trailer = readLine(in)) != null && !trailer.isEmpty()) {
                        out.write((trailer + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    }
                    out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    break;
                }
                copyFixed(in, out, size);
                String crlf = readLine(in);
                out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
                if (crlf == null) break;
            }
        }
    }

    private static void copyFixed(InputStream in, OutputStream out, long length) throws IOException {
        byte[] buffer = new byte[16 * 1024];
        long remaining = length;
        while (remaining > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) break;
            out.write(buffer, 0, read);
            remaining -= read;
        }
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            out.flush();
        }
    }

    private static String headerValue(List<String> headers, String name) {
        for (String raw : headers) {
            int colon = raw.indexOf(':');
            if (colon < 0) continue;
            if (raw.substring(0, colon).trim().equalsIgnoreCase(name)) return raw.substring(colon + 1).trim();
        }
        return "";
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder builder = new StringBuilder();
        while (true) {
            int value = in.read();
            if (value < 0) return builder.length() == 0 ? null : builder.toString();
            if (value == '\n') {
                int end = builder.length();
                if (end > 0 && builder.charAt(end - 1) == '\r') builder.setLength(end - 1);
                return builder.toString();
            }
            builder.append((char) value);
            if (builder.length() > 65536) throw new IOException("header line too long");
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Throwable ignored) {
        }
    }

    private static final class HostPort {

        final String host;
        final int port;

        HostPort(String host, int port) {
            this.host = host;
            this.port = port;
        }

        static HostPort parse(String value, int defaultPort) {
            if (TextUtils.isEmpty(value)) return null;
            String text = value.trim();
            String host;
            int port = defaultPort;
            if (text.startsWith("[")) {
                int end = text.indexOf(']');
                if (end < 0) return null;
                host = text.substring(1, end);
                if (end + 1 < text.length() && text.charAt(end + 1) == ':') {
                    try {
                        port = Integer.parseInt(text.substring(end + 2));
                    } catch (Exception e) {
                        return null;
                    }
                }
            } else {
                int colon = text.lastIndexOf(':');
                if (colon > 0 && text.indexOf(':') == colon) {
                    host = text.substring(0, colon);
                    try {
                        port = Integer.parseInt(text.substring(colon + 1));
                    } catch (Exception e) {
                        return null;
                    }
                } else {
                    host = text;
                }
            }
            if (TextUtils.isEmpty(host) || port <= 0 || port > 65535) return null;
            return new HostPort(host, port);
        }
    }
}