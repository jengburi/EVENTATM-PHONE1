package com.jengburi.glassesai;

import android.annotation.SuppressLint;
import android.content.Context;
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
 * 안경 라이브 대화: 마이크 소리를 Gemini Live 로 계속 보내고 AI 가 목소리로 바로 대답한다.
 * 화면: USB 카메라는 3초마다, XK 안경은 6초마다 한 장. S1Pro/M88 은 시작할 때 한 장만
 * (사진을 받으려면 휴대폰 와이파이를 안경으로 바꿔야 해서 대화 중에는 못 찍음).
 */
public class GlassesLive {
    static final String WS = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

    private final AppCore core;
    public volatile boolean running;
    private volatile WebSocket ws;
    private volatile boolean ready, closed;
    private AudioTrack player;
    private boolean audioOut;
    private final StringBuilder ai = new StringBuilder(), me = new StringBuilder();
    private final StringBuilder talk = new StringBuilder();
    private volatile byte[] firstPhoto;

    GlassesLive(AppCore core) { this.core = core; }

    // ── AI캠 라이브에서 옮겨 온 설정 ──
    public static final String[] VOICE_NAMES = {"기본", "여성·또렷함", "여성·산뜻함", "여성·젊음", "여성·밝음", "남성·경쾌함", "남성·차분함", "남성·신남", "남성·단단함"};
    public static final String[] VOICE_IDS = {"", "Kore", "Aoede", "Leda", "Zephyr", "Puck", "Charon", "Fenrir", "Orus"};
    public static final String[] SENS_NAMES = {"조용한 곳", "보통", "시끄러운 곳"};
    static final int[] SENS_MIN = {800, 1500, 2600};
    private volatile boolean noVoice;          // 목소리 설정 때문에 연결이 안 되면 기본 목소리로
    private volatile long playEndAt = 0;       // AI 목소리가 끝나는 시각 (재생 위치 대신 시간으로 계산)
    private volatile long endAt = 0, endTalkStart = 0, heardAt = 0; // 말 끝난 시각 · 서버가 알아들은 시각
    private volatile boolean frameWanted;      // 요금 아끼기: 말 시작할 때만 화면 한 장

    public void toggle() { if (running) stop(); else start(); }

    /** 안경 버튼(0x97)으로 시작: 안경이 이미 보내기 시작한 블루투스 음성을 바로 담아 두고 연결되면 한꺼번에 보냄 (아이뷰 방식) */
    private volatile BleMic pendingMic;
    public void startFromButton() {
        if (running) { stop(); return; }
        if (core.prefs.getBoolean("glassesMic", true)) pendingMic = BleMic.attachNow(core);
        start();
        if (!running && pendingMic != null) { pendingMic.stop(); pendingMic = null; }
    }

    public void stop() {
        running = false;
        core.log("라이브 대화 끝");
    }

    public void start() {
        if (running) return;
        if (core.key().isEmpty()) { core.say("먼저 키를 넣어 주세요"); return; }
        running = true;
        new Thread(this::run).start();
    }

    String findModel() {
        String saved = core.prefs.getString("liveModel", "");
        boolean cheap = core.prefs.getBoolean("liveCheap", false);
        if (!saved.isEmpty() && saved.contains("audio") != cheap) return saved; // 저렴한 모델 설정을 바꾸면 다시 고름
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                    "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection();
            c.setRequestProperty("x-goog-api-key", core.key());
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            JSONArray arr = new JSONObject(bo.toString("UTF-8")).getJSONArray("models");
            String audio = null, text = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                String name = m.optString("name").replace("models/", "");
                if (!String.valueOf(m.optJSONArray("supportedGenerationMethods")).contains("bidiGenerateContent")) continue;
                if (!name.contains("gemini")) continue;
                if (name.contains("audio")) { if (audio == null || name.compareTo(audio) > 0) audio = name; }
                else if (text == null || name.compareTo(text) > 0) text = name;
            }

            String pick = cheap ? (text != null ? text : audio) : (audio != null ? audio : text);
            core.log("라이브 모델: " + pick);
            return pick;
        } catch (Exception e) {
            core.log("라이브 모델 찾기 실패: " + e.getMessage());
            return null;
        }
    }

    String system(boolean frames) {
        return "너는 스마트 안경 속 다정한 AI 비서 '쟁부리'야. 한국어로, 친구처럼 짧게(1~3문장) 말해.\n"
                + (frames ? "안경 카메라로 본 앞쪽 화면이 몇 초마다 들어와. 무엇이 보이냐고 물으면 가장 최근 화면을 보고 대답해.\n"
                          : "대화를 시작할 때 안경으로 찍은 사진이 한 장 들어와. 그 뒤에는 화면이 새로 오지 않으니, 지금 보이는 걸 다시 물으면 '안경 버튼으로 찍고 설명을 써 주세요'라고 알려 줘.\n")
                + "생각 과정이나 계획은 말하지 말고 바로 대답만 해. 사용자가 '그만', '끝' 이라고 하면 '네, 마칠게요'라고만 해.";
    }

    /** 대화 중 화면을 어디서 받나: 0=없음, 1=USB 카메라, 2=XK 안경 */
    private int frameSource() {
        if (core.usbMode()) return 1;
        if (core.ble.btPhoto() && core.ble.isConnected()) return 2;
        if (core.ble.danhai() && !GlassesBle.blePhotoUnsupported && core.prefs.getBoolean("blePhoto", true)) return 3;
        return 0;
    }

    @SuppressLint("MissingPermission")
    private void run() {
        core.setBusy(true);
        core.wakeWord.pauseNow();
        AudioManager am = (AudioManager) core.ctx.getSystemService(Context.AUDIO_SERVICE);
        AudioRecord rec = null;
        BleMic bm = pendingMic;
        pendingMic = null;
        boolean sco = false;
        Thread frameThread = null;
        int reconnects = 0;
        talk.setLength(0);
        try {
            try { if (!core.ble.isConnected() && !core.usbMode()) core.ble.connect(); } catch (Exception e) { core.log("안경 연결 안 됨: " + e.getMessage()); }
            int src = frameSource();
            if (src == 3) { // 와이파이 전환 없이 블루투스로 작은 사진 (아이뷰 방식)
                core.answer("라이브 준비 중… 앞을 한 장 볼게요");
                firstPhoto = core.ble.blePhoto(6);
                if (firstPhoto == null) src = 0;
            }
            if (src == 0 && core.ble.isConnected()) {
                core.answer("라이브 준비 중… 먼저 앞을 한 장 찍을게요");
                try {
                    firstPhoto = core.capturePhotoPublic();
                    core.wifi.waitForInternet(25);
                } catch (Exception e) { core.log("시작 사진 실패 (목소리로만 대화해요): " + e.getMessage()); firstPhoto = null; }
            }
            if (!running) return;
            String model = findModel();
            if (model == null) { core.answer("라이브 모델을 찾지 못했어요 (키를 확인해 주세요)"); core.say("라이브 모델을 찾지 못했어요"); return; }
            audioOut = model.contains("audio");
            if (audioOut) startPlayer();
            if (bm == null && core.prefs.getBoolean("glassesMic", true)) bm = BleMic.tryStart(core);
            sco = bm == null && core.prefs.getBoolean("glassesMic", true) && AudioQ.useGlassesMic(am, core::log);
            int rate = 16000, frame = rate / 10;
            if (bm == null) {
                int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                rec = new AudioRecord(sco ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate * 2));
                rec.startRecording();
            }
            core.log("라이브 마이크: " + (bm != null ? "안경 (블루투스 음성)" : sco ? "안경" : "휴대폰"));
            short[] buf = new short[frame];
            while (running) {
                if (!connect(model, system(src != 0))) {
                    if (reconnects == 0) { core.prefs.edit().remove("liveModel").apply(); core.answer("라이브 연결 실패, 잠시 뒤 다시 눌러 주세요"); break; }
                    if (++reconnects > 5) { core.answer("라이브 연결이 계속 끊겨요. 잠시 뒤 다시 시작해 주세요"); break; }
                    Thread.sleep(1500);
                    continue;
                }
                core.prefs.edit().putString("liveModel", model).apply();
                if (reconnects == 0) {
                    show("라이브 대화 중이에요. 편하게 말 걸어 보세요 (끝내려면 안경 버튼)");
                    byte[] p = firstPhoto;
                    if (p != null) sendImage(p);
                    if (src != 0 && frameThread == null) {
                        final int s = src;
                        frameThread = new Thread(() -> frameLoop(s));
                        frameThread.start();
                    }
                }
                boolean gate = core.prefs.getBoolean("liveLocalVad", true);
                boolean saver = core.prefs.getBoolean("liveSaver", true);
                int voiceMin = SENS_MIN[Math.max(0, Math.min(2, core.prefs.getInt("liveSens", 1)))];
                double noise = 300;
                int voicedRun = 0, quietRun = 0, voicedTotal = 0;
                boolean talking = false, missWarned = false;
                long lastVoice = 0;
                java.util.ArrayDeque<byte[]> pre = new java.util.ArrayDeque<>();
                while (running && !closed) {
                    int n = bm != null ? bm.read(buf, frame) : rec.read(buf, 0, frame);
                    if (n <= 0) continue;
                    byte[] pcm = AudioQ.toBytes(buf, n);
                    long now = System.currentTimeMillis();
                    boolean muted = aiSpeaking();
                    if (muted) java.util.Arrays.fill(pcm, (byte) 0); // AI 목소리를 다시 듣지 않게
                    double sum = 0;
                    for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                    double level = muted ? 0 : Math.sqrt(sum / n);
                    if (!talking && !muted) noise = noise * 0.95 + Math.min(level, noise * 3) * 0.05; // 주변 소음 바닥
                    double th = Math.max(noise * 2, voiceMin);
                    boolean voiced = level > th;
                    // 못 들었어요: 말이 끝났는데 한참 대답이 없으면 (서버가 알아들었으면 조금 더 기다림)
                    if (endAt > 0 && !talking && !muted && !missWarned) {
                        boolean heard = heardAt >= endTalkStart;
                        if (now - endAt > (heard ? 12000 : 8000)) {
                            missWarned = true; endAt = 0;
                            core.log("🙉 대답이 없어요 → 다시 말해 달라고 안내");
                            show("🙉 못 들었어요. 한 번 더 말해 주세요");
                            core.say("못 들었어요. 한 번 더 말해 주세요");
                        }
                    }
                    if (!gate) { sendAudio(pcm); continue; }
                    if (!talking) {
                        voicedRun = voiced ? voicedRun + 1 : 0;
                        pre.addLast(pcm);
                        while (pre.size() > 5) pre.removeFirst();
                        if (voicedRun >= 2) {
                            talking = true; quietRun = 0; voicedTotal = 0; missWarned = false;
                            endTalkStart = now;
                            frameWanted = true;
                            for (byte[] b : pre) sendAudio(b);
                            pre.clear();
                        } else if (!saver || now - lastVoice < 2500) {
                            sendAudio(muted ? pcm : quiet(pcm)); // 말 끝난 뒤 잠깐은 조용함을 보내 서버가 바로 대답하게
                        }
                    } else {
                        sendAudio(pcm);
                        lastVoice = now;
                        if (voiced) { quietRun = 0; voicedTotal++; } else quietRun++;
                        if (quietRun >= 5) { // 0.5초 조용 → 말 끝
                            talking = false; voicedRun = 0;
                            if (voicedTotal >= 3) { endAt = now; core.log("🎤 말 끝 → 서버가 바로 대답"); }
                        }
                    }
                }
                try { ws.close(1000, "bye"); } catch (Exception ignored) { }
                if (!running) break;
                reconnects++;
                core.log("라이브 연결이 끊겨서 다시 연결할게요 (" + reconnects + ")");
                if (reconnects > 5) { core.answer("라이브 연결이 계속 끊겨요. 잠시 뒤 다시 시작해 주세요"); break; }
            }
        } catch (Exception e) {
            core.log("라이브 오류: " + e.getMessage());
            core.answer("라이브 오류: " + e.getMessage());
        } finally {
            running = false;
            if (rec != null) { try { rec.stop(); } catch (Exception ignored) { } rec.release(); }
            if (bm != null) bm.stop();
            if (sco) AudioQ.releaseGlassesMic(am);
            try { if (ws != null) ws.close(1000, "bye"); } catch (Exception ignored) { }
            if (player != null) { try { player.stop(); player.release(); } catch (Exception ignored) { } player = null; }
            firstPhoto = null;
            core.setBusy(false);
        }
    }

    private void frameLoop(int src) {
        long gap = src == 1 ? 3000 : 6000;
        if (src == 3) firstPhoto = null;
        while (running) {
            if (core.prefs.getBoolean("liveSaver", true)) { // 요금 아끼기: 말을 시작할 때만 한 장
                if (!frameWanted) { try { Thread.sleep(200); } catch (InterruptedException ignored) { } continue; }
                frameWanted = false;
                try {
                    byte[] jpg = src == 1 ? UsbCam.capture(core.ctx, s -> { }) : src == 3 ? core.ble.blePhoto(6) : core.ble.aixCapture();
                    if (jpg != null && running && !closed && ready) sendImage(jpg);
                } catch (Exception e) { core.log("라이브 화면 받기 실패: " + e.getMessage()); }
                continue;
            }
            try {
                if (!closed && ready) {
                    byte[] jpg = src == 1 ? UsbCam.capture(core.ctx, s -> { }) : src == 3 ? core.ble.blePhoto(6) : core.ble.aixCapture();
                    if (jpg != null && running) sendImage(jpg);
                }
            } catch (Exception e) { core.log("라이브 화면 받기 실패: " + e.getMessage()); }
            try { Thread.sleep(gap); } catch (InterruptedException ignored) { }
        }
    }

    private void sendAudio(byte[] pcm) {
        try {
            WebSocket w = ws;
            if (w != null && w.queueSize() < 64000) w.send(new JSONObject().put("realtimeInput", new JSONObject().put("audio", new JSONObject()
                    .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP)).put("mimeType", "audio/pcm;rate=16000"))).toString());
        } catch (Exception ignored) { }
    }

    /** 말 안 할 때는 아주 작게 줄인 소리만 (서버가 '조용함'으로 알아듣게) */
    private static byte[] quiet(byte[] pcm) {
        byte[] o = new byte[pcm.length];
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int v = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8)) / 40;
            o[i] = (byte) v; o[i + 1] = (byte) (v >> 8);
        }
        return o;
    }

    private void sendImage(byte[] jpg) {
        try {
            WebSocket w = ws;
            if (w != null) w.send(new JSONObject().put("realtimeInput", new JSONObject().put("video", new JSONObject()
                    .put("data", Base64.encodeToString(jpg, Base64.NO_WRAP)).put("mimeType", "image/jpeg"))).toString());
        } catch (Exception ignored) { }
    }

    private JSONObject gen() throws org.json.JSONException {
        JSONObject g = new JSONObject().put("responseModalities", new JSONArray().put(audioOut ? "AUDIO" : "TEXT"));
        String v = core.prefs.getString("liveVoice", "");
        if (audioOut && !v.isEmpty() && !noVoice)
            g.put("speechConfig", new JSONObject().put("voiceConfig", new JSONObject().put("prebuiltVoiceConfig", new JSONObject().put("voiceName", v))));
        return g;
    }

    private boolean connect(String model, String sys) throws InterruptedException {
        ready = false; closed = false;
        CountDownLatch setup = new CountDownLatch(1);
        final String[] err = {null};
        OkHttpClient client = new OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build();
        Request req = new Request.Builder().url(WS).header("x-goog-api-key", core.key()).build();
        ws = client.newWebSocket(req, new WebSocketListener() {
            @Override public void onOpen(WebSocket w, Response r) {
                try {
                    JSONObject s = new JSONObject()
                            .put("model", "models/" + model)
                            .put("generationConfig", gen())
                            .put("realtimeInputConfig", new JSONObject().put("automaticActivityDetection", new JSONObject()
                                    .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH").put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                                    .put("prefixPaddingMs", 200).put("silenceDurationMs", 300)))
                            .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", sys))))
                            .put("inputAudioTranscription", new JSONObject())
                            .put("contextWindowCompression", new JSONObject().put("slidingWindow", new JSONObject()));
                    if (audioOut) s.put("outputAudioTranscription", new JSONObject());
                    w.send(new JSONObject().put("setup", s).toString());
                } catch (Exception e) { err[0] = e.getMessage(); setup.countDown(); }
            }
            @Override public void onMessage(WebSocket w, String text) { handle(text, setup); }
            @Override public void onMessage(WebSocket w, ByteString bytes) { handle(bytes.utf8(), setup); }
            @Override public void onFailure(WebSocket w, Throwable t, Response r) {
                err[0] = t.getMessage() + (r != null ? " (" + r.code() + ")" : "");
                closed = true; setup.countDown();
            }
            @Override public void onClosed(WebSocket w, int code, String reason) {
                if (!ready) err[0] = "연결 닫힘 " + code + " " + reason;
                closed = true; setup.countDown();
            }
        });
        setup.await(15, TimeUnit.SECONDS);
        if (!ready) {
            core.log("라이브 연결 실패: " + err[0]);
            try { ws.cancel(); } catch (Exception ignored) { }
            if (!noVoice && audioOut && !core.prefs.getString("liveVoice", "").isEmpty()) { noVoice = true; core.log("목소리 설정 없이 다시 연결해요"); return connect(model, sys); }
            return false;
        }
        core.log("라이브 연결됨 (" + model + ")");
        return true;
    }

    private void handle(String text, CountDownLatch setup) {
        try {
            JSONObject j = new JSONObject(text);
            if (j.has("setupComplete")) { ready = true; setup.countDown(); return; }
            if (j.has("error")) { core.log("라이브 오류: " + j.optJSONObject("error")); return; }
            if (j.has("goAway")) { core.log("라이브 서버가 곧 연결을 끊는대요, 자동으로 다시 연결해요"); return; }
            JSONObject sc = j.optJSONObject("serverContent");
            if (sc == null) return;
            if (sc.optBoolean("interrupted") && player != null) { // 사용자가 말을 끊으면 AI 목소리 멈춤
                try { player.pause(); player.flush(); player.play(); written = 0; } catch (Exception ignored) { }
                playEndAt = 0;
            }
            JSONObject in = sc.optJSONObject("inputTranscription");
            if (in != null) { me.append(in.optString("text")); heardAt = System.currentTimeMillis(); }
            JSONObject turn = sc.optJSONObject("modelTurn");
            if (turn != null) {
                if (endAt > 0) { core.log("🤖 대답 시작 (말 끝나고 " + String.format(java.util.Locale.US, "%.1f", (System.currentTimeMillis() - endAt) / 1000.0) + "초)"); endAt = 0; }
                flushMe();
                JSONArray parts = turn.optJSONArray("parts");
                if (parts != null) for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.getJSONObject(i);
                    if (p.optBoolean("thought", false)) continue;
                    String t = p.optString("text", "");
                    if (!t.isEmpty() && !audioOut) ai.append(t);
                    JSONObject inline = p.optJSONObject("inlineData");
                    if (inline != null && player != null) {
                        byte[] pcm = Base64.decode(inline.optString("data"), Base64.DEFAULT);
                        player.write(pcm, 0, pcm.length);
                        written += pcm.length;
                        long now = System.currentTimeMillis(), ms = pcm.length * 1000L / 48000; // 24kHz·16비트
                        playEndAt = Math.max(now, playEndAt) + ms + 60;
                    }
                }
            }
            JSONObject out = sc.optJSONObject("outputTranscription");
            if (out != null) ai.append(out.optString("text"));
            if (sc.optBoolean("turnComplete") || sc.optBoolean("generationComplete")) {
                flushMe();
                String t = ai.toString().trim();
                ai.setLength(0);
                if (!t.isEmpty()) {
                    if (!audioOut) core.speakQueued(t, java.util.Locale.KOREAN); // 글자로만 오는 모델은 휴대폰 목소리로 읽기
                    show("AI: " + t);
                }
            }
        } catch (Exception ignored) { }
    }

    private void flushMe() {
        String s = me.toString().trim();
        me.setLength(0);
        if (s.isEmpty()) return;
        show("나: " + s);
        String n = s.replace(" ", "");
        if (n.equals("그만") || n.equals("끝") || n.contains("라이브끝") || n.contains("대화끝")) running = false;
    }

    /** 대답 칸에 최근 대화를 보여 줌 */
    private synchronized void show(String line) {
        talk.append(line).append('\n');
        if (talk.length() > 1500) talk.delete(0, talk.length() - 1500);
        core.answer("[라이브]\n" + talk.toString().trim());
    }

    private long written = 0, quietUntil = 0;

    /** AI 목소리(또는 휴대폰 TTS)가 아직 나오는 중이면 true (끝난 뒤 0.12초까지). 재생 위치 대신 시간으로 계산해서 두 번째 대답부터 귀가 막히는 일이 없게 */
    boolean aiSpeaking() {
        long now = System.currentTimeMillis();
        if (core.isSpeaking()) { quietUntil = now + 600; return true; }
        if (now < playEndAt + 120) return true;
        return now < quietUntil;
    }

    private void startPlayer() {
        int rate = 24000;
        player = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(rate * 2 * 2).setTransferMode(AudioTrack.MODE_STREAM).build();
        player.play();
        written = 0; playEndAt = 0; noVoice = false;
    }
}
