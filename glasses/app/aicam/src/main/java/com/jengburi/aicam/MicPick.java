package com.jengburi.aicam;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;

/**
 * 마이크 고르기 (설정 '🎤 마이크').
 * 0 = 자동(폰이 정함), 1 = 폰 마이크, 2 = USB 마이크(웹캠 내장·DJI 수신기·핀마이크), 3 = 블루투스(DJI 송신기 직접·이어폰)
 */
public class MicPick {
    public static final String[] NAMES = {"자동", "폰 마이크", "USB (웹캠·DJI 수신기)", "블루투스 (DJI·이어폰)"};

    public static int mode(Context c) { return c.getSharedPreferences("aicam", 0).getInt("micSrc", 0); }
    public static boolean bt(Context c) { return mode(c) == 3; }

    /** 고른 종류의 입력 장치 찾기 (없으면 null) */
    public static AudioDeviceInfo find(Context c) {
        int m = mode(c);
        if (m == 0) return null;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            int t = d.getType();
            if (m == 1 && t == AudioDeviceInfo.TYPE_BUILTIN_MIC) return d;
            if (m == 2 && (t == AudioDeviceInfo.TYPE_USB_DEVICE || t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_ACCESSORY)) return d;
            if (m == 3 && (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET))) return d;
        }
        return null;
    }

    static String label(AudioDeviceInfo d) {
        String n = String.valueOf(d.getProductName());
        int t = d.getType();
        String k = t == AudioDeviceInfo.TYPE_BUILTIN_MIC ? "폰" : (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == 26) ? "블루투스" : "USB";
        return k + " (" + n + ")";
    }

    /** AudioRecord 에 고른 마이크 적용. 기록용 설명을 돌려준다 */
    public static String apply(Context c, AudioRecord r) {
        if (mode(c) == 0) return "자동";
        AudioDeviceInfo d = find(c);
        if (d == null) return NAMES[mode(c)] + " 없음 → 자동";
        try { r.setPreferredDevice(d); } catch (Throwable ignored) { }
        return label(d);
    }

    /** 녹화기(MediaRecorder)에 고른 마이크 적용 */
    public static String apply(Context c, MediaRecorder r) {
        if (mode(c) == 0) return "자동";
        AudioDeviceInfo d = find(c);
        if (d == null) return NAMES[mode(c)] + " 없음 → 자동";
        try { if (Build.VERSION.SDK_INT >= 28) r.setPreferredDevice(d); } catch (Throwable ignored) { }
        return label(d);
    }

    /** 블루투스 마이크를 쓰려면 통화용 연결(SCO)을 켜야 한다. 켰으면 true */
    public static boolean startBt(Context c) {
        if (!bt(c)) return false;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        return AudioQ.useGlassesMic(am, s -> { });
    }

    public static void stopBt(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        AudioQ.releaseGlassesMic(am);
    }
}
