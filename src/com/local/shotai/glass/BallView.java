package com.local.shotai.glass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * 悬浮球：和桌面图标同一套样子——纯靛蓝圆 + 白「答」，没有渐变/高光/玻璃。
 *
 * 拖动必须用窗口坐标（lp.x/lp.y），不能用 getLeft()/getTop()：
 * 覆盖窗里 View 的 left/top 恒为 0，拿它当起点会让球瞬移到左上角。
 */
public final class BallView extends View {

    public interface Listener {
        void onTap();

        void onMove(int x, int y);

        void onRelease();
    }

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private final int sizePx;

    private Listener listener;
    private int winX;
    private int winY;

    private float downRawX;
    private float downRawY;
    private int originX;
    private int originY;
    private boolean dragging;

    public BallView(Context ctx, int sizeDp) {
        super(ctx);
        d = getResources().getDisplayMetrics().density;
        sizePx = Math.round(sizeDp * d);

        fill.setColor(0xFF5B5CFF);
        ink.setColor(0xFFFFFFFF);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        ink.setTextSize(sizePx * 0.52f);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** 由 Service 在每次移动后同步，拖动时以此为基准算绝对坐标。 */
    public void setWindowPos(int x, int y) {
        winX = x;
        winY = y;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(sizePx, sizePx);
    }

    @Override
    protected void onDraw(Canvas c) {
        float r = sizePx / 2f;
        c.drawCircle(r, r, r, fill);
        float ty = r - (ink.descent() + ink.ascent()) / 2f;
        c.drawText("答", r, ty, ink);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = e.getRawX();
                downRawY = e.getRawY();
                originX = winX;
                originY = winY;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getRawX() - downRawX;
                float dy = e.getRawY() - downRawY;
                if (!dragging && Math.hypot(dx, dy) > 5f * d) {
                    dragging = true;
                }
                if (dragging && listener != null) {
                    listener.onMove(Math.round(originX + dx), Math.round(originY + dy));
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (dragging) {
                    if (listener != null) {
                        listener.onRelease();
                    }
                } else if (listener != null) {
                    listener.onTap();
                }
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (dragging && listener != null) {
                    listener.onRelease();
                }
                dragging = false;
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }
}
