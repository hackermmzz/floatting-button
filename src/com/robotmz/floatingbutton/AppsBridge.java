package com.robotmz.floatingbutton;

import android.content.Intent;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Installer/list bridge exposed only to the bundled trusted launcher page. */
final class AppsBridge {
    private final WebView webView;
    private final ModulePanel panel;
    private final AppRepository repository;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    AppsBridge(WebView webView, ModulePanel panel, AppRepository repository) {
        this.webView = webView;
        this.panel = panel;
        this.repository = repository;
    }

    @JavascriptInterface public void list(String requestId) {
        if (!valid(requestId)) return;
        executor.execute(() -> {
            JSONObject result = ok();
            try {
                JSONArray apps = repository.listJson();
                for (int i = 0; i < apps.length(); i++) {
                    JSONObject app = apps.optJSONObject(i);
                    if (app != null) {
                        app.put("running", panel.isAppRunning(app.optString("id")));
                    }
                }
                result.put("apps", apps);
            } catch (Throwable error) {
                result = error(error);
            }
            deliver(requestId, result);
        });
    }

    @JavascriptInterface public void install(String requestId, String absolutePath) {
        if (!valid(requestId)) return;
        executor.execute(() -> {
            JSONObject result;
            try {
                AppRepository.WebApp app = repository.installFromPath(absolutePath);
                if (app.upgraded) {
                    String id = app.id;
                    webView.post(() -> {
                        if (!closed.get()) panel.reloadInstalled(id);
                    });
                }
                result = ok();
                result.put("app", app.toJson(true));
                result.put("upgraded", app.upgraded);
            } catch (Throwable error) {
                result = error(error);
            }
            deliver(requestId, result);
        });
    }

    @JavascriptInterface public void uninstall(String requestId, String appId) {
        if (!valid(requestId)) return;
        webView.post(() -> {
            panel.stopApp(appId);
            NotificationBridge.cancelForApp(webView.getContext(), appId);
            executor.execute(() -> {
                JSONObject result;
                try {
                    repository.uninstall(appId);
                    result = ok();
                } catch (Throwable error) {
                    result = error(error);
                }
                deliver(requestId, result);
            });
        });
    }

    @JavascriptInterface public void stop(String requestId, String appId) {
        if (!valid(requestId)) return;
        webView.post(() -> {
            JSONObject result;
            try {
                result = ok();
                result.put("stopped", panel.stopApp(appId));
                NotificationBridge.cancelForApp(webView.getContext(), appId);
            } catch (Throwable error) {
                result = error(error);
            }
            deliver(requestId, result);
        });
    }

    @JavascriptInterface public void reorder(String requestId, String idsJson) {
        if (!valid(requestId)) return;
        executor.execute(() -> {
            JSONObject result;
            try {
                JSONArray requested = new JSONArray(idsJson == null ? "[]" : idsJson);
                List<String> installed = new ArrayList<>();
                for (AppRepository.WebApp app : repository.list()) installed.add(app.id);
                List<String> order = new ArrayList<>();
                for (int i = 0; i < requested.length(); i++) {
                    String id = requested.optString(i, "").trim();
                    if (id.isEmpty() || order.contains(id) || !installed.contains(id)) continue;
                    order.add(id);
                }
                for (String id : installed) {
                    if (!order.contains(id)) order.add(id);
                }
                PanelPreferences.saveAppOrder(webView.getContext(), order);
                result = ok();
                JSONArray apps = repository.listJson();
                for (int i = 0; i < apps.length(); i++) {
                    JSONObject app = apps.optJSONObject(i);
                    if (app != null) {
                        app.put("running", panel.isAppRunning(app.optString("id")));
                    }
                }
                result.put("apps", apps);
            } catch (Throwable error) {
                result = error(error);
            }
            deliver(requestId, result);
        });
    }

    @JavascriptInterface public void chooseInstall() {
        if (closed.get()) return;
        Intent picker = new Intent(webView.getContext(), InstallActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        webView.post(() -> {
            if (closed.get()) return;
            panel.collapse();
            webView.getContext().startActivity(picker);
        });
    }

    @JavascriptInterface public void toast(String message) {
        if (closed.get() || message == null) return;
        String clean = message.replace('\u0000', ' ').trim();
        if (clean.length() == 0) return;
        if (clean.length() > 180) clean = clean.substring(0, 180);
        final String text = clean;
        webView.post(() -> {
            if (!closed.get()) {
                Toast.makeText(
                        webView.getContext().getApplicationContext(),
                        text,
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    @JavascriptInterface public void open(String appId) {
        if (closed.get()) return;
        webView.post(() -> panel.openApp(appId));
    }

    void shutdown() {
        if (!closed.compareAndSet(false, true)) return;
        executor.shutdownNow();
    }

    private boolean valid(String requestId) {
        return !closed.get()
                && requestId != null
                && requestId.matches("[A-Za-z0-9_-]{1,128}");
    }

    private void deliver(String requestId, JSONObject result) {
        if (closed.get()) return;
        String script = "window.__appsBridgeResolve("
                + JSONObject.quote(requestId)
                + ","
                + result.toString()
                + ");";
        webView.post(() -> {
            if (!closed.get()) webView.evaluateJavascript(script, null);
        });
    }

    private static JSONObject ok() {
        JSONObject json = new JSONObject();
        try {
            json.put("ok", true);
        } catch (Throwable ignored) {}
        return json;
    }

    private static JSONObject error(Throwable error) {
        JSONObject json = new JSONObject();
        try {
            json.put("ok", false);
            json.put("error", error.getMessage() == null
                    ? error.getClass().getSimpleName()
                    : error.getMessage());
        } catch (Throwable ignored) {}
        return json;
    }
}
