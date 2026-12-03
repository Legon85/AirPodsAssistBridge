package com.homelab.airpodsassistbridge;
import android.service.notification.NotificationListenerService;
public class MediaAccess extends NotificationListenerService {
 @Override public void onListenerConnected() { android.util.Log.i("APB", "notification listener connected"); }
}
