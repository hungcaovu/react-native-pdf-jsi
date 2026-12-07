# Paged mode on iOS: turning the page at the edge of a long page

What it checks: `RNPDFEdgePullDirection` in `ios/RNPDFPdf/RNPDFEdgePull.h`. It decides when a drag
released past the edge of a page taller than the screen turns the page in paged mode
(`enablePaging`).

Reported 2026-12-07 on an iPhone 13 Pro Max held sideways, where the reader fits the page to the
width and the page becomes taller than the screen. A zoomed page behaves the same way. The
symptom: at the end of the page, a swipe on often did not turn it. The swipe landed on the page's
own zoom scroller whenever the page was still gliding or bouncing, and only rubber-banded it.
UIKit hands a swipe to UIPageViewController's page turner only when the swipe starts with the
page at rest at its edge.

`RNPDFPdfView`'s `scrollViewWillEndDragging:withVelocity:targetContentOffset:` therefore turns
the page itself when the drag is released past the edge:

- a slow pull of 44 pt or more turns it;
- a flick of 6 pt or more at 0.35 pt/ms toward the edge turns it;
- a release that flicks back into the page does not;
- a drag that zoomed does not (a pinch whose last finger keeps panning).

A turn forward lands on the top of the next page, a turn back on the bottom of the previous one.

## Android needs nothing

AndroidPdfViewer (4.0.1, read from its bytecode) has no per-page scroller and no rubber band. A
drag moves the whole document, clamped only at the document's two ends (`PDFView.moveTo` checks
`getDocLen`, not the page). A fling is reported only after the finger has left the touch slop, and
the drag has already moved the view by that much. So a flick on from the bottom of a long page
has already crossed the page's end, `pageFillsScreen()` is false, and the library flings to the
next page. A slow drag turns once more than half of the next page shows, as a ViewPager does.

An override of `pageFillsScreen()` was tried in c95010b and taken out again. It acted only on a
view within 2 dp of an edge with no drag before the fling, a state a real gesture does not reach.
It also killed a sideways fling with a slight vertical drift at the end of a zoomed page, because
the library's `startPageFling` drops a fling that is more horizontal than vertical.

## Run

```bash
tools/edge-pull/run.sh
```

Needs clang. Exits 0 only if the test passes.

## Results

2026-12-07, macOS 27.2, Apple clang: `edge_pull_test` ran 113,500 checks with 0 failures. That
includes a sweep of 1,401 offsets × 81 velocities: a turn always lies past the edge it turns at,
and turning is monotonic in how far past the edge the release is.

This covers the threshold function only. The sign conventions, the landing edge and the report
to JS were checked by hand on the iPhone 13 Pro Max (Debug build of pdf-reader, 2026-12-07).
