package com.lightview.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Draws a "virtual screen" that stays fixed in space: when the head turns, the picture
 * moves the opposite way. On the glasses (phone screen mirrored), this looks world-locked.
 * Black pixels are transparent on the Light, so only the panel and grid are visible.
 */
public class VirtualScreenView extends View {

    /** Vertical field of view of the Light display, degrees (ar-drivers-rs uses 26). */
    private static final float VERTICAL_FOV_DEG = 26f;
    private static final float PANEL_WIDTH_DEG = 30f;
    private static final float PANEL_HEIGHT_DEG = PANEL_WIDTH_DEG * 9f / 16f;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint infoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float yawDeg;
    private float pitchDeg;
    private float rollDeg;
    private String info = "";

    public VirtualScreenView(Context context) {
        super(context);
        setBackgroundColor(Color.BLACK);
        gridPaint.setColor(Color.argb(110, 80, 200, 255));
        gridPaint.setStrokeWidth(2f);
        panelPaint.setColor(Color.argb(255, 25, 45, 80));
        borderPaint.setColor(Color.rgb(120, 200, 255));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(5f);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        infoPaint.setColor(Color.rgb(170, 255, 170));
        infoPaint.setTypeface(android.graphics.Typeface.MONOSPACE);
    }

    public void setPose(float yaw, float pitch, float roll) {
        yawDeg = yaw;
        pitchDeg = pitch;
        rollDeg = roll;
        postInvalidateOnAnimation();
    }

    public void setInfo(String text) {
        info = text;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float ppd = h / VERTICAL_FOV_DEG; // pixels per degree
        float cx = w / 2f;
        float cy = h / 2f;

        canvas.save();
        // Counter-rotate the world for head roll, then shift for yaw/pitch.
        canvas.rotate(rollDeg, cx, cy);
        float ox = cx + yawDeg * ppd;   // turning left (yaw +) moves the world right
        float oy = cy + pitchDeg * ppd; // looking up (pitch +) moves the world down

        // World grid every 10 degrees
        for (int d = -180; d <= 180; d += 10) {
            float x = ox + d * ppd;
            if (x >= -w && x <= 2 * w) canvas.drawLine(x, -h, x, 2 * h, gridPaint);
        }
        for (int d = -90; d <= 90; d += 10) {
            float y = oy + d * ppd;
            if (y >= -h && y <= 2 * h) canvas.drawLine(-w, y, 2 * w, y, gridPaint);
        }

        // Fixed panel straight ahead
        float pw = PANEL_WIDTH_DEG * ppd;
        float ph = PANEL_HEIGHT_DEG * ppd;
        rect.set(ox - pw / 2, oy - ph / 2, ox + pw / 2, oy + ph / 2);
        canvas.drawRoundRect(rect, 24, 24, panelPaint);
        canvas.drawRoundRect(rect, 24, 24, borderPaint);
        textPaint.setTextSize(ph * 0.12f);
        canvas.drawText("가상 화면", ox, oy - ph * 0.05f, textPaint);
        textPaint.setTextSize(ph * 0.06f);
        canvas.drawText("고개를 돌려도 이 자리에 있어야 성공", ox, oy + ph * 0.12f, textPaint);
        canvas.restore();

        // Info text (head-locked, top-left)
        infoPaint.setTextSize(h * 0.032f);
        float y = h * 0.06f;
        for (String line : info.split("\n")) {
            canvas.drawText(line, w * 0.02f, y, infoPaint);
            y += infoPaint.getTextSize() * 1.25f;
        }
    }
}
