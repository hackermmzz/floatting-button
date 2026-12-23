package com.robotmz.floatingbutton;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Managed directory repository for installed local Web applications. */
final class AppRepository {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern PWA_ID = Pattern.compile("pwa~[0-9a-f]{60}");
    private static final int MAX_ICON_BYTES = 2 * 1024 * 1024;
    private static final int MAX_TREE_FILES = 4_096;
    private static final long MAX_TREE_BYTES = 100L * 1024L * 1024L;
    private static final int MAX_TREE_DEPTH = 24;
    private static final String TERMUX_BIN = "/data/data/com.termux/files/usr/bin/";

    private final Context context;
    private final File root;

    AppRepository(Context context) {
        this.context = context.getApplicationContext();
        root = new File(context.getFilesDir(), "webapps");
        if (!root.exists() && !root.mkdirs()) {
            throw new IllegalStateException("cannot create " + root);
        }
    }

    synchronized List<WebApp> list() {
        File[] children = root.listFiles(File::isDirectory);
        if (children == null) return Collections.emptyList();
        List<WebApp> apps = new ArrayList<>();
        for (File child : children) {
            if (child.getName().startsWith(".")) continue;
            try {
                apps.add(readApp(child));
            } catch (Throwable ignored) {
                // An incomplete directory is not an installed app.
            }
        }
        List<String> order = PanelPreferences.appOrder(context);
        apps.sort(Comparator
                .comparingInt((WebApp app) -> {
                    int index = order.indexOf(app.id);
                    return index < 0 ? Integer.MAX_VALUE : index;
                })
                .thenComparing(app -> app.name));
        return apps;
    }

    synchronized WebApp find(String id) throws Exception {
        validateId(id);
        File directory = checkedChild(id);
        if (!directory.isDirectory()) throw new IOException("应用不存在: " + id);
        return readApp(directory);
    }

    synchronized WebApp installFromPath(String sourcePath) throws Exception {
        String source = normalizeSource(sourcePath);
        File stage = checkedChild(".install-" + UUID.randomUUID());
        if (!stage.mkdir()) throw new IOException("无法创建安装暂存目录");
        try {
            copyAsRoot(source, stage);
            return commitStage(stage, source);
        } finally {
            if (stage.exists()) deleteTree(stage);
        }
    }

    synchronized WebApp installFromTree(Uri treeUri) throws Exception {
        if (treeUri == null || !ContentResolver.SCHEME_CONTENT.equals(treeUri.getScheme())) {
            throw new IOException("请选择有效的项目文件夹");
        }
        File stage = checkedChild(".install-" + UUID.randomUUID());
        if (!stage.mkdir()) throw new IOException("无法创建安装暂存目录");
        try {
            copyDocumentTree(treeUri, stage);
            return commitStage(stage, treeUri.toString());
        } finally {
            if (stage.exists()) deleteTree(stage);
        }
    }

    synchronized WebApp installFromArchive(Uri archiveUri) throws Exception {
        if (archiveUri == null) throw new IOException("请选择压缩包");
        File extractDir = checkedChild(".extract-" + UUID.randomUUID());
        File archiveCopy = File.createTempFile("webapp-", ".bin", context.getCacheDir());
        try {
            String displayName = archiveDisplayName(archiveUri);
            try (InputStream input = context.getContentResolver().openInputStream(archiveUri);
                 FileOutputStream output = new FileOutputStream(archiveCopy)) {
                if (input == null) throw new IOException("无法读取压缩包");
                byte[] buffer = new byte[16 * 1024];
                long bytes = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    bytes += count;
                    if (bytes > MAX_TREE_BYTES) throw new IOException("压缩包大于 100 MiB");
                    output.write(buffer, 0, count);
                }
            }
            AppArchive.extract(archiveCopy, displayName, extractDir);
            File root = AppArchive.appRoot(extractDir);
            return commitStage(root, archiveUri.toString());
        } finally {
            if (!archiveCopy.delete() && archiveCopy.exists()) archiveCopy.deleteOnExit();
            if (extractDir.exists()) deleteTree(extractDir);
        }
    }

    private String archiveDisplayName(Uri uri) {
        String name = uri.getLastPathSegment();
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(
                    uri, new String[] { DocumentsContract.Document.COLUMN_DISPLAY_NAME },
                    null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String display = cursor.getString(0);
                if (display != null && !display.isEmpty()) name = display;
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return name == null ? "archive" : name;
    }

    synchronized void uninstall(String id) throws Exception {
        validateId(id);
        File target = checkedChild(id);
        if (!target.isDirectory()) throw new IOException("应用不存在: " + id);
        deleteTree(target);
        PanelPreferences.removeAppId(context, id);
    }

    synchronized JSONArray listJson() {
        JSONArray array = new JSONArray();
        for (WebApp app : list()) array.put(app.toJson(true));
        return array;
    }

    private WebApp commitStage(File stage, String source) throws Exception {
        PwaManifest manifest = manifestOf(stage);
        File existingDir = findExistingDirectory(manifest);
        String id = existingDir != null
                ? existingDir.getName()
                : pwaId(manifest.stableKey());
        validateId(id);
        File target = checkedChild(id);
        boolean upgraded = target.exists();
        if (!upgraded) {
            moveStage(stage, target);
            WebApp installed = readApp(target);
            PanelPreferences.appendAppId(context, installed.id);
            return installed;
        }
        if (!target.isDirectory()) throw new IOException("无法更新应用: " + manifest.name);
        File backup = checkedChild(".upgrade-" + UUID.randomUUID());
        if (!target.renameTo(backup)) {
            throw new IOException("无法替换已安装的应用: " + manifest.name);
        }
        try {
            moveStage(stage, target);
            WebApp installed = readApp(target);
            installed.upgraded = true;
            try {
                deleteTree(backup);
            } catch (IOException ignored) {
                // The new copy is already in place.
            }
            return installed;
        } catch (Exception error) {
            if (target.exists()) {
                try {
                    deleteTree(target);
                } catch (IOException ignored) {
                    // Restoring the previous copy is the recovery that matters.
                }
            }
            if (!backup.renameTo(target)) {
                throw new IOException("升级失败，且旧版本未能恢复: " + manifest.name, error);
            }
            if (error instanceof IOException) throw (IOException) error;
            throw new IOException("升级失败: " + manifest.name, error);
        }
    }

    private static void moveStage(File stage, File target) throws IOException {
        if (!stage.renameTo(target)) Files.move(stage.toPath(), target.toPath());
    }

    private void copyDocumentTree(Uri treeUri, File stage) throws Exception {
        String rootDocumentId;
        try {
            rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (Throwable error) {
            throw new IOException("所选位置不是文件夹", error);
        }
        CopyBudget budget = new CopyBudget();
        copyDocumentChildren(treeUri, rootDocumentId, stage, budget, 0);
    }

    private void copyDocumentChildren(Uri treeUri, String parentId, File destination,
            CopyBudget budget, int depth) throws Exception {
        if (depth > MAX_TREE_DEPTH) throw new IOException("项目目录层级过深");
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        ContentResolver resolver = context.getContentResolver();
        try (Cursor cursor = resolver.query(children, projection, null, null, null)) {
            if (cursor == null) throw new IOException("无法读取所选文件夹");
            int idColumn = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameColumn = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int typeColumn = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_MIME_TYPE);
            while (cursor.moveToNext()) {
                if (++budget.files > MAX_TREE_FILES) throw new IOException("项目文件过多");
                String documentId = cursor.getString(idColumn);
                String name = cursor.getString(nameColumn);
                String type = cursor.getString(typeColumn);
                File target = safeDocumentChild(destination, name);
                if (target.exists()) throw new IOException("项目存在重名文件: " + name);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(type)) {
                    if (!target.mkdir()) throw new IOException("无法创建目录: " + name);
                    copyDocumentChildren(treeUri, documentId, target, budget, depth + 1);
                    continue;
                }
                Uri document = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId);
                try (InputStream input = resolver.openInputStream(document);
                     FileOutputStream output = new FileOutputStream(target)) {
                    if (input == null) throw new IOException("无法读取文件: " + name);
                    byte[] buffer = new byte[16 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        budget.bytes += count;
                        if (budget.bytes > MAX_TREE_BYTES) throw new IOException("项目大于 100 MiB");
                        output.write(buffer, 0, count);
                    }
                }
            }
        }
    }

    private static File safeDocumentChild(File directory, String name) throws Exception {
        if (name == null || name.length() == 0 || ".".equals(name) || "..".equals(name)
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.indexOf('\u0000') >= 0) {
            throw new IOException("文件名无效");
        }
        File child = new File(directory, name).getCanonicalFile();
        if (!directory.getCanonicalFile().equals(child.getParentFile())) {
            throw new IOException("文件路径越界: " + name);
        }
        return child;
    }

    private void copyAsRoot(String source, File stage) throws Exception {
        int uid = context.getApplicationInfo().uid;
        String destination = stage.getCanonicalPath();
        String command = "set -e; SRC=" + quote(source) + "; DST=" + quote(destination) + "; "
                + "test -d \"$SRC\"; "
                // Do not preserve Termux SELinux labels. New target files must inherit
                // the floating app's private-directory category from DST.
                + TERMUX_BIN + "cp -R \"$SRC\"/. \"$DST\"/; "
                + TERMUX_BIN + "find \"$DST\" -type l -delete; "
                + TERMUX_BIN + "chown -R " + uid + ":" + uid + " \"$DST\"; "
                + TERMUX_BIN + "chmod -R u+rwX,go-rwx \"$DST\"; "
                + "/system/bin/restorecon -RF \"$DST\"";
        Process process = new ProcessBuilder("su", "-M", "-c", command)
                .redirectErrorStream(true)
                .start();
        String output = readAll(process.getInputStream());
        int code = process.waitFor();
        if (code != 0) throw new IOException("复制失败 (" + code + ")\n" + output.trim());
    }

    private WebApp readApp(File directory) throws Exception {
        PwaManifest app = manifestOf(directory);
        String id = directory.getName();
        validateId(id);
        String icon = app.icon == null ? "" : app.icon.getName();
        String iconData = app.icon == null ? "" : dataUri(app.icon);
        return new WebApp(id, app.name, app.launchPath, icon, iconData, directory,
                app.cleartextWebSocket);
    }

    private PwaManifest manifestOf(File directory) throws Exception {
        File manifestFile = PwaManifest.find(directory);
        JSONObject manifest = manifestFile == null ? new JSONObject()
                : new JSONObject(readText(manifestFile));
        return PwaManifest.read(directory, manifestFile, manifest);
    }

    private File findExistingDirectory(PwaManifest incoming) throws Exception {
        String key = incoming.stableKey();
        File[] children = root.listFiles(File::isDirectory);
        if (children == null) return null;
        for (File child : children) {
            if (child.getName().startsWith(".")) continue;
            try {
                if (key.equals(manifestOf(child).stableKey())) return child;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String pwaId(String key) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(key.getBytes(StandardCharsets.UTF_8));
        StringBuilder id = new StringBuilder("pwa~");
        String hex = "0123456789abcdef";
        for (int i = 0; i < 30; i++) {
            id.append(hex.charAt((hash[i] & 0xff) >>> 4));
            id.append(hex.charAt(hash[i] & 0xf));
        }
        return id.toString();
    }

    private File checkedChild(String name) throws Exception {
        File child = new File(root, name).getCanonicalFile();
        String base = root.getCanonicalPath() + File.separator;
        if (!child.getPath().startsWith(base)) throw new IOException("路径越界");
        return child;
    }

    private static String normalizeSource(String value) throws IOException {
        if (value == null) throw new IOException("请输入应用目录");
        String path = value.trim();
        if (!new File(path).isAbsolute()) throw new IOException("必须使用绝对路径");
        path = new File(path).toPath().normalize().toString();
        String[] broad = {"/", "/data", "/data/data", "/data/user", "/sdcard", "/storage"};
        for (String blocked : broad) {
            if (blocked.equals(path)) throw new IOException("目录范围过大: " + path);
        }
        return path;
    }

    private static void validateId(String id) throws IOException {
        if (id == null || id.startsWith(".")
                || (!ID.matcher(id).matches() && !PWA_ID.matcher(id).matches())) {
            throw new IOException("非法的应用 id: " + id);
        }
    }

    private static String dataUri(File file) throws Exception {
        long length = file.length();
        if (length <= 0 || length > MAX_ICON_BYTES) return "";
        byte[] bytes = Files.readAllBytes(file.toPath());
        String mime = sniffIconMime(file.getName(), bytes);
        if (mime.startsWith("image/x-icon") || mime.equals("image/vnd.microsoft.icon")
                || mime.equals("image/bmp")) {
            byte[] png = rasterToPng(bytes);
            if (png != null) {
                bytes = png;
                mime = "image/png";
            }
        }
        if (!mime.startsWith("image/")) return "";
        String charset = mime.equals("image/svg+xml") ? ";charset=utf-8" : "";
        return "data:" + mime + charset + ";base64," + Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    private static String sniffIconMime(String name, byte[] bytes) {
        if (bytes.length >= 8
                && bytes[0] == (byte) 0x89 && bytes[1] == 0x50
                && bytes[2] == 0x4E && bytes[3] == 0x47) {
            return "image/png";
        }
        if (bytes.length >= 3
                && (bytes[0] & 0xff) == 0xFF && (bytes[1] & 0xff) == 0xD8
                && (bytes[2] & 0xff) == 0xFF) {
            return "image/jpeg";
        }
        if (bytes.length >= 6
                && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F') {
            return "image/gif";
        }
        if (bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return "image/webp";
        }
        if (bytes.length >= 4
                && bytes[0] == 0 && bytes[1] == 0 && bytes[2] == 1 && bytes[3] == 0) {
            return "image/x-icon";
        }
        if (bytes.length >= 2 && bytes[0] == 'B' && bytes[1] == 'M') {
            return "image/bmp";
        }
        int probe = Math.min(bytes.length, 512);
        String head = new String(bytes, 0, probe, StandardCharsets.UTF_8).trim();
        if (head.startsWith("<svg") || head.startsWith("<?xml") && head.contains("<svg")) {
            return "image/svg+xml";
        }
        String lower = name == null ? "" : name.toLowerCase();
        int dot = lower.lastIndexOf('.');
        String ext = dot >= 0 ? lower.substring(dot + 1) : "";
        if ("png".equals(ext)) return "image/png";
        if ("jpg".equals(ext) || "jpeg".equals(ext)) return "image/jpeg";
        if ("gif".equals(ext)) return "image/gif";
        if ("webp".equals(ext)) return "image/webp";
        if ("svg".equals(ext)) return "image/svg+xml";
        if ("ico".equals(ext)) return "image/x-icon";
        if ("bmp".equals(ext)) return "image/bmp";
        return "application/octet-stream";
    }

    private static byte[] rasterToPng(byte[] bytes) {
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (bitmap == null) return null;
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        boolean ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, png);
        bitmap.recycle();
        return ok ? png.toByteArray() : null;
    }

    private static String readText(File file) throws Exception {
        if (!file.isFile()) throw new IOException("缺少 " + file.getName());
        return readAll(new FileInputStream(file));
    }

    private static String readAll(InputStream input) throws Exception {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString("UTF-8");
        }
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    private static void deleteTree(File directory) throws IOException {
        Path rootPath = directory.toPath();
        if (!Files.exists(rootPath)) return;
        Files.walkFileTree(rootPath, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static final class WebApp {
        final String id;
        final String name;
        final String icon;
        final String iconData;
        final File directory;
        final boolean usedLegacyFileOrigin;
        final String launchPath;
        final boolean cleartextWebSocket;
        boolean upgraded;

        WebApp(String id, String name, String launchPath, String icon, String iconData,
                File directory, boolean cleartextWebSocket) {
            this.id = id;
            this.name = name;
            this.icon = icon;
            this.iconData = iconData;
            this.directory = directory;
            this.usedLegacyFileOrigin = !PWA_ID.matcher(id).matches();
            this.launchPath = launchPath;
            this.cleartextWebSocket = cleartextWebSocket;
        }

        File entryFile() throws IOException {
            File entry = PwaManifest.resolveLaunchDocument(directory, URI.create(launchPath).getPath());
            if (entry == null) throw new IOException("入口文件不存在");
            return entry;
        }

        JSONObject toJson(boolean includeIcon) {
            JSONObject json = new JSONObject();
            try {
                json.put("id", id);
                json.put("name", name);
                json.put("entry", launchPath);
                json.put("icon", includeIcon ? iconData : icon);
                JSONArray capabilities = new JSONArray();
                capabilities.put("network").put("root.exec").put("notifications");
                json.put("permissions", capabilities);
            } catch (Throwable ignored) {
                // Values were already validated.
            }
            return json;
        }
    }

    private static final class CopyBudget {
        int files;
        long bytes;
    }
}
