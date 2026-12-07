package org.wonday.pdf;

/**
 * Paged mode, a page longer than the view on the scroll axis (fit-width while the phone is held
 * sideways, or a zoomed page): whether a fling stays inside the page or turns it. PdfView's
 * {@code pageFillsScreen()} override asks this; plain Java, no Android types, so
 * tools/edge-pull/ can test it on the JVM.
 *
 * Why: AndroidPdfViewer's {@code DragPinchManager.onFling} keeps a fling inside the current page
 * whenever {@code pageFillsScreen()} says the page covers the view, and only flings to the next
 * page otherwise. That check ignores the fling's direction and compares floats strictly, while a
 * fling inside a page comes to rest at an int-truncated offset a fraction of a pixel short of the
 * page's end. At the bottom of a long page the page then still "fills the view", so every further
 * fling up stayed on it: the page could only be left by dragging more than half a screen
 * (user report 2026-12-07, the iOS twin of the same symptom). And exactly at an edge the check
 * said the opposite, so a fling back into the page would turn to the neighbouring page instead.
 */
final class PagingEdgeFling {
    /** Leave it to AndroidPdfViewer's own answer: the page fits the view, or another page shows. */
    static final int LIBRARY = -1;
    /** Keep the fling inside the current page. */
    static final int STAY = 0;
    /** Let the fling turn to the neighbouring page. */
    static final int TURN = 1;

    private PagingEdgeFling() {}

    /**
     * @param gapStart how far the view's start (top) lies past the current page's start, in px
     * @param gapEnd how far the view's end (bottom) lies before the current page's end, in px
     * @param pageLength the current page's length on the scroll axis, in px
     * @param viewLength the view's length on the scroll axis, in px
     * @param velocity the fling's velocity on the scroll axis, as MotionEvent reports it: negative
     *     when the finger moves toward the start (up), which brings the next page in
     * @param tolerance how close to an edge counts as at it, in px
     */
    static int decide(float gapStart, float gapEnd, float pageLength, float viewLength, float velocity, float tolerance) {
        if (pageLength <= viewLength + tolerance) return LIBRARY;
        if (gapStart < -tolerance || gapEnd < -tolerance) return LIBRARY;
        if (velocity < 0 && gapEnd <= tolerance) return TURN;
        if (velocity > 0 && gapStart <= tolerance) return TURN;
        return STAY;
    }
}
