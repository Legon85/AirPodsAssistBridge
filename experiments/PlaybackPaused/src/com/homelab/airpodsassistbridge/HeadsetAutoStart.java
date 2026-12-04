package com.homelab.airpodsassistbridge;

import android.companion.AssociationInfo;
import android.companion.CompanionDeviceManager;
import android.companion.ObservingDevicePresenceRequest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

/**
 * An opt-in, system-managed observer of one user-approved Bluetooth companion.
 * It does not scan in a loop and does not start the audio service at boot.
 * Android's Companion Device Manager delivers connection events in the background.
 */
public final class HeadsetAutoStart {
    private static final String TAG = "APB";
    private static final String PREFS = "bridge";
    private static final String ENABLED = "auto_bt_enabled";
    private static final String ASSOCIATION_ID = "auto_bt_association_id";
    private static final String OBSERVATION = "auto_bt_observation";
    private static final int NO_ASSOCIATION = -1;

    private HeadsetAutoStart() {}

    public static boolean supported(Context context) {
        return Build.VERSION.SDK_INT >= 36
            && context.getPackageManager().hasSystemFeature(
                PackageManager.FEATURE_COMPANION_DEVICE_SETUP);
    }

    public static boolean enabled(Context context) {
        return context.getSharedPreferences(PREFS, 0).getBoolean(ENABLED, false);
    }

    public static int associationId(Context context) {
        return context.getSharedPreferences(PREFS, 0).getInt(ASSOCIATION_ID, NO_ASSOCIATION);
    }

    public static boolean associationExists(Context context) {
        if (!supported(context)) return false;
        int savedId = associationId(context);
        if (savedId < 0) return false;
        CompanionDeviceManager cdm = context.getSystemService(CompanionDeviceManager.class);
        if (cdm == null) return false;
        for (AssociationInfo info : cdm.getMyAssociations()) {
            if (info.getId() == savedId && !info.isSelfManaged()) return true;
        }
        return false;
    }

    private static ObservingDevicePresenceRequest request(int id) {
        return new ObservingDevicePresenceRequest.Builder().setAssociationId(id).build();
    }

    /**
     * Called only after Android creates an association approved by the user.
     * Pairing/association is managed by Android, not by this app.
     */
    public static void associateAndEnable(Context context, AssociationInfo info) {
        if (!supported(context)) throw new IllegalStateException("Companion API 36 is unavailable");
        if (info == null || info.isSelfManaged()) {
            throw new IllegalArgumentException("Expected a Bluetooth association");
        }
        int previous = associationId(context);
        if (previous >= 0 && previous != info.getId() && enabled(context)) {
            stopObserving(context, previous);
        }
        context.getSharedPreferences(PREFS, 0).edit()
            .putInt(ASSOCIATION_ID, info.getId())
            .putBoolean(ENABLED, true)
            .apply();
        try {
            ensureObserving(context);
        } catch (RuntimeException e) {
            context.getSharedPreferences(PREFS, 0).edit().putBoolean(ENABLED, false).apply();
            throw e;
        }
    }

    public static void enable(Context context) {
        if (!associationExists(context)) {
            throw new IllegalStateException("Связь с AirPods не найдена. Требуется привязка устройства.");
        }
        context.getSharedPreferences(PREFS, 0).edit().putBoolean(ENABLED, true).apply();
        try {
            ensureObserving(context);
        } catch (RuntimeException e) {
            context.getSharedPreferences(PREFS, 0).edit().putBoolean(ENABLED, false).apply();
            throw e;
        }
    }

    public static void ensureObserving(Context context) {
        if (!enabled(context)) return;
        if (!associationExists(context)) {
            context.getSharedPreferences(PREFS, 0).edit().putBoolean(ENABLED, false).apply();
            setObservation(context, "NO_ASSOCIATION");
            throw new IllegalStateException("Selected companion association no longer exists");
        }
        CompanionDeviceManager cdm = context.getSystemService(CompanionDeviceManager.class);
        if (cdm == null) throw new IllegalStateException("CompanionDeviceManager unavailable");
        // Android stores presence-observation registration; repeating this is harmless.
        cdm.startObservingDevicePresence(request(associationId(context)));
        setObservation(context, "OBSERVING");
        Log.i(TAG, "Companion presence observation enabled for association " + associationId(context));
    }

    public static void disable(Context context) {
        int id = associationId(context);
        context.getSharedPreferences(PREFS, 0).edit().putBoolean(ENABLED, false).apply();
        if (supported(context) && id >= 0) stopObserving(context, id);
        setObservation(context, "DISABLED");
        BridgeService.stopAutomaticIfRunning(context);
    }

    private static void stopObserving(Context context, int id) {
        CompanionDeviceManager cdm = context.getSystemService(CompanionDeviceManager.class);
        if (cdm == null) return;
        try {
            cdm.stopObservingDevicePresence(request(id));
        } catch (RuntimeException e) {
            // The user may have removed the association in Android settings.
            Log.w(TAG, "stopObservingDevicePresence: " + e.getMessage());
        }
    }

    public static String observation(Context context) {
        if (!enabled(context)) return "OFF";
        if (!associationExists(context)) return "NO_ASSOCIATION";
        return context.getSharedPreferences(PREFS, 0).getString(OBSERVATION, "PENDING");
    }

    static void setObservation(Context context, String value) {
        context.getSharedPreferences(PREFS, 0).edit().putString(OBSERVATION, value).apply();
    }
}
