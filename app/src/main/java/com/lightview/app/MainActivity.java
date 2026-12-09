package com.lightview.app;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * Control screen on the phone. [시작] walks through the permissions and starts LightService.
 * Also: web panels, the touchpad / phone laser pointer, and the separate-app test.
 */
public class MainActivity extends Activity implements SensorEventListener {

    private static final String ACTION_USB_PERMISSION = "com.lightview.app.USB_PERMISSION";
    private static final String ACTION_CAM_PERMISSION = "com.lightview.app.CAM_PERMISSION";
    private static final int REQ_CAMERA = 1;
    private static final int REQ_NOTIFY = 2;
    private static final int REQ_PROJECTION = 3;

    private UsbManager usbManager;
    private SensorManager sensorManager;
    private TextView statusView;
    private EditText urlBox;
    private View controls;
    private View touchpad;
    private Button pointerButton;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String stepMessage = "안경을 꽂고 [시작]을 누르세요";
    private boolean waitingForOverlay;
    private boolean notifyAsked;
    private final float[] rotation = new float[9];
    private boolean haveRotation;
    /** Which phone axis is the "laser": 0 = top edge (held flat like a remote), 1 = back (held upright). */
    private int pointAxis;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (ACTION_CAM_PERMISSION.equals(intent.getAction())) {
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) cameraButton();
                else stepMessage = "안경 카메라 USB 권한이 거부됐어요";
                return;
            }
            if (ACTION_USB_PERMISSION.equals(intent.getAction())) {
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    proceed();
                } else {
                    stepMessage = "USB 권한이 거부됐어요. [시작]을 다시 누르세요";
                }
            }
        }
    };

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            handler.postDelayed(this, 300);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);

        FrameLayout rootFrame = new FrameLayout(this);
        controls = buildControls();
        rootFrame.addView(controls, new FrameLayout.LayoutParams(-1, -1));
        touchpad = buildTouchpad();
        touchpad.setVisibility(View.GONE);
        rootFrame.addView(touchpad, new FrameLayout.LayoutParams(-1, -1));
        // Keep buttons out from under the status bar / navigation bar (Android 15 draws edge to edge)
        if (Build.VERSION.SDK_INT >= 30) {
            rootFrame.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets b = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                v.setPadding(b.left, b.top, b.right, b.bottom);
                return insets;
            });
        } else {
            rootFrame.setFitsSystemWindows(true);
        }
        setContentView(rootFrame);

        IntentFilter f = new IntentFilter(ACTION_USB_PERMISSION);
        f.addAction(ACTION_CAM_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, f);
        }
    }

    // ===== UI =====

    private View buildControls() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(16, 20, 28));
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("LightView");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        root.addView(title);

        root.addView(row(btn("시작", v -> proceed()),
                btn("중지", v -> stopService(new Intent(this, LightService.class)))));
        root.addView(row(btn("가운데로", v -> withService(LightService::requestRecenter)),
                btn("보정", v -> withService(LightService::requestRecalibrate))));
        root.addView(row(btn("고정", v -> LightService.mode = LightService.MODE_FIXED),
                btn("따라오기", v -> LightService.mode = LightService.MODE_FOLLOW),
                btn("부드럽게", v -> LightService.mode = LightService.MODE_SMOOTH)));
        root.addView(row(btn("지연보정 -", v -> LightService.predictMs = Math.max(0, LightService.predictMs - 10)),
                btn("지연보정 +", v -> LightService.predictMs = Math.min(120, LightService.predictMs + 10))));
        root.addView(row(btn("작게", v -> VirtualScreenView.sizeScale = Math.max(0.4f, VirtualScreenView.sizeScale - 0.1f)),
                btn("크게", v -> VirtualScreenView.sizeScale = Math.min(2.5f, VirtualScreenView.sizeScale + 0.1f))));

        TextView webTitle = new TextView(this);
        webTitle.setText("웹 패널 (바라보는 곳에 생겨요)");
        webTitle.setTextColor(Color.rgb(150, 200, 255));
        webTitle.setPadding(0, pad / 2, 0, 0);
        root.addView(webTitle);
        urlBox = new EditText(this);
        urlBox.setHint("주소나 검색어 (예: m.youtube.com)");
        urlBox.setTextColor(Color.WHITE);
        urlBox.setHintTextColor(Color.GRAY);
        urlBox.setSingleLine(true);
        root.addView(urlBox);
        root.addView(row(btn("패널 추가", v -> withService(s -> s.addWebPanel(url()))),
                btn("주소 열기", v -> withService(s -> s.openInSelected(url())))));
        root.addView(row(btn("뒤로", v -> withService(LightService::goBackSelected)),
                btn("패널 닫기", v -> withService(LightService::closeSelected))));
        root.addView(row(btn("카메라 켜기 / 다음", v -> cameraButton()),
                btn("카메라 끄기", v -> withService(LightService::stopCamera))));
        root.addView(row(btn("흑백 카메라 켜기", v -> withService(sv -> {
                    stepMessage = sv.startGreyCamera();
                    sv.setExtraStatus(stepMessage);
                })),
                btn("흑백 카메라 끄기", v -> withService(LightService::stopGreyCamera))));
        root.addView(row(btn("카메라로 밀림 잡기 켜기/끄기", v -> withService(sv -> {
                    stepMessage = sv.toggleVisualYaw();
                    sv.setExtraStatus(stepMessage);
                }))));
        root.addView(row(btn("진단 저장 (흑백 카메라 켜고 누르기)", v -> withService(sv -> stepMessage = sv.saveDiagnostics()))));
        root.addView(row(btn("사진 찍기", v -> withService(LightService::takePhotoToast)),
                btn("AI에게 물어보기", v -> withService(LightService::askAi))));
        Button qualityBtn = btn("카메라 화질: " + GlassesCamera.QUALITY_NAMES[GlassesCamera.quality], null);
        qualityBtn.setOnClickListener(v -> {
            GlassesCamera.quality = (GlassesCamera.quality + 1) % 3;
            qualityBtn.setText("카메라 화질: " + GlassesCamera.QUALITY_NAMES[GlassesCamera.quality]);
            // restart the camera at the new quality if it is on
            LightService sv = LightService.instance;
            if (sv != null && sv.isGlassesCameraOn()) cameraButton();
        });
        root.addView(row(btn("터치패드 / 포인터", v -> showTouchpad(true)), qualityBtn));

        statusView = new TextView(this);
        statusView.setTextColor(Color.rgb(170, 255, 170));
        statusView.setTypeface(android.graphics.Typeface.MONOSPACE);
        statusView.setTextSize(12);
        root.addView(statusView);

        ScrollView outer = new ScrollView(this);
        outer.setFillViewport(true);
        outer.addView(root);
        return outer;
    }

    private View buildTouchpad() {
        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setBackgroundColor(Color.BLACK);

        pointerButton = btn("폰 포인터: 끔", v -> {
            withService(sv -> sv.setPhonePointer(!LightService.phonePointerOn));
            updatePointerButton();
        });
        pad.addView(row(pointerButton,
                btn("포인터 맞추기", v -> withService(LightService::calibratePointerAuto)),
                btn("돌아가기", v -> showTouchpad(false))));

        TextView area = new TextView(this);
        area.setText("터치패드\n\n탭 = 클릭\n끌기 = 스크롤\n\n폰 포인터를 켜면 폰을 레이저 포인터처럼 겨눠요.\n"
                + "폰을 눕혀서(리모컨처럼) 들어도, 세워서 들어도 돼요.\n"
                + "잡는 방식을 바꾸거나 커서가 어긋나면, 정면을 보고 폰도 정면으로 겨눈 채 [포인터 맞추기].\n"
                + "끄면 고개로 바라보는 곳이 커서예요.");
        area.setTextColor(Color.rgb(90, 90, 90));
        area.setGravity(Gravity.CENTER);
        area.setTextSize(15);
        area.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, lastX, lastY;
            boolean dragging;
            final int slop = ViewConfiguration.get(MainActivity.this).getScaledTouchSlop();

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                LightService s = LightService.instance;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = lastX = e.getX();
                        downY = lastY = e.getY();
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!dragging && Math.hypot(e.getX() - downX, e.getY() - downY) > slop) {
                            dragging = true;
                            if (s != null) s.dragStart();
                        }
                        if (dragging && s != null) s.dragMove(e.getX() - lastX, e.getY() - lastY);
                        lastX = e.getX();
                        lastY = e.getY();
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (s != null) {
                            if (dragging) s.dragEnd();
                            else s.tap();
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        if (dragging && s != null) s.dragEnd();
                        return true;
                }
                return false;
            }
        });
        pad.addView(area, new LinearLayout.LayoutParams(-1, 0, 1f));
        return pad;
    }

    private void showTouchpad(boolean show) {
        touchpad.setVisibility(show ? View.VISIBLE : View.GONE);
        controls.setVisibility(show ? View.GONE : View.VISIBLE);
        LightService.cursorEnabled = show;
        if (show) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        updatePointerButton();
    }

    private void updatePointerButton() {
        pointerButton.setText(LightService.phonePointerOn ? "폰 포인터: 켬" : "폰 포인터: 끔");
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (touchpad.getVisibility() == View.VISIBLE) showTouchpad(false);
        else super.onBackPressed();
    }

    private String url() {
        return urlBox.getText().toString();
    }

    private interface ServiceAction {
        void run(LightService s);
    }

    private void withService(ServiceAction a) {
        LightService s = LightService.instance;
        if (s == null) {
            stepMessage = "먼저 [시작]을 눌러주세요";
            return;
        }
        a.run(s);
    }

    private LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER);
        for (View v : views) r.addView(v, new LinearLayout.LayoutParams(0, -2, 1f));
        return r;
    }

    private Button btn(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    /** Turns the glasses camera on, asking for its USB permission first if needed. */
    private void cameraButton() {
        LightService s = LightService.instance;
        if (s == null) {
            stepMessage = "먼저 [시작]을 눌러주세요";
            return;
        }
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            if (GlassesCamera.isCamera(d) && !usbManager.hasPermission(d)) {
                stepMessage = "안경 카메라 USB 권한을 허용해 주세요";
                Intent i = new Intent(ACTION_CAM_PERMISSION).setPackage(getPackageName());
                int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
                usbManager.requestPermission(d, PendingIntent.getBroadcast(this, 1, i, flags));
                return;
            }
        }
        stepMessage = s.nextCamera();
        s.setExtraStatus(stepMessage);
    }

    // ===== phone laser pointer =====

    @Override
    public void onSensorChanged(SensorEvent event) {
        SensorManager.getRotationMatrixFromVector(rotation, event.values);
        haveRotation = true;
        sendPointer();
    }

    /** Sends where the chosen phone axis points (world frame, z = up) as yaw/pitch. */
    private void sendPointer() {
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
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dy));          // left = +
        float pitch = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, dz)))); // up = +
        LightService s = LightService.instance;
        if (s != null) s.setPhoneOrientation(yaw, pitch);
    }

    /** Picks the phone axis that is closest to level right now, then aligns it with the gaze. */
    private void calibratePointer() {
        if (haveRotation) {
            float topEdgeUp = Math.abs(rotation[7]);   // how vertical the top edge is
            float backUp = Math.abs(rotation[8]);      // how vertical the back is
            pointAxis = topEdgeUp <= backUp ? 0 : 1;
            sendPointer();
        }
        withService(LightService::calibratePointer);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    // ===== separate app test =====

    private void testSeparateApp() {
        LightService s = LightService.instance;
        if (s == null) {
            stepMessage = "먼저 [시작]을 눌러주세요";
            return;
        }
        int id = s.createAppDisplay();
        if (id < 0) {
            stepMessage = "앱 분리 테스트: 별도 화면을 못 만들었어요 (폰이 막고 있음)";
            return;
        }
        String[] candidates = {"com.google.android.youtube", "com.android.chrome", "com.sec.android.app.sbrowser"};
        Intent launch = null;
        String used = null;
        for (String pkg : candidates) {
            launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                used = pkg;
                break;
            }
        }
        if (launch == null) {
            stepMessage = "앱 분리 테스트: 유튜브/크롬을 못 찾았어요";
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        try {
            ActivityOptions opts = ActivityOptions.makeBasic().setLaunchDisplayId(id);
            startActivity(launch, opts.toBundle());
            stepMessage = "앱 분리 테스트: " + used + " 실행 요청함. 오른쪽(약 40도)을 보세요. "
                    + "거기 화면이 나오면 성공, 폰에 뜨면 폰이 막은 거예요";
        } catch (SecurityException e) {
            stepMessage = "앱 분리 테스트: 폰이 막았어요 (SecurityException)";
        } catch (Exception e) {
            stepMessage = "앱 분리 테스트 실패: " + e.getClass().getSimpleName();
        }
        s.setExtraStatus(stepMessage);
    }

    // ===== lifecycle & permissions =====

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
        if (touchpad.getVisibility() == View.VISIBLE) showTouchpad(true);
        if (waitingForOverlay) {
            waitingForOverlay = false;
            if (Settings.canDrawOverlays(this)) proceed();
            else stepMessage = "'다른 앱 위에 표시' 권한이 필요해요. [시작]을 다시 누르세요";
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        sensorManager.unregisterListener(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(usbReceiver);
        LightService.cursorEnabled = false;
        super.onDestroy();
    }

    private UsbDevice findOv580() {
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            if (LightImu.isOv580(d)) return d;
        }
        return null;
    }

    /** Checks each requirement in order and asks for the first missing one. */
    private void proceed() {
        if (LightService.instance != null) {
            stepMessage = "이미 실행 중이에요";
            return;
        }
        UsbDevice ov = findOv580();
        if (ov == null) {
            stepMessage = "안경 센서(05a9:0680)가 안 보여요. 안경을 꽂아주세요";
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            stepMessage = "카메라 권한을 허용해 주세요 (안경 센서 칩 접근에 필요)";
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        if (!usbManager.hasPermission(ov)) {
            stepMessage = "USB 권한을 허용해 주세요";
            Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
            int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            usbManager.requestPermission(ov, PendingIntent.getBroadcast(this, 0, i, flags));
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            stepMessage = "목록에서 LightView를 찾아 '다른 앱 위에 표시'를 켜고 돌아오세요";
            waitingForOverlay = true;
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !notifyAsked
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifyAsked = true;
            stepMessage = "알림 권한을 허용해 주세요 (실행 중 표시용)";
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            return;
        }
        if (LightService.findGlassesDisplay(this) == null) {
            stepMessage = "안경 디스플레이가 안 보여요. 안경 연결을 확인하세요";
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        Intent capture = Build.VERSION.SDK_INT >= 34
                ? mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : mpm.createScreenCaptureIntent();
        stepMessage = "화면 녹화를 허용해 주세요 ('전체 화면' 선택)";
        startActivityForResult(capture, REQ_PROJECTION);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_CAMERA
                && (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED)) {
            stepMessage = "카메라 권한이 없으면 안경 센서에 접근할 수 없어요";
            return;
        }
        proceed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PROJECTION) return;
        if (resultCode != RESULT_OK || data == null) {
            stepMessage = "화면 녹화가 취소됐어요. [시작]을 다시 누르세요";
            return;
        }
        Intent svc = new Intent(this, LightService.class)
                .putExtra(LightService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(LightService.EXTRA_DATA, data);
        startForegroundService(svc);
        stepMessage = "실행 중. 유튜브 등 아무 앱이나 열어보세요";
    }

    private void refreshStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append(stepMessage).append("\n\n");
        if (LightService.instance != null) {
            sb.append(LightService.status).append("\n");
        } else if (!LightService.status.isEmpty()) {
            sb.append("서비스: ").append(LightService.status).append("\n");
        }
        sb.append(String.format(Locale.US, "모드: %s   지연보정 %dms   패널 크기 x%.1f\n\n",
                LightService.MODE_NAMES[LightService.mode], LightService.predictMs, VirtualScreenView.sizeScale));
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        sb.append("디스플레이:\n");
        for (Display d : dm.getDisplays()) {
            sb.append(String.format(Locale.US, " #%d %s %dx%d\n", d.getDisplayId(), d.getName(),
                    d.getMode().getPhysicalWidth(), d.getMode().getPhysicalHeight()));
        }
        // Glasses camera USB details, to see how it can be read
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            if (d.getVendorId() != 0x0817) continue;
            sb.append(String.format(Locale.US, "\n안경 컬러카메라? %04x:%04x\n", d.getVendorId(), d.getProductId()));
            String[] types = {"ctrl", "iso", "bulk", "int"};
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                android.hardware.usb.UsbInterface it = d.getInterface(i);
                sb.append(String.format(Locale.US, " #%d alt%d c%d/%d", it.getId(), it.getAlternateSetting(),
                        it.getInterfaceClass(), it.getInterfaceSubclass()));
                for (int k = 0; k < it.getEndpointCount(); k++) {
                    android.hardware.usb.UsbEndpoint ep = it.getEndpoint(k);
                    sb.append(String.format(Locale.US, " %s-%s%d", types[ep.getType() & 3],
                            ep.getDirection() == android.hardware.usb.UsbConstants.USB_DIR_IN ? "in" : "out",
                            ep.getMaxPacketSize()));
                }
                sb.append("\n");
            }
        }
        statusView.setText(sb.toString());
    }
}
