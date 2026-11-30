package com.jengburi.aicam;

import android.content.Context;
import android.content.SharedPreferences;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 통역 기능(쟁부리 AI 안경 앱에서 가져옴)이 쓰는 공용 도우미.
 * 안경 앱의 AppCore 중 통역에 필요한 부분만: 말하기(속도·언어), 기록, AI 묻기, 마이크 크기.
 */
public class TCore {
    public interface Ui { void log(String s); void answer(String s); void busy(boolean b); }

    private static TCore inst;
    public static TCore get(Context c) { return inst; }

    public final Context ctx;
    public final SharedPreferences prefs;
    private final TextToSpeech tts;
    private final Ui ui;
    public volatile double micRms = -1;
    public volatile boolean busy;
    private volatile boolean speaking;
    public final Interpreter interp;
    /** 오늘 통역한 내용 (기록 보기용) */
    public final StringBuilder historyBuf = new StringBuilder();

    public TCore(Context ctx, SharedPreferences prefs, TextToSpeech tts, Ui ui) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = prefs;
        this.tts = tts;
        this.ui = ui;
        inst = this;
        interp = new Interpreter(this);
    }

    private boolean ttsReady() { return tts != null && AiCamActivity.ttsReadyFlag; }

    public String key() { return prefs.getString("key", "").trim(); }
    public String models() { return prefs.getString("model", "gemini-3.8-flash, gemini-flash-lite-latest"); }
    public void log(String s) { ui.log(s); }
    public void answer(String s) { ui.answer(s); }
    public void setBusy(boolean b) { busy = b; ui.busy(b); }

    public void history(String kind, String sub, String text, boolean ignored) {
        String line = "[" + kind + (sub == null ? "" : " " + sub) + "] " + text;
        synchronized (historyBuf) {
            historyBuf.insert(0, line + "\n\n");
            if (historyBuf.length() > 20000) historyBuf.setLength(20000);
        }
    }

    String askModel(String prompt, byte[] jpeg, byte[] wav) throws Exception {
        Gemini.lastFallbackModel = null;
        String a = Gemini.askWithRetry(key(), models(), prompt, jpeg, wav, this::log);
        String fb = Gemini.lastFallbackModel;
        if (fb != null) {
            StringBuilder rest = new StringBuilder();
            for (String m : models().split(",")) { m = m.trim(); if (!m.isEmpty() && !m.equals(fb)) rest.append(", ").append(m); }
            prefs.edit().putString("model", fb + rest).apply();
        }
        return a;
    }

    // ---------- 말하기 ----------
    private void applyRate() { if (ttsReady()) tts.setSpeechRate(prefs.getFloat("rate", 1.0f)); }
    public boolean isSpeaking() { return ttsReady() && (tts.isSpeaking() || speaking); }
    public void resetLanguage() { if (ttsReady()) tts.setLanguage(Locale.KOREAN); }
    public void stopSpeaking() { if (tts != null) tts.stop(); speaking = false; }
    public void say(String s) { if (ttsReady()) { applyRate(); resetLanguage(); tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "a"); } }

    /** 번역이 밀릴 때는 더 빠르게 읽기 */
    private boolean warned;
    public void speakQueuedFast(String s, Locale loc, boolean fast) {
        if (!ttsReady()) { if (!warned) { warned = true; log("⚠️ 폰 음성(TTS)이 준비 안 돼서 소리로 못 읽어요. 앱을 다시 켜 주세요"); } return; }
        float base = prefs.getFloat("rate", 1.0f);
        tts.setSpeechRate(fast ? Math.max(base * 1.35f, 1.4f) : base);
        tts.setLanguage(loc);
        tts.speak(s, TextToSpeech.QUEUE_ADD, null, "q" + System.nanoTime());
    }

    public boolean sayAndWait(String s, int sec) {
        if (!ttsReady()) return false;
        resetLanguage();
        return sayAndWaitRaw(s, sec);
    }

    boolean sayAndWaitRaw(String s, int sec) {
        if (!ttsReady()) return false;
        applyRate();
        CountDownLatch l = new CountDownLatch(1);
        final boolean[] ok = {true};
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { l.countDown(); }
            @Override public void onError(String id) { ok[0] = false; l.countDown(); }
            @Override public void onStop(String id, boolean interrupted) { ok[0] = false; l.countDown(); }
        });
        speaking = true;
        tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "w" + System.nanoTime());
        try { l.await(sec, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        boolean stopped = !speaking;
        speaking = false;
        return ok[0] && !stopped;
    }

    /** 이 언어로 말하고 끝날 때까지 기다림. phoneSpeaker=true 면 휴대폰 스피커로(상대방이 듣게). */
    public void speakAndWait(String s, Locale loc, boolean phoneSpeaker) {
        if (tts != null && !loc.getLanguage().equals("ko")) {
            int av = TextToSpeech.LANG_NOT_SUPPORTED;
            try { av = tts.isLanguageAvailable(loc); } catch (Exception ignored) { }
            if (av < TextToSpeech.LANG_AVAILABLE) {
                log("🔇 이 폰에 '" + loc.getDisplayLanguage(Locale.KOREAN) + "' 음성이 없어요 → 화면의 번역 글자를 상대방에게 보여 주세요 (설정 → 텍스트 음성 변환에서 언어 추가 가능)");
                return;
            }
        }
        if (!ttsReady()) return;
        applyRate();
        tts.setLanguage(loc);
        if (!phoneSpeaker) { sayAndWaitRaw(s, 120); resetLanguage(); return; }
        try {
            java.io.File f = new java.io.File(ctx.getCacheDir(), "tts.wav");
            CountDownLatch l = new CountDownLatch(1);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { l.countDown(); }
                @Override public void onError(String id) { l.countDown(); }
            });
            tts.synthesizeToFile(s, null, f, "f" + System.nanoTime());
            l.await(30, TimeUnit.SECONDS);
            android.media.MediaPlayer mp = new android.media.MediaPlayer();
            mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA).build());
            mp.setDataSource(f.getAbsolutePath());
            mp.prepare();
            android.media.AudioManager am = (android.media.AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS))
                if (d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) { mp.setPreferredDevice(d); break; }
            CountDownLatch end = new CountDownLatch(1);
            mp.setOnCompletionListener(m -> end.countDown());
            speaking = true;
            mp.start();
            end.await(60, TimeUnit.SECONDS);
            speaking = false;
            mp.release();
        } catch (Exception e) { log("스피커 재생 실패: " + e.getMessage()); }
        resetLanguage();
    }
}
