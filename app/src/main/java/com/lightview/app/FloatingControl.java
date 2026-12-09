package com.lightview.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * A small floating bubble on the phone screen, so LightView can be controlled while
 * another app (YouTube etc.) is open. Tap the bubble to open a mini touchpad and buttons;
 * drag the bubble to move it.
 */
public class FloatingControl {

    private final LightService svc;
    private final WindowManager wm;
    private final float dp;
    private final LinearLayout root;
    private final TextView bubble;
    private final LinearLayout panel;
    private final WindowManager.LayoutParams lp;
    private Button modeButton, pointerButton;
    private boolean expanded;
    private boolean shown;

    public FloatingControl(LightService service) {
        svc = service;
        Context ctx = service;
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        dp = ctx.getResources().getDisplayMetrics().density;

        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        bubble = new TextView(ctx);
        bubble.setText("LV");
        bubble.setTextColor(Color.WHITE);
        bubble.setTextSize(16);
        bubble.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.argb(200, 40, 110, 200));
        bubble.setBackground(circle);
        root.addView(bubble, new LinearLayout.LayoutParams(px(52), px(52)));

        panel = buildPanel(ctx);
        panel.setVisibility(View.GONE);
        root.addView(panel, new LinearLayout.LayoutParams(px(260), -2));

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = px(8);
        lp.y = px(200);

        bubble.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;
            final int slop = ViewConfiguration.get(ctx).getScaledTouchSlop();

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (!moved && Math.hypot(dx, dy) > slop) moved = true;
                        if (moved) {
                            lp.x = startX + (int) dx;
                            lp.y = startY + (int) dy;
                            if (shown) wm.updateViewLayout(root, lp);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) setExpanded(!expanded);
                        return true;
                }
                return false;
            }
        });
    }

    private int px(float v) {
        return Math.round(v * dp);
    }

    private LinearLayout buildPanel(Context ctx) {
        LinearLayout p = new LinearLayout(ctx);
        p.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(12));
        bg.setColor(Color.argb(235, 20, 24, 32));
        p.setBackground(bg);
        p.setPadding(px(6), px(6), px(6), px(6));

        modeButton = small(ctx, "모드: 고정", v -> {
            LightService.mode = (LightService.mode + 1) % 3;
            refreshLabels();
        });
        pointerButton = small(ctx, "포인터 끔", v -> {
            svc.setPhonePointer(!LightService.phonePointerOn);
            refreshLabels();
        });
        p.addView(row(ctx, small(ctx, "가운데로", v -> svc.requestRecenter()),
                small(ctx, "보정", v -> svc.requestRecalibrate()), modeButton));
        p.addView(row(ctx, pointerButton,
                small(ctx, "맞추기", v -> svc.calibratePointerAuto()),
                small(ctx, "뒤로", v -> svc.goBackSelected())));
        p.addView(row(ctx, small(ctx, "사진", v -> svc.takePhotoToast()),
                small(ctx, "AI 질문", v -> svc.askAi()),
                small(ctx, "앱 열기", v -> {
                    Intent i = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                    setExpanded(false);
                })));

        TextView pad = new TextView(ctx);
        pad.setText("터치패드\n탭 = 클릭 · 끌기 = 스크롤");
        pad.setTextColor(Color.rgb(110, 110, 110));
        pad.setTextSize(12);
        pad.setGravity(Gravity.CENTER);
        GradientDrawable padBg = new GradientDrawable();
        padBg.setCornerRadius(px(10));
        padBg.setColor(Color.rgb(8, 8, 10));
        pad.setBackground(padBg);
        pad.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, lastX, lastY;
            boolean dragging;
            final int slop = ViewConfiguration.get(ctx).getScaledTouchSlop();

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = lastX = e.getX();
                        downY = lastY = e.getY();
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!dragging && Math.hypot(e.getX() - downX, e.getY() - downY) > slop) {
                            dragging = true;
                            svc.dragStart();
                        }
                        if (dragging) svc.dragMove(e.getX() - lastX, e.getY() - lastY);
                        lastX = e.getX();
                        lastY = e.getY();
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (dragging) svc.dragEnd();
                        else svc.tap();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        if (dragging) svc.dragEnd();
                        return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(-1, px(150));
        padLp.topMargin = px(6);
        p.addView(pad, padLp);
        return p;
    }

    private LinearLayout row(Context ctx, View... views) {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (View v : views) r.addView(v, new LinearLayout.LayoutParams(0, px(40), 1f));
        return r;
    }

    private Button small(Context ctx, String label, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(l);
        return b;
    }

    void refreshLabels() {
        modeButton.setText(new String[]{"모드: 고정", "모드: 따라옴", "모드: 부드럽게"}[LightService.mode]);
        pointerButton.setText(LightService.phonePointerOn ? "포인터 켬" : "포인터 끔");
    }

    private void setExpanded(boolean e) {
        expanded = e;
        panel.setVisibility(e ? View.VISIBLE : View.GONE);
        LightService.cursorEnabled = e;
        refreshLabels();
        if (shown) wm.updateViewLayout(root, lp);
    }

    public void show() {
        if (shown) return;
        try {
            wm.addView(root, lp);
            shown = true;
        } catch (Exception ignored) {
        }
    }

    public void hide() {
        if (!shown) return;
        try {
            wm.removeView(root);
        } catch (Exception ignored) {
        }
        shown = false;
        if (expanded) LightService.cursorEnabled = false;
    }
}
