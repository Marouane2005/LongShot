package com.marouane.longshot;

/**
 * Turns a sequence of overlapping screen frames into one continuous tall image.
 *
 * <p>Pure Java on purpose (no android.* imports) so it can be unit tested on the JVM.
 * Pixels are ARGB ints, row stride == width.
 *
 * <p>Pipeline for every new frame (cur) against the previous one (prev):
 * <ol>
 *   <li>End check: if the scrollable region did not change, the page is at its end.</li>
 *   <li>Fixed bars: rows identical at the same position in both frames, counted from the top
 *       (status bar + app bar/tabs) and from the bottom (bottom navigation). Kept only once:
 *       header at the very top of the output, bottom bar at the very end.</li>
 *   <li>Offset: search the vertical scroll offset d so that cur row y == prev row y + d,
 *       using sampled luminance rows and a robust sum-of-differences cost, over the
 *       scrollable region only.</li>
 *   <li>Floating overlays (FAB, translucent nav bars, system accessibility buttons): rows
 *       whose pixels do not follow the scroll are marked in a screen-space mask. Content is
 *       taken from a frame where it is not covered, whenever such a frame exists.</li>
 *   <li>Only rows not yet written are appended, so nothing is duplicated or skipped.</li>
 * </ol>
 */
public final class Stitcher {

    /** Receives output rows in order. */
    public interface Sink {
        /** Append {@code rows} rows of {@code px} (stride = frame width) starting at row {@code srcY}. */
        void append(int[] px, int srcY, int rows);

        /** Number of rows written so far. */
        int height();
    }

    public enum Result {
        /** Keep scrolling. */
        CONTINUE,
        /** Two consecutive frames were identical in the scrollable region. */
        END,
        /** The new frame could not be matched to the previous one; it was discarded. */
        NO_MATCH,
        /** Maximum output height reached. */
        FULL
    }

    // ---- tuning ---------------------------------------------------------------------------

    /** Number of sampled columns per row signature. */
    static final int SAMPLES = 96;
    /** Per-channel tolerance for "identical" pixels in fixed-bar detection. */
    static final int PIXEL_TOL = 8;
    /** Luminance difference that counts as a mismatch in signatures. */
    static final int LUMA_TOL = 20;
    /** Rows whose luminance spread is below this carry little information (flat background). */
    static final int MIN_TEXTURE = 24;
    /** Accept a match only if at most this fraction of sampled pixels disagree. */
    static final double MAX_MATCH_COST = 0.06;
    /** Fraction of worst-matching rows ignored by the match cost (covered by overlays). */
    static final double TRIM = 0.3;
    /** Default swipe as a fraction of the scrollable region. */
    static final double STEP_FRACTION = 0.5;
    /** Smallest swipe as a fraction of the scrollable region. */
    static final double MIN_STEP_FRACTION = 0.3;
    /** First swipe, before overlays are known: small, so content under a mid-screen overlay reappears uncovered. */
    static final double FIRST_STEP_FRACTION = 0.35;
    /** Tie-break weight pulling ambiguous matches toward the expected swipe distance. */
    static final double EXPECTED_WEIGHT = 0.01;
    /** Cap for fixed header / footer as a fraction of the frame height. */
    static final double MAX_TOP_FRACTION = 0.45;
    static final double MAX_BOTTOM_FRACTION = 0.35;
    /** Rows added around detected floating rows (shadows, anti-aliasing). */
    static final int FLOAT_DILATE = 6;
    /** Gaps between floating rows smaller than this are filled. */
    static final int FLOAT_GAP_FILL = 24;
    /** Margin (per side) excluded from sampling: scrollbars live there (left in RTL, right in LTR). */
    static final double SIDE_MARGIN = 0.03;

    // ---- configuration ---------------------------------------------------------------------

    private final int width;
    private final int height;
    private final int statusBarHint;
    private final int navBarHint;
    private final int maxHeight;
    private final Sink sink;
    private final int[] cols;

    // ---- state -----------------------------------------------------------------------------

    private Frame prev;
    private int frames;
    /** Global row of prev's screen row 0. */
    private int origin;
    /** Next global row to write. */
    private int committed;
    private int sessionTop = -1;
    private int sessionBottom = -1;
    private int regionTop;
    private int regionBottom;
    /** Screen rows covered by floating overlays. */
    private final boolean[] floatMask;
    private int lastOffset;
    private int plannedStep;
    private boolean finished;

    /**
     * @param width         frame width in px
     * @param height        frame height in px
     * @param statusBarHint status bar height in px (always treated as fixed: the clock may change)
     * @param navBarHint    system navigation bar height in px, 0 if unknown/gesture nav
     * @param maxHeight     maximum output height in px
     * @param sink          output
     */
    public Stitcher(int width, int height, int statusBarHint, int navBarHint, int maxHeight, Sink sink) {
        if (width < SAMPLES || height < 64) throw new IllegalArgumentException("Frame too small");
        if (maxHeight < height) throw new IllegalArgumentException("maxHeight < frame height");
        this.width = width;
        this.height = height;
        this.statusBarHint = clamp(statusBarHint, 0, height / 5);
        this.navBarHint = clamp(navBarHint, 0, height / 6);
        this.maxHeight = maxHeight;
        this.sink = sink;
        this.cols = sampleColumns(width);
        this.floatMask = new boolean[height];
        this.regionTop = this.statusBarHint;
        this.regionBottom = height - this.navBarHint;
    }

    public int width() { return width; }

    public int height() { return height; }

    /** Current top of the scrollable region (screen px), best guess before the second frame. */
    public int regionTop() { return frames >= 2 ? regionTop : Math.max(statusBarHint, height / 8); }

    /** Current bottom (exclusive) of the scrollable region (screen px). */
    public int regionBottom() { return frames >= 2 ? regionBottom : height - Math.max(navBarHint, height / 8); }

    /** Last measured scroll offset in px (0 before the second frame). */
    public int lastOffset() { return lastOffset; }

    /**
     * Distance in frame px the next swipe should scroll: about half the scrollable region, but
     * never so far that content hidden under the topmost overlay would scroll under the header
     * before it shows up uncovered.
     */
    public int plannedStep() {
        if (frames >= 2) return plannedStep;
        return (int) ((regionBottom() - regionTop()) * FIRST_STEP_FRACTION);
    }

    /** Number of frames accepted so far. */
    public int frameCount() { return frames; }

    boolean[] floatMask() { return floatMask; }

    /**
     * Adds a frame.
     *
     * @param px             ARGB pixels, length width*height. The array is kept until the next
     *                       call, do not reuse it.
     * @param expectedScroll swipe distance in px, used only to break ties (-1 if unknown)
     */
    public Result add(int[] px, int expectedScroll) {
        if (finished) throw new IllegalStateException("finished");
        if (px.length != width * height) throw new IllegalArgumentException("Frame size changed");
        Frame cur = new Frame(px, width, height, cols);
        if (prev == null) {
            prev = cur;
            frames = 1;
            return Result.CONTINUE;
        }

        int top = fixedTop(prev, cur, statusBarHint);
        int bottom = height - fixedBottom(prev, cur, navBarHint);
        if (bottom - top < height / 10 || sameContent(prev, cur, top, bottom)) {
            return Result.END;
        }

        if (sessionTop < 0) {
            sessionTop = top;
            sessionBottom = bottom;
        }
        // Matching may use a narrower region than the session's (a flat gap under the app bar
        // looks "fixed" in this pair), but rows are always written and planned against the
        // session's bars. Otherwise rows held back for an overlay would be dropped when the
        // per-pair header seems to grow.
        int matchTop = Math.max(top, sessionTop);
        int matchBottom = Math.min(bottom, sessionBottom);
        if (matchBottom - matchTop < height / 10) {
            matchTop = sessionTop;
            matchBottom = sessionBottom;
        }
        top = sessionTop;
        bottom = sessionBottom;

        int[] match = findOffset(prev, cur, matchTop, matchBottom, floatMask, expectedScroll);
        if (match == null) return Result.NO_MATCH;
        int d = match[0];
        if (d == 0) return Result.END;

        markFloating(prev, cur, matchTop, matchBottom, d, floatMask);

        if (frames == 1) {
            // First pair: the header is now known. Write it once, from the first frame.
            int header = Math.min(top, maxHeight);
            sink.append(prev.px, 0, header);
            committed = header;
        }
        regionTop = top;
        regionBottom = bottom;
        lastOffset = d;

        plannedStep = planStep(top, bottom);
        writeFrom(prev, origin, top, bottom, d, false);

        prev = cur;
        origin += d;
        frames++;

        if (committed >= maxHeight - (height - bottom)) return Result.FULL;
        return Result.CONTINUE;
    }

    private int planStep(int top, int bottom) {
        int region = bottom - top;
        int step = (int) (region * STEP_FRACTION);
        int min = (int) (region * MIN_STEP_FRACTION);
        for (int y = top; y < bottom; y++) {
            if (!floatMask[y]) continue;
            int clean = y - top - 8;
            if (clean >= min) step = Math.min(step, clean);
            break;
        }
        return Math.max(1, step);
    }

    /** Writes everything still pending from the last good frame, then the bottom bar. */
    public void finish() {
        if (finished) return;
        finished = true;
        if (prev == null) return;
        if (frames == 1) {
            sink.append(prev.px, 0, Math.min(height, maxHeight));
            return;
        }
        writeFrom(prev, origin, regionTop, regionBottom, 0, true);
        int footer = Math.min(height - regionBottom, maxHeight - sink.height());
        if (footer > 0) sink.append(prev.px, regionBottom, footer);
        prev = null;
    }

    /**
     * Appends rows of frame {@code f} (whose screen row 0 is global row {@code org}) starting at
     * the next unwritten global row. Rows covered by a floating overlay are postponed while a
     * later frame can still provide them uncovered (they move up by about {@code nextD}).
     */
    private void writeFrom(Frame f, int org, int top, int bottom, int nextD, boolean force) {
        int limit = maxHeight - (height - bottom);
        while (committed < limit) {
            int s = committed - org;
            if (s < top) {
                // Rows that scrolled away without ever being uncovered. Should not happen with
                // overlapping steps; skip them rather than duplicate.
                committed = org + top;
                continue;
            }
            if (s >= bottom) break;
            int run = 0;
            while (s + run < bottom && committed + run < limit
                    && (force || !floatMask[s + run] || (s + run - nextD) < top + 4)) {
                run++;
            }
            if (run == 0) break;
            sink.append(f.px, s, run);
            committed += run;
            if (!force) {
                int next = s + run;
                if (next < bottom && floatMask[next]) break;
            }
        }
    }

    // ---- analysis helpers (package-private for tests) --------------------------------------

    static final class Frame {
        final int[] px;
        final int w;
        final int h;
        /** Luminance of SAMPLES columns per row, row-major. */
        final int[] sig;
        final boolean[] textured;

        Frame(int[] px, int w, int h, int[] cols) {
            this.px = px;
            this.w = w;
            this.h = h;
            int n = cols.length;
            sig = new int[h * n];
            textured = new boolean[h];
            for (int y = 0; y < h; y++) {
                int base = y * w;
                int min = 255;
                int max = 0;
                for (int i = 0; i < n; i++) {
                    int l = luma(px[base + cols[i]]);
                    sig[y * n + i] = l;
                    if (l < min) min = l;
                    if (l > max) max = l;
                }
                textured[y] = max - min >= MIN_TEXTURE;
            }
        }
    }

    static Frame frame(int[] px, int w, int h) {
        return new Frame(px, w, h, sampleColumns(w));
    }

    static int[] sampleColumns(int w) {
        int margin = (int) Math.round(w * SIDE_MARGIN);
        int span = Math.max(1, w - 2 * margin - 1);
        int[] c = new int[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            c[i] = margin + (int) ((long) span * i / (SAMPLES - 1));
        }
        return c;
    }

    static int luma(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return (r * 77 + g * 150 + b * 29) >> 8;
    }

    /** True if two full-resolution rows are identical within tolerance. */
    static boolean rowsEqual(Frame a, int ya, Frame b, int yb) {
        int w = a.w;
        int allowed = Math.max(1, w / 250);
        int bad = 0;
        int ia = ya * w;
        int ib = yb * w;
        for (int x = 0; x < w; x++) {
            int p = a.px[ia + x];
            int q = b.px[ib + x];
            if (p == q) continue;
            if (Math.abs(((p >> 16) & 0xFF) - ((q >> 16) & 0xFF)) > PIXEL_TOL
                    || Math.abs(((p >> 8) & 0xFF) - ((q >> 8) & 0xFF)) > PIXEL_TOL
                    || Math.abs((p & 0xFF) - (q & 0xFF)) > PIXEL_TOL) {
                if (++bad > allowed) return false;
            }
        }
        return true;
    }

    /** Height of the fixed header: rows identical at the same position, from the top. */
    static int fixedTop(Frame a, Frame b, int minTop) {
        int cap = (int) (a.h * MAX_TOP_FRACTION);
        int y = 0;
        while (y < cap && (y < minTop || rowsEqual(a, y, b, y))) y++;
        return y;
    }

    /** Height of the fixed footer: rows identical at the same position, from the bottom. */
    static int fixedBottom(Frame a, Frame b, int minBottom) {
        int cap = (int) (a.h * MAX_BOTTOM_FRACTION);
        int n = 0;
        while (n < cap && (n < minBottom || rowsEqual(a, a.h - 1 - n, b, a.h - 1 - n))) n++;
        return n;
    }

    /** Number of sampled pixels that differ between two rows. */
    static int rowMismatch(Frame a, int ya, Frame b, int yb) {
        int n = SAMPLES;
        int ia = ya * n;
        int ib = yb * n;
        int bad = 0;
        for (int i = 0; i < n; i++) {
            if (Math.abs(a.sig[ia + i] - b.sig[ib + i]) > LUMA_TOL) bad++;
        }
        return bad;
    }

    /** True if the scrollable region is unchanged (allows a few rows of animation, e.g. a spinner). */
    static boolean sameContent(Frame a, Frame b, int top, int bottom) {
        int differing = 0;
        int allowed = Math.max(3, (bottom - top) / 25);
        for (int y = top; y < bottom; y++) {
            if (rowMismatch(a, y, b, y) > 1 && ++differing > allowed) return false;
        }
        return true;
    }

    /**
     * Robust mismatch fraction when cur row y is compared with prev row y + d over informative
     * rows of the region: the worst {@link #TRIM} of rows are dropped (an overlay such as a
     * floating button may cover some of them), the rest are averaged. NaN if too few rows.
     */
    static double cost(Frame prev, Frame cur, int top, int bottom, int d, boolean[] mask, int step, int minRows) {
        int[] hist = new int[SAMPLES + 1];
        int n = 0;
        for (int y = top; y + d < bottom; y += step) {
            int y2 = y + d;
            if (mask != null && (mask[y] || mask[y2])) continue;
            if (!cur.textured[y] && !prev.textured[y2]) continue;
            hist[rowMismatch(cur, y, prev, y2)]++;
            n++;
        }
        if (n < minRows) return Double.NaN;
        int keep = n - (int) (n * TRIM);
        long bad = 0;
        int taken = 0;
        for (int m = 0; m <= SAMPLES && taken < keep; m++) {
            int k = Math.min(hist[m], keep - taken);
            bad += (long) k * m;
            taken += k;
        }
        return bad / (double) (keep * SAMPLES);
    }

    /**
     * Finds the scroll offset d (cur row y shows what prev showed at row y + d).
     *
     * @return {d, cost in per-mille} or null if no reliable match exists
     */
    static int[] findOffset(Frame prev, Frame cur, int top, int bottom, boolean[] mask, int expected) {
        int region = bottom - top;
        int minOverlap = Math.max(32, region / 10);
        int maxD = region - minOverlap;
        if (maxD < 1) return null;

        // Coarse pass: every 3rd row, every offset.
        final int keep = 4;
        int[] candD = new int[keep];
        double[] candS = new double[keep];
        for (int i = 0; i < keep; i++) { candD[i] = -1; candS[i] = Double.MAX_VALUE; }
        for (int d = 0; d <= maxD; d++) {
            double c = cost(prev, cur, top, bottom, d, mask, 3, 4);
            if (Double.isNaN(c) || c > MAX_MATCH_COST * 3) continue;
            double s = c + penalty(d, expected, region);
            // Insert into the candidate list, keeping candidates at least 4 px apart.
            int near = -1;
            for (int i = 0; i < keep; i++) {
                if (candD[i] >= 0 && Math.abs(candD[i] - d) <= 4) { near = i; break; }
            }
            if (near >= 0) {
                if (s < candS[near]) { candS[near] = s; candD[near] = d; }
                continue;
            }
            int worst = 0;
            for (int i = 1; i < keep; i++) if (candS[i] > candS[worst]) worst = i;
            if (s < candS[worst]) { candS[worst] = s; candD[worst] = d; }
        }

        // Fine pass: every row, around each candidate.
        int bestD = -1;
        double bestS = Double.MAX_VALUE;
        double bestC = 1;
        for (int i = 0; i < keep; i++) {
            if (candD[i] < 0) continue;
            for (int d = Math.max(0, candD[i] - 3); d <= Math.min(maxD, candD[i] + 3); d++) {
                double c = cost(prev, cur, top, bottom, d, mask, 1, 12);
                if (Double.isNaN(c)) continue;
                double s = c + penalty(d, expected, region);
                if (s < bestS) { bestS = s; bestD = d; bestC = c; }
            }
        }
        if (bestD < 0 || bestC > MAX_MATCH_COST) return null;
        return new int[] {bestD, (int) Math.round(bestC * 1000)};
    }

    private static double penalty(int d, int expected, int region) {
        if (expected <= 0) return 0;
        return EXPECTED_WEIGHT * Math.abs(d - expected) / (double) region;
    }

    /**
     * Marks screen rows whose pixels do not move with the content (floating buttons, translucent
     * bars, overlays). A sampled pixel is "floating" if it is unchanged at the same screen
     * position but disagrees with where the content went in every direction that can be checked:
     * cur(y) vs prev(y + d) and prev(y) vs cur(y - d).
     */
    static void markFloating(Frame prev, Frame cur, int top, int bottom, int d, boolean[] mask) {
        if (d <= 0) return;
        int h = cur.h;
        int n = SAMPLES;
        int threshold = Math.max(3, n / 32);
        boolean[] rows = new boolean[h];
        // Dominant (background) luminance of the region. Stationary background pixels are no
        // evidence of an overlay: over a flat background they would create "ghost" rows exactly d
        // away from a real overlay, whose reference pixel is hidden by that overlay.
        int[] hist = new int[256];
        for (int y = top; y < bottom; y += 2) {
            for (int i = 0; i < n; i++) hist[cur.sig[y * n + i]]++;
        }
        int bg = 0;
        for (int v = 1; v < 256; v++) if (hist[v] > hist[bg]) bg = v;
        int flagged = 0;
        for (int y = top; y < bottom; y++) {
            boolean fwd = y + d < bottom;
            boolean rev = y - d >= top;
            if (!fwd && !rev) continue;
            int count = 0;
            int ic = y * n;
            int ip = y * n;
            int ipf = (y + d) * n;
            int icr = (y - d) * n;
            for (int i = 0; i < n; i++) {
                // An overlay stays put on screen and is not the background colour.
                if (Math.abs(cur.sig[ic + i] - prev.sig[ip + i]) > LUMA_TOL / 2) continue;
                if (Math.abs(cur.sig[ic + i] - bg) <= LUMA_TOL / 2) continue;
                boolean moved = true;
                if (fwd && Math.abs(cur.sig[ic + i] - prev.sig[ipf + i]) <= LUMA_TOL) moved = false;
                if (moved && rev && Math.abs(prev.sig[ip + i] - cur.sig[icr + i]) <= LUMA_TOL) moved = false;
                if (moved) count++;
            }
            if (count >= threshold) { rows[y] = true; flagged++; }
        }
        // A wrong offset would flag nearly everything; ignore such a pair instead of poisoning the mask.
        if (flagged > (bottom - top) / 2) return;

        // Fill small gaps (icons hit only some rows), then dilate.
        int last = -1;
        for (int y = top; y < bottom; y++) {
            if (!rows[y]) continue;
            if (last >= 0 && y - last > 1 && y - last <= FLOAT_GAP_FILL) {
                for (int k = last + 1; k < y; k++) rows[k] = true;
            }
            last = y;
        }
        for (int y = top; y < bottom; y++) {
            if (!rows[y]) continue;
            int from = Math.max(top, y - FLOAT_DILATE);
            int to = Math.min(bottom - 1, y + FLOAT_DILATE);
            for (int k = from; k <= to; k++) mask[k] = true;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
