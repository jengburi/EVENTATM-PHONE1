package com.jengburi.glassesai;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;
import okio.BufferedSource;

/**
 * 구글 클라우드 '실시간 받아쓰기(Speech-to-Text 스트리밍)' + '번역(Translation)' 으로 듣기 통역.
 * 아이뷰 방식: 들리는 말을 바로바로 글자로 → 문장이 끝나면 즉시 한국어 번역 → 휴대폰이 한국어로 읽어 줌.
 * 키: 설정의 '구글 클라우드 키' (비우면 제미나이 키). 그 키의 구글 클라우드 프로젝트에서
 * Cloud Speech-to-Text API 와 Cloud Translation API 를 켜 둬야 해요. 안 되면 false → 제미나이 실시간으로.
 */
public class CloudInterp {
    static final String STT = "https://speech.googleapis.com/google.cloud.speech.v1.Speech/StreamingRecognize";
    static final String TR = "https://translation.googleapis.com/language/translate/v2";
    public static final String[] SRC_NAMES = {"영어", "일본어", "중국어", "베트남어", "스페인어", "프랑스어", "태국어", "러시아어", "자동 (영·일·중)"};
    public static final String[] SRC_CODES = {"en-US", "ja-JP", "cmn-Hans-CN", "vi-VN", "es-ES", "fr-FR", "th-TH", "ru-RU", "auto"};

    private final AppCore core;
    final StringBuilder all = new StringBuilder();
    private final StringBuilder interim = new StringBuilder();
    private final ExecutorService trPool = Executors.newSingleThreadExecutor();
    private final OkHttpClient http = new OkHttpClient.Builder()
            .protocols(java.util.Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .readTimeout(0, TimeUnit.MILLISECONDS).build();
    private volatile String fatal;      // 키·권한 문제 같은 되돌릴 수 없는 오류
    private volatile int finals, translated;
    // 말 없는 모드: 읽지 않고 글자만 → 말하는 도중에도 한국어가 바로바로 바뀜
    private final boolean silent;
    private final ExecutorService livePool = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean liveBusy = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile String livePending, liveKo = "";
    private volatile int gen;
    private final StringBuilder origAll = new StringBuilder(), koAll = new StringBuilder();

    CloudInterp(AppCore core) { this.core = core; silent = core.prefs.getBoolean("trSilent", false); }

    String key() {
        String k = core.prefs.getString("gcKey", "").trim();
        return k.isEmpty() ? core.key() : k;
    }

    /** running 동안 듣기 통역. 처음부터 안 되면 false (→ 제미나이 실시간으로). */
    @SuppressLint("MissingPermission")
    public boolean run(AudioQ.Running running, boolean glassesMic) {
        if (key().isEmpty()) return false;
        AudioManager am = (AudioManager) core.ctx.getSystemService(Context.AUDIO_SERVICE);
        core.wakeWord.pauseNow();
        BleMic bm = glassesMic ? BleMic.tryStart(core) : null;
        boolean sco = bm == null && glassesMic && AudioQ.useGlassesMic(am, core::log);
        AudioRecord rec = null;
        if (bm == null) {
            int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(sco ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.MIC,
                    16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 16000 * 2 * 4));
            rec.startRecording();
        }
        core.log("🎤 통역 마이크: " + (bm != null ? "안경 (블루투스 음성)" : sco ? "안경 (통화 연결)" : "휴대폰"));
        float g = AudioQ.gain(core.ctx);
        core.log("☁ 구글 클라우드 실시간 받아쓰기 + 번역으로 통역할게요 (" + srcName() + (silent ? " · 말 없이 자막만" : "") + ")");
        short[] buf = new short[1600];
        try {
            while (running.get() && fatal == null) {
                Stream st = new Stream();
                if (!st.open()) break;
                long streamStart = System.currentTimeMillis();
                // 구글 스트림은 5분 제한 → 4분 40초마다 새로 열기
                while (running.get() && fatal == null && !st.dead && System.currentTimeMillis() - streamStart < 280_000) {
                    int n = bm != null ? bm.read(buf, buf.length) : rec.read(buf, 0, buf.length);
                    if (n > 0) AudioQ.applyGain(buf, n, g);
                    if (n <= 0) continue;
                    double sq = 0; for (int i = 0; i < n; i++) sq += (double) buf[i] * buf[i];
                    core.micRms = Math.sqrt(sq / n);
                    st.audio(AudioQ.toBytes(buf, n));
                }
                st.finish();
            }
        } catch (Exception e) {
            core.log("클라우드 통역 오류: " + e.getMessage());
        } finally {
            if (rec != null) { try { rec.stop(); } catch (Exception ignored) { } try { rec.release(); } catch (Exception ignored) { } }
            if (sco) AudioQ.releaseGlassesMic(am);
            if (bm != null) bm.stop();
            trPool.shutdown();
            livePool.shutdownNow();
            try { trPool.awaitTermination(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        }
        if (fatal != null) {
            core.log("☁ 구글 클라우드 통역이 안 돼요: " + fatal);
            if (finals == 0) {
                core.log("→ 키의 구글 클라우드 프로젝트에서 'Cloud Speech-to-Text API' 와 'Cloud Translation API' 를 켜 주세요. 지금은 제미나이 실시간으로 할게요");
                return false;
            }
        }
        return true;
    }

    String srcName() { return srcName(core.prefs); }

    static String srcName(android.content.SharedPreferences prefs) {
        String c = prefs.getString("cloudSrc", "en-US");
        for (int i = 0; i < SRC_CODES.length; i++) if (SRC_CODES[i].equals(c)) return SRC_NAMES[i];
        return c;
    }

    /** 한 번의 gRPC 양방향 스트림 (OkHttp HTTP/2 · 프로토콜 버퍼를 직접 만들어 보냄) */
    private class Stream {
        final LinkedBlockingQueue<byte[]> out = new LinkedBlockingQueue<>();
        volatile boolean dead;
        Thread reader;

        boolean open() {
            String src = core.prefs.getString("cloudSrc", "en-US");
            boolean auto = "auto".equals(src);
            ByteArrayOutputStream rc = new ByteArrayOutputStream();
            varint(rc, 1, 1);                      // encoding = LINEAR16
            varint(rc, 2, 16000);                  // sample_rate_hertz
            str(rc, 3, auto ? "en-US" : src);      // language_code
            if (auto) { str(rc, 18, "ja-JP"); str(rc, 18, "cmn-Hans-CN"); }
            varint(rc, 11, 1);                     // enable_automatic_punctuation
            str(rc, 13, auto ? "default" : "latest_long");
            ByteArrayOutputStream sc = new ByteArrayOutputStream();
            msg(sc, 1, rc.toByteArray());          // config
            varint(sc, 3, 1);                      // interim_results
            ByteArrayOutputStream req = new ByteArrayOutputStream();
            msg(req, 1, sc.toByteArray());         // streaming_config
            out.offer(frame(req.toByteArray()));

            RequestBody body = new RequestBody() {
                @Override public MediaType contentType() { return MediaType.get("application/grpc"); }
                @Override public boolean isDuplex() { return true; }
                @Override public void writeTo(BufferedSink sink) {
                    Thread w = new Thread(() -> {
                        try {
                            while (true) {
                                byte[] f = out.poll(30, TimeUnit.SECONDS);
                                if (f == null || f.length == 0) break;
                                sink.write(f);
                                sink.flush();
                            }
                        } catch (Exception ignored) {
                        } finally { try { sink.close(); } catch (Exception ignored) { } }
                    });
                    w.start();
                }
            };
            Request r = new Request.Builder().url(STT).post(body)
                    .header("x-goog-api-key", key()).header("te", "trailers").header("grpc-accept-encoding", "identity").build();
            final java.util.concurrent.CountDownLatch up = new java.util.concurrent.CountDownLatch(1);
            reader = new Thread(() -> {
                Response resp = null;
                try {
                    resp = http.newCall(r).execute();
                    up.countDown();
                    if (resp.code() != 200) { fatal = "HTTP " + resp.code(); dead = true; return; }
                    String gs = resp.header("grpc-status");
                    if (gs != null && !"0".equals(gs)) { fatal = grpcMsg(gs, resp.header("grpc-message")); dead = true; return; }
                    BufferedSource s = resp.body().source();
                    while (!s.exhausted()) {
                        s.readByte();
                        int len = s.readInt();
                        onResponse(s.readByteArray(len));
                    }
                    try {
                        okhttp3.Headers t = resp.trailers();
                        String ts = t.get("grpc-status");
                        if (ts != null && !"0".equals(ts)) {
                            String m = grpcMsg(ts, t.get("grpc-message"));
                            // 11 = 시간 초과·스트림 길이, 그 밖에는 설정·권한 문제
                            if ("11".equals(ts) || "4".equals(ts) || "14".equals(ts)) core.log("☁ 받아쓰기 다시 연결: " + m);
                            else fatal = m;
                        }
                    } catch (Exception ignored) { }
                } catch (Exception e) {
                    if (finals == 0) fatal = e.getMessage();
                    else core.log("☁ 받아쓰기 연결 끊김, 다시 연결: " + e.getMessage());
                } finally {
                    up.countDown();
                    dead = true;
                    if (resp != null) resp.close();
                }
            });
            reader.start();
            try { up.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            return fatal == null;
        }

        void audio(byte[] pcm) {
            ByteArrayOutputStream m = new ByteArrayOutputStream();
            bytes(m, 2, pcm);                      // audio_content
            out.offer(frame(m.toByteArray()));
        }

        void finish() {
            out.offer(new byte[0]);
            try { reader.join(3000); } catch (InterruptedException ignored) { }
        }
    }

    private static String grpcMsg(String code, String msg) {
        try { msg = msg == null ? "" : java.net.URLDecoder.decode(msg, "UTF-8"); } catch (Exception ignored) { }
        return "gRPC " + code + " " + msg;
    }

    /** StreamingRecognizeResponse 해석: results(2) → alternatives(1).transcript(1), is_final(2) */
    private void onResponse(byte[] m) {
        Pb p = new Pb(m);
        while (p.next()) {
            if (p.field == 1 && p.wire == 2) { // error
                Pb e = new Pb(p.bytes()); String msg = "";
                while (e.next()) { if (e.field == 2 && e.wire == 2) msg = new String(e.bytes(), java.nio.charset.StandardCharsets.UTF_8); else e.skip(); }
                fatal = msg;
            } else if (p.field == 2 && p.wire == 2) {
                Pb r = new Pb(p.bytes());
                String text = ""; boolean fin = false;
                while (r.next()) {
                    if (r.field == 1 && r.wire == 2 && text.isEmpty()) {
                        Pb a = new Pb(r.bytes());
                        while (a.next()) { if (a.field == 1 && a.wire == 2) text = new String(a.bytes(), java.nio.charset.StandardCharsets.UTF_8); else a.skip(); }
                    } else if (r.field == 2 && r.wire == 0) fin = r.varint() != 0;
                    else r.skip();
                }
                if (text.trim().isEmpty()) continue;
                if (fin) { finals++; gen++; liveKo = ""; livePending = null; synchronized (interim) { interim.setLength(0); } synchronized (origAll) { origAll.append(origAll.length() > 0 ? "\n\n" : "").append(text.trim()); } translate(text.trim()); }
                else { synchronized (interim) { interim.setLength(0); interim.append(text.trim()); } refresh(); liveTranslate(text.trim()); }
            } else p.skip();
        }
    }

    private void translate(String text) {
        trPool.submit(() -> {
            try {
                try (Response resp = trCall(text)) {
                    String s = resp.body() != null ? resp.body().string() : "";
                    if (resp.code() != 200) {
                        String why = s.length() > 160 ? s.substring(0, 160) : s;
                        core.log("☁ 번역 실패 (" + resp.code() + "): " + why.replaceAll("\\s+", " "));
                        if (translated == 0 && (resp.code() == 403 || resp.code() == 400)) core.log("→ 'Cloud Translation API' 를 켜 주세요");
                        addShown("🎧 " + text);
                        return;
                    }
                    JSONObject t = new JSONObject(s).getJSONObject("data").getJSONArray("translations").getJSONObject(0);
                    if ("ko".equals(t.optString("detectedSourceLanguage"))) return; // 원래 한국어(휴대폰이 읽은 소리 포함)는 건너뜀
                    String ko = android.text.Html.fromHtml(t.optString("translatedText")).toString().trim();
                    if (ko.isEmpty()) return;
                    translated++;
                    synchronized (origAll) { koAll.append(koAll.length() > 0 ? "\n\n" : "").append(ko); }
                    addShown(ko);
                    if (!silent) core.speakQueuedFast(ko, Locale.KOREAN, core.isSpeaking()); // 밀리면 빠르게 읽기
                }
            } catch (Exception e) { core.log("☁ 번역 오류: " + e.getMessage()); }
        });
    }

    private Response trCall(String text) throws Exception {
        JSONObject body = new JSONObject().put("q", text).put("target", "ko").put("format", "text");
        Request r = new Request.Builder().url(TR).header("x-goog-api-key", key())
                .post(RequestBody.create(body.toString(), MediaType.get("application/json"))).build();
        return http.newCall(r).execute();
    }

    /** 말하는 도중의 원문도 바로 번역 (가장 최근 것만 · 0.35초 간격) */
    private void liveTranslate(String text) {
        livePending = text;
        if (liveBusy.getAndSet(true)) return;
        try {
            livePool.submit(() -> {
                String last = null; long lastAt = 0;
                try {
                    while (true) {
                        String t = livePending;
                        if (t == null || t.equals(last)) {
                            liveBusy.set(false);
                            t = livePending;
                            if (t == null || t.equals(last) || liveBusy.getAndSet(true)) return;
                        }
                        long wait = 350 - (System.currentTimeMillis() - lastAt);
                        if (wait > 0) { Thread.sleep(wait); t = livePending; if (t == null) continue; }
                        last = t; lastAt = System.currentTimeMillis();
                        int g0 = gen;
                        try (Response resp = trCall(t)) {
                            if (resp.code() != 200 || resp.body() == null) continue;
                            JSONObject o = new JSONObject(resp.body().string()).getJSONObject("data").getJSONArray("translations").getJSONObject(0);
                            if ("ko".equals(o.optString("detectedSourceLanguage"))) continue;
                            String ko = android.text.Html.fromHtml(o.optString("translatedText")).toString().trim();
                            if (g0 == gen && !ko.isEmpty()) { liveKo = ko; refresh(); }
                        }
                    }
                } catch (Exception ignored) {
                    liveBusy.set(false);
                }
            });
        } catch (Exception e) { liveBusy.set(false); }
    }

    private void addShown(String s) {
        synchronized (all) { all.append(' ').append(s); }
        refresh();
    }

    private void refresh() {
        String shown;
        synchronized (all) { shown = all.length() > 800 ? "…" + all.substring(all.length() - 800) : all.toString().trim(); }
        String o; synchronized (interim) { o = interim.toString(); }
        String lk = liveKo;
        if (!o.isEmpty() && !lk.isEmpty()) shown = (shown.isEmpty() ? "" : shown + "\n\n") + "▶ " + lk;
        if (!o.isEmpty()) shown = (shown.isEmpty() ? "" : shown + "\n\n") + "🎧 " + (o.length() > 140 ? "…" + o.substring(o.length() - 140) : o);
        core.answer(shown);
        String od, kd; synchronized (origAll) { od = origAll.toString(); kd = koAll.toString(); }
        Subs.show(od, o, kd, o.isEmpty() ? "" : lk);
    }

    // ── 아주 작은 프로토콜 버퍼 도우미 ──
    private static byte[] frame(byte[] m) {
        byte[] f = new byte[5 + m.length];
        f[1] = (byte) (m.length >>> 24); f[2] = (byte) (m.length >>> 16); f[3] = (byte) (m.length >>> 8); f[4] = (byte) m.length;
        System.arraycopy(m, 0, f, 5, m.length);
        return f;
    }
    private static void rawVarint(ByteArrayOutputStream o, long v) { while ((v & ~0x7FL) != 0) { o.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; } o.write((int) v); }
    private static void varint(ByteArrayOutputStream o, int field, long v) { rawVarint(o, (long) field << 3); rawVarint(o, v); }
    private static void bytes(ByteArrayOutputStream o, int field, byte[] b) { rawVarint(o, ((long) field << 3) | 2); rawVarint(o, b.length); o.write(b, 0, b.length); }
    private static void msg(ByteArrayOutputStream o, int field, byte[] b) { bytes(o, field, b); }
    private static void str(ByteArrayOutputStream o, int field, String s) { bytes(o, field, s.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }

    private static class Pb {
        final byte[] b; int pos, field, wire;
        Pb(byte[] b) { this.b = b; }
        boolean next() { if (pos >= b.length) return false; long t = varint(); field = (int) (t >>> 3); wire = (int) (t & 7); return true; }
        long varint() { long v = 0; int s = 0; while (pos < b.length) { int x = b[pos++] & 0xFF; v |= (long) (x & 0x7F) << s; if ((x & 0x80) == 0) break; s += 7; } return v; }
        byte[] bytes() { int n = (int) varint(); n = Math.max(0, Math.min(n, b.length - pos)); byte[] o = java.util.Arrays.copyOfRange(b, pos, pos + n); pos += n; return o; }
        void skip() { if (wire == 0) varint(); else if (wire == 1) pos += 8; else if (wire == 2) bytes(); else if (wire == 5) pos += 4; else pos = b.length; }
    }
}
