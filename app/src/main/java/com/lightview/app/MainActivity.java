package com.lightview.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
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
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * Control screen on the phone. [시작] walks through the permissions, then starts LightService,
 * which shows the phone screen in a world-locked panel on the glasses.
 */
public class MainActivity extends Activity {

    private static final String ACTION_USB_PERMISSION = "com.lightview.app.USB_PERMISSION";
    private static final int REQ_CAMERA = 1;
    private static final int REQ_NOTIFY = 2;
    private static final int REQ_PROJECTION = 3;

    private UsbManager usbManager;
    private TextView statusView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String stepMessage = "안경을 꽂고 [시작]을 누르세요";
    private boolean waitingForOverlay;
    private boolean notifyAsked;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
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

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(16, 20, 28));
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("LightView");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        root.addView(title);

        LinearLayout row1 = row();
        addButton(row1, "시작", v -> proceed());
        addButton(row1, "중지", v -> stopService(new Intent(this, LightService.class)));
        root.addView(row1);

        LinearLayout row2 = row();
        addButton(row2, "가운데로", v -> {
            LightService s = LightService.instance;
            if (s != null) s.requestRecenter();
        });
        addButton(row2, "보정", v -> {
            LightService s = LightService.instance;
            if (s != null) s.requestRecalibrate();
        });
        root.addView(row2);

        LinearLayout rowMode = row();
        addButton(rowMode, "고정", v -> LightService.mode = LightService.MODE_FIXED);
        addButton(rowMode, "따라오기", v -> LightService.mode = LightService.MODE_FOLLOW);
        addButton(rowMode, "부드럽게", v -> LightService.mode = LightService.MODE_SMOOTH);
        root.addView(rowMode);

        LinearLayout rowPredict = row();
        addButton(rowPredict, "지연보정 -", v -> LightService.predictMs = Math.max(0, LightService.predictMs - 10));
        addButton(rowPredict, "지연보정 +", v -> LightService.predictMs = Math.min(120, LightService.predictMs + 10));
        root.addView(rowPredict);

        LinearLayout row3 = row();
        addButton(row3, "작게", v -> VirtualScreenView.sizeScale = Math.max(0.4f, VirtualScreenView.sizeScale - 0.1f));
        addButton(row3, "크게", v -> VirtualScreenView.sizeScale = Math.min(2.5f, VirtualScreenView.sizeScale + 0.1f));
        root.addView(row3);

        statusView = new TextView(this);
        statusView.setTextColor(Color.rgb(170, 255, 170));
        statusView.setTypeface(android.graphics.Typeface.MONOSPACE);
        statusView.setTextSize(13);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(statusView);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        TextView help = new TextView(this);
        help.setTextColor(Color.rgb(200, 200, 200));
        help.setTextSize(13);
        help.setText("사용법: [시작] → 권한 허용 → 화면 녹화는 '전체 화면' 선택 → "
                + "고개를 2~3초 가만히. 그다음 유튜브 등 아무 앱이나 여세요. "
                + "폰 화면이 안경 속 공중 패널에 나와요.");
        root.addView(help);
        setContentView(root);

        IntentFilter f = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, f);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
        if (waitingForOverlay) {
            waitingForOverlay = false;
            if (Settings.canDrawOverlays(this)) proceed();
            else stepMessage = "'다른 앱 위에 표시' 권한이 필요해요. [시작]을 다시 누르세요";
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(usbReceiver);
        super.onDestroy();
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER);
        return r;
    }

    private void addButton(LinearLayout parent, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        parent.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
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
        proceed(); // notification permission is optional: continue either way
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
        stepMessage = "실행 중. 이제 유튜브 등 아무 앱이나 열어보세요";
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
        sb.append("USB:\n");
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            String tag = LightImu.isOv580(d) ? " 센서" : "";
            sb.append(String.format(Locale.US, " %04x:%04x%s\n", d.getVendorId(), d.getProductId(), tag));
        }
        statusView.setText(sb.toString());
    }
}
