package com.jengburi.aicam;

import android.graphics.Bitmap;
import android.graphics.Rect;

/**
 * 웹캠 화면 흔들림 보정 (소프트웨어).
 * 작은 흑백 화면으로 앞 장면과 비교해 얼마나 움직였는지(상하좌우) 재고,
 * 움직임을 부드럽게 한 경로와의 차이만큼 반대로 옮겨서 그린다. 가장자리 MARGIN 만큼 잘라 여유를 둔다.
 */
public class Stabilizer {
    static final float MARGIN = 0.08f;     // 가장자리 8% 잘라서 보정 여유
    private static final int W = 160;      // 움직임 재는 작은 화면 너비
    private static final int R = 10;       // 한 번에 찾는 최대 움직임(작은 화면 픽셀)
    private int[] prev;
    private int pw, ph;
    private float rawX, rawY, smX, smY;    // 누적 위치(원본 비율 0~1), 부드러운 경로
    private volatile float corrX, corrY;   // 지금 적용할 보정(원본 비율)

    /** 새 장면(아무 크기)으로 움직임을 재서 보정값을 갱신 */
    public synchronized void update(Bitmap b) {
        try {
            int h = Math.max(1, Math.round(W * b.getHeight() / (float) b.getWidth()));
            Bitmap s = Bitmap.createScaledBitmap(b, W, h, true);
            int[] px = new int[W * h];
            s.getPixels(px, 0, W, 0, 0, W, h);
            if (s != b) s.recycle();
            for (int i = 0; i < px.length; i++) { int c = px[i]; px[i] = ((c >> 16 & 255) * 3 + (c >> 8 & 255) * 6 + (c & 255)) / 10; }
            if (prev != null && pw == W && ph == h) {
                int bx = 0, by = 0; long best = Long.MAX_VALUE;
                for (int dy = -R; dy <= R; dy++) for (int dx = -R; dx <= R; dx++) {
                    long sad = 0;
                    for (int y = R; y < h - R; y += 2) {
                        int o = y * W, o2 = (y + dy) * W + dx;
                        for (int x = R; x < W - R; x += 2) sad += Math.abs(px[o + x] - prev[o2 + x]);
                        if (sad >= best) break;
                    }
                    if (sad < best) { best = sad; bx = dx; by = dy; }
                }
                // 장면이 dx 만큼 움직였다 = 카메라는 반대로. 누적 위치(원본 대비 비율)
                rawX += bx / (float) W;
                rawY += by / (float) h;
                smX = smX * 0.9f + rawX * 0.1f;
                smY = smY * 0.9f + rawY * 0.1f;
                float cx = smX - rawX, cy = smY - rawY;
                float lim = MARGIN * 0.9f;
                // 보정이 한계를 넘으면 경로를 끌어당겨 화면이 끝에 붙지 않게
                if (cx > lim) { smX -= cx - lim; cx = lim; } else if (cx < -lim) { smX -= cx + lim; cx = -lim; }
                if (cy > lim) { smY -= cy - lim; cy = lim; } else if (cy < -lim) { smY -= cy + lim; cy = -lim; }
                corrX = cx; corrY = cy;
            }
            prev = px; pw = W; ph = h;
        } catch (Throwable ignored) { }
    }

    /** 원본(w×h)에서 잘라 쓸 영역 (보정 적용) */
    public Rect src(int w, int h) {
        int mx = Math.round(w * MARGIN), my = Math.round(h * MARGIN);
        int ox = Math.round(corrX * w), oy = Math.round(corrY * h);
        ox = Math.max(-mx, Math.min(mx, ox));
        oy = Math.max(-my, Math.min(my, oy));
        return new Rect(mx + ox, my + oy, w - mx + ox, h - my + oy);
    }

    public synchronized void reset() { prev = null; rawX = rawY = smX = smY = corrX = corrY = 0; }
}
