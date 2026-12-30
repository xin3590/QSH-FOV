package com.qsh.fov;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

// 圆形转盘：270° 弧，拖动调 30-179
public class DialView extends View {
    public interface Listener { void onValue(int v); }

    private int value = 110;
    private Listener listener;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);

    public DialView(Context c) {
        super(c);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(dp(8));
        ring.setColor(Theme.TRACK);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeWidth(dp(8));
        arc.setColor(Theme.ACCENT);
        arc.setStrokeCap(Paint.Cap.ROUND);
        big.setColor(Theme.TEXT);
        big.setTextSize(sp(44));
        big.setTypeface(Typeface.DEFAULT_BOLD);
        big.setTextAlign(Paint.Align.CENTER);
        small.setColor(Theme.SUB);
        small.setTextSize(sp(12));
        small.setTextAlign(Paint.Align.CENTER);
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }
    private float sp(float v) { return v * getResources().getDisplayMetrics().scaledDensity; }

    public void setValue(int v) { if (v != value) { value = v; invalidate(); } }
    public void setListener(Listener l) { listener = l; }

    @Override protected void onMeasure(int w, int h) {
        int s = (int) dp(220);
        setMeasuredDimension(s, s);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) / 2f - dp(16);
        RectF rect = new RectF(cx - r, cy - r, cx + r, cy + r);
        c.drawArc(rect, 135, 270, false, ring);
        float p = (value - 30) / 149f;
        c.drawArc(rect, 135, 270 * p, false, arc);
        double ang = Math.toRadians(135 + 270 * p);
        float tx = (float)(cx + r * Math.cos(ang)), ty = (float)(cy + r * Math.sin(ang));
        Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        thumb.setColor(Theme.TEXT);
        c.drawCircle(tx, ty, dp(6), thumb);
        c.drawText(String.valueOf(value), cx, cy + sp(8), big);
        c.drawText("FOV", cx, cy + sp(30), small);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_DOWN || e.getAction() == MotionEvent.ACTION_MOVE) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            double deg = Math.toDegrees(Math.atan2(e.getY() - cy, e.getX() - cx));
            double t = (deg - 135 + 720) % 360;
            if (t > 270) t = (t > 315) ? 0 : 270;
            int v = 30 + (int) Math.round(t / 270.0 * 149.0);
            if (v < 30) v = 30;
            if (v > 179) v = 179;
            if (v != value) {
                value = v;
                invalidate();
                if (listener != null) listener.onValue(v);
            }
            return true;
        }
        return true;
    }
}
