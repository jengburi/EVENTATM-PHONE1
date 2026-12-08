package com.jengburi.aicam;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * 화면을 끄고 주머니에 넣어도 AI 캠이 계속 동작하게 하는 알림 서비스.
 * (운전 도우미 · 통역 · 라이브 · 녹화 · 지켜보기 중일 때만 켜짐)
 */
public class BgService extends Service {
    static final String CH = "aicam_bg";
    private PowerManager.WakeLock wl;

    public static void start(Context c, String what) {
        Intent i = new Intent(c, BgService.class).putExtra("what", what);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception ignored) { }
    }

    public static void stop(Context c) { try { c.stopService(new Intent(c, BgService.class)); } catch (Exception ignored) { } }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String what = intent != null ? intent.getStringExtra("what") : null;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(new NotificationChannel(CH, "AI 캠 실행 중", NotificationManager.IMPORTANCE_LOW));
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, AiCamActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        Notification n = b.setSmallIcon(R.drawable.ic_launcher_fg)
                .setContentTitle("쟁부리 AI 캠 실행 중")
                .setContentText((what == null ? "" : what + " · ") + "화면을 꺼도 계속 동작해요")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 30)
                startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(7, n);
        } catch (Exception e) {
            try { if (Build.VERSION.SDK_INT >= 30) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE); else startForeground(7, n); } catch (Exception ignored) { }
        }
        if (wl == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aicam:bg");
            wl.acquire(4 * 60 * 60 * 1000L); // 최대 4시간
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (wl != null && wl.isHeld()) wl.release();
        wl = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
