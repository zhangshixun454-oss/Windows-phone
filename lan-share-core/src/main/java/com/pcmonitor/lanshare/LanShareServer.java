package com.pcmonitor.lanshare;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.HashSet;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only HTTP file server backed by a user-selected Storage Access Framework tree. */
final class LanShareServer implements AutoCloseable {
    private static final String DISCOVERY = "PCMONITOR_DISCOVER_V1";
    private final Context context;
    private final ContentResolver resolver;
    private final Uri treeUri;
    private final String accessCode;
    private final String rootDocumentId;
    private final Map<String, Boolean> tokens = new ConcurrentHashMap<>();
    private final java.util.Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private int failedPairAttempts;
    private long nextPairAttemptAt;
    private volatile boolean running;
    private ServerSocket tcp;
    private DatagramSocket udp;

    LanShareServer(Context context, Uri treeUri, String accessCode) {
        this.context = context.getApplicationContext();
        this.resolver = this.context.getContentResolver();
        this.treeUri = treeUri;
        this.accessCode = accessCode;
        this.rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri);
        loadTrustedTokens();
    }

    void start() throws IOException {
        tcp = new ServerSocket();
        tcp.setReuseAddress(true);
        tcp.bind(new java.net.InetSocketAddress(LanShareService.TCP_PORT));
        try {
            udp = new DatagramSocket(null);
            udp.setReuseAddress(true);
            udp.setBroadcast(true);
            udp.bind(new java.net.InetSocketAddress(LanShareService.UDP_PORT));
        } catch (Exception e) {
            if (udp != null) udp.close();
            udp = null; // TCP sharing still works when broadcast discovery is blocked.
        }
        running = true;
        workers.execute(this::acceptLoop);
        if (udp != null) workers.execute(this::discoveryLoop);
    }

    private void acceptLoop() {
        while (running && tcp != null && !tcp.isClosed()) {
            try {
                Socket client = tcp.accept();
                clients.add(client);
                workers.execute(() -> handleClient(client));
            } catch (SocketException e) {
                break;
            } catch (IOException ignored) {
                if (!running) break;
            }
        }
    }

    private void discoveryLoop() {
        byte[] buffer = new byte[1024];
        while (running && udp != null && !udp.isClosed()) {
            try {
                DatagramPacket request = new DatagramPacket(buffer, buffer.length);
                udp.receive(request);
                String message = new String(request.getData(), request.getOffset(), request.getLength(), StandardCharsets.UTF_8).trim();
                if (!DISCOVERY.equals(message)) continue;
                JSONObject response = new JSONObject();
                response.put("service", "PCMONITOR_ANDROID_SHARE_V1");
                response.put("name", android.os.Build.MODEL == null ? "Android" : android.os.Build.MODEL);
                response.put("port", LanShareService.TCP_PORT);
                response.put("shareReady", true);
                response.put("expiresAt", context.getSharedPreferences(LanShareService.PREFS, Context.MODE_PRIVATE).getLong("expires_at", 0L));
                byte[] bytes = response.toString().getBytes(StandardCharsets.UTF_8);
                DatagramPacket reply = new DatagramPacket(bytes, bytes.length, request.getAddress(), request.getPort());
                udp.send(reply);
            } catch (SocketException e) {
                break;
            } catch (Exception ignored) { }
        }
    }

    private void handleClient(Socket socket) {
        OutputStream responseOut = null;
        try (Socket client = socket) {
            client.setSoTimeout(30_000);
            InetAddress remote = client.getInetAddress();
            if (remote != null && !isLocalAddress(remote)) {
                writeJson(client.getOutputStream(), 403, error("local_network_only"));
                return;
            }
            BufferedInputStream in = new BufferedInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();
            responseOut = out;
            String requestLine = readLine(in, 8192);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { writeJson(out, 400, error("bad_request")); return; }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];
            Map<String, String> headers = new java.util.HashMap<>();
            int totalHeaderBytes = 0;
            while (true) {
                String line = readLine(in, 8192);
                if (line == null || line.isEmpty()) break;
                totalHeaderBytes += line.length();
                if (totalHeaderBytes > 32_768) { writeJson(out, 431, error("headers_too_large")); return; }
                int colon = line.indexOf(':');
                if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
            }
            Uri requestUri = Uri.parse("http://localhost" + target);
            String path = requestUri.getPath();
            if ("POST".equals(method) && "/share/pair".equals(path)) {
                String supplied = headers.get("x-pair-code");
                synchronized (this) {
                    long now = System.currentTimeMillis();
                    if (now < nextPairAttemptAt) { writeJson(out, 429, error("pair_rate_limited")); return; }
                    if (supplied == null || !constantTimeEquals(accessCode, supplied)) {
                        failedPairAttempts++;
                        nextPairAttemptAt = now + (failedPairAttempts >= 5 ? 3000 : 500);
                        writeJson(out, 403, error("pair_failed"));
                        return;
                    }
                    failedPairAttempts = 0;
                    nextPairAttemptAt = 0;
                }
                byte[] random = new byte[32];
                new SecureRandom().nextBytes(random);
                String token = toHex(random);
                tokens.put(token, Boolean.TRUE);
                persistTrustedTokens();
                JSONObject body = new JSONObject(); body.put("token", token);
                writeJson(out, 200, body);
                return;
            }
            String authorization = headers.get("authorization");
            if ("POST".equals(method) && "/share/disconnect".equals(path)) {
                if (!authorized(authorization)) {
                    writeJson(out, 401, error("unauthorized"));
                    return;
                }
                tokens.remove(authorization.substring(7).trim());
                persistTrustedTokens();
                JSONObject disconnected = new JSONObject();
                disconnected.put("disconnected", true);
                writeJson(out, 200, disconnected);
                return;
            }
            if (!authorized(authorization)) {
                writeJson(out, 401, error("unauthorized"));
                return;
            }
            if ("GET".equals(method) && "/share/info".equals(path)) {
                JSONObject body = new JSONObject();
                body.put("service", "PCMONITOR_ANDROID_SHARE_V1");
                body.put("name", android.os.Build.MODEL == null ? "Android" : android.os.Build.MODEL);
                body.put("rootName", displayName(documentUri(rootDocumentId)));
                body.put("ready", true);
                body.put("availableBytes", availableBytes());
                body.put("writable", canModify());
                writeJson(out, 200, body);
                return;
            }
            if ("GET".equals(method) && "/share/list".equals(path)) {
                String docId = decodeDocId(requestUri.getQueryParameter("doc"));
                if (docId == null) docId = rootDocumentId;
                if (!isWithinTree(docId)) { writeJson(out, 403, error("outside_shared_folder")); return; }
                writeJson(out, 200, listChildren(docId));
                return;
            }
            if ("GET".equals(method) && "/share/download".equals(path)) {
                String docId = decodeDocId(requestUri.getQueryParameter("doc"));
                if (docId == null || !isWithinTree(docId)) { writeJson(out, 403, error("outside_shared_folder")); return; }
                download(out, docId);
                return;
            }
            if ("POST".equals(method) && "/share/ops".equals(path)) {
                if (!canModify()) { writeJson(out, 403, error("read_only")); return; }
                long length = parseLength(headers.get("content-length"));
                if (length < 0 || length > 1_000_000) { writeJson(out, 413, error("invalid_operation_body")); return; }
                try {
                    JSONObject operation = new JSONObject(new String(readExact(in, (int) length), StandardCharsets.UTF_8));
                    writeJson(out, 200, applyOperation(operation));
                } catch (SecurityException e) {
                    writeJson(out, 403, error("access_denied: " + e.getMessage()));
                } catch (Exception e) {
                    android.util.Log.w("LanShareServer", "File operation failed", e);
                    writeJson(out, 400, error(e.getMessage() == null ? "request_failed" : e.getMessage()));
                }
                return;
            }
            if ("POST".equals(method) && "/share/upload".equals(path)) {
                if (!canModify()) { writeJson(out, 403, error("read_only")); return; }
                String parentId = decodeDocId(requestUri.getQueryParameter("doc"));
                if (parentId == null) parentId = rootDocumentId;
                if (!isWithinTree(parentId)) { writeJson(out, 403, error("outside_shared_folder")); return; }
                String name = safeName(requestUri.getQueryParameter("name"));
                long length = parseLength(headers.get("content-length"));
                if (name == null || length < 0) { writeJson(out, 400, error("invalid_upload")); return; }
                Uri created = DocumentsContract.createDocument(resolver, documentUri(parentId), "application/octet-stream", name);
                if (created == null) { writeJson(out, 507, error("create_failed")); return; }
                boolean complete = false;
                try (OutputStream fileOut = resolver.openOutputStream(created, "w")) {
                    if (fileOut == null) throw new IOException("upload_destination_unavailable");
                    copyExact(in, fileOut, length);
                    fileOut.flush();
                    complete = true;
                } finally {
                    if (!complete) try { DocumentsContract.deleteDocument(resolver, created); } catch (Exception ignored) { }
                }
                JSONObject uploaded = new JSONObject();
                uploaded.put("ok", true);
                uploaded.put("doc", encodeDocId(DocumentsContract.getDocumentId(created)));
                uploaded.put("name", name);
                uploaded.put("size", length);
                writeJson(out, 201, uploaded);
                return;
            }
            writeJson(out, 404, error("not_found"));
        } catch (SecurityException e) {
            try { if (responseOut != null) writeJson(responseOut, 403, error("access_denied")); } catch (Exception ignored) { }
        } catch (Exception e) {
            try { if (responseOut != null) writeJson(responseOut, 400, error("request_failed")); } catch (Exception ignored) { }
        } finally { clients.remove(socket); }
    }

    private void loadTrustedTokens() {
        try {
            java.util.Set<String> saved = context.getSharedPreferences(LanShareService.PREFS, Context.MODE_PRIVATE)
                    .getStringSet("trusted_share_tokens", Collections.emptySet());
            if (saved != null) for (String token : saved) if (token != null && token.matches("[0-9a-fA-F]{64}")) tokens.put(token, Boolean.TRUE);
        } catch (Exception ignored) { }
    }

    private void persistTrustedTokens() {
        try {
            context.getSharedPreferences(LanShareService.PREFS, Context.MODE_PRIVATE).edit()
                    .putStringSet("trusted_share_tokens", new HashSet<>(tokens.keySet())).commit();
        } catch (Exception ignored) { }
    }

    private boolean authorized(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) return false;
        return tokens.containsKey(authorization.substring(7).trim());
    }

    private boolean canModify() {
        return context.getSharedPreferences(LanShareService.PREFS, Context.MODE_PRIVATE).getBoolean("allow_changes", false);
    }

    private String operationDirectory(JSONObject op, String field) throws Exception {
        if (!op.has(field) || op.isNull(field)) throw new IOException("missing_directory: " + field);
        String encoded = op.getString(field);
        String id = encoded.isEmpty() ? rootDocumentId : decodeDocId(encoded);
        if (id == null || !isWithinTree(id)) throw new SecurityException("invalid_directory");
        if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(documentMetadata(id).mime))
            throw new IOException("not_a_directory");
        return id;
    }

    private static final class DocumentMetadata {
        String name, mime;
        long size;
        int flags;
    }

    private DocumentMetadata documentMetadata(String id) throws Exception {
        try (Cursor c = resolver.query(documentUri(id), new String[]{
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_FLAGS
        }, null, null, null)) {
            if (c == null || !c.moveToFirst()) throw new IOException("document_unavailable");
            DocumentMetadata m = new DocumentMetadata();
            m.name = c.getString(0);
            m.mime = c.getString(1);
            m.size = c.isNull(2) ? -1 : c.getLong(2);
            m.flags = c.getInt(3);
            return m;
        }
    }

    private boolean containsDirectChild(String parentId, String childId, String name) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        try (Cursor c = resolver.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
        }, null, null, null)) {
            if (c == null) throw new IOException("directory_unavailable");
            while (c.moveToNext()) {
                if (childId != null && childId.equals(c.getString(0))) return true;
                if (name != null && name.equalsIgnoreCase(c.getString(1))) return true;
            }
            return false;
        }
    }

    private synchronized JSONObject applyOperation(JSONObject op) throws Exception {
        if (!running || !canModify()) throw new SecurityException("read_only");
        String action = op.optString("op", "");
        String sourceId = decodeDocId(op.optString("doc", ""));
        String name = safeName(op.optString("name", ""));
        Uri result = null;
        if ("mkdir".equals(action)) {
            String parent = operationDirectory(op, "parent");
            if (name == null) throw new IOException("invalid_name");
            if (containsDirectChild(parent, null, name)) throw new IOException("destination_exists");
            result = DocumentsContract.createDocument(resolver, documentUri(parent), DocumentsContract.Document.MIME_TYPE_DIR, name);
            if (result == null) throw new IOException("create_failed");
        } else if ("delete".equals(action) || "rename".equals(action) || "copy".equals(action) || "move".equals(action)) {
            if (sourceId == null || sourceId.equals(rootDocumentId) || !isWithinTree(sourceId))
                throw new SecurityException("invalid_source");
            Uri source = documentUri(sourceId);
            if ("delete".equals(action)) {
                if (!DocumentsContract.deleteDocument(resolver, source)) throw new IOException("delete_failed");
            } else if ("rename".equals(action)) {
                if (name == null) throw new IOException("invalid_name");
                result = DocumentsContract.renameDocument(resolver, source, name);
                if (result == null) throw new IOException("rename_failed");
            } else {
                boolean move = "move".equals(action);
                String destId = operationDirectory(op, "destination");
                String parentId = operationDirectory(op, "sourceParent");
                if (!containsDirectChild(parentId, sourceId, null)) throw new IOException("source_parent_mismatch");
                if (parentId.equals(destId) && move) throw new IOException("source_and_destination_same");
                DocumentMetadata meta = documentMetadata(sourceId);
                if (sourceId.equals(destId) || (DocumentsContract.Document.MIME_TYPE_DIR.equals(meta.mime)
                        && DocumentsContract.isChildDocument(resolver, source, documentUri(destId))))
                    throw new IOException("cannot_move_into_self");
                if (containsDirectChild(destId, null, meta.name)) throw new IOException("destination_exists");
                int flag = move ? DocumentsContract.Document.FLAG_SUPPORTS_MOVE : DocumentsContract.Document.FLAG_SUPPORTS_COPY;
                if ((meta.flags & flag) != 0) {
                    try {
                        result = move
                                ? DocumentsContract.moveDocument(resolver, source, documentUri(parentId), documentUri(destId))
                                : DocumentsContract.copyDocument(resolver, source, documentUri(destId));
                    } catch (UnsupportedOperationException e) {
                        // Provider advertises support but does not implement it. Verify original still exists before fallback.
                        if (!containsDirectChild(parentId, sourceId, null)
                                || containsDirectChild(destId, null, meta.name))
                            throw new IOException("operation_state_uncertain");
                    }
                    if (result == null && (!containsDirectChild(parentId, sourceId, null)
                            || containsDirectChild(destId, null, meta.name)))
                        throw new IOException("operation_state_uncertain");
                }
                if (result == null) {
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(meta.mime))
                        throw new IOException("provider_does_not_support_folder_copy_or_move");
                    if (move && (meta.flags & DocumentsContract.Document.FLAG_SUPPORTS_DELETE) == 0)
                        throw new IOException("source_delete_not_supported");
                    result = copyFileSafely(source, destId, meta);
                    if (move) {
                        // Never remove the original until the complete destination has been verified.
                        if (!running || !canModify()) throw new IOException("copied_but_original_retained_permission_changed");
                        boolean removed;
                        try { removed = DocumentsContract.deleteDocument(resolver, source); }
                        catch (Exception e) { throw new IOException("copied_but_original_delete_failed", e); }
                        if (!removed) throw new IOException("copied_but_original_delete_failed");
                    }
                }
            }
        } else throw new IllegalArgumentException("unsupported_operation");
        JSONObject response = new JSONObject();
        response.put("ok", true);
        if (result != null) response.put("doc", encodeDocId(DocumentsContract.getDocumentId(result)));
        return response;
    }

    private Uri copyFileSafely(Uri source, String destId, DocumentMetadata meta) throws Exception {
        String name = safeName(meta.name);
        if (name == null) throw new IOException("invalid_source_name");
        if (!running || !canModify()) throw new SecurityException("read_only");
        if (containsDirectChild(destId, null, name)) throw new IOException("destination_exists");
        Uri created = DocumentsContract.createDocument(resolver, documentUri(destId),
                meta.mime == null ? "application/octet-stream" : meta.mime, name);
        if (created == null) throw new IOException("create_failed");
        boolean complete = false;
        long copied = 0;
        try {
            try (InputStream in = resolver.openInputStream(source); OutputStream out = resolver.openOutputStream(created, "w")) {
                if (in == null || out == null) throw new IOException("file_unavailable");
                byte[] buffer = new byte[128 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (!running || !canModify()) throw new SecurityException("share_stopped_or_read_only");
                    if (n > 0) { out.write(buffer, 0, n); copied += n; }
                }
                out.flush();
            }
            if (meta.size >= 0 && copied != meta.size) throw new IOException("source_size_changed");
            DocumentMetadata dest = documentMetadata(DocumentsContract.getDocumentId(created));
            if (!name.equals(dest.name) || (dest.size >= 0 && dest.size != copied))
                throw new IOException("destination_verification_failed");
            // Verify readable destination even when a provider does not publish a size.
            try (InputStream in = resolver.openInputStream(created)) {
                if (in == null) throw new IOException("destination_unreadable");
                if (dest.size < 0) {
                    long verified = 0; byte[] buffer = new byte[128 * 1024]; int n;
                    while ((n = in.read(buffer)) != -1) if (n > 0) verified += n;
                    if (verified != copied) throw new IOException("destination_verification_failed");
                }
            }
            complete = true;
            return created;
        } finally {
            if (!complete) try { DocumentsContract.deleteDocument(resolver, created); } catch (Exception ignored) {}
        }
    }

    private static String safeName(String value) {
        if (value == null) return null;
        String name = value.trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.length() > 240 ||
                name.indexOf('/') >= 0 || name.indexOf((char) 92) >= 0 || name.indexOf((char) 0) >= 0) return null;
        return name;
    }

    private static long parseLength(String value) {
        try { long length = Long.parseLong(value == null ? "" : value); return length >= 0 ? length : -1; }
        catch (Exception e) { return -1; }
    }

    private static byte[] readExact(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int n = in.read(data, offset, length - offset);
            if (n < 0) throw new IOException("incomplete_request_body");
            if (n > 0) offset += n;
        }
        return data;
    }

    private static void copyExact(InputStream in, OutputStream out, long length) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long remaining = length;
        while (remaining > 0) {
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (n < 0) throw new IOException("incomplete_upload");
            if (n == 0) continue;
            out.write(buffer, 0, n);
            remaining -= n;
        }
    }

    private JSONObject listChildren(String parentId) throws Exception {
        JSONArray items = new JSONArray();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
        };
        try (Cursor cursor = resolver.query(childrenUri, projection, null, null, null)) {
            if (cursor != null) {
                int idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                int sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
                int dateCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                int count = 0;
                while (cursor.moveToNext() && count++ < 500) {
                    String id = cursor.getString(idCol);
                    String name = nameCol >= 0 ? cursor.getString(nameCol) : "未命名文件";
                    String mime = mimeCol >= 0 ? cursor.getString(mimeCol) : "application/octet-stream";
                    long size = sizeCol >= 0 && !cursor.isNull(sizeCol) ? cursor.getLong(sizeCol) : 0L;
                    long modified = dateCol >= 0 && !cursor.isNull(dateCol) ? cursor.getLong(dateCol) : 0L;
                    JSONObject item = new JSONObject();
                    item.put("name", name == null ? "未命名文件" : name);
                    item.put("doc", encodeDocId(id));
                    item.put("isDirectory", DocumentsContract.Document.MIME_TYPE_DIR.equals(mime));
                    item.put("size", size);
                    item.put("lastModified", modified);
                    items.put(item);
                }
            }
        }
        JSONObject result = new JSONObject();
        result.put("items", items);
        result.put("parent", encodeDocId(parentId));
        result.put("root", parentId.equals(rootDocumentId));
        return result;
    }

    private void download(OutputStream out, String docId) throws Exception {
        Uri uri = documentUri(docId);
        String mime = "application/octet-stream";
        String name = "download.bin";
        try (Cursor cursor = resolver.query(uri, new String[]{
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
                String found = cursor.getString(1);
                if (found != null && !DocumentsContract.Document.MIME_TYPE_DIR.equals(found)) mime = found;
            }
        }
        if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) { writeJson(out, 400, error("directory_not_downloadable")); return; }
        InputStream input = resolver.openInputStream(uri);
        if (input == null) { writeJson(out, 404, error("file_unavailable")); return; }
        String encodedName = URLEncoder.encode(name == null ? "download.bin" : name, "UTF-8").replace("+", "%20");
        String header = "HTTP/1.1 200 OK\r\nContent-Type: " + mime + "\r\n" +
                "Content-Disposition: attachment; filename*=UTF-8''" + encodedName + "\r\n" +
                "Transfer-Encoding: chunked\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        byte[] buffer = new byte[64 * 1024];
        try (InputStream src = input) {
            int n;
            while ((n = src.read(buffer)) != -1) {
                if (n == 0) continue;
                out.write(Integer.toHexString(n).getBytes(StandardCharsets.US_ASCII));
                out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                out.write(buffer, 0, n);
                out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
        }
        out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private Uri documentUri(String documentId) {
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId);
    }

    private boolean isWithinTree(String documentId) {
        if (documentId == null) return false;
        if (rootDocumentId.equals(documentId)) return true;
        try { return DocumentsContract.isChildDocument(resolver, documentUri(rootDocumentId), documentUri(documentId)); }
        catch (Exception e) { return false; }
    }

    private String displayName(Uri uri) {
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) { }
        return "共享文件夹";
    }

    private long availableBytes() {
        try { return new StatFs(Environment.getExternalStorageDirectory().getAbsolutePath()).getAvailableBytes(); }
        catch (Exception e) { return 0L; }
    }

    private static String decodeDocId(String value) {
        if (value == null || value.isEmpty()) return null;
        try { return new String(Base64.decode(value, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING), StandardCharsets.UTF_8); }
        catch (Exception e) { return null; }
    }

    private static String encodeDocId(String value) {
        return Base64.encodeToString(value.getBytes(StandardCharsets.UTF_8), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static JSONObject error(String message) {
        JSONObject j = new JSONObject();
        try { j.put("error", message); } catch (Exception ignored) { }
        return j;
    }

    private static void writeJson(OutputStream out, int status, JSONObject body) throws IOException {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        String reason = status == 200 ? "OK" : status == 201 ? "Created" : status == 400 ? "Bad Request" : status == 401 ? "Unauthorized" :
                status == 403 ? "Forbidden" : status == 404 ? "Not Found" : status == 429 ? "Too Many Requests" :
                status == 413 ? "Payload Too Large" : status == 431 ? "Request Header Fields Too Large" : status == 507 ? "Insufficient Storage" : "Service Unavailable";
        String header = "HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: " + bytes.length + "\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private static String readLine(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int previous = -1;
        while (out.size() < limit) {
            int b = in.read();
            if (b == -1) return out.size() == 0 ? null : out.toString("UTF-8");
            if (previous == '\r' && b == '\n') {
                byte[] data = out.toByteArray();
                int length = data.length;
                if (length > 0 && data[length - 1] == '\r') length--;
                return new String(data, 0, length, StandardCharsets.UTF_8);
            }
            out.write(b);
            previous = b;
        }
        throw new IOException("HTTP line too long");
    }

    private static boolean isLocalAddress(InetAddress address) {
        return address.isSiteLocalAddress() || address.isLinkLocalAddress() || address.isLoopbackAddress();
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] x = a.getBytes(StandardCharsets.UTF_8), y = b.getBytes(StandardCharsets.UTF_8);
        if (x.length != y.length) return false;
        int diff = 0;
        for (int i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
        return diff == 0;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder b = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) b.append(String.format(Locale.US, "%02x", value & 0xff));
        return b.toString();
    }

    @Override public void close() {
        running = false;
        tokens.clear();
        if (udp != null) udp.close();
        if (tcp != null) try { tcp.close(); } catch (IOException ignored) { }
        for (Socket client : clients) try { client.close(); } catch (IOException ignored) { }
        clients.clear();
        workers.shutdownNow();
    }
}
