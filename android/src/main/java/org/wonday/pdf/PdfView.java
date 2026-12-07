/**
 * Copyright (c) 2017-present, Wonday (@wonday.org)
 * All rights reserved.
 *
 * This source code is licensed under the MIT-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package org.wonday.pdf;

import java.io.File;

import android.content.ContentResolver;
import android.content.Context;
import android.util.SizeF;
import android.view.View;
import android.view.ViewGroup;
import android.util.Log;
import android.net.Uri;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.VelocityTracker;
import android.view.GestureDetector;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.Handler;

import com.facebook.react.bridge.ReadableArray;
import com.facebook.react.bridge.ReadableMap;
import android.os.Looper;

import io.legere.pdfiumandroid.util.Config;
import io.legere.pdfiumandroid.util.ConfigKt;
import io.legere.pdfiumandroid.util.AlreadyClosedBehavior;
import io.legere.pdfiumandroid.DefaultLogger;

import com.facebook.react.uimanager.ThemedReactContext;
import com.facebook.react.uimanager.UIManagerHelper;
import com.github.barteksc.pdfviewer.PDFView;
import com.github.barteksc.pdfviewer.RNPdfPageGeometry;
import com.github.barteksc.pdfviewer.listener.OnPageChangeListener;
import com.github.barteksc.pdfviewer.listener.OnLoadCompleteListener;
import com.github.barteksc.pdfviewer.listener.OnErrorListener;
import com.github.barteksc.pdfviewer.listener.OnTapListener;
import com.github.barteksc.pdfviewer.listener.OnDrawListener;
import com.github.barteksc.pdfviewer.listener.OnPageScrollListener;
import com.github.barteksc.pdfviewer.util.FitPolicy;
import com.github.barteksc.pdfviewer.util.Constants;
import com.github.barteksc.pdfviewer.link.LinkHandler;
import com.github.barteksc.pdfviewer.model.LinkTapEvent;

import com.facebook.react.bridge.ReactContext;
import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.bridge.ReactContext;
import com.facebook.react.uimanager.UIManagerModule;
import com.facebook.react.uimanager.events.EventDispatcher;
import com.facebook.react.uimanager.events.Event;
import com.facebook.react.uimanager.events.RCTEventEmitter;


import static java.lang.String.format;

import java.io.FileNotFoundException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.Gson;

import org.wonday.pdf.events.TopChangeEvent;

public class PdfView extends PDFView implements OnPageChangeListener,OnLoadCompleteListener,OnErrorListener,OnTapListener,OnDrawListener,OnPageScrollListener, LinkHandler {
    private int page = 1;               // start from 1
    /** While >= 1, ignore onPageChanged callbacks for other pages (stale events during jumpTo). #13 */
    private int programmaticTargetPage = -1;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable clearProgrammaticTargetRunnable = () -> programmaticTargetPage = -1;

    private void armProgrammaticJump(int targetPage) {
        programmaticTargetPage = targetPage;
        mainHandler.removeCallbacks(clearProgrammaticTargetRunnable);
        mainHandler.postDelayed(clearProgrammaticTargetRunnable, 500);
    }

    // Mirrors the iOS fork's _pageTransitionState (see RNPDFPdfView.mm): unlike iOS,
    // this library's jumpTo()/AnimationManager is a plain restartable ValueAnimator
    // with no OS-owned invariant to violate, so calling jumpTo() mid-gesture here
    // can't abort() the app the way it did on iOS (2026-09-15 crash investigation).
    // We still track the same three states, because the same *logical* bug exists
    // without the hard crash: a tap landing right after the user releases a swipe
    // (while our own page-fling animation is still settling) would otherwise be
    // forwarded as "pageSingleTap" and, with tapSentenceToPlay on, misread as a
    // deliberate tap-to-play - not the trailing edge of the swipe - and jumpTo()
    // would then cut off the still-playing fling under the user's thumb.
    private static final int PAGE_TRANSITION_IDLE = 0;
    private static final int PAGE_TRANSITION_USER_DRIVEN = 1;
    private static final int PAGE_TRANSITION_SETTLING = 2;
    private int pageTransitionState = PAGE_TRANSITION_IDLE;
    private int pageTransitionGeneration = 0;
    // Fallback for a fling that bounces back to the same page (no onPageChanged
    // fires to clear it authoritatively) - roughly this library's default page-fling
    // animation duration, so this rarely has to be the thing that resolves it.
    private static final long PAGE_TRANSITION_SETTLE_TIMEOUT_MS = 400;
    // Whether the current touch is a page-turn gesture at all. A plain tap used to start the
    // settle too (every ACTION_UP did), and the library confirms a single tap only once its
    // double-tap timeout (~300 ms) has passed - inside the 400 ms window - so onTap dropped
    // every single tap, and onDoubleTap the second tap of every double tap. Same bug, same rule
    // as the iOS fix (2005566): a touch that moved nothing settles only if it landed while a
    // transition was already unwinding.
    private final int touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
    private float touchDownX = 0;
    private float touchDownY = 0;
    private boolean touchMoved = false;
    private boolean touchDownDuringTransition = false;
    // The current touch's velocity when the finger lifted, for pageFillsScreen() below: the
    // library's fling callback asks that question without saying which way the fling goes.
    private VelocityTracker touchVelocityTracker;
    private float releaseVelocityX = 0;
    private float releaseVelocityY = 0;
    // How close to a page's edge counts as at it (see PagingEdgeFling): a fling inside a page
    // stops a fraction of a pixel short of its end.
    private final float pageEdgeTolerancePx = 2 * getResources().getDisplayMetrics().density;

    // The underlying AndroidPdfViewer library only exposes a confirmed single
    // tap via OnTapListener (its own internal GestureDetector swallows the
    // double tap for its zoom cycling, see PdfManager's enableDoubletap).
    // There's no library hook for "a double tap happened", so we run our own
    // GestureDetector in parallel purely to observe and report it to JS -
    // it never calls requestDisallowInterceptTouchEvent or otherwise
    // consumes the stream, so it can't interfere with the library's own
    // gesture handling (pan/pinch/its double-tap-zoom all still work as
    // today; see mirrors onDoubleTap in iOS's handleDoubleTap:).
    private final GestureDetector doubleTapDetector = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
        @Override
        public boolean onDoubleTap(MotionEvent e) {
            // Same end-of-swipe guard as onTap below - a double tap landing
            // while a page transition is still settling is the tail of a
            // swipe, not a deliberate double tap.
            if (pageTransitionState != PAGE_TRANSITION_IDLE) {
                showLog(format("onDoubleTap: ignoring - page transition state=%d (not Idle)", pageTransitionState));
                return true;
            }
            emitTapMessage("pageDoubleTap", e.getX(), e.getY());
            return true;
        }

        // A long press reports "pageLongPress|page|x|y|px|py", like a tap (emitTapMessage), so a
        // host can pick the word under the finger. Not when the finger landed while a page turn was
        // still settling, nor after it moved (a drag that paused). Not pageTransitionState: a finger
        // that is still down has made it USER_DRIVEN since its ACTION_DOWN, so it is never Idle here.
        @Override
        public void onLongPress(MotionEvent e) {
            if (touchDownDuringTransition || touchMoved) {
                showLog(format("onLongPress: ignoring - landed during a transition=%b, moved=%b", touchDownDuringTransition, touchMoved));
                return;
            }
            emitTapMessage("pageLongPress", e.getX(), e.getY());
        }
    });

    /**
     * "type|page|x|y|px|py". x, y stay MotionEvent pixels for existing callers. page is the page
     * under the finger, which in continuous mode need not be the current page; px, py are the tap
     * on that page in the space every rect prop uses (PDF points, bottom-left origin), computed as
     * the exact inverse of onLayerDrawn's rect drawing. The old "type|page|x|y", with the current
     * page, when the tap is on no page. Also four fields, with the tapped page, while that page's
     * point size is not measured yet: onLayerDrawn measures the current page in the background,
     * and a tap on another visible page (continuous mode) starts its measurement here.
     */
    private void emitTapMessage(String type, float x, float y) {
        String message = type + "|" + page + "|" + x + "|" + y;
        float[] hit = RNPdfPageGeometry.pageAtViewPoint(this, x, y);
        if (hit != null) {
            int pageIndex = (int) hit[0];
            float[] sizePt = SearchRegistry.getPageSizePoints(pdfId, pageIndex);
            if (sizePt != null && sizePt.length >= 2 && sizePt[0] > 0 && sizePt[1] > 0 && hit[3] > 0 && hit[4] > 0) {
                float px = hit[1] * sizePt[0] / hit[3];
                float py = sizePt[1] - hit[2] * sizePt[1] / hit[4];
                message = type + "|" + (pageIndex + 1) + "|" + x + "|" + y + "|" + px + "|" + py;
            } else {
                message = type + "|" + (pageIndex + 1) + "|" + x + "|" + y;
                SearchRegistry.ensurePageSizePointsAsync(pdfId, this.path, getContext().getApplicationContext(), pageIndex, null);
            }
        }
        WritableMap event = Arguments.createMap();
        event.putString("message", message);

        ThemedReactContext context = (ThemedReactContext) getContext();
        EventDispatcher dispatcher = UIManagerHelper.getEventDispatcherForReactTag(context, getId());
        int surfaceId = UIManagerHelper.getSurfaceId(this);

        TopChangeEvent tce = new TopChangeEvent(surfaceId, getId(), event);

        if (dispatcher != null) {
            dispatcher.dispatchEvent(tce);
        }
    }

    private void beginSettlingAfterUserGestureEnd() {
        pageTransitionState = PAGE_TRANSITION_SETTLING;
        final int generation = ++pageTransitionGeneration;
        mainHandler.postDelayed(() -> {
            if (pageTransitionGeneration != generation) {
                // A new touch started while we were waiting this out - that
                // gesture owns the state now, leave it alone.
                return;
            }
            pageTransitionState = PAGE_TRANSITION_IDLE;
            showLog("page transition settled (timeout) -> Idle");
        }, PAGE_TRANSITION_SETTLE_TIMEOUT_MS);
    }

    // Measured before super.dispatchTouchEvent, so the velocity is known by the time the
    // library's own gesture detector reports the fling inside it.
    private void trackReleaseVelocity(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (touchVelocityTracker == null) {
                touchVelocityTracker = VelocityTracker.obtain();
            } else {
                touchVelocityTracker.clear();
            }
            releaseVelocityX = 0;
            releaseVelocityY = 0;
        }
        if (touchVelocityTracker == null) return;
        touchVelocityTracker.addMovement(event);
        if (action == MotionEvent.ACTION_UP) {
            touchVelocityTracker.computeCurrentVelocity(1000);
            releaseVelocityX = touchVelocityTracker.getXVelocity();
            releaseVelocityY = touchVelocityTracker.getYVelocity();
        } else if (action == MotionEvent.ACTION_CANCEL) {
            releaseVelocityX = 0;
            releaseVelocityY = 0;
        }
    }

    /**
     * Asked only by the library's fling handling (DragPinchManager.onFling): true keeps the fling
     * inside the current page, false lets it turn to the neighbouring page. In paged mode the
     * answer at a long page's edges goes by the fling's direction - see PagingEdgeFling.
     */
    @Override
    public boolean pageFillsScreen() {
        boolean fills = super.pageFillsScreen();
        if (!enablePaging) return fills;
        float[] extent = RNPdfPageGeometry.currentPageExtent(this);
        if (extent == null) return fills;
        boolean vertical = isSwipeVertical();
        int decision = PagingEdgeFling.decide(
            extent[0],
            extent[1],
            extent[2],
            vertical ? getHeight() : getWidth(),
            vertical ? releaseVelocityY : releaseVelocityX,
            pageEdgeTolerancePx);
        if (decision == PagingEdgeFling.LIBRARY) return fills;
        boolean stay = decision == PagingEdgeFling.STAY;
        if (stay != fills) {
            showLog(format("edge fling: page %d gaps %.1f/%.1f px, velocity %.0f px/s -> %s (library said %s)",
                getCurrentPage() + 1, extent[0], extent[1], vertical ? releaseVelocityY : releaseVelocityX,
                stay ? "stay on the page" : "turn the page", fills ? "stay" : "turn"));
        }
        return stay;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        doubleTapDetector.onTouchEvent(event);
        trackReleaseVelocity(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchDownDuringTransition = pageTransitionState != PAGE_TRANSITION_IDLE;
                touchDownX = event.getX();
                touchDownY = event.getY();
                touchMoved = false;
                pageTransitionState = PAGE_TRANSITION_USER_DRIVEN;
                ++pageTransitionGeneration;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                // A second finger: a pinch, never a tap.
                touchMoved = true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!touchMoved && Math.hypot(event.getX() - touchDownX, event.getY() - touchDownY) > touchSlop) {
                    touchMoved = true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (pageTransitionState == PAGE_TRANSITION_USER_DRIVEN) {
                    if (touchMoved || touchDownDuringTransition) {
                        beginSettlingAfterUserGestureEnd();
                    } else {
                        pageTransitionState = PAGE_TRANSITION_IDLE;
                    }
                }
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(event);
    }
    private boolean horizontal = false;
    private float scale = 1;
    private float minScale = 1;
    private float maxScale = 3;
    private String path;
    private int spacing = 10;
    private String password = "";
    private boolean enableAntialiasing = true;
    private boolean enableAnnotationRendering = true;
    private boolean enableDoubleTapZoom = true;
    private boolean nightModeEnabled = false;

    private boolean enablePaging = false;
    private boolean autoSpacing = false;
    private boolean pageFling = false;
    private boolean pageSnap = false;
    private FitPolicy fitPolicy = FitPolicy.WIDTH;
    private boolean singlePage = false;
    private boolean scrollEnabled = true;
    private String pdfId = null;

    private String decelerationRate = "normal"; // "normal", "fast", "slow"

    private float originalWidth = 0;
    private float lastPageWidth = 0;
    
    // Track if document needs reload (FIX: Prevent recreation on prop changes)
    private boolean needsReload = true;
    private String lastLoadedPath = null;
    // Last page actually jumped/scrolled to. onAfterUpdateTransaction calls drawPdf() after
    // *every* prop commit (highlightRects included, which changes on every sentence advance),
    // not just page/path changes — without this guard drawPdf()'s "skip reload" branch below
    // would re-jumpTo the current page on every such commit, forcing a scroll-to-page-top even
    // when the page never changed (visible as the reader "going back" to earlier sentences).
    private int lastAppliedPage = -1;
    private float lastPageHeight = 0;
    private boolean loadCompleteDispatched = false;
    private int lastKnownPageCount = 0;

    // used to store the parameters for `super.onSizeChanged`
    private int oldW = 0;
    private int oldH = 0;

    /** Search highlight rects: list of { page (1-based), rect "left,top,right,bottom" in PDF points } */
    private List<HighlightRect> highlightRects = new ArrayList<>();
    private static final int HIGHLIGHT_COLOR = Color.argb(80, 255, 255, 0);
    private final Paint highlightPaint = new Paint();

    /** The word being read aloud — same shape as highlightRects, drawn after (over) them. */
    private List<HighlightRect> wordHighlightRects = new ArrayList<>();
    private static final int WORD_HIGHLIGHT_COLOR = Color.argb(102, 255, 140, 0);
    private final Paint wordHighlightPaint = new Paint();

    /** Vocabulary underlines: finished strips from JS, same shape as highlightRects, drawn under them. */
    private List<HighlightRect> vocabUnderlineRects = new ArrayList<>();
    private static final int VOCAB_UNDERLINE_COLOR = Color.argb(179, 0, 122, 255);
    private final Paint vocabUnderlinePaint = new Paint();

    /** "Ink" rendering, see setPageGrayscale/setPageTint. 0 + 0 is the page as the PDF has it. */
    private float pageGrayscale = 0f;
    private int pageTint = 0;

    /** Header/footer skip-zone bands — same shape/units as highlightRects, drawn as a hatch instead of a solid fill. */
    private List<HighlightRect> skipZoneRects = new ArrayList<>();
    // ~20% more transparent than the original 56/140 alphas (2026-09-30 follow-up).
    private static final int SKIP_ZONE_TINT_COLOR = Color.argb(45, 128, 128, 128);
    private static final int SKIP_ZONE_HATCH_COLOR = Color.argb(112, 64, 64, 64);
    private final Paint skipZoneTintPaint = new Paint();
    private final Paint skipZoneHatchPaint = new Paint();

    public PdfView(Context context, AttributeSet set){
        super(context, set);
        ConfigKt.setPdfiumConfig(new Config(new DefaultLogger(), AlreadyClosedBehavior.IGNORE));
        highlightPaint.setColor(HIGHLIGHT_COLOR);
        highlightPaint.setStyle(Paint.Style.FILL);
        wordHighlightPaint.setColor(WORD_HIGHLIGHT_COLOR);
        wordHighlightPaint.setStyle(Paint.Style.FILL);
        vocabUnderlinePaint.setColor(VOCAB_UNDERLINE_COLOR);
        vocabUnderlinePaint.setStyle(Paint.Style.FILL);
        skipZoneTintPaint.setColor(SKIP_ZONE_TINT_COLOR);
        skipZoneTintPaint.setStyle(Paint.Style.FILL);
        // FILL + a tiled BitmapShader (built once, see buildSkipZoneHatchShader below) instead
        // of a per-frame loop of canvas.drawLine calls (as this used to be): onLayerDrawn runs
        // on every zoom/pan delta same as iOS's -drawRect:, and stroking dozens of individual
        // lines into a full-width header/footer band on every one of those frames was real,
        // visible lag — the hatch fell behind the page during a live pinch, unlike the single
        // canvas.drawRect used for highlightRects, which never showed the same lag (iOS hit
        // the identical issue and fix — see RNPDFPdfView.mm's skipZoneHatchTile).
        skipZoneHatchPaint.setColor(SKIP_ZONE_HATCH_COLOR);
        skipZoneHatchPaint.setStyle(Paint.Style.FILL);
        skipZoneHatchPaint.setShader(buildSkipZoneHatchShader());
    }

    /** Entry for one highlight: page (1-based) and rect in PDF points "left,top,right,bottom". */
    private static class HighlightRect {
        final int page;
        final float left, top, right, bottom;

        HighlightRect(int page, float left, float top, float right, float bottom) {
            this.page = page;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }

    @Override
    public void onPageChanged(int page, int numberOfPages) {
        // pdf lib page start from 0, convert it to our page (start from 1)
        int pageOneBased = page + 1;
        if (programmaticTargetPage >= 1 && pageOneBased != programmaticTargetPage) {
            showLog(format("onPageChanged: skip stale page %d during programmatic jump to %d", pageOneBased, programmaticTargetPage));
            return;
        }
        if (programmaticTargetPage >= 1 && pageOneBased == programmaticTargetPage) {
            mainHandler.removeCallbacks(clearProgrammaticTargetRunnable);
            programmaticTargetPage = -1;
        }
        // Authoritative "the library actually landed on a page" signal - same role
        // PDFViewPageChangedNotification plays on iOS. Cuts the Settling window
        // short instead of waiting out PAGE_TRANSITION_SETTLE_TIMEOUT_MS.
        if (pageTransitionState == PAGE_TRANSITION_SETTLING) {
            ++pageTransitionGeneration;
            pageTransitionState = PAGE_TRANSITION_IDLE;
        }
        page = pageOneBased;
        this.page = page;
        lastAppliedPage = page;
        showLog(format("%s %s / %s", path, page, numberOfPages));
        
        // Store page count when we get it (useful for loadComplete dispatch)
        if (numberOfPages > 0 && lastKnownPageCount == 0) {
            lastKnownPageCount = numberOfPages;
        }
        
        // Note: We don't dispatch loadComplete from onPageChanged anymore because:
        // 1. The PDF library's onLoad callback should call loadComplete() directly
        // 2. If it doesn't, we've already fixed it in loadComplete() with delayed dispatch
        // 3. This prevents duplicate loadComplete events
        // The delayed dispatch in loadComplete() ensures React component is ready

        WritableMap event = Arguments.createMap();
        event.putString("message", "pageChanged|"+page+"|"+numberOfPages);

        ThemedReactContext context = (ThemedReactContext) getContext();
        EventDispatcher dispatcher = UIManagerHelper.getEventDispatcherForReactTag(context, getId());
        int surfaceId = UIManagerHelper.getSurfaceId(this);

        TopChangeEvent tce = new TopChangeEvent(surfaceId, getId(), event);

        if (dispatcher != null) {
            dispatcher.dispatchEvent(tce);
        }

//        ReactContext reactContext = (ReactContext)this.getContext();
//        reactContext.getJSModule(RCTEventEmitter.class).receiveEvent(
//            this.getId(),
//            "topChange",
//            event
//         );
    }

    // In some cases Yoga (I think) will measure the view only along one axis first, resulting in
    // onSizeChanged being called with either w or h set to zero. This in turn starts the rendering
    // of the pdf under the hood with one dimension being set to zero and the follow-up call to
    // onSizeChanged with the correct dimensions doesn't have any effect on the already started process.
    // The offending class is DecodingAsyncTask, which tries to get width and height of the pdfView
    // in the constructor, and is created as soon as the measurement is complete, which in some cases
    // may be incomplete as described above.
    // By delaying calling super.onSizeChanged until the size in both dimensions is correct we are able
    // to prevent this from happening.
    //
    // I'm not sure whether the second condition is necessary, but without it, it would be impossible
    // to set the dimensions to zero after first measurement.
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        if ((w > 0 && h > 0) || this.oldW > 0 || this.oldH > 0) {
            super.onSizeChanged(w, h, this.oldW, this.oldH);
            this.oldW = w;
            this.oldH = h;
        }
    }

    @Override
    public void loadComplete(int numberOfPages) {
        // Prevent duplicate calls - if already dispatched, skip
        if (loadCompleteDispatched) {
            showLog("loadComplete: Already dispatched, skipping duplicate call");
            return;
        }
        showLog("loadComplete called with " + numberOfPages + " pages, loadCompleteDispatched=" + loadCompleteDispatched);
        // Store the page count for later use
        lastKnownPageCount = numberOfPages;
        
        float width = 0;
        float height = 0;
        
        try {
            SizeF pageSize = getPageSize(0);
            if (pageSize != null) {
                width = pageSize.getWidth();
                height = pageSize.getHeight();
            }
        } catch (Exception e) {
            showLog("Error getting page size in loadComplete: " + e.getMessage());
            // Continue with default values to ensure event is dispatched
        }

        try {
            this.zoomTo(this.scale);
        } catch (Exception e) {
            showLog("Error setting zoom in loadComplete: " + e.getMessage());
            // Continue even if zoom fails
        }
        
        WritableMap event = Arguments.createMap();

        //create a new json Object for the TableOfContents
        Gson gson = new Gson();
        String tableOfContents = "";
        try {
            tableOfContents = gson.toJson(this.getTableOfContents());
        } catch (Exception e) {
            showLog("Error serializing table of contents: " + e.getMessage());
            // Continue with empty table of contents
        }
        
        // Include path in loadComplete message for reliable access in JS
        String pathValue = this.path != null ? this.path : "";
        event.putString("message", "loadComplete|"+numberOfPages+"|"+width+"|"+height+"|"+pathValue+"|"+tableOfContents);

        ThemedReactContext context = (ThemedReactContext) getContext();
        final EventDispatcher dispatcher = UIManagerHelper.getEventDispatcherForReactTag(context, getId());
        int surfaceId = UIManagerHelper.getSurfaceId(this);

        final TopChangeEvent tce = new TopChangeEvent(surfaceId, getId(), event);

        if (dispatcher != null) {
            showLog("loadComplete: Dispatching event with message: " + event.getString("message"));
            // Post to next frame to ensure React component is ready to receive events
            // This fixes timing issues where event is dispatched before component is mounted
            final PdfView self = this;
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    if (dispatcher != null) {
                        dispatcher.dispatchEvent(tce);
                        self.loadCompleteDispatched = true;
                        showLog("loadComplete: Event dispatched successfully (delayed)");
                    }
                    if (self.pdfId != null && self.path != null) {
                        SearchRegistry.registerPath(self.pdfId, self.path);
                    }
                }
            });
        } else {
            showLog("EventDispatcher is null, cannot dispatch loadComplete event");
        }
        //        ReactContext reactContext = (ReactContext)this.getContext();
//        reactContext.getJSModule(RCTEventEmitter.class).receiveEvent(
//            this.getId(),
//            "topChange",
//            event
//         );

        //Log.e("ReactNative", gson.toJson(this.getTableOfContents()));

    }

    @Override
    public void onError(Throwable t){
        WritableMap event = Arguments.createMap();
        if (t.getMessage().contains("Password required or incorrect password")) {
            event.putString("message", "error|Password required or incorrect password.");
        } else {
            event.putString("message", "error|"+t.getMessage());
        }

        ThemedReactContext context = (ThemedReactContext) getContext();
        EventDispatcher dispatcher = UIManagerHelper.getEventDispatcherForReactTag(context, getId());
        int surfaceId = UIManagerHelper.getSurfaceId(this);

        TopChangeEvent tce = new TopChangeEvent(surfaceId, getId(), event);

        if (dispatcher != null) {
            dispatcher.dispatchEvent(tce);
        }

//        ReactContext reactContext = (ReactContext)this.getContext();
//        reactContext.getJSModule(RCTEventEmitter.class).receiveEvent(
//            this.getId(),
//            "topChange",
//            event
//         );
    }

    @Override
    public void onPageScrolled(int page, float positionOffset){

        // maybe change by other instance, restore zoom setting
        Constants.Pinch.MINIMUM_ZOOM = this.minScale;
        Constants.Pinch.MAXIMUM_ZOOM = this.maxScale;

    }

    @Override
    public boolean onTap(MotionEvent e){

        // A tap can still land while we're Settling from a just-released swipe/
        // fling (see pageTransitionState above). That's the trailing edge of the
        // swipe arriving a beat late, not the user deliberately tapping a
        // sentence to play it - forward only taps seen once the page has fully
        // settled (Idle). Still return true so the base view treats it as
        // consumed rather than falling through to some other gesture path.
        if (pageTransitionState != PAGE_TRANSITION_IDLE) {
            showLog(format("onTap: ignoring - page transition state=%d (not Idle)", pageTransitionState));
            return true;
        }

        // maybe change by other instance, restore zoom setting
        //Constants.Pinch.MINIMUM_ZOOM = this.minScale;
        //Constants.Pinch.MAXIMUM_ZOOM = this.maxScale;

        emitTapMessage("pageSingleTap", e.getX(), e.getY());

        // process as tap
         return true;

    }

    @Override
    public void onLayerDrawn(Canvas canvas, float pageWidth, float pageHeight, int displayedPage){
        // Called once per page drawn (onDrawAll, see loadPdf). The zoom tracking below compares one
        // call's page size with the previous call's, so it may only ever see the current page:
        // fed a neighbouring page of a different size, it would report a scale change every frame
        // and JS would push that "zoom" back as the scale prop.
        if (displayedPage == getCurrentPage()) {
            trackScaleChange(pageWidth, pageHeight);
        }
        drawOverlays(canvas, pageWidth, pageHeight, displayedPage);
    }

    private void trackScaleChange(float pageWidth, float pageHeight) {
        if (originalWidth == 0) {
            originalWidth = pageWidth;
        }

        if (lastPageWidth>0 && lastPageHeight>0 && (pageWidth!=lastPageWidth || pageHeight!=lastPageHeight)) {
            // maybe change by other instance, restore zoom setting
            Constants.Pinch.MINIMUM_ZOOM = this.minScale;
            Constants.Pinch.MAXIMUM_ZOOM = this.maxScale;

            WritableMap event = Arguments.createMap();
            event.putString("message", "scaleChanged|"+(pageWidth/originalWidth));
            ThemedReactContext context = (ThemedReactContext) getContext();
            EventDispatcher dispatcher = UIManagerHelper.getEventDispatcherForReactTag(context, getId());
            int surfaceId = UIManagerHelper.getSurfaceId(this);

            TopChangeEvent tce = new TopChangeEvent(surfaceId, getId(), event);

            if (dispatcher != null) {
                dispatcher.dispatchEvent(tce);
            }
//            ReactContext reactContext = (ReactContext)this.getContext();
//            reactContext.getJSModule(RCTEventEmitter.class).receiveEvent(
//                this.getId(),
//                "topChange",
//                event
//             );
        }

        lastPageWidth = pageWidth;
        lastPageHeight = pageHeight;
    }

    /** One page's overlays: skip zones, vocabulary underlines, the sentence band, the word being
     *  read, each filtered to `displayedPage`, on the canvas drawWithListener has already moved to
     *  that page. */
    private void drawOverlays(Canvas canvas, float pageWidth, float pageHeight, int displayedPage) {
        boolean anyRects = !highlightRects.isEmpty() || !skipZoneRects.isEmpty()
                || !vocabUnderlineRects.isEmpty() || !wordHighlightRects.isEmpty();
        if (!anyRects && pdfId != null) {
            // Nothing to draw, but a tap maps through this page's point size (emitTapMessage):
            // measure it in the background now, so the first tap on the page already has it.
            // A cache lookup once measured.
            SearchRegistry.ensurePageSizePointsAsync(pdfId, this.path, getContext().getApplicationContext(), displayedPage, null);
        }
        if (anyRects && pdfId != null) {
            int pageOneBased = displayedPage + 1;
            try {
                float pdfW = 0, pdfH = 0;
                // Must be the *actual* PDF point size (same space PDFTextModule.getPageSize
                // hands to JS for OCR highlight-rect math) — NOT PDFView/PdfFile's own
                // getPageSize(int), which returns a view-fit-scaled size in an unrelated unit
                // space and silently misplaces every highlight rect if used here.
                //
                // Read-only, non-blocking lookup: onLayerDrawn runs on the UI thread during the
                // view's own draw pass, so measuring the page (file I/O + native Pdfium calls)
                // synchronously here is not an option — it's slow enough to jank on its own, and
                // risks deadlocking against the renderer's own concurrent native Pdfium calls.
                // On a cache miss we kick off the measurement in the background and just skip
                // drawing the highlight for this frame; ensurePageSizePointsAsync's onReady
                // (postInvalidate) redraws once the real size is known and cached.
                float[] sizePt = SearchRegistry.getPageSizePoints(pdfId, displayedPage);
                if (sizePt != null && sizePt.length >= 2 && sizePt[0] > 0 && sizePt[1] > 0) {
                    pdfW = sizePt[0];
                    pdfH = sizePt[1];
                } else {
                    SearchRegistry.ensurePageSizePointsAsync(pdfId, this.path, getContext().getApplicationContext(), displayedPage, this::postInvalidate);
                }
                if (pdfW > 0 && pdfH > 0) {
                    float scaleX = pageWidth / pdfW;
                    float scaleY = pageHeight / pdfH;
                    // The library centres a page narrower (or shorter) than the document's largest
                    // when it draws the page, but hands this callback a canvas without that shift:
                    // apply it, or every rect on such a page lands beside its text. 0 for a
                    // document whose pages share one size. emitTapMessage maps taps through the
                    // same offset (RNPdfPageGeometry), so a tap on a drawn rect hits that rect.
                    float centring = RNPdfPageGeometry.secondaryPageOffset(this, displayedPage);
                    canvas.save();
                    try {
                        if (isSwipeVertical()) {
                            canvas.translate(centring, 0);
                        } else {
                            canvas.translate(0, centring);
                        }
                        // Skip-zone hatch drawn first (underneath), same page->canvas math as the
                        // highlight rects below — this is the PDF page's own render canvas (already
                        // reflecting the current zoom level via pageWidth/pageHeight), so unlike the
                        // old JS-side screen-space overlay it stays aligned at any zoom/pan.
                        for (HighlightRect sz : skipZoneRects) {
                            if (sz.page != pageOneBased) continue;
                            float left = sz.left * scaleX;
                            float right = sz.right * scaleX;
                            float top = sz.top * scaleY;
                            float bottom = sz.bottom * scaleY;
                            float canvasTop = pageHeight - top;
                            float canvasBottom = pageHeight - bottom;
                            drawSkipZoneHatch(canvas, left, canvasTop, right, canvasBottom);
                        }
                        // Vocabulary underlines: finished strips from JS, filled as given, under the
                        // sentence band so the band tints them like the text above.
                        for (HighlightRect ur : vocabUnderlineRects) {
                            if (ur.page != pageOneBased) continue;
                            float left = ur.left * scaleX;
                            float right = ur.right * scaleX;
                            float canvasTop = pageHeight - ur.top * scaleY;
                            float canvasBottom = pageHeight - ur.bottom * scaleY;
                            canvas.drawRect(left, canvasTop, right, canvasBottom, vocabUnderlinePaint);
                        }
                        for (HighlightRect hr : highlightRects) {
                            if (hr.page != pageOneBased) continue;
                            float left = hr.left * scaleX;
                            float right = hr.right * scaleX;
                            float top = hr.top * scaleY;
                            float bottom = hr.bottom * scaleY;
                            // PDF coords: origin bottom-left, so top > bottom. Canvas: origin top-left.
                            float canvasTop = pageHeight - top;
                            float canvasBottom = pageHeight - bottom;
                            canvas.drawRect(left, canvasTop, right, canvasBottom, highlightPaint);
                        }
                        // The word being read, last so it lands on top of its sentence's band.
                        for (HighlightRect wr : wordHighlightRects) {
                            if (wr.page != pageOneBased) continue;
                            float left = wr.left * scaleX;
                            float right = wr.right * scaleX;
                            float canvasTop = pageHeight - wr.top * scaleY;
                            float canvasBottom = pageHeight - wr.bottom * scaleY;
                            canvas.drawRect(left, canvasTop, right, canvasBottom, wordHighlightPaint);
                        }
                    } finally {
                        canvas.restore();
                    }
                }
            } catch (Exception e) {
                showLog("Highlight draw error: " + e.getMessage());
            }
        }
    }

    /** Translucent tint + diagonal hatch (9px spacing, 3px stroke, 45°), matching the old JS SvgPattern look. */
    private void drawSkipZoneHatch(Canvas canvas, float left, float top, float right, float bottom) {
        canvas.save();
        canvas.clipRect(left, top, right, bottom);
        canvas.drawRect(left, top, right, bottom, skipZoneTintPaint);
        canvas.drawRect(left, top, right, bottom, skipZoneHatchPaint);
        canvas.restore();
    }

    /**
     * Builds a small tileable diagonal-stripe bitmap once and wraps it in a repeating
     * BitmapShader, so drawSkipZoneHatch above can fill a rect with a single canvas.drawRect
     * instead of looping canvas.drawLine per 9px step every frame. A 45°, 9px-spaced line grid
     * is periodic with period 9*sqrt(2) along both axes of an unrotated tile (the projection of
     * the rotated-frame spacing onto each axis), so a square tile of exactly that side, with one
     * diagonal line drawn across it, reproduces the identical infinite pattern when tiled — same
     * look as the old per-frame stroke loop, O(1) draw calls per rect instead of O(height / 9).
     */
    private static Shader buildSkipZoneHatchShader() {
        float side = (float) (9.0 * Math.sqrt(2));
        int sizePx = Math.round(side);
        Bitmap tile = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas tileCanvas = new Canvas(tile);
        Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        linePaint.setColor(SKIP_ZONE_HATCH_COLOR);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(3);
        tileCanvas.translate(sizePx / 2f, sizePx / 2f);
        tileCanvas.rotate(45);
        float diag = sizePx; // generous vs. the post-rotation half-diagonal, so corners are fully covered
        for (float x = -diag; x <= diag; x += 9) {
            tileCanvas.drawLine(x, -diag, x, diag, linePaint);
        }
        BitmapShader shader = new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        return shader;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (this.isRecycled())
            this.drawPdf();
    }

    /**
     * Override to prevent barteksc PDFView's recycle() on navigation.
     * The parent class calls recycle() in onDetachedFromWindow, which destroys the PDF
     * when the view is temporarily detached (e.g., navigating to another screen).
     * We only recycle when PdfManager.onDropViewInstance is called (component unmount).
     */
    @Override
    protected void onDetachedFromWindow() {
        // Intentionally skip super to prevent barteksc PDFView's recycle() which destroys
        // the PDF on navigation. We only recycle when PdfManager.onDropViewInstance is called.
    }

    @Override
    public void recycle() {
        if (pdfId != null) {
            SearchRegistry.unregisterPath(pdfId);
        }
        if (touchVelocityTracker != null) {
            touchVelocityTracker.recycle();
            touchVelocityTracker = null;
        }
        super.recycle();
    }

    public void drawPdf() {
        
        // FIX: Check if we actually need to reload the document
        // Only reload if path changed or this is first load
        if (!needsReload && this.path != null && this.path.equals(lastLoadedPath)) {
            showLog(format("drawPdf: Skipping reload, path unchanged: %s", this.path));
            // Just jump to the page if needed, dont reload entire document.
            // Guarded on lastAppliedPage — this runs on every prop-update transaction
            // (e.g. every highlightRects change during playback), not just real page
            // changes, so without the guard it would re-jump or the same page every time.
            if (this.page > 0 && !this.isRecycled() && this.page != lastAppliedPage) {
                armProgrammaticJump(this.page);
                this.jumpTo(this.page - 1, false);
                lastAppliedPage = this.page;
            }
            // If PDF is already loaded but loadComplete event hasn't been dispatched yet, dispatch it now
            if (!loadCompleteDispatched && !this.isRecycled() && lastKnownPageCount > 0) {
                showLog("drawPdf: PDF already loaded but loadComplete not dispatched, dispatching now with " + lastKnownPageCount + " pages");
                loadComplete(lastKnownPageCount);
            }
            return;
        }
        showLog(format("drawPdf path:%s %s", this.path, this.page));

        if (this.path != null){

            // set scale
            this.setMinZoom(this.minScale);
            this.setMaxZoom(this.maxScale);
            this.setMidZoom((this.maxScale+this.minScale)/2);
            Constants.Pinch.MINIMUM_ZOOM = this.minScale;
            Constants.Pinch.MAXIMUM_ZOOM = this.maxScale;

            Configurator configurator;

            if (this.path.startsWith("content://")) {
                ContentResolver contentResolver = getContext().getContentResolver();
                InputStream inputStream = null;
                Uri uri = Uri.parse(this.path);
                try {
                    inputStream = contentResolver.openInputStream(uri);
                } catch (FileNotFoundException e) {
                    throw new RuntimeException(e.getMessage());
                }
                configurator = this.fromStream(inputStream);
            } else {
                configurator = this.fromUri(getURI(this.path));
            }

            configurator.defaultPage(this.page-1)
                .swipeHorizontal(this.horizontal)
                .onPageChange(this)
                .onLoad(this)
                .onError(this)
                // onDrawAll, not onDraw: AndroidPdfViewer calls onDraw for currentPage only, and
                // onDrawAll once for every page it drew parts of — so with onDraw the overlays
                // (highlight, word, underlines, skip zones) were missing from the other page
                // on screen in continuous mode, which iOS draws. Registering both would call
                // onLayerDrawn twice for the current page and composite its overlays twice.
                .onDrawAll(this)
                .onPageScroll(this)
                .spacing(this.spacing)
                .password(this.password)
                .enableAntialiasing(this.enableAntialiasing)
                .pageFitPolicy(this.fitPolicy)
                .pageSnap(this.pageSnap)
                .autoSpacing(this.autoSpacing)
                .pageFling(this.pageFling)
                .enableSwipe(!this.singlePage && this.scrollEnabled)
                .enableDoubletap(!this.singlePage && this.enableDoubleTapZoom)
                .enableAnnotationRendering(this.enableAnnotationRendering)
                .nightMode(this.nightModeEnabled)
                .linkHandler(this);

            if (this.singlePage) {
                configurator.pages(this.page-1);
                setTouchesEnabled(false);
            } else {
                configurator.onTap(this);
            }

            configurator.load();
            
            // Mark as loaded, clear reload flag
            lastLoadedPath = this.path;
            needsReload = false;
        }
    }

    public void setEnableDoubleTapZoom(boolean enableDoubleTapZoom) {
        this.enableDoubleTapZoom = enableDoubleTapZoom;
    }

    public void setPath(String path) {
        if (pdfId != null) {
            SearchRegistry.unregisterPath(pdfId);
        }
        needsReload = true;
        programmaticTargetPage = -1;
        lastAppliedPage = -1;
        mainHandler.removeCallbacks(clearProgrammaticTargetRunnable);
        this.path = path;
        loadCompleteDispatched = false;
        lastKnownPageCount = 0;
    }

    public void setPdfId(String pdfId) {
        if (this.pdfId != null && !this.pdfId.equals(pdfId)) {
            SearchRegistry.unregisterPath(this.pdfId);
        }
        this.pdfId = pdfId;
    }

    public void setHighlightRects(ReadableArray arr) {
        highlightRects.clear();
        parseRectsInto(arr, highlightRects);
        invalidate();
        postInvalidate();
    }

    public void setWordHighlightRects(ReadableArray arr) {
        wordHighlightRects.clear();
        parseRectsInto(arr, wordHighlightRects);
        invalidate();
        postInvalidate();
    }

    public void setVocabUnderlineRects(ReadableArray arr) {
        vocabUnderlineRects.clear();
        parseRectsInto(arr, vocabUnderlineRects);
        invalidate();
        postInvalidate();
    }

    public void setSkipZoneRects(ReadableArray arr) {
        skipZoneRects.clear();
        parseRectsInto(arr, skipZoneRects);
        invalidate();
        postInvalidate();
    }

    private static void parseRectsInto(ReadableArray arr, List<HighlightRect> out) {
        if (arr == null) return;
        for (int i = 0; i < arr.size(); i++) {
            ReadableMap map = arr.getMap(i);
            if (map == null || !map.hasKey("page") || !map.hasKey("rect")) continue;
            int page = map.getInt("page");
            String rectStr = map.getString("rect");
            if (rectStr == null || rectStr.equals("{}")) continue;
            String[] parts = rectStr.split(",");
            if (parts.length != 4) continue;
            try {
                float left = Float.parseFloat(parts[0].trim());
                float top = Float.parseFloat(parts[1].trim());
                float right = Float.parseFloat(parts[2].trim());
                float bottom = Float.parseFloat(parts[3].trim());
                out.add(new HighlightRect(page, left, top, right, bottom));
            } catch (NumberFormatException ignored) {}
        }
    }

    // page start from 1
    public void setPage(int page) {
        int newPage = page>1?page:1;
        int oldPage = this.page;
        this.page = newPage;
        
        // If page changed and PDF is already loaded, jump to the new page immediately
        if (newPage != oldPage && !needsReload && this.path != null && !this.isRecycled()) {
            armProgrammaticJump(newPage);
            showLog(format("setPage: Jumping to page %d (from %d)", newPage, oldPage));
            this.jumpTo(newPage - 1, false);
            lastAppliedPage = newPage;
        }
    }

    public void setScale(float scale) {
        this.scale = scale;
    }

    public void setMinScale(float minScale) {
        this.minScale = minScale;
    }

    public void setMaxScale(float maxScale) {
        this.maxScale = maxScale;
    }

    public void setHorizontal(boolean horizontal) {
        this.horizontal = horizontal;
    }

    public void setScrollEnabled(boolean scrollEnabled) {
        this.scrollEnabled = scrollEnabled;
    }

    public void setSpacing(int spacing) {
        this.spacing = spacing;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public void setEnableAntialiasing(boolean enableAntialiasing) {
        this.enableAntialiasing = enableAntialiasing;
    }

    public void setEnableAnnotationRendering(boolean enableAnnotationRendering) {
        this.enableAnnotationRendering = enableAnnotationRendering;
    }

    /**
     * Dark/night mode for the page content. PDFView applies it as an inverting
     * ColorMatrix filter on the paint its page bitmaps are drawn with, so flipping it
     * only needs a redraw — no document reload, no lost scroll position. Our own
     * highlight/skip-zone drawing (see onLayerDrawn) doesn't go through that paint, so it
     * keeps its real colours. Also fed to the Configurator in loadPdf() so it survives a
     * reload.
     *
     * Named setNightModeEnabled, not setNightMode: PDFView already has a
     * setNightMode(boolean) that this calls through to.
     */
    public void setNightModeEnabled(boolean nightMode) {
        if (this.nightModeEnabled == nightMode) return;
        this.nightModeEnabled = nightMode;
        super.setNightMode(nightMode);
        invalidate();
    }

    /**
     * How much of the page's colour to drop (0 = none, 1 = greyscale), as a fraction from JS.
     *
     * Unlike night mode, PDFView has no hook for this: it owns the Paint its page bitmaps are
     * drawn with and exposes only setNightMode. So this goes a level up — a colour matrix on a
     * hardware layer of the whole view, which is public API and costs one filtered composite per
     * frame instead of a re-render. It therefore also covers our own highlight/skip-zone drawing
     * (which night mode does not), and that is wanted: a coloured highlight on a greyscale page
     * is exactly what JS is trying to get rid of.
     */
    public void setPageGrayscale(float grayscale) {
        float clamped = Math.max(0f, Math.min(1f, grayscale));
        if (this.pageGrayscale == clamped) return;
        this.pageGrayscale = clamped;
        applyInkFilter();
    }

    /**
     * A colour multiplied over the page, or 0 for none. Same layer filter as the greyscale above,
     * so unlike iOS this one does NOT need nightMode to be off — but JS keeps the two apart
     * anyway, so the two platforms render the same thing.
     */
    public void setPageTint(int tint) {
        if (this.pageTint == tint) return;
        this.pageTint = tint;
        applyInkFilter();
    }

    /** Fill for the highlightRects; 0 restores the built-in yellow. */
    public void setHighlightColor(int color) {
        highlightPaint.setColor(color == 0 ? HIGHLIGHT_COLOR : color);
        invalidate();
    }

    /** Fill for the wordHighlightRects; 0 restores the built-in orange. */
    public void setWordHighlightColor(int color) {
        wordHighlightPaint.setColor(color == 0 ? WORD_HIGHLIGHT_COLOR : color);
        invalidate();
    }

    /** Fill for the vocabUnderlineRects; 0 restores the built-in blue. */
    public void setVocabUnderlineColor(int color) {
        vocabUnderlinePaint.setColor(color == 0 ? VOCAB_UNDERLINE_COLOR : color);
        invalidate();
    }

    private void applyInkFilter() {
        if (pageGrayscale <= 0f && pageTint == 0) {
            // Back to no layer at all, rather than a hardware layer with an identity filter:
            // the layer is what costs memory on a large scrolling page.
            setLayerType(View.LAYER_TYPE_NONE, null);
            invalidate();
            return;
        }

        ColorMatrix matrix = new ColorMatrix();
        matrix.setSaturation(1f - pageGrayscale);
        if (pageTint != 0) {
            float r = Color.red(pageTint) / 255f;
            float g = Color.green(pageTint) / 255f;
            float b = Color.blue(pageTint) / 255f;
            // Multiply, to match iOS's multiplyBlendMode: white paper becomes the tint, black
            // text stays black.
            matrix.postConcat(new ColorMatrix(new float[] {
                r, 0, 0, 0, 0,
                0, g, 0, 0, 0,
                0, 0, b, 0, 0,
                0, 0, 0, 1, 0,
            }));
        }
        Paint layerPaint = new Paint();
        layerPaint.setColorFilter(new ColorMatrixColorFilter(matrix));
        setLayerType(View.LAYER_TYPE_HARDWARE, layerPaint);
        invalidate();
    }

    public void setEnablePaging(boolean enablePaging) {
        this.enablePaging = enablePaging;
        if (this.enablePaging) {
            this.autoSpacing = true;
            this.pageFling = true;
            this.pageSnap = true;
        } else {
            this.autoSpacing = false;
            this.pageFling = false;
            this.pageSnap = false;
        }

        // pageFling/pageSnap are otherwise only applied via the Configurator on the next
        // full document load (see drawPdf()), which needsReload gates to path changes only.
        // Toggling "single page view" while a document is already on screen left the old
        // pageFling/pageSnap baked in from the initial load, so continuous mode kept
        // snapping through pages on drag instead of tracking the finger 1:1. PDFView (the
        // superclass) exposes live setters for both, so apply them immediately here too.
        if (!needsReload && this.path != null && !this.isRecycled()) {
            this.setPageFling(this.pageFling);
            this.setPageSnap(this.pageSnap);
        }
    }

    public void setFitPolicy(int fitPolicy) {
        switch(fitPolicy){
            case 0:
                this.fitPolicy = FitPolicy.WIDTH;
                break;
            case 1:
                this.fitPolicy = FitPolicy.HEIGHT;
                break;
            case 2:
            default:
            {
                this.fitPolicy = FitPolicy.BOTH;
                break;
            }
        }

    }

    public void setSinglePage(boolean singlePage) {
        this.singlePage = singlePage;
    }
    
    /**
    
    /**
    
    /**

    /**
     * @see https://github.com/barteksc/AndroidPdfViewer/blob/master/android-pdf-viewer/src/main/java/com/github/barteksc/pdfviewer/link/DefaultLinkHandler.java
     */
    public void handleLinkEvent(LinkTapEvent event) {
        String uri = event.getLink().getUri();
        Integer page = event.getLink().getDestPageIdx();
        if (uri != null && !uri.isEmpty()) {
            handleUri(uri);
        } else if (page != null) {
            handlePage(page);
        }
    }

    /**
     * @see https://github.com/barteksc/AndroidPdfViewer/blob/master/android-pdf-viewer/src/main/java/com/github/barteksc/pdfviewer/link/DefaultLinkHandler.java
     */
    private void handleUri(String uri) {
        WritableMap event = Arguments.createMap();
        event.putString("message", "linkPressed|"+uri);

        ThemedReactContext context = (ThemedReactContext) getContext();
        EventDispatcher dispatcher = UIManagerHelper.getEventDispatcherForReactTag(context, getId());
        int surfaceId = UIManagerHelper.getSurfaceId(this);

        TopChangeEvent tce = new TopChangeEvent(surfaceId, getId(), event);

        if (dispatcher != null) {
            dispatcher.dispatchEvent(tce);
        }

//        ReactContext reactContext = (ReactContext)this.getContext();
//        reactContext.getJSModule(RCTEventEmitter.class).receiveEvent(
//            this.getId(),
//            "topChange",
//            event
//        );
    }

    /**
     * @see https://github.com/barteksc/AndroidPdfViewer/blob/master/android-pdf-viewer/src/main/java/com/github/barteksc/pdfviewer/link/DefaultLinkHandler.java
     */
    private void handlePage(int page) {
        this.jumpTo(page);
    }

    private void showLog(final String str) {
        Log.d("PdfView", str);
    }

    private Uri getURI(final String uri) {
        Uri parsed = Uri.parse(uri);

        if (parsed.getScheme() == null || parsed.getScheme().isEmpty()) {
          return Uri.fromFile(new File(uri));
        }
        return parsed;
    }

    private void setTouchesEnabled(final boolean enabled) {
        setTouchesEnabled(this, enabled);
    }

    private static void setTouchesEnabled(View v, final boolean enabled) {
        if (enabled) {
            v.setOnTouchListener(null);
        } else {
            v.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    return true;
                }
            });
        }

        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View child = vg.getChildAt(i);
                setTouchesEnabled(child, enabled);
            }
        }
    }
}