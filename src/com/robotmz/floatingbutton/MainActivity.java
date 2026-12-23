package com.robotmz.floatingbutton;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Native settings page for the floating ball, panel dimensions, and permissions. */
public class MainActivity extends Activity {
    private static final int REQUEST_OVERLAY = 1;
    private static final int REQUEST_NOTIFICATIONS = 2;
    private static final int REQUEST_BALL_IMAGE = 3;
    private static final int REQUEST_DEVICE_PERMISSIONS = 4;
    private static final int REQUEST_EXPORT_BACKUP = 5;
    private static final int REQUEST_IMPORT_BACKUP = 6;
    private static final ExecutorService BALL_IMAGE_IO = Executors.newSingleThreadExecutor();

    private ImageView ballImagePreview;
    private Button chooseBallImage;
    private Button resetBallImage;
    private boolean ballImageBusy;
    private boolean hasCustomBallImage;
    private SeekBar launcherWidthSeek;
    private SeekBar launcherHeightSeek;
    private SeekBar appWidthSeek;
    private SeekBar appHeightSeek;
    private SeekBar iconSizeSeek;
    private TextView launcherWidthValue;
    private TextView launcherHeightValue;
    private TextView appWidthValue;
    private TextView appHeightValue;
    private TextView iconSizeValue;
    private LinearLayout appOrderList;
    private TextView overlayStatus;
    private TextView notificationStatus;
    private TextView devicePermissionStatus;
    private Button overlayButton;
    private Button notificationButton;
    private Button devicePermissionButton;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("悬浮球设置");
        setContentView(buildContent());
        loadBallImagePreview();
        refreshPermissionState();
        if (Settings.canDrawOverlays(this)) startBall(null);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshPermissionState();
        refreshAppOrderList();
        if (Settings.canDrawOverlays(this)) startBall(null);
    }

    @Override public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            refreshPermissionState();
            if (!notificationsEnabled()) openNotificationSettings();
        } else if (requestCode == REQUEST_DEVICE_PERMISSIONS) {
            refreshPermissionState();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_OVERLAY) {
            refreshPermissionState();
            if (Settings.canDrawOverlays(this)) startBall(null);
        } else if (requestCode == REQUEST_BALL_IMAGE && resultCode == RESULT_OK) {
            Uri image = data == null ? null : data.getData();
            if (image != null) updateBallImage(image);
            else Toast.makeText(this, "未能读取所选图片", Toast.LENGTH_LONG).show();
        } else if (requestCode == REQUEST_EXPORT_BACKUP && resultCode == RESULT_OK) {
            Uri file = data == null ? null : data.getData();
            if (file != null) startBackupAction(FloatingService.ACTION_EXPORT_BACKUP, file);
            else Toast.makeText(this, "未选择导出位置", Toast.LENGTH_LONG).show();
        } else if (requestCode == REQUEST_IMPORT_BACKUP && resultCode == RESULT_OK) {
            Uri file = data == null ? null : data.getData();
            if (file != null) confirmImport(file);
            else Toast.makeText(this, "未选择备份文件", Toast.LENGTH_LONG).show();
        }
    }

    private View buildContent() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(246, 247, 251));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(28), dp(24), dp(36));
        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));

        TextView title = text("悬浮球设置", 28, Color.rgb(24, 27, 36));
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        root.addView(title);

        TextView intro = text(
                "分别调整应用列表和 Web 应用页面大小，并管理悬浮球权限。窗口收起后，已启动的 Web 应用仍会继续运行。",
                15,
                Color.rgb(91, 96, 112));
        intro.setPadding(0, dp(8), 0, dp(24));
        root.addView(intro);

        addBallImageSettings(root);

        TextView listSizeTitle = sectionTitle("应用列表尺寸");
        listSizeTitle.setPadding(0, dp(28), 0, dp(12));
        root.addView(listSizeTitle);
        launcherWidthValue = valueLabel();
        launcherWidthSeek = seek(
                PanelPreferences.MAX_LAUNCHER_WIDTH_DP
                        - PanelPreferences.MIN_LAUNCHER_WIDTH_DP,
                PanelPreferences.launcherWidthDp(this)
                        - PanelPreferences.MIN_LAUNCHER_WIDTH_DP);
        root.addView(settingLabel("宽度", launcherWidthValue));
        root.addView(launcherWidthSeek);

        launcherHeightValue = valueLabel();
        launcherHeightSeek = seek(
                PanelPreferences.MAX_LAUNCHER_HEIGHT_DP
                        - PanelPreferences.MIN_LAUNCHER_HEIGHT_DP,
                PanelPreferences.launcherHeightDp(this)
                        - PanelPreferences.MIN_LAUNCHER_HEIGHT_DP);
        LinearLayout launcherHeightLabel = settingLabel("高度", launcherHeightValue);
        launcherHeightLabel.setPadding(0, dp(18), 0, 0);
        root.addView(launcherHeightLabel);
        root.addView(launcherHeightSeek);

        TextView appSizeTitle = sectionTitle("应用页面尺寸");
        appSizeTitle.setPadding(0, dp(28), 0, dp(12));
        root.addView(appSizeTitle);
        appWidthValue = valueLabel();
        appWidthSeek = seek(
                PanelPreferences.MAX_APP_WIDTH_DP - PanelPreferences.MIN_APP_WIDTH_DP,
                PanelPreferences.appWidthDp(this) - PanelPreferences.MIN_APP_WIDTH_DP);
        root.addView(settingLabel("宽度", appWidthValue));
        root.addView(appWidthSeek);

        appHeightValue = valueLabel();
        appHeightSeek = seek(
                PanelPreferences.MAX_APP_HEIGHT_DP - PanelPreferences.MIN_APP_HEIGHT_DP,
                PanelPreferences.appHeightDp(this) - PanelPreferences.MIN_APP_HEIGHT_DP);
        LinearLayout appHeightLabel = settingLabel("高度", appHeightValue);
        appHeightLabel.setPadding(0, dp(18), 0, 0);
        root.addView(appHeightLabel);
        root.addView(appHeightSeek);

        TextView iconTitle = sectionTitle("应用图标大小");
        iconTitle.setPadding(0, dp(28), 0, dp(12));
        root.addView(iconTitle);
        TextView iconHint = text(
                "列表足够宽时，图标会按这个尺寸一行一行横排展开。",
                13,
                Color.rgb(91, 96, 112));
        iconHint.setPadding(0, 0, 0, dp(8));
        root.addView(iconHint);
        iconSizeValue = valueLabel();
        iconSizeSeek = seek(
                PanelPreferences.MAX_ICON_SIZE_DP - PanelPreferences.MIN_ICON_SIZE_DP,
                PanelPreferences.iconSizeDp(this) - PanelPreferences.MIN_ICON_SIZE_DP);
        root.addView(settingLabel("图标", iconSizeValue));
        root.addView(iconSizeSeek);

        SeekBar.OnSeekBarChangeListener dimensionsListener =
                new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                        refreshDimensionLabels();
                    }

                    @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                    @Override public void onStopTrackingTouch(SeekBar seekBar) {}
                };
        launcherWidthSeek.setOnSeekBarChangeListener(dimensionsListener);
        launcherHeightSeek.setOnSeekBarChangeListener(dimensionsListener);
        appWidthSeek.setOnSeekBarChangeListener(dimensionsListener);
        appHeightSeek.setOnSeekBarChangeListener(dimensionsListener);
        iconSizeSeek.setOnSeekBarChangeListener(dimensionsListener);
        refreshDimensionLabels();

        Button apply = button("保存并应用");
        LinearLayout.LayoutParams applyParams = buttonParams();
        applyParams.topMargin = dp(20);
        root.addView(apply, applyParams);
        apply.setOnClickListener(view -> applyDimensions());

        addAppOrderSection(root);
        addBackupSection(root);

        TextView permissionsTitle = sectionTitle("权限");
        permissionsTitle.setPadding(0, dp(32), 0, dp(12));
        root.addView(permissionsTitle);

        overlayStatus = text("", 15, Color.DKGRAY);
        root.addView(overlayStatus);
        overlayButton = button("悬浮窗权限");
        LinearLayout.LayoutParams overlayParams = buttonParams();
        overlayParams.topMargin = dp(10);
        root.addView(overlayButton, overlayParams);
        overlayButton.setOnClickListener(view -> openOverlaySettings());

        notificationStatus = text("", 15, Color.DKGRAY);
        notificationStatus.setPadding(0, dp(24), 0, 0);
        root.addView(notificationStatus);
        notificationButton = button("通知权限");
        LinearLayout.LayoutParams notificationParams = buttonParams();
        notificationParams.topMargin = dp(10);
        root.addView(notificationButton, notificationParams);
        notificationButton.setOnClickListener(view -> requestOrOpenNotificationSettings());

        devicePermissionStatus = text("", 15, Color.DKGRAY);
        devicePermissionStatus.setPadding(0, dp(24), 0, 0);
        root.addView(devicePermissionStatus);
        devicePermissionButton = button("授权设备权限");
        LinearLayout.LayoutParams devicePermissionParams = buttonParams();
        devicePermissionParams.topMargin = dp(10);
        root.addView(devicePermissionButton, devicePermissionParams);
        devicePermissionButton.setOnClickListener(view -> requestOrManageDevicePermissions());

        Button start = button("显示悬浮球");
        LinearLayout.LayoutParams startParams = buttonParams();
        startParams.topMargin = dp(28);
        root.addView(start, startParams);
        start.setOnClickListener(view -> {
            if (!Settings.canDrawOverlays(this)) {
                openOverlaySettings();
            } else {
                startBall(null);
                Toast.makeText(this, "悬浮球已启动", Toast.LENGTH_SHORT).show();
            }
        });

        return scroll;
    }

    private void addBallImageSettings(LinearLayout root) {
        root.addView(sectionTitle("悬浮球图片"));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(row);

        ballImagePreview = new ImageView(this);
        ballImagePreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(dp(58), dp(58));
        previewParams.setMarginEnd(dp(18));
        row.addView(ballImagePreview, previewParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        row.addView(actions, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        chooseBallImage = button("选择图片或 GIF");
        chooseBallImage.setOnClickListener(view -> openBallImagePicker());
        actions.addView(chooseBallImage, buttonParams());
        resetBallImage = button("恢复默认");
        resetBallImage.setOnClickListener(view -> updateBallImage(null));
        actions.addView(resetBallImage, buttonParams());
        showBallImagePreview(null);
    }

    private void openBallImagePicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(picker, REQUEST_BALL_IMAGE);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "找不到系统图片选择器", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onDestroy() {
        stopPreviewAnimation();
        super.onDestroy();
    }

    private void loadBallImagePreview() {
        Context context = getApplicationContext();
        BALL_IMAGE_IO.execute(() -> {
            BallImageStore.Artwork image = BallImageStore.load(context);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) showBallImagePreview(image);
            });
        });
    }

    private void updateBallImage(Uri source) {
        ballImageBusy = true;
        refreshBallImageButtons();
        Context context = getApplicationContext();
        BALL_IMAGE_IO.execute(() -> {
            try {
                BallImageStore.Artwork image = null;
                if (source == null) BallImageStore.reset(context);
                else image = BallImageStore.save(context, source);
                BallImageStore.Artwork savedImage = image;
                runOnUiThread(() -> finishBallImageChange(savedImage));
            } catch (IOException | IllegalArgumentException | SecurityException error) {
                String failure = error.getMessage() != null && error.getMessage().startsWith("动图")
                        ? error.getMessage()
                        : (source == null ? "无法恢复默认图片" : "无法读取所选图片");
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    ballImageBusy = false;
                    refreshBallImageButtons();
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void finishBallImageChange(BallImageStore.Artwork image) {
        String message = image == null ? "已恢复默认悬浮球"
                : image.animated != null ? "悬浮球动图已保存" : "悬浮球图片已保存";
        if (Settings.canDrawOverlays(this)) {
            try {
                startBall(FloatingService.ACTION_APPLY_BALL_IMAGE);
            } catch (IllegalStateException | SecurityException error) {
                message = "已保存，下次显示悬浮球时生效";
            }
        }
        if (isFinishing() || isDestroyed()) return;
        ballImageBusy = false;
        showBallImagePreview(image);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void showBallImagePreview(BallImageStore.Artwork image) {
        stopPreviewAnimation();
        hasCustomBallImage = image != null && image.frame != null;
        if (image != null && image.animated != null) {
            ballImagePreview.setImageDrawable(image.animated);
            if (image.animated instanceof Animatable) ((Animatable) image.animated).start();
        } else {
            ballImagePreview.setImageBitmap(image == null ? null : image.frame);
        }
        ballImagePreview.setBackgroundResource(hasCustomBallImage ? 0 : R.drawable.floating_ball);
        ballImagePreview.setContentDescription(hasCustomBallImage
                ? "自定义悬浮球图片预览" : "默认悬浮球图片预览");
        refreshBallImageButtons();
    }

    private void stopPreviewAnimation() {
        if (ballImagePreview == null) return;
        Drawable drawable = ballImagePreview.getDrawable();
        if (drawable instanceof Animatable) ((Animatable) drawable).stop();
    }

    private void refreshBallImageButtons() {
        chooseBallImage.setEnabled(!ballImageBusy);
        resetBallImage.setEnabled(!ballImageBusy && hasCustomBallImage);
    }

    private void applyDimensions() {
        int launcherWidth = PanelPreferences.MIN_LAUNCHER_WIDTH_DP
                + launcherWidthSeek.getProgress();
        int launcherHeight = PanelPreferences.MIN_LAUNCHER_HEIGHT_DP
                + launcherHeightSeek.getProgress();
        int appWidth = PanelPreferences.MIN_APP_WIDTH_DP + appWidthSeek.getProgress();
        int appHeight = PanelPreferences.MIN_APP_HEIGHT_DP + appHeightSeek.getProgress();
        int iconSize = PanelPreferences.MIN_ICON_SIZE_DP + iconSizeSeek.getProgress();
        PanelPreferences.save(this, launcherWidth, launcherHeight, appWidth, appHeight, iconSize);
        if (Settings.canDrawOverlays(this)) {
            startBall(FloatingService.ACTION_APPLY_SETTINGS);
            Toast.makeText(this, "列表、图标和应用页面尺寸已应用", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "尺寸已保存，请先开启悬浮窗权限", Toast.LENGTH_LONG).show();
            openOverlaySettings();
        }
    }

    private void addAppOrderSection(LinearLayout root) {
        TextView title = sectionTitle("应用顺序");
        title.setPadding(0, dp(32), 0, dp(8));
        root.addView(title);
        TextView hint = text("上下移动可调整悬浮球应用列表中的排列顺序。", 13, Color.rgb(91, 96, 112));
        hint.setPadding(0, 0, 0, dp(8));
        root.addView(hint);
        appOrderList = new LinearLayout(this);
        appOrderList.setOrientation(LinearLayout.VERTICAL);
        root.addView(appOrderList);
        refreshAppOrderList();
    }

    private void refreshAppOrderList() {
        if (appOrderList == null) return;
        appOrderList.removeAllViews();
        List<AppRepository.WebApp> apps;
        try {
            apps = new AppRepository(this).list();
        } catch (RuntimeException error) {
            apps = Collections.emptyList();
        }
        if (apps.isEmpty()) {
            appOrderList.addView(text("还没有安装应用。", 15, Color.rgb(91, 96, 112)));
            return;
        }
        for (int i = 0; i < apps.size(); i++) {
            appOrderList.addView(orderRow(apps.get(i), i == 0, i == apps.size() - 1));
        }
    }

    private LinearLayout orderRow(AppRepository.WebApp app, boolean first, boolean last) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));

        TextView name = text(app.name, 16, Color.rgb(46, 50, 62));
        name.setMaxLines(1);
        row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button up = compactButton("上移");
        up.setEnabled(!first);
        up.setOnClickListener(view -> moveInstalledApp(app.id, -1));
        LinearLayout.LayoutParams upParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        upParams.setMarginStart(dp(6));
        row.addView(up, upParams);

        Button down = compactButton("下移");
        down.setEnabled(!last);
        down.setOnClickListener(view -> moveInstalledApp(app.id, 1));
        LinearLayout.LayoutParams downParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        downParams.setMarginStart(dp(4));
        row.addView(down, downParams);
        return row;
    }

    private void moveInstalledApp(String id, int delta) {
        List<AppRepository.WebApp> apps;
        try {
            apps = new AppRepository(this).list();
        } catch (RuntimeException error) {
            return;
        }
        List<String> ids = new ArrayList<>(apps.size());
        for (AppRepository.WebApp app : apps) ids.add(app.id);
        int index = ids.indexOf(id);
        int next = index + delta;
        if (index < 0 || next < 0 || next >= ids.size()) return;
        Collections.swap(ids, index, next);
        PanelPreferences.saveAppOrder(this, ids);
        refreshAppOrderList();
        if (Settings.canDrawOverlays(this)) startBall(FloatingService.ACTION_APPLY_SETTINGS);
    }

    private void addBackupSection(LinearLayout root) {
        TextView title = sectionTitle("备份与恢复");
        title.setPadding(0, dp(32), 0, dp(8));
        root.addView(title);
        TextView hint = text(
                "导出全部已安装应用及其数据为一个压缩包，也可从压缩包一键恢复。",
                13,
                Color.rgb(91, 96, 112));
        hint.setPadding(0, 0, 0, dp(8));
        root.addView(hint);

        Button exportButton = button("一键导出备份");
        root.addView(exportButton, buttonParams());
        exportButton.setOnClickListener(view -> openBackupExport());

        Button importButton = button("一键导入备份");
        LinearLayout.LayoutParams importParams = buttonParams();
        importParams.topMargin = dp(10);
        root.addView(importButton, importParams);
        importButton.setOnClickListener(view -> openBackupImport());
    }

    private void openBackupExport() {
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(BackupArchive.MIME_TYPE)
                .putExtra(Intent.EXTRA_TITLE, BackupArchive.FILE_NAME);
        try {
            startActivityForResult(create, REQUEST_EXPORT_BACKUP);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "找不到系统文件保存器", Toast.LENGTH_LONG).show();
        }
    }

    private void openBackupImport() {
        Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            startActivityForResult(open, REQUEST_IMPORT_BACKUP);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "找不到系统文件选择器", Toast.LENGTH_LONG).show();
        }
    }

    private void confirmImport(Uri file) {
        new AlertDialog.Builder(this)
                .setTitle("从备份恢复")
                .setMessage("将替换悬浮球内全部应用及其数据，此操作无法撤销。")
                .setPositiveButton("恢复", (dialog, which) ->
                        startBackupAction(FloatingService.ACTION_IMPORT_BACKUP, file))
                .setNegativeButton("取消", null)
                .show();
    }

    private void startBackupAction(String action, Uri file) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先开启悬浮窗权限", Toast.LENGTH_LONG).show();
            openOverlaySettings();
            return;
        }
        Intent intent = new Intent(this, FloatingService.class)
                .setAction(action)
                .setData(file)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        startForegroundService(intent);
    }

    private Button compactButton(String label) {
        Button button = button(label);
        button.setMinWidth(dp(56));
        button.setMinHeight(dp(40));
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setTextSize(13);
        return button;
    }

    private void requestOrOpenNotificationSettings() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[] {Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
            return;
        }
        openNotificationSettings();
    }

    private void openNotificationSettings() {
        Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
        startActivity(intent);
    }

    private void openOverlaySettings() {
        Intent permission = new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        startActivityForResult(permission, REQUEST_OVERLAY);
    }

    private void requestOrManageDevicePermissions() {
        List<String> missing = new ArrayList<>(4);
        if (!permissionGranted(Manifest.permission.CAMERA)) {
            missing.add(Manifest.permission.CAMERA);
        }
        if (!permissionGranted(Manifest.permission.RECORD_AUDIO)) {
            missing.add(Manifest.permission.RECORD_AUDIO);
        }
        if (!permissionGranted(Manifest.permission.ACCESS_FINE_LOCATION)
                || !permissionGranted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            // Android 12 requires both permissions to offer a precise location choice.
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
            missing.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (missing.isEmpty()) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } else {
            requestPermissions(missing.toArray(new String[0]), REQUEST_DEVICE_PERMISSIONS);
        }
    }

    private void refreshPermissionState() {
        if (overlayStatus == null) return;
        boolean overlay = Settings.canDrawOverlays(this);
        overlayStatus.setText(overlay
                ? "悬浮窗：已允许"
                : "悬浮窗：未允许，悬浮球无法显示");
        overlayStatus.setTextColor(overlay
                ? Color.rgb(33, 132, 91)
                : Color.rgb(190, 75, 75));
        overlayButton.setText(overlay ? "管理悬浮窗权限" : "开启悬浮窗权限");

        boolean notifications = notificationsEnabled();
        notificationStatus.setText(notifications
                ? "通知：已允许（Web 应用可以显示状态通知）"
                : "通知：已关闭，mihealth 等 Web 应用无法显示通知");
        notificationStatus.setTextColor(notifications
                ? Color.rgb(33, 132, 91)
                : Color.rgb(190, 75, 75));
        notificationButton.setText(notifications ? "管理通知" : "开启通知");

        boolean camera = permissionGranted(Manifest.permission.CAMERA);
        boolean microphone = permissionGranted(Manifest.permission.RECORD_AUDIO);
        boolean precise = permissionGranted(Manifest.permission.ACCESS_FINE_LOCATION);
        boolean approximate = permissionGranted(Manifest.permission.ACCESS_COARSE_LOCATION);
        String locationStatus = precise ? "精确" : approximate ? "大致" : "未授权";
        devicePermissionStatus.setText("摄像头：" + (camera ? "已授权" : "未授权")
                + " · 麦克风：" + (microphone ? "已授权" : "未授权")
                + " · 定位：" + locationStatus);
        devicePermissionButton.setText(camera && microphone && precise && approximate
                ? "管理设备权限" : "授权设备权限");
    }

    private boolean permissionGranted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean notificationsEnabled() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        return manager != null && manager.areNotificationsEnabled();
    }

    private void startBall(String action) {
        Intent intent = new Intent(this, FloatingService.class);
        if (action != null) intent.setAction(action);
        startForegroundService(intent);
    }

    private void refreshDimensionLabels() {
        launcherWidthValue.setText((PanelPreferences.MIN_LAUNCHER_WIDTH_DP
                + launcherWidthSeek.getProgress()) + " dp");
        launcherHeightValue.setText((PanelPreferences.MIN_LAUNCHER_HEIGHT_DP
                + launcherHeightSeek.getProgress()) + " dp");
        appWidthValue.setText((PanelPreferences.MIN_APP_WIDTH_DP
                + appWidthSeek.getProgress()) + " dp");
        appHeightValue.setText((PanelPreferences.MIN_APP_HEIGHT_DP
                + appHeightSeek.getProgress()) + " dp");
        if (iconSizeValue != null && iconSizeSeek != null) {
            iconSizeValue.setText((PanelPreferences.MIN_ICON_SIZE_DP
                    + iconSizeSeek.getProgress()) + " dp");
        }
    }

    private LinearLayout settingLabel(String label, TextView value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(label, 16, Color.rgb(46, 50, 62));
        row.addView(name, new LinearLayout.LayoutParams(0, dp(42), 1f));
        row.addView(value, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(42)));
        return row;
    }

    private TextView sectionTitle(String value) {
        TextView view = text(value, 19, Color.rgb(35, 39, 49));
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setPadding(0, 0, 0, dp(12));
        return view;
    }

    private TextView valueLabel() {
        TextView view = text("", 15, Color.rgb(84, 73, 190));
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private SeekBar seek(int max, int progress) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(max);
        bar.setProgress(progress);
        return bar;
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(15);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        return button;
    }

    private LinearLayout.LayoutParams buttonParams() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private TextView text(String value, int sp, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setLineSpacing(0f, 1.12f);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
