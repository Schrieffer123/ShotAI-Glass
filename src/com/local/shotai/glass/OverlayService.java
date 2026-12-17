package com.local.shotai.glass;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import java.util.Locale;

/**
 * The real floating ball. A foreground service owning WindowManager overlays,
 * so the ball survives leaving the Activity — exactly like v3.1's OverlayService.
 *
 * Service types: mediaProjection (capture) + specialUse (the persistent ball).
 */
public class OverlayService extends Service {

    private static final String TAG = "ShotAI.Svc";

    public static final String ACTION_START = "com.local.shotai.glass.action.START";
    public static final String ACTION_SHOOT = "com.local.shotai.glass.action.SHOOT";
    public static final String ACTION_LONG = "com.local.shotai.glass.action.LONG";
    public static final String ACTION_STOP = "com.local.shotai.glass.action.STOP";
    public static final String ACTION_REFRESH = "com.local.shotai.glass.action.REFRESH";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";

    private static final String CHANNEL = "shotai_ball";
    private static final int NOTIF_ID = 41;
    private static final int PI_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;

    public static volatile boolean RUNNING = false;
    /** True while MediaProjection frames are flowing (the page shows this as 录屏授权). */
    public static volatile boolean CAPTURING = false;

    private Handler ui;
    private WindowManager wm;
    private Prefs prefs;
    private float d;

    private BallView ball;
    private WindowManager.LayoutParams ballLp;
    private MenuPanel menu;
    private WindowManager.LayoutParams menuLp;
    private AnswerPanel answer;
    private WindowManager.LayoutParams answerLp;

    private MediaProjection projection;
    private ScreenCapture capture;
    private ShotWatcher watcher;

    private String lastAnswer = "";
    private boolean busy;
    private boolean destroyed;
    private android.app.AlertDialog preview;

    private final Runnable savePos = () -> {
        if (ballLp != null) {
            prefs.setBallPos(ballLp.x, ballLp.y);
        }
    };

    public static boolean isRunning() {
        return RUNNING;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ui = new Handler(Looper.getMainLooper());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        prefs = new Prefs(this);
        d = getResources().getDisplayMetrics().density;

        createChannel();
        startForegroundCompat(false);

        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "no overlay permission");
            toast("没有悬浮窗权限，无法显示悬浮球");
            stopSelf();
            return;
        }
        addBall();
        RUNNING = true;
        prefs.setRunning(true);
        updateNotification();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        Log.i(TAG, "action " + action);

        if (ACTION_START.equals(action)) {
            Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            int code = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            if (data != null) {
                startProjection(code, data);
            }
            if (ball == null && Settings.canDrawOverlays(this)) {
                addBall();
                RUNNING = true;
                prefs.setRunning(true);
            }
        } else if (ACTION_SHOOT.equals(action)) {
            shootNow();
        } else if (ACTION_LONG.equals(action)) {
            waitSystemShot();
        } else if (ACTION_STOP.equals(action)) {
            stopSelf();
        } else if (ACTION_REFRESH.equals(action)) {
            applyBallPrefs();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiping the task away must not kill the ball; the FGS keeps running.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (preview != null) preview.dismiss();
        RUNNING = false;
        CAPTURING = false;
        prefs.setRunning(false);
        if (watcher != null) {
            watcher.stop();
            watcher = null;
        }
        if (capture != null) {
            capture.release();
            capture = null;
        }
        if (projection != null) {
            try {
                projection.stop();
            } catch (Throwable ignored) {
            }
            projection = null;
        }
        hideMenu();
        if (answer != null) {
            remove(answer, answerLp);
            answer = null;
        }
        if (ball != null) {
            if (ballLp != null) {
                prefs.setBallPos(ballLp.x, ballLp.y);
            }
            remove(ball, ballLp);
            ball = null;
        }
        super.onDestroy();
    }

    // ---------------- foreground ----------------

    private void startForegroundCompat(boolean withProjection) {
        Notification n = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int type;
                if (Build.VERSION.SDK_INT >= 34) {
                    type = withProjection
                            ? (ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                            | ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                            : ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
                } else {
                    type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
                }
                startForeground(NOTIF_ID, n, type);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable t) {
            Log.e(TAG, "startForeground", t);
            try {
                startForeground(NOTIF_ID, n);
            } catch (Throwable ignored) {
            }
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(CHANNEL, "悬浮球", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
    }

    private PendingIntent serviceIntent(String action, int req) {
        Intent i = new Intent(this, OverlayService.class).setAction(action);
        return PendingIntent.getService(this, req, i, PI_FLAGS);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 10, open, PI_FLAGS);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat_shot)
                .setContentTitle("截图答题 · 悬浮球运行中")
                .setContentText(capture == null ? "等待屏幕共享授权" : "点悬浮球截图，答案自动弹出")
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(content);

        Icon icon = Icon.createWithResource(this, R.drawable.ic_stat_shot);
        b.addAction(new Notification.Action.Builder(icon, "截屏", serviceIntent(ACTION_SHOOT, 11)).build());
        b.addAction(new Notification.Action.Builder(icon, "长截屏", serviceIntent(ACTION_LONG, 12)).build());
        b.addAction(new Notification.Action.Builder(icon, "停止", serviceIntent(ACTION_STOP, 13)).build());
        return b.build();
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification());
            }
        } catch (Throwable t) {
            Log.w(TAG, "notify", t);
        }
    }

    // ---------------- projection ----------------

    private void startProjection(int resultCode, Intent data) {
        try {
            startForegroundCompat(true);
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) {
                toast("系统不支持屏幕共享");
                return;
            }
            MediaProjection mp = mpm.getMediaProjection(resultCode, data);
            if (mp == null) {
                toast("系统没有给出屏幕共享");
                return;
            }
            if (projection != null) {
                try {
                    projection.stop();
                } catch (Throwable ignored) {
                }
            }
            projection = mp;
            final MediaProjection self = mp;
            mp.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    ui.post(() -> {
                        if (projection != self) {
                            return;
                        }
                        if (capture != null) {
                            capture.release();
                            capture = null;
                        }
                        CAPTURING = false;
                        toast("屏幕共享已停止：应用内点「开启悬浮球」重新授权");
                        updateNotification();
                    });
                }
            }, ui);

            capture = new ScreenCapture();
            if (!capture.init(this, mp)) {
                capture = null;
                CAPTURING = false;
                toast("抓屏初始化失败");
            } else {
                CAPTURING = true;
                toast("悬浮球已就绪，点它截图");
            }
            updateNotification();
        } catch (Throwable t) {
            Log.e(TAG, "startProjection", t);
            toast("开启屏幕共享失败：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
        }
    }

    // ---------------- ball ----------------

    private void addBall() {
        if (ball != null) {
            return;
        }
        int sizeDp = prefs.ballSizeDp();
        ball = new BallView(this, sizeDp);
        ball.setListener(new BallView.Listener() {
            @Override
            public void onTap() {
                toggleMenu();
            }

            @Override
            public void onMove(int x, int y) {
                moveBall(x, y);
            }

            @Override
            public void onRelease() {
                releaseBall();
            }
        });

        ballLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        ballLp.gravity = Gravity.TOP | Gravity.START;

        int sizePx = Math.round(sizeDp * d);
        int[] pos = clampBall(prefs.ballX(), prefs.ballY(), sizePx);
        ballLp.x = pos[0];
        ballLp.y = pos[1];

        try {
            wm.addView(ball, ballLp);
            ball.setWindowPos(ballLp.x, ballLp.y);
            ball.setAlpha(prefs.ballAlpha() / 100f);
        } catch (Throwable t) {
            Log.e(TAG, "addBall", t);
            toast("加悬浮球失败：" + t.getMessage());
            ball = null;
        }
    }

    private int[] clampBall(int x, int y, int sizePx) {
        int sw = screenW();
        int sh = screenH();
        if (x < 0 || y < 0) {
            return new int[]{sw - sizePx - Math.round(10 * d), Math.round(sh * 0.42f)};
        }
        int minX = Math.round(6 * d);
        int maxX = Math.max(minX, sw - sizePx - Math.round(6 * d));
        int minY = Math.round(30 * d);
        int maxY = Math.max(minY, sh - sizePx - Math.round(40 * d));
        return new int[]{Math.max(minX, Math.min(x, maxX)), Math.max(minY, Math.min(y, maxY))};
    }

    private void moveBall(int x, int y) {
        if (ball == null || ballLp == null) {
            return;
        }
        int sizePx = ball.getWidth() > 0 ? ball.getWidth() : Math.round(prefs.ballSizeDp() * d);
        int[] p = clampBall(x, y, sizePx);
        ballLp.x = p[0];
        ballLp.y = p[1];
        try {
            wm.updateViewLayout(ball, ballLp);
        } catch (Throwable ignored) {
        }
        ball.setWindowPos(ballLp.x, ballLp.y);
        ui.removeCallbacks(savePos);
        ui.postDelayed(savePos, 500L);
    }

    /** 松手：可选贴边停靠，然后落盘。 */
    private void releaseBall() {
        if (ball == null || ballLp == null) {
            return;
        }
        int sizePx = ball.getWidth() > 0 ? ball.getWidth() : Math.round(prefs.ballSizeDp() * d);
        if (prefs.ballEdge()) {
            int edge = Math.round(8 * d);
            ballLp.x = (ballLp.x + sizePx / 2) < screenW() / 2 ? edge : screenW() - sizePx - edge;
            try {
                wm.updateViewLayout(ball, ballLp);
            } catch (Throwable ignored) {
            }
            ball.setWindowPos(ballLp.x, ballLp.y);
        }
        prefs.setBallPos(ballLp.x, ballLp.y);
    }

    /** 设置页改了尺寸/透明度/贴边后立刻生效。 */
    private void applyBallPrefs() {
        if (ball == null || ballLp == null) {
            return;
        }
        ball.setAlpha(prefs.ballAlpha() / 100f);
        int want = Math.round(prefs.ballSizeDp() * d);
        if (ball.getWidth() == want || want <= 0) {
            return;
        }
        int cx = ballLp.x + ball.getWidth() / 2;
        int cy = ballLp.y + ball.getHeight() / 2;
        remove(ball, ballLp);
        ball = null;
        addBall();
        if (ball == null) {
            return;
        }
        int[] p = clampBall(cx - want / 2, cy - want / 2, want);
        ballLp.x = p[0];
        ballLp.y = p[1];
        try {
            wm.updateViewLayout(ball, ballLp);
        } catch (Throwable ignored) {
        }
        ball.setWindowPos(ballLp.x, ballLp.y);
        prefs.setBallPos(ballLp.x, ballLp.y);
    }

    // ---------------- menu ----------------

    private void toggleMenu() {
        if (menu != null) {
            hideMenu();
        } else {
            showMenu();
        }
    }

    private void showMenu() {
        if (ball == null) {
            return;
        }
        menu = new MenuPanel(this, id -> {
            hideMenu();
            onMenuAction(id);
        });
        menuLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        menuLp.gravity = Gravity.TOP | Gravity.START;
        menuLp.x = Math.max(0, ballLp.x);
        menuLp.y = Math.max(0, ballLp.y - Math.round(320 * d));
        try {
            wm.addView(menu, menuLp);
        } catch (Throwable t) {
            Log.e(TAG, "showMenu", t);
            menu = null;
            return;
        }
        menu.post(this::placeMenu);
    }

    private void placeMenu() {
        if (menu == null || menuLp == null) {
            return;
        }
        int mw = menu.getWidth();
        int mh = menu.getHeight();
        int bw = ball.getWidth() > 0 ? ball.getWidth() : Math.round(prefs.ballSizeDp() * d);
        int bh = ball.getHeight() > 0 ? ball.getHeight() : bw;

        int x = ballLp.x + bw / 2 - mw / 2;
        int y = ballLp.y - mh - Math.round(10 * d);
        if (y < Math.round(28 * d)) {
            y = ballLp.y + bh + Math.round(10 * d);
        }
        x = Math.max(Math.round(8 * d), Math.min(x, screenW() - mw - Math.round(8 * d)));
        y = Math.max(Math.round(28 * d), Math.min(y, screenH() - mh - Math.round(20 * d)));
        menuLp.x = x;
        menuLp.y = y;
        try {
            wm.updateViewLayout(menu, menuLp);
        } catch (Throwable ignored) {
        }
    }

    private void hideMenu() {
        if (menu == null) {
            return;
        }
        remove(menu, menuLp);
        menu = null;
    }

    private void onMenuAction(String id) {
        switch (id) {
            case "shot":
                shootNow();
                break;
            case "long":
                waitSystemShot();
                break;
            case "last":
                if (lastAnswer.isEmpty()) {
                    toast("还没有答案");
                } else {
                    showAnswerPanel("上次答案", lastAnswer);
                }
                break;
            case "settings":
                openApp("settings");
                break;
            case "stop":
                stopSelf();
                break;
            default:
                break;
        }
    }

    // ---------------- capture ----------------

    private void shootNow() {
        if (busy) {
            toast("还在识别上一张");
            return;
        }
        if (capture == null) {
            toast("还没有屏幕共享：应用里点「开启悬浮球」");
            openApp();
            return;
        }
        if (watcher != null) {
            watcher.stop();
            watcher = null;
        }
        busy = true;
        ScreenCapture session = capture;
        long before = session.mark();
        hideMenu();
        if (ball != null) {
            ball.setVisibility(View.INVISIBLE);
        }
        if (answer != null) {
            answer.setVisibility(View.INVISIBLE);
        }
        ui.postDelayed(() -> new Thread(() -> {
            Bitmap b = null;
            try {
                b = session.grab(before, 900);
            } catch (Throwable t) {
                Log.w(TAG, "grab", t);
            }
            Bitmap result = b;
            ui.post(() -> finishShot(session, result));
        }, "shotai-grab").start(), 220);
    }

    private void finishShot(ScreenCapture session, Bitmap b) {
            if (ball != null) ball.setVisibility(View.VISIBLE);
            if (answer != null) answer.setVisibility(View.VISIBLE);
            if (destroyed || capture != session) {
                if (b != null) b.recycle();
                busy = false;
                return;
            }
            if (b == null || ScreenCapture.isBlack(b)) {
                if (b != null) {
                    b.recycle();
                }
                busy = false;
                toast("系统没把像素给我们，请按 电源+音量下 截图，我会自动读取");
                waitSystemShot();
                return;
            }
            askAndShow(b);

    }

    private void waitSystemShot() {
        if (busy || destroyed) {
            toast("请先完成当前识别");
            return;
        }
        if (watcher != null) {
            watcher.stop();
            watcher = null;
        }
        if (!ShotWatcher.canRead(this)) {
            toast("需要「读取图片」权限：应用 → 设置 → 权限");
            openApp();
            return;
        }
        toast("现在用系统截屏（长图点缩略图→截长屏），25 秒内自动读取");
        watcher = new ShotWatcher(this, new ShotWatcher.Callback() {
            @Override
            public void onShot(Bitmap bmp) {
                watcher = null;
                confirmImage(bmp);
            }

            @Override
            public void onTimeout() {
                watcher = null;
                toast("没等到新截图");
            }
        });
        watcher.start(25000L);
    }

    private void confirmImage(Bitmap bitmap) {
        busy = true;
        android.widget.ImageView view = new android.widget.ImageView(this);
        view.setAdjustViewBounds(true);
        view.setMaxHeight(screenH() / 2);
        view.setImageBitmap(bitmap);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this,
                android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("发送这张图片给模型？")
                .setView(view)
                .setNegativeButton("取消", null)
                .setPositiveButton("发送", (d, which) -> {
                    view.setImageDrawable(null);
                    if (!destroyed) askAndShow(bitmap);
                    else bitmap.recycle();
                }).create();
        preview = dialog;
        dialog.setOnDismissListener(d -> {
            preview = null;
            if (view.getDrawable() != null) {
                view.setImageDrawable(null);
                bitmap.recycle();
                busy = false;
            }
        });
        dialog.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        try {
            dialog.show();
        } catch (RuntimeException e) {
            preview = null;
            busy = false;
            bitmap.recycle();
            toast("预览失败，未发送图片");
        }
    }

    private void askAndShow(Bitmap bmp) {
        if (!ensureAnswer()) {
            bmp.recycle();
            busy = false;
            return;
        }
        answer.showLoading("正在看题…");
        answer.post(this::positionAnswer);
        long t0 = SystemClock.elapsedRealtime();
        new Thread(() -> {
            VisionClient.Result r = VisionClient.ask(prefs, bmp);
            bmp.recycle();
            long ms = SystemClock.elapsedRealtime() - t0;
            ui.post(() -> {
                busy = false;
                if (destroyed) return;
                if (r.ok) {
                    AnswerCleaner.Outfit o = AnswerCleaner.clean(r.text);
                    lastAnswer = o.shortText;
                    History.add(OverlayService.this, o.shortText, ms, "截屏");
                    if (answer != null) {
                        answer.showText("答案 · " + String.format(Locale.US, "%.1fs", ms / 1000f),
                                o.shortText, o.fullText);
                    }
                } else if (answer != null) {
                    answer.showError(r.error);
                }
                positionAnswer();
            });
        }, "shotai-ask").start();
    }

    // ---------------- answer ----------------

    private void showAnswerPanel(String head, String text) {
        if (!ensureAnswer()) {
            return;
        }
        answer.showText(head, text);
        answer.post(this::positionAnswer);
    }

    private boolean ensureAnswer() {
        if (answer != null) {
            return true;
        }
        answer = new AnswerPanel(this, this::hideAnswer);
        int w = Math.min(Math.round(420 * d), screenW() - Math.round(24 * d));
        answerLp = new WindowManager.LayoutParams(
                w,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        answerLp.gravity = Gravity.TOP | Gravity.START;
        answerLp.x = (screenW() - w) / 2;
        answerLp.y = screenH() - Math.round(320 * d);
        try {
            wm.addView(answer, answerLp);
        } catch (Throwable t) {
            Log.e(TAG, "answer", t);
            answer = null;
            return false;
        }
        // 内容变化会改变高度：每次布局完都重新贴底，否则面板会落到屏幕外
        answer.addOnLayoutChangeListener((v, l, tp, r, b, ol, ot, or, ob) -> {
            if ((b - tp) != (ob - ot) || (r - l) != (or - ol)) {
                positionAnswer();
            }
        });
        answer.post(this::positionAnswer);
        return true;
    }

    private void positionAnswer() {
        if (answer == null || answerLp == null) {
            return;
        }
        int aw = answer.getWidth();
        int ah = answer.getHeight();
        if (aw <= 0 || ah <= 0) {
            return;
        }
        int x = Math.max(Math.round(8 * d), (screenW() - aw) / 2);
        int y = Math.max(Math.round(40 * d), screenH() - ah - Math.round(18 * d) - navBar());
        if (x == answerLp.x && y == answerLp.y) {
            return;
        }
        answerLp.x = x;
        answerLp.y = y;
        try {
            wm.updateViewLayout(answer, answerLp);
        } catch (Throwable ignored) {
        }
        // 球让位：和答案卡重叠时挪到卡片上方
        if (ball != null && ballLp != null) {
            int bw = ball.getWidth();
            int bh = ball.getHeight();
            boolean overlap = ballLp.x < x + aw && ballLp.x + bw > x
                    && ballLp.y < y + ah && ballLp.y + bh > y;
            if (overlap) {
                int ny = Math.max(Math.round(30 * d), y - bh - Math.round(12 * d));
                ballLp.y = ny;
                try {
                    wm.updateViewLayout(ball, ballLp);
                    prefs.setBallPos(ballLp.x, ballLp.y);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private int navBar() {
        int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Math.round(24 * d);
    }

    private void hideAnswer() {
        if (answer == null) {
            return;
        }
        remove(answer, answerLp);
        answer = null;
    }

    // ---------------- helpers ----------------

    private int screenW() {
        return screenBounds().width();
    }

    private int screenH() {
        return screenBounds().height();
    }

    private Rect screenBounds() {
        if (Build.VERSION.SDK_INT >= 30) {
            return wm.getMaximumWindowMetrics().getBounds();
        }
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        return new Rect(0, 0, dm.widthPixels, dm.heightPixels);
    }

    private void remove(View v, WindowManager.LayoutParams lp) {
        try {
            wm.removeView(v);
        } catch (Throwable ignored) {
        }
    }

    private void toast(final String msg) {
        ui.post(() -> {
            try {
                Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        });
    }

    private void openApp() {
        openApp(null);
    }

    private void openApp(String view) {
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (view != null) {
            i.putExtra(MainActivity.EXTRA_VIEW, view);
        }
        try {
            startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "openApp", t);
        }
    }
}
