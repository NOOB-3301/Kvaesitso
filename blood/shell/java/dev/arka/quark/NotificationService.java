package dev.arka.quark;

import android.app.Notification;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.HashMap;
import java.util.Map;

/** Notification counts for badges. Android only runs it if the user turned on notification access. */
public final class NotificationService extends NotificationListenerService {
    static volatile Runnable changed;
    private static volatile NotificationService running;

    @Override public void onListenerConnected() { running = this; tell(); }
    @Override public void onListenerDisconnected() { running = null; tell(); }
    @Override public void onNotificationPosted(StatusBarNotification n) { tell(); }
    @Override public void onNotificationRemoved(StatusBarNotification n) { tell(); }

    private static void tell() { Runnable r = changed; if (r != null) r.run(); }

    static Map<String, Integer> counts() {
        Map<String, Integer> out = new HashMap<>();
        NotificationService s = running;
        if (s == null) return out;
        try {
            for (StatusBarNotification n : s.getActiveNotifications()) {
                if (n.isOngoing() || (n.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                out.merge(n.getPackageName(), 1, Integer::sum);
            }
        } catch (RuntimeException e) { /* disconnected in between */ }
        return out;
    }
}
