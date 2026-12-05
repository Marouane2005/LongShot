package com.marouane.longshot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Floating LONG button. Tap it to auto-scroll the current app and stitch one tall screenshot.
 *
 * <p>Loop: hide button, take screenshot, show button, stitch (worker thread), slow swipe with a
 * short hold at the end (no fling), wait for the content to settle, repeat. Stops at the end of
 * the page, on STOP, on a failed match or at {@link #MAX_HEIGHT}; then saves one PNG to
 * Pictures/LongShot.
 *
 * <p>Threading: UI, overlay and gestures on the main thread; screenshots, stitching and saving
 * on a single worker thread (so they never run concurrently).
 */
public class CaptureService extends AccessibilityService {

    /** Maximum output height in output pixels. */
    static final int MAX_HEIGHT = 20000;
    /** Budget for the output bitmap; frames are downscaled if width * MAX_HEIGHT would exceed it. */
    private static final long MAX_OUTPUT_BYTES = 96L * 1024 * 1024;
    /** Safety net in case a page never ends and never repeats. */
    private static final int MAX_FRAMES = 250;

    /** Wait after the swipe before the screenshot, so the content has stopped moving. */
    private static final long SETTLE_MS = 350;
    /** Time for the hidden button to disappear from the composited screen. */
    private static final long HIDE_MS = 120;
    /** takeScreenshot is rate limited by the platform (about 3 per second). */
    private static final long SCREENSHOT_INTERVAL_MS = 400;
    private static final int MAX_SCREENSHOT_RETRIES = 5;
    /** A swipe that was cancelled leaves the page where it was; try again this many times. */
    private static final int MAX_SWIPE_RETRIES = 2;
    /** Slow drag... */
    private static final long SWIPE_MS = 500;
    /** ...followed by holding the finger still, so the release velocity is ~0 and nothing flings. */
    private static final long HOLD_MS = 150;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService worker;
    private WindowManager windows;
    private Button button;
    private WindowManager.LayoutParams params;

    /** Written on the main thread, read on both. */
    private volatile boolean running;
    private volatile boolean stopRequested;
    private volatile Session session;

    // Main thread only.
    private long lastShotAt;
    private int screenshotRetries;
    private boolean saving;

    /** Per-capture state. Only touched on the worker thread after creation. */
    private static final class Session {
        int screenW;
        int screenH;
        /** frame px = screen px * scale. */
        float scale = 1f;
        int frameW;
        int frameH;
        Stitcher stitcher;
        BitmapSink sink;
        /** Distance of the last swipe in frame px (tie-break hint for the matcher). */
        int lastScrollHint = -1;
        /** Written on the worker thread, read on the main thread. */
        volatile int frames;
        /** The last swipe was cancelled, so an unchanged page does not mean the end. */
        volatile boolean swipeCancelled;
        int cancelledRetries;
    }

    /** Output rows go straight into one preallocated bitmap (native memory, not Java heap). */
    private static final class BitmapSink implements Stitcher.Sink {
        final Bitmap out;
        final int width;
        int rows;

        BitmapSink(Bitmap out) {
            this.out = out;
            this.width = out.getWidth();
        }

        @Override
        public void append(int[] px, int srcY, int count) {
            if (count <= 0) return;
            out.setPixels(px, srcY * width, width, 0, rows, width, count);
            rows += count;
        }

        @Override
        public int height() {
            return rows;
        }
    }

    // ---- service lifecycle -----------------------------------------------------------------

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        windows = (WindowManager) getSystemService(WINDOW_SERVICE);
        worker = Executors.newSingleThreadExecutor();
        showButton();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Not needed: the service only uses screenshots and gestures.
    }

    @Override
    public void onInterrupt() {
        if (running) finishSession(getString(R.string.msg_stopped));
    }

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacksAndMessages(null);
        if (button != null && button.isAttachedToWindow()) windows.removeView(button);
        button = null;
        final Session s = session;
        session = null;
        if (worker != null) {
            // Free the big output bitmap after anything still running on the worker.
            worker.execute(() -> {
                if (s != null && s.sink != null) s.sink.out.recycle();
            });
            worker.shutdown();
        }
        super.onDestroy();
    }

    // ---- floating button -------------------------------------------------------------------

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // Drag math uses absolute screen coordinates, so LEFT is deliberate; the click is forwarded
    // to performClick() on a tap.
    @SuppressLint({"ClickableViewAccessibility", "RtlHardcoded"})
    private void showButton() {
        button = new Button(this);
        button.setTypeface(getResources().getFont(R.font.plex_sans_semibold));
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setMinimumWidth(dp(64));
        button.setMinimumHeight(dp(48)); // touch target
        button.setPadding(dp(16), dp(8), dp(16), dp(8));
        button.setStateListAnimator(null);
        setButtonState(ButtonState.IDLE);

        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        // LEFT (not START) so drag math is the same in RTL locales.
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = dp(8);
        params.y = getResources().getDisplayMetrics().heightPixels / 3;

        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        button.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private int startX;
            private int startY;
            private boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = params.x;
                        startY = params.y;
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (!dragged && dx * dx + dy * dy > slop * slop) dragged = true;
                        if (dragged && button != null && button.isAttachedToWindow()) {
                            params.x = startX + Math.round(dx);
                            params.y = startY + Math.round(dy);
                            windows.updateViewLayout(button, params);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!dragged) v.performClick();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                    default:
                        return false;
                }
            }
        });
        button.setOnClickListener(v -> onButton());
        windows.addView(button, params);
    }

    private enum ButtonState { IDLE, RUNNING, SAVING }

    /** Label, description and colours of the floating button for the current phase. */
    private void setButtonState(ButtonState state) {
        if (button == null) return;
        boolean idle = state == ButtonState.IDLE;
        int fill = getColor(idle ? R.color.accent : R.color.stop_bg);
        int ink = getColor(idle ? R.color.on_accent : R.color.on_stop);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), ink & 0x66FFFFFF); // keeps the edge visible over same-coloured content
        button.setBackground(bg);
        button.setTextColor(ink);
        switch (state) {
            case RUNNING:
                button.setText(R.string.button_stop);
                button.setContentDescription(getString(R.string.button_stop_desc));
                break;
            case SAVING:
                button.setText(R.string.button_saving);
                button.setContentDescription(getString(R.string.button_saving_desc));
                break;
            case IDLE:
            default:
                button.setText(R.string.button_long);
                button.setContentDescription(getString(R.string.button_long_desc));
                break;
        }
    }

    private void setButtonHidden(boolean hidden) {
        if (button != null) button.setVisibility(hidden ? View.INVISIBLE : View.VISIBLE);
    }

    private void onButton() {
        if (saving) return;
        if (running) {
            stopRequested = true;
            setButtonState(ButtonState.SAVING);
        } else {
            start();
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    // ---- capture loop (main thread) ------------------------------------------------------

    private void start() {
        running = true;
        stopRequested = false;
        screenshotRetries = 0;
        session = new Session();
        setButtonState(ButtonState.RUNNING);
        capture();
    }

    /** Hides the overlay, then takes a screenshot once the overlay is gone and the rate limit allows. */
    private void capture() {
        if (!running) return;
        if (stopRequested && session != null && session.frames > 0) {
            finishSession(getString(R.string.msg_stopped));
            return;
        }
        setButtonHidden(true);
        long wait = Math.max(HIDE_MS, lastShotAt + SCREENSHOT_INTERVAL_MS - SystemClock.uptimeMillis());
        main.postDelayed(this::takeShot, wait);
    }

    private void takeShot() {
        if (!running) return;
        lastShotAt = SystemClock.uptimeMillis();
        takeScreenshot(Display.DEFAULT_DISPLAY, worker, new TakeScreenshotCallback() {
            @Override
            public void onSuccess(ScreenshotResult result) {
                onScreenshot(result); // worker thread
            }

            @Override
            public void onFailure(int errorCode) {
                main.post(() -> onScreenshotFailed(errorCode));
            }
        });
    }

    private void onScreenshotFailed(int code) {
        if (!running) return;
        setButtonHidden(false);
        if (code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && screenshotRetries++ < MAX_SCREENSHOT_RETRIES) {
            main.postDelayed(this::capture, SCREENSHOT_INTERVAL_MS);
            return;
        }
        finishSession(getString(R.string.msg_screenshot_failed, code));
    }

    /** Slow swipe up by {@code step} px, then hold still, then wait for the content to settle. */
    private void scroll(final float x, final float fromY, final float toY) {
        if (!running) return;
        if (stopRequested) {
            finishSession(getString(R.string.msg_stopped));
            return;
        }
        screenshotRetries = 0;
        final Session current = session;
        if (current != null) current.swipeCancelled = false;
        Path path = new Path();
        path.moveTo(x, fromY);
        path.lineTo(x, toY);
        final GestureDescription.StrokeDescription drag =
                new GestureDescription.StrokeDescription(path, 0, SWIPE_MS, true);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(drag).build();
        boolean sent = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription g) {
                hold(drag, x, toY);
            }

            @Override
            public void onCancelled(GestureDescription g) {
                if (current != null) current.swipeCancelled = true;
                main.postDelayed(CaptureService.this::capture, SETTLE_MS);
            }
        }, main);
        if (!sent) finishSession(getString(R.string.msg_scroll_failed));
    }

    private void hold(GestureDescription.StrokeDescription drag, float x, float y) {
        if (!running) return;
        Path still = new Path();
        still.moveTo(x, y);
        still.lineTo(x, y - 1); // a 1 px move over HOLD_MS: velocity ~0, so no fling on release
        GestureDescription.StrokeDescription end = drag.continueStroke(still, 0, HOLD_MS, false);
        GestureResultCallback settle = new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription g) {
                main.postDelayed(CaptureService.this::capture, SETTLE_MS);
            }

            @Override
            public void onCancelled(GestureDescription g) {
                main.postDelayed(CaptureService.this::capture, SETTLE_MS);
            }
        };
        if (!dispatchGesture(new GestureDescription.Builder().addStroke(end).build(), settle, main)) {
            main.postDelayed(this::capture, SETTLE_MS);
        }
    }

    // ---- frames (worker thread) --------------------------------------------------------

    private void onScreenshot(AccessibilityService.ScreenshotResult result) {
        HardwareBuffer buffer = result.getHardwareBuffer();
        Bitmap frame = null;
        String error = null;
        try {
            ColorSpace cs = result.getColorSpace();
            if (cs == null) cs = ColorSpace.get(ColorSpace.Named.SRGB);
            Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, cs);
            if (hardware != null) {
                try {
                    frame = hardware.copy(Bitmap.Config.ARGB_8888, false);
                } finally {
                    hardware.recycle();
                }
            }
            if (frame == null) error = getString(R.string.msg_unreadable);
        } catch (RuntimeException | OutOfMemoryError e) {
            error = getString(R.string.msg_unreadable);
        } finally {
            buffer.close();
        }
        main.post(() -> setButtonHidden(false));

        Session s = session;
        if (!running || s == null) {
            if (frame != null) frame.recycle();
            return;
        }
        if (error != null) {
            postFinish(error);
            return;
        }
        try {
            process(s, frame);
        } catch (OutOfMemoryError e) {
            postFinish(getString(R.string.msg_out_of_memory));
        } catch (RuntimeException e) {
            postFinish(getString(R.string.msg_stopped_with, String.valueOf(e.getMessage())));
        }
    }

    private void process(Session s, Bitmap frame) {
        if (s.stitcher == null) {
            if (!init(s, frame.getWidth(), frame.getHeight())) {
                frame.recycle();
                postFinish(getString(R.string.msg_out_of_memory));
                return;
            }
        } else if (frame.getWidth() != s.screenW || frame.getHeight() != s.screenH) {
            frame.recycle();
            postFinish(getString(R.string.msg_rotated));
            return;
        }

        int[] px = pixels(s, frame); // recycles frame
        Stitcher.Result res = s.stitcher.add(px, s.lastScrollHint);
        s.frames++;

        switch (res) {
            case END:
                if (s.swipeCancelled && s.cancelledRetries++ < MAX_SWIPE_RETRIES) {
                    break; // the swipe never moved the page: scroll again instead of stopping
                }
                postFinish(getString(R.string.msg_end));
                return;
            case NO_MATCH:
                postFinish(getString(R.string.msg_no_match));
                return;
            case FULL:
                postFinish(getString(R.string.msg_max_height));
                return;
            case CONTINUE:
            default:
                break;
        }
        if (stopRequested) {
            postFinish(getString(R.string.msg_stopped));
            return;
        }
        if (s.frames >= MAX_FRAMES) {
            postFinish(getString(R.string.msg_frame_limit));
            return;
        }

        // Plan the next swipe in screen px: centred in the scrollable region, about half of it.
        float inv = 1f / s.scale;
        float top = s.stitcher.regionTop() * inv;
        float bottom = s.stitcher.regionBottom() * inv;
        float region = bottom - top;
        float step = s.stitcher.plannedStep() * inv;
        step = Math.max(region * 0.2f, Math.min(region * 0.6f, step));
        float mid = (top + bottom) / 2f;
        final float x = s.screenW / 2f; // centre: works for LTR and RTL layouts
        final float fromY = mid + step / 2f;
        final float toY = mid - step / 2f;
        // Touch slop is eaten before the list starts moving.
        float slop = ViewConfiguration.get(this).getScaledTouchSlop();
        s.lastScrollHint = Math.max(1, Math.round((step - slop) * s.scale));
        main.post(() -> scroll(x, fromY, toY));
    }

    private boolean init(Session s, int w, int h) {
        s.screenW = w;
        s.screenH = h;
        float scale = 1f;
        long bytes = (long) w * MAX_HEIGHT * 4;
        if (bytes > MAX_OUTPUT_BYTES) scale = (float) MAX_OUTPUT_BYTES / bytes;
        Bitmap out = null;
        for (int attempt = 0; attempt < 4 && out == null; attempt++) {
            int fw = Math.max(Stitcher.SAMPLES, Math.round(w * scale));
            try {
                out = Bitmap.createBitmap(fw, MAX_HEIGHT, Bitmap.Config.ARGB_8888);
            } catch (OutOfMemoryError e) {
                scale *= 0.7f;
            }
        }
        if (out == null) return false;
        s.scale = scale;
        s.frameW = out.getWidth();
        s.frameH = Math.max(64, Math.round(h * scale));
        s.sink = new BitmapSink(out);
        int statusBar = Math.round(systemDimen("status_bar_height") * scale);
        int navBar = Math.round(systemDimen("navigation_bar_height") * scale);
        s.stitcher = new Stitcher(s.frameW, s.frameH, statusBar, navBar, MAX_HEIGHT, s.sink);
        return true;
    }

    /** System bar sizes are not exposed by a public API that works from a service. */
    @SuppressLint("DiscouragedApi")
    private int systemDimen(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    /** ARGB pixels of the frame at session scale. Recycles {@code frame}. */
    private static int[] pixels(Session s, Bitmap frame) {
        Bitmap src = frame;
        if (frame.getWidth() != s.frameW || frame.getHeight() != s.frameH) {
            src = Bitmap.createScaledBitmap(frame, s.frameW, s.frameH, true);
            if (src != frame) frame.recycle();
        }
        int[] px = new int[s.frameW * s.frameH];
        src.getPixels(px, 0, s.frameW, 0, 0, s.frameW, s.frameH);
        src.recycle();
        return px;
    }

    private void postFinish(final String msg) {
        main.post(() -> finishSession(msg));
    }

    // ---- finish + save -------------------------------------------------------------------

    private void finishSession(final String msg) {
        if (!running) return;
        running = false;
        saving = true;
        main.removeCallbacksAndMessages(null);
        setButtonHidden(false);
        setButtonState(ButtonState.SAVING);
        final Session s = session;
        session = null;
        worker.execute(() -> {
            final String saved = save(s);
            main.post(() -> {
                saving = false;
                setButtonState(ButtonState.IDLE);
                toast(saved == null ? msg : getString(R.string.result_with_saved, msg, saved));
            });
        });
    }

    /** Writes the stitched image as one PNG. Returns a user message, or null if nothing was captured. */
    private String save(Session s) {
        if (s == null) return null;
        if (s.stitcher == null) {
            // Setup failed after the output bitmap was allocated.
            if (s.sink != null) s.sink.out.recycle();
            return null;
        }
        Bitmap out = s.sink.out;
        Uri uri = null;
        ContentResolver resolver = getContentResolver();
        try {
            s.stitcher.finish();
            int h = s.sink.height();
            if (h <= 0) return null;
            // Shrink the preallocated bitmap in place (same width and config, so rows are kept).
            out.setHeight(h);

            String name = "LongShot_" + System.currentTimeMillis() + ".png";
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/LongShot");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return getString(R.string.msg_save_no_access);
            try (OutputStream os = resolver.openOutputStream(uri)) {
                if (os == null || !out.compress(Bitmap.CompressFormat.PNG, 100, os)) {
                    throw new IOException("write failed");
                }
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            return getString(R.string.saved, out.getWidth(), h);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            if (uri != null) {
                try {
                    resolver.delete(uri, null, null);
                } catch (RuntimeException ignored) {
                    // best effort
                }
            }
            return getString(R.string.msg_save_failed, String.valueOf(e.getMessage()));
        } finally {
            out.recycle();
        }
    }
}
