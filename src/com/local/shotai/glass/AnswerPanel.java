package com.local.shotai.glass;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Answer card shown over other apps after a capture. */
public final class AnswerPanel extends LinearLayout {

    private final float d;
    private final TextView title;
    private TextView body;
    private final TextView copy;
    private final ScrollView scroll;
    private final TextView toggle;
    private String shortText = "";
    private String fullText = "";
    private boolean showingFull;
    private String text = "";

    public AnswerPanel(Context ctx, Runnable onClose) {
        super(ctx);
        d = getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        setPadding(dp(16), dp(12), dp(16), dp(14));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF70A0F1E);
        bg.setCornerRadius(dp(20));
        bg.setStroke(Math.max(1, Math.round(d)), 0x2AFFFFFF);
        setBackground(bg);
        setElevation(dp(16));

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        title = new TextView(ctx);
        title.setText("答案");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        title.setTextColor(0xFF8F9CBE);
        title.setLetterSpacing(0.08f);
        head.addView(title, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        toggle = chip(ctx, "原文");
        toggle.setVisibility(View.GONE);
        toggle.setOnClickListener(v -> {
            if (fullText.isEmpty() || fullText.equals(shortText)) {
                return;
            }
            showingFull = !showingFull;
            text = showingFull ? fullText : shortText;
            body.setText(text);
            toggle.setText(showingFull ? "收起" : "原文");
        });
        head.addView(toggle);

        copy = chip(ctx, "复制");
        copy.setOnClickListener(v -> {
            if (text == null || text.isEmpty()) {
                return;
            }
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("答案", text));
                Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show();
            }
        });
        head.addView(copy);

        TextView close = chip(ctx, "关闭");
        close.setOnClickListener(v -> onClose.run());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(8);
        head.addView(close, clp);

        addView(head, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        body = new TextView(ctx);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        body.setTextColor(0xFFE8EDFB);
        body.setLineSpacing(dp(4), 1f);
        body.setTextIsSelectable(true);
        body.setMovementMethod(new ScrollingMovementMethod());
        body.setPadding(0, dp(10), 0, dp(2));
        scroll.addView(body);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        addView(scroll, slp);
    }

    private TextView chip(Context ctx, String label) {
        TextView t = new TextView(ctx);
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t.setTextColor(0xFFC9D4F0);
        t.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x1AFFFFFF);
        bg.setCornerRadius(dp(11));
        t.setBackground(bg);
        return t;
    }

    public void showLoading(String hint) {
        title.setText("识别中");
        text = "";
        shortText = "";
        fullText = "";
        showingFull = false;
        toggle.setVisibility(View.GONE);
        body.setTextColor(0xFF9FAAC8);
        body.setText(hint == null ? "正在看题…" : hint);
        copy.setVisibility(View.GONE);
    }

    public void showText(String head, String shortAnswer) {
        showText(head, shortAnswer, shortAnswer);
    }

    public void showText(String head, String shortAnswer, String longAnswer) {
        title.setText(head == null ? "答案" : head);
        shortText = shortAnswer == null ? "" : shortAnswer;
        fullText = longAnswer == null ? shortText : longAnswer;
        showingFull = false;
        text = shortText;
        body.setTextColor(0xFFE8EDFB);
        body.setText(text);
        copy.setVisibility(View.VISIBLE);
        boolean canExpand = !fullText.equals(shortText);
        toggle.setVisibility(canExpand ? View.VISIBLE : View.GONE);
        toggle.setText("原文");
    }

    public void showError(String err) {
        title.setText("没拿到答案");
        text = "";
        toggle.setVisibility(View.GONE);
        body.setTextColor(0xFFFFB0BA);
        body.setText(err == null ? "未知错误" : err);
        copy.setVisibility(View.GONE);
    }

    public String currentText() {
        return text;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int cap = Math.round(getResources().getDisplayMetrics().heightPixels * 0.52f);
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
    }

    private int dp(float v) {
        return Math.round(v * d);
    }
}
