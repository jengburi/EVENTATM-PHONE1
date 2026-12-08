package com.jengburi.aicam;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * 라이브 과외: 웹캠 화면(1초에 한 장) + 마이크 소리를 Gemini Live 로 계속 보내고,
 * 선생님이 목소리로 바로 대답한다. 말을 끊고 끼어들 수도 있다.
 */
public class LiveSession {
    static final String WS = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

    public interface Ui {
        void onText(String who, String text);
        void onState(String s);
        /** 말하는 중간중간 지금까지의 글 (화면에 바로 보여 주기용) */
        default void onPartial(String who, String soFar) { }
        /** 마이크 상태 (listening=지금 내 말을 듣는 중, level=소리 크기 0~1) */
        default void onMic(boolean listening, float level) { }
        /** 말했는데 AI 가 대답을 못 했을 때 (다시 말해 달라고 안내) */
        default void onMissed() { }
    }

    private final Context ctx;
    private boolean btOn;
    private final SharedPreferences prefs;
    private final CameraSource cam;
    private final LogSink log;
    private final Ui ui;
    public volatile boolean running;
    private volatile WebSocket ws;
    private volatile boolean ready, closed;
    private volatile int connGen = 0;
    private AudioTrack player;
    private boolean audioOut;
    private final StringBuilder teacher = new StringBuilder(), student = new StringBuilder();

    public LiveSession(Context ctx, SharedPreferences prefs, CameraSource cam, LogSink log, Ui ui) {
        this.ctx = ctx; this.prefs = prefs; this.cam = cam; this.log = log; this.ui = ui;
    }

    public boolean isAudio() { return audioOut; }

    String key() { return prefs.getString("key", "").trim(); }

    static int appVer(Context c) {
        try { return (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); } catch (Exception e) { return 0; }
    }

    /** 설정 화면용: 지금 쓰는 라이브 모델 (아직 안 골랐으면 "자동") */
    public static String currentModel(Context c, SharedPreferences p) {
        String fixed = p.getString("liveModelPick", "");
        if (!fixed.isEmpty()) return fixed + " (직접 고름)";
        String m = p.getString("liveModel", "");
        return m.isEmpty() || p.getInt("liveModelVer", -1) != appVer(c) ? "자동 (다음 라이브 때 골라요)" : m;
    }
    /** 설정 화면용: 다음 라이브 때 모델을 새로 고르기 */
    public static void resetModel(SharedPreferences p) { p.edit().remove("liveModel").remove("liveModelVer").apply(); }

    /** 설정 화면용: 이 키로 쓸 수 있는 라이브 모델 목록 (네트워크 — 백그라운드에서 부르기) */
    public static java.util.List<String> listModels(String key) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection();
        c.setRequestProperty("x-goog-api-key", key.trim());
        java.io.InputStream in = c.getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192]; int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        JSONArray arr = new JSONObject(bo.toString("UTF-8")).getJSONArray("models");
        java.util.List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.getJSONObject(i);
            String name = m.optString("name").replace("models/", "");
            if (String.valueOf(m.optJSONArray("supportedGenerationMethods")).contains("bidiGenerateContent") && name.contains("gemini")) out.add(name);
        }
        java.util.Collections.sort(out, (a, z) -> score(z) - score(a));
        return out;
    }
    /** 모델 설명 (설정 화면 목록용) */
    public static String modelHint(String name) {
        return name.contains("audio") ? "자연스러운 목소리 · 비쌈" : "글자로 대답 → 휴대폰이 읽어 줌 · 저렴";
    }

    /** 모델 점수: 목소리 대답(native-audio) > 정식(GA) > 최신. preview/exp 는 뒤로. */
    static int score(String name) {
        int s = 0;
        if (name.contains("audio")) s += 100;
        if (!name.contains("preview") && !name.contains("exp")) s += 50;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("gemini-(\\d+)\\.(\\d+)").matcher(name);
        if (m.find()) s += Integer.parseInt(m.group(1)) * 10 + Integer.parseInt(m.group(2)); // 2.5 → 25
        return s;
    }

    /** Live 를 지원하는 모델 (목소리로 대답하는 정식 모델 우선). 앱 버전이 바뀌면 다시 고름. */
    String findModel() {
        String fixed = prefs.getString("liveModelPick", "");
        if (!fixed.isEmpty()) { log.log("라이브 모델 (직접 고름): " + fixed); return fixed; }
        String saved = prefs.getString("liveModel", "");
        if (!saved.isEmpty() && prefs.getInt("liveModelVer", -1) == appVer(ctx)) return saved;
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                    "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection();
            c.setRequestProperty("x-goog-api-key", key());
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            JSONArray arr = new JSONObject(bo.toString("UTF-8")).getJSONArray("models");
            String pick = null; int best = -1;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                String name = m.optString("name").replace("models/", "");
                if (!String.valueOf(m.optJSONArray("supportedGenerationMethods")).contains("bidiGenerateContent")) continue;
                if (!name.contains("gemini")) continue;
                int sc = score(name);
                if (sc > best || (sc == best && name.compareTo(pick) > 0)) { best = sc; pick = name; }
            }
            log.log("라이브 모델: " + pick);
            return pick;
        } catch (Exception e) {
            log.log("라이브 모델 찾기 실패: " + e.getMessage());
            return null;
        }
    }

    String system(String level, boolean giveAnswer) {
        return "너는 다정하고 실력 있는 1:1 과외 선생님 '쟁부리 선생님'이야. 학생 수준: " + level + ". 한국어로 말해.\n"
                + "학생 책상을 위에서 비추는 웹캠 화면이 1초마다 들어와 (문제지, 교과서, 손으로 쓴 풀이). 학생이 말하면 그 화면을 보고 대답해.\n"
                + (giveAnswer ? "물어보면 정답과 풀이를 알려 줘.\n"
                              : "정답을 바로 말하지 말고, 스스로 풀 수 있게 생각할 거리나 다음 한 걸음을 알려 줘. 학생이 '정답 알려줘'라고 분명히 말하면 알려 줘도 돼.\n")
                + "객관식 보기에 학생이 체크했다고 하면: 맞으면 칭찬, 틀리면 '아니야'라고 하고 그 보기가 왜 틀렸는지 설명한 뒤 한 번 더 생각해 보게 해. 두 번째도 틀리면 그때 정답 번호와 이유를 알려 줘.\n"
                + "대답은 1~3문장으로 짧게, 말하듯이. 풀이에서 실수가 보이면 어디인지 짚어 줘. 화면이 흐리거나 안 보이면 문제지를 웹캠 가까이 대 달라고 해.";
    }

    /** 끝날 때까지(또는 running=false) 라이브 과외. */
    @SuppressLint("MissingPermission")
    public void run(String sys) {
        running = true;
        String model = findModel();
        if (model == null) { ui.onState("라이브 모델을 찾지 못했어요 (키를 확인해 주세요)"); running = false; return; }
        audioOut = model.contains("audio");
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        // 블루투스 스피커에서는 에코 제거가 잘 안 돼서, AI가 말하는 동안엔 마이크를 잠시 막는 방식(무전기처럼)으로 겹침을 막아요
        AudioRecord rec = null;
        int reconnects = 0;
        try {
            if (audioOut) startPlayer();
            int rate = 16000, frame = rate / 10;
            int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            // 기본: 라이브는 휴대폰 마이크 하나만 (설정에서 끄면 마이크 고르기 설정을 따름)
            phoneOnly = prefs.getBoolean("livePhoneMic", true);
            btOn = !phoneOnly && MicPick.startBt(ctx);
            // 휴대폰 마이크·블루투스: 통화용 경로(에코 제거). USB 마이크: VOICE_RECOGNITION
            boolean voip = phoneOnly || btOn;
            rec = new AudioRecord(voip ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate * 2));
            String micName;
            if (phoneOnly) {
                micName = "휴대폰 마이크";
                try {
                    for (android.media.AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS))
                        if (d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC) { rec.setPreferredDevice(d); break; }
                } catch (Exception ignored) { }
            } else micName = btOn ? "블루투스" : MicPick.apply(ctx, rec);
            log.log("🎤 라이브 마이크: " + micName + (barge() ? " · 말 끊기 허용" : " · AI가 말할 땐 마이크 잠시 멈춤"));
            try {
                if (voip && android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
                    aec = android.media.audiofx.AcousticEchoCanceler.create(rec.getAudioSessionId());
                    if (aec != null) aec.setEnabled(true);
                }
            } catch (Exception ignored) { }
            rec.startRecording();
            boolean recOk = rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING;
            log.log(recOk ? "🎤 라이브 마이크 녹음 시작됨" : "🎤 라이브 마이크를 시작하지 못했어요 (다른 앱이 마이크를 쓰는 중일 수 있어요)");
            if (!recOk) ui.onState("마이크를 시작하지 못했어요. 다른 앱(녹음·통화)을 끄고 다시 눌러 주세요");
            startFrames();
            short[] buf = new short[frame];
            gain = voip ? 1f : AudioQ.gain(ctx);
            autoGain = voip; env = 300; zeroSince = 0; zeroWarned = false; srcTry = voip ? 0 : SRC_ORDER.length - 1;
            localVad = prefs.getBoolean("liveLocalVad", true);
            int sens = Math.max(0, Math.min(2, prefs.getInt("liveSens", 1)));
            voiceMin = SENS_MIN[sens];
            manualFailed = false; manual = localVad && prefs.getBoolean("liveManual", false); pendingEnds = 0;
            endMs = 500;
            log.log(manual ? "🎤 말 끝 판단: 휴대폰이 직접 (실험)" : localVad ? "🎤 말 끝 판단: 서버 + 휴대폰이 '말 끝' 알려 주기 (막대 1~2칸으로 0.5초)" : "🎤 말 끝 판단: 서버");
            saver = prefs.getBoolean("liveSaver", true); frameWanted = true;
            int vi = java.util.Arrays.asList(VOICE_IDS).indexOf(prefs.getString("liveVoice", ""));
            log.log("라이브 시작 (앱 " + appVerName(ctx) + " · 목소리 " + (vi < 0 ? "기본" : VOICE_NAMES[vi]) + (saver ? " · 요금 아끼기" : "") + ")");
            log.log("🎤 주변 소음 설정: " + SENS_NAMES[sens] + " (소리 " + (int) voiceMin + " 넘으면 말로 인식)");
            talking = false; noise = 0; voicedRun = 0; pre.clear(); // 휴대폰·블루투스 마이크는 키우지 않음 (키우면 AI 목소리까지 크게 들어감)
            while (running) {
                if (!connect(model, sys)) {
                    if (reconnects == 0) { resetModel(prefs); ui.onState("라이브 연결 실패 — 잠시 뒤 다시 눌러 주세요"); break; }
                    if (++reconnects > 5) { ui.onState("라이브 연결이 계속 끊겨요. 잠시 뒤 다시 시작해 주세요"); break; }
                    Thread.sleep(1500);
                    continue;
                }
                prefs.edit().putString("liveModel", model).putInt("liveModelVer", appVer(ctx)).apply();
                ui.onState(reconnects == 0 ? "🔴 라이브 중 — 편하게 말 걸어 보세요" : "🔴 다시 연결됐어요");
                if (reconnects == 0) { // 연결되자마자 짧게 인사 → 소리가 나오는지 바로 알 수 있게
                    try {
                        sendJson(new JSONObject().put("clientContent", new JSONObject()
                                .put("turns", new JSONArray().put(new JSONObject().put("role", "user")
                                        .put("parts", new JSONArray().put(new JSONObject().put("text", greet)))))
                                .put("turnComplete", true)).toString());
                    } catch (Exception ignored) { }
                }
                // 오디오 루프는 읽고 보내기만 (사진은 따로 도는 스레드가 보냄)
                talking = false; voicedRun = 0; pre.clear(); activity = false; pendingEnds = 0;
                
                while (running && !closed) {
                    int n = rec.read(buf, 0, frame);
                    if (n <= 0) {
                        if (++readErr == 20) { log.log("🎤 마이크 소리가 안 들어와요 (" + n + ")"); ui.onState("마이크 소리가 안 들어와요. 라이브를 껐다 다시 켜 주세요"); }
                        if (n < 0) Thread.sleep(50);
                        continue;
                    }
                    readErr = 0;
                    double level = rms(buf, n);
                    // 소리가 완전히 0 이면 휴대폰이 이 녹음 방식을 막고 있는 것 (다른 앱이 마이크를 잡았거나 통화 모드 차단)
                    // → 3초 동안 계속 0 이면 다른 녹음 방식으로 자동으로 바꿈
                    if (!aiSpeaking()) {
                        if (level < 2) { if (zeroSince == 0) zeroSince = System.currentTimeMillis(); }
                        else zeroSince = 0;
                    }
                    if (zeroSince > 0 && System.currentTimeMillis() - zeroSince > 3000 && srcTry < SRC_ORDER.length - 1) {
                        zeroSince = 0;
                        srcTry++;
                        int src = SRC_ORDER[srcTry];
                        log.log("🎤 마이크 소리가 0이에요 → 다른 녹음 방식으로 바꿔요 (" + SRC_NAME[srcTry] + ")");
                        try {
                            if (aec != null) { try { aec.release(); } catch (Exception ignored) { } aec = null; }
                            try { rec.stop(); } catch (Exception ignored) { }
                            rec.release();
                            rec = new AudioRecord(src, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate * 2));
                            rec.startRecording();
                            log.log(rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING ? "🎤 새 방식으로 녹음 시작됨" : "🎤 새 방식도 시작 안 됨");
                        } catch (Exception e) { log.log("🎤 녹음 방식 바꾸기 실패: " + e.getMessage()); }
                        continue;
                    }
                    if (zeroSince > 0 && System.currentTimeMillis() - zeroSince > 3000 && !zeroWarned) {
                        zeroWarned = true;
                        log.log("🎤 어떤 방식으로도 마이크 소리가 0이에요 — 다른 앱(Claude 음성·녹음·통화·빅스비 등)이 마이크를 쓰고 있는지 확인해 주세요");
                        ui.onState("마이크 소리가 안 들어와요. 마이크를 쓰는 다른 앱을 끄고 라이브를 다시 켜 주세요");
                    }
                    // 웹캠 마이크는 멀어서 소리가 작음 → 통역과 같은 배율(설정 micGain, 기본 3배)로 키워서 보냄
                    // 휴대폰 통화 모드 마이크는 소리를 아주 작게 줌 (말해도 100 정도) → 자동으로 키움
                    float g = gain;
                    if (autoGain) {
                        double raw = level;
                        if (!aiSpeaking()) env = raw > env ? env * 0.7 + raw * 0.3 : Math.max(40, env * 0.997); // 바깥 바람·소음이 지나가면 다시 빨리 키움
                        g = (float) Math.max(1.0, Math.min(30.0, 3000.0 / Math.max(env, 40)));
                        curGain = g;
                    }
                    for (int i = 0; i < n; i++) { int v = Math.round(buf[i] * g); buf[i] = (short) Math.max(-32768, Math.min(32767, v)); }
                    level = level * g;
                    byte[] pcm = Mic.bytes(buf, n);
                    // AI 가 말하는 중엔 작은 소리(스피커 울림)만 막고, 사람이 크게 말하면 그대로 보내 끼어들 수 있게
                    if (aiSpeaking()) {
                        // 기본은 AI가 말하는 동안 마이크를 막아서, AI 목소리를 내 말로 잘못 알아듣지 않게
                        loud = barge() && level >= BARGE_RMS ? loud + 1 : 0;
                        if (loud < 4) java.util.Arrays.fill(pcm, (byte) 0);
                    } else loud = 0;
                    boolean muted = aiSpeaking() && loud < 4;
                    long now = System.currentTimeMillis();
                    if (!muted) noise = noise <= 0 ? level : (level < noise ? noise * 0.9 + level * 0.1 : noise * 0.998 + level * 0.002);
                    double th = Math.max(noise * 2.0, voiceMin);
                    boolean voiced = !muted && level > th;
                    if (++micTick % 2 == 0) { // 0.2초마다 마이크 표시: 막대 3칸 = '말로 치는 기준' (어디서든 같은 뜻)
                        boolean listen = !aiSpeaking() || barge();
                        ui.onMic(listen, (float) Math.min(1.0, level / th * 3.0 / 8.0));
                    }
                    if (!muted) peak = Math.max(peak, level);
                    if (now - diagAt >= 10000) { // 10초마다 소리 크기 기록 (감도 맞추기용)
                        WebSocket wq = ws;
                        long qk = wq != null ? wq.queueSize() / 1024 : 0;
                        if (diagAt > 0) log.log("🎤 10초 소리: 최대 " + (int) peak + " · 바닥 " + (int) noise + (autoGain ? " · 자동 " + Math.round(curGain) + "배" : "") + (aiSpeaking() ? " · AI 말하는 중" : "") + " · 서버 응답 " + msgCount + "개 · 못 보낸 것 " + qk + "KB");
                        if (qk > 200) log.log("⚠️ 인터넷 올리기가 느려서 소리가 " + (qk / 43) + "초쯤 밀려 있어요 (와이파이가 약하면 데이터로 바꿔 보세요)");
                        msgCount = 0;
                        diagAt = now; peak = 0;
                    }
                    // 말 끝나고 4초가 지나도 대답이 없으면 "못 들었어요, 한 번 더 말해 주세요" 알려 줌
                    // 서버가 내 말을 적기 시작했으면(알아들었으면) 대답이 늦는 것뿐 → 12초까지 기다림
                    boolean heard = heardAt >= endTalkStart;
                    if (endAt > 0 && !talking && !aiSpeaking() && now - endAt > (heard ? 12000 : MISS_MS)) {
                        log.log("🎤 대답이 없어요 → '한 번 더 말해 주세요' 안내");
                        endAt = 0;
                        ui.onMissed();
                    }
                    if (!manual && !localVad) { sendAudio(pcm); continue; } // 서버가 다 판단: 소리 그대로
                    // 기본(gate): 내 말일 때만 진짜 소리, 아닐 땐 '조용함'을 보냄
                    // → 바깥 소음·바람을 서버가 말로 착각해서 대답을 끊거나(끼어들기) 늦게 하는 일이 없음
                    boolean gate = !manual;
                    // ── 휴대폰이 판단: 막대 3칸 이상 = 말하는 중, 1~2칸으로 떨어지면 = 말 끝 → 바로 대답 ──
                    if (!talking) {
                        pre.addLast(pcm); while (pre.size() > 5) pre.removeFirst(); // 말 첫머리 0.5초 보관
                        if (voiced && ++voicedRun >= 2) {
                            talking = true; activity = false; lastVoice = now; talkStart = now; voicedTotal = 2;
                            log.log("🎤 말 시작 (소리 " + (int) level + " / 기준 " + (int) th + ")");
                            frameWanted = true;
                            if (gate) { for (byte[] b0 : pre) sendAudio(b0); pre.clear(); }
                        } else {
                            if (!voiced) voicedRun = 0;
                            WebSocket wg = ws;
                            if (gate && (!saver || now - lastVoice < 2500) && (wg == null || wg.queueSize() < 64000)) sendAudio(muted ? pcm : quiet(buf, n, level)); // AI 말하는 중엔 완전 0 (작게라도 AI 목소리를 보내면 내 말로 적힘) // 완전 0 은 '소리 끊김'으로 여겨서 서버가 계속 기다림 → 아주 작은 진짜 소리로
                        }
                    } else {
                        if (voiced) { lastVoice = now; voicedTotal++; }
                        if (manual) {
                            if (!activity) {
                                pre.addLast(pcm);
                                // 0.4초 이상 말소리가 이어지면 그때 '말 시작'을 서버에 알림 (기침·물건 소리는 안 보냄)
                                if (voicedTotal >= 4) {
                                    activity = true;
                                    sendJson("{\"realtimeInput\":{\"activityStart\":{}}}");
                                    for (byte[] b0 : pre) sendAudio(b0);
                                    pre.clear();
                                }
                            } else sendAudio(pcm);
                        } else sendAudio(pcm);
                        boolean tooLong = now - talkStart > 25000; // 소음이 계속돼도 25초면 끊고 대답하게
                        if (now - lastVoice >= endMs || tooLong) {
                            talking = false; voicedRun = 0;
                            if (manual) {
                                if (activity) {
                                    sendJson("{\"realtimeInput\":{\"activityEnd\":{}}}");
                                    log.log("🎤 말 끝 → 바로 대답 요청" + (tooLong ? " (너무 길어서)" : ""));
                                    endAt = now;
                                    if (++pendingEnds >= 3) { // 세 번 말해도 대답이 없으면 서버 판단 방식으로 바꿈
                                        manual = false; manualFailed = true;
                                        log.log("🎤 대답이 안 와서 '서버가 판단' 방식으로 바꿔서 다시 연결해요");
                                        closed = true;
                                    }
                                }
                                activity = false; pre.clear();
                            } else {
                                pre.clear();
                                if (voicedTotal >= 5) { log.log("🎤 말 끝 → 조용함 보냄 (서버가 바로 대답)"); endAt = now; endTalkStart = talkStart; nudged = false; }
                            }
                            voicedTotal = 0;
                        }
                    }
                }
                try { ws.close(1000, "bye"); } catch (Exception ignored) { }
                if (!running) break;
                if (manual) { manual = false; manualFailed = true; log.log("🎤 휴대폰 판단 방식에서 연결이 끊겨서 '서버가 판단' 방식으로 바꿔요"); }
                reconnects++;
                log.log("라이브 연결이 끊겨서 다시 연결할게요 (" + reconnects + ")");
                if (reconnects > 5) { ui.onState("라이브 연결이 계속 끊겨요. 잠시 뒤 다시 시작해 주세요"); break; }
            }
        } catch (Exception e) {
            log.log("라이브 오류: " + e.getMessage());
            ui.onState("라이브 오류: " + e.getMessage());
        } finally {
            running = false;
            if (frames != null) frames.interrupt();
            if (aec != null) { try { aec.release(); } catch (Exception ignored) { } aec = null; }
            if (rec != null) { try { rec.stop(); } catch (Exception ignored) { } rec.release(); }
            if (btOn) MicPick.stopBt(ctx);
            try { if (ws != null) ws.close(1000, "bye"); } catch (Exception ignored) { }
            if (player != null) { try { player.stop(); player.release(); } catch (Exception ignored) { } player = null; }

        }
    }

    private boolean connect(String model, String sys) throws InterruptedException {
        ready = false; closed = false; gotFirst = false;
        final int myGen = ++connGen; // 예전 연결이 늦게 닫히면서 새 연결까지 끊는 문제 방지
        CountDownLatch setup = new CountDownLatch(1);
        final String[] err = {null};
        OkHttpClient client = new OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build();
        Request req = new Request.Builder().url(WS).header("x-goog-api-key", key()).build();
        ws = client.newWebSocket(req, new WebSocketListener() {
            @Override public void onOpen(WebSocket w, Response r) {
                try {
                    JSONObject s = new JSONObject()
                            .put("model", "models/" + model)
                            .put("generationConfig", gen())
                            .put("realtimeInputConfig", manual
                                    ? new JSONObject().put("automaticActivityDetection", new JSONObject().put("disabled", true))
                                    : new JSONObject().put("automaticActivityDetection", new JSONObject()
                                            .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                                            .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH") // 말이 멈추면 서버도 빨리 '끝'으로 판단
                                            .put("prefixPaddingMs", 200)
                                            .put("silenceDurationMs", 300)))
                            .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", sys + "\n항상 한국어로, 짧게 소리 내어 대답해."))))
                            .put("inputAudioTranscription", new JSONObject())
                            .put("contextWindowCompression", new JSONObject().put("slidingWindow", new JSONObject()));
                    if (audioOut) s.put("outputAudioTranscription", new JSONObject());
                    w.send(new JSONObject().put("setup", s).toString());
                } catch (Exception e) { err[0] = e.getMessage(); setup.countDown(); }
            }
            @Override public void onMessage(WebSocket w, String text) { if (myGen == connGen) handle(text, setup); }
            @Override public void onMessage(WebSocket w, ByteString bytes) { if (myGen == connGen) handle(bytes.utf8(), setup); }
            @Override public void onFailure(WebSocket w, Throwable t, Response r) {
                if (myGen != connGen) return;
                err[0] = t.getMessage() + (r != null ? " (" + r.code() + ")" : "");
                if (ready && running) log.log("라이브 연결 끊김: " + err[0]);
                closed = true; setup.countDown();
            }
            @Override public void onClosed(WebSocket w, int code, String reason) {
                if (myGen != connGen) return;
                if (!ready) err[0] = "연결 닫힘 " + code + " " + reason;
                else if (running) log.log("라이브 연결 닫힘: " + code + " " + reason);
                closed = true; setup.countDown();
            }
        });
        setup.await(15, TimeUnit.SECONDS);
        if (!ready) {
            log.log("라이브 연결 실패: " + err[0]);
            try { ws.cancel(); } catch (Exception ignored) { }
            if (manual) { manual = false; manualFailed = true; endMs = END_SILENCE_MS; log.log("🎤 휴대폰 판단 방식이 연결이 안 돼서 '서버가 판단' 방식으로 다시 연결해요"); return connect(model, sys); }
            if (!noVoice && !prefs.getString("liveVoice", "").isEmpty()) { noVoice = true; log.log("고른 목소리를 이 모델이 안 받아서 기본 목소리로 다시 연결해요"); return connect(model, sys); }
            if (!noThinkCfg) { noThinkCfg = true; log.log("생각 끄기 설정 없이 다시 연결해요"); return connect(model, sys); }
            return false;
        }
        log.log("라이브 연결됨 (" + model + ")");
        return true;
    }

    private void handle(String text, CountDownLatch setup) {
        try {
            JSONObject j = new JSONObject(text);
            msgCount++;
            if (j.has("setupComplete")) { ready = true; setup.countDown(); return; }
            if (j.has("error")) { log.log("라이브 오류: " + j.optJSONObject("error")); ui.onState("라이브 오류: " + j.optJSONObject("error").optString("message")); return; }
            if (j.has("goAway")) { log.log("라이브 서버가 곧 연결을 끊는대요 → 자동으로 다시 연결해요"); return; }
            JSONObject sc = j.optJSONObject("serverContent");
            if (sc == null) return;
            if (sc.optBoolean("interrupted")) log.log("라이브: AI 말이 끊김 (끼어들기 감지)");
            if (sc.optBoolean("interrupted") && player != null) { // 학생이 말을 끊으면 선생님 목소리 멈춤
                playQ.clear();
                playEndAt = 0; // 시간 기준이라 flush 후에도 '말하는 중'에 갇히지 않음
                try { player.pause(); player.flush(); player.play(); } catch (Exception ignored) { }
                playEndAt = 0;
            }
            JSONObject in = sc.optJSONObject("inputTranscription");
            // 내 말은 조각조각 보여 주면 타자 치듯 느려 보임 → 다 모아서 한 번에 보여 줌
            if (in != null) { String it = in.optString("text"); student.append(it); if (!it.trim().isEmpty()) heardAt = System.currentTimeMillis(); }
            JSONObject turn = sc.optJSONObject("modelTurn");
            if (turn != null) pendingEnds = 0;
            if (turn != null && !gotFirst) { gotFirst = true; log.log("🤖 AI 첫 대답 받음 (연결 정상)"); }
            if (turn != null && endAt > 0) { log.log("🤖 대답 시작 (말 끝나고 " + String.format(java.util.Locale.US, "%.1f", (System.currentTimeMillis() - endAt) / 1000.0) + "초)"); endAt = 0; }
            if (turn != null) {
                flushStudent();
                JSONArray parts = turn.optJSONArray("parts");
                if (parts != null) for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.getJSONObject(i);
                    String t = p.optString("text", "");
                    if (!t.isEmpty() && !audioOut && !p.optBoolean("thought", false)) teacher.append(t); // 생각 메모는 빼기
                    JSONObject inline = p.optJSONObject("inlineData");
                    if (inline != null && player != null) {
                        byte[] pcm = Base64.decode(inline.optString("data"), Base64.DEFAULT);
                        // 바로 재생하지 않고 대기열에 넣기 → 받는 쪽이 막히지 않아 글자가 바로바로 옴
                        playQ.offer(pcm);
                    }
                }
            }
            JSONObject out = sc.optJSONObject("outputTranscription");
            if (out != null) teacher.append(out.optString("text"));
            if ((out != null || turn != null) && teacher.length() > 0) ui.onPartial("teacher", teacher.toString().trim());
            if (sc.optBoolean("turnComplete") || sc.optBoolean("generationComplete")) {
                flushStudent();
                String t = teacher.toString().trim();
                teacher.setLength(0);
                if (!t.isEmpty()) ui.onText("teacher", t);
            }
        } catch (Exception ignored) { }
    }

    private void flushStudent() {
        String s = student.toString().trim();
        student.setLength(0);
        if (!s.isEmpty()) { ui.onText("student", s); log.log("🧑 서버가 알아들은 말: " + (s.length() > 30 ? s.substring(0, 30) + "…" : s)); }
    }

    private volatile long written = 0, quietUntil = 0, playEndAt = 0;
    static final int TAIL_MS = 120;
    private boolean phoneOnly;
    boolean barge() { return prefs.getBoolean("liveBarge", false); }
    /** 이 크기 이상이면 AI 가 말하는 중에도 사람 목소리로 보고 그대로 보냄 */
    static final double BARGE_RMS = 6000;
    private int loud, readErr, micTick, voicedRun;
    private boolean localVad, talking, manual, manualFailed, activity;
    private volatile boolean saver = true, frameWanted = false;
    static final int MISS_MS = 8000; // 서버가 내 말을 적은 글은 대답과 같이 늦게 오는 경우가 많아서 넉넉히
    private volatile long heardAt = 0, endTalkStart = 0;
    /** 연결되자마자 AI에게 보내는 첫 지시 (예약 통화 등에서 바꿈) */
    public volatile String greet = "(라이브 시작) 한 문장으로 짧게 인사해.";
    private volatile int msgCount = 0; private volatile boolean gotFirst;
    private volatile long endAt = 0; private volatile boolean nudged;
    private long talkStart = 0; private volatile int pendingEnds = 0; private int endMs = 700;
    private double noise;
    private long lastVoice;
    private final java.util.ArrayDeque<byte[]> pre = new java.util.ArrayDeque<>();
    private double peak = 0; private long diagAt = 0; private int voicedTotal = 0;
    static final double VOICE_MIN = 1500; // 화면 막대 3칸 이상 = 사람 말 (1~2칸은 주변 소음)
    // 설정 '주변 소음': 조용한 곳 / 보통 / 시끄러운 곳 → 말로 치는 소리 크기 기준
    public static final String[] SENS_NAMES = {"조용한 곳", "보통", "시끄러운 곳"};
    static final double[] SENS_MIN = {800, VOICE_MIN, 2600};
    private double voiceMin = VOICE_MIN;
    static final int END_SILENCE_MS = 700;

    private void sendAudio(byte[] pcm) {
        try {
            sendJson(new JSONObject().put("realtimeInput", new JSONObject().put("audio", new JSONObject()
                    .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP)).put("mimeType", "audio/pcm;rate=16000"))).toString());
        } catch (Exception ignored) { }
    }
    private static volatile boolean noThinkCfg, noVoice;
    /** 라이브 목소리: 보여줄 이름 / Gemini 목소리 이름 ("" = 기본) */
    public static final String[] VOICE_NAMES = {"기본", "여성·또렷함", "여성·산뜻함", "여성·젊음", "여성·밝음", "남성·경쾌함", "남성·차분함", "남성·신남", "남성·단단함"};
    public static final String[] VOICE_IDS = {"", "Kore", "Aoede", "Leda", "Zephyr", "Puck", "Charon", "Fenrir", "Orus"};
    private float gain = 1f, curGain = 1f; private boolean autoGain; private double env = 300;
    private android.media.audiofx.AcousticEchoCanceler aec;
    private long zeroSince = 0; private int srcTry = 0; private boolean zeroWarned = false;
    static final int[] SRC_ORDER = {MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC};
    static final String[] SRC_NAME = {"통화용", "음성 인식용", "일반 마이크"};
    private Thread frames;
    private final Object sendLock = new Object();

    private void sendJson(String j) {
        WebSocket w = ws;
        if (w == null) return;
        synchronized (sendLock) { w.send(j); }
    }

    /** 주변 소리를 아주 작게(소리 40 정도) 줄인 것 — 서버가 '조용하다'고 바로 알아채게 */
    static byte[] quiet(short[] b, int n, double level) {
        double f = level > 40 ? 40.0 / level : 1.0;
        short[] q = new short[n];
        for (int i = 0; i < n; i++) q[i] = (short) Math.round(b[i] * f);
        return Mic.bytes(q, n);
    }

    static String appVerName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    static double rms(short[] b, int n) {
        double s = 0;
        for (int i = 0; i < n; i++) s += (double) b[i] * b[i];
        return n == 0 ? 0 : Math.sqrt(s / n);
    }

    private JSONObject gen() throws org.json.JSONException {
        JSONObject g = new JSONObject().put("responseModalities", new JSONArray().put(audioOut ? "AUDIO" : "TEXT"));
        // 생각 단계를 끄면 대답이 바로 나와요 (안 받아 주는 모델이면 빼고 다시 연결)
        if (!noThinkCfg) g.put("thinkingConfig", new JSONObject().put("thinkingBudget", 0));
        // AI 목소리 고르기 (설정 '라이브 목소리')
        String v = prefs.getString("liveVoice", "");
        if (audioOut && !v.isEmpty() && !noVoice) g.put("speechConfig", new JSONObject().put("voiceConfig",
                new JSONObject().put("prebuiltVoiceConfig", new JSONObject().put("voiceName", v))));
        return g;
    }

    /** 사진 보내기 스레드: 작게(긴 변 704px, 품질 50) 만들어 1초마다, 화면 변화가 적으면 2초마다 */
    private void startFrames() {
        frames = new Thread(() -> {
            long last = 0; int lastSig = 0;
            while (running) {
                try {
                    WebSocket w0 = ws;
                    long q0 = w0 != null ? w0.queueSize() : 0;
                    // 인터넷 올리기가 밀려 있거나, 내가 말하는 중·대답 기다리는 중이면 사진은 건너뜀 (목소리가 먼저)
                    if (saver) {
                        // 요금 아끼기: 말을 시작할 때만 그 순간 화면 한 장
                        if (ready && !closed && frameWanted && q0 < 16000) {
                            frameWanted = false;
                            byte[] jpg = small(cam.snapshot(70));
                            if (jpg != null) sendJson(new JSONObject().put("realtimeInput", new JSONObject().put("video", new JSONObject()
                                    .put("data", Base64.encodeToString(jpg, Base64.NO_WRAP)).put("mimeType", "image/jpeg"))).toString());
                        }
                        Thread.sleep(200);
                        continue;
                    }
                    if (ready && !closed && q0 < 16000 && !talking && endAt == 0) {
                        byte[] jpg = small(cam.snapshot(70));
                        if (jpg != null) {
                            int sig = jpg.length / 512; // 대충 화면 변화 (크기가 비슷하면 그대로라고 봄)
                            long now = System.currentTimeMillis();
                            if ((sig != lastSig && now - last >= 2000) || now - last >= 5000) {
                                lastSig = sig; last = now;
                                sendJson(new JSONObject().put("realtimeInput", new JSONObject().put("video", new JSONObject()
                                        .put("data", Base64.encodeToString(jpg, Base64.NO_WRAP)).put("mimeType", "image/jpeg"))).toString());
                            }
                        }
                    }
                    Thread.sleep(1000);
                } catch (InterruptedException e) { return; }
                catch (Throwable ignored) { }
            }
        }, "live-frames");
        frames.setPriority(Thread.MIN_PRIORITY);
        frames.start();
    }

    /** 긴 변 704px 이하·품질 50 으로 한 번만 다시 압축 */
    static byte[] small(byte[] full) {
        if (full == null) return null;
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(full, 0, full.length, o);
            int big = Math.max(o.outWidth, o.outHeight);
            int ss = 1;
            while (big / (ss * 2) >= 704) ss *= 2; // 디코딩부터 작게 (빠름)
            o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = ss;
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(full, 0, full.length, o);
            if (b == null) return full;
            int lb = Math.max(b.getWidth(), b.getHeight());
            if (lb > 768) {
                float k = 704f / lb;
                android.graphics.Bitmap c = android.graphics.Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), true);
                b.recycle(); b = c;
            }
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 50, bo);
            b.recycle();
            return bo.toByteArray();
        } catch (Throwable t) { return full; }
    }

    /** AI 목소리가 아직 재생 중이면 true (끝난 뒤 0.6초까지) */
    /** 앱의 다른 목소리(TTS)가 말하는 중인지 (화면 쪽에서 알려 줌) */
    public volatile java.util.function.BooleanSupplier otherSpeaking;

    public boolean aiSpeaking() {
        java.util.function.BooleanSupplier o = otherSpeaking;
        if (o != null && o.getAsBoolean()) { quietUntil = System.currentTimeMillis() + TAIL_MS; return true; }
        if (player == null) return System.currentTimeMillis() < quietUntil;
        long now = System.currentTimeMillis();
        if (!playQ.isEmpty()) { quietUntil = now + TAIL_MS; return true; }
        // 재생 위치(getPlaybackHeadPosition)는 끊기·flush 뒤 0으로 돌아가는 폰이 있어서
        // '계속 말하는 중'으로 갇혀 마이크가 영영 막히는 문제가 있었음 → 보낸 소리 길이로 끝나는 시각을 계산
        if (now < playEndAt) { quietUntil = playEndAt + TAIL_MS; return true; }
        return now < quietUntil;
    }

    private void startPlayer() {
        int rate = 24000;
        player = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2, rate)).setTransferMode(AudioTrack.MODE_STREAM).build();
        player.play();
        written = 0; playEndAt = 0;
        playQ.clear();
        final AudioTrack p = player;
        Thread t = new Thread(() -> {
            while (running && player == p) {
                try {
                    byte[] pcm = playQ.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (pcm == null) continue;
                    long ms = pcm.length / 48L; // 24kHz·16bit → 1ms = 48바이트
                    long now = System.currentTimeMillis();
                    playEndAt = Math.max(now, playEndAt) + ms + 60;
                    p.write(pcm, 0, pcm.length); // 여기서만 기다림 (재생 속도에 맞춰)
                    written += pcm.length;
                    // write 가 오래 막혔다면 그만큼 끝나는 시각도 현실에 맞춤 (너무 길게 막히지 않게 상한)
                    long cap = System.currentTimeMillis() + 1500;
                    if (playEndAt > cap && playQ.isEmpty()) playEndAt = cap;
                } catch (InterruptedException e) { return; }
                catch (Exception ignored) { }
            }
        }, "live-play");
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    private final java.util.concurrent.LinkedBlockingQueue<byte[]> playQ = new java.util.concurrent.LinkedBlockingQueue<>();
}
