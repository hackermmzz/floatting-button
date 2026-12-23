package com.robotmz.floatingbutton;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/** System folder-picker trampoline used by the trusted launcher page. */
public class InstallActivity extends Activity {
    private static final int REQUEST_TREE = 41;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state == null) {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            startActivityForResult(picker, REQUEST_TREE);
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_TREE) return;
        Uri tree = resultCode == RESULT_OK && data != null ? data.getData() : null;
        if (tree != null) {
            int flags = data.getFlags()
                    & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try {
                getContentResolver().takePersistableUriPermission(
                        tree, flags & Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {
                // Some providers grant access only for the current app lifetime.
            }
            Intent install = new Intent(this, FloatingService.class)
                    .setAction(FloatingService.ACTION_INSTALL_WEBAPP_TREE)
                    .setData(tree)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startForegroundService(install);
            Toast.makeText(this, "正在复制并安装 Web 应用", Toast.LENGTH_SHORT).show();
        }
        finish();
    }
}
