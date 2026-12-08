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
}
