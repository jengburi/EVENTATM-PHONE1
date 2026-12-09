package com.lightview.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.util.Locale;

/**
 * Step 1 test app: does the S24 see the Light's sensors, and can we hold a screen still in space?
 */
public class MainActivity extends Activity implements LightImu.Listener {

    private static final String ACTION_USB_PERMISSION = "com.lightview.app.USB_PERMISSION";
    private static final long CALIBRATION_US = 2_000_000; // keep head still for 2 s

    private UsbManager usbManager;
    private LightImu imu;
    private VirtualScreenView screen;

    // Orientation state (degrees), only touched on the IMU thread except reset flags
    private float yaw, pitch, roll;
    private final OrientationFilter filter = new OrientationFilter();
    private double sumX, sumY, sumZ;
    private int biasCount;
    private long calibStartUs = -1;
    private long lastTsUs = -1;
    private volatile boolean recenterRequested;
    private volatile boolean recalibrateRequested;
    private volatile boolean flipYaw, flipPitch, rollEnabled = true;

    // For the info overlay
    private volatile String status = "안경을 꽂고 [연결]을 누르세요";
    private volatile String deviceList = "";
    private int sampleCount;
    private long rateWindowStartMs;
    private float rateHz;
    private float lastGx, lastGy, lastGz, lastAx, lastAy, lastAz;
    private long lastInfoMs;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                UsbDevice device = getDeviceExtra(intent);
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (device != null && granted) {
                    openDevice(device);
                } else {
                    setStatus("USB 권한이 거부됐어요. [연결]을 다시 누르세요");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice device = getDeviceExtra(intent);
                if (device != null && LightImu.isOv580(device)) {
                    imu.close();
                    setStatus("안경이 분리됐어요");
                }
                refreshDeviceList();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        imu = new LightImu(this);

        FrameLayout root = new FrameLayout(this);
        screen = new VirtualScreenView(this);
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        addButton(buttons, "연결", v -> connect());
        addButton(buttons, "가운데로", v -> recenterRequested = true);
        addButton(buttons, "보정", v -> recalibrateRequested = true);
        addButton(buttons, "좌우반전", v -> flipYaw = !flipYaw);
        addButton(buttons, "상하반전", v -> flipPitch = !flipPitch);
        addButton(buttons, "기울기", v -> rollEnabled = !rollEnabled);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(buttons, lp);
        setContentView(root);
        hideSystemUi();

        IntentFilter usbFilter = new IntentFilter(ACTION_USB_PERMISSION);
        usbFilter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, usbFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, usbFilter);
        }

        refreshDeviceList();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent != null && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            refreshDeviceList();
            connect();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
    }

    @Override
    protected void onDestroy() {
        imu.close();
        unregisterReceiver(usbReceiver);
        super.onDestroy();
    }

    private void addButton(LinearLayout parent, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setAlpha(0.55f);
        b.setOnClickListener(l);
        parent.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    @SuppressWarnings("deprecation")
    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @SuppressWarnings("deprecation")
    private static UsbDevice getDeviceExtra(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        }
        return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    /** Lists every USB device the phone sees: the key diagnostic on the S24. */
    private void refreshDeviceList() {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            n++;
            String tag = "";
            if (LightImu.isOv580(d)) tag = "  <- 센서(OV580)";
            else if (d.getVendorId() == LightImu.MCU_VID && d.getProductId() == LightImu.MCU_PID)
                tag = "  <- 안경 컨트롤러(MCU)";
            sb.append(String.format(Locale.US, "USB %04x:%04x  인터페이스 %d개%s\n",
                    d.getVendorId(), d.getProductId(), d.getInterfaceCount(), tag));
            if (LightImu.isOv580(d)) {
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    UsbInterface it = d.getInterface(i);
                    sb.append(String.format(Locale.US, "   #%d class=%d ep=%d\n",
                            it.getId(), it.getInterfaceClass(), it.getEndpointCount()));
                }
            }
        }
        if (n == 0) sb.append("USB 장치가 하나도 안 보여요\n");
        deviceList = sb.toString();
        updateInfo(true);
    }

    private UsbDevice findOv580() {
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            if (LightImu.isOv580(d)) return d;
        }
        return null;
    }

    private void connect() {
        refreshDeviceList();
        UsbDevice device = findOv580();
        if (device == null) {
            setStatus("라이트 센서(05a9:0680)가 안 보여요");
            return;
        }
        if (usbManager.hasPermission(device)) {
            openDevice(device);
            return;
        }
        // The OV580 has camera (UVC) interfaces: Android auto-denies USB permission
        // unless the app already holds CAMERA permission.
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            setStatus("카메라 권한을 허용해 주세요 (안경 센서 칩 접근에 필요)");
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        Intent intent = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, intent, flags);
        setStatus("USB 권한을 허용해 주세요");
        usbManager.requestPermission(device, pi);
    }

    private static final int REQ_CAMERA = 1;

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_CAMERA) return;
        if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            connect();
        } else {
            setStatus("카메라 권한이 없으면 안경 센서에 접근할 수 없어요. [연결]을 다시 누르세요");
        }
    }

    private void openDevice(UsbDevice device) {
        String error = imu.open(usbManager, device);
        if (error != null) {
            setStatus(error);
            return;
        }
        recalibrateRequested = true;
        setStatus("연결됨. 2초 동안 고개를 가만히 두세요");
        imu.start();
    }

    private void setStatus(String s) {
        status = s;
        updateInfo(true);
    }

    // ---- IMU callbacks (background thread) ----

    @Override
    public void onStatus(String message) {
        setStatus(message);
    }

    @Override
    public void onSample(float gx, float gy, float gz, float ax, float ay, float az, long tsUs) {
        lastGx = gx; lastGy = gy; lastGz = gz;
        lastAx = ax; lastAy = ay; lastAz = az;

        long nowMs = System.currentTimeMillis();
        sampleCount++;
        if (rateWindowStartMs == 0) rateWindowStartMs = nowMs;
        if (nowMs - rateWindowStartMs >= 1000) {
            rateHz = sampleCount * 1000f / (nowMs - rateWindowStartMs);
            sampleCount = 0;
            rateWindowStartMs = nowMs;
        }

        if (recalibrateRequested) {
            recalibrateRequested = false;
            calibStartUs = tsUs;
            sumX = sumY = sumZ = 0;
            biasCount = 0;
            status = "보정 중... 고개를 가만히 두세요";
        }

        float dt = 0f;
        if (lastTsUs >= 0) dt = (tsUs - lastTsUs) / 1_000_000f;
        lastTsUs = tsUs;
        if (dt <= 0f || dt > 0.1f) dt = 0f; // skip bad/huge gaps

        if (calibStartUs >= 0) {
            sumX += gx; sumY += gy; sumZ += gz;
            biasCount++;
            if (tsUs - calibStartUs >= CALIBRATION_US && biasCount > 0) {
                filter.setBias((float) (sumX / biasCount), (float) (sumY / biasCount),
                        (float) (sumZ / biasCount));
                filter.reset();
                calibStartUs = -1;
                status = "보정 완료. 고개를 돌려보세요";
            }
        } else {
            if (recenterRequested) {
                recenterRequested = false;
                filter.recenter();
            }
            filter.update(gx, gy, gz, ax, ay, az, dt);
            yaw = filter.yaw;
            pitch = filter.pitch;
            roll = filter.roll;
        }

        screen.setPose(flipYaw ? -yaw : yaw, flipPitch ? -pitch : pitch, rollEnabled ? roll : 0f);
        updateInfo(false);
    }

    private void updateInfo(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastInfoMs < 150) return;
        lastInfoMs = now;
        String text = status + "\n"
                + String.format(Locale.US, "수신 %.0f Hz   yaw %.1f  pitch %.1f  roll %.1f\n",
                rateHz, yaw, pitch, roll)
                + String.format(Locale.US, "gyro %.2f %.2f %.2f  acc %.2f %.2f %.2f\n",
                lastGx, lastGy, lastGz, lastAx, lastAy, lastAz)
                + String.format(Locale.US, "bias %.2f %.2f %.2f  회전 %.1f deg/s\n",
                filter.biasX(), filter.biasY(), filter.biasZ(), filter.rateDeg)
                + deviceList;
        if (screen != null) screen.setInfo(text);
    }
}
