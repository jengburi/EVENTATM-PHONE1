package com.jengburi.glassesai;

import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Anthropic Claude API 로 사진 + 질문을 보내고 답을 받는다.
 * 설정에서 'Claude로 대답하기'를 켜면 Gemini.askWithRetry 가 먼저 이쪽을 부른다.
 * 소리(wav)는 Claude가 못 들으므로 그때는 Gemini가 그대로 맡는다.
 */
public class Claude {
    public static final String DEFAULT_MODEL = "claude-opus-5-5";
    static final String URL_MESSAGES = "https://api.anthropic.com/v1/messages";
    static final String API_VERSION = "2026-10-21";
    static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";

    private static volatile SharedPreferences prefs;

    public static void init(SharedPreferences p) { prefs = p; }

    public static String key() { SharedPreferences p = prefs; return p == null ? "" : p.getString("claudeKey", "").trim(); }

    public static String model() {
        SharedPreferences p = prefs;
        String m = p == null ? "" : p.getString("claudeModel", "").trim();
        return m.isEmpty() ? DEFAULT_MODEL : m;
    }

    /** 'Claude로 대답하기'가 켜져 있고 키가 있으면 true */
    public static boolean on() {
        SharedPreferences p = prefs;
        return p != null && p.getBoolean("claudeOn", false) && !key().isEmpty();
    }

    /** 붙여넣은 글에서 Claude 키(sk-ant-...)만 골라냄. 없으면 공백·따옴표만 지운 글. */
    public static String cleanKey(String s) {
        if (s == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("sk-ant-[0-9A-Za-z_\\-]{20,}").matcher(s);
        return m.find() ? m.group() : s.replaceAll("[\\s\"'`]", "");
    }

    /** Gemini.SINK 가 설정돼 있으면 글자가 오는 대로 넘겨 줌 (스트리밍). */
    public static String ask(String apiKey, String model, String prompt, byte[] jpeg) throws Exception {
        JSONArray content = new JSONArray();
        if (jpeg != null) content.put(new JSONObject().put("type", "image").put("source", new JSONObject()
                .put("type", "base64")
                .put("media_type", "image/jpeg")
                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))));
        content.put(new JSONObject().put("type", "text").put("text", prompt));

        Gemini.TextSink sink = Gemini.SINK.get();
        // 안경은 빠른 대답이 중요해서 생각은 짧게(low)
        JSONObject body = new JSONObject()
                .put("model", model)
                .put("max_tokens", 8000)
                .put("output_config", new JSONObject().put("effort", "low"))
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", content)));
        if (sink != null) body.put("stream", true);
        // 안전 검사로 거절되면 서버가 알아서 다른 모델로 다시 대답 (Haiku 는 지원 안 함)
        boolean fallback = !model.contains("haiku");
        if (fallback) body.put("fallbacks", "default");

        HttpURLConnection c = (HttpURLConnection) new URL(URL_MESSAGES).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(15000); c.setReadTimeout(60000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("x-api-key", apiKey);
        c.setRequestProperty("anthropic-version", API_VERSION);
        if (fallback) c.setRequestProperty("anthropic-beta", FALLBACK_BETA);
        try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes("UTF-8")); }
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        if (code >= 400) {
            String resp = readAll(in);
            String msg = resp;
            try { msg = new JSONObject(resp).getJSONObject("error").getString("message"); } catch (Exception ignored) { }
            throw new Exception("Claude 오류 " + code + ": " + msg);
        }
        if (sink == null) {
            JSONObject resp = new JSONObject(readAll(in));
            if ("refusal".equals(resp.optString("stop_reason"))) throw new Exception("Claude 오류 거절: 이 질문에는 대답하지 않았어요");
            return textOf(resp).trim();
        }
        // 스트리밍: "data: {...}" 줄마다 사건이 옴. 글자는 content_block_delta / text_delta
        StringBuilder all = new StringBuilder();
        java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8"));
        String line;
        while ((line = r.readLine()) != null) {
            if (!line.startsWith("data:")) continue;
            String json = line.substring(5).trim();
            if (json.isEmpty()) continue;
            JSONObject ev;
            try { ev = new JSONObject(json); } catch (Exception ignored) { continue; }
            String type = ev.optString("type");
            if (type.equals("content_block_delta")) {
                JSONObject d = ev.optJSONObject("delta");
                if (d != null && "text_delta".equals(d.optString("type"))) {
                    String t = d.optString("text");
                    if (!t.isEmpty()) { all.append(t); sink.onText(t); }
                }
            } else if (type.equals("message_delta")) {
                JSONObject d = ev.optJSONObject("delta");
                if (d != null && "refusal".equals(d.optString("stop_reason")) && all.length() == 0)
                    throw new Exception("Claude 오류 거절: 이 질문에는 대답하지 않았어요");
            } else if (type.equals("error")) {
                JSONObject e = ev.optJSONObject("error");
                throw new Exception("Claude 오류 스트림: " + (e != null ? e.optString("message") : json));
            }
        }
        return all.toString().trim();
    }

    static String textOf(JSONObject resp) {
        JSONArray arr = resp.optJSONArray("content");
        if (arr == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject b = arr.optJSONObject(i);
            if (b != null && "text".equals(b.optString("type"))) sb.append(b.optString("text"));
        }
        return sb.toString();
    }

    static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while (in != null && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toString("UTF-8");
    }

    /** 로그용 짧은 이유 */
    public static String why(String m) {
        m = String.valueOf(m);
        if (m.contains(" 401")) return "키가 틀렸어요";
        if (m.contains(" 403")) return "권한 없음";
        if (m.contains(" 400") && m.toLowerCase().contains("credit")) return "크레딧 부족";
        if (m.contains(" 404")) return "없는 모델";
        if (m.contains(" 429")) return "사용 한도 초과";
        if (m.contains(" 529") || m.contains(" 500") || m.contains(" 503")) return "서버 혼잡";
        if (m.contains("거절")) return "대답 거절";
        if (m.contains("timeout") || m.contains("timed out")) return "응답 없음";
        return m.length() > 80 ? m.substring(0, 80) : m;
    }
}
