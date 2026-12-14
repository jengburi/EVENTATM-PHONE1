package com.jengburi.glassesai;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * 듣기 통역 큰 자막 화면: 위 = 원문(들리는 대로 바로바로), 아래 = 한국어(말하는 도중에도 바뀜).
 * '원문 숨기기'를 누르면 한국어만 크게.
 */
public final class Subs {
    private Subs() { }

    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> host = new WeakReference<>(null);
    private static Runnable stopAction;
    private static Dialog dlg;
    private static TextView origTv, koTv, toggleBtn;
    private static ScrollView origSv, koSv;
    private static View origPane;
    private static volatile String oDone = "", oLive = "", kDone = "", kLive = "";
    private static volatile boolean pending, running;

    /** 화면(액티비티)이 보일 때 등록 · stop = 통역 끝내기 */
    public static void register(Activity a, SharedPreferences prefs, Runnable stop) { sp = prefs; host = new WeakReference<>(a); stopAction = stop; }
    public static void unregister(Activity a) { if (host.get() == a) host = new WeakReference<>(null); }

    /** 통역 시작: 내용 비우고, 설정이 켜져 있으면 자막 화면을 자동으로 띄움 */
    public static void begin(SharedPreferences prefs) {
        sp = prefs;
        oDone = oLive = kDone = kLive = "";
        running = true;
        if (prefs.getBoolean("subsAuto", true)) ui.post(() -> { Activity a = host.get(); if (a != null) open(a); });
        post();
    }

    public static void end() { running = false; post(); }

    /** 내용 갱신 (어느 스레드에서 불러도 됨 · 0.1초에 한 번만 그림) */
    public static void show(String origDone, String origLive, String koDone, String koLive) {
        oDone = tail(origDone); oLive = origLive == null ? "" : origLive;
        kDone = tail(koDone); kLive = koLive == null ? "" : koLive;
        post();
    }

    private static String tail(String s) { if (s == null) return ""; s = s.trim(); return s.length() > 4000 ? s.substring(s.length() - 4000) : s; }

    private static void post() {
        if (pending) return;
        pending = true;
        ui.postDelayed(() -> { pending = false; draw(); }, 100);
    }

    private static SharedPreferences sp;
    private static SharedPreferences prefs(Activity a) { return sp != null ? sp : a.getSharedPreferences("subs", 0); }

    private static int dp(Activity a, float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics()); }

    public static void open(Activity a) {
        if (a == null || a.isFinishing()) return;
        if (dlg != null && dlg.isShowing()) return;
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0A0A0C);

        // 위쪽 줄: 닫기 · 원문 숨기기 · 끝내기
        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 6));
        TextView close = btn(a, "✕ 닫기");
        close.setOnClickListener(v -> d.dismiss());
        bar.addView(close);
        View sp = new View(a);
        bar.addView(sp, new LinearLayout.LayoutParams(0, 1, 1));
        toggleBtn = btn(a, "");
        toggleBtn.setOnClickListener(v -> { prefs(a).edit().putBoolean("subsOrig", !prefs(a).getBoolean("subsOrig", true)).apply(); layout(a); draw(); });
        bar.addView(toggleBtn);
        TextView stop = btn(a, "■ 끝내기");
        ((GradientDrawable) stop.getBackground()).setColor(0xFFB3261E);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.leftMargin = dp(a, 8);
        stop.setOnClickListener(v -> { Runnable r = stopAction; if (r != null && running) r.run(); d.dismiss(); });
        bar.addView(stop, slp);
        root.addView(bar);

        origSv = new ScrollView(a);
        origTv = new TextView(a);
        origTv.setTextSize(19);
        origTv.setTextColor(0xFF9AA0A6);
        origTv.setLineSpacing(0, 1.25f);
        origTv.setPadding(dp(a, 20), dp(a, 8), dp(a, 20), dp(a, 16));
        origSv.addView(origTv);
        origPane = origSv;
        root.addView(origSv, new LinearLayout.LayoutParams(-1, 0, 1));

        koSv = new ScrollView(a);
        koSv.setBackgroundColor(0xFF14233A);
        koTv = new TextView(a);
        koTv.setTextSize(22);
        koTv.setTextColor(Color.WHITE);
        koTv.setLineSpacing(0, 1.3f);
        koTv.setPadding(dp(a, 20), dp(a, 18), dp(a, 20), dp(a, 24));
        koSv.addView(koTv);
        root.addView(koSv, new LinearLayout.LayoutParams(-1, 0, 1.2f));

        d.setContentView(root);
        Window w = d.getWindow();
        if (w != null) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        d.setOnDismissListener(x -> { if (dlg == d) dlg = null; });
        dlg = d;
        layout(a);
        d.show();
        draw();
    }

    private static TextView btn(Activity a, String t) {
        TextView b = new TextView(a);
        b.setText(t);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setPadding(dp(a, 14), dp(a, 8), dp(a, 14), dp(a, 8));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF2C2F36);
        g.setCornerRadius(dp(a, 18));
        b.setBackground(g);
        return b;
    }

    private static void layout(Activity a) {
        boolean show = prefs(a).getBoolean("subsOrig", true);
        if (origPane != null) origPane.setVisibility(show ? View.VISIBLE : View.GONE);
        if (toggleBtn != null) toggleBtn.setText(show ? "원문 숨기기" : "원문 보기");
    }

    private static void draw() {
        if (dlg == null || !dlg.isShowing() || origTv == null) return;
        origTv.setText(build(oDone, oLive, 0xFF9AA0A6, 0xFFE8EAED, running ? "들리는 말이 여기 바로바로 나와요" : "통역이 끝났어요"));
        koTv.setText(build(kDone, kLive, Color.WHITE, 0xFFFFD54F, running ? "한국어 번역이 여기 나와요" : "통역이 끝났어요"));
        origSv.post(() -> origSv.fullScroll(View.FOCUS_DOWN));
        koSv.post(() -> koSv.fullScroll(View.FOCUS_DOWN));
    }

    /** 끝난 문장은 보통 색, 지금 말하는 중인 문장은 눈에 띄는 색 */
    private static CharSequence build(String done, String live, int doneColor, int liveColor, String empty) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (!done.isEmpty()) sb.append(done);
        if (!live.isEmpty()) {
            if (sb.length() > 0) sb.append("\n\n");
            int s = sb.length();
            sb.append(live);
            sb.setSpan(new ForegroundColorSpan(liveColor), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (sb.length() == 0) { sb.append(empty); sb.setSpan(new ForegroundColorSpan(0xFF5F6368), 0, sb.length(), 0); }
        return sb;
    }
}
