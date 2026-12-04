package com.homelab.airpodsassistbridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Restores system observation after a reboot/update, but never starts AudioTrack at boot. */
public class BootRestoreReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        // A stale persistent 'on' flag is not an indication of a running service.
        context.getSharedPreferences("bridge", 0).edit().putBoolean("on", false).apply();
        if (!HeadsetAutoStart.enabled(context)) return;
        try {
            HeadsetAutoStart.ensureObserving(context);
            Log.i("APB", "companion observer restored after " + action);
        } catch (RuntimeException e) {
            Log.e("APB", "could not restore companion presence observation", e);
        }
    }
}
