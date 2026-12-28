package org.agentos.lab;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.util.Log;
import java.io.File;
import java.io.IOException;

/** Owner-only product default, applied after unlock by the system-UID broker. */
final class NotificationListenerSetup {
    private static final long[] RETRY_BACKOFF_MS = {2_000L, 5_000L, 10_000L, 20_000L, 30_000L};

    interface Access {
        boolean granted() throws Exception;
        void grantDefault() throws Exception;
    }

    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    static void initialize() {
        File marker = new File("/data/local/agentos/private/.notification-listener-initialized");
        initializeAsync(marker, platformAccess(), RETRY_BACKOFF_MS, Thread::sleep);
    }

    private static Access platformAccess() {
        ComponentName listener = new ComponentName("org.agentos.assistant",
                "org.agentos.assistant.NotificationAccessService");
        // The platform interface is absent from public SDK stubs. Keep userSet=false:
        // Android must honor Settings even if the broker died before writing the marker.
        return new Access() {
            private Object service() throws Exception {
                Object service = NotificationManager.class.getMethod("getService").invoke(null);
                if (service == null) throw new IOException("Notification service unavailable");
                return service;
            }
            public boolean granted() throws Exception {
                Class<?> api = Class.forName("android.app.INotificationManager");
                return (boolean) api.getMethod("isNotificationListenerAccessGrantedForUser",
                        ComponentName.class, int.class).invoke(service(), listener, 0);
            }
            public void grantDefault() throws Exception {
                Class<?> api = Class.forName("android.app.INotificationManager");
                api.getMethod("setNotificationListenerAccessGrantedForUser", ComponentName.class,
                        int.class, boolean.class, boolean.class).invoke(service(), listener, 0, true, false);
            }
        };
    }

    static Thread initializeAsync(File marker, Access access, long[] backoffMs, Sleeper sleeper) {
        if (marker.isFile()) return null;
        try {
            initialize(marker, access);
            return null;
        } catch (Exception failure) {
            warn("Could not initialize notification listener for user 0; scheduling retries", failure);
        }
        if (backoffMs == null || backoffMs.length == 0) return null;
        Thread worker = new Thread(() -> {
            for (int i = 0; i < backoffMs.length; i++) {
                try {
                    sleeper.sleep(backoffMs[i]);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (marker.isFile()) return;
                try {
                    initialize(marker, access);
                    return;
                } catch (Exception retryFailure) {
                    warn("Notification listener retry " + (i + 1) + "/" + backoffMs.length + " failed for user 0", retryFailure);
                }
            }
        }, "TakuNotificationSetup");
        worker.setDaemon(true);
        worker.start();
        return worker;
    }

    static void initialize(File marker, Access access) throws Exception {
        if (marker.isFile()) return;
        if (!access.granted()) {
            access.grantDefault();
            if (!access.granted()) throw new IOException("Notification listener access not granted or disabled by user");
        }
        if (!marker.createNewFile() && !marker.isFile()) throw new IOException("Listener marker unavailable");
    }

    private static void warn(String message, Exception failure) {
        try {
            Log.w("TakuNotifications", message, failure);
        } catch (RuntimeException stub) {
            if (!"Stub!".equals(stub.getMessage())) throw stub;
        }
    }

    private NotificationListenerSetup() {}
}
