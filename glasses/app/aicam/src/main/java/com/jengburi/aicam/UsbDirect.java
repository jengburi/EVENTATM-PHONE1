package com.jengburi.aicam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 직접 연결 방식: 웹캠 라이브러리를 거치지 않고 안드로이드 USB 기능으로 웹캠과 바로 대화한다.
 * DJI 포켓, 인스타360 같은 고급 웹캠은 영상을 'bulk(대량 전송)' 방식이나 최신 UVC 1.5 규격으로 보내는데,
 * 일반 웹캠 라이브러리가 이 방식을 잘 못 받는 경우를 위한 대안.
 */
public class UsbDirect {
    public interface State { void onState(String s, boolean ok); }

    private final UsbManager um;
    private final Context ctxRef;
    private final UsbDevice dev;
    private final LogSink log;
    private final State state;
    private volatile boolean running;
    private Thread th;
    private UsbDeviceConnection conn;
    // 화면 조절용: 제어 인터페이스 번호, 처리 장치(PU)·카메라 단자(CT) 번호
    private volatile int vcIf = -1, puId = -1, ctId = -1;
    private final java.util.Map<String, int[]> ctlRange = new java.util.HashMap<>();
    private volatile Surface surface;
    public volatile byte[] jpeg;
    public volatile int w, h;
    private long frames;

    public UsbDirect(Context ctx, UsbDevice dev, LogSink log, State state) {
        this.um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        this.ctxRef = ctx.getApplicationContext();
        this.dev = dev;
        this.log = log;
        this.state = state;
    }

    public void setSurface(Surface s) { surface = s; }
    public boolean hasFrame() { return jpeg != null; }

    // ================= 화면 조절 (UVC 표준 제어) =================
    /** {장치(1=PU, 2=CT), 선택자, 길이, 자동 선택자(없으면 0)} */
    private static int[] ctlDef(String k) {
        switch (k) {
            case "bright": return new int[]{1, 0x02, 2, 0};
            case "contrast": return new int[]{1, 0x03, 2, 0};
            case "sat": return new int[]{1, 0x07, 2, 0};
            case "sharp": return new int[]{1, 0x08, 2, 0};
            case "wb": return new int[]{1, 0x0A, 2, 0x0B};
            case "zoom": return new int[]{2, 0x0B, 2, 0};
        }
        return null;
    }

    private int xfer(boolean get, int req, int[] d, int sel, byte[] buf, int len) {
        UsbDeviceConnection c = conn;
        int unit = d[0] == 1 ? puId : ctId;
        if (c == null || vcIf < 0 || unit < 0) return -1;
        return c.controlTransfer(get ? 0xA1 : 0x21, req, sel << 8, (unit << 8) | vcIf, buf, len, 500);
    }

    private int getVal(int req, int[] d) {
        byte[] b = new byte[d[2]];
        if (xfer(true, req, d, d[1], b, d[2]) != d[2]) return Integer.MIN_VALUE;
        return d[2] == 1 ? (b[0] & 0xff) : (short) ((b[0] & 0xff) | (b[1] & 0xff) << 8);
    }

    /** {최소, 최대, 기본} 또는 null (지원 안 함) */
    private synchronized int[] range(String k) {
        if (ctlRange.containsKey(k)) return ctlRange.get(k);
        int[] d = ctlDef(k), r = null;
        if (d != null) {
            int mn = getVal(0x82, d), mx = getVal(0x83, d), df = getVal(0x87, d);
            if (mn != Integer.MIN_VALUE && mx != Integer.MIN_VALUE && mx > mn) r = new int[]{mn, mx, df == Integer.MIN_VALUE ? mn : df};
        }
        ctlRange.put(k, r);
        return r;
    }

    public int ctlGet(String k) {
        try {
            int[] r = range(k);
            if (r == null) return -1;
            int v = getVal(0x81, ctlDef(k));
            if (v == Integer.MIN_VALUE) v = r[2];
            return Math.max(0, Math.min(100, Math.round((v - r[0]) * 100f / (r[1] - r[0]))));
        } catch (Exception e) { return -1; }
    }

    public void ctlSet(String k, int pct) {
        try {
            int[] r = range(k), d = ctlDef(k);
            if (r == null) return;
            if (d[3] != 0) xfer(false, 0x01, d, d[3], new byte[]{0}, 1); // 자동 끄기
            int v = r[0] + Math.round((r[1] - r[0]) * Math.max(0, Math.min(100, pct)) / 100f);
            xfer(false, 0x01, d, d[1], new byte[]{(byte) v, (byte) (v >> 8)}, 2);
        } catch (Exception ignored) { }
    }

    public void ctlAuto(String k) {
        try {
            int[] r = range(k), d = ctlDef(k);
            if (d != null && d[3] != 0) { xfer(false, 0x01, d, d[3], new byte[]{1}, 1); return; }
            if (r == null) return;
            xfer(false, 0x01, d, d[1], new byte[]{(byte) r[2], (byte) (r[2] >> 8)}, 2);
        } catch (Exception ignored) { }
    }

    /** 진단용: 웹캠이 영상을 어떤 방식으로 보내는지 */
    public static String describe(UsbDevice d) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() != 14) continue;
            sb.append("[IF").append(f.getId()).append(" alt").append(f.getAlternateSetting()).append(f.getInterfaceSubclass() == 1 ? " 제어" : f.getInterfaceSubclass() == 2 ? " 영상" : " ?");
            for (int e = 0; e < f.getEndpointCount(); e++) {
                UsbEndpoint ep = f.getEndpoint(e);
                if (ep.getDirection() != UsbConstants.USB_DIR_IN) continue;
                int t = ep.getType();
                sb.append(' ').append(t == UsbConstants.USB_ENDPOINT_XFER_BULK ? "bulk" : t == UsbConstants.USB_ENDPOINT_XFER_ISOC ? "iso" : t == UsbConstants.USB_ENDPOINT_XFER_INT ? "int" : "ctl").append(ep.getMaxPacketSize());
            }
            sb.append("] ");
        }
        return sb.toString().trim();
    }

    /** 영상 인터페이스에 bulk 입력 통로가 있는지 (있으면 직접 연결 방식으로 받을 수 있음) */
    public static boolean hasBulkVideo(UsbDevice d) { return findBulk(d) != null; }

    private static UsbInterface findBulk(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() != 14 || f.getInterfaceSubclass() != 2) continue;
            for (int e = 0; e < f.getEndpointCount(); e++) {
                UsbEndpoint ep = f.getEndpoint(e);
                if (ep.getDirection() == UsbConstants.USB_DIR_IN && ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) return f;
            }
        }
        return null;
    }

    public void start(int wantW, int wantH) {
        if (running) return;
        running = true;
        th = new Thread(() -> {
            try { run(wantW, wantH); }
            catch (Throwable t) { log.log("직접 연결 오류: " + t); state.onState("직접 연결 실패: " + t.getMessage(), false); }
            finally { close(); }
        }, "usb-direct");
        th.start();
    }

    public void stop() {
        if (recording) stopRecording();
        running = false;
        if (th != null) try { th.join(1500); } catch (InterruptedException ignored) { }
    }

    private void close() {
        try { if (conn != null) conn.close(); } catch (Throwable ignored) { }
        conn = null;
    }

    private static class Frame { int fmt, idx, w, h, interval; }

    private void run(int wantW, int wantH) throws Exception {
        if (!um.hasPermission(dev)) { state.onState("웹캠 사용 허용이 필요해요 (다시 꽂아 주세요)", false); return; }
        UsbInterface vs = findBulk(dev);
        if (vs == null) { state.onState("이 웹캠은 직접 연결 방식을 지원하지 않아요", false); return; }
        UsbInterface vc = null;
        for (int i = 0; i < dev.getInterfaceCount(); i++) { UsbInterface f = dev.getInterface(i); if (f.getInterfaceClass() == 14 && f.getInterfaceSubclass() == 1) { vc = f; break; } }
        UsbEndpoint ep = null;
        for (int e = 0; e < vs.getEndpointCount(); e++) { UsbEndpoint x = vs.getEndpoint(e); if (x.getDirection() == UsbConstants.USB_DIR_IN && x.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) ep = x; }

        conn = um.openDevice(dev);
        if (conn == null) { state.onState("웹캠을 열 수 없어요 (다른 앱이 쓰는 중?)", false); return; }
        boolean c1 = vc == null || conn.claimInterface(vc, true);
        vcIf = vc == null ? -1 : vc.getId();
        ctlRange.clear();
        boolean c2 = conn.claimInterface(vs, true);
        log.log("직접 연결: 인터페이스 잡기 제어=" + c1 + " 영상=" + c2 + ", 통로 0x" + Integer.toHexString(ep.getAddress()) + " 묶음크기 " + ep.getMaxPacketSize());
        clearHalt(ep);

        // ---- 설명서(디스크립터) 읽기: UVC 버전, MJPEG 화면 크기 목록 ----
        byte[] raw = conn.getRawDescriptors();
        int bcd = 0x0100, curClass = -1, curSub = -1, curIf = -1, mjpegFmt = -1, curFmtType = -1;
        List<Frame> list = new ArrayList<>();
        StringBuilder fl = new StringBuilder();
        for (int i = 0; raw != null && i + 1 < raw.length; ) {
            int len = raw[i] & 0xff, type = raw[i + 1] & 0xff;
            if (len < 2 || i + len > raw.length) break;
            if (type == 4 && len >= 9) { curIf = raw[i + 2] & 0xff; curClass = raw[i + 5] & 0xff; curSub = raw[i + 6] & 0xff; }
            else if (type == 0x24 && curClass == 14 && len >= 3) {
                int sub = raw[i + 2] & 0xff;
                if (curSub == 1 && sub == 0x05 && len >= 4) puId = raw[i + 3] & 0xff;
                if (curSub == 1 && sub == 0x02 && len >= 6 && ((raw[i + 4] & 0xff) | (raw[i + 5] & 0xff) << 8) == 0x0201) ctId = raw[i + 3] & 0xff;
                if (curSub == 1 && sub == 0x01 && len >= 5) bcd = (raw[i + 3] & 0xff) | (raw[i + 4] & 0xff) << 8;
                if (curSub == 2 && curIf == vs.getId()) {
                    if (sub == 0x06 || sub == 0x04 || sub == 0x10) { curFmtType = sub; if (sub == 0x06) mjpegFmt = raw[i + 3] & 0xff; }
                    if (sub == 0x07 && curFmtType == 0x06 && len >= 26) {
                        Frame f = new Frame();
                        f.fmt = mjpegFmt; f.idx = raw[i + 3] & 0xff;
                        f.w = (raw[i + 5] & 0xff) | (raw[i + 6] & 0xff) << 8;
                        f.h = (raw[i + 7] & 0xff) | (raw[i + 8] & 0xff) << 8;
                        f.interval = le32(raw, i + 21);
                        list.add(f);
                        fl.append(f.w).append('x').append(f.h).append(' ');
                    }
                }
            }
            i += len;
        }
        log.log("직접 연결: UVC " + Integer.toHexString(bcd >> 8) + "." + String.format("%02x", bcd & 0xff) + ", MJPEG 크기: " + fl);
        if (list.isEmpty()) { state.onState("직접 연결: MJPEG 형식을 찾지 못했어요", false); return; }
        Frame pick = null;
        for (Frame f : list) if (f.w == wantW && f.h == wantH) pick = f;
        if (pick == null) for (Frame f : list) if (f.w <= wantW && (pick == null || f.w * f.h > pick.w * pick.h)) pick = f;
        if (pick == null) pick = list.get(0);

        // ---- 영상 조건 맞추기 (Probe → Commit) ----
        int plen = bcd >= 0x0150 ? 48 : bcd >= 0x0110 ? 34 : 26;
        byte[] p = new byte[plen];
        p[0] = 1; p[2] = (byte) pick.fmt; p[3] = (byte) pick.idx; put32(p, 4, pick.interval);
        int vsId = vs.getId();
        int r1 = conn.controlTransfer(0x21, 0x01, 0x0100, vsId, p, plen, 1000);
        byte[] got = new byte[plen];
        int r2 = conn.controlTransfer(0xA1, 0x81, 0x0100, vsId, got, plen, 1000);
        if (r2 < 26) { // 짧게 대답하는 장치는 26 바이트로 다시
            plen = 26; p = java.util.Arrays.copyOf(p, 26); got = new byte[26];
            r1 = conn.controlTransfer(0x21, 0x01, 0x0100, vsId, p, plen, 1000);
            r2 = conn.controlTransfer(0xA1, 0x81, 0x0100, vsId, got, plen, 1000);
        }
        byte[] commit = r2 >= 26 ? got : p;
        int maxPayload = r2 >= 26 ? le32(got, 22) : 0;
        int r3 = conn.controlTransfer(0x21, 0x01, 0x0200, vsId, commit, plen, 1000);
        int maxFrame = r2 >= 26 ? le32(got, 18) : 0;
        log.log("직접 연결: " + pick.w + "×" + pick.h + " 요청 (UVC 조건 " + plen + "바이트, probe " + r1 + "/" + r2 + ", commit " + r3 + ", 한 묶음 " + maxPayload + ", 한 장 최대 " + maxFrame + ")");
        // 주의: bulk 방식은 여기서 SET_INTERFACE 를 보내면 영상이 리셋되는 기기가 있어서 보내지 않는다 (리눅스 드라이버와 같은 방식)
        w = pick.w; h = pick.h;

        this.maxPayload = maxPayload;
        cur = new ByteArrayOutputStream(Math.max(65536, pick.w * pick.h / 4));
        state.onState("직접 연결로 화면 받는 중…", false);
        drawer.start();
        drawH = new android.os.Handler(drawer.getLooper());

        // 읽기 요청을 여러 개 미리 걸어 두고(파이프라인), 끝난 것부터 처리하고 다시 건다 → 쉬는 틈 없이 계속 받음
        final int N = 8, SZ = 16384; // 너무 많이 미리 걸면 화면이 늦게 나옴(렉) → 8개
        android.hardware.usb.UsbRequest[] reqs = new android.hardware.usb.UsbRequest[N];
        java.nio.ByteBuffer[] bufs = new java.nio.ByteBuffer[N];
        boolean async = true;
        for (int i = 0; i < N; i++) {
            reqs[i] = new android.hardware.usb.UsbRequest();
            bufs[i] = java.nio.ByteBuffer.allocateDirect(SZ);
            if (!reqs[i].initialize(conn, ep)) { async = false; break; }
            reqs[i].setClientData(i);
            if (!reqs[i].queue(bufs[i])) { async = false; break; }
        }
        log.log("직접 연결: " + (async ? "연속 읽기(요청 " + N + "개)" : "한 번씩 읽기") + " 시작");
        byte[] tmp = new byte[SZ];
        long started = System.currentTimeMillis();
        int fails = 0;
        try {
            while (running) {
                int n;
                if (async) {
                    android.hardware.usb.UsbRequest done;
                    try { done = conn.requestWait(1000); }
                    catch (java.util.concurrent.TimeoutException te) { done = null; }
                    if (done == null) {
                        if (++fails % 5 == 0) log.log("직접 연결: 영상 대기 중… (" + fails + "초)");
                        if (frames == 0 && System.currentTimeMillis() - started > 20000) { state.onState("직접 연결로도 화면이 안 와요. 진행 기록을 캡처해 주세요", false); return; }
                        continue;
                    }
                    int idx = (Integer) done.getClientData();
                    java.nio.ByteBuffer bb = bufs[idx];
                    n = bb.position();
                    bb.flip();
                    bb.get(tmp, 0, n);
                    bb.clear();
                    if (running) done.queue(bb);
                } else {
                    n = conn.bulkTransfer(ep, tmp, SZ, 1000);
                    if (n < 0) {
                        if (++fails % 5 == 0) log.log("직접 연결: 영상 대기 중… (" + fails + ")");
                        if (frames == 0 && System.currentTimeMillis() - started > 20000) { state.onState("직접 연결로도 화면이 안 와요. 진행 기록을 캡처해 주세요", false); return; }
                        try { Thread.sleep(5); } catch (InterruptedException ignored) { }
                        continue;
                    }
                }
                fails = 0;
                chunk(tmp, n, SZ);
            }
        } finally {
            for (android.hardware.usb.UsbRequest r : reqs) if (r != null) try { r.cancel(); r.close(); } catch (Throwable ignored) { }
            drawer.quitSafely();
            if (frames > 0) log.log("직접 연결: 종료 (받은 화면 " + frames + "장, 평균 " + String.format(java.util.Locale.US, "%.1f", frames * 1000.0 / Math.max(1, System.currentTimeMillis() - started)) + "장/초)");
        }
    }

    // ---- 묶음(payload) 조립 ----
    private int maxPayload, payGot, lastFid = -1;
    private boolean expectHeader = true, pendingEof, skipPay;
    private ByteArrayOutputStream cur;

    /** bulk 는 '묶음' 단위로 오고 묶음 맨 앞에만 머리말이 있다. 짧게 읽히거나(길이 0 포함) 묶음 크기가 다 차면 묶음 끝 */
    private void chunk(byte[] buf, int n, int bufLen) {
        if (n == 0) { endPayload(); return; }
        boolean atStart = expectHeader;
        payGot += n;
        boolean payEnd = n < bufLen || (maxPayload > 0 && payGot >= maxPayload);
        if (atStart) {
            int hl = buf[0] & 0xff, info = n > 1 ? buf[1] & 0xff : 0;
            if (hl >= 2 && hl <= 12 && hl <= n) {
                int fid = info & 1;
                if (lastFid != -1 && fid != lastFid && cur.size() > 0) { emit(cur.toByteArray()); cur.reset(); }
                lastFid = fid;
                skipPay = (info & 0x40) != 0;
                pendingEof = (info & 0x02) != 0;
                if (skipPay) cur.reset(); else cur.write(buf, hl, n - hl);
            } else cur.write(buf, 0, n);
        } else if (!skipPay) cur.write(buf, 0, n);
        if (payEnd) endPayload(); else expectHeader = false;
    }

    private void endPayload() {
        expectHeader = true; payGot = 0;
        if (pendingEof && cur.size() > 0) { emit(cur.toByteArray()); cur.reset(); }
        pendingEof = false; skipPay = false;
    }

    // ---- 미리보기 그리기 (별도 스레드, 가장 최근 화면만) ----
    private final android.os.HandlerThread drawer = new android.os.HandlerThread("usb-direct-draw");
    private android.os.Handler drawH;
    private final java.util.concurrent.atomic.AtomicBoolean drawing = new java.util.concurrent.atomic.AtomicBoolean();

    private void emit(byte[] f) {
        if (f.length < 4 || (f[0] & 0xff) != 0xFF || (f[1] & 0xff) != 0xD8) return;
        f = addHuffman(f);
        jpeg = f;
        if (frames++ == 0) { log.log("직접 연결: 첫 화면 받음 ✅ (" + w + "×" + h + ")"); state.onState("📷 웹캠 연결됨 (직접 연결) " + w + "×" + h, true); }
        if (recSurface != null && recH != null && recBusy.compareAndSet(false, true)) {
            final byte[] ff = f;
            recH.post(() -> { try { drawRec(ff); } finally { recBusy.set(false); } });
        }
        if (surface == null || drawH == null) return;
        if (drawing.compareAndSet(false, true)) drawH.post(() -> { try { draw(); } finally { drawing.set(false); } });
    }

    // ---- 녹화: 받은 장면을 안드로이드 기본 녹화기(MediaRecorder)의 입력 화면에 그려 넣고, 마이크 소리와 함께 mp4 로 저장 ----
    private volatile Surface recSurface;
    private android.media.MediaRecorder rec;
    private android.os.ParcelFileDescriptor recFd;
    private android.net.Uri recUri;
    private Cam.RecDone recCb;
    private android.os.HandlerThread recThread;
    private android.os.Handler recH;
    private final java.util.concurrent.atomic.AtomicBoolean recBusy = new java.util.concurrent.atomic.AtomicBoolean();
    private Bitmap recReuse;
    private long recFrames, recStart;
    public volatile boolean recording;

    public void startRecording(Context ctx, String folder, String name, boolean audio, int bitRate, Cam.RecDone cb) {
        if (recording) { cb.done(null, "이미 녹화 중이에요"); return; }
        if (jpeg == null || w == 0) { cb.done(null, "웹캠 화면이 아직 안 나와요"); return; }
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, name + ".mp4");
            v.put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            v.put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_MOVIES + "/" + folder);
            v.put(android.provider.MediaStore.Video.Media.IS_PENDING, 1);
            recUri = ctx.getContentResolver().insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
            if (recUri == null) { cb.done(null, "저장할 곳을 만들지 못했어요"); return; }
            recFd = ctx.getContentResolver().openFileDescriptor(recUri, "w");
            rec = android.os.Build.VERSION.SDK_INT >= 31 ? new android.media.MediaRecorder(ctx) : new android.media.MediaRecorder();
            recBt = audio && MicPick.startBt(ctx);
            if (audio) rec.setAudioSource(recBt ? android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION : android.media.MediaRecorder.AudioSource.MIC);
            if (audio) log.log("🎤 녹화 마이크: " + (recBt ? "블루투스" : MicPick.apply(ctx, rec)));
            rec.setVideoSource(android.media.MediaRecorder.VideoSource.SURFACE);
            rec.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4);
            rec.setOutputFile(recFd.getFileDescriptor());
            // 자동 촬영 클립(bitRate 지정)은 1080p 이하로
            int rw = w, rh = h;
            if (bitRate > 0 && rw > 1920) { rh = rh * 1920 / rw; rw = 1920; }
            rw &= ~15; rh &= ~15;
            boolean hevc = rw >= 3840;
            rec.setVideoEncoder(hevc ? android.media.MediaRecorder.VideoEncoder.HEVC : android.media.MediaRecorder.VideoEncoder.H264);
            if (audio) { rec.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC); rec.setAudioEncodingBitRate(128000); rec.setAudioSamplingRate(44100); }
            rec.setVideoSize(rw, rh);
            rec.setVideoFrameRate(30);
            rec.setVideoEncodingBitRate(bitRate > 0 ? bitRate : rw >= 3840 ? 40_000_000 : rw >= 1920 ? 16_000_000 : 8_000_000);
            rec.prepare();
            recThread = new android.os.HandlerThread("usb-direct-rec");
            recThread.start();
            recH = new android.os.Handler(recThread.getLooper());
            rec.start();
            recFrames = 0; recStart = System.currentTimeMillis();
            recSurface = rec.getSurface();
            recCb = cb;
            recording = true;
            log.log("🔴 녹화 시작 (직접 연결 " + rw + "×" + rh + (hevc ? " HEVC" : " H.264") + ")");
        } catch (Exception e) {
            cleanupRec(true);
            cb.done(null, "녹화 준비 실패: " + e.getMessage());
        }
    }

    public void stopRecording() {
        if (!recording) return;
        recording = false;
        Surface rs = recSurface;
        recSurface = null;
        final android.os.Handler hh = recH;
        Runnable fin = () -> {
            String err = null;
            try { rec.stop(); } catch (RuntimeException e) { err = "너무 짧아서 저장되지 않았어요"; }
            android.net.Uri u = recUri;
            Cam.RecDone cb = recCb;
            boolean failed = err != null;
            Context c = ctxRef;
            cleanupRec(failed);
            if (!failed && u != null && c != null) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Video.Media.IS_PENDING, 0);
                try { c.getContentResolver().update(u, v, null, null); } catch (Exception ignored) { }
            }
            log.log("⏹ 녹화 끝 (" + recFrames + "장, 평균 " + String.format(java.util.Locale.US, "%.1f", recFrames * 1000.0 / Math.max(1, System.currentTimeMillis() - recStart)) + "장/초)");
            if (cb != null) cb.done(failed ? null : u, err);
        };
        if (hh != null) hh.post(fin); else fin.run();
    }

    private boolean recBt;

    private void cleanupRec(boolean deleteFile) {
        if (recBt) { MicPick.stopBt(ctxRef); recBt = false; }
        try { if (rec != null) rec.release(); } catch (Exception ignored) { }
        try { if (recFd != null) recFd.close(); } catch (Exception ignored) { }
        if (deleteFile && recUri != null && ctxRef != null) { try { ctxRef.getContentResolver().delete(recUri, null, null); } catch (Exception ignored) { } }
        rec = null; recFd = null; recUri = null; recCb = null; recSurface = null;
        if (recThread != null) recThread.quitSafely();
        recThread = null; recH = null;
    }

    private void drawRec(byte[] f) {
        Surface s = recSurface;
        if (s == null) return;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inMutable = true;
            if (recReuse != null && !recReuse.isRecycled()) o.inBitmap = recReuse;
            Bitmap b;
            try { b = BitmapFactory.decodeByteArray(f, 0, f.length, o); }
            catch (IllegalArgumentException e) { o.inBitmap = null; b = BitmapFactory.decodeByteArray(f, 0, f.length, o); }
            if (b == null) return;
            recReuse = b;
            if (stabOn && surface == null) stab.update(b); // 미리보기가 꺼져 있으면 녹화 쪽에서 움직임 재기
            Canvas c;
            try { c = s.lockHardwareCanvas(); } catch (Throwable t) { c = s.lockCanvas(null); }
            try { c.drawBitmap(b, srcRect(b), new Rect(0, 0, c.getWidth(), c.getHeight()), null); }
            finally { s.unlockCanvasAndPost(c); }
            recFrames++;
        } catch (Throwable ignored) { }
    }

    private Bitmap reuse;
    private int viewW = 1080;
    /** 흔들림 보정 (설정 '흔들림 보정') */
    private final Stabilizer stab = new Stabilizer();
    public volatile boolean stabOn;
    /** 🎯 자동 프레이밍 영역 (0~1). null 이면 전체 */
    public volatile android.graphics.RectF crop;

    private Rect srcRect(Bitmap b) {
        android.graphics.RectF r = crop;
        int bw = b.getWidth(), bh = b.getHeight();
        if (r != null) return new Rect(Math.round(r.left * bw), Math.round(r.top * bh), Math.round(r.right * bw), Math.round(r.bottom * bh));
        return stabOn ? stab.src(bw, bh) : null;
    }

    private void draw() {
        Surface s = surface;
        byte[] f = jpeg;
        if (s == null || f == null) return;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            int sw = Math.max(1, viewW);
            int ss = 1;
            while (w / (ss * 2) >= sw && ss < 8) ss *= 2; // 미리보기 크기에 맞게 작게 풀기 (빠름)
            o.inSampleSize = ss;
            o.inMutable = true;
            if (reuse != null && !reuse.isRecycled()) o.inBitmap = reuse;
            Bitmap b;
            try { b = BitmapFactory.decodeByteArray(f, 0, f.length, o); }
            catch (IllegalArgumentException e) { o.inBitmap = null; b = BitmapFactory.decodeByteArray(f, 0, f.length, o); }
            if (b == null) return;
            reuse = b;
            if (stabOn) stab.update(b);
            Canvas c;
            try { c = s.lockHardwareCanvas(); } catch (Throwable t) { c = s.lockCanvas(null); }
            viewW = c.getWidth();
            try {
                c.drawColor(Color.BLACK);
                float sc = Math.min(c.getWidth() / (float) b.getWidth(), c.getHeight() / (float) b.getHeight());
                int dw = (int) (b.getWidth() * sc), dh = (int) (b.getHeight() * sc);
                int x = (c.getWidth() - dw) / 2, y = (c.getHeight() - dh) / 2;
                c.drawBitmap(b, srcRect(b), new Rect(x, y, x + dw, y + dh), null);
            } finally { s.unlockCanvasAndPost(c); }
        } catch (Throwable ignored) { }
    }

    /** 웹캠 MJPEG 은 허프만 표(DHT)를 빼고 보내는 경우가 많아서, 없으면 표준 표를 끼워 넣는다 */
    private static byte[] addHuffman(byte[] f) {
        int i = 2;
        while (i + 3 < f.length && (f[i] & 0xff) == 0xFF) {
            int m = f[i + 1] & 0xff;
            if (m == 0xC4) return f;
            if (m == 0xDA) break;
            i += 2 + ((f[i + 2] & 0xff) << 8 | (f[i + 3] & 0xff));
        }
        byte[] out = new byte[f.length + DHT.length];
        out[0] = (byte) 0xFF; out[1] = (byte) 0xD8;
        System.arraycopy(DHT, 0, out, 2, DHT.length);
        System.arraycopy(f, 2, out, 2 + DHT.length, f.length - 2);
        return out;
    }

    /** 통로가 막혀(STALL) 있으면 풀어 준다 (CLEAR_FEATURE ENDPOINT_HALT) */
    private void clearHalt(UsbEndpoint ep) {
        try {
            int r = conn.controlTransfer(0x02, 0x01, 0, ep.getAddress(), null, 0, 1000);
            if (r < 0) log.log("직접 연결: 통로 막힘 풀기 결과 " + r);
        } catch (Throwable ignored) { }
    }

    private static int le32(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24; }
    private static void put32(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }

    private static final byte[] DHT = {-1,-60,0,31,0,0,1,5,1,1,1,1,1,1,0,0,0,0,0,0,0,0,1,2,3,4,5,6,7,8,9,10,11,-1,-60,0,-75,16,0,2,1,3,3,2,4,3,5,5,4,4,0,0,1,125,1,2,3,0,4,17,5,18,33,49,65,6,19,81,97,7,34,113,20,50,-127,-111,-95,8,35,66,-79,-63,21,82,-47,-16,36,51,98,114,-126,9,10,22,23,24,25,26,37,38,39,40,41,42,52,53,54,55,56,57,58,67,68,69,70,71,72,73,74,83,84,85,86,87,88,89,90,99,100,101,102,103,104,105,106,115,116,117,118,119,120,121,122,-125,-124,-123,-122,-121,-120,-119,-118,-110,-109,-108,-107,-106,-105,-104,-103,-102,-94,-93,-92,-91,-90,-89,-88,-87,-86,-78,-77,-76,-75,-74,-73,-72,-71,-70,-62,-61,-60,-59,-58,-57,-56,-55,-54,-46,-45,-44,-43,-42,-41,-40,-39,-38,-31,-30,-29,-28,-27,-26,-25,-24,-23,-22,-15,-14,-13,-12,-11,-10,-9,-8,-7,-6,-1,-60,0,31,1,0,3,1,1,1,1,1,1,1,1,1,0,0,0,0,0,0,1,2,3,4,5,6,7,8,9,10,11,-1,-60,0,-75,17,0,2,1,2,4,4,3,4,7,5,4,4,0,1,2,119,0,1,2,3,17,4,5,33,49,6,18,65,81,7,97,113,19,34,50,-127,8,20,66,-111,-95,-79,-63,9,35,51,82,-16,21,98,114,-47,10,22,36,52,-31,37,-15,23,24,25,26,38,39,40,41,42,53,54,55,56,57,58,67,68,69,70,71,72,73,74,83,84,85,86,87,88,89,90,99,100,101,102,103,104,105,106,115,116,117,118,119,120,121,122,-126,-125,-124,-123,-122,-121,-120,-119,-118,-110,-109,-108,-107,-106,-105,-104,-103,-102,-94,-93,-92,-91,-90,-89,-88,-87,-86,-78,-77,-76,-75,-74,-73,-72,-71,-70,-62,-61,-60,-59,-58,-57,-56,-55,-54,-46,-45,-44,-43,-42,-41,-40,-39,-38,-30,-29,-28,-27,-26,-25,-24,-23,-22,-14,-13,-12,-11,-10,-9,-8,-7,-6};
}
