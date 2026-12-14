package com.jengburi.aicam;

import android.content.Context;
import android.view.Surface;

/** 사진·영상을 찍는 카메라 (USB 웹캠 또는 폰 카메라) — 화면은 이 약속만 보고 동작해요. */
public interface CameraSource {
    void start();
    void stop();
    void setSurface(Surface s);
    boolean isOpen();
    byte[] snapshot();
    byte[] snapshot(int quality);
    byte[] snapshotForAi(int quality);
    int width();
    int height();
    void setQuality(int q);
    boolean isRecording();
    void startRecording(Context ctx, String folder, String name, boolean audio, Cam.RecDone cb);
    void startRecording(Context ctx, String folder, String name, boolean audio, int bitRate, Cam.RecDone cb);
    void stopRecording();

    // ---- 화면 조절 (DJI 앱처럼) ----
    /** 조절 항목: 밝기, 대비, 채도, 선명도, 색온도(왼쪽 차갑게 ~ 오른쪽 따뜻하게), 줌 */
    String[] CTL_KEYS = {"bright", "contrast", "sat", "sharp", "wb", "zoom"};
    String[] CTL_NAMES = {"밝기", "대비", "채도", "선명도", "색온도", "줌"};
    /** 지금 값 0~100. 이 카메라가 지원 안 하면 -1 */
    default int ctlGet(String k) { return -1; }
    /** 0~100 으로 맞추기 (색온도는 자동을 끄고 맞춤) */
    default void ctlSet(String k, int pct) { }
    /** 자동/기본값으로 되돌리기 */
    default void ctlAuto(String k) { }

    // ---- 🎯 자동 프레이밍: 화면의 일부(0~1 비율)만 크게 보여 주고 녹화. null = 전체 ----
    /** 지원하면 true */
    default boolean setCrop(android.graphics.RectF r) { return false; }
    /** AI용 사진이 이미 잘린 화면인지 (폰 카메라는 잘린 화면이 들어옴) */
    default boolean snapshotCropped() { return false; }
}
