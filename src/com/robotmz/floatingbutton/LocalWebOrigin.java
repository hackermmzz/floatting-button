package com.robotmz.floatingbutton;

import android.net.Uri;
import android.webkit.MimeTypeMap;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Serves one installed WebApp from an isolated WebView HTTPS origin. */
final class LocalWebOrigin {
    private static final int MAX_INLINE_HTML_BYTES = 2 * 1024 * 1024;
    private static final int MAX_INLINE_SCRIPT_HASHES = 128;
    private static final Pattern INLINE_SCRIPT =
            Pattern.compile("(?is)<script(?=\\s|>)[^>]{0,8192}>(.*?)</script\\s*>");
    private static final Map<String, String> LOCAL_HEADERS = localHeaders(false);
    private static final Map<String, String> WEBSOCKET_HEADERS = localHeaders(true);
    private final File root;
    private final File entryPage;
    private final String host;
    private final Map<String, String> headers;

    private static Map<String, String> localHeaders(boolean cleartextWebSocket) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Security-Policy", "default-src 'self'; "
                    + "script-src 'self' https: 'wasm-unsafe-eval'; script-src-attr 'none'; "
                    + "style-src 'self' https: 'unsafe-inline'; "
                    + "img-src 'self' data: blob: https:; media-src 'self' blob: https:; "
                    + "font-src 'self' data: https:; connect-src 'self' https: wss:"
                    + (cleartextWebSocket ? " ws:" : "") + "; "
                    + "object-src 'none'; frame-src 'none'; frame-ancestors 'none'; "
                    + "base-uri 'none'");
        headers.put("X-Content-Type-Options", "nosniff");
        headers.put("Cross-Origin-Resource-Policy", "same-origin");
        headers.put("Referrer-Policy", "no-referrer");
        headers.put("Cache-Control", "no-store");
        return Collections.unmodifiableMap(headers);
    }

    LocalWebOrigin(File root, String applicationId, File launchDocument,
            boolean cleartextWebSocket) throws IOException {
        this.root = root.getCanonicalFile();
        entryPage = "text/html".equals(mimeType(launchDocument.getName())) ? launchDocument : null;
        host = "app-" + hostId(applicationId) + ".floating-app.invalid";
        headers = cleartextWebSocket ? WEBSOCKET_HEADERS : LOCAL_HEADERS;
    }

    boolean owns(Uri uri) {
        return uri != null && "https".equals(uri.getScheme()) && host.equals(uri.getEncodedAuthority());
    }

    static boolean isWebUrl(Uri uri) {
        return uri != null && uri.getHost() != null
                && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
    }

    String origin() {
        return "https://" + host;
    }

    WebResourceResponse intercept(WebResourceRequest request) {
        Uri uri = request.getUrl();
        if (!owns(uri)) return null;
        String method = request.getMethod();
        boolean isGet = "GET".equals(method);
        if (!isGet && !"POST".equals(method)) return error(405, "Method Not Allowed");
        String path = uri.getPath();
        try {
            File file = PwaManifest.resolveDocument(root, path);
            // A missing POST target is not an SPA route or a backend.
            if (file == null && isGet && request.isForMainFrame() && PwaManifest.isPageRoute(path)) {
                file = entryPage;
            }
            if (file == null) return error(404, "Not Found");
            String type = mimeType(file.getName());
            String encoding = type.startsWith("text/") || type.equals("application/javascript")
                    || type.equals("application/json") || type.equals("application/manifest+json")
                    ? "UTF-8" : null;
            if (type.equals("text/html") && file.length() <= MAX_INLINE_HTML_BYTES) {
                byte[] html = Files.readAllBytes(file.toPath());
                return new WebResourceResponse(type, encoding, 200, "OK",
                        htmlHeaders(html), new ByteArrayInputStream(html));
            }
            return new WebResourceResponse(
                    type, encoding, 200, "OK", headers, new FileInputStream(file));
        } catch (IOException | RuntimeException error) {
            return error(404, "Not Found");
        }
    }

    private Map<String, String> htmlHeaders(byte[] bytes) {
        // Trust inline scripts already present in the installed file, not arbitrary inline code.
        String html = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n").replace('\r', '\n');
        Matcher scripts = INLINE_SCRIPT.matcher(html);
        Set<String> hashes = new LinkedHashSet<>();
        while (hashes.size() < MAX_INLINE_SCRIPT_HASHES && scripts.find()) {
            String script = scripts.group(1);
            if (!script.isEmpty()) {
                String hash = Base64.getEncoder().encodeToString(sha256(script));
                hashes.add("'sha256-" + hash + "'");
            }
        }
        if (hashes.isEmpty()) return headers;
        Map<String, String> htmlHeaders = new HashMap<>(headers);
        String policy = htmlHeaders.get("Content-Security-Policy");
        htmlHeaders.put("Content-Security-Policy", policy.replace("script-src 'self'",
                "script-src 'self' " + String.join(" ", hashes)));
        return htmlHeaders;
    }

    private static WebResourceResponse error(int status, String reason) {
        return new WebResourceResponse("text/plain", "UTF-8", status, reason, LOCAL_HEADERS, null);
    }

    private static String mimeType(String name) {
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        switch (extension) {
            case "js":
            case "mjs":
                return "application/javascript";
            case "json":
                return "application/json";
            case "webmanifest":
                return "application/manifest+json";
            case "wasm":
                return "application/wasm";
            default:
                String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
                return type == null ? "application/octet-stream" : type;
        }
    }

    private static String hostId(String applicationId) {
        byte[] digest = sha256(applicationId);
        char[] label = new char[32];
        String hex = "0123456789abcdef";
        for (int i = 0; i < label.length / 2; i++) {
            label[2 * i] = hex.charAt((digest[i] & 0xff) >>> 4);
            label[2 * i + 1] = hex.charAt(digest[i] & 0xf);
        }
        return new String(label);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
