package com.lightview.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.Image;
import android.media.ImageReader;
import android.view.View;

import java.nio.ByteBuffer;

/** Latest picture from an ImageReader (a captured or virtual display), drawable into a panel. */
public class FrameBuffer implements VirtualScreenView.FrameSource {

    private final Object lock = new Object();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect src = new Rect();
    private Bitmap frame;
    private ByteBuffer bytes;
    private int frameW, frameH;
    volatile View target;

    public void onImage(ImageReader r) {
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
            ByteBuffer buf = plane.getBuffer();
            synchronized (lock) {
                if (frame == null || frame.getWidth() != bw || frame.getHeight() != h) {
                    frame = Bitmap.createBitmap(bw, h, Bitmap.Config.ARGB_8888);
                    bytes = ByteBuffer.allocateDirect(bw * h * 4);
                }
                bytes.clear();
                if (buf.remaining() > bytes.capacity()) buf.limit(buf.position() + bytes.capacity());
                bytes.put(buf);
                bytes.rewind();
                frame.copyPixelsFromBuffer(bytes);
                frameW = w;
                frameH = h;
            }
        } finally {
            img.close();
        }
        View t = target;
        if (t != null) t.postInvalidateOnAnimation();
    }

    @Override
    public float frameAspect() {
        synchronized (lock) {
            return frame == null || frameH == 0 ? 0f : (float) frameW / frameH;
        }
    }

    @Override
    public void drawFrame(Canvas canvas, RectF dst) {
        synchronized (lock) {
            if (frame == null) return;
            src.set(0, 0, frameW, frameH);
            canvas.drawBitmap(frame, src, dst, paint);
        }
    }
}
