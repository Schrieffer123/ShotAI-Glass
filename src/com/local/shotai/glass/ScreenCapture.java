package com.local.shotai.glass;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import java.nio.ByteBuffer;

/**
 * Screen capture through MediaProjection.
 *
 * Mirrors the v3.1 app's ScreenCapture: a VirtualDisplay mirrors the full
 * display into an ImageReader; grab() returns the newest RGBA frame.
 * isBlack() detects the "system refused to hand over pixels" case
 * (Android 14 single-app capture, secure windows).
 */
public final class ScreenCapture {

    private static final String TAG = "ShotAI.Cap";

    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private HandlerThread thread;
    private Handler handler;

    private int width;
    private int height;
    private int dpi;

    private Image latest;
    private long sequence;
    private volatile boolean released;

    public boolean init(Context ctx, MediaProjection mp) {
        release();
        projection = mp;
        released = false;
        try {
            DisplayMetrics dm = new DisplayMetrics();
            dm.densityDpi = ctx.getResources().getDisplayMetrics().densityDpi;
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (Build.VERSION.SDK_INT >= 30) {
                Rect b = wm.getMaximumWindowMetrics().getBounds();
                dm.widthPixels = b.width();
                dm.heightPixels = b.height();
            } else {
                wm.getDefaultDisplay().getRealMetrics(dm);
            }
            width = dm.widthPixels;
            height = dm.heightPixels;
            dpi = dm.densityDpi;

            thread = new HandlerThread("shotai-cap");
            thread.start();
            handler = new Handler(thread.getLooper());

            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
            reader.setOnImageAvailableListener(r -> {
                synchronized (ScreenCapture.this) {
                    if (released || r != reader) return;
                    try {
                        Image image = r.acquireLatestImage();
                        if (image == null) return;
                        if (latest != null) latest.close();
                        latest = image;
                        sequence++;
                        ScreenCapture.this.notifyAll();
                    } catch (IllegalStateException e) {
                        Log.w(TAG, "frame", e);
                    }
                }
            }, handler);

            vd = projection.createVirtualDisplay("shotai", width, height, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, handler);
            Log.i(TAG, "capture ready " + width + "x" + height + " @" + dpi);
            return vd != null;
        } catch (Throwable t) {
            Log.e(TAG, "init failed", t);
            release();
            return false;
        }
    }

    public synchronized boolean isReady() {
        return !released && vd != null && latest != null;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public synchronized long mark() { return sequence; }

    // Keep one acquired buffer. Copy only on demand, while release cannot close it.
    public synchronized Bitmap grab(long after, long waitMs) {
        long end = SystemClock.elapsedRealtime() + waitMs;
        while (!released && (latest == null || sequence <= after)) {
            long remaining = end - SystemClock.elapsedRealtime();
            if (remaining <= 0) return null;
            try {
                wait(remaining);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return released ? null : toBitmap(latest);
    }

    private Bitmap toBitmap(Image img) {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int w = img.getWidth();
        int h = img.getHeight();
        int rowStride = plane.getRowStride();
        int pixStride = plane.getPixelStride();
        buf.rewind();
        if (pixStride == 4 && rowStride == w * 4) {
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            b.copyPixelsFromBuffer(buf);
            return b;
        }
        if (pixStride != 4) {
            return null;
        }
        int pad = (rowStride - w * 4) / 4;
        Bitmap padded = Bitmap.createBitmap(w + pad, h, Bitmap.Config.ARGB_8888);
        padded.copyPixelsFromBuffer(buf);
        Bitmap out = Bitmap.createBitmap(padded, 0, 0, w, h);
        if (out != padded) {
            padded.recycle();
        }
        return out;
    }

    /** True when every sampled pixel is near-black — the frame carries no pixels. */
    public static boolean isBlack(Bitmap b) {
        if (b == null) {
            return true;
        }
        try {
            int bright = 0;
            int samples = 0;
            for (int gy = 1; gy <= 5; gy++) {
                for (int gx = 1; gx <= 5; gx++) {
                    int x = Math.min(b.getWidth() - 1, b.getWidth() * gx / 6);
                    int y = Math.min(b.getHeight() - 1, b.getHeight() * gy / 6);
                    int c = b.getPixel(x, y);
                    int lum = ((c >> 16) & 0xFF) + ((c >> 8) & 0xFF) + (c & 0xFF);
                    if (lum > 24) {
                        bright++;
                    }
                    samples++;
                }
            }
            return bright <= 1 && samples > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    public synchronized void release() {
        released = true;
        notifyAll();
        if (latest != null) latest.close();
        latest = null;
        if (vd != null) {
            try {
                vd.release();
            } catch (Throwable ignored) {
            }
            vd = null;
        }
        if (reader != null) {
            try {
                reader.close();
            } catch (Throwable ignored) {
            }
            reader = null;
        }
        if (thread != null) {
            try {
                thread.quitSafely();
            } catch (Throwable ignored) {
            }
            thread = null;
            handler = null;
        }
        projection = null;
    }
}
