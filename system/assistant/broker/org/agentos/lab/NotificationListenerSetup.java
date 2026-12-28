package org.agentos.lab;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.util.Log;
import java.io.File;
import java.io.IOException;

/** Owner-only product default, applied after unlock by the system-UID broker. */
final class NotificationListenerSetup {
    interface Access {
        boolean granted() throws Exception;
        void grantDefault() throws Exception;
    }

    static void initialize() {
        File marker = new File("/data/local/agentos/private/.notification-listener-initialized");
        try {
            if (marker.isFile()) return;
            ComponentName listener = new ComponentName("org.agentos.assistant",
                    "org.agentos.assistant.NotificationAccessService");
            // The platform interface is absent from public SDK stubs. Keep userSet=false:
            // Android must honor Settings even if the broker died before writing the marker.
            Object service = NotificationManager.class.getMethod("getService").invoke(null);
            Class<?> api = Class.forName("android.app.INotificationManager");
            initialize(marker, new Access() {
                public boolean granted() throws Exception {
                    return (boolean) api.getMethod("isNotificationListenerAccessGrantedForUser",
                            ComponentName.class, int.class).invoke(service, listener, 0);
                }
                public void grantDefault() throws Exception {
                    api.getMethod("setNotificationListenerAccessGrantedForUser", ComponentName.class,
                            int.class, boolean.class, boolean.class).invoke(service, listener, 0, true, false);
                }
            });
        } catch (Exception failure) {
            Log.w("TakuNotifications", "Could not initialize notification listener for user 0", failure);
        }
    }

    static void initialize(File marker, Access access) throws Exception {
        if (marker.isFile()) return;
        if (!access.granted()) {
            access.grantDefault();
            if (!access.granted()) throw new IOException("Notification listener access not granted or disabled by user");
        }
        if (!marker.createNewFile() && !marker.isFile()) throw new IOException("Listener marker unavailable");
    }

    private NotificationListenerSetup() {}
}
