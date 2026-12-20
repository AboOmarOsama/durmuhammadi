package sy.damascus.daralmuhammadi.tv;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public class LocalLanServer {
    private final Context context;
    private final int port;
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private long seq = 0;
    private long cfgSeq = 0;
    private JSONObject savedCfg = new JSONObject();
    private final List<JSONObject> cmdQueue = Collections.synchronizedList(new ArrayList<>());

    public LocalLanServer(Context context, int port) {
        this.context = context.getApplicationContext();
        this.port = port;
        loadCfgFromDisk();
    }

    public void start() {
        if (running) return;
        running = true;
        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(port);
                while (running) {
                    Socket client = serverSocket.accept();
                    new Thread(() -> handleClient(client)).start();
                }
            } catch (Exception ignored) {}
        }).start();
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
    }

    private File cfgFile() {
        return new File(context.getFilesDir(), "dar_muhammadi_config.json");
    }

    private void loadCfgFromDisk() {
        try {
            File f = cfgFile();
            if (!f.exists()) return;
            byte[] buf = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                int ignored = fis.read(buf);
            }
            savedCfg = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            cfgSeq = ++seq;
        } catch (Exception ignored) {}
    }

    private void saveCfgToDisk() {
        try (FileOutputStream fos = new FileOutputStream(cfgFile())) {
            fos.write(savedCfg.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    public static String getLocalIp() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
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
        return "192.168.1.50";
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(5000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String reqLine = reader.readLine();
            if (reqLine == null || reqLine.isEmpty()) { socket.close(); return; }
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String path = parts.length > 1 ? parts[1] : "/";

            int contentLength = 0;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    try { contentLength = Integer.parseInt(line.substring(15).trim()); } catch (Exception ignored) {}
                }
            }

            if ("OPTIONS".equalsIgnoreCase(method)) {
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                sendJson(out, 200, ok.toString());
                socket.close();
                return;
            }

            String body = "";
            if (contentLength > 0 && contentLength < 5 * 1024 * 1024) {
                char[] cbuf = new char[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = reader.read(cbuf, read, contentLength - read);
                    if (n == -1) break;
                    read += n;
                }
                body = new String(cbuf, 0, read);
            }

            if (path.startsWith("/api/ping")) {
                JSONObject res = new JSONObject();
                res.put("ok", true);
                res.put("name", "جامع الدر المحمدي");
                res.put("ip", getLocalIp());
                res.put("port", port);
                sendJson(out, 200, res.toString());
            } else if (path.startsWith("/api/poll")) {
                long since = 0;
                int idx = path.indexOf("since=");
                if (idx != -1) {
                    try { since = Long.parseLong(path.substring(idx + 6).split("&")[0]); } catch (Exception ignored) {}
                }
                JSONObject res = new JSONObject();
                res.put("ok", true);
                res.put("ip", getLocalIp());
                res.put("port", port);
                res.put("seq", seq);
                res.put("cfgSeq", cfgSeq);
                if (cfgSeq > since) res.put("cfg", savedCfg);
                JSONArray arr = new JSONArray();
                synchronized (cmdQueue) {
                    for (JSONObject c : cmdQueue) {
                        if (c.optLong("seq", 0) > since) arr.put(c);
                    }
                }
                res.put("commands", arr);
                sendJson(out, 200, res.toString());
            } else if ("POST".equalsIgnoreCase(method) && path.startsWith("/api/command")) {
                JSONObject obj = new JSONObject(body.isEmpty() ? "{}" : body);
                obj.put("seq", ++seq);
                synchronized (cmdQueue) {
                    cmdQueue.add(obj);
                    while (cmdQueue.size() > 30) cmdQueue.remove(0);
                }
                JSONObject res = new JSONObject();
                res.put("ok", true);
                res.put("seq", seq);
                sendJson(out, 200, res.toString());
            } else if ("POST".equalsIgnoreCase(method) && path.startsWith("/api/config")) {
                JSONObject incoming = new JSONObject(body.isEmpty() ? "{}" : body);
                Iterator<String> keys = incoming.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    savedCfg.put(k, incoming.get(k));
                }
                cfgSeq = ++seq;
                saveCfgToDisk();
                JSONObject res = new JSONObject();
                res.put("ok", true);
                res.put("cfgSeq", cfgSeq);
                sendJson(out, 200, res.toString());
            } else {
                JSONObject res = new JSONObject();
                res.put("ok", true);
                res.put("service", "DarAlMuhammadiTV");
                sendJson(out, 200, res.toString());
            }
            socket.close();
        } catch (Exception e) {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private void sendJson(OutputStream out, int code, String json) throws Exception {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String header = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: Content-Type\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }
}
