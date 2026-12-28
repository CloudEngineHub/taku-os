package org.agentos.nshgenui;

import java.util.List;
import org.agentos.nshgenui.ContentHeight.Frame;

/** How high a project says it is. The surface of a new Feed card is 280 dp, 734 px here. */
public final class ContentHeightTest {
    private static final int HOST = 734;
    private static final float DENSITY = 2.625f;

    private static void check(int expected, int actual, String message) {
        if (expected != actual) throw new AssertionError(message + ": " + actual + ", not " + expected);
    }

    private static Frame box(int top, int bottom, Frame... children) { return new Frame(top, bottom, List.of(children), children.length == 0); }

    /** Text, a scroll view or anything else that is as high as its frame. */
    private static Frame leaf(int top, int bottom) { return new Frame(top, bottom, List.of(), false); }

    private static int measure(int host, Frame... roots) { return ContentHeight.INSTANCE.of(List.of(box(0, host, roots)), host, DENSITY); }

    /** `TakuSurface`, which is as high as its host. */
    private static int surface(int host, Frame... children) { return measure(host, box(0, host, children)); }

    private static void aHighCardIsNotCutToItsFirstHeight() {
        check(1100, surface(HOST, box(0, 1100, leaf(0, 60), leaf(1000, 1100))), "the button below the sliders");
        check(1100, surface(1100, box(0, 1100, leaf(0, 60), leaf(1000, 1100))), "and it stays there");
    }

    private static void aLowCardTakesNoMoreThanItNeeds() {
        check(356, surface(HOST, box(0, 356, leaf(0, 356))), "a flight");
        check(356, surface(356, box(0, 356, leaf(0, 356))), "and it stays there");
    }

    private static void whatReachesOutOfItsParentsCounts() {
        Frame rows = box(0, 700, box(20, 600, leaf(0, 50), leaf(900, 980)));
        check(20 + 980, surface(HOST, rows), "the lowest view, through every parent");
        check(16 + 8 + 1200 + 16, surface(HOST, box(16, HOST - 16, box(8, HOST - 40, leaf(0, 1200)))), "a card stretched to its surface, with the padding of the surface");
        check(1200 + 6, measure(HOST, box(0, 500, leaf(0, 1200))), "a root of its own height");
    }

    private static void thePaddingBelowIsTheOneAbove() {
        check(42 + 1000 + 42, surface(HOST, box(42, 1042, leaf(0, 1000))), "a high panel");
        check(42 + 300 + 42, surface(HOST, box(42, 342, leaf(0, 300))), "a low one");
        check(300 + 200 + 63, surface(HOST, box(300, 500, leaf(0, 200))), "content in the middle has no such padding");
    }

    private static void aScrollViewIsAsHighAsItsFrame() {
        check(HOST, surface(HOST, leaf(0, 60), leaf(60, HOST)), "a list below a header");
        check(HOST, surface(HOST, leaf(42, HOST)), "which stands on the bottom edge");
    }

    /** What a card asks for, until it asks for what it has. */
    private static int settle(java.util.function.IntFunction<Frame> root) {
        int host = HOST;
        for (int turn = 0; turn < 8; turn++) {
            int asked = measure(host, root.apply(host));
            if (Math.abs(asked - host) < 4) return host;
            host = asked;
        }
        throw new AssertionError("never settles, now at " + host);
    }

    private static void everyCardSettles() {
        check(1100, settle(host -> box(0, host, box(0, 1100, leaf(0, 1100)))), "high");
        check(356, settle(host -> box(0, host, box(0, 356, leaf(0, 356)))), "low");
        check(406, settle(host -> box(0, 400, leaf(0, 360))), "a root of its own height with padding only below");
        check(400, settle(host -> box(0, host, box(0, 400, leaf(0, 360)))), "and one in a surface");
        check(HOST, settle(host -> box(0, host, leaf(42, 100), leaf(host - 60, host))), "a button held at the bottom edge");
        check(HOST, settle(host -> box(0, host, leaf(0, 300), box(host - 100, host + 40))), "a shape that bleeds out below");
        check(1000, settle(host -> box(0, host, box(0, 1000, leaf(0, 1000), box(900, 1100)))), "also out of a card that is high itself");
    }

    private static void nothingToMeasureIsNoHeight() {
        check(0, ContentHeight.INSTANCE.of(List.of(), HOST, DENSITY), "no root yet");
        check(0, surface(0), "no surface yet");
        check(HOST, surface(HOST), "an empty surface asks for nothing");
    }

    public static void main(String[] args) {
        aHighCardIsNotCutToItsFirstHeight();
        aLowCardTakesNoMoreThanItNeeds();
        whatReachesOutOfItsParentsCounts();
        thePaddingBelowIsTheOneAbove();
        aScrollViewIsAsHighAsItsFrame();
        everyCardSettles();
        nothingToMeasureIsNoHeight();
        System.out.println("ContentHeightTest passed");
    }
}
