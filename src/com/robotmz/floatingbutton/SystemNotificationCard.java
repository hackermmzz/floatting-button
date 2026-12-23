package com.robotmz.floatingbutton;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONObject;

/** Expanded view for the system monitor notification. */
final class SystemNotificationCard {
    private SystemNotificationCard() {}

    static RemoteViews createExpanded(Context context, JSONObject card) {
        JSONObject cpu = card.optJSONObject("cpu");
        JSONObject gpu = card.optJSONObject("gpu");
        if (cpu == null || gpu == null) return null;

        String packageName = context.getPackageName();
        RemoteViews expanded = new RemoteViews(packageName, R.layout.notification_system_card);
        expanded.removeAllViews(R.id.notification_system_meters);
        expanded.removeAllViews(R.id.notification_system_details);
        expanded.setViewVisibility(R.id.notification_system_extra, View.VISIBLE);
        addMeter(expanded, packageName, "CPU", cpu, text(cpu, "subline"), 0xFF356DD0, 0xFF82ABFF);
        addMeter(expanded, packageName, "GPU", gpu, text(gpu, "subline"), 0xFF087D75, 0xFF59D0BD);
        addMeter(expanded, packageName, "内存", card.optJSONObject("memory"), "", 0xFF7051BF, 0xFFBDACFF);
        addMeter(expanded, packageName, "电池", card.optJSONObject("battery"),
                text(card, "batteryHealth"), 0xFF507B29, 0xFFA6D879);
        addDetail(expanded, packageName, "网速", text(card, "traffic"));
        addDetail(expanded, packageName, "IP", text(card, "ip"));

        return expanded;
    }

    private static void addMeter(RemoteViews card, String packageName, String label,
            JSONObject metric, String subline, int lightColor, int darkColor) {
        RemoteViews row = new RemoteViews(packageName, R.layout.notification_system_meter);
        row.setTextViewText(R.id.notification_system_label, label);
        row.setTextViewText(R.id.notification_system_value, present(text(metric, "value")));
        row.setTextViewText(R.id.notification_system_detail, text(metric, "detail"));
        row.setTextViewText(R.id.notification_system_subline, subline);
        row.setViewVisibility(R.id.notification_system_subline, subline.isEmpty() ? View.GONE : View.VISIBLE);

        double progress = metric == null ? Double.NaN : metric.optDouble("progress", Double.NaN);
        int percentage = Double.isFinite(progress) && progress >= 0 && progress <= 100
                ? (int) Math.round(progress) : 0;
        row.setProgressBar(R.id.notification_system_bar, 100, percentage, false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            row.setColorStateList(R.id.notification_system_bar, "setProgressTintList",
                    ColorStateList.valueOf(lightColor), ColorStateList.valueOf(darkColor));
        }
        card.addView(R.id.notification_system_meters, row);
    }

    private static void addDetail(RemoteViews card, String packageName, String label, String value) {
        RemoteViews row = new RemoteViews(packageName, R.layout.notification_system_text_row);
        row.setTextViewText(R.id.notification_system_label, label);
        row.setTextViewText(R.id.notification_system_detail, present(value));
        card.addView(R.id.notification_system_details, row);
    }

    private static String present(String value) {
        return value.isEmpty() ? "—" : value;
    }

    private static String text(JSONObject object, String key) {
        if (object == null || object.isNull(key)) return "";
        String value = object.optString(key, "").trim();
        return value.length() <= 96 ? value : value.substring(0, 96);
    }
}
