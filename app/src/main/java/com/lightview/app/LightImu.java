package com.lightview.app;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Reads the gyroscope/accelerometer of XREAL (Nreal) Light glasses directly over USB,
 * without Nebula. Protocol follows ar-drivers-rs (MIT, Alex Badics), src/nreal_light.rs:
 * the IMU lives on the OV580 chip (VID 0x05a9, PID 0x0680) as a HID interface.
 *
 *  - command:   output report [0x02, cmd, subcmd, 0, 0, 0, 0]; ack is an input report starting 0x02
 *  - 0x19 0x01: IMU stream on (0x19 0x00 = off)
 *  - IMU report starts with 0x01; at byte 44:
 *      u64 gyroTs, u32 gyroMul, u32 gyroDiv, i32 gx, gy, gz,
 *      u64 accTs,  u32 accMul,  u32 accDiv,  i32 ax, ay, az   (little endian)
 *    gyro deg/s = raw * mul / div ; accel g = raw * mul / div
 *  - axes are converted to RUB (x right, y up, z back), like ar-drivers-rs: (x, -y, -z)
 */
public class LightImu {

    public static final int OV580_VID = 0x05a9;
    public static final int OV580_PID = 0x0680;
    public static final int MCU_VID = 0x0486;
    public static final int MCU_PID = 0x573c;

    private static final int TIMEOUT_MS = 250;

    public interface Listener {
        /** gyro in deg/s, accel in g, both RUB axes. timestampUs from the glasses clock. */
        void onSample(float gx, float gy, float gz, float ax, float ay, float az, long timestampUs);

        void onStatus(String message);
    }

    private final Listener listener;
    private UsbDeviceConnection connection;
    private UsbInterface hidInterface;
    private UsbEndpoint inEndpoint;
    private UsbEndpoint outEndpoint;
    private Thread readThread;
    private volatile boolean running;

    public LightImu(Listener listener) {
        this.listener = listener;
    }

    public static boolean isOv580(UsbDevice d) {
        return d.getVendorId() == OV580_VID && d.getProductId() == OV580_PID;
    }

    /** Opens the HID interface of the OV580. Needs USB permission already granted. */
    public String open(UsbManager manager, UsbDevice device) {
        close();
        hidInterface = null;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface it = device.getInterface(i);
            if (it.getInterfaceClass() == UsbConstants.USB_CLASS_HID) {
                hidInterface = it;
                break;
            }
        }
        if (hidInterface == null) {
            return "HID 인터페이스를 못 찾았어요 (인터페이스 " + device.getInterfaceCount() + "개)";
        }
        inEndpoint = null;
        outEndpoint = null;
        for (int i = 0; i < hidInterface.getEndpointCount(); i++) {
            UsbEndpoint ep = hidInterface.getEndpoint(i);
            if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_INT) continue;
            if (ep.getDirection() == UsbConstants.USB_DIR_IN) inEndpoint = ep;
            else outEndpoint = ep;
        }
        if (inEndpoint == null) {
            return "센서 데이터 통로(IN 엔드포인트)가 없어요";
        }
        connection = manager.openDevice(device);
        if (connection == null) {
            return "USB 장치를 열 수 없어요 (권한 문제일 수 있어요)";
        }
        if (!connection.claimInterface(hidInterface, true)) {
            connection.close();
            connection = null;
            return "HID 인터페이스를 점유할 수 없어요";
        }
        return null;
    }

    public void start() {
        if (connection == null || running) return;
        running = true;
        readThread = new Thread(this::readLoop, "LightImu");
        readThread.start();
    }

    public void close() {
        running = false;
        if (readThread != null) {
            try {
                readThread.join(500);
            } catch (InterruptedException ignored) {
            }
            readThread = null;
        }
        if (connection != null) {
            try {
                command(0x19, 0x00);
            } catch (Exception ignored) {
            }
            if (hidInterface != null) connection.releaseInterface(hidInterface);
            connection.close();
            connection = null;
        }
    }

    private int write(byte[] data) {
        if (outEndpoint != null) {
            return connection.bulkTransfer(outEndpoint, data, data.length, TIMEOUT_MS);
        }
        // No interrupt-OUT endpoint: HID SET_REPORT(Output, reportId = data[0]) on the control pipe,
        // which is what hidapi's libusb backend does.
        int requestType = UsbConstants.USB_DIR_OUT | UsbConstants.USB_TYPE_CLASS | 0x01; // 0x21
        int setReport = 0x09;
        int value = (0x02 << 8) | (data[0] & 0xff);
        return connection.controlTransfer(requestType, setReport, value, hidInterface.getId(),
                data, data.length, TIMEOUT_MS);
    }

    private int read(byte[] buffer) {
        return connection.bulkTransfer(inEndpoint, buffer, buffer.length, TIMEOUT_MS);
    }

    private int readBufferSize() {
        return Math.max(128, inEndpoint.getMaxPacketSize());
    }

    /** Sends a command and waits for its ack (report starting with 0x02). Returns true on ack. */
    private boolean command(int cmd, int subcmd) {
        return commandReply(cmd, subcmd) != null;
    }

    /** Sends a command and returns its reply (report starting with 0x02), or null. */
    private byte[] commandReply(int cmd, int subcmd) {
        byte[] out = new byte[]{2, (byte) cmd, (byte) subcmd, 0, 0, 0, 0};
        if (write(out) < 0) return null;
        byte[] buffer = new byte[readBufferSize()];
        for (int i = 0; i < 256; i++) {
            int n = read(buffer);
            if (n <= 0) return null;
            if (buffer[0] == 2) return java.util.Arrays.copyOf(buffer, n);
        }
        return null;
    }

    /** Factory calibration JSON stored in the glasses (null if it could not be read). */
    volatile String configJson;
    volatile String configStatus = "";

    /** Reads the calibration text, as ar-drivers-rs does: cmd 0x14 starts, 0x15 returns chunks. */
    private void readConfig() {
        try {
            command(0x19, 0x00); // stream off while reading
            commandReply(0x14, 0x00);
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            int chunks = 0;
            for (int i = 0; i < 20000; i++) {
                byte[] part = commandReply(0x15, 0x00);
                if (part == null || part.length < 3 || part[0] != 2 || part[1] != 1) break;
                int len = part[2] & 0xff;
                if (3 + len > part.length) len = part.length - 3;
                all.write(part, 3, len);
                chunks++;
            }
            byte[] raw = all.toByteArray();
            String text = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
            int start = text.indexOf("\n\n{");
            if (start >= 0) {
                String json = text.substring(start + 2);
                int end = json.indexOf("\n\n");
                if (end > 0) json = json.substring(0, end);
                configJson = json;
                configStatus = "공장 측정값 읽음 (" + json.length() + "글자)";
            } else {
                configStatus = "공장 측정값 못 읽음 (" + raw.length + "바이트, 조각 " + chunks + "개)";
            }
        } catch (Exception e) {
            configStatus = "공장 측정값 오류: " + e.getClass().getSimpleName();
        }
    }

    private void readLoop() {
        listener.onStatus("공장 측정값 읽는 중...");
        readConfig();
        listener.onStatus(configStatus);
        boolean ack = command(0x19, 0x01);
        listener.onStatus(configStatus + " / " + (ack ? "센서 켜짐" : "센서 켜기 응답 없음, 그래도 읽어볼게요"));
        byte[] buffer = new byte[readBufferSize()];
        int failures = 0;
        while (running) {
            int n = read(buffer);
            if (n <= 0) {
                failures++;
                if (failures == 8) listener.onStatus("데이터가 안 들어와요 (" + n + ")");
                continue;
            }
            if (failures >= 8) listener.onStatus("데이터 수신 중");
            failures = 0;
            if (buffer[0] == 1 && n >= 104) {
                parseReport(buffer);
            }
        }
    }

    private void parseReport(byte[] data) {
        ByteBuffer b = ByteBuffer.wrap(data, 44, 60).order(ByteOrder.LITTLE_ENDIAN);
        long gyroTs = b.getLong() / 1000;
        float gyroMul = b.getInt() & 0xffffffffL;
        float gyroDiv = b.getInt() & 0xffffffffL;
        float gxRaw = b.getInt();
        float gyRaw = b.getInt();
        float gzRaw = b.getInt();
        b.getLong(); // accel timestamp
        float accMul = b.getInt() & 0xffffffffL;
        float accDiv = b.getInt() & 0xffffffffL;
        float axRaw = b.getInt();
        float ayRaw = b.getInt();
        float azRaw = b.getInt();
        if (gyroDiv == 0 || accDiv == 0) return;
        float gs = gyroMul / gyroDiv;
        float as = accMul / accDiv;
        listener.onSample(gxRaw * gs, -gyRaw * gs, -gzRaw * gs,
                axRaw * as, -ayRaw * as, -azRaw * as, gyroTs);
    }
}
