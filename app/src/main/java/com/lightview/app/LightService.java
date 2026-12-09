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
public class LightService extends Service implements LightImu.Listener {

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
        WebView view;
        float relYaw, relPitch; // position relative to the anchor, degrees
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
        if (selected != null) selected.view.loadUrl(normalizeUrl(url));
        else addWebPanel(url);
    }

    void goBackSelected() {
        if (selected != null && selected.view.canGoBack()) selected.view.goBack();
    }

    void closeSelected() {
        if (selected == null) return;
        stage.removeView(selected.view);
        selected.view.destroy();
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
        float[] l = local(p);
        long t = SystemClock.uptimeMillis();
        send(p, t, t, MotionEvent.ACTION_DOWN, l[0], l[1]);
        send(p, t, t + 40, MotionEvent.ACTION_UP, l[0], l[1]);
    }

    void dragStart() {
        dragTarget = panelAtCursor();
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
        MotionEvent e = MotionEvent.obtain(down, time, action, x, y, 0);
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
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        instance = null;
        cursorEnabled = false;
        if (imu != null) imu.close();
        if (captureHandler != null) captureHandler.removeCallbacksAndMessages(null);
        if (captureDisplay != null) captureDisplay.release();
        if (captureReader != null) captureReader.close();
        if (appDisplay != null) appDisplay.release();
        if (appReader != null) appReader.close();
        if (projection != null) projection.stop();
        if (captureThread != null) captureThread.quitSafely();
        for (WebPanel p : webPanels) p.view.destroy();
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
        if (Build.VERSION.SDK_INT >= 29) {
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
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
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

    @Override
    public void onSample(float gx, float gy, float gz, float ax, float ay, float az, long tsUs) {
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
        }
        filter.update(gx, gy, gz, ax, ay, az, dt);
        if (filter.consumeJustCalibrated()) {
            filter.recenter();
            anchorYaw = anchorPitch = 0f;
            imuStatus = "보정 완료";
        }

        float ahead = predictMs / 1000f;
        float headYaw = filter.yaw + filter.rateY * ahead;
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
                + (extra.isEmpty() ? "" : "\n" + extra);
        VirtualScreenView pp = phonePanel;
        if (pp != null) pp.setInfo(filter.isCalibrating() ? "보정 중... 고개를 가만히 두세요" : "");
    }
}
