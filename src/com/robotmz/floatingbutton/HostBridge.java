package com.robotmz.floatingbutton;

import android.os.Process;
import android.util.Log;
import android.webkit.WebView;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;

/** Navigation and session lifetime API for an installed Web application. */
final class HostBridge {
    private static final String LEASE_DIRECTORY = "session-lifetimes";
    private final WebView webView;
    private final ModulePanel panel;
    private File lease;
    private boolean closed;

    HostBridge(WebView webView, ModulePanel panel) {
        this.webView = webView;
        this.panel = panel;
    }

    void home() {
        webView.post(panel::showLauncher);
    }

    /** Called before a new panel can create any sessions. */
    static void clearStaleSessionLeases(File filesDir) {
        File directory = new File(filesDir, LEASE_DIRECTORY);
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        File[] oldLeases = directory.listFiles(
                (parent, name) -> name.matches("lease-[0-9]+\\.lock"));
        if (oldLeases == null) return;
        for (File oldLease : oldLeases) {
            try {
                if (Files.isRegularFile(oldLease.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    Files.deleteIfExists(oldLease.toPath());
                }
            } catch (IOException error) {
                Log.w("FloatingButton", "Cannot remove stale session lifetime file", error);
            }
        }
    }

    /** A root-enabled app can use this file to end its external processes with this session. */
    synchronized String sessionLease() {
        if (closed) return "";
        if (lease != null) return lease.getAbsolutePath();
        File directory = new File(webView.getContext().getFilesDir(), LEASE_DIRECTORY);
        File pending = null;
        try {
            int pid = Process.myPid();
            String stat = new String(Files.readAllBytes(new File("/proc/self/stat").toPath()),
                    StandardCharsets.US_ASCII);
            int commandEnd = stat.lastIndexOf(") ");
            if (commandEnd < 0) throw new IOException("Malformed process status");
            String[] fields = stat.substring(commandEnd + 2).split(" +");
            // After dropping pid and comm, index 19 is /proc stat field 22 (starttime).
            if (fields.length <= 19 || !fields[19].matches("[0-9]+")) {
                throw new IOException("Missing process start time");
            }
            if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
                throw new IOException("Cannot create session lifetime directory");
            }
            pending = File.createTempFile("lease-", ".lock", directory);
            Files.write(pending.toPath(), (pid + " " + fields[19] + "\n")
                    .getBytes(StandardCharsets.US_ASCII));
            lease = pending;
            return lease.getAbsolutePath();
        } catch (IOException | RuntimeException error) {
            if (pending != null) pending.delete();
            Log.w("FloatingButton", "Cannot create session lifetime file", error);
            return "";
        }
    }

    synchronized void close() {
        closed = true;
        if (lease != null && !lease.delete() && lease.exists()) {
            // Invalid contents also tell a watcher that the session has ended.
            try {
                Files.write(lease.toPath(), new byte[0]);
            } catch (IOException error) {
                Log.w("FloatingButton", "Cannot close session lifetime file", error);
            }
        }
        lease = null;
    }
}
