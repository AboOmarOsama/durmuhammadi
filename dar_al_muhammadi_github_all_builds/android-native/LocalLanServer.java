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
import java.util.concurrent.atomic.AtomicLong;

/**
 * خادم LAN محلي خفيف مدمج في نسخة Android TV Box (منفذ 8080، بدون مكتبات خارجية).
 * يدعم: /api/poll, /api/command, /api/config, /api/status, /api/ota
 */
public class LocalLanServer {
    private static final String TAG = "DarLocalLanServer";
    private final int port;
    private final Context appContext;
    private ServerSocket serverSocket;
    private volatile boolean running = false;

    private final AtomicLong cmdSeq = new AtomicLong(0);
    private final AtomicLong cfgSeq = new AtomicLong(0);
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
        Thread t = new Thread(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress(port));
                Log.i(TAG, "LAN server listening on port " + port);
                while (running) {
                    Socket client = serverSocket.accept();
                    new Thread(() -> handleClient(client)).start();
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
    }

    private String getLocalIpAddress() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "127.0.0.1";
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(8000);
            InputStream rawIn = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            BufferedInputStream in = new BufferedInputStream(rawIn);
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
                sendJson(out, 200, "{"ok":true}");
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
            String bodyStr = new String(bodyBytes, StandardCharsets.UTF_8);

            if ("/api/poll".equals(path)) {
                long since = 0;
                for (String kv : query.split("&")) {
                    if (kv.startsWith("since=")) {
                        try { since = Long.parseLong(kv.substring(6)); } catch (Exception ignored) {}
                    }
                }
                JSONArray pending = new JSONArray();
                for (JSONObject item : commands) {
                    if (item.optLong("seq", 0) > since) pending.put(item);
                }
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("ip", getLocalIpAddress());
                resp.put("port", port);
                resp.put("seq", cmdSeq.get());
                resp.put("cfgSeq", cfgSeq.get());
                resp.put("cfg", latestCfg);
                resp.put("status", latestStatus);
                resp.put("commands", pending);
                sendJson(out, 200, resp.toString());
            } else if ("/api/command".equals(path) && "POST".equalsIgnoreCase(method)) {
                JSONObject req = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                long seq = cmdSeq.incrementAndGet();
                JSONObject item = new JSONObject();
                item.put("seq", seq);
                item.put("cmd", req.optString("cmd", ""));
                item.put("payload", req.opt("payload"));
                commands.add(item);
                while (commands.size() > 60) commands.remove(0);
                sendJson(out, 200, "{"ok":true,"seq":" + seq + "}");
            } else if ("/api/config".equals(path) && "POST".equalsIgnoreCase(method)) {
                latestCfg = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                long cSeq = cfgSeq.incrementAndGet();
                sendJson(out, 200, "{"ok":true,"cfgSeq":" + cSeq + "}");
            } else if ("/api/status".equals(path) && "POST".equalsIgnoreCase(method)) {
                latestStatus = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                sendJson(out, 200, "{"ok":true}");
            } else if ("/api/ota".equals(path) && "POST".equalsIgnoreCase(method)) {
                File otaDir = new File(appContext.getFilesDir(), "ota");
                if (!otaDir.exists()) otaDir.mkdirs();
                File outFile = new File(otaDir, "update_" + System.currentTimeMillis() + ".bin");
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(bodyBytes);
                }
                sendJson(out, 200, "{"ok":true,"saved":"" + outFile.getName() + "","bytes":" + bodyBytes.length + "}");
            } else {
                sendJson(out, 404, "{"ok":false,"error":"not_found"}");
            }
            socket.close();
        } catch (Exception e) {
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
                + "Access-Control-Allow-Headers: Content-Type\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.flush();
    }
}
