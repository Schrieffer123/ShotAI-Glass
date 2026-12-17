package com.local.shotai.glass;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 答题记录：只写在本机 SharedPreferences("shotai")，不上传、不联网。
 *
 * 之前「记录」页展示的是设计稿里的静态示例数据（128 条、今天 3 条……），
 * 新装也有，属于假数据。这里补上真实存储：每次答案出来后追加一条，
 * 页面通过 ShotAI.history() 读取渲染。
 */
public final class History {

    private static final String FILE = "shotai";
    private static final String KEY = "history_json";
    private static final int MAX = 200;

    private History() {
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 追加一条记录，最新的排在最前。 */
    public static synchronized void add(Context ctx, String answer, long ms, String kind) {
        if (answer == null) {
            return;
        }
        String text = answer.trim();
        if (text.length() == 0) {
            return;
        }
        SharedPreferences p = sp(ctx);
        JSONArray old = read(p);
        JSONArray next = new JSONArray();
        JSONObject o = new JSONObject();
        try {
            o.put("t", System.currentTimeMillis());
            o.put("a", text);
            o.put("ms", ms);
            o.put("k", kind == null ? "" : kind);
        } catch (JSONException e) {
            return;
        }
        next.put(o);
        for (int i = 0; i < old.length() && i < MAX - 1; i++) {
            next.put(old.opt(i));
        }
        // commit 而不是 apply：记录必须马上落盘，进程被划掉也不丢
        p.edit().putString(KEY, next.toString()).commit();
    }

    /** 给页面用的 JSON 数组字符串（新的在前）。 */
    public static synchronized String json(Context ctx) {
        return read(sp(ctx)).toString();
    }

    public static synchronized void clear(Context ctx) {
        sp(ctx).edit().remove(KEY).apply();
    }

    private static JSONArray read(SharedPreferences p) {
        String raw = p.getString(KEY, null);
        if (raw == null || raw.length() == 0) {
            return new JSONArray();
        }
        try {
            return new JSONArray(raw);
        } catch (JSONException e) {
            return new JSONArray();
        }
    }
}
