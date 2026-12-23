package com.robotmz.floatingbutton;

import android.content.Context;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONObject;

/** Heart-rate and sleep notification layout. */
final class HealthNotificationCard {
    private static final String UNAVAILABLE = "—";

    private HealthNotificationCard() {}

    static RemoteViews createExpanded(Context context, JSONObject card) {
        String heartRate = text(card, "heartRate", 8);
        String sleepRange = text(card, "sleepRange", 32);
        if (heartRate.isEmpty() && sleepRange.isEmpty()) {
            return null;
        }

        RemoteViews expanded = new RemoteViews(
                context.getPackageName(), R.layout.notification_health_expanded);
        expanded.setTextViewText(R.id.notification_health_bpm, available(heartRate));
        expanded.setTextViewText(R.id.notification_health_range, available(sleepRange));

        String measuredAt = text(card, "measuredAt", 24);
        if (!measuredAt.isEmpty()) {
            expanded.setTextViewText(R.id.notification_health_measured_at, "最近测量 " + measuredAt);
            expanded.setViewVisibility(R.id.notification_health_measured_at, View.VISIBLE);
        }
        bind(expanded, R.id.notification_health_average, card, "average", 8);
        bind(expanded, R.id.notification_health_resting, card, "resting", 8);
        bind(expanded, R.id.notification_health_low, card, "low", 8);
        bind(expanded, R.id.notification_health_high, card, "high", 8);
        bind(expanded, R.id.notification_health_score, card, "sleepScore", 8);
        bind(expanded, R.id.notification_health_deep, card, "deep", 24);
        bind(expanded, R.id.notification_health_light, card, "light", 24);

        return expanded;
    }

    private static void bind(RemoteViews view, int id, JSONObject card, String key, int max) {
        view.setTextViewText(id, available(text(card, key, max)));
    }

    private static String available(String text) {
        return text.isEmpty() || "--".equals(text) ? UNAVAILABLE : text;
    }

    private static String text(JSONObject card, String key, int max) {
        String value = card.optString(key, "").replace('\u0000', ' ')
                .replace('\r', ' ').replace('\n', ' ').trim();
        return value.length() <= max ? value : value.substring(0, max);
    }
}
