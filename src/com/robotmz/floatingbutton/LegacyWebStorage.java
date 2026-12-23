package com.robotmz.floatingbutton;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Reads the old file-origin WebView storage once, before an installed app changes origin. */
final class LegacyWebStorage {
    private static final String PREFS = "legacy_web_storage";
    private static final String FIRST_SCAN_COMPLETE = "first_scan_complete";
    private static final String LEGACY_APPS = "legacy_apps";
    private static final String PENDING_APPS = "pending_apps";
    private static final long READ_TIMEOUT_MS = 4_000L;
    private static final int MAX_JSON_CHARS = 1_048_576;
    private static final byte[] INERT_HTML =
            "<!doctype html><meta charset=\"utf-8\"><title></title>"
                    .getBytes(StandardCharsets.UTF_8);
    private static final String READ_STORAGE = "(function(appId,otherIds){try{"
            + "const data=Object.create(null),storage=window.localStorage;"
            + "let chars=0;"
            + "for(let i=0;i<storage.length;i++){"
            + "const key=storage.key(i);if(key===null)continue;"
            + "if(!key.startsWith(appId+'.')&&!key.startsWith(appId+':'))continue;"
            + "if(otherIds.some(id=>key.startsWith(id+'.')||key.startsWith(id+':')))continue;"
            + "const value=storage.getItem(key);if(value===null)continue;"
            + "chars+=key.length+value.length;"
            + "if(chars>" + MAX_JSON_CHARS + ")return null;data[key]=value;}"
            + "const json=JSON.stringify(data);"
            + "return json.length<=" + MAX_JSON_CHARS + "?json:null;"
            + "}catch(error){return null;}})";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> finish(null);
    private final Consumer<String> callback;
    private WebView view;
    private boolean closed;
    private boolean reading;

    static synchronized void initialize(
            Context context, Supplier<List<AppRepository.WebApp>> listApps) {
        SharedPreferences prefs = preferences(context);
        if (prefs.getBoolean(FIRST_SCAN_COMPLETE, false)) return;
        Set<String> pending = new HashSet<>();
        for (AppRepository.WebApp app : listApps.get()) {
            if (app.usedLegacyFileOrigin) pending.add(app.id);
        }
        prefs.edit().putStringSet(LEGACY_APPS, pending).putStringSet(PENDING_APPS, pending)
                .putBoolean(FIRST_SCAN_COMPLETE, true).apply();
    }

    static synchronized boolean needsMigration(Context context, String appId) {
        return preferences(context).getStringSet(PENDING_APPS, Collections.emptySet())
                .contains(appId);
    }

    static synchronized void markMigrated(Context context, String appId) {
        SharedPreferences prefs = preferences(context);
        Set<String> pending = new HashSet<>(
                prefs.getStringSet(PENDING_APPS, Collections.emptySet()));
        if (pending.remove(appId)) prefs.edit().putStringSet(PENDING_APPS, pending).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String readScript(Context context, String appId) {
        // Chromium persisted all file-origin localStorage under one key. Only migrate
        // entries in this app's namespace, avoiding another app's longer dotted ID.
        JSONArray nestedIds = new JSONArray();
        for (String id : preferences(context).getStringSet(LEGACY_APPS, Collections.emptySet())) {
            if (id.startsWith(appId + ".")) nestedIds.put(id);
        }
        return READ_STORAGE + "(" + JSONObject.quote(appId) + "," + nestedIds + ")";
    }

    /** Owns a hidden, bridge-free WebView. All calls and the result run on the UI thread. */
    LegacyWebStorage(Context context, String appId, File entryFile, Consumer<String> callback) {
        this.callback = callback;
        String entryUrl = Uri.fromFile(entryFile).toString();
        String script = readScript(context, appId);
        AtomicBoolean servedInertPage = new AtomicBoolean();
        try {
            view = new WebView(context);
            WebSettings settings = view.getSettings();
            // Enable JavaScript only after verifying that the inert page was served.
            settings.setJavaScriptEnabled(false);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(true);
            settings.setAllowContentAccess(false);
            settings.setAllowFileAccessFromFileURLs(false);
            settings.setAllowUniversalAccessFromFileURLs(false);
            settings.setBlockNetworkLoads(true);
            settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
            view.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(
                        WebView webView, WebResourceRequest request) {
                    return !entryUrl.equals(request.getUrl().toString());
                }

                @Override public WebResourceResponse shouldInterceptRequest(
                        WebView webView, WebResourceRequest request) {
                    if (!request.isForMainFrame() || !"GET".equals(request.getMethod())
                            || !entryUrl.equals(request.getUrl().toString())) {
                        return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                                Collections.emptyMap(), null);
                    }
                    servedInertPage.set(true);
                    return new WebResourceResponse("text/html", "UTF-8",
                            new ByteArrayInputStream(INERT_HTML));
                }

                @Override public void onPageFinished(WebView webView, String url) {
                    if (closed || reading || !entryUrl.equals(url)) return;
                    if (!servedInertPage.get()) {
                        finish(null);
                        return;
                    }
                    reading = true;
                    webView.getSettings().setJavaScriptEnabled(true);
                    webView.evaluateJavascript(script, result -> finish(parse(result)));
                }

                @Override public void onReceivedError(
                        WebView webView, WebResourceRequest request, WebResourceError error) {
                    if (request.isForMainFrame()) finish(null);
                }

                @Override public boolean onRenderProcessGone(
                        WebView webView, RenderProcessGoneDetail detail) {
                    finish(null);
                    return true;
                }
            });
            handler.postDelayed(timeout, READ_TIMEOUT_MS);
            view.loadUrl(entryUrl);
        } catch (RuntimeException error) {
            // Keep even a synchronous setup failure from calling back in the constructor.
            handler.post(() -> finish(null));
        }
    }

    private static String parse(String result) {
        if (result == null || result.length() > 6 * MAX_JSON_CHARS + 2) return null;
        try {
            Object value = new JSONTokener(result).nextValue();
            if (!(value instanceof String)) return null;
            String json = (String) value;
            if (json.length() > MAX_JSON_CHARS) return null;
            new JSONObject(json);
            return json;
        } catch (JSONException error) {
            return null;
        }
    }

    private void finish(String storage) {
        if (closed) return;
        close();
        callback.accept(storage);
    }

    void close() {
        if (closed) return;
        closed = true;
        handler.removeCallbacks(timeout);
        if (view != null) {
            view.destroy();
            view = null;
        }
    }
}
