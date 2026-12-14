package com.jengburi.glassesai;

import android.media.MediaCodec;
import android.media.MediaFormat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 안경 마이크 소리를 블루투스(BLE)로 바로 받는 마이크 (아이뷰 앱이 쓰는 방식).
 * S1Pro 계열 안경은 0x46 패킷에 Opus(16kHz · 모노 · 20ms) 조각을 실어 보낸다.
 * 통화 연결(SCO)을 안 쓰니 음악 끊김이 없고, 안경 버튼을 누른 순간부터 소리가 들어온다.
 */
public class BleMic {
    static final int RATE = 16000;
    static final int CMD_STREAM = 0x56; // 01 = 보내기 시작(추정), 00 = 그만 (아이뷰 로그에서 확인)

    private final AppCore core;
    private final LinkedBlockingQueue<short[]> q = new LinkedBlockingQueue<>();
    private MediaCodec dec;
    private long pts;
    private int outRate = 48000, outCh = 1;
    private short[] rest;
    private int restPos;
    private volatile boolean on;
    volatile long packets;
    private static volatile boolean decoderBroken;

    private BleMic(AppCore core) { this.core = core; }

    /** 안경 블루투스 음성을 쓸 수 있으면 켜서 돌려준다. 안 되면 null (→ 통화 연결이나 휴대폰 마이크). */
    static BleMic tryStart(AppCore core) {
        if (decoderBroken || !core.prefs.getBoolean("bleMic", true)) return null;
        if (!core.ble.danhai()) return null;
        BleMic m = new BleMic(core);
        if (!m.open()) return null;
        // 버튼으로 시작했으면 이미 소리가 오는 중. 아니면 보내 달라고 요청해 본다.
        if (System.currentTimeMillis() - core.ble.lastAudioAt > 600) {
            try { core.ble.send(GlassesBle.packet(CMD_STREAM, 0x01), false); } catch (Exception ignored) { }
            long end = System.currentTimeMillis() + 1800;
            while (m.packets == 0 && System.currentTimeMillis() < end) {
                try { Thread.sleep(50); } catch (InterruptedException ignored) { }
            }
            if (m.packets == 0) {
                core.log("안경 블루투스 음성이 안 와요 → 다른 마이크로 할게요");
                m.stop();
                return null;
            }
        }
        core.log("🎤 안경 블루투스 마이크 켜짐");
        return m;
    }

    /** 버튼 신호(0x97)와 함께 이미 흐르기 시작한 소리를 바로 담기 시작 (라이브가 연결되는 동안 놓치지 않게). */
    static BleMic attachNow(AppCore core) {
        if (decoderBroken || !core.prefs.getBoolean("bleMic", true) || !core.ble.danhai()) return null;
        BleMic m = new BleMic(core);
        return m.open() ? m : null;
    }

    private boolean open() {
        try {
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1);
            ByteBuffer head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN);
            head.put("OpusHead".getBytes("US-ASCII")).put((byte) 1).put((byte) 1).putShort((short) 0)
                    .putInt(RATE).putShort((short) 0).put((byte) 0);
            head.flip();
            f.setByteBuffer("csd-0", head);
            f.setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 0L));
            f.setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 80_000_000L));
            dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS);
            dec.configure(f, null, null, 0);
            dec.start();
            on = true;
            core.ble.audioSink = this::onOpus;
            return true;
        } catch (Exception e) {
            decoderBroken = true;
            core.log("Opus 해독기를 못 켰어요 (" + e.getMessage() + ") → 다른 마이크로 할게요");
            release();
            return false;
        }
    }

    private synchronized void onOpus(byte[] pkt) {
        if (!on || dec == null || pkt.length == 0) return;
        packets++;
        try {
            int in = dec.dequeueInputBuffer(20_000);
            if (in >= 0) {
                ByteBuffer b = dec.getInputBuffer(in);
                b.clear();
                b.put(pkt);
                dec.queueInputBuffer(in, 0, pkt.length, pts, 0);
                pts += 20_000;
            }
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                int out = dec.dequeueOutputBuffer(info, 0);
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    outRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    outCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    continue;
                }
                if (out < 0) break;
                ByteBuffer ob = dec.getOutputBuffer(out);
                if (ob != null && info.size > 0) {
                    ob.position(info.offset).limit(info.offset + info.size);
                    short[] raw = new short[info.size / 2];
                    ob.order(ByteOrder.nativeOrder()).asShortBuffer().get(raw);
                    q.offer(to16k(raw));
                    while (q.size() > 600) q.poll(); // 12초 넘게 쌓이면 오래된 것부터 버림
                }
                dec.releaseOutputBuffer(out, false);
            }
        } catch (Exception e) {
            if (packets < 5) core.log("안경 음성 해독 오류: " + e.getMessage());
        }
    }

    /** 해독기가 48kHz·스테레오로 내놓아도 16kHz·모노로 맞춤 */
    private short[] to16k(short[] raw) {
        int ch = Math.max(1, outCh);
        int step = Math.max(1, outRate / RATE);
        int frames = raw.length / ch;
        short[] o = new short[frames / step];
        for (int i = 0; i < o.length; i++) {
            int sum = 0;
            for (int k = 0; k < step; k++) for (int c = 0; c < ch; c++) sum += raw[(i * step + k) * ch + c];
            o[i] = (short) (sum / (step * ch));
        }
        return o;
    }

    /** AudioRecord.read 처럼 n개를 채워 준다. 0.4초 동안 아무것도 안 오면 0. */
    public int read(short[] buf, int n) {
        int got = 0;
        while (got < n && on) {
            if (rest == null || restPos >= rest.length) {
                short[] next;
                try { next = q.poll(got == 0 ? 400 : 200, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { break; }
                if (next == null) break;
                rest = next; restPos = 0;
            }
            int c = Math.min(n - got, rest.length - restPos);
            System.arraycopy(rest, restPos, buf, got, c);
            got += c; restPos += c;
        }
        return got;
    }

    public void stop() {
        on = false;
        if (core.ble.audioSink != null) core.ble.audioSink = null;
        new Thread(() -> { try { core.ble.send(GlassesBle.packet(CMD_STREAM, 0x00), false); } catch (Exception ignored) { } }).start();
        release();
    }

    private synchronized void release() {
        if (dec != null) { try { dec.stop(); } catch (Exception ignored) { } try { dec.release(); } catch (Exception ignored) { } dec = null; }
    }
}
