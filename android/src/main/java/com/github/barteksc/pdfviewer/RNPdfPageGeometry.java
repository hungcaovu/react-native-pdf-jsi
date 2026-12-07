package com.github.barteksc.pdfviewer;

import android.util.SizeF;

/**
 * Where each page sits inside a {@link PDFView}, for org.wonday.pdf.PdfView.
 *
 * Lives in AndroidPdfViewer's own package because the page layout it needs is package-private
 * there: {@code PDFView.pdfFile} and the {@code PdfFile} class itself. The public API (4.0.1) has
 * zoom and scroll offsets but no page offsets. Compiling against those members, rather than
 * reaching them by reflection, makes a library update that changes them fail the build instead
 * of silently mis-mapping taps.
 *
 * The mapping is the library's own: {@code DragPinchManager.checkLinkTapped} finds the page under a
 * tap the same way, and {@code PDFView.drawPart} places a page's bitmap at the same main-axis and
 * secondary-axis offsets.
 */
public final class RNPdfPageGeometry {
    private RNPdfPageGeometry() {}

    /**
     * How far the renderer moves page {@code pageIndex} across the scroll axis to centre it: X in
     * vertical mode, Y in horizontal mode, in current-zoom pixels. Non-zero only for a page
     * narrower (or shorter) than the document's largest. {@code PDFView.drawPart} applies it to
     * the page bitmap, but the canvas {@code onLayerDrawn} receives is not moved by it.
     */
    public static float secondaryPageOffset(PDFView view, int pageIndex) {
        PdfFile file = view.pdfFile;
        if (file == null) return 0f;
        return file.getSecondaryPageOffset(pageIndex, view.getZoom());
    }

    /**
     * Where the view sits on the current page along the scroll axis, as
     * {@code {gapStart, gapEnd, pageLength}} in current-zoom pixels: how far the view's start lies
     * past the page's start, how far the view's end lies before the page's end (both negative when
     * the view reaches beyond that edge), and the page's length. Measured exactly as
     * {@code PDFView.pageFillsScreen} measures it. Null when no document is shown.
     */
    public static float[] currentPageExtent(PDFView view) {
        PdfFile file = view.pdfFile;
        if (file == null || file.getPagesCount() == 0) return null;
        int page = view.getCurrentPage();
        if (page < 0 || page >= file.getPagesCount()) return null;
        float zoom = view.getZoom();
        boolean vertical = view.isSwipeVertical();
        float viewStart = -(vertical ? view.getCurrentYOffset() : view.getCurrentXOffset());
        float viewLength = vertical ? view.getHeight() : view.getWidth();
        float pageStart = file.getPageOffset(page, zoom);
        float pageLength = file.getPageLength(page, zoom);
        return new float[] {
            viewStart - pageStart,
            (pageStart + pageLength) - (viewStart + viewLength),
            pageLength,
        };
    }

    /**
     * The page under a point in the view's own coordinates (pixels, as {@code MotionEvent.getX/Y}
     * report them), as {@code {documentPageIndex, xOnPage, yOnPage, pageWidth, pageHeight}}: the
     * page's 0-based index in the PDF (not the viewer's own index, which differs when only some
     * pages are loaded, as singlePage does), the point on that page from its top-left corner, and
     * the page's size, all in current-zoom pixels — the space {@code onLayerDrawn} draws in. Null
     * when no document is shown, or when the point is in the gap between pages or beside a page
     * narrower than the view.
     */
    public static float[] pageAtViewPoint(PDFView view, float x, float y) {
        PdfFile file = view.pdfFile;
        if (file == null || file.getPagesCount() == 0) return null;
        float zoom = view.getZoom();
        boolean vertical = view.isSwipeVertical();
        float docX = x - view.getCurrentXOffset();
        float docY = y - view.getCurrentYOffset();
        int page = file.getPageAtOffset(vertical ? docY : docX, zoom);
        float mainOffset = file.getPageOffset(page, zoom);
        float secondaryOffset = file.getSecondaryPageOffset(page, zoom);
        SizeF size = file.getScaledPageSize(page, zoom);
        float xOnPage = docX - (vertical ? secondaryOffset : mainOffset);
        float yOnPage = docY - (vertical ? mainOffset : secondaryOffset);
        if (xOnPage < 0 || yOnPage < 0 || xOnPage > size.getWidth() || yOnPage > size.getHeight()) {
            return null;
        }
        int documentPage = file.documentPage(page);
        if (documentPage < 0) return null;
        return new float[] { documentPage, xOnPage, yOnPage, size.getWidth(), size.getHeight() };
    }
}
