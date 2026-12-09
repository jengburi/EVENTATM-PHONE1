package com.lightview.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.view.View;

/**
 * The XREAL Light colour camera (USB 0817:0909, UVC with isochronous transfers).
 * Android's Java USB API can't do isochronous transfers, so streaming runs in native
 * code (libuvc + libusb) on the file descriptor from UsbManager.
 */
public class GlassesCamera {

    static {
        System.loadLibrary("lightcam");
    }

    public static final int VID = 0x0817;

    public static boolean isCamera(UsbDevice d) {
        return d.getVendorId() == VID;
    }

    private native String nativeStart(int slot, int fd, int quality);

    private native void nativeStop(int slot);

    /** 0 = colour camera (0817:0909), 1 = grey tracking cameras (OV580 05a9:0680). */
    private final int slot;

    /** 0 = low (clean), 1 = medium, 2 = high (may break up). */
    public static volatile int quality = 0;
    public static final String[] QUALITY_NAMES = {"낮음 (깨끗)", "중간", "높음 (깨질 수 있음)"};

    private UsbDeviceConnection connection;
    private final View view;
    private final Object lock = new Object();
    private Bitmap shown;      // drawn by the view
    private Bitmap spare;      // decoded into next
    private int[] argb;
    private volatile int frameW, frameH;
    private volatile long frames;

    public GlassesCamera(Context ctx) {
        this(ctx, 0);
    }

    public GlassesCamera(Context ctx, int slot) {
        this.slot = slot;
        view = new View(ctx) {
            private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            private final Rect dst = new Rect();

            @Override
            protected void onDraw(Canvas canvas) {
                synchronized (lock) {
                    if (shown == null) {
                        canvas.drawColor(0xff203040);
                        return;
                    }
                    dst.set(0, 0, getWidth(), getHeight());
                    canvas.drawBitmap(shown, null, dst, paint);
                }
            }
        };
    }

    public View view() { return view; }

    /** A copy of the latest picture, or null. */
    public Bitmap snapshot() {
        synchronized (lock) {
            return shown == null ? null : shown.copy(Bitmap.Config.ARGB_8888, false);
        }
    }

    public long frameCount() { return frames; }

    public int width() { return frameW; }

    public int height() { return frameH; }

    /** Returns "OK ..." or "ERR ...". Needs USB permission for the device. */
    public String start(UsbManager manager, UsbDevice device) {
        stop();
        connection = manager.openDevice(device);
        if (connection == null) return "ERR 카메라 USB 장치를 열 수 없어요";
        String r;
        try {
            r = nativeStart(slot, connection.getFileDescriptor(), quality);
        } catch (Throwable t) {
            r = "ERR " + t.getClass().getSimpleName();
        }
        if (r == null || !r.startsWith("OK")) {
            connection.close();
            connection = null;
        }
        return r;
    }

    public void stop() {
        try {
            nativeStop(slot);
        } catch (Throwable ignored) {
        }
        if (connection != null) {
            connection.close();
            connection = null;
        }
    }

    /** Called from the native streaming thread. format: 1 = MJPEG, 2 = YUYV. */
    @SuppressWarnings("unused")
    private volatile byte[] lastRaw;
    private volatile int lastRawW, lastRawH;

    /** The latest unprocessed frame bytes (for diagnostics). */
    public byte[] lastRaw() { return lastRaw; }

    public int lastRawW() { return lastRawW; }

    public int lastRawH() { return lastRawH; }

    /** Gets every raw frame on the camera thread (used for drift correction). */
    public interface RawListener {
        void onRaw(byte[] data, int w, int h);
    }

    public volatile RawListener rawListener;

    private void onFrame(byte[] data, int w, int h, int format) {
        RawListener rl = rawListener;
        if (rl != null) rl.onRaw(data, w, h);
        lastRaw = data;
        lastRawW = w;
        lastRawH = h;
        Bitmap target;
        synchronized (lock) {
            target = spare;
        }
        Bitmap out = null;
        if (format == 1) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inMutable = true;
            if (target != null && target.getWidth() == w && target.getHeight() == h) o.inBitmap = target;
            try {
                out = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            } catch (IllegalArgumentException e) {
                o.inBitmap = null;
                out = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            }
        } else if (slot == 1 || format == 3 || format == 4) {
            out = grey(data, w, h, target);
        } else if (format == 2 && data.length >= w * h * 2) {
            if (target == null || target.getWidth() != w || target.getHeight() != h) {
                target = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            }
            if (argb == null || argb.length != w * h) argb = new int[w * h];
            yuyvToArgb(data, argb, w, h);
            target.setPixels(argb, 0, w, 0, 0, w, h);
            out = target;
        }
        if (out == null) return;
        synchronized (lock) {
            spare = shown;
            shown = out;
        }
        frameW = out.getWidth();
        frameH = out.getHeight();
        frames++;
        view.postInvalidateOnAnimation();
    }

    /**
     * Grey stereo cameras (per ar-drivers-rs): each frame is 640 bytes wide and its rows alternate
     * left camera / right camera (row 0 = left, row 1 = right, ...); the last row pair holds a
     * timestamp. Shown as left | right side by side. A plain 1-byte-per-pixel frame is shown as is.
     */
    private Bitmap grey(byte[] data, int w, int h, Bitmap target) {
        if (w <= 0) return null;
        int totalRows = data.length / w;
        boolean pair = totalRows >= 2 * Math.max(1, h - 1);
        int outW, outH;
        if (pair) {
            outH = totalRows / 2;
            if (w == 640 && outH > 480) outH = 480; // drop the timestamp row
            outW = 2 * w;
        } else {
            outH = Math.min(h, totalRows);
            outW = w;
        }
        if (outH <= 0) return null;
        if (target == null || target.getWidth() != outW || target.getHeight() != outH) {
            target = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        }
        if (argb == null || argb.length != outW * outH) argb = new int[outW * outH];
        for (int y = 0; y < outH; y++) {
            int row = y * outW;
            if (pair) {
                int l = (2 * y) * w, r = (2 * y + 1) * w;
                for (int x = 0; x < w; x++) {
                    int a = data[l + x] & 0xff, b = data[r + x] & 0xff;
                    argb[row + x] = 0xff000000 | (a << 16) | (a << 8) | a;
                    argb[row + w + x] = 0xff000000 | (b << 16) | (b << 8) | b;
                }
            } else {
                int src = y * w;
                for (int x = 0; x < w; x++) {
                    int a = data[src + x] & 0xff;
                    argb[row + x] = 0xff000000 | (a << 16) | (a << 8) | a;
                }
            }
        }
        target.setPixels(argb, 0, outW, 0, 0, outW, outH);
        return target;
    }

    private static void yuyvToArgb(byte[] in, int[] out, int w, int h) {
        int n = w * h;
        for (int i = 0, j = 0; i < n; i += 2, j += 4) {
            int y0 = in[j] & 0xff, u = (in[j + 1] & 0xff) - 128;
            int y1 = in[j + 2] & 0xff, v = (in[j + 3] & 0xff) - 128;
            int rv = (359 * v) >> 8, gu = (88 * u + 183 * v) >> 8, bu = (454 * u) >> 8;
            out[i] = pixel(y0 + rv, y0 - gu, y0 + bu);
            out[i + 1] = pixel(y1 + rv, y1 - gu, y1 + bu);
        }
    }

    private static int pixel(int r, int g, int b) {
        r = r < 0 ? 0 : (r > 255 ? 255 : r);
        g = g < 0 ? 0 : (g > 255 ? 255 : g);
        b = b < 0 ? 0 : (b > 255 ? 255 : b);
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }
}
