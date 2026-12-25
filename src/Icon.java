package com.butterflugel.mediaplayer;

import android.content.Context;
import android.graphics.*;
import android.view.View;

public class Icon extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String name;

    public Icon(Context c, String name, int color) {
        super(c);
        this.name = name;
        paint.setColor(color);
        paint.setStrokeWidth(1.8f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setContentDescription(name);
    }

    public void set(String next) {
        name = next;
        setContentDescription(next);
        invalidate();
    }

    protected void onDraw(Canvas c) {
        float s = Math.min(getWidth(), getHeight()) * 0.55f / 24f;
        c.translate(getWidth() / 2f - 12 * s, getHeight() / 2f - 12 * s);
        c.scale(s, s);
        paint.setStyle(Paint.Style.STROKE);
        switch (name) {
            case "menu": lines(c, 4,7,20,7, 4,12,20,12, 4,17,20,17); break;
            case "back": lines(c, 15,5,8,12, 8,12,15,19); break;
            case "more": for (int y = 5; y <= 19; y += 7) c.drawCircle(12, y, 0.8f, paint); break;
            case "play": lines(c, 8,5,19,12, 19,12,8,19, 8,19,8,5); break;
            case "pause": lines(c, 8,5,8,19, 16,5,16,19); break;
            case "prev": lines(c, 6,5,6,19, 18,5,9,12, 9,12,18,19, 18,19,18,5); break;
            case "next": lines(c, 18,5,18,19, 6,5,15,12, 15,12,6,19, 6,19,6,5); break;
            case "volume": lines(c, 4,9,8,9, 8,9,13,5, 13,5,13,19, 13,19,8,15, 8,15,4,15, 4,15,4,9, 17,9,19,12, 19,12,17,15); break;
            case "video": c.drawRoundRect(3, 6, 17, 18, 2, 2, paint); lines(c, 17,10,21,8, 21,8,21,16, 21,16,17,14); break;
            case "audio": c.drawCircle(8, 17, 3, paint); lines(c, 11,17,11,5, 11,5,18,7); break;
            default:
                c.drawRoundRect(3, 4, 21, 20, 2, 2, paint);
                c.drawCircle(9, 9, 1.5f, paint);
                lines(c, 5,18,11,13, 11,13,14,16, 14,16,17,12, 17,12,21,16);
        }
    }

    private void lines(Canvas c, float... p) {
        c.drawLines(p, paint);
    }
}
