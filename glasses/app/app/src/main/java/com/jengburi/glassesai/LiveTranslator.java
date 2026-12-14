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

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * Gemini Live API 로 실시간 통역: 마이크 소리를 끊김 없이 보내고, 짧게 쉴 때마다 한국어 번역을 받는다.
 * 실패하면 false 를 돌려서 기존(조각) 방식으로 넘어가게 한다.
 */
public class LiveTranslator {
    private volatile boolean modelAudio; // 목소리로 대답하는 모델이면 글자 조각(생각 메모)은 무시
    static final String WS = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

    private final AppCore core;
    private WebSocket ws;
    private volatile boolean ready, closed;
    private AudioTrack player;
    private final StringBuilder turnText = new StringBuilder();
    final StringBuilder all = new StringBuilder();

    LiveTranslator(AppCore core) { this.core = core; }

    /** Live 를 지원하는 모델 이름 찾기 (설정값 우선). */
    String findModel() {
        String saved = core.prefs.getString("liveModel", "");
        if (!saved.isEmpty() && saved.contains("gemini")) return saved;
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                    "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection();
            c.setRequestProperty("x-goog-api-key", core.key());
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            JSONArray arr = new JSONObject(bo.toString("UTF-8")).getJSONArray("models");
            String best = null, bestAudio = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                String name = m.optString("name").replace("models/", "");
                if (!String.valueOf(m.optJSONArray("supportedGenerationMethods")).contains("bidiGenerateContent")) continue;
                if (!name.contains("gemini")) continue; // genie 같은 다른 모델은 제외
                if (name.contains("native-audio") || name.contains("audio")) { if (bestAudio == null || name.compareTo(bestAudio) > 0) bestAudio = name; }
                else if (best == null || name.compareTo(best) > 0) best = name;
            }
            String pick = best != null ? best : bestAudio;
            core.log("실시간 모델: " + pick);
            return pick;
        } catch (Exception e) {
            core.log("실시간 모델 찾기 실패: " + e.getMessage());
            return null;
        }
    }

    /** running 이 true 인 동안 실시간 통역. 연결 자체가 안 되면 false. */
    @SuppressLint("MissingPermission")
    public boolean run(AudioQ.Running running, boolean summary, boolean glassesMic) { return run(running, summary, glassesMic, null); }

    /** twoWay = null 이면 듣기 통역(외국어→한국어). 언어 코드(또는 "auto")면 대화 통역: 한국어↔그 언어를 실시간으로. */
    public boolean run(AudioQ.Running running, boolean summary, boolean glassesMic, String twoWay) {
        this.twoWay = twoWay;
        // 아이뷰 방식: 연결을 기다리는 동안에도 마이크를 먼저 켜 두고(최대 10초 담아 둠) 연결되면 한꺼번에 보내서 첫마디를 놓치지 않게
        core.wakeWord.pauseNow();
        AudioManager am = (AudioManager) core.ctx.getSystemService(Context.AUDIO_SERVICE);
        BleMic bm = glassesMic ? BleMic.tryStart(core) : null; // 안경 블루투스 마이크(Opus)가 되면 그걸로
        boolean sco = bm == null && glassesMic && AudioQ.useGlassesMic(am, core::log);
        AudioRecord rec = null;
        final int rate = 16000;
        if (bm == null) {
            int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(sco ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.MIC,
                    rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate * 2 * 10));
            rec.startRecording();
        }
        core.log("🎤 통역 마이크: " + (bm != null ? "안경 (블루투스 음성)" : sco ? "안경 (통화 연결)" : "휴대폰"));
        String model = findModel();
        if (model == null) { closeMic(rec, sco, am, bm); return false; }
        boolean audioOut = model.contains("audio");
        modelAudio = audioOut;
        // 아이뷰처럼 바로바로: 듣기 통역은 서버가 '말이 끝날 때'까지 기다리지 않게, 휴대폰이 2~5초마다 끊어서 번역 요청
        chunk = twoWay == null && core.prefs.getBoolean("liveChunk", true);
        CountDownLatch setup = new CountDownLatch(1);
        final String[] err = {null};
        OkHttpClient client = new OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build();
        Request req = new Request.Builder().url(WS).header("x-goog-api-key", core.key()).build();
        ws = client.newWebSocket(req, new WebSocketListener() {
            @Override public void onOpen(WebSocket w, Response r) {
                try {
                    String sys = twoWay != null ? twoWaySys(twoWay) : "너는 동시통역사야. 들리는 말(뉴스, 강의, 방송, 대화)을 자연스러운 한국어로 바로바로 번역해. "
                            + (summary ? "핵심만 아주 짧게 전해. " : "빠짐없이 짧은 문장으로 번역해. ")
                            + "원래 한국어면 아무 말도 하지 마. 설명, 인사, 따옴표 없이 번역문만 말해. 말소리가 없으면 아무것도 하지 마."
                            + (chunk ? " 소리는 2~5초씩 잘려서 들어와. 문장 중간에서 잘려도 기다리지 말고 들은 부분까지 바로 번역하고, 다음 조각은 앞 내용에 자연스럽게 이어서 번역해. 이미 번역한 내용은 다시 말하지 마." : "");
                    JSONObject setupMsg = new JSONObject().put("setup", new JSONObject()
                            .put("model", "models/" + model)
                            .put("generationConfig", new JSONObject().put("responseModalities", new JSONArray().put(audioOut ? "AUDIO" : "TEXT")))
                            .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", sys))))
                            .put("outputAudioTranscription", audioOut ? new JSONObject() : null)
                            .put("inputAudioTranscription", new JSONObject()) // 원문도 바로 화면에
                            .put("realtimeInputConfig", new JSONObject()
                                    .put("activityHandling", "NO_INTERRUPTION")
                                    .put("automaticActivityDetection", chunk ? new JSONObject().put("disabled", true) : new JSONObject()
                                            .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                                            .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                                            .put("silenceDurationMs", 300).put("prefixPaddingMs", 200))));
                    w.send(setupMsg.toString());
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
        try { setup.await(15, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        if (!ready) {
            core.log("실시간 연결 실패: " + err[0] + " → 기존 방식으로 통역");
            try { ws.cancel(); } catch (Exception ignored) { }
            closeMic(rec, sco, am, bm);
            return false;
        }
        readyAt = System.currentTimeMillis();
        core.prefs.edit().putString("liveModel", model).apply();
        core.log("실시간 통역 연결됨 (" + model + ")");
        // 번역은 휴대폰 한국어 음성으로 읽기 (AI 목소리는 안 들리는 경우가 있어서 기본은 폰 음성 · 설정으로 바꿀 수 있음)
        useTts = !audioOut || core.prefs.getBoolean("trTts", true) || twoWay != null;
        silent = twoWay == null && core.prefs.getBoolean("trSilent", false);
        if (silent) useTts = true; // 말 없는 모드: AI 목소리도 폰 음성도 없이 글자만
        if (audioOut && !useTts) startPlayer();
        core.log(silent ? "🔇 말 없이 자막만 보여 줄게요" : useTts ? "🔊 번역은 휴대폰 한국어 음성으로 읽어 줄게요" : "🔊 번역은 AI 목소리로 읽어 줄게요");

        if (bm == null && rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) core.log("⚠ 마이크가 아직 안 켜졌어요");
        try {
            int frame = rate / 10;
            short[] buf = new short[frame];
            float g = AudioQ.gain(core.ctx);
            int cnt = 0; double msum = 0;
            while (running.get() && !closed) {
                int n = bm != null ? bm.read(buf, frame) : rec.read(buf, 0, frame);
                if (n <= 0) continue;
                AudioQ.applyGain(buf, n, g);
                double sq = 0; for (int i = 0; i < n; i++) sq += (double) buf[i] * buf[i];
                msum += Math.sqrt(sq / n);
                double lvl1 = Math.sqrt(sq / n);
                audioMs += n * 1000L / 16000;
                if (++cnt % 10 == 0) {
                    double lvl = msum / 10; msum = 0;
                    core.micRms = lvl;
                    if (lvl > 300) voiceTicks++;
                    // 말소리는 계속 들어가는데 20초 넘게 번역이 하나도 안 오면 → 기존 방식으로
                    if (textCount == 0 && voiceTicks >= 12 && System.currentTimeMillis() - readyAt > 20000) {
                        core.log("실시간 모드에서 번역이 안 와서 기존 방식으로 바꿀게요");
                        noOutput = true;
                        break;
                    }
                }
                byte[] pcm = AudioQ.toBytes(buf, n);
                // 대화 통역: 휴대폰이 번역을 읽는 동안엔 그 소리를 다시 듣지 않게 (안 그러면 번역이 밀리고 못 알아들어요)
                if (twoWay != null && core.isSpeaking()) java.util.Arrays.fill(pcm, (byte) 0);
                if (ws.queueSize() > (System.currentTimeMillis() - readyAt < 8000 ? 900000 : 64000)) // 연결 직후엔 담아 둔 소리를 한꺼번에 보내니 넉넉히
                 { if (dropped++ == 0) core.log("📶 인터넷이 느려서 소리 일부를 건너뛰어요"); continue; }
                JSONObject msg = new JSONObject().put("realtimeInput", new JSONObject()
                        .put("audio", new JSONObject()
                                .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))
                                .put("mimeType", "audio/pcm;rate=16000")));
                if (!chunk) { ws.send(msg.toString()); continue; }
                // 소리 시각(audioMs) 기준으로 판단: 연결 직후 몰아 보내는 소리도 올바르게 끊김
                if (!inAct) noiseF = noiseF * 0.95 + Math.min(lvl1, noiseF * 3) * 0.05;
                boolean voiced = lvl1 > Math.max(noiseF * 2.2, 350);
                if (!inAct) {
                    pre.addLast(msg.toString());
                    while (pre.size() > 3) pre.removeFirst(); // 말 시작 앞 0.3초도 같이
                    if (voiced) {
                        act("activityStart"); inAct = true; actStart = audioMs; lastVoiced = audioMs;
                        for (String m : pre) ws.send(m);
                        pre.clear();
                    }
                } else {
                    ws.send(msg.toString());
                    if (voiced) lastVoiced = audioMs;
                    long len = audioMs - actStart;
                    boolean pause = !voiced && audioMs - lastVoiced >= 200;
                    if ((len >= 2000 && pause) || len >= 5000 || audioMs - lastVoiced >= 700) {
                        act("activityEnd"); chunks++;
                        inAct = false;
                        if (voiced) { act("activityStart"); inAct = true; actStart = audioMs; } // 말이 계속되면 바로 다음 조각
                    }
                }
            }
            if (chunk && inAct) act("activityEnd");
            if (closed && running.get()) core.log("실시간 연결이 끊겼어요 (세션 시간 제한일 수 있어요)");
            if (closed && running.get() && textCount == 0) noOutput = true;
        } catch (Exception e) {
            core.log("실시간 통역 오류: " + e.getMessage());
        } finally {
            closeMic(rec, sco, am, bm);
            try { ws.close(1000, "bye"); } catch (Exception ignored) { }
            if (player != null) { try { player.stop(); player.release(); } catch (Exception ignored) { } player = null; }
        }
        if (noOutput) {
            core.prefs.edit().remove("liveModel").apply(); // 다음엔 다른 실시간 모델을 다시 찾기
            return false;
        }
        return true;
    }


    private static void closeMic(AudioRecord rec, boolean sco, AudioManager am, BleMic bm) {
        if (rec != null) { try { rec.stop(); } catch (Exception ignored) { } try { rec.release(); } catch (Exception ignored) { } }
        if (sco) AudioQ.releaseGlassesMic(am);
        if (bm != null) bm.stop();
    }

    private volatile boolean useTts = true;
    private volatile boolean silent;
    private volatile String twoWay;
    private int dropped;
    private Locale curLoc = Locale.KOREAN;

    static String twoWaySys(String tgt) {
        String to = "auto".equals(tgt) ? "상대방이 쓰는 외국어(처음에 모르면 영어)" : Interpreter.nameOf(tgt);
        return "너는 두 사람 사이의 대화 통역사야. 한국 사람과 외국 사람이 번갈아 말해.\n"
                + "- 한국어가 들리면 " + to + "로 번역해.\n"
                + "- 한국어가 아닌 말이 들리면 한국어로 번역해.\n"
                + "- 번역문 맨 앞에 번역한 언어 코드를 대괄호로 꼭 붙여. 예: [ko] 어디서 오셨어요? / [en] Where are you from?\n"
                + "  코드는 ko, en, ja, zh, vi, th, fr, es, ru, id, hi 처럼 두세 글자.\n"
                + "- 설명, 인사, 따옴표 없이 번역문만. 짧고 자연스러운 말투로. 말소리가 없으면 아무것도 하지 마.";
    }

    private volatile int textCount, voiceTicks;
    private volatile long readyAt;
    private volatile boolean noOutput;
    private int debugLeft = 3;

    private void handle(String text, CountDownLatch setup) {
        try {
            JSONObject j = new JSONObject(text);
            if (j.has("setupComplete")) { ready = true; setup.countDown(); return; }
            if (j.has("error")) { core.log("실시간 오류: " + j.optJSONObject("error")); return; }
            if (j.has("goAway")) { core.log("실시간 서버가 곧 연결을 끊는대요"); return; }
            if (!j.has("serverContent") && debugLeft-- > 0) core.log("실시간 응답: " + text.substring(0, Math.min(120, text.length())));
            JSONObject sc = j.optJSONObject("serverContent");
            if (sc == null) return;
            JSONObject turn = sc.optJSONObject("modelTurn");
            if (turn != null) {
                JSONArray parts = turn.optJSONArray("parts");
                if (parts != null) for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.getJSONObject(i);
                    // 생각 과정(영어 메모)은 빼기 · 목소리로 대답하는 모델은 글자 대신 받아쓰기(outputTranscription)만 씀
                    String t = (p.optBoolean("thought", false) || modelAudio) ? "" : p.optString("text", "");
                    if (!t.isEmpty()) { textCount++; turnText.append(t); flushSentences(false); }
                    JSONObject inline = p.optJSONObject("inlineData");
                    if (inline != null && player != null) {
                        byte[] pcm = Base64.decode(inline.optString("data"), Base64.DEFAULT);
                        player.write(pcm, 0, pcm.length);
                        textCount++;
                    }
                }
            }
            JSONObject inTr = sc.optJSONObject("inputTranscription");
            if (inTr != null && !inTr.optString("text").isEmpty()) {
                src.append(inTr.optString("text"));
                if (src.length() > 400) src.delete(0, src.length() - 300);
                refresh();
            }
            JSONObject outTr = sc.optJSONObject("outputTranscription");
            if (outTr != null) {
                textCount++;
                if (useTts) { turnText.append(outTr.optString("text")); flushSentences(false); }
                else addShown(outTr.optString("text"));
            }
            if (sc.optBoolean("turnComplete")) flushSentences(true);
        } catch (Exception ignored) { }
    }

    /** 문장이 끝날 때마다 바로 읽기 */
    private synchronized void flushSentences(boolean end) {
        String t = turnText.toString();
        int idx = -1;
        for (int i = 0; i < t.length(); i++) { char c = t.charAt(i); if (c == '.' || c == '?' || c == '!' || c == '\n') idx = i; }
        if (end) idx = t.length() - 1;
        if (idx < 0) return;
        String sent = t.substring(0, idx + 1).trim();
        turnText.delete(0, idx + 1);
        // 대화 통역: [en] 같은 언어 표시로 읽을 목소리를 고르고, 표시는 지움
        java.util.regex.Matcher lm = java.util.regex.Pattern.compile("\\[([a-zA-Z]{2,3})\\]").matcher(sent);
        String lastCode = null;
        while (lm.find()) lastCode = lm.group(1).toLowerCase(Locale.ROOT);
        if (lastCode != null) curLoc = Interpreter.locale(lastCode);
        else if (twoWay != null) { boolean hangul = false; for (char ch : sent.toCharArray()) if (ch >= 0xAC00 && ch <= 0xD7A3) { hangul = true; break; } curLoc = hangul ? Locale.KOREAN : ("auto".equals(twoWay) ? Locale.US : Interpreter.locale(twoWay)); }
        sent = sent.replaceAll("\\[[a-zA-Z]{2,3}\\]\\s*", "").trim();
        if (sent.isEmpty()) return;
        addShown(twoWay != null && !curLoc.getLanguage().equals("ko") ? "🗣 " + sent : sent);
        // 밀리면 빠르게 읽기
        if (!silent) core.speakQueuedFast(sent, curLoc, core.isSpeaking());
    }

    private void addShown(String s) {
        if (s == null || s.trim().isEmpty()) return;
        all.append(' ').append(s.trim());
        src.setLength(0); // 번역이 나오면 들리던 원문은 지우고 새로
        refresh();
    }

    /** 번역(위) + 지금 들리는 원문(아래 🎧) 을 함께 보여 줌 */
    private synchronized void refresh() {
        String shown = all.length() > 800 ? "…" + all.substring(all.length() - 800) : all.toString().trim();
        String o = src.toString().trim();
        if (!o.isEmpty()) shown = (shown.isEmpty() ? "" : shown + "\n\n") + "🎧 " + (o.length() > 140 ? "…" + o.substring(o.length() - 140) : o);
        core.answer(shown);
        Subs.show("", src.toString().trim(), all.toString(), "");
    }

    // 끊어 보내기 상태
    private volatile boolean chunk;
    private boolean inAct;
    private long audioMs, actStart, lastVoiced;
    private double noiseF = 300;
    private int chunks;
    private final java.util.ArrayDeque<String> pre = new java.util.ArrayDeque<>();
    private final StringBuilder src = new StringBuilder();

    private void act(String kind) {
        try { ws.send(new JSONObject().put("realtimeInput", new JSONObject().put(kind, new JSONObject())).toString()); } catch (Exception ignored) { }
    }

    private void startPlayer() {
        int rate = 24000;
        player = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(rate * 2).setTransferMode(AudioTrack.MODE_STREAM).build();
        player.play();
    }
}
