package com.jengburi.glassesai;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 화면: 아래 떠 있는 메뉴 4칸 (홈 · 기능 · 기록 · 설정) + 하위 화면 3개 (그냥 물어보기 · 통역·기록 · 이동).
 * 디자인 시안(밝은 회색 바탕 · 흰 카드 · 파란 포인트 · 선 아이콘)을 따름. 기능 코드는 그대로 연결.
 */
public class MainActivity extends Activity implements AppCore.Ui {
    // ---- 색 (디자인 시안) ----
    static final int BG = 0xFFEEF2F7, CARD = 0xFFFFFFFF, CARD2 = 0xFFEEF2F7, LINE = 0xFFDDE2EA;
    static final int ACC = 0xFF3A5BF0, ACC_PRESS = 0xFF2A45C4, ACC_LIGHT = 0xFFE8EDFF, TXT = 0xFF15171A, SUB = 0xFF5B616B, BODY = 0xFF444A53;
    static final int GREEN = 0xFF1C8A55, GREEN_BG = 0xFFDDF5E8, RED = 0xFFC93A3A, BLUE = ACC, PURPLE = 0xFF6A4DE0;
    // 아이콘 바탕/선 색 짝
    static final int[] T_ORANGE = {0xFFFFE9DF, 0xFFD9531E}, T_PURPLE = {0xFFEEE9FF, 0xFF6A4DE0}, T_PINK = {0xFFFFE4EE, 0xFFC93A6E},
            T_BLUE = {0xFFE3EAFF, 0xFF3A5BF0}, T_GREEN = {0xFFDDF5E8, 0xFF1C8A55}, T_TEAL = {0xFFDDF3F4, 0xFF0F7F86};

    static final float[] RATES = {0.9f, 1.0f, 1.3f, 1.6f};
    static final String[] RATE_NAMES = {"천천히", "보통", "빠르게", "아주 빠르게"};
    static final float[] GAINS = {1f, 2f, 3f, 4f};

    private AppCore core;
    private EditText claudeKeyEdit, claudeModelEdit;
    private TextView claudeStatus;
    private EditText keyEdit, modelEdit, promptEdit, triggerEdit, playEdit, nextEdit, prevEdit, wakeEdit, uploadUrlEdit, uploadKeyEdit, destEdit, chatEdit;
    private CompoundButton wakeBox, uploadBox, speakerBox, summaryBox, interpMicBox, liveBox, paidBox, suggestBox;
    private CompoundButton voiceBox, mediaBox, followBox, galleryBox, geminiEarBox, glassesMicBox, smartBox, smartFollowBox;
    private CompoundButton serviceSw, driveSw, liveSw;
    private final List<CompoundButton> checks = new ArrayList<>();
    private Chips langChips, rateChips, gainChips, modeChips, mapChips, camChips, howChips;
    private RadioGroup glassesGroup;
    private final List<String[]> glassesList = new ArrayList<>();

    private View askBtn, photoBtn, convoBtn, listenBtn, meetBtn, againBtn, shotBtn, videoBtn;
    private TextView videoLabel;
    private TextView convoLabel, listenLabel, meetLabel, statusConn, statusLine, statusSub, kcalView, parkInfo, transView;
    private View statusDot;
    private ImageView photo;
    private TextView answer, logView, keyStatus, remoteStatus, signalView;
    private final TextView[] slotCode = new TextView[5], slotAct = new TextView[5];
    private LinearLayout historyList, chatList;
    private ScrollView chatScroll;
    /** 0 홈 · 1 기능 · 2 기록 · 3 설정 · 4 그냥 물어보기 · 5 통역·기록 · 6 이동 */
    private final View[] pages = new View[7];
    private final LinearLayout[] tabs = new LinearLayout[4];
    private LinearLayout nav;
    private int curTab = 0, backTab = 0;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        core = AppCore.get(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        if (Build.VERSION.SDK_INT >= 26) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        buildUi();
        askPermissions();
    }

    @Override protected void onResume() {
        super.onResume();
        core.ui = this;
        Subs.register(this, core.prefs, () -> { if (core.interp.running) core.interp.stop(); });
        loadFields();
        logView.setText(core.logText());
        answer.setText(core.lastAnswer == null || core.lastAnswer.isEmpty() ? "여기에 AI 대답이 나와요" : core.lastAnswer);
        if (core.lastJpeg != null) onPhoto(core.lastJpeg);
        onBusy(core.busy);
        updateServiceBtn();
        refreshHistory();
        refreshGlasses();
        onboard.setVisibility(core.key().isEmpty() ? View.VISIBLE : View.GONE);
        if (BuildConfig.AGREE && !core.prefs.getBoolean("agreed2", false)) showAgreement();
    }

    @Override protected void onPause() {
        super.onPause();
        saveFields();
        core.ui = null;
        Subs.unregister(this);
    }

    @Override public void onBackPressed() {
        if (curTab >= 4) { showTab(backTab); return; }
        if (curTab != 0) { showTab(0); return; }
        super.onBackPressed();
    }

    // =====================================================================
    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        for (int i = 0; i < 7; i++) {
            if (i == 4) { pages[i] = buildChatPage(); root.addView(pages[i], new FrameLayout.LayoutParams(-1, -1)); continue; }
            ScrollView sv = new ScrollView(this);
            sv.setFillViewport(true);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(20), dp(16), dp(20), dp(i < 4 ? 112 : 28));
            sv.addView(col);
            pages[i] = sv;
            root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        }
        buildHome(col(0));
        buildFeatures(col(1));
        buildHistory(col(2));
        buildSettings(col(3));
        buildTranslate(col(5));
        buildMove(col(6));

        // 아래 메뉴: 화면 아래 떠 있는 둥근 흰 막대
        nav = new LinearLayout(this);
        nav.setPadding(dp(6), dp(6), dp(6), dp(6));
        nav.setBackground(round(CARD, 34));
        nav.setElevation(dp(10));
        String[] names = {"홈", "기능", "기록", "설정"};
        String[] icons = {"home", "grid", "folder", "gear"};
        for (int i = 0; i < 4; i++) {
            LinearLayout t = new LinearLayout(this);
            t.setOrientation(LinearLayout.VERTICAL);
            t.setGravity(Gravity.CENTER);
            ImageView ic = icon(icons[i], SUB, 22);
            t.addView(ic, new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView tx = text(names[i], 11, SUB, false);
            tx.setPadding(0, dp(2), 0, 0);
            t.addView(tx);
            final int idx = i;
            t.setOnClickListener(v -> showTab(idx));
            tabs[i] = t;
            nav.addView(t, new LinearLayout.LayoutParams(0, -1, 1f));
        }
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        np.setMargins(dp(16), 0, dp(16), dp(20));
        root.addView(nav, np);
        setContentView(root);
        showTab(0);
        statusConn.post(tick);
    }

    private LinearLayout col(int i) { return (LinearLayout) ((ScrollView) pages[i]).getChildAt(0); }

    private void showTab(int i) {
        if (curTab == 3 && i != 3) saveFields();
        if (i >= 4 && curTab < 4) backTab = curTab;
        curTab = i;
        for (int k = 0; k < 7; k++) pages[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
        nav.setVisibility(i < 4 ? View.VISIBLE : View.GONE);
        for (int k = 0; k < 4; k++) {
            boolean on = k == i;
            tabs[k].setBackground(on ? round(ACC_LIGHT, 28) : null);
            ((ImageView) tabs[k].getChildAt(0)).setColorFilter(on ? ACC : SUB);
            TextView tx = (TextView) tabs[k].getChildAt(1);
            tx.setTextColor(on ? ACC : SUB);
            tx.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (i == 2) { refreshHistory(); updateKcal(); }
        if (i == 6) updatePark();
    }

    /** 화면 맨 위: 제목 (+ 작은 글) + 왼쪽 뒤로 버튼(하위 화면) 또는 오른쪽 설정 버튼(홈) */
    private void header(LinearLayout col, String title, String sub, boolean back, boolean settingsBtn) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setMinimumHeight(dp(48));
        if (back) {
            View b = circleBtn("chev_l", "뒤로");
            b.setOnClickListener(v -> showTab(backTab));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(44), dp(44));
            bp.rightMargin = dp(12);
            h.addView(b, bp);
        }
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(title, back ? 18 : 22, TXT, true);
        tx.addView(t);
        if (sub != null) tx.addView(text(sub, 12, SUB, false));
        h.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        if (settingsBtn) {
            View s = circleBtn("gear", "설정");
            s.setOnClickListener(v -> showTab(3));
            h.addView(s, new LinearLayout.LayoutParams(dp(44), dp(44)));
        }
        col.addView(h, new LinearLayout.LayoutParams(-1, -2));
    }

    // ============================ 홈 ============================
    private LinearLayout onboard;

    private void buildHome(LinearLayout col) {
        header(col, "쟁부리 AI 안경", null, false, true);

        // 처음 쓰는 분용 안내 (API 키가 없을 때만 보임)
        onboard = card(col);
        onboard.setBackground(round(ACC_LIGHT, 20));
        onboard.addView(text("처음 설정 · 3단계, 5분", 16, ACC, true));
        onboard.addView(hint("AI가 대답하려면 무료 '제미나이 API 키'가 하나 필요해요. 키는 본인 구글 계정으로 각자 받아요."));
        stepRow(onboard, 1, "키 받으러 가기 (구글 AI 스튜디오)", this::openKeyPage);
        stepRow(onboard, 2, "복사한 키 붙여넣기", () -> {
            pasteSettings();
            if (!core.key().isEmpty()) { onboard.setVisibility(View.GONE); testKey(); showTab(3); }
        });
        stepRow(onboard, 3, "안경 대기 켜기", () -> { if (!GlassesService.running) toggleService(); });
        onboard.addView(hint("안경은 먼저 휴대폰 블루투스(또는 제조사 앱)로 연결해 두세요."));

        // 안경 상태 카드
        FrameLayout st = new FrameLayout(this);
        st.setBackground(round(CARD, 24));
        st.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(10);
        col.addView(st, sp);
        ImageView art = new ImageView(this);
        art.setImageResource(R.drawable.art_glasses);
        FrameLayout.LayoutParams ap = new FrameLayout.LayoutParams(dp(132), dp(68), Gravity.END | Gravity.TOP);
        ap.topMargin = dp(18);
        st.addView(art, ap);
        LinearLayout sc = new LinearLayout(this);
        sc.setOrientation(LinearLayout.VERTICAL);
        st.addView(sc, new FrameLayout.LayoutParams(-1, -2));
        statusConn = text("", 17, TXT, true);
        statusConn.setOnClickListener(v -> new Thread(core.ble::requestBattery).start());
        sc.addView(statusConn);
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(4), dp(130), 0);
        statusDot = new View(this);
        statusDot.setBackground(round(GREEN, 4));
        LinearLayout.LayoutParams dpp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dpp.rightMargin = dp(6);
        line.addView(statusDot, dpp);
        statusLine = text("", 13, SUB, false);
        line.addView(statusLine);
        sc.addView(line);
        LinearLayout wr = new LinearLayout(this);
        wr.setGravity(Gravity.CENTER_VERTICAL);
        wr.setPadding(0, dp(12), 0, 0);
        serviceSw = blueSwitch();
        serviceSw.setContentDescription("안경 대기");
        serviceSw.setOnClickListener(v -> toggleService());
        wr.addView(serviceSw);
        TextView wl = text("안경 AI 대기", 13, TXT, true);
        wl.setPadding(dp(10), 0, 0, 0);
        wr.addView(wl);
        sc.addView(wr);
        statusSub = text("", 12, SUB, false);
        statusSub.setPadding(0, dp(8), 0, 0);
        statusSub.setLineSpacing(0, 1.2f);
        sc.addView(statusSub);

        // 큰 버튼 2개
        LinearLayout g1 = gridRow(col);
        photoBtn = bigCell(g1, "camera", "찍고 설명", "보이는 걸 찍고 알려 줘요", true);
        photoBtn.setOnClickListener(v -> { saveFields(); core.trigger("화면 버튼"); });
        askBtn = bigCell(g1, "chat", "그냥 물어보기", "말로 바로 질문해요", false);
        askBtn.setOnClickListener(v -> { saveFields(); showTab(4); core.smartAsk("화면 버튼"); });

        // 작은 버튼 3개
        LinearLayout g2 = gridRow(col);
        shotBtn = smallCell(g2, "camera", T_ORANGE, "사진만 찍기", 76);
        shotBtn.setOnClickListener(v -> core.feature("사진만"));
        videoBtn = smallCell(g2, "video", T_BLUE, "영상 찍기", 76);
        videoLabel = (TextView) ((LinearLayout) videoBtn).getChildAt(1);
        videoBtn.setOnClickListener(v -> core.feature("영상"));
        smallCell(g2, "download", T_GREEN, "안경 파일 가져오기", 76).setOnClickListener(v -> core.feature("영상가져오기"));

        // 라이브 대화 (계속 말 주고받기)
        LinearLayout lv = card(col);
        LinearLayout lvh = new LinearLayout(this);
        lvh.setGravity(Gravity.CENTER_VERTICAL);
        lvh.addView(iconBox("live", T_PINK, 38, 20, 11), new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout lvt = new LinearLayout(this);
        lvt.setOrientation(LinearLayout.VERTICAL);
        lvt.setPadding(dp(12), 0, dp(8), 0);
        lvt.addView(text("라이브 대화", 15, TXT, true));
        lvt.addView(text("버튼 없이 계속 말 주고받기 · 끊고 말해도 돼요", 12, SUB, false));
        lvh.addView(lvt, new LinearLayout.LayoutParams(0, -2, 1f));
        liveSw = blueSwitch();
        liveSw.setContentDescription("라이브 대화");
        liveSw.setOnClickListener(v -> { saveFields(); core.feature("라이브"); });
        lvh.addView(liveSw);
        lv.addView(lvh);
        lv.addView(hint("XK 안경·USB 카메라·블루투스 사진이 되는 안경은 몇 초마다 앞을 보며 대화해요. 그 밖의 안경은 시작할 때 한 장 찍고 목소리로 대화해요. 끝내려면 안경 버튼이나 \"그만\"."));
        sw(lv, "말 끝나면 바로 대답 (조용해지면 바로 AI가 대답해요)", "liveLocalVad", true);
        sw(lv, "요금 아끼기 (말할 때만 소리·화면 보내기)", "liveSaver", true);
        sw(lv, "저렴한 모델 (글자로 대답 → 휴대폰이 읽어 줌 · 훨씬 쌈)", "liveCheap", false);
        sw(lv, "안경 AI 버튼 누르면 바로 실시간 대화 (S1Pro 계열 안경 · 한 번 더 누르면 끝)", "btnLive", true);
        sw(lv, "안경 블루투스 마이크 (통화 연결 없이 안경 소리를 바로 받음 · 음악 안 끊김)", "bleMic", true);
        sw(lv, "블루투스로 앞 화면 보기 (와이파이 전환 없이 작은 사진으로 대화 중에도 봄)", "blePhoto", true);
        LinearLayout lvc = new LinearLayout(this);
        lvc.setPadding(0, dp(4), 0, dp(4));
        TextView vBtn = chip(lvc, "live", "목소리: " + GlassesLive.VOICE_NAMES[Math.max(0, java.util.Arrays.asList(GlassesLive.VOICE_IDS).indexOf(core.prefs.getString("liveVoice", "")))]);
        vBtn.setOnClickListener(v -> new android.app.AlertDialog.Builder(this).setTitle("라이브 AI 목소리")
                .setSingleChoiceItems(GlassesLive.VOICE_NAMES, Math.max(0, java.util.Arrays.asList(GlassesLive.VOICE_IDS).indexOf(core.prefs.getString("liveVoice", ""))), (d, which) -> {
                    core.prefs.edit().putString("liveVoice", GlassesLive.VOICE_IDS[which]).apply();
                    vBtn.setText("목소리: " + GlassesLive.VOICE_NAMES[which]);
                    d.dismiss();
                    toast("다음 라이브부터 바뀌어요");
                }).show());
        TextView sBtn = chip(lvc, null, "주변: " + GlassesLive.SENS_NAMES[core.prefs.getInt("liveSens", 1)]);
        sBtn.setOnClickListener(v -> new android.app.AlertDialog.Builder(this).setTitle("주변 소음 (말소리 판단 기준)")
                .setSingleChoiceItems(GlassesLive.SENS_NAMES, core.prefs.getInt("liveSens", 1), (d, which) -> {
                    core.prefs.edit().putInt("liveSens", which).apply();
                    sBtn.setText("주변: " + GlassesLive.SENS_NAMES[which]);
                    d.dismiss();
                }).show());
        lv.addView(lvc);

        // AI 대답
        LinearLayout ac = card(col);
        LinearLayout ah = new LinearLayout(this);
        ah.setGravity(Gravity.CENTER_VERTICAL);
        ah.addView(aiBadge(28), new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView at = text("AI 대답", 14, TXT, true);
        at.setPadding(dp(8), 0, 0, 0);
        ah.addView(at);
        ac.addView(ah);
        answer = text("", 15, BODY, false);
        answer.setPadding(0, dp(10), 0, dp(4));
        answer.setTextIsSelectable(true);
        answer.setLineSpacing(0, 1.3f);
        ac.addView(answer);
        photo = new ImageView(this);
        photo.setAdjustViewBounds(true);
        photo.setPadding(0, dp(8), 0, 0);
        ac.addView(photo, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout ar = new LinearLayout(this);
        ar.setPadding(0, dp(10), 0, 0);
        ac.addView(ar);
        chip(ar, "replay", "다시 듣기").setOnClickListener(v -> core.replay());
        againBtn = chip(ar, "mic", "다시 묻기");
        againBtn.setOnClickListener(v -> { saveFields(); core.askAgain(); });
        chip(ar, "stop", "멈추기").setOnClickListener(v -> stopAll());

        LinearLayout hc = card(col);
        hc.addView(text("이렇게 불러 보세요", 12, SUB, false));
        TextView ex = text("\"쟁부리야, 이거 몇 칼로리야?\"", 15, TXT, true);
        ex.setPadding(0, dp(4), 0, 0);
        hc.addView(ex);
        hc.addView(hint("\"냉장고 보고 뭐 해 먹지?\" · \"서울역 가는 길 알려 줘\" · \"주차했어\" → \"내 차 어디 있어?\" · \"영어 통역해 줘\""));
    }

    private void stopAll() {
        core.stopSpeaking();
        if (core.features.meetingOn) core.features.stopMeeting();
        if (core.interp.running) core.interp.stop();
    }

    private void openKeyPage() {
        try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://aistudio.google.com/apikey"))); }
        catch (Exception e) { toast("인터넷 브라우저를 열지 못했어요"); }
    }

    /** 모드 이름 → 번호 */
    private static int mi(String name) { return java.util.Arrays.asList(AppCore.MODE_NAMES).indexOf(name); }

    // ============================ 기능 ============================
    private void buildFeatures(LinearLayout col) {
        header(col, "기능", "말로 부르거나 눌러서 써요", false, false);

        col.addView(groupTitle("재미 · 사진 보고 알려 줘요"));
        LinearLayout r1 = gridRow(col);
        feat(r1, "flame", T_ORANGE, "칼로리 경찰", () -> core.trigger("기능 카드", AppCore.M_KCAL));
        feat(r1, "fridge", T_TEAL, "냉장고 셰프", () -> core.trigger("기능 카드", AppCore.M_CHEF));
        feat(r1, "shirt", T_PINK, "코디 평가", () -> core.trigger("기능 카드", AppCore.M_STYLE));
        LinearLayout r2 = gridRow(col);
        feat(r2, "tag", T_GREEN, "가격 감별사", () -> core.trigger("기능 카드", AppCore.M_PRICE));
        feat(r2, "paw", T_PURPLE, "동물 속마음", () -> core.trigger("기능 카드", AppCore.M_PET));
        feat(r2, "microscope", T_BLUE, "AI 현미경", () -> core.trigger("기능 카드", AppCore.M_MICRO));
        LinearLayout r3 = gridRow(col);
        feat(r3, "check", T_TEAL, "팩트 체크", () -> core.feature("팩트"));
        feat(r3, "pencil", T_ORANGE, "문제 풀이", () -> core.trigger("기능 카드", 2));
        feat(r3, "menu", T_PINK, "메뉴판 번역", () -> core.trigger("기능 카드", 1));

        col.addView(groupTitle("생활 · 돌아다니며 써요"));
        LinearLayout r7 = gridRow(col);
        feat(r7, "map", T_BLUE, "여행 가이드", () -> core.trigger("기능 카드", mi("여행 가이드")));
        feat(r7, "leaf", T_GREEN, "자연 도감", () -> core.trigger("기능 카드", mi("자연 도감")));
        feat(r7, "tag", T_ORANGE, "장보기 성분", () -> core.trigger("기능 카드", mi("장보기 성분")));
        LinearLayout r8 = gridRow(col);
        feat(r8, "book", T_PINK, "읽어 주기", () -> core.trigger("기능 카드", mi("읽어 주기")));
        feat(r8, "pencil", T_TEAL, "영수증 가계부", () -> core.trigger("기능 카드", mi("영수증 가계부")));
        feat(r8, "microscope", T_PURPLE, "고장 도우미", () -> core.trigger("기능 카드", mi("고장 도우미")));
        LinearLayout r9 = gridRow(col);
        feat(r9, "eye", T_BLUE, "눈 대신 보기", () -> core.trigger("기능 카드", mi("눈 대신 보기")));
        feat(r9, "sparkle", T_ORANGE, "보물찾기 게임", () -> core.trigger("기능 카드", mi("보물찾기 게임")));
        feat(r9, "chat", T_GREEN, "라이브 대화", () -> core.feature("라이브"));

        col.addView(groupTitle("이동"));
        LinearLayout r4 = gridRow(col);
        smallCell(r4, "map", T_BLUE, "길안내", 76).setOnClickListener(v -> showTab(6));
        smallCell(r4, "pin", T_ORANGE, "주변 맛집", 76).setOnClickListener(v -> { showTab(0); core.runTask("주변 맛집", () -> core.features.nearby("맛집"), false); });
        smallCell(r4, "parking", T_GREEN, "주차 기억", 76).setOnClickListener(v -> showTab(6));
        smallCell(r4, "drive", T_PURPLE, "운전 도우미", 76).setOnClickListener(v -> showTab(6));

        col.addView(groupTitle("대화 · 소리"));
        LinearLayout r5 = gridRow(col);
        smallCell(r5, "globe", T_BLUE, "대화 통역", 70).setOnClickListener(v -> { showTab(5); transSeg.select(0); });
        smallCell(r5, "ear", T_TEAL, "듣기 통역", 70).setOnClickListener(v -> { showTab(5); transSeg.select(1); });
        smallCell(r5, "meeting", T_ORANGE, "회의 기록", 70).setOnClickListener(v -> { showTab(5); transSeg.select(2); });

        col.addView(groupTitle("기록"));
        LinearLayout r6 = gridRow(col);
        feat(r6, "book", T_PINK, "오늘 일기", () -> core.feature("일기"));
        smallCell(r6, "flame", T_ORANGE, "음식 기록", 70).setOnClickListener(v -> showTab(2));
        View up = smallCell(r6, "upload", T_GREEN, "드라이브 업로드", 70);
        up.setOnClickListener(v -> { showTab(3); toast("설정 → 드라이브 업로드에서 켜고 끌 수 있어요"); });
        if (!BuildConfig.FULL) up.setVisibility(View.INVISIBLE);

        LinearLayout nc = card(col);
        nc.addView(hint("• 모든 기능은 \"쟁부리야\"로도 부를 수 있어요.\n"
                + "• 칼로리·가격은 사진을 보고 짐작하는 값이에요. 정확하지 않을 수 있어요.\n"
                + "• 회의 기록은 내가 참여한 대화에서만, 참석자에게 알리고 써 주세요.\n"
                + "• 길안내 음성은 네이버(구글) 지도가 안경 스피커로 들려줘요."));
    }

    private void feat(LinearLayout row, String ic, int[] tone, String name, Runnable r) {
        View t = smallCell(row, ic, tone, name, 70);
        t.setOnClickListener(v -> { saveFields(); showTab(0); r.run(); });
    }

    private void updateKcal() {
        if (kcalView == null) return;
        int c = core.features.kcalCount();
        kcalView.setText(c == 0 ? "아직 없음" : String.format("%,d", core.features.kcalTotal()) + " kcal · " + c + "번");
    }

    // ============================ 기록 ============================
    private void buildHistory(LinearLayout col) {
        header(col, "기록", null, false, false);

        LinearLayout dc = card(col);
        cardHead(dc, "book", T_PINK, "오늘 일기", "오늘 대화와 음식으로 일기를 써요 · 블로그 초안");
        primaryBtn(dc, "\"오늘 일기 써 줘\"").setOnClickListener(v -> { showTab(0); core.feature("일기"); });

        LinearLayout kc = card(col);
        cardHead(kc, "flame", T_ORANGE, "오늘 먹은 음식", "칼로리 경찰이 찍을 때마다 기록해요");
        LinearLayout kr = new LinearLayout(this);
        kr.setGravity(Gravity.CENTER_VERTICAL);
        kr.setPadding(0, dp(10), 0, 0);
        kr.addView(text("합계", 13, SUB, false));
        kcalView = text("", 17, TXT, true);
        kcalView.setPadding(dp(10), 0, 0, 0);
        kr.addView(kcalView, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView reset = pill("초기화", CARD2, SUB);
        reset.setOnClickListener(v -> { core.features.resetKcal(); updateKcal(); });
        kr.addView(reset);
        kc.addView(kr);

        LinearLayout gc = card(col);
        cardHead(gc, "glasses", T_BLUE, "안경 속 사진 · 영상", "휴대폰 갤러리로 가져와요");
        LinearLayout gr = new LinearLayout(this);
        gr.setPadding(0, dp(10), 0, 0);
        gc.addView(gr);
        chip(gr, "video", "영상 가져오기").setOnClickListener(v -> { showTab(0); core.feature("영상가져오기"); });
        if (BuildConfig.FULL) chip(gr, "upload", "안경 파일 전부 올리기").setOnClickListener(v -> { saveFields(); core.syncAllToDrive(); });
        if (BuildConfig.FULL) sw(gc, "자동으로 드라이브에 올리기 ('안경 촬영' 폴더 · 블로그·쇼츠용)", "autoUpload", true);

        col.addView(groupTitle("지난 기록"));
        historyList = new LinearLayout(this);
        historyList.setOrientation(LinearLayout.VERTICAL);
        col.addView(historyList);
    }

    private void refreshHistory() {
        if (historyList == null) return;
        historyList.removeAllViews();
        List<History.Entry> list = History.list(this, 40);
        if (list.isEmpty()) { historyList.addView(hint("아직 기록이 없어요")); return; }
        for (History.Entry e : list) {
            LinearLayout item = new LinearLayout(this);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(12), dp(12), dp(14), dp(12));
            item.setBackground(press(CARD, 20));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(8);
            if (e.photo != null) {
                ImageView th = new ImageView(this);
                th.setScaleType(ImageView.ScaleType.CENTER_CROP);
                th.setClipToOutline(true);
                th.setBackground(round(CARD2, 14));
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 16;
                th.setImageBitmap(BitmapFactory.decodeFile(e.photo.getAbsolutePath(), o));
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(56), dp(56));
                tp.rightMargin = dp(12);
                item.addView(th, tp);
            } else {
                View ib = iconBox("chat", T_PURPLE, 44, 22, 14);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(44), dp(44));
                tp.rightMargin = dp(12);
                item.addView(ib, tp);
            }
            LinearLayout tx = new LinearLayout(this);
            tx.setOrientation(LinearLayout.VERTICAL);
            tx.addView(text(e.mode + " · " + e.time, 12, SUB, true));
            String a = e.answer.length() > 70 ? e.answer.substring(0, 70) + "…" : e.answer;
            String q = e.question == null || e.question.isEmpty() ? "" : "Q. " + e.question + "\n";
            TextView body = text(q + a, 14, TXT, false);
            body.setPadding(0, dp(3), 0, 0);
            tx.addView(body);
            item.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
            item.addView(icon("chev_r", SUB, 18), new LinearLayout.LayoutParams(dp(18), dp(18)));
            item.setOnClickListener(v -> {
                answer.setText(e.answer);
                core.lastAnswer = e.answer;
                if (e.photo != null) {
                    photo.setImageBitmap(BitmapFactory.decodeFile(e.photo.getAbsolutePath()));
                    try { core.lastJpeg = java.nio.file.Files.readAllBytes(e.photo.toPath()); } catch (Exception ignored) { }
                } else photo.setImageDrawable(null);
                showTab(0);
                pages[0].post(() -> ((ScrollView) pages[0]).smoothScrollTo(0, ((View) answer.getParent()).getTop()));
            });
            historyList.addView(item, lp);
        }
    }

    // ============================ 그냥 물어보기 (대화 화면) ============================
    private TextView lastAiBubble;
    private String lastAiText = "";
    private long lastAiAt;

    private View buildChatPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BG);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(dp(20), dp(16), dp(20), 0);
        header(top, "그냥 물어보기", "대답 뒤에도 이어서 대화해요", true, false);
        page.addView(top);
        chatScroll = new ScrollView(this);
        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.setPadding(dp(20), dp(8), dp(20), dp(12));
        TextView today = text("오늘", 12, SUB, false);
        today.setGravity(Gravity.CENTER);
        chatList.addView(today, new LinearLayout.LayoutParams(-1, -2));
        chatScroll.addView(chatList);
        page.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(20), dp(10), dp(20), dp(24));
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout quick = new LinearLayout(this);
        hs.addView(quick);
        quickChip(quick, "여기 어디야?", () -> core.feature("위치"));
        quickChip(quick, "오늘 옷 어때?", () -> core.trigger("대화 화면", AppCore.M_STYLE));
        quickChip(quick, "방금 그 말 사실이야?", () -> core.feature("팩트"));
        quickChip(quick, "이거 몇 칼로리야?", () -> core.trigger("대화 화면", AppCore.M_KCAL));
        bottom.addView(hs);
        LinearLayout in = new LinearLayout(this);
        in.setGravity(Gravity.CENTER_VERTICAL);
        in.setPadding(0, dp(12), 0, 0);
        View cam = circleBtn("camera", "찍고 묻기");
        ((ImageView) ((FrameLayout) cam).getChildAt(0)).setColorFilter(T_ORANGE[1]);
        cam.setOnClickListener(v -> { saveFields(); core.trigger("대화 화면"); });
        in.addView(cam, new LinearLayout.LayoutParams(dp(48), dp(48)));
        chatEdit = new EditText(this);
        chatEdit.setSingleLine();
        chatEdit.setHint("AI에게 할 말을 적어 주세요");
        chatEdit.setHintTextColor(SUB);
        chatEdit.setTextColor(TXT);
        chatEdit.setTextSize(15);
        chatEdit.setPadding(dp(16), 0, dp(16), 0);
        chatEdit.setBackground(round(CARD, 24));
        chatEdit.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        chatEdit.setOnEditorActionListener((v, a, e) -> { sendChat(); return true; });
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(0, dp(48), 1f);
        ep.setMargins(dp(10), 0, dp(10), 0);
        in.addView(chatEdit, ep);
        FrameLayout mic = new FrameLayout(this);
        mic.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_PRESS), round(ACC, 28), null));
        mic.setContentDescription("말로 묻기");
        ImageView mi = icon("mic", 0xFFFFFFFF, 24);
        mic.addView(mi, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        mic.setOnClickListener(v -> {
            String t = chatEdit.getText().toString().trim();
            if (!t.isEmpty()) { sendChat(); return; }
            saveFields(); core.smartAsk("대화 화면");
        });
        in.addView(mic, new LinearLayout.LayoutParams(dp(56), dp(56)));
        bottom.addView(in);
        page.addView(bottom);
        return page;
    }

    private void sendChat() {
        String t = chatEdit.getText().toString().trim();
        if (t.isEmpty()) return;
        chatEdit.setText("");
        addUserBubble(t);
        saveFields();
        core.smartAsk("대화 화면", t);
    }

    private void quickChip(LinearLayout row, String s, Runnable r) {
        TextView t = text(s, 13, TXT, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable g = round(CARD, 17);
        g.setStroke(dp(1), LINE);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_LIGHT), g, null));
        t.setOnClickListener(v -> { addUserBubble(s); saveFields(); r.run(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
        lp.rightMargin = dp(8);
        row.addView(t, lp);
    }

    private void addUserBubble(String s) {
        TextView b = text(s, 15, 0xFFFFFFFF, false);
        b.setLineSpacing(0, 1.25f);
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable g = new GradientDrawable();
        g.setColor(ACC);
        float r = dp(18);
        g.setCornerRadii(new float[]{r, r, r, r, dp(4), dp(4), r, r});
        b.setBackground(g);
        b.setMaxWidth(dp(270));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.END;
        lp.topMargin = dp(10);
        chatList.addView(b, lp);
        lastAiBubble = null;
        scrollChat();
    }

    private void addAiBubble(String s) {
        LinearLayout row = new LinearLayout(this);
        row.addView(aiBadge(30), new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView b = text(s, 15, TXT, false);
        b.setLineSpacing(0, 1.3f);
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        b.setTextIsSelectable(true);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        float r = dp(18);
        g.setCornerRadii(new float[]{r, r, r, r, r, r, dp(4), dp(4)});
        b.setBackground(g);
        b.setMaxWidth(dp(290));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.leftMargin = dp(8);
        row.addView(b, bp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(10);
        chatList.addView(row, lp);
        lastAiBubble = b;
        scrollChat();
    }

    private void addPhotoBubble(Bitmap bmp) {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setClipToOutline(true);
        iv.setBackground(round(0xFFD7DDE7, 18));
        iv.setImageBitmap(bmp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(170), dp(112));
        lp.gravity = Gravity.END;
        lp.topMargin = dp(10);
        chatList.addView(iv, lp);
        lastAiBubble = null;
        scrollChat();
    }

    private void scrollChat() {
        while (chatList.getChildCount() > 61) chatList.removeViewAt(1);
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    /** AI 대답이 오면 대화 화면에도 (같은 대답이 이어서 늘어나면 같은 말풍선을 고침) */
    private void chatAnswer(String s) {
        if (s == null || s.trim().isEmpty()) return;
        long now = System.currentTimeMillis();
        if (lastAiBubble != null && now - lastAiAt < 30000 && (s.startsWith(lastAiText) || lastAiText.startsWith(s))) lastAiBubble.setText(s);
        else if (!s.equals(lastAiText)) addAiBubble(s);
        lastAiText = s;
        lastAiAt = now;
    }

    // ============================ 통역 · 회의 ============================
    private Seg transSeg;

    private void buildTranslate(LinearLayout col) {
        header(col, "통역 · 기록", null, true, false);
        LinearLayout[] panes = new LinearLayout[3];
        for (int i = 0; i < 3; i++) { panes[i] = new LinearLayout(this); panes[i].setOrientation(LinearLayout.VERTICAL); }
        transSeg = new Seg(col, new String[]{"대화 통역", "듣기 통역", "회의 기록"}, i -> { for (int k = 0; k < 3; k++) panes[k].setVisibility(k == i ? View.VISIBLE : View.GONE); });
        for (LinearLayout p : panes) col.addView(p, new LinearLayout.LayoutParams(-1, -2));

        // 대화 통역
        LinearLayout c1 = card(panes[0]);
        c1.addView(text("상대방 언어", 15, TXT, true));
        c1.addView(hint("'자동'이면 상대방 언어를 알아서 알아내요."));
        langChips = new Chips(c1, Interpreter.LANG_NAMES, 4, i -> core.prefs.edit().putString("interpLang", Interpreter.LANG_NAMES[i]).apply());
        LinearLayout c2 = card(panes[0]);
        speakerBox = sw(c2, "내 말 번역은 휴대폰 스피커로 크게", "interpSpeaker", true);
        suggestBox = sw(c2, "'추천 대답'도 알려 주기 (상대에게 바로 할 짧은 대답)", "interpSuggest", false);
        interpMicBox = sw(c2, "통역 때 안경 마이크 사용 (TV·상대방 소리는 휴대폰이 더 좋아요)", "interpGlassesMic", false);
        c2.addView(label("마이크 소리 키우기"));
        String[] gn = {"1배", "2배", "3배", "4배"};
        gainChips = new Chips(c2, gn, 4, i -> core.prefs.edit().putFloat("micGain", GAINS[i]).apply());
        convoBtn = primaryBtn(panes[0], "대화 통역 시작");
        convoLabel = (TextView) convoBtn;
        convoBtn.setOnClickListener(v -> { saveFields(); if (core.interp.running) core.interp.stop(); else core.interp.start(false); });

        // 수동 통역: 내가 버튼으로 끊기
        LinearLayout mc = card(panes[0]);
        mc.addView(text("✋ 수동 통역 (내가 버튼으로 끊기)", 15, TXT, true));
        mc.addView(hint("외국인이 말하기 전에 [상대 말]을 누르고, 다 말하면 다시 누르세요 → 한국어로 들려줘요. 내가 말할 땐 [내 말] → 외국어로 휴대폰 스피커에서 말해요. 듣는 중에 반대 버튼을 누르면 지금까지를 번역하고 바로 넘어가요."));
        manualFBtn = primaryBtn(mc, "🌍 상대 말 듣기");
        manualFBtn.setOnClickListener(v -> manualInterp(true));
        manualKBtn = primaryBtn(mc, "🇰🇷 내 말 듣기");
        manualKBtn.setOnClickListener(v -> manualInterp(false));

        // 듣기 통역
        LinearLayout l1 = card(panes[1]);
        cardHead(l1, "ear", T_TEAL, "뉴스, 강의처럼 길게 듣는 말을 통역해요", "계속 듣고 한국어로 들려줘요");
        summaryBox = sw(l1, "요약해서 듣기 (핵심만 짧게 전해요)", "interpSummary", false);
        liveBox = sw(l1, "실시간 모드 (안 되면 자동으로 기존 방식)", "liveMode", true);
        sw(l1, "바로바로 번역 (긴 말도 2~5초마다 끊어서 번역 · 원문도 같이 보여 줌)", "liveChunk", true);
        sw(l1, "구글 클라우드 실시간 받아쓰기 (듣기 통역 · 번역 전용 엔진이라 가장 빨라요 · 안 되면 자동으로 제미나이)", "cloudInterp", true);
        sw(l1, "말 없이 자막만 (읽어 주지 않고 글자만 · 말하는 도중에도 한국어가 바로바로 바뀌어서 가장 빨라요)", "trSilent", false);
        sw(l1, "큰 자막 화면 (시작하면 위에는 원문, 아래는 한국어로 크게 · 원문 숨기기 가능)", "subsAuto", true);
        LinearLayout gcRow = new LinearLayout(this);
        gcRow.setPadding(0, dp(4), 0, dp(4));
        TextView gcSrc = chip(gcRow, "ear", "듣는 언어: " + CloudInterp.srcName(core.prefs));
        gcSrc.setOnClickListener(v -> {
            int gsel = Math.max(0, java.util.Arrays.asList(CloudInterp.SRC_CODES).indexOf(core.prefs.getString("cloudSrc", "en-US")));
            new android.app.AlertDialog.Builder(this).setTitle("듣는 언어 (구글 클라우드)")
                    .setSingleChoiceItems(CloudInterp.SRC_NAMES, gsel, (d, which) -> {
                        core.prefs.edit().putString("cloudSrc", CloudInterp.SRC_CODES[which]).apply();
                        gcSrc.setText("듣는 언어: " + CloudInterp.SRC_NAMES[which]);
                        d.dismiss();
                    }).show();
        });
        l1.addView(gcRow);
        android.widget.EditText gcKey = edit(l1);
        gcKey.setHint("구글 클라우드 키 (비우면 제미나이 키를 같이 써요)");
        gcKey.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        gcKey.setText(core.prefs.getString("gcKey", ""));
        gcKey.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) { core.prefs.edit().putString("gcKey", s.toString().replaceAll("\\s", "")).apply(); }
        });
        listenBtn = primaryBtn(panes[1], "듣기 통역 시작");
        listenLabel = (TextView) listenBtn;
        listenBtn.setOnClickListener(v -> { saveFields(); if (core.interp.running) core.interp.stop(); else core.interp.start(true); });
        TextView subsBtn = text("📺 큰 자막 화면 열기", 14, ACC, true);
        subsBtn.setGravity(Gravity.CENTER);
        subsBtn.setPadding(0, dp(10), 0, dp(4));
        subsBtn.setOnClickListener(v -> Subs.open(this));
        panes[1].addView(subsBtn);

        // 회의 기록
        LinearLayout m1 = card(panes[2]);
        cardHead(m1, "meeting", T_ORANGE, "휴대폰 마이크로 1분마다 받아써요", "끝내면 귀로 들을 요약을 만들어요");
        m1.addView(hint("요약에는 결론 한 문장, 할 일(누가·무엇을, 최대 3개), 중요한 숫자·날짜가 들어가요.\n내가 참여한 대화에서만, 참석자에게 알리고 써 주세요."));
        meetBtn = primaryBtn(panes[2], "회의 기록 시작");
        meetLabel = (TextView) meetBtn;
        meetBtn.setOnClickListener(v -> core.feature("회의"));

        // 공통: 결과
        LinearLayout rc = card(col);
        rc.addView(text("통역·받아쓰기 내용", 13, SUB, true));
        transView = text("시작하면 여기에 이어서 나와요", 15, BODY, false);
        transView.setPadding(0, dp(8), 0, 0);
        transView.setLineSpacing(0, 1.3f);
        transView.setTextIsSelectable(true);
        rc.addView(transView);
        TextView h = hint("\"쟁부리야, 영어 통역해 줘\"라고 불러도 돼요. 끝낼 땐 같은 버튼이나 안경 버튼.");
        h.setGravity(Gravity.CENTER);
        col.addView(h);
        transSeg.select(0);
    }

    // ============================ 이동 ============================
    private void buildMove(LinearLayout col) {
        header(col, "이동", null, true, false);
        LinearLayout nv = card(col);
        cardHead(nv, "map", T_BLUE, "길안내", null);
        destEdit = edit(nv);
        destEdit.setHint("목적지 (예: 서울역)");
        ((LinearLayout.LayoutParams) destEdit.getLayoutParams()).topMargin = dp(10);
        String[] hows = {"도보", "대중교통", "자동차"};
        howChips = new Chips(nv, hows, 3, i -> core.prefs.edit().putInt("navHow", i).apply());
        howChips.select(core.prefs.getInt("navHow", 0), false);
        nv.addView(label("지도 앱"));
        String[] maps = {"네이버 지도", "구글 지도"};
        mapChips = new Chips(nv, maps, 2, i -> core.prefs.edit().putString("mapApp", maps[i]).apply());
        primaryBtn(nv, "길안내 시작").setOnClickListener(v -> {
            String d = destEdit.getText().toString().trim();
            showTab(0);
            if (d.isEmpty()) { core.feature("길안내"); return; }
            String how = hows[Math.max(0, core.prefs.getInt("navHow", 0))];
            core.runTask("길안내", () -> core.features.navigate(d, how), false);
        });
        nv.addView(hint("목적지를 비우고 누르면 말로 물어봐요. 네이버 도보·대중교통은 지도에서 '안내 시작'을 한 번 눌러 주세요."));

        LinearLayout pk = card(col);
        cardHead(pk, "parking", T_GREEN, "주차 기억", null);
        parkInfo = text("", 13, SUB, false);
        parkInfo.setPadding(0, dp(6), 0, 0);
        pk.addView(parkInfo);
        LinearLayout pr = new LinearLayout(this);
        pr.setPadding(0, dp(10), 0, 0);
        pk.addView(pr);
        chip(pr, "parking", "주차했어").setOnClickListener(v -> { showTab(0); core.feature("주차"); });
        chip(pr, "car", "내 차 찾기").setOnClickListener(v -> { showTab(0); core.feature("내차"); });

        LinearLayout dr = card(col);
        LinearLayout drh = new LinearLayout(this);
        drh.setGravity(Gravity.CENTER_VERTICAL);
        drh.addView(iconBox("drive", T_PURPLE, 38, 20, 11), new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout dt = new LinearLayout(this);
        dt.setOrientation(LinearLayout.VERTICAL);
        dt.setPadding(dp(12), 0, dp(8), 0);
        dt.addView(text("운전 도우미", 15, TXT, true));
        dt.addView(text("신호 바뀜 · 앞차 출발 알림 (USB 카메라)", 12, SUB, false));
        drh.addView(dt, new LinearLayout.LayoutParams(0, -2, 1f));
        driveSw = blueSwitch();
        driveSw.setContentDescription("운전 도우미");
        driveSw.setOnClickListener(v -> core.feature("운전"));
        drh.addView(driveSw);
        dr.addView(drh);
        dr.addView(hint("운전 도우미는 알림만 줘요. 판단은 직접 해 주세요."));

        LinearLayout lr = gridRow(col);
        smallCell(lr, "locate", T_BLUE, "내 위치", 70).setOnClickListener(v -> { showTab(0); core.feature("위치"); });
        smallCell(lr, "pin", T_ORANGE, "주변 맛집", 70).setOnClickListener(v -> { showTab(0); core.runTask("주변 맛집", () -> core.features.nearby("맛집"), false); });
    }

    private void updatePark() {
        if (parkInfo == null) return;
        String t = core.prefs.getString("parkTime", ""), n = core.prefs.getString("parkNote", "");
        parkInfo.setText(t.isEmpty() ? "기억한 주차 위치가 없어요" : "마지막 위치 · " + t + (n.isEmpty() ? "" : " · " + n));
    }

    // ============================ 설정 ============================
    private void buildSettings(LinearLayout col) {
        header(col, "설정", null, false, false);

        // 처음 설정 3단계
        LinearLayout su = card(col);
        su.addView(text("처음 설정 · 3단계, 5분", 15, TXT, true));
        stepRow(su, 1, "키 받으러 가기 (구글 AI 스튜디오)", this::openKeyPage);
        stepRow(su, 2, "복사한 키 붙여넣기", () -> { pasteSettings(); if (!core.key().isEmpty()) testKey(); });
        stepRow(su, 3, "안경 대기 켜기", () -> { if (!GlassesService.running) toggleService(); else toast("이미 대기 중이에요"); });

        // 안경
        LinearLayout s2 = fold(col, "glasses", T_BLUE, "사용할 안경", "자동 (S1Pro / M88 / AG66 / XK)", false);
        s2.addView(hint("페어링된 S1Pro / M88 / AG66 중에서 고르세요. XK two mini 는 아래 '주변 XK 안경 찾기'로 찾아요."));
        glassesGroup = new RadioGroup(this);
        s2.addView(glassesGroup);
        softBtn(s2, "목록 새로고침").setOnClickListener(v -> refreshGlasses());
        softBtn(s2, "주변 XK 안경 찾기").setOnClickListener(v -> {
            toast("주변 안경 찾는 중… (안경을 켜 두세요)");
            new Thread(() -> {
                java.util.List<String[]> l = core.ble.scanXk(8);
                runOnUiThread(() -> {
                    scanned.clear(); scanned.addAll(l);
                    refreshGlasses();
                    toast(l.isEmpty() ? "XK 안경을 찾지 못했어요. 안경을 켜고 원래 앱(AIXcore) 연결은 끊어 주세요" : "XK 안경 " + l.size() + "개 찾음 → 골라 주세요");
                });
            }).start();
        });
        softBtn(s2, "화면 꺼져도 지도 바로 열기 (다른 앱 위에 표시 허용)").setOnClickListener(v -> askOverlay());

        // 자주 바꾸는 스위치
        LinearLayout q = card(col);
        wakeBox = sw(q, "말로 부르기 \"쟁부리야\"", "wakeOn", false);
        wakeBox.setOnCheckedChangeListener((v, on) -> {
            core.prefs.edit().putBoolean("wakeOn", on).apply();
            if (GlassesService.running) { if (on) core.wakeWord.start(); else core.wakeWord.stop(); }
        });
        glassesMicBox = sw(q, "안경 마이크 사용 (끄면 휴대폰 마이크)", "glassesMic", true);
        smartBox = sw(q, "안경 버튼 = 그냥 물어보기 (끄면 바로 찍고 설명)", "buttonSmart", true);
        linkRow(q, "화면 꺼져도 동작", "배터리 제한 해제", this::askBatteryExemption);

        // 반지 리모컨
        LinearLayout sr = fold(col, "drive", T_PURPLE, "블루투스 리모컨 (반지)", null, false);
        if (!BuildConfig.FULL) ((View) sr.getParent()).setVisibility(View.GONE);
        sr.addView(hint("① 리모컨을 휴대폰과 블루투스로 연결하세요.\n② 아래 '접근성에서 켜기' → '쟁부리 리모컨'을 켜세요 (화면이 꺼져도 버튼을 받아요).\n③ 버튼마다 '배우기'를 누르고 리모컨 버튼을 한 번 누르세요.\n④ 오른쪽 동작을 눌러 원하는 기능을 고르세요."));
        remoteStatus = text("", 14, TXT, true);
        remoteStatus.setPadding(0, dp(8), 0, 0);
        sr.addView(remoteStatus);
        softBtn(sr, "접근성에서 '쟁부리 리모컨' 켜기").setOnClickListener(v -> {
            try { startActivity(new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); toast("설치된 앱 → '쟁부리 리모컨'을 켜 주세요"); }
            catch (Exception e) { toast("접근성 설정을 열지 못했어요"); }
        });
        sw(sr, "리모컨으로 앱 조작하기", "remoteOn", true).setOnCheckedChangeListener((v, on) -> {
            core.prefs.edit().putBoolean("remoteOn", on).apply();
            RemoteService r = RemoteService.inst; if (r != null && RemoteService.running) r.applyMouse();
        });
        CompoundButton mouseSw = sw(sr, "커서 방식 리모컨 받기 (BLE-M3 등, 안드로이드 14 이상)", "remoteMouse", true);
        mouseSw.setOnCheckedChangeListener((v, on) -> {
            core.prefs.edit().putBoolean("remoteMouse", on).apply();
            RemoteService r = RemoteService.inst; if (r != null && RemoteService.running) r.applyMouse();
        });
        sr.addView(hint("※ 켜 두면 리모컨 커서가 움직이지 않고 버튼으로 동작해요. 커서가 필요하면 끄세요."));
        signalView = text("들어온 신호: (리모컨 버튼을 눌러 보세요)", 13, ACC, true);
        signalView.setPadding(0, dp(10), 0, dp(4));
        sr.addView(signalView);
        for (int i = 0; i < RemoteKeys.SLOTS.length; i++) {
            final int slot = i;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, 0);
            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.addView(text(RemoteKeys.SLOTS[i], 15, TXT, true));
            slotCode[i] = text("", 12, SUB, false);
            info.addView(slotCode[i]);
            row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView learn = pill("배우기", CARD2, TXT);
            learn.setOnClickListener(v -> {
                RemoteKeys.learnSlot = slot;
                slotCode[slot].setText("지금 리모컨 버튼을 누르세요…");
                slotCode[slot].setTextColor(ACC);
            });
            row.addView(learn);
            slotAct[i] = pill("", ACC_LIGHT, ACC);
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-2, -2);
            ap.leftMargin = dp(8);
            slotAct[i].setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                    .setTitle(RemoteKeys.SLOTS[slot] + " 버튼 동작")
                    .setItems(RemoteKeys.ACTIONS, (d, which) -> { RemoteKeys.setAct(core, slot, which); updateRemote(); })
                    .show());
            row.addView(slotAct[i], ap);
            sr.addView(row);
        }
        RemoteKeys.listener = (slot, code) -> runOnUiThread(() -> { updateRemote(); toast(RemoteKeys.SLOTS[slot] + " = " + RemoteKeys.codeName(code)); });

        // 읽는 속도 · 대화
        LinearLayout s4 = fold(col, "chat", T_PURPLE, "읽는 속도 · 대화", null, false);
        s4.addView(label("읽는 속도"));
        rateChips = new Chips(s4, RATE_NAMES, 4, i -> core.prefs.edit().putFloat("rate", RATES[i]).apply());
        smartFollowBox = sw(s4, "대답 뒤 이어서 계속 대화", "smartFollow", true);
        voiceBox = sw(s4, "'찍고 설명' 때도 말로 질문하기", "voice", false);
        followBox = sw(s4, "'찍고 설명' 뒤에도 이어서 대화", "followUp", false);
        geminiEarBox = sw(s4, "Gemini가 목소리를 직접 듣기 (추천)", "geminiListen", true);
        galleryBox = sw(s4, "찍은 사진을 갤러리에도 저장", "gallery", true);
        sw(s4, "영상 녹화가 끝나면 휴대폰 갤러리로 가져오기 (M88)", "videoFetch", true);
        s4.addView(label("'찍고 설명' 기본 모드"));
        modeChips = new Chips(s4, AppCore.MODE_NAMES, 3, i -> {
            core.prefs.edit().putInt("mode", i).apply();
            promptEdit.setVisibility(i == AppCore.MODE_NAMES.length - 1 ? View.VISIBLE : View.GONE);
        });
        promptEdit = edit(s4);
        promptEdit.setSingleLine(false);
        promptEdit.setMinLines(3);
        promptEdit.setGravity(Gravity.TOP);
        promptEdit.setHint("AI에게 할 말을 직접 적어 주세요");

        // USB 카메라
        LinearLayout camBox = fold(col, "usb", T_TEAL, "USB 카메라", "내시경 · 웹캠", false);
        if (!BuildConfig.FULL) ((View) camBox.getParent()).setVisibility(View.GONE);
        camBox.addView(label("사진 찍는 카메라"));
        String[] cams = {"안경 카메라", "USB 카메라 (내시경·웹캠)"};
        camChips = new Chips(camBox, cams, 2, i -> core.prefs.edit().putString("camSource", i == 1 ? "USB" : "안경").apply());
        camBox.addView(hint("USB 카메라: 휴대폰에 꽂고 아래 '시험 촬영'을 한 번 눌러 허용해 주세요. 버튼·호출어·블루투스 이어폰 버튼으로 찍을 수 있어요."));
        softBtn(camBox, "USB 카메라 시험 촬영").setOnClickListener(v -> testUsbCam());

        // API 키
        LinearLayout s1 = fold(col, "save", T_GREEN, "Gemini API 키 · 모델", null, core.key().isEmpty());
        softBtn(s1, "설정 한꺼번에 붙여넣기 (복사해 둔 4줄)").setOnClickListener(v -> pasteSettings());
        keyStatus = text("", 13, SUB, true);
        keyStatus.setPadding(0, dp(10), 0, 0);
        s1.addView(keyStatus);
        s1.addView(label("Gemini API 키"));
        keyEdit = edit(s1);
        keyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout kr = new LinearLayout(this);
        kr.setPadding(0, dp(8), 0, 0);
        s1.addView(kr);
        chip(kr, "eye", "키 보기").setOnClickListener(v -> {
            boolean hidden = (keyEdit.getInputType() & InputType.TYPE_TEXT_VARIATION_PASSWORD) == InputType.TYPE_TEXT_VARIATION_PASSWORD;
            keyEdit.setInputType(InputType.TYPE_CLASS_TEXT | (hidden ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            keyEdit.setSelection(keyEdit.getText().length());
        });
        chip(kr, "save", "저장").setOnClickListener(v -> { saveFields(); updateKeyStatus(); toast("저장했어요"); });
        chip(kr, "check", "키 테스트").setOnClickListener(v -> testKey());
        s1.addView(label("모델 이름 (쉼표로 여러 개, 앞에서부터 시도)"));
        modelEdit = edit(s1);
        paidBox = sw(s1, "결제한 키 사용 중 (통역·대답 더 빠르게)", "paidKey", false);

        // Claude API 키
        LinearLayout sc = fold(col, "sparkle", T_ORANGE, "Claude API 키 · 모델", "켜면 사진·질문 대답을 Claude가 해요", false);
        sc.addView(hint("Claude Console(console.anthropic.com) → API 키 받기에서 만든 sk-ant- 로 시작하는 키를 넣어 주세요. 음성 듣기·통역·라이브는 계속 Gemini가 해요. Claude가 실패하면 자동으로 Gemini가 대답해요."));
        sw(sc, "Claude로 대답하기 (사진 설명·질문 대답)", "claudeOn", false);
        claudeStatus = text("", 13, SUB, true);
        claudeStatus.setPadding(0, dp(6), 0, 0);
        sc.addView(claudeStatus);
        sc.addView(label("Claude API 키"));
        claudeKeyEdit = edit(sc);
        claudeKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout ckr = new LinearLayout(this);
        ckr.setPadding(0, dp(8), 0, 0);
        sc.addView(ckr);
        chip(ckr, "eye", "키 보기").setOnClickListener(v -> {
            boolean hidden = (claudeKeyEdit.getInputType() & InputType.TYPE_TEXT_VARIATION_PASSWORD) == InputType.TYPE_TEXT_VARIATION_PASSWORD;
            claudeKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT | (hidden ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            claudeKeyEdit.setSelection(claudeKeyEdit.getText().length());
        });
        chip(ckr, "save", "저장").setOnClickListener(v -> { saveFields(); updateClaudeStatus(); toast("저장했어요"); });
        chip(ckr, "check", "키 테스트").setOnClickListener(v -> testClaudeKey());
        sc.addView(label("Claude 모델 이름"));
        claudeModelEdit = edit(sc);
        claudeModelEdit.setHint(Claude.DEFAULT_MODEL);
        sc.addView(hint("claude-opus-5-5 (기본, 똑똑함) · claude-sonnet-5-5 (중간) · claude-haiku-5-5 (가장 빠르고 저렴)"));

        // 호출어
        LinearLayout s3 = fold(col, "mic", T_ORANGE, "호출어 바꾸기", null, false);
        s3.addView(hint("휴대폰이 계속 듣다가 호출어가 들리면 AI가 깨어나요. \"쟁부리야, 오늘 날씨 어때?\"처럼 이어서 말해도 돼요. 안경 대기가 켜져 있어야 해요."));
        s3.addView(label("호출어"));
        wakeEdit = edit(s3);

        // 통역 · 이동 (하위 화면으로)
        LinearLayout lk = card(col);
        linkRow(lk, "통역 설정", "언어 · 스피커 · 추천 대답 · 마이크", () -> showTab(5));
        linkRow(lk, "길안내 지도", "네이버 / 구글", () -> showTab(6));

        // 드라이브
        LinearLayout s7 = fold(col, "upload", T_GREEN, "드라이브 업로드", "블로그 · 쇼츠용", false);
        if (!BuildConfig.FULL) ((View) s7.getParent()).setVisibility(View.GONE);
        s7.addView(hint("찍은 사진·AI 설명·일기·회의 요약을 드라이브 '안경 촬영/날짜' 폴더에 올려요."));
        uploadBox = sw(s7, "자동으로 드라이브에 올리기", "autoUpload", true);
        s7.addView(label("업로드 주소 (앱스 스크립트 웹 앱 URL)"));
        uploadUrlEdit = edit(s7);
        s7.addView(label("비밀 코드"));
        uploadKeyEdit = edit(s7);
        LinearLayout ur = new LinearLayout(this);
        ur.setPadding(0, dp(8), 0, 0);
        s7.addView(ur);
        chip(ur, "check", "연결 테스트").setOnClickListener(v -> {
            saveFields();
            String url = uploadUrlEdit.getText().toString().trim(), key = uploadKeyEdit.getText().toString().trim();
            toast("업로드 테스트 중…");
            new Thread(() -> {
                String msg;
                try { Uploader.upload(url, key, "연결테스트.txt", null, null, "안경 AI 앱 연결 테스트 성공"); msg = "✅ 드라이브에 테스트 파일을 올렸어요!"; }
                catch (Exception e) { msg = "❌ " + e.getMessage(); }
                String m = msg;
                runOnUiThread(() -> toast(m));
            }).start();
        });
        chip(ur, "upload", "안경 파일 전부 올리기").setOnClickListener(v -> { saveFields(); core.syncAllToDrive(); });

        // 버튼 (고급)
        LinearLayout s8 = fold(col, "grid", T_BLUE, "안경 버튼 동작 (고급)", null, false);
        s8.addView(hint("붙일 수 있는 동작: 그냥물어보기 / 사진 / 통역 / 듣기통역 / 다시듣기 / 칼로리 경찰 / 냉장고 셰프 / 가격 감별사 / 동물 속마음 / 코디 평가 / 주차 / 내차 / 위치 / 일기 / 팩트 / 회의 / 길안내\n바꾼 뒤에는 안경 대기를 껐다 켜 주세요."));
        s8.addView(label("안경 블루투스 신호 → 동작 (예: 97 또는 97:번역, 51:다시듣기)"));
        triggerEdit = edit(s8);
        mediaBox = sw(s8, "안경 터치(재생 신호)도 사용", "mediaKey", true);
        s8.addView(label("재생/일시정지 → (비우면 그냥 물어보기)"));
        playEdit = edit(s8);
        s8.addView(label("다음 곡 →"));
        nextEdit = edit(s8);
        s8.addView(label("이전 곡 →"));
        prevEdit = edit(s8);

        // 진행 기록
        LinearLayout s9 = fold(col, "meeting", T_ORANGE, "진행 기록", "문제 생기면 캡처해서 보내 주세요", false);
        logView = text("", 12, SUB, false);
        logView.setTextIsSelectable(true);
        s9.addView(logView);

        TextView ver = hint("버전 " + versionName());
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, dp(16), 0, 0);
        col.addView(ver);
    }

    // =====================================================================
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            int b = core.ble.battery;
            boolean conn = core.ble.isConnected();
            statusConn.setText(conn ? (core.ble.cs ? "AIMB G7 안경" : core.ble.aix ? "XK 안경" : core.ble.jianyun ? "M88 안경" : !core.ble.p2pName.isEmpty() ? "AG66 안경" : "S1Pro 안경") : "안경 연결 안 됨");
            statusDot.setBackground(round(conn ? GREEN : 0xFFB8BEC8, 4));
            statusLine.setText(conn ? "연결됨" + (b >= 0 ? " · 배터리 " + b + "%" + (core.ble.charging ? " 충전 중" : "") : "") : "블루투스로 안경을 연결해 주세요");
            StringBuilder s = new StringBuilder();
            if (core.ble.recording) s.append("영상 녹화 중  ");
            if (core.features.meetingOn) s.append("회의 기록 중  ");
            if (core.live.running) s.append("라이브 대화 중  ");
            if (core.features.driveOn) s.append("운전 도우미 중  ");
            else if (core.interp.running) s.append(core.interp.listenMode ? "듣기 통역 중  " : "대화 통역 중  ");
            else if (core.busy) s.append("작업 중…  ");
            if ((core.interp.running || core.features.meetingOn) && core.micRms >= 0) s.append(AudioQ.meter(core.micRms));
            if (core.wakeWord.isRunning() && !core.busy) {
                s.append("\"").append(core.prefs.getString("wakeWord", "쟁부리야")).append("\" 기다리는 중");
                if (!core.wakeWord.lastHeard.isEmpty()) s.append("\n들은 말: ").append(core.wakeWord.lastHeard);
            }
            if (s.length() == 0) s.append(GlassesService.running ? "안경 버튼을 누르거나 아래 버튼을 눌러 보세요" : "안경 AI 대기를 켜 주세요");
            statusSub.setText(s.toString().trim());
            meetLabel.setText(core.features.meetingOn ? "회의 기록 끝내기" : "회의 기록 시작");
            videoLabel.setText(core.ble.recording ? "녹화 끝내기" : "영상 찍기");
            if (driveSw != null && driveSw.isChecked() != core.features.driveOn) driveSw.setChecked(core.features.driveOn);
            if (liveSw != null && liveSw.isChecked() != core.live.running) liveSw.setChecked(core.live.running);
            if (signalView != null && !RemoteKeys.lastSignal.isEmpty() && RemoteService.running) signalView.setText("들어온 신호: " + RemoteKeys.lastSignal);
            meetBtn.setEnabled(!core.busy || core.features.meetingOn);
            meetBtn.setAlpha(meetBtn.isEnabled() ? 1f : 0.4f);
            statusConn.postDelayed(this, 1000);
        }
    };

    private void toggleService() {
        saveFields();
        if (GlassesService.running) GlassesService.stop(this); else GlassesService.start(this);
        serviceSw.postDelayed(this::updateServiceBtn, 500);
    }

    private void updateServiceBtn() {
        serviceSw.setChecked(GlassesService.running);
    }

    private void loadFields() {
        keyEdit.setText(core.prefs.getString("key", ""));
        modelEdit.setText(core.models());
        claudeKeyEdit.setText(Claude.key());
        claudeModelEdit.setText(core.prefs.getString("claudeModel", ""));
        uploadUrlEdit.setText(core.prefs.getString("uploadUrl", ""));
        uploadKeyEdit.setText(core.prefs.getString("uploadKey", ""));
        wakeEdit.setText(core.prefs.getString("wakeWord", "쟁부리야"));
        promptEdit.setText(core.prefs.getString("customPrompt", AppCore.MODE_PROMPTS[0]));
        triggerEdit.setText(core.triggerCodes());
        playEdit.setText(core.prefs.getString("actPlay", ""));
        nextEdit.setText(core.prefs.getString("actNext", "번역"));
        prevEdit.setText(core.prefs.getString("actPrev", "다시듣기"));
        for (CompoundButton c : checks) {
            Object[] t = (Object[]) c.getTag();
            c.setChecked(core.prefs.getBoolean((String) t[0], (Boolean) t[1]));
        }
        String lang = core.prefs.getString("interpLang", "자동");
        for (int i = 0; i < Interpreter.LANG_NAMES.length; i++) if (Interpreter.LANG_NAMES[i].equals(lang)) langChips.select(i, false);
        modeChips.select(core.mode(), false);
        promptEdit.setVisibility(core.mode() == AppCore.MODE_NAMES.length - 1 ? View.VISIBLE : View.GONE);
        float r = core.prefs.getFloat("rate", 1.0f);
        int ri = 1;
        for (int i = 0; i < RATES.length; i++) if (Math.abs(RATES[i] - r) < 0.01) ri = i;
        rateChips.select(ri, false);
        float g = core.prefs.getFloat("micGain", 3.0f);
        for (int i = 0; i < GAINS.length; i++) if (Math.abs(GAINS[i] - g) < 0.01) gainChips.select(i, false);
        mapChips.select(core.prefs.getString("mapApp", "네이버").contains("구글") ? 1 : 0, false);
        camChips.select(core.usbMode() ? 1 : 0, false);
        updateKcal();
        updateKeyStatus();
        updateClaudeStatus();
        updateRemote();
    }

    private void saveFields() {
        if (keyEdit == null) return;
        core.prefs.edit()
                .putString("key", keyEdit.getText().toString().replaceAll("\\s", ""))
                .putString("claudeKey", Claude.cleanKey(claudeKeyEdit.getText().toString()))
                .putString("claudeModel", claudeModelEdit.getText().toString().trim())
                .putString("uploadUrl", uploadUrlEdit.getText().toString().trim())
                .putString("wakeWord", wakeEdit.getText().toString().trim().isEmpty() ? "쟁부리야" : wakeEdit.getText().toString().trim())
                .putString("uploadKey", uploadKeyEdit.getText().toString().trim())
                .putString("model", modelEdit.getText().toString().trim())
                .putString("customPrompt", promptEdit.getText().toString().trim())
                .putString("triggers", triggerEdit.getText().toString().trim())
                .putString("actPlay", playEdit.getText().toString().trim())
                .putString("actNext", nextEdit.getText().toString().trim())
                .putString("actPrev", prevEdit.getText().toString().trim())
                .apply();
    }

    private final java.util.List<String[]> scanned = new java.util.ArrayList<>();
    private void refreshGlasses() {
        glassesGroup.setOnCheckedChangeListener(null);
        glassesGroup.removeAllViews();
        glassesList.clear();
        glassesList.add(new String[]{"자동 (S1Pro / M88 / AG66 / XK 이름으로 찾기)", ""});
        java.util.Set<String> have = new java.util.HashSet<>();
        for (String[] g : core.ble.bondedList()) {
            String n = g[0].toUpperCase().replace(" ", "");
            if (n.contains("S1PRO") || n.contains("M88") || n.contains("XKTWO") || n.contains("AG66")) { glassesList.add(g); have.add(g[1]); }
        }
        for (String[] g : scanned) if (have.add(g[1])) glassesList.add(g);
        String cur = core.prefs.getString("glassesAddr", "");
        // 지금 고른 XK 안경이 목록에 없으면(페어링 안 함) 이름으로 남겨 둠
        if (!cur.isEmpty() && !have.contains(cur)) glassesList.add(new String[]{core.prefs.getString("glassesName", "고른 안경"), cur});
        for (int i = 0; i < glassesList.size(); i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(4000 + i);
            String[] g = glassesList.get(i);
            // 방송 화면에 나가도 되게 블루투스 주소는 가림
            rb.setText(g[1].isEmpty() ? g[0] : g[0] + "  (··" + (g[1].length() > 2 ? g[1].substring(g[1].length() - 2) : "") + ")");
            rb.setTextColor(TXT);
            rb.setButtonTintList(ColorStateList.valueOf(ACC));
            rb.setPadding(dp(4), dp(8), 0, dp(8));
            glassesGroup.addView(rb);
            if (g[1].equalsIgnoreCase(cur)) glassesGroup.check(4000 + i);
        }
        glassesGroup.setOnCheckedChangeListener((gr, id) -> {
            String[] g = glassesList.get(id - 4000);
            core.selectGlasses(g[1], g[0]);
        });
    }

    /** 클립보드의 "키=…, 모델=…, 업로드주소=…, 비밀코드=…" 를 한 번에 넣기 */
    private void pasteSettings() {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence clip = cm.hasPrimaryClip() ? cm.getPrimaryClip().getItemAt(0).coerceToText(this) : null;
            if (clip == null) { toast("복사된 글이 없어요. 4줄을 먼저 복사해 주세요."); return; }
            String all = clip.toString();
            int n = 0;
            StringBuilder got = new StringBuilder();
            android.content.SharedPreferences.Editor ed = core.prefs.edit();
            // 줄바꿈이 사라져 한 줄로 붙어 와도 되도록, 모양으로 각각 찾기
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(AIza[0-9A-Za-z_\\-]{20,}|AQ\\.[0-9A-Za-z_\\-\\.]{20,})").matcher(all);
            if (m.find()) { ed.putString("key", m.group(1)); n++; got.append("키 "); }
            m = java.util.regex.Pattern.compile("(https://script\\.google\\.com/macros/s/[0-9A-Za-z_\\-]+/exec)").matcher(all);
            if (m.find()) { ed.putString("uploadUrl", m.group(1)); n++; got.append("업로드주소 "); }
            m = java.util.regex.Pattern.compile("비밀\\s*(?:코드|번호)?\\s*[=:：]\\s*([0-9A-Za-z_\\-]+)").matcher(all);
            if (m.find()) { ed.putString("uploadKey", m.group(1)); n++; got.append("비밀코드 "); }
            m = java.util.regex.Pattern.compile("(gemini[0-9A-Za-z_\\-\\.]*)").matcher(all);
            StringBuilder models = new StringBuilder();
            while (m.find()) {
                String g = m.group(1).replaceAll("[\\.\\-]+$", "");
                if (models.indexOf(g) < 0) models.append(models.length() == 0 ? "" : ", ").append(g);
            }
            if (models.length() > 0) { ed.putString("model", models.toString()); n++; got.append("모델 "); }
            ed.apply();
            loadFields();
            toast(n > 0 ? "✅ " + n + "개 넣었어요: " + got.toString().trim() : "넣을 설정을 찾지 못했어요. 4줄을 다시 복사해 주세요.");
        } catch (Exception e) { toast("붙여넣기 실패: " + e.getMessage()); }
    }

    private void updateRemote() {
        if (remoteStatus == null) return;
        boolean on = RemoteService.running;
        remoteStatus.setText(on ? "🟢 리모컨 받기 켜짐 (화면 꺼져도 동작)" : "⚪ 접근성 꺼짐 — 앱 화면이 켜져 있을 때만 동작해요");
        remoteStatus.setTextColor(on ? GREEN : SUB);
        for (int i = 0; i < 5; i++) {
            if (RemoteKeys.learnSlot == i) continue;
            int c = core.prefs.getInt("rk_code_" + i, RemoteKeys.DEFAULT_CODES[i]);
            slotCode[i].setText("신호: " + RemoteKeys.codeName(c));
            slotCode[i].setTextColor(SUB);
            slotAct[i].setText(RemoteKeys.ACTIONS[RemoteKeys.act(core, i)].replace(" (AI 부르기)", ""));
        }
    }

    private void showSignal(String s) {
        if (signalView != null) runOnUiThread(() -> signalView.setText("들어온 신호: " + s));
    }

    /** 터치(스와이프) 방식 리모컨: 블루투스 기기에서 온 터치만 방향으로 바꿈 */
    private float tsx, tsy;
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        android.view.InputDevice d = e.getDevice();
        boolean external = d != null && d.isExternal();
        if (!external) return super.dispatchTouchEvent(e);
        if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) { tsx = e.getRawX(); tsy = e.getRawY(); return true; }
        if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
            float dx = e.getRawX() - tsx, dy = e.getRawY() - tsy;
            int code;
            if (Math.abs(dx) < dp(30) && Math.abs(dy) < dp(30)) code = RemoteKeys.TAP;
            else if (Math.abs(dx) > Math.abs(dy)) code = dx < 0 ? RemoteKeys.SWIPE_LEFT : RemoteKeys.SWIPE_RIGHT;
            else code = dy < 0 ? RemoteKeys.SWIPE_UP : RemoteKeys.SWIPE_DOWN;
            showSignal(RemoteKeys.codeName(code) + " · " + d.getName());
            RemoteKeys.onKey(this, code);
        }
        return true;
    }

    private MouseGesture mouseG;
    @Override public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        android.view.InputDevice d = e.getDevice();
        if (d != null && d.isExternal() && !RemoteService.running) {
            showSignal("커서 움직임 · " + d.getName());
            if (mouseG == null) mouseG = new MouseGesture(this);
            mouseG.feed(e);
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    /** 접근성이 꺼져 있을 때: 앱 화면에서 리모컨 버튼 받기 */
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (e.getAction() == android.view.KeyEvent.ACTION_DOWN)
            showSignal(RemoteKeys.codeName(e.getKeyCode()) + " (" + e.getKeyCode() + ")" + (e.getDevice() != null ? " · " + e.getDevice().getName() : ""));
        if (!RemoteService.running) {
            int code = e.getKeyCode();
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                if (RemoteKeys.onKey(this, code)) { pressed.add(code); return true; }
            } else if (e.getAction() == android.view.KeyEvent.ACTION_UP && pressed.remove(code)) return true;
            else if (pressed.contains(code)) return true;
        }
        return super.dispatchKeyEvent(e);
    }
    private final java.util.Set<Integer> pressed = new java.util.HashSet<>();

    private void testUsbCam() {
        if (core.busy) { toast("다른 작업 중이에요"); return; }
        if (!UsbCam.connected(this)) { toast("USB 카메라가 안 보여요. 꽂혀 있는지 확인해 주세요 (OTG 젠더 필요할 수 있어요)"); return; }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 2);
            toast("카메라 권한을 허용한 뒤 다시 눌러 주세요");
            return;
        }
        toast("USB 카메라로 찍는 중…");
        new Thread(() -> {
            try {
                byte[] j = UsbCam.capture(this, core::log);
                core.lastJpeg = j;
                runOnUiThread(() -> { onPhoto(j); answer.setText("✅ USB 카메라 사진을 받았어요! 이제 '사진 찍는 카메라'를 USB로 고르면 돼요."); showTab(0); });
            } catch (Exception e) {
                String m = e.getMessage();
                runOnUiThread(() -> toast("❌ " + m));
                core.log("USB 카메라 실패: " + m);
            }
        }).start();
    }

    private void updateKeyStatus() {
        String k = core.key();
        if (k.isEmpty()) { keyStatus.setText("❌ 저장된 키가 없어요"); keyStatus.setTextColor(RED); return; }
        String shown = k.length() > 10 ? k.substring(0, 5) + "…" + k.substring(k.length() - 4) : k;
        keyStatus.setText("🔑 저장된 키: " + shown + "  (" + k.length() + "글자)");
        keyStatus.setTextColor(TXT);
    }

    private void updateClaudeStatus() {
        if (claudeStatus == null) return;
        String k = Claude.key();
        if (k.isEmpty()) { claudeStatus.setText("Claude 키가 없어요 (Gemini만 사용)"); claudeStatus.setTextColor(SUB); return; }
        String shown = k.length() > 14 ? k.substring(0, 10) + "…" + k.substring(k.length() - 4) : k;
        claudeStatus.setText("🔑 Claude 키: " + shown + (Claude.on() ? "  · 켜짐 (" + Claude.model() + ")" : "  · 꺼짐"));
        claudeStatus.setTextColor(TXT);
    }

    /** Claude 키를 저장하고 짧게 물어봐서 되는지 확인 */
    private void testClaudeKey() {
        String k = Claude.cleanKey(claudeKeyEdit.getText().toString());
        claudeKeyEdit.setText(k);
        saveFields();
        if (k.isEmpty()) { toast("Claude 키를 먼저 넣어 주세요"); return; }
        claudeStatus.setText("⏳ Claude 키 확인 중…");
        final String model = Claude.model();
        new Thread(() -> {
            String msg; int color;
            try {
                String a = Claude.ask(k, model, "'연결 성공'이라고만 답해.", null);
                msg = "✅ Claude 키가 잘 돼요! (" + model + ") " + a.trim();
                color = GREEN;
            } catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                String why = m.contains(" 401") ? "키가 틀렸거나 잘렸어요. Claude Console에서 다시 복사해 주세요."
                        : m.toLowerCase().contains("credit") ? "키는 맞는데 크레딧이 부족해요. Console 결제 화면을 확인해 주세요."
                        : m.contains(" 404") ? "키는 맞는데 모델 이름이 없어요. 모델 칸을 비우면 기본(" + Claude.DEFAULT_MODEL + ")을 써요."
                        : m.contains(" 429") ? "키는 맞는데 사용 한도에 걸렸어요. 잠시 후 다시 해 보세요."
                        : "인터넷 연결이나 키를 확인해 주세요.";
                msg = "❌ " + why + "\n(" + (m.length() > 120 ? m.substring(0, 120) : m) + ")";
                color = RED;
            }
            String fm = msg; int fc = color;
            runOnUiThread(() -> { claudeStatus.setText(fm); claudeStatus.setTextColor(fc); });
        }).start();
    }

    /** 키를 저장하고 Gemini에 짧게 물어봐서 되는지 확인 */
    private void testKey() {
        // 붙여넣을 때 섞여 들어간 공백·줄바꿈·따옴표 제거
        String k = keyEdit.getText().toString().replaceAll("[\\s\"'`]", "");
        if (k.startsWith("키=")) k = k.substring(2);
        keyEdit.setText(k);
        saveFields();
        updateKeyStatus();
        if (k.isEmpty()) { toast("키를 먼저 넣어 주세요"); return; }
        keyStatus.setText("⏳ 키 확인 중…");
        final String key = k;
        new Thread(() -> {
            String msg; int color;
            try {
                String a = Gemini.askWithRetry(key, core.models(), "'연결 성공'이라고만 답해.", null, null, core::log);
                msg = "✅ 키가 잘 돼요! (" + (Gemini.lastFallbackModel != null ? Gemini.lastFallbackModel : core.models().split(",")[0].trim()) + ") " + a.trim();
                color = GREEN;
            } catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                String why = m.contains("400") && (m.contains("API_KEY") || m.toLowerCase().contains("key")) ? "키가 틀렸거나 잘렸어요. AI 스튜디오에서 다시 복사해 주세요."
                        : m.contains("403") ? "이 키는 권한이 없어요. AI 스튜디오에서 'Generative Language API'가 켜진 키인지 확인해 주세요."
                        : m.contains("429") ? "키는 맞는데 사용 한도에 걸렸어요 (무료 한도이거나 결제 잔액 부족)."
                        : m.contains("404") ? "키는 맞는데 모델 이름이 없어요. 모델 칸을 gemini-3.8-flash 로 바꿔 보세요."
                        : "인터넷 연결이나 키를 확인해 주세요.";
                msg = "❌ " + why + "\n(" + (m.length() > 120 ? m.substring(0, 120) : m) + ")";
                color = RED;
            }
            String fm = msg; int fc = color;
            runOnUiThread(() -> { keyStatus.setText(fm); keyStatus.setTextColor(fc); });
        }).start();
    }

    /** 공유용: 처음 한 번 안내 */
    private void showAgreement() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("쟁부리 AI 안경 — 처음 안내")
                .setMessage("• 이 앱은 안경 제조사의 공식 앱이 아니라, 개인이 만든 무료 비공식 앱이에요.\n\n"
                        + "• 사진과 목소리는 AI 대답을 위해 본인의 구글 제미나이 계정으로만 보내져요. 다른 서버로는 보내지 않아요.\n\n"
                        + "• 구글 제미나이 약관상 만 18세 이상만 쓸 수 있어요. 아이가 쓸 때는 보호자가 함께 써 주세요.\n\n"
                        + "• AI 대답은 틀릴 수 있어요. 약·돈·건강·법률처럼 중요한 내용은 꼭 따로 확인하세요.\n\n"
                        + "• AI 사용료는 본인의 제미나이 키로 구글에 내요 (무료 키는 한도가 있어요).\n\n"
                        + "• 안경 펌웨어가 바뀌면 동작하지 않을 수 있고, 사용에 대한 책임은 본인에게 있어요.")
                .setCancelable(false)
                .setPositiveButton("확인하고 시작", (d, w) -> core.prefs.edit().putBoolean("agreed2", true).apply())
                .show();
    }

    private void toast(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show(); }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    // ============================ 꾸미기 도우미 (디자인 시안) ============================
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable round(int color, int rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    private android.graphics.drawable.Drawable press(int color, int rDp) {
        return new RippleDrawable(ColorStateList.valueOf(0x1A3A5BF0), round(color, rDp), round(0xFFFFFFFF, rDp));
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView hint(String s) {
        TextView t = text(s, 13, SUB, false);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(0, dp(6), 0, dp(4));
        return t;
    }

    private TextView label(String s) {
        TextView t = text(s, 13, SUB, true);
        t.setPadding(0, dp(14), 0, dp(6));
        return t;
    }

    private TextView groupTitle(String s) {
        TextView t = text(s, 16, TXT, true);
        t.setPadding(0, dp(16), 0, dp(8));
        return t;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        c.setBackground(round(CARD, 20));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(7); lp.bottomMargin = dp(7);
        parent.addView(c, lp);
        return c;
    }

    private TextView pill(String s, int bg, int fg) {
        TextView t = text(s, 13, fg, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(36));
        t.setPadding(dp(14), dp(7), dp(14), dp(7));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1A3A5BF0), round(bg, 18), null));
        return t;
    }

    private LinearLayout gridRow(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(-dp(4), dp(1), -dp(4), dp(1));
        parent.addView(r, lp);
        return r;
    }

    /** 선 아이콘 (res/drawable/ln_*.xml) */
    private ImageView icon(String name, int color, int sizeDp) {
        ImageView v = new ImageView(this);
        int id = getResources().getIdentifier("ln_" + name, "drawable", getPackageName());
        if (id != 0) v.setImageResource(id);
        v.setColorFilter(color);
        return v;
    }

    /** 연한 색 네모 안에 선 아이콘 */
    private View iconBox(String name, int[] tone, int boxDp, int iconDp, int radiusDp) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(round(tone[0], radiusDp));
        f.addView(icon(name, tone[1], iconDp), new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        return f;
    }

    /** 44dp 흰 동그라미 아이콘 버튼 */
    private View circleBtn(String name, String desc) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_LIGHT), round(CARD, 24), null));
        f.setContentDescription(desc);
        f.addView(icon(name, TXT, 20), new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        return f;
    }

    private View aiBadge(int sizeDp) {
        TextView t = text("AI", 10, 0xFFFFFFFF, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(ACC, sizeDp / 2));
        return t;
    }

    /** 홈의 큰 버튼 (파란색 강조 또는 흰색) */
    private View bigCell(LinearLayout row, String ic, String title, String sub, boolean primary) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(dp(16), dp(16), dp(16), dp(16));
        t.setMinimumHeight(dp(112));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? ACC_PRESS : ACC_LIGHT), round(primary ? ACC : CARD, 22), null));
        View box = primary ? new FrameLayout(this) : iconBox(ic, T_PURPLE, 38, 20, 11);
        if (primary) {
            box.setBackground(round(0x33FFFFFF, 19));
            ((FrameLayout) box).addView(icon(ic, 0xFFFFFFFF, 20), new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        }
        t.addView(box, new LinearLayout.LayoutParams(dp(38), dp(38)));
        View sp = new View(this);
        t.addView(sp, new LinearLayout.LayoutParams(1, 0, 1f));
        t.addView(text(title, 17, primary ? 0xFFFFFFFF : TXT, true));
        TextView s = text(sub, 12, primary ? 0xE6FFFFFF : SUB, false);
        t.addView(s);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(112), 1f);
        lp.setMargins(dp(5), dp(5), dp(5), dp(5));
        row.addView(t, lp);
        return t;
    }

    /** 작은 기능 칸 (아이콘 네모 + 이름). 이름 TextView 는 두 번째 자식 */
    private View smallCell(LinearLayout row, String ic, int[] tone, String name, int hDp) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(4), dp(8), dp(4), dp(8));
        t.setBackground(press(CARD, 18));
        t.addView(iconBox(ic, tone, 34, 19, 10), new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView n = text(name, 12, TXT, true);
        n.setGravity(Gravity.CENTER);
        n.setMaxLines(2);
        n.setPadding(0, dp(6), 0, 0);
        t.addView(n);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        t.setMinimumHeight(dp(hDp));
        row.addView(t, lp);
        return t;
    }

    /** 회색 바탕 작은 버튼 (아이콘 + 글) */
    private TextView chip(LinearLayout row, String ic, String s) {
        TextView t = text(s, 13, TXT, true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(40));
        t.setPadding(dp(12), 0, dp(14), 0);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_LIGHT), round(CARD2, 20), null));
        if (ic != null) {
            int id = getResources().getIdentifier("ln_" + ic, "drawable", getPackageName());
            if (id != 0) {
                android.graphics.drawable.Drawable d = getDrawable(id).mutate();
                d.setTint(TXT);
                d.setBounds(0, 0, dp(16), dp(16));
                t.setCompoundDrawables(d, null, null, null);
                t.setCompoundDrawablePadding(dp(6));
            }
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        row.addView(t, lp);
        return t;
    }

    /** 파란 큰 버튼 (가로 꽉 차게) */
    private TextView manualFBtn, manualKBtn;

    private void manualInterp(boolean foreign) {
        saveFields();
        if (core.key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 3); return;
        }
        new Thread(() -> {
            core.interp.manualPress(foreign);
            runOnUiThread(() -> {
                int s = core.interp.manualSide();
                manualFBtn.setText(s == 1 ? "■ 다 말했어요 → 번역" : "🌍 상대 말 듣기");
                manualKBtn.setText(s == 2 ? "■ 다 말했어요 → 번역" : "🇰🇷 내 말 듣기");
            });
        }).start();
    }

    private TextView primaryBtn(LinearLayout parent, String s) {
        TextView t = text(s, 16, 0xFFFFFFFF, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_PRESS), round(ACC, 26), null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52));
        lp.topMargin = dp(12);
        parent.addView(t, lp);
        return t;
    }

    /** 연한 회색 넓은 버튼 */
    private TextView softBtn(LinearLayout parent, String s) {
        TextView t = text(s, 14, TXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10), dp(12), dp(10), dp(12));
        t.setMinHeight(dp(44));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_LIGHT), round(CARD2, 14), null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        parent.addView(t, lp);
        return t;
    }

    /** 카드 머리: 아이콘 네모 + 제목 + 작은 글 */
    private void cardHead(LinearLayout card, String ic, int[] tone, String title, String sub) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(iconBox(ic, tone, 38, 20, 11), new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(12), 0, 0, 0);
        tx.addView(text(title, 15, TXT, true));
        if (sub != null) tx.addView(text(sub, 12, SUB, false));
        h.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(h);
    }

    /** 숫자 동그라미 + 글 + 화살표 (처음 설정 단계) */
    private void stepRow(LinearLayout parent, int n, String s, Runnable r) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_LIGHT), null, round(0xFFFFFFFF, 12)));
        TextView num = text(String.valueOf(n), 13, 0xFFFFFFFF, true);
        num.setGravity(Gravity.CENTER);
        num.setBackground(round(ACC, 13));
        row.addView(num, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView t = text(s, 15, TXT, false);
        t.setPadding(dp(12), 0, dp(8), 0);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(icon("chev_r", SUB, 18), new LinearLayout.LayoutParams(dp(18), dp(18)));
        row.setOnClickListener(v -> r.run());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    /** 제목 + 작은 글 + 화살표 (누르면 이동) */
    private void linkRow(LinearLayout parent, String title, String sub, Runnable r) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_LIGHT), null, round(0xFFFFFFFF, 12)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(text(title, 15, TXT, false));
        if (sub != null) tx.addView(text(sub, 12, SUB, false));
        row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(icon("chev_r", SUB, 18), new LinearLayout.LayoutParams(dp(18), dp(18)));
        row.setOnClickListener(v -> r.run());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private EditText edit(LinearLayout parent) {
        EditText e = new EditText(this);
        e.setSingleLine();
        e.setTextColor(TXT);
        e.setHintTextColor(0xFF8A909A);
        e.setTextSize(15);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setBackground(round(CARD2, 14));
        parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    /** 파란 스위치 (흰 동그라미) */
    private Switch blueSwitch() {
        Switch s = new Switch(this);
        s.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        s.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ACC, 0xFFC3C8D0}));
        if (Build.VERSION.SDK_INT >= 29) s.setTrackTintMode(android.graphics.PorterDuff.Mode.SRC);
        return s;
    }

    /** 스위치 한 줄: 제목 (괄호 안 = 작은 설명) + 오른쪽 파란 스위치. 스위치를 돌려줌 */
    private CompoundButton sw(LinearLayout parent, String s, String key, boolean def) {
        String title = s, sub = null;
        int p = s.indexOf(" (");
        if (p > 0 && s.endsWith(")")) { title = s.substring(0, p); sub = s.substring(p + 2, s.length() - 1); }
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(52));
        row.setPadding(0, dp(6), 0, dp(6));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(text(title, 15, TXT, false));
        if (sub != null) tx.addView(text(sub, 12, SUB, false));
        row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch c = blueSwitch();
        c.setContentDescription(title);
        c.setTag(new Object[]{key, def});
        c.setOnCheckedChangeListener((v, on) -> core.prefs.edit().putBoolean(key, on).apply());
        row.addView(c);
        row.setOnClickListener(v -> c.toggle());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        checks.add(c);
        return c;
    }

    /** 접었다 펴는 설정 줄 (흰 카드 · 아이콘 · 제목 · 작은 글 · 화살표). 안쪽 레이아웃을 돌려줌 */
    private LinearLayout fold(LinearLayout parent, String ic, int[] tone, String title, String sub, boolean open) {
        LinearLayout c = card(parent);
        c.setPadding(0, 0, 0, 0);
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setMinimumHeight(dp(60));
        h.setPadding(dp(14), dp(10), dp(14), dp(10));
        h.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_LIGHT), null, round(0xFFFFFFFF, 20)));
        h.addView(iconBox(ic, tone, 36, 19, 11), new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(12), 0, dp(8), 0);
        tx.addView(text(title, 15, TXT, true));
        if (sub != null) tx.addView(text(sub, 12, SUB, false));
        h.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        ImageView chev = icon("chev_r", SUB, 18);
        chev.setRotation(open ? 90 : 0);
        h.addView(chev, new LinearLayout.LayoutParams(dp(18), dp(18)));
        c.addView(h, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout in = new LinearLayout(this);
        in.setOrientation(LinearLayout.VERTICAL);
        in.setPadding(dp(16), 0, dp(16), dp(16));
        in.setVisibility(open ? View.VISIBLE : View.GONE);
        c.addView(in, new LinearLayout.LayoutParams(-1, -2));
        h.setOnClickListener(v -> {
            boolean show = in.getVisibility() != View.VISIBLE;
            in.setVisibility(show ? View.VISIBLE : View.GONE);
            chev.setRotation(show ? 90 : 0);
            if (show && title.contains("진행 기록")) logView.setText(core.logText());
        });
        return in;
    }

    interface OnPick { void pick(int i); }

    /** 칩 모양 단일 선택 (선택 = 진한 바탕 흰 글자) */
    class Chips {
        final List<TextView> views = new ArrayList<>();
        final OnPick cb;
        Chips(LinearLayout parent, String[] items, int perRow, OnPick cb) {
            this.cb = cb;
            LinearLayout row = null;
            for (int i = 0; i < items.length; i++) {
                if (i % perRow == 0) {
                    row = new LinearLayout(this_());
                    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                    rp.setMargins(-dp(3), 0, -dp(3), 0);
                    parent.addView(row, rp);
                }
                TextView t = text(items[i], 13, TXT, true);
                t.setGravity(Gravity.CENTER);
                t.setMinHeight(dp(40));
                t.setPadding(dp(4), dp(8), dp(4), dp(8));
                t.setMaxLines(1);
                final int idx = i;
                t.setOnClickListener(v -> select(idx, true));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                row.addView(t, lp);
                views.add(t);
            }
            if (items.length % perRow != 0) // 마지막 줄 칸 맞추기
                for (int k = items.length % perRow; k < perRow; k++) row.addView(new View(this_()), new LinearLayout.LayoutParams(0, 1, 1f));
            select(-1, false);
        }
        void select(int i, boolean fire) {
            for (int k = 0; k < views.size(); k++) {
                boolean on = k == i;
                GradientDrawable g = round(on ? TXT : CARD, 18);
                if (!on) g.setStroke(dp(1), LINE);
                views.get(k).setBackground(g);
                views.get(k).setTextColor(on ? 0xFFFFFFFF : TXT);
            }
            if (fire && i >= 0) cb.pick(i);
        }
    }

    /** 위쪽 탭 (회색 칸 안에서 선택한 칸만 흰색) */
    class Seg {
        final List<TextView> views = new ArrayList<>();
        final OnPick cb;
        Seg(LinearLayout parent, String[] items, OnPick cb) {
            this.cb = cb;
            LinearLayout box = new LinearLayout(this_());
            box.setPadding(dp(4), dp(4), dp(4), dp(4));
            box.setBackground(round(0xFFE1E6EE, 14));
            for (int i = 0; i < items.length; i++) {
                TextView t = text(items[i], 14, SUB, false);
                t.setGravity(Gravity.CENTER);
                final int idx = i;
                t.setOnClickListener(v -> select(idx));
                box.addView(t, new LinearLayout.LayoutParams(0, dp(40), 1f));
                views.add(t);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(10); lp.bottomMargin = dp(4);
            parent.addView(box, lp);
        }
        void select(int i) {
            for (int k = 0; k < views.size(); k++) {
                boolean on = k == i;
                views.get(k).setBackground(on ? round(CARD, 12) : null);
                views.get(k).setTextColor(on ? TXT : SUB);
                views.get(k).setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
            cb.pick(i);
        }
    }

    private Activity this_() { return this; }

    // ============================ 권한 ============================
    private void askBatteryExemption() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
                toast("이미 해제돼 있어요. 삼성은 설정 → 배터리 → 백그라운드 사용 제한 → '절전 예외 앱'에도 추가해 주세요.");
                return;
            }
            android.content.Intent i = new android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            startActivity(new android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void askOverlay() {
        if (android.provider.Settings.canDrawOverlays(this)) { toast("이미 허용돼 있어요"); return; }
        try {
            startActivity(new android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + getPackageName())));
            toast("'쟁부리 AI 안경 컨트롤러'를 찾아 허용해 주세요");
        } catch (Exception e) { toast("설정 화면을 열지 못했어요"); }
    }

    private void askPermissions() {
        List<String> need = new ArrayList<>();
        need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        need.add(Manifest.permission.RECORD_AUDIO);
        if (BuildConfig.FULL) need.add(Manifest.permission.CAMERA);
        if (Build.VERSION.SDK_INT >= 31) {
            need.add(Manifest.permission.BLUETOOTH_CONNECT);
            need.add(Manifest.permission.BLUETOOTH_SCAN);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            need.add(Manifest.permission.NEARBY_WIFI_DEVICES);
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        List<String> missing = new ArrayList<>();
        for (String p : need) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), 1);
    }

    // ============================ AppCore.Ui ============================
    private volatile boolean logPending;
    @Override public void onLog(String s) {
        if (logPending) return;
        logPending = true;
        logView.postDelayed(() -> { logPending = false; if (logView.isShown()) logView.setText(core.logText()); }, 400);
    }
    @Override public void onAnswer(String s) {
        runOnUiThread(() -> {
            answer.setText(s);
            chatAnswer(s);
            if (transView != null && (core.interp.running || core.features.meetingOn)) transView.setText(s);
        });
    }
    @Override public void onPhoto(byte[] jpeg) {
        Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        runOnUiThread(() -> { photo.setImageBitmap(bmp); if (curTab == 4) addPhotoBubble(bmp); });
    }
    @Override public void onBusy(boolean b) {
        runOnUiThread(() -> {
            boolean ir = core.interp.running;
            for (View v : new View[]{askBtn, photoBtn, againBtn, shotBtn}) { v.setEnabled(!b); v.setAlpha(b ? 0.4f : 1f); }
            convoBtn.setEnabled(!b || ir); listenBtn.setEnabled(!b || ir);
            convoBtn.setAlpha(convoBtn.isEnabled() ? 1f : 0.4f); listenBtn.setAlpha(listenBtn.isEnabled() ? 1f : 0.4f);
            convoLabel.setText(ir && !core.interp.listenMode ? "대화 통역 끝내기" : "대화 통역 시작");
            listenLabel.setText(ir && core.interp.listenMode ? "듣기 통역 끝내기" : "듣기 통역 시작");
            if (!b) updateKcal();
        });
    }
    @Override public void onHistoryChanged() { runOnUiThread(this::refreshHistory); }
}
