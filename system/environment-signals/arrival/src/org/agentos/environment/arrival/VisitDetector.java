// SPDX-License-Identifier: Apache-2.0
package org.agentos.environment.arrival;

/** One stationary cluster, independent of the separate one-shot arrival watches. */
final class VisitDetector {
    static final long DWELL = 300_000, LEAVE = 120_000, GAP = 600_000;
    static final int RADIUS = 100;
    record Fix(long time, double lat, double lon, float accuracy) {
        boolean valid() {
            return time > 0 && Math.abs(lat) <= 90 && Math.abs(lon) <= 180
                    && accuracy > 0 && accuracy <= 65;
        }
        double distance(Fix other) {
            double a = Math.sin(Math.toRadians(lat - other.lat) / 2);
            double b = Math.sin(Math.toRadians(lon - other.lon) / 2);
            double h = a * a + Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(other.lat)) * b * b;
            return 12_742_000 * Math.asin(Math.sqrt(Math.min(1, h)));
        }
    }
    record Track(Fix anchor, long seen, long inside, Fix outside, int samples) {
        boolean confirmed() { return samples >= 3 && inside - anchor.time >= DWELL; }
        boolean stale(long now) { return now < seen || now - inside > GAP; }
    }
    record Step(Track track, long closedAt, boolean interrupted) {}

    static Step sample(Track current, Fix fix) {
        if (!fix.valid() || current != null && fix.time <= current.seen) return new Step(current, 0, false);
        Track fresh = new Track(fix, fix.time, fix.time, null, 1);
        if (current == null) return new Step(fresh, 0, false);
        if (current.stale(fix.time)) return new Step(fresh, current.inside, true);
        double distance = current.anchor.distance(fix);
        if (distance <= RADIUS) {
            return new Step(new Track(current.anchor, fix.time, fix.time, null, current.samples + 1), 0, false);
        }
        if (!current.confirmed()) return new Step(fresh, 0, false);
        // A noisy edge fix cannot prove departure. Two outside fixes must span LEAVE.
        Fix outside = null;
        if (distance > 150 + fix.accuracy) {
            outside = current.outside;
            if (outside == null) outside = fix;
            else if (fix.time - outside.time >= LEAVE) {
                // Preserve the first outside fix as the next arrival only if it is near this fix.
                if (outside.distance(fix) <= RADIUS)
                    fresh = new Track(outside, fix.time, fix.time, null, 2);
                return new Step(fresh, outside.time, false);
            }
        }
        return new Step(new Track(current.anchor, fix.time, current.inside, outside, current.samples), 0, false);
    }

    private VisitDetector() {}
}
