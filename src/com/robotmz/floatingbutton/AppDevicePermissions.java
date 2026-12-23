package com.robotmz.floatingbutton;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Forwards granted Android permissions to this installed WebApp's own origin. */
final class AppDevicePermissions extends WebChromeClient {
    private final Context context;
    private final LocalWebOrigin origin;
    private final BooleanSupplier visible;
    private final Consumer<Boolean> pickerVisibility;
    private WebFilePickerActivity.Request picker;

    AppDevicePermissions(Context context, LocalWebOrigin origin, BooleanSupplier visible,
            Consumer<Boolean> pickerVisibility) {
        this.context = context.getApplicationContext();
        this.origin = origin;
        this.visible = visible;
        this.pickerVisibility = pickerVisibility;
    }

    @Override public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> callback,
            FileChooserParams params) {
        if (!canPick()
                || !origin.owns(Uri.parse(webView.getUrl() == null ? "" : webView.getUrl()))
                || (params.getMode() != FileChooserParams.MODE_OPEN
                    && params.getMode() != FileChooserParams.MODE_OPEN_MULTIPLE)) {
            callback.onReceiveValue(null);
            return true;
        }
        openPicker(new WebFilePickerActivity.Request(params, finishPicker(callback)));
        return true;
    }

    void chooseDirectory(ValueCallback<Uri[]> callback) {
        if (!canPick()) {
            callback.onReceiveValue(null);
            return;
        }
        openPicker(new WebFilePickerActivity.Request(finishPicker(callback)));
    }

    private boolean canPick() {
        return picker == null && visible.getAsBoolean();
    }

    private void openPicker(WebFilePickerActivity.Request request) {
        picker = request;
        if (request.start(context)) pickerVisibility.accept(true);
    }

    private ValueCallback<Uri[]> finishPicker(ValueCallback<Uri[]> callback) {
        return uris -> {
            picker = null;
            pickerVisibility.accept(false);
            callback.onReceiveValue(uris);
        };
    }

    void cancelFileChooser() {
        if (picker != null) picker.cancel();
    }

    @Override public void onPermissionRequest(PermissionRequest request) {
        if (!origin.owns(request.getOrigin())) {
            request.deny();
            return;
        }

        List<String> granted = new ArrayList<>(2);
        for (String resource : request.getResources()) {
            switch (resource) {
                case PermissionRequest.RESOURCE_VIDEO_CAPTURE:
                    if (has(Manifest.permission.CAMERA)) granted.add(resource);
                    break;
                case PermissionRequest.RESOURCE_AUDIO_CAPTURE:
                    if (has(Manifest.permission.RECORD_AUDIO)) granted.add(resource);
                    break;
                default:
                    break;
            }
        }
        if (granted.isEmpty()) request.deny();
        else request.grant(granted.toArray(new String[0]));
    }

    @Override public void onGeolocationPermissionsShowPrompt(
            String requestingOrigin, GeolocationPermissions.Callback callback) {
        boolean granted = requestingOrigin != null && origin.owns(Uri.parse(requestingOrigin))
                && (has(Manifest.permission.ACCESS_FINE_LOCATION)
                        || has(Manifest.permission.ACCESS_COARSE_LOCATION));
        callback.invoke(requestingOrigin, granted, false);
    }

    private boolean has(String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
}
