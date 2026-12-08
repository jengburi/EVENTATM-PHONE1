package com.jengburi.glassesai;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * S1Pro 안경 BLE 명령 채널 (서비스 0xAA12).
 * 패킷: 보내기 AB 55 00 LEN CMD DATA.. CHK / 받기 AC 55 00 LEN CMD DATA.. CHK
 * CHK = (CMD + DATA) 합의 하위 1바이트, LEN = CMD+DATA+CHK 바이트 수.
 * 모든 메서드는 백그라운드 스레드에서 호출해야 한다(블로킹).
 */
@SuppressLint("MissingPermission")
public class GlassesBle {
    static final UUID SERVICE = uuid16(0xAA12);
    static final UUID CMD_CHAR = uuid16(0xAA13);
    static final UUID NOTIFY_CHAR = uuid16(0xAA14);
    static final UUID NOTIFY2_CHAR = uuid16(0xAA15);
    static final UUID CCCD = uuid16(0x2902);

    public static final int CMD_TAKE_PHOTO = 0x22;   // DATA 0x30
    public static final int EVT_MEDIA_COUNT = 0x42;   // 촬영 완료/미디어 개수
    public static final int CMD_WIFI_ON = 0x39;       // DATA 0x30 (AP 모드)
    public static final int EVT_WIFI_SSID = 0x25;     // ASCII SSID
    public static final int CMD_TRANSFER_END = 0x44;  // DATA 0x30 0x01 = 닫기(파일 유지)

    public interface Log { void log(String s); }
    /** 안경에서 오는 모든 알림 패킷을 받는 리스너 (버튼 감지용). */
    public interface PacketListener { void onPacket(byte[] p); }
    public volatile PacketListener listener;

    private final Context ctx;
    private final Log log;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic cmdChar;
    private final LinkedBlockingQueue<byte[]> packets = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<String> gattEvents = new LinkedBlockingQueue<>();

    public GlassesBle(Context ctx, Log log) { this.ctx = ctx; this.log = log; }

    static UUID uuid16(int v) {
        return UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", v));
    }

    public static byte[] packet(int cmd, int... data) {
        byte[] p = new byte[4 + 1 + data.length + 1];
        p[0] = (byte) 0xAB; p[1] = 0x55; p[2] = 0x00; p[3] = (byte) (data.length + 2);
        p[4] = (byte) cmd;
        int sum = cmd;
        for (int i = 0; i < data.length; i++) { p[5 + i] = (byte) data[i]; sum += data[i]; }
        p[p.length - 1] = (byte) (sum & 0xFF);
        return p;
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02X", x));
        return sb.toString();
    }

    public boolean isConnected() { return gatt != null && cmdChar != null; }

    /** 같은 방식(DANHAI)으로 알려진 안경 이름 앞부분 */
    static final String[] KNOWN = {"S1PRO", "M88", "XKTWO", "AG66", "AIMB"};

    /** 앱에서 고른 안경 주소 (비어 있으면 이름으로 자동 선택) */
    public volatile String preferredAddress = "";

    /** 페어링된 블루투스 기기 목록 (이름, 주소) */
    public java.util.List<String[]> bondedList() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            for (BluetoothDevice d : bm.getAdapter().getBondedDevices())
                out.add(new String[]{d.getName() == null ? "(이름 없음)" : d.getName(), d.getAddress()});
        } catch (Exception ignored) { }
        return out;
    }

    /** 고른 안경 → 없으면 S1Pro/M88 이름으로 자동 선택. */
    public synchronized void connect() throws Exception {
        if (isConnected()) return;
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm.getAdapter();
        if (ad == null || !ad.isEnabled()) throw new Exception("블루투스가 꺼져 있어요");
        BluetoothDevice dev = null;
        String pref = preferredAddress;
        for (BluetoothDevice d : ad.getBondedDevices()) {
            if (!pref.isEmpty() && pref.equalsIgnoreCase(d.getAddress())) { dev = d; break; }
        }
        // XK 처럼 휴대폰 블루투스 설정에 페어링하지 않는 안경: 주소로 바로 연결
        if (dev == null && !pref.isEmpty() && BluetoothAdapter.checkBluetoothAddress(pref.toUpperCase())) dev = ad.getRemoteDevice(pref.toUpperCase());
        boolean auto = pref.isEmpty();
        if (dev == null) {
            for (BluetoothDevice d : ad.getBondedDevices()) {
                String n = d.getName() == null ? "" : d.getName().toUpperCase().replace(" ", "");
                for (String k : KNOWN) if (n.startsWith(k) || n.contains(k)) { dev = d; break; }
                if (dev != null) break;
            }
        }
        if (dev == null) dev = firstXk(ad);
        if (dev == null) throw new Exception("연결할 안경을 찾지 못했어요. 설정 → 사용할 안경에서 안경을 골라 주세요");
        try {
            connectTo(dev);
        } catch (Exception e) {
            // 자동일 때: 페어링된 S1Pro/M88 이 꺼져 있으면 주변 XK 안경으로 한 번 더
            if (!auto) throw e;
            BluetoothDevice x = firstXk(ad);
            if (x == null || x.getAddress().equals(dev.getAddress())) throw e;
            connectTo(x);
        }
    }

    private BluetoothDevice firstXk(BluetoothAdapter ad) {
        java.util.List<String[]> l = scanXk(5);
        return l.isEmpty() ? null : ad.getRemoteDevice(l.get(0)[1]);
    }

    /** 주변 XK two mini 안경 찾기 (이름 또는 서비스 UUID). 결과: (이름, 주소) */
    public java.util.List<String[]> scanXk(int sec) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            android.bluetooth.le.BluetoothLeScanner sc = bm.getAdapter().getBluetoothLeScanner();
            if (sc == null) return out;
            android.bluetooth.le.ScanCallback cb = new android.bluetooth.le.ScanCallback() {
                @Override public void onScanResult(int type, android.bluetooth.le.ScanResult r) {
                    try {
                        String name = r.getDevice().getName();
                        android.bluetooth.le.ScanRecord rec = r.getScanRecord();
                        if (name == null && rec != null) name = rec.getDeviceName();
                        boolean byUuid = false;
                        if (rec != null && rec.getServiceUuids() != null)
                            for (android.os.ParcelUuid u : rec.getServiceUuids()) if (AIX_SERVICE.equals(u.getUuid()) || CS_SERVICE.equals(u.getUuid())) byUuid = true;
                        String n = name == null ? "" : name.toUpperCase().replace(" ", "");
                        if (!byUuid && !n.contains("XKTWO") && !n.contains("AIMB")) return;
                        synchronized (out) {
                            if (seen.add(r.getDevice().getAddress()))
                                out.add(new String[]{name == null ? "XK 안경" : name, r.getDevice().getAddress()});
                        }
                    } catch (Exception ignored) { }
                }
            };
            android.bluetooth.le.ScanSettings st = new android.bluetooth.le.ScanSettings.Builder()
                    .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            sc.startScan(null, st, cb);
            long end = System.currentTimeMillis() + sec * 1000L;
            while (System.currentTimeMillis() < end) {
                Thread.sleep(250);
                synchronized (out) { if (!out.isEmpty() && System.currentTimeMillis() > end - sec * 500L) break; }
            }
            sc.stopScan(cb);
        } catch (Exception e) { log.log("주변 안경 찾기 실패: " + e.getMessage()); }
        return out;
    }

    private void connectTo(BluetoothDevice dev) throws Exception {
        log.log("안경 연결 중: " + dev.getName());
        if (gatt != null) { try { gatt.close(); } catch (Exception ignored) { } gatt = null; }
        gattEvents.clear();
        gatt = dev.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE);
        waitEvent("connected", 15);
        try { if (gatt.requestMtu(512)) waitEvent("mtu", 5); } catch (Exception e) { log.log("MTU 요청 응답 없음 (계속 진행)"); }
        gatt.discoverServices();
        waitEvent("services", 15);
        aix = false; cs = false;
        BluetoothGattService s = gatt.getService(SERVICE);
        BluetoothGattService j = gatt.getService(JY_CAM_SERVICE);
        if (s != null) {
            jianyun = false;
            String dn = dev.getName() == null ? "" : dev.getName();
            p2pName = dn.toUpperCase().startsWith("AG66") ? dn : "";
            cmdChar = s.getCharacteristic(CMD_CHAR);
            enableNotify(s.getCharacteristic(NOTIFY_CHAR));
            enableNotify(s.getCharacteristic(NOTIFY2_CHAR));
            log.log(p2pName.isEmpty() ? "안경 연결 완료 (S1Pro 방식)" : "안경 연결 완료 (AG66 · 와이파이 다이렉트 방식)");
        } else if (j != null) {
            jianyun = true;
            cmdChar = j.getCharacteristic(JY_CAM_WRITE);
            enableNotify(j.getCharacteristic(JY_CAM_NOTIFY));
            BluetoothGattService base = gatt.getService(JY_BASE_SERVICE);
            if (base != null) {
                enableNotify(base.getCharacteristic(JY_BASE_NOTIFY));
                jyBaseWrite = base.getCharacteristic(JY_BASE_WRITE);
            }
            jyName = dev.getName() == null ? "M88" : dev.getName();
            jyMac = dev.getAddress().replace(":", "");
            log.log("안경 연결 완료 (M88 방식)");
        } else if (gatt.getService(AIX_SERVICE) != null) {
            BluetoothGattService x = gatt.getService(AIX_SERVICE);
            jianyun = false;
            aix = true;
            aixBuf.reset();
            cmdChar = x.getCharacteristic(AIX_WRITE);
            if (cmdChar == null) throw new Exception("XK 안경 쓰기 통로를 찾지 못했어요");
            enableNotify(x.getCharacteristic(AIX_NOTIFY));
            BluetoothGattService bs = gatt.getService(BATT_SERVICE);
            if (bs != null) {
                battChar = bs.getCharacteristic(BATT_LEVEL);
                try { enableNotify(battChar); } catch (Exception ignored) { }
            }
            log.log("안경 연결 완료 (XK two mini 방식)");
            requestBattery();
        } else if (gatt.getService(CS_SERVICE) != null) {
            BluetoothGattService x = gatt.getService(CS_SERVICE);
            jianyun = false;
            cmdChar = x.getCharacteristic(CS_WRITE);
            if (cmdChar == null) throw new Exception("G7 안경 쓰기 통로를 찾지 못했어요");
            synchronized (csBuf) { csBuf.reset(); }
            cs = true;
            enableNotify(x.getCharacteristic(CS_NOTIFY));
            csName = dev.getName() == null ? "AIMB G7" : dev.getName();
            log.log("안경 연결 완료 (AIMB G7 방식)");
            csInit();
        } else {
            throw new Exception("이 안경의 명령 통로(AA12 / 57FF / 7E40 / C5A0)를 찾지 못했어요. 아직 지원하지 않는 방식이에요");
        }
    }

    // ---- M88 (JIANYUN) 방식 ----
    static final UUID JY_BASE_SERVICE = uuid16(0x56FF), JY_BASE_NOTIFY = uuid16(0x33F4), JY_BASE_WRITE = uuid16(0x33F3);
    private BluetoothGattCharacteristic jyBaseWrite;
    private String jyName = "M88", jyMac = "";

    /** M88 기본 채널(33F3)로 20바이트 명령 */
    void sendBase(byte[] p20) throws Exception {
        if (!isConnected()) connect();
        if (jyBaseWrite == null) throw new Exception("M88 기본 채널을 찾지 못했어요");
        jyBaseWrite.setValue(p20);
        jyBaseWrite.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        gattEvents.clear();
        if (!gatt.writeCharacteristic(jyBaseWrite)) throw new Exception("명령 전송 실패");
        waitEvent("write", 5);
        log.log("→ " + hex(p20));
    }
    static byte[] p20(int... b) { byte[] p = new byte[20]; for (int i = 0; i < b.length; i++) p[i] = (byte) b[i]; return p; }
    static final UUID JY_CAM_SERVICE = uuid16(0x57FF), JY_CAM_WRITE = uuid16(0x33F5), JY_CAM_NOTIFY = uuid16(0x33F6);
    public volatile boolean jianyun;
    /** AG66 처럼 와이파이 다이렉트로 사진을 주는 안경의 블루투스 이름 (아니면 빈 문자열) */
    public volatile String p2pName = "";
    /** M88 은 아직 사진을 휴대폰으로 가져오는 방법을 모름 */
    public boolean canFetchPhoto() { return true; }

    /** M88 명령: TT 00 01 00 01 00 01 00 VV + 0 채움 (20바이트) */
    static byte[] jyPacket(int type, int value) {
        byte[] p = new byte[20];
        p[0] = (byte) type; p[2] = 1; p[4] = 1; p[6] = 1; p[8] = (byte) value;
        return p;
    }

    /** M88 AI 버튼 신호인지 (01 00 01 00 01 00 01 00 01) */
    public static boolean isJyAiButton(byte[] p) {
        return p.length >= 9 && p[0] == 1 && p[1] == 0 && p[2] == 1 && p[4] == 1 && p[6] == 1 && p[8] == 1;
    }

    /** M88 안경이 자체 AI 모드로 들어가지 않게 바로 끝내기 */
    public void jyEndAiSession() {
        try { send(jyPacket(0x08, 0x00)); } catch (Exception ignored) { }
    }

    // ---- XK two mini (AIXcore) 방식 ----
    // 틀: CD | 길이(2)=전체-3 | 종류 | 01 | 키 | 데이터길이(2) | 데이터  (빅엔디언, 체크섬 없음)
    static final UUID AIX_SERVICE = UUID.fromString("7e400001-b5a3-f393-e0a9-e50e24dcca9d");
    static final UUID AIX_WRITE = UUID.fromString("7e400002-b5a3-f393-e0a9-e50e24dcca9d");
    static final UUID AIX_NOTIFY = UUID.fromString("7e400003-b5a3-f393-e0a9-e50e24dcca9d");
    static final UUID BATT_SERVICE = uuid16(0x180F), BATT_LEVEL = uuid16(0x2A19);
    public volatile boolean aix;
    private BluetoothGattCharacteristic battChar;
    private final java.io.ByteArrayOutputStream aixBuf = new java.io.ByteArrayOutputStream();
    private final LinkedBlockingQueue<byte[]> aixFrames = new LinkedBlockingQueue<>();
    private final java.util.concurrent.atomic.AtomicBoolean aixBusy = new java.util.concurrent.atomic.AtomicBoolean();

    /** 안경이 스스로 보낸 사진(안경 버튼으로 찍은 것)을 받는 리스너 */
    public interface FileListener { void onFile(byte[] jpeg); }
    public volatile FileListener fileListener;

    static byte[] aixFrame(int type, int key, int... data) {
        int total = 8 + data.length;
        byte[] p = new byte[total];
        p[0] = (byte) 0xCD; p[1] = (byte) ((total - 3) >> 8); p[2] = (byte) (total - 3);
        p[3] = (byte) type; p[4] = 1; p[5] = (byte) key;
        p[6] = (byte) (data.length >> 8); p[7] = (byte) data.length;
        for (int i = 0; i < data.length; i++) p[8 + i] = (byte) data[i];
        return p;
    }
    static byte[] aixSet(int... data) { return aixFrame(0x12, 0x2E, data); }
    /** 파일 틀 응답 (종류 26, 키 01) */
    private void aixFileReply(int... data) throws Exception { send(aixFrame(0x26, 0x01, data), false); }

    /** 알림 조각을 모아 완성된 틀만 넘긴다 */
    private void aixFeed(byte[] v) {
        synchronized (aixBuf) {
            if (aixBuf.size() == 0 && (v.length == 0 || (v[0] & 0xFF) != 0xCD)) return; // 틀 시작이 아니면 버림
            aixBuf.write(v, 0, v.length);
            while (true) {
                byte[] b = aixBuf.toByteArray();
                if (b.length < 3) return;
                if ((b[0] & 0xFF) != 0xCD) { aixBuf.reset(); return; }
                int total = (((b[1] & 0xFF) << 8) | (b[2] & 0xFF)) + 3;
                if (b.length < total) return;
                byte[] f = java.util.Arrays.copyOf(b, total);
                aixBuf.reset();
                if (b.length > total) aixBuf.write(b, total, b.length - total);
                onAixFrame(f);
            }
        }
    }

    private void onAixFrame(byte[] f) {
        boolean file = f.length >= 9 && (f[3] & 0xFF) == 0x26;
        if (file && (f[5] & 0xFF) == 0x02) return; // AI 음성 스트림은 아직 안 씀
        if (file && (f[5] & 0xFF) == 0x01) {
            aixFrames.offer(f);
            // 앱이 요청하지 않았는데 사진이 오기 시작 → 안경 버튼으로 찍은 것
            if ((f[8] & 0xFF) == 0x00 && aixBusy.compareAndSet(false, true)) {
                new Thread(() -> {
                    try {
                        byte[] jpeg = aixReceive(15);
                        FileListener l = fileListener;
                        if (jpeg != null && l != null) l.onFile(jpeg);
                    } catch (Exception e) { log.log("안경 사진 받기 실패: " + e.getMessage()); }
                    finally { aixBusy.set(false); }
                }).start();
            }
            return;
        }
        packets.offer(f);
        PacketListener l = listener;
        if (l != null) { try { l.onPacket(f); } catch (Exception ignored) { } }
    }

    static long sum(byte[] b, int off, int len) {
        long s = 0;
        for (int i = 0; i < len; i++) s += b[off + i] & 0xFF;
        return s & 0xFFFFFFFFL;
    }
    static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    /** 안경이 보내는 파일 하나를 끝까지 받는다 (START → DATA… → COMPLETE). */
    private byte[] aixReceive(int sec) throws Exception {
        java.util.TreeMap<Integer, byte[]> chunks = new java.util.TreeMap<>();
        long size = -1;
        boolean started = false;
        long end = System.currentTimeMillis() + sec * 1000L;
        while (true) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) throw new Exception(started ? "사진 받는 중 시간이 초과됐어요" : "안경이 사진을 보내지 않았어요");
            byte[] f = aixFrames.poll(left, TimeUnit.MILLISECONDS);
            if (f == null) continue;
            int inner = ((f[6] & 0xFF) << 8) | (f[7] & 0xFF);
            if (inner < 1 || f.length < 8 + inner) continue;
            int cmd = f[8] & 0xFF;
            int d0 = 9, dlen = inner - 1;
            if (cmd == 0x00) { // TRANSFER_START: TLV
                started = true; chunks.clear();
                for (int i = d0; i < d0 + dlen; ) {
                    int tag = f[i] & 0xFF;
                    if (tag == 0x07 && i + 5 <= d0 + dlen) { size = u32(f, i + 1); i += 5; }
                    else if (tag == 0x08 || tag == 0x0B) i += 2;
                    else if (tag == 0x09 && i + 1 < d0 + dlen) i += 2 + (f[i + 1] & 0xFF);
                    else if (tag == 0x0A) i += 3;
                    else break;
                }
                log.log("안경 사진 받기 시작" + (size > 0 ? " (" + size / 1024 + "KB)" : ""));
                aixFileReply(0x02);
                end = System.currentTimeMillis() + Math.max(sec, 20) * 1000L;
            } else if (cmd == 0x0A) { // FILE_DATA: 조각 + 번호(2) + 체크섬(4)
                if (dlen < 7) { aixFileReply(0x05); continue; }
                int n = dlen - 6;
                int idx = ((f[d0 + n] & 0xFF) << 8) | (f[d0 + n + 1] & 0xFF);
                long chk = u32(f, d0 + n + 2);
                if (sum(f, d0, n) != chk) { aixFileReply(0x05); continue; }
                chunks.put(idx, java.util.Arrays.copyOfRange(f, d0, d0 + n));
                aixFileReply(0x04);
            } else if (cmd == 0x06) { // TRANSFER_COMPLETE: 전체 체크섬(4)
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                for (byte[] c : chunks.values()) out.write(c, 0, c.length);
                byte[] all = out.toByteArray();
                boolean ok = dlen < 4 || sum(all, 0, all.length) == u32(f, d0);
                boolean whole = size <= 0 || all.length == size;
                aixFileReply(0x0E, ok && whole ? 0x00 : (!ok ? 0x01 : 0x03));
                if (!ok || !whole) throw new Exception("사진 데이터가 깨졌어요 (" + all.length + "B)");
                log.log("안경 사진 " + all.length / 1024 + "KB 받음");
                return all;
            }
        }
    }

    /** XK: AI 인식 촬영 → 블루투스로 사진(JPEG)을 받아 온다. */
    public byte[] aixCapture() throws Exception {
        if (!isConnected()) connect();
        if (cs) return csCapture();
        long wait = System.currentTimeMillis() + 15000;
        while (!aixBusy.compareAndSet(false, true)) {
            if (System.currentTimeMillis() > wait) throw new Exception("안경이 다른 사진을 보내는 중이에요");
            Thread.sleep(200);
        }
        try {
            aixFrames.clear();
            send(aixSet(0x16, 0x01));
            return aixReceive(15);
        } finally { aixBusy.set(false); }
    }

    private void enableNotify(BluetoothGattCharacteristic c) throws Exception {
        if (c == null) return;
        gatt.setCharacteristicNotification(c, true);
        BluetoothGattDescriptor d = c.getDescriptor(CCCD);
        if (d == null) return;
        d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        gatt.writeDescriptor(d);
        waitEvent("desc", 5);
    }

    private void waitEvent(String name, int sec) throws Exception {
        long end = System.currentTimeMillis() + sec * 1000L;
        while (true) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) throw new Exception("안경 응답 시간 초과 (" + name + ")");
            String e = gattEvents.poll(left, TimeUnit.MILLISECONDS);
            if (e == null) continue;
            if (e.equals("disconnected")) throw new Exception("안경 연결이 끊겼어요");
            if (e.equals(name)) return;
        }
    }

    public void send(byte[] p) throws Exception { send(p, true); }

    private final Object writeLock = new Object();
    void send(byte[] p, boolean show) throws Exception {
        if (!isConnected()) connect();
        synchronized (writeLock) {
            cmdChar.setValue(p);
            boolean noResp = (aix && (cmdChar.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0)
                    || (cs && (cmdChar.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0);
            cmdChar.setWriteType(noResp ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            gattEvents.clear();
            if (!gatt.writeCharacteristic(cmdChar)) throw new Exception("명령 전송 실패");
            if (noResp) Thread.sleep(15); else waitEvent("write", 5);
        }
        if (show) log.log("→ " + hex(p));
    }

    /** 특정 CMD 의 안경 응답을 기다린다. 데이터 부분(CMD 다음~CHK 앞)을 돌려준다. */
    public byte[] waitFor(int cmd, int sec) throws Exception {
        long end = System.currentTimeMillis() + sec * 1000L;
        while (true) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return null;
            byte[] p = packets.poll(left, TimeUnit.MILLISECONDS);
            if (p == null) return null;
            if (p.length >= 6 && (p[0] & 0xFF) == 0xAC && (p[4] & 0xFF) == cmd) {
                byte[] data = new byte[p.length - 6];
                System.arraycopy(p, 5, data, 0, data.length);
                return data;
            }
        }
    }

    public void clearPackets() { packets.clear(); }

    /** 영상 녹화 중인지 (앱이 보낸 명령 기준) */
    public volatile boolean recording;

    /** 안경으로 영상 녹화 시작 (현재 M88만) */
    public void startVideo() throws Exception {
        if (jianyun) send(jyPacket(0x0a, 0x03));
        else if (cs) csSend(0x01, 0x0b, pbInt(1, 1));
        else if (aix) send(aixSet(0x16, 0x04));
        else { send(packet(0x23, 0x00)); log.log("S1Pro 영상 녹화 시작"); } // AB 55 00 03 23 00 23 (버그 리포트로 확인)
        recording = true;
    }

    public void stopVideo() throws Exception {
        if (jianyun) send(jyPacket(0x0a, 0x04));
        else if (cs) csSend(0x01, 0x0b, pbInt(1, 0));
        else if (aix) send(aixSet(0x16, 0x00));
        else { send(packet(0x24, 0x00)); log.log("S1Pro 영상 녹화 끝"); } // AB 55 00 03 24 00 24
        recording = false;
    }

    public void takePhoto() throws Exception {
        clearPackets();
        if (aix) { send(aixSet(0x16, 0x02)); log.log("찰칵! (안경에 저장)"); return; }
        if (cs) { csSend(0x01, 0x0a, pbInt(1, 0)); log.log("찰칵! (안경에 저장)"); return; }
        if (jianyun) {
            send(jyPacket(0x0a, 0x02));
            // 파일 수 알림(54 06 NN)을 최대 8초 기다림
            long end = System.currentTimeMillis() + 8000;
            boolean ok = false;
            while (System.currentTimeMillis() < end) {
                byte[] p = packets.poll(500, TimeUnit.MILLISECONDS);
                if (p != null && p.length >= 3 && (p[0] & 0xFF) == 0x54 && p[1] == 0x06) { ok = true; break; }
            }
            log.log(ok ? "찰칵! 촬영 완료 (안경에 저장)" : "촬영 완료 신호는 못 받았지만 계속 진행");
            return;
        }
        send(packet(CMD_TAKE_PHOTO, 0x30));
        // 촬영 완료 알림(0x42)을 최대 8초 기다림
        byte[] r = waitFor(EVT_MEDIA_COUNT, 8);
        log.log(r != null ? "찰칵! 촬영 완료" : "촬영 완료 신호는 못 받았지만 계속 진행");
    }

    /** 안경 핫스팟을 켜고 SSID 를 돌려준다. */
    public String wifiOn() throws Exception {
        if (cs) throw new Exception("G7 안경은 와이파이로 파일 가져오기를 아직 지원하지 않아요 (사진은 블루투스로 받아요)");
        if (aix) throw new Exception("XK 안경은 와이파이로 파일 가져오기를 아직 지원하지 않아요 (사진은 블루투스로 받아요)");
        if (jianyun) {
            // 54 13 01 → 안경 와이파이(AP) 켜기, 54 13 02 / 54 04 02 = 준비 완료
            clearPackets();
            sendBase(p20(0x54, 0x13, 0x01));
            long end = System.currentTimeMillis() + 20000;
            boolean ready = false;
            while (System.currentTimeMillis() < end) {
                byte[] p = packets.poll(500, TimeUnit.MILLISECONDS);
                if (p == null || p.length < 3 || (p[0] & 0xFF) != 0x54) continue;
                log.log("안경 응답: " + hex(java.util.Arrays.copyOf(p, Math.min(p.length, 8))));
                if ((p[1] == 0x13 && p[2] == 0x02) || (p[1] == 0x04 && p[2] == 0x02)) { ready = true; break; }
            }
            String ssid = jyName + "-" + (jyMac.length() >= 4 ? jyMac.substring(jyMac.length() - 4) : jyMac);
            log.log((ready ? "안경 와이파이 준비됨: " : "준비 신호는 못 받았지만 시도: ") + ssid);
            Thread.sleep(2000); // 와이파이가 실제로 보이기까지 조금 더
            return ssid;
        }
        if (!p2pName.isEmpty()) {
            // AG66(EYEVUE): 39 31 → 와이파이 다이렉트 켜기, 25 = 준비 완료. 휴대폰이 P2P 로 붙는다.
            clearPackets();
            send(packet(CMD_WIFI_ON, 0x31));
            byte[] r = waitFor(EVT_WIFI_SSID, 12);
            // 25 응답 = 안경의 와이파이 다이렉트 기기 이름 (블루투스 이름과 다름)
            String pn = r == null ? "" : new String(r, StandardCharsets.US_ASCII).trim();
            log.log(r != null ? "안경 와이파이 다이렉트 준비됨: " + pn : "준비 신호는 못 받았지만 와이파이 다이렉트로 시도");
            return GlassesWifi.P2P + p2pName + (pn.isEmpty() ? "" : "|" + pn);
        }
        clearPackets();
        send(packet(CMD_WIFI_ON, 0x30));
        byte[] r = waitFor(EVT_WIFI_SSID, 10);
        if (r == null) throw new Exception("안경 와이파이 이름을 받지 못했어요");
        String ssid = new String(r, StandardCharsets.US_ASCII).trim();
        log.log("안경 와이파이: " + ssid);
        return ssid;
    }

    public void transferEnd() {
        if (aix || cs) return;
        if (jianyun) { try { sendBase(p20(0x54, 0x13, 0x00)); } catch (Exception ignored) { } return; }
        try { send(packet(CMD_TRANSFER_END, 0x30, 0x01)); } catch (Exception ignored) { }
    }

    public void close() {
        if (gatt != null) { try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) { } }
        gatt = null; cmdChar = null; battChar = null; aix = false; cs = false;
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) gattEvents.offer("connected");
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) { cmdChar = null; gattEvents.offer("disconnected"); }
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) { gattEvents.offer("services"); }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) { gattEvents.offer("desc"); }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) { gattEvents.offer("write"); }
        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) { gattEvents.offer("mtu"); }
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value, int status) {
            if (BATT_LEVEL.equals(c.getUuid()) && value != null && value.length > 0) setStdBattery(value[0]);
        }
        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (android.os.Build.VERSION.SDK_INT >= 33) return;
            byte[] v = c.getValue();
            if (BATT_LEVEL.equals(c.getUuid()) && v != null && v.length > 0) setStdBattery(v[0]);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            if (value == null) return;
            if (BATT_LEVEL.equals(c.getUuid())) { if (value.length > 0) setStdBattery(value[0]); return; }
            if (aix) { aixFeed(value.clone()); return; }
            if (cs) { csFeed(value.clone()); return; }
            deliver(value.clone());
        }
        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            // Android 12 이하에서 호출됨 (13 이상은 위 메서드)
            if (android.os.Build.VERSION.SDK_INT >= 33) return;
            byte[] v = c.getValue();
            if (v == null) return;
            if (BATT_LEVEL.equals(c.getUuid())) { if (v.length > 0) setStdBattery(v[0]); return; }
            if (aix) { aixFeed(v.clone()); return; }
            if (cs) { csFeed(v.clone()); return; }
            deliver(v.clone());
        }
    };

    private void setStdBattery(byte b) { int v = b & 0xFF; if (v <= 100) battery = v; }

    /** 안경 배터리 % (-1 = 아직 모름), 충전 중 여부 */
    public volatile int battery = -1;
    public volatile boolean charging;

    private void parseBattery(byte[] v) {
        try {
            if (jianyun) {
                // M88: 0b PP [충전]
                if (v.length >= 2 && v[0] == 0x0b) {
                    int b = v[1] & 0xFF;
                    if (b <= 100) { battery = b; charging = v.length > 2 && v[2] == 1; }
                }
            } else if (v.length >= 7 && (v[0] & 0xFF) == 0xAC) {
                int cmd = v[4] & 0xFF;
                if (cmd == 0x17 && v.length >= 8) {
                    // S1Pro: 숫자 두 글자(ASCII) + 충전 표시
                    int d1 = v[5] - '0', d2 = v[6] - '0';
                    if (d1 >= 0 && d1 <= 9 && d2 >= 0 && d2 <= 9) { battery = d1 * 10 + d2; charging = v[7] == 1; }
                    else if ((v[5] & 0xFF) <= 100) battery = v[5] & 0xFF;
                } else if (cmd == 0x53) {
                    int b = v[6] & 0xFF;
                    if (b <= 100) battery = b;
                }
            }
        } catch (Exception ignored) { }
    }

    /** 배터리 물어보기 (응답은 알림으로 와서 battery 에 저장됨) */
    public void requestBattery() {
        try {
            if (!isConnected()) return;
            if (aix) { if (battChar != null) gatt.readCharacteristic(battChar); return; }
            if (cs) { csSend(0x00, 0x01, new byte[0]); return; }
            if (jianyun) sendBase(p20(0x0b)); else send(packet(0x17, 0x00));
        } catch (Exception ignored) { }
    }

    // ── 블루투스 음성 · 사진 (S1Pro 계열 · 아이뷰 앱 방식) ──
    /** 0x46 안경 마이크 Opus 조각을 받을 곳 (BleMic) */
    public volatile java.util.function.Consumer<byte[]> audioSink;
    public volatile long lastAudioAt;

    /** S1Pro·AG66 같은 AB55/AC55 명령 방식 안경인지 */
    public boolean danhai() { return isConnected() && !aix && !jianyun && !cs; }

    /** 블루투스로 사진을 바로 받는 안경 (XK · AIMB G7) */
    public boolean btPhoto() { return aix || cs; }

    private final java.io.ByteArrayOutputStream rxBuf = new java.io.ByteArrayOutputStream();
    private volatile java.io.ByteArrayOutputStream rxJpeg;
    private volatile int rxSize;
    private final LinkedBlockingQueue<byte[]> rxDone = new LinkedBlockingQueue<>();
    public static volatile boolean blePhotoUnsupported;
    private static volatile boolean blePhotoOk;

    /** RX 틀이면 처리하고 true. 틀: 52 58 | 길이(2) | 명령 | 내용… | 체크 | 58 52 */
    private boolean rxFeed(byte[] v) {
        synchronized (rxBuf) {
            boolean start = v.length >= 2 && v[0] == 0x52 && v[1] == 0x58;
            if (!start && rxBuf.size() == 0) return false;
            if (!start && v.length >= 2 && (v[0] & 0xFF) == 0xAC && v[1] == 0x55) return false; // 명령 응답은 사진 조각이 아님
            rxBuf.write(v, 0, v.length);
            while (true) {
                byte[] b = rxBuf.toByteArray();
                if (b.length < 4) return true;
                if (b[0] != 0x52 || b[1] != 0x58) { rxBuf.reset(); return true; }
                int len = ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
                int total = 4 + len + 2;
                if (b.length < total) return true;
                rxBuf.reset();
                if (b.length > total) rxBuf.write(b, total, b.length - total);
                rxFrame(java.util.Arrays.copyOfRange(b, 4, 4 + len));
            }
        }
    }

    private void rxFrame(byte[] f) {
        if (f.length < 1) return;
        int cmd = f[0] & 0xFF;
        if (cmd == 0x97 && f.length >= 5) { // 시작: 전체 크기
            rxSize = ((f[1] & 0xFF) << 24) | ((f[2] & 0xFF) << 16) | ((f[3] & 0xFF) << 8) | (f[4] & 0xFF);
            rxJpeg = new java.io.ByteArrayOutputStream(Math.max(1024, Math.min(rxSize, 2_000_000)));
        } else if (cmd == 0x98 && f.length > 6) { // 조각: 위치(4) + 데이터 + 체크(1)
            java.io.ByteArrayOutputStream j = rxJpeg;
            if (j == null) { j = new java.io.ByteArrayOutputStream(); rxJpeg = j; }
            j.write(f, 5, f.length - 6);
        } else if (cmd == 0x99) { // 끝
            java.io.ByteArrayOutputStream j = rxJpeg;
            rxJpeg = null;
            if (j != null) rxDone.offer(j.toByteArray());
        }
    }

    /** 와이파이 없이 블루투스로 작은 사진 한 장 (22 31). 안 되면 null. */
    public byte[] blePhoto(int sec) {
        if (!danhai() || blePhotoUnsupported) return null;
        try {
            rxDone.clear();
            send(packet(CMD_TAKE_PHOTO, 0x31), false);
            byte[] j = rxDone.poll(sec, TimeUnit.SECONDS);
            if (j == null) { log.log(blePhotoOk ? "블루투스 사진이 늦어요 (다음에 다시)" : "블루투스 사진이 안 와요 (이 안경은 와이파이로만 받을 수 있어요)"); if (!blePhotoOk) blePhotoUnsupported = true; return null; }
            int n = j.length;
            while (n > 2 && !((j[n - 2] & 0xFF) == 0xFF && (j[n - 1] & 0xFF) == 0xD9)) n--; // JPEG 끝(FFD9)까지만
            if (j.length < 4 || (j[0] & 0xFF) != 0xFF || (j[1] & 0xFF) != 0xD8) { log.log("블루투스 사진 모양이 이상해요 (" + j.length + "바이트)"); return null; }
            blePhotoOk = true;
            log.log("📷 블루투스 사진 받음 (" + (n / 1024) + "KB)");
            return n < j.length ? java.util.Arrays.copyOf(j, n) : j;
        } catch (Exception e) {
            log.log("블루투스 사진 실패: " + e.getMessage());
            return null;
        }
    }

    private void deliver(byte[] v) {
        // 블루투스 사진 통로 ("RX" 틀): 22 31 로 요청하면 작은 JPEG 이 여기로 옴
        if (!jianyun && rxFeed(v)) return;
        parseBattery(v);
        // 음성 데이터(0x46)는 양이 많아서 큐에는 넣지 않음
        boolean audio = (v.length > 4 && (v[4] & 0xFF) == 0x46) || (jianyun && v.length > 60 && v[0] == 0x02);
        if (audio && !jianyun && (v[0] & 0xFF) == 0xAC && v.length > 6) {
            lastAudioAt = System.currentTimeMillis();
            java.util.function.Consumer<byte[]> sink = audioSink;
            if (sink != null) { try { sink.accept(java.util.Arrays.copyOfRange(v, 5, v.length - 1)); } catch (Exception ignored) { } }
            return; // 1초에 50개씩 와서 화면 기록·버튼 처리로는 안 넘김
        }
        if (!audio) packets.offer(v);
        PacketListener l = listener;
        if (l != null) { try { l.onPacket(v); } catch (Exception ignored) { } }
    }
    // ── AIMB G7 (DZZ 앱) 방식 ──
    // 틀: 'C' 'S' | 종류(0=요청 1=응답 2=알림) | 00 | 묶음 | 명령 | 번호(4, 작은끝) | 길이(2, 작은끝) | 프로토콜 버퍼
    static final UUID CS_SERVICE = uuid16(0xC5A0), CS_WRITE = uuid16(0xC5A1), CS_NOTIFY = uuid16(0xC5A2);
    public volatile boolean cs;
    private volatile String csName = "AIMB G7";
    private int csSeq = 0;
    private final java.io.ByteArrayOutputStream csBuf = new java.io.ByteArrayOutputStream();
    private final LinkedBlockingQueue<int[]> csEvt = new LinkedBlockingQueue<>(); // {묶음, 명령, 값}
    private final Object csImgLock = new Object();
    private volatile byte[] csImg; private volatile int csImgSize = -1, csImgGot;
    private final LinkedBlockingQueue<byte[]> csImgDone = new LinkedBlockingQueue<>();
    private final java.util.concurrent.atomic.AtomicBoolean csBusy = new java.util.concurrent.atomic.AtomicBoolean();

    public String csName() { return csName; }

    static byte[] pbInt(int field, long v) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        pbVar(o, (long) field << 3); pbVar(o, v);
        return o.toByteArray();
    }
    static byte[] pbStr(int field, String v) {
        byte[] b = v.getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        pbVar(o, ((long) field << 3) | 2); pbVar(o, b.length); o.write(b, 0, b.length);
        return o.toByteArray();
    }
    static void pbVar(java.io.ByteArrayOutputStream o, long v) { while ((v & ~0x7FL) != 0) { o.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; } o.write((int) v); }
    static byte[] cat(byte[]... a) { java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); for (byte[] b : a) o.write(b, 0, b.length); return o.toByteArray(); }

    private final java.util.concurrent.ExecutorService csIo = java.util.concurrent.Executors.newSingleThreadExecutor();
    /** 블루투스 알림 처리 중에는 바로 쓰지 않고 따로 보냄 */
    private void csLater(int group, int cmd, byte[] pb) {
        csIo.execute(() -> { try { csSend(group, cmd, pb); } catch (Exception e) { log.log("G7 응답 실패: " + e.getMessage()); } });
    }
    void csSend(int group, int cmd, byte[] pb) throws Exception {
        int seq;
        synchronized (csBuf) { seq = ++csSeq; }
        byte[] f = new byte[12 + pb.length];
        f[0] = 'C'; f[1] = 'S'; f[2] = 0; f[3] = 0; f[4] = (byte) group; f[5] = (byte) cmd;
        f[6] = (byte) seq; f[7] = (byte) (seq >> 8); f[8] = (byte) (seq >> 16); f[9] = (byte) (seq >> 24);
        f[10] = (byte) pb.length; f[11] = (byte) (pb.length >> 8);
        System.arraycopy(pb, 0, f, 12, pb.length);
        send(f, false);
    }

    /** 연결 직후: 버전 · 시간 · 언어(한국어) · 배터리 */
    private void csInit() {
        try {
            csSend(0x00, 0x00, new byte[0]);
            int tz = java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000;
            csSend(0x01, 0x00, cat(pbInt(1, System.currentTimeMillis()), pbInt(2, tz), pbInt(3, 0), pbInt(4, 1)));
            csSend(0x01, 0x01, pbStr(1, "ko"));
            csSend(0x00, 0x01, new byte[0]);
        } catch (Exception e) { log.log("G7 초기 설정 실패: " + e.getMessage()); }
    }

    /** 알림 조각을 모아 완성된 CS 틀만 처리 */
    private void csFeed(byte[] v) {
        synchronized (csBuf) {
            if (csBuf.size() == 0 && (v.length < 2 || v[0] != 'C' || v[1] != 'S')) return;
            csBuf.write(v, 0, v.length);
            while (true) {
                byte[] b = csBuf.toByteArray();
                if (b.length < 12) return;
                if (b[0] != 'C' || b[1] != 'S') { csBuf.reset(); return; }
                int len = (b[10] & 0xFF) | ((b[11] & 0xFF) << 8);
                if (b.length < 12 + len) return;
                csBuf.reset();
                if (b.length > 12 + len) csBuf.write(b, 12 + len, b.length - 12 - len);
                try { csFrame(b[2] & 0xFF, b[4] & 0xFF, b[5] & 0xFF, java.util.Arrays.copyOfRange(b, 12, 12 + len)); }
                catch (Exception e) { log.log("G7 신호 해석 실패: " + e.getMessage()); }
            }
        }
    }

    /** 프로토콜 버퍼에서 정수 필드 하나 (없으면 -1) */
    static long pbGet(byte[] b, int want) {
        int i = 0;
        while (i < b.length) {
            long k = 0; int s = 0;
            while (true) { int x = b[i++] & 0xFF; k |= (long) (x & 0x7F) << s; s += 7; if (x < 0x80) break; }
            int f = (int) (k >>> 3), w = (int) (k & 7);
            if (w == 0) {
                long v = 0; s = 0;
                while (true) { int x = b[i++] & 0xFF; v |= (long) (x & 0x7F) << s; s += 7; if (x < 0x80) break; }
                if (f == want) return v;
            } else if (w == 2) {
                long l = 0; s = 0;
                while (true) { int x = b[i++] & 0xFF; l |= (long) (x & 0x7F) << s; s += 7; if (x < 0x80) break; }
                i += (int) l;
            } else if (w == 5) i += 4; else if (w == 1) i += 8; else break;
        }
        return -1;
    }
    /** 프로토콜 버퍼에서 바이트 필드 하나 (없으면 null) */
    static byte[] pbBytes(byte[] b, int want) {
        int i = 0;
        while (i < b.length) {
            long k = 0; int s = 0;
            while (true) { int x = b[i++] & 0xFF; k |= (long) (x & 0x7F) << s; s += 7; if (x < 0x80) break; }
            int f = (int) (k >>> 3), w = (int) (k & 7);
            if (w == 0) { while ((b[i++] & 0x80) != 0) { } }
            else if (w == 2) {
                long l = 0; s = 0;
                while (true) { int x = b[i++] & 0xFF; l |= (long) (x & 0x7F) << s; s += 7; if (x < 0x80) break; }
                if (f == want) return java.util.Arrays.copyOfRange(b, i, (int) Math.min(b.length, i + l));
                i += (int) l;
            } else if (w == 5) i += 4; else if (w == 1) i += 8; else break;
        }
        return null;
    }

    private void csFrame(int type, int g, int c, byte[] pb) throws Exception {
        int key = (g << 8) | c;
        if (key == 0x0305) { // 사진 조각 {1=번호, 2=데이터}
            byte[] d = pbBytes(pb, 2);
            if (d == null) return;
            synchronized (csImgLock) {
                if (csImg == null) return;
                int off = csImgGot; // 조각은 순서대로 옴 (크기는 220/144 바이트로 섞여 있음)
                if (off + d.length > csImg.length) csImg = java.util.Arrays.copyOf(csImg, off + d.length);
                System.arraycopy(d, 0, csImg, off, d.length);
                csImgGot = Math.max(csImgGot, off + d.length);
            }
            return;
        }
        if (key == 0x0001) { long b = pbGet(pb, 2); if (b >= 0 && b <= 100) battery = (int) b; }
        if (type == 2 && key == 0x0007) { csLater(0x00, 0x07, pb); return; } // 1분마다 오는 확인 → 그대로 돌려줌
        if (type == 2 && key == 0x0304) { // 사진 보내기 시작 {4=종류, 5=크기}
            long size = pbGet(pb, 5);
            synchronized (csImgLock) { csImgSize = (int) size; csImg = new byte[(int) Math.max(1024, Math.min(size, 3_000_000))]; csImgGot = 0; }
            log.log("G7 사진 받기 시작 (" + (size / 1024) + "KB)");
            csLater(0x03, 0x02, pbInt(1, 0));
            return;
        }
        if (type == 2 && key == 0x0306) { // 사진 다 보냄
            byte[] img;
            synchronized (csImgLock) { img = csImg == null ? null : java.util.Arrays.copyOf(csImg, csImgSize > 0 ? Math.min(csImgSize, csImg.length) : csImgGot); csImg = null; }
            csLater(0x03, 0x02, pbInt(1, 4));
            if (img != null) {
                if (!csBusy.get()) { // 앱이 요청하지 않은 사진 → 안경 버튼으로 찍은 것
                    FileListener l = fileListener;
                    if (l != null) new Thread(() -> l.onFile(img)).start();
                } else csImgDone.offer(img);
            }
            return;
        }
        if (type == 2 && key != 0x0006 && key != 0x0001) {
            csEvt.offer(new int[]{g, c, (int) pbGet(pb, 1)});
            log.log("G7 알림 " + String.format("%02X%02X", g, c) + " " + hex(java.util.Arrays.copyOf(pb, Math.min(pb.length, 24))));
            PacketListener l = listener;
            if (l != null) { try { l.onPacket(new byte[]{'C', 'S', 2, (byte) g, (byte) c}); } catch (Exception ignored) { } }
        }
    }

    /** G7: AI 촬영 → 블루투스로 JPEG (640×480) */
    private byte[] csCapture() throws Exception {
        long wait = System.currentTimeMillis() + 15000;
        while (!csBusy.compareAndSet(false, true)) {
            if (System.currentTimeMillis() > wait) throw new Exception("안경이 다른 사진을 보내는 중이에요");
            Thread.sleep(200);
        }
        try {
            csImgDone.clear();
            // DZZ 앱과 같은 순서: 준비 → 전송 상태 초기화 → AI 촬영
            csSend(0x03, 0x03, new byte[0]);
            csSend(0x03, 0x02, pbInt(1, 0));
            csSend(0x03, 0x02, pbInt(1, 2));
            Thread.sleep(300);
            csSend(0x01, 0x0a, pbInt(1, 1));
            byte[] j = csImgDone.poll(15, TimeUnit.SECONDS);
            if (j == null) throw new Exception("G7 안경이 사진을 보내지 않았어요");
            int n = j.length;
            while (n > 2 && !((j[n - 2] & 0xFF) == 0xFF && (j[n - 1] & 0xFF) == 0xD9)) n--;
            if (n <= 2) n = j.length;
            if (j.length < 4 || (j[0] & 0xFF) != 0xFF || (j[1] & 0xFF) != 0xD8) throw new Exception("G7 사진 모양이 이상해요 (" + j.length + "바이트)");
            log.log("📷 G7 사진 받음 (" + (n / 1024) + "KB)");
            return n < j.length ? java.util.Arrays.copyOf(j, n) : j;
        } finally { csBusy.set(false); }
    }
}
