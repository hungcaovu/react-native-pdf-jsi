/**
 * Copyright (c) 2017-present, Wonday (@wonday.org)
 * All rights reserved.
 *
 * This source code is licensed under the MIT-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

#ifndef RNPDFPdfView_h
#define RNPDFPdfView_h

#if __has_include(<React/RCTAssert.h>)
#import <React/RCTEventDispatcher.h>
#import <React/UIView+React.h>
#else
#import "RCTEventDispatcher.h"
#import "UIView+React.h"
#endif

#ifdef RCT_NEW_ARCH_ENABLED
#import <React/RCTViewComponentView.h>
#import <React/RCTComponentViewProtocol.h>

#ifdef __cplusplus
extern "C" {
#endif

// Forward declaration for codegen - ensures RNPDFPdfViewCls() is visible to RCTThirdPartyComponentsProvider
// Using extern "C" for proper C linkage, matching React Native's pattern
Class<RCTComponentViewProtocol> RNPDFPdfViewCls(void);

// Alias function based on codegen name "rnpdf" - ensures codegen can find the function
// even if it uses the codegen name instead of componentProvider name
Class<RCTComponentViewProtocol> rnpdfCls(void);

#ifdef __cplusplus
}
#endif

#endif

@class RCTEventDispatcher;

NS_CLASS_AVAILABLE_IOS(11_0) @interface RNPDFPdfView :
#ifdef RCT_NEW_ARCH_ENABLED
RCTViewComponentView
#else
UIView
#endif
<UIGestureRecognizerDelegate, UIScrollViewDelegate>
- (instancetype)initWithBridge:(RCTBridge *)bridge;

@property(nonatomic, strong) NSString *path;
@property(nonatomic) int page;
@property(nonatomic) float scale;
@property(nonatomic) float minScale;
@property(nonatomic) float maxScale;
@property(nonatomic) BOOL horizontal;
@property(nonatomic) BOOL showsVerticalScrollIndicator;
@property(nonatomic) BOOL showsHorizontalScrollIndicator;
@property(nonatomic) BOOL scrollEnabled;
@property(nonatomic) BOOL enablePaging;
@property(nonatomic) BOOL enableMomentum;
@property(nonatomic) BOOL enableRTL;
@property(nonatomic) BOOL enableAnnotationRendering;
@property(nonatomic) BOOL enableDoubleTapZoom;
/** Inverts the rendered page content (PDFKit has no night mode of its own) — see RNPDFNightPage in the .mm. */
@property(nonatomic) BOOL nightMode;
/** 0 = the page's own colours, 1 = fully greyscale. Applied in the page's draw pass. */
@property(nonatomic) float pageGrayscale;
/** "#RRGGBB"/"#RRGGBBAA" multiplied over the page's paper, or nil/empty for none. Ignored while
 *  nightMode is on — both need the page layer's one compositingFilter. */
@property(nonatomic, copy) NSString *pageTint;
/** "#RRGGBB"/"#RRGGBBAA" fill for the highlightRects, or nil/empty for the default yellow. */
@property(nonatomic, copy) NSString *highlightColor;
/** "#RRGGBB"/"#RRGGBBAA" fill for the wordHighlightRects, or nil/empty for the default orange. */
@property(nonatomic, copy) NSString *wordHighlightColor;
/** "#RRGGBB"/"#RRGGBBAA" fill for the vocabUnderlineRects, or nil/empty for the default blue. */
@property(nonatomic, copy) NSString *vocabUnderlineColor;
@property(nonatomic) int fitPolicy;
@property(nonatomic) int spacing;
@property(nonatomic, strong) NSString *password;
@property(nonatomic) BOOL singlePage;
@property(nonatomic, strong) NSString *pdfId;
@property(nonatomic, copy) NSArray *highlightRects;
/** The word being read aloud: same shape as highlightRects, drawn over them. */
@property(nonatomic, copy) NSArray *wordHighlightRects;
/** Finished underline strips, same shape as highlightRects, filled as given under the sentence band. */
@property(nonatomic, copy) NSArray *vocabUnderlineRects;

@property(nonatomic, copy) RCTBubblingEventBlock onChange;

// Enhanced progressive loading method declarations
- (NSDictionary *)getPerformanceMetrics;
- (void)clearCache;
- (void)preloadPagesFrom:(int)startPage to:(int)endPage;
- (NSDictionary *)searchText:(NSString *)searchTerm;

@end

#endif /* RNPDFPdfView_h */
