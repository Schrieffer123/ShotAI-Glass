package com.local.shotai.glass;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

/**
 * Watches MediaStore for the screenshot the system just wrote.
 *
 * This is the v3.1 "long screenshot" path: the system's scrolling-screenshot
 * lands in the gallery, we pick the newest tall image and answer that one.
 * It doubles as the fallback when MediaProjection hands back black frames.
 */
public final class ShotWatcher {

    private static final String TAG = "ShotAI.Watch";

    public interface Callback {
        void onShot(Bitmap bmp);

        void onTimeout();
    }

    private final Context ctx;
    private final Callback cb;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ContentObserver observer;
    private long since;
    private int minHeight;
    private boolean done;
    private boolean loading;

    public ShotWatcher(Context ctx, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
    }

    public static boolean canRead(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33) {
            return ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    public void start(long maxWaitMs) {
        since = System.currentTimeMillis();
        minHeight = Math.max(600, ctx.getResources().getDisplayMetrics().heightPixels / 2);

        if (!canRead(ctx)) {
            // Nothing to observe without read permission; report immediately so the
            // UI can point at the right switch instead of spinning for 25s.
            Log.w(TAG, "no media permission");
            ui.postDelayed(() -> {
                if (!done) {
                    done = true;
                    cb.onTimeout();
                }
            }, 200L);
            return;
        }

        observer = new ContentObserver(ui) {
            @Override
            public void onChange(boolean self) {
                check();
            }

            @Override
            public void onChange(boolean self, Uri uri) {
                check();
            }
        };
        try {
            ctx.getContentResolver().registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer);
        } catch (Throwable t) {
            Log.w(TAG, "observe", t);
        }
        ui.postDelayed(this::poll, 700L);
        ui.postDelayed(this::timeout, maxWaitMs);
    }

    private void poll() {
        if (done) {
            return;
        }
        check();
        if (!done) {
            ui.postDelayed(this::poll, 900L);
        }
    }

    private void timeout() {
        if (done) {
            return;
        }
        done = true;
        stop();
        cb.onTimeout();
    }

    private void check() {
        if (done || loading) return;
        loading = true;
        new Thread(() -> {
            Uri uri = newestQualified();
            Bitmap bmp = uri == null ? null : load(uri);
            ui.post(() -> {
                loading = false;
                if (bmp == null) return;
                if (done) {
                    bmp.recycle();
                    return;
                }
                stop();
                cb.onShot(bmp);
            });
        }, "shotai-gallery").start();
    }

    private Uri newestQualified() {
        ContentResolver cr = ctx.getContentResolver();
        String[] cols = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.HEIGHT};
        String where = MediaStore.Images.Media.DATE_ADDED + ">=?";
        String[] args = {String.valueOf(since / 1000L)};
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, where, args,
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                int h = c.getInt(2);
                if (h >= minHeight) {
                    return MediaStore.Images.Media.EXTERNAL_CONTENT_URI.buildUpon()
                            .appendPath(String.valueOf(id)).build();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "query", t);
        }
        return null;
    }

    private Bitmap load(Uri uri) {
        try {
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            try (java.io.InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, probe);
            }
            int sample = 1;
            while (Math.max(probe.outWidth, probe.outHeight) / sample > 3200) {
                sample *= 2;
            }
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try (java.io.InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                return BitmapFactory.decodeStream(in, null, opt);
            }
        } catch (Throwable t) {
            Log.w(TAG, "decode", t);
            return null;
        }
    }

    public void stop() {
        done = true;
        if (observer != null) {
            try {
                ctx.getContentResolver().unregisterContentObserver(observer);
            } catch (Throwable ignored) {
            }
            observer = null;
        }
        ui.removeCallbacksAndMessages(null);
    }
}
