package com.local.shotai.glass;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.provider.Settings;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * Shell around the Liquid Glass settings UI.
 *
 * The UI is a WebView (assets/www); everything that touches the system lives
 * out here: overlay + notification permission state, the MediaProjection
 * consent flow, and the bridge that starts/stops {@link OverlayService}.
 */
public class MainActivity extends Activity {

    private static final String START_URL = "file:///android_asset/www/index.html";
    private static final String PREFS = "shotai_glass";

    private static final int REQ_PROJ = 1001;
    private static final int REQ_NOTIF = 1002;
    private static final int REQ_IMG = 1003;

    private WebView web;
    private FrameLayout root;
    private boolean pageReady;
    static final String EXTRA_VIEW = "view";
    private String pendingView = null;
    private float density = 1f;
    private int insetTopCss = 0;
    private int insetBottomCss = 0;
    private int insetLeftCss = 0;
    private int insetRightCss = 0;
    private boolean kbOpen = false;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        if (getIntent() != null) {
            pendingView = getIntent().getStringExtra(EXTRA_VIEW);
        }

        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(0xFF04060F));
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF04060F);

        web = new WebView(this);
        web.setBackgroundColor(0xFF04060F);
        web.setAlpha(0f);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        // 应用内禁止双指捏合/双击缩放：这个页面是固定视口的应用界面
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);
        if (Build.VERSION.SDK_INT >= 33) {
            s.setAlgorithmicDarkeningAllowed(false);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            s.setSafeBrowsingEnabled(false);
        }

        // 页面自己是滚动容器，WebView 再画一条系统滚动条就会贴在屏幕左缘
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

        web.addJavascriptInterface(new Bridge(), "ShotAI");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                // 页面里的报错要能在 logcat 里看到，否则只能靠猜
                android.util.Log.i("ShotAIWeb", m.messageLevel() + " " + m.message()
                        + " @" + m.sourceId() + ":" + m.lineNumber());
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !START_URL.equals(request.getUrl().toString());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript("typeof window.__nativeState + ' ' + document.title",
                        result -> android.util.Log.i("ShotAIWeb", "UI ready: " + result));
                revealWeb(view);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                // 本地页面理论上不会失败；真失败了也别把用户晾在黑屏上
                if (request.isForMainFrame()) {
                    android.util.Log.e("ShotAIWeb", "Local asset failed " + error.getDescription());
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // 渲染进程被系统杀掉：重建 Activity，换一个干净的 WebView
                view.post(() -> recreate());
                return true;
            }
        });
        // 兜底：1.6s 内没等到 onPageFinished 也把界面亮出来
        root.postDelayed(this::revealWeb, 1600);

        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top;
                int bottom;
                int left;
                int right;
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    // 不要再把键盘高度算进 --safe-bottom：标签栏会因此被顶到屏幕中间，
                    // 悬浮在表单上。输入时让页面自己滚动即可。
                    kbOpen = insets.getInsets(WindowInsets.Type.ime()).bottom > 0;
                    top = bars.top;
                    bottom = bars.bottom;
                    left = bars.left;
                    right = bars.right;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                    left = insets.getSystemWindowInsetLeft();
                    right = insets.getSystemWindowInsetRight();
                }
                insetTopCss = Math.round(top / density);
                insetBottomCss = Math.round(bottom / density);
                insetLeftCss = Math.round(left / density);
                insetRightCss = Math.round(right / density);
                applyInsetsToWeb();
                return insets;
            }
        });

        final View decor = window.getDecorView();
        decor.post(new Runnable() {
            @Override
            public void run() {
                applySystemBars(decor);
            }
        });

        // API 33+ 走预测式返回；更低版本走 onBackPressed。
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, new BackCallback(this));
        }

        web.loadUrl(START_URL);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            pendingView = intent.getStringExtra(EXTRA_VIEW);
            applyPendingView();
        }
    }

    /** 悬浮球的「设置」要直接落在设置页，而不是每次回到控制台。 */
    private void applyPendingView() {
        if (pendingView == null || web == null || !pageReady) {
            return;
        }
        String v = pendingView;
        pendingView = null;
        if (!v.matches("[a-z]{3,12}")) {
            return;
        }
        web.evaluateJavascript("window.__openView && window.__openView('" + v + "')", null);
    }

    private void revealWeb() {
        revealWeb(web);
    }

    private void revealWeb(WebView view) {
        if (view == null) {
            return;
        }
        view.setAlpha(1f);
        applyInsetsToWeb();
        if (!pageReady) {
            pageReady = true;
            pushState();
            applyPendingView();
        }
    }

    private void applySystemBars(View decor) {
        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = decor.getWindowInsetsController();
            if (c != null) {
                // 0 = 深色背景 + 浅色图标
                c.setSystemBarsAppearance(0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                c.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    private void applyInsetsToWeb() {
        if (web == null) {
            return;
        }
        String js = "if(document.documentElement){document.documentElement.style.setProperty('--safe-top','" + insetTopCss + "px');"
                + "document.documentElement.style.setProperty('--safe-bottom','" + insetBottomCss + "px');"
                + "document.documentElement.style.setProperty('--safe-left','" + insetLeftCss + "px');"
                + "document.documentElement.style.setProperty('--safe-right','" + insetRightCss + "px');"
                + "document.documentElement.classList.toggle('kb-open', " + kbOpen + ");}";
        web.evaluateJavascript(js, null);
    }

    void handleBack() {
        if (web == null) {
            finish();
            return;
        }
        web.evaluateJavascript("(window.__handleBack ? window.__handleBack() : 'exit')",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (value != null && value.contains("exit")) {
                            finish();
                        }
                    }
                });
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /**
     * JS bridge — window.ShotAI.*
     *
     * Two jobs: (1) persist UI state, (2) tell the page the truth about
     * permissions and the service, and route every request to the real
     * system dialog instead of a toast.
     */
    public class Bridge {
        private final SharedPreferences sp;

        Bridge() {
            sp = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }

        @JavascriptInterface
        public String getPref(String key) {
            String v = sp.getString(key, "");
            return v == null ? "" : v;
        }

        /** 真实答题记录（JSON 数组，新的在前）。 */
        @JavascriptInterface
        public String history() {
            return History.json(MainActivity.this);
        }

        @JavascriptInterface
        public void clearHistory() {
            History.clear(MainActivity.this);
        }

        /** 反馈 Bug：交给系统邮件应用，带上收件人与标题。 */
        @JavascriptInterface
        public void openIssues() {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/Schrieffer123/ShotAI-Glass/issues")));
                } catch (android.content.ActivityNotFoundException ignored) {
                    android.widget.Toast.makeText(MainActivity.this, "请先安装浏览器", 0).show();
                }
            });
        }


        @JavascriptInterface
        public void setPref(String key, String value) {
            sp.edit().putString(key, value == null ? "" : value).apply();
            syncBallPref(key, value);
        }

        /** 设置页的球体参数要真的作用到悬浮窗上，否则又是一堆假控件。 */
        private void syncBallPref(String key, String value) {
            if (key == null || value == null) {
                return;
            }
            Prefs p = new Prefs(MainActivity.this);
            boolean changed = true;
            try {
                if (key.endsWith("ball.size")) {
                    p.setBallSizeDp(Integer.parseInt(value.trim()));
                } else if (key.endsWith("ball.alpha")) {
                    p.setBallAlpha((int) Math.round(Double.parseDouble(value.trim())));
                } else if (key.endsWith("ball.edge")) {
                    p.setBallEdge("true".equals(value.trim()));
                } else {
                    changed = false;
                }
            } catch (Throwable t) {
                changed = false;
            }
            if (changed && OverlayService.isRunning()) {
                startService(new Intent(MainActivity.this, OverlayService.class)
                        .setAction(OverlayService.ACTION_REFRESH));
            }
        }

        @JavascriptInterface
        public void setLightBars(final boolean light) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    applyBarIcons(light);
                }
            });
        }

        /** "1" when running inside the APK — the page uses it to skip demo behaviour. */
        @JavascriptInterface
        public String nativeShell() {
            return "1";
        }

        @JavascriptInterface
        public String permState() {
            return permStateJson();
        }

        @JavascriptInterface
        public void requestOverlay() {
            runOnUiThread(() -> openOverlaySettings());
        }

        @JavascriptInterface
        public void requestNotif() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
                } else {
                    openNotificationSettings();
                }
            });
        }

        @JavascriptInterface
        public void requestImages() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES}, REQ_IMG);
                } else {
                    requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_IMG);
                }
            });
        }

        @JavascriptInterface
        public void requestProjection() {
            runOnUiThread(() -> startProjectionFlow());
        }

        /** One tap = overlay check → MediaProjection consent → foreground service. */
        @JavascriptInterface
        public void startBall() {
            runOnUiThread(() -> {
                if (OverlayService.isRunning() && OverlayService.CAPTURING) {
                    toastNative("悬浮球已经在跑了");
                    pushState();
                    return;
                }
                startProjectionFlow();
            });
        }

        @JavascriptInterface
        public void stopBall() {
            if (!OverlayService.isRunning()) {
                toastNative("悬浮球没在跑");
                return;
            }
            Intent i = new Intent(MainActivity.this, OverlayService.class)
                    .setAction(OverlayService.ACTION_STOP);
            startService(i);
            toastNative("已停止悬浮球");
            if (web != null) {
                web.postDelayed(MainActivity.this::pushState, 300);
            }
        }

        @JavascriptInterface
        public void shoot() {
            if (!OverlayService.isRunning()) {
                toastNative("先开启悬浮球");
                return;
            }
            startService(new Intent(MainActivity.this, OverlayService.class)
                    .setAction(OverlayService.ACTION_SHOOT));
        }

        @JavascriptInterface
        public void longShot() {
            if (!OverlayService.isRunning()) {
                toastNative("先开启悬浮球");
                return;
            }
            startService(new Intent(MainActivity.this, OverlayService.class)
                    .setAction(OverlayService.ACTION_LONG));
        }

        @JavascriptInterface
        public String getConfig() {
            Prefs p = new Prefs(MainActivity.this);
            try {
                return new JSONObject()
                        .put("baseUrl", p.baseUrl())
                        .put("apiKey", p.apiKey())
                        .put("model", p.model())
                        .put("prompt", p.prompt())
                        .toString();
            } catch (Throwable t) {
                return "{}";
            }
        }

        @JavascriptInterface
        public boolean setConfig(String json) {
            try {
                JSONObject o = new JSONObject(json);
                Prefs p = new Prefs(MainActivity.this);
                if (o.has("apiKey")) {
                    p.setApiKey(o.optString("apiKey", ""));
                }
                if (o.has("baseUrl")) {
                    p.setBaseUrl(o.optString("baseUrl", Prefs.DEFAULT_BASE_URL));
                }
                if (o.has("model")) {
                    p.setModel(o.optString("model", Prefs.DEFAULT_MODEL));
                }
                if (o.has("prompt")) {
                    p.setPrompt(o.optString("prompt", Prefs.DEFAULT_PROMPT));
                }
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        /** Blocking ping on a worker thread; result comes back through window.__connResult. */
        @JavascriptInterface
        public void testConnection() {
            final Prefs p = new Prefs(MainActivity.this);
            new Thread(() -> {
                VisionClient.Result r = VisionClient.ping(p);
                final boolean ok = r.ok;
                final String msg = ok ? r.text : r.error;
                runOnUiThread(() -> {
                    if (web != null) {
                        web.evaluateJavascript("window.__connResult&&window.__connResult(" + ok + ","
                                + JSONObject.quote(msg == null ? "" : msg) + ")", null);
                    }
                });
            }, "shotai-ping").start();
        }
    }

    // ---------------- permissions / projection ----------------

    private String permStateJson() {
        boolean overlay = Settings.canDrawOverlays(this);
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        boolean images = ShotWatcher.canRead(this);
        boolean running = OverlayService.isRunning();
        boolean capturing = OverlayService.CAPTURING;
        try {
            return new JSONObject()
                    .put("overlay", overlay)
                    .put("notif", notif)
                    .put("images", images)
                    .put("running", running)
                    .put("projection", capturing)
                    .toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    private void pushState() {
        if (web == null || !pageReady) {
            return;
        }
        web.evaluateJavascript("window.__nativeState&&window.__nativeState(" + permStateJson() + ")", null);
    }

    private void startProjectionFlow() {
        if (!Settings.canDrawOverlays(this)) {
            toastNative("先允许「显示在其他应用上层」");
            openOverlaySettings();
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            toastNative("这台设备不支持屏幕共享");
            return;
        }
        Intent intent;
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14+ 默认会问「共享一个应用 / 整个屏幕」；
            // 这个 config 直接把范围锁到整屏，和 v3.1 的做法一致。
            intent = mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay());
        } else {
            intent = mpm.createScreenCaptureIntent();
        }
        startActivityForResult(intent, REQ_PROJ);
    }

    private void openOverlaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            toastNative("打不开悬浮窗设置：" + t.getMessage());
        }
    }

    private void openNotificationSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void toastNative(final String msg) {
        runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PROJ) {
            if (resultCode == RESULT_OK && data != null) {
                Intent i = new Intent(this, OverlayService.class)
                        .setAction(OverlayService.ACTION_START)
                        .putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                        .putExtra(OverlayService.EXTRA_RESULT_DATA, data);
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(i);
                } else {
                    startService(i);
                }
                toastNative("屏幕共享已授权，悬浮球上线");
            } else {
                toastNative("已取消屏幕共享");
            }
            if (web != null) {
                web.postDelayed(this::pushState, 400);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        pushState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        pushState();
    }

    private void applyBarIcons(boolean light) {
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = decor.getWindowInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(light ? mask : 0, mask);
            }
            return;
        }
        int flags = decor.getSystemUiVisibility();
        if (Build.VERSION.SDK_INT >= 26) {
            flags = light
                    ? (flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
                    : (flags & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
        } else if (Build.VERSION.SDK_INT >= 23) {
            flags = light
                    ? (flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                    : (flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        decor.setSystemUiVisibility(flags);
    }

    static class BackCallback implements android.window.OnBackInvokedCallback {
        private final MainActivity act;

        BackCallback(MainActivity a) {
            act = a;
        }

        @Override
        public void onBackInvoked() {
            act.handleBack();
        }
    }
}

