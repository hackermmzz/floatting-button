package com.robotmz.floatingbutton;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Exposes host capabilities to an installed app's main HTTPS document. */
final class LocalAppBridge {
    private static final String PORT = "__FloatingNativePort";
    private static final int MAX_MESSAGE_CHARS = 256 * 1024;
    private final WebView webView;
    private final Set<String> origins;
    private final Context context;
    private final AppDevicePermissions devicePermissions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService directoryWorker = Executors.newSingleThreadExecutor();
    private volatile DirectorySelection selectedDirectory;
    private Future<?> directoryRead;
    private int documentGeneration;
    private boolean closed;

    static boolean supported() {
        return WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
    }

    LocalAppBridge(WebView webView, LocalWebOrigin origin, String appId, String appDirectory,
            boolean isInteractive, HostBridge host, RootBridge root,
            NotificationBridge notifications, AppDevicePermissions devicePermissions)
            throws IOException, JSONException {
        this.webView = webView;
        origins = Collections.singleton(origin.origin());
        context = webView.getContext().getApplicationContext();
        this.devicePermissions = devicePermissions;
        // Prepare the synchronous metadata before any installed page script runs.
        JSONObject initial = new JSONObject()
                .put("directory", appDirectory)
                .put("lease", host.sessionLease())
                .put("interactive", isInteractive);
        String bootstrap = readAsset(context, "local-app-bridge.js") + "(" + initial + ");\n"
                + readAsset(context, "directory-picker.js");
        WebViewCompat.addWebMessageListener(webView, PORT, origins,
                (view, message, source, mainFrame, reply) -> {
                    if (closed || !mainFrame || !origin.owns(source)) return;
                    String data = message.getData();
                    if (data == null || data.length() > MAX_MESSAGE_CHARS) return;
                    try {
                        JSONObject call = new JSONObject(data);
                        String id = call.optString("id");
                        String value = call.optString("value");
                        switch (call.getString("action")) {
                            case "home":
                                host.home();
                                break;
                            case "exec":
                                root.exec(id, value, call.optInt("timeout"));
                                break;
                            case "notify":
                                notifications.show(id, value);
                                break;
                            case "cancelNotification":
                                notifications.cancel(id, value);
                                break;
                            case "cancelAllNotifications":
                                notifications.cancelAll(id);
                                break;
                            case "storageMigrated":
                                LegacyWebStorage.markMigrated(context, appId);
                                break;
                            case "pickDirectory":
                                chooseDirectory(id, reply);
                                break;
                            case "releaseDirectory":
                                DirectorySelection selected = selectedDirectory;
                                if (selected != null && selected.token.equals(value)) {
                                    selectedDirectory = null;
                                }
                                break;
                            default:
                                break;
                        }
                    } catch (JSONException ignored) {
                        // Ignore unrecognized messages.
                    }
                });
        addStartupScript(bootstrap);
    }

    private static String readAsset(Context context, String asset) throws IOException {
        try (InputStream input = context.getAssets().open(asset);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int size;
            while ((size = input.read(buffer)) != -1) output.write(buffer, 0, size);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void chooseDirectory(String id, JavaScriptReplyProxy reply) {
        if (id.isEmpty() || id.length() > 64) return;
        if (directoryRead != null || selectedDirectory != null) {
            replyDirectory(reply, id, null, "仍在读取上一次选择的文件夹");
            return;
        }
        int generation = documentGeneration;
        devicePermissions.chooseDirectory(uris -> {
            if (closed || generation != documentGeneration) return;
            if (uris == null) {
                replyDirectory(reply, id, null, null);
                return;
            }
            Uri tree = uris[0];
            directoryRead = directoryWorker.submit(() -> readDirectory(tree, generation, id, reply));
        });
    }

    private void readDirectory(Uri tree, int generation, String id, JavaScriptReplyProxy reply) {
        try {
            DirectorySelection selection = DirectorySelection.read(context, tree);
            JSONObject metadata = selection.toJson();
            main.post(() -> {
                if (closed || generation != documentGeneration) return;
                directoryRead = null;
                selectedDirectory = selection;
                if (!replyDirectory(reply, id, metadata, null)) selectedDirectory = null;
            });
        } catch (IOException | JSONException | RuntimeException error) {
            main.post(() -> {
                if (closed || generation != documentGeneration) return;
                directoryRead = null;
                String message = "无法读取所选文件夹";
                replyDirectory(reply, id, null, message);
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
            });
        }
    }

    private static boolean replyDirectory(JavaScriptReplyProxy reply, String id,
            JSONObject selection, String error) {
        try {
            JSONObject response = new JSONObject().put("action", "directoryResult").put("id", id);
            if (selection != null) response.put("selection", selection);
            if (error != null) response.put("error", error);
            reply.postMessage(response.toString());
            return true;
        } catch (JSONException | RuntimeException ignored) {
            return false;
        }
    }

    WebResourceResponse interceptDirectory(WebResourceRequest request) {
        DirectorySelection selection = selectedDirectory;
        return selection == null ? null : selection.intercept(request);
    }

    void resetDirectory() {
        documentGeneration++;
        if (directoryRead != null) directoryRead.cancel(true);
        directoryRead = null;
        selectedDirectory = null;
        devicePermissions.cancelFileChooser();
    }

    void restoreStorage(String snapshot) {
        addStartupScript("(function(){"
                + "if(window!==window.top)return;"
                + "try{var entries=JSON.parse(" + JSONObject.quote(snapshot) + ");"
                + "for(var key of Object.keys(entries)){"
                + "if(localStorage.getItem(key)===null)localStorage.setItem(key,entries[key]);}"
                + "window." + PORT + ".postMessage('{\"action\":\"storageMigrated\"}');"
                + "}catch(e){}})();");
    }

    void close() {
        closed = true;
        resetDirectory();
        directoryWorker.shutdownNow();
        WebViewCompat.removeWebMessageListener(webView, PORT);
    }

    private void addStartupScript(String script) {
        WebViewCompat.addDocumentStartJavaScript(webView, script, origins);
    }
}
