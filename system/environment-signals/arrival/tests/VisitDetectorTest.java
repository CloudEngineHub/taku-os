package org.agentos.environment.arrival;

import static org.agentos.environment.arrival.VisitDetector.*;

public final class VisitDetectorTest {
    private static final long START = 1_800_000_000_000L;
    static Fix at(int seconds, double meters) {
        return new Fix(START + seconds * 1000L, 37.7931 + meters / 111195, -122.3932, 8);
    }
    static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
    public static void main(String[] args) {
        check(!new Fix(START,Double.NaN,0,1).valid(), "NaN coordinate");
        check(!new Fix(START,0,181,1).valid(), "bad longitude");
        check(!new Fix(START,91,0,1).valid(), "bad latitude");
        check(!new Fix(START,0,0,0).valid(), "unknown accuracy");
        check(!new Fix(START,0,0,Float.NaN).valid(), "bad accuracy");
        Track sparse = sample(null,at(0,0)).track();
        sparse = sample(sparse,at(300,0)).track();
        check(!sparse.confirmed(), "two fixes cannot confirm a visit");
        Track t = null;
        for (int s = 0; s < 3600; s += 30) {
            t = sample(t, at(s, s * 12)).track();
            check(!t.confirmed(), "traffic");
        }
        for (int s = 0; s <= 8 * 3600; s += 60) {
            t = sample(t, at(s + 3600, 30 * Math.sin(s))).track();
            check(t.confirmed() == (s >= 300), "drift or threshold " + s);
        }
        Track original = t;
        check(t.stale(t.seen()-1), "clock reversal");
        check(!t.stale(t.seen()+GAP), "exact gap boundary");
        check(t.stale(t.seen()+GAP+1), "over gap");
        Track transit = sample(t,at(32460,300)).track();
        check(sample(transit,at(32579,900)).closedAt()==0, "short departure");
        check(sample(transit,at(32580,900)).track().anchor().equals(at(32580,900)), "no false stop in transit");
        check(sample(t, at(500, 300)).track() == t, "out of order");
        check(sample(t, at(32400, 300)).track() == t, "duplicate");
        check(sample(t, new Fix(t.seen()+1, 23, 4, 100)).track() == t, "inaccurate");
        t = sample(t, at(32460, 500)).track();
        t = sample(t, at(32520, 115)).track();
        check(t.outside() == null, "uncertain boundary");
        t = sample(t, at(32580, 0)).track();
        check(t.anchor().equals(original.anchor()), "single spike");
        t = sample(t, at(32640, 500)).track();
        Step next = sample(t, at(32760, 520));
        check(next.closedAt() == at(32640, 500).time() && !next.interrupted(), "first outside");
        t = sample(next.track(), at(32940, 480)).track();
        check(t.confirmed(), "next place");
        next = sample(t, at(33600, 500));
        check(next.interrupted() && next.closedAt() == t.inside() && !next.track().confirmed(), "signal gap");
        check(new Fix(1, 0, 179.9999, 3).distance(new Fix(1, 0, -179.9999, 3)) < 23, "dateline");
        System.out.println("Visit detector: traffic, dwelling, boundaries, repeat, gap and drift passed");
    }
}
