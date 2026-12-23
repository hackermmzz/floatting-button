package com.robotmz.floatingbutton;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Foreground service that owns the draggable ball and its local HTML module panel. */
public class FloatingService extends Service {
    public static final String ACTION_TOGGLE_PANEL =
            "com.robotmz.floatingbutton.action.TOGGLE_PANEL";
    public static final String ACTION_INSTALL_WEBAPP =
            "com.robotmz.floatingbutton.action.INSTALL_WEBAPP";
    public static final String ACTION_OPEN_WEBAPP =
            "com.robotmz.floatingbutton.action.OPEN_WEBAPP";
    public static final String ACTION_INSTALL_WEBAPP_TREE =
            "com.robotmz.floatingbutton.action.INSTALL_WEBAPP_TREE";
    public static final String ACTION_INSTALL_WEBAPP_ARCHIVE =
            "com.robotmz.floatingbutton.action.INSTALL_WEBAPP_ARCHIVE";
    public static final String ACTION_APPLY_SETTINGS =
            "com.robotmz.floatingbutton.action.APPLY_SETTINGS";
    public static final String ACTION_APPLY_BALL_IMAGE =
            "com.robotmz.floatingbutton.action.APPLY_BALL_IMAGE";
    public static final String ACTION_EXPORT_BACKUP =
            "com.robotmz.floatingbutton.action.EXPORT_BACKUP";
    public static final String ACTION_IMPORT_BACKUP =
            "com.robotmz.floatingbutton.action.IMPORT_BACKUP";
    public static final String EXTRA_WEBAPP_PATH = "webapp_path";
    public static final String EXTRA_WEBAPP_ID = "webapp_id";
    private static final String CHANNEL = "floating_ball";
    private static final int NOTIFICATION_ID = 1;
    private static final String PREFS = "position";
    private static final String KEY_X = "x";
    private static final String KEY_Y = "y";
    private static final String KEY_DOCK_LEFT = "dock_left";
    private static final long AUTO_HIDE_DELAY_MS = 1_500L;
    private static final float AUTO_HIDE_ALPHA = 0.45f;

    private WindowManager windowManager;
    private WindowManager.LayoutParams ballParams;
    private WindowManager.LayoutParams panelParams;
    private FrameLayout ball;
    private ImageView ballVisual;
    private final Runnable gifFrame = new Runnable() {
        @Override public void run() {
            if (ballVisual == null) return;
            Drawable drawable = ballVisual.getDrawable();
            if (!(drawable instanceof GifDrawable) || !((GifDrawable) drawable).isRunning()) return;
            ballVisual.invalidate();
            ballVisual.postDelayed(this, 16);
        }
    };
    private float artworkStart;
    private float artworkEnd = 1f;
    private ModulePanel panel;
    private NotificationShelf notificationShelf;
    private Notification combinedNotification;
    private boolean panelAttached;
    private boolean panelVisible;
    private AppRepository appRepository;
    private final ExecutorService installerExecutor = Executors.newSingleThreadExecutor();
    private boolean dockLeft;
    private boolean touching;
    private boolean peeked;
    private long lastOutsideHideAt;
    private final Runnable enterPeekRunnable = this::enterPeek;
    private final BroadcastReceiver displayReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (panel != null) panel.notifyDisplayState();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        notificationShelf = new NotificationShelf(this, CHANNEL, this::publishNotification);
        startForeground(NOTIFICATION_ID, notification());
        HostBridge.clearStaleSessionLeases(getFilesDir());
        removeLegacyNotifications();
        appRepository = new AppRepository(this);
        LegacyWebStorage.initialize(this, appRepository::list);
        IntentFilter displayEvents = new IntentFilter(Intent.ACTION_SCREEN_ON);
        displayEvents.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(displayReceiver, displayEvents, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(displayReceiver, displayEvents);
        }
        showBall();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && WebFilePickerActivity.ACTION_RESULT.equals(intent.getAction())) {
            WebFilePickerActivity.deliver(this, intent);
            return START_STICKY;
        }
        if (intent != null && NotificationShelf.ACTION_CONTROL.equals(intent.getAction())) {
            notificationShelf.handle(intent);
            return START_STICKY;
        }
        // A later boot/package-replaced request may promote an already-running service.
        // Reassert foreground state for every startForegroundService call.
        startForeground(NOTIFICATION_ID, currentNotification());
        showBall();
        if (intent != null && ACTION_TOGGLE_PANEL.equals(intent.getAction())) {
            togglePanel();
        } else if (intent != null && ACTION_OPEN_WEBAPP.equals(intent.getAction())) {
            openWebApp(intent.getStringExtra(EXTRA_WEBAPP_ID));
        } else if (intent != null && ACTION_INSTALL_WEBAPP_TREE.equals(intent.getAction())) {
            installWebAppTree(intent.getData());
        } else if (intent != null && ACTION_INSTALL_WEBAPP_ARCHIVE.equals(intent.getAction())) {
            installWebAppArchive(intent.getData());
        } else if (intent != null && ACTION_INSTALL_WEBAPP.equals(intent.getAction())) {
            installWebApp(intent.getStringExtra(EXTRA_WEBAPP_PATH));
        } else if (intent != null && ACTION_APPLY_SETTINGS.equals(intent.getAction())) {
            applyPanelSettings();
            if (panel != null) panel.refreshLauncher();
        } else if (intent != null && ACTION_APPLY_BALL_IMAGE.equals(intent.getAction())
                && ballVisual != null) {
            updateBallVisual();
            revealBall();
            scheduleAutoHide();
        } else if (intent != null && ACTION_EXPORT_BACKUP.equals(intent.getAction())) {
            exportBackup(intent.getData());
        } else if (intent != null && ACTION_IMPORT_BACKUP.equals(intent.getAction())) {
            importBackup(intent.getData());
        }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (ball == null || ballParams == null || windowManager == null) return;

        int margin = dp(12);
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        ballParams.x = dockLeft ? 0 : Math.max(0, screenWidth - ballParams.width);
        ballParams.y = clamp(
                ballParams.y,
                margin,
                screenHeight - ballParams.height - margin);
        windowManager.updateViewLayout(ball, ballParams);

        if (ballVisual != null) {
            ballVisual.animate().cancel();
            ballVisual.setTranslationX(peeked ? peekTranslation() : 0f);
        }
        if (panelParams != null) {
            panelParams.width = panelWidth();
            panelParams.height = panelHeight();
            updatePanelPosition();
        }
    }

    @Override public void onDestroy() {
        unregisterReceiver(displayReceiver);
        cancelAutoHide();
        removePanelWindow();
        if (panel != null) panel.destroy();
        panel = null;
        removeBall();
        installerExecutor.shutdownNow();
        super.onDestroy();
    }

    private void showBall() {
        if (ball != null) return;
        if (!Settings.canDrawOverlays(this)) {
            stopForeground(true);
            stopSelf();
            return;
        }

        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (windowManager == null) return;

        int size = dp(58);
        int margin = dp(12);
        int width = getResources().getDisplayMetrics().widthPixels;
        int height = getResources().getDisplayMetrics().heightPixels;
        SharedPreferences saved = getSharedPreferences(PREFS, MODE_PRIVATE);

        ballParams = new WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        ballParams.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ballParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ballParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        int savedX = saved.getInt(KEY_X, width - size);
        dockLeft = saved.contains(KEY_DOCK_LEFT)
                ? saved.getBoolean(KEY_DOCK_LEFT, false)
                : savedX + size / 2 < width / 2;
        ballParams.x = dockLeft ? 0 : width - size;
        ballParams.y = clamp(saved.getInt(KEY_Y, (height - size) / 2), margin, height - size - margin);

        ball = new FrameLayout(this);
        ball.setClipChildren(true);
        ball.setClipToPadding(true);
        ball.setContentDescription("悬浮球");
        ballVisual = new ImageView(this);
        ballVisual.setScaleType(ImageView.ScaleType.FIT_CENTER);
        updateBallVisual();
        ball.addView(ballVisual, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        ball.setOnTouchListener(new View.OnTouchListener() {
            private final int touchSlop = ViewConfiguration.get(FloatingService.this).getScaledTouchSlop();
            private int startX;
            private int startY;
            private float downX;
            private float downY;
            private boolean dragging;

            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        touching = true;
                        revealBall();
                        startX = ballParams.x;
                        startY = ballParams.y;
                        downX = event.getRawX();
                        downY = event.getRawY();
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float deltaX = event.getRawX() - downX;
                        float deltaY = event.getRawY() - downY;
                        if (!dragging
                                && Math.hypot(deltaX, deltaY) < touchSlop) {
                            return true;
                        }
                        dragging = true;
                        int screenWidth = getResources().getDisplayMetrics().widthPixels;
                        int screenHeight = getResources().getDisplayMetrics().heightPixels;
                        ballParams.x = clamp(
                                startX + Math.round(deltaX),
                                0,
                                screenWidth - ballParams.width);
                        ballParams.y = clamp(
                                startY + Math.round(deltaY),
                                margin,
                                screenHeight - ballParams.height - margin);
                        windowManager.updateViewLayout(ball, ballParams);
                        updatePanelPosition();
                        return true;
                    case MotionEvent.ACTION_UP:
                        touching = false;
                        if (dragging) {
                            snapToEdgeAndSave();
                        } else {
                            // Tapping the ball while the panel is open first delivers
                            // ACTION_OUTSIDE to the panel. Do not immediately reopen it.
                            if (SystemClock.uptimeMillis() - lastOutsideHideAt > 500L) {
                                togglePanel();
                            }
                        }
                        if (!panelVisible) scheduleAutoHide();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        touching = false;
                        if (dragging) snapToEdgeAndSave();
                        if (!panelVisible) scheduleAutoHide();
                        return true;
                    default:
                        return true;
                }
            }
        });

        windowManager.addView(ball, ballParams);
        startBallAnimation();
        scheduleAutoHide();
    }

    private void startBallAnimation() {
        if (ballVisual == null) return;
        Drawable drawable = ballVisual.getDrawable();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                && drawable instanceof AnimatedImageDrawable) {
            ((AnimatedImageDrawable) drawable)
                    .setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
        }
        if (drawable instanceof Animatable && !((Animatable) drawable).isRunning()) {
            ((Animatable) drawable).start();
        }
        ballVisual.removeCallbacks(gifFrame);
        if (drawable instanceof GifDrawable) {
            // Movie only repaints on a software layer, and only when the view is invalidated.
            ballVisual.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            ballVisual.post(gifFrame);
        } else {
            ballVisual.setLayerType(View.LAYER_TYPE_NONE, null);
        }
    }

    private void stopBallAnimation() {
        if (ballVisual == null) return;
        ballVisual.removeCallbacks(gifFrame);
        Drawable drawable = ballVisual.getDrawable();
        if (drawable instanceof Animatable) ((Animatable) drawable).stop();
    }

    private void updateBallVisual() {
        stopBallAnimation();
        BallImageStore.Artwork artwork = BallImageStore.load(this);
        Bitmap image = artwork == null ? null : artwork.frame;
        if (artwork != null && artwork.animated != null) {
            ballVisual.setImageDrawable(artwork.animated);
            startBallAnimation();
        } else {
            ballVisual.setImageBitmap(image);
        }
        ballVisual.setBackgroundResource(image == null ? R.drawable.floating_ball : 0);
        ballVisual.setElevation(image == null ? dp(6) : 0f);
        artworkStart = 0f;
        artworkEnd = 1f;
        if (image == null) return;

        // Base the peek shift on the artwork, including any transparent border.
        int width = image.getWidth();
        int height = image.getHeight();
        int left = width;
        int right = 0;
        int[] pixels = new int[width];
        for (int y = 0; y < height; y++) {
            image.getPixels(pixels, 0, width, 0, y, width, 1);
            for (int x = 0; x < left; x++) {
                if ((pixels[x] >>> 24) != 0) {
                    left = x;
                    break;
                }
            }
            for (int x = width - 1; x >= right; x--) {
                if ((pixels[x] >>> 24) != 0) {
                    right = x + 1;
                    break;
                }
            }
            if (left == 0 && right == width) break;
        }
        if (left >= right) return;
        float edge = Math.max(width, height);
        float inset = (edge - width) / 2f;
        artworkStart = (inset + left) / edge;
        artworkEnd = (inset + right) / edge;
    }

    private float peekTranslation() {
        float hidden = (artworkEnd - artworkStart) * 0.58f;
        return ballParams.width * (dockLeft ? -(artworkStart + hidden) : 1f - artworkEnd + hidden);
    }

    private void togglePanel() {
        if (panelVisible) hidePanel();
        else showPanel();
    }

    private void showPanel() {
        if (panelVisible || windowManager == null || ballParams == null) return;
        cancelAutoHide();
        revealBall();
        if (panel == null) {
            panel = new ModulePanel(
                    this,
                    appRepository,
                    this::hidePanelFromOutside,
                    this::applyPanelSettings,
                    notificationShelf::update);
        }
        if (!panelAttached) {
            panelParams = new WindowManager.LayoutParams(
                    panelWidth(),
                    panelHeight(),
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    PixelFormat.TRANSLUCENT);
            panelParams.gravity = Gravity.TOP | Gravity.START;
            // Panning keeps the WebView's height stable. Resizing around a
            // password field rebuilds the overlay and the screen flashes.
            panelParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED;
            panel.setAlpha(1f);
            updatePanelPosition();
            windowManager.addView(panel, panelParams);
            panelAttached = true;
            panelVisible = true;
            return;
        }
        panelParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        panelParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        panelParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        panelParams.width = panelWidth();
        panelParams.height = panelHeight();
        panel.setAlpha(1f);
        panelVisible = true;
        updatePanelPosition();
    }

    private void snapToEdgeAndSave() {
        if (ball == null || ballParams == null || windowManager == null) return;
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        dockLeft = ballParams.x + ballParams.width / 2 < screenWidth / 2;
        ballParams.x = dockLeft ? 0 : Math.max(0, screenWidth - ballParams.width);
        peeked = false;
        ballVisual.animate().cancel();
        ballVisual.setTranslationX(0f);
        ballVisual.setAlpha(1f);
        windowManager.updateViewLayout(ball, ballParams);
        updatePanelPosition();
        getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit()
                .putInt(KEY_X, ballParams.x)
                .putInt(KEY_Y, ballParams.y)
                .putBoolean(KEY_DOCK_LEFT, dockLeft)
                .apply();
    }

    private void revealBall() {
        cancelAutoHide();
        if (ball == null || ballParams == null || windowManager == null) return;
        if (peeked) {
            int screenWidth = getResources().getDisplayMetrics().widthPixels;
            ballParams.x = dockLeft ? 0 : Math.max(0, screenWidth - ballParams.width);
            windowManager.updateViewLayout(ball, ballParams);
            peeked = false;
        }
        ballVisual.animate().cancel();
        ballVisual.animate().translationX(0f).alpha(1f).setDuration(140).start();
    }

    private void scheduleAutoHide() {
        cancelAutoHide();
        if (ball != null && !panelVisible && !touching) {
            ball.postDelayed(enterPeekRunnable, AUTO_HIDE_DELAY_MS);
        }
    }

    private void cancelAutoHide() {
        if (ball != null) ball.removeCallbacks(enterPeekRunnable);
    }

    private void enterPeek() {
        if (ball == null || ballParams == null || windowManager == null || panelVisible || touching) return;
        ballVisual.animate().cancel();
        ballVisual.animate()
                .translationX(peekTranslation())
                .alpha(AUTO_HIDE_ALPHA)
                .setDuration(220)
                .start();
        peeked = true;
    }

    /** Opens to the left of the ball, falling back to the right only when left has no room. */
    private void updatePanelPosition() {
        if (panel == null || panelParams == null || ballParams == null) return;
        int margin = dp(12);
        int gap = dp(8);
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        int left = ballParams.x - panelParams.width - gap;
        int right = ballParams.x + ballParams.width + gap;
        if (left >= margin) {
            panelParams.x = left;
        } else if (right + panelParams.width <= screenWidth - margin) {
            panelParams.x = right;
        } else {
            panelParams.x = clamp(left, margin, screenWidth - panelParams.width - margin);
        }
        int centeredY = ballParams.y + (ballParams.height - panelParams.height) / 2;
        panelParams.y = clamp(centeredY, margin, screenHeight - panelParams.height - margin);
        if (panelAttached && panel.isAttachedToWindow()) {
            windowManager.updateViewLayout(panel, panelParams);
        }
    }

    private void hidePanel() {
        if (windowManager != null && panel != null && panelAttached && panelVisible) {
            try {
                panelVisible = false;
                // The ball is an app launcher. Collapsing returns its visible page
                // to the launcher while all app WebViews remain attached and running.
                panel.setAlpha(0f);
                panelParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                // A hidden-but-attached window must not keep receiving ACTION_OUTSIDE.
                // Otherwise every tap on the ball refreshes lastOutsideHideAt before
                // the ball sees ACTION_UP, so the click is mistaken for the tail of
                // a panel-close gesture and opening is suppressed.
                panelParams.flags &= ~WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
                panel.showLauncher();
                windowManager.updateViewLayout(panel, panelParams);
            } catch (IllegalArgumentException ignored) {
                // The system may already have detached the overlay.
            }
        }
        scheduleAutoHide();
    }

    private void removePanelWindow() {
        if (windowManager != null && panel != null && panelAttached) {
            try {
                windowManager.removeViewImmediate(panel);
            } catch (IllegalArgumentException ignored) {
                // The system may already have detached the overlay.
            }
        }
        panelAttached = false;
        panelVisible = false;
        panelParams = null;
    }

    private void hidePanelFromOutside() {
        if (!panelVisible) return;
        lastOutsideHideAt = SystemClock.uptimeMillis();
        hidePanel();
    }

    private void removeBall() {
        cancelAutoHide();
        if (windowManager != null && ball != null) {
            try {
                windowManager.removeView(ball);
            } catch (IllegalArgumentException ignored) {
                // The system may already have detached the overlay.
            }
        }
        stopBallAnimation();
        ball = null;
        ballVisual = null;
        ballParams = null;
    }

    private Notification notification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(
                this,
                1,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("悬浮球正在显示")
                .setContentText("点击悬浮球打开 Web 应用列表")
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
    }

    private Notification currentNotification() {
        return combinedNotification == null ? notification() : combinedNotification;
    }

    private void publishNotification(Notification combined) {
        combinedNotification = combined;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, currentNotification());
        }
    }

    private void removeLegacyNotifications() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return;
        for (StatusBarNotification active : manager.getActiveNotifications()) {
            String tag = active.getTag();
            if (tag != null && (tag.startsWith("webapp:") || "webapp-summary".equals(tag))) {
                manager.cancel(tag, active.getId());
            }
        }
    }

    private void createChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL,
                "悬浮球",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("保持悬浮球显示");
        channel.setShowBadge(false);
        channel.enableVibration(false);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void installWebApp(String absolutePath) {
        installerExecutor.execute(() -> {
            try {
                AppRepository.WebApp installed = appRepository.installFromPath(absolutePath);
                android.util.Log.i("FloatingService", "installed Web app " + installed.id);
                reportInstall(installed, null);
            } catch (Throwable error) {
                android.util.Log.e("FloatingService", "Web app install failed", error);
                reportInstall(null, error);
            }
        });
    }

    private void installWebAppTree(Uri treeUri) {
        installerExecutor.execute(() -> {
            try {
                AppRepository.WebApp installed = appRepository.installFromTree(treeUri);
                android.util.Log.i("FloatingService", "installed Web app " + installed.id);
                reportInstall(installed, null);
            } catch (Throwable error) {
                android.util.Log.e("FloatingService", "Web app folder install failed", error);
                reportInstall(null, error);
            }
        });
    }

    private void installWebAppArchive(Uri archiveUri) {
        installerExecutor.execute(() -> {
            try {
                AppRepository.WebApp installed = appRepository.installFromArchive(archiveUri);
                android.util.Log.i("FloatingService", "installed Web app from archive " + installed.id);
                reportInstall(installed, null);
            } catch (Throwable error) {
                android.util.Log.e("FloatingService", "Web app archive install failed", error);
                reportInstall(null, error);
            }
        });
    }

    private void reportInstall(AppRepository.WebApp installed, Throwable error) {
        String message = error == null
                ? (installed.upgraded ? "已更新 " : "已安装 ") + installed.name
                : "安装失败：" + (error.getMessage() == null
                ? error.getClass().getSimpleName() : error.getMessage());
        if (panel != null && installed != null) {
            boolean upgraded = installed.upgraded;
            String id = installed.id;
            panel.post(() -> {
                if (upgraded) panel.reloadInstalled(id);
                panel.refreshLauncher();
            });
        } else if (panel != null) {
            panel.post(panel::refreshLauncher);
        }
        if (ball != null) {
            ball.post(() -> Toast.makeText(
                    FloatingService.this, message, Toast.LENGTH_LONG).show());
        }
    }

    private void openWebApp(String appId) {
        if (appId == null || appId.length() == 0) return;
        if (!panelVisible) showPanel();
        if (panel != null) panel.openApp(appId);
    }

    private void applyPanelSettings() {
        if (!panelAttached || panelParams == null) return;
        panelParams.width = panelWidth();
        panelParams.height = panelHeight();
        updatePanelPosition();
    }

    private void exportBackup(Uri uri) {
        if (uri == null) {
            toast("未选择导出位置");
            return;
        }
        toast("正在导出备份");
        installerExecutor.execute(() -> {
            try (OutputStream output = getContentResolver().openOutputStream(uri, "w")) {
                if (output == null) throw new java.io.IOException("无法写入所选文件");
                BackupArchive.exportTo(this, output);
                toast("备份已导出");
            } catch (Throwable error) {
                android.util.Log.e("FloatingService", "backup export failed", error);
                toast("导出失败：" + messageOf(error));
            }
        });
    }

    private void importBackup(Uri uri) {
        if (uri == null) {
            toast("未选择备份文件");
            return;
        }
        toast("正在恢复备份");
        installerExecutor.execute(() -> {
            File staged = null;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new java.io.IOException("无法读取备份文件");
                staged = File.createTempFile("floating-backup-", ".zip", getCacheDir());
                try (OutputStream copy = new FileOutputStream(staged)) {
                    byte[] buffer = new byte[32 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) copy.write(buffer, 0, count);
                }
                CountDownLatch ready = new CountDownLatch(1);
                Throwable[] stopError = new Throwable[1];
                runOnMain(() -> {
                    try {
                        if (panel != null) {
                            panel.stopAllApps();
                            removePanelWindow();
                            panel.destroy();
                            panel = null;
                        }
                    } catch (Throwable error) {
                        stopError[0] = error;
                    } finally {
                        ready.countDown();
                    }
                });
                if (!ready.await(8, TimeUnit.SECONDS)) {
                    throw new java.io.IOException("无法停止正在运行的应用");
                }
                if (stopError[0] != null) throw stopError[0];
                try (InputStream zip = new FileInputStream(staged)) {
                    BackupArchive.importFrom(this, zip);
                }
                toast("已恢复，正在重启悬浮球");
                runOnMain(this::restartAfterRestore);
            } catch (Throwable error) {
                android.util.Log.e("FloatingService", "backup import failed", error);
                toast("恢复失败：" + messageOf(error));
            } finally {
                if (staged != null && !staged.delete() && staged.exists()) {
                    staged.deleteOnExit();
                }
            }
        });
    }

    private void restartAfterRestore() {
        Intent restart = new Intent(this, FloatingService.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pending = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? PendingIntent.getForegroundService(this, 99, restart, flags)
                : PendingIntent.getService(this, 99, restart, flags);
        AlarmManager alarms = (AlarmManager) getSystemService(ALARM_SERVICE);
        if (alarms != null) {
            alarms.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 400, pending);
        }
        stopForeground(true);
        Runtime.getRuntime().exit(0);
    }

    private void runOnMain(Runnable action) {
        if (ball != null) {
            ball.post(action);
            return;
        }
        new android.os.Handler(getMainLooper()).post(action);
    }

    private void toast(String message) {
        runOnMain(() -> Toast.makeText(FloatingService.this, message, Toast.LENGTH_LONG).show());
    }

    private static String messageOf(Throwable error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private int panelWidth() {
        int margin = dp(12);
        int configuredDp = panel == null || panel.isShowingLauncher()
                ? PanelPreferences.launcherWidthDp(this)
                : PanelPreferences.appWidthDp(this);
        return Math.min(
                dp(configuredDp),
                getResources().getDisplayMetrics().widthPixels - margin * 2);
    }

    private int panelHeight() {
        int margin = dp(12);
        int configuredDp = panel == null || panel.isShowingLauncher()
                ? PanelPreferences.launcherHeightDp(this)
                : PanelPreferences.appHeightDp(this);
        return Math.min(
                dp(configuredDp),
                getResources().getDisplayMetrics().heightPixels - margin * 2);
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) return min;
        return Math.max(min, Math.min(max, value));
    }
}
