package com.fongmi.android.tv.service;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.util.Base64;
import android.widget.Toast;

import com.fongmi.android.tv.setting.ProxySetting;
import com.fongmi.android.tv.setting.Setting;
import com.github.catvod.bean.Proxy;
import com.github.catvod.crawler.SpiderDebug;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Full-app traffic proxy built on Android VpnService.
 *
 * <p>Establishes a local TUN interface that only captures this application's traffic, then
 * relays IPv4 TCP flows through the configured HTTP CONNECT / SOCKS5 upstream proxy. DNS
 * queries are answered with fake IPs (198.18.0.0/16) so domain names are resolved by the
 * upstream proxy itself, keeping all name resolution and connections off the direct path.
 */
public class ProxyVpnService extends android.net.VpnService {

    public static final String ACTION_START = "com.fongmi.android.tv.action.PROXY_VPN_START";
    public static final String ACTION_STOP = "com.fongmi.android.tv.action.PROXY_VPN_STOP";

    private static final String CHANNEL_ID = "chengying_proxy_vpn";
    private static final int NOTIFICATION_ID = 0x7072;
    private static final String DNS_ADDRESS = "10.8.0.1";
    private static final int DNS_IP = 0x0A080001;
    private static final String TUN_ADDRESS = "10.8.0.2";
    private static final int TUN_IP = 0x0A080002;
    private static final int FAKE_IP_BASE = 0xC6120000; // 198.18.0.0
    private static final int FAKE_IP_MASK = 0xFFFF0000;
    private static final int MSS = 1400;
    private static final int MAX_INFLIGHT = 262144;
    private static final long IDLE_TIMEOUT_MS = 180000L;

    private static volatile boolean active;
    private static volatile boolean promptedThisProcess;

    private final ConcurrentHashMap<Long, TcpConn> connections = new ConcurrentHashMap<>();
    private final Object tunWriteLock = new Object();
    private final Object engineLock = new Object();
    private final Object fakeLock = new Object();
    private final HashMap<String, Integer> hostToFake = new HashMap<>();
    private final HashMap<Integer, String> fakeToHost = new HashMap<>();
    private final Random random = new Random();
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile int startToken;

    private volatile boolean engineRunning;
    private ParcelFileDescriptor tunFd;
    private FileInputStream tunIn;
    private FileOutputStream tunOut;
    private Thread tunThread;
    private Thread housekeepingThread;
    private Upstream upstream;
    private int nextFake = 1;
    private int nextIpId = 1;
    private boolean loggedPacketError;

    public static boolean isRunning() {
        return active;
    }

    public static boolean hasConsent(Context context) {
        try {
            return android.net.VpnService.prepare(context) == null;
        } catch (Throwable e) {
            return false;
        }
    }

    /** Called from UI after the user enables proxy, asking for VPN consent if needed. */
    public static void requestStart(Activity activity) {
        try {
            Intent consent = android.net.VpnService.prepare(activity);
            if (consent == null) {
                startService(activity);
            } else {
                activity.startActivity(new Intent(activity, VpnConsentActivity.class));
            }
        } catch (Throwable e) {
            SpiderDebug.log("vpn", "requestStart failed error=%s", e.toString());
        }
    }

    /** Called from activity resume: restarts VPN when proxy is enabled and consent exists. */
    public static void startIfEnabled(Activity activity) {
        try {
            if (!Setting.isShellProxy() || active) return;
            if (hasConsent(activity)) {
                startService(activity);
            } else if (!promptedThisProcess) {
                promptedThisProcess = true;
                activity.startActivity(new Intent(activity, VpnConsentActivity.class));
            }
        } catch (Throwable e) {
            SpiderDebug.log("vpn", "auto start failed error=%s", e.toString());
        }
    }

    public static void startService(Context context) {
        try {
            Intent intent = new Intent(context, ProxyVpnService.class).setAction(ACTION_START);
            context.getApplicationContext().startService(intent);
        } catch (Throwable e) {
            SpiderDebug.log("vpn", "start service failed error=%s", e.toString());
            appendLog(context, "startService failed: " + e);
            toast(context, "代理服务启动失败: " + e);
        }
    }

    static void appendLog(Context context, String message) {
        try {
            File dir = new File(context.getExternalFilesDir(null), "logs");
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, "vpn-proxy.log");
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new java.util.Date()) + " " + message + "\n";
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    static void toast(Context context, String message) {
        try {
            android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
            handler.post(() -> Toast.makeText(context.getApplicationContext(), message, Toast.LENGTH_LONG).show());
        } catch (Throwable ignored) {
        }
    }

    private void log(String message) {
        SpiderDebug.log("vpn", "%s", message);
        appendLog(this, message);
    }

    private void failStart(int token, String reason) {
        log("start failed: " + reason);
        synchronized (engineLock) {
            if (token == startToken) stopEngineLocked(true);
        }
        mainHandler.post(() -> {
            if (token != startToken) return;
            Toast.makeText(getApplicationContext(), "代理VPN启动失败: " + reason, Toast.LENGTH_LONG).show();
            stopForeground(true);
            stopSelf();
        });
    }

    private void applyPostStart() {
        try {
            ProxySetting.apply();
            com.fongmi.android.tv.utils.ImgUtil.clearFailed();
            com.fongmi.android.tv.web.HomeWebController.requestReloadForNetworkChange();
        } catch (Throwable e) {
            log("post start apply failed error=" + e);
        }
    }

    public static void stop(Context context) {
        try {
            if (active) {
                Intent intent = new Intent(context, ProxyVpnService.class).setAction(ACTION_STOP);
                context.getApplicationContext().startService(intent);
            } else {
                context.getApplicationContext().stopService(new Intent(context, ProxyVpnService.class));
            }
        } catch (Throwable e) {
            try {
                context.getApplicationContext().stopService(new Intent(context, ProxyVpnService.class));
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            startToken++;
            synchronized (engineLock) {
                stopEngineLocked(true);
            }
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        final int token = ++startToken;
        Thread worker = new Thread(() -> startEngineAsync(token, action), "vpn-start");
        worker.setDaemon(true);
        worker.start();
        return START_NOT_STICKY;
    }

    private void startEngineAsync(int token, String action) {
        log("onStartCommand action=" + action + " enabled=" + Setting.isShellProxy());
        if (token != startToken) return;
        if (!Setting.isShellProxy()) {
            failStart(token, "应用内代理开关未开启");
            return;
        }
        Upstream parsed = parseUpstream();
        if (parsed == null) {
            failStart(token, "代理地址无效");
            return;
        }
        log("resolving proxy host=" + parsed.host);
        if (!parsed.resolveProxyHost()) {
            failStart(token, "无法解析代理服务器 " + parsed.host);
            return;
        }
        if (token != startToken) return;
        log("upstream mode=" + (parsed.socks ? "socks5" : "http") + " host=" + parsed.host + " port=" + parsed.port + " resolved=" + ipToString(parsed.resolvedIp));

        boolean alreadyRunning = false;
        String establishError = null;
        synchronized (engineLock) {
            if (token != startToken) return;
            if (active && engineRunning && upstream != null && upstream.signature().equals(parsed.signature())) {
                upstream = parsed;
                alreadyRunning = true;
            } else {
                stopEngineLocked(false);
                upstream = parsed;
                establishError = establishTunnel();
                if (establishError == null) {
                    active = true;
                    engineRunning = true;
                    startThreads();
                }
            }
        }
        if (alreadyRunning) {
            log("already running");
            mainHandler.post(() -> {
                if (token != startToken) return;
                startForegroundInternal();
                applyPostStart();
            });
            return;
        }
        if (establishError != null) {
            failStart(token, "建立VPN失败 " + establishError);
            return;
        }
        log("tun started mode=" + (parsed.socks ? "socks5" : "http") + " proxy=" + parsed.host + ":" + parsed.port);
        mainHandler.post(() -> {
            if (token != startToken || !engineRunning) return;
            startForegroundInternal();
            Toast.makeText(getApplicationContext(), "橙影TV代理已连接", Toast.LENGTH_SHORT).show();
            applyPostStart();
        });
    }

    @Override
    public void onRevoke() {
        log("revoked by system");
        startToken++;
        synchronized (engineLock) {
            stopEngineLocked(true);
        }
        stopForeground(true);
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        startToken++;
        synchronized (engineLock) {
            stopEngineLocked(false);
        }
        super.onDestroy();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) return;
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "橙影TV代理", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        } catch (Throwable ignored) {
        }
    }

    private void startForegroundInternal() {
        try {
            Intent stop = new Intent(this, ProxyVpnService.class).setAction(ACTION_STOP);
            PendingIntent pending = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            builder.setSmallIcon(getApplicationInfo().icon)
                    .setContentTitle("橙影TV代理运行中")
                    .setContentText("应用流量已接管")
                    .setOngoing(true)
                    .addAction(0, "停止代理", pending);
            startForeground(NOTIFICATION_ID, builder.build());
        } catch (Throwable e) {
            SpiderDebug.log("vpn", "startForeground failed error=%s", e.toString());
            appendLog(this, "startForeground failed: " + e);
        }
    }

    private String establishTunnel() {
        try {
            Builder builder = new Builder();
            builder.setSession("橙影TV代理");
            builder.setMtu(1500);
            builder.addAddress(TUN_ADDRESS, 32);
            builder.addRoute("0.0.0.0", 0);
            builder.addDnsServer(DNS_ADDRESS);
            builder.addAllowedApplication(com.fongmi.android.tv.App.realPackageName());
            builder.setBlocking(true);
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    builder.setMetered(false);
                } catch (Throwable ignored) {
                }
            }
            ParcelFileDescriptor fd = builder.establish();
            if (fd == null) return "establish返回null";
            tunFd = fd;
            tunIn = new FileInputStream(fd.getFileDescriptor());
            tunOut = new FileOutputStream(fd.getFileDescriptor());
            return null;
        } catch (Throwable e) {
            log("establish exception: " + e);
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private void startThreads() {
        tunThread = new Thread(this::tunReadLoop, "vpn-tun-read");
        tunThread.setDaemon(true);
        tunThread.start();
        housekeepingThread = new Thread(this::housekeepingLoop, "vpn-housekeeping");
        housekeepingThread.setDaemon(true);
        housekeepingThread.start();
    }

    private void stopEngine(boolean reapplyProxy) {
        synchronized (engineLock) {
            stopEngineLocked(reapplyProxy);
        }
    }

    private void stopEngineLocked(boolean reapplyProxy) {
        engineRunning = false;
        active = false;
        ParcelFileDescriptor fd = tunFd;
        tunFd = null;
        if (fd != null) {
            try {
                fd.close();
            } catch (Throwable ignored) {
            }
        }
        tunIn = null;
        tunOut = null;
        for (TcpConn conn : new ArrayList<>(connections.values())) {
            conn.closeInternal(false);
        }
        connections.clear();
        synchronized (fakeLock) {
            hostToFake.clear();
            fakeToHost.clear();
        }
        if (reapplyProxy) {
            try {
                ProxySetting.apply();
            } catch (Throwable e) {
                SpiderDebug.log("vpn", "reapply proxy failed error=%s", e.toString());
            }
        }
    }

    private Upstream parseUpstream() {
        try {
            List<Proxy> rules = ProxySetting.getRules();
            if (rules == null || rules.isEmpty()) return null;
            Proxy chosen = null;
            for (Proxy item : rules) {
                if (item.getHosts().contains("*")) {
                    chosen = item;
                    break;
                }
            }
            if (chosen == null) chosen = rules.get(0);
            for (String value : chosen.getUrls()) {
                Uri uri = Uri.parse(value == null ? "" : value.trim());
                String scheme = uri.getScheme();
                String host = uri.getHost();
                int port = uri.getPort();
                if (TextUtils.isEmpty(scheme) || TextUtils.isEmpty(host) || port <= 0) continue;
                String lower = scheme.toLowerCase(Locale.ROOT);
                boolean socks = lower.startsWith("socks");
                if (!socks && !lower.startsWith("http")) continue;
                String userInfo = uri.getUserInfo();
                String user = "";
                String pass = "";
                if (!TextUtils.isEmpty(userInfo)) {
                    int colon = userInfo.indexOf(':');
                    if (colon >= 0) {
                        user = userInfo.substring(0, colon);
                        pass = userInfo.substring(colon + 1);
                    } else {
                        user = userInfo;
                    }
                }
                String basic = TextUtils.isEmpty(userInfo) ? null
                        : Base64.encodeToString(userInfo.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                return new Upstream(socks, host, port, user, pass, basic, userInfo != null && !userInfo.isEmpty());
            }
        } catch (Throwable e) {
            SpiderDebug.log("vpn", "parse upstream failed error=%s", e.toString());
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // TUN packet I/O
    // ---------------------------------------------------------------------

    private void tunReadLoop() {
        byte[] buffer = new byte[32767];
        while (engineRunning) {
            try {
                FileInputStream in = tunIn;
                if (in == null) break;
                int length = in.read(buffer);
                if (length <= 0) continue;
                try {
                    handleIpPacket(buffer, length);
                } catch (Throwable e) {
                    if (!loggedPacketError) {
                        loggedPacketError = true;
                        SpiderDebug.log("vpn", "packet error=%s", e.toString());
                    }
                }
            } catch (Throwable e) {
                if (engineRunning) {
                    // fd closed or interrupted during shutdown; loop will exit next check
                    if (e instanceof IOException) break;
                }
            }
        }
    }

    private void handleIpPacket(byte[] p, int length) {
        if (length < 20) return;
        int version = (p[0] & 0xFF) >> 4;
        if (version != 4) return;
        int ihl = (p[0] & 0x0F) * 4;
        if (ihl < 20 || length < ihl + 8) return;
        int total = u16(p, 2);
        if (total > 0 && total <= length) length = total;
        int protocol = p[9] & 0xFF;
        int srcIp = s32(p, 12);
        int dstIp = s32(p, 16);
        if (protocol == 6) {
            handleTcpPacket(p, ihl, length, srcIp, dstIp);
        } else if (protocol == 17) {
            handleUdpPacket(p, ihl, length, srcIp, dstIp);
        }
    }

    private void handleUdpPacket(byte[] p, int ihl, int total, int srcIp, int dstIp) {
        int srcPort = u16(p, ihl);
        int dstPort = u16(p, ihl + 2);
        if (dstPort != 53) {
            sendIcmpUnreachable(p, ihl, total, srcIp, dstIp);
            return;
        }
        int udpLen = u16(p, ihl + 4);
        if (udpLen < 8) return;
        int payloadOff = ihl + 8;
        int payloadLen = Math.min(udpLen - 8, total - payloadOff);
        if (payloadLen <= 0) return;
        byte[] query = Arrays.copyOfRange(p, payloadOff, payloadOff + payloadLen);
        byte[] response = buildDnsResponse(query);
        if (response == null) return;
        writeUdpPacket(dstIp, 53, srcIp, srcPort, response);
    }

    private byte[] buildDnsResponse(byte[] query) {
        if (query.length < 12) return null;
        int qdCount = u16(query, 4);
        if (qdCount < 1) return null;
        int pos = 12;
        StringBuilder name = new StringBuilder();
        while (pos < query.length) {
            int len = query[pos] & 0xFF;
            pos++;
            if (len == 0) break;
            if ((len & 0xC0) != 0) return null;
            if (pos + len > query.length) return null;
            if (name.length() > 0) name.append('.');
            name.append(new String(query, pos, len, StandardCharsets.ISO_8859_1));
            pos += len;
        }
        if (pos + 4 > query.length) return null;
        int qtype = u16(query, pos);
        int questionEnd = pos + 4;
        byte[] question = Arrays.copyOfRange(query, 12, questionEnd);
        String host = name.toString().toLowerCase(Locale.ROOT);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);

        boolean isA = qtype == 1;
        int answerCount = 0;
        byte[] answer = null;
        if (isA && !host.isEmpty()) {
            int fakeIp = fakeIpFor(host);
            answer = new byte[16];
            answer[0] = (byte) 0xC0;
            answer[1] = 0x0C;
            answer[2] = 0;
            answer[3] = 1;
            answer[4] = 0;
            answer[5] = 1;
            answer[6] = 0;
            answer[7] = 0;
            answer[8] = 0;
            answer[9] = 60;
            answer[10] = 0;
            answer[11] = 4;
            answer[12] = (byte) ((fakeIp >>> 24) & 0xFF);
            answer[13] = (byte) ((fakeIp >>> 16) & 0xFF);
            answer[14] = (byte) ((fakeIp >>> 8) & 0xFF);
            answer[15] = (byte) (fakeIp & 0xFF);
            answerCount = 1;
        }
        byte[] response = new byte[12 + question.length + (answer == null ? 0 : answer.length)];
        response[0] = query[0];
        response[1] = query[1];
        response[2] = (byte) 0x81;
        response[3] = (byte) 0x80;
        response[4] = 0;
        response[5] = 1;
        response[6] = 0;
        response[7] = (byte) answerCount;
        response[8] = 0;
        response[9] = 0;
        response[10] = 0;
        response[11] = 0;
        System.arraycopy(question, 0, response, 12, question.length);
        if (answer != null) System.arraycopy(answer, 0, response, 12 + question.length, answer.length);
        return response;
    }

    private int fakeIpFor(String host) {
        synchronized (fakeLock) {
            Integer existing = hostToFake.get(host);
            if (existing != null) return existing;
            int n = nextFake++;
            if (nextFake > 65533) nextFake = 1;
            int ip = FAKE_IP_BASE | n;
            hostToFake.put(host, ip);
            fakeToHost.put(ip, host);
            return ip;
        }
    }

    private String hostForFakeIp(int ip) {
        if ((ip & FAKE_IP_MASK) != FAKE_IP_BASE) return null;
        synchronized (fakeLock) {
            return fakeToHost.get(ip);
        }
    }

    private void sendIcmpUnreachable(byte[] original, int ihl, int total, int srcIp, int dstIp) {
        int embedded = Math.min(total, ihl + 8);
        if (embedded < ihl + 8) return;
        int icmpLen = 8 + embedded;
        byte[] packet = new byte[20 + icmpLen];
        packet[0] = 0x45;
        packet[1] = 0;
        putU16(packet, 2, packet.length);
        putU16(packet, 4, nextIpId());
        putU16(packet, 6, 0x4000);
        packet[8] = 64;
        packet[9] = 1;
        putS32(packet, 12, dstIp);
        putS32(packet, 16, srcIp);
        putU16(packet, 10, checksum(packet, 0, 20, 0));
        int icmp = 20;
        packet[icmp] = 3;
        packet[icmp + 1] = 3;
        putU16(packet, icmp + 2, 0);
        putS32(packet, icmp + 4, 0);
        System.arraycopy(original, 0, packet, icmp + 8, embedded);
        putU16(packet, icmp + 2, checksum(packet, icmp, icmpLen, 0));
        writeTun(packet);
    }

    private void writeUdpPacket(int srcIp, int srcPort, int dstIp, int dstPort, byte[] payload) {
        byte[] packet = new byte[20 + 8 + payload.length];
        packet[0] = 0x45;
        packet[1] = 0;
        putU16(packet, 2, packet.length);
        putU16(packet, 4, nextIpId());
        putU16(packet, 6, 0x4000);
        packet[8] = 64;
        packet[9] = 17;
        putS32(packet, 12, srcIp);
        putS32(packet, 16, dstIp);
        int ipSum = checksum(packet, 0, 20, 0);
        putU16(packet, 10, ipSum);
        putU16(packet, 20, srcPort);
        putU16(packet, 22, dstPort);
        putU16(packet, 24, 8 + payload.length);
        putU16(packet, 26, 0); // UDP checksum optional for IPv4
        System.arraycopy(payload, 0, packet, 28, payload.length);
        writeTun(packet);
    }

    // ---------------------------------------------------------------------
    // TCP proxy engine
    // ---------------------------------------------------------------------

    private void handleTcpPacket(byte[] p, int ihl, int total, int srcIp, int dstIp) {
        int srcPort = u16(p, ihl);
        int dstPort = u16(p, ihl + 2);
        int seq = s32(p, ihl + 4);
        int ack = s32(p, ihl + 8);
        int dataOffset = ((p[ihl + 12] & 0xF0) >> 4) * 4;
        if (dataOffset < 20) return;
        int flags = p[ihl + 13] & 0x3F;
        int window = u16(p, ihl + 14);
        int payloadOff = ihl + dataOffset;
        int payloadLen = Math.max(0, total - payloadOff);
        if (payloadOff + payloadLen > p.length) payloadLen = Math.max(0, p.length - payloadOff);
        long key = tcpKey(srcPort, dstPort, dstIp);
        TcpConn conn = connections.get(key);
        boolean syn = (flags & 0x02) != 0;
        boolean ackFlag = (flags & 0x10) != 0;
        boolean rst = (flags & 0x04) != 0;
        boolean fin = (flags & 0x01) != 0;
        if (syn && !ackFlag) {
            if (conn == null) {
                TcpConn created = new TcpConn(key, srcIp, srcPort, dstIp, dstPort, seq, window);
                TcpConn previous = connections.putIfAbsent(key, created);
                if (previous == null) {
                    created.sendSynAck();
                    return;
                }
                conn = previous;
            }
            if (conn.state == TcpConn.SYN_RECV) conn.sendSynAck();
            return;
        }
        if (conn == null) {
            if (!rst) sendRst(srcIp, srcPort, dstIp, dstPort, ackFlag ? ack : 0, seq + payloadLen + (syn ? 1 : 0) + (fin ? 1 : 0), ackFlag);
            return;
        }
        if (rst) {
            conn.closeFromClient();
            connections.remove(key, conn);
            return;
        }
        conn.onSegment(seq, ack, window, flags, ackFlag, fin, syn, p, payloadOff, payloadLen);
    }

    private long tcpKey(int srcPort, int dstPort, int dstIp) {
        return (((long) dstIp & 0xFFFFFFFFL) << 32) | (((long) srcPort & 0xFFFFL) << 16) | (dstPort & 0xFFFFL);
    }

    private void sendRst(int srcIp, int srcPort, int dstIp, int dstPort, int seq, int ack, boolean withAck) {
        writeTcpPacket(dstIp, dstPort, srcIp, srcPort, seq, withAck ? ack : 0, 0x14, 0, null, false);
    }

    private void writeTcpPacket(int outSrcIp, int outSrcPort, int outDstIp, int outDstPort,
                                int seq, int ack, int flags, int window, byte[] payload, boolean mssOption) {
        int payloadLen = payload == null ? 0 : payload.length;
        int tcpHeaderLen = 20 + (mssOption ? 4 : 0);
        int tcpLen = tcpHeaderLen + payloadLen;
        byte[] packet = new byte[20 + tcpLen];
        packet[0] = 0x45;
        packet[1] = 0;
        putU16(packet, 2, packet.length);
        putU16(packet, 4, nextIpId());
        putU16(packet, 6, 0x4000);
        packet[8] = 64;
        packet[9] = 6;
        putS32(packet, 12, outSrcIp);
        putS32(packet, 16, outDstIp);
        putU16(packet, 10, checksum(packet, 0, 20, 0));

        int t = 20;
        putU16(packet, t, outSrcPort);
        putU16(packet, t + 2, outDstPort);
        putS32(packet, t + 4, seq);
        putS32(packet, t + 8, ack);
        packet[t + 12] = (byte) (((tcpHeaderLen / 4) << 4) & 0xF0);
        packet[t + 13] = (byte) (flags & 0x3F);
        putU16(packet, t + 14, window & 0xFFFF);
        putU16(packet, t + 16, 0);
        putU16(packet, t + 18, 0);
        if (mssOption) {
            packet[t + 20] = 0x02;
            packet[t + 21] = 0x04;
            putU16(packet, t + 22, MSS);
        }
        if (payloadLen > 0) System.arraycopy(payload, 0, packet, 20 + tcpHeaderLen, payloadLen);

        int sum = 0;
        sum += (outSrcIp >>> 16) & 0xFFFF;
        sum += outSrcIp & 0xFFFF;
        sum += (outDstIp >>> 16) & 0xFFFF;
        sum += outDstIp & 0xFFFF;
        sum += 6;
        sum += tcpLen;
        int tcpSum = checksum(packet, 20, tcpLen, sum);
        putU16(packet, 20 + 16, tcpSum);
        writeTun(packet);
    }

    private void writeTun(byte[] packet) {
        FileOutputStream out = tunOut;
        if (out == null || !engineRunning) return;
        synchronized (tunWriteLock) {
            try {
                out.write(packet);
            } catch (Throwable e) {
                if (engineRunning) SpiderDebug.log("vpn", "tun write failed error=%s", e.toString());
            }
        }
    }

    private void housekeepingLoop() {
        while (engineRunning) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                break;
            }
            long now = System.currentTimeMillis();
            for (TcpConn conn : new ArrayList<>(connections.values())) {
                try {
                    conn.housekeeping(now);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void removeConnection(TcpConn conn) {
        connections.remove(conn.key, conn);
    }

    private final class TcpConn {

        static final int SYN_RECV = 0;
        static final int ESTABLISHED = 1;
        static final int CLOSED = 2;
        private static final int FLAG_FIN = 0x01;
        private static final int FLAG_SYN = 0x02;
        private static final int FLAG_ACK = 0x10;
        private static final int FLAG_PSH = 0x08;

        final long key;
        final int clientIp;
        final int clientPort;
        final int serverIp;
        final int serverPort;
        final Object lock = new Object();
        final ArrayDeque<Segment> unacked = new ArrayDeque<>();
        final ArrayDeque<byte[]> toUpstream = new ArrayDeque<>();

        int state = SYN_RECV;
        int sndUna;
        int sndNxt;
        int rcvNxt;
        int clientWindow;
        int mss = MSS;
        boolean closed;
        boolean connecting;
        boolean upstreamStarted;
        boolean clientFin;
        boolean upstreamFin;
        int retransmitCount;
        long lastActivity;
        Socket upstreamSocket;
        InputStream upstreamIn;
        OutputStream upstreamOut;

        TcpConn(long key, int clientIp, int clientPort, int serverIp, int serverPort, int clientSeq, int clientWindow) {
            this.key = key;
            this.clientIp = clientIp;
            this.clientPort = clientPort;
            this.serverIp = serverIp;
            this.serverPort = serverPort;
            this.rcvNxt = clientSeq + 1;
            this.sndUna = random.nextInt();
            this.sndNxt = sndUna;
            this.clientWindow = Math.max(0, clientWindow & 0xFFFF);
            this.lastActivity = System.currentTimeMillis();
        }

        void sendSynAck() {
            synchronized (lock) {
                if (closed) return;
                writeTcpPacket(serverIp, serverPort, clientIp, clientPort, sndUna, rcvNxt, FLAG_SYN | FLAG_ACK, 65535, null, true);
                sndNxt = sndUna + 1;
            }
        }

        void onSegment(int seq, int ack, int window, int flags, boolean ackFlag, boolean fin, boolean syn,
                       byte[] packet, int payloadOff, int payloadLen) {
            boolean notifyWriter = false;
            synchronized (lock) {
                if (closed) return;
                lastActivity = System.currentTimeMillis();
                if (ackFlag) {
                    clientWindow = window & 0xFFFF;
                    if (state == SYN_RECV) {
                        if ((ack - sndNxt) == 0) {
                            sndUna = ack;
                            state = ESTABLISHED;
                            startUpstream();
                        }
                    } else {
                        processAck(ack);
                        notifyWriter = true;
                    }
                }
                if (state == ESTABLISHED && payloadLen > 0) {
                    if (seq == rcvNxt) {
                        byte[] payload = Arrays.copyOfRange(packet, payloadOff, payloadOff + payloadLen);
                        rcvNxt += payloadLen;
                        sendAck();
                        enqueueUpstream(payload);
                    } else {
                        sendAck();
                    }
                }
                if (fin && (state == ESTABLISHED || state == SYN_RECV)) {
                    int finSeq = seq + payloadLen;
                    if (finSeq == rcvNxt) {
                        rcvNxt += 1;
                        clientFin = true;
                        sendAck();
                        notifyWriter = true;
                    }
                }
                if (notifyWriter) lock.notifyAll();
                maybeClose();
            }
        }

        private void processAck(int ack) {
            if ((ack - sndUna) <= 0) return;
            if ((ack - sndNxt) > 0) return;
            sndUna = ack;
            while (!unacked.isEmpty()) {
                Segment first = unacked.peekFirst();
                int end = first.seq + (first.data == null ? 0 : first.data.length) + (first.fin ? 1 : 0);
                if ((ack - end) >= 0) {
                    unacked.pollFirst();
                    continue;
                }
                if ((ack - first.seq) > 0) {
                    if (first.fin) {
                        unacked.pollFirst();
                        break;
                    }
                    int consumed = ack - first.seq;
                    if (consumed > 0 && consumed < first.data.length) {
                        first.data = Arrays.copyOfRange(first.data, consumed, first.data.length);
                        first.seq += consumed;
                        first.sentAt = System.currentTimeMillis();
                    } else {
                        unacked.pollFirst();
                    }
                }
                break;
            }
        }

        private void sendAck() {
            writeTcpPacket(serverIp, serverPort, clientIp, clientPort, sndNxt, rcvNxt, FLAG_ACK, 65535, null, false);
        }

        private void enqueueUpstream(byte[] payload) {
            long queued = 0;
            for (byte[] item : toUpstream) queued += item.length;
            queued += payload.length;
            if (queued > 4 * 1024 * 1024) {
                closeInternal(true);
                return;
            }
            toUpstream.addLast(payload);
            lock.notifyAll();
        }

        private void startUpstream() {
            if (connecting || upstreamStarted || closed) return;
            connecting = true;
            Thread thread = new Thread(this::connectAndPump, "vpn-conn-" + clientPort);
            thread.setDaemon(true);
            thread.start();
        }

        private void connectAndPump() {
            Socket socket = null;
            try {
                String domain = hostForFakeIp(serverIp);
                String targetHost = domain != null ? domain : ipToString(serverIp);
                socket = openUpstreamSocket(targetHost, serverIp, serverPort, domain != null);
                synchronized (lock) {
                    if (closed) {
                        closeQuietly(socket);
                        return;
                    }
                    upstreamSocket = socket;
                    upstreamOut = socket.getOutputStream();
                    upstreamIn = socket.getInputStream();
                    upstreamStarted = true;
                }
                final Socket readerSocket = socket;
                final InputStream readerInput = socket.getInputStream();
                Thread reader = new Thread(() -> upstreamReadLoop(readerSocket, readerInput), "vpn-read-" + clientPort);
                reader.setDaemon(true);
                reader.start();

                while (true) {
                    byte[] chunk = null;
                    boolean finishUpstream = false;
                    synchronized (lock) {
                        while (!closed && engineRunning && toUpstream.isEmpty() && !clientFin) {
                            lock.wait(500);
                        }
                        if (closed || !engineRunning) break;
                        if (!toUpstream.isEmpty()) {
                            chunk = toUpstream.pollFirst();
                        } else if (clientFin) {
                            finishUpstream = true;
                        }
                    }
                    if (finishUpstream) break;
                    if (chunk != null) {
                        upstreamOut.write(chunk);
                        upstreamOut.flush();
                    }
                }
                if (clientFin && !closed) {
                    try {
                        socket.shutdownOutput();
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable e) {
                synchronized (lock) {
                    if (!closed) {
                        SpiderDebug.log("vpn", "upstream connect failed host=%s port=%s error=%s", ipToString(serverIp), serverPort, e.toString());
                        sendRstToClient();
                        closeInternal(false);
                    }
                }
            }
        }

        private void upstreamReadLoop(Socket socket, InputStream input) {
            byte[] buffer = new byte[16384];
            try {
                while (engineRunning && !closed) {
                    int read = input.read(buffer);
                    if (read < 0) break;
                    if (read == 0) continue;
                    sendUpstreamData(Arrays.copyOf(buffer, read));
                }
            } catch (Throwable ignored) {
            }
            if (engineRunning && !closed) sendUpstreamFin();
        }

        private void sendUpstreamData(byte[] data) {
            int offset = 0;
            while (offset < data.length && engineRunning && !closed) {
                synchronized (lock) {
                    while (!closed && engineRunning) {
                        int inflight = sndNxt - sndUna;
                        int availWindow = Math.min(clientWindow, MAX_INFLIGHT) - inflight;
                        if (state == ESTABLISHED && availWindow > 0) {
                            int len = Math.min(data.length - offset, Math.min(mss, availWindow));
                            byte[] payload = Arrays.copyOfRange(data, offset, offset + len);
                            int seq = sndNxt;
                            writeTcpPacket(serverIp, serverPort, clientIp, clientPort, seq, rcvNxt, FLAG_ACK | FLAG_PSH, 65535, payload, false);
                            sndNxt += len;
                            Segment segment = new Segment();
                            segment.seq = seq;
                            segment.data = payload;
                            segment.sentAt = System.currentTimeMillis();
                            unacked.addLast(segment);
                            offset += len;
                            lastActivity = System.currentTimeMillis();
                            break;
                        }
                        try {
                            lock.wait(200);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (closed || !engineRunning) return;
                }
            }
        }

        private void sendUpstreamFin() {
            synchronized (lock) {
                if (closed || upstreamFin) return;
                upstreamFin = true;
                int seq = sndNxt;
                writeTcpPacket(serverIp, serverPort, clientIp, clientPort, seq, rcvNxt, FLAG_ACK | FLAG_FIN, 65535, null, false);
                sndNxt += 1;
                Segment segment = new Segment();
                segment.seq = seq;
                segment.data = null;
                segment.fin = true;
                segment.sentAt = System.currentTimeMillis();
                unacked.addLast(segment);
                maybeClose();
            }
        }

        private void maybeClose() {
            if (clientFin && upstreamFin && sndUna == sndNxt) {
                closeInternal(false);
            }
        }

        void housekeeping(long now) {
            boolean close = false;
            synchronized (lock) {
                if (closed) {
                    close = true;
                } else {
                    if (now - lastActivity > IDLE_TIMEOUT_MS) {
                        close = true;
                    } else {
                        for (Segment segment : new ArrayList<>(unacked)) {
                            if (now - segment.sentAt > 1200) {
                                if (++segment.retries > 7) {
                                    close = true;
                                    break;
                                }
                                int flags = FLAG_ACK | (segment.fin ? FLAG_FIN : FLAG_PSH);
                                writeTcpPacket(serverIp, serverPort, clientIp, clientPort, segment.seq, rcvNxt, flags, 65535, segment.data, false);
                                segment.sentAt = now;
                            }
                        }
                    }
                }
            }
            if (close) closeInternal(true);
        }

        private void sendRstToClient() {
            writeTcpPacket(serverIp, serverPort, clientIp, clientPort, sndNxt, rcvNxt, 0x14, 0, null, false);
        }

        void closeFromClient() {
            closeInternal(false);
        }

        void closeInternal(boolean notifyClient) {
            Socket socket;
            synchronized (lock) {
                if (closed) return;
                closed = true;
                state = CLOSED;
                if (notifyClient) sendRstToClient();
                socket = upstreamSocket;
                upstreamSocket = null;
                lock.notifyAll();
            }
            closeQuietly(socket);
            removeConnection(this);
        }
    }

    private static final class Segment {
        int seq;
        byte[] data;
        boolean fin;
        long sentAt;
        int retries;
    }

    // ---------------------------------------------------------------------
    // Upstream proxy connection
    // ---------------------------------------------------------------------

    private Socket openUpstreamSocket(String targetHost, int targetIp, int targetPort, boolean isDomain) throws IOException {
        Upstream current = upstream;
        if (current == null) throw new IOException("upstream missing");
        String lowerHost = targetHost == null ? "" : targetHost.toLowerCase(Locale.ROOT);
        boolean isProxyItself = targetPort == current.port
                && ((isDomain && lowerHost.equals(current.host.toLowerCase(Locale.ROOT)))
                || (!isDomain && current.resolvedIp != 0 && targetIp == current.resolvedIp));
        if (isProxyItself || (!isDomain && isPrivateV4(targetIp))) {
            return connectDirect(targetIp, targetPort);
        }
        Socket socket = new Socket();
        protect(socket);
        try {
            socket.connect(new InetSocketAddress(InetAddress.getByAddress(intToBytes(current.resolvedIp)), current.port), 15000);
            socket.setSoTimeout(15000);
            socket.setTcpNoDelay(true);
            if (current.socks) {
                socks5Connect(socket, targetHost, targetIp, targetPort, isDomain, current);
            } else {
                httpConnect(socket, targetHost, targetPort, current);
            }
            socket.setSoTimeout(0);
            return socket;
        } catch (IOException e) {
            closeQuietly(socket);
            throw e;
        }
    }

    private Socket connectDirect(int ip, int port) throws IOException {
        Socket socket = new Socket();
        protect(socket);
        try {
            socket.connect(new InetSocketAddress(InetAddress.getByAddress(intToBytes(ip)), port), 15000);
            socket.setSoTimeout(0);
            socket.setTcpNoDelay(true);
            return socket;
        } catch (IOException e) {
            closeQuietly(socket);
            throw e;
        }
    }

    private void httpConnect(Socket socket, String targetHost, int targetPort, Upstream current) throws IOException {
        OutputStream out = socket.getOutputStream();
        InputStream in = socket.getInputStream();
        String host = targetHost.indexOf(':') >= 0 ? "[" + targetHost + "]" : targetHost;
        String authority = host + ":" + targetPort;
        StringBuilder request = new StringBuilder();
        request.append("CONNECT ").append(authority).append(" HTTP/1.1\r\n");
        request.append("Host: ").append(authority).append("\r\n");
        request.append("Proxy-Connection: Keep-Alive\r\n");
        if (current.basicAuth != null && !current.basicAuth.isEmpty()) {
            request.append("Proxy-Authorization: Basic ").append(current.basicAuth).append("\r\n");
        }
        request.append("\r\n");
        out.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        String status = readLine(in);
        if (status == null) throw new IOException("empty proxy response");
        String[] parts = status.trim().split("\\s+");
        if (parts.length < 2 || !parts[0].toUpperCase(Locale.ROOT).startsWith("HTTP/")) {
            throw new IOException("bad proxy status: " + status);
        }
        int code;
        try {
            code = Integer.parseInt(parts[1]);
        } catch (Exception e) {
            throw new IOException("bad proxy status: " + status);
        }
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            // drain headers
        }
        if (code < 200 || code >= 300) throw new IOException("proxy CONNECT HTTP " + code);
    }

    private void socks5Connect(Socket socket, String targetHost, int targetIp, int targetPort, boolean isDomain, Upstream current) throws IOException {
        OutputStream out = socket.getOutputStream();
        InputStream in = socket.getInputStream();
        if (current.hasAuth) {
            out.write(new byte[]{5, 1, 2});
        } else {
            out.write(new byte[]{5, 1, 0});
        }
        out.flush();
        byte[] head = readFully(in, 2);
        if (head[0] != 5) throw new IOException("bad socks version");
        if (head[1] == 2) {
            if (!current.hasAuth) throw new IOException("socks auth required");
            byte[] user = current.user.getBytes(StandardCharsets.UTF_8);
            byte[] pass = current.pass.getBytes(StandardCharsets.UTF_8);
            if (user.length > 255) user = Arrays.copyOf(user, 255);
            if (pass.length > 255) pass = Arrays.copyOf(pass, 255);
            byte[] auth = new byte[3 + user.length + pass.length];
            auth[0] = 1;
            auth[1] = (byte) user.length;
            System.arraycopy(user, 0, auth, 2, user.length);
            auth[2 + user.length] = (byte) pass.length;
            System.arraycopy(pass, 0, auth, 3 + user.length, pass.length);
            out.write(auth);
            out.flush();
            byte[] authReply = readFully(in, 2);
            if (authReply[1] != 0) throw new IOException("socks auth failed");
        } else if (head[1] != 0) {
            throw new IOException("socks method rejected");
        }

        java.io.ByteArrayOutputStream request = new java.io.ByteArrayOutputStream();
        request.write(5);
        request.write(1);
        request.write(0);
        boolean targetIsV4 = !isDomain && targetHost != null && targetHost.matches("\\d+\\.\\d+\\.\\d+\\.\\d+");
        if (isDomain && targetHost != null && !targetHost.isEmpty()) {
            byte[] domain = targetHost.getBytes(StandardCharsets.UTF_8);
            if (domain.length > 255) domain = Arrays.copyOf(domain, 255);
            request.write(3);
            request.write(domain.length);
            request.write(domain);
        } else if (targetIsV4) {
            request.write(1);
            request.write(intToBytes(targetIp));
        } else {
            // destination was an IPv4 literal; serverIp is always IPv4 here
            request.write(1);
            request.write(intToBytes(targetIp));
        }
        request.write((targetPort >>> 8) & 0xFF);
        request.write(targetPort & 0xFF);
        out.write(request.toByteArray());
        out.flush();

        byte[] reply = readFully(in, 4);
        if (reply[0] != 5 || reply[1] != 0) throw new IOException("socks connect failed code=" + reply[1]);
        int atyp = reply[3] & 0xFF;
        if (atyp == 1) {
            readFully(in, 4 + 2);
        } else if (atyp == 4) {
            readFully(in, 16 + 2);
        } else if (atyp == 3) {
            int len = readFully(in, 1)[0] & 0xFF;
            readFully(in, len + 2);
        } else {
            throw new IOException("socks bad atyp");
        }
    }

    private final class Upstream {
        final boolean socks;
        final String host;
        final int port;
        final String user;
        final String pass;
        final String basicAuth;
        final boolean hasAuth;
        volatile int resolvedIp;

        Upstream(boolean socks, String host, int port, String user, String pass, String basicAuth, boolean hasAuth) {
            this.socks = socks;
            this.host = host;
            this.port = port;
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
            this.basicAuth = basicAuth;
            this.hasAuth = hasAuth;
        }

        String signature() {
            return (socks ? "s" : "h") + "|" + host + "|" + port + "|" + Integer.toHexString(user.hashCode()) + "|" + Integer.toHexString(pass.hashCode());
        }

        boolean resolveProxyHost() {
            try {
                if (host.equalsIgnoreCase("localhost")) {
                    resolvedIp = 0x7F000001;
                    return true;
                }
                int literal = parseIpv4(host);
                if (literal != 0) {
                    resolvedIp = literal;
                    return true;
                }
                int resolved;
                if (active) {
                    resolved = resolveViaProtectedUdp(host);
                    if (resolved == 0) resolved = resolveViaSystemDns(host);
                } else {
                    resolved = resolveViaSystemDns(host);
                    if (resolved == 0) resolved = resolveViaProtectedUdp(host);
                }
                if (resolved != 0) {
                    resolvedIp = resolved;
                    return true;
                }
            } catch (Throwable e) {
                SpiderDebug.log("vpn", "resolve proxy host failed error=%s", e.toString());
            }
            return resolvedIp != 0;
        }
    }

    private int resolveViaSystemDns(String host) {
        try {
            InetAddress address = InetAddress.getByName(host);
            byte[] bytes = address.getAddress();
            if (bytes.length == 4) return s32(bytes, 0);
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private int resolveViaProtectedUdp(String host) {
        String[] servers = {"223.5.5.5", "119.29.29.29", "8.8.8.8"};
        for (String server : servers) {
            try {
                int serverIp = parseIpv4(server);
                if (serverIp == 0) continue;
                byte[] query = buildDnsQuery(host);
                DatagramSocket socket = new DatagramSocket();
                protect(socket);
                try {
                    socket.setSoTimeout(1200);
                    DatagramPacket packet = new DatagramPacket(query, query.length, InetAddress.getByAddress(intToBytes(serverIp)), 53);
                    socket.send(packet);
                    byte[] buffer = new byte[512];
                    DatagramPacket response = new DatagramPacket(buffer, buffer.length);
                    socket.receive(response);
                    int resolved = parseDnsAResponse(buffer, response.getLength(), query[0] & 0xFF, (query[1] & 0xFF));
                    if (resolved != 0) return resolved;
                } finally {
                    closeQuietly(socket);
                }
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    private byte[] buildDnsQuery(String host) {
        byte[] name = host.getBytes(StandardCharsets.ISO_8859_1);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(random.nextInt(256));
        out.write(random.nextInt(256));
        out.write(0x01);
        out.write(0x00);
        out.write(0);
        out.write(1);
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(0);
        int start = 0;
        for (int i = 0; i <= name.length; i++) {
            if (i == name.length || name[i] == '.') {
                int len = i - start;
                if (len > 0) {
                    out.write(len);
                    out.write(name, start, len);
                }
                start = i + 1;
            }
        }
        out.write(0);
        out.write(0);
        out.write(1);
        out.write(0);
        out.write(1);
        return out.toByteArray();
    }

    private int parseDnsAResponse(byte[] data, int length, int idHi, int idLo) {
        if (length < 12) return 0;
        if ((data[0] & 0xFF) != idHi || (data[1] & 0xFF) != idLo) return 0;
        int qd = u16(data, 4);
        int an = u16(data, 6);
        int pos = 12;
        for (int i = 0; i < qd; i++) {
            pos = skipDnsName(data, length, pos);
            if (pos < 0 || pos + 4 > length) return 0;
            pos += 4;
        }
        for (int i = 0; i < an; i++) {
            pos = skipDnsName(data, length, pos);
            if (pos < 0 || pos + 10 > length) return 0;
            int type = u16(data, pos);
            int rdLen = u16(data, pos + 8);
            pos += 10;
            if (pos + rdLen > length) return 0;
            if (type == 1 && rdLen == 4) {
                return s32(data, pos);
            }
            pos += rdLen;
        }
        return 0;
    }

    private int skipDnsName(byte[] data, int length, int pos) {
        int guard = 0;
        while (pos < length && guard++ < 256) {
            int len = data[pos] & 0xFF;
            if (len == 0) return pos + 1;
            if ((len & 0xC0) == 0xC0) return pos + 2;
            if ((len & 0xC0) != 0) return -1;
            pos += 1 + len;
        }
        return -1;
    }

    // ---------------------------------------------------------------------
    // Small helpers
    // ---------------------------------------------------------------------

    private int nextIpId() {
        if (++nextIpId > 65535) nextIpId = 1;
        return nextIpId;
    }

    private static byte[] intToBytes(int value) {
        return new byte[]{(byte) ((value >>> 24) & 0xFF), (byte) ((value >>> 16) & 0xFF), (byte) ((value >>> 8) & 0xFF), (byte) (value & 0xFF)};
    }

    private static String ipToString(int ip) {
        return ((ip >>> 24) & 0xFF) + "." + ((ip >>> 16) & 0xFF) + "." + ((ip >>> 8) & 0xFF) + "." + (ip & 0xFF);
    }

    private static int parseIpv4(String text) {
        try {
            String[] parts = text.trim().split("\\.");
            if (parts.length != 4) return 0;
            int value = 0;
            for (String part : parts) {
                int n = Integer.parseInt(part);
                if (n < 0 || n > 255) return 0;
                value = (value << 8) | n;
            }
            return value;
        } catch (Throwable e) {
            return 0;
        }
    }

    private static boolean isPrivateV4(int ip) {
        int first = (ip >>> 24) & 0xFF;
        int second = (ip >>> 16) & 0xFF;
        if (first == 10) return true;
        if (first == 127) return true;
        if (first == 192 && second == 168) return true;
        if (first == 172 && second >= 16 && second <= 31) return true;
        if (first == 169 && second == 254) return true;
        if (first == 100 && second >= 64 && second <= 127) return true;
        return false;
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read < 0) throw new IOException("unexpected eof");
            offset += read;
        }
        return data;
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
            if (builder.length() > 16384) throw new IOException("line too long");
        }
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static int s32(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16) | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }

    private static void putU16(byte[] data, int offset, int value) {
        data[offset] = (byte) ((value >>> 8) & 0xFF);
        data[offset + 1] = (byte) (value & 0xFF);
    }

    private static void putS32(byte[] data, int offset, int value) {
        data[offset] = (byte) ((value >>> 24) & 0xFF);
        data[offset + 1] = (byte) ((value >>> 16) & 0xFF);
        data[offset + 2] = (byte) ((value >>> 8) & 0xFF);
        data[offset + 3] = (byte) (value & 0xFF);
    }

    private static int checksum(byte[] data, int offset, int length, int initial) {
        int sum = initial;
        int end = offset + length;
        int i = offset;
        while (i + 1 < end) {
            sum += ((data[i] & 0xFF) << 8) | (data[i + 1] & 0xFF);
            i += 2;
        }
        if (i < end) sum += (data[i] & 0xFF) << 8;
        while ((sum >>> 16) != 0) sum = (sum & 0xFFFF) + (sum >>> 16);
        return (~sum) & 0xFFFF;
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Throwable ignored) {
        }
    }
}
