package com.local.shotai.glass;

import android.graphics.Bitmap;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Minimal OpenAI-compatible vision client — the same shape as v3.1's VisionClient.
 *
 * Image size is negotiated, not fixed: some mobile paths (Tencent EdgeOne in
 * front of api.deepseek.com, observed on cellular) answer "550 Response Reset
 * by EdgeOne" once the JSON body passes ~30 KB, so we walk a ladder from a
 * sharp 1400 px image down to a compact one until the request gets through.
 */
public final class VisionClient {

    private static final String TAG = "ShotAI.AI";

    /** 从清晰到大压缩，逐档下探 */
    private static final int[][] STEPS = {
            {1400, 80},
            {1100, 65},
            {900, 55},
            {760, 50},
            {640, 45},
            {560, 40},
    };
    /** 超过这个体积先跳过，CDN 会直接重置 */
    private static final int SOFT_BODY_LIMIT = 28 * 1024;

    /** 每次都追加的硬约束：即便用户改了提示词，也不许模型展开讲。 */
    private static final String STRICT_SUFFIX =
            "\n\n只输出答案本身：每题一行，格式「题号. 答案」，"
                    + "不要解释、不要复述题目、不要分点分析；拿不准就写「题号. 不确定」。";

    private static final int CONNECT_MS = 20000;
    private static final int READ_MS = 120000;

    public static final class Result {
        public final boolean ok;
        public final String text;
        public final String error;
        /** Only explicit size or gateway rejection permits a smaller retry. */
        public final boolean network;

        private Result(boolean ok, String text, String error, boolean network) {
            this.ok = ok;
            this.text = text;
            this.error = error;
            this.network = network;
        }

        static Result ok(String t) {
            return new Result(true, t, null, false);
        }

        static Result fail(String e) {
            return new Result(false, null, e, false);
        }

        static Result failNet(String e) {
            return new Result(false, null, e, true);
        }
    }

    private VisionClient() {
    }

    /** POST /chat/completions with one image + the configured prompt. Blocking. */
    public static Result ask(Prefs p, Bitmap bmp) {
        if (bmp == null) {
            return Result.fail("没有拿到截图");
        }
        if (p.apiKey().isEmpty()) {
            return Result.fail("还没填 API Key：设置 → 连接与模型");
        }

        Result last = null;
        boolean degrading = false;
        for (int i = 0; i < STEPS.length; i++) {
            int edge = STEPS[i][0];
            int quality = STEPS[i][1];
            byte[] payload = buildBody(p, bmp, edge, quality);
            if (payload == null) {
                return Result.fail("图片编码失败");
            }
            // 第一次尽量清晰；一旦是网络/CDN 层失败，就只走 28KB 以下的档位
            if (degrading && i < STEPS.length - 1 && payload.length > SOFT_BODY_LIMIT) {
                Log.i(TAG, "skip " + edge + "px: body " + payload.length / 1024 + "KB");
                continue;
            }
            Log.i(TAG, "ask " + edge + "px q" + quality + " body " + payload.length / 1024 + "KB");
            Result r = send(p, payload);
            if (r.ok || !r.network || degrading) {
                return r;
            }
            last = r;
            degrading = true;
        }
        return last == null ? Result.fail("请求失败") : last;
    }

    private static byte[] buildBody(Prefs p, Bitmap bmp, int maxEdge, int quality) {
        try {
            Bitmap small = scale(bmp, maxEdge);
            ByteArrayOutputStream jpg = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, quality, jpg);
            if (small != bmp) {
                small.recycle();
            }
            String b64 = Base64.encodeToString(jpg.toByteArray(), Base64.NO_WRAP);

            JSONObject img = new JSONObject()
                    .put("type", "image_url")
                    .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + b64));
            JSONObject txt = new JSONObject().put("type", "text").put("text", p.prompt() + STRICT_SUFFIX);
            JSONArray content = new JSONArray().put(txt).put(img);
            JSONObject user = new JSONObject().put("role", "user").put("content", content);
            JSONObject body = new JSONObject()
                    .put("model", p.model())
                    .put("messages", new JSONArray().put(user))
                    .put("max_tokens", 600)
                    .put("temperature", 0.1);
            if ("api.deepseek.com".equalsIgnoreCase(android.net.Uri.parse(p.baseUrl()).getHost())) {
                body.put("thinking", new JSONObject().put("type", "disabled"));
            }
            return body.toString().getBytes("UTF-8");
        } catch (Throwable t) {
            Log.e(TAG, "build", t);
            return null;
        }
    }

    private static Result send(Prefs p, byte[] payload) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(endpoint(p.baseUrl())).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_MS);
            conn.setReadTimeout(READ_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + p.apiKey());
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
                os.flush();
            }

            int code = conn.getResponseCode();
            String resp = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) {
                String message = "HTTP " + code + "：" + shorten(resp, 140);
                return code == 413 || code == 550 ? Result.failNet(message) : Result.fail(message);
            }
            String answer = parse(resp);
            if (answer.isEmpty()) {
                return Result.fail("接口没有返回答案：" + shorten(resp, 140));
            }
            return Result.ok(answer);
        } catch (Throwable t) {
            Log.e(TAG, "send", t);
            String m = t.getMessage();
            return Result.fail("网络中断：" + (m == null ? t.getClass().getSimpleName() : m));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** GET {base}/models — cheap reachability + key check. Blocking. */
    public static Result ping(Prefs p) {
        if (p.apiKey().isEmpty()) {
            return Result.fail("还没填 API Key");
        }
        HttpURLConnection conn = null;
        try {
            String base = p.baseUrl();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            if (base.endsWith("/chat/completions")) {
                base = base.substring(0, base.length() - "/chat/completions".length());
            }
            long t0 = System.currentTimeMillis();
            conn = (HttpURLConnection) new URL(base + "/models").openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Authorization", "Bearer " + p.apiKey());
            int code = conn.getResponseCode();
            long ms = System.currentTimeMillis() - t0;
            String resp = readAll(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            if (code >= 200 && code < 300) {
                return Result.ok("模型列表可访问 · " + ms + " ms，尚未验证识图");
            }
            return Result.fail("HTTP " + code + " · " + ms + " ms：" + shorten(resp, 120));
        } catch (Throwable t) {
            return Result.fail("连不上：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String endpoint(String base) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        if (b.endsWith("/chat/completions")) {
            return b;
        }
        return b + "/chat/completions";
    }

    private static String parse(String resp) {
        try {
            JSONObject root = new JSONObject(resp);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                return "";
            }
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg == null) {
                return "";
            }
            String text = msg.isNull("content") ? "" : msg.optString("content", "");
            return text == null ? "" : text.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    private static Bitmap scale(Bitmap src, int maxEdge) {
        int w = src.getWidth();
        int h = src.getHeight();
        float f = Math.min(1f, maxEdge / (float) Math.max(w, h));
        if (f >= 0.999f) {
            return src;
        }
        return Bitmap.createScaledBitmap(src, Math.max(1, Math.round(w * f)),
                Math.max(1, Math.round(h * f)), true);
    }

    private static String readAll(InputStream in) {
        if (in == null) {
            return "";
        }
        try (InputStream is = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                if (out.size() + n > 1024 * 1024) return "";
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String shorten(String s, int max) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ').trim();
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }
}
