package sy.damascus.daralmuhammadi.tv;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal LAN API server used by Dar Al-Muhammadi V6.1 TV Box build.
 * It intentionally uses only Android/Java APIs (no third-party networking dependency).
 * Keep this server on a trusted private Wi-Fi network; it is not an Internet-facing API.
 */
public final class LocalLanServer {
    private static final String PREFS = "dar_lan_server_v1";
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_JSON_BYTES = 40 * 1024 * 1024;
    private static final int MAX_UPLOAD_BYTES = 40 * 1024 * 1024;

    private static final Set<String> ALLOWED_COMMANDS = new HashSet<>(
            java.util.Arrays.asList(
                    "home", "slideshow", "mushaf_rule", "adhkar", "lesson_open_demo",
                    "lesson_scroll", "lesson_zoom", "lesson_blackout", "lesson_next", "lesson_prev",
                    "lesson_close", "lesson_open_html", "urgent_banner", "urgent_hide", "static",
                    "sleep", "sim_full", "daily_ayah", "lesson_pdf_prev", "lesson_pdf_next",
                    "lesson_pdf_goto", "lesson_pan", "lesson_open_pdf_data", "lesson_open_img_data",
                    "mushaf_prev", "mushaf_next", "slide_prev", "slide_next", "pointer_move",
                    "pointer_hide", "pointer_pulse", "toggle_pause"
            ));

    private final Context appContext;
    private final int port;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService clients = Executors.newFixedThreadPool(4);
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private final SharedPreferences prefs;

    private int seq = 0;
    private int cfgSeq = 0;
    private JSONObject cfg = new JSONObject();
    private JSONObject status = new JSONObject();
    private final ArrayList<JSONObject> commands = new ArrayList<>();

    public LocalLanServer(Context context, int port) {
        this.appContext = context.getApplicationContext();
        this.port = port;
        this.prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        restoreState();
    }

    private synchronized void restoreState() {
        try { cfg = new JSONObject(prefs.getString("cfg", "{}")); } catch (Exception ignored) { cfg = new JSONObject(); }
        try { status = new JSONObject(prefs.getString("status", "{}")); } catch (Exception ignored) { status = new JSONObject(); }
        cfgSeq = prefs.getInt("cfgSeq", 0);
    }

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        acceptThread = new Thread(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new java.net.InetSocketAddress(InetAddress.getByName("0.0.0.0"), port), 32);
                while (running.get()) {
                    Socket client = serverSocket.accept();
                    clients.execute(() -> handleClient(client));
                }
            } catch (IOException e) {
                if (running.get()) android.util.Log.e("DarLan", "LAN server failed on port " + port, e);
            } finally {
                running.set(false);
                try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) {}
            }
        }, "Dar-LAN-Accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        running.set(false);
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) {}
        clients.shutdownNow();
    }

    private void handleClient(Socket socket) {
        try (Socket client = socket) {
            client.setSoTimeout(120000);
            if (!isPrivateClient(client.getInetAddress())) {
                writeJson(client.getOutputStream(), 403, error("PRIVATE_LAN_ONLY"));
                return;
            }
            InputStream in = client.getInputStream();
            byte[] headerBytes = readHeaders(in);
            if (headerBytes == null) return;
            String headerText = new String(headerBytes, StandardCharsets.ISO_8859_1);
            String[] lines = headerText.split("\r\n");
            if (lines.length == 0) return;
            String[] request = lines[0].split(" ");
            if (request.length < 2) {
                writeJson(client.getOutputStream(), 400, error("BAD_REQUEST"));
                return;
            }
            String method = request[0].toUpperCase(Locale.ROOT);
            String rawPath = request[1];
            Map<String, String> headers = parseHeaders(lines);
            if ("OPTIONS".equals(method)) {
                writeEmpty(client.getOutputStream(), 204);
                return;
            }

            int contentLength = 0;
            try { contentLength = Integer.parseInt(headers.getOrDefault("content-length", "0")); }
            catch (NumberFormatException ignored) {}
            int limit = rawPath.startsWith("/api/ota") ? MAX_UPLOAD_BYTES : MAX_JSON_BYTES;
            if (contentLength < 0 || contentLength > limit) {
                writeJson(client.getOutputStream(), 413, error("BODY_TOO_LARGE"));
                return;
            }
            byte[] body = contentLength > 0 ? readExactly(in, contentLength) : new byte[0];
            URI uri = URI.create(rawPath);
            String path = uri.getPath();
            Map<String, String> query = parseQuery(uri.getRawQuery());
            OutputStream out = client.getOutputStream();

            if ("GET".equals(method) && "/api/health".equals(path)) {
                writeJson(out, 200, commonResponse(true));
            } else if ("GET".equals(method) && "/api/poll".equals(path)) {
                long since = parseLong(query.get("since"), 0);
                writeJson(out, 200, pollResponse(since));
            } else if ("GET".equals(method) && "/api/status".equals(path)) {
                JSONObject response = new JSONObject();
                response.put("ok", true);
                response.put("status", snapshotStatus());
                response.put("syncedTimeMs", System.currentTimeMillis());
                writeJson(out, 200, response);
            } else if ("POST".equals(method) && "/api/command".equals(path)) {
                handleCommand(body, out);
            } else if ("POST".equals(method) && "/api/config".equals(path)) {
                handleConfig(body, out);
            } else if ("POST".equals(method) && "/api/status".equals(path)) {
                handleStatus(body, out);
            } else if ("POST".equals(method) && "/api/ota".equals(path)) {
                handleOta(body, headers.get("content-type"), out);
            } else {
                writeJson(out, 404, error("NOT_FOUND"));
            }
        } catch (Exception e) {
            android.util.Log.w("DarLan", "LAN request failed", e);
            try { writeJson(socket.getOutputStream(), 400, error("REQUEST_FAILED")); } catch (Exception ignored) {}
        }
    }

    private static byte[] readHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int state = 0;
        while (out.size() < MAX_HEADER_BYTES) {
            int b = in.read();
            if (b < 0) return null;
            out.write(b);
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') {
                state++;
                if (state == 4) return out.toByteArray();
            } else state = (b == '\r') ? 1 : 0;
        }
        throw new IOException("HTTP_HEADERS_TOO_LARGE");
    }

    private static byte[] readExactly(InputStream in, int length) throws IOException {
        byte[] result = new byte[length];
        int offset = 0;
        while (offset < length) {
            int count = in.read(result, offset, length - offset);
            if (count < 0) throw new IOException("BODY_TRUNCATED");
            offset += count;
        }
        return result;
    }

    private static Map<String, String> parseHeaders(String[] lines) {
        Map<String, String> map = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int split = lines[i].indexOf(':');
            if (split > 0) map.put(lines[i].substring(0, split).trim().toLowerCase(Locale.ROOT), lines[i].substring(split + 1).trim());
        }
        return map;
    }

    private static Map<String, String> parseQuery(String query) throws Exception {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            map.put(URLDecoder.decode(pair[0], "UTF-8"), pair.length > 1 ? URLDecoder.decode(pair[1], "UTF-8") : "");
        }
        return map;
    }

    private static long parseLong(String value, long fallback) {
        try { return Long.parseLong(value); } catch (Exception ignored) { return fallback; }
    }

    private static boolean isPrivateClient(InetAddress address) {
        return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress();
    }

    private synchronized JSONObject commonResponse(boolean includeStatus) throws JSONException {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("apiVersion", 1);
        out.put("ip", getLocalIp());
        out.put("port", port);
        out.put("seq", seq);
        out.put("cfgSeq", cfgSeq);
        out.put("cfg", new JSONObject(cfg.toString()));
        if (includeStatus) out.put("status", new JSONObject(status.toString()));
        out.put("syncedTimeMs", System.currentTimeMillis());
        return out;
    }

    private synchronized JSONObject pollResponse(long since) throws JSONException {
        JSONObject out = commonResponse(true);
        JSONArray list = new JSONArray();
        for (JSONObject item : commands) {
            if (item.optLong("seq", 0) > since) list.put(new JSONObject(item.toString()));
        }
        out.put("commands", list);
        return out;
    }

    private synchronized JSONObject snapshotStatus() throws JSONException {
        return new JSONObject(status.toString());
    }

    private void handleCommand(byte[] bytes, OutputStream out) throws Exception {
        JSONObject body = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        String cmd = body.optString("cmd", "");
        if (!ALLOWED_COMMANDS.contains(cmd)) {
            writeJson(out, 400, error("COMMAND_NOT_ALLOWED"));
            return;
        }
        JSONObject item = new JSONObject();
        synchronized (this) {
            item.put("seq", ++seq);
            item.put("cmd", cmd);
            item.put("payload", body.has("payload") ? body.opt("payload") : JSONObject.NULL);
            item.put("at", System.currentTimeMillis());
            commands.add(item);
            while (commands.size() > 300) commands.remove(0);
        }
        JSONObject response = new JSONObject();
        response.put("ok", true);
        response.put("accepted", true);
        response.put("seq", item.optLong("seq"));
        writeJson(out, 200, response);
    }

    private void handleConfig(byte[] bytes, OutputStream out) throws Exception {
        JSONObject body = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        body.remove("deviceRole");
        synchronized (this) {
            cfg = body;
            cfgSeq++;
            prefs.edit().putString("cfg", cfg.toString()).putInt("cfgSeq", cfgSeq).apply();
        }
        JSONObject response = new JSONObject();
        response.put("ok", true);
        response.put("cfgSeq", cfgSeq);
        writeJson(out, 200, response);
    }

    private void handleStatus(byte[] bytes, OutputStream out) throws Exception {
        JSONObject body = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        synchronized (this) {
            status = body;
            prefs.edit().putString("status", status.toString()).apply();
        }
        JSONObject response = new JSONObject();
        response.put("ok", true);
        response.put("status", body);
        response.put("syncedTimeMs", System.currentTimeMillis());
        writeJson(out, 200, response);
    }

    private void handleOta(byte[] bytes, String contentType, OutputStream out) throws Exception {
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith("multipart/form-data")) {
            writeJson(out, 415, error("MULTIPART_REQUIRED"));
            return;
        }
        String boundary = null;
        for (String part : contentType.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("boundary=")) boundary = trimmed.substring("boundary=".length()).replace("\"", "");
        }
        if (boundary == null || boundary.isEmpty()) {
            writeJson(out, 400, error("MULTIPART_BOUNDARY_MISSING"));
            return;
        }
        byte[] marker = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        int start = indexOf(bytes, marker, 0);
        int headerEnd = indexOf(bytes, new byte[]{'\r','\n','\r','\n'}, start);
        if (start < 0 || headerEnd < 0) {
            writeJson(out, 400, error("MULTIPART_INVALID"));
            return;
        }
        String partHeaders = new String(bytes, start, headerEnd - start, StandardCharsets.ISO_8859_1);
        String filename = "dar-update.apk";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("filename=\\\"([^\\\"]+)\\\"", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(partHeaders);
        if (m.find()) filename = m.group(1);
        filename = safeFilename(filename);
        int dataStart = headerEnd + 4;
        int dataEnd = indexOf(bytes, concat(new byte[]{'\r','\n'}, marker), dataStart);
        if (dataEnd < 0 || dataEnd <= dataStart) {
            writeJson(out, 400, error("MULTIPART_FILE_EMPTY_OR_INVALID"));
            return;
        }
        String finalName = System.currentTimeMillis() + "-" + filename;
        String savedLocation;
        byte[] fileBytes = java.util.Arrays.copyOfRange(bytes, dataStart, dataEnd);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, finalName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, filename.toLowerCase(Locale.ROOT).endsWith(".apk")
                    ? "application/vnd.android.package-archive" : "application/octet-stream");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DarAlMuhammadiUpdates");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = appContext.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("UPDATE_MEDIASTORE_INSERT_FAILED");
            try (java.io.OutputStream stream = appContext.getContentResolver().openOutputStream(uri)) {
                if (stream == null) throw new IOException("UPDATE_MEDIASTORE_STREAM_FAILED");
                stream.write(fileBytes);
                stream.flush();
            }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            appContext.getContentResolver().update(uri, ready, null, null);
            savedLocation = uri.toString();
        } else {
            File base = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (base == null) base = appContext.getFilesDir();
            File dir = new File(base, "DarAlMuhammadiUpdates");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("UPDATE_DIR_CREATE_FAILED");
            File file = new File(dir, finalName);
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(file)) {
                fos.write(fileBytes);
                fos.flush();
            }
            savedLocation = file.getAbsolutePath();
        }
        JSONObject response = new JSONObject();
        response.put("ok", true);
        response.put("filename", finalName);
        response.put("bytes", fileBytes.length);
        response.put("savedTo", savedLocation);
        response.put("installRequiresUserConfirmation", true);
        writeJson(out, 200, response);
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        if (needle.length == 0) return from;
        outer: for (int i = Math.max(0, from); i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (haystack[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static String safeFilename(String name) {
        String value = name == null ? "dar-update.apk" : name.replace('\\', '/');
        int slash = value.lastIndexOf('/');
        if (slash >= 0) value = value.substring(slash + 1);
        value = value.replaceAll("[^\\p{L}\\p{N}._-]", "_");
        if (value.isEmpty() || value.equals(".") || value.equals("..")) return "dar-update.apk";
        return value.length() > 100 ? value.substring(0, 100) : value;
    }

    private static JSONObject error(String code) {
        JSONObject obj = new JSONObject();
        try { obj.put("ok", false); obj.put("error", code); } catch (JSONException ignored) {}
        return obj;
    }

    private static void writeEmpty(OutputStream out, int statusCode) throws IOException {
        String response = "HTTP/1.1 " + statusCode + " No Content\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: Content-Type, Accept\r\n"
                + "Cache-Control: no-store\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private static void writeJson(OutputStream out, int statusCode, JSONObject json) throws IOException {
        byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
        String reason = statusCode == 200 ? "OK" : statusCode == 204 ? "No Content" : statusCode == 403 ? "Forbidden" : statusCode == 404 ? "Not Found" : statusCode == 413 ? "Payload Too Large" : "Bad Request";
        String headers = "HTTP/1.1 " + statusCode + " " + reason + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: Content-Type, Accept\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                + "X-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    public static String getLocalIp() {
        ArrayList<String> candidates = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface ni : Collections.list(interfaces)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress address : Collections.list(ni.getInetAddresses())) {
                    if (!address.isLoopbackAddress() && !address.isLinkLocalAddress() && address instanceof java.net.Inet4Address) {
                        candidates.add(address.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {}
        for (String ip : candidates) if (ip.startsWith("192.168.")) return ip;
        for (String ip : candidates) if (ip.startsWith("10.")) return ip;
        for (String ip : candidates) if (ip.matches("^172\\.(1[6-9]|2[0-9]|3[01])\\..*")) return ip;
        return candidates.isEmpty() ? "127.0.0.1" : candidates.get(0);
    }
}
