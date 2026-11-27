package com.marouane.longshot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public class CaptureService extends AccessibilityService {
    private static final int MAX_HEIGHT = 16000; // keeps memory use reasonable
    private static final int SAMPLES = 32;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Bitmap> parts = new ArrayList<>();
    private WindowManager windows;
    private TextView button;
    private WindowManager.LayoutParams params;

    private boolean running, stopRequested;
    private Bitmap last;
    private int[][] lastRows;
    private int top, bottom, totalHeight;

    @Override
    protected void onServiceConnected() {
        windows = getSystemService(WindowManager.class);
        float dp = getResources().getDisplayMetrics().density;

        button = new TextView(this);
        button.setText("LONG");
        button.setTextColor(Color.WHITE);
        button.setBackgroundColor(0xDD1565C0);
        button.setGravity(Gravity.CENTER);

        params = new WindowManager.LayoutParams(
                (int) (60 * dp), (int) (44 * dp),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.END;
        params.y = (int) (90 * dp);

        // Tap to start or stop; drag up and down to move it out of the way.
        button.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            private int startY;
            private boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    downY = e.getRawY();
                    startY = params.y;
                    dragged = false;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    float moved = e.getRawY() - downY;
                    if (Math.abs(moved) > 12 * dp) dragged = true;
                    if (dragged) {
                        params.y = startY + (int) moved;
                        windows.updateViewLayout(button, params);
                    }
                } else if (e.getAction() == MotionEvent.ACTION_UP && !dragged) {
                    if (running) stopRequested = true;
                    else start();
                }
                return true;
            }
        });
        windows.addView(button, params);
    }

    private void start() {
        running = true;
        stopRequested = false;
        parts.clear();
        last = null;
        lastRows = null;
        top = bottom = totalHeight = 0;
        button.setText("STOP");
        capture();
    }

    /** Hides the button, takes one screenshot, shows the button again. */
    private void capture() {
        button.setVisibility(View.INVISIBLE);
        handler.postDelayed(() -> takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(),
                new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(ScreenshotResult result) {
                        HardwareBuffer buffer = result.getHardwareBuffer();
                        if (!running) {
                            buffer.close();
                            return;
                        }
                        button.setVisibility(View.VISIBLE);
                        Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                        Bitmap frame = hardware == null ? null
                                : hardware.copy(Bitmap.Config.ARGB_8888, false);
                        if (hardware != null) hardware.recycle();
                        buffer.close();
                        if (frame == null) finish("Could not read the screen");
                        else handle(frame);
                    }

                    @Override
                    public void onFailure(int code) {
                        if (!running) return;
                        button.setVisibility(View.VISIBLE);
                        finish("Screenshot failed (code " + code + "). Some apps block it.");
                    }
                }), 150);
    }

    private void handle(Bitmap frame) {
        int[][] rows = describe(frame);
        int h = frame.getHeight();

        if (last == null) {
            last = frame;
            lastRows = rows;
        } else if (frame.getWidth() != last.getWidth() || h != last.getHeight()) {
            finish("Screen rotated, stopped");
            return;
        } else {
            boolean first = parts.isEmpty();
            int newTop = first ? Stitcher.header(lastRows, rows, statusBarHeight()) : top;
            int newBottom = first ? h - Stitcher.footer(lastRows, rows) : bottom;
            int d = Stitcher.offset(lastRows, rows, newTop, newBottom);
            if (d == 0) {
                finish("Reached the end");
                return;
            }
            if (d == Stitcher.NO_MATCH) {
                finish("Could not match the next part, stopped");
                return;
            }
            if (first) {
                top = newTop;
                bottom = newBottom;
                add(Bitmap.createBitmap(last, 0, 0, last.getWidth(), bottom));
            }
            add(Bitmap.createBitmap(frame, 0, bottom - d, frame.getWidth(), d));
            last = frame;
            lastRows = rows;
        }

        if (stopRequested || totalHeight >= MAX_HEIGHT) finish("Done");
        else scroll();
    }

    private void add(Bitmap part) {
        parts.add(part);
        totalHeight += part.getHeight();
    }

    /** Swipes up slowly, then holds still so the page does not fling. */
    private void scroll() {
        Rect screen = windows.getMaximumWindowMetrics().getBounds();
        float x = screen.width() / 2f;
        float from = screen.height() * 0.70f;
        float to = screen.height() * 0.35f;

        Path move = new Path();
        move.moveTo(x, from);
        move.lineTo(x, to);
        GestureDescription.StrokeDescription swipe =
                new GestureDescription.StrokeDescription(move, 0, 500, true);

        send(swipe, () -> {
            Path hold = new Path();
            hold.moveTo(x, to);
            hold.lineTo(x, to - 1);
            send(swipe.continueStroke(hold, 0, 250, false),
                    () -> handler.postDelayed(() -> {
                        if (!running) return;
                        if (stopRequested) finish("Done");
                        else capture();
                    }, 600));
        });
    }

    private void send(GestureDescription.StrokeDescription stroke, Runnable next) {
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        boolean sent = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription g) {
                if (running) next.run();
            }

            @Override
            public void onCancelled(GestureDescription g) {
                if (running) finish("Stopped by touch");
            }
        }, null);
        if (!sent) finish("Could not scroll");
    }

    private void finish(String message) {
        running = false;
        button.setText("LONG");
        button.setVisibility(View.VISIBLE);

        // The footer of the final frame closes the picture.
        if (!parts.isEmpty() && last.getHeight() > bottom) {
            add(Bitmap.createBitmap(last, 0, bottom, last.getWidth(), last.getHeight() - bottom));
        } else if (parts.isEmpty() && last != null) {
            add(last); // page did not scroll: keep a normal screenshot
        }
        if (parts.isEmpty()) {
            toast(message);
            return;
        }

        try {
            Bitmap result = Bitmap.createBitmap(
                    parts.get(0).getWidth(), totalHeight, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            int y = 0;
            for (Bitmap part : parts) {
                canvas.drawBitmap(part, 0, y, null);
                y += part.getHeight();
            }
            Uri uri = save(result);
            toast(message + ". Saved to Pictures/LongShot");
            open(uri);
        } catch (IOException | OutOfMemoryError e) {
            toast("Could not save: " + e.getMessage());
        } finally {
            parts.clear();
            last = null;
            lastRows = null;
        }
    }

    private Uri save(Bitmap image) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME,
                "LongShot_" + System.currentTimeMillis() + ".png");
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/LongShot");
        Uri uri = getContentResolver().insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("no gallery access");
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null || !image.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IOException("write failed");
            }
        }
        return uri;
    }

    private void open(Uri uri) {
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "image/png")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (RuntimeException ignored) {
            // No gallery app can open it; the file is already saved.
        }
    }

    private static int[][] describe(Bitmap frame) {
        int w = frame.getWidth(), h = frame.getHeight();
        int usable = w * 94 / 100; // skip the scrollbar on the right
        int[] line = new int[w];
        int[][] rows = new int[h][SAMPLES];
        for (int y = 0; y < h; y++) {
            frame.getPixels(line, 0, w, 0, y, w, 1);
            for (int s = 0; s < SAMPLES; s++) {
                int from = s * usable / SAMPLES, to = (s + 1) * usable / SAMPLES;
                int sum = 0;
                for (int x = from; x < to; x++) {
                    int c = line[x];
                    sum += (Color.red(c) + Color.green(c) + Color.blue(c)) / 3;
                }
                rows[y][s] = sum / Math.max(1, to - from);
            }
        }
        return rows;
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        if (button != null && button.isAttachedToWindow()) windows.removeView(button);
        super.onDestroy();
    }
}
