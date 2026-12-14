package com.jengburi.aicam;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * ⏱ 타임랩스: 몇 초마다 한 장씩 모아 두었다가, 끝나면 30fps 영상으로 만든다.
 * (사진은 앱 임시 폴더에만 잠깐 두고, 영상을 만든 뒤 지운다)
 */
public class TimeLapse {
    public static final int FPS = 30;
    private final File dir;
    private int count;

    public TimeLapse(Context c) {
        dir = new File(c.getCacheDir(), "timelapse");
        if (dir.exists()) { File[] fs = dir.listFiles(); if (fs != null) for (File f : fs) f.delete(); }
        dir.mkdirs();
    }

    public int count() { return count; }

    public void add(byte[] jpeg) {
        if (jpeg == null) return;
        try (FileOutputStream o = new FileOutputStream(new File(dir, String.format("%06d.jpg", count)))) { o.write(jpeg); count++; }
        catch (Exception ignored) { }
    }

    public void discard() {
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        count = 0;
    }

    public interface Progress { void at(int done, int total); }

    /** 모은 사진으로 영상 만들기 → 갤러리 Movies/folder. 저장된 주소를 돌려줌 */
    public Uri encode(Context ctx, String folder, String name, Progress pr) throws Exception {
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".jpg"));
        if (fs == null || fs.length < 2) throw new Exception("사진이 너무 적어요 (2장 이상 필요)");
        Arrays.sort(fs);
        BitmapFactory.Options bo = new BitmapFactory.Options();
        bo.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(fs[0].getPath(), bo);
        int w = bo.outWidth, h = bo.outHeight;
        if (w <= 0 || h <= 0) throw new Exception("첫 사진을 읽지 못했어요");
        if (w > 1920) { h = h * 1920 / w; w = 1920; }
        if (h > 1920) { w = w * 1920 / h; h = 1920; }
        w &= ~15; h &= ~15;

        ContentValues v = new ContentValues();
        v.put(MediaStore.Video.Media.DISPLAY_NAME, name + ".mp4");
        v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + folder);
        v.put(MediaStore.Video.Media.IS_PENDING, 1);
        Uri uri = ctx.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new Exception("저장할 곳을 만들지 못했어요");
        MediaCodec codec = null;
        MediaMuxer mux = null;
        boolean ok = false;
        try (ParcelFileDescriptor fd = ctx.getContentResolver().openFileDescriptor(uri, "w")) {
            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            f.setInteger(MediaFormat.KEY_BIT_RATE, w >= 1920 ? 12_000_000 : 6_000_000);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            mux = new MediaMuxer(fd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int track = -1, in = 0;
            boolean inDone = false, outDone = false;
            int[] px = new int[w * h];
            while (!outDone) {
                if (!inDone) {
                    int idx = codec.dequeueInputBuffer(10000);
                    if (idx >= 0) {
                        long pts = in * 1_000_000L / FPS;
                        if (in >= fs.length) {
                            codec.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            Bitmap b = load(fs[in], w, h);
                            Image img = codec.getInputImage(idx);
                            if (b != null && img != null) { b.getPixels(px, 0, w, 0, 0, w, h); fill(img, px, w, h); b.recycle(); }
                            codec.queueInputBuffer(idx, 0, w * h * 3 / 2, pts, 0);
                            in++;
                            if (pr != null && in % 10 == 0) pr.at(in, fs.length);
                        }
                    }
                }
                int o = codec.dequeueOutputBuffer(info, 10000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = mux.addTrack(codec.getOutputFormat()); mux.start(); }
                else if (o >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(o);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                    if (info.size > 0 && track >= 0 && ob != null) { ob.position(info.offset); ob.limit(info.offset + info.size); mux.writeSampleData(track, ob, info); }
                    codec.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                }
            }
            ok = true;
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) { }
            try { if (mux != null) { mux.stop(); mux.release(); } } catch (Exception ignored) { }
            if (ok) { ContentValues d = new ContentValues(); d.put(MediaStore.Video.Media.IS_PENDING, 0); ctx.getContentResolver().update(uri, d, null, null); }
            else ctx.getContentResolver().delete(uri, null, null);
        }
        discard();
        return uri;
    }

    private static Bitmap load(File f, int w, int h) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            int s = 1;
            while (o.outWidth / (s * 2) >= w && o.outHeight / (s * 2) >= h) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
            if (b == null) return null;
            if (b.getWidth() == w && b.getHeight() == h) return b;
            Bitmap sc = Bitmap.createScaledBitmap(b, w, h, true);
            if (sc != b) b.recycle();
            return sc;
        } catch (Throwable e) { return null; }
    }

    /** ARGB → YUV420 (인코더가 원하는 줄 간격에 맞춰 채움) */
    private static void fill(Image img, int[] px, int w, int h) {
        Image.Plane[] p = img.getPlanes();
        ByteBuffer yb = p[0].getBuffer(), ub = p[1].getBuffer(), vb = p[2].getBuffer();
        int yr = p[0].getRowStride(), yp = p[0].getPixelStride();
        int ur = p[1].getRowStride(), up = p[1].getPixelStride();
        int vr = p[2].getRowStride(), vp = p[2].getPixelStride();
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int c = px[row + x];
                int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
                yb.put(y * yr + x * yp, (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16));
                if ((y & 1) == 0 && (x & 1) == 0) {
                    int cx = x >> 1, cy = y >> 1;
                    ub.put(cy * ur + cx * up, (byte) (((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128));
                    vb.put(cy * vr + cx * vp, (byte) (((112 * r - 94 * g - 18 * b + 128) >> 8) + 128));
                }
            }
        }
    }
}
