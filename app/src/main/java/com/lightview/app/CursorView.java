package com.lightview.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

/** Draws the pointer dot on the glasses. */
public class CursorView extends View {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float x, y;
    private boolean visible;
    private boolean overTarget;

    public CursorView(Context context) {
        super(context);
        fill.setColor(Color.rgb(255, 210, 60));
        ring.setColor(Color.WHITE);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(4f);
    }

    public void setCursor(float x, float y, boolean visible, boolean overTarget) {
        if (this.x == x && this.y == y && this.visible == visible && this.overTarget == overTarget) return;
        this.x = x;
        this.y = y;
        this.visible = visible;
        this.overTarget = overTarget;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!visible) return;
        float r = getHeight() * 0.012f;
        canvas.drawCircle(x, y, r, fill);
        if (overTarget) canvas.drawCircle(x, y, r * 2.2f, ring);
    }
}
