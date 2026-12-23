package com.robotmz.floatingbutton;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient.FileChooserParams;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Opens Android's document picker for a visible installed WebApp. Runs on the main thread. */
public class WebFilePickerActivity extends Activity {
    static final String ACTION_RESULT = "com.robotmz.floatingbutton.action.WEB_FILE_RESULT";
    private static final String EXTRA_REQUEST = "web_file_request";
    private static final int REQUEST_DOCUMENTS = 42;
    private static final long HANDOFF_TIMEOUT_MS = 4_000L;
    private static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Request pending;

    private Request request;
    private boolean handedOff;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        request = findRequest(getIntent());
        if (request == null) {
            finish();
            return;
        }
        request.activity = this;
        MAIN.removeCallbacks(request.timeout);
        if (state != null) return;
        try {
            startActivityForResult(request.picker, REQUEST_DOCUMENTS);
        } catch (RuntimeException error) {
            request.complete(null);
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_DOCUMENTS || request == null || request != pending) return;
        Uri[] uris = resultCode == RESULT_OK ? readableUris(this, data, request) : null;
        if (uris == null) {
            request.complete(null);
            return;
        }

        // The service keeps the selected read grants alive while WebView reads asynchronously.
        ClipData grants = new ClipData("WebApp files",
                new String[] {ClipDescription.MIMETYPE_TEXT_URILIST}, new ClipData.Item(uris[0]));
        for (int i = 1; i < uris.length; i++) grants.addItem(new ClipData.Item(uris[i]));
        Intent result = new Intent(this, FloatingService.class)
                .setAction(ACTION_RESULT)
                .putExtra(EXTRA_REQUEST, request.id)
                .addFlags(request.directory ? READ | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION : READ);
        result.setClipData(grants);
        try {
            handedOff = startService(result) != null;
        } catch (RuntimeException ignored) {
            handedOff = false;
        }
        if (handedOff) {
            MAIN.postDelayed(request.timeout, HANDOFF_TIMEOUT_MS);
            finish();
        } else {
            request.complete(null);
        }
    }

    @Override protected void onDestroy() {
        if (request != null && request.activity == this) {
            request.activity = null;
            if (!isChangingConfigurations() && !handedOff) request.complete(null);
        }
        super.onDestroy();
    }

    static void deliver(Context context, Intent intent) {
        Request request = findRequest(intent);
        if (request != null) request.complete(readableUris(context, intent, request));
    }

    private static Request findRequest(Intent intent) {
        return pending != null && pending.id.equals(intent.getStringExtra(EXTRA_REQUEST))
                ? pending : null;
    }

    private static Uri[] readableUris(Context context, Intent result, Request request) {
        if (result == null) return null;
        Set<Uri> selected = new LinkedHashSet<>();
        if (request.directory) {
            Uri tree = result.getData();
            if (tree == null && result.getClipData() != null) {
                tree = result.getClipData().getItemAt(0).getUri();
            }
            if (tree != null && DocumentsContract.isTreeUri(tree)) addReadable(context, selected, tree);
            return selected.isEmpty() ? null : selected.toArray(new Uri[0]);
        }
        addReadable(context, selected, result.getData());
        ClipData clip = result.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount() && (request.multiple || selected.isEmpty()); i++) {
                addReadable(context, selected, clip.getItemAt(i).getUri());
            }
        }
        return selected.isEmpty() ? null : selected.toArray(new Uri[0]);
    }

    private static void addReadable(Context context, Set<Uri> selected, Uri uri) {
        if (uri != null && ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                && uri.getAuthority() != null
                && context.checkUriPermission(uri, Process.myPid(), Process.myUid(), READ)
                    == PackageManager.PERMISSION_GRANTED) {
            selected.add(uri);
        }
    }

    static final class Request {
        final String id = UUID.randomUUID().toString();
        final boolean directory;
        final boolean multiple;
        final Intent picker;
        final ValueCallback<Uri[]> callback;
        final Runnable timeout = this::cancel;
        WebFilePickerActivity activity;

        Request(ValueCallback<Uri[]> callback) {
            this.callback = callback;
            directory = true;
            multiple = false;
            picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(READ);
        }

        Request(FileChooserParams params, ValueCallback<Uri[]> callback) {
            this.callback = callback;
            directory = false;
            multiple = params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
            picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
                    .addFlags(READ);
            Set<String> types = new LinkedHashSet<>();
            for (String type : params.getAcceptTypes()) {
                for (String entry : type.split(",")) {
                    String mimeType = entry.trim().toLowerCase(Locale.ROOT);
                    if (mimeType.startsWith(".")) {
                        mimeType = MimeTypeMap.getSingleton()
                                .getMimeTypeFromExtension(mimeType.substring(1));
                        if (mimeType == null) mimeType = "*/*";
                    }
                    if (mimeType.matches("[a-z0-9!#$&^_.+*\\-]+/[a-z0-9!#$&^_.+*\\-]+")) {
                        types.add(mimeType);
                    }
                }
            }
            picker.setType(types.size() == 1 ? types.iterator().next() : "*/*");
            if (types.size() > 1 && !types.contains("*/*")) {
                picker.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
            }
        }

        boolean start(Context context) {
            if (pending != null) pending.cancel();
            pending = this;
            try {
                context.startActivity(new Intent(context, WebFilePickerActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(EXTRA_REQUEST, id));
                MAIN.postDelayed(timeout, HANDOFF_TIMEOUT_MS);
                return true;
            } catch (RuntimeException error) {
                complete(null);
                return false;
            }
        }

        void cancel() {
            complete(null);
        }

        void complete(Uri[] uris) {
            if (pending != this) return;
            pending = null;
            MAIN.removeCallbacks(timeout);
            if (activity != null && !activity.isFinishing()) {
                activity.finishActivity(REQUEST_DOCUMENTS);
                activity.finish();
            }
            callback.onReceiveValue(uris);
        }
    }
}
