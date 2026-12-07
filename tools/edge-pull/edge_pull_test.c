// Tests RNPDFEdgePullDirection (ios/RNPDFPdf/RNPDFEdgePull.h): when a drag released past the edge
// of a page taller than the screen turns the page in paged mode. Run with ./run.sh.
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include "../../ios/RNPDFPdf/RNPDFEdgePull.h"

static int failures = 0;
static int checks = 0;

static void expect(int got, int want, const char *what, double offset, double velocity) {
    checks++;
    if (got != want) {
        failures++;
        printf("FAIL %s: offset %.2f velocity %.2f -> %d, want %d\n", what, offset, velocity, got, want);
    }
}

int main(void) {
    // A page whose scroller runs 0..1000 (the page is 1000 pt taller than the screen).
    const double minY = 0, maxY = 1000;

    // At rest anywhere on the page, or at an edge without passing it: stay.
    expect(RNPDFEdgePullDirection(500, minY, maxY, 5), 0, "mid-page flick", 500, 5);
    expect(RNPDFEdgePullDirection(1000, minY, maxY, 3), 0, "at the bottom, not past it", 1000, 3);
    expect(RNPDFEdgePullDirection(0, minY, maxY, -3), 0, "at the top, not past it", 0, -3);

    // A slow pull past the bottom: turns from 44 pt.
    expect(RNPDFEdgePullDirection(1043.9, minY, maxY, 0), 0, "slow pull just short", 1043.9, 0);
    expect(RNPDFEdgePullDirection(1044, minY, maxY, 0), 1, "slow pull far enough", 1044, 0);
    // ... unless it ends with a flick back into the page.
    expect(RNPDFEdgePullDirection(1080, minY, maxY, -0.35), 0, "pull then flick back", 1080, -0.35);
    expect(RNPDFEdgePullDirection(1080, minY, maxY, -0.34), 1, "pull, slight drift back", 1080, -0.34);

    // A flick past the bottom: turns from 6 pt at 0.35 pt/ms.
    expect(RNPDFEdgePullDirection(1006, minY, maxY, 0.35), 1, "flick", 1006, 0.35);
    expect(RNPDFEdgePullDirection(1005.9, minY, maxY, 2), 0, "flick not past enough", 1005.9, 2);
    expect(RNPDFEdgePullDirection(1006, minY, maxY, 0.34), 0, "flick too slow", 1006, 0.34);

    // The top edge mirrors it.
    expect(RNPDFEdgePullDirection(-44, minY, maxY, 0), -1, "slow pull past the top", -44, 0);
    expect(RNPDFEdgePullDirection(-43.9, minY, maxY, 0), 0, "slow pull past the top, short", -43.9, 0);
    expect(RNPDFEdgePullDirection(-80, minY, maxY, 0.35), 0, "pull past the top then flick back", -80, 0.35);
    expect(RNPDFEdgePullDirection(-6, minY, maxY, -0.35), -1, "flick past the top", -6, -0.35);
    expect(RNPDFEdgePullDirection(-6, minY, maxY, 1), 0, "past the top, moving down the page", -6, 1);

    // Insets move the edges with them.
    expect(RNPDFEdgePullDirection(-20 - 44, -20, 980, 0), -1, "top inset", -64, 0);
    expect(RNPDFEdgePullDirection(980 + 44, -20, 980, 0), 1, "bottom inset", 1024, 0);

    // A page shorter than the screen: both edges are offset 0.
    expect(RNPDFEdgePullDirection(44, 0, -200, 0), 1, "short page, pulled up", 44, 0);
    expect(RNPDFEdgePullDirection(-44, 0, -200, 0), -1, "short page, pulled down", -44, 0);

    // Sweep: a turn always lies past the edge it turns at, never inside the page, and turning is
    // monotonic in how far past the edge the release is.
    for (int v = -40; v <= 40; v++) {
        double velocity = v * 0.05;
        int previousNext = 0;
        for (int o = -200; o <= 1200; o++) {
            double offset = o;
            int d = RNPDFEdgePullDirection(offset, minY, maxY, velocity);
            checks++;
            if ((d == 1 && offset <= maxY) || (d == -1 && offset >= minY)) {
                failures++;
                printf("FAIL sweep: turn %d from inside the page, offset %.0f velocity %.2f\n", d, offset, velocity);
            }
            if (offset > maxY) {
                if (previousNext == 1 && d != 1) {
                    failures++;
                    printf("FAIL sweep: not monotonic at offset %.0f velocity %.2f\n", offset, velocity);
                }
                previousNext = d;
            }
        }
    }

    printf("edge_pull_test: %d checks, %d failures\n", checks, failures);
    return failures == 0 ? EXIT_SUCCESS : EXIT_FAILURE;
}
