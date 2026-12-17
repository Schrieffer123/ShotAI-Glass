package com.local.shotai.glass;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Floating menu shown next to the ball. */
public final class MenuPanel extends LinearLayout {

    public interface Listener {
        void onAction(String id);
    }

    private final float d;

    public MenuPanel(Context ctx, Listener listener) {
        super(ctx);
        d = getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        setPadding(dp(6), dp(6), dp(6), dp(6));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF70A0F1E);
        bg.setCornerRadius(dp(18));
        bg.setStroke(Math.max(1, Math.round(d)), 0x2AFFFFFF);
        setBackground(bg);
        setElevation(dp(14));

        row("截屏", "shot", listener);
        row("长截屏", "long", listener);
        row("上次答案", "last", listener);
        row("设置", "settings", listener);
        row("停止悬浮球", "stop", listener);
    }

    /** 只有标题，不再带一行小解释——菜单要能一眼扫完。 */
    private void row(String title, final String id, final Listener l) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(HORIZONTAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(Ui.pressable(getContext(), 12f));

        TextView t = new TextView(getContext());
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        t.setTextColor(0xFFEDF1FF);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        box.addView(t);

        box.setOnClickListener(v -> l.onAction(id));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(172), LayoutParams.WRAP_CONTENT);
        addView(box, lp);
    }

    private int dp(float v) {
        return Math.round(v * d);
    }
}
