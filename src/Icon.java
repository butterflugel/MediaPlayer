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
        float size = 22 * getResources().getDisplayMetrics().density;
        c.translate((getWidth() - size) / 2f, (getHeight() - size) / 2f);
        c.scale(size / 24f, size / 24f);
        paint.setStrokeWidth(1.8f);
        paint.setStyle(Paint.Style.STROKE);
        Path p = new Path();
        switch (name) {
            case "panelLeft":
            case "panelRight":
                c.drawRoundRect(3, 4, 21, 20, 2.5f, 2.5f, paint);
                float x = name.equals("panelLeft") ? 9 : 15;
                c.drawLine(x, 4, x, 20, paint);
                return;
            case "back":
                p.moveTo(15, 5); p.lineTo(8, 12); p.lineTo(15, 19);
                break;
            case "play":
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                p.moveTo(8, 5.5f); p.lineTo(19, 12); p.lineTo(8, 18.5f); p.close();
                break;
            case "pause":
                paint.setStrokeWidth(3.2f);
                p.moveTo(8.5f, 6); p.lineTo(8.5f, 18); p.moveTo(15.5f, 6); p.lineTo(15.5f, 18);
                break;
            case "prev":
            case "next":
                if (name.equals("prev")) c.scale(-1, 1, 12, 12);
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                p.moveTo(6, 6); p.lineTo(15, 12); p.lineTo(6, 18); p.close();
                p.moveTo(18, 6); p.lineTo(18, 18);
                break;
            case "volume":
            case "mute":
                p.moveTo(4, 9); p.lineTo(8, 9); p.lineTo(13, 5); p.lineTo(13, 19); p.lineTo(8, 15); p.lineTo(4, 15); p.close();
                if (name.equals("mute")) {
                    p.moveTo(17, 9.5f); p.lineTo(22, 14.5f); p.moveTo(22, 9.5f); p.lineTo(17, 14.5f);
                } else {
                    p.moveTo(16.5f, 9); p.quadTo(19, 12, 16.5f, 15); p.moveTo(19, 6.5f); p.quadTo(24, 12, 19, 17.5f);
                }
                break;
            case "video":
                c.drawRoundRect(3, 6, 16, 18, 2.5f, 2.5f, paint);
                p.moveTo(16, 10.5f); p.lineTo(21, 8); p.lineTo(21, 16); p.lineTo(16, 13.5f);
                break;
            case "audio":
                c.drawCircle(6.5f, 17.5f, 2.5f, paint);
                c.drawCircle(17.5f, 15.5f, 2.5f, paint);
                p.moveTo(9, 17.5f); p.lineTo(9, 6); p.lineTo(20, 4); p.lineTo(20, 15.5f);
                break;
            default:
                c.drawRoundRect(3, 4, 21, 20, 2.5f, 2.5f, paint);
                c.drawCircle(8.5f, 9, 1.5f, paint);
                p.moveTo(4, 18); p.lineTo(10, 13); p.lineTo(13, 15.5f); p.lineTo(16.5f, 12); p.lineTo(21, 16);
        }
        c.drawPath(p, paint);
    }
}
