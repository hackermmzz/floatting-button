package com.robotmz.floatingbutton;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Lets the user install a Web app from a folder or a zip/tar.gz archive. */
public class InstallActivity extends Activity {
    private static final int REQUEST_TREE = 41;
    private static final int REQUEST_ARCHIVE = 42;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) return;
        setContentView(buildChooser());
    }

    private LinearLayout buildChooser() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(246, 247, 251));
        int pad = dp(24);
        root.setPadding(pad, dp(36), pad, pad);

        TextView title = new TextView(this);
        title.setText("安装 Web 应用");
        title.setTextColor(Color.rgb(24, 27, 36));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("可以选择项目文件夹，也可以选择 zip / tar / tar.gz 压缩包。");
        hint.setTextColor(Color.rgb(91, 96, 112));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        hint.setPadding(0, dp(10), 0, dp(24));
        root.addView(hint);

        root.addView(actionButton("选择文件夹", v -> openFolderPicker()));
        LinearLayout.LayoutParams archiveParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        archiveParams.topMargin = dp(10);
        Button archive = actionButton("选择压缩包", v -> openArchivePicker());
        root.addView(archive, archiveParams);

        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cancelParams.topMargin = dp(18);
        Button cancel = actionButton("取消", v -> finish());
        cancel.setBackgroundColor(Color.TRANSPARENT);
        cancel.setTextColor(Color.rgb(91, 96, 112));
        root.addView(cancel, cancelParams);
        return root;
    }

    private Button actionButton(String label, android.view.View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        button.setTextColor(Color.WHITE);
        button.setBackgroundColor(Color.rgb(37, 99, 235));
        button.setMinHeight(dp(48));
        button.setGravity(Gravity.CENTER);
        button.setOnClickListener(click);
        return button;
    }

    private void openFolderPicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(picker, REQUEST_TREE);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "找不到系统文件夹选择器", Toast.LENGTH_LONG).show();
        }
    }

    private void openArchivePicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {
                "application/zip",
                "application/x-zip-compressed",
                "application/gzip",
                "application/x-gzip",
                "application/x-tar",
                "application/x-gtar",
                "application/x-compressed-tar",
                "application/octet-stream"
        });
        try {
            startActivityForResult(picker, REQUEST_ARCHIVE);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "找不到系统文件选择器", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        int flags = data.getFlags()
                & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            getContentResolver().takePersistableUriPermission(
                    uri, flags & Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
        }
        String action = requestCode == REQUEST_ARCHIVE
                ? FloatingService.ACTION_INSTALL_WEBAPP_ARCHIVE
                : FloatingService.ACTION_INSTALL_WEBAPP_TREE;
        Intent install = new Intent(this, FloatingService.class)
                .setAction(action)
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startForegroundService(install);
        Toast.makeText(this,
                requestCode == REQUEST_ARCHIVE ? "正在解压并安装 Web 应用" : "正在复制并安装 Web 应用",
                Toast.LENGTH_SHORT).show();
        finish();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
