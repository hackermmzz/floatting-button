package com.robotmz.floatingbutton;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Extracts a zip/tar/tar.gz web app archive into a staging directory. */
final class AppArchive {
    private static final int MAX_FILES = 4_096;
    private static final long MAX_BYTES = 100L * 1024L * 1024L;
    private static final int MAX_DEPTH = 24;
    private static final int BUFFER = 32 * 1024;

    private AppArchive() {}

    static void extract(File archive, String displayName, File destination) throws IOException {
        Kind kind = sniff(archive, displayName);
        try (InputStream input = new FileInputStream(archive)) {
            if (kind == Kind.ZIP) extractZip(input, destination);
            else if (kind == Kind.TAR_GZ) extractTar(new GZIPInputStream(input), destination);
            else extractTar(input, destination);
        }
    }

    static File appRoot(File extracted) throws IOException {
        File[] children = extracted.listFiles(file -> {
            String name = file.getName();
            return !name.startsWith(".") && !"__MACOSX".equals(name);
        });
        if (children != null && children.length == 1 && children[0].isDirectory()
                && looksLikeWebApp(children[0])) {
            return children[0];
        }
        if (looksLikeWebApp(extracted)) return extracted;
        throw new IOException("压缩包里没有 Web 应用（需要 index.html 或 manifest）");
    }

    private static boolean looksLikeWebApp(File directory) {
        return new File(directory, "index.html").isFile()
                || new File(directory, "manifest.json").isFile()
                || new File(directory, "manifest.webmanifest").isFile();
    }

    private enum Kind { ZIP, TAR, TAR_GZ }

    private static Kind sniff(File archive, String displayName) throws IOException {
        String name = displayName == null ? archive.getName() : displayName;
        String lower = name.toLowerCase(Locale.US);
        byte[] head = new byte[8];
        int n;
        try (InputStream input = new FileInputStream(archive)) {
            n = input.read(head);
        }
        if (n >= 4 && head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4) {
            return Kind.ZIP;
        }
        if (n >= 2 && (head[0] & 0xff) == 0x1f && (head[1] & 0xff) == 0x8b) {
            return Kind.TAR_GZ;
        }
        if (lower.endsWith(".zip")) return Kind.ZIP;
        if (lower.endsWith(".tar.gz") || lower.endsWith(".tgz")) return Kind.TAR_GZ;
        if (lower.endsWith(".tar")) return Kind.TAR;
        throw new IOException("仅支持 zip、tar、tar.gz 压缩包");
    }

    private static void extractZip(InputStream input, File destination) throws IOException {
        PathGuard root = PathGuard.of(destination);
        int files = 0;
        long bytes = 0;
        byte[] buffer = new byte[BUFFER];
        try (ZipInputStream zip = new ZipInputStream(input, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++files > MAX_FILES) throw new IOException("压缩包文件过多");
                File target = root.resolve(entry.getName());
                if (entry.isDirectory() || entry.getName().endsWith("/")) {
                    if (!target.mkdirs() && !target.isDirectory()) {
                        throw new IOException("无法创建目录");
                    }
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null && !parent.mkdirs() && !parent.isDirectory()) {
                    throw new IOException("无法创建目录");
                }
                try (FileOutputStream output = new FileOutputStream(target)) {
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        bytes += count;
                        if (bytes > MAX_BYTES) throw new IOException("压缩包大于 100 MiB");
                        output.write(buffer, 0, count);
                    }
                }
            }
        }
    }

    private static void extractTar(InputStream input, File destination) throws IOException {
        PathGuard root = PathGuard.of(destination);
        int files = 0;
        long bytes = 0;
        byte[] header = new byte[512];
        String pendingName = null;
        while (true) {
            readFully(input, header);
            if (isZeroBlock(header)) break;
            if (++files > MAX_FILES) throw new IOException("压缩包文件过多");
            String name = tarName(header);
            if (pendingName != null) {
                name = pendingName;
                pendingName = null;
            }
            long size = tarOctal(header, 124, 12);
            char type = (char) (header[156] & 0xff);
            if (type == 'L' || type == 'K') {
                pendingName = readTarString(input, size);
                skipPadding(input, size);
                continue;
            }
            if (type == 'x' || type == 'g') {
                skipFully(input, size);
                skipPadding(input, size);
                continue;
            }
            File target = root.resolve(name);
            if (type == '5' || name.endsWith("/")) {
                if (!target.mkdirs() && !target.isDirectory()) {
                    throw new IOException("无法创建目录");
                }
                skipFully(input, size);
                skipPadding(input, size);
                continue;
            }
            if (type != '0' && type != 0) {
                skipFully(input, size);
                skipPadding(input, size);
                continue;
            }
            File parent = target.getParentFile();
            if (parent != null && !parent.mkdirs() && !parent.isDirectory()) {
                throw new IOException("无法创建目录");
            }
            try (FileOutputStream output = new FileOutputStream(target)) {
                bytes += copyLimited(input, output, size, bytes);
            }
            skipPadding(input, size);
        }
    }

    private static long copyLimited(InputStream input, OutputStream output, long size, long already)
            throws IOException {
        byte[] buffer = new byte[BUFFER];
        long remaining = size;
        long written = 0;
        while (remaining > 0) {
            int want = (int) Math.min(buffer.length, remaining);
            int count = input.read(buffer, 0, want);
            if (count < 0) throw new EOFException("压缩包已截断");
            if (already + written + count > MAX_BYTES) throw new IOException("压缩包大于 100 MiB");
            output.write(buffer, 0, count);
            remaining -= count;
            written += count;
        }
        return written;
    }

    private static String tarName(byte[] header) throws IOException {
        String name = tarString(header, 0, 100);
        String prefix = tarString(header, 345, 155);
        if (!prefix.isEmpty()) name = prefix + "/" + name;
        if (name.isEmpty()) throw new IOException("压缩包条目无效");
        return name;
    }

    private static String tarString(byte[] header, int offset, int length) {
        int end = offset;
        int limit = offset + length;
        while (end < limit && header[end] != 0) end++;
        return new String(header, offset, end - offset, StandardCharsets.UTF_8).trim();
    }

    private static long tarOctal(byte[] header, int offset, int length) throws IOException {
        if ((header[offset] & 0x80) != 0) throw new IOException("压缩包含超大文件");
        String text = tarString(header, offset, length);
        if (text.isEmpty()) return 0;
        try {
            return Long.parseLong(text, 8);
        } catch (NumberFormatException error) {
            throw new IOException("压缩包大小字段无效", error);
        }
    }

    private static String readTarString(InputStream input, long size) throws IOException {
        if (size < 0 || size > 64 * 1024) throw new IOException("压缩包文件名过长");
        ByteArrayOutputStream names = new ByteArrayOutputStream((int) size);
        copyLimited(input, names, size, 0);
        byte[] raw = names.toByteArray();
        int end = 0;
        while (end < raw.length && raw[end] != 0) end++;
        return new String(raw, 0, end, StandardCharsets.UTF_8);
    }

    private static void skipPadding(InputStream input, long size) throws IOException {
        long pad = (512 - (size % 512)) % 512;
        skipFully(input, pad);
    }

    private static void skipFully(InputStream input, long size) throws IOException {
        long remaining = size;
        while (remaining > 0) {
            long skipped = input.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
                continue;
            }
            if (input.read() < 0) throw new EOFException("压缩包已截断");
            remaining--;
        }
    }

    private static void readFully(InputStream input, byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int count = input.read(buffer, offset, buffer.length - offset);
            if (count < 0) {
                if (offset == 0) throw new EOFException("压缩包已截断");
                throw new IOException("压缩包已截断");
            }
            offset += count;
        }
    }

    private static boolean isZeroBlock(byte[] header) {
        for (byte value : header) {
            if (value != 0) return false;
        }
        return true;
    }

    private static final class PathGuard {
        private final File root;

        private PathGuard(File root) {
            this.root = root;
        }

        static PathGuard of(File destination) throws IOException {
            if (!destination.mkdirs() && !destination.isDirectory()) {
                throw new IOException("无法创建解压目录");
            }
            return new PathGuard(destination.getCanonicalFile());
        }

        File resolve(String raw) throws IOException {
            String name = raw.replace('\\', '/');
            while (name.startsWith("/")) name = name.substring(1);
            if (name.isEmpty() || name.contains("..")) throw new IOException("压缩包路径越界");
            int depth = 0;
            for (String part : name.split("/")) {
                if (part.isEmpty() || ".".equals(part)) continue;
                depth++;
            }
            if (depth > MAX_DEPTH) throw new IOException("压缩包目录层级过深");
            File target = new File(root, name).getCanonicalFile();
            if (!target.getPath().startsWith(root.getPath() + File.separator)
                    && !target.equals(root)) {
                throw new IOException("压缩包路径越界");
            }
            return target;
        }
    }
}
