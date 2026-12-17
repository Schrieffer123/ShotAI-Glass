package com.local.shotai.glass;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Native configuration, shared by the Activity (WebView settings UI),
 * the overlay service and the vision client.
 *
 * Deliberately a different file from the WebView's "shotai_glass" UI prefs:
 * those hold demo/visual state, these hold the real connection + geometry.
 */
public final class Prefs {

    private static final String FILE = "shotai";

    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    public static final String DEFAULT_MODEL = "deepseek-flash";
    public static final String DEFAULT_PROMPT =
            "这是一道或多道题目的截图（可能是切成几段的长截图）。\n"
                    + "只输出答案本身，绝对不要写推理过程、不要复述题目、不要解释为什么：\n"
                    + "1. 单项选择题：一行，格式「题号. 字母」，例如 3. A\n"
                    + "2. 多项选择题：一行，格式「题号. 字母、字母」，例如 5. A、C、D\n"
                    + "3. 判断题：一行，格式「题号. 对/错」\n"
                    + "4. 填空题：一行，格式「题号. 答案」，多个空用「；」隔开\n"
                    + "看不清或无法确定时输出「题号. 不确定」，不要猜。";

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    private String str(String key, String def) {
        String v = sp.getString(key, def);
        return v == null ? def : v;
    }

    public String baseUrl() {
        String v = str("base_url", DEFAULT_BASE_URL).trim();
        return v.isEmpty() ? DEFAULT_BASE_URL : v;
    }

    public String apiKey() {
        return KeyVault.open(str("sealed_key", ""));
    }

    public String model() {
        String v = str("model", DEFAULT_MODEL).trim();
        if (v.isEmpty()) {
            return DEFAULT_MODEL;
        }
        // V4 Flash / V4 Flash Vision Exp 已下线（暂时路由到 V4.1 Flash），
        // 旧配置自动迁到现行模型名
        if ("deepseek-v4-flash".equals(v) || "deepseek-v4-flash-vision-exp".equals(v)) {
            sp.edit().putString("model", DEFAULT_MODEL).apply();
            return DEFAULT_MODEL;
        }
        return v;
    }

    public String prompt() {
        String v = str("prompt", DEFAULT_PROMPT);
        return v.trim().isEmpty() ? DEFAULT_PROMPT : v;
    }

    public void setBaseUrl(String v) {
        sp.edit().putString("base_url", v == null ? "" : v.trim()).apply();
    }

    public void setApiKey(String v) {
        sp.edit().remove("api_key").putString("sealed_key", KeyVault.seal(v == null ? "" : v.trim())).apply();
    }

    public void setModel(String v) {
        sp.edit().putString("model", v == null ? "" : v.trim()).apply();
    }

    /** 听力题：先转写再答题（two）或单次调用音频模型（one）。 */
    public String listenMode() {
        return "one".equals(sp.getString("listen_mode", "two")) ? "one" : "two";
    }

    public void setListenMode(String v) {
        sp.edit().putString("listen_mode", v).apply();
    }

    public void setPrompt(String v) {
        sp.edit().putString("prompt", v == null ? "" : v).apply();
    }

    // ---- ball geometry (native overlay) ----

    /** 尺寸已固定：设置页不再提供大小切换，历史存过 44/60 的值也不再生效。 */
    public int ballSizeDp() {
        return 52;
    }

    public void setBallSizeDp(int dp) {
        sp.edit().putInt("ball_size", dp).apply();
    }

    public int ballAlpha() {
        int v = sp.getInt("ball_alpha", 85);
        return Math.max(40, Math.min(100, v));
    }

    public void setBallAlpha(int v) {
        sp.edit().putInt("ball_alpha", Math.max(40, Math.min(100, v))).apply();
    }

    public boolean ballEdge() {
        return sp.getBoolean("ball_edge", false);
    }

    public void setBallEdge(boolean on) {
        sp.edit().putBoolean("ball_edge", on).apply();
    }

    public int ballX() {
        return sp.getInt("ball_x", -1);
    }

    public int ballY() {
        return sp.getInt("ball_y", -1);
    }

    public void setBallPos(int x, int y) {
        sp.edit().putInt("ball_x", x).putInt("ball_y", y).apply();
    }

    public boolean running() {
        return sp.getBoolean("running", false);
    }

    public void setRunning(boolean on) {
        sp.edit().putBoolean("running", on).apply();
    }
}
