package com.lightview.app;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.Display;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shows panels that float in space on the glasses:
 *  - the phone's own screen (MediaProjection capture of display 0)
 *  - any number of web panels (WebViews owned by this app)
 *  - optionally another app on a separate virtual display (if the phone allows it)
 * A cursor (head gaze or phone laser pointer) plus a phone touchpad controls the web panels.
 */
public class LightService extends Service implements LightImu.Listener, android.hardware.SensorEventListener {

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "com.lightview.app.STOP";

    public static final int MODE_FIXED = 0, MODE_FOLLOW = 1, MODE_SMOOTH = 2;
    static volatile int mode = MODE_FIXED;
    static final String[] MODE_NAMES = {"고정", "따라오기", "부드럽게 따라오기"};
    /** Latency compensation: draw where the head will be this many ms from now. */
    static volatile int predictMs = 0;

    static volatile LightService instance;
    static volatile String status = "";

    private static final String CHANNEL = "lightview";
    private static final int MAX_CAPTURE_SIDE = 1280;
    private static final float VERTICAL_FOV_DEG = 26f;
    private static final float SMOOTH_START_YAW = 12f, SMOOTH_START_PITCH = 9f;
    private static final float SMOOTH_STOP = 1.0f;
    private static final float SMOOTH_SPEED = 3.0f;
    private static final int WEB_W = 1000, WEB_H = 620;
    private static final float DRAG_SCALE = 1.6f;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final OrientationFilter filter = new OrientationFilter();
    private LightImu imu;

    // Phone screen capture
    private MediaProjection projection;
    private VirtualDisplay captureDisplay;
    private ImageReader captureReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private int capW, capH, capDpi;
    private final FrameBuffer phoneFrames = new FrameBuffer();

    // Separate app display (experimental)
    private VirtualDisplay appDisplay;
    private ImageReader appReader;
    private final FrameBuffer appFrames = new FrameBuffer();
    private VirtualScreenView appPanel;
    private float appRelYaw, appRelPitch;

    // Glasses stage
    private WindowManager overlayWm;
    private Context windowCtx;
    private FrameLayout stage;
    private VirtualScreenView phonePanel;
    private CursorView cursorView;

    private static class WebPanel {
        android.view.View view;
        boolean web = true;
        float relYaw, relPitch; // position relative to the anchor, degrees

        WebView webView() { return web ? (WebView) view : null; }
    }

    private final List<WebPanel> webPanels = new ArrayList<>();
    private WebPanel selected;

    // Pose shared from the IMU thread (degrees)
    private volatile float offYaw, offPitch, offRoll; // head relative to anchor
    private volatile boolean recenterRequested, recalibrateRequested;
    private long lastTsUs = -1;
    private float anchorYaw, anchorPitch;
    private boolean smoothMoving;
    private int lastMode = MODE_FIXED;

    // Cursor
    static volatile boolean cursorEnabled;     // touchpad screen is open
    static volatile boolean phonePointerOn;    // phone aims the cursor (else head gaze)
    private volatile float phoneYaw, phonePitch;
    private float pointerRefPhoneYaw, pointerRefPhonePitch, pointerRefYaw, pointerRefPitch;
    private boolean pointerCalibrated;
    private float cursorX, cursorY;   // stage pixels
    private WebPanel dragTarget;
    private float dragX, dragY;
    private long dragDownTime;

    private String imuStatus = "";
    private String screenStatus = "";
    private volatile String extraStatus = "";
    private long lastInfoMs;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            applyPose();
            if (stage != null) Choreographer.getInstance().postFrameCallback(this);
        }
    };

    // ===== controls (called from MainActivity on the main thread) =====

    void requestRecenter() { recenterRequested = true; }

    void requestRecalibrate() { recalibrateRequested = true; }

    void setPhoneOrientation(float yaw, float pitch) {
        phoneYaw = yaw;
        phonePitch = pitch;
    }

    // ----- phone laser pointer (sensor runs here so it also works over other apps) -----

    private final float[] rotation = new float[9];
    private volatile boolean haveRotation;
    /** Which phone axis is the "laser": 0 = top edge (held flat like a remote), 1 = back (held upright). */
    private int pointAxis;
    private boolean sensorOn;
    private FloatingControl floating;

    void setPhonePointer(boolean on) {
        phonePointerOn = on;
        android.hardware.SensorManager sm = (android.hardware.SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (on && !sensorOn) {
            android.hardware.Sensor rv = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR);
            if (rv != null) {
                sm.registerListener(this, rv, android.hardware.SensorManager.SENSOR_DELAY_GAME);
                sensorOn = true;
            }
            // first reading arrives shortly; align once it does
            main.postDelayed(this::calibratePointerAuto, 250);
        } else if (!on && sensorOn) {
            sm.unregisterListener(this);
            sensorOn = false;
        }
        if (floating != null) floating.refreshLabels();
    }

    @Override
    public void onSensorChanged(android.hardware.SensorEvent event) {
        android.hardware.SensorManager.getRotationMatrixFromVector(rotation, event.values);
        haveRotation = true;
        updatePhoneAngles();
    }

    @Override
    public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) {
    }

    private void updatePhoneAngles() {
        float dx, dy, dz;
        if (pointAxis == 0) { // top edge (+y)
            dx = rotation[1];
            dy = rotation[4];
            dz = rotation[7];
        } else {              // out of the back of the phone (-z)
            dx = -rotation[2];
            dy = -rotation[5];
            dz = -rotation[8];
        }
        phoneYaw = (float) Math.toDegrees(Math.atan2(-dx, dy));                              // left = +
        phonePitch = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, dz))));     // up = +
    }

    /** Picks the phone axis closest to level (how the phone is held), then aligns it with the gaze. */
    void calibratePointerAuto() {
        if (haveRotation) {
            pointAxis = Math.abs(rotation[7]) <= Math.abs(rotation[8]) ? 0 : 1;
            updatePhoneAngles();
        }
        calibratePointer();
    }

    // ----- diagnostics -----

    /** Saves a file to Download/LightView. Returns a short description of where. */
    String saveDownload(String name, String mime, byte[] bytes) {
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(android.provider.MediaStore.Downloads.MIME_TYPE, mime);
            v.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/LightView");
            android.net.Uri uri = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return "저장 실패";
            try (java.io.OutputStream os = getContentResolver().openOutputStream(uri)) {
                os.write(bytes);
            }
            return "다운로드/LightView/" + name;
        } catch (Exception e) {
            return "저장 실패 " + e.getClass().getSimpleName();
        }
    }

    private static String summarizeConfig(String json) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            StringBuilder sb = new StringBuilder();
            java.util.Iterator<String> keys = o.keys();
            sb.append("항목: ");
            while (keys.hasNext()) sb.append(keys.next()).append(" ");
            org.json.JSONObject slam = o.optJSONObject("SLAM_camera");
            if (slam != null && slam.optJSONObject("device_1") != null) {
                org.json.JSONObject d1 = slam.getJSONObject("device_1");
                sb.append("\n흑백 카메라 해상도 ").append(d1.optJSONArray("resolution"))
                        .append(" 초점 ").append(d1.optJSONArray("fc"));
            }
            return sb.toString();
        } catch (Exception e) {
            return "(측정값 형식을 못 읽음)";
        }
    }

    /** Saves the last ~6 s of motion data and the latest raw camera frames to Download/LightView. */
    String saveDiagnostics() {
        String stamp = new java.text.SimpleDateFormat("MMdd_HHmmss", Locale.US).format(new java.util.Date());
        StringBuilder csv = new StringBuilder("t_us,gx_dps,gy_dps,gz_dps,ax_g,ay_g,az_g\n");
        synchronized (imuLog) {
            int start = (imuLogPos - imuLogCount + LOG_N) % LOG_N;
            for (int i = 0; i < imuLogCount; i++) {
                int k = (start + i) % LOG_N;
                float[] r = imuLog[k];
                csv.append(imuLogT[k]);
                for (float f : r) csv.append(',').append(f);
                csv.append('\n');
            }
        }
        StringBuilder out = new StringBuilder();
        out.append(saveDownload("imu_" + stamp + ".csv", "text/csv",
                csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        GlassesCamera gy = greyCam;
        if (gy != null && gy.lastRaw() != null) {
            out.append("\n").append(saveDownload("grey_" + stamp + "_" + gy.lastRawW() + "x" + gy.lastRawH() + ".raw",
                    "application/octet-stream", gy.lastRaw()));
            android.graphics.Bitmap b = gy.snapshot();
            if (b != null) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bo);
                out.append("\n").append(saveDownload("grey_" + stamp + ".png", "image/png", bo.toByteArray()));
            }
        } else {
            out.append("\n(흑백 카메라가 꺼져 있어서 카메라 화면은 저장 안 함)");
        }
        if (imu != null && imu.configJson != null) {
            out.append("\n").append(saveDownload("glasses_config_" + stamp + ".json", "application/json",
                    imu.configJson.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } else if (imu != null) {
            out.append("\n").append(imu.configStatus);
        }
        extraStatus = "진단 저장 완료:\n" + out;
        return extraStatus;
    }

    // ----- photo & AI -----

    /** Saves the current glasses-camera picture to the gallery. Returns its Uri or null. */
    android.net.Uri takePhoto() {
        GlassesCamera gc = glassCam;
        android.graphics.Bitmap b = gc != null ? gc.snapshot() : null;
        if (b == null) {
            extraStatus = "먼저 [카메라 켜기]로 안경 카메라를 켜주세요";
            return null;
        }
        android.content.ContentValues v = new android.content.ContentValues();
        String name = "LightView_" + System.currentTimeMillis() + ".jpg";
        v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name);
        v.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        v.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/LightView");
        android.net.Uri uri = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) {
            extraStatus = "사진 저장 실패";
            return null;
        }
        try (java.io.OutputStream os = getContentResolver().openOutputStream(uri)) {
            b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, os);
        } catch (Exception e) {
            extraStatus = "사진 저장 실패: " + e.getClass().getSimpleName();
            return null;
        }
        extraStatus = "사진 저장됨: 갤러리 > Pictures/LightView";
        return uri;
    }

    void takePhotoToast() {
        takePhoto();
        android.widget.Toast.makeText(this, extraStatus, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** Sends the current camera picture to the Gemini app (or any app that takes an image). */
    void askAi() {
        android.net.Uri uri = takePhoto();
        if (uri == null) {
            android.widget.Toast.makeText(this, extraStatus, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_TEXT, "이 사진에 뭐가 보이는지 알려줘")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        String[] aiApps = {"com.google.android.apps.bard", "com.google.android.googlequicksearchbox"};
        for (String pkg : aiApps) {
            Intent t = new Intent(send).setPackage(pkg);
            if (t.resolveActivity(getPackageManager()) != null) {
                try {
                    startActivity(t);
                    extraStatus = "제미나이에 사진을 보냈어요. 폰 화면 패널에서 대답을 보세요";
                    return;
                } catch (Exception ignored) {
                }
            }
        }
        Intent chooser = Intent.createChooser(send, "사진을 보낼 AI 앱 선택")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(chooser);
            extraStatus = "사진을 보낼 앱을 골라주세요 (제미나이 앱이 없어요)";
        } catch (Exception e) {
            extraStatus = "AI 앱을 열 수 없어요: " + e.getClass().getSimpleName();
        }
    }

    /** Makes the phone's current direction point at the current head gaze direction. */
    void calibratePointer() {
        pointerRefPhoneYaw = phoneYaw;
        pointerRefPhonePitch = phonePitch;
        pointerRefYaw = offYaw;
        pointerRefPitch = offPitch;
        pointerCalibrated = true;
    }

    /** Adds a web panel where the user is looking. */
    @SuppressLint("SetJavaScriptEnabled")
    void addWebPanel(String url) {
        if (stage == null) return;
        WebPanel p = new WebPanel();
        p.relYaw = offYaw;
        p.relPitch = offPitch;
        WebView w = new WebView(windowCtx);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        w.setWebViewClient(new WebViewClient());
        w.setWebChromeClient(new WebChromeClient());
        w.setBackgroundColor(Color.WHITE);
        w.loadUrl(normalizeUrl(url));
        p.view = w;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(WEB_W, WEB_H);
        stage.addView(w, stage.indexOfChild(cursorView), lp);
        webPanels.add(p);
        selected = p;
        extraStatus = "웹 패널 " + webPanels.size() + "개";
    }

    void openInSelected(String url) {
        if (selected != null && selected.web) selected.webView().loadUrl(normalizeUrl(url));
        else addWebPanel(url);
    }

    void goBackSelected() {
        if (selected != null && selected.web && selected.webView().canGoBack()) selected.webView().goBack();
    }

    void closeSelected() {
        if (selected == null) return;
        if (selected == camPanel) {
            stopCamera();
            return;
        }
        if (selected == greyPanel) {
            stopGreyCamera();
            return;
        }
        stage.removeView(selected.view);
        if (selected.web) selected.webView().destroy();
        webPanels.remove(selected);
        selected = webPanels.isEmpty() ? null : webPanels.get(webPanels.size() - 1);
        extraStatus = "웹 패널 " + webPanels.size() + "개";
    }

    private static String normalizeUrl(String url) {
        url = url == null ? "" : url.trim();
        if (url.isEmpty()) return "https://www.google.com";
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        if (url.contains(".") && !url.contains(" ")) return "https://" + url;
        return "https://www.google.com/search?q=" + android.net.Uri.encode(url);
    }

    // ----- touchpad -----

    void tap() {
        WebPanel p = panelAtCursor();
        if (p == null) return;
        selected = p;
        if (!p.web) return;
        selected = p;
        float[] l = local(p);
        long t = SystemClock.uptimeMillis();
        send(p, t, t, MotionEvent.ACTION_DOWN, l[0], l[1]);
        send(p, t, t + 40, MotionEvent.ACTION_UP, l[0], l[1]);
    }

    void dragStart() {
        dragTarget = panelAtCursor();
        if (dragTarget != null && !dragTarget.web) {
            selected = dragTarget;
            dragTarget = null;
        }
        if (dragTarget == null) return;
        selected = dragTarget;
        float[] l = local(dragTarget);
        dragX = l[0];
        dragY = l[1];
        dragDownTime = SystemClock.uptimeMillis();
        send(dragTarget, dragDownTime, dragDownTime, MotionEvent.ACTION_DOWN, dragX, dragY);
    }

    void dragMove(float dx, float dy) {
        if (dragTarget == null) return;
        dragX += dx * DRAG_SCALE;
        dragY += dy * DRAG_SCALE;
        send(dragTarget, dragDownTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, dragX, dragY);
    }

    void dragEnd() {
        if (dragTarget == null) return;
        send(dragTarget, dragDownTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, dragX, dragY);
        dragTarget = null;
    }

    private void send(WebPanel p, long down, long time, int action, float x, float y) {
        // Look like a real finger on a touchscreen; web pages ignore "unknown" input
        MotionEvent.PointerProperties[] pp = {new MotionEvent.PointerProperties()};
        pp[0].id = 0;
        pp[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords[] pc = {new MotionEvent.PointerCoords()};
        pc[0].x = x;
        pc[0].y = y;
        pc[0].pressure = 1f;
        pc[0].size = 1f;
        MotionEvent e = MotionEvent.obtain(down, time, action, 1, pp, pc, 0, 0, 1f, 1f, 0, 0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        p.view.dispatchTouchEvent(e);
        e.recycle();
    }

    private float[] local(WebPanel p) {
        return new float[]{cursorX - p.view.getTranslationX(), cursorY - p.view.getTranslationY()};
    }

    private WebPanel panelAtCursor() {
        for (int i = webPanels.size() - 1; i >= 0; i--) {
            WebPanel p = webPanels.get(i);
            float[] l = local(p);
            if (l[0] >= 0 && l[1] >= 0 && l[0] <= p.view.getWidth() && l[1] <= p.view.getHeight()) return p;
        }
        return null;
    }


    // ----- glasses camera (via Android's external-camera support) -----

    private android.hardware.camera2.CameraDevice camera;
    private android.hardware.camera2.CameraCaptureSession camSession;
    private WebPanel camPanel;
    private int camIndex = -1;
    private GlassesCamera glassCam;
    private static final int CAM_PANEL_W = 900;

    // ----- grey tracking cameras (inside the OV580 chip, next to the motion sensor) -----

    private GlassesCamera greyCam;
    private WebPanel greyPanel;
    final VisualYaw visual = new VisualYaw();

    /** Turns camera-based drift correction on/off (starts the grey camera if needed). */
    String toggleVisualYaw() {
        if (visual.enabled) {
            visual.enabled = false;
            visual.reset();
            return "카메라 밀림 보정 꺼짐";
        }
        if (greyCam == null) {
            String r = startGreyCamera();
            if (greyCam == null) return r;
        }
        visual.enabled = true;
        visual.reset();
        return "카메라 밀림 보정 켜짐: 고개를 가만히 → 좌우로 10도쯤 돌렸다 멈추기를 몇 번 하세요";
    }

    boolean isGreyCameraOn() {
        return greyCam != null;
    }

    String startGreyCamera() {
        if (stage == null) return "먼저 [시작]을 눌러주세요";
        UsbManager um = (UsbManager) getSystemService(Context.USB_SERVICE);
        UsbDevice ov = null;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (LightImu.isOv580(d)) ov = d;
        }
        if (ov == null) return "흑백 카메라 칩(05a9:0680)이 안 보여요";
        if (!um.hasPermission(ov)) return "안경 센서 USB 권한이 없어요";
        stopGreyCamera();
        greyCam = new GlassesCamera(windowCtx, 1);
        greyCam.rawListener = (data, w, h) ->
                visual.onFrame(data, w, filter.yaw - visual.offset, filter.rateDeg);
        String r = greyCam.start(um, ov);
        if (r == null || !r.startsWith("OK")) {
            greyCam = null;
            return "흑백 카메라 실패: " + r;
        }
        greyPanel = new WebPanel();
        greyPanel.view = greyCam.view();
        greyPanel.web = false;
        greyPanel.relYaw = offYaw;
        greyPanel.relPitch = offPitch - 20f; // a bit below the gaze
        stage.addView(greyPanel.view, stage.indexOfChild(cursorView),
                new FrameLayout.LayoutParams(CAM_PANEL_W, CAM_PANEL_W * 3 / 8));
        webPanels.add(greyPanel);
        return "흑백 카메라 켜짐 (아래쪽을 보세요): " + r;
    }

    void stopGreyCamera() {
        visual.enabled = false;
        visual.reset();
        if (greyCam != null) {
            greyCam.stop();
            greyCam = null;
        }
        if (greyPanel != null) {
            if (stage != null) stage.removeView(greyPanel.view);
            webPanels.remove(greyPanel);
            if (selected == greyPanel) selected = webPanels.isEmpty() ? null : webPanels.get(webPanels.size() - 1);
            greyPanel = null;
        }
    }

    boolean isGlassesCameraOn() {
        return glassCam != null;
    }

    /** Starts the glasses' own colour camera (USB 0817:xxxx) in a panel. Null if not plugged in. */
    String startGlassesCamera() {
        UsbManager um = (UsbManager) getSystemService(Context.USB_SERVICE);
        UsbDevice cam = null;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (GlassesCamera.isCamera(d)) cam = d;
        }
        if (cam == null) return null;
        if (!um.hasPermission(cam)) return "안경 카메라 USB 권한이 없어요";
        stopCamera();
        glassCam = new GlassesCamera(windowCtx);
        String r = glassCam.start(um, cam);
        if (r == null || !r.startsWith("OK")) {
            glassCam = null;
            return "안경 카메라 실패: " + r;
        }
        camPanel = new WebPanel();
        camPanel.view = glassCam.view();
        camPanel.web = false;
        camPanel.relYaw = offYaw;
        camPanel.relPitch = offPitch;
        stage.addView(camPanel.view, stage.indexOfChild(cursorView),
                new FrameLayout.LayoutParams(CAM_PANEL_W, CAM_PANEL_W * 9 / 16));
        webPanels.add(camPanel);
        selected = camPanel;
        return "안경 카메라 켜짐: " + r;
    }

    private static String facingName(Integer f) {
        if (f == null) return "?";
        switch (f) {
            case android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT: return "전면";
            case android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK: return "후면";
            case android.hardware.camera2.CameraCharacteristics.LENS_FACING_EXTERNAL: return "외부";
            default: return "?";
        }
    }

    /** Turns on the next external (USB) camera and shows it in a panel. Returns a status line. */
    String nextCamera() {
        if (stage == null) return "먼저 [시작]을 눌러주세요";
        String glasses = startGlassesCamera();
        if (glasses != null) return glasses;
        android.hardware.camera2.CameraManager cm = getSystemService(android.hardware.camera2.CameraManager.class);
        List<String> external = new ArrayList<>();
        StringBuilder all = new StringBuilder();
        try {
            for (String id : cm.getCameraIdList()) {
                Integer f = cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING);
                all.append(id).append(":").append(facingName(f)).append(" ");
                if (f != null && f == android.hardware.camera2.CameraCharacteristics.LENS_FACING_EXTERNAL) external.add(id);
            }
        } catch (Exception e) {
            return "카메라 목록을 못 읽었어요: " + e.getClass().getSimpleName();
        }
        if (external.isEmpty()) {
            return "폰이 안경 카메라를 일반 카메라로 인식하지 않아요\n폰 카메라 목록: " + all;
        }
        stopCamera();
        camIndex = (camIndex + 1) % external.size();
        final String id = external.get(camIndex);
        android.util.Size size;
        try {
            android.hardware.camera2.params.StreamConfigurationMap map = cm.getCameraCharacteristics(id)
                    .get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            android.util.Size[] sizes = map.getOutputSizes(android.graphics.SurfaceTexture.class);
            size = sizes[0];
            for (android.util.Size sz : sizes) {
                if (sz.getWidth() <= 1280 && (size.getWidth() > 1280 || sz.getWidth() * sz.getHeight() > size.getWidth() * size.getHeight())) {
                    size = sz;
                }
            }
        } catch (Exception e) {
            return "카메라 " + id + " 정보를 못 읽었어요";
        }
        final android.util.Size camSize = size;
        android.view.TextureView tv = new android.view.TextureView(windowCtx);
        camPanel = new WebPanel();
        camPanel.view = tv;
        camPanel.web = false;
        camPanel.relYaw = offYaw;
        camPanel.relPitch = offPitch;
        int pw = 900, ph = Math.round(900f * camSize.getHeight() / camSize.getWidth());
        stage.addView(tv, stage.indexOfChild(cursorView), new FrameLayout.LayoutParams(pw, ph));
        webPanels.add(camPanel);
        selected = camPanel;
        tv.setSurfaceTextureListener(new android.view.TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st, int w, int h) {
                st.setDefaultBufferSize(camSize.getWidth(), camSize.getHeight());
                openCamera(cm, id, new android.view.Surface(st));
            }

            @Override
            public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st, int w, int h) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st) {
            }
        });
        return "카메라 " + id + " (" + (camIndex + 1) + "/" + external.size() + ") "
                + camSize.getWidth() + "x" + camSize.getHeight() + " 켜는 중\n폰 카메라 목록: " + all;
    }

    @SuppressLint("MissingPermission")
    private void openCamera(android.hardware.camera2.CameraManager cm, String id, android.view.Surface surface) {
        try {
            cm.openCamera(id, new android.hardware.camera2.CameraDevice.StateCallback() {
                @Override
                public void onOpened(android.hardware.camera2.CameraDevice cd) {
                    camera = cd;
                    try {
                        cd.createCaptureSession(java.util.Collections.singletonList(surface),
                                new android.hardware.camera2.CameraCaptureSession.StateCallback() {
                                    @Override
                                    public void onConfigured(android.hardware.camera2.CameraCaptureSession sess) {
                                        camSession = sess;
                                        try {
                                            android.hardware.camera2.CaptureRequest.Builder b =
                                                    cd.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_PREVIEW);
                                            b.addTarget(surface);
                                            sess.setRepeatingRequest(b.build(), null, captureHandler);
                                            extraStatus = "카메라 " + id + " 켜짐";
                                        } catch (Exception e) {
                                            extraStatus = "카메라 영상 시작 실패: " + e.getClass().getSimpleName();
                                        }
                                    }

                                    @Override
                                    public void onConfigureFailed(android.hardware.camera2.CameraCaptureSession sess) {
                                        extraStatus = "카메라 설정 실패";
                                    }
                                }, captureHandler);
                    } catch (Exception e) {
                        extraStatus = "카메라 세션 실패: " + e.getClass().getSimpleName();
                    }
                }

                @Override
                public void onDisconnected(android.hardware.camera2.CameraDevice cd) {
                    cd.close();
                    extraStatus = "카메라 연결 끊김";
                }

                @Override
                public void onError(android.hardware.camera2.CameraDevice cd, int error) {
                    cd.close();
                    extraStatus = "카메라 오류 " + error;
                }
            }, captureHandler);
        } catch (Exception e) {
            extraStatus = "카메라 열기 실패: " + e.getClass().getSimpleName();
        }
    }

    void stopCamera() {
        if (glassCam != null) {
            glassCam.stop();
            glassCam = null;
        }
        if (camSession != null) {
            try {
                camSession.close();
            } catch (Exception ignored) {
            }
            camSession = null;
        }
        if (camera != null) {
            camera.close();
            camera = null;
        }
        if (camPanel != null) {
            if (stage != null) stage.removeView(camPanel.view);
            webPanels.remove(camPanel);
            if (selected == camPanel) selected = webPanels.isEmpty() ? null : webPanels.get(webPanels.size() - 1);
            camPanel = null;
        }
    }

    // ----- separate app display (experimental) -----

    /** Creates a separate virtual display for another app. Returns its id, or -1. */
    int createAppDisplay() {
        if (appDisplay != null) return appDisplay.getDisplay().getDisplayId();
        if (stage == null) return -1;
        try {
            appReader = ImageReader.newInstance(1280, 720, PixelFormat.RGBA_8888, 2);
            appReader.setOnImageAvailableListener(appFrames::onImage, captureHandler);
            DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION;
            appDisplay = dm.createVirtualDisplay("LightViewApps", 1280, 720, 200,
                    appReader.getSurface(), flags);
        } catch (Exception e) {
            extraStatus = "앱 분리 화면 생성 실패: " + e.getClass().getSimpleName();
            appDisplay = null;
            return -1;
        }
        if (appDisplay == null) {
            extraStatus = "앱 분리 화면 생성 실패";
            return -1;
        }
        // Place it to the right of where the user is looking
        appRelYaw = offYaw - 38f;
        appRelPitch = offPitch;
        appPanel = new VirtualScreenView(windowCtx);
        appPanel.setWaitingText("앱 화면을 기다리는 중...");
        appPanel.setFrameSource(appFrames);
        appPanel.setShowGrid(false);
        appFrames.target = appPanel;
        stage.addView(appPanel, 1, new FrameLayout.LayoutParams(-1, -1));
        return appDisplay.getDisplay().getDisplayId();
    }

    void setExtraStatus(String s) {
        extraStatus = s;
    }

    // ===== lifecycle =====

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startAsForeground();
        if (projection != null) return START_NOT_STICKY;

        instance = this;
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = getIntentExtra(intent);
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        try {
            projection = mpm.getMediaProjection(resultCode, data);
        } catch (Exception e) {
            projection = null;
        }
        if (projection == null) {
            status = "화면 녹화 권한을 못 받았어요";
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                main.post(() -> stopSelf());
            }
        }, main);

        captureThread = new HandlerThread("capture");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());

        if (!setupStage()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startCapture();
        openImu();
        Choreographer.getInstance().postFrameCallback(frameCallback);
        floating = new FloatingControl(this);
        floating.show();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        instance = null;
        cursorEnabled = false;
        if (floating != null) floating.hide();
        if (sensorOn) {
            ((android.hardware.SensorManager) getSystemService(Context.SENSOR_SERVICE)).unregisterListener(this);
            sensorOn = false;
        }
        phonePointerOn = false;
        if (imu != null) imu.close();
        if (captureHandler != null) captureHandler.removeCallbacksAndMessages(null);
        if (captureDisplay != null) captureDisplay.release();
        if (captureReader != null) captureReader.close();
        if (appDisplay != null) appDisplay.release();
        if (appReader != null) appReader.close();
        if (projection != null) projection.stop();
        if (captureThread != null) captureThread.quitSafely();
        stopCamera();
        stopGreyCamera();
        for (WebPanel p : webPanels) if (p.web) p.webView().destroy();
        webPanels.clear();
        if (stage != null && overlayWm != null) {
            try {
                overlayWm.removeView(stage);
            } catch (Exception ignored) {
            }
        }
        stage = null;
        status = "중지됨";
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private static Intent getIntentExtra(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) return intent.getParcelableExtra(EXTRA_DATA, Intent.class);
        return intent.getParcelableExtra(EXTRA_DATA);
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "LightView",
                NotificationManager.IMPORTANCE_LOW));
        Intent stop = new Intent(this, LightService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle("LightView 실행 중")
                .setContentText("안경에 패널을 띄우는 중")
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "중지", stopPi).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    // ===== glasses stage =====

    /** The glasses' display: an external/presentation display, never the phone's or our own. */
    static Display findGlassesDisplay(Context ctx) {
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY && !d.getName().startsWith("LightView")) return d;
        }
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY && !d.getName().startsWith("LightView")) return d;
        }
        return null;
    }

    private boolean setupStage() {
        Display glasses = findGlassesDisplay(this);
        if (glasses == null) {
            status = "안경 디스플레이를 못 찾았어요. 안경이 꽂혀 있는지 확인하세요";
            return false;
        }
        Context displayCtx = createDisplayContext(glasses);
        windowCtx = Build.VERSION.SDK_INT >= 30
                ? displayCtx.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                : displayCtx;
        overlayWm = (WindowManager) windowCtx.getSystemService(Context.WINDOW_SERVICE);

        stage = new FrameLayout(windowCtx);
        stage.setBackgroundColor(Color.BLACK);
        phonePanel = new VirtualScreenView(windowCtx);
        phonePanel.setFrameSource(phoneFrames);
        phonePanel.setShowGrid(false);
        phoneFrames.target = phonePanel;
        stage.addView(phonePanel, new FrameLayout.LayoutParams(-1, -1));
        cursorView = new CursorView(windowCtx);
        stage.addView(cursorView, new FrameLayout.LayoutParams(-1, -1));

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.OPAQUE);
        try {
            overlayWm.addView(stage, lp);
        } catch (Exception e) {
            status = "안경 화면에 패널을 못 띄웠어요: " + e.getClass().getSimpleName();
            stage = null;
            return false;
        }
        screenStatus = String.format(Locale.US, "안경 디스플레이 #%d %s", glasses.getDisplayId(), glasses.getName());
        return true;
    }

    /** Runs every display frame on the main thread: places all panels and the cursor. */
    private void applyPose() {
        if (stage == null) return;
        float w = stage.getWidth(), h = stage.getHeight();
        if (w == 0 || h == 0) return;
        float ppd = h / VERTICAL_FOV_DEG;
        float cx = w / 2f, cy = h / 2f;
        float oy = offYaw, op = offPitch;

        stage.setRotation(offRoll);
        phonePanel.setPose(oy, op, 0f);
        if (appPanel != null) appPanel.setPose(wrap(oy - appRelYaw), op - appRelPitch, 0f);
        for (WebPanel p : webPanels) {
            float px = cx + wrap(oy - p.relYaw) * ppd;
            float py = cy + (op - p.relPitch) * ppd;
            p.view.setTranslationX(px - p.view.getWidth() / 2f);
            p.view.setTranslationY(py - p.view.getHeight() / 2f);
        }

        GlassesCamera gc = glassCam;
        if (gc != null && camPanel != null && gc.width() > 0) {
            int wantH = Math.round((float) CAM_PANEL_W * gc.height() / gc.width());
            android.view.ViewGroup.LayoutParams lp = camPanel.view.getLayoutParams();
            if (lp != null && lp.height != wantH) {
                lp.height = wantH;
                camPanel.view.setLayoutParams(lp);
            }
        }

        GlassesCamera gy = greyCam;
        if (gy != null && greyPanel != null && gy.width() > 0) {
            int wantH = Math.round((float) CAM_PANEL_W * gy.height() / gy.width());
            android.view.ViewGroup.LayoutParams lp2 = greyPanel.view.getLayoutParams();
            if (lp2 != null && lp2.height != wantH) {
                lp2.height = wantH;
                greyPanel.view.setLayoutParams(lp2);
            }
        }

        // Cursor: where the head looks, or where the phone points
        float cYaw = oy, cPitch = op;
        if (phonePointerOn && pointerCalibrated) {
            cYaw = pointerRefYaw + wrap(phoneYaw - pointerRefPhoneYaw);
            cPitch = pointerRefPitch + (phonePitch - pointerRefPhonePitch);
        }
        cursorX = cx + wrap(oy - cYaw) * ppd;
        cursorY = cy + (op - cPitch) * ppd;
        cursorView.setCursor(cursorX, cursorY, cursorEnabled, cursorEnabled && panelAtCursor() != null);
    }

    // ===== phone screen capture =====

    @SuppressWarnings("deprecation")
    private int[] phoneScreenSize() {
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
        DisplayMetrics m = new DisplayMetrics();
        d.getRealMetrics(m);
        int w = m.widthPixels, h = m.heightPixels;
        float s = Math.min(1f, (float) MAX_CAPTURE_SIDE / Math.max(w, h));
        int cw = Math.max(2, Math.round(w * s / 2) * 2);
        int ch = Math.max(2, Math.round(h * s / 2) * 2);
        return new int[]{cw, ch, m.densityDpi};
    }

    private void startCapture() {
        int[] size = phoneScreenSize();
        capW = size[0];
        capH = size[1];
        capDpi = size[2];
        captureReader = newCaptureReader(capW, capH);
        captureDisplay = projection.createVirtualDisplay("LightViewCapture", capW, capH, capDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, captureReader.getSurface(), null, captureHandler);
        captureHandler.postDelayed(this::checkRotation, 500);
    }

    private ImageReader newCaptureReader(int w, int h) {
        ImageReader r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        r.setOnImageAvailableListener(phoneFrames::onImage, captureHandler);
        return r;
    }

    private void checkRotation() {
        if (captureDisplay == null) return;
        int[] size = phoneScreenSize();
        if (size[0] != capW || size[1] != capH) {
            capW = size[0];
            capH = size[1];
            ImageReader old = captureReader;
            captureReader = newCaptureReader(capW, capH);
            captureDisplay.resize(capW, capH, capDpi);
            captureDisplay.setSurface(captureReader.getSurface());
            old.close();
        }
        captureHandler.postDelayed(this::checkRotation, 500);
    }

    // ===== IMU =====

    private void openImu() {
        UsbManager um = (UsbManager) getSystemService(Context.USB_SERVICE);
        UsbDevice ov = null;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (LightImu.isOv580(d)) ov = d;
        }
        if (ov == null) {
            imuStatus = "안경 센서가 안 보여요";
        } else if (!um.hasPermission(ov)) {
            imuStatus = "안경 센서 USB 권한이 없어요";
        } else {
            imu = new LightImu(this);
            String err = imu.open(um, ov);
            if (err != null) {
                imuStatus = err;
            } else {
                filter.startCalibration();
                imuStatus = "보정 중... 고개를 가만히 두세요";
                imu.start();
            }
        }
        updateInfo(true);
    }

    @Override
    public void onStatus(String message) {
        imuStatus = message;
        updateInfo(true);
    }

    private static final int LOG_N = 6000; // ~6 s at 1 kHz
    private final float[][] imuLog = new float[LOG_N][];
    private final long[] imuLogT = new long[LOG_N];
    private int imuLogPos, imuLogCount;
    private boolean configSaved;

    @Override
    public void onSample(float gx, float gy, float gz, float ax, float ay, float az, long tsUs) {
        synchronized (imuLog) {
            imuLog[imuLogPos] = new float[]{gx, gy, gz, ax, ay, az};
            imuLogT[imuLogPos] = tsUs;
            imuLogPos = (imuLogPos + 1) % LOG_N;
            if (imuLogCount < LOG_N) imuLogCount++;
        }
        if (!configSaved && imu != null && imu.configJson != null) {
            configSaved = true;
            String where = saveDownload("glasses_config.json", "application/json",
                    imu.configJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            extraStatus = "공장 측정값 저장: " + where + "\n" + summarizeConfig(imu.configJson);
        }
        if (recalibrateRequested) {
            recalibrateRequested = false;
            filter.startCalibration();
            imuStatus = "보정 중... 고개를 가만히 두세요";
        }
        float dt = 0f;
        if (lastTsUs >= 0) dt = (tsUs - lastTsUs) / 1_000_000f;
        lastTsUs = tsUs;
        if (dt <= 0f || dt > 0.1f) dt = 0f;

        if (recenterRequested) {
            recenterRequested = false;
            filter.recenter();
            anchorYaw = anchorPitch = 0f;
            visual.reset();
        }
        filter.update(gx, gy, gz, ax, ay, az, dt);
        if (filter.consumeJustCalibrated()) {
            filter.recenter();
            anchorYaw = anchorPitch = 0f;
            visual.reset();
            imuStatus = "보정 완료";
        }

        float ahead = predictMs / 1000f;
        float headYaw = filter.yaw - visual.offset + filter.rateY * ahead;
        float headPitch = filter.pitch + filter.rateX * ahead;
        float headRoll = filter.roll + filter.rateZ * ahead;

        int m = mode;
        if (m != lastMode) {
            if (lastMode == MODE_FOLLOW) {
                anchorYaw = headYaw;
                anchorPitch = headPitch;
            }
            smoothMoving = false;
            lastMode = m;
        }
        float dy, dp, roll;
        if (m == MODE_FOLLOW) {
            anchorYaw = headYaw;
            anchorPitch = headPitch;
            dy = dp = roll = 0f;
        } else {
            dy = wrap(headYaw - anchorYaw);
            dp = headPitch - anchorPitch;
            if (m == MODE_SMOOTH) {
                if (!smoothMoving && (Math.abs(dy) > SMOOTH_START_YAW || Math.abs(dp) > SMOOTH_START_PITCH)) {
                    smoothMoving = true;
                }
                if (smoothMoving) {
                    float k = Math.min(1f, SMOOTH_SPEED * dt);
                    anchorYaw = wrap(anchorYaw + dy * k);
                    anchorPitch += dp * k;
                    dy = wrap(headYaw - anchorYaw);
                    dp = headPitch - anchorPitch;
                    if (Math.abs(dy) < SMOOTH_STOP && Math.abs(dp) < SMOOTH_STOP) smoothMoving = false;
                }
            }
            roll = headRoll;
        }
        offYaw = dy;
        offPitch = dp;
        offRoll = roll;
        updateInfo(false);
    }

    private static float wrap(float a) {
        while (a > 180f) a -= 360f;
        while (a < -180f) a += 360f;
        return a;
    }

    private void updateInfo(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastInfoMs < 300) return;
        lastInfoMs = now;
        String extra = extraStatus;
        status = imuStatus + "\n" + screenStatus
                + String.format(Locale.US, "\n모드: %s  지연보정 %dms\n캡처 %dx%d   yaw %.1f pitch %.1f",
                MODE_NAMES[mode], predictMs, capW, capH, filter.yaw, filter.pitch)
                + (extra.isEmpty() ? "" : "\n" + extra)
                + (glassCam != null ? String.format(Locale.US, "\n안경 카메라 %dx%d 프레임 %d",
                glassCam.width(), glassCam.height(), glassCam.frameCount()) : "")
                + (greyCam != null ? String.format(Locale.US, "\n흑백 카메라 %dx%d 프레임 %d",
                greyCam.width(), greyCam.height(), greyCam.frameCount()) : "")
                + (visual.enabled ? "\n카메라 밀림 보정: " + visual.status : "");
        VirtualScreenView pp = phonePanel;
        if (pp != null) pp.setInfo(filter.isCalibrating() ? "보정 중... 고개를 가만히 두세요" : "");
    }
}
