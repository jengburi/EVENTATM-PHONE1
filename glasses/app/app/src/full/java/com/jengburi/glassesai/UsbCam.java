package com.jengburi.glassesai;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.YuvImage;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.HandlerThread;

import com.serenegiant.usb.IFrameCallback;
import com.serenegiant.usb.Size;
import com.serenegiant.usb.USBMonitor;
import com.serenegiant.usb.UVCCamera;
import com.serenegiant.usb.UVCParam;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * USB(OTG) 카메라 — 내시경 카메라, USB 웹캠 등 UVC 카메라에서 사진 한 장을 찍어 JPEG 로 돌려준다.
 */
public class UsbCam {

    /** 꽂혀 있는 UVC(영상) 장치 찾기 */
    static UsbDevice find(Context ctx) {
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) return null;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (d.getDeviceClass() == 14) return d;
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                UsbInterface it = d.getInterface(i);
                if (it.getInterfaceClass() == 14) return d; // 14 = 비디오
            }
            if (d.getDeviceClass() == 239) return d; // 복합 장치(대부분의 웹캠)
        }
        return null;
    }

    public static boolean connected(Context ctx) { return find(ctx) != null || externalId(ctx) != null; }

    /** 휴대폰이 USB 카메라를 '외부 카메라'로 잡아 준 경우 그 번호 */
    static String externalId(Context ctx) {
        try {
            android.hardware.camera2.CameraManager cm = (android.hardware.camera2.CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                Integer f = cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING);
                if (f != null && f == android.hardware.camera2.CameraCharacteristics.LENS_FACING_EXTERNAL) return id;
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** 방법 1: 휴대폰 기본 카메라 기능(Camera2)으로 외부 카메라 찍기 */
    @android.annotation.SuppressLint("MissingPermission")
    static byte[] captureCamera2(Context ctx, String id, GlassesBle.Log log) throws Exception {
        android.hardware.camera2.CameraManager cm = (android.hardware.camera2.CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        android.hardware.camera2.params.StreamConfigurationMap map = cm.getCameraCharacteristics(id)
                .get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        android.util.Size best = null;
        for (android.util.Size z : map.getOutputSizes(ImageFormat.JPEG)) {
            if ((long) z.getWidth() * z.getHeight() > 1920L * 1080) continue;
            if (best == null || z.getWidth() * z.getHeight() > best.getWidth() * best.getHeight()) best = z;
        }
        if (best == null) best = map.getOutputSizes(ImageFormat.JPEG)[0];
        log.log("USB 카메라(외부 카메라): " + best.getWidth() + "×" + best.getHeight());
        HandlerThread ht = new HandlerThread("cam2");
        ht.start();
        Handler h = new Handler(ht.getLooper());
        android.media.ImageReader reader = android.media.ImageReader.newInstance(best.getWidth(), best.getHeight(), ImageFormat.JPEG, 3);
        CountDownLatch done = new CountDownLatch(1);
        final byte[][] out = {null};
        final String[] err = {null};
        final android.hardware.camera2.CameraDevice[] dev = {null};
        final int[] n = {0};
        reader.setOnImageAvailableListener(r -> {
            android.media.Image img = r.acquireLatestImage();
            if (img == null) return;
            try {
                if (out[0] == null && ++n[0] >= 8) { // 밝기·초점 맞출 시간
                    ByteBuffer b = img.getPlanes()[0].getBuffer();
                    byte[] j = new byte[b.remaining()];
                    b.get(j);
                    out[0] = j;
                    done.countDown();
                }
            } finally { img.close(); }
        }, h);
        try {
            cm.openCamera(id, new android.hardware.camera2.CameraDevice.StateCallback() {
                @Override public void onOpened(android.hardware.camera2.CameraDevice d) {
                    dev[0] = d;
                    try {
                        d.createCaptureSession(java.util.Collections.singletonList(reader.getSurface()),
                                new android.hardware.camera2.CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(android.hardware.camera2.CameraCaptureSession ses) {
                                        try {
                                            android.hardware.camera2.CaptureRequest.Builder rb = d.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_PREVIEW);
                                            rb.addTarget(reader.getSurface());
                                            ses.setRepeatingRequest(rb.build(), null, h);
                                        } catch (Exception e) { err[0] = e.getMessage(); done.countDown(); }
                                    }
                                    @Override public void onConfigureFailed(android.hardware.camera2.CameraCaptureSession ses) { err[0] = "카메라 설정 실패"; done.countDown(); }
                                }, h);
                    } catch (Exception e) { err[0] = e.getMessage(); done.countDown(); }
                }
                @Override public void onDisconnected(android.hardware.camera2.CameraDevice d) { err[0] = "카메라 연결 끊김"; done.countDown(); }
                @Override public void onError(android.hardware.camera2.CameraDevice d, int e) { err[0] = "카메라 오류 " + e; done.countDown(); }
            }, h);
            if (!done.await(12, TimeUnit.SECONDS)) throw new Exception("외부 카메라에서 사진이 오지 않아요");
            if (out[0] == null) throw new Exception(err[0] != null ? err[0] : "외부 카메라 사진 실패");
            return out[0];
        } finally {
            try { if (dev[0] != null) dev[0].close(); } catch (Exception ignored) { }
            reader.close();
            ht.quitSafely();
        }
    }

    /** 사진 한 장 찍기 (처음 몇 장은 밝기 조절 때문에 버림) */
    public static byte[] capture(Context ctx, GlassesBle.Log log) throws Exception {
        // 인스타360 같은 'bulk 방식' 고급 웹캠은 라이브러리로는 화면이 안 와서, 직접 연결 방식으로 찍는다 (쟁부리 AI 캠과 같은 방식)
        UsbDevice bd = find(ctx);
        if (bd != null && UsbDirect.hasBulkVideo(bd)) {
            try { return captureDirect(ctx, bd, log); }
            catch (Exception e) { log.log("직접 연결 실패: " + e.getMessage() + " → 다른 방식 시도"); }
        }
        String ext = externalId(ctx);
        if (ext != null) {
            try { return captureCamera2(ctx, ext, log); }
            catch (Exception e) { log.log("외부 카메라 방식 실패: " + e.getMessage() + " → 직접 연결로 다시 시도"); }
        }
        try { return captureHelper(ctx, log); }
        catch (Exception e) { log.log("USB 방법2 실패: " + e.getMessage() + " → 방법3 시도"); }
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try { return captureUvc(ctx, log, attempt == 1); }
            catch (Exception e) { last = e; log.log("USB 직접 연결 실패: " + e.getMessage() + (attempt == 0 ? " → 작은 화면으로 다시 시도" : "")); }
        }
        throw last;
    }

    /** 방법 0: bulk 방식 웹캠을 안드로이드 USB 기능으로 직접 (권한 없으면 먼저 물어봄) */
    static byte[] captureDirect(Context ctx, UsbDevice d, GlassesBle.Log log) throws Exception {
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (!um.hasPermission(d)) {
            final String ACTION = ctx.getPackageName() + ".USB_PERM";
            CountDownLatch ok = new CountDownLatch(1);
            android.content.BroadcastReceiver br = new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context c, android.content.Intent i) { ok.countDown(); }
            };
            if (android.os.Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(br, new android.content.IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED);
            else ctx.registerReceiver(br, new android.content.IntentFilter(ACTION));
            try {
                android.content.Intent it = new android.content.Intent(ACTION).setPackage(ctx.getPackageName());
                android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 0, it, android.app.PendingIntent.FLAG_MUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
                um.requestPermission(d, pi);
                log.log("USB 웹캠 사용을 허용해 주세요");
                ok.await(30, TimeUnit.SECONDS);
            } finally { try { ctx.unregisterReceiver(br); } catch (Exception ignored) { } }
            if (!um.hasPermission(d)) throw new Exception("USB 웹캠 사용을 허용하지 않았어요");
        }
        final String[] st = {null};
        UsbDirect x = new UsbDirect(ctx, d, log, (s, good) -> st[0] = s);
        x.start(1920, 1080);
        try {
            long t0 = System.currentTimeMillis(), tFirst = 0;
            while (System.currentTimeMillis() - t0 < 12000) {
                Thread.sleep(100);
                byte[] j = x.jpeg;
                if (j != null && tFirst == 0) tFirst = System.currentTimeMillis();
                // 밝기 맞추기를 위해 첫 화면 뒤 1초 기다렸다가 찍기
                if (j != null && tFirst > 0 && System.currentTimeMillis() - tFirst > 1000) {
                    log.log("USB 웹캠(직접 연결) 사진 " + x.w + "×" + x.h);
                    return j;
                }
            }
            throw new Exception(st[0] != null ? st[0] : "화면이 안 와요");
        } finally { x.stop(); }
    }

    /** 방법 2: 라이브러리의 카메라 도우미 (예제 앱과 같은 방식, 화면 처리 포함) */
    static byte[] captureHelper(Context ctx, GlassesBle.Log log) throws Exception {
        HandlerThread ht = new HandlerThread("usbcam-helper");
        ht.start();
        Handler h = new Handler(ht.getLooper());
        CountDownLatch done = new CountDownLatch(1);
        final byte[][] out = {null};
        final byte[][] latest = {null};
        final String[] err = {null};
        final int[] dims = {640, 480};
        final int[] n = {0};
        final boolean[] selected = {false};
        final com.herohan.uvcapp.CameraHelper[] helper = {null};
        try {
            h.post(() -> {
                try {
                    com.herohan.uvcapp.CameraHelper hp = new com.herohan.uvcapp.CameraHelper();
                    helper[0] = hp;
                    hp.setStateCallback(new com.herohan.uvcapp.ICameraHelper.StateCallback() {
                        @Override public void onAttach(UsbDevice d) { if (!selected[0]) { selected[0] = true; hp.selectDevice(d); } }
                        @Override public void onDeviceOpen(UsbDevice d, boolean first) {
                            UVCParam prm = new UVCParam();
                            try { prm.setQuirks(UVCCamera.getRecommendedPlatformQuirks()); } catch (Throwable ignored) { }
                            hp.openCamera(prm);
                        }
                        @Override public void onCameraOpen(UsbDevice d) {
                            try {
                                Size ps = hp.getPreviewSize();
                                if (ps != null) { dims[0] = ps.width; dims[1] = ps.height; }
                                log.log("USB 방법2: 카메라 열림 " + dims[0] + "×" + dims[1]);
                                hp.setFrameCallback(frame -> {
                                    if (out[0] != null) return;
                                    byte[] nv = new byte[frame.remaining()];
                                    frame.get(nv);
                                    latest[0] = nv;
                                    fixDims(dims, nv.length);
                                    if (++n[0] == 1) log.log("USB 카메라 영상 들어옴");
                                    if (n[0] >= 10) { out[0] = toJpeg(nv, dims); done.countDown(); }
                                }, UVCCamera.PIXEL_FORMAT_NV21);
                                hp.startPreview();
                                // 영상 콜백이 안 오면 라이브러리 사진 찍기로
                                h.postDelayed(() -> {
                                    if (out[0] != null || latest[0] != null) return;
                                    log.log("USB 방법2: 사진 찍기 기능으로 시도");
                                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                                    hp.takePicture(new com.herohan.uvcapp.IImageCapture.OutputFileOptions.Builder(bo).build(),
                                            new com.herohan.uvcapp.IImageCapture.OnImageCaptureCallback() {
                                                @Override public void onImageSaved(com.herohan.uvcapp.IImageCapture.OutputFileResults r) {
                                                    if (out[0] == null && bo.size() > 0) { out[0] = bo.toByteArray(); done.countDown(); }
                                                }
                                                @Override public void onError(int code, String msg, Throwable t) { err[0] = "사진 찍기 실패: " + msg; }
                                            });
                                }, 3000);
                            } catch (Exception e) { err[0] = e.getMessage(); done.countDown(); }
                        }
                        @Override public void onCameraClose(UsbDevice d) { }
                        @Override public void onDeviceClose(UsbDevice d) { }
                        @Override public void onDetach(UsbDevice d) { err[0] = "USB 카메라가 빠졌어요"; done.countDown(); }
                        @Override public void onCancel(UsbDevice d) { err[0] = "USB 카메라 사용을 허용하지 않았어요"; done.countDown(); }
                        @Override public void onError(UsbDevice d, com.herohan.uvcapp.CameraException e) { err[0] = "카메라 오류 " + e.getCode(); done.countDown(); }
                    });
                    // 이미 꽂혀 있는 경우 직접 고르기
                    h.postDelayed(() -> {
                        if (selected[0]) return;
                        List<UsbDevice> l = hp.getDeviceList();
                        if (l != null && !l.isEmpty()) { selected[0] = true; hp.selectDevice(l.get(0)); }
                        else { err[0] = "도우미가 USB 카메라를 못 찾았어요"; done.countDown(); }
                    }, 800);
                } catch (Throwable e) { err[0] = String.valueOf(e.getMessage()); done.countDown(); }
            });
            if (!done.await(12, TimeUnit.SECONDS)) {
                if (latest[0] != null) { log.log("USB 카메라: 마지막으로 받은 장면을 사용"); return toJpeg(latest[0], dims); }
                throw new Exception(err[0] != null ? err[0] : "영상이 오지 않아요 (시간 초과)");
            }
            if (out[0] == null) throw new Exception(err[0] != null ? err[0] : "사진을 못 받았어요");
            return out[0];
        } finally {
            CountDownLatch closed = new CountDownLatch(1);
            h.post(() -> {
                try { if (helper[0] != null) { helper[0].setFrameCallback(null, 0); helper[0].stopPreview(); helper[0].closeCamera(); helper[0].release(); } } catch (Throwable ignored) { }
                closed.countDown();
            });
            closed.await(3, TimeUnit.SECONDS);
            ht.quitSafely();
        }
    }

    static byte[] toJpeg(byte[] nv21, int[] d) {
        YuvImage y = new YuvImage(nv21, ImageFormat.NV21, d[0], d[1], null);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        y.compressToJpeg(new Rect(0, 0, d[0], d[1]), 90, bo);
        return bo.toByteArray();
    }

    /** 방법 3: USB로 직접 연결 (UVC) */
    static byte[] captureUvc(Context ctx, GlassesBle.Log log, boolean small) throws Exception {
        UsbDevice dev = find(ctx);
        if (dev == null) throw new Exception("USB 카메라가 꽂혀 있지 않아요. 내시경·웹캠을 휴대폰에 꽂아 주세요");
        HandlerThread ht = new HandlerThread("usbcam");
        ht.start();
        Handler h = new Handler(ht.getLooper());
        CountDownLatch done = new CountDownLatch(1);
        final byte[][] out = {null};
        final String[] err = {null};
        final UVCCamera[] cam = {null};
        final SurfaceTexture[] tex = {null};
        final android.media.ImageReader[] sink = {null};
        final byte[][] latest = {null};
        final int[] dims = {640, 480};
        final USBMonitor[] mon = {null};

        USBMonitor.OnDeviceConnectListener l = new USBMonitor.OnDeviceConnectListener() {
            @Override public void onAttach(UsbDevice d) { }
            @Override public void onDetach(UsbDevice d) { }
            @Override public void onCancel(UsbDevice d) { err[0] = "USB 카메라 사용을 허용하지 않았어요"; done.countDown(); }
            @Override public void onDeviceClose(UsbDevice d, USBMonitor.UsbControlBlock b) { }
            @Override public void onDeviceOpen(UsbDevice d, USBMonitor.UsbControlBlock block, boolean createNew) {
                try {
                    // 휴대폰이 먼저 잡고 있으면(-6) 강제로 넘겨받기
                    for (int i = 0; i < d.getInterfaceCount(); i++) {
                        UsbInterface it = d.getInterface(i);
                        if (it.getInterfaceClass() == 14) {
                            try { block.claimInterface(it, true); block.releaseInterface(it); } catch (Exception ignored) { }
                        }
                    }
                    UVCParam prm = new UVCParam();
                    try { prm.setQuirks(UVCCamera.getRecommendedPlatformQuirks()); } catch (Throwable ignored) { }
                    UVCCamera c = new UVCCamera(prm);
                    cam[0] = c;
                    int r = c.open(block);
                    if (r != 0) throw new Exception(r == -6 ? "다른 앱이 USB 카메라를 쓰고 있어요. 웹캠 앱을 완전히 끄고 카메라를 뺐다 다시 꽂아 주세요" : "카메라 열기 실패 (" + r + ")");
                    boolean set = false;
                    int[][] tries = small ? new int[][]{{640, 480}, {320, 240}} : new int[][]{{1280, 720}, {640, 480}};
                    for (int[] t : tries) {
                        try { c.setPreviewSize(t[0], t[1], UVCCamera.FRAME_FORMAT_MJPEG); set = true; break; } catch (Exception ignored) { }
                    }
                    if (!set) {
                        Size s = pick(c.getSupportedSizeList());
                        if (s != null) c.setPreviewSize(s);
                    }
                    Size ps = c.getPreviewSize();
                    final int w = ps != null ? ps.width : 640, hgt = ps != null ? ps.height : 480;
                    dims[0] = w; dims[1] = hgt;
                    log.log("USB 카메라: " + w + "×" + hgt + (small ? " (작게)" : ""));
                    // 화면 대신 영상을 받아서 바로 버려 주는 곳 (안 그러면 몇 장 뒤 멈춤)
                    try {
                        sink[0] = android.media.ImageReader.newInstance(w, hgt, android.graphics.PixelFormat.RGBA_8888, 3);
                        sink[0].setOnImageAvailableListener(ir -> {
                            try { android.media.Image im = ir.acquireLatestImage(); if (im != null) im.close(); } catch (Throwable ignored) { }
                        }, h);
                        c.setPreviewDisplay(sink[0].getSurface());
                    } catch (Throwable t) {
                        tex[0] = new SurfaceTexture(0);
                        tex[0].setDefaultBufferSize(w, hgt);
                        c.setPreviewTexture(tex[0]);
                    }
                    final int[] n = {0};
                    c.setFrameCallback(new IFrameCallback() {
                        @Override public void onFrame(ByteBuffer frame) {
                            if (out[0] != null) return;
                            byte[] nv21 = new byte[frame.remaining()];
                            frame.get(nv21);
                            latest[0] = nv21;
                            fixDims(dims, nv21.length);
                            if (++n[0] == 1) log.log("USB 카메라 영상 들어옴");
                            if (n[0] < 10) return; // 밝기 맞출 시간
                            try {
                                YuvImage y = new YuvImage(nv21, ImageFormat.NV21, dims[0], dims[1], null);
                                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                                y.compressToJpeg(new Rect(0, 0, dims[0], dims[1]), 90, bo);
                                out[0] = bo.toByteArray();
                            } catch (Exception e) { err[0] = "사진 변환 실패: " + e.getMessage(); }
                            done.countDown();
                        }
                    }, UVCCamera.PIXEL_FORMAT_NV21);
                    c.startPreview();
                } catch (Exception e) {
                    err[0] = e.getMessage();
                    done.countDown();
                }
            }
        };
        try {
            h.post(() -> {
                try {
                    mon[0] = new USBMonitor(ctx, l, h);
                    mon[0].register();
                    if (!mon[0].hasPermission(dev)) log.log("USB 카메라 사용 허용 창이 뜨면 '확인'을 눌러 주세요");
                    mon[0].requestPermission(dev);
                } catch (Exception e) { err[0] = e.getMessage(); done.countDown(); }
            });
            if (!done.await(8, TimeUnit.SECONDS)) {
                // 몇 장 받다가 멈췄으면 마지막으로 받은 장면을 사진으로
                byte[] last = latest[0];
                if (last == null) throw new Exception("USB 카메라에서 영상이 하나도 오지 않아요 (시간 초과)");
                YuvImage y = new YuvImage(last, ImageFormat.NV21, dims[0], dims[1], null);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                y.compressToJpeg(new Rect(0, 0, dims[0], dims[1]), 90, bo);
                log.log("USB 카메라: 마지막으로 받은 장면을 사용");
                return bo.toByteArray();
            }
            if (out[0] == null) throw new Exception(err[0] != null ? err[0] : "USB 카메라 사진을 못 받았어요");
            return out[0];
        } finally {
            CountDownLatch closed = new CountDownLatch(1);
            h.post(() -> {
                try { if (cam[0] != null) { cam[0].setFrameCallback(null, 0); cam[0].stopPreview(); cam[0].close(); cam[0].destroy(); } } catch (Exception ignored) { }
                try { if (tex[0] != null) tex[0].release(); } catch (Exception ignored) { }
                try { if (sink[0] != null) sink[0].close(); } catch (Exception ignored) { }
                try { if (mon[0] != null) { mon[0].unregister(); mon[0].destroy(); } } catch (Exception ignored) { }
                closed.countDown();
            });
            closed.await(3, TimeUnit.SECONDS);
            ht.quitSafely();
        }
    }

    /** 실제로 들어온 영상 크기에 맞추기 (NV21 = 가로×세로×1.5) */
    static void fixDims(int[] d, int len) {
        if (d[0] * d[1] * 3 / 2 == len) return;
        int[][] c = {{1920, 1080}, {1280, 720}, {1280, 960}, {1024, 768}, {800, 600}, {640, 480}, {640, 360}, {352, 288}, {320, 240}, {2560, 1440}};
        for (int[] x : c) if (x[0] * x[1] * 3 / 2 == len) { d[0] = x[0]; d[1] = x[1]; return; }
    }

    /** 1280×720 이하에서 가장 큰 크기 (MJPEG 우선) */
    static Size pick(List<Size> list) {
        if (list == null || list.isEmpty()) return null;
        Size best = null;
        for (Size s : list) {
            if (s.width * s.height > 1280 * 720) continue;
            if (best == null || s.width * s.height > best.width * best.height
                    || (s.width * s.height == best.width * best.height && s.type == UVCCamera.UVC_VS_FRAME_MJPEG)) best = s;
        }
        return best != null ? best : list.get(0);
    }
}
