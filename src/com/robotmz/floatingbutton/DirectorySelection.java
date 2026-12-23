package com.robotmz.floatingbutton;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** The files exposed by one user-selected document tree. */
final class DirectorySelection {
    private static final String[] ROOT_COLUMNS = {Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE};
    private static final String[] CHILD_COLUMNS = {Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS};
    private static final Map<String, String> HEADERS;

    static {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("Content-Disposition", "attachment");
        headers.put("Content-Security-Policy", "sandbox; default-src 'none'");
        headers.put("Cross-Origin-Resource-Policy", "same-origin");
        headers.put("X-Content-Type-Options", "nosniff");
        HEADERS = Collections.unmodifiableMap(headers);
    }

    final String token = UUID.randomUUID().toString();
    private final String urlPrefix = "/.floating-directory/" + token + "/";
    private final ContentResolver resolver;
    private final Map<String, SelectedFile> files = new LinkedHashMap<>();

    private DirectorySelection(ContentResolver resolver) {
        this.resolver = resolver;
    }

    static DirectorySelection read(Context context, Uri tree) throws IOException {
        if (tree == null || !ContentResolver.SCHEME_CONTENT.equals(tree.getScheme())
                || tree.getAuthority() == null || !DocumentsContract.isTreeUri(tree)
                || tree.getPathSegments().size() != 2) {
            throw new IOException("所选位置不是文件夹");
        }
        DirectorySelection selection = new DirectorySelection(
                context.getApplicationContext().getContentResolver());
        try {
            selection.readTree(tree);
        } catch (RuntimeException error) {
            throw new IOException("无法读取所选文件夹", error);
        }
        return selection;
    }

    private void readTree(Uri tree) throws IOException {
        checkCanceled();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId);
        String rootName;
        try (Cursor cursor = resolver.query(root, ROOT_COLUMNS, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()
                    || !Document.MIME_TYPE_DIR.equals(cursor.getString(1))) {
                throw new IOException("所选位置不是文件夹");
            }
            rootName = name(cursor.getString(0));
        }

        ArrayDeque<Folder> remaining = new ArrayDeque<>();
        remaining.add(new Folder(rootId, rootName, null));
        long selectedAt = System.currentTimeMillis();
        while (!remaining.isEmpty()) {
            checkCanceled();
            Folder folder = remaining.removeFirst();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder.id);
            try (Cursor cursor = resolver.query(children, CHILD_COLUMNS, null, null, null)) {
                if (cursor == null) throw new IOException("无法列出所选文件夹");
                while (cursor.moveToNext()) {
                    checkCanceled();
                    String id = cursor.getString(0);
                    String path = folder.path + "/" + name(cursor.getString(1));
                    String type = cursor.getString(2);
                    if (Document.MIME_TYPE_DIR.equals(type)) {
                        for (Folder ancestor = folder; ancestor != null; ancestor = ancestor.parent) {
                            if (ancestor.id.equals(id)) throw new IOException("所选文件夹包含循环目录");
                        }
                        remaining.add(new Folder(id, path, folder));
                    } else if ((cursor.getInt(4) & Document.FLAG_VIRTUAL_DOCUMENT) == 0) {
                        Uri file = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                        long modified = cursor.getLong(3);
                        files.put(urlPrefix + files.size(), new SelectedFile(file, path,
                                type == null ? "" : type, modified > 0 ? modified : selectedAt));
                    }
                }
            }
        }
    }

    JSONObject toJson() throws JSONException {
        JSONArray manifest = new JSONArray();
        for (Map.Entry<String, SelectedFile> entry : files.entrySet()) {
            SelectedFile file = entry.getValue();
            manifest.put(new JSONObject().put("path", file.path).put("url", entry.getKey())
                    .put("type", file.type).put("lastModified", file.lastModified));
        }
        return new JSONObject().put("token", token).put("files", manifest);
    }

    /** The caller verifies the WebView's origin before calling this method. */
    WebResourceResponse intercept(WebResourceRequest request) {
        String path = request.getUrl().getEncodedPath();
        if (path == null || !path.startsWith(urlPrefix)) return null;
        SelectedFile file = files.get(path);
        if (file == null || request.isForMainFrame() || !"GET".equals(request.getMethod())) {
            return response(404, "Not Found", null);
        }
        try {
            InputStream input = resolver.openInputStream(file.uri);
            return input == null ? response(404, "Not Found", null) : response(200, "OK", input);
        } catch (IOException | RuntimeException error) {
            return response(404, "Not Found", null);
        }
    }

    private static WebResourceResponse response(int status, String reason, InputStream input) {
        return new WebResourceResponse("application/octet-stream", null, status, reason, HEADERS, input);
    }

    private static String name(String displayName) throws IOException {
        if (displayName == null || displayName.isEmpty() || ".".equals(displayName)
                || "..".equals(displayName) || displayName.indexOf('/') >= 0
                || displayName.indexOf('\\') >= 0 || displayName.indexOf('\0') >= 0) {
            throw new IOException("文件夹包含无效的文件名");
        }
        return displayName;
    }

    private static void checkCanceled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消读取文件夹");
    }

    private static final class Folder {
        final String id;
        final String path;
        final Folder parent;

        Folder(String id, String path, Folder parent) {
            this.id = id;
            this.path = path;
            this.parent = parent;
        }
    }

    private static final class SelectedFile {
        final Uri uri;
        final String path;
        final String type;
        final long lastModified;

        SelectedFile(Uri uri, String path, String type, long lastModified) {
            this.uri = uri;
            this.path = path;
            this.type = type;
            this.lastModified = lastModified;
        }
    }
}
