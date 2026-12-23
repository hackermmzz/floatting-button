package com.robotmz.floatingbutton;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/** Restores the floating ball after a reboot once overlay access has been granted. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if ((Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
                && Settings.canDrawOverlays(context)) {
            context.startForegroundService(new Intent(context, FloatingService.class));
        }
    }
}
