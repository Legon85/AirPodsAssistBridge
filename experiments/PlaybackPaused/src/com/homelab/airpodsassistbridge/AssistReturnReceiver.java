package com.homelab.airpodsassistbridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Receives the explicit completion signal emitted by assist-watchdog.sh.
 * The receiver is protected by android.permission.DUMP in the manifest;
 * the MacroDroid/Shizuku shell process is allowed to send the signal.
 */
public final class AssistReturnReceiver extends BroadcastReceiver {
    public static final String ACTION_ASSIST_FINISHED =
            "com.homelab.airpodsassistbridge.ASSIST_FINISHED";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_ASSIST_FINISHED.equals(intent.getAction())) return;
        Log.i("APB", "Assist finished broadcast received");
        BridgeService.notifyAssistFinished();
    }
}
