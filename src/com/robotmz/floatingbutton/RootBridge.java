package com.robotmz.floatingbutton;

import android.net.Uri;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Async bridge for trusted local modules. Executes commands through Magisk/KernelSU su. */
final class RootBridge {
    private static final int MAX_COMMAND_CHARS = 16_384;
    private static final String TERMUX_PREFIX = "/data/data/com.termux/files/usr";

    private final WebView webView;
    private final LocalWebOrigin origin;
    private final ExecutorService commandExecutor = Executors.newCachedThreadPool();
    private final ExecutorService ioExecutor = Executors.newCachedThreadPool();
    private final Map<String, Process> running = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    RootBridge(WebView webView, LocalWebOrigin origin) {
        this.webView = webView;
        this.origin = origin;
    }

    void exec(String requestId, String command, int ignoredTimeoutMs) {
        if (closed.get()) return;
        if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,128}")) return;
        if (command == null || command.length() == 0 || command.length() > MAX_COMMAND_CHARS) {
            deliver(requestId, Result.error("command is empty or too long"));
            return;
        }
        commandExecutor.execute(() -> run(requestId, command));
    }

    void shutdown() {
        if (!closed.compareAndSet(false, true)) return;
        for (Process process : running.values()) {
            destroy(process);
        }
        running.clear();
        commandExecutor.shutdownNow();
        ioExecutor.shutdownNow();
    }

    private void run(String requestId, String command) {
        long startedAt = System.nanoTime();
        Process process = null;
        Future<Captured> stdoutFuture = null;
        Future<Captured> stderrFuture = null;
        try {
            // Magisk -M switches out of the app mount namespace so Termux binaries are visible.
            ProcessBuilder builder = new ProcessBuilder("su", "-M", "-c", runner());
            Map<String, String> environment = builder.environment();
            environment.put(
                    "PATH",
                    TERMUX_PREFIX + "/bin:/system/bin:/system/xbin:/vendor/bin:/product/bin");
            environment.put("HOME", "/data/data/com.termux/files/home");
            environment.put("PREFIX", TERMUX_PREFIX);
            environment.put("TMPDIR", TERMUX_PREFIX + "/tmp");
            environment.put("LANG", "C.UTF-8");
            environment.put("TERM", "xterm-256color");

            process = builder.start();
            running.put(requestId, process);
            stdoutFuture = ioExecutor.submit(new StreamReader(process.getInputStream()));
            stderrFuture = ioExecutor.submit(new StreamReader(process.getErrorStream()));

            process.getOutputStream().write(command.getBytes(StandardCharsets.UTF_8));
            process.getOutputStream().write('\n');
            process.getOutputStream().close();

            process.waitFor();
            Captured stdout = readFuture(stdoutFuture);
            Captured stderr = readFuture(stderrFuture);
            int code = process.exitValue();
            deliver(requestId, new Result(
                    code,
                    stdout.text,
                    stderr.text,
                    false,
                    false,
                    false,
                    elapsedMs(startedAt),
                    ""));
        } catch (Throwable error) {
            deliver(requestId, Result.error(error.getClass().getSimpleName() + ": " + error.getMessage()));
        } finally {
            running.remove(requestId);
            if (process != null && process.isAlive()) destroy(process);
        }
    }

    private static String runner() {
        String bin = TERMUX_PREFIX + "/bin/";
        return "export PREFIX='" + TERMUX_PREFIX + "'"
                + " HOME='/data/data/com.termux/files/home'"
                + " TMPDIR='" + TERMUX_PREFIX + "/tmp'"
                + " SHELL='" + bin + "bash'"
                + " PATH='" + bin + ":/system/bin:/system/xbin:/vendor/bin:/product/bin'"
                + " LANG='C.UTF-8' TERM='xterm-256color'; "
                + "exec '" + bin + "bash' --noprofile --norc -s";
    }

    private static long elapsedMs(long startedAt) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
    }

    private Captured readFuture(Future<Captured> future) {
        if (future == null) return new Captured("", false);
        try {
            return future.get();
        } catch (Throwable error) {
            future.cancel(true);
            return new Captured("", true);
        }
    }

    private void deliver(String requestId, Result result) {
        if (closed.get()) return;
        String script = "window.__rootBridgeResolve("
                + JSONObject.quote(requestId)
                + ","
                + result.toJson()
                + ");";
        webView.post(() -> {
            String url = webView.getUrl();
            if (!closed.get() && url != null && origin.owns(Uri.parse(url))) {
                webView.evaluateJavascript(script, null);
            }
        });
    }

    private static void destroy(Process process) {
        try {
            process.destroy();
            if (!process.waitFor(250, TimeUnit.MILLISECONDS)) process.destroyForcibly();
        } catch (Throwable ignored) {
            process.destroyForcibly();
        }
    }

    private static final class StreamReader implements Callable<Captured> {
        private final InputStream stream;

        StreamReader(InputStream stream) {
            this.stream = stream;
        }

        @Override public Captured call() throws Exception {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return new Captured(output.toString(StandardCharsets.UTF_8.name()), false);
        }
    }

    private static final class Captured {
        final String text;
        final boolean truncated;

        Captured(String text, boolean truncated) {
            this.text = text;
            this.truncated = truncated;
        }
    }

    private static final class Result {
        final int code;
        final String stdout;
        final String stderr;
        final boolean timedOut;
        final boolean stdoutTruncated;
        final boolean stderrTruncated;
        final long durationMs;
        final String error;

        Result(int code, String stdout, String stderr, boolean timedOut,
                boolean stdoutTruncated, boolean stderrTruncated, long durationMs, String error) {
            this.code = code;
            this.stdout = stdout;
            this.stderr = stderr;
            this.timedOut = timedOut;
            this.stdoutTruncated = stdoutTruncated;
            this.stderrTruncated = stderrTruncated;
            this.durationMs = durationMs;
            this.error = error;
        }

        static Result error(String message) {
            return new Result(-1, "", "", false, false, false, 0,
                    message == null ? "unknown error" : message);
        }

        String toJson() {
            try {
                JSONObject json = new JSONObject();
                json.put("code", code);
                json.put("exitCode", code);
                json.put("stdout", stdout);
                json.put("stderr", stderr);
                json.put("timedOut", timedOut);
                json.put("stdoutTruncated", stdoutTruncated);
                json.put("stderrTruncated", stderrTruncated);
                json.put("truncated", stdoutTruncated || stderrTruncated);
                json.put("durationMs", durationMs);
                json.put("error", error);
                return json.toString();
            } catch (Throwable ignored) {
                return "{\"code\":-1,\"exitCode\":-1,\"stdout\":\"\",\"stderr\":\"\","
                        + "\"timedOut\":false,\"stdoutTruncated\":false,"
                        + "\"stderrTruncated\":false,\"truncated\":false,"
                        + "\"durationMs\":0,\"error\":\"json error\"}";
            }
        }
    }
}
