package com.robotmz.floatingbutton;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Zip backup of installed Web apps, their WebView data, and launcher order. */
final class BackupArchive {
    static final String MIME_TYPE = "application/zip";
    static final String FILE_NAME = "floating-button-backup.zip";
    private static final String MANIFEST_NAME = "floating-backup.json";
    private static final String FORMAT = "floating-button-backup";
    private static final int VERSION = 1;
    private static final int MAX_FILES = 20_000;
    private static final long MAX_BYTES = 512L * 1024L * 1024L;
    private static final int BUFFER = 32 * 1024;

    private BackupArchive() {}

    static void exportTo(Context context, OutputStream output) throws Exception {
        Context app = context.getApplicationContext();
        JSONObject manifest = new JSONObject()
                .put("format", FORMAT)
                .put("version", VERSION)
                .put("createdAt", System.currentTimeMillis())
                .put("order", new JSONArray(PanelPreferences.appOrder(app)));
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            zip.setLevel(6);
            putText(zip, MANIFEST_NAME, manifest.toString());
            File webapps = new File(app.getFilesDir(), "webapps");
            if (webapps.isDirectory()) addTree(zip, webapps, "webapps");
            File webview = webViewDirectory(app);
            if (webview.isDirectory()) addTree(zip, webview, "webview");
        }
    }

    static void importFrom(Context context, InputStream input) throws Exception {
        Context app = context.getApplicationContext();
        File stage = new File(app.getCacheDir(), "backup-restore-" + System.nanoTime());
        if (!stage.mkdirs()) throw new IOException("无法创建恢复暂存目录");
        try {
            extract(input, stage);
            File manifestFile = new File(stage, MANIFEST_NAME);
            if (!manifestFile.isFile()) throw new IOException("不是悬浮球备份文件");
            JSONObject manifest = new JSONObject(readText(manifestFile));
            if (!FORMAT.equals(manifest.optString("format"))) {
                throw new IOException("备份格式无法识别");
            }
            List<String> order = readOrder(manifest.optJSONArray("order"));
            File stagedApps = new File(stage, "webapps");
            File webapps = new File(app.getFilesDir(), "webapps");
            replaceDirectory(stagedApps.isDirectory() ? stagedApps : emptyDirectory(stage, "empty-webapps"),
                    webapps);
            File stagedView = new File(stage, "webview");
            if (stagedView.isDirectory()) {
                replaceDirectory(stagedView, webViewDirectory(app));
            }
            PanelPreferences.saveAppOrder(app, order);
        } finally {
            deleteTree(stage);
        }
    }

    static File webViewDirectory(Context context) {
        return new File(context.getApplicationInfo().dataDir, "app_webview");
    }

    private static void extract(InputStream input, File stage) throws IOException {
        Path root = stage.getCanonicalFile().toPath();
        int files = 0;
        long bytes = 0;
        byte[] buffer = new byte[BUFFER];
        try (ZipInputStream zip = new ZipInputStream(input, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++files > MAX_FILES) throw new IOException("备份文件过多");
                String name = safeZipName(entry.getName());
                Path target = root.resolve(name).normalize();
                if (!target.startsWith(root)) throw new IOException("备份路径越界");
                if (entry.isDirectory() || name.endsWith("/")) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (FileOutputStream output = new FileOutputStream(target.toFile())) {
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        bytes += count;
                        if (bytes > MAX_BYTES) throw new IOException("备份大于 512 MiB");
                        output.write(buffer, 0, count);
                    }
                }
            }
        }
    }

    private static String safeZipName(String raw) throws IOException {
        if (raw == null) throw new IOException("备份条目无效");
        String name = raw.replace('\\', '/');
        while (name.startsWith("/")) name = name.substring(1);
        if (name.isEmpty() || name.contains("..") || name.startsWith("META-INF/")) {
            throw new IOException("备份条目无效: " + raw);
        }
        if (MANIFEST_NAME.equals(name)
                || name.startsWith("webapps/")
                || name.equals("webapps")
                || name.startsWith("webview/")
                || name.equals("webview")) {
            return name;
        }
        throw new IOException("备份包含未知内容: " + name);
    }

    private static List<String> readOrder(JSONArray array) {
        List<String> order = new ArrayList<>();
        if (array == null) return order;
        for (int i = 0; i < array.length(); i++) {
            String id = array.optString(i, "").trim();
            if (!id.isEmpty() && !order.contains(id)) order.add(id);
        }
        return order;
    }

    private static void replaceDirectory(File source, File destination) throws IOException {
        File parent = destination.getParentFile();
        if (parent == null) throw new IOException("无法替换 " + destination);
        File backup = new File(parent, destination.getName() + ".old-" + System.nanoTime());
        if (destination.exists() && !destination.renameTo(backup)) {
            deleteTree(destination);
        }
        try {
            Files.createDirectories(parent.toPath());
            if (!source.renameTo(destination)) {
                Files.move(source.toPath(), destination.toPath());
            }
        } catch (IOException error) {
            if (backup.exists() && !destination.exists()) backup.renameTo(destination);
            throw error;
        }
        if (backup.exists()) deleteTree(backup);
    }

    private static File emptyDirectory(File parent, String name) throws IOException {
        File empty = new File(parent, name);
        if (!empty.mkdirs() && !empty.isDirectory()) throw new IOException("无法创建空目录");
        return empty;
    }

    private static void addTree(ZipOutputStream zip, File file, String path) throws IOException {
        if (shouldSkip(file.getName())) return;
        if (file.isDirectory()) {
            ZipEntry directory = new ZipEntry(path.endsWith("/") ? path : path + "/");
            zip.putNextEntry(directory);
            zip.closeEntry();
            File[] children = file.listFiles();
            if (children == null) return;
            java.util.Arrays.sort(children, Comparator.comparing(File::getName));
            for (File child : children) {
                addTree(zip, child, path + "/" + child.getName());
            }
            return;
        }
        ZipEntry entry = new ZipEntry(path);
        zip.putNextEntry(entry);
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[BUFFER];
            int count;
            while ((count = input.read(buffer)) != -1) zip.write(buffer, 0, count);
        } catch (IOException ignored) {
            // Chromium lock files can be busy; skip them rather than fail the backup.
        }
        zip.closeEntry();
    }

    private static void putText(ZipOutputStream zip, String name, String text) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zip.putNextEntry(entry);
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static boolean shouldSkip(String name) {
        return "lock".equals(name)
                || "SingletonLock".equals(name)
                || "SingletonCookie".equals(name)
                || "SingletonSocket".equals(name)
                || name.endsWith(".lock");
    }

    private static String readText(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void deleteTree(File directory) throws IOException {
        Path root = directory.toPath();
        if (!Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error)
                    throws IOException {
                if (error != null) throw error;
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
