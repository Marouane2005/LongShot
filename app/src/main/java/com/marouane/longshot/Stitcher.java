package com.marouane.longshot;

/**
 * Finds how far a page scrolled between two screenshots. Plain Java, no Android.
 * A frame is described as int[rows][samples] of grey levels.
 */
final class Stitcher {
    static final int NO_MATCH = -1;
    private static final int SAME = 6;          // mean grey difference treated as equal
    private static final int MIN_OVERLAP = 80;  // rows

    private Stitcher() {}

    static int diff(int[] a, int[] b) {
        int sum = 0;
        for (int i = 0; i < a.length; i++) sum += Math.abs(a[i] - b[i]);
        return sum / a.length;
    }

    /** Rows at the top that did not move (app bar), not counting the status bar. */
    static int header(int[][] prev, int[][] cur, int statusBar) {
        int y = statusBar;
        while (y < prev.length / 3 && diff(prev[y], cur[y]) <= SAME) y++;
        return y;
    }

    /** Rows at the bottom that did not move (tab bar, navigation bar). */
    static int footer(int[][] prev, int[][] cur) {
        int h = prev.length, n = 0;
        while (n < h / 3 && diff(prev[h - 1 - n], cur[h - 1 - n]) <= SAME) n++;
        return n;
    }

    /**
     * Scroll distance d so that prev[y + d] equals cur[y] inside [top, bottom).
     * Returns 0 if the page did not move, NO_MATCH if no distance fits.
     */
    static int offset(int[][] prev, int[][] cur, int top, int bottom) {
        int best = NO_MATCH;
        double bestScore = 0.6; // at least 60% of the overlapping rows must agree
        for (int d = 0; d <= bottom - top - MIN_OVERLAP; d++) {
            int total = 0, good = 0;
            for (int y = top; y + d < bottom; y++) {
                total++;
                if (diff(prev[y + d], cur[y]) <= SAME) good++;
            }
            double score = (double) good / total;
            if (d == 0 && score > 0.97) return 0;
            if (score > bestScore) {
                bestScore = score;
                best = d;
            }
        }
        return best;
    }
}
