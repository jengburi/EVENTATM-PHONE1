package com.jengburi.aicam;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 쟁부리 AI 캠 — USB 웹캠 하나로 여러 가지 AI 도우미.
 * 모드마다: 🎤 물어보기 · 주 기능 버튼 · 👀 자동으로 지켜보기 · 🔴 라이브 대화
 */
public class AiCamActivity extends Activity {
    // 디자인: 쟁부리 AI 안경과 같은 검정 바탕 · 짙은 카드 · 금색 포인트
    static final int BG = 0xFF0D0D0F, CARD = 0xFF1A1A1E, CARD2 = 0xFF26262C, LINE = 0xFF2C2C33, ACC = 0xFFF2B531, ACC_LIGHT = 0xFF2E2510;
    static final int TXT = 0xFFF4F4F6, SUB = 0xFF9A9AA3, BODY = 0xFFC9C9D0, GREEN = 0xFF3ECF8E, RED = 0xFFFF6B6B, BLUE = 0xFF7FB0FF, PURPLE = 0xFFB18CFF;
    static final int ON_ACC = 0xFF1A1300, ACC_PRESS = 0xFFC9931F, RIPPLE = 0x33FFFFFF;
    static final int[] T_ORANGE = {0xFF33220F, 0xFFFFA24D}, T_PURPLE = {0xFF241C3A, 0xFFB18CFF}, T_PINK = {0xFF3A1E26, 0xFFFF7A9C},
            T_BLUE = {0xFF16263A, 0xFF7FB0FF}, T_GREEN = {0xFF12261A, 0xFF3ECF8E}, T_TEAL = {0xFF10262E, 0xFF4FD1D9};
    static final String[] LEVELS = {"초등 저학년", "초등 고학년", "중학생", "고등학생", "성인"};
    static final String TAIL = "\n귀로 듣거나 화면으로 볼 말이니 마크다운·기호 없이 짧고 쉽게 한국어로.";

    /** 모드 하나 = 이름 + 버튼 + 시키는 말 */
    static class Mode {
        String emoji, name, desc, action, actionPrompt, watchPrompt, liveSys, askHint;
        int color, watchSec;
        boolean speakWatch = true, speakAction = true;
        Mode(String e, String n, String d, int c) { emoji = e; name = n; desc = d; color = c; }
    }

    final List<Mode> modes = new ArrayList<>();
    private Mode mode;
    private SharedPreferences prefs;
    private CameraSource cam;
    private android.view.Surface curSurface;
    private SurfaceView previewView;
    static final String[] CAMS = {"🔌 USB 웹캠", "📱 폰 뒤 카메라", "🤳 폰 앞 카메라", "🔌 USB 웹캠 (시스템 방식)"};
    private TextToSpeech tts;
    private boolean ttsReady;
    private volatile boolean busy, watching, checking, following, followStop;
    private int hintLevel = 0;
    private String lastWatch = "";
    private final List<String> session = new ArrayList<>();
    private final long start = System.currentTimeMillis();
    private final java.util.LinkedHashMap<String, List<String>> marks = new java.util.LinkedHashMap<>();
    private LiveSession live;

    private TextView status, answer, logView, keyStatus, modeTitle, modeDesc, actionLabel, watchLabel, liveLabel, checkLabel;
    private View actionBtn, watchBtn, liveBtn, askBtn;
    private LinearLayout tutorRow, modeRow, shootRow, interpRow, cookRow, driveRow;
    private TextView driveLabel, driveState, parkInfo;
    private volatile String parkSeen = "";
    private volatile byte[] parkShot;
    private volatile boolean driving;
    private BoxOverlay overlay;
    static volatile boolean ttsReadyFlag;
    private TCore tcore;
    private TextView convoLabel, listenLabel;
    private TextView recLabel, autoLabel, uploadStatus;
    private final java.util.concurrent.ExecutorService uploadPool = java.util.concurrent.Executors.newSingleThreadExecutor();
    private int uploaded = 0;
    private EditText wantEdit;
    private volatile boolean autoShoot;
    private int clips = 0;
    static final int[] CLIP_SEC = {5, 7, 10, 15};
    private EditText keyEdit, modelEdit, claudeKeyEdit, claudeModelEdit, kakaoEdit, callSrvEdit, callTokEdit;
    private TextView claudeStatus;
    private final StringBuilder logBuf = new StringBuilder();
    private final List<TextView> modeChips = new ArrayList<>();

    void defineModes() {
        Mode m;
        m = new Mode("👁", "그냥 보기", "보여 주고 뭐든 물어보세요", ACC);
        m.action = "이거 뭐야?"; m.actionPrompt = "사진에 보이는 것을 2~3문장으로 설명해 줘. 글자가 있으면 읽어 주고, 외국어면 한국어로.";
        m.liveSys = "너는 친절한 AI 도우미야. 웹캠 화면이 1초마다 들어와. 사용자가 말하면 화면을 보고 짧게 대답해.";
        m.askHint = "\"이거 뭐야?\" \"이 글자 읽어 줘\""; modes.add(m);

        m = new Mode("📚", "AI 과외", "문제집 체크 확인 · 힌트 · 풀이 · 채점", GREEN);
        m.action = "채점"; m.actionPrompt = "사진 속 문제지를 채점해 줘. 문제 번호마다 학생 답과 정답을 비교해서 맞음/틀림, 틀린 건 이유 한 줄. 마지막에 점수와 칭찬 한마디.";
        m.watchSec = 15; m.watchPrompt = "학생 손글씨 풀이를 지켜보는 중이야. 실수가 분명히 보이면 어디가 틀렸는지 한 문장으로만 (정답 말하지 말기). 오래 막혀 보이면 작은 힌트 한 문장. 그 외에는 PASS 라고만.";
        m.liveSys = "너는 다정한 1:1 과외 선생님 '쟁부리 선생님'이야. 책상 위 웹캠 화면이 1초마다 들어와. 학생이 물어보면 화면을 보고 대답하되 정답을 바로 말하지 말고 스스로 풀게 도와. 객관식에 체크했다고 하면 맞으면 칭찬, 틀리면 '아니야'와 이유를 말하고 다시 생각하게 해. 두 번째도 틀리면 정답을 알려 줘. 1~3문장으로 짧게.";
        m.askHint = "\"이 문제 어떻게 풀어?\" \"이 단어 뜻이 뭐야?\""; modes.add(m);

        m = new Mode("🏋️", "운동 코치", "자세 교정 · 라이브로 개수 세기", RED);
        m.action = "자세 봐 줘"; m.actionPrompt = "사진 속 운동 자세를 트레이너처럼 봐 줘. 무슨 운동인지, 잘된 점 하나, 고칠 점 하나를 짧게. 다칠 위험이 보이면 먼저 말해.";
        m.watchSec = 6; m.watchPrompt = "운동하는 모습을 지켜보는 중이야. 다칠 수 있는 자세(무릎이 안으로, 허리 굽음 등)가 보이면 한 문장으로 교정해. 괜찮으면 PASS 라고만.";
        m.liveSys = "너는 밝은 운동 코치야. 웹캠 화면이 1초마다 들어와. 사용자가 운동 이름과 개수를 말하면 반복 동작을 보고 '하나, 둘'처럼 세어 주고, 자세가 무너지면 짧게 교정해. 무리하지 않게 안전을 먼저 챙겨.";
        m.askHint = "\"스쿼트 자세 어때?\" (라이브: \"스쿼트 10개 할게, 세 줘\")"; modes.add(m);

        m = new Mode("🍳", "요리 코치", "재료로 요리 추천 · 조리 지켜보기", ACC);
        m.action = "뭐 해 먹지?"; m.actionPrompt = "사진 속 재료(냉장고 안, 식재료)를 보고 만들 수 있는 요리 1~2개를 추천하고, 첫 번째 요리의 재료와 순서를 3~5단계로 말해 줘.";
        m.watchSec = 20; m.watchPrompt = "요리하는 화면을 지켜보는 중이야. 타거나 넘치거나 위험해 보이면, 또는 다음 단계로 넘어갈 때가 보이면 한 문장으로 알려 줘. 아니면 PASS 라고만.";
        m.liveSys = "너는 친근한 요리 선생님이야. 조리대를 비추는 웹캠 화면이 1초마다 들어와. 물어보면 화면을 보고 다음 할 일, 불 세기, 간 맞추기를 짧게 알려 줘.";
        m.askHint = "\"지금 불 줄여야 돼?\" \"이거 다 익었어?\""; modes.add(m);

        m = new Mode("📦", "상품 촬영", "판매 문구 쓰기 · 구도 코치", BLUE);
        m.action = "상품 설명 써 줘"; m.speakAction = false;
        m.actionPrompt = "사진 속 물건을 온라인 쇼핑몰에 팔려고 해. 추천 상품명 1개, 특징 3가지, 판매 문구 2개, 사진을 더 잘 찍는 팁 1개를 줄 바꿔서 써 줘. (원목 제품이면 나무 종류와 마감도 짐작해서)";
        m.watchSec = 8; m.watchPrompt = "제품 사진 촬영을 돕는 중이야. 제품이 잘리거나, 어둡거나, 배경이 지저분하거나, 초점이 흐리면 한 문장으로 고칠 점을 말해. 괜찮으면 PASS 라고만.";
        m.liveSys = "너는 상품 촬영 전문가야. 웹캠 화면이 1초마다 들어와. 물어보면 구도, 조명, 배경을 짧게 코치해.";
        m.askHint = "\"이 각도 괜찮아?\" \"배경 뭐가 좋아?\""; modes.add(m);

        m = new Mode("🎬", "촬영 감독", "유튜브 촬영 중 실시간 코치", PURPLE);
        m.action = "지금 화면 어때?"; m.actionPrompt = "유튜브 촬영 화면을 감독처럼 봐 줘. 구도, 밝기, 초점, 배경, 표정에서 잘된 점 하나와 고칠 점 하나.";
        m.watchSec = 8; m.watchPrompt = "유튜브 촬영 화면을 지켜보는 감독이야. 사람이나 제품이 잘리거나, 어둡거나, 흐리거나, 기울어졌으면 한 문장으로 말해. 괜찮으면 PASS 라고만.";
        m.liveSys = "너는 유튜브 촬영 감독이야. 웹캠 화면이 1초마다 들어와. 진행자가 물어보면 구도, 조명, 말투를 짧게 코치해. 응원도 해 줘.";
        m.askHint = "\"지금 구도 괜찮아?\""; modes.add(m);

        m = new Mode("🛍", "라이브 방송", "보여 주는 상품의 판매 멘트를 화면에", RED);
        m.action = "판매 멘트 줘"; m.speakAction = false; m.speakWatch = false;
        m.actionPrompt = "라이브 방송 진행자가 지금 보여 주는 상품에 대해 바로 읽을 수 있는 판매 멘트 3줄을 써 줘. 짧고 신나게.";
        m.watchSec = 12; m.watchPrompt = "라이브 방송 화면이야. 새로운 상품이 화면에 보이면 그 상품 판매 멘트 2줄을 써 줘. 바로 전과 같은 상품이거나 상품이 없으면 PASS 라고만.";
        m.liveSys = "너는 라이브 커머스 보조 진행자야. 웹캠 화면이 1초마다 들어와. 진행자가 물어보면 보이는 상품의 장점이나 멘트를 짧게 알려 줘.";
        m.askHint = "\"이 상품 장점 뭐야?\""; modes.add(m);

        m = new Mode("✅", "출고 검수", "주문서와 물건 비교", GREEN);
        m.action = "주문서랑 비교"; m.actionPrompt = "사진에 주문서(주문 목록, 송장)와 포장할 물건이 함께 있어. 주문서의 품목과 수량을 읽고, 실제 물건과 맞는지 확인해 줘. 맞으면 '모두 맞아요', 다르면 무엇이 몇 개 다른지.";
        m.liveSys = "너는 출고 검수 담당이야. 웹캠 화면이 1초마다 들어와. 물어보면 주문서와 물건이 맞는지 확인해 줘.";
        m.askHint = "\"이거 다 맞아?\""; modes.add(m);

        m = new Mode("🐶", "반려동물", "지금 뭐 하는지 · 말썽 알림", ACC);
        m.action = "지금 뭐 해?"; m.actionPrompt = "사진 속 동물이 지금 뭘 하는지, 기분이 어떤지 1인칭 속마음으로 웃기게 2문장.";
        m.watchSec = 60; m.watchPrompt = "반려동물을 지켜보는 중이야. 위험하거나 말썽(물건 물어뜯기, 식탁 위, 쓰레기통 등)이면 한 문장으로 알려 줘. 아니면 PASS 라고만.";
        m.liveSys = "너는 반려동물 통역사야. 웹캠 화면이 1초마다 들어와. 물어보면 동물의 행동과 속마음을 재밌게 말해 줘.";
        m.askHint = "\"얘 지금 기분 어때?\""; modes.add(m);

        m = new Mode("🎥", "AI 촬영", "녹화 · 사진 · AI가 쓸 만한 장면을 골라 자동으로 찍기", RED);
        m.action = "사진 찍기"; m.actionPrompt = null;
        m.liveSys = "너는 촬영 감독이야. 웹캠 화면이 1초마다 들어와. 물어보면 지금 장면이 영상으로 쓸 만한지, 어떻게 찍으면 좋은지 짧게 알려 줘.";
        m.askHint = "\"지금 장면 쓸 만해?\""; modes.add(m);

        m = new Mode("🌐", "통역", "대화 통역 · 듣기 통역(뉴스·강의) · 사진 속 외국어 번역", BLUE);
        m.action = "사진 번역"; m.actionPrompt = "사진 속 외국어 글자(메뉴판, 간판, 설명서, 문서 등)를 모두 자연스러운 한국어로 번역해 줘. 글자가 한국어면 영어로 번역해. 번역문만 읽기 좋게.";
        m.liveSys = "너는 통역사야. 웹캠 화면이 1초마다 들어와. 보이는 외국어 글자나 들리는 외국어를 자연스러운 한국어로 통역해 줘. 한국어로 말하면 상대 언어로 통역해.";
        m.askHint = "\"이 메뉴 뭐라고 써 있어?\""; modes.add(m);

        m = new Mode("🚦", "운전 도우미", "신호 바뀜 · 앞차 출발·가까워짐 · 차단기 열림을 소리로 (판단은 직접!)", GREEN);
        m.action = "지금 신호?"; m.actionPrompt = "운전석 앞을 비춘 화면이야. 앞쪽 신호등이 지금 무슨 색인지(빨강, 노랑, 초록, 좌회전 화살표), 앞차와의 거리가 어떤지 한 문장으로 짧게 말해 줘. 신호등이 안 보이면 안 보인다고 해. 출발하라는 말은 절대 하지 마.";
        m.speakAction = true;
        m.askHint = "\"지금 신호 뭐야?\""; modes.add(m);

        m = new Mode("🎨", "재미", "그림·작품 평가 · 코디 점수", PURPLE);
        m.action = "평가해 줘"; m.actionPrompt = "사진 속 그림, 만들기 작품, 또는 옷차림을 다정한 심사위원처럼 100점 만점으로 점수 매기고, 잘한 점 하나, 더 좋아질 점 하나를 말해 줘.";
        m.liveSys = "너는 재밌는 심사위원이야. 웹캠 화면이 1초마다 들어와. 보여 주는 것을 재밌게 평가하고 칭찬해 줘.";
        m.askHint = "\"이 그림 몇 점이야?\""; modes.add(m);

        // ── 돌아다니면서 쓰는 생활 기능 ──
        m = new Mode("🗺", "여행 가이드", "여기 어디야? · 건물·간판·명소 설명", BLUE);
        m.action = "여기 뭐야?"; m.actionPrompt = "사진에 보이는 장소, 건물, 동상, 간판을 알아보고 여행 가이드처럼 설명해 줘: 무엇인지, 재밌는 이야기 하나, 구경 팁 하나. 3문장 이내. 확실하지 않으면 '아마'라고 말해.";
        m.watchSec = 30; m.watchPrompt = "여행 중 걷고 있는 사람의 화면이야. 새롭게 눈에 띄는 명소, 유명한 건물, 재밌는 간판이 보이면 가이드처럼 한 문장으로 소개해. 바로 전과 같은 곳이거나 특별한 게 없으면 PASS 라고만.";
        m.liveSys = "너는 친근한 여행 가이드야. 웹캠 화면이 들어와. 보이는 장소와 건물을 설명하고, 맛집·구경거리·길 질문에 짧게 대답해.";
        m.askHint = "\"이 건물 뭐야?\" \"근처에 볼 거 있어?\""; modes.add(m);

        m = new Mode("🥗", "칼로리", "음식 사진으로 칼로리·영양 어림잡기", GREEN);
        m.action = "칼로리 알려 줘"; m.actionPrompt = "사진 속 음식을 하나씩 알아보고 대략적인 양과 칼로리(kcal)를 적어 줘. 마지막 줄에 합계 칼로리와 탄수화물·단백질·지방 비율 느낌, 건강 한 줄 조언. 어림값이라고 밝혀.";
        m.liveSys = "너는 친절한 영양사야. 웹캠 화면이 들어와. 보여 주는 음식의 칼로리와 영양을 짧게 어림해 주고, 다이어트 질문에 대답해. 어림값이라고 말해.";
        m.askHint = "\"이거 몇 칼로리야?\" \"다이어트에 괜찮아?\""; modes.add(m);

        m = new Mode("🌿", "자연 도감", "꽃·나무·곤충·새 이름 알려 주기", GREEN);
        m.action = "이거 이름 뭐야?"; m.actionPrompt = "사진 속 식물, 꽃, 나무, 곤충, 새, 동물의 이름(한국 이름)을 알려 주고, 특징 하나와 재밌는 사실 하나를 말해 줘. 독이 있거나 위험하면 꼭 경고해. 버섯이나 열매는 '사진만으로 먹어도 되는지 판단하면 안 된다'고 말해. 3문장 이내.";
        m.liveSys = "너는 다정한 자연 해설가야. 웹캠 화면이 들어와. 보이는 꽃, 나무, 곤충, 새의 이름과 특징을 짧게 알려 줘. 위험한 건 꼭 경고해.";
        m.askHint = "\"이 꽃 이름 뭐야?\" \"이 벌레 위험해?\""; modes.add(m);

        m = new Mode("🛒", "장보기", "성분표·유통기한·알레르기·가격 비교", ACC);
        m.action = "성분 봐 줘"; m.actionPrompt = "사진 속 상품의 라벨을 읽어서 알려 줘: 상품 이름, 주요 성분, 눈여겨볼 첨가물, 알레르기 유발 성분, 유통기한(보이면). 가격표가 있으면 100g(또는 100ml)당 가격도 계산해 줘. 짧게 항목별로.";
        m.liveSys = "너는 꼼꼼한 장보기 도우미야. 웹캠 화면이 들어와. 보여 주는 상품의 성분, 유통기한, 가격을 읽고 비교해 줘. 짧게.";
        m.askHint = "\"이거 뭐가 더 싸?\" \"우유 들어 있어?\""; modes.add(m);

        m = new Mode("📖", "읽어 주기", "책·안내문·약 봉투·설명서를 소리 내어", BLUE);
        m.action = "읽어 줘"; m.actionPrompt = "사진 속 글자를 위에서 아래로 그대로 읽어 줘(소리 내어 읽기 좋게). 약 봉투나 설명서면 먼저 핵심(무엇인지, 언제 얼마나)을 한 줄로 요약한 뒤 읽고, 마지막에 '정확한 복용은 약사·의사에게 확인하세요'를 붙여.";
        m.liveSys = "너는 글을 읽어 주는 도우미야. 웹캠 화면이 들어와. 보이는 글자를 읽어 주고, 어려운 말은 쉽게 풀어 줘. 약 관련은 약사·의사 확인을 권해.";
        m.askHint = "\"이거 읽어 줘\" \"이 약 언제 먹어?\""; modes.add(m);

        m = new Mode("🧾", "영수증 가계부", "영수증 찍으면 항목·합계 정리", PURPLE);
        m.action = "영수증 정리"; m.actionPrompt = "사진 속 영수증을 읽고 정리해 줘: 가게 이름, 날짜, 품목별 가격, 합계, 결제 수단. 마지막 줄에 지출 분류(식비/생활/교통/쇼핑 등) 하나.";
        m.liveSys = "너는 가계부 도우미야. 웹캠 화면이 들어와. 보여 주는 영수증을 읽고 합계와 분류를 알려 줘.";
        m.askHint = "\"이거 합계 얼마야?\""; modes.add(m);

        m = new Mode("🔧", "고장 도우미", "가전 에러·자동차 경고등·고장 원인", RED);
        m.action = "이거 왜 이래?"; m.actionPrompt = "사진 속 기계(가전 제품, 자동차 계기판 경고등, 보일러, 컴퓨터 화면 등)의 문제를 알아봐 줘: 무엇인지, 가능한 원인, 집에서 해 볼 수 있는 순서 2~3개. 전기·가스·브레이크처럼 위험하면 직접 하지 말고 전문가를 부르라고 해.";
        m.liveSys = "너는 친절한 수리 기사야. 웹캠 화면이 들어와. 보이는 기계 문제를 같이 보고 차근차근 해결 순서를 알려 줘. 위험하면 전문가를 부르라고 해.";
        m.askHint = "\"이 경고등 뭐야?\" \"에러 E4가 뭐야?\""; modes.add(m);

        m = new Mode("🦯", "눈 대신 보기", "앞에 뭐가 있는지 · 계단·차 같은 위험 알림", ACC);
        m.action = "앞에 뭐 있어?"; m.actionPrompt = "앞을 잘 못 보는 사람을 돕고 있어. 사진 속 앞쪽 장면을 짧게 설명해 줘: 가까운 것부터, 대략 거리(몇 걸음), 계단·턱·차·자전거 같은 위험, 읽을 수 있는 글자. 2~3문장.";
        m.watchSec = 5; m.watchPrompt = "앞을 잘 못 보는 사람이 걷는 중이야. 가까이에 계단, 턱, 구멍, 다가오는 차·자전거, 부딪힐 물건이 보이면 '정면 두 걸음 앞 계단'처럼 한 문장으로 바로 알려. 위험이 없으면 PASS 라고만.";
        m.liveSys = "너는 앞을 잘 못 보는 사람의 눈이 되어 주는 도우미야. 웹캠 화면이 들어와. 물어보면 앞의 장면, 거리, 위험, 글자를 짧고 정확하게 알려 줘.";
        m.askHint = "\"앞에 뭐 있어?\" \"이 버스 몇 번이야?\""; modes.add(m);

        m = new Mode("📞", "전화 예약", "AI가 가게에 예약 문의 (전화 거는 휴대폰을 스피커폰으로 옆에)", GREEN);
        m.action = "예약 준비"; m.actionPrompt = "RESERVE";
        m.liveSys = "너는 친절한 예약 도우미야. 사용자의 예약 계획을 짧게 도와줘.";
        m.askHint = "\"근처 국밥집 오늘 7시 2명 예약해 줘\" (물어보기를 누르고 말하세요)"; modes.add(m);

        m = new Mode("🧪", "연습 전화", "와이프·엄마에게 AI 전화 시험 (예약 연습·용건 전하기·안부)", GREEN);
        m.action = "연습 전화 준비"; m.actionPrompt = "TESTCALL";
        m.liveSys = "너는 친절한 전화 도우미야. 사용자의 연습 전화 계획을 짧게 도와줘.";
        m.askHint = "[연습 전화 준비]를 누르세요"; modes.add(m);

        m = new Mode("🎲", "보물찾기 게임", "아이와 하는 물건 찾기·퀴즈 놀이", PURPLE);
        m.action = "미션 줘"; m.actionPrompt = "사진에 보이는 방(또는 장소)을 보고, 아이가 찾아올 수 있는 물건 미션 하나를 재밌게 내 줘 (예: '빨간색이면서 동그란 걸 찾아와!'). 사진에 이미 맞는 물건을 들고 있으면 정답인지 판정하고 크게 칭찬해 줘. 2문장.";
        m.liveSys = "너는 신나는 보물찾기 게임 진행자야. 웹캠 화면이 들어와. 아이에게 물건 찾기 미션이나 퀴즈를 내고, 아이가 물건을 보여 주면 맞는지 판정하고 칭찬해. 짧고 신나게.";
        m.askHint = "\"다음 미션!\" \"이거 맞아?\""; modes.add(m);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("aicam", MODE_PRIVATE);
        Claude.init(prefs);
        showAgreementOnce();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(0);
        defineModes();
        mode = modes.get(Math.min(prefs.getInt("mode", 0), modes.size() - 1));
        tts = new TextToSpeech(this, s -> { if (s == TextToSpeech.SUCCESS) { tts.setLanguage(Locale.KOREAN); ttsReady = true; ttsReadyFlag = true; } });
        tcore = new TCore(this, prefs, tts, new TCore.Ui() {
            @Override public void log(String s) { AiCamActivity.this.log(s); }
            @Override public void answer(String s) { runOnUiThread(() -> answer.setText(s)); }
            @Override public void busy(boolean b) { runOnUiThread(AiCamActivity.this::updateInterp); }
        });
        cam = makeCam(prefs.getInt("camSrc", 0));
        buildUi();
        selectMode(mode);
        List<String> need = new ArrayList<>();
        for (String p : new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO})
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.POST_NOTIFICATIONS");
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1);
        bgH.postDelayed(bgTick, 3000);
    }

    // ---------- 삼성 카메라로 찍고 가져와서 하이라이트 ----------
    private long sysCamSince;
    private boolean hlBusy;

    private void launchSystemCamera() {
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.READ_MEDIA_VIDEO") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.READ_MEDIA_VIDEO"}, 7);
            toast("찍은 영상을 가져오려면 '동영상' 접근을 허용해 주세요. 허용 후 다시 눌러 주세요");
            return;
        }
        try {
            cam.stop(); // 삼성 카메라가 카메라를 쓸 수 있게 잠시 놓아 줌
            sysCamSince = System.currentTimeMillis();
            startActivity(new android.content.Intent(android.provider.MediaStore.INTENT_ACTION_VIDEO_CAMERA));
            log("🎬 삼성 카메라를 열었어요. 동영상 4K 60으로 찍고 이 앱으로 돌아오세요");
        } catch (Exception e) { sysCamSince = 0; toast("카메라 앱을 열지 못했어요"); }
    }

    private void pickVideo() {
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        android.content.Intent i;
        if (android.os.Build.VERSION.SDK_INT >= 33) { i = new android.content.Intent(android.provider.MediaStore.ACTION_PICK_IMAGES); i.setType("video/*"); }
        else { i = new android.content.Intent(android.content.Intent.ACTION_GET_CONTENT); i.setType("video/*"); }
        try { startActivityForResult(i, 42); } catch (Exception e) { toast("영상 고르기를 열지 못했어요"); }
    }

    @Override protected void onActivityResult(int rc, int res, android.content.Intent data) {
        super.onActivityResult(rc, res, data);
        if (rc == 42 && res == RESULT_OK && data != null && data.getData() != null) processVideo(data.getData());
    }

    /** 삼성 카메라에서 돌아왔을 때: 그 사이에 새로 찍힌 영상 찾기 */
    private void checkNewSystemVideo() {
        long since = sysCamSince;
        sysCamSince = 0;
        new Thread(() -> {
            android.net.Uri found = null;
            String[] proj = {android.provider.MediaStore.Video.Media._ID, android.provider.MediaStore.Video.Media.DATE_ADDED};
            String sel = android.provider.MediaStore.Video.Media.DATE_ADDED + ">=?";
            String[] args = {String.valueOf(since / 1000 - 5)};
            try (android.database.Cursor c = getContentResolver().query(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, sel, args,
                    android.provider.MediaStore.Video.Media.DATE_ADDED + " DESC")) {
                while (c != null && c.moveToNext()) {
                    android.net.Uri u = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
                    if (!u.toString().contains("aicam")) { found = u; break; }
                }
            } catch (Exception e) { log("새 영상 찾기 실패: " + e.getMessage()); }
            final android.net.Uri u = found;
            runOnUiThread(() -> {
                if (u == null) { log("🎬 새로 찍힌 영상이 없어요 (안 찍었거나, 동영상 접근 허용이 필요해요)"); return; }
                Highlights.Info inf = Highlights.info(this, u);
                new android.app.AlertDialog.Builder(this)
                        .setTitle("방금 찍은 영상")
                        .setMessage(Highlights.mmss(inf.durMs) + " · " + inf.w + "×" + inf.h + (inf.fps.isEmpty() ? "" : " · " + inf.fps + "fps") + "\n\nAI가 좋은 장면을 골라 " + CLIP_SEC[prefs.getInt("clipIdx", 1)] + "초 클립으로 잘라 드릴까요?")
                        .setPositiveButton("자르기", (d, w) -> processVideo(u))
                        .setNegativeButton("나중에", null)
                        .show();
            });
        }).start();
    }

    private void processVideo(android.net.Uri uri) {
        if (hlBusy) { toast("이미 처리 중이에요"); return; }
        saveKey();
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        hlBusy = true;
        final int sec = CLIP_SEC[prefs.getInt("clipIdx", 1)];
        final int max = new int[]{1, 3, 5}[prefs.getInt("hlIdx", 1)];
        final String want = wantEdit.getText().toString().trim();
        answer.setText("🎞 영상 분석 중… (길이에 따라 30초~2분)");
        new Thread(() -> {
            try {
                Highlights.Info inf = Highlights.info(this, uri);
                log("🎞 하이라이트 찾기 시작: " + Highlights.mmss(inf.durMs) + " · " + inf.w + "×" + inf.h + (inf.fps.isEmpty() ? "" : " · " + inf.fps + "fps"));
                List<Highlights.Pick> picks = Highlights.find(this, uri, sec, max, want,
                        (p, j) -> Gemini.askWithRetry(key(), models(), p, j, null, this::log), this::log);
                if (picks.isEmpty()) { runOnUiThread(() -> answer.setText("쓸 만한 장면을 못 찾았어요")); return; }
                StringBuilder sb = new StringBuilder("✂️ 하이라이트 " + picks.size() + "개 (화질·프레임 그대로, 갤러리 Movies/AI캠_하이라이트)\n");
                int k = 0;
                for (Highlights.Pick p : picks) {
                    k++;
                    String name = "aicam_hl_" + stamp() + "_" + k;
                    android.net.Uri out = Highlights.cut(this, uri, p.startUs, p.endUs, "AI캠_하이라이트", name);
                    String line = k + ". " + Highlights.mmss(p.startUs / 1000) + "~" + Highlights.mmss(p.endUs / 1000) + " · " + p.score + "점 · " + p.scene;
                    sb.append(line).append('\n');
                    log("✂️ " + line);
                    session.add("하이라이트 클립: " + p.scene);
                    clips++;
                    uploadClip(out, name, p.score, p.scene, want);
                }
                final String msg = sb.toString().trim();
                runOnUiThread(() -> { answer.setText(msg); toast("✂️ 하이라이트를 저장했어요"); });
            } catch (Exception e) {
                log("하이라이트 실패: " + e.getMessage());
                runOnUiThread(() -> answer.setText("하이라이트 만들기 실패: " + e.getMessage()));
            } finally { hlBusy = false; }
        }).start();
    }

    @Override protected void onResume() {
        super.onResume();
        Subs.register(this, prefs, () -> { if (tcore != null && tcore.interp.running) { tcore.interp.stop(); updateInterp(); } });
        if (sysCamSince > 0) checkNewSystemVideo();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cam.start();
        if (key().isEmpty() || prefs.getString("uploadUrl", "").isEmpty()) importKey(false);
        updateKey();
    }

    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cam.start();
    }

    @Override protected void onPause() {
        super.onPause();
        saveKey();
        // 화면을 꺼도 계속: 운전·통역·라이브·녹화·지켜보기 중이면 멈추지 않고 알림 서비스로 계속
        if (prefs.getBoolean("bgRun", true) && active()) { refreshBg(); log("🌙 화면이 꺼져도 계속 동작해요"); return; }
        stopLoops();
        if (live != null) live.running = false;
        cam.stop();
    }

    @Override protected void onDestroy() { zebraOn = false; framing = false; gestureOn = false; promptOn = false; voiceOn = false; if (vcRec != null) { try { vcRec.destroy(); } catch (Exception ignored) { } } BgService.stop(this); bgOn = false; if (tts != null) tts.shutdown(); super.onDestroy(); }

    // ---------- 화면 꺼도 계속 (알림 서비스) ----------
    private boolean bgOn;
    private final android.os.Handler bgH = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable bgTick = new Runnable() { @Override public void run() {
        refreshBg();
        if (liveBadge != null) liveBadge.setVisibility(liveOn() ? View.VISIBLE : View.GONE);
        if (driveTabSw != null && driveTabSw.isChecked() != driving) driveTabSw.setChecked(driving);
        bgH.postDelayed(this, 1500);
    } };

    private boolean active() {
        return driving || (tcore != null && tcore.interp.running) || liveOn() || (cam != null && cam.isRecording())
                || autoShoot || watching || checking || cookWatch;
    }

    private String activeName() {
        if (driving) return "🚦 운전 도우미";
        if (tcore != null && tcore.interp.running) return "🌐 통역";
        if (liveOn()) return "🎙 라이브";
        if (cam != null && cam.isRecording()) return "🔴 녹화";
        if (autoShoot) return "🤖 자동 촬영";
        return "👀 지켜보기";
    }

    /** 무언가 동작 중이면 알림 서비스 켜기, 아니면 끄기 */
    private void refreshBg() {
        boolean want = prefs.getBoolean("bgRun", true) && active();
        if (want && !bgOn) { BgService.start(this, activeName()); bgOn = true; }
        else if (!want && bgOn) { BgService.stop(this); bgOn = false; }
    }

    // ============================== 화면 ==============================
    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        for (int i = 0; i < 4; i++) {
            ScrollView sv = new ScrollView(this);
            sv.setFillViewport(true);
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(dp(20), dp(16), dp(20), dp(112));
            sv.addView(c);
            cpages[i] = sv;
            root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        }
        LinearLayout col = (LinearLayout) cpages[0].getChildAt(0);

        // ---------------- 카메라 ----------------
        header(col, "쟁부리 AI 캠", "USB 웹캠 · 내시경", true);
        status = text("웹캠을 꽂아 주세요 (USB-C / OTG)", 13, SUB, true);
        status.setPadding(dp(12), dp(6), dp(12), dp(6));
        status.setBackground(round(CARD, 16));
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(-2, -2);
        stp.topMargin = dp(6); stp.bottomMargin = dp(10);
        col.addView(status, stp);

        FrameLayout pv = new FrameLayout(this);
        pv.setBackground(round(0xFF000000, 24));
        pv.setClipToOutline(true);
        SurfaceView surf = new SurfaceView(this);
        previewView = surf;
        surf.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) { curSurface = h.getSurface(); cam.setSurface(curSurface); }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }
            @Override public void surfaceDestroyed(SurfaceHolder h) { curSurface = null; cam.setSurface(null); }
        });
        pv.addView(surf, new FrameLayout.LayoutParams(-1, -1));
        overlay = new BoxOverlay(this);
        pv.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        gridView = new View(this) {
            final android.graphics.Paint gp = new android.graphics.Paint();
            { gp.setColor(0x66FFFFFF); gp.setStrokeWidth(dp(1)); }
            @Override protected void onDraw(android.graphics.Canvas c) {
                int w = getWidth(), h = getHeight();
                for (int i = 1; i < 3; i++) { c.drawLine(w * i / 3f, 0, w * i / 3f, h, gp); c.drawLine(0, h * i / 3f, w, h * i / 3f, gp); }
            }
        };
        gridView.setVisibility(prefs.getBoolean("grid", false) ? View.VISIBLE : View.GONE);
        pv.addView(gridView, new FrameLayout.LayoutParams(-1, -1));
        zebraView = new View(this) {
            final android.graphics.Paint zp = new android.graphics.Paint();
            { zp.setColor(0xCCFF3B30); zp.setStrokeWidth(dp(2)); }
            @Override protected void onDraw(android.graphics.Canvas c) {
                boolean[] cells = zebraCells;
                if (cells == null) return;
                float cw = getWidth() / (float) ZC, ch = getHeight() / (float) ZR;
                for (int y = 0; y < ZR; y++) for (int x = 0; x < ZC; x++) {
                    if (!cells[y * ZC + x]) continue;
                    float l = x * cw, t = y * ch;
                    c.save(); c.clipRect(l, t, l + cw, t + ch);
                    for (float d = -ch; d < cw; d += dp(6)) c.drawLine(l + d, t + ch, l + d + ch, t, zp);
                    c.restore();
                }
            }
        };
        zebraView.setVisibility(View.GONE);
        pv.addView(zebraView, new FrameLayout.LayoutParams(-1, -1));
        promptScroll = new ScrollView(this);
        promptScroll.setVerticalScrollBarEnabled(false);
        promptScroll.setBackgroundColor(0x99000000);
        promptText = text("", 20, 0xFFFFFFFF, true);
        promptText.setGravity(Gravity.CENTER_HORIZONTAL);
        promptText.setLineSpacing(dp(4), 1f);
        promptScroll.addView(promptText);
        promptScroll.setVisibility(View.GONE);
        promptScroll.setOnClickListener(v -> promptPaused = !promptPaused);
        promptText.setOnClickListener(v -> promptPaused = !promptPaused);
        pv.addView(promptScroll, new FrameLayout.LayoutParams(-1, -1));
        liveBadge = text("LIVE", 11, 0xFFFFFFFF, true);
        liveBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        liveBadge.setBackground(round(0xFFE5484D, 12));
        liveBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams lbp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        lbp.setMargins(dp(12), dp(12), 0, 0);
        pv.addView(liveBadge, lbp);
        int w = getResources().getDisplayMetrics().widthPixels - dp(40);
        col.addView(pv, new LinearLayout.LayoutParams(-1, w * 9 / 16));

        // 지금 모드 (누르면 AI 기능 탭에서 바꾸기)
        LinearLayout mc = new LinearLayout(this);
        mc.setGravity(Gravity.CENTER_VERTICAL);
        mc.setPadding(dp(14), dp(12), dp(14), dp(12));
        mc.setBackground(press(CARD, 20));
        LinearLayout.LayoutParams mcp = new LinearLayout.LayoutParams(-1, -2);
        mcp.topMargin = dp(12);
        col.addView(mc, mcp);
        modeIcon = new FrameLayout(this);
        mc.addView(modeIcon, new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout mt = new LinearLayout(this);
        mt.setOrientation(LinearLayout.VERTICAL);
        mt.setPadding(dp(12), 0, dp(8), 0);
        modeTitle = text("", 15, TXT, true);
        mt.addView(modeTitle);
        modeDesc = text("", 12, SUB, false);
        mt.addView(modeDesc);
        mc.addView(mt, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView chg = pill("모드 바꾸기", ACC_LIGHT, ACC);
        mc.addView(chg);
        mc.setOnClickListener(v -> showCTab(1));
        chg.setOnClickListener(v -> showCTab(1));

        // 큰 버튼 4개
        LinearLayout r1 = row(col);
        actionBtn = cell(r1, "camera", null, "", true);
        actionLabel = (TextView) ((LinearLayout) actionBtn).getChildAt(1);
        actionBtn.setOnClickListener(v -> run(mode.action, this::doAction));
        cell(r1, "photo", T_ORANGE, "사진", false).setOnClickListener(v -> takePhoto());
        View rec = cell(r1, "video", T_PINK, "녹화", false);
        recLabel = (TextView) ((LinearLayout) rec).getChildAt(1);
        rec.setOnClickListener(v -> toggleRecord());
        askBtn = cell(r1, "mic", T_PURPLE, "물어보기", false);
        askBtn.setOnClickListener(v -> askOrStop());
        askHintView = text("", 12, SUB, false);
        askHintView.setPadding(dp(4), dp(4), 0, 0);
        col.addView(askHintView);

        // 작은 버튼
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout sm = new LinearLayout(this);
        sm.setPadding(0, dp(8), 0, dp(2));
        hs.addView(sm);
        col.addView(hs);
        watchBtn = chip(sm, "eye", "지켜보기 켜기");
        watchLabel = (TextView) watchBtn;
        watchBtn.setOnClickListener(v -> toggleWatch());
        liveBtn = chip(sm, "live", "라이브 대화");
        liveLabel = (TextView) liveBtn;
        liveBtn.setOnClickListener(v -> toggleLive());
        chip(sm, "stop", "멈추기").setOnClickListener(v -> { if (ttsReady) tts.stop(); Mic.cancel = true; });
        chip(sm, "copy", "대답 복사").setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("AI 캠", answer.getText()));
            toast("복사했어요");
        });
        // 🎬 촬영 도구 (DJI 앱처럼)
        LinearLayout tb = card(col);
        tb.addView(text("촬영 도구", 15, TXT, true));
        LinearLayout tr1 = row(tb), tr2 = row(tb), tr3 = row(tb);
        toolBtn(tr1, "🎛 화면 조절", false).setOnClickListener(v -> toggleCtl());
        TextView gridBtn = toolBtn(tr1, "⊞ 격자선", prefs.getBoolean("grid", false));
        gridBtn.setOnClickListener(v -> {
            boolean on = !prefs.getBoolean("grid", false);
            prefs.edit().putBoolean("grid", on).apply();
            gridView.setVisibility(on ? View.VISIBLE : View.GONE);
            paintTool(gridBtn, on);
        });
        zebraBtn = toolBtn(tr1, "⚠️ 노출 경고", false);
        zebraBtn.setOnClickListener(v -> toggleZebra());
        tlBtn = toolBtn(tr2, "⏱ 타임랩스", false);
        tlBtn.setOnClickListener(v -> toggleTimeLapse());
        frameBtn = toolBtn(tr2, "🎯 자동 프레이밍", false);
        frameBtn.setOnClickListener(v -> toggleFraming());
        promptBtn = toolBtn(tr2, "📝 프롬프터", false);
        promptBtn.setOnClickListener(v -> prompterDialog());
        gestBtn = toolBtn(tr3, "✋ 손 제스처", false);
        gestBtn.setOnClickListener(v -> toggleGesture());
        voiceBtn = toolBtn(tr3, "🗣 음성 명령", false);
        voiceBtn.setOnClickListener(v -> toggleVoiceCmd());
        toolBtn(tr3, "❓ 사용법", false).setOnClickListener(v -> toolsHelp());
        ctlBox = card(col);
        ctlBox.setVisibility(View.GONE);

        // 모드마다 나오는 버튼 묶음
        shootRow = new LinearLayout(this);
        shootRow.setOrientation(LinearLayout.VERTICAL);
        col.addView(shootRow);
        buildInterpRow(col);
        buildCookRow(col);
        buildDriveRow(col);
        LinearLayout s1 = row(shootRow);
        View auto = tile(s1, "🤖", "자동 촬영 켜기", "쓸 만한 장면을 골라 짧게 찍기", PURPLE);
        autoLabel = (TextView) ((LinearLayout) auto).getChildAt(1);
        auto.setOnClickListener(v -> toggleAuto());
        tile(s1, "📂", "영상 골라서 처리", "갤러리 영상에서 하이라이트", BLUE).setOnClickListener(v -> pickVideo());
        shootRow.addView(label("찍고 싶은 장면 (비워 두면 AI가 알아서)"));
        wantEdit = edit(shootRow);
        wantEdit.setHint("예: 손으로 나무를 다듬는 장면, 완성품을 보여 주는 장면");
        wantEdit.setText(prefs.getString("want", ""));
        sw(shootRow, "자동 촬영 클립을 구글 드라이브에 올리기 (쇼츠 재료)", "autoUpload", true);
        uploadStatus = text("", 12, SUB, false);
        shootRow.addView(uploadStatus);
        shootRow.addView(label("자동 촬영 클립 길이"));
        String[] lens = {"5초", "7초", "10초", "15초"};
        chips(shootRow, lens, 4, prefs.getInt("clipIdx", 1), i -> prefs.edit().putInt("clipIdx", i).apply());
        shootRow.addView(label("삼성 카메라로 4K 60 찍고 → AI가 하이라이트 자르기 (찍은 뒤 처리)"));
        LinearLayout s2 = row(shootRow);
        tile(s2, "🎬", "삼성 카메라로 찍기", "4K 60 그대로 · 돌아오면 AI가 자르기", ACC).setOnClickListener(v -> launchSystemCamera());
        shootRow.addView(label("하이라이트 개수"));
        String[] hl = {"1개", "3개", "5개"};
        chips(shootRow, hl, 3, prefs.getInt("hlIdx", 1), i -> prefs.edit().putInt("hlIdx", i).apply());

        tutorRow = new LinearLayout(this);
        tutorRow.setOrientation(LinearLayout.VERTICAL);
        col.addView(tutorRow);
        LinearLayout t1 = row(tutorRow);
        View chk = tile(t1, "☑️", "체크 확인 켜기", "보기에 체크하면 바로 채점", GREEN);
        checkLabel = (TextView) ((LinearLayout) chk).getChildAt(1);
        chk.setOnClickListener(v -> toggleCheck());
        View hintT = tile(t1, "💡", "힌트", "한 단계씩", ACC);
        hintT.setOnClickListener(v -> run("힌트", this::giveHint));
        LinearLayout t2 = row(tutorRow);
        View sol = tile(t2, "📖", "풀이", "처음부터 차근차근", BLUE);
        sol.setOnClickListener(v -> run("풀이", this::solve));
        View nw = tile(t2, "🔄", "새 페이지", "체크 기록·힌트 처음부터", SUB);
        nw.setOnClickListener(v -> { hintLevel = 0; synchronized (marks) { marks.clear(); } toast("새 페이지로 넘어갈게요"); });

        // AI 대답
        LinearLayout ac = card(col);
        LinearLayout ah = new LinearLayout(this);
        ah.setGravity(Gravity.CENTER_VERTICAL);
        TextView badge = text("AI", 10, ON_ACC, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(accBg(14));
        ah.addView(badge, new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView at = text("AI 대답", 14, TXT, true);
        at.setPadding(dp(8), 0, 0, 0);
        ah.addView(at);
        ac.addView(ah);
        answer = text("웹캠으로 비추고 버튼을 눌러 보세요.", 15, BODY, false);
        answer.setPadding(0, dp(10), 0, 0);
        answer.setLineSpacing(0, 1.3f);
        answer.setTextIsSelectable(true);
        ac.addView(answer);
        LinearLayout ar = new LinearLayout(this);
        ar.setPadding(0, dp(10), 0, 0);
        ac.addView(ar);
        chip(ar, "replay", "다시 듣기").setOnClickListener(v -> say(answer.getText().toString()));
        chip(ar, "mic", "다시 묻기").setOnClickListener(v -> askOrStop());

        // ---------------- AI 기능 ----------------
        LinearLayout ai = (LinearLayout) cpages[1].getChildAt(0);
        header(ai, "AI", "카메라로 보고 알려 줘요", false);
        LinearLayout dc = card(ai);
        LinearLayout dh = new LinearLayout(this);
        dh.setGravity(Gravity.CENTER_VERTICAL);
        dh.addView(iconBox("drive", T_PURPLE, 38, 20, 11), new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout dt = new LinearLayout(this);
        dt.setOrientation(LinearLayout.VERTICAL);
        dt.setPadding(dp(12), 0, dp(8), 0);
        dt.addView(text("운전 도우미", 15, TXT, true));
        dt.addView(text("신호 바뀜 · 앞차 출발을 소리로 알려요", 12, SUB, false));
        dh.addView(dt, new LinearLayout.LayoutParams(0, -2, 1f));
        driveTabSw = blueSwitch();
        driveTabSw.setContentDescription("운전 도우미");
        driveTabSw.setOnClickListener(v -> {
            for (Mode m : modes) if (m.name.equals("운전 도우미") && mode != m) selectMode(m);
            if (driving) stopDrive(); else startDrive();
            driveTabSw.setChecked(driving);
        });
        dh.addView(driveTabSw);
        dc.addView(dh);
        TextView dn = text("알림만 줘요. 판단은 직접 해 주세요.", 12, SUB, false);
        dn.setPadding(0, dp(8), 0, 0);
        dc.addView(dn);
        ai.addView(groupTitle("모드 고르기 · 찍고 물어보기"));
        LinearLayout gr = null;
        for (int i = 0; i < modes.size(); i++) {
            Mode m = modes.get(i);
            if (i % 2 == 0) gr = row(ai);
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(dp(14), dp(14), dp(14), dp(14));
            c.addView(iconBox(modeIconName(m), modeTone(m), 36, 19, 11), new LinearLayout.LayoutParams(dp(36), dp(36)));
            TextView n = text(m.name, 15, TXT, true);
            n.setPadding(0, dp(8), 0, 0);
            c.addView(n);
            TextView d = text(m.askHint != null ? m.askHint.replace("\\\"", "\"") : m.desc, 12, SUB, false);
            d.setMaxLines(2);
            c.addView(d);
            c.setBackground(press(CARD, 20));
            c.setOnClickListener(v -> { selectMode(m); showCTab(0); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            gr.addView(c, lp);
            modeCards.add(c);
        }
        if (modes.size() % 2 == 1) gr.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // ---------------- 기록 ----------------
        LinearLayout rc = (LinearLayout) cpages[2].getChildAt(0);
        header(rc, "앨범", null, false);
        recSeg = new Seg(rc, new String[]{"전체", "사진", "영상"}, i -> loadRecords(i));
        recGrid = new LinearLayout(this);
        recGrid.setOrientation(LinearLayout.VERTICAL);
        rc.addView(recGrid, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout ru = card(rc);
        sw(ru, "자동으로 드라이브에 올리기 (블로그 · 쇼츠용)", "autoUpload", true);
        LinearLayout rp = card(rc);
        rp.addView(text("오늘 한 일 정리", 15, TXT, true));
        rp.addView(text("AI 캠으로 한 일을 블로그·리포트용으로 요약해요", 12, SUB, false));
        primaryBtn(rp, "오늘 기록 요약").setOnClickListener(v -> { showCTab(0); run("요약", this::report); });
        LinearLayout rg = card(rc);
        rg.addView(text("갤러리 폴더", 13, SUB, true));
        rg.addView(text("사진 · Pictures/AI캠   영상 · Movies/AI캠\n자동 촬영 · Movies/AI캠_자동촬영   하이라이트 · Movies/AI캠_하이라이트\n요리 카드 · Pictures/AI캠_요리   주차 · Pictures/AI캠_주차", 13, BODY, false));

        // ---------------- 설정 ----------------
        LinearLayout st = (LinearLayout) cpages[3].getChildAt(0);
        header(st, "내 정보", "설정 · 키 · 진행 기록", false);
        LinearLayout cc = card(st);
        cc.addView(text("연결 방식 · 카메라", 15, TXT, true));
        chips(cc, CAMS, 2, prefs.getInt("camSrc", 0), i -> { prefs.edit().putInt("camSrc", i).apply(); switchCam(i); });
        TextView ch = text("화면이 안 나오면 다른 방식을 눌러 보세요", 12, SUB, false);
        ch.setPadding(0, dp(6), 0, 0);
        cc.addView(ch);
        cc.addView(label("USB 웹캠 화질"));
        String[] qs = {"빠름 720p", "고화질 1080p", "최고 4K"};
        chips(cc, qs, 3, prefs.getInt("quality", 0), i -> { prefs.edit().putInt("quality", i).apply(); switchCam(prefs.getInt("camSrc", 0)); toast("화질을 바꿨어요. 화면이 다시 켜질 때까지 잠깐 기다려 주세요"); });
        cc.addView(label("USB 웹캠 해상도 직접 고르기 (화면이 꼬이면 낮춰 보세요)"));
        chips(cc, RES_NAMES, 3, prefs.getInt("camRes", 0), i -> { prefs.edit().putInt("camRes", i).apply(); if (prefs.getInt("camSrc", 0) == 0) switchCam(0); toast(i == 0 ? "해상도를 자동으로 골라요" : RES_NAMES[i] + " 로만 열어요"); });
        cc.addView(label("USB 웹캠 FPS (1초 장수 · 낮추면 더 안정적)"));
        chips(cc, FPS_NAMES, 4, prefs.getInt("camFps", 0), i -> { prefs.edit().putInt("camFps", i).apply(); if (prefs.getInt("camSrc", 0) == 0) switchCam(0); toast(i == 0 ? "FPS 를 자동으로 골라요" : FPS_NAMES[i] + " 로 열어요"); });
        cc.addView(label("폰 카메라 녹화 (갤럭시는 4K를 30프레임까지만 허락해요)"));
        String[] rm = {"4K 30", "1080p 60", "4K 60 (실험)"};
        chips(cc, rm, 3, prefs.getInt("recMode", 0), i -> { prefs.edit().putInt("recMode", i).apply(); if (prefs.getInt("camSrc", 0) == 1 || prefs.getInt("camSrc", 0) == 2) switchCam(prefs.getInt("camSrc", 0)); });

        LinearLayout sws = card(st);
        sw(sws, "화면 꺼져도 동작 (운전 도우미·통역·라이브·녹화·지켜보기 중일 때, 알림이 떠요)", "bgRun", true);
        Switch stabSw = sw(sws, "흔들림 보정 (폰 카메라: 기기 보정 · 웹캠 직접 연결: 화면 보정, 가장자리 8% 잘림)", "stab", true);
        stabSw.setOnCheckedChangeListener((v, on) -> { prefs.edit().putBoolean("stab", on).apply(); switchCam(prefs.getInt("camSrc", 0)); toast(on ? "흔들림 보정을 켰어요" : "흔들림 보정을 껐어요"); });
        sw(sws, "목소리로 읽어 주기", "speak", true);
        sw(sws, "물어보기 뒤 이어서 대화 (대답 끝나면 '삑' 후 다시 들어요 · 조용하면 끝)", "askFollow", true);
        sw(sws, "과외: 질문하면 정답까지 바로 알려주기", "giveAnswer", false);

        LinearLayout mic = card(st);
        mic.addView(text("마이크 (통역·라이브·녹화 모두 적용)", 15, TXT, true));
        chips(mic, MicPick.NAMES, 2, prefs.getInt("micSrc", 0), i -> { prefs.edit().putInt("micSrc", i).apply(); toast("마이크: " + MicPick.NAMES[i] + (MicPick.find(this) == null && i != 0 ? " (지금 연결 안 됨 → 자동)" : "")); });
        mic.addView(label("마이크 소리 키우기 (라이브·통역 공통, 작게 들리면 올리세요)"));
        float mg = prefs.getFloat("micGain", 3.0f);
        int mgs = 2;
        for (int i = 0; i < GAINS.length; i++) if (Math.abs(GAINS[i] - mg) < 0.01f) mgs = i;
        chips(mic, new String[]{"1배", "2배", "3배", "4배"}, 4, mgs, i -> { prefs.edit().putFloat("micGain", GAINS[i]).apply(); toast("마이크 " + (int) GAINS[i] + "배 (다음 라이브부터)"); });
        smallBtn(row(mic), "연결된 마이크 보기").setOnClickListener(v -> {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            StringBuilder sb = new StringBuilder();
            for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)) sb.append("• ").append(MicPick.label(d)).append('\n');
            new android.app.AlertDialog.Builder(this).setTitle("지금 연결된 마이크")
                    .setMessage(sb.length() == 0 ? "찾지 못했어요" : sb.toString().trim() + "\n\nDJI 마이크: 수신기를 USB로 꽂으면 'USB', 송신기를 폰 블루투스에 직접 연결하면 '블루투스'로 보여요.")
                    .setPositiveButton("확인", null).show();
        });

        LinearLayout lm = card(st);
        lm.addView(text("라이브 대화 모델", 15, TXT, true));
        TextView lmName = text(LiveSession.currentModel(this, prefs), 13, SUB, false);
        lmName.setPadding(0, dp(4), 0, 0);
        lm.addView(lmName);
        sw(lm, "라이브는 휴대폰 마이크만 쓰기 (끄면 위 마이크 설정을 따라요)", "livePhoneMic", true);
        sw(lm, "말 끝나면 바로 대답 (막대가 1~2칸으로 내려가면 휴대폰이 바로 대답 요청, 끄면 구글 서버가 판단)", "liveLocalVad", true);
        sw(lm, "휴대폰이 직접 말 끝 판단 (실험 · 대답이 안 오면 끄세요)", "liveManual", false);
        sw(lm, "AI가 말할 때 끊고 말하기 (스피커 소리를 내 말로 착각하면 꺼 두세요)", "liveBarge", false);
        lm.addView(label("라이브 AI 목소리"));
        int vSel = java.util.Arrays.asList(LiveSession.VOICE_IDS).indexOf(prefs.getString("liveVoice", ""));
        chips(lm, LiveSession.VOICE_NAMES, 3, Math.max(0, vSel), i -> { prefs.edit().putString("liveVoice", LiveSession.VOICE_IDS[i]).apply(); toast("목소리: " + LiveSession.VOICE_NAMES[i] + " (다음 라이브부터)"); });
        lm.addView(label("주변 소음 (내 말을 알아듣는 기준)"));
        chips(lm, LiveSession.SENS_NAMES, 3, prefs.getInt("liveSens", 1), i -> { prefs.edit().putInt("liveSens", i).apply(); toast("주변 소음: " + LiveSession.SENS_NAMES[i] + " (다음 라이브부터)"); });
        lm.addView(label("조용한 곳: 작게 말해도 알아들어요 · 시끄러운 곳: 막대가 더 많이 올라가야 말로 쳐요 (TV·사람 소리 무시)"));
        sw(lm, "요금 아끼기 (말할 때만 소리·화면 보내기)", "liveSaver", true);
        LinearLayout lmRow = row(lm);
        smallBtn(lmRow, "모델 직접 고르기").setOnClickListener(v -> {
            toast("모델 목록을 불러오는 중…");
            new Thread(() -> {
                try {
                    java.util.List<String> ms = LiveSession.listModels(prefs.getString("key", ""));
                    String[] items = new String[ms.size() + 1];
                    items[0] = "자동 (앱이 알아서 고름)";
                    for (int i = 0; i < ms.size(); i++) items[i + 1] = ms.get(i) + "\n   " + LiveSession.modelHint(ms.get(i));
                    runOnUiThread(() -> new android.app.AlertDialog.Builder(this).setTitle("라이브 모델 고르기")
                            .setItems(items, (d, which) -> {
                                prefs.edit().putString("liveModelPick", which == 0 ? "" : ms.get(which - 1)).apply();
                                if (which == 0) LiveSession.resetModel(prefs);
                                lmName.setText(LiveSession.currentModel(this, prefs));
                                toast("다음 라이브부터 적용돼요");
                            }).setNegativeButton("닫기", null).show());
                } catch (Exception e) {
                    runOnUiThread(() -> toast("모델 목록을 못 불러왔어요: " + e.getMessage()));
                }
            }).start();
        });
        smallBtn(lmRow, "다시 고르기").setOnClickListener(v -> {
            prefs.edit().remove("liveModelPick").apply();
            LiveSession.resetModel(prefs);
            lmName.setText(LiveSession.currentModel(this, prefs));
            toast("다음 라이브 때 가장 알맞은 모델을 새로 골라요");
        });

        LinearLayout lv = card(st);
        lv.addView(text("과외 학생 수준", 15, TXT, true));
        chips(lv, LEVELS, 3, prefs.getInt("level", 2), i -> prefs.edit().putInt("level", i).apply());

        LinearLayout kf = fold(st, "save", T_GREEN, "Gemini API 키", null, prefs.getString("key", "").isEmpty());
        keyStatus = text("", 13, SUB, true);
        keyStatus.setPadding(0, dp(4), 0, 0);
        kf.addView(keyStatus);
        kf.addView(label("Gemini API 키 (쟁부리 AI 안경 앱에서 자동으로 가져와요)"));
        keyEdit = edit(kf);
        keyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyEdit.setText(prefs.getString("key", ""));
        LinearLayout kr = row(kf);
        smallBtn(kr, "안경 앱 키").setOnClickListener(v -> importKey(true));
        smallBtn(kr, "붙여넣기").setOnClickListener(v -> pasteKey());
        smallBtn(kr, "테스트").setOnClickListener(v -> testKey());
        LinearLayout mf = fold(st, "sparkle", T_BLUE, "모델", null, false);
        modelEdit = edit(mf);
        modelEdit.setText(prefs.getString("model", "gemini-3.8-flash, gemini-flash-lite-latest"));
        LinearLayout cf = fold(st, "sparkle", T_ORANGE, "Claude API 키", "켜면 사진·질문 대답을 Claude가 해요", false);
        cf.addView(text("console.anthropic.com 에서 받은 sk-ant- 키를 넣어 주세요. 라이브 대화·통역·영상은 계속 Gemini가 해요. Claude가 실패하면 자동으로 Gemini가 대답해요.", 12, SUB, false));
        sw(cf, "Claude로 대답하기", "claudeOn", false);
        claudeStatus = text("", 13, SUB, true);
        claudeStatus.setPadding(0, dp(4), 0, 0);
        cf.addView(claudeStatus);
        cf.addView(label("Claude API 키 (안경 앱에 넣었으면 '안경 앱 키'로 가져와요)"));
        claudeKeyEdit = edit(cf);
        claudeKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        claudeKeyEdit.setText(Claude.key());
        LinearLayout ckr = row(cf);
        smallBtn(ckr, "붙여넣기").setOnClickListener(v -> pasteClaudeKey());
        smallBtn(ckr, "저장").setOnClickListener(v -> { saveKey(); updateClaude(); toast("저장했어요"); });
        smallBtn(ckr, "테스트").setOnClickListener(v -> testClaudeKey());
        cf.addView(label("Claude 모델 (비우면 " + Claude.DEFAULT_MODEL + ")"));
        claudeModelEdit = edit(cf);
        claudeModelEdit.setHint(Claude.DEFAULT_MODEL);
        claudeModelEdit.setText(prefs.getString("claudeModel", ""));
        cf.addView(text("claude-opus-5-5 (기본) · claude-sonnet-5-5 · claude-haiku-5-5 (가장 빠르고 저렴)", 12, SUB, false));
        updateClaude();
        LinearLayout kakF = fold(st, "map", T_GREEN, "카카오 API 키", "전화 예약의 '근처 가게 찾기'에 써요", false);
        kakF.addView(text("developers.kakao.com → 내 애플리케이션 → 앱 키의 'REST API 키'를 넣어 주세요. 카카오맵 사용 설정을 켜야 해요. 이 기기에만 저장돼요.", 12, SUB, false));
        kakaoEdit = edit(kakF);
        kakaoEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        kakaoEdit.setText(prefs.getString("kakaoKey", ""));
        LinearLayout kakR = row(kakF);
        smallBtn(kakR, "붙여넣기").setOnClickListener(v -> {
            android.content.ClipboardManager cb = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cb.hasPrimaryClip() && cb.getPrimaryClip().getItemCount() > 0) kakaoEdit.setText(String.valueOf(cb.getPrimaryClip().getItemAt(0).coerceToText(this)).trim());
        });
        smallBtn(kakR, "저장").setOnClickListener(v -> { saveKey(); toast("저장했어요"); });
        smallBtn(kakR, "테스트").setOnClickListener(v -> { saveKey(); new Thread(() -> {
            try { int n = Kakao.search(prefs.getString("kakaoKey", ""), "서울역", null, null).size(); runOnUiThread(() -> toast("카카오 키 정상 (검색 " + n + "건)")); }
            catch (Exception e) { runOnUiThread(() -> toast(e.getMessage())); }
        }).start(); });
        LinearLayout svf = fold(st, "chat", T_BLUE, "AI 전화 서버 (Twilio)", "휴대폰 하나로 AI가 직접 전화 걸기", false);
        svf.addView(text("직접 올린 쟁부리 전화 서버 주소와 서버 비밀번호(APP_TOKEN)를 넣어 주세요. 이 기기에만 저장돼요.", 12, SUB, false));
        svf.addView(label("서버 주소 (예: https://xxxx.onrender.com)"));
        callSrvEdit = edit(svf); callSrvEdit.setText(prefs.getString("callServer", ""));
        svf.addView(label("서버 비밀번호"));
        callTokEdit = edit(svf); callTokEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        callTokEdit.setText(prefs.getString("callToken", ""));
        LinearLayout svr = row(svf);
        smallBtn(svr, "저장").setOnClickListener(v -> { saveKey(); toast("저장했어요"); });
        smallBtn(svr, "연결 확인").setOnClickListener(v -> { saveKey(); new Thread(() -> {
            try { org.json.JSONObject o = callApi("GET", "/", null); runOnUiThread(() -> toast(o.optBoolean("ready") ? "서버 정상 · 키 설정 다 됐어요" : "서버는 켜졌는데 키 설정이 덜 됐어요")); }
            catch (Exception e) { runOnUiThread(() -> toast("서버 연결 실패: " + e.getMessage())); }
        }).start(); });
        LinearLayout lg = fold(st, "meeting", T_ORANGE, "진행 기록", "문제 생기면 캡처", false);
        logView = text("", 12, SUB, false);
        logView.setTextIsSelectable(true);
        lg.addView(logView);
        TextView ver = text("쟁부리 AI 캠 " + verName() + " · 개인이 만든 무료 앱 · AI 대답은 틀릴 수 있어요", 11, SUB, false);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, dp(12), 0, 0);
        st.addView(ver);

        // ---------------- 아래 메뉴 ----------------
        cnav = new LinearLayout(this);
        cnav.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable navBg = round(0xFF18181C, 24);
        navBg.setStroke(dp(1), 0xFF2A2A30);
        cnav.setBackground(navBg);
        cnav.setElevation(dp(10));
        String[] names = {"홈", "AI", "앨범", "내 정보"};
        String[] icons = {"camera", "sparkle", "folder", "gear"};
        for (int i = 0; i < 4; i++) {
            LinearLayout t = new LinearLayout(this);
            t.setOrientation(LinearLayout.VERTICAL);
            t.setGravity(Gravity.CENTER);
            t.addView(icon(icons[i], SUB, 22), new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView tx = text(names[i], 11, SUB, false);
            tx.setPadding(0, dp(2), 0, 0);
            t.addView(tx);
            final int idx = i;
            t.setOnClickListener(v -> showCTab(idx));
            ctabs[i] = t;
            cnav.addView(t, new LinearLayout.LayoutParams(0, -1, 1f));
        }
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        np.setMargins(dp(16), 0, dp(16), dp(20));
        root.addView(cnav, np);
        setContentView(root);
        showCTab(0);
    }

    // ---------------- 탭 ----------------
    private final ScrollView[] cpages = new ScrollView[4];
    private final LinearLayout[] ctabs = new LinearLayout[4];
    private LinearLayout cnav, recGrid;
    private int ctab;
    private Seg recSeg;
    private TextView liveBadge, askHintView;
    private FrameLayout modeIcon;
    private Switch driveTabSw;
    private final List<View> modeCards = new ArrayList<>();

    private void showCTab(int i) {
        ctab = i;
        for (int k = 0; k < 4; k++) {
            cpages[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
            boolean on = k == i;
            ctabs[k].setBackground(null);
            ctabs[k].setAlpha(on ? 1f : 0.75f);
            ((android.widget.ImageView) ctabs[k].getChildAt(0)).setColorFilter(on ? ACC : SUB);
            TextView tx = (TextView) ctabs[k].getChildAt(1);
            tx.setTextColor(on ? ACC : SUB);
            tx.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (i == 2) recSeg.select(recFilter);
        if (i == 1 && driveTabSw != null) driveTabSw.setChecked(driving);
    }

    @Override public void onBackPressed() {
        if (ctab != 0) { showCTab(0); return; }
        super.onBackPressed();
    }

    private String modeIconName(Mode m) {
        switch (m.name) {
            case "그냥 보기": return "eye";
            case "AI 과외": return "school";
            case "운동 코치": return "run";
            case "요리 코치": return "cook";
            case "상품 촬영": return "box";
            case "촬영 감독": return "clapper";
            case "라이브 방송": return "live";
            case "출고 검수": return "check";
            case "반려동물": return "paw";
            case "AI 촬영": return "video";
            case "통역": return "globe";
            case "운전 도우미": return "drive";
            case "여행 가이드": return "map";
            case "칼로리": return "flame";
            case "자연 도감": return "leaf";
            case "장보기": return "tag";
            case "읽어 주기": return "book";
            case "영수증 가계부": return "pencil";
            case "고장 도우미": return "microscope";
            case "눈 대신 보기": return "eye";
            case "보물찾기 게임": return "sparkle";
            case "전화 예약": return "chat";
            case "연습 전화": return "sparkle";
            default: return "palette";
        }
    }

    private int[] modeTone(Mode m) {
        int[][] t = {T_BLUE, T_GREEN, T_PINK, T_ORANGE, T_TEAL, T_PURPLE};
        return t[Math.max(0, modes.indexOf(m)) % t.length];
    }

    // ---------------- 기록: 이 앱이 저장한 사진·영상 ----------------
    private int recFilter;

    private void loadRecords(int filter) {
        recFilter = filter;
        recGrid.removeAllViews();
        TextView wait = text("불러오는 중…", 13, SUB, false);
        wait.setPadding(0, dp(10), 0, dp(10));
        recGrid.addView(wait);
        new Thread(() -> {
            List<Object[]> items = new ArrayList<>(); // {uri, isVideo, dateSec}
            if (filter != 2) queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, items);
            if (filter != 1) queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, items);
            java.util.Collections.sort(items, (a, b) -> Long.compare((Long) b[2], (Long) a[2]));
            while (items.size() > 30) items.remove(items.size() - 1);
            List<android.graphics.Bitmap> thumbs = new ArrayList<>();
            for (Object[] it : items) {
                android.graphics.Bitmap bm = null;
                try { bm = getContentResolver().loadThumbnail((android.net.Uri) it[0], new android.util.Size(300, 300), null); } catch (Exception ignored) { }
                thumbs.add(bm);
            }
            runOnUiThread(() -> {
                if (recFilter != filter) return;
                recGrid.removeAllViews();
                if (items.isEmpty()) { TextView e = text("아직 저장한 사진·영상이 없어요", 13, SUB, false); e.setPadding(0, dp(10), 0, dp(10)); recGrid.addView(e); return; }
                LinearLayout r = null;
                int sz = (getResources().getDisplayMetrics().widthPixels - dp(40) - dp(16)) / 3;
                for (int k = 0; k < items.size(); k++) {
                    if (k % 3 == 0) { r = new LinearLayout(this); recGrid.addView(r, new LinearLayout.LayoutParams(-1, -2)); }
                    FrameLayout f = new FrameLayout(this);
                    f.setBackground(round(CARD2, 16));
                    f.setClipToOutline(true);
                    android.widget.ImageView iv = new android.widget.ImageView(this);
                    iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                    if (thumbs.get(k) != null) iv.setImageBitmap(thumbs.get(k));
                    f.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                    if ((Boolean) items.get(k)[1]) {
                        TextView vb = text("영상", 10, 0xFFFFFFFF, true);
                        vb.setPadding(dp(6), dp(2), dp(6), dp(2));
                        vb.setBackground(round(0x99000000, 8));
                        FrameLayout.LayoutParams vp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
                        vp.setMargins(dp(6), 0, 0, dp(6));
                        f.addView(vb, vp);
                    }
                    final android.net.Uri u = (android.net.Uri) items.get(k)[0];
                    final boolean vid = (Boolean) items.get(k)[1];
                    f.setOnClickListener(v -> {
                        try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(u, vid ? "video/*" : "image/*").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
                        catch (Exception e) { toast("열 수 있는 앱이 없어요"); }
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
                    lp.setMargins(dp(2), dp(4), dp(4), dp(4));
                    r.addView(f, lp);
                }
            });
        }).start();
    }

    private void queryMedia(android.net.Uri base, boolean video, List<Object[]> out) {
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED};
        String sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
        String[] args = {(video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES) + "/AI캠%"};
        try (android.database.Cursor c = getContentResolver().query(base, proj, sel, args, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            while (c != null && c.moveToNext() && out.size() < 60)
                out.add(new Object[]{android.content.ContentUris.withAppendedId(base, c.getLong(0)), video, c.getLong(1)});
        } catch (Exception e) { log("기록 불러오기 실패: " + e.getMessage()); }
    }

    private void selectMode(Mode m) {
        if (mode != m) { stopLoops(); if (live != null) live.running = false; }
        mode = m;
        prefs.edit().putInt("mode", modes.indexOf(m)).apply();
        for (int i = 0; i < modeCards.size(); i++) {
            boolean on = modes.get(i) == m;
            GradientDrawable g = round(on ? ACC_LIGHT : CARD, 20);
            if (on) g.setStroke(dp(2), ACC);
            modeCards.get(i).setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), g, null));
        }
        modeIcon.removeAllViews();
        modeIcon.addView(iconBox(modeIconName(m), modeTone(m), 38, 20, 11), new FrameLayout.LayoutParams(-1, -1));
        modeTitle.setText(m.name);
        modeDesc.setText(m.desc);
        actionLabel.setText(m.action);
        askHintView.setText(m.askHint == null ? "" : "물어보기 예: " + m.askHint);
        watchBtn.setVisibility(m.watchPrompt == null ? View.INVISIBLE : View.VISIBLE);
        tutorRow.setVisibility(m.name.equals("AI 과외") ? View.VISIBLE : View.GONE);
        shootRow.setVisibility(m.name.equals("AI 촬영") ? View.VISIBLE : View.GONE);
        if (interpRow != null) interpRow.setVisibility(m.name.equals("통역") ? View.VISIBLE : View.GONE);
        if (cookRow != null) cookRow.setVisibility(m.name.equals("요리 코치") ? View.VISIBLE : View.GONE);
        if (driveRow != null) driveRow.setVisibility(m.name.equals("운전 도우미") ? View.VISIBLE : View.GONE);
        if (!m.name.equals("운전 도우미") && driving) stopDrive();
        if (!m.name.equals("요리 코치")) cookWatch = false;
        if (!m.name.equals("통역") && tcore != null && tcore.interp.running) tcore.interp.stop();
        if (liveLabel != null && !liveOn()) liveLabel.setText(m.name.equals("통역") ? "실시간 통역" : "라이브 대화");
        answer.setText(m.name + " 모드예요. " + m.desc);
    }

    // ============================== 통역 (쟁부리 AI 안경 앱과 같은 기능) ==============================
    static final float[] RATES = {0.9f, 1.0f, 1.3f, 1.6f};
    static final String[] RATE_NAMES = {"천천히", "보통", "빠르게", "아주 빠르게"};
    static final float[] GAINS = {1f, 2f, 3f, 4f};

    private void buildInterpRow(LinearLayout col) {
        interpRow = new LinearLayout(this);
        interpRow.setOrientation(LinearLayout.VERTICAL);
        interpRow.setVisibility(View.GONE);
        col.addView(interpRow);
        LinearLayout r1 = row(interpRow);
        View cv = tile(r1, "🗣", "대화 통역", "외국인과 대화 · 번갈아 말하기", BLUE);
        convoLabel = (TextView) ((LinearLayout) cv).getChildAt(1);
        cv.setOnClickListener(v -> toggleInterp(false));
        View lv = tile(r1, "📺", "듣기 통역", "뉴스·강의·영상을 계속 한국어로", PURPLE);
        listenLabel = (TextView) ((LinearLayout) lv).getChildAt(1);
        lv.setOnClickListener(v -> toggleInterp(true));
        interpRow.addView(label("✋ 수동 통역 — 내가 버튼으로 끊기"));
        LinearLayout rm = row(interpRow);
        View mf = tile(rm, "🌍", "상대 말", "누르고 → 다 말하면 다시 누르기 → 한국어로", BLUE);
        manualFLabel = (TextView) ((LinearLayout) mf).getChildAt(1);
        mf.setOnClickListener(v -> manualInterp(true));
        View mk = tile(rm, "🇰🇷", "내 말", "누르고 → 다 말하면 다시 누르기 → 외국어로", GREEN);
        manualKLabel = (TextView) ((LinearLayout) mk).getChildAt(1);
        mk.setOnClickListener(v -> manualInterp(false));
        LinearLayout r2 = row(interpRow);
        smallBtn(r2, "📺 큰 자막").setOnClickListener(v -> Subs.open(this));
        smallBtn(r2, "📜 통역 기록").setOnClickListener(v -> {
            String h;
            synchronized (tcore.historyBuf) { h = tcore.historyBuf.toString().trim(); }
            new android.app.AlertDialog.Builder(this).setTitle("오늘 통역 기록")
                    .setMessage(h.isEmpty() ? "아직 통역한 내용이 없어요." : h)
                    .setPositiveButton("닫기", null)
                    .setNeutralButton("복사", (d, w) -> {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("통역 기록", h));
                        toast("복사했어요");
                    }).show();
        });
        interpRow.addView(label("상대방 언어"));
        String cur = prefs.getString("interpLang", "자동");
        int sel = 0;
        for (int i = 0; i < Interpreter.LANG_NAMES.length; i++) if (Interpreter.LANG_NAMES[i].equals(cur)) sel = i;
        chips(interpRow, Interpreter.LANG_NAMES, 4, sel, i -> prefs.edit().putString("interpLang", Interpreter.LANG_NAMES[i]).apply());
        sw(interpRow, "💡 대화 통역 때 '추천 대답'도 알려 주기", "interpSuggest", false);
        sw(interpRow, "내 말 번역은 휴대폰 스피커로 크게", "interpSpeaker", true);
        sw(interpRow, "듣기 통역은 요약해서", "interpSummary", false);
        sw(interpRow, "통역 실시간 모드 (대화·듣기 통역 모두 · 안 되면 자동으로 기존 방식)", "liveMode", true);
        sw(interpRow, "바로바로 번역 (듣기 통역 · 긴 말도 2~5초마다 끊어서 번역 · 원문도 같이 보여 줌)", "liveChunk", true);
        sw(interpRow, "구글 클라우드 실시간 받아쓰기 (듣기 통역 · 번역 전용 엔진이라 가장 빨라요 · 안 되면 자동으로 제미나이)", "cloudInterp", true);
        sw(interpRow, "말 없이 자막만 (듣기 통역 · 읽어 주지 않고 글자만 · 말하는 도중에도 한국어가 바로바로 바뀌어서 가장 빨라요)", "trSilent", false);
        sw(interpRow, "큰 자막 화면 (듣기 통역 · 시작하면 위에는 원문, 아래는 한국어로 크게 · 원문 숨기기 가능)", "subsAuto", true);
        LinearLayout gcRow = new LinearLayout(this);
        gcRow.setPadding(0, dp(4), 0, dp(4));
        TextView gcSrc = chip(gcRow, "ear", "듣는 언어: " + CloudInterp.srcName(prefs));
        gcSrc.setOnClickListener(v -> {
            int gsel = Math.max(0, java.util.Arrays.asList(CloudInterp.SRC_CODES).indexOf(prefs.getString("cloudSrc", "en-US")));
            new android.app.AlertDialog.Builder(this).setTitle("듣는 언어 (구글 클라우드)")
                    .setSingleChoiceItems(CloudInterp.SRC_NAMES, gsel, (d, which) -> {
                        prefs.edit().putString("cloudSrc", CloudInterp.SRC_CODES[which]).apply();
                        gcSrc.setText("듣는 언어: " + CloudInterp.SRC_NAMES[which]);
                        d.dismiss();
                    }).show();
        });
        interpRow.addView(gcRow);
        android.widget.EditText gcKey = edit(interpRow);
        gcKey.setHint("구글 클라우드 키 (비우면 제미나이 키를 같이 써요)");
        gcKey.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        gcKey.setText(prefs.getString("gcKey", ""));
        gcKey.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) { prefs.edit().putString("gcKey", s.toString().replaceAll("\\s", "")).apply(); }
        });
        sw(interpRow, "블루투스 이어폰·안경 마이크 사용 (TV·상대방 소리는 휴대폰이 더 좋아요)", "interpGlassesMic", false);
        sw(interpRow, "결제(유료) 키예요 → 더 빠르게 번역", "paidKey", false);
        interpRow.addView(label("읽는 속도"));
        float rt = prefs.getFloat("rate", 1.0f);
        int rs = 1;
        for (int i = 0; i < RATES.length; i++) if (Math.abs(RATES[i] - rt) < 0.01f) rs = i;
        chips(interpRow, RATE_NAMES, 4, rs, i -> prefs.edit().putFloat("rate", RATES[i]).apply());
        interpRow.addView(label("마이크 소리 키우기"));
        float gn = prefs.getFloat("micGain", 3.0f);
        int gs = 2;
        for (int i = 0; i < GAINS.length; i++) if (Math.abs(GAINS[i] - gn) < 0.01f) gs = i;
        String[] gnames = {"1배", "2배", "3배", "4배"};
        chips(interpRow, gnames, 4, gs, i -> prefs.edit().putFloat("micGain", GAINS[i]).apply());
        interpRow.addView(hintText("✋ 수동 통역: 외국인이 말하기 전에 [상대 말]을 누르고, 다 말하면 다시 누르세요. 내가 말할 땐 [내 말]. 듣는 중에 반대 버튼을 누르면 지금까지를 번역하고 바로 넘어가요."));
        interpRow.addView(hintText("📺 듣기 통역이 '실시간 통역'이에요 (실시간 모드 켜짐). 위의 라이브 버튼을 눌러도 똑같이 실시간 통역이 돼요. 끝내려면 같은 버튼을 다시 누르세요."));
    }

    private TextView manualFLabel, manualKLabel;

    private void manualInterp(boolean foreign) {
        saveKey();
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 3); return; }
        if (liveOn()) { live.running = false; liveLabel.setText("라이브 대화"); }
        if (tcore.interp.running) { tcore.interp.stop(); updateInterp(); }
        new Thread(() -> {
            tcore.interp.manualPress(foreign);
            runOnUiThread(this::updateManual);
        }).start();
    }

    private void updateManual() {
        if (manualFLabel == null || tcore == null) return;
        int s = tcore.interp.manualSide();
        manualFLabel.setText(s == 1 ? "■ 다 말했어요 → 번역" : "상대 말");
        manualKLabel.setText(s == 2 ? "■ 다 말했어요 → 번역" : "내 말");
    }

    private TextView hintText(String s) { TextView t = text(s, 12, SUB, false); t.setPadding(0, dp(8), 0, 0); return t; }

    private void toggleInterp(boolean listen) {
        saveKey();
        if (tcore.interp.running) { tcore.interp.stop(); updateInterp(); return; }
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        if (liveOn()) { live.running = false; liveLabel.setText("라이브 대화"); try { Thread.sleep(300); } catch (InterruptedException ignored) { } }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 3); return; }
        stopLoops();
        tcore.interp.start(listen);
        updateInterp();
        bgH.postDelayed(this::refreshBg, 500);
    }

    private void updateInterp() {
        if (convoLabel == null || tcore == null) return;
        boolean ir = tcore.interp.running;
        convoLabel.setText(ir && !tcore.interp.listenMode ? "■ 통역 끝내기" : "대화 통역");
        if (mode != null && mode.name.equals("통역") && !liveOn()) liveLabel.setText(ir && tcore.interp.listenMode ? "■ 실시간 통역 끝내기" : "실시간 통역");
        listenLabel.setText(ir && tcore.interp.listenMode ? "■ 통역 끝내기" : "듣기 통역");
    }

    // ============================== 요리: 단계 카드 · 타이머 · 지켜보기 · 화면 표시 · 요리 기록 ==============================
    private EditText dishEdit;
    private TextView stepTitle, stepText, timerText;
    private LinearLayout ingBox, stepCard;
    private org.json.JSONObject recipe;
    private int stepIdx;
    private android.os.CountDownTimer stepTimer;
    private volatile boolean cookWatch;
    private Switch autoNextSw;
    private final List<byte[]> stepShots = new ArrayList<>();
    private final List<String> stepCaps = new ArrayList<>();

    private void buildCookRow(LinearLayout col) {
        cookRow = new LinearLayout(this);
        cookRow.setOrientation(LinearLayout.VERTICAL);
        cookRow.setVisibility(View.GONE);
        col.addView(cookRow);
        cookRow.addView(label("만들 요리 (비워 두면 보이는 재료로 추천)"));
        dishEdit = edit(cookRow);
        dishEdit.setHint("예: 김치볶음밥, 계란말이");
        LinearLayout r1 = row(cookRow);
        tile(r1, "📋", "레시피 시작", "단계 카드 · 타이머로 따라 하기", ACC).setOnClickListener(v -> startRecipe());
        tile(r1, "🔍", "화면에 표시", "재료·익은 정도를 네모로 짚어 줘요", BLUE).setOnClickListener(v -> markScreen(null));

        stepCard = new LinearLayout(this);
        stepCard.setOrientation(LinearLayout.VERTICAL);
        stepCard.setBackground(round(CARD, 20));
        stepCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        stepCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        cookRow.addView(stepCard, lp);
        stepTitle = text("", 14, ACC, true);
        stepCard.addView(stepTitle);
        stepText = text("", 21, TXT, true);
        stepText.setPadding(0, dp(6), 0, dp(6));
        stepCard.addView(stepText);
        timerText = text("", 28, GREEN, true);
        timerText.setGravity(Gravity.CENTER);
        stepCard.addView(timerText);
        LinearLayout nav = row(stepCard);
        smallBtn(nav, "◀ 이전").setOnClickListener(v -> gotoStep(stepIdx - 1, false));
        smallBtn(nav, "⏱ 타이머").setOnClickListener(v -> startStepTimer());
        smallBtn(nav, "🔍 짚어 줘").setOnClickListener(v -> markScreen(curStepText()));
        smallBtn(nav, "다음 ▶").setOnClickListener(v -> gotoStep(stepIdx + 1, true));
        Switch w = sw(stepCard, "👀 화면을 지켜보다가 이 단계가 다 되면 알려 주기", "cookWatch", true);
        w.setOnCheckedChangeListener((v, on) -> { prefs.edit().putBoolean("cookWatch", on).apply(); if (on && recipe != null) startCookWatch(); else cookWatch = false; });
        autoNextSw = sw(stepCard, "다 되면 자동으로 다음 단계로", "cookAutoNext", false);
        stepCard.addView(label("재료 (준비되면 체크)"));
        ingBox = new LinearLayout(this);
        ingBox.setOrientation(LinearLayout.VERTICAL);
        stepCard.addView(ingBox);
        smallBtn(row(stepCard), "📒 요리 기록 카드 만들기").setOnClickListener(v -> makeCookCard());
    }

    private String curStepText() {
        try { return recipe.getJSONArray("steps").getJSONObject(stepIdx).optString("text"); } catch (Exception e) { return null; }
    }

    private void startRecipe() {
        String dish = dishEdit.getText().toString().trim();
        run("레시피 만들기", () -> {
            byte[] j = cam.snapshotForAi(80);
            String p = "너는 친절한 요리 선생님이야. " + (j != null ? "첨부 사진은 지금 조리대(재료)를 비춘 화면이야. " : "")
                    + (dish.isEmpty() ? "보이는 재료로 집에서 쉽게 만들 수 있는 요리 하나를 골라." : "만들 요리: " + dish + ". 보이는 재료도 참고해.")
                    + "\n따라 하기 쉬운 레시피를 JSON으로만 답해:\n"
                    + "{\"title\":\"요리 이름\",\"ingredients\":[\"재료 양\"],\"steps\":[{\"text\":\"한 단계 설명(한두 문장, 불 세기 포함)\",\"sec\":이 단계에 필요한 시간 초(기다릴 게 없으면 0),\"done\":\"이 단계가 다 됐을 때 화면에서 보이는 모습(예: 양파가 투명해짐). 화면으로 알 수 없으면 빈칸\"}]}\n"
                    + "단계는 4~8개. 마크다운 없이 JSON만.";
            String a = Gemini.askWithRetry(key(), models(), p, j, null, this::log).trim();
            int i0 = a.indexOf('{'), i1 = a.lastIndexOf('}');
            if (i0 < 0 || i1 < i0) throw new Exception("레시피를 못 만들었어요. 다시 눌러 주세요");
            org.json.JSONObject r = new org.json.JSONObject(a.substring(i0, i1 + 1));
            if (r.optJSONArray("steps") == null || r.getJSONArray("steps").length() == 0) throw new Exception("레시피 단계가 비었어요");
            runOnUiThread(() -> {
                recipe = r;
                stepShots.clear(); stepCaps.clear();
                ingBox.removeAllViews();
                org.json.JSONArray ing = r.optJSONArray("ingredients");
                if (ing != null) for (int k = 0; k < ing.length(); k++) {
                    android.widget.CheckBox cb = new android.widget.CheckBox(this);
                    cb.setText(ing.optString(k)); cb.setTextColor(TXT); cb.setTextSize(15);
                    cb.setButtonTintList(ColorStateList.valueOf(ACC));
                    ingBox.addView(cb);
                }
                stepCard.setVisibility(View.VISIBLE);
                session.add("레시피: " + r.optString("title"));
                gotoStep(0, false);
            });
            return "🍳 " + r.optString("title") + " (" + r.getJSONArray("steps").length() + "단계) 시작할게요!";
        });
    }

    private void gotoStep(int idx, boolean shotPrev) {
        if (recipe == null) return;
        org.json.JSONArray st = recipe.optJSONArray("steps");
        if (st == null) return;
        if (shotPrev && stepIdx >= 0 && stepIdx < st.length()) {
            byte[] j = cam.snapshot(85);
            if (j != null) { stepShots.add(j); stepCaps.add((stepIdx + 1) + ". " + curStepText()); }
        }
        if (idx >= st.length()) {
            if (stepTimer != null) stepTimer.cancel();
            cookWatch = false;
            stepTitle.setText("🎉 완성!");
            stepText.setText(recipe.optString("title") + " 완성이에요! '요리 기록 카드 만들기'로 사진과 단계를 한 장으로 저장할 수 있어요.");
            timerText.setText("");
            say(recipe.optString("title") + " 완성이에요. 맛있게 드세요!");
            return;
        }
        if (idx < 0) idx = 0;
        stepIdx = idx;
        org.json.JSONObject s0 = st.optJSONObject(idx);
        String t = s0 == null ? "" : s0.optString("text");
        int sec = s0 == null ? 0 : s0.optInt("sec", 0);
        stepTitle.setText("🍳 " + recipe.optString("title") + "  ·  " + (idx + 1) + " / " + st.length() + " 단계");
        stepText.setText(t);
        if (stepTimer != null) stepTimer.cancel();
        timerText.setText(sec > 0 ? "⏱ " + mmss(sec) + "  (타이머를 누르면 시작)" : "");
        say((idx + 1) + "단계. " + t);
        if (prefs.getBoolean("cookWatch", true)) startCookWatch();
    }

    private static String mmss(long sec) { return String.format(Locale.KOREA, "%d:%02d", sec / 60, sec % 60); }

    private void startStepTimer() {
        if (recipe == null) return;
        org.json.JSONObject s0 = recipe.optJSONArray("steps").optJSONObject(stepIdx);
        int sec = s0 == null ? 0 : s0.optInt("sec", 0);
        if (sec <= 0) sec = 60;
        if (stepTimer != null) stepTimer.cancel();
        final int my = stepIdx;
        stepTimer = new android.os.CountDownTimer(sec * 1000L, 1000) {
            @Override public void onTick(long ms) { timerText.setText("⏱ " + mmss((ms + 999) / 1000)); }
            @Override public void onFinish() {
                timerText.setText("⏰ 시간 됐어요!");
                try { new android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 100).startTone(android.media.ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1200); } catch (Exception ignored) { }
                if (stepIdx == my) say((my + 1) + "단계 시간이 다 됐어요. 확인해 보세요.");
            }
        }.start();
        say(mmss(sec).replace(":", "분 ") + "초 타이머 시작");
    }

    /** 지금 단계가 끝났는지 몇 초마다 화면을 보고 판단 */
    private void startCookWatch() {
        if (cookWatch) return;
        cookWatch = true;
        new Thread(() -> {
            int lastStep = -1, tries = 0;
            while (cookWatch && recipe != null) {
                try { Thread.sleep(10000); } catch (InterruptedException ignored) { }
                if (!cookWatch || recipe == null || busy || liveOn()) continue;
                int idx = stepIdx;
                org.json.JSONObject s0 = recipe.optJSONArray("steps").optJSONObject(idx);
                if (s0 == null) continue;
                String done = s0.optString("done", "").trim();
                if (done.isEmpty()) continue;
                if (idx != lastStep) { lastStep = idx; tries = 0; }
                byte[] j = cam.snapshotForAi(70);
                if (j == null) continue;
                try {
                    String p = "요리 중이야. 지금 단계: " + s0.optString("text") + "\n이 단계가 다 됐을 때의 모습: " + done
                            + "\n첨부 화면이 다 된 모습이면 {\"done\":true,\"say\":\"한 문장\"}, 아직이면 {\"done\":false,\"say\":\"\"}. 타거나 넘치는 등 위험하면 done false 와 say 에 경고. JSON만.";
                    String a = Gemini.askWithRetry(key(), "gemini-flash-lite-latest, " + models(), p, j, null, this::log).trim();
                    if (!a.contains("{")) continue;
                    org.json.JSONObject r = new org.json.JSONObject(a.substring(a.indexOf('{'), a.lastIndexOf('}') + 1));
                    String sayTxt = r.optString("say", "").trim();
                    if (r.optBoolean("done") && stepIdx == idx) {
                        say(sayTxt.isEmpty() ? "다 된 것 같아요." : sayTxt);
                        log("👀 " + (idx + 1) + "단계 완료로 보여요: " + sayTxt);
                        if (prefs.getBoolean("cookAutoNext", false)) { Thread.sleep(2500); runOnUiThread(() -> { if (stepIdx == idx) gotoStep(idx + 1, true); }); }
                        else runOnUiThread(() -> answer.setText("👀 " + (idx + 1) + "단계 다 된 것 같아요 → '다음 ▶'을 눌러 주세요"));
                        cookWatch = false; // 다음 단계로 가면 다시 켜짐
                    } else if (!sayTxt.isEmpty()) { say(sayTxt); log("👀 " + sayTxt); }
                } catch (Exception e) { log("지켜보기 오류: " + e.getMessage()); }
            }
            cookWatch = false;
        }).start();
    }

    /** AI가 화면에서 찾은 곳을 네모로 표시 (what=null 이면 모드에 맞게 알아서) */
    private void markScreen(String what) {
        run("화면에 표시", () -> {
            byte[] j = photo();
            String p = "첨부 사진은 조리대·식재료·요리 중인 화면이야. "
                    + (what == null ? "보이는 식재료와 요리 상태(익은 정도, 탄 곳, 덜 익은 곳)를 최대 6개 찾아서" : "지금 할 일: " + what + "\n이 일을 하려면 화면에서 어디를 봐야 하는지(재료, 썰 곳, 익은 정도 등) 최대 5개 찾아서")
                    + " 상자로 표시해. JSON 배열로만: [{\"box_2d\":[ymin,xmin,ymax,xmax],\"label\":\"짧은 한국어 이름표(8자 이내)\",\"tip\":\"한 문장 설명\"}] 좌표는 0~1000.";
            String a = Gemini.askWithRetry(key(), models(), p, j, null, this::log).trim();
            int i0 = a.indexOf('['), i1 = a.lastIndexOf(']');
            if (i0 < 0 || i1 < i0) return "화면에서 표시할 곳을 못 찾았어요";
            org.json.JSONArray arr = new org.json.JSONArray(a.substring(i0, i1 + 1));
            List<BoxOverlay.Box> list = new ArrayList<>();
            StringBuilder sb = new StringBuilder("🔍 ");
            int[] colors = {0xFFFFB020, 0xFF3DDC84, 0xFF5B9BFF, 0xFFFF6B6B, 0xFFB18CFF, 0xFFFFFFFF};
            for (int k = 0; k < arr.length(); k++) {
                org.json.JSONObject o = arr.getJSONObject(k);
                org.json.JSONArray b = o.optJSONArray("box_2d");
                if (b == null || b.length() < 4) continue;
                BoxOverlay.Box x = new BoxOverlay.Box();
                x.y0 = (float) b.optDouble(0); x.x0 = (float) b.optDouble(1); x.y1 = (float) b.optDouble(2); x.x1 = (float) b.optDouble(3);
                x.label = o.optString("label");
                x.color = colors[list.size() % colors.length];
                list.add(x);
                String tip = o.optString("tip");
                sb.append(x.label).append(tip.isEmpty() ? "" : ": " + tip).append("\n");
            }
            boolean fit = cam instanceof Cam && ((Cam) cam).isDirect();
            overlay.setImage(cam.width(), cam.height(), fit);
            overlay.show(list, 15000);
            return list.isEmpty() ? "화면에서 표시할 곳을 못 찾았어요" : sb.toString().trim();
        });
    }

    /** 단계별 사진 + 설명을 한 장의 요리 기록 카드로 (블로그·쇼츠용) */
    private void makeCookCard() {
        if (recipe == null) { toast("먼저 레시피를 시작해 주세요"); return; }
        if (stepShots.isEmpty()) { toast("단계 사진이 없어요. '다음 ▶'을 누를 때마다 사진이 모여요"); return; }
        new Thread(() -> {
            try {
                int W = 1080, pad = 40, thumbH = 540;
                android.text.TextPaint tp = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                tp.setColor(0xFF222222); tp.setTextSize(38);
                android.graphics.Paint title = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                title.setColor(0xFF1A1205); title.setTextSize(64); title.setFakeBoldText(true);
                List<android.text.StaticLayout> caps = new ArrayList<>();
                int H = 200;
                for (String c : stepCaps) {
                    android.text.StaticLayout sl = android.text.StaticLayout.Builder.obtain(c, 0, c.length(), tp, W - pad * 2).build();
                    caps.add(sl);
                    H += thumbH + sl.getHeight() + 50;
                }
                H += 80;
                android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(W, H, android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(out);
                c.drawColor(0xFFFFF8EC);
                android.graphics.Paint band = new android.graphics.Paint();
                band.setColor(0xFFFFB020);
                c.drawRect(0, 0, W, 160, band);
                c.drawText("🍳 " + recipe.optString("title"), pad, 108, title);
                int y = 200;
                for (int k = 0; k < stepShots.size(); k++) {
                    byte[] jb = stepShots.get(k);
                    android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(jb, 0, jb.length);
                    if (b != null) {
                        float sc = Math.min((W - pad * 2f) / b.getWidth(), thumbH / (float) b.getHeight());
                        int dw = (int) (b.getWidth() * sc), dh = (int) (b.getHeight() * sc);
                        int x = (W - dw) / 2;
                        c.drawBitmap(b, null, new android.graphics.Rect(x, y, x + dw, y + dh), null);
                        b.recycle();
                    }
                    y += thumbH + 16;
                    c.save(); c.translate(pad, y); caps.get(k).draw(c); c.restore();
                    y += caps.get(k).getHeight() + 34;
                }
                tp.setColor(0xFF999999); tp.setTextSize(28);
                c.drawText("쟁부리 AI 캠으로 만든 요리 기록", pad, H - 36, tp);
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, bo);
                out.recycle();
                savePhoto(bo.toByteArray(), "AI캠_요리");
                log("📒 요리 기록 카드 저장 → 갤러리 Pictures/AI캠_요리");
                runOnUiThread(() -> toast("📒 요리 기록 카드를 저장했어요 (갤러리 Pictures/AI캠_요리)"));
            } catch (Exception e) { log("요리 카드 실패: " + e.getMessage()); }
        }).start();
    }

    // ============================== 운전 도우미: 신호 바뀜 · 앞차 출발 알림 ==============================
    private void buildDriveRow(LinearLayout col) {
        driveRow = new LinearLayout(this);
        driveRow.setOrientation(LinearLayout.VERTICAL);
        driveRow.setVisibility(View.GONE);
        col.addView(driveRow);
        LinearLayout r1 = row(driveRow);
        View t = tile(r1, "🚦", "신호 알림 시작", "신호·앞차·차단기를 소리로 알려요 · 출발 전에 켜 두세요", GREEN);
        driveLabel = (TextView) ((LinearLayout) t).getChildAt(1);
        t.setOnClickListener(v -> { if (driving) stopDrive(); else startDrive(); });
        driveState = text("", 22, TXT, true);
        driveState.setGravity(Gravity.CENTER);
        driveState.setPadding(0, dp(10), 0, dp(4));
        driveRow.addView(driveState);
        sw(driveRow, "🚗 앞차 출발 알림", "driveLead", true);
        sw(driveRow, "⚠️ 앞차와 가까워지면 알림", "driveClose", true);
        sw(driveRow, "🚧 차단기가 열리면 알림 (주차장·톨게이트)", "driveGate", true);
        sw(driveRow, "🔔 알릴 때 '띵' 소리도", "driveBeep", true);
        sw(driveRow, "노란불·빨간불로 바뀔 때도 알리기", "driveRed", false);
        sw(driveRow, "🅿️ 주차장 기둥·구역 번호 자동으로 기억", "drivePark", true);
        parkInfo = text(prefs.getString("parkNote", "").isEmpty() ? "🅿️ 기억한 주차 위치 없음" : "🅿️ " + prefs.getString("parkNote", "") + "  (" + prefs.getString("parkTime", "") + ")", 16, ACC, true);
        parkInfo.setPadding(0, dp(8), 0, dp(4));
        driveRow.addView(parkInfo);
        LinearLayout pr = row(driveRow);
        smallBtn(pr, "🚗 내 차 어디?").setOnClickListener(v -> {
            String n = prefs.getString("parkNote", "");
            String m = n.isEmpty() ? "기억한 주차 위치가 없어요. 운전 도우미를 켜고 주차장에 들어가면 기둥 번호를 자동으로 기억해요." : prefs.getString("parkTime", "") + "에 " + n + "에 세웠어요.";
            show("🅿️ " + m, true);
        });
        smallBtn(pr, "📸 지금 위치 기억").setOnClickListener(v -> run("주차 위치 기억", () -> {
            byte[] j = photo();
            String n = Gemini.askWithRetry(key(), models(), "이 사진은 주차장에서 찍은 거야. 층수, 기둥 번호, 구역 표시처럼 차를 다시 찾는 데 도움이 되는 글자만 아주 짧게 말해 줘. 예: '지하 2층 C3 기둥'. 보이는 게 없으면 none.", j, null, this::log).trim();
            if (n.toLowerCase(Locale.ROOT).startsWith("none")) n = "사진으로 저장 (번호 안 보임)";
            prefs.edit().putString("parkNote", n).putString("parkTime", new SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(new Date())).apply();
            savePhoto(cam.snapshot(90) != null ? cam.snapshot(90) : j, "AI캠_주차");
            final String fn = n;
            runOnUiThread(() -> parkInfo.setText("🅿️ " + fn + "  (" + prefs.getString("parkTime", "") + ")"));
            return "🅿️ 주차 위치를 기억했어요: " + n;
        }));
        driveRow.addView(hintText("⚠️ AI는 1~2초 늦거나 틀릴 수 있어요 (역광·밤·비·가려진 신호). '바뀌었어요'까지만 알려 주고, 출발 판단은 반드시 직접 보고 하세요. 운전 중에는 폰을 만지지 마세요. 카메라가 정면 신호등을 향하게 해 주세요."));
    }

    private void startDrive() {
        saveKey();
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        if (!prefs.getBoolean("driveAgreed", false)) {
            new android.app.AlertDialog.Builder(this).setTitle("운전 도우미 — 꼭 읽어 주세요")
                    .setMessage("• 신호가 바뀐 것 같을 때 '바뀌었어요, 확인하세요'라고만 알려 줘요. 출발하라는 뜻이 아니에요.\n\n"
                            + "• AI는 늦거나 틀릴 수 있어요. 출발·정지 판단은 반드시 직접 눈으로 하세요.\n\n"
                            + "• 운전 중에는 폰을 만지지 마세요. 출발 전에 켜고, 세운 뒤에 끄세요.\n\n"
                            + "• 사용 중 사고·위반의 책임은 운전자에게 있어요.")
                    .setPositiveButton("알겠어요", (d, w) -> { prefs.edit().putBoolean("driveAgreed", true).apply(); startDrive(); })
                    .setNegativeButton("취소", null).show();
            return;
        }
        if (liveOn()) { live.running = false; liveLabel.setText("라이브 대화"); }
        if (tcore != null && tcore.interp.running) tcore.interp.stop();
        driving = true;
        driveLabel.setText("■ 신호 알림 끝");
        driveState.setText("👀 신호 보는 중…");
        log("🚦 운전 도우미 시작");
        say("신호 알림을 시작할게요. 판단은 직접 해 주세요.");
        new Thread(this::driveLoop).start();
        refreshBg();
    }

    private void stopDrive() {
        boolean was = driving;
        driving = false;
        byte[] shot = parkShot;
        parkShot = null;
        String pn = prefs.getString("parkNote", "");
        if (was && shot != null && !pn.isEmpty()) {
            savePhoto(shot, "AI캠_주차");
            say("주차 위치 " + pn + " 기억해 뒀어요.");
            log("🅿️ 주차 위치 기억: " + pn + " (사진 → 갤러리 Pictures/AI캠_주차)");
        }
        runOnUiThread(() -> { if (driveLabel != null) driveLabel.setText("신호 알림 시작"); if (driveState != null) driveState.setText(""); });
        log("🚦 운전 도우미 끝");
    }

    /** 1초 전 화면과 지금 화면을 나란히 붙인 사진 (앞차가 움직였는지 비교용) */
    private byte[] pair(byte[] a, byte[] b) {
        try {
            android.graphics.Bitmap x = android.graphics.BitmapFactory.decodeByteArray(a, 0, a.length);
            android.graphics.Bitmap y = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length);
            int w = 640, h = Math.round(640f * y.getHeight() / y.getWidth());
            android.graphics.Bitmap g = android.graphics.Bitmap.createBitmap(w * 2 + 8, h, android.graphics.Bitmap.Config.RGB_565);
            android.graphics.Canvas c = new android.graphics.Canvas(g);
            c.drawColor(0xFFFFFFFF);
            c.drawBitmap(x, null, new android.graphics.Rect(0, 0, w, h), null);
            c.drawBitmap(y, null, new android.graphics.Rect(w + 8, 0, w * 2 + 8, h), null);
            x.recycle(); y.recycle();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            g.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, bo);
            g.recycle();
            return bo.toByteArray();
        } catch (Throwable t) { return b; }
    }

    private void driveLoop() {
        String prevLight = "none", lastSaid = "";
        int greenRun = 0, redRun = 0, leadRun = 0;
        boolean wasStop = false;
        long lastLightAlert = 0, lastLeadAlert = 0, lastCloseAlert = 0, lastGateAlert = 0;
        int closeRun = 0;
        byte[] prevJpg = null;
        while (driving) {
            long t0 = System.currentTimeMillis();
            byte[] now = cam.snapshotForAi(60);
            if (now == null) { try { Thread.sleep(800); } catch (InterruptedException ignored) { } continue; }
            boolean lead = (prefs.getBoolean("driveLead", true) || prefs.getBoolean("driveClose", true) || prefs.getBoolean("driveGate", true)) && prevJpg != null;
            byte[] img = lead ? pair(prevJpg, now) : now;
            prevJpg = now;
            try {
                String p = (lead ? "첨부 사진은 운전석 앞 카메라 화면 두 장을 나란히 붙인 거야. 왼쪽 = 약 1초 전, 오른쪽 = 지금.\n"
                                 : "첨부 사진은 운전석 앞 카메라 화면이야.\n")
                        + "내 차선 앞쪽 신호등(가장 가깝고 정면에 있는 것)을 봐. JSON 한 줄로만 답해:\n"
                        + "{\"light\":\"red|yellow|green|left|none\"(지금 화면 기준, 안 보이거나 확실치 않으면 none),"
                        + "\"stopped\":true/false(두 장이 거의 같아 내 차가 서 있는 것 같으면 true),"
                        + "\"lead_left\":true/false(바로 앞차가 왼쪽보다 오른쪽에서 확실히 작아져 출발한 것 같으면 true),"
                        + "\"lead_close\":true/false(내 차가 달리는 중이고, 바로 앞차가 오른쪽에서 왼쪽보다 확실히 커졌고 화면 아래쪽 가까이 크게 보여 거리가 위험하게 좁아진 것 같으면 true. 멀거나 거리가 그대로면 false),"
                        + "\"gate_open\":true/false(주차장·톨게이트 차단기 막대가 왼쪽에선 내려져 있었는데 오른쪽에선 올라가 열렸으면 true),"
                        + "\"parking\":\"주차장 안이면 오른쪽 화면에 보이는 층수·구역·기둥 번호 글자(예: B2 C-15), 없으면 빈칸\"}";
                String a = Gemini.askWithRetry(key(), "gemini-flash-lite-latest, " + models(), p, img, null, s -> { }).trim();
                if (!driving) break;
                if (!a.contains("{")) continue;
                org.json.JSONObject r = new org.json.JSONObject(a.substring(a.indexOf('{'), a.lastIndexOf('}') + 1));
                String light = r.optString("light", "none").toLowerCase(Locale.ROOT);
                boolean stopped = r.optBoolean("stopped", false);
                boolean leadLeft = r.optBoolean("lead_left", false);
                String park = r.optString("parking", "").trim();
                if (park.equalsIgnoreCase("none") || park.equals("빈칸")) park = "";
                if (prefs.getBoolean("drivePark", true) && !park.isEmpty()) {
                    // 같은 표시가 두 번 보이면 확정 (지나가며 스친 기둥은 무시) → 마지막으로 확정된 곳 = 세운 곳
                    if (park.equals(parkSeen)) {
                        if (!park.equals(prefs.getString("parkNote", ""))) {
                            prefs.edit().putString("parkNote", park).putString("parkTime", new SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(new Date())).apply();
                            parkShot = now;
                            log("🅿️ 주차 위치 후보: " + park);
                            final String pk = park;
                            runOnUiThread(() -> parkInfo.setText("🅿️ " + pk + "  (" + prefs.getString("parkTime", "") + ")"));
                        }
                    }
                    parkSeen = park;
                }
                if (light.equals("red")) { redRun++; greenRun = 0; }
                else if (light.equals("green") || light.equals("left")) greenRun++;
                else if (!light.equals("none")) { greenRun = 0; }
                final String show = light.equals("red") ? "🔴 빨간불" : light.equals("yellow") ? "🟡 노란불" : light.equals("green") ? "🟢 초록불" : light.equals("left") ? "⬅️ 좌회전 신호" : "⚪ 신호등 안 보임";
                runOnUiThread(() -> driveState.setText(show + (stopped ? "  · 정차 중" : "")));
                long now2 = System.currentTimeMillis();
                // 빨간불을 두 번 이상 본 뒤, 초록(또는 좌회전)이 두 번 연속 → 알림
                if (redRun >= 2 && greenRun >= 2 && now2 - lastLightAlert > 15000) {
                    String msg = light.equals("left") ? "좌회전 신호로 바뀌었어요. 주변 확인하세요." : "신호 바뀌었어요. 주변 확인하세요.";
                    driveAlert(msg);
                    lastLightAlert = now2; redRun = 0;
                }
                if (prefs.getBoolean("driveRed", false) && (light.equals("yellow") || light.equals("red")) && prevLight.equals("green") && now2 - lastLightAlert > 8000) {
                    driveAlert(light.equals("yellow") ? "노란불이에요." : "빨간불로 바뀌었어요.");
                    lastLightAlert = now2;
                }
                // 내가 서 있는데 앞차가 두 번 연속 출발한 것 같으면 → 알림
                if (lead) {
                    if (stopped) wasStop = true;
                    if (leadLeft && wasStop) leadRun++; else leadRun = 0;
                    if (leadRun >= 2 && now2 - lastLeadAlert > 20000 && now2 - lastLightAlert > 3000) {
                        driveAlert("앞차가 출발했어요.");
                        lastLeadAlert = now2; leadRun = 0; wasStop = false;
                    }
                    if (!stopped && !leadLeft) wasStop = false;
                }
                if (lead) {
                    boolean close = r.optBoolean("lead_close", false) && !stopped;
                    closeRun = close ? closeRun + 1 : 0;
                    if (prefs.getBoolean("driveClose", true) && closeRun >= 2 && now2 - lastCloseAlert > 6000) {
                        driveAlert("앞차와 가까워요. 속도 줄이세요.");
                        lastCloseAlert = now2; closeRun = 0;
                    }
                    if (prefs.getBoolean("driveGate", true) && r.optBoolean("gate_open", false) && now2 - lastGateAlert > 30000) {
                        driveAlert("차단기가 열렸어요.");
                        lastGateAlert = now2;
                    }
                }
                if (!light.equals("none")) prevLight = light;
            } catch (Exception e) {
                log("운전 도우미 오류: " + e.getMessage());
                try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
            }
            long spent = System.currentTimeMillis() - t0;
            if (spent < 1000) try { Thread.sleep(1000 - spent); } catch (InterruptedException ignored) { }
        }
    }

    private void driveAlert(String msg) {
        log("🚦 " + msg);
        if (prefs.getBoolean("driveBeep", true)) {
            try { android.media.ToneGenerator tg = new android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 100); tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 250); } catch (Exception ignored) { }
        }
        if (ttsReady) { tts.setSpeechRate(1.1f); tts.setLanguage(Locale.KOREAN); tts.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "d" + System.nanoTime()); }
        runOnUiThread(() -> answer.setText("🚦 " + msg));
    }

    // ============================== 동작 ==============================
    interface Job { String run() throws Exception; }

    private boolean liveOn() { return live != null && live.running; }

    private void run(String name, Job job) {
        if (liveOn()) { toast("라이브 중이에요. 그냥 말로 물어보세요 (끝내려면 라이브 버튼)"); return; }
        if (busy) { toast("잠깐만요, 생각 중이에요"); return; }
        pauseVoice();
        saveKey();
        if (key().isEmpty()) { toast("먼저 설정에서 Gemini API 키를 넣어 주세요"); return; }
        busy = true;
        answer.setText(name + " 중…");
        new Thread(() -> {
            try {
                String r = job.run();
                if (r != null && !r.isEmpty()) show(r, mode.speakAction || name.equals("질문"));
            } catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                log("오류: " + m);
                show(m.contains("429") ? "잠깐 사용 한도에 걸렸어요. 조금 뒤에 다시 해 주세요." : "오류가 났어요: " + m, true);
            } finally { busy = false; }
        }).start();
    }

    private byte[] photo() throws Exception {
        byte[] j = cam.snapshotForAi(85);
        if (j == null) throw new Exception("웹캠 화면이 아직 없어요. 웹캠이 꽂혀 있는지 확인해 주세요");
        return j;
    }

    private String base() {
        String s = "너는 '쟁부리 AI 캠'의 " + mode.name + " 도우미야. 첨부 사진은 웹캠으로 방금 찍은 화면이야.";
        if (mode.name.equals("AI 과외")) s += " 학생 수준: " + LEVELS[prefs.getInt("level", 2)] + ".";
        return s + TAIL + "\n";
    }

    private String askVoice() throws Exception {
        if ("RESERVE".equals(mode.actionPrompt)) return reserveByVoice();
        if ("TESTCALL".equals(mode.actionPrompt)) { runOnUiThread(this::testCallForm); return null; }
        say("네, 말씀하세요");
        waitSpeech(4);
        if (liveOn()) return "라이브 중이에요. 그냥 말로 물어보세요";
        byte[] wav = Mic.record(8, 20, this::log);
        if (liveOn()) return "라이브 중이라 물어보기는 취소했어요";
        if (wav == null) return "못 들었어요. 다시 눌러서 말씀해 주세요.";
        byte[] j = photo();
        String extra = mode.name.equals("AI 과외") && !prefs.getBoolean("giveAnswer", false)
                ? "문제의 정답은 바로 말하지 말고 스스로 풀게 다음 한 걸음을 알려 줘. 개념이나 단어 뜻은 바로 알려줘도 돼.\n" : "";
        String a = ask(base() + "사용자가 음성으로 질문했어(첨부 오디오). 화면을 보고 그 질문에 바로 답해. 질문을 다시 적지 마.\n" + extra + history(), j, wav);
        session.add(mode.name + " 질문 → " + a);
        if (!prefs.getBoolean("askFollow", true)) return a;
        return followUp(a, extra);
    }

    /** 찍고 묻기 뒤 이어서 대화: 대답을 다 읽으면 '삑' 후 다시 듣고, 조용하거나 '그만'이면 끝. 물어보기를 한 번 더 누르면 끝. */
    private String followUp(String first, String extra) throws Exception {
        StringBuilder past = new StringBuilder("사용자: (음성 질문)\nAI: " + first + "\n");
        String last = first;
        show(first, true);
        following = true; followStop = false;
        try {
            for (int turn = 0; turn < 8; turn++) {
                waitSpeech(120);
                if (followStop || liveOn() || isFinishing()) break;
                final String shown = last;
                runOnUiThread(() -> answer.setText(shown + "\n\n🎤 이어서 말씀하세요 (조용히 있거나 '그만'이면 끝나요 · 물어보기를 다시 누르면 끝)"));
                byte[] wav = Mic.record(7, 20, this::log);
                if (followStop || liveOn()) break;
                if (wav == null) { log("이어 말하기 끝 (조용해서)"); break; }
                byte[] j = null;
                try { j = cam.snapshotForAi(85); } catch (Exception ignored) { }
                String a = ask(base() + "지금 사용자와 이어서 대화 중이야. 첨부 사진은 지금 웹캠 화면이야.\n지금까지 대화:\n" + past
                        + "\n사용자가 방금 음성으로 이어서 말했어(첨부 오디오). 앞 대화를 이어받아 바로 답해. 질문을 다시 적지 마.\n"
                        + "사용자가 '그만', '됐어', '끝', '없어' 같은 뜻으로 말했으면 다른 말 없이 [끝] 이라고만 답해.\n" + extra, j, wav);
                if (followStop) break;
                if (a.contains("[끝]")) { show("알겠어요. 필요하면 다시 물어보세요", true); return null; }
                session.add(mode.name + " 이어서 → " + a);
                past.append("사용자: (음성)\nAI: ").append(a.length() > 400 ? a.substring(0, 400) : a).append("\n");
                last = a;
                show(a, true);
            }
        } finally { following = false; }
        final String fin = last;
        runOnUiThread(() -> answer.setText(fin));
        return null;
    }

    private void askOrStop() {
        if (following) { followStop = true; Mic.cancel = true; try { tts.stop(); } catch (Exception ignored) { } toast("이어 말하기를 끝낼게요"); return; }
        run("질문", this::askVoice);
    }

    private String doAction() throws Exception {
        if ("RESERVE".equals(mode.actionPrompt)) { runOnUiThread(() -> reserveForm(null)); return null; }
        if ("TESTCALL".equals(mode.actionPrompt)) { runOnUiThread(this::testCallForm); return null; }
        if (mode.actionPrompt == null) { takePhoto(); return null; }
        String a = ask(base() + mode.actionPrompt, photo(), null);
        session.add(mode.name + " " + mode.action + " → " + a);
        return mode.emoji + " " + a;
    }

    // ============================== 📞 전화 예약 (휴대폰 한 대로 걸고, 이 기기의 AI가 스피커폰 너머로 대화) ==============================
    // 안드로이드는 통화 중에 일반 앱이 통화 소리를 듣지 못하게 막아서(통화 중엔 앱 마이크가 무음),
    // 전화는 다른 휴대폰으로 걸어 스피커폰으로 이 기기 옆에 두고, 이 기기의 라이브 AI가 소리로 대화해요.
    static final String RES_PARSE = "사용자가 가게 예약을 부탁했어(첨부 오디오, 사진이 있으면 간판·전단·명함일 수 있어). "
            + "다음 JSON 한 줄로만 답해 (모르면 빈 문자열): {\"store\":\"가게 이름이나 종류\",\"phone\":\"전화번호 숫자와 -\",\"date\":\"오늘/내일/12월 7일 등\",\"time\":\"19:00 형식\",\"people\":\"숫자\",\"extra\":\"추가 요청\",\"name\":\"예약자 이름\"}. "
            + "사진에 가게 전화번호가 보이면 phone 에 넣어.";

    private String reserveByVoice() throws Exception {
        say("어디에 언제 몇 명 예약할지 말씀하세요");
        waitSpeech(5);
        byte[] wav = Mic.record(8, 20, this::log);
        if (wav == null) return "못 들었어요. 다시 눌러서 말씀해 주세요.";
        byte[] j = null;
        try { j = cam.snapshotForAi(85); } catch (Exception ignored) { }
        String a = ask(RES_PARSE, j, wav);
        org.json.JSONObject o;
        try { o = new org.json.JSONObject(a.substring(a.indexOf('{'), a.lastIndexOf('}') + 1)); }
        catch (Exception e) { o = new org.json.JSONObject(); }
        final org.json.JSONObject fo = o;
        runOnUiThread(() -> reserveForm(fo));
        return "📞 예약 내용을 정리했어요. 빠진 곳을 채우고 확인해 주세요";
    }

    /** 예약 내용 확인·수정 화면 */
    private void reserveForm(org.json.JSONObject pre) {
        if (key().isEmpty()) { toast("먼저 설정에서 Gemini API 키를 넣어 주세요"); return; }
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(18), dp(6), dp(18), dp(6));
        smallBtn(row(f), "🧪 가족에게 연습 전화 (와이프·엄마로 시험)").setOnClickListener(v -> testCallForm());
        String[][] fields = {{"store", "가게 이름"}, {"phone", "가게 전화번호"}, {"date", "날짜 (예: 오늘, 내일, 12월 7일)"}, {"time", "시간 (예: 19:00)"},
                {"people", "인원 (숫자)"}, {"extra", "추가 요청 (아기 의자, 룸 등 · 없으면 비워 두기)"}, {"name", "예약자 이름"}, {"callback", "연락받을 번호"}};
        final EditText[] ed = new EditText[fields.length];
        for (int i = 0; i < fields.length; i++) {
            f.addView(label(fields[i][1]));
            ed[i] = edit(f);
            String v = pre != null ? pre.optString(fields[i][0], "") : "";
            if (v.isEmpty() && (fields[i][0].equals("name") || fields[i][0].equals("callback"))) v = prefs.getString("res_" + fields[i][0], "");
            ed[i].setText(v);
            if (fields[i][0].equals("phone") || fields[i][0].equals("callback")) ed[i].setInputType(android.text.InputType.TYPE_CLASS_PHONE);
            if (fields[i][0].equals("people")) ed[i].setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        }
        smallBtn(row(f), "📍 근처에서 찾기 (위 가게 이름·종류로)").setOnClickListener(v -> nearbyStores(ed[0], ed[1]));
        Switch alt = sw(f, "대안 시간이면 바로 확정해도 돼요 (끄면 확인 후 다시 연락으로 마무리)", "resAltOk", false);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(f);
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this).setTitle("📞 전화 예약 내용")
                .setView(sv).setPositiveButton("다음", null).setNeutralButton("간판·전단에서 번호 읽기", null).setNegativeButton("취소", null).create();
        d.setOnShowListener(x -> {
            d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                toast("웹캠에 간판·전단·명함을 비춰 주세요. 읽는 중…");
                new Thread(() -> {
                    try {
                        String a = ask("사진 속 간판·전단·명함에서 가게 이름과 전화번호를 찾아 JSON 한 줄로만: {\"store\":\"\",\"phone\":\"\"}", photo(), null);
                        org.json.JSONObject o = new org.json.JSONObject(a.substring(a.indexOf('{'), a.lastIndexOf('}') + 1));
                        runOnUiThread(() -> {
                            if (!o.optString("store").isEmpty()) ed[0].setText(o.optString("store"));
                            if (!o.optString("phone").isEmpty()) ed[1].setText(o.optString("phone"));
                            toast(o.optString("phone").isEmpty() ? "번호를 못 찾았어요. 더 가까이 비춰 주세요" : "읽었어요");
                        });
                    } catch (Exception e) { runOnUiThread(() -> toast("못 읽었어요: " + e.getMessage())); }
                }).start();
            });
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String[] val = new String[fields.length];
                for (int i = 0; i < fields.length; i++) val[i] = ed[i].getText().toString().trim();
                for (int i = 0; i < fields.length; i++) {
                    if (i == 5) continue; // 추가 요청은 없어도 됨
                    if (val[i].isEmpty()) { toast(fields[i][1].replaceAll(" \\(.*", "") + "을(를) 채워 주세요"); ed[i].requestFocus(); return; }
                }
                prefs.edit().putString("res_name", val[6]).putString("res_callback", val[7]).apply();
                String why = reserveBlocked(val[1]);
                if (why != null) { new android.app.AlertDialog.Builder(this).setTitle("지금은 걸 수 없어요").setMessage(why).setPositiveButton("확인", null).show(); return; }
                d.dismiss();
                reserveConfirm(val, alt.isChecked());
            });
        });
        d.show();
    }

    /** 카카오로 근처 가게 찾기 → 고르면 이름·번호 채움 */
    private void nearbyStores(EditText store, EditText phone) {
        String q = store.getText().toString().trim();
        String k = prefs.getString("kakaoKey", "");
        if (q.isEmpty()) { toast("가게 이름이나 종류(예: 국밥집)를 먼저 적어 주세요"); return; }
        if (k.isEmpty()) { toast("설정 → 카카오 API 키를 먼저 넣어 주세요"); return; }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 21);
            toast("위치를 허용한 뒤 다시 눌러 주세요");
            return;
        }
        toast("근처에서 찾는 중…");
        new Thread(() -> {
            Double lat = null, lng = null;
            try {
                android.location.LocationManager lm = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
                android.location.Location best = null;
                for (String pr : lm.getProviders(true)) {
                    android.location.Location l = lm.getLastKnownLocation(pr);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                }
                if (best != null) { lat = best.getLatitude(); lng = best.getLongitude(); }
            } catch (Exception ignored) { }
            try {
                java.util.List<Kakao.Place> ps = Kakao.search(k, q, lat, lng);
                java.util.List<Kakao.Place> withPhone = new java.util.ArrayList<>();
                for (Kakao.Place p : ps) if (!p.phone.isEmpty()) withPhone.add(p);
                final boolean near = lat != null;
                runOnUiThread(() -> {
                    if (withPhone.isEmpty()) { toast("전화번호가 있는 가게를 못 찾았어요"); return; }
                    int n = Math.min(5, withPhone.size());
                    String[] items = new String[n];
                    for (int i = 0; i < n; i++) { Kakao.Place p = withPhone.get(i); items[i] = p.name + (p.distance.isEmpty() ? "" : " · " + p.distance) + "\n" + p.phone + "\n" + p.address; }
                    new android.app.AlertDialog.Builder(this).setTitle(near ? "근처 가게" : "가게 (위치를 몰라서 전체에서 찾았어요)")
                            .setItems(items, (d, which) -> { store.setText(withPhone.get(which).name); phone.setText(withPhone.get(which).phone); })
                            .setNegativeButton("닫기", null).show();
                });
            } catch (Exception e) { runOnUiThread(() -> toast(e.getMessage())); }
        }).start();
    }

    /** 안전장치: 오전 9시~오후 9시, 같은 가게 하루 2번, 하루 전체 상한(기본 10통) */
    private String reserveBlocked(String phone) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        int h = c.get(java.util.Calendar.HOUR_OF_DAY);
        if (h < 9 || h >= 21) return "가게에는 오전 9시부터 오후 9시 사이에만 전화해요. 그 시간에 다시 해 주세요.";
        String day = new java.text.SimpleDateFormat("yyyyMMdd", Locale.KOREA).format(c.getTime());
        if (!day.equals(prefs.getString("resDay", ""))) {
            SharedPreferences.Editor e = prefs.edit().putString("resDay", day).putInt("resCount", 0);
            for (String k : prefs.getAll().keySet()) if (k.startsWith("resStore_")) e.remove(k);
            e.apply();
        }
        int limit = prefs.getInt("resLimit", 10);
        if (prefs.getInt("resCount", 0) >= limit) return "오늘 예약 전화를 " + limit + "통 다 썼어요. 내일 다시 해 주세요.";
        String pk = "resStore_" + phone.replaceAll("[^0-9]", "");
        if (prefs.getInt(pk, 0) >= 2) return "이 가게에는 오늘 벌써 2번 전화했어요. 같은 가게는 하루 2번까지만 걸어요.";
        return null;
    }

    private void reserveConfirm(String[] v, boolean altOk) {
        String what = v[0] + " (" + v[1] + ")에 " + v[2] + " " + v[3] + " " + v[4] + "명 예약 전화를 걸까요?";
        new android.app.AlertDialog.Builder(this).setTitle("📞 예약 전화 확인")
                .setMessage(what + (v[5].isEmpty() ? "" : "\n추가 요청: " + v[5])
                        + "\n\n① 다른 휴대폰으로 " + v[1] + " 에 전화를 걸고 스피커폰으로 켜서 이 기기 옆에 두세요."
                        + "\n② 가게가 받으면 [AI 통화 시작]을 누르세요. AI가 이 기기 스피커로 말해요."
                        + "\n③ 통화가 끝나면 휴대폰 전화는 직접 끊어 주세요. (최대 3분)"
                        + "\n\n※ 안드로이드는 통화 중에 앱이 통화 소리를 못 듣게 막아서, 전화는 다른 휴대폰으로 걸어야 해요.")
                .setPositiveButton("AI 통화 시작", (x, y) -> reserveCall(v, altOk, false))
                .setNeutralButton(hasCallServer() ? "☁ 서버로 걸기" : "번호 복사", (x, y) -> {
                    if (hasCallServer()) { reserveCall(v, altOk, true); return; }
                    android.content.ClipboardManager cb = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cb.setPrimaryClip(android.content.ClipData.newPlainText("가게 번호", v[1]));
                    toast("번호를 복사했어요. 다시 [예약 준비]를 눌러 이어서 하세요");
                })
                .setNegativeButton("취소", null).show();
    }

    private void reserveCall(String[] v, boolean altOk, boolean viaServer) {
        if (liveOn()) { toast("라이브를 먼저 끝내 주세요"); return; }
        String pk = "resStore_" + v[1].replaceAll("[^0-9]", "");
        prefs.edit().putInt("resCount", prefs.getInt("resCount", 0) + 1).putInt(pk, prefs.getInt(pk, 0) + 1).apply();
        String sys = "너는 '" + v[6] + "' 님 대신 가게에 예약 문의 전화를 하는 AI 비서야. 지금 전화가 연결됐고, 들리는 목소리는 가게 직원이야.\n"
                + "첫마디는 꼭 이렇게: '안녕하세요, " + v[6] + " 님 대신 예약 문의드리는 AI 비서입니다. 통화 내용은 기록됩니다.' 그리고 바로 용건: "
                + v[2] + " " + v[3] + "에 " + v[4] + "명 예약이 되는지 물어봐." + (v[5].isEmpty() ? "" : " 추가 요청: " + v[5] + " (예약이 되면 물어봐).") + "\n"
                + "규칙:\n- 짧고 공손한 한국어로, 한 번에 한 가지만 물어봐.\n"
                + "- 원하는 시간이 안 되면 앞뒤 1시간 안에 가능한 시간을 물어봐. "
                + (altOk ? "가능한 시간 중 가장 가까운 시간으로 확정해도 돼.\n" : "바로 확정하지 말고 '확인 후 다시 연락드리겠습니다'라고 하고 마무리해.\n")
                + "- 예약자 이름은 " + v[6] + ", 연락처는 " + v[7] + ". 물어보면 알려 줘.\n"
                + "- 예약금, 카드 번호, 계좌, 주민번호 같은 결제·개인정보를 요구하면 응하지 말고 '예약자에게 직접 연락드리라고 전하겠습니다'라고 하고 연락처만 알려 줘.\n"
                + "- 상대가 AI 통화를 원하지 않으면 바로 '죄송합니다, 끊겠습니다'라고 해.\n"
                + "- 자동 응답(ARS)이나 음성사서함이면 아무 말도 하지 마.\n"
                + "- 용건이 끝나면 '감사합니다, 좋은 하루 되세요'로 마무리해. 가게 직원에게 말하는 것 말고 다른 말은 하지 마.";
        if (viaServer) { serverCall("가게", v[0], v[1], sys + "\n(전화로 통화 중이야. 상대 목소리만 들려.)",
                "다음은 AI가 가게에 예약 문의한 통화 녹취야. 결과를 한 줄로 요약해. 첫마디는 '예약됐어요', '예약 못 했어요', '다른 시간이 가능해요', '가게가 AI 통화를 거절했어요', '전화를 받지 않았어요' 중 하나로 시작하고, 시간·인원·특이사항을 짧게 붙여.\n\n",
                v[2] + " " + v[3] + " " + v[4] + "명 " + v[5]); return; }
        aiPhoneCall("가게", v[0], sys,
                "다음은 AI가 가게에 예약 문의한 통화 녹취야. 결과를 한 줄로 요약해. 첫마디는 '예약됐어요', '예약 못 했어요', '다른 시간이 가능해요', '가게가 AI 통화를 거절했어요', '전화를 받지 않았어요' 중 하나로 시작하고, 시간·인원·특이사항을 짧게 붙여.\n\n",
                v[2] + " " + v[3] + " " + v[4] + "명 " + v[5]);
    }

    /** AI 통화 공통: 다른 휴대폰 스피커폰 옆에서 라이브로 대화 → 요약 → 기기에 기록 */
    private void aiPhoneCall(String otherName, String title, String sys, String sumPrompt, String req) {
        final StringBuilder talk = new StringBuilder();
        final long t0 = System.currentTimeMillis();
        stopLoops();
        if (ttsReady) tts.stop();
        liveLabel.setText("■ AI 통화 끝내기");
        answer.setText("📞 " + title + " 통화 중… (최대 3분)");
        log("📞 AI 통화 시작: " + title);
        live = new LiveSession(this, prefs, cam, this::log, new LiveSession.Ui() {
            @Override public void onText(String who, String t) {
                boolean ai = who.equals("teacher");
                talk.append(ai ? "AI: " : otherName + ": ").append(t).append('\n');
                String all = talk.toString();
                runOnUiThread(() -> answer.setText("📞 통화 중\n\n" + all));
                if (ai && (t.contains("끊겠습니다") || t.contains("좋은 하루") || t.contains("다시 연락드리겠습니다") || t.contains("들어가세요")))
                    bgH.postDelayed(() -> { if (live != null) live.running = false; }, 2500);
            }
            @Override public void onState(String st) { runOnUiThread(() -> status.setText(st)); }
            @Override public void onMic(boolean listening, float level) {
                if (System.currentTimeMillis() - t0 > 180000 && live != null && live.running) { live.running = false; log("📞 3분이 넘어서 끝냈어요"); }
            }
        });
        live.greet = "(전화가 연결됐어. 규칙대로 첫마디를 말해.)";
        live.otherSpeaking = () -> ttsReady && tts.isSpeaking();
        live.running = true;
        new Thread(() -> {
            live.run(sys);
            String tr = talk.toString().trim();
            String result;
            try {
                result = tr.isEmpty() ? "대화가 없었어요 (전화를 안 받았거나 소리가 안 들렸어요)" : ask(sumPrompt + tr, null, null);
            } catch (Exception e) { result = "통화는 끝났는데 요약을 못 했어요: " + e.getMessage(); }
            final String r = result;
            session.add("📞 AI 통화 (" + title + ") → " + r + "\n" + tr);
            saveReserveLog(new String[]{title, req}, r, tr);
            runOnUiThread(() -> {
                liveLabel.setText("라이브 대화");
                answer.setText("📞 " + r + "\n\n" + tr);
                if (ttsReady) { tts.setLanguage(Locale.KOREAN); tts.speak("휴대폰 전화를 끊어 주세요. " + r, TextToSpeech.QUEUE_FLUSH, null, "res" + System.nanoTime()); }
            });
        }).start();
    }

    private boolean hasCallServer() { return !prefs.getString("callServer", "").isEmpty() && !prefs.getString("callToken", "").isEmpty(); }

    private org.json.JSONObject callApi(String method, String path, org.json.JSONObject body) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(prefs.getString("callServer", "") + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(60000); c.setReadTimeout(60000); // 무료 서버는 깨어나는 데 1분쯤 걸려요
        c.setRequestProperty("X-App-Token", prefs.getString("callToken", ""));
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.getOutputStream().write(body.toString().getBytes("UTF-8"));
        }
        int code = c.getResponseCode();
        java.io.InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192]; int n;
        while (in != null && (n = in.read(b)) > 0) bo.write(b, 0, n);
        String t = bo.toString("UTF-8");
        org.json.JSONObject o;
        try { o = new org.json.JSONObject(t); } catch (Exception e) { throw new Exception("서버 응답 " + code); }
        if (code >= 400) throw new Exception(o.optString("error", "서버 오류 " + code));
        return o;
    }

    /** ☁ 서버(Twilio)가 직접 전화를 걸고, 녹취를 받아와 요약 */
    private void serverCall(String otherName, String title, String phone, String sys, String sumPrompt, String req) {
        if (liveOn()) { toast("라이브를 먼저 끝내 주세요"); return; }
        final String[] id = {null};
        final boolean[] stop = {false};
        TextView tv = text("☁ 서버가 " + phone + " 로 전화를 거는 중… (서버가 자고 있으면 1분쯤 걸려요)", 14, TXT, false);
        tv.setPadding(dp(20), dp(12), dp(20), dp(12));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this).setTitle("☁ AI 전화 · " + otherName).setView(sv)
                .setCancelable(false).setNegativeButton("통화 끊기", null).create();
        dlg.setOnShowListener(x -> dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            stop[0] = true;
            if (id[0] == null) { dlg.dismiss(); return; }
            tv.setText(tv.getText() + "\n\n끊는 중…");
            new Thread(() -> { try { callApi("POST", "/hangup?id=" + id[0], new org.json.JSONObject()); } catch (Exception ignored) { } }).start();
        }));
        dlg.show();
        log("☁ 서버 전화 시작: " + title);
        new Thread(() -> {
            String tr = "", reason = "";
            try {
                int netFails = 0;
                org.json.JSONObject r = callApi("POST", "/call", new org.json.JSONObject().put("to", phone).put("sys", sys)
                        .put("voice", prefs.getString("liveVoice", "").isEmpty() ? "Kore" : prefs.getString("liveVoice", "")));
                id[0] = r.getString("id");
                long t0 = System.currentTimeMillis();
                while (System.currentTimeMillis() - t0 < 300000) {
                    Thread.sleep(1500);
                    org.json.JSONObject o;
                    try { o = callApi("GET", "/result?id=" + id[0], null); netFails = 0; }
                    catch (Exception ne) { // 휴대폰 인터넷이 잠깐 끊겨도 통화는 계속되니 다시 물어봄
                        if (++netFails > 20) throw ne;
                        final String msg = "📶 서버 연결이 잠깐 끊겼어요, 다시 확인 중… (" + netFails + ")";
                        runOnUiThread(() -> tv.setText(msg));
                        continue;
                    }
                    StringBuilder sb = new StringBuilder();
                    org.json.JSONArray a = o.optJSONArray("transcript");
                    for (int i = 0; a != null && i < a.length(); i++) {
                        org.json.JSONObject t = a.getJSONObject(i);
                        sb.append("ai".equals(t.optString("who")) ? "AI: " : otherName + ": ").append(t.optString("text").trim()).append('\n');
                    }
                    tr = sb.toString().trim();
                    String stTxt = "talking".equals(o.optString("status")) ? "📞 통화 중" : "🔔 신호 가는 중 " + o.optString("twStatus");
                    final String show = stTxt + "\n\n" + tr;
                    runOnUiThread(() -> tv.setText(show));
                    if ("done".equals(o.optString("status")) || "failed".equals(o.optString("status"))) { reason = o.optString("reason"); break; }
                }
            } catch (Exception e) { reason = e.getMessage(); }
            String result;
            try {
                if (tr.isEmpty()) {
                    String rs = reason == null ? "" : reason;
                    result = rs.contains("busy") ? "상대가 통화 중이었어요" : rs.contains("no-answer") ? "전화를 받지 않았어요"
                            : rs.contains("Twilio") ? "서버가 전화를 못 걸었어요: " + rs : "대화가 없었어요 (" + rs + ")";
                } else result = ask(sumPrompt + tr, null, null);
            } catch (Exception e) { result = "통화는 끝났는데 요약을 못 했어요: " + e.getMessage(); }
            final String r = result, fTr = tr;
            session.add("☁ AI 전화 (" + title + ") → " + r + "\n" + tr);
            saveReserveLog(new String[]{title, req}, r, tr);
            runOnUiThread(() -> {
                try { dlg.dismiss(); } catch (Exception ignored) { }
                answer.setText("☁ " + r + "\n\n" + fTr);
                if (ttsReady) { tts.setLanguage(Locale.KOREAN); tts.speak(r, TextToSpeech.QUEUE_FLUSH, null, "srv" + System.nanoTime()); }
            });
        }).start();
    }

    /** 🧪 가족에게 연습 전화: 와이프·엄마 등 아는 사람에게 AI 통화를 미리 시험 (예약 횟수에 안 셈) */
    private void testCallForm() {
        if (key().isEmpty()) { toast("먼저 설정에서 Gemini API 키를 넣어 주세요"); return; }
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(18), dp(6), dp(18), dp(6));
        f.addView(text("와이프·엄마처럼 아는 사람에게 AI가 전화하는 걸 미리 시험해 봐요. 예약 횟수에는 안 세요.", 12, SUB, false));
        f.addView(label("받는 사람 (예: 와이프, 엄마)"));
        EditText who = edit(f); who.setText(prefs.getString("tc_who", "와이프"));
        f.addView(label("전화번호 (복사용 · 비워 둬도 돼요)"));
        EditText ph = edit(f); ph.setInputType(InputType.TYPE_CLASS_PHONE); ph.setText(prefs.getString("tc_phone", ""));
        f.addView(label("내 이름 (AI가 '누구 대신 전화했다'고 말해요)"));
        EditText me = edit(f); me.setText(prefs.getString("res_name", ""));
        f.addView(label("어떤 시험을 할까요?"));
        String[] kinds = {"🍽 식당 예약 연습 (받는 사람이 가게 직원 역할)", "💬 용건 전하기 (아래 내용을 대신 전해요)", "🙂 안부 전화 (가볍게 안부 묻기)"};
        android.widget.RadioGroup rg = new android.widget.RadioGroup(this);
        for (int i = 0; i < kinds.length; i++) { android.widget.RadioButton rb = new android.widget.RadioButton(this); rb.setText(kinds[i]); rb.setId(1000 + i); rg.addView(rb); }
        rg.check(1000 + prefs.getInt("tc_kind", 0));
        f.addView(rg);
        f.addView(label("전할 내용 / 예약 내용 (예: 오늘 저녁 7시에 들어가요, 내일 저녁 7시 4명)"));
        EditText msg = edit(f); msg.setText(prefs.getString("tc_msg", "내일 저녁 7시 4명"));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(f);
        new android.app.AlertDialog.Builder(this).setTitle("🧪 가족에게 연습 전화").setView(sv)
                .setPositiveButton("다음", (x, y) -> {
                    String w = who.getText().toString().trim(), p = ph.getText().toString().trim(), m = me.getText().toString().trim(), c = msg.getText().toString().trim();
                    int k = rg.getCheckedRadioButtonId() - 1000;
                    if (w.isEmpty()) w = "가족";
                    if (m.isEmpty()) m = "사용자";
                    prefs.edit().putString("tc_who", w).putString("tc_phone", p).putString("res_name", m).putInt("tc_kind", k).putString("tc_msg", c).apply();
                    testCallConfirm(w, p, m, k, c);
                })
                .setNegativeButton("취소", null).show();
    }

    private void testCallConfirm(String who, String phone, String me, int kind, String msg) {
        new android.app.AlertDialog.Builder(this).setTitle("🧪 " + who + "에게 연습 전화")
                .setMessage("① 다른 휴대폰으로 " + who + (phone.isEmpty() ? "" : " (" + phone + ")") + "에게 전화를 걸고 스피커폰으로 켜서 이 기기 옆에 두세요."
                        + "\n② " + who + "가 받으면 [AI 통화 시작]을 누르세요."
                        + (kind == 0 ? "\n③ " + who + "에게 '가게 직원인 척 해 줘'라고 미리 말해 두면 좋아요." : "")
                        + "\n\n통화가 끝나면 휴대폰 전화는 직접 끊어 주세요. (최대 3분)")
                .setPositiveButton("AI 통화 시작", (x, y) -> testCall(who, me, kind, msg, null))
                .setNeutralButton(hasCallServer() ? "☁ 서버로 걸기" : "번호 복사", (x, y) -> {
                    if (hasCallServer()) {
                        if (phone.isEmpty()) { toast("서버로 걸려면 전화번호를 넣어 주세요"); testCallForm(); return; }
                        testCall(who, me, kind, msg, phone); return;
                    }
                    android.content.ClipboardManager cb = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cb.setPrimaryClip(android.content.ClipData.newPlainText("번호", phone));
                    toast("복사했어요. 다시 [🧪 연습 전화]를 눌러 이어서 하세요");
                })
                .setNegativeButton("취소", null).show();
    }

    private void testCall(String who, String me, int kind, String msg, String serverPhone) {
        if (liveOn()) { toast("라이브를 먼저 끝내 주세요"); return; }
        String common = "규칙:\n- 짧고 다정한 한국어로, 한 번에 한 가지만 말해.\n"
                + "- 결제·계좌·카드·주민번호 같은 정보는 절대 묻지도 말하지도 마.\n"
                + "- 상대가 AI 통화를 원하지 않으면 바로 '죄송합니다, 끊겠습니다'라고 해.\n"
                + "- 용건이 끝나면 '감사합니다, 좋은 하루 되세요'로 마무리해.";
        String sys, sum;
        if (kind == 0) {
            sys = "이건 연습 통화야. 받는 사람은 " + me + " 님의 " + who + "이고, 가게 직원 역할을 해 줄 거야. 너는 진짜 가게에 하듯이 예약 문의를 해.\n"
                    + "첫마디: '안녕하세요, " + me + " 님 대신 예약 문의드리는 AI 비서입니다. 지금은 연습 통화예요.' 그리고 바로 용건: " + msg + " 예약이 되는지 물어봐.\n"
                    + "원하는 시간이 안 되면 앞뒤 1시간 안에 가능한 시간을 물어보고, 예약자 이름은 " + me + "라고 알려 줘.\n" + common;
            sum = "다음은 AI 예약 연습 통화 녹취야. AI가 잘했는지 한 줄로 평가해. 첫마디는 '예약 연습 성공', '예약 연습 실패' 중 하나로 시작하고, 어색했던 점이 있으면 짧게 붙여.\n\n";
        } else if (kind == 1) {
            sys = "너는 " + me + " 님 대신 " + who + "에게 전화한 AI 비서야. 지금 전화가 연결됐어.\n"
                    + "첫마디: '안녕하세요, " + me + " 님 대신 전화드린 AI 비서예요.' 그리고 이 내용을 그대로 전해: " + msg + "\n"
                    + "상대가 답장이나 전할 말을 하면 잘 듣고 '" + me + " 님께 그대로 전할게요'라고 해.\n" + common;
            sum = "다음은 AI가 용건을 전한 통화 녹취야. 한 줄로 요약해. 첫마디는 '잘 전했어요' 또는 '못 전했어요'로 시작하고, 상대가 전해 달라고 한 말이 있으면 꼭 붙여.\n\n";
        } else {
            sys = "너는 " + me + " 님 대신 " + who + "에게 안부 전화를 한 AI 비서야. 지금 전화가 연결됐어.\n"
                    + "첫마디: '안녕하세요, " + me + " 님 대신 안부 전화드린 AI 비서예요.' 그리고 오늘 하루 어떠셨는지, 식사는 하셨는지 가볍게 물어봐. 세 번쯤 주고받으면 마무리해."
                    + (msg.isEmpty() ? "" : " 덧붙일 말: " + msg) + "\n" + common;
            sum = "다음은 AI 안부 전화 녹취야. 상대의 근황과 전해 달라고 한 말을 한 줄로 요약해.\n\n";
        }
        if (serverPhone != null) serverCall(who, "연습_" + who, serverPhone, sys, sum, "연습 전화(서버) " + msg);
        else aiPhoneCall(who, "연습_" + who, sys, sum, "연습 전화 " + msg);
    }

    /** 통화 녹취는 이 기기에만 저장 (앱 폴더/예약기록) */
    private void saveReserveLog(String[] v, String result, String transcript) {
        try {
            java.io.File dir = new java.io.File(getExternalFilesDir(null), "예약기록");
            dir.mkdirs();
            String ts = new java.text.SimpleDateFormat("yyyyMMdd_HHmm", Locale.KOREA).format(new java.util.Date());
            java.io.File f = new java.io.File(dir, ts + "_" + v[0].replaceAll("[^0-9A-Za-z가-힣]", "") + ".txt");
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) {
                o.write(("상대: " + v[0] + "\n요청: " + v[1] + "\n결과: " + result + "\n\n" + transcript).getBytes("UTF-8"));
            }
            log("📞 통화 기록 저장: " + f.getName());
        } catch (Exception e) { log("통화 기록 저장 실패: " + e.getMessage()); }
    }

    private void toggleWatch() {
        saveKey();
        if (liveOn()) { toast("라이브 중엔 지켜보기를 쓸 수 없어요"); return; }
        if (key().isEmpty() || mode.watchPrompt == null) { toast(key().isEmpty() ? "먼저 API 키를 넣어 주세요" : "이 모드는 지켜보기가 없어요"); return; }
        watching = !watching;
        watchLabel.setText(watching ? "■ 지켜보기 끄기" : "지켜보기 켜기");
        if (!watching) { log("지켜보기 끝"); return; }
        if (checking) { checking = false; checkLabel.setText("체크 확인 켜기"); }
        final Mode m = mode;
        say("지켜볼게요");
        log("👀 " + m.name + " 지켜보기 (" + m.watchSec + "초마다)");
        new Thread(() -> {
            while (watching && mode == m) {
                try { Thread.sleep(m.watchSec * 1000L); } catch (InterruptedException ignored) { }
                if (!watching || mode != m) break;
                if (busy || (ttsReady && tts.isSpeaking())) continue;
                byte[] j = cam.snapshotForAi(85);
                if (j == null) continue;
                try {
                    String p = base() + m.watchPrompt + (lastWatch.isEmpty() ? "" : "\n바로 전에 네가 한 말: \"" + lastWatch + "\" (같은 말 반복 금지)");
                    String a = Gemini.askWithRetry(key(), models(), p, j, null, this::log).trim();
                    if (a.toUpperCase().startsWith("PASS") || a.length() < 2) { log("👀 이상 없음"); continue; }
                    lastWatch = a;
                    session.add(m.name + " 지켜보기 → " + a);
                    show("👀 " + a, m.speakWatch);
                } catch (Exception e) {
                    log("지켜보기 오류: " + e.getMessage());
                    if (String.valueOf(e.getMessage()).contains("429")) { try { Thread.sleep(30000); } catch (InterruptedException ignored) { } }
                }
            }
            runOnUiThread(() -> { watching = false; watchLabel.setText("지켜보기 켜기"); });
        }).start();
    }

    private void toggleLive() {
        pauseVoice();
        saveKey();
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        if (live != null && live.running) { live.running = false; liveLabel.setText("라이브 대화"); return; }
        // 통역 모드의 라이브 = 실시간 듣기 통역 (말을 계속 한국어로 옮겨 줌)
        if (mode != null && mode.name.equals("통역")) { toggleInterp(true); return; }
        if (tcore != null && tcore.interp.running) { tcore.interp.stop(); updateInterp(); }
        stopLoops();
        if (ttsReady) tts.stop();
        liveLabel.setText("■ 라이브 끝내기");
        bgH.postDelayed(this::refreshBg, 800);
        answer.setText("라이브 연결 중…");
        final java.util.LinkedList<String> lines = new java.util.LinkedList<>();
        live = new LiveSession(this, prefs, cam, this::log, new LiveSession.Ui() {
            @Override public void onText(String who, String t) {
                boolean ai = who.equals("teacher");
                session.add(mode.name + " 라이브 " + (ai ? "AI: " : "나: ") + t);
                String all;
                synchronized (lines) { lines.add((ai ? "🤖 " : "🧑 ") + t); while (lines.size() > 8) lines.removeFirst(); all = String.join("\n\n", lines); }
                runOnUiThread(() -> answer.setText(all));
                if (ai && !live.isAudio() && prefs.getBoolean("speak", true)) say(t);
            }
            @Override public void onState(String s) { runOnUiThread(() -> { status.setText(s); log(s); }); }
            @Override public void onMic(boolean listening, float level) {
                int bars = Math.round(level * 8);
                StringBuilder m = new StringBuilder(listening ? "🎤 듣는 중  " : "🔈 AI가 말하는 중  ");
                if (listening) for (int i = 0; i < 8; i++) m.append(i < bars ? '▮' : '▯');
                String t = m.toString();
                runOnUiThread(() -> status.setText(t));
            }
            @Override public void onMissed() {
                String msg = "못 들었어요. 한 번 더 말해 주세요";
                String all;
                synchronized (lines) { lines.add("🙉 " + msg); while (lines.size() > 8) lines.removeFirst(); all = String.join("\n\n", lines); }
                runOnUiThread(() -> {
                    answer.setText(all);
                    // 라이브 중엔 say() 가 막혀 있어서 직접 말함 (말하는 동안은 마이크가 잠시 멈춰서 이 소리를 내 말로 듣지 않음)
                    if (ttsReady) { tts.setLanguage(Locale.KOREAN); tts.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "miss" + System.nanoTime()); }
                });
            }
            @Override public void onPartial(String who, String soFar) {
                // 말이 끝나기 전에도 지금까지 알아들은 글을 바로 보여 줌
                String all;
                synchronized (lines) { all = (lines.isEmpty() ? "" : String.join("\n\n", lines) + "\n\n") + (who.equals("teacher") ? "🤖 " : "🧑 ") + soFar + " …"; }
                runOnUiThread(() -> answer.setText(all));
            }
        });
        live.otherSpeaking = () -> ttsReady && tts.isSpeaking();
        live.running = true; // 바로 '라이브 중'으로 표시 → 물어보기 녹음이 같이 마이크를 잡지 않게
        String sys = mode.liveSys + " 한국어로, 짧게 말하듯이.";
        new Thread(() -> {
            live.run(sys);
            runOnUiThread(() -> { liveLabel.setText("라이브 대화"); status.setText(cam.isOpen() ? "📷 웹캠 연결됨" : "웹캠을 꽂아 주세요"); });
        }).start();
    }

    // ---------- 과외 전용 ----------
    private String giveHint() throws Exception {
        hintLevel = Math.min(hintLevel + 1, 3);
        String[] step = {"", "1단계: 떠올릴 개념·공식만", "2단계: 풀이 첫 걸음만", "3단계: 마지막 힌트 (정답 숫자는 말하지 않기)"};
        String a = ask(base() + "학생이 지금 풀고 있는 문제에 대한 힌트 " + step[hintLevel] + ". 한두 문장." + history(), photo(), null);
        session.add("힌트" + hintLevel + " → " + a);
        return "💡 힌트 " + hintLevel + "\n" + a;
    }

    private String solve() throws Exception {
        String a = ask(base() + "학생이 보고 있는 문제(가장 위 또는 가리키는 문제 하나)를 처음부터 단계별로 풀고 마지막에 정답.", photo(), null);
        hintLevel = 0;
        session.add("풀이 → " + a);
        return "📖 풀이\n" + a;
    }

    private void toggleCheck() {
        saveKey();
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        if (liveOn()) { toast("라이브 중엔 체크 확인을 쓸 수 없어요"); return; }
        checking = !checking;
        checkLabel.setText(checking ? "■ 체크 확인 끄기" : "체크 확인 켜기");
        if (!checking) return;
        if (watching) { watching = false; watchLabel.setText("지켜보기 켜기"); }
        say("보기에 체크하면 바로 알려 줄게요");
        new Thread(() -> {
            String lastSeen = "";
            while (checking) {
                try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
                if (!checking) break;
                if (busy || (ttsReady && tts.isSpeaking())) continue;
                byte[] j = cam.snapshotForAi(85);
                if (j == null) continue;
                try {
                    String known;
                    synchronized (marks) {
                        StringBuilder k = new StringBuilder();
                        for (java.util.Map.Entry<String, List<String>> e : marks.entrySet()) k.append(e.getKey()).append("번: 이미 확인한 체크 ").append(e.getValue()).append("\n");
                        known = k.length() == 0 ? "아직 없음" : k.toString();
                    }
                    String p = base() + "학생이 책의 객관식 보기에 펜으로 체크(동그라미, V표, 밑줄)를 해. 사진에서 체크 표시를 찾아.\n이미 확인한 체크(다시 보고하지 마):\n" + known
                            + "\n새 체크가 없으면 NONE 이라고만. 새 체크가 있으면 가장 최근 것 하나만 한 줄 JSON으로만:\n"
                            + "{\"problem\":\"문제번호\",\"marked\":\"체크한 보기 번호\",\"correct\":\"정답 보기 번호\",\"why_wrong\":\"체크한 보기가 틀렸다면 이유 한 문장\",\"hint\":\"정답을 말하지 않는 힌트 한 문장\",\"explain\":\"정답인 이유 한두 문장\"}\n문제를 직접 풀어서 정답을 정해. 확실하지 않으면 NONE.";
                    String a = Gemini.askWithRetry(key(), models(), p, j, null, this::log).trim();
                    if (a.toUpperCase().startsWith("NONE") || !a.contains("{")) continue;
                    org.json.JSONObject r = new org.json.JSONObject(a.substring(a.indexOf('{'), a.lastIndexOf('}') + 1));
                    String prob = r.optString("problem").replaceAll("[^0-9]", ""), mk = r.optString("marked").replaceAll("[^0-9]", ""), ok = r.optString("correct").replaceAll("[^0-9]", "");
                    if (prob.isEmpty() || mk.isEmpty() || (prob + ":" + mk).equals(lastSeen)) continue;
                    lastSeen = prob + ":" + mk;
                    List<String> tries;
                    synchronized (marks) {
                        tries = marks.computeIfAbsent(prob, x -> new ArrayList<>());
                        if (tries.contains(mk) || tries.contains("OK")) continue;
                        tries.add(mk);
                    }
                    String msg;
                    if (!ok.isEmpty() && mk.equals(ok)) { synchronized (marks) { tries.add("OK"); } msg = "⭕ " + prob + "번, 맞았어요! " + r.optString("explain"); }
                    else if (tries.size() < 2) msg = "❌ " + prob + "번, " + mk + "번은 아니에요. " + r.optString("why_wrong") + " " + r.optString("hint") + " 한 번 더 생각해 봐요.";
                    else { synchronized (marks) { tries.add("OK"); } msg = "💡 " + prob + "번, 아쉬워요. 정답은 " + ok + "번이에요. " + r.optString("explain"); savePhoto(j, "AI캠_오답노트"); }
                    session.add("체크 → " + msg);
                    show(msg, true);
                } catch (Exception e) { log("체크 확인 오류: " + e.getMessage()); }
            }
        }).start();
    }

    private String report() throws Exception {
        if (session.isEmpty()) return "아직 오늘 기록이 없어요.";
        int mins = (int) ((System.currentTimeMillis() - start) / 60000);
        StringBuilder sb = new StringBuilder();
        for (String s : session) sb.append("- ").append(s.length() > 250 ? s.substring(0, 250) : s).append('\n');
        String a = Gemini.askWithRetry(key(), models(), "다음은 오늘 AI 캠으로 한 일 기록이야 (" + mins + "분).\n" + sb
                + "\n한 일, 잘한 점, 다음에 할 것을 5문장 이내로 정리해 줘. 블로그나 리포트로 쓸 수 있게. 마크다운 없이.", null, null, this::log).trim();
        return "📝 오늘 기록 (" + new SimpleDateFormat("M월 d일", Locale.KOREA).format(new Date()) + ", " + mins + "분)\n" + a;
    }

    static final String[] RES_NAMES = {"자동", "2560×1440", "1920×1080", "1280×720", "800×600", "640×480"};
    static final int[][] RES_WH = {{0, 0}, {2560, 1440}, {1920, 1080}, {1280, 720}, {800, 600}, {640, 480}};
    static final String[] FPS_NAMES = {"자동", "30", "20", "15"};
    static final int[] FPS_VAL = {0, 30, 20, 15};

    private CameraSource makeCam(int src) {
        final CameraSource[] hold = new CameraSource[1];
        final boolean[] wasOk = {false};
        Cam.Listener l = (s, ok) -> {
            runOnUiThread(() -> { status.setText(noEmoji(s)); status.setTextColor(ok ? GREEN : SUB); status.setBackground(round(ok ? 0xFF12261A : CARD, 16)); });
            if (ok && !wasOk[0]) restoreCtl(hold);
            wasOk[0] = ok;
        };
        CameraSource c = src == 0 ? new Cam(this, this::log, l) : src == 3 ? new PhoneCam(this, false, true, this::log, l) : new PhoneCam(this, src == 2, this::log, l);
        hold[0] = c;
        c.setQuality(prefs.getInt("quality", 0));
        if (c instanceof Cam) {
            int ri = prefs.getInt("camRes", 0), fi = prefs.getInt("camFps", 0);
            int[] r = RES_WH[Math.max(0, Math.min(ri, RES_WH.length - 1))];
            ((Cam) c).setFixed(r[0], r[1], FPS_VAL[Math.max(0, Math.min(fi, FPS_VAL.length - 1))]);
        }
        if (c instanceof PhoneCam) { ((PhoneCam) c).recMode = prefs.getInt("recMode", 0); ((PhoneCam) c).stab = prefs.getBoolean("stab", true); }
        return c;
    }

    // ============================== 🎬 촬영 도구 ==============================
    private TextView zebraBtn, tlBtn, frameBtn, promptBtn, gestBtn, voiceBtn;

    private TextView toolBtn(LinearLayout row, String s, boolean on) {
        TextView t = text(s, 13, TXT, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(46));
        t.setPadding(dp(4), dp(10), dp(4), dp(10));
        t.setMaxLines(2);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        lp.setMargins(dp(4), dp(6), dp(4), 0);
        row.addView(t, lp);
        paintTool(t, on);
        return t;
    }

    private void paintTool(TextView t, boolean on) {
        GradientDrawable g = round(on ? 0x2EF2B531 : CARD2, 14);
        if (on) g.setStroke(dp(1), ACC);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), g, null));
        t.setTextColor(on ? ACC : TXT);
    }

    private void toolsHelp() {
        new android.app.AlertDialog.Builder(this).setTitle("촬영 도구 사용법")
                .setMessage("🎛 화면 조절: 밝기·대비·색온도·줌을 밀어서 바꿔요.\n\n"
                        + "⊞ 격자선: 3분할 선 (녹화엔 안 찍혀요).\n\n"
                        + "⚠️ 노출 경고: 하얗게 날아간 곳을 빨간 줄무늬로 표시해요. 줄무늬가 보이면 화면 조절에서 밝기를 내리세요.\n\n"
                        + "⏱ 타임랩스: 몇 초에 한 장씩 모았다가 끝내면 빠른 영상으로 만들어 갤러리(Movies/AI캠)에 저장해요. 드라이브 자동 업로드가 켜져 있으면 드라이브에도 올라가요.\n\n"
                        + "🎯 자동 프레이밍: 사람 얼굴을 찾아 화면을 확대·이동해서 가운데에 두고, 녹화에도 그대로 담겨요. '🔌 USB 웹캠'(직접 연결)과 폰 뒤 카메라에서 돼요. 얼굴이 안 보이면 천천히 전체 화면으로 돌아가요.\n\n"
                        + "📝 프롬프터: 대본을 카메라 화면 위나 전체 화면에 천천히 흘려 보여 줘요. 누르면 잠깐 멈춰요.\n\n"
                        + "✋ 손 제스처 (AI가 3초마다 봐요 · 키 사용량 조금):\n  ✋ 손바닥 = 녹화 시작\n  ✊ 주먹 = 녹화 끝\n  ✌️ 브이 = 사진\n  👍 엄지 = 타임랩스 시작/끝\n\n"
                        + "🗣 음성 명령 (휴대폰 음성 인식):\n  \"사진 찍어\" · \"녹화 시작\" · \"녹화 끝\"\n  \"줌 인 / 줌 아웃\" · \"밝게 / 어둡게\"\n  \"타임랩스 시작 / 끝\" · \"프롬프터 시작 / 멈춰\"\n  AI에게 물어보기·라이브 중엔 잠깐 쉬어요. 폰에 따라 들을 때마다 '띵' 소리가 날 수 있어요.")
                .setPositiveButton("확인", null).show();
    }

    // ---------- ⚠️ 노출 경고 (제브라) ----------
    static final int ZC = 32, ZR = 18;
    private View zebraView;
    private volatile boolean[] zebraCells;
    private volatile boolean zebraOn;

    private void toggleZebra() {
        zebraOn = !zebraOn;
        paintTool(zebraBtn, zebraOn);
        zebraView.setVisibility(zebraOn ? View.VISIBLE : View.GONE);
        if (!zebraOn) { zebraCells = null; zebraView.invalidate(); return; }
        new Thread(() -> {
            while (zebraOn) {
                try {
                    CameraSource c = cam;
                    byte[] j = c == null ? null : c.snapshotForAi(60);
                    if (j != null) {
                        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                        o.inSampleSize = 4;
                        android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(j, 0, j.length, o);
                        if (b != null) {
                            android.graphics.Bitmap sb = android.graphics.Bitmap.createScaledBitmap(b, ZC * 4, ZR * 4, true);
                            int[] px = new int[ZC * 4 * ZR * 4];
                            sb.getPixels(px, 0, ZC * 4, 0, 0, ZC * 4, ZR * 4);
                            boolean[] cells = new boolean[ZC * ZR];
                            for (int cy = 0; cy < ZR; cy++) for (int cx = 0; cx < ZC; cx++) {
                                int hot = 0;
                                for (int yy = 0; yy < 4; yy++) for (int xx = 0; xx < 4; xx++) {
                                    int p = px[(cy * 4 + yy) * ZC * 4 + cx * 4 + xx];
                                    int lum = (((p >> 16) & 0xff) * 77 + ((p >> 8) & 0xff) * 150 + (p & 0xff) * 29) >> 8;
                                    if (lum >= 245) hot++;
                                }
                                cells[cy * ZC + cx] = hot >= 6;
                            }
                            if (sb != b) sb.recycle();
                            b.recycle();
                            zebraCells = cells;
                            runOnUiThread(() -> zebraView.invalidate());
                        }
                    }
                } catch (Throwable ignored) { }
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
            }
        }).start();
    }

    // ---------- ⏱ 타임랩스 ----------
    static final int[] TL_SEC = {1, 2, 5, 10, 30};
    private volatile boolean tlOn;
    private TimeLapse tl;

    private void toggleTimeLapse() {
        if (tlOn) { stopTimeLapse(); return; }
        String[] items = new String[TL_SEC.length];
        for (int i = 0; i < TL_SEC.length; i++) items[i] = TL_SEC[i] + "초마다 한 장 (10분 → " + Math.max(1, 600 / TL_SEC[i] / TimeLapse.FPS) + "초 영상)";
        new android.app.AlertDialog.Builder(this).setTitle("⏱ 타임랩스 간격")
                .setSingleChoiceItems(items, prefs.getInt("tlIdx", 1), (d, w) -> { prefs.edit().putInt("tlIdx", w).apply(); d.dismiss(); startTimeLapse(TL_SEC[w]); })
                .setNegativeButton("취소", null).show();
    }

    private void startTimeLapse(int sec) {
        if (tlOn) return;
        tl = new TimeLapse(this);
        tlOn = true;
        paintTool(tlBtn, true);
        tlBtn.setText("■ 타임랩스 0장");
        log("⏱ 타임랩스 시작 (" + sec + "초마다)");
        new Thread(() -> {
            TimeLapse t = tl;
            long next = System.currentTimeMillis();
            while (tlOn) {
                long now = System.currentTimeMillis();
                if (now >= next) {
                    next = now + sec * 1000L;
                    CameraSource c = cam;
                    byte[] j = c == null ? null : c.snapshot(90);
                    if (j != null) { t.add(j); int n = t.count(); runOnUiThread(() -> { if (tlOn) tlBtn.setText("■ 타임랩스 " + n + "장"); }); }
                }
                try { Thread.sleep(100); } catch (InterruptedException ignored) { }
            }
        }).start();
    }

    private void stopTimeLapse() {
        if (!tlOn) return;
        tlOn = false;
        paintTool(tlBtn, false);
        tlBtn.setText("⏱ 타임랩스");
        TimeLapse t = tl;
        if (t == null) return;
        if (t.count() < 2) { t.discard(); toast("사진이 너무 적어서 영상을 만들지 않았어요"); return; }
        String name = "aicam_timelapse_" + stamp();
        toast("⏱ " + t.count() + "장으로 영상을 만드는 중…");
        new Thread(() -> {
            try {
                android.net.Uri u = t.encode(this, "AI캠", name, (d, all) -> runOnUiThread(() -> answer.setText("⏱ 타임랩스 영상 만드는 중… " + d + "/" + all)));
                runOnUiThread(() -> { answer.setText("⏱ 타임랩스 영상을 저장했어요 (갤러리 Movies/AI캠)"); toast("⏱ 타임랩스 저장 완료"); });
                log("⏱ 타임랩스 저장 → 갤러리 Movies/AI캠/" + name + ".mp4");
                uploadClip(u, name, 0, "타임랩스", "");
            } catch (Exception e) {
                log("⏱ 타임랩스 만들기 실패: " + e.getMessage());
                runOnUiThread(() -> toast("타임랩스 실패: " + e.getMessage()));
            }
        }).start();
    }

    // ---------- 🎯 자동 프레이밍 (얼굴 따라가기) ----------
    private volatile boolean framing;

    private void toggleFraming() {
        if (framing) { framing = false; paintTool(frameBtn, false); return; }
        CameraSource c0 = cam;
        if (c0 == null || !c0.setCrop(null)) {
            toast("이 카메라는 자동 프레이밍이 안 돼요. '🔌 USB 웹캠'(직접 연결)이나 폰 뒤 카메라에서 써 주세요");
            return;
        }
        framing = true;
        paintTool(frameBtn, true);
        log("🎯 자동 프레이밍 시작 (얼굴을 가운데로)");
        new Thread(() -> {
            float[] cur = {0, 0, 1, 1}, tgt = {0, 0, 1, 1};
            long lastSeen = 0;
            int tick = 0;
            CameraSource used = cam;
            while (framing) {
                CameraSource c = cam;
                if (c != used) { used = c; cur = new float[]{0, 0, 1, 1}; }
                if (tick++ % 6 == 0 && c != null) {
                    float[] f = findFaces(c.snapshotForAi(70));
                    if (f != null) {
                        // f = {중심x, 중심y, 눈 사이 거리} (사진 기준 0~1) → 전체 화면 기준
                        float cx = f[0], cy = f[1], ed = f[2];
                        if (c.snapshotCropped()) { float w = cur[2] - cur[0], h = cur[3] - cur[1]; cx = cur[0] + cx * w; cy = cur[1] + cy * h; ed *= w; }
                        float size = Math.max(0.45f, Math.min(1f, ed * 9f));
                        float l = cx - size / 2, t = cy - size * 0.42f;
                        l = Math.max(0, Math.min(1 - size, l)); t = Math.max(0, Math.min(1 - size, t));
                        tgt = new float[]{l, t, l + size, t + size};
                        lastSeen = System.currentTimeMillis();
                    } else if (System.currentTimeMillis() - lastSeen > 2500) tgt = new float[]{0, 0, 1, 1};
                }
                boolean moved = false;
                for (int i = 0; i < 4; i++) { float d = tgt[i] - cur[i]; if (Math.abs(d) > 0.001f) { cur[i] += d * 0.12f; moved = true; } }
                if (moved && c != null) {
                    boolean full = cur[0] < 0.005f && cur[1] < 0.005f && cur[2] > 0.995f && cur[3] > 0.995f;
                    c.setCrop(full ? null : new android.graphics.RectF(cur[0], cur[1], cur[2], cur[3]));
                }
                try { Thread.sleep(60); } catch (InterruptedException ignored) { }
            }
            CameraSource c = cam;
            if (c != null) c.setCrop(null);
            log("🎯 자동 프레이밍 끝");
        }).start();
    }

    /** 얼굴들의 가운데와 크기 (휴대폰 안에서 찾기, 인터넷 안 씀) */
    private static float[] findFaces(byte[] jpeg) {
        if (jpeg == null) return null;
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
            o.inSampleSize = 2;
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
            if (b == null) return null;
            int w = 320, h = Math.max(2, (b.getHeight() * 320 / b.getWidth()) & ~1);
            android.graphics.Bitmap s = android.graphics.Bitmap.createScaledBitmap(b, w, h, true).copy(android.graphics.Bitmap.Config.RGB_565, false);
            b.recycle();
            android.media.FaceDetector.Face[] fs = new android.media.FaceDetector.Face[4];
            int n = new android.media.FaceDetector(w, h, fs.length).findFaces(s, fs);
            s.recycle();
            if (n <= 0) return null;
            float sx = 0, sy = 0, ed = 0;
            android.graphics.PointF p = new android.graphics.PointF();
            int used = 0;
            for (int i = 0; i < n; i++) {
                if (fs[i] == null || fs[i].confidence() < 0.3f) continue;
                fs[i].getMidPoint(p);
                sx += p.x; sy += p.y; ed = Math.max(ed, fs[i].eyesDistance()); used++;
            }
            if (used == 0) return null;
            return new float[]{sx / used / w, sy / used / h, ed / w};
        } catch (Throwable e) { return null; }
    }

    // ---------- 📝 프롬프터 ----------
    private ScrollView promptScroll;
    private TextView promptText;
    private volatile boolean promptOn, promptPaused;

    private void prompterDialog() {
        if (promptOn) { stopPrompter(); return; }
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        EditText e = edit(f);
        e.setSingleLine(false);
        e.setMinLines(5);
        e.setMaxLines(10);
        e.setGravity(Gravity.TOP);
        e.setHint("여기에 대본을 붙여넣거나 적어 주세요");
        e.setText(prefs.getString("promptScript", ""));
        f.addView(label("흐르는 속도"));
        android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax(9);
        sb.setProgress(prefs.getInt("promptSpeed", 3) - 1);
        sb.setProgressTintList(ColorStateList.valueOf(ACC));
        sb.setThumbTintList(ColorStateList.valueOf(ACC));
        f.addView(sb);
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this).setTitle("📝 프롬프터").setView(f)
                .setPositiveButton("화면 위에 띄우기", null)
                .setNeutralButton("전체 화면", null)
                .setNegativeButton("닫기", null).create();
        d.setOnShowListener(x -> {
            View.OnClickListener go = v -> {
                String sc = e.getText().toString().trim();
                if (sc.isEmpty()) { toast("대본을 먼저 넣어 주세요"); return; }
                prefs.edit().putString("promptScript", sc).putInt("promptSpeed", sb.getProgress() + 1).apply();
                d.dismiss();
                if (v == d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)) fullPrompter(sc); else startPrompter(sc);
            };
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(go);
            d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(go);
        });
        d.show();
    }

    private final Runnable promptTick = new Runnable() {
        @Override public void run() {
            if (!promptOn) return;
            if (!promptPaused) promptScroll.scrollBy(0, Math.max(1, prefs.getInt("promptSpeed", 3) * dp(1) / 2));
            bgH.postDelayed(this, 40);
        }
    };

    private void startPrompter(String sc) {
        promptText.setText(sc);
        int h = promptScroll.getHeight();
        promptText.setPadding(dp(16), Math.max(dp(60), h * 2 / 3), dp(16), Math.max(dp(60), h));
        promptScroll.setVisibility(View.VISIBLE);
        promptScroll.scrollTo(0, 0);
        promptOn = true; promptPaused = false;
        paintTool(promptBtn, true);
        promptBtn.setText("■ 프롬프터");
        bgH.removeCallbacks(promptTick);
        bgH.postDelayed(promptTick, 800);
    }

    private void stopPrompter() {
        promptOn = false;
        bgH.removeCallbacks(promptTick);
        promptScroll.setVisibility(View.GONE);
        paintTool(promptBtn, false);
        promptBtn.setText("📝 프롬프터");
    }

    /** 전체 화면 프롬프터 (폰을 카메라 옆에 세워 두고 읽기) */
    private void fullPrompter(String sc) {
        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF000000);
        sv.setVerticalScrollBarEnabled(false);
        TextView t = text(sc, 34, 0xFFFFFFFF, true);
        t.setLineSpacing(dp(8), 1f);
        int sh = getResources().getDisplayMetrics().heightPixels;
        t.setPadding(dp(24), sh / 2, dp(24), sh);
        sv.addView(t);
        final boolean[] paused = {false};
        t.setOnClickListener(v -> paused[0] = !paused[0]);
        d.setContentView(sv);
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (!d.isShowing()) return;
            if (!paused[0]) sv.scrollBy(0, Math.max(1, prefs.getInt("promptSpeed", 3) * dp(1) / 2 + 1));
            bgH.postDelayed(tick[0], 40);
        };
        d.setOnDismissListener(x -> bgH.removeCallbacks(tick[0]));
        d.show();
        toast("누르면 멈춤/다시 흐름 · 뒤로 가기로 끝");
        bgH.postDelayed(tick[0], 1200);
    }

    // ---------- ✋ 손 제스처 (AI가 몇 초마다 봄) ----------
    private volatile boolean gestureOn;

    private void toggleGesture() {
        if (gestureOn) { gestureOn = false; paintTool(gestBtn, false); log("✋ 손 제스처 끝"); return; }
        saveKey();
        if (key().isEmpty()) { toast("먼저 설정에서 Gemini API 키를 넣어 주세요"); return; }
        gestureOn = true;
        paintTool(gestBtn, true);
        log("✋ 손 제스처 시작: ✋ 녹화 시작 · ✊ 녹화 끝 · ✌️ 사진 · 👍 타임랩스");
        new Thread(() -> {
            long cool = 0;
            String prev = "";
            while (gestureOn) {
                try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
                if (!gestureOn || busy || liveOn() || System.currentTimeMillis() < cool) continue;
                try {
                    CameraSource c = cam;
                    byte[] j = c == null ? null : small(c.snapshotForAi(60), 480);
                    if (j == null) continue;
                    String a = Gemini.askWithRetry(key(), "gemini-flash-lite-latest, " + models(),
                            "사진에서 카메라를 향해 든 손 모양만 봐. 펼친 손바닥이면 OPEN, 주먹이면 FIST, 브이(검지·중지)면 V, 엄지척이면 THUMB, 손이 없거나 애매하면 NONE. 단어 하나만 답해.",
                            j, null, s -> { }).trim().toUpperCase(Locale.ROOT);
                    String g = a.contains("OPEN") ? "OPEN" : a.contains("FIST") ? "FIST" : a.contains("THUMB") ? "THUMB" : a.startsWith("V") ? "V" : "NONE";
                    if (g.equals("NONE") || g.equals(prev)) { prev = g; continue; }
                    prev = g;
                    cool = System.currentTimeMillis() + 4000;
                    final String gg = g;
                    runOnUiThread(() -> gestureAct(gg));
                } catch (Exception e) {
                    String m = String.valueOf(e.getMessage());
                    if (m.contains("429")) { log("✋ 사용 한도에 걸려서 잠깐 쉬어요"); cool = System.currentTimeMillis() + 30000; }
                }
            }
        }).start();
    }

    private void gestureAct(String g) {
        switch (g) {
            case "OPEN": if (!cam.isRecording()) { say("녹화 시작"); toggleRecord(); } break;
            case "FIST": if (cam.isRecording()) { say("녹화 끝"); toggleRecord(); } break;
            case "V": say("찰칵"); takePhoto(); break;
            case "THUMB": if (tlOn) { say("타임랩스 끝"); stopTimeLapse(); } else { say("타임랩스 시작"); startTimeLapse(TL_SEC[prefs.getInt("tlIdx", 1)]); } break;
        }
        log("✋ 제스처: " + g);
    }

    private static byte[] small(byte[] jpeg, int maxW) {
        if (jpeg == null) return null;
        try {
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            if (b == null || b.getWidth() <= maxW) return jpeg;
            android.graphics.Bitmap s = android.graphics.Bitmap.createScaledBitmap(b, maxW, b.getHeight() * maxW / b.getWidth(), true);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            s.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, bo);
            s.recycle(); b.recycle();
            return bo.toByteArray();
        } catch (Throwable e) { return jpeg; }
    }

    // ---------- 🗣 음성 명령 (휴대폰 음성 인식) ----------
    private android.speech.SpeechRecognizer vcRec;
    private boolean voiceOn, vcListening;

    private void toggleVoiceCmd() {
        if (voiceOn) {
            voiceOn = false;
            pauseVoice();
            if (vcRec != null) { try { vcRec.destroy(); } catch (Exception ignored) { } vcRec = null; }
            paintTool(voiceBtn, false);
            log("🗣 음성 명령 끝");
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 3); return; }
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) { toast("이 폰에는 음성 인식이 없어요 (구글 앱을 설치·업데이트해 주세요)"); return; }
        voiceOn = true;
        paintTool(voiceBtn, true);
        log("🗣 음성 명령 시작: '사진 찍어', '녹화 시작', '녹화 끝', '줌 인', '밝게'…");
        listenCmd();
    }

    private void pauseVoice() {
        if (vcRec != null && vcListening) { try { vcRec.cancel(); } catch (Exception ignored) { } }
        vcListening = false;
        if (voiceOn) { bgH.removeCallbacks(vcRetry); bgH.postDelayed(vcRetry, 1500); }
    }

    private final Runnable vcRetry = this::listenCmd;

    private void listenCmd() {
        if (!voiceOn || isFinishing()) return;
        bgH.removeCallbacks(vcRetry);
        if (busy || liveOn() || following || Mic.busy() || (ttsReady && tts.isSpeaking())) { bgH.postDelayed(vcRetry, 1000); return; }
        if (vcRec == null) {
            vcRec = android.speech.SpeechRecognizer.createSpeechRecognizer(this);
            vcRec.setRecognitionListener(new android.speech.RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) { }
                @Override public void onBeginningOfSpeech() { }
                @Override public void onRmsChanged(float v) { }
                @Override public void onBufferReceived(byte[] b) { }
                @Override public void onEndOfSpeech() { }
                @Override public void onError(int e) { vcListening = false; if (voiceOn) bgH.postDelayed(vcRetry, e == android.speech.SpeechRecognizer.ERROR_NO_MATCH || e == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? 200 : 1500); }
                @Override public void onResults(Bundle b) {
                    vcListening = false;
                    java.util.ArrayList<String> r = b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null) for (String s : r) if (voiceCmd(s)) break;
                    if (voiceOn) bgH.postDelayed(vcRetry, 600);
                }
                @Override public void onPartialResults(Bundle b) { }
                @Override public void onEvent(int t, Bundle b) { }
            });
        }
        android.content.Intent it = new android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        it.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        it.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
        it.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        it.putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        try { vcRec.startListening(it); vcListening = true; } catch (Exception e) { bgH.postDelayed(vcRetry, 2000); }
    }

    /** 알아들은 말이 명령이면 실행하고 true */
    private boolean voiceCmd(String raw) {
        String t = raw.replace(" ", "");
        if (t.matches(".*(녹화|촬영|영상)(끝|멈|정지|그만|종료|중지).*") || t.contains("그만찍")) {
            if (cam.isRecording()) { toggleRecord(); say("녹화 끝"); } return done("녹화 끝", raw);
        }
        if (t.matches(".*(녹화|촬영|영상)(시작|해|찍어|켜).*")) {
            if (!cam.isRecording()) { say("녹화 시작"); toggleRecord(); } return done("녹화 시작", raw);
        }
        if (t.contains("타임랩스")) {
            if (t.matches(".*(끝|멈|그만|종료|정지).*")) { if (tlOn) stopTimeLapse(); }
            else if (!tlOn) startTimeLapse(TL_SEC[prefs.getInt("tlIdx", 1)]);
            return done("타임랩스", raw);
        }
        if (t.contains("프롬프터") || t.contains("대본")) {
            if (t.matches(".*(끝|멈|그만|꺼).*")) { if (promptOn) stopPrompter(); }
            else if (!promptOn && !prefs.getString("promptScript", "").isEmpty()) startPrompter(prefs.getString("promptScript", ""));
            return done("프롬프터", raw);
        }
        if (t.contains("줌인") || t.contains("확대") || t.contains("가까이")) { ctlStep("zoom", 20); return done("줌 인", raw); }
        if (t.contains("줌아웃") || t.contains("축소") || t.contains("멀리")) { ctlStep("zoom", -20); return done("줌 아웃", raw); }
        if (t.contains("밝게")) { ctlStep("bright", 12); return done("밝게", raw); }
        if (t.contains("어둡게")) { ctlStep("bright", -12); return done("어둡게", raw); }
        if (t.contains("사진") || t.contains("찍어") || t.contains("찰칵") || t.contains("김치")) { say("찰칵"); takePhoto(); return done("사진", raw); }
        return false;
    }

    private boolean done(String what, String heard) { log("🗣 \"" + heard + "\" → " + what); return true; }

    private void ctlStep(String k, int d) {
        CameraSource c = cam;
        ctlExec.execute(() -> {
            if (c == null) return;
            int v = prefs.contains("ctl_" + k) ? prefs.getInt("ctl_" + k, 50) : c.ctlGet(k);
            if (v < 0) { runOnUiThread(() -> toast("이 카메라는 " + (k.equals("zoom") ? "줌" : "밝기") + " 조절이 안 돼요")); return; }
            int nv = Math.max(0, Math.min(100, v + d));
            prefs.edit().putInt("ctl_" + k, nv).apply();
            c.ctlSet(k, nv);
        });
    }

    // ============================== 🎛 화면 조절 (DJI 앱처럼) ==============================
    private LinearLayout ctlBox;
    private View gridView;
    private final java.util.concurrent.ExecutorService ctlExec = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.Map<String, Integer> ctlPending = new java.util.concurrent.ConcurrentHashMap<>();

    /** 카메라가 켜지면 저장해 둔 값 다시 넣기 */
    private void restoreCtl(CameraSource[] hold) {
        ctlExec.execute(() -> {
            try { Thread.sleep(700); } catch (InterruptedException ignored) { }
            CameraSource c = hold[0];
            if (c == null) return;
            int n = 0;
            for (String k : CameraSource.CTL_KEYS) if (prefs.contains("ctl_" + k)) { c.ctlSet(k, prefs.getInt("ctl_" + k, 50)); n++; }
            if (n > 0) log("🎛 화면 조절 값 " + n + "개 다시 적용");
        });
    }

    private void ctlSet(String k, int pct) {
        ctlPending.put(k, pct);
        ctlExec.execute(() -> { Integer v = ctlPending.remove(k); CameraSource c = cam; if (v != null && c != null) c.ctlSet(k, v); });
    }

    private void toggleCtl() {
        if (ctlBox.getVisibility() == View.VISIBLE) { ctlBox.setVisibility(View.GONE); return; }
        ctlBox.setVisibility(View.VISIBLE);
        ctlBox.removeAllViews();
        ctlBox.addView(text("화면 조절", 16, TXT, true));
        TextView wait = text("카메라가 지원하는 항목을 확인하는 중…", 12, SUB, false);
        ctlBox.addView(wait);
        CameraSource c = cam;
        ctlExec.execute(() -> {
            int[] cur = new int[CameraSource.CTL_KEYS.length];
            for (int i = 0; i < cur.length; i++) cur[i] = c == null ? -1 : c.ctlGet(CameraSource.CTL_KEYS[i]);
            runOnUiThread(() -> buildCtl(cur, wait));
        });
    }

    private void buildCtl(int[] cur, TextView wait) {
        StringBuilder no = new StringBuilder();
        int shown = 0;
        wait.setText("밀어서 바로 바꿔요. 바꾼 값은 기억해서 다음에 켜도 그대로예요.");
        for (int i = 0; i < cur.length; i++) {
            String k = CameraSource.CTL_KEYS[i], name = CameraSource.CTL_NAMES[i];
            if (cur[i] < 0) { no.append(no.length() > 0 ? ", " : "").append(name); continue; }
            shown++;
            LinearLayout hr = new LinearLayout(this);
            hr.setGravity(Gravity.CENTER_VERTICAL);
            hr.setPadding(0, dp(12), 0, 0);
            TextView nm = text(name + (k.equals("wb") ? "  (← 차갑게 · 따뜻하게 →)" : ""), 14, TXT, true);
            hr.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));
            boolean manual = prefs.contains("ctl_" + k);
            TextView val = text(manual ? cur[i] + "" : "자동", 13, manual ? ACC : SUB, true);
            hr.addView(val);
            TextView au = text("  ↺", 16, SUB, true);
            au.setPadding(dp(8), 0, dp(4), 0);
            hr.addView(au);
            ctlBox.addView(hr);
            android.widget.SeekBar sb = new android.widget.SeekBar(this);
            sb.setMax(100);
            sb.setProgress(cur[i]);
            sb.setProgressTintList(ColorStateList.valueOf(ACC));
            sb.setThumbTintList(ColorStateList.valueOf(ACC));
            sb.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A3F4A));
            sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                    if (!user) return;
                    val.setText(String.valueOf(p)); val.setTextColor(ACC);
                    prefs.edit().putInt("ctl_" + k, p).apply();
                    ctlSet(k, p);
                }
                @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
                @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
            });
            ctlBox.addView(sb, new LinearLayout.LayoutParams(-1, dp(36)));
            au.setOnClickListener(v -> autoCtl(k, sb, val));
        }
        if (shown == 0) wait.setText("이 카메라는 화면 조절을 지원하지 않아요. 웹캠이 꽂혀 있는지, 화면이 나오는지 확인해 주세요.");
        if (no.length() > 0) { TextView n = text("이 카메라가 지원 안 함: " + no, 12, SUB, false); n.setPadding(0, dp(10), 0, 0); ctlBox.addView(n); }
        if (shown > 0) {
            TextView all = text("↺ 모두 자동으로", 14, TXT, true);
            all.setGravity(Gravity.CENTER);
            all.setPadding(dp(10), dp(12), dp(10), dp(12));
            all.setBackground(press(CARD2, 14));
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, -2);
            ap.topMargin = dp(12);
            ctlBox.addView(all, ap);
            all.setOnClickListener(v -> {
                SharedPreferences.Editor e = prefs.edit();
                for (String k : CameraSource.CTL_KEYS) e.remove("ctl_" + k);
                e.apply();
                CameraSource c = cam;
                ctlExec.execute(() -> { if (c != null) for (String k : CameraSource.CTL_KEYS) c.ctlAuto(k); });
                ctlBox.setVisibility(View.GONE);
                toast("모두 자동으로 돌렸어요");
            });
        }
    }

    private void autoCtl(String k, android.widget.SeekBar sb, TextView val) {
        prefs.edit().remove("ctl_" + k).apply();
        CameraSource c = cam;
        ctlExec.execute(() -> {
            if (c == null) return;
            c.ctlAuto(k);
            try { Thread.sleep(250); } catch (InterruptedException ignored) { }
            int v = c.ctlGet(k);
            runOnUiThread(() -> { if (v >= 0) sb.setProgress(v); val.setText("자동"); val.setTextColor(SUB); });
        });
    }

    /** 카메라 바꾸기 (웹캠 ↔ 폰 뒤 ↔ 폰 앞) */
    private void switchCam(int src) {
        stopLoops();
        if (live != null) live.running = false;
        cam.stop();
        cam = makeCam(src);
        status.setText(src == 0 || src == 3 ? "웹캠을 꽂아 주세요 (USB-C / OTG)" : "폰 카메라 켜는 중…");
        status.setTextColor(SUB);
        status.setBackground(round(CARD, 16));
        // 미리보기 화면을 새로 만든다: 웹캠 직접 연결이 화면을 그리던 상태로는 폰 카메라가 그 화면에 붙지 못한다
        if (previewView != null) {
            curSurface = null;
            previewView.setVisibility(android.view.View.GONE);
            previewView.postDelayed(() -> previewView.setVisibility(android.view.View.VISIBLE), 150);
        } else if (curSurface != null) cam.setSurface(curSurface);
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cam.start();
        log("카메라: " + CAMS[src]);
    }

    private String stamp() { return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.KOREA).format(new Date()); }

    /** 사진 찍기 (지금 화질 그대로) */
    private void takePhoto() {
        if (cam instanceof PhoneCam) {
            ((PhoneCam) cam).takePhoto((u, err) -> runOnUiThread(() -> toast(err != null ? err : "📸 고화질 사진을 저장했어요")));
            return;
        }
        byte[] j = cam.snapshot(95);
        if (j == null) { toast("웹캠 화면이 아직 없어요"); return; }
        savePhoto(j, "AI캠");
        log("📸 사진 저장 (" + cam.width() + "×" + cam.height() + ") → 갤러리 Pictures/AI캠");
        runOnUiThread(() -> toast("📸 사진을 저장했어요"));
    }

    private void toggleRecord() {
        if (liveOn()) { toast("라이브 중엔 녹화할 수 없어요"); return; }
        if (cam.isRecording()) { cam.stopRecording(); return; }
        if (autoShoot) { toast("자동 촬영 중이에요. 먼저 자동 촬영을 꺼 주세요"); return; }
        recLabel.setText("■ 녹화 끝내기");
        bgH.postDelayed(this::refreshBg, 1500);
        cam.startRecording(this, "AI캠", "aicam_" + stamp(), true, (uri, err) -> runOnUiThread(() -> {
            recLabel.setText("녹화 시작");
            if (err != null) { toast(err); log(err); }
            else { toast("🎥 영상을 저장했어요 (갤러리 Movies/AI캠)"); log("🎥 녹화 저장 → 갤러리 Movies/AI캠"); }
        }));
    }

    /** AI가 몇 초마다 화면을 보고, 쓸 만한 장면이면 짧은 클립을 찍음 */
    private void toggleAuto() {
        saveKey();
        if (key().isEmpty()) { toast("먼저 API 키를 넣어 주세요"); return; }
        if (liveOn()) { toast("라이브 중엔 자동 촬영을 쓸 수 없어요"); return; }
        autoShoot = !autoShoot;
        autoLabel.setText(autoShoot ? "■ 자동 촬영 끄기" : "자동 촬영 켜기");
        if (!autoShoot) { if (cam.isRecording()) cam.stopRecording(); log("🤖 자동 촬영 끝 (클립 " + clips + "개)"); return; }
        if (cam.isRecording()) cam.stopRecording();
        String want = wantEdit.getText().toString().trim();
        prefs.edit().putString("want", want).apply();
        int sec = CLIP_SEC[prefs.getInt("clipIdx", 1)];
        log("🤖 자동 촬영 시작 (" + sec + "초 클립)" + (want.isEmpty() ? "" : " · 원하는 장면: " + want));
        new Thread(() -> {
            String lastWhy = "";
            while (autoShoot) {
                try { Thread.sleep(2500); } catch (InterruptedException ignored) { }
                if (!autoShoot || cam.isRecording()) continue;
                byte[] j = cam.snapshotForAi(70);
                if (j == null) continue;
                try {
                    String p = "너는 유튜브·쇼츠 촬영 감독이야. 첨부 사진은 웹캠으로 지금 보이는 장면이야.\n"
                            + (want.isEmpty() ? "" : "사용자가 찍고 싶은 장면: " + want + "\n")
                            + "이 장면이 영상으로 쓸 만한지 0~10점으로 평가해. 높은 점수: 주인공(사람·손·제품·작업)이 화면 안에 선명하고, 움직임이나 볼거리가 있고"
                            + (want.isEmpty() ? "" : ", 원하는 장면과 맞을 때") + ". 낮은 점수: 빈 화면, 흐림, 가려짐, 아무 일도 없음, 바로 전과 같은 장면.\n"
                            + (lastWhy.isEmpty() ? "" : "바로 전에 찍은 장면: " + lastWhy + "\n")
                            + "한 줄 JSON으로만 답해: {\"score\":숫자,\"scene\":\"장면 설명 짧게\"}";
                    String a = Gemini.askWithRetry(key(), "gemini-flash-lite-latest, " + models(), p, j, null, this::log).trim();
                    if (!a.contains("{")) continue;
                    org.json.JSONObject r = new org.json.JSONObject(a.substring(a.indexOf('{'), a.lastIndexOf('}') + 1));
                    int score = r.optInt("score", 0);
                    String scene = r.optString("scene");
                    if (score < 7) { log("🤖 " + score + "점 · " + scene + " (안 찍음)"); continue; }
                    lastWhy = scene;
                    final CountDownLatchHolder done = new CountDownLatchHolder();
                    log("🤖 " + score + "점 · " + scene + " → " + sec + "초 촬영!");
                    final String name = "aicam_auto_" + stamp();
                    final int sc = score;
                    cam.startRecording(this, "AI캠_자동촬영", name, true, 5_000_000, (uri, err) -> {
                        if (err == null) {
                            clips++; session.add("자동 촬영 클립: " + scene);
                            runOnUiThread(() -> answer.setText("🤖 자동 촬영 클립 " + clips + "개 저장됨\n마지막: " + scene));
                            uploadClip(uri, name, sc, scene, want);
                        }
                        else log(err);
                        done.latch.countDown();
                    });
                    Thread.sleep(sec * 1000L);
                    cam.stopRecording();
                    done.latch.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    Thread.sleep(3000); // 같은 장면 연속 촬영 방지
                } catch (Exception e) {
                    log("자동 촬영 오류: " + e.getMessage());
                    try { Thread.sleep(5000); } catch (InterruptedException ignored) { }
                }
            }
        }).start();
    }

    /** 클립 + 장면 메모를 드라이브로 (쇼츠 만들 때 Claude가 읽을 수 있게) */
    private void uploadClip(android.net.Uri uri, String name, int score, String scene, String want) {
        if (!prefs.getBoolean("autoUpload", true) || uri == null) return;
        String url = prefs.getString("uploadUrl", "").trim(), k = prefs.getString("uploadKey", "").trim();
        if (url.isEmpty()) { log("📤 드라이브 업로드 설정이 없어서 폰에만 저장했어요"); return; }
        uploadPool.submit(() -> {
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    byte[] data;
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                        byte[] b = new byte[65536]; int n;
                        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                        data = bo.toByteArray();
                    }
                    if (data.length > 30 * 1024 * 1024) { log("📤 클립이 너무 커서(30MB↑) 드라이브엔 안 올렸어요"); return; }
                    Uploader.upload(url, k, name + ".mp4", "video/mp4", data, null);
                    String note = "시각: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(new Date())
                            + "\n앱: 쟁부리 AI 캠 자동 촬영\n점수: " + score + "/10\n장면: " + scene
                            + (want.isEmpty() ? "" : "\n찍고 싶었던 장면: " + want) + "\n크기: " + (data.length / 1024) + "KB\n";
                    Uploader.upload(url, k, name + ".txt", null, null, note);
                    uploaded++;
                    log("📤 드라이브에 올림: " + name + " (" + data.length / 1024 + "KB)");
                    runOnUiThread(this::updateKey);
                    return;
                } catch (Exception e) {
                    log("📤 업로드 실패 (" + attempt + "/3): " + e.getMessage());
                    try { Thread.sleep(attempt * 5000L); } catch (InterruptedException ignored) { }
                }
            }
        });
    }

    static class CountDownLatchHolder { final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1); }

    private void stopLoops() {
        watching = false; checking = false; autoShoot = false;
        if (driving) stopDrive();
        if (cam != null && cam.isRecording()) cam.stopRecording();
        if (autoLabel != null) autoLabel.setText("자동 촬영 켜기");
        if (recLabel != null) recLabel.setText("녹화 시작");
        if (watchLabel != null) watchLabel.setText("지켜보기 켜기");
        if (checkLabel != null) checkLabel.setText("체크 확인 켜기");
    }

    private void savePhoto(byte[] jpeg, String folder) {
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "aicam_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.KOREA).format(new Date()) + ".jpg");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + folder);
            android.net.Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u != null) try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(jpeg); }
        } catch (Exception e) { log("사진 저장 실패: " + e.getMessage()); }
    }

    private String history() {
        if (session.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n(최근 기록: ");
        for (int i = Math.max(0, session.size() - 3); i < session.size(); i++) { String s = session.get(i); sb.append(s.length() > 150 ? s.substring(0, 150) : s).append(" / "); }
        return sb.append(")").toString();
    }

    private String ask(String prompt, byte[] jpeg, byte[] wav) throws Exception {
        log("생각 중…");
        return Gemini.askWithRetry(key(), models(), prompt, jpeg, wav, this::log).trim();
    }

    private void show(String s, boolean speak) {
        runOnUiThread(() -> answer.setText(s));
        if (speak && prefs.getBoolean("speak", true)) say(s.replaceAll("^[^가-힣A-Za-z0-9]+", ""));
    }

    private void say(String s) { if (liveOn() && live.isAudio()) return; if (ttsReady) { tts.setSpeechRate(prefs.getFloat("rate", 1.0f) * 1.05f); tts.setLanguage(Locale.KOREAN); tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "a" + System.nanoTime()); } }

    private void waitSpeech(int sec) {
        long end = System.currentTimeMillis() + sec * 1000L;
        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
        while (ttsReady && tts.isSpeaking() && System.currentTimeMillis() < end) { try { Thread.sleep(100); } catch (InterruptedException ignored) { } }
    }

    // ============================== 키 ==============================
    private String key() { return prefs.getString("key", "").trim(); }
    private String models() { return prefs.getString("model", "gemini-3.8-flash, gemini-flash-lite-latest"); }

    private void saveKey() {
        if (keyEdit == null) return;
        SharedPreferences.Editor e = prefs.edit().putString("key", keyEdit.getText().toString().replaceAll("\\s", "")).putString("model", modelEdit.getText().toString().trim());
        if (callSrvEdit != null) e.putString("callServer", callSrvEdit.getText().toString().trim().replaceAll("/+$", "")).putString("callToken", callTokEdit.getText().toString().trim());
        if (kakaoEdit != null) e.putString("kakaoKey", kakaoEdit.getText().toString().replaceAll("\\s", ""));
        if (claudeKeyEdit != null) e.putString("claudeKey", Claude.cleanKey(claudeKeyEdit.getText().toString()))
                .putString("claudeModel", claudeModelEdit.getText().toString().trim());
        e.apply();
    }

    private void updateClaude() {
        if (claudeStatus == null) return;
        String k = Claude.key();
        if (k.isEmpty()) { claudeStatus.setText("Claude 키가 없어요 (Gemini만 사용)"); claudeStatus.setTextColor(SUB); return; }
        claudeStatus.setText("🔑 Claude 키: " + (k.length() > 14 ? k.substring(0, 10) + "…" + k.substring(k.length() - 4) : k)
                + (Claude.on() ? " · 켜짐 (" + Claude.model() + ")" : " · 꺼짐"));
        claudeStatus.setTextColor(TXT);
    }

    private void pasteClaudeKey() {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence c = cm.hasPrimaryClip() ? cm.getPrimaryClip().getItemAt(0).coerceToText(this) : null;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("sk-ant-[0-9A-Za-z_\\-]{20,}").matcher(c == null ? "" : c);
            if (!m.find()) { toast("복사한 글에서 Claude 키를 못 찾았어요"); return; }
            claudeKeyEdit.setText(m.group()); saveKey(); updateClaude(); toast("Claude 키를 넣었어요");
        } catch (Exception e) { toast("붙여넣기 실패"); }
    }

    private void testClaudeKey() {
        saveKey(); updateClaude();
        String k = Claude.key();
        if (k.isEmpty()) { toast("Claude 키를 먼저 넣어 주세요"); return; }
        claudeStatus.setText("⏳ Claude 키 확인 중…");
        String model = Claude.model();
        new Thread(() -> {
            String msg; int c;
            try { String a = Claude.ask(k, model, "'연결 성공'이라고만 답해.", null); msg = "✅ Claude 키가 잘 돼요! (" + model + ") " + a.trim(); c = GREEN; }
            catch (Exception e) { msg = "❌ " + Claude.why(e.getMessage()) + "\n(" + e.getMessage() + ")"; c = RED; }
            String fm = msg; int fc = c;
            runOnUiThread(() -> { claudeStatus.setText(fm); claudeStatus.setTextColor(fc); });
        }).start();
    }

    private void updateKey() {
        if (uploadStatus != null) uploadStatus.setText(prefs.getString("uploadUrl", "").isEmpty()
                ? "드라이브 업로드 설정이 없어요 (안경 앱에 업로드 주소를 넣고 '안경 앱 키'를 눌러 주세요)"
                : "드라이브 '안경 촬영/오늘 날짜' 폴더로 올라가요" + (uploaded > 0 ? " · 오늘 " + uploaded + "개 올림" : ""));
        String k = key();
        if (k.isEmpty()) { keyStatus.setText("❌ API 키가 없어요"); keyStatus.setTextColor(RED); return; }
        keyStatus.setText("🔑 키: " + (k.length() > 10 ? k.substring(0, 5) + "…" + k.substring(k.length() - 4) : k));
        keyStatus.setTextColor(TXT);
    }

    private void importKey(boolean tell) {
        try (android.database.Cursor c = getContentResolver().query(android.net.Uri.parse("content://com.jengburi.glassesai.key"), null, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null && !c.getString(0).trim().isEmpty()) {
                String k = c.getString(0).trim(), m = c.getString(1);
                SharedPreferences.Editor e = prefs.edit().putString("key", k);
                if (c.getColumnCount() >= 5 && c.getString(3) != null && !c.getString(3).isEmpty())
                    e.putString("uploadUrl", c.getString(3)).putString("uploadKey", c.getString(4));
                if (m != null && m.contains("gemini")) e.putString("model", m.trim());
                if (c.getColumnCount() >= 8 && c.getString(5) != null && !c.getString(5).trim().isEmpty()) {
                    e.putString("claudeKey", c.getString(5).trim()).putString("claudeModel", c.getString(6) == null ? "" : c.getString(6).trim());
                    if (!prefs.contains("claudeOn")) e.putBoolean("claudeOn", c.getInt(7) == 1);
                }
                e.apply();
                if (claudeKeyEdit != null) { claudeKeyEdit.setText(Claude.key()); claudeModelEdit.setText(prefs.getString("claudeModel", "")); updateClaude(); }
                if (keyEdit != null) { keyEdit.setText(k); if (m != null && m.contains("gemini")) modelEdit.setText(m.trim()); }
                updateKey();
                log("🔑 안경 앱에서 키를 가져왔어요");
                if (tell) toast("안경 앱의 키를 가져왔어요");
                return;
            }
            if (tell) toast("안경 앱에 저장된 키가 없어요");
        } catch (Exception e) {
            if (tell) toast("안경 앱 키를 못 가져왔어요. 안경 앱을 최신으로 업데이트한 뒤 이 앱을 다시 설치해 주세요");
            log("안경 앱 키 가져오기 실패: " + e.getMessage());
        }
    }

    private void pasteKey() {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence c = cm.hasPrimaryClip() ? cm.getPrimaryClip().getItemAt(0).coerceToText(this) : null;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(AIza[0-9A-Za-z_\\-]{20,}|AQ\\.[0-9A-Za-z_\\-\\.]{20,})").matcher(c == null ? "" : c);
            if (!m.find()) { toast("복사한 글에서 키를 못 찾았어요"); return; }
            keyEdit.setText(m.group(1)); saveKey(); updateKey(); toast("키를 넣었어요");
        } catch (Exception e) { toast("붙여넣기 실패"); }
    }

    private void testKey() {
        saveKey(); updateKey();
        keyStatus.setText("⏳ 키 확인 중…");
        new Thread(() -> {
            String msg; int c;
            try { Gemini.askWithRetry(key(), models(), "'연결 성공'이라고만 답해.", null, null, this::log); msg = "✅ 키가 잘 돼요!"; c = GREEN; }
            catch (Exception e) { msg = "❌ " + e.getMessage(); c = RED; }
            String fm = msg; int fc = c;
            runOnUiThread(() -> { keyStatus.setText(fm); keyStatus.setTextColor(fc); });
        }).start();
    }

    // ============================== 꾸미기 ==============================
    private void log(String s) {
        synchronized (logBuf) {
            logBuf.insert(0, new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date()) + " " + s + "\n");
            if (logBuf.length() > 2500) logBuf.setLength(2500);
        }
        runOnUiThread(() -> { if (logView != null) logView.setText(logBuf.toString()); });
    }

    private void toast(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show(); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private GradientDrawable round(int color, int r) { GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(r)); return g; }
    /** 금색 그라데이션 (쟁부리 AI 안경의 주 버튼) */
    private GradientDrawable accBg(int r) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFFFFD36B, ACC});
        g.setCornerRadius(dp(r));
        return g;
    }
    private android.graphics.drawable.Drawable press(int color, int r) { return new RippleDrawable(ColorStateList.valueOf(RIPPLE), round(color, r), round(0xFFFFFFFF, r)); }

    /** 글 앞의 이모지 떼기 (디자인: 이모지 대신 선 아이콘) */
    private static String noEmoji(String s) { return s == null ? null : s.replaceAll("^[^가-힣A-Za-z0-9\"'(\\[]+", "").trim(); }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private TextView label(String s) { TextView t = text(noEmoji(s), 13, SUB, true); t.setPadding(0, dp(14), 0, dp(6)); return t; }
    private TextView groupTitle(String s) { TextView t = text(s, 16, TXT, true); t.setPadding(0, dp(16), 0, dp(8)); return t; }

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

    private LinearLayout row(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(-dp(4), 0, -dp(4), 0);
        parent.addView(r, lp);
        return r;
    }

    private android.widget.ImageView icon(String name, int color, int sizeDp) {
        android.widget.ImageView v = new android.widget.ImageView(this);
        int id = getResources().getIdentifier("ln_" + name, "drawable", getPackageName());
        if (id != 0) v.setImageResource(id);
        v.setColorFilter(color);
        return v;
    }

    private View iconBox(String name, int[] tone, int boxDp, int iconDp, int radiusDp) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(round(tone[0], radiusDp));
        f.addView(icon(name, tone[1], iconDp), new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        return f;
    }

    private static final String[][] EMOJI_ICON = {
            {"📸", "camera"}, {"👀", "eye"}, {"🔴", "record"}, {"📝", "meeting"}, {"🤖", "sparkle"}, {"🎬", "clapper"}, {"📂", "folder"},
            {"☑", "check"}, {"✅", "check"}, {"💡", "sparkle"}, {"📖", "book"}, {"🔄", "replay"}, {"🗣", "chat"}, {"📺", "ear"}, {"📋", "menu"},
            {"🔍", "microscope"}, {"🚦", "drive"}, {"🎤", "mic"}, {"🅿", "parking"}, {"🚗", "car"}, {"⏱", "replay"}, {"🍳", "cook"}, {"📒", "book"}, {"🌐", "globe"}};

    private String iconFor(String emoji) {
        if (emoji != null) for (String[] p : EMOJI_ICON) if (emoji.startsWith(p[0])) return p[1];
        return "sparkle";
    }

    private int[] toneOf(int color) {
        if (color == GREEN) return T_GREEN;
        if (color == RED) return T_PINK;
        if (color == PURPLE) return T_PURPLE;
        if (color == BLUE || color == ACC) return T_BLUE;
        if (color == SUB) return T_TEAL;
        return T_ORANGE;
    }

    /** 화면 맨 위 제목 (+ 오른쪽 설정 버튼) */
    private void header(LinearLayout col, String title, String sub, boolean settingsBtn) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setMinimumHeight(dp(48));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(text(title, 22, TXT, true));
        if (sub != null) tx.addView(text(sub, 12, SUB, false));
        h.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        if (settingsBtn) {
            FrameLayout s = new FrameLayout(this);
            s.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), round(CARD, 22), null));
            s.setContentDescription("설정");
            s.addView(icon("gear", TXT, 20), new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
            s.setOnClickListener(v -> showCTab(3));
            h.addView(s, new LinearLayout.LayoutParams(dp(44), dp(44)));
        }
        col.addView(h, new LinearLayout.LayoutParams(-1, -2));
    }

    private TextView pill(String s, int bg, int fg) {
        TextView t = text(s, 13, fg, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(36));
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), round(bg, 18), null));
        return t;
    }

    /** 카메라 화면 아래 큰 버튼 (첫 번째는 파란색). 이름 TextView 는 두 번째 자식 */
    private View cell(LinearLayout row, String ic, int[] tone, String name, boolean primary) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(4), dp(10), dp(4), dp(10));
        t.setMinimumHeight(dp(84));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? ACC_PRESS : RIPPLE), primary ? accBg(20) : round(CARD, 20), null));
        if (primary) {
            FrameLayout b = new FrameLayout(this);
            b.setBackground(round(0x26000000, 17));
            b.addView(icon(ic, ON_ACC, 19), new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER));
            t.addView(b, new LinearLayout.LayoutParams(dp(34), dp(34)));
        } else t.addView(iconBox(ic, tone, 34, 19, 10), new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView n = text(name, 12, primary ? ON_ACC : TXT, true);
        n.setGravity(Gravity.CENTER);
        n.setMaxLines(2);
        n.setPadding(0, dp(6), 0, 0);
        t.addView(n);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(8), dp(4), dp(4));
        row.addView(t, lp);
        return t;
    }

    /** 회색 바탕 작은 버튼 (아이콘 + 글) */
    private TextView chip(LinearLayout row, String ic, String s) {
        TextView t = text(s, 13, TXT, true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(40));
        t.setPadding(dp(12), 0, dp(14), 0);
        GradientDrawable cg = round(CARD, 20);
        cg.setStroke(dp(1), LINE);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), cg, null));
        int id = getResources().getIdentifier("ln_" + ic, "drawable", getPackageName());
        if (id != 0) {
            android.graphics.drawable.Drawable d = getDrawable(id).mutate();
            d.setTint(TXT);
            d.setBounds(0, 0, dp(16), dp(16));
            t.setCompoundDrawables(d, null, null, null);
            t.setCompoundDrawablePadding(dp(6));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        row.addView(t, lp);
        return t;
    }

    private TextView primaryBtn(LinearLayout parent, String s) {
        TextView t = text(s, 16, ON_ACC, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_PRESS), accBg(26), null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52));
        lp.topMargin = dp(12);
        parent.addView(t, lp);
        return t;
    }

    private View bigTile(LinearLayout parent, String emoji, String title, String sub) {
        LinearLayout t = new LinearLayout(this);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(18), dp(16), dp(18), dp(16));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ACC_PRESS), accBg(22), null));
        FrameLayout b = new FrameLayout(this);
        b.setBackground(round(0x26000000, 19));
        b.addView(icon(iconFor(emoji), ON_ACC, 20), new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        t.addView(b, new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(14), 0, 0, 0);
        tx.addView(text(title, 17, ON_ACC, true));
        tx.addView(text(sub, 12, 0xCC1A1300, false));
        t.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10); lp.bottomMargin = dp(4);
        parent.addView(t, lp);
        return t;
    }

    /** 흰 카드 버튼: 아이콘 네모 + 이름 + 설명. 이름 TextView 는 두 번째 자식 */
    private View tile(LinearLayout row, String emoji, String name, String ex, int color) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(dp(14), dp(14), dp(14), dp(14));
        t.setBackground(press(CARD, 20));
        t.addView(iconBox(iconFor(emoji), toneOf(color), 34, 19, 10), new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView n = text(name, 15, TXT, true); n.setPadding(0, dp(8), 0, 0); t.addView(n);
        TextView e = text(ex, 12, SUB, false); e.setPadding(0, dp(2), 0, 0); t.addView(e);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        row.addView(t, lp);
        return t;
    }

    private TextView smallBtn(LinearLayout row, String s) {
        TextView t = text(noEmoji(s), 13, TXT, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(44));
        t.setPadding(dp(4), dp(10), dp(4), dp(10));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), round(CARD2, 14), null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        row.addView(t, lp);
        return t;
    }

    private EditText edit(LinearLayout parent) {
        EditText e = new EditText(this);
        e.setSingleLine(); e.setTextColor(TXT); e.setHintTextColor(0xFF5C6370); e.setTextSize(15);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setBackground(round(CARD2, 14));
        parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    private Switch blueSwitch() {
        Switch s = new Switch(this);
        s.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ACC, 0xFF8A8F99}));
        s.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0x88FFB020, 0xFF3A3F4A}));
        s.setTrackTintMode(android.graphics.PorterDuff.Mode.SRC);
        return s;
    }

    /** 스위치 한 줄: 제목 (괄호 안 = 작은 설명) + 파란 스위치 */
    private Switch sw(LinearLayout parent, String s, String key, boolean def) {
        s = noEmoji(s);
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
        c.setChecked(prefs.getBoolean(key, def));
        c.setOnCheckedChangeListener((v, on) -> prefs.edit().putBoolean(key, on).apply());
        row.addView(c);
        row.setOnClickListener(v -> c.toggle());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return c;
    }

    /** 접었다 펴는 설정 줄 */
    private LinearLayout fold(LinearLayout parent, String ic, int[] tone, String title, String sub, boolean open) {
        LinearLayout c = card(parent);
        c.setPadding(0, 0, 0, 0);
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setMinimumHeight(dp(60));
        h.setPadding(dp(14), dp(10), dp(14), dp(10));
        h.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), null, round(0xFFFFFFFF, 20)));
        h.addView(iconBox(ic, tone, 36, 19, 11), new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(12), 0, dp(8), 0);
        tx.addView(text(title, 15, TXT, true));
        if (sub != null) tx.addView(text(sub, 12, SUB, false));
        h.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        android.widget.ImageView chev = icon("chev_r", SUB, 18);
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
        });
        return in;
    }

    interface OnPick { void pick(int i); }

    private void chips(LinearLayout parent, String[] items, int perRow, int sel, OnPick cb) {
        List<TextView> vs = new ArrayList<>();
        LinearLayout r = null;
        for (int i = 0; i < items.length; i++) {
            if (i % perRow == 0) {
                r = new LinearLayout(this);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                rp.setMargins(-dp(3), 0, -dp(3), 0);
                parent.addView(r, rp);
            }
            TextView t = text(noEmoji(items[i]), 13, TXT, true);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(40));
            t.setPadding(dp(4), dp(8), dp(4), dp(8));
            final int idx = i;
            t.setOnClickListener(v -> { for (int k = 0; k < vs.size(); k++) paint(vs.get(k), k == idx); cb.pick(idx); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            r.addView(t, lp);
            vs.add(t);
        }
        if (items.length % perRow != 0) for (int k = items.length % perRow; k < perRow; k++) r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        for (int k = 0; k < vs.size(); k++) paint(vs.get(k), k == sel);
    }

    private void paint(TextView t, boolean on) {
        GradientDrawable g = round(on ? 0x2EF2B531 : CARD, 18);
        g.setStroke(dp(1), on ? ACC : LINE);
        t.setBackground(g);
        t.setTextColor(on ? ACC : TXT);
    }

    /** 위쪽 탭 (회색 칸 안에서 선택한 칸만 흰색) */
    class Seg {
        final List<TextView> views = new ArrayList<>();
        final OnPick cb;
        Seg(LinearLayout parent, String[] items, OnPick cb) {
            this.cb = cb;
            LinearLayout box = new LinearLayout(AiCamActivity.this);
            box.setPadding(dp(4), dp(4), dp(4), dp(4));
            box.setBackground(round(CARD, 14));
            for (int i = 0; i < items.length; i++) {
                TextView t = text(items[i], 14, SUB, false);
                t.setGravity(Gravity.CENTER);
                final int idx = i;
                t.setOnClickListener(v -> select(idx));
                box.addView(t, new LinearLayout.LayoutParams(0, dp(40), 1f));
                views.add(t);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(10); lp.bottomMargin = dp(6);
            parent.addView(box, lp);
        }
        void select(int i) {
            for (int k = 0; k < views.size(); k++) {
                boolean on = k == i;
                views.get(k).setBackground(on ? round(0x2EF2B531, 12) : null);
                views.get(k).setTextColor(on ? ACC : SUB);
                views.get(k).setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
            cb.pick(i);
        }
    }

    private String verName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }

    private void showAgreementOnce() {
        if (prefs.getBoolean("agreed2", false)) return;
        new android.app.AlertDialog.Builder(this)
                .setTitle("쟁부리 AI 캠 — 처음 안내")
                .setMessage("• 개인이 만든 비공식 앱이에요 (쟁부리).\n\n"
                        + "• 카메라 화면과 목소리는 AI 대답을 위해 본인의 구글 제미나이 키로만 보내져요. 다른 서버로는 보내지 않아요.\n\n"
                        + "• 구글 제미나이 약관상 만 18세 이상만 쓸 수 있어요. 아이가 쓸 때는 보호자가 함께 써 주세요.\n\n"
                        + "• AI 대답은 틀릴 수 있어요. 중요한 내용은 꼭 따로 확인하세요.\n\n"
                        + "• AI 사용료는 본인의 제미나이 키로 구글에 내요. 사용에 대한 책임은 본인에게 있어요.")
                .setCancelable(false)
                .setPositiveButton("확인하고 시작", (d, w) -> prefs.edit().putBoolean("agreed2", true).apply())
                .show();
    }
}
