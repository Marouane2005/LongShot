package com.marouane.longshot;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Test;

/**
 * Tests offset matching, fixed-bar detection, overlay handling and full stitching using
 * synthetic "bitmaps" (ARGB int arrays): a tall page made of text-like blocks separated by
 * flat background gaps, viewed through a screen with a fixed header and bottom nav.
 */
public class StitcherTest {

    static final int W = 360;
    static final int H = 800;
    static final int STATUS = 30;
    static final int HEADER = 120;   // status bar + app bar + tabs
    static final int NAV = 70;
    static final int CONTENT = H - HEADER - NAV;

    // ---- synthetic content --------------------------------------------------------------

    /** A page of "posts": text lines, avatars, separators, flat gaps. */
    static int[] page(int len, long seed, boolean dark, boolean rtl) {
        Random r = new Random(seed);
        int bg = dark ? 0xFF000000 : 0xFFFFFFFF;
        int[] px = new int[W * len];
        java.util.Arrays.fill(px, bg);
        int y = 0;
        while (y < len) {
            int kind = r.nextInt(5);
            if (kind == 0) {            // flat gap
                y += 8 + r.nextInt(30);
            } else if (kind == 1) {     // separator line
                int c = dark ? 0xFF2F3336 : 0xFFEFF3F4;
                for (int k = 0; k < 2 && y < len; k++, y++) fillRow(px, y, 0, W, c);
            } else {                    // line of "text": random glyph rectangles
                int lineH = 14 + r.nextInt(18);
                int fg = dark ? (0xFF000000 | (180 + r.nextInt(75)) * 0x010101) : (0xFF000000 | r.nextInt(70) * 0x010101);
                if (r.nextInt(6) == 0) fg = 0xFF1D9BF0; // link colour
                int x = 12 + r.nextInt(20);
                int end = W - 12 - r.nextInt(80);
                while (x < end) {
                    int gw = 3 + r.nextInt(12);
                    int gh = 6 + r.nextInt(lineH - 5);
                    int gy = y + (lineH - gh);
                    int gx = rtl ? W - x - gw : x;
                    for (int yy = gy; yy < gy + gh && yy < len; yy++) fillRow(px, yy, gx, gx + gw, fg);
                    x += gw + 2 + r.nextInt(6);
                }
                y += lineH + 4 + r.nextInt(6);
            }
        }
        return px;
    }

    static void fillRow(int[] px, int y, int x0, int x1, int c) {
        int w = W;
        x0 = Math.max(0, x0);
        x1 = Math.min(w, x1);
        for (int x = x0; x < x1; x++) px[y * w + x] = c;
    }

    static final class Screen {
        boolean dark;
        boolean fab;
        boolean translucentNav;
        boolean overlayButton;  // e.g. the system accessibility floating button
        int clock;              // status bar clock changes between frames
    }

    /** One screenshot showing page rows [offset, offset + CONTENT). */
    static int[] frame(int[] page, int offset, Screen s) {
        int[] px = new int[W * H];
        int bg = s.dark ? 0xFF000000 : 0xFFFFFFFF;
        int fg = s.dark ? 0xFFFFFFFF : 0xFF0F1419;
        java.util.Arrays.fill(px, bg);
        // Status bar with a "clock" that may change.
        for (int y = 4; y < STATUS - 4; y++) fillRow(px, y, 10 + s.clock * 3, 40 + s.clock * 3, fg);
        // App bar: logo + avatar, tabs with underline.
        for (int y = 45; y < 75; y++) fillRow(px, y, W / 2 - 15, W / 2 + 15, fg);
        for (int y = 45; y < 75; y++) fillRow(px, y, W - 50, W - 20, 0xFF888888);
        for (int y = 90; y < 104; y++) { fillRow(px, y, 40, 120, fg); fillRow(px, y, 200, 300, fg); }
        for (int y = 114; y < 117; y++) fillRow(px, y, 220, 330, 0xFF1D9BF0);
        fillRow(px, HEADER - 1, 0, W, s.dark ? 0xFF2F3336 : 0xFFEFF3F4);
        // Content.
        System.arraycopy(page, offset * W, px, HEADER * W, CONTENT * W);
        // Bottom nav.
        int navTop = H - NAV;
        for (int y = navTop; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int i = y * W + x;
                px[i] = s.translucentNav ? blend(px[i], bg, 0.75) : bg;
            }
        }
        fillRow(px, navTop, 0, W, s.dark ? 0xFF2F3336 : 0xFFEFF3F4);
        for (int k = 0; k < 5; k++) {
            int cx = 36 + k * 72;
            for (int y = navTop + 20; y < navTop + 48; y++) fillRow(px, y, cx - 12, cx + 12, fg);
        }
        if (s.fab) {      // floating action button, fixed on screen, inside the content area
            int cy = H - NAV - 70;
            for (int y = cy - 28; y < cy + 28; y++) fillRow(px, y, 20, 76, 0xFF1D9BF0);
            for (int y = cy - 2; y < cy + 2; y++) fillRow(px, y, 36, 60, 0xFFFFFFFF);
        }
        if (s.overlayButton) {
            for (int y = 420; y < 470; y++) fillRow(px, y, 4, 50, 0xFF1A4A8A);
        }
        return px;
    }

    static int blend(int a, int b, double t) {
        int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    static final class ArraySink implements Stitcher.Sink {
        final int[] out;
        int rows;

        ArraySink(int maxRows) { out = new int[W * maxRows]; }

        @Override public void append(int[] px, int srcY, int n) {
            System.arraycopy(px, srcY * W, out, rows * W, n * W);
            rows += n;
        }

        @Override public int height() { return rows; }

        int[] row(int y) {
            int[] r = new int[W];
            System.arraycopy(out, y * W, r, 0, W);
            return r;
        }
    }

    static int[] row(int[] px, int y) {
        int[] r = new int[W];
        System.arraycopy(px, y * W, r, 0, W);
        return r;
    }

    static int lastRunOffset;

    /** Simulates scrolling a page with the given steps until the end, like CaptureService does. */
    static Stitcher.Result run(Stitcher st, int[] page, Screen s, int[] steps, int maxFrames) {
        int maxOffset = page.length / W - CONTENT;
        int offset = 0;
        Stitcher.Result res = st.add(frame(page, offset, s), -1);
        for (int i = 0; i < maxFrames && res == Stitcher.Result.CONTINUE; i++) {
            // Like CaptureService: never scroll further than the stitcher plans.
            int step = Math.min(steps[i % steps.length], st.plannedStep());
            offset = Math.min(maxOffset, offset + step);
            s.clock = (s.clock + 1) % 2;
            res = st.add(frame(page, offset, s), step);
        }
        st.finish();
        lastRunOffset = offset;
        return res;
    }

    // ---- fixed bars ---------------------------------------------------------------------

    @Test
    public void detectsFixedHeaderAndBottomNav() {
        int[] p = page(3000, 1, false, false);
        Screen s = new Screen();
        Stitcher.Frame a = Stitcher.frame(frame(p, 0, s), W, H);
        Stitcher.Frame b = Stitcher.frame(frame(p, 280, s), W, H);
        int top = Stitcher.fixedTop(a, b, 0);
        int bottom = Stitcher.fixedBottom(a, b, 0);
        // At least the real bars; a few flat content rows next to them may also match, never less.
        assertTrue("top=" + top, top >= HEADER && top < HEADER + 40);
        assertTrue("bottom=" + bottom, bottom >= NAV && bottom < NAV + 40);
    }

    @Test
    public void statusBarHintSurvivesClockChange() {
        int[] p = page(3000, 2, true, false);
        Screen s1 = new Screen();
        s1.dark = true;
        Screen s2 = new Screen();
        s2.dark = true;
        s2.clock = 1;
        Stitcher.Frame a = Stitcher.frame(frame(p, 0, s1), W, H);
        Stitcher.Frame b = Stitcher.frame(frame(p, 300, s2), W, H);
        assertTrue(Stitcher.fixedTop(a, b, 0) < STATUS);
        assertTrue(Stitcher.fixedTop(a, b, STATUS) >= HEADER);
    }

    @Test
    public void identicalFramesAreEnd() {
        int[] p = page(3000, 3, false, false);
        Screen s = new Screen();
        List<Integer> heights = new ArrayList<>();
        ArraySink sink = new ArraySink(20000);
        Stitcher st = new Stitcher(W, H, STATUS, 0, 20000, sink);
        assertEquals(Stitcher.Result.CONTINUE, st.add(frame(p, 500, s), -1));
        assertEquals(Stitcher.Result.END, st.add(frame(p, 500, s), 300));
        st.finish();
        heights.add(sink.height());
        assertEquals(H, (int) heights.get(0));
    }

    // ---- offset matching ----------------------------------------------------------------

    private void assertOffset(boolean dark, boolean rtl, boolean fab, int expectedHint) {
        int[] p = page(4000, 10 + (dark ? 1 : 0) + (rtl ? 2 : 0), dark, rtl);
        Screen s = new Screen();
        s.dark = dark;
        s.fab = fab;
        // With an unmasked overlay the overlap must be large enough (the first pair: ~35-50 % step).
        int[] ds = fab ? new int[] {1, 37, 150, 299, 305} : new int[] {1, 37, 150, 299, 305, 420, 512};
        for (int d : ds) {
            Stitcher.Frame a = Stitcher.frame(frame(p, 900, s), W, H);
            Stitcher.Frame b = Stitcher.frame(frame(p, 900 + d, s), W, H);
            int top = Stitcher.fixedTop(a, b, STATUS);
            int bottom = H - Stitcher.fixedBottom(a, b, 0);
            int[] m = Stitcher.findOffset(a, b, top, bottom, null, expectedHint);
            assertNotNull("no match for d=" + d, m);
            assertEquals("dark=" + dark + " rtl=" + rtl + " fab=" + fab, d, m[0]);
        }
    }

    @Test public void offsetLight() { assertOffset(false, false, false, -1); }

    @Test public void offsetDarkMode() { assertOffset(true, false, false, -1); }

    @Test public void offsetRtl() { assertOffset(false, true, false, -1); }

    @Test public void offsetDarkRtlWithFab() { assertOffset(true, true, true, 300); }

    @Test public void offsetIgnoresWrongExpectedHint() { assertOffset(false, false, true, 100); }

    @Test
    public void largeOffsetWithKnownOverlayMask() {
        int[] p = page(4000, 15, true, true);
        Screen s = new Screen();
        s.dark = true;
        s.fab = true;
        Stitcher.Frame a = Stitcher.frame(frame(p, 900, s), W, H);
        Stitcher.Frame b = Stitcher.frame(frame(p, 1200, s), W, H);
        boolean[] mask = new boolean[H];
        Stitcher.markFloating(a, b, HEADER, H - NAV, 300, mask);
        for (int d : new int[] {420, 480, 512}) {
            Stitcher.Frame c = Stitcher.frame(frame(p, 900 + d, s), W, H);
            int[] m = Stitcher.findOffset(a, c, HEADER, H - NAV, mask, 300);
            assertNotNull("no match for d=" + d, m);
            assertEquals(d, m[0]);
        }
    }

    @Test
    public void plannedStepStaysAboveOverlay() {
        int[] p = page(6000, 16, false, false);
        Screen s = new Screen();
        s.overlayButton = true;      // rows 420..470
        ArraySink sink = new ArraySink(20000);
        Stitcher st = new Stitcher(W, H, STATUS, 0, 20000, sink);
        assertTrue(st.plannedStep() < (H - 2 * (H / 8)) / 2);
        st.add(frame(p, 0, s), -1);
        st.add(frame(p, 200, s), 200);
        int step = st.plannedStep();
        assertTrue("step=" + step, step <= 420 - Stitcher.FLOAT_DILATE - st.regionTop());
        assertTrue("step=" + step, step >= (int) ((st.regionBottom() - st.regionTop()) * Stitcher.MIN_STEP_FRACTION));
    }

    @Test
    public void unrelatedFramesDoNotMatch() {
        int[] p1 = page(3000, 20, false, false);
        int[] p2 = page(3000, 21, false, false);
        Screen s = new Screen();
        Stitcher.Frame a = Stitcher.frame(frame(p1, 0, s), W, H);
        Stitcher.Frame b = Stitcher.frame(frame(p2, 0, s), W, H);
        assertNull(Stitcher.findOffset(a, b, HEADER, H - NAV, null, 300));
    }

    @Test
    public void floatingButtonRowsAreMarked() {
        int[] p = page(3000, 30, false, false);
        Screen s = new Screen();
        s.fab = true;
        Stitcher.Frame a = Stitcher.frame(frame(p, 0, s), W, H);
        Stitcher.Frame b = Stitcher.frame(frame(p, 300, s), W, H);
        boolean[] mask = new boolean[H];
        Stitcher.markFloating(a, b, HEADER, H - NAV, 300, mask);
        int cy = H - NAV - 70;
        for (int y = cy - 26; y < cy + 26; y++) assertTrue("row " + y, mask[y]);
        int marked = 0;
        for (boolean m : mask) if (m) marked++;
        assertTrue("too many rows marked: " + marked, marked < 56 + 2 * Stitcher.FLOAT_DILATE + 2 * Stitcher.FLOAT_GAP_FILL);
        assertFalse(mask[HEADER + 50]);
    }

    // ---- full pipeline ------------------------------------------------------------------

    private void assertSeamless(boolean dark, boolean rtl) {
        int len = 3600;
        int[] p = page(len, 40 + (dark ? 1 : 0) + (rtl ? 2 : 0), dark, rtl);
        Screen s = new Screen();
        s.dark = dark;
        ArraySink sink = new ArraySink(20000);
        Stitcher st = new Stitcher(W, H, STATUS, 0, 20000, sink);
        Stitcher.Result res = run(st, p, s, new int[] {300, 330, 280, 305}, 100);
        assertEquals(Stitcher.Result.END, res);
        assertEquals(HEADER + len + NAV, sink.height());
        Screen clean = new Screen();
        clean.dark = dark;
        clean.clock = 0;
        int[] first = frame(p, 0, clean);
        for (int y = STATUS; y < HEADER; y++) assertArrayEquals("header row " + y, row(first, y), sink.row(y));
        for (int y = 0; y < len; y++) assertArrayEquals("content row " + y, row(p, y), sink.row(HEADER + y));
        int[] last = frame(p, len - CONTENT, clean);
        for (int y = 0; y < NAV; y++) assertArrayEquals("nav row " + y, row(last, H - NAV + y), sink.row(HEADER + len + y));
    }

    @Test public void stitchesSeamlesslyLight() { assertSeamless(false, false); }

    @Test public void stitchesSeamlesslyDarkRtl() { assertSeamless(true, true); }

    @Test
    public void floatingButtonAndOverlayAreRemovedFromContent() {
        int len = 3600;
        int[] p = page(len, 50, true, true);
        Screen s = new Screen();
        s.dark = true;
        s.fab = true;
        s.overlayButton = true;
        ArraySink sink = new ArraySink(20000);
        Stitcher st = new Stitcher(W, H, STATUS, 0, 20000, sink);
        assertEquals(Stitcher.Result.END, run(st, p, s, new int[] {310, 290, 330}, 100));
        assertEquals(HEADER + len + NAV, sink.height());
        // Everything above the last screen must be exact page content: no FAB, no overlay.
        int lastScreenStart = len - CONTENT;
        for (int y = 0; y < lastScreenStart; y++) {
            assertArrayEquals("content row " + y, row(p, y), sink.row(HEADER + y));
        }
    }

    @Test
    public void translucentBottomNavIsNotRepeated() {
        int len = 3000;
        int[] p = page(len, 60, false, false);
        Screen s = new Screen();
        s.translucentNav = true;
        ArraySink sink = new ArraySink(20000);
        Stitcher st = new Stitcher(W, H, STATUS, 0, 20000, sink);
        assertEquals(Stitcher.Result.END, run(st, p, s, new int[] {300, 320}, 100));
        assertEquals(HEADER + len + NAV, sink.height());
        int lastScreenStart = len - CONTENT;
        for (int y = 0; y < lastScreenStart; y++) {
            assertArrayEquals("content row " + y, row(p, y), sink.row(HEADER + y));
        }
    }

    @Test
    public void stopsAtMaxHeight() {
        int[] p = page(20000, 70, false, false);
        Screen s = new Screen();
        int max = 3000;
        ArraySink sink = new ArraySink(max);
        Stitcher st = new Stitcher(W, H, STATUS, 0, max, sink);
        assertEquals(Stitcher.Result.FULL, run(st, p, s, new int[] {300}, 1000));
        assertTrue(sink.height() <= max);
        assertTrue(sink.height() > max - H);
    }

    @Test
    public void userStopKeepsWhatWasCaptured() {
        int[] p = page(6000, 80, false, false);
        Screen s = new Screen();
        ArraySink sink = new ArraySink(20000);
        Stitcher st = new Stitcher(W, H, STATUS, 0, 20000, sink);
        assertEquals(Stitcher.Result.CONTINUE, run(st, p, s, new int[] {300}, 3));
        // 4 frames: the output is header + (last offset + CONTENT) content rows + nav rows.
        int shown = lastRunOffset + CONTENT;
        assertTrue(lastRunOffset > 600);
        assertEquals(HEADER + shown + NAV, sink.height());
        for (int y = 0; y < shown; y++) assertArrayEquals(row(p, y), sink.row(HEADER + y));
    }

    @Test
    public void singleFrameIsSavedAsIs() {
        int[] p = page(3000, 90, false, false);
        ArraySink sink = new ArraySink(20000);
        Stitcher st = new Stitcher(W, H, STATUS, 0, 20000, sink);
        int[] f = frame(p, 0, new Screen());
        st.add(f, -1);
        st.finish();
        assertEquals(H, sink.height());
        assertArrayEquals(f, java.util.Arrays.copyOf(sink.out, W * H));
    }

    /**
     * Random pages, step sizes and overlays. Seeds 109 and 125 once lost rows: a flat gap under the
     * app bar looked like part of the fixed header, so rows held back for the floating button were
     * dropped when the header seemed to grow.
     */
    @Test
    public void randomPagesStitchWithoutLosingRows() {
        int[] seeds = new int[62];
        for (int i = 0; i < 60; i++) seeds[i] = i;
        seeds[60] = 109;
        seeds[61] = 125;
        StringBuilder failures = new StringBuilder();
        for (int seed : seeds) {
            String problem = stitchRandomPage(seed);
            if (problem != null) failures.append("seed ").append(seed).append(": ").append(problem).append('\n');
        }
        assertEquals(failures.toString(), 0, failures.length());
    }

    private static String stitchRandomPage(int seed) {
        Random r = new Random(seed);
        boolean dark = r.nextBoolean();
        boolean rtl = r.nextBoolean();
        int len = CONTENT + 200 + r.nextInt(5000);
        int[] p = page(len, 1000 + seed, dark, rtl);
        Screen s = new Screen();
        s.dark = dark;
        s.fab = r.nextInt(3) == 0;
        s.translucentNav = r.nextInt(4) == 0;
        int[] steps = new int[1 + r.nextInt(4)];
        for (int i = 0; i < steps.length; i++) steps[i] = 120 + r.nextInt(300);
        int navHint = r.nextBoolean() ? 0 : NAV;
        ArraySink sink = new ArraySink(20000);
        Stitcher st = new Stitcher(W, H, STATUS, navHint, 20000, sink);
        Stitcher.Result res = run(st, p, s, steps, 100);
        if (res != Stitcher.Result.END) return "result " + res;
        if (sink.height() != HEADER + len + NAV) return "height " + sink.height() + " instead of " + (HEADER + len + NAV);
        // Overlays may stay in the last screen, everything above it must be exact page content.
        int exact = s.fab || s.translucentNav ? len - CONTENT : len;
        for (int y = 0; y < exact; y++) {
            if (!java.util.Arrays.equals(row(p, y), sink.row(HEADER + y))) return "content row " + y + " differs";
        }
        return null;
    }
}
