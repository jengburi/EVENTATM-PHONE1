package com.lightview.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Draws a panel that stays fixed in space: when the head turns, the picture moves the
 * opposite way, so on the glasses it looks world-locked. Black is transparent on the Light.
 * If a FrameSource is set, the panel shows its picture (the captured phone screen).
 */
public class VirtualScreenView extends View {

    /** Supplies the picture drawn inside the panel. */
    public interface FrameSource {
        /** width / height of the current picture, or 0 if there is none yet. */
        float frameAspect();

        /** Draws the current picture scaled into dst. */
        void drawFrame(Canvas canvas, RectF dst);
    }

    /** Vertical field of view of the Light display, degrees (ar-drivers-rs uses 26). */
    private static final float VERTICAL_FOV_DEG = 26f;
    private static final float BASE_SIZE_DEG = 34f;

    /** Panel size multiplier, changed by the 크게/작게 buttons. */
    public static volatile float sizeScale = 1f;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint infoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private volatile float yawDeg;
    private volatile float pitchDeg;
    private volatile float rollDeg;
    private volatile String info = "";
    private volatile boolean showGrid = true;
    private FrameSource source;
    private String waitingText = "폰 화면을 기다리는 중...";

    public void setWaitingText(String t) {
        waitingText = t;
    }

    public VirtualScreenView(Context context) {
        super(context);
        // Transparent: several panels are stacked on one black stage
        gridPaint.setColor(Color.argb(110, 80, 200, 255));
        gridPaint.setStrokeWidth(2f);
        panelPaint.setColor(Color.argb(255, 25, 45, 80));
        borderPaint.setColor(Color.rgb(120, 200, 255));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(4f);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        infoPaint.setColor(Color.rgb(170, 255, 170));
        infoPaint.setTypeface(android.graphics.Typeface.MONOSPACE);
    }

    public void setFrameSource(FrameSource s) {
        source = s;
    }

    public void setShowGrid(boolean show) {
        showGrid = show;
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
        canvas.rotate(rollDeg, cx, cy);
        float ox = cx + yawDeg * ppd;   // turning left (yaw +) moves the world right
        float oy = cy + pitchDeg * ppd; // looking up (pitch +) moves the world down

        if (showGrid) {
            for (int d = -180; d <= 180; d += 10) {
                float x = ox + d * ppd;
                if (x >= -w && x <= 2 * w) canvas.drawLine(x, -h, x, 2 * h, gridPaint);
            }
            for (int d = -90; d <= 90; d += 10) {
                float y = oy + d * ppd;
                if (y >= -h && y <= 2 * h) canvas.drawLine(-w, y, 2 * w, y, gridPaint);
            }
        }

        float aspect = source != null ? source.frameAspect() : 0f;
        float size = BASE_SIZE_DEG * sizeScale * ppd;
        float pw, ph;
        if (aspect <= 0f) {
            pw = size;
            ph = size * 9f / 16f;
        } else if (aspect >= 1f) { // landscape picture: size is the width
            pw = size;
            ph = size / aspect;
        } else {                   // portrait picture: size is the height
            ph = size;
            pw = size * aspect;
        }
        rect.set(ox - pw / 2, oy - ph / 2, ox + pw / 2, oy + ph / 2);

        if (aspect > 0f) {
            source.drawFrame(canvas, rect);
            canvas.drawRect(rect, borderPaint);
        } else {
            canvas.drawRoundRect(rect, 24, 24, panelPaint);
            canvas.drawRoundRect(rect, 24, 24, borderPaint);
            textPaint.setTextSize(ph * 0.12f);
            canvas.drawText("가상 화면", ox, oy - ph * 0.05f, textPaint);
            textPaint.setTextSize(ph * 0.06f);
            canvas.drawText(source != null ? waitingText : "고개를 돌려도 이 자리에 있어야 성공",
                    ox, oy + ph * 0.12f, textPaint);
        }
        canvas.restore();

        String text = info;
        if (text != null && !text.isEmpty()) {
            infoPaint.setTextSize(h * 0.032f);
            float y = h * 0.06f;
            for (String line : text.split("\n")) {
                canvas.drawText(line, w * 0.02f, y, infoPaint);
                y += infoPaint.getTextSize() * 1.25f;
            }
        }
    }
}
