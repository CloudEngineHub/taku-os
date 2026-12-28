package org.agentos.lab;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class NotificationListenerSetupTest {
    private static final class Access implements NotificationListenerSetup.Access {
        boolean granted, succeeds, revokedByUser;
        int unavailableCalls, grantAttempts, grantedChecks;
        public boolean granted() throws Exception {
            grantedChecks++;
            if (unavailableCalls > 0) {
                unavailableCalls--;
                throw new IOException("Notification service unavailable");
            }
            return granted;
        }
        public void grantDefault() {
            grantAttempts++;
            if (!revokedByUser && succeeds) granted = true;
        }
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
        if (!marker.isFile() || !access.granted || access.grantAttempts != 2) throw new AssertionError("Retry verified");
        access.granted = false;
        NotificationListenerSetup.initialize(marker, access);
        if (access.granted || access.grantAttempts != 2) throw new AssertionError("Revocation must persist");
        access.granted = true;
        NotificationListenerSetup.initialize(new File(args[0], "existing"), access);
        if (access.grantAttempts != 2) throw new AssertionError("Already granted");

        // Recover after transient service unavailability without restarting the broker.
        File transientMarker = new File(args[0], "transient");
        Access transientAccess = new Access();
        transientAccess.unavailableCalls = 2;
        transientAccess.succeeds = true;
        List<Long> delays = new ArrayList<>();
        Thread worker = NotificationListenerSetup.initializeAsync(
                transientMarker, transientAccess, new long[]{10L, 20L, 40L, 80L}, delays::add);
        if (worker == null) throw new AssertionError("Expected bounded retry worker");
        worker.join(3000);
        if (worker.isAlive()) throw new AssertionError("Retry worker must terminate");
        if (!transientMarker.isFile() || !transientAccess.granted || transientAccess.grantAttempts != 1
                || !delays.equals(List.of(10L, 20L))) {
            throw new AssertionError("Transient recovery failed: granted=" + transientAccess.granted
                    + " attempts=" + transientAccess.grantAttempts + " delays=" + delays);
        }
        // Manual revocation after recovery must never be regranted.
        transientAccess.granted = false;
        if (NotificationListenerSetup.initializeAsync(transientMarker, transientAccess, new long[]{10L}, delays::add) != null
                || transientAccess.granted || transientAccess.grantAttempts != 1) {
            throw new AssertionError("Revocation after transient recovery must persist");
        }

        // Explicit user revocation before marker exists stays ungranted and stops after bounded retries.
        File revokedMarker = new File(args[0], "revoked");
        Access revokedAccess = new Access();
        revokedAccess.succeeds = true;
        revokedAccess.revokedByUser = true;
        List<Long> revokedDelays = new ArrayList<>();
        Thread revokedWorker = NotificationListenerSetup.initializeAsync(
                revokedMarker, revokedAccess, new long[]{5L, 10L, 20L}, revokedDelays::add);
        if (revokedWorker == null) throw new AssertionError("Expected retry worker for failed initial attempt");
        revokedWorker.join(3000);
        if (revokedWorker.isAlive()) throw new AssertionError("Bounded retry worker must stop");
        if (revokedMarker.exists() || revokedAccess.granted || revokedAccess.grantAttempts != 4
                || !revokedDelays.equals(List.of(5L, 10L, 20L))) {
            throw new AssertionError("User revocation must not be regranted or marked complete");
        }

        // If marker appears before a scheduled retry runs, retries stop without calling grantDefault.
        File racingMarker = new File(args[0], "racing");
        Access racingAccess = new Access();
        racingAccess.unavailableCalls = 1;
        racingAccess.succeeds = true;
        Thread racingWorker = NotificationListenerSetup.initializeAsync(
                racingMarker, racingAccess, new long[]{5L, 10L}, ignored -> {
                    try {
                        if (!racingMarker.createNewFile() && !racingMarker.isFile()) throw new AssertionError("Marker create");
                    } catch (IOException failure) {
                        throw new AssertionError(failure);
                    }
                });
        if (racingWorker == null) throw new AssertionError("Expected retry worker");
        racingWorker.join(3000);
        if (racingWorker.isAlive() || racingAccess.granted || racingAccess.grantAttempts != 0) {
            throw new AssertionError("Rechecking marker before retry must stop without granting");
        }
        System.out.println("NotificationListenerSetupTest passed");
    }
}
