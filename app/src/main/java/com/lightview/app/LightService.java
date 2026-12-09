package com.lightview.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Step 2: shows the phone's own screen inside a world-locked panel on the glasses.
 *
 *  - MediaProjection captures the phone display (display 0) into an ImageReader.
 *  - An overlay window is placed on the glasses' display (the external/presentation display),
 *    so the glasses stop mirroring and show only our panel.
 *  - The Light's IMU moves the panel opposite to head motion.
 */
public class LightService extends Service implements LightImu.Listener, VirtualScreenView.FrameSource {

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "com.lightview.app.STOP";

    private static final String CHANNEL = "lightview";
    private static final int MAX_CAPTURE_SIDE = 1280;

    /** 0 = fixed in space, 1 = follows the head, 2 = smooth follow. */
    public static final int MODE_FIXED = 0, MODE_FOLLOW = 1, MODE_SMOOTH = 2;
    static volatile int mode = MODE_FIXED;
    static final String[] MODE_NAMES = {"고정", "따라오기", "부드럽게 따라오기"};

    // Smooth follow: start moving when the panel is this far off-center, stop when close
    private static final float SMOOTH_START_YAW = 12f, SMOOTH_START_PITCH = 9f;
    private static final float SMOOTH_STOP = 1.0f;
    private static final float SMOOTH_SPEED = 3.0f; // 1/s

    /** Latency compensation: draw where the head will be this many ms from now. */
    static volatile int predictMs = 40;

    static volatile LightService instance;
    static volatile String status = "";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final OrientationFilter filter = new OrientationFilter();
    private LightImu imu;

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader reader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private int capW, capH, capDpi;

    private WindowManager overlayWm;
    private VirtualScreenView panel;

    private final Object frameLock = new Object();
    private Bitmap frame;
    private ByteBuffer frameBytes;
    private int frameW, frameH;
    private final Paint framePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect srcRect = new Rect();

    private volatile boolean recenterRequested;
    private volatile boolean recalibrateRequested;
    private long lastTsUs = -1;
    // Where the panel sits in the world (degrees, same frame as filter.yaw/pitch)
    private float anchorYaw, anchorPitch;
    private boolean smoothMoving;
    private int lastMode = MODE_FIXED;
    private String imuStatus = "";
    private String screenStatus = "";
    private long lastInfoMs;

    // ---- control from the activity ----

    void requestRecenter() { recenterRequested = true; }

    void requestRecalibrate() { recalibrateRequested = true; }

    // ---- lifecycle ----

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
        if (projection != null) return START_NOT_STICKY; // already running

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
            setStatus("화면 녹화 권한을 못 받았어요");
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                main.post(() -> stopSelf());
            }
        }, main);

        if (!setupOverlay()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startCapture();
        openImu();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        instance = null;
        if (imu != null) imu.close();
        if (captureHandler != null) captureHandler.removeCallbacksAndMessages(null);
        if (virtualDisplay != null) virtualDisplay.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (captureThread != null) captureThread.quitSafely();
        if (panel != null && overlayWm != null) {
            try {
                overlayWm.removeView(panel);
            } catch (Exception ignored) {
            }
        }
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
                .setContentText("폰 화면을 안경 패널에 띄우는 중")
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

    // ---- glasses display overlay ----

    /** The glasses' display: an external/presentation display, never the phone's own. */
    static Display findGlassesDisplay(Context ctx) {
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        Display[] pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        for (Display d : pres) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
        }
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
        }
        return null;
    }

    private boolean setupOverlay() {
        Display glasses = findGlassesDisplay(this);
        if (glasses == null) {
            setStatus("안경 디스플레이를 못 찾았어요. 안경이 꽂혀 있는지 확인하세요");
            return false;
        }
        Context displayCtx = createDisplayContext(glasses);
        Context windowCtx = Build.VERSION.SDK_INT >= 30
                ? displayCtx.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                : displayCtx;
        overlayWm = (WindowManager) windowCtx.getSystemService(Context.WINDOW_SERVICE);
        panel = new VirtualScreenView(windowCtx);
        panel.setFrameSource(this);
        panel.setShowGrid(false);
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
            overlayWm.addView(panel, lp);
        } catch (Exception e) {
            setStatus("안경 화면에 패널을 못 띄웠어요: " + e.getClass().getSimpleName());
            return false;
        }
        screenStatus = String.format(Locale.US, "안경 디스플레이 #%d %s", glasses.getDisplayId(), glasses.getName());
        return true;
    }

    // ---- screen capture ----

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
        captureThread = new HandlerThread("capture");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());
        int[] size = phoneScreenSize();
        capW = size[0];
        capH = size[1];
        capDpi = size[2];
        reader = newReader(capW, capH);
        virtualDisplay = projection.createVirtualDisplay("LightViewCapture", capW, capH, capDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, captureHandler);
        captureHandler.postDelayed(this::checkRotation, 500);
    }

    private ImageReader newReader(int w, int h) {
        ImageReader r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        r.setOnImageAvailableListener(this::onImage, captureHandler);
        return r;
    }

    /** Follows the phone between portrait and landscape (e.g. full-screen YouTube). */
    private void checkRotation() {
        if (virtualDisplay == null) return;
        int[] size = phoneScreenSize();
        if (size[0] != capW || size[1] != capH) {
            capW = size[0];
            capH = size[1];
            ImageReader old = reader;
            reader = newReader(capW, capH);
            virtualDisplay.resize(capW, capH, capDpi);
            virtualDisplay.setSurface(reader.getSurface());
            old.close();
        }
        captureHandler.postDelayed(this::checkRotation, 500);
    }

    private void onImage(ImageReader r) {
        Image img;
        try {
            img = r.acquireLatestImage();
        } catch (Exception e) {
            return;
        }
        if (img == null) return;
        try {
            Image.Plane plane = img.getPlanes()[0];
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int w = img.getWidth(), h = img.getHeight();
            int bw = rowStride / pixelStride;
            ByteBuffer src = plane.getBuffer();
            synchronized (frameLock) {
                if (frame == null || frame.getWidth() != bw || frame.getHeight() != h) {
                    frame = Bitmap.createBitmap(bw, h, Bitmap.Config.ARGB_8888);
                    frameBytes = ByteBuffer.allocateDirect(bw * h * 4);
                }
                frameBytes.clear();
                if (src.remaining() > frameBytes.capacity()) src.limit(src.position() + frameBytes.capacity());
                frameBytes.put(src);
                frameBytes.rewind();
                frame.copyPixelsFromBuffer(frameBytes);
                frameW = w;
                frameH = h;
            }
        } finally {
            img.close();
        }
        if (panel != null) panel.postInvalidateOnAnimation();
    }

    @Override
    public float frameAspect() {
        synchronized (frameLock) {
            return frame == null || frameH == 0 ? 0f : (float) frameW / frameH;
        }
    }

    @Override
    public void drawFrame(Canvas canvas, RectF dst) {
        synchronized (frameLock) {
            if (frame == null) return;
            srcRect.set(0, 0, frameW, frameH);
            canvas.drawBitmap(frame, srcRect, dst, framePaint);
        }
    }

    // ---- IMU ----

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

        // Predict ahead to hide sensor-to-display delay (rates are in the glasses frame,
        // close enough to yaw/pitch/roll rates for normal head poses)
        float ahead = predictMs / 1000f;
        float headYaw = filter.yaw + filter.rateY * ahead;
        float headPitch = filter.pitch + filter.rateX * ahead;
        float headRoll = filter.roll + filter.rateZ * ahead;
        int m = mode;
        if (m != lastMode) {
            // Leave the panel where it is right now on screen when switching mode
            if (lastMode == MODE_FOLLOW) {
                anchorYaw = headYaw;
                anchorPitch = headPitch;
            }
            smoothMoving = false;
            lastMode = m;
        }
        float offYaw, offPitch, roll;
        if (m == MODE_FOLLOW) {
            anchorYaw = headYaw;
            anchorPitch = headPitch;
            offYaw = offPitch = roll = 0f;
        } else {
            float dy = wrap(headYaw - anchorYaw), dp = headPitch - anchorPitch;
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
            offYaw = dy;
            offPitch = dp;
            roll = headRoll;
        }
        if (panel != null) panel.setPose(offYaw, offPitch, roll);
        updateInfo(false);
    }

    private static float wrap(float a) {
        while (a > 180f) a -= 360f;
        while (a < -180f) a += 360f;
        return a;
    }

    private void setStatus(String s) {
        status = s;
    }

    private void updateInfo(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastInfoMs < 300) return;
        lastInfoMs = now;
        status = imuStatus + "\n" + screenStatus
                + String.format(Locale.US, "\n모드: %s  지연보정 %dms\n캡처 %dx%d   yaw %.1f pitch %.1f",
                MODE_NAMES[mode], predictMs, capW, capH, filter.yaw, filter.pitch);
        // On the glasses, show text only while calibrating
        if (panel != null) panel.setInfo(filter.isCalibrating() ? "보정 중... 고개를 가만히 두세요" : "");
    }
}
