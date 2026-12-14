package com.jengburi.aicam;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 다른 카메라 앱(삼성 카메라 4K 60 등)으로 찍은 영상에서
 * AI가 좋은 장면을 골라 짧은 클립으로 잘라 준다. 다시 압축하지 않고 잘라서 화질·프레임 그대로.
 */
public class Highlights {
    public interface Ai { String ask(String prompt, byte[] jpeg) throws Exception; }

    public static class Pick {
        public long atMs, startUs, endUs;
        public int score;
        public String scene;
    }

    public static class Info { public long durMs; public int w, h, rot; public String fps = ""; }

    public static Info info(Context ctx, Uri uri) {
        Info i = new Info();
        MediaMetadataRetriever mr = new MediaMetadataRetriever();
        try {
            mr.setDataSource(ctx, uri);
            i.durMs = parse(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            i.w = (int) parse(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            i.h = (int) parse(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            i.rot = (int) parse(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
            long frames = parse(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT));
            if (frames > 0 && i.durMs > 0) i.fps = String.valueOf(Math.round(frames * 1000.0 / i.durMs));
        } catch (Throwable ignored) {
        } finally { try { mr.release(); } catch (Throwable ignored) { } }
        return i;
    }

    /** 영상에서 장면을 고르게 뽑아 3×3 묶음으로 AI에게 보여 주고, 점수 높은 장면들을 고른다 */
    public static List<Pick> find(Context ctx, Uri uri, int clipSec, int maxClips, String want, Ai ai, LogSink log) throws Exception {
        Info inf = info(ctx, uri);
        if (inf.durMs <= 0) throw new Exception("영상 길이를 읽지 못했어요");
        long clipMs = clipSec * 1000L;
        int n = (int) Math.min(36, Math.max(4, inf.durMs / 2500));
        long step = inf.durMs / (n + 1);
        List<Long> times = new ArrayList<>();
        List<Bitmap> thumbs = new ArrayList<>();
        MediaMetadataRetriever mr = new MediaMetadataRetriever();
        try {
            mr.setDataSource(ctx, uri);
            for (int k = 1; k <= n; k++) {
                long t = step * k;
                Bitmap b = null;
                try { b = mr.getScaledFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480); } catch (Throwable ignored) { }
                if (b != null) { times.add(t); thumbs.add(b); }
            }
        } finally { try { mr.release(); } catch (Throwable ignored) { } }
        if (thumbs.isEmpty()) throw new Exception("영상에서 장면을 뽑지 못했어요");
        log.log("🎞 장면 " + thumbs.size() + "개를 뽑았어요 → AI가 고르는 중…");

        int[] score = new int[thumbs.size()];
        String[] scene = new String[thumbs.size()];
        for (int s = 0; s < thumbs.size(); s += 9) {
            int cnt = Math.min(9, thumbs.size() - s);
            byte[] sheet = sheet(thumbs, s, cnt);
            String p = "너는 유튜브·쇼츠 편집자야. 첨부 사진은 한 영상에서 시간 순서대로 뽑은 장면 " + cnt + "개를 3×3 칸으로 붙인 거야. "
                    + "각 칸 왼쪽 위의 노란 숫자가 장면 번호야.\n"
                    + (want.isEmpty() ? "" : "사용자가 원하는 장면: " + want + "\n")
                    + "각 장면이 쇼츠에 쓸 만한지 0~10점으로 매겨. 높은 점수: 주인공·제품·작업이 선명하고 볼거리·움직임·결과물이 있음"
                    + (want.isEmpty() ? "" : ", 원하는 장면과 맞음") + ". 낮은 점수: 흐림, 빈 화면, 가려짐, 바닥·천장, 비슷한 장면 반복.\n"
                    + "JSON 배열로만 답해: [{\"n\":번호,\"score\":점수,\"scene\":\"짧은 장면 설명\"}]";
            try {
                String a = ai.ask(p, sheet).trim();
                int i0 = a.indexOf('['), i1 = a.lastIndexOf(']');
                if (i0 < 0 || i1 < i0) continue;
                JSONArray arr = new JSONArray(a.substring(i0, i1 + 1));
                for (int q = 0; q < arr.length(); q++) {
                    JSONObject o = arr.getJSONObject(q);
                    int idx = s + o.optInt("n", 0) - 1;
                    if (idx < s || idx >= s + cnt) continue;
                    score[idx] = o.optInt("score", 0);
                    scene[idx] = o.optString("scene", "");
                }
            } catch (Exception e) { log.log("AI 장면 평가 실패: " + e.getMessage()); }
        }
        for (Bitmap b : thumbs) b.recycle();

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < score.length; i++) order.add(i);
        Collections.sort(order, (a, b) -> score[b] - score[a]);
        List<Pick> out = new ArrayList<>();
        for (int i : order) {
            if (out.size() >= maxClips) break;
            if (score[i] < 6 && !out.isEmpty()) break;
            long t = times.get(i);
            boolean near = false;
            for (Pick p : out) if (Math.abs(p.atMs - t) < clipMs) near = true;
            if (near) continue;
            Pick p = new Pick();
            p.atMs = t;
            long st = Math.max(0, t - clipMs / 3);
            if (st + clipMs > inf.durMs) st = Math.max(0, inf.durMs - clipMs);
            p.startUs = st * 1000;
            p.endUs = Math.min(inf.durMs, st + clipMs) * 1000;
            p.score = score[i];
            p.scene = scene[i] == null ? "" : scene[i];
            out.add(p);
        }
        Collections.sort(out, (a, b) -> Long.compare(a.atMs, b.atMs));
        return out;
    }

    private static byte[] sheet(List<Bitmap> thumbs, int from, int cnt) {
        int cw = 480, ch = 270;
        Bitmap g = Bitmap.createBitmap(cw * 3, ch * 3, Bitmap.Config.RGB_565);
        Canvas c = new Canvas(g);
        c.drawColor(Color.BLACK);
        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setColor(0xFFFFC107);
        txt.setTextSize(44);
        txt.setFakeBoldText(true);
        Paint bg = new Paint();
        bg.setColor(0xAA000000);
        for (int k = 0; k < cnt; k++) {
            Bitmap b = thumbs.get(from + k);
            int x = (k % 3) * cw, y = (k / 3) * ch;
            float sc = Math.min(cw / (float) b.getWidth(), ch / (float) b.getHeight());
            int dw = (int) (b.getWidth() * sc), dh = (int) (b.getHeight() * sc);
            int ox = x + (cw - dw) / 2, oy = y + (ch - dh) / 2;
            c.drawBitmap(b, null, new Rect(ox, oy, ox + dw, oy + dh), null);
            c.drawRect(x, y, x + 64, y + 56, bg);
            c.drawText(String.valueOf(k + 1), x + 16, y + 44, txt);
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        g.compress(Bitmap.CompressFormat.JPEG, 70, bo);
        g.recycle();
        return bo.toByteArray();
    }

    /** 다시 압축하지 않고 [startUs, endUs] 구간을 잘라 갤러리 Movies/folder 에 저장 (시작은 가장 가까운 앞 키프레임) */
    public static Uri cut(Context ctx, Uri src, long startUs, long endUs, String folder, String name) throws Exception {
        Info inf = info(ctx, src);
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(ctx, src, null);
        ContentValues v = new ContentValues();
        v.put(MediaStore.Video.Media.DISPLAY_NAME, name + ".mp4");
        v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + folder);
        v.put(MediaStore.Video.Media.IS_PENDING, 1);
        Uri out = ctx.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
        if (out == null) throw new Exception("저장할 곳을 만들지 못했어요");
        ParcelFileDescriptor pfd = null;
        MediaMuxer mux = null;
        boolean ok = false;
        try {
            pfd = ctx.getContentResolver().openFileDescriptor(out, "w");
            mux = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int tracks = ex.getTrackCount();
            int[] map = new int[tracks];
            int videoTrack = -1, maxIn = 1024 * 1024;
            for (int i = 0; i < tracks; i++) {
                map[i] = -1;
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null || !(mime.startsWith("video/") || mime.startsWith("audio/"))) continue;
                ex.selectTrack(i);
                map[i] = mux.addTrack(f);
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = i;
                if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxIn = Math.max(maxIn, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
            }
            if (videoTrack < 0) throw new Exception("영상 트랙이 없어요");
            mux.setOrientationHint(inf.rot);
            mux.start();
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            ByteBuffer buf = ByteBuffer.allocate(Math.max(maxIn, 8 * 1024 * 1024));
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            long base = -1;
            while (true) {
                int sz = ex.readSampleData(buf, 0);
                if (sz < 0) break;
                long t = ex.getSampleTime();
                int ti = ex.getSampleTrackIndex();
                if (t > endUs) break;
                if (base < 0 && ti == videoTrack) base = t;
                if (base >= 0 && t >= base && map[ti] >= 0) {
                    int flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    bi.set(0, sz, t - base, flags);
                    mux.writeSampleData(map[ti], buf, bi);
                }
                ex.advance();
            }
            mux.stop();
            ok = true;
        } finally {
            try { if (mux != null) mux.release(); } catch (Throwable ignored) { }
            try { if (pfd != null) pfd.close(); } catch (Throwable ignored) { }
            ex.release();
            if (ok) {
                ContentValues d = new ContentValues();
                d.put(MediaStore.Video.Media.IS_PENDING, 0);
                ctx.getContentResolver().update(out, d, null, null);
            } else { try { ctx.getContentResolver().delete(out, null, null); } catch (Throwable ignored) { } }
        }
        return out;
    }

    public static String mmss(long ms) { long s = ms / 1000; return String.format(Locale.KOREA, "%d:%02d", s / 60, s % 60); }

    private static long parse(String s) { try { return s == null ? 0 : Long.parseLong(s.trim()); } catch (Exception e) { return 0; } }
}
