package com.homelab.airpodsassistbridge;

import android.companion.CompanionDeviceService;
import android.companion.DevicePresenceEvent;
import android.content.Intent;
import android.util.Log;

/**
 * Bound by Android only for an explicitly associated companion device.
 * Watches a Bluetooth *connection*, not BLE proximity alone.
 */
public class AirPodsCompanionService extends CompanionDeviceService {
    private static final String TAG = "APB";

    @Override public void onDevicePresenceEvent(DevicePresenceEvent event) {
        if (event == null || !HeadsetAutoStart.enabled(this)) return;
        if (event.getAssociationId() != HeadsetAutoStart.associationId(this)) return;

        int kind = event.getEvent();
        if (kind == DevicePresenceEvent.EVENT_BT_CONNECTED) {
            HeadsetAutoStart.setObservation(this, "CONNECTED");
            Log.i(TAG, "associated AirPods connected; starting Bridge if needed");
            if (BridgeService.isRunningNow()) return; // never turn a manual session into automatic
            try {
                Intent start = new Intent(this, BridgeService.class);
                start.setAction("AUTO_START");
                startForegroundService(start);
            } catch (RuntimeException e) {
                HeadsetAutoStart.setObservation(this, "START_FAILED");
                Log.e(TAG, "automatic Bridge start rejected by Android", e);
            }
        } else if (kind == DevicePresenceEvent.EVENT_BT_DISCONNECTED) {
            HeadsetAutoStart.setObservation(this, "DISCONNECTED");
            Log.i(TAG, "associated AirPods disconnected; releasing auto-managed Bridge");
            BridgeService.stopAutomaticIfRunning(this);
        }
        // BLE appeared/disappeared is intentionally ignored: proximity does not
        // prove the headphones are connected for media playback.
    }
}
