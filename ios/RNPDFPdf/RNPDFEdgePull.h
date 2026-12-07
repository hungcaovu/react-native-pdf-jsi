// Paged mode on iOS, a page taller than the screen (the phone turned with fit-width, or a zoomed page):
// whether a drag released past one of the page's edges turns the page. Pure C so that
// tools/edge-pull/ can test it without UIKit; RNPDFPdfView.mm's
// scrollViewWillEndDragging:withVelocity:targetContentOffset: is the only caller.
//
// Why it is needed: the drag lands on the page's own zoom scroller, not on
// UIPageViewController's page turner. UIKit hands a swipe to the page turner only when it starts
// with the page at rest at its edge; one that starts while the page is still gliding or bouncing
// back only rubber-bands the page, so "at the end of the page, swiping up does nothing"
// (user report 2026-12-07, iPhone 13 Pro Max held sideways).
#ifndef RNPDFEdgePull_h
#define RNPDFEdgePull_h

// A slow pull this far past the edge (points) turns the page. The rubber band moves the page about
// half as far as the finger, so this is roughly a 90-100 pt pull.
#define RNPDF_EDGE_PULL_DISTANCE 44.0
// A flick turns the page once it is this far past the edge (points)...
#define RNPDF_EDGE_PULL_FLICK_DISTANCE 6.0
// ...and still moving this fast toward it (points per millisecond, UIKit's unit for the
// velocity scrollViewWillEndDragging: reports).
#define RNPDF_EDGE_PULL_FLICK_VELOCITY 0.35

// offset: the scroller's content offset on the page's scroll axis when the finger lifts.
// minOffset / maxOffset: the offsets of the page's two edges (-inset.top and
// contentSize - bounds + inset.bottom). velocity: positive toward larger offsets, i.e. toward the
// next page. Returns +1 to turn to the next page, -1 to the previous one, 0 to stay.
static inline int RNPDFEdgePullDirection(double offset, double minOffset, double maxOffset, double velocity) {
    if (maxOffset < minOffset) maxOffset = minOffset;  // a page shorter than the screen
    double pastEnd = offset - maxOffset;
    double pastStart = minOffset - offset;
    // A pull that ends with a flick back into the page is a change of mind, however far it went.
    if ((pastEnd >= RNPDF_EDGE_PULL_DISTANCE && velocity > -RNPDF_EDGE_PULL_FLICK_VELOCITY) ||
        (pastEnd >= RNPDF_EDGE_PULL_FLICK_DISTANCE && velocity >= RNPDF_EDGE_PULL_FLICK_VELOCITY)) {
        return 1;
    }
    if ((pastStart >= RNPDF_EDGE_PULL_DISTANCE && velocity < RNPDF_EDGE_PULL_FLICK_VELOCITY) ||
        (pastStart >= RNPDF_EDGE_PULL_FLICK_DISTANCE && velocity <= -RNPDF_EDGE_PULL_FLICK_VELOCITY)) {
        return -1;
    }
    return 0;
}

#endif /* RNPDFEdgePull_h */
