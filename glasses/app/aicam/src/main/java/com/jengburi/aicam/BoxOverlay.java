package com.jengburi.aicam;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** 카메라 화면 위에 AI가 찾은 곳을 네모 + 이름표로 표시 (몇 초 뒤 자동으로 지워짐) */
public class BoxOverlay extends View {
    public static class Box {
        public float y0, x0, y1, x1; // 0~1000 (Gemini box_2d 형식)
        public String label;
        public int color;
    }

    private final List<Box> boxes = new ArrayList<>();
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int imgW = 16, imgH = 9;
    private boolean fitCenter;
    private final Runnable clear = () -> { boxes.clear(); invalidate(); };

    public BoxOverlay(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(3 * d);
        txt.setColor(0xFF111111);
        txt.setTextSize(14 * d);
        txt.setFakeBoldText(true);
    }

    /** 화면에 그려지는 영상의 비율. fitCenter=true 면 위아래/양옆 검은 띠가 있는 방식 */
    public void setImage(int w, int h, boolean fitCenter) {
        if (w > 0 && h > 0) { imgW = w; imgH = h; }
        this.fitCenter = fitCenter;
    }

    public void show(List<Box> list, long ms) {
        post(() -> {
            removeCallbacks(clear);
            boxes.clear();
            boxes.addAll(list);
            invalidate();
            postDelayed(clear, ms);
        });
    }

    @Override protected void onDraw(Canvas c) {
        if (boxes.isEmpty()) return;
        float vw = getWidth(), vh = getHeight(), ox = 0, oy = 0, dw = vw, dh = vh;
        if (fitCenter) {
            float sc = Math.min(vw / imgW, vh / imgH);
            dw = imgW * sc; dh = imgH * sc;
            ox = (vw - dw) / 2; oy = (vh - dh) / 2;
        }
        float d = getResources().getDisplayMetrics().density;
        for (Box b : boxes) {
            RectF r = new RectF(ox + b.x0 / 1000f * dw, oy + b.y0 / 1000f * dh, ox + b.x1 / 1000f * dw, oy + b.y1 / 1000f * dh);
            stroke.setColor(b.color);
            c.drawRoundRect(r, 6 * d, 6 * d, stroke);
            if (b.label != null && !b.label.isEmpty()) {
                float tw = txt.measureText(b.label) + 12 * d, th = 22 * d;
                float ty = r.top - th < 0 ? r.top : r.top - th;
                fill.setColor(b.color);
                c.drawRoundRect(new RectF(r.left, ty, r.left + tw, ty + th), 5 * d, 5 * d, fill);
                c.drawText(b.label, r.left + 6 * d, ty + th - 6 * d, txt);
            }
        }
    }
}
