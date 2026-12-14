package com.jengburi.aicam;

import android.annotation.SuppressLint;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Size;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 폰 자체 카메라(뒤/앞) — 웹캠 없이도 AI 캠의 모든 기능을 쓰게 해 줌.
 * 화면 미리보기 + AI용 사진(최근 장면) + 녹화(MediaRecorder).
 */
public class PhoneCam implements CameraSource {
    private final Context ctx;
    private final LogSink log;
    private final Cam.Listener listener;
    private final boolean front;
    private final boolean external; // 안드로이드가 직접 잡는 USB 웹캠 (시스템 방식)
    private volatile int quality = 0;
    /** 녹화 방식: 0 = 4K 30 (4K 60 되면 60), 1 = 1080p 60, 2 = 4K 60 강제 시도(실험) */
    public volatile int recMode = 0;
    /** 흔들림 보정 켜기 (설정) */
    public volatile boolean stab = true;
    private boolean eisOk, oisOk, previewStabOk;
    private final HandlerThread ht = new HandlerThread("phone-cam");
    private final Handler h;
    private CameraDevice dev;
    private CameraCaptureSession ses;
    private ImageReader reader;
    private Surface preview;
    private Size size;           // AI·미리보기용 (작게, 빠르게)
    private Size recSize;        // 녹화용 (4K 우선)
    private int recFps = 30;     // 녹화 프레임 (60 우선)
    private android.util.Range<Integer> recRange;
    private ImageReader jpegReader; // 고화질 사진용
    private boolean jpegOk = true;
    private Cam.RecDone photoCb;
    private int sensorRot = 90;
    private volatile byte[] latest;
    private long lastGrab;
    // 녹화
    private MediaRecorder rec;
    private ParcelFileDescriptor recFd;
    private Uri recUri;
    private Cam.RecDone recCb;
    private volatile boolean recording;

    public PhoneCam(Context ctx, boolean front, LogSink log, Cam.Listener listener) { this(ctx, front, false, log, listener); }

    public PhoneCam(Context ctx, boolean front, boolean external, LogSink log, Cam.Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.front = front;
        this.external = external;
        this.log = log;
        this.listener = listener;
        ht.start();
        h = new Handler(ht.getLooper());
    }

    @Override public void setQuality(int q) { quality = q; }

    // ---- 화면 조절: 노출 보정(밝기) · 색온도(화이트밸런스 모드) · 줌 ----
    private android.util.Range<Integer> aeRange;
    private android.util.Range<Float> zoomRange;   // 안드로이드 11+
    private float maxDigital = 1f;
    private android.graphics.Rect active;
    private int[] awbList = {};
    private volatile int aeComp = 0, awbIdx = -1, zoomPct = 0;
    private volatile CaptureRequest.Builder curB;
    private volatile android.graphics.RectF cropDisp; // 🎯 자동 프레이밍 (화면 기준 0~1)

    @Override public boolean setCrop(android.graphics.RectF r) {
        if (front || external || sensorRot != 90 || active == null) return false;
        cropDisp = r;
        reapply();
        return true;
    }

    @Override public boolean snapshotCropped() { return true; }
    static final int[] AWB_ORDER = {CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT, CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT,
            CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT, CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT, CameraMetadata.CONTROL_AWB_MODE_SHADE};

    private void readCtl(CameraCharacteristics ch) {
        aeRange = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        if (aeRange != null && aeRange.getLower() >= aeRange.getUpper()) aeRange = null;
        zoomRange = null;
        if (Build.VERSION.SDK_INT >= 30) {
            zoomRange = ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            if (zoomRange != null && zoomRange.getUpper() <= 1f) zoomRange = null;
        }
        Float md = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        maxDigital = md == null ? 1f : md;
        active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        int[] modes = ch.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES);
        List<Integer> ok = new ArrayList<>();
        if (modes != null) for (int o : AWB_ORDER) for (int m : modes) if (m == o) ok.add(o);
        awbList = new int[ok.size()];
        for (int i = 0; i < awbList.length; i++) awbList[i] = ok.get(i);
    }

    private float zoomRatio() {
        float max = zoomRange != null ? Math.min(zoomRange.getUpper(), 8f) : Math.min(maxDigital, 8f);
        return 1f + (max - 1f) * zoomPct / 100f;
    }

    /** 지금 조절값을 요청에 넣기 */
    private void applyCtl(CaptureRequest.Builder b) {
        if (aeRange != null) b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Math.max(aeRange.getLower(), Math.min(aeRange.getUpper(), aeComp)));
        if (awbIdx >= 0 && awbIdx < awbList.length) b.set(CaptureRequest.CONTROL_AWB_MODE, awbList[awbIdx]);
        else b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO);
        android.graphics.RectF cr = cropDisp;
        if (cr != null && active != null) {
            // 화면(세로로 돌린 것) 기준 → 센서 기준 (뒤 카메라 90도)
            float sl = cr.top, st = 1f - cr.right, sr = cr.bottom, sb = 1f - cr.left;
            if (zoomRange != null && Build.VERSION.SDK_INT >= 30) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f);
            b.set(CaptureRequest.SCALER_CROP_REGION, new android.graphics.Rect(active.left + Math.round(sl * active.width()), active.top + Math.round(st * active.height()),
                    active.left + Math.round(sr * active.width()), active.top + Math.round(sb * active.height())));
            return;
        }
        float z = zoomRatio();
        if (zoomRange != null && Build.VERSION.SDK_INT >= 30) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, Math.max(zoomRange.getLower(), z));
        else if (active != null && maxDigital > 1f) {
            int cw = Math.round(active.width() / z), chh = Math.round(active.height() / z);
            int l = active.left + (active.width() - cw) / 2, t = active.top + (active.height() - chh) / 2;
            b.set(CaptureRequest.SCALER_CROP_REGION, new android.graphics.Rect(l, t, l + cw, t + chh));
        }
    }

    private void reapply() {
        h.post(() -> {
            CaptureRequest.Builder b = curB;
            CameraCaptureSession s = ses;
            if (b == null || s == null) return;
            try { applyCtl(b); s.setRepeatingRequest(b.build(), null, h); } catch (Exception ignored) { }
        });
    }

    @Override public int ctlGet(String k) {
        switch (k) {
            case "bright": return aeRange == null ? -1 : Math.round((aeComp - aeRange.getLower()) * 100f / (aeRange.getUpper() - aeRange.getLower()));
            case "wb": return awbList.length < 2 ? -1 : awbIdx < 0 ? 50 : Math.round(awbIdx * 100f / (awbList.length - 1));
            case "zoom": return (zoomRange == null && maxDigital <= 1f) ? -1 : zoomPct;
        }
        return -1;
    }

    @Override public void ctlSet(String k, int pct) {
        pct = Math.max(0, Math.min(100, pct));
        switch (k) {
            case "bright": if (aeRange == null) return; aeComp = aeRange.getLower() + Math.round((aeRange.getUpper() - aeRange.getLower()) * pct / 100f); break;
            case "wb": if (awbList.length < 2) return; awbIdx = Math.round(pct * (awbList.length - 1) / 100f); break;
            case "zoom": zoomPct = pct; break;
            default: return;
        }
        reapply();
    }

    @Override public void ctlAuto(String k) {
        switch (k) {
            case "bright": aeComp = 0; break;
            case "wb": awbIdx = -1; break;
            case "zoom": zoomPct = 0; break;
            default: return;
        }
        reapply();
    }
    @Override public boolean isOpen() { return latest != null; }
    @Override public boolean isRecording() { return recording; }
    @Override public int width() { return size == null ? 0 : (sensorRot % 180 == 0 ? size.getWidth() : size.getHeight()); }
    @Override public int height() { return size == null ? 0 : (sensorRot % 180 == 0 ? size.getHeight() : size.getWidth()); }

    @Override public void start() { h.post(this::open); }

    @SuppressLint("MissingPermission")
    private void open() {
        if (dev != null) return;
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            String id = null;
            for (String c : cm.getCameraIdList()) {
                Integer f = cm.getCameraCharacteristics(c).get(CameraCharacteristics.LENS_FACING);
                int want = external ? CameraCharacteristics.LENS_FACING_EXTERNAL : front ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
                if (f != null && f == want && id == null) id = c;
                // 같은 방향 카메라가 여러 개면, 4K 60을 허락하는 렌즈가 있는지 찾아본다
                if (f != null && f == want && !external) {
                    try {
                        StreamConfigurationMap m = cm.getCameraCharacteristics(c).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                        long d = m.getOutputMinFrameDuration(MediaRecorder.class, new Size(3840, 2160));
                        log.log("카메라 " + c + ": 4K 최고 " + (d > 0 ? Math.round(1e9 / d) : 0) + "fps");
                        if (d > 0 && d <= 16_700_000L && recMode != 1) { id = c; log.log("→ 카메라 " + c + " 가 4K 60을 허락해요. 이걸 쓸게요"); break; }
                    } catch (Throwable ignored) { }
                }
            }
            if (id == null && external) {
                log.log("시스템 방식: 안드로이드가 잡은 USB 카메라가 없어요 (이 폰은 시스템 USB 카메라를 지원하지 않거나, 웹캠이 아직 안 꽂혔어요)");
                listener.onState("이 폰이 이 웹캠을 시스템 방식으로 허용하지 않아요 (갤럭시는 일부 웹캠만 허용). '🔌 USB 웹캠'으로 써 주세요", false);
                return;
            }
            if (id == null) { listener.onState("폰 " + (front ? "앞" : "뒤") + " 카메라를 찾지 못했어요", false); return; }
            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            try { readCtl(ch); } catch (Exception ignored) { }
            int[] vs = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
            int[] os = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
            eisOk = false; oisOk = false; previewStabOk = false;
            if (vs != null) for (int m : vs) {
                if (m == CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) eisOk = true;
                if (android.os.Build.VERSION.SDK_INT >= 33 && m == CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) previewStabOk = true;
            }
            if (os != null) for (int m : os) if (m == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) oisOk = true;
            log.log("흔들림 보정 지원: 전자식(EIS) " + (eisOk ? "O" : "X") + " · 광학식(OIS) " + (oisOk ? "O" : "X") + (previewStabOk ? " · 미리보기 보정 O" : ""));
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorRot = so == null ? (external ? 0 : 90) : so;
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            size = pick(map.getOutputSizes(ImageFormat.YUV_420_888));
            pickRecording(ch, map);
            Size jp = null;
            Size[] jps = map.getOutputSizes(ImageFormat.JPEG);
            if (jps == null || jps.length == 0) jps = new Size[]{size};
            for (Size z : jps) if (jp == null || (long) z.getWidth() * z.getHeight() > (long) jp.getWidth() * jp.getHeight()) jp = z;
            jpegReader = ImageReader.newInstance(jp.getWidth(), jp.getHeight(), ImageFormat.JPEG, 2);
            jpegReader.setOnImageAvailableListener(r -> {
                Image img = r.acquireNextImage();
                if (img == null) return;
                try {
                    ByteBuffer b = img.getPlanes()[0].getBuffer();
                    byte[] j = new byte[b.remaining()];
                    b.get(j);
                    savePhoto(j);
                } finally { img.close(); }
            }, h);
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3);
            reader.setOnImageAvailableListener(r -> {
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null) return;
                    long now = System.currentTimeMillis();
                    if (now - lastGrab >= 250) { latest = toNv21(img); lastGrab = now; }
                } catch (Exception ignored) {
                } finally { if (img != null) img.close(); }
            }, h);
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    dev = d;
                    session(false);
                    listener.onState(external ? "🔌 USB 웹캠 (시스템 방식) " + size.getWidth() + "×" + size.getHeight() + " · 녹화 " + recLabel() : "📱 폰 " + (front ? "앞" : "뒤") + " 카메라 · 녹화 " + recLabel(), true);
                }
                @Override public void onDisconnected(CameraDevice d) { d.close(); dev = null; listener.onState("폰 카메라 연결이 끊겼어요", false); }
                @Override public void onError(CameraDevice d, int e) { d.close(); dev = null; listener.onState("폰 카메라 오류 " + e + " (다른 앱이 카메라를 쓰는 중일 수 있어요)", false); }
            }, h);
        } catch (Exception e) { listener.onState("폰 카메라 시작 실패: " + e.getMessage(), false); }
    }

    /** 화질 설정에 맞는 크기 (빠름 720p / 고화질 1080p / 최고 4K) */
    private Size pick(Size[] all) {
        int[][] want = {{1280, 720}, {1920, 1080}, {960, 540}};
        for (int[] w : want) for (Size s : all) if (s.getWidth() == w[0] && s.getHeight() == w[1]) return s;
        Size best = all[0];
        for (Size s : all) if ((long) s.getWidth() * s.getHeight() <= 1920L * 1080 && (long) s.getWidth() * s.getHeight() > (long) best.getWidth() * best.getHeight()) best = s;
        return best;
    }

    /** 녹화는 4K 60프레임 우선 → 4K 30 → 1080p 60 순서로, 이 폰이 되는 것 중 가장 좋은 것 */
    private void pickRecording(CameraCharacteristics ch, StreamConfigurationMap map) {
        Size[] all = map.getOutputSizes(MediaRecorder.class);
        android.util.Range<Integer>[] ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        boolean has60 = false;
        if (ranges != null) for (android.util.Range<Integer> r : ranges) if (r.getLower() == 60 && r.getUpper() == 60) { has60 = true; recRange = r; }
        if (!has60 && ranges != null) for (android.util.Range<Integer> r : ranges) if (r.getUpper() == 60) { has60 = true; recRange = r; }
        Size k4 = null, fhd = null;
        StringBuilder fr = new StringBuilder();
        if (ranges != null) for (android.util.Range<Integer> r : ranges) fr.append(r.getLower()).append('-').append(r.getUpper()).append(' ');
        log.log("이 카메라가 다른 앱에 허락한 프레임 범위: " + fr.toString().trim());
        for (Size z : all) {
            if (z.getWidth() == 3840 && z.getHeight() == 2160) k4 = z;
            if (z.getWidth() == 1920 && z.getHeight() == 1080) fhd = z;
        }
        if (k4 != null) { long d = map.getOutputMinFrameDuration(MediaRecorder.class, k4); log.log("4K 녹화 최고 속도(폰이 알려준 값): " + (d > 0 ? Math.round(1e9 / d) : 0) + "fps"); }
        if (recMode == 1 && fhd != null && has60) { recSize = fhd; recFps = 60; log.log("녹화: 1080p 60프레임"); return; }
        if (recMode == 2 && k4 != null && has60) { recSize = k4; recFps = 60; log.log("녹화: 4K 60프레임 시도 (실험) — 폰이 30으로만 찍을 수도 있어요. 저장된 영상의 프레임을 확인해 주세요"); return; }
        if (k4 != null && has60 && map.getOutputMinFrameDuration(MediaRecorder.class, k4) <= 16_700_000L) { recSize = k4; recFps = 60; }
        else if (k4 != null) { recSize = k4; recFps = 30; recRange = null; log.log("이 카메라는 4K 60프레임 녹화가 안 돼서 4K 30프레임으로 할게요"); }
        else if (fhd != null && has60 && map.getOutputMinFrameDuration(MediaRecorder.class, fhd) <= 16_700_000L) { recSize = fhd; recFps = 60; log.log("4K가 없어서 1080p 60프레임으로 할게요"); }
        else { recSize = fhd != null ? fhd : size; recFps = 30; recRange = null; }
    }

    private String recLabel() { return recSize == null ? "" : (recSize.getWidth() >= 3840 ? "4K" : recSize.getHeight() + "p") + " " + recFps + "fps"; }

    private boolean smallRec; // 자동 촬영 클립(드라이브용)은 작게

    /** 미리보기 + AI용 사진 (+ 녹화) 출력으로 세션 다시 만들기 */
    private void session(boolean withRecorder) {
        if (dev == null) return;
        try {
            if (ses != null) { try { ses.close(); } catch (Exception ignored) { } ses = null; }
            List<Surface> outs = new ArrayList<>();
            outs.add(reader.getSurface());
            if (preview != null && preview.isValid()) outs.add(preview);
            if (withRecorder && rec != null) outs.add(rec.getSurface());
            final boolean useJpeg = !withRecorder && jpegOk && jpegReader != null;
            if (useJpeg) outs.add(jpegReader.getSurface());
            dev.createCaptureSession(outs, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    ses = s;
                    try {
                        CaptureRequest.Builder b = dev.createCaptureRequest(withRecorder ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW);
                        for (Surface o : outs) if (!(useJpeg && o == jpegReader.getSurface())) b.addTarget(o);
                        if (withRecorder && !smallRec && recRange != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, recRange);
                        if (stab) {
                            if (oisOk) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON);
                            if (withRecorder && eisOk) b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON);
                            else if (!withRecorder && previewStabOk) b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION);
                        }
                        b.set(CaptureRequest.CONTROL_AF_MODE, withRecorder ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO : CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                        try { applyCtl(b); } catch (Exception ignored) { }
                        curB = b;
                        s.setRepeatingRequest(b.build(), null, h);
                        if (withRecorder && rec != null && !recording) {
                            rec.start();
                            recording = true;
                            log.log("🔴 폰 카메라 녹화 시작 (" + (smallRec ? "1080p 30fps 작게" : recLabel()) + ")");
                        }
                    } catch (Exception e) {
                        log.log("카메라 화면 시작 실패: " + e.getMessage());
                        if (withRecorder) finishRecording("녹화 시작 실패: " + e.getMessage());
                    }
                }
                @Override public void onConfigureFailed(CameraCaptureSession s) {
                    if (useJpeg) { jpegOk = false; log.log("고화질 사진 출력은 빼고 다시 설정할게요"); session(false); return; }
                    log.log("카메라 설정 실패");
                    if (withRecorder) finishRecording("이 화질로는 녹화가 안 돼요. 화질을 낮춰 보세요");
                }
            }, h);
        } catch (Exception e) { log.log("카메라 세션 실패: " + e.getMessage()); }
    }

    @Override public void setSurface(Surface s) { h.post(() -> { preview = s; if (dev != null) session(rec != null && recording); }); }

    @Override public void stop() {
        h.post(() -> {
            if (recording) stopRecInternal();
            try { if (ses != null) ses.close(); } catch (Exception ignored) { }
            try { if (dev != null) dev.close(); } catch (Exception ignored) { }
            try { if (reader != null) reader.close(); } catch (Exception ignored) { }
            try { if (jpegReader != null) jpegReader.close(); } catch (Exception ignored) { }
            jpegReader = null;
            ses = null; dev = null; reader = null; latest = null;
        });
    }

    // ---------- 사진 ----------
    @Override public byte[] snapshot() { return snapshot(88); }

    @Override public byte[] snapshot(int q) {
        byte[] nv = latest;
        Size sz = size;
        if (nv == null || sz == null) return null;
        try {
            YuvImage y = new YuvImage(nv, ImageFormat.NV21, sz.getWidth(), sz.getHeight(), null);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            y.compressToJpeg(new Rect(0, 0, sz.getWidth(), sz.getHeight()), q, bo);
            byte[] jpg = bo.toByteArray();
            if (sensorRot % 360 == 0) return jpg;
            Bitmap b = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
            Matrix m = new Matrix();
            m.postRotate(sensorRot);
            Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            r.compress(Bitmap.CompressFormat.JPEG, q, o);
            b.recycle(); r.recycle();
            return o.toByteArray();
        } catch (Exception e) { return null; }
    }

    @Override public byte[] snapshotForAi(int q) {
        byte[] full = snapshot(q);
        if (full == null || size == null || Math.max(size.getWidth(), size.getHeight()) <= 1400) return full;
        try {
            BitmapFactory.Options op = new BitmapFactory.Options();
            op.inSampleSize = Math.max(size.getWidth(), size.getHeight()) >= 3000 ? 3 : 2;
            Bitmap b = BitmapFactory.decodeByteArray(full, 0, full.length, op);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, q, bo);
            b.recycle();
            return bo.toByteArray();
        } catch (Exception e) { return full; }
    }

    /** 고화질 사진 (카메라 최대 해상도). 안 되면 미리보기 사진으로 */
    public void takePhoto(Cam.RecDone cb) {
        h.post(() -> {
            if (dev == null || ses == null || recording || !jpegOk || jpegReader == null) {
                byte[] j = snapshot(95);
                if (j == null) { cb.done(null, "카메라 화면이 아직 없어요"); return; }
                photoCb = cb; savePhoto(j); return;
            }
            try {
                photoCb = cb;
                CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                b.addTarget(jpegReader.getSurface());
                b.set(CaptureRequest.JPEG_ORIENTATION, sensorRot);
                b.set(CaptureRequest.JPEG_QUALITY, (byte) 95);
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                try { applyCtl(b); } catch (Exception ignored) { }
                ses.capture(b.build(), null, h);
            } catch (Exception e) { photoCb = null; cb.done(null, "사진 찍기 실패: " + e.getMessage()); }
        });
    }

    private void savePhoto(byte[] jpeg) {
        Cam.RecDone cb = photoCb;
        photoCb = null;
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "aicam_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.KOREA).format(new java.util.Date()) + ".jpg");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/AI캠");
            Uri u = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u != null) try (java.io.OutputStream o = ctx.getContentResolver().openOutputStream(u)) { o.write(jpeg); }
            log.log("📸 고화질 사진 저장 (" + jpeg.length / 1024 + "KB) → 갤러리 Pictures/AI캠");
            if (cb != null) cb.done(u, null);
        } catch (Exception e) { if (cb != null) cb.done(null, "사진 저장 실패: " + e.getMessage()); }
    }

    static byte[] toNv21(Image img) {
        int w = img.getWidth(), hh = img.getHeight();
        byte[] out = new byte[w * hh * 3 / 2];
        Image.Plane[] p = img.getPlanes();
        ByteBuffer y = p[0].getBuffer();
        int ys = p[0].getRowStride(), pos = 0;
        for (int r = 0; r < hh; r++) { y.position(r * ys); y.get(out, pos, w); pos += w; }
        ByteBuffer u = p[1].getBuffer(), v = p[2].getBuffer();
        int urs = p[1].getRowStride(), ups = p[1].getPixelStride(), vrs = p[2].getRowStride(), vps = p[2].getPixelStride();
        for (int r = 0; r < hh / 2; r++)
            for (int c = 0; c < w / 2; c++) {
                out[pos++] = v.get(r * vrs + c * vps);
                out[pos++] = u.get(r * urs + c * ups);
            }
        return out;
    }

    // ---------- 녹화 ----------
    @Override public void startRecording(Context c, String folder, String name, boolean audio, Cam.RecDone cb) { startRecording(c, folder, name, audio, 0, cb); }

    @Override public void startRecording(Context c, String folder, String name, boolean audio, int bitRate, Cam.RecDone cb) {
        h.post(() -> {
            if (dev == null || recording || rec != null) { cb.done(null, "카메라가 아직 준비 안 됐어요"); return; }
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Video.Media.DISPLAY_NAME, name + ".mp4");
                v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + folder);
                v.put(MediaStore.Video.Media.IS_PENDING, 1);
                recUri = ctx.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
                if (recUri == null) { cb.done(null, "저장할 곳을 만들지 못했어요"); return; }
                recFd = ctx.getContentResolver().openFileDescriptor(recUri, "w");
                rec = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(ctx) : new MediaRecorder();
                recBt = audio && MicPick.startBt(ctx);
                if (audio) rec.setAudioSource(recBt ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.MIC);
                if (audio) log.log("🎤 녹화 마이크: " + (recBt ? "블루투스" : MicPick.apply(ctx, rec)));
                rec.setVideoSource(MediaRecorder.VideoSource.SURFACE);
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                rec.setOutputFile(recFd.getFileDescriptor());
                smallRec = bitRate > 0;
                Size rs = smallRec ? (recSize != null && recSize.getWidth() > 1920 ? new Size(1920, 1080) : (recSize != null ? recSize : size)) : (recSize != null ? recSize : size);
                int fps = smallRec ? 30 : recFps;
                boolean hevc = !smallRec && rs.getWidth() >= 3840;
                rec.setVideoEncoder(hevc ? MediaRecorder.VideoEncoder.HEVC : MediaRecorder.VideoEncoder.H264);
                if (audio) { rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); rec.setAudioEncodingBitRate(128000); rec.setAudioSamplingRate(44100); }
                rec.setVideoSize(rs.getWidth(), rs.getHeight());
                rec.setVideoFrameRate(fps);
                int px = rs.getWidth() * rs.getHeight();
                rec.setVideoEncodingBitRate(bitRate > 0 ? bitRate : px >= 3840 * 2160 ? (fps >= 60 ? 60_000_000 : 40_000_000) : px >= 1920 * 1080 ? (fps >= 60 ? 24_000_000 : 16_000_000) : 8_000_000);
                rec.setOrientationHint(sensorRot);
                rec.prepare();
                recCb = cb;
                session(true); // 세션이 준비되면 녹화 시작
            } catch (Exception e) {
                cleanupRec(true);
                cb.done(null, "녹화 준비 실패: " + e.getMessage());
            }
        });
    }

    @Override public void stopRecording() { h.post(this::stopRecInternal); }

    private void stopRecInternal() {
        if (rec == null) return;
        String err = null;
        try { if (recording) rec.stop(); } catch (RuntimeException e) { err = "너무 짧아서 저장되지 않았어요"; }
        finishRecording(err);
        session(false);
    }

    private void finishRecording(String err) {
        boolean failed = err != null;
        Uri u = recUri;
        Cam.RecDone cb = recCb;
        cleanupRec(failed);
        if (!failed && u != null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Video.Media.IS_PENDING, 0);
            try { ctx.getContentResolver().update(u, v, null, null); } catch (Exception ignored) { }
        }
        if (cb != null) cb.done(failed ? null : u, err);
    }

    private boolean recBt;

    private void cleanupRec(boolean deleteFile) {
        recording = false;
        if (recBt) { MicPick.stopBt(ctx); recBt = false; }
        try { if (rec != null) rec.release(); } catch (Exception ignored) { }
        try { if (recFd != null) recFd.close(); } catch (Exception ignored) { }
        if (deleteFile && recUri != null) { try { ctx.getContentResolver().delete(recUri, null, null); } catch (Exception ignored) { } }
        rec = null; recFd = null; recUri = null; recCb = null;
    }
}
