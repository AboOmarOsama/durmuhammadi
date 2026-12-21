package sy.damascus.daralmuhammadi.tv;

import android.content.Context;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * خادم LAN محلي مدمج في نسخة Android TV Box (الإصدار V6.1 — TX3 Mini Safe).
 * يستخدم ThreadPool محدود (4 خيوط) لمنع استنزاف الذاكرة أو خروج التطبيق على أجهزة 2GB RAM.
 * يدعم المزامنة التلقائية للساعة (syncedTimeMs) عند اتصال الجوال أو الكمبيوتر.
 */
public class LocalLanServer {
    private static final String TAG = "DarLocalLanServer";
    private final int port;
    private final Context appContext;
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private volatile boolean running = false;

    private final AtomicLong cmdSeq = new AtomicLong(0);
    private final AtomicLong cfgSeq = new AtomicLong(0);
    private final AtomicLong syncedClockOffsetMs = new AtomicLong(0);
    private final CopyOnWriteArrayList<JSONObject> commands = new CopyOnWriteArrayList<>();
    private volatile JSONObject latestCfg = new JSONObject();
    private volatile JSONObject latestStatus = new JSONObject();

    public LocalLanServer(Context ctx, int port) {
        this.appContext = ctx.getApplicationContext();
        this.port = port;
    }

    public void start() {
        if (running) return;
        running = true;
        pool = Executors.newFixedThreadPool(4);
        Thread t = new Thread(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress("0.0.0.0", port));
                Log.i(TAG, "LAN server listening on 0.0.0.0:" + port);
                while (running) {
                    final Socket client = serverSocket.accept();
                    if (pool != null && !pool.isShutdown()) {
                        pool.execute(() -> handleClient(client));
                    } else {
                        try { client.close(); } catch (Exception ignored) {}
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Server stopped: " + e.getMessage());
            }
        }, "DarLanServerThread");
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        try { if (pool != null) pool.shutdownNow(); } catch (Exception ignored) {}
    }

    private void recordClientTime(long clientMs) {
        if (clientMs > 1735689600000L) {
            syncedClockOffsetMs.set(clientMs - System.currentTimeMillis());
        }
    }

    private long getSyncedTimeMs() {
        long off = syncedClockOffsetMs.get();
        return off != 0 ? (System.currentTimeMillis() + off) : 0L;
    }

    private String getLocalIpAddress() {
        String fallback = "127.0.0.1";
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() != null ? ni.getName().toLowerCase(Locale.US) : "";
                if (name.startsWith("rmnet") || name.startsWith("tun") || name.startsWith("dummy")) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null && (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172."))) {
                            return ip;
                        }
                        fallback = ip;
                    }
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(8000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) { socket.close(); return; }

            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String fullPath = parts.length > 1 ? parts[1] : "/";
            String path = fullPath.contains("?") ? fullPath.substring(0, fullPath.indexOf("?")) : fullPath;
            String query = fullPath.contains("?") ? fullPath.substring(fullPath.indexOf("?") + 1) : "";

            int contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                if (line.toLowerCase(Locale.US).startsWith("content-length:")) {
                    try { contentLength = Integer.parseInt(line.substring(15).trim()); } catch (Exception ignored) {}
                }
            }

            if ("OPTIONS".equalsIgnoreCase(method)) {
                sendJson(out, 200, "{\"ok\":true}");
                socket.close();
                return;
            }

            byte[] bodyBytes = new byte[0];
            if (contentLength > 0 && contentLength < 40 * 1024 * 1024) {
                bodyBytes = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = in.read(bodyBytes, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
            }
            String bodyStr = new String(bodyBytes, StandardCharsets.UTF_8).trim();

            if ("/api/ping".equals(path)) {
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("version", "6.1");
                resp.put("ip", getLocalIpAddress());
                resp.put("port", port);
                sendJson(out, 200, resp.toString());
            } else if ("/api/poll".equals(path)) {
                long since = 0;
                for (String kv : query.split("&")) {
                    if (kv.startsWith("since=")) {
                        try { since = Long.parseLong(kv.substring(6)); } catch (Exception ignored) {}
                    } else if (kv.startsWith("clientTimeMs=")) {
                        try { recordClientTime(Long.parseLong(kv.substring(13))); } catch (Exception ignored) {}
                    }
                }
                JSONArray pending = new JSONArray();
                for (JSONObject item : commands) {
                    if (item.optLong("seq", 0) > since) pending.put(item);
                }
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("version", "6.1");
                resp.put("ip", getLocalIpAddress());
                resp.put("port", port);
                resp.put("seq", cmdSeq.get());
                resp.put("cfgSeq", cfgSeq.get());
                resp.put("cfg", latestCfg);
                resp.put("status", latestStatus);
                long synced = getSyncedTimeMs();
                if (synced > 0) resp.put("syncedTimeMs", synced);
                resp.put("commands", pending);
                sendJson(out, 200, resp.toString());
            } else if ("/api/command".equals(path) && "POST".equalsIgnoreCase(method)) {
                JSONObject req = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                if (req.has("clientTimeMs")) {
                    recordClientTime(req.optLong("clientTimeMs", 0L));
                }
                long seq = cmdSeq.incrementAndGet();
                JSONObject item = new JSONObject();
                item.put("seq", seq);
                item.put("cmd", req.optString("cmd", ""));
                if (req.has("payload") && !req.isNull("payload")) {
                    item.put("payload", req.get("payload"));
                }
                commands.add(item);
                while (commands.size() > 60) commands.remove(0);
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("seq", seq);
                sendJson(out, 200, resp.toString());
            } else if ("/api/config".equals(path) && "POST".equalsIgnoreCase(method)) {
                latestCfg = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                long cSeq = cfgSeq.incrementAndGet();
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("cfgSeq", cSeq);
                sendJson(out, 200, resp.toString());
            } else if ("/api/status".equals(path) && "POST".equalsIgnoreCase(method)) {
                latestStatus = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                sendJson(out, 200, "{\"ok\":true}");
            } else if ("/api/ota".equals(path) && "POST".equalsIgnoreCase(method)) {
                File otaDir = new File(appContext.getFilesDir(), "ota");
                if (!otaDir.exists()) otaDir.mkdirs();
                File outFile = new File(otaDir, "update_" + System.currentTimeMillis() + ".bin");
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(bodyBytes);
                }
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("saved", outFile.getName());
                resp.put("bytes", bodyBytes.length);
                sendJson(out, 200, resp.toString());
            } else {
                sendJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}");
            }
            socket.close();
        } catch (Exception e) {
            Log.w(TAG, "Client error: " + e.getMessage());
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
        }
        if (b == -1 && buf.size() == 0) return null;
        return buf.toString("UTF-8");
    }

    private void sendJson(OutputStream out, int code, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: *\r\n"
                + "Access-Control-Allow-Private-Network: true\r\n"
                + "Cache-Control: no-store\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.flush();
    }
}
