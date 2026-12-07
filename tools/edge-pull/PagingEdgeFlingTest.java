package org.wonday.pdf;

/**
 * Tests PagingEdgeFling (android/src/main/java/org/wonday/pdf/PagingEdgeFling.java) on the JVM.
 * Run with ./run.sh. Also replays AndroidPdfViewer 4.0.1's own pageFillsScreen() comparison on
 * the offsets its fling leaves behind, to show the stuck page the override fixes.
 */
public final class PagingEdgeFlingTest {
    private static int checks = 0;
    private static int failures = 0;

    private static void expect(int got, int want, String what) {
        checks++;
        if (got != want) {
            failures++;
            System.out.println("FAIL " + what + ": got " + got + ", want " + want);
        }
    }

    private static void expectTrue(boolean value, String what) {
        expect(value ? 1 : 0, 1, what);
    }

    // PDFView.pageFillsScreen() in AndroidPdfViewer 4.0.1 (vertical), from its bytecode:
    // start = -pageOffset; end = start - pageLength; start > yOffset && end < yOffset - height.
    private static boolean libraryFills(float pageOffset, float pageLength, float yOffset, float height) {
        float start = -pageOffset;
        float end = start - pageLength;
        return start > yOffset && end < yOffset - height;
    }

    public static void main(String[] args) {
        final float tol = 5.25f;   // 2 dp at density 2.625
        final float view = 1080;   // the view's height
        final float page = 3200;   // a fit-width page held sideways, taller than the view

        // The page fits the view: the library pages as it always did.
        expect(PagingEdgeFling.decide(0, 0, view, view, -3000, tol), PagingEdgeFling.LIBRARY, "page fits");
        // The next page already shows (a drag carried the view past the end): the library turns.
        expect(PagingEdgeFling.decide(2200, -40, page, view, -3000, tol), PagingEdgeFling.LIBRARY, "next page shows");
        expect(PagingEdgeFling.decide(-40, 2200, page, view, 3000, tol), PagingEdgeFling.LIBRARY, "previous page shows");

        // At the end of the page: a fling on turns, a fling back stays on the page.
        expect(PagingEdgeFling.decide(2120, 0.4f, page, view, -3000, tol), PagingEdgeFling.TURN, "bottom, fling on");
        expect(PagingEdgeFling.decide(2120, 0.4f, page, view, 3000, tol), PagingEdgeFling.STAY, "bottom, fling back");
        // At its start: mirrored.
        expect(PagingEdgeFling.decide(0, 2120, page, view, 3000, tol), PagingEdgeFling.TURN, "top, fling back");
        expect(PagingEdgeFling.decide(0, 2120, page, view, -3000, tol), PagingEdgeFling.STAY, "top, fling on");
        // Inside the page: every fling stays on it.
        expect(PagingEdgeFling.decide(1000, 1120, page, view, -3000, tol), PagingEdgeFling.STAY, "middle, fling on");
        expect(PagingEdgeFling.decide(1000, 1120, page, view, 3000, tol), PagingEdgeFling.STAY, "middle, fling back");
        // No velocity: nothing to turn with.
        expect(PagingEdgeFling.decide(2120, 0, page, view, 0, tol), PagingEdgeFling.STAY, "bottom, no velocity");
        // The tolerance boundary, on both sides of an edge.
        expect(PagingEdgeFling.decide(2120, tol, page, view, -1, tol), PagingEdgeFling.TURN, "just within tolerance");
        expect(PagingEdgeFling.decide(2120, tol + 0.01f, page, view, -1, tol), PagingEdgeFling.STAY, "just outside");
        expect(PagingEdgeFling.decide(2120, -tol, page, view, -1, tol), PagingEdgeFling.TURN, "a hair past the end");

        // The stuck page, replayed: the library's fling inside a page ends at (int) minY, minY =
        // pageEnd + height in its offset space. A non-integral page end leaves the view a fraction
        // of a pixel short of it, where the library still says "fills" - so a fling on from there
        // stayed inside the page, every time. The decision turns it.
        float pageOffset = 5432.6f;                       // page start, document pixels
        float minY = -(pageOffset + page) + view;          // the library's lower fling bound
        float restY = (int) minY;                          // where its OverScroller stops
        expectTrue(libraryFills(pageOffset, page, restY, view), "library says the page still fills at its end");
        float gapStart = -restY - pageOffset;
        float gapEnd = (pageOffset + page) - (-restY + view);
        expectTrue(gapEnd > 0 && gapEnd < 1, "the view stops less than a pixel short of the end");
        expect(PagingEdgeFling.decide(gapStart, gapEnd, page, view, -3000, tol), PagingEdgeFling.TURN,
            "the stuck fling now turns");
        // And exactly at an edge the library said "turn" whatever the direction.
        float exactOffset = 5000f;                          // integral, so nothing is truncated
        float exactRest = -(exactOffset + page) + view;
        expectTrue(!libraryFills(exactOffset, page, exactRest, view), "library says turn exactly at the end");
        expect(PagingEdgeFling.decide(page - view, 0, page, view, 3000, tol), PagingEdgeFling.STAY,
            "a fling back from exactly the end stays on the page");

        // Sweep: a turn only ever happens at an edge, toward that edge.
        for (int g = -50; g <= 2200; g += 1) {
            float gs = g;
            float ge = (page - view) - gs;
            for (int v = -5000; v <= 5000; v += 250) {
                int d = PagingEdgeFling.decide(gs, ge, page, view, v, tol);
                checks++;
                if (d == PagingEdgeFling.TURN) {
                    boolean onAtEnd = v < 0 && ge <= tol;
                    boolean backAtStart = v > 0 && gs <= tol;
                    if (!onAtEnd && !backAtStart) {
                        failures++;
                        System.out.println("FAIL sweep: turn at gaps " + gs + "/" + ge + " velocity " + v);
                    }
                }
            }
        }

        System.out.println("PagingEdgeFlingTest: " + checks + " checks, " + failures + " failures");
        System.exit(failures == 0 ? 0 : 1);
    }
}
