package org.agentos.lab;

import java.io.File;
import java.io.IOException;

public final class NotificationListenerSetupTest {
    private static final class Access implements NotificationListenerSetup.Access {
        boolean granted, succeeds;
        int attempts;
        public boolean granted() { return granted; }
        public void grantDefault() { attempts++; granted = succeeds; }
    }

    public static void main(String[] args) throws Exception {
        File marker = new File(args[0], "listener");
        Access access = new Access();
        try {
            NotificationListenerSetup.initialize(marker, access);
            throw new AssertionError("Silent no-op must fail");
        } catch (IOException expected) {
            if (marker.exists()) throw new AssertionError("No false completion");
        }
        access.succeeds = true;
        NotificationListenerSetup.initialize(marker, access);
        if (!marker.isFile() || !access.granted || access.attempts != 2) throw new AssertionError("Retry verified");
        access.granted = false;
        NotificationListenerSetup.initialize(marker, access);
        if (access.granted || access.attempts != 2) throw new AssertionError("Revocation must persist");
        access.granted = true;
        NotificationListenerSetup.initialize(new File(args[0], "existing"), access);
        if (access.attempts != 2) throw new AssertionError("Already granted");
        System.out.println("NotificationListenerSetupTest passed");
    }
}
