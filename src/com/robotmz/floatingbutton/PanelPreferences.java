package com.robotmz.floatingbutton;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Persistent, bounded dimensions for the launcher and Web application panels. */
final class PanelPreferences {
    static final String PREFS = "panel_settings";
    private static final String KEY_LAUNCHER_WIDTH_DP = "launcher_width_dp";
    private static final String KEY_LAUNCHER_HEIGHT_DP = "launcher_height_dp";
    private static final String KEY_APP_WIDTH_DP = "app_width_dp";
    private static final String KEY_APP_HEIGHT_DP = "app_height_dp";
    private static final String KEY_LAUNCHER_WIDTH_REVISION = "launcher_width_revision";
    private static final String KEY_ICON_SIZE_DP = "icon_size_dp";
    private static final String KEY_APP_ORDER = "app_order";

    // Kept for one-way migration from versions that shared one size for every page.
    static final String KEY_WIDTH_DP = "width_dp";
    static final String KEY_HEIGHT_DP = "height_dp";

    static final int DEFAULT_LAUNCHER_WIDTH_DP = 190;
    static final int DEFAULT_LAUNCHER_HEIGHT_DP = 420;
    static final int MIN_LAUNCHER_WIDTH_DP = 50;
    static final int MAX_LAUNCHER_WIDTH_DP = 320;
    static final int MIN_LAUNCHER_HEIGHT_DP = 320;
    static final int MAX_LAUNCHER_HEIGHT_DP = 680;

    static final int DEFAULT_APP_WIDTH_DP = 300;
    static final int DEFAULT_APP_HEIGHT_DP = 380;
    static final int MIN_APP_WIDTH_DP = 240;
    static final int MAX_APP_WIDTH_DP = 380;
    static final int MIN_APP_HEIGHT_DP = 280;
    static final int MAX_APP_HEIGHT_DP = 680;

    static final int DEFAULT_ICON_SIZE_DP = 58;
    static final int MIN_ICON_SIZE_DP = 36;
    static final int MAX_ICON_SIZE_DP = 88;

    // Compatibility aliases for callers that still refer to the old app-page API.
    static final int DEFAULT_WIDTH_DP = DEFAULT_APP_WIDTH_DP;
    static final int DEFAULT_HEIGHT_DP = DEFAULT_APP_HEIGHT_DP;
    static final int MIN_WIDTH_DP = MIN_APP_WIDTH_DP;
    static final int MAX_WIDTH_DP = MAX_APP_WIDTH_DP;
    static final int MIN_HEIGHT_DP = MIN_APP_HEIGHT_DP;
    static final int MAX_HEIGHT_DP = MAX_APP_HEIGHT_DP;

    private PanelPreferences() {}

    static int launcherWidthDp(Context context) {
        return clampLauncherWidth(preferences(context)
                .getInt(KEY_LAUNCHER_WIDTH_DP, DEFAULT_LAUNCHER_WIDTH_DP));
    }

    static int launcherHeightDp(Context context) {
        return clampLauncherHeight(preferences(context)
                .getInt(KEY_LAUNCHER_HEIGHT_DP, DEFAULT_LAUNCHER_HEIGHT_DP));
    }

    static int appWidthDp(Context context) {
        return clampAppWidth(preferences(context)
                .getInt(KEY_APP_WIDTH_DP, DEFAULT_APP_WIDTH_DP));
    }

    static int appHeightDp(Context context) {
        return clampAppHeight(preferences(context)
                .getInt(KEY_APP_HEIGHT_DP, DEFAULT_APP_HEIGHT_DP));
    }

    static int widthDp(Context context) {
        return appWidthDp(context);
    }

    static int heightDp(Context context) {
        return appHeightDp(context);
    }

    static int iconSizeDp(Context context) {
        return clampIconSize(preferences(context)
                .getInt(KEY_ICON_SIZE_DP, DEFAULT_ICON_SIZE_DP));
    }

    static List<String> appOrder(Context context) {
        String raw = preferences(context).getString(KEY_APP_ORDER, "");
        if (raw == null || raw.length() == 0) return Collections.emptyList();
        try {
            JSONArray array = new JSONArray(raw);
            List<String> ids = new ArrayList<>(array.length());
            for (int i = 0; i < array.length(); i++) {
                String id = array.optString(i, "").trim();
                if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
            }
            return ids;
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }

    static void saveAppOrder(Context context, List<String> ids) {
        JSONArray array = new JSONArray();
        if (ids != null) {
            for (String id : ids) {
                if (id != null && !id.isEmpty()) array.put(id);
            }
        }
        preferences(context).edit().putString(KEY_APP_ORDER, array.toString()).apply();
    }

    static void appendAppId(Context context, String id) {
        if (id == null || id.isEmpty()) return;
        List<String> order = new ArrayList<>(appOrder(context));
        if (order.isEmpty() || order.contains(id)) return;
        order.add(id);
        saveAppOrder(context, order);
    }

    static void removeAppId(Context context, String id) {
        if (id == null || id.isEmpty()) return;
        List<String> order = new ArrayList<>(appOrder(context));
        if (order.remove(id)) saveAppOrder(context, order);
    }

    static void save(
            Context context,
            int launcherWidthDp,
            int launcherHeightDp,
            int appWidthDp,
            int appHeightDp) {
        save(context, launcherWidthDp, launcherHeightDp, appWidthDp, appHeightDp,
                iconSizeDp(context));
    }

    static void save(
            Context context,
            int launcherWidthDp,
            int launcherHeightDp,
            int appWidthDp,
            int appHeightDp,
            int iconSizeDp) {
        SharedPreferences.Editor editor = context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit();
        int safeAppWidth = clampAppWidth(appWidthDp);
        int safeAppHeight = clampAppHeight(appHeightDp);
        editor.putInt(KEY_LAUNCHER_WIDTH_DP, clampLauncherWidth(launcherWidthDp));
        editor.putInt(KEY_LAUNCHER_HEIGHT_DP, clampLauncherHeight(launcherHeightDp));
        editor.putInt(KEY_APP_WIDTH_DP, safeAppWidth);
        editor.putInt(KEY_APP_HEIGHT_DP, safeAppHeight);
        editor.putInt(KEY_ICON_SIZE_DP, clampIconSize(iconSizeDp));
        // Mirror the app size for downgrade compatibility.
        editor.putInt(KEY_WIDTH_DP, safeAppWidth);
        editor.putInt(KEY_HEIGHT_DP, safeAppHeight);
        editor.apply();
    }

    static void save(Context context, int widthDp, int heightDp) {
        save(
                context,
                launcherWidthDp(context),
                launcherHeightDp(context),
                widthDp,
                heightDp);
    }

    static int clampWidth(int value) {
        return clampAppWidth(value);
    }

    static int clampHeight(int value) {
        return clampAppHeight(value);
    }

    static int clampLauncherWidth(int value) {
        return Math.max(MIN_LAUNCHER_WIDTH_DP, Math.min(MAX_LAUNCHER_WIDTH_DP, value));
    }

    static int clampLauncherHeight(int value) {
        return Math.max(MIN_LAUNCHER_HEIGHT_DP, Math.min(MAX_LAUNCHER_HEIGHT_DP, value));
    }

    static int clampAppWidth(int value) {
        return Math.max(MIN_APP_WIDTH_DP, Math.min(MAX_APP_WIDTH_DP, value));
    }

    static int clampAppHeight(int value) {
        return Math.max(MIN_APP_HEIGHT_DP, Math.min(MAX_APP_HEIGHT_DP, value));
    }

    static int clampIconSize(int value) {
        return Math.max(MIN_ICON_SIZE_DP, Math.min(MAX_ICON_SIZE_DP, value));
    }

    private static SharedPreferences preferences(Context context) {
        SharedPreferences preferences =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean needsWidthMigration = !preferences.contains(KEY_APP_WIDTH_DP)
                && preferences.contains(KEY_WIDTH_DP);
        boolean needsHeightMigration = !preferences.contains(KEY_APP_HEIGHT_DP)
                && preferences.contains(KEY_HEIGHT_DP);
        boolean needsLauncherWidthMigration =
                preferences.getInt(KEY_LAUNCHER_WIDTH_REVISION, 0) < 1;
        if (needsWidthMigration || needsHeightMigration || needsLauncherWidthMigration) {
            SharedPreferences.Editor editor = preferences.edit();
            if (needsWidthMigration) {
                editor.putInt(
                        KEY_APP_WIDTH_DP,
                        clampAppWidth(preferences.getInt(KEY_WIDTH_DP, DEFAULT_APP_WIDTH_DP)));
            }
            if (needsHeightMigration) {
                editor.putInt(
                        KEY_APP_HEIGHT_DP,
                        clampAppHeight(preferences.getInt(KEY_HEIGHT_DP, DEFAULT_APP_HEIGHT_DP)));
            }
            if (needsLauncherWidthMigration) {
                // 1.11 could not go below 210 dp. If the user had already moved
                // the slider to that old minimum, carry the explicit request for
                // a narrower launcher forward to the new compact 190 dp size.
                if (preferences.contains(KEY_LAUNCHER_WIDTH_DP)
                        && preferences.getInt(
                                KEY_LAUNCHER_WIDTH_DP,
                                DEFAULT_LAUNCHER_WIDTH_DP) <= 210) {
                    editor.putInt(KEY_LAUNCHER_WIDTH_DP, DEFAULT_LAUNCHER_WIDTH_DP);
                }
                editor.putInt(KEY_LAUNCHER_WIDTH_REVISION, 1);
            }
            editor.apply();
        }
        return preferences;
    }
}
