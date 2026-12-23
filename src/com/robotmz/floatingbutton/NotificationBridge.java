package com.robotmz.floatingbutton;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.webkit.WebView;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Notification API scoped to one installed Web application. */
final class NotificationBridge {
    private static final int MAX_CACHED_ENTRIES = 50;
    private static final int MAX_PAYLOAD_CHARS = 32_768;
    private static final int MAX_CARD_ROWS = 6;

    private final Context context;
    private final WebView webView;
    private final LocalWebOrigin origin;
    private final NotificationManager manager;
    private final String appId;
    private final String appName;
    private final String tagPrefix;
    private final String channelId;
    private final Runnable onChanged;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Map<String, Entry> posted = new LinkedHashMap<>(16, 0.75f, true);

    final class Entry {
        final String key;
        final String appId = NotificationBridge.this.appId;
        final String appName = NotificationBridge.this.appName;
        final String title;
        final String summary;
        final boolean ongoing;
        private final JSONObject card;
        private final String text;
        private final String bigText;

        Entry(String localId, JSONObject payload) {
            key = tagPrefix + localId;
            String headline = limited(payload.optString("title", appName), 120);
            title = headline.isEmpty() ? appName : headline;
            text = limited(payload.optString("text"), 300);
            bigText = limited(payload.optString("bigText", text), 2_000);
            card = payload.optJSONObject("card");
            String brief = card == null ? text : limited(card.optString("summary", text), 160);
            summary = brief.isEmpty() ? text : brief;
            ongoing = payload.optBoolean("ongoing", true);
        }

        RemoteViews createDetail() {
            return NotificationBridge.this.createDetail(card, title, text, bigText);
        }

        String detailText() {
            return bigText.isEmpty() ? singleLine(title, text) : bigText;
        }
    }

    NotificationBridge(Context context, WebView webView, LocalWebOrigin origin, String appId, String appName,
            Runnable onChanged) {
        this.context = context.getApplicationContext();
        this.webView = webView;
        this.origin = origin;
        this.appId = appId;
        this.appName = appName;
        this.tagPrefix = "webapp:" + appId + ":";
        this.channelId = "webapp." + appId;
        this.onChanged = onChanged;
        this.manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        createChannel();
    }

    synchronized void show(String requestId, String payloadJson) {
        if (!validRequest(requestId)) return;
        JSONObject result;
        try {
            ensureAvailable();
            if (payloadJson == null || payloadJson.length() > MAX_PAYLOAD_CHARS) {
                throw new IllegalArgumentException("通知内容无效或过长");
            }
            JSONObject payload = new JSONObject(payloadJson);
            String localId = validateLocalId(payload.optString("id", "status"));
            posted.put(localId, new Entry(localId, payload));
            if (posted.size() > MAX_CACHED_ENTRIES) {
                posted.remove(posted.keySet().iterator().next());
            }
            webView.post(onChanged);
            result = ok();
        } catch (Throwable error) {
            result = error(error);
        }
        deliver(requestId, result);
    }

    synchronized void collectEntries(List<Entry> entries) {
        if (!closed.get() && !posted.isEmpty() && isChannelEnabled()) {
            entries.addAll(posted.values());
        }
    }

    private RemoteViews createDetail(JSONObject card, String title, String text, String bigText) {
        RemoteViews detail = null;
        if (card != null) {
            String style = card.optString("style");
            if ("health".equals(style)) detail = HealthNotificationCard.createExpanded(context, card);
            if ("system".equals(style)) detail = SystemNotificationCard.createExpanded(context, card);
            if (detail == null) detail = createMetricsDetail(card, title, text);
        }
        if (detail == null) {
            detail = new RemoteViews(context.getPackageName(), R.layout.notification_host_text_detail);
            detail.setTextViewText(R.id.notification_host_text,
                    bigText.isEmpty() ? singleLine(title, text) : bigText);
        }
        return detail;
    }

    private RemoteViews createMetricsDetail(JSONObject card, String title, String text) {
        String summary = limited(card.optString("summary", text), 160);
        if (summary.isEmpty()) summary = limited(text, 160);
        String packageName = context.getPackageName();
        RemoteViews expanded = new RemoteViews(packageName, R.layout.notification_metrics_card);
        bindCardHeader(expanded, title, summary);
        expanded.removeAllViews(R.id.notification_metric_rows);
        JSONArray rows = card.optJSONArray("rows");
        int count = 0;
        if (rows != null) {
            for (int i = 0; i < rows.length() && count < MAX_CARD_ROWS; i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String label = limited(row.optString("label", ""), 24);
                String value = limited(row.optString("value", ""), 96);
                if (label.isEmpty() || value.isEmpty()) continue;
                RemoteViews rowViews = new RemoteViews(packageName, R.layout.notification_metrics_row);
                rowViews.setTextViewText(R.id.notification_metric_label, label);
                rowViews.setTextViewText(R.id.notification_metric_value, value);
                double progress = row.optDouble("progress", Double.NaN);
                if (Double.isFinite(progress) && progress >= 0 && progress <= 100) {
                    rowViews.setViewVisibility(R.id.notification_metric_progress, View.VISIBLE);
                    rowViews.setProgressBar(
                            R.id.notification_metric_progress, 100, (int) Math.round(progress), false);
                }
                expanded.addView(R.id.notification_metric_rows, rowViews);
                count++;
            }
        }
        return count == 0 ? null : expanded;
    }

    private static String singleLine(String title, String summary) {
        String headline = title.replaceAll("\\s+", " ").trim();
        String detail = summary.replaceAll("\\s+", " ").trim();
        if (detail.isEmpty()) return headline;
        if (detail.startsWith(headline)) return detail;
        return headline + " · " + detail;
    }

    private static void bindCardHeader(RemoteViews views, String title, String summary) {
        views.setTextViewText(R.id.notification_metric_title, title);
        views.setTextViewText(R.id.notification_metric_summary, summary);
        views.setViewVisibility(
                R.id.notification_metric_summary, summary.isEmpty() ? View.GONE : View.VISIBLE);
    }

    synchronized void cancel(String requestId, String localId) {
        if (!validRequest(requestId)) return;
        JSONObject result;
        try {
            localId = validateLocalId(localId);
            if (posted.remove(localId) != null) webView.post(onChanged);
            result = ok();
        } catch (Throwable error) {
            result = error(error);
        }
        deliver(requestId, result);
    }

    synchronized void cancelAll(String requestId) {
        if (!validRequest(requestId)) return;
        if (!posted.isEmpty()) {
            posted.clear();
            webView.post(onChanged);
        }
        deliver(requestId, ok());
    }

    synchronized void shutdown() {
        if (!closed.compareAndSet(false, true)) return;
        posted.clear();
        cancelForApp(context, appId);
    }

    static void cancelForApp(Context context, String appId) {
        NotificationManager manager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null || appId == null) return;
        String prefix = "webapp:" + appId + ":";
        try {
            for (StatusBarNotification active : manager.getActiveNotifications()) {
                String tag = active.getTag();
                if (tag != null && tag.startsWith(prefix)) {
                    manager.cancel(tag, active.getId());
                }
            }
        } catch (Throwable ignored) {
            // Notification state must not block stopping or uninstalling an app.
        }
    }

    private void createChannel() {
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                channelId,
                appName,
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(appName + " Web 应用通知");
        channel.setShowBadge(false);
        channel.enableVibration(false);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
    }

    private void ensureAvailable() {
        if (manager == null) throw new IllegalStateException("通知服务不可用");
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            throw new IllegalStateException("通知权限尚未授予，请先打开悬浮球主程序授权");
        }
        if (!manager.areNotificationsEnabled()) {
            throw new IllegalStateException("系统已关闭本应用通知");
        }
        if (!isChannelEnabled()) {
            webView.post(onChanged);
            throw new IllegalStateException("系统已关闭这个 Web 应用的通知");
        }
    }

    private boolean isChannelEnabled() {
        if (manager == null) return false;
        NotificationChannel channel = manager.getNotificationChannel(channelId);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    private boolean validRequest(String requestId) {
        return !closed.get()
                && requestId != null
                && requestId.matches("[A-Za-z0-9_-]{1,128}");
    }

    private static String validateLocalId(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("非法的通知 id");
        }
        return value;
    }

    private static String limited(String value, int max) {
        if (value == null) return "";
        String clean = value.replace('\u0000', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    private void deliver(String requestId, JSONObject result) {
        if (closed.get()) return;
        String script = "window.__notificationsBridgeResolve("
                + JSONObject.quote(requestId)
                + ","
                + result.toString()
                + ");";
        webView.post(() -> {
            String url = webView.getUrl();
            if (!closed.get() && url != null && origin.owns(Uri.parse(url))) {
                webView.evaluateJavascript(script, null);
            }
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
