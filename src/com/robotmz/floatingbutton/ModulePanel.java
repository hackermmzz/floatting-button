package com.robotmz.floatingbutton;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Launcher plus persistent per-app WebView sessions. */
final class ModulePanel extends FrameLayout {
    // Some vendor WebView builds require zoomBy's factor to be strictly
    // greater than 0.01 even though the public API documents 0.01 as valid.
    private static final float APP_MINIMUM_ZOOM_FACTOR = 0.02f;
    private static final int APP_NAVIGATION_HEIGHT_DP = 40;
    private static final String LAUNCHER_ENTRY =
            "file:///android_asset/launcher/index.html";
    private static final String LAUNCHER_PREFIX =
            "file:///android_asset/launcher/";
    private final WebView launcherView;
    private final FrameLayout appNavigationBar;
    private final AppRepository repository;
    private final AppsBridge appsBridge;
    private final DisplayBridge displayBridge;
    private final Runnable outsideTouch;
    private final Runnable pageChanged;
    private final Consumer<List<NotificationBridge.Entry>> notificationsChanged;
    private final Map<String, AppSession> sessions = new ConcurrentHashMap<>();

    private volatile String visibleAppId;
    private volatile boolean showingLauncher;
    private int pageTransition;
    private boolean launcherLoadPending;
    private boolean launcherSwitchStarted;
    private String expectedLauncherUrl;
    private boolean destroyed;
    private boolean notificationRefreshPending;
    private final Runnable refreshNotifications = () -> {
        notificationRefreshPending = false;
        if (!destroyed) publishNotificationEntries();
    };

    ModulePanel(
            Context context,
            AppRepository repository,
            Runnable outsideTouch,
            Runnable pageChanged,
            Consumer<List<NotificationBridge.Entry>> notificationsChanged) {
        super(context);
        this.repository = repository;
        this.displayBridge = new DisplayBridge(context.getSystemService(PowerManager.class));
        this.outsideTouch = outsideTouch;
        this.pageChanged = pageChanged;
        this.notificationsChanged = notificationsChanged;
        setBackgroundColor(Color.TRANSPARENT);
        setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                this.outsideTouch.run();
            }
            return false;
        });

        appNavigationBar = new FrameLayout(context);
        appNavigationBar.setBackgroundColor(Color.rgb(17, 19, 24));
        appNavigationBar.setVisibility(GONE);
        // Only the chevron is a control. The rest of this strip must still
        // consume the touch: an alpha-0 page underneath can otherwise receive it.
        appNavigationBar.setClickable(true);
        appNavigationBar.setSoundEffectsEnabled(false);

        TextView backButton = new TextView(context);
        backButton.setText("‹");
        backButton.setTextColor(Color.rgb(244, 238, 229));
        backButton.setTextSize(27f);
        backButton.setGravity(Gravity.CENTER);
        backButton.setContentDescription("返回应用列表");
        backButton.setClickable(true);
        backButton.setFocusable(true);
        backButton.setBackground(null);
        backButton.setDefaultFocusHighlightEnabled(false);
        backButton.setOnClickListener(view -> showLauncher());
        LayoutParams backParams = new LayoutParams(dp(32), dp(32));
        backParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        backParams.leftMargin = dp(6);
        appNavigationBar.addView(backButton, backParams);

        LayoutParams navigationParams = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(APP_NAVIGATION_HEIGHT_DP));
        navigationParams.gravity = Gravity.TOP;
        addView(appNavigationBar, navigationParams);

        launcherView = createWebView(context, false);
        launcherView.setWebViewClient(new LauncherClient());
        // WebView's own long-click would steal the touch and open a context menu,
        // so the launcher page never sees a drag gesture.
        launcherView.setLongClickable(true);
        launcherView.setHapticFeedbackEnabled(false);
        launcherView.setOnLongClickListener(view -> true);
        appsBridge = new AppsBridge(launcherView, this, repository);
        launcherView.addJavascriptInterface(appsBridge, "__AppsNative");
        showLauncher();
    }

    void showLauncher() {
        requestLauncher(null);
    }

    private void requestLauncher(String errorMessage) {
        if (destroyed) return;
        String appId = visibleAppId;
        AppSession session = appId == null ? null : sessions.get(appId);
        if (showingLauncher || session == null) {
            showLauncherNow(errorMessage);
            return;
        }

        boolean[] completed = { false };
        Runnable finish = () -> {
            if (completed[0]) return;
            completed[0] = true;
            if (!destroyed && !showingLauncher && appId.equals(visibleAppId)) {
                showLauncherNow(errorMessage);
            }
        };
        try {
            session.webView.evaluateJavascript(
                    "window.dispatchEvent(new CustomEvent('floating-host-before-home'));",
                    ignored -> finish.run());
            postDelayed(finish, 120L);
        } catch (Throwable ignored) {
            finish.run();
        }
    }

    private void showLauncherNow(String errorMessage) {
        if (destroyed) return;
        AppSession previous = visibleAppId == null ? null : sessions.get(visibleAppId);
        if (previous != null) previous.notifyVisibility(false);
        showingLauncher = true;
        visibleAppId = null;
        int transition = ++pageTransition;
        launcherLoadPending = true;
        launcherSwitchStarted = false;
        expectedLauncherUrl = LAUNCHER_ENTRY + "?transition=" + transition
                + "&icon=" + PanelPreferences.iconSizeDp(getContext());
        if (errorMessage != null && !errorMessage.isEmpty()) {
            expectedLauncherUrl += "&error=" + Uri.encode(errorMessage);
        }
        // The launcher and installed apps may use very different overlay sizes.
        // Let the click that requested Home finish before moving the overlay;
        // otherwise the released pointer can fall outside the new narrow window
        // and reach the app underneath. Then resize first and load only after
        // onSizeChanged confirms the final horizontal viewport.
        postDelayed(() -> {
            if (destroyed || !showingLauncher || !launcherLoadPending
                    || transition != pageTransition) {
                return;
            }
            launcherSwitchStarted = true;
            attach(launcherView);
            launcherView.setAlpha(0f);
            if (pageChanged != null) pageChanged.run();
            postDelayed(this::loadLauncherIfReady, 32L);
        }, 80L);
    }

    void refreshLauncher() {
        if (!destroyed && showingLauncher) showLauncherNow(null);
    }

    void openApp(String appId) {
        if (destroyed) return;
        launcherLoadPending = false;
        launcherSwitchStarted = false;
        expectedLauncherUrl = null;
        try {
            AppSession session = sessions.get(appId);
            if (session == null) {
                AppRepository.WebApp app = repository.find(appId);
                session = new AppSession(getContext(), app);
                sessions.put(app.id, session);
            }
            AppSession previous = visibleAppId == null ? null : sessions.get(visibleAppId);
            if (previous != null && previous != session) previous.notifyVisibility(false);
            showingLauncher = false;
            visibleAppId = appId;
            attach(session.webView);
            session.notifyVisibility(true);
            session.zoomToMinimum();
            notifyPageChanged();
        } catch (Throwable error) {
            String message = error.getMessage() == null
                    ? error.getClass().getSimpleName()
                    : error.getMessage();
            requestLauncher(message);
        }
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width > 0 && height > 0 && launcherLoadPending && launcherSwitchStarted) {
            post(this::loadLauncherIfReady);
        }
    }

    private void loadLauncherIfReady() {
        if (destroyed || !showingLauncher || !launcherLoadPending || !launcherSwitchStarted
                || expectedLauncherUrl == null || !launcherSizeApplied()) {
            return;
        }
        launcherLoadPending = false;
        launcherSwitchStarted = false;
        launcherView.loadUrl(expectedLauncherUrl);
    }

    private boolean launcherSizeApplied() {
        float density = getResources().getDisplayMetrics().density;
        int margin = Math.round(12 * density);
        int expectedWidth = Math.min(
                Math.round(PanelPreferences.launcherWidthDp(getContext()) * density),
                getResources().getDisplayMetrics().widthPixels - margin * 2);
        // The IME pans this window instead of resizing it, so the height stays
        // put while a field is focused. The horizontal viewport is what must
        // be final before the launcher loads.
        return Math.abs(getWidth() - expectedWidth) <= 1 && getHeight() > 0;
    }

    boolean isShowingLauncher() {
        return showingLauncher;
    }

    boolean isAppRunning(String appId) {
        return appId != null && sessions.containsKey(appId);
    }

    private void publishNotificationEntries() {
        List<NotificationBridge.Entry> entries = new ArrayList<>();
        for (AppSession session : sessions.values()) {
            session.notificationBridge.collectEntries(entries);
        }
        entries.sort(Comparator.comparing((NotificationBridge.Entry entry) -> entry.appName)
                .thenComparing(entry -> entry.key));
        notificationsChanged.accept(entries);
    }

    private void onNotificationsChanged() {
        if (destroyed || notificationRefreshPending) return;
        notificationRefreshPending = true;
        postDelayed(refreshNotifications, 150L);
    }

    void notifyDisplayState() {
        if (destroyed) return;
        String script = "window.dispatchEvent(new CustomEvent('floating-display-state', {detail:"
                + displayBridge.isInteractive() + "}));";
        for (AppSession session : sessions.values()) {
            session.webView.evaluateJavascript(script, null);
        }
    }

    void collapse() {
        if (!destroyed) outsideTouch.run();
    }

    boolean stopApp(String appId) {
        AppSession session = sessions.remove(appId);
        if (session == null) return false;
        boolean visible = appId.equals(visibleAppId);
        session.destroy();
        onNotificationsChanged();
        if (visible) {
            showLauncher();
        }
        return true;
    }

    void stopAllApps() {
        List<String> ids = new ArrayList<>(sessions.keySet());
        for (String id : ids) stopApp(id);
    }

    void destroy() {
        if (destroyed) return;
        destroyed = true;
        launcherLoadPending = false;
        launcherSwitchStarted = false;
        expectedLauncherUrl = null;
        removeCallbacks(refreshNotifications);
        appsBridge.shutdown();
        for (AppSession session : sessions.values()) session.destroy();
        sessions.clear();
        launcherView.stopLoading();
        launcherView.removeAllViews();
        launcherView.destroy();
        removeAllViews();
    }

    private void attach(WebView view) {
        int topMargin = view == launcherView ? 0 : dp(APP_NAVIGATION_HEIGHT_DP);
        if (view.getParent() != this) {
            ViewGroup parent = (ViewGroup) view.getParent();
            if (parent != null) parent.removeView(view);
            LayoutParams params = new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            params.topMargin = topMargin;
            addView(view, params);
        } else {
            LayoutParams params = (LayoutParams) view.getLayoutParams();
            if (params.topMargin != topMargin) {
                params.topMargin = topMargin;
                view.setLayoutParams(params);
            }
        }
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (!(child instanceof WebView)) continue;
            boolean active = child == view;
            child.setAlpha(active ? 1f : 0f);
            // WebView.onTouchEvent still runs when the view is disabled, so an
            // inactive page has to swallow the gesture itself.
            child.setEnabled(true);
            child.setOnTouchListener(active ? null : (ignored, event) -> true);
            child.setImportantForAccessibility(active
                    ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        view.bringToFront();
        boolean showingApp = view != launcherView;
        appNavigationBar.setVisibility(showingApp ? VISIBLE : GONE);
        appNavigationBar.setEnabled(showingApp);
        if (showingApp) appNavigationBar.bringToFront();
        view.requestFocus();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void notifyPageChanged() {
        if (pageChanged != null) post(pageChanged);
    }

    void reloadInstalled(String appId) {
        if (destroyed || appId == null) return;
        AppSession session = sessions.get(appId);
        if (session != null && !session.stopped) session.webView.reload();
    }

    private static WebView createWebView(Context context, boolean zoomEnabled) {
        WebView view = new PanelWebView(context);
        view.setBackgroundColor(Color.TRANSPARENT);
        view.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        view.setVerticalScrollBarEnabled(false);
        view.setHorizontalScrollBarEnabled(true);
        view.setScrollbarFadingEnabled(true);
        configure(view.getSettings(), zoomEnabled);
        return view;
    }

    private static void configure(WebSettings settings, boolean zoomEnabled) {
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccess(true);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setSupportZoom(zoomEnabled);
        settings.setBuiltInZoomControls(zoomEnabled);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(zoomEnabled);
        settings.setBlockNetworkImage(true);
        settings.setBlockNetworkLoads(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }
    }

    private static final class DisplayBridge {
        private final PowerManager powerManager;

        DisplayBridge(PowerManager powerManager) {
            this.powerManager = powerManager;
        }

        boolean isInteractive() {
            return powerManager == null || powerManager.isInteractive();
        }
    }

    private final class LauncherClient extends WebViewClient {
        private boolean allowed(Uri uri) {
            return uri != null
                    && "file".equals(uri.getScheme())
                    && uri.toString().startsWith(LAUNCHER_PREFIX);
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return !allowed(request.getUrl());
        }

        @SuppressWarnings("deprecation")
        @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return !allowed(Uri.parse(url));
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (!destroyed && showingLauncher && url != null
                    && url.equals(expectedLauncherUrl)) {
                view.setAlpha(1f);
            }
        }
    }

    private final class AppSession {
        final AppRepository.WebApp app;
        final WebView webView;
        final HostBridge hostBridge;
        final RootBridge rootBridge;
        final NotificationBridge notificationBridge;
        final LocalAppBridge appBridge;
        final AppDevicePermissions devicePermissions;
        LegacyWebStorage legacyStorage;
        boolean stopped;
        private boolean cleartextWebSocketHere;

        AppSession(Context context, AppRepository.WebApp app) throws Exception {
            this.app = app;
            if (!LocalAppBridge.supported()) {
                throw new IOException("请更新 Android System WebView 后打开应用");
            }
            File root = app.directory.getCanonicalFile();
            File launchDocument = app.entryFile();
            LocalWebOrigin origin = new LocalWebOrigin(root, app.id, launchDocument,
                    app.cleartextWebSocket);
            String entryUrl = origin.origin() + app.launchPath;
            webView = createWebView(context, true);
            // An opaque base keeps an IME relayout from flashing the screen
            // behind this translucent overlay. The page paints over it.
            webView.setBackgroundColor(Color.rgb(17, 19, 24));
            WebSettings settings = webView.getSettings();
            settings.setAllowFileAccess(false);
            settings.setBlockNetworkLoads(false);
            settings.setBlockNetworkImage(false);
            settings.setGeolocationEnabled(true);
            updateCleartextWebSocket(settings, origin, Uri.parse(entryUrl));
            devicePermissions = new AppDevicePermissions(context, origin,
                    () -> !stopped && app.id.equals(visibleAppId)
                            && ModulePanel.this.isShown() && ModulePanel.this.getAlpha() > 0f,
                    visible -> {
                        if (!destroyed && ModulePanel.this.isAttachedToWindow()) {
                            ModulePanel.this.setVisibility(visible ? INVISIBLE : VISIBLE);
                        }
                    });
            webView.setWebChromeClient(devicePermissions);
            webView.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(
                        WebView view, WebResourceRequest request) {
                    Uri uri = request.getUrl();
                    if (!LocalWebOrigin.isWebUrl(uri)) return true;
                    if (request.isForMainFrame()) updateCleartextWebSocket(settings, origin, uri);
                    return false;
                }

                @SuppressWarnings("deprecation")
                @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    return !LocalWebOrigin.isWebUrl(Uri.parse(url));
                }

                @Override public WebResourceResponse shouldInterceptRequest(
                        WebView view, WebResourceRequest request) {
                    if (origin.owns(request.getUrl())) {
                        WebResourceResponse file = appBridge.interceptDirectory(request);
                        if (file != null) return file;
                    }
                    return origin.intercept(request);
                }

                @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                    updateCleartextWebSocket(settings, origin, Uri.parse(url));
                    appBridge.resetDirectory();
                }

                @Override public void onPageFinished(WebView view, String url) {
                    if (stopped || url == null) return;
                    // owns() stays the app origin. A page opened from the app is
                    // still this panel's document and gets the same fit. An iframe
                    // finish has a different url and must not zoom the document.
                    String current = view.getUrl();
                    if (!origin.owns(Uri.parse(url))
                            && (current == null || !url.equals(current))) {
                        return;
                    }
                    // Installed Web apps may choose layouts wider than the panel.
                    // Keep both axes pannable even if their base stylesheet hid
                    // horizontal overflow.
                    view.evaluateJavascript(
                            "(function(){var d=document.documentElement,b=document.body;"
                                    + "var m=document.querySelector('meta[name=viewport]');"
                                    + "if(!m){m=document.createElement('meta');m.name='viewport';"
                                    + "document.head.appendChild(m);}"
                                    + "m.content='width=device-width,initial-scale=.5,minimum-scale=.5,"
                                    + "maximum-scale=5,user-scalable=yes';"
                                    + "if(d){d.style.setProperty('min-width','360px','important');"
                                    + "d.style.setProperty('overflow-x','auto','important');"
                                    + "d.style.touchAction='pan-x pan-y pinch-zoom';}"
                                    + "if(b){b.style.setProperty('min-width','360px','important');"
                                    + "b.style.setProperty('overflow-x','visible','important');"
                                    + "b.style.touchAction='pan-x pan-y pinch-zoom';"
                                    + "b.style.webkitOverflowScrolling='touch';}})();",
                            ignored -> view.postVisualStateCallback(
                                    SystemClock.uptimeMillis(),
                                    new WebView.VisualStateCallback() {
                                        @Override public void onComplete(long requestId) {
                                            zoomToMinimum();
                                        }
                                    }));
                }
            });
            hostBridge = new HostBridge(webView, ModulePanel.this);
            rootBridge = new RootBridge(webView, origin);
            notificationBridge = new NotificationBridge(
                    context, webView, origin, app.id, app.name, ModulePanel.this::onNotificationsChanged);
            appBridge = new LocalAppBridge(webView, origin, app.id, root.getPath(),
                    displayBridge.isInteractive(), hostBridge, rootBridge, notificationBridge,
                    devicePermissions);
            if (LegacyWebStorage.needsMigration(context, app.id)) {
                legacyStorage = new LegacyWebStorage(context, app.id, launchDocument, snapshot -> {
                    if (stopped) return;
                    if (snapshot != null) appBridge.restoreStorage(snapshot);
                    webView.loadUrl(entryUrl);
                });
            } else {
                webView.loadUrl(entryUrl);
            }
        }

        private void updateCleartextWebSocket(WebSettings settings, LocalWebOrigin origin, Uri uri) {
            boolean allow = app.cleartextWebSocket && origin.owns(uri);
            if (cleartextWebSocketHere == allow) return;
            cleartextWebSocketHere = allow;
            settings.setMixedContentMode(allow ? WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    : WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }

        void notifyVisibility(boolean visible) {
            if (!visible) devicePermissions.cancelFileChooser();
            String event = visible ? "floating-host-visible" : "floating-host-hidden";
            webView.evaluateJavascript("window.dispatchEvent(new Event('" + event + "'));", null);
        }

        void zoomToMinimum() {
            if (stopped) return;
            webView.post(() -> {
                if (stopped) return;
                // With the page capped at 5x, this factor always undershoots
                // minimum-scale and WebView clamps it to that lower bound. It
                // does not disable the user's pinch zoom or horizontal pan.
                webView.zoomBy(APP_MINIMUM_ZOOM_FACTOR);
                // Overview mode reapplies when the view height changes. Leave
                // it on only for the first fit, or focusing a field zooms the
                // page again and the panel flashes.
                webView.getSettings().setLoadWithOverviewMode(false);
                webView.post(() -> {
                    if (!stopped) webView.scrollTo(0, webView.getScrollY());
                });
            });
        }

        void destroy() {
            stopped = true;
            devicePermissions.cancelFileChooser();
            if (legacyStorage != null) legacyStorage.close();
            appBridge.close();
            hostBridge.close();
            rootBridge.shutdown();
            notificationBridge.shutdown();
            webView.stopLoading();
            webView.loadUrl("about:blank");
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) parent.removeView(webView);
            webView.removeAllViews();
            webView.destroy();
        }
    }

    /** Keeps the IME from replacing this small overlay with a fullscreen editor. */
    private static final class PanelWebView extends WebView {
        PanelWebView(Context context) {
            super(context);
        }

        @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
            InputConnection connection = super.onCreateInputConnection(outAttrs);
            if (outAttrs != null) {
                outAttrs.imeOptions |= EditorInfo.IME_FLAG_NO_EXTRACT_UI
                        | EditorInfo.IME_FLAG_NO_FULLSCREEN;
                // MIUI swaps in its secure keyboard for a password variation.
                // That swap rebuilds this translucent overlay and the screen
                // flashes. The page still masks the characters.
                int variation = outAttrs.inputType & InputType.TYPE_MASK_VARIATION;
                if ((outAttrs.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
                        && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                        || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                        || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) {
                    outAttrs.inputType = (outAttrs.inputType & ~InputType.TYPE_MASK_VARIATION)
                            | InputType.TYPE_TEXT_VARIATION_NORMAL
                            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
                }
            }
            return connection;
        }
    }
}
