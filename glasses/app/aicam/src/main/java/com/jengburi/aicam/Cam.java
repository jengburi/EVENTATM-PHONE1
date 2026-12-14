package com.jengburi.aicam;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.usb.UsbDevice;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import com.herohan.uvcapp.CameraHelper;
import com.herohan.uvcapp.ICameraHelper;
import com.serenegiant.usb.Size;
import com.serenegiant.usb.UVCCamera;
import com.serenegiant.usb.UVCParam;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * USB 웹캠(UVC)을 계속 켜 두고 화면에 보여 주면서, 가장 최근 장면을 JPEG 로 꺼내 준다.
 * (쟁부리 AI 안경 앱에서 실제로 잘 되던 '카메라 도우미' 방식)
 */
public class Cam implements CameraSource {
    public interface Listener { void onState(String s, boolean ok); }

    private final LogSink log;
    private final Listener listener;
    private final HandlerThread ht = new HandlerThread("aicam-cam");
    private final Handler h;
    private CameraHelper helper;
    private Surface surface;
    private boolean opened, selected;
    private volatile byte[] latest;
    private final int[] dims = {1280, 720};

    private android.content.Context ctx;
    private UsbDevice dev;
    private volatile UsbDirect direct;

    public Cam(android.content.Context ctx, LogSink log, Listener listener) { this(log, listener); this.ctx = ctx.getApplicationContext(); }

    public Cam(LogSink log, Listener listener) {
        this.log = log;
        this.listener = listener;
        ht.start();
        h = new Handler(ht.getLooper());
    }

    public boolean isDirect() { return direct != null; }

    public boolean isOpen() { UsbDirect d = direct; return d != null ? d.hasFrame() : opened && latest != null; }

    public void start() {
        h.post(() -> {
            if (helper != null || direct != null) return; // 이미 켜져 있음 (직접 연결 포함)
            try {
                helper = new CameraHelper();
                helper.setStateCallback(new ICameraHelper.StateCallback() {
                    @Override public void onAttach(UsbDevice d) { if (!selected) { selected = true; helper.selectDevice(d); } }
                    @Override public void onDeviceOpen(UsbDevice d, boolean first) {
                        dev = d;
                        try { log.log("전송 방식: " + UsbDirect.describe(d)); } catch (Throwable ignored) { }
                        try { log.log("웹캠 장치: " + d.getProductName() + " (" + String.format("%04x:%04x", d.getVendorId(), d.getProductId()) + ")"); } catch (Throwable ignored) { }
                        if (ctx != null && UsbDirect.hasBulkVideo(d)) {
                            log.log("이 웹캠은 bulk(대량 전송) 방식이에요 → 바로 직접 연결 방식으로 받을게요 (화면에서 나가지 말고 15초 기다려 주세요)");
                            listener.onState("직접 연결 방식으로 여는 중… (화면에서 나가지 마세요)", false);
                            goDirect();
                            return;
                        }
                        helper.openCamera(param());
                    }
                    @Override public void onCameraOpen(UsbDevice d) {
                        opened = true;
                        try {
                            if (reopenIdx >= 0 && candidates != null && reopenIdx < candidates.size()) { tryIdx = reopenIdx - 1; }
                            else { candidates = candidates(); tryIdx = -1; }
                            reopenIdx = -1;
                            if (surface != null) helper.addSurface(surface, false);
                            helper.setFrameCallback(frame -> {
                                byte[] nv = new byte[frame.remaining()];
                                frame.get(nv);
                                fixDims(nv.length);
                                latest = nv;
                            }, UVCCamera.PIXEL_FORMAT_NV21);
                            nextFormat();
                        } catch (Exception e) { listener.onState("웹캠 시작 실패: " + e.getMessage(), false); }
                    }
                    @Override public void onCameraClose(UsbDevice d) { opened = false; latest = null; }
                    @Override public void onDeviceClose(UsbDevice d) { opened = false; }
                    @Override public void onDetach(UsbDevice d) { UsbDirect x = direct; direct = null; if (x != null) x.stop(); opened = false; selected = false; latest = null; listener.onState("웹캠이 빠졌어요. 다시 꽂아 주세요", false); }
                    @Override public void onCancel(UsbDevice d) { selected = false; listener.onState("웹캠 사용을 허용해 주세요", false); }
                    @Override public void onError(UsbDevice d, com.herohan.uvcapp.CameraException e) { listener.onState("웹캠 오류 " + e.getCode(), false); }
                });
                h.postDelayed(() -> {
                    if (selected || helper == null) return;
                    List<UsbDevice> l = helper.getDeviceList();
                    if (l != null && !l.isEmpty()) { selected = true; helper.selectDevice(l.get(0)); }
                    else listener.onState("웹캠을 휴대폰에 꽂아 주세요 (USB-C / OTG)", false);
                }, 800);
            } catch (Throwable t) { listener.onState("웹캠 준비 실패: " + t.getMessage(), false); }
        });
    }

    /** 화질: 0 = 빠름(720p), 1 = 고화질(1080p), 2 = 최고(4K, 지원 시) — 바꾸면 다시 시작해야 적용 */
    public volatile int quality = 0;
    public void setQuality(int q) { quality = q; }

    @Override public boolean setCrop(android.graphics.RectF r) {
        UsbDirect d = direct;
        if (d == null) return false;
        d.crop = r;
        return true;
    }

    // ---- 화면 조절: 직접 연결이면 UsbDirect, 아니면 UVC 라이브러리 ----
    private com.serenegiant.usb.UVCControl uvc() {
        try { CameraHelper hh = helper; return hh == null ? null : hh.getUVCControl(); } catch (Throwable e) { return null; }
    }

    @Override public int ctlGet(String k) {
        UsbDirect d = direct;
        if (d != null) return d.ctlGet(k);
        com.serenegiant.usb.UVCControl c = uvc();
        if (c == null) return -1;
        try {
            switch (k) {
                case "bright": return c.isBrightnessEnable() ? c.getBrightnessPercent() : -1;
                case "contrast": return c.isContrastEnable() ? c.getContrastPercent() : -1;
                case "sat": return c.isSaturationEnable() ? c.getSaturationPercent() : -1;
                case "sharp": return c.isSharpnessEnable() ? c.getSharpnessPercent() : -1;
                case "wb": return c.isWhiteBalanceEnable() ? c.getWhiteBalancePercent() : -1;
                case "zoom": return c.isZoomAbsoluteEnable() ? c.getZoomAbsolutePercent() : -1;
            }
        } catch (Throwable ignored) { }
        return -1;
    }

    @Override public void ctlSet(String k, int pct) {
        UsbDirect d = direct;
        if (d != null) { d.ctlSet(k, pct); return; }
        com.serenegiant.usb.UVCControl c = uvc();
        if (c == null) return;
        try {
            switch (k) {
                case "bright": c.setBrightnessPercent(pct); break;
                case "contrast": c.setContrastPercent(pct); break;
                case "sat": c.setSaturationPercent(pct); break;
                case "sharp": c.setSharpnessPercent(pct); break;
                case "wb": if (c.isWhiteBalanceAutoEnable()) c.setWhiteBalanceAuto(false); c.setWhiteBalancePercent(pct); break;
                case "zoom": c.setZoomAbsolutePercent(pct); break;
            }
        } catch (Throwable ignored) { }
    }

    @Override public void ctlAuto(String k) {
        UsbDirect d = direct;
        if (d != null) { d.ctlAuto(k); return; }
        com.serenegiant.usb.UVCControl c = uvc();
        if (c == null) return;
        try {
            switch (k) {
                case "bright": c.resetBrightness(); break;
                case "contrast": c.resetContrast(); break;
                case "sat": c.resetSaturation(); break;
                case "sharp": c.resetSharpness(); break;
                case "wb": if (c.isWhiteBalanceAutoEnable()) c.setWhiteBalanceAuto(true); else c.resetWhiteBalance(); break;
                case "zoom": c.resetZoomAbsolute(); break;
            }
        } catch (Throwable ignored) { }
    }
    /** 직접 고른 해상도 (0 = 자동) 와 1초 장수 (0 = 자동). 고르면 다른 형식은 시도하지 않고 이것만 연다 */
    public volatile int fixW, fixH, fixFps;
    public void setFixed(int w, int h, int fps) { fixW = w; fixH = h; fixFps = fps; }

    /** 고른 FPS 에 맞춰 (웹캠이 지원하는 것 중 가장 가까운, 넘지 않는 값) */
    private Size withFps(Size s) {
        if (fixFps <= 0 || s == null) return s;
        try {
            List<Integer> fl = s.fpsList;
            int best = -1;
            if (fl != null) for (int f : fl) if (f > 0 && f <= fixFps && f > best) best = f;
            if (best < 0 && fl != null) for (int f : fl) if (f > 0 && (best < 0 || f < best)) best = f;
            if (best <= 0) best = fixFps;
            Size c = s.clone();
            c.fps = best;
            return c;
        } catch (Throwable t) { return s; }
    }
    public int width() { UsbDirect d = direct; return d != null && d.w > 0 ? d.w : dims[0]; }
    public int height() { UsbDirect d = direct; return d != null && d.h > 0 ? d.h : dims[1]; }

    // ---------- 녹화 ----------
    private volatile boolean recording;
    public boolean isRecording() { UsbDirect d = direct; return d != null ? d.recording : recording; }

    public interface RecDone { void done(android.net.Uri uri, String err); }

    /** 웹캠 영상 녹화 시작 (갤러리 Movies/폴더 에 저장, 마이크 소리 포함) */
    public void startRecording(android.content.Context ctx, String folder, String name, boolean audio, RecDone cb) { startRecording(ctx, folder, name, audio, 0, cb); }

    /** bitRate 0 = 화질에 맞게 자동, 그 외 = 지정 (자동 촬영 클립은 드라이브에 올리기 좋게 작게) */
    public void startRecording(android.content.Context ctx, String folder, String name, boolean audio, int bitRate, RecDone cb) {
        h.post(() -> {
            UsbDirect dd = direct;
            if (dd != null) { dd.startRecording(ctx, folder, name, audio, bitRate, cb); return; }
            if (helper == null || !opened || recording) { cb.done(null, "웹캠이 아직 준비 안 됐어요"); return; }
            try {
                com.herohan.uvcapp.VideoCaptureConfig vc = helper.getVideoCaptureConfig();
                if (vc != null) {
                    vc.setAudioCaptureEnable(audio);
                    vc.setBitRate(bitRate > 0 ? bitRate : dims[0] >= 3000 ? 40_000_000 : dims[0] >= 1900 ? 16_000_000 : 8_000_000);
                    helper.setVideoCaptureConfig(vc);
                }
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, name + ".mp4");
                v.put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                v.put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_MOVIES + "/" + folder);
                com.herohan.uvcapp.VideoCapture.OutputFileOptions o = new com.herohan.uvcapp.VideoCapture.OutputFileOptions.Builder(
                        ctx.getContentResolver(), android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v).build();
                recording = true;
                helper.startRecording(o, new com.herohan.uvcapp.VideoCapture.OnVideoCaptureCallback() {
                    @Override public void onStart() { log.log("🔴 녹화 시작 (" + dims[0] + "×" + dims[1] + ")"); }
                    @Override public void onVideoSaved(com.herohan.uvcapp.VideoCapture.OutputFileResults r) { recording = false; cb.done(r.getSavedUri(), null); }
                    @Override public void onError(int code, String msg, Throwable t) { recording = false; cb.done(null, "녹화 실패: " + msg); }
                });
            } catch (Throwable t) { recording = false; cb.done(null, "녹화 시작 실패: " + t.getMessage()); }
        });
    }

    public void stopRecording() {
        UsbDirect dd = direct;
        if (dd != null) { dd.stopRecording(); return; }
        h.post(() -> { try { if (helper != null && recording) helper.stopRecording(); } catch (Throwable t) { recording = false; log.log("녹화 끝내기 실패: " + t.getMessage()); } });
    }

    /** AI에게 보낼 작은 사진 (4K여도 1280 너비로 줄여서, 빠르게) */
    public byte[] snapshotForAi(int q) {
        byte[] full = snapshot(q);
        if (full == null || width() <= 1400) return full;
        try {
            android.graphics.BitmapFactory.Options op = new android.graphics.BitmapFactory.Options();
            op.inSampleSize = width() >= 3000 ? 3 : 2;
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(full, 0, full.length, op);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            b.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, bo);
            b.recycle();
            return bo.toByteArray();
        } catch (Throwable t) { return full; }
    }

    private List<Size> candidates;
    /** 0 = 호환 옵션 켜고, 1 = 호환 옵션 끄고 다시 연결 */
    private int round = 0;

    /** 연결 방식: 0 = 권장 호환 옵션, 1 = 옵션 없음, 2 = USB 대역폭 고정 (4K·고급 웹캠용) */
    private UVCParam param() {
        UVCParam prm = new UVCParam();
        try {
            if (round == 0) prm.setQuirks(UVCCamera.getRecommendedPlatformQuirks());
            else if (round == 1) prm.setQuirks(0);
            else prm.setQuirks(UVCCamera.UVC_QUIRK_FIX_BANDWIDTH);
        } catch (Throwable ignored) { }
        return prm;
    }
    private int tryIdx;
    /** 형식을 바꿀 때마다 웹캠을 닫았다가 새로 열어서 시도 (한 번 실패하면 같은 연결에서 계속 안 나오는 웹캠이 있음) */
    private int reopenIdx = -1;

    private UVCParam paramFor(Size s) {
        UVCParam p = param();
        try { p.setPreviewSize(s); } catch (Throwable ignored) { }
        return p;
    }

    /** 지원하는 화면 형식 중 잘 될 것부터 순서대로 (MJPEG 1280×720 → 1920×1080 → 640×480 → 무압축 작은 것) */
    private List<Size> candidates() {
        List<Size> out = new java.util.ArrayList<>();
        try {
            List<Size> list = helper.getSupportedSizeList();
            if (list == null) return out;
            StringBuilder sb = new StringBuilder("웹캠이 지원하는 형식: ");
            for (Size s : list) sb.append(s.width).append('x').append(s.height).append(s.type == UVCCamera.UVC_VS_FRAME_MJPEG ? "(MJPEG) " : s.type == UVCCamera.UVC_VS_FRAME_UNCOMPRESSED ? "(YUV) " : "(" + s.type + ") ");
            log.log(sb.toString());
            if (fixW > 0) {
                for (Size s : list) if (s.type == UVCCamera.UVC_VS_FRAME_MJPEG && s.width == fixW && s.height == fixH) out.add(s);
                if (out.isEmpty()) for (Size s : list) if (s.width == fixW && s.height == fixH) out.add(s);
                if (!out.isEmpty()) {
                    log.log("직접 고른 해상도로만 열어요: " + fixW + "×" + fixH + (fixFps > 0 ? " · " + fixFps + "fps" : ""));
                    return new java.util.ArrayList<>(out.subList(0, 1));
                }
                log.log("이 웹캠에는 " + fixW + "×" + fixH + " 이 없어요 → 자동으로 고를게요");
            }
            int[][] pref = quality == 2 ? new int[][]{{3840, 2160}, {2560, 1440}, {1920, 1080}, {1280, 720}, {640, 480}}
                    : quality == 1 ? new int[][]{{1920, 1080}, {1280, 720}, {2560, 1440}, {640, 480}}
                    : new int[][]{{1280, 720}, {800, 600}, {1920, 1080}, {1024, 768}, {640, 480}, {640, 360}};
            for (int[] p : pref) for (Size s : list) if (s.type == UVCCamera.UVC_VS_FRAME_MJPEG && s.width == p[0] && s.height == p[1]) out.add(s);
            int[][] yuv = {{640, 480}, {640, 360}, {1280, 720}};
            for (int[] p : yuv) for (Size s : list) if (s.type == UVCCamera.UVC_VS_FRAME_UNCOMPRESSED && s.width == p[0] && s.height == p[1]) out.add(s);
            for (Size s : list) if (!out.contains(s) && (s.type == UVCCamera.UVC_VS_FRAME_MJPEG || s.type == UVCCamera.UVC_VS_FRAME_UNCOMPRESSED) && (long) s.width * s.height <= (quality == 2 ? 3840L * 2160 : 1920L * 1080)) out.add(s);
        } catch (Throwable t) { log.log("형식 목록 실패: " + t.getMessage()); }
        // 이 웹캠에서 지난번에 화면이 나온 형식(MJPEG)이 있으면 그것부터
        try {
            String ok = ctx == null || fixW > 0 ? "" : ctx.getSharedPreferences("aicam", 0).getString("camOkMjpeg", "");
            if (!ok.isEmpty()) {
                String[] k = ok.split("x");
                int w = Integer.parseInt(k[0]), hh = Integer.parseInt(k[1]);
                for (int i = 0; i < out.size(); i++) {
                    Size s = out.get(i);
                    if (s.type == UVCCamera.UVC_VS_FRAME_MJPEG && s.width == w && s.height == hh) { out.remove(i); out.add(0, s); break; }
                }
            }
        } catch (Throwable ignored) { }
        // 한 방식당 최대 4개만 시도 (형식이 많은 웹캠도 너무 오래 기다리지 않게)
        return out.size() > 4 ? new java.util.ArrayList<>(out.subList(0, 4)) : out;
    }

    /** 다음 형식으로 바꿔서 시작하고, 3초 안에 화면이 안 오면 또 다음 형식 */
    private void nextFormat() {
        latest = null;
        tryIdx++;
        try { helper.stopPreview(); } catch (Throwable ignored) { }
        if (candidates != null && tryIdx < candidates.size()) {
            Size s = withFps(candidates.get(tryIdx));
            try { helper.setPreviewSize(s); dims[0] = s.width; dims[1] = s.height; } catch (Throwable t) { log.log("형식 바꾸기 실패: " + t.getMessage()); }
            log.log("화면 형식 시도 " + (tryIdx + 1) + ": " + s.width + "×" + s.height + (s.type == UVCCamera.UVC_VS_FRAME_MJPEG ? " MJPEG" : " YUV") + (s.fps > 0 ? " " + s.fps + "fps" : ""));
        } else if (tryIdx > 0) {
            listener.onState("웹캠 화면이 안 나와요. 웹캠 모드/설정을 확인해 주세요", false);
            return;
        }
        try { helper.startPreview(); } catch (Throwable t) { log.log("화면 시작 실패: " + t.getMessage()); }
        final int my = tryIdx;
        h.postDelayed(() -> {
            if (helper == null || !opened || tryIdx != my) return;
            if (latest != null) {
                try {
                    Size ok = candidates != null && tryIdx >= 0 && tryIdx < candidates.size() ? candidates.get(tryIdx) : null;
                    if (ok != null && ok.type == UVCCamera.UVC_VS_FRAME_MJPEG && ctx != null)
                        ctx.getSharedPreferences("aicam", 0).edit().putString("camOkMjpeg", ok.width + "x" + ok.height).apply();
                } catch (Throwable ignored) { }
                listener.onState("📷 웹캠 연결됨 " + dims[0] + "×" + dims[1], true); return;
            }
            if (candidates != null && tryIdx + 1 < candidates.size()) {
                listener.onState("화면 형식 맞추는 중… (" + (tryIdx + 2) + "/" + candidates.size() + ")", false);
                // 같은 연결에서 형식만 바꾸지 않고, 웹캠을 닫았다가 그 형식으로 새로 연다
                reopenIdx = tryIdx + 1;
                final Size nx = withFps(candidates.get(reopenIdx));
                try { helper.stopPreview(); helper.closeCamera(); } catch (Throwable ignored) { }
                h.postDelayed(() -> {
                    if (helper == null) return;
                    try { helper.openCamera(paramFor(nx)); } catch (Throwable t) { log.log("다시 열기 실패: " + t.getMessage()); }
                }, 800);
            }
            else if (round == 0 && ctx != null && dev != null && UsbDirect.hasBulkVideo(dev)) {
                log.log("이 웹캠은 영상을 bulk(대량 전송) 방식으로 보내요 → 직접 연결 방식으로 바꿔서 받아 볼게요");
                listener.onState("직접 연결 방식으로 바꾸는 중…", false);
                goDirect();
            }
            else if (round < 2) {
                round++;
                log.log("모든 형식 실패 → 연결 방식 " + (round + 1) + "/3 으로 다시 시도 (" + (round == 1 ? "호환 옵션 끔" : "USB 대역폭 고정") + ")");
                listener.onState("다른 연결 방식으로 다시 시도 중… (" + (round + 1) + "/3)", false);
                try { helper.stopPreview(); helper.closeCamera(); } catch (Throwable ignored) { }
                h.postDelayed(() -> {
                    if (helper == null) return;
                    try { helper.openCamera(param()); } catch (Throwable t) { log.log("다시 열기 실패: " + t.getMessage()); }
                }, 1500);
            }
            else if (ctx != null && dev != null && UsbDirect.hasBulkVideo(dev)) {
                listener.onState("직접 연결 방식으로 바꾸는 중…", false);
                goDirect();
            }
            else {
                log.log("3가지 연결 방식 모두 화면 없음. 확인할 것: ① 충전되는 OTG 젠더(PD 충전 겸용)로 전원 보충 ② 설정 → 카메라 → '🔌 USB 웹캠 (시스템 방식)' ③ 짧은 정품 케이블");
                listener.onState("화면이 안 와요. 설정에서 '🔌 USB 웹캠 (시스템 방식)'을 눌러 보세요", false);
            }
        }, 6000);
    }

    /** 라이브러리를 닫고, 안드로이드 USB 기능으로 웹캠에서 직접 영상을 받는다 */
    private void goDirect() {
        try { if (helper != null) { helper.setFrameCallback(null, 0); helper.stopPreview(); helper.closeCamera(); helper.release(); } } catch (Throwable ignored) { }
        helper = null; opened = false; latest = null;
        final UsbDevice d = dev;
        h.postDelayed(() -> {
            UsbDirect x = new UsbDirect(ctx, d, log, listener::onState);
            try { x.stabOn = ctx.getSharedPreferences("aicam", 0).getBoolean("stab", true); } catch (Throwable ignored) { }
            x.setSurface(surface);
            direct = x;
            int[] want = fixW > 0 ? new int[]{fixW, fixH} : quality == 2 ? new int[]{3840, 2160} : quality == 1 ? new int[]{1920, 1080} : new int[]{1280, 720};
            x.start(want[0], want[1]);
        }, 1000);
    }

    /** (예전 방식) 1280×720 MJPEG 우선 */
    private void pickSize() {
        try {
            List<Size> list = helper.getSupportedSizeList();
            if (list == null) return;
            Size best = null;
            for (Size s : list) {
                if ((long) s.width * s.height > 1920L * 1080) continue;
                if (best == null || s.width * s.height > best.width * best.height) best = s;
            }
            if (best != null && (best.width != dims[0] || best.height != dims[1])) helper.setPreviewSize(best);
        } catch (Throwable ignored) { }
    }

    public void setSurface(Surface s) {
        UsbDirect dd = direct;
        if (dd != null) dd.setSurface(s);
        h.post(() -> {
            if (helper != null && opened) {
                try { if (surface != null) helper.removeSurface(surface); } catch (Throwable ignored) { }
                try { if (s != null) helper.addSurface(s, false); } catch (Throwable ignored) { }
            }
            surface = s;
        });
    }

    public void stop() {
        UsbDirect dd = direct; direct = null;
        if (dd != null) dd.stop();
        h.post(() -> {
            try { if (helper != null && recording) helper.stopRecording(); } catch (Throwable ignored) { }
            try { if (helper != null) { helper.setFrameCallback(null, 0); helper.stopPreview(); helper.closeCamera(); helper.release(); } } catch (Throwable ignored) { }
            helper = null; opened = false; selected = false; latest = null; recording = false; round = 0;
        });
    }

    /** 지금 보이는 장면을 JPEG 로 (없으면 null) */
    public byte[] snapshot() { return snapshot(88); }

    public byte[] snapshot(int quality) {
        UsbDirect dd = direct;
        if (dd != null) return dd.jpeg;
        byte[] nv = latest;
        if (nv == null) return null;
        int w = dims[0], hh = dims[1];
        YuvImage y = new YuvImage(nv, ImageFormat.NV21, w, hh, null);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        y.compressToJpeg(new Rect(0, 0, w, hh), quality, bo);
        return bo.toByteArray();
    }

    private void fixDims(int len) {
        if (dims[0] * dims[1] * 3 / 2 == len) return;
        int[][] c = {{1920, 1080}, {1280, 720}, {1280, 960}, {1024, 768}, {800, 600}, {640, 480}, {640, 360}, {2560, 1440}, {3840, 2160}, {1920, 1440}, {1600, 1200}};
        for (int[] x : c) if (x[0] * x[1] * 3 / 2 == len) { dims[0] = x[0]; dims[1] = x[1]; return; }
    }
}
