# Paged mode: turning the page at the edge of a long page

What it checks: the two decisions behind "at the end of a page taller than the screen, a swipe on
turns the page" in paged mode (`enablePaging`), one per platform.

- **iOS:** `RNPDFEdgePullDirection` in `ios/RNPDFPdf/RNPDFEdgePull.h`. A page's own zoom
  scroller takes a swipe that starts while the page is still gliding or bouncing, and only
  rubber-bands it. `RNPDFPdfView`'s `scrollViewWillEndDragging:withVelocity:targetContentOffset:`
  therefore turns the page itself when the drag is released past the page's edge. It turns on a
  slow pull of 44 pt or more, or on a flick of 6 pt or more at 0.35 pt/ms toward the edge. It
  does not turn when the release flicks back into the page. A turn forward lands on the top of
  the next page; a turn back lands on the bottom of the previous one.
- **Android:** `PagingEdgeFling.decide` in `android/src/main/java/org/wonday/pdf/`.
  AndroidPdfViewer 4.0.1's `pageFillsScreen()` decides alone whether a fling stays inside the
  current page, and it ignores the fling's direction. Its fling inside a page stops at an
  int-truncated offset, a fraction of a pixel short of the page's end, and the strict float
  comparison then still says "fills". So every fling on from the bottom of a long page stayed on
  that page. `PdfView` overrides `pageFillsScreen()`. At an edge (within 2 dp) a fling toward that
  edge turns the page, and any other fling inside the page stays on it.

Reported 2026-12-07 on an iPhone 13 Pro Max held sideways, where the reader fits the page to the
width and the page becomes taller than the screen. The same holds for any zoomed page.

## Run

```bash
tools/edge-pull/run.sh
```

Needs clang and a JDK. Exits 0 only if both tests pass.

## Results

2026-12-07, macOS 27.2 (Apple clang, JDK on the Mac):

| test | checks | failures |
|---|---|---|
| `edge_pull_test` (iOS decision, with a sweep of 1,401 offsets × 81 velocities) | 113,500 | 0 |
| `PagingEdgeFlingTest` (Android decision, with a sweep of 2,251 positions × 41 velocities) | 92,309 | 0 |

`PagingEdgeFlingTest` also replays the library's own `pageFillsScreen()` comparison, taken from
the 4.0.1 bytecode, on the offset its fling leaves behind. For a page whose end is not a whole
pixel, the library still answers "fills" there, and the decision turns the page.

On the devices: the iOS build ran on the iPhone 13 Pro Max on 2026-12-07; the turn is checked by
hand there. The Android module compiles; no Android phone has run it.
