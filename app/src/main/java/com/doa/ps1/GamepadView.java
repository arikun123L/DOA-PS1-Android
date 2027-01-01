package com.doa.ps1;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

class GamepadView extends View {
    interface Listener { void onButtonsChanged(int mask); }

    static final String PREFS = "doa_ctrl";

    private static final int B = 0, Y = 1, SELECT = 2, START = 3;
    private static final int UP = 4, DOWN = 5, LEFT = 6, RIGHT = 7;
    private static final int A = 8, X = 9, L1 = 10, R1 = 11, L2 = 12, R2 = 13;

    private final Listener listener;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF[] rects = new RectF[14];
    private float dpadX, dpadY, dpadR;
    private int lastMask = 0;
    private boolean vibrate = true;

    GamepadView(Context ctx, Listener listener) {
        super(ctx);
        this.listener = listener;
        for (int i = 0; i < rects.length; i++) rects[i] = new RectF();
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        reload();
    }

    void reload() {
        SharedPreferences p = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        vibrate = p.getBoolean("vibrate", true);
        setAlpha(p.getInt("alpha", 100) / 100f);
        layoutButtons(getWidth(), getHeight());
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        layoutButtons(w, h);
    }

    private void circle(int bit, float cx, float cy, float r) {
        rects[bit].set(cx - r, cy - r, cx + r, cy + r);
    }

    private void layoutButtons(int w, int h) {
        if (w == 0 || h == 0) return;
        float base = Math.min(w, h);
        float scale = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt("scale", 100) / 100f;
        float u = base * scale, m = base * 0.05f;

        dpadR = u * 0.19f;
        dpadX = m + dpadR;
        dpadY = h - m - dpadR;
        float o = dpadR * 0.52f, dr = dpadR * 0.30f;
        circle(UP, dpadX, dpadY - o, dr);
        circle(DOWN, dpadX, dpadY + o, dr);
        circle(LEFT, dpadX - o, dpadY, dr);
        circle(RIGHT, dpadX + o, dpadY, dr);

        float r = u * 0.075f, s = u * 0.135f;
        float cx = w - m - s - r, cy = h - m - s - r;
        circle(X, cx, cy - s, r);
        circle(A, cx + s, cy, r);
        circle(B, cx, cy + s, r);
        circle(Y, cx - s, cy, r);

        float bw = u * 0.18f, bh = u * 0.095f, y2 = m + bh + m * 0.5f;
        rects[L2].set(m, m, m + bw, m + bh);
        rects[L1].set(m, y2, m + bw, y2 + bh);
        rects[R2].set(w - m - bw, m, w - m, m + bh);
        rects[R1].set(w - m - bw, y2, w - m, y2 + bh);

        float sw = u * 0.16f, sh = u * 0.075f, bottom = h - m * 0.6f;
        rects[SELECT].set(w / 2f - sw - m / 2, bottom - sh, w / 2f - m / 2, bottom);
        rects[START].set(w / 2f + m / 2, bottom - sh, w / 2f + sw + m / 2, bottom);
        paint.setTextSize(u * 0.048f);
    }

    private void button(Canvas c, int bit, String label, int color, boolean round) {
        RectF r = rects[bit];
        float corner = round ? r.width() / 2 : 16f;
        boolean on = (lastMask & (1 << bit)) != 0;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(on ? (color & 0x00FFFFFF) | 0xB4000000 : Color.argb(95, 25, 25, 35));
        c.drawRoundRect(r, corner, corner, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f);
        paint.setColor((color & 0x00FFFFFF) | 0xAA000000);
        c.drawRoundRect(r, corner, corner, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(230, 255, 255, 255));
        Paint.FontMetrics fm = paint.getFontMetrics();
        c.drawText(label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2, paint);
    }

    @Override
    protected void onDraw(Canvas c) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(85, 25, 25, 35));
        c.drawCircle(dpadX, dpadY, dpadR, paint);

        button(c, UP, "▲", Color.WHITE, true);
        button(c, DOWN, "▼", Color.WHITE, true);
        button(c, LEFT, "◀", Color.WHITE, true);
        button(c, RIGHT, "▶", Color.WHITE, true);
        button(c, X, "△", Color.rgb(60, 210, 140), true);
        button(c, A, "○", Color.rgb(240, 85, 95), true);
        button(c, B, "✕", Color.rgb(95, 165, 255), true);
        button(c, Y, "□", Color.rgb(225, 120, 220), true);
        button(c, L2, "L2", Color.LTGRAY, false);
        button(c, L1, "L1", Color.LTGRAY, false);
        button(c, R2, "R2", Color.LTGRAY, false);
        button(c, R1, "R1", Color.LTGRAY, false);
        button(c, SELECT, "SELECT", Color.LTGRAY, false);
        button(c, START, "START", Color.LTGRAY, false);
    }

    private int maskAt(float x, float y) {
        int mask = 0;
        float dx = x - dpadX, dy = y - dpadY, reach = dpadR * 1.25f;
        if (dx * dx + dy * dy <= reach * reach) {
            float dead = dpadR * 0.25f;
            if (dy < -dead) mask |= 1 << UP;
            if (dy > dead) mask |= 1 << DOWN;
            if (dx < -dead) mask |= 1 << LEFT;
            if (dx > dead) mask |= 1 << RIGHT;
        }
        for (int bit : new int[]{X, A, B, Y}) {
            RectF r = rects[bit];
            float ex = x - r.centerX(), ey = y - r.centerY(), hr = r.width() * 0.675f;
            if (ex * ex + ey * ey <= hr * hr) mask |= 1 << bit;
        }
        for (int bit : new int[]{L1, R1, L2, R2, SELECT, START}) {
            if (rects[bit].contains(x, y)) mask |= 1 << bit;
        }
        return mask;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        int up = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                ? e.getActionIndex() : -1;
        int mask = 0;
        if (action != MotionEvent.ACTION_CANCEL) {
            for (int i = 0; i < e.getPointerCount(); i++) {
                if (i != up) mask |= maskAt(e.getX(i), e.getY(i));
            }
        }
        if (mask != lastMask) {
            if (vibrate && (mask & ~lastMask) != 0) {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            }
            lastMask = mask;
            listener.onButtonsChanged(mask);
            invalidate();
        }
        return true;
    }
}
