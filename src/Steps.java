package com.butterflugel.mediaplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

final class Steps extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String[] names;
    private final int accent, track, strong, soft;
    private final java.util.function.IntConsumer picked;
    private int saved, shown;
    private float startX, startY;
    private boolean dragging;

    Steps(Context c, String[] names, int current, int accent, int track, int strong, int soft, java.util.function.IntConsumer picked) {
        super(c);
        this.names = names;
        this.accent = accent;
        this.track = track;
        this.strong = strong;
        this.soft = soft;
        this.picked = picked;
        saved = shown = Math.max(0, Math.min(names.length - 1, current));
        setContentDescription(names[shown]);
    }

    private float unit() {
        return getResources().getDisplayMetrics().density;
    }

    private float at(int i) {
        float edge = 10 * unit();
        return edge + i * (getWidth() - 2 * edge) / (names.length - 1);
    }

    private void move(float x) {
        float gap = at(1) - at(0);
        shown = Math.max(0, Math.min(names.length - 1, Math.round((x - at(0)) / gap)));
        invalidate();
    }

    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                startX = x;
                startY = y;
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && Math.abs(x - startX) > slop && Math.abs(x - startX) > Math.abs(y - startY)) {
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) move(x);
                break;
            case MotionEvent.ACTION_UP:
                if (dragging || Math.hypot(x - startX, y - startY) <= slop) {
                    move(x);
                    if (shown != saved) {
                        saved = shown;
                        setContentDescription(names[shown]);
                        picked.accept(shown);
                    }
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                shown = saved;
                invalidate();
                break;
        }
        return true;
    }

    protected void onDraw(Canvas c) {
        float u = unit(), y = 18 * u;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(4 * u);
        paint.setColor(track);
        c.drawLine(at(0), y, at(names.length - 1), y, paint);
        paint.setColor(accent);
        c.drawLine(at(0), y, at(shown), y, paint);
        for (int i = 0; i < names.length; i++) {
            paint.setColor(i <= shown ? accent : track);
            c.drawCircle(at(i), y, 3 * u, paint);
        }
        paint.setColor(accent);
        c.drawCircle(at(shown), y, 9 * u, paint);
        paint.setTextSize(11 * getResources().getDisplayMetrics().scaledDensity);
        for (int i = 0; i < names.length; i++) {
            paint.setColor(i == shown ? strong : soft);
            paint.setFakeBoldText(i == shown);
            paint.setTextAlign(i == 0 ? Paint.Align.LEFT : i == names.length - 1 ? Paint.Align.RIGHT : Paint.Align.CENTER);
            float x = i == 0 ? 0 : i == names.length - 1 ? getWidth() : at(i);
            c.drawText(names[i], x, 46 * u, paint);
        }
        paint.setFakeBoldText(false);
    }
}
