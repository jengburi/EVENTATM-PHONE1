package com.lightview.app;

/**
 * Head orientation from gyro + accelerometer (Mahony-style quaternion filter).
 *
 *  - Gravity from the accelerometer pins pitch and roll, so they no longer drift.
 *  - When the head is still, the gyro bias is re-learned slowly, which cuts yaw drift
 *    (yaw has no absolute reference without a magnetometer, so a little drift remains).
 *
 * Axes are RUB (x right, y up, z back) for both the glasses and the world frame.
 * Inputs: gyro in deg/s, accel in g.
 */
public class OrientationFilter {

    private static final float DEG = (float) (Math.PI / 180.0);

    private static final float KP = 2.0f;        // accel correction strength (pitch/roll)
    private static final float KI = 0.02f;       // integral correction (pitch/roll bias)
    private static final float STILL_RATE_DEG = 1.5f;   // below this, head counts as still
    private static final float STILL_ACC_TOL = 0.03f;   // |acc| within 1 g +- this
    private static final int STILL_SAMPLES = 400;       // ~0.4 s at ~1 kHz
    private static final float BIAS_ALPHA = 0.0004f;    // ~2.5 s time constant at 1 kHz

    // Orientation: rotates glasses-frame vectors into the world frame
    private float qw = 1, qx = 0, qy = 0, qz = 0;
    // Gyro bias, deg/s
    private float bx, by, bz;
    // Integral error term, rad/s
    private float ix, iy, iz;
    private int stillCount;
    private boolean initialized;

    // Recenter references
    private float yawRef, pitchRef;

    // Outputs (degrees)
    public float yaw, pitch, roll;
    // Last bias-corrected rate magnitude (deg/s), for display
    public float rateDeg;

    public void setBias(float x, float y, float z) {
        bx = x; by = y; bz = z;
    }

    public float biasX() { return bx; }
    public float biasY() { return by; }
    public float biasZ() { return bz; }

    public void reset() {
        initialized = false;
        ix = iy = iz = 0;
        stillCount = 0;
    }

    /** Makes the current view direction the new "straight ahead". */
    public void recenter() {
        computeAngles(false);
        yawRef = rawYaw;
        pitchRef = rawPitch;
        computeAngles(true);
    }

    private float rawYaw, rawPitch, rawRoll;

    public void update(float gxDeg, float gyDeg, float gzDeg, float ax, float ay, float az, float dt) {
        float an = (float) Math.sqrt(ax * ax + ay * ay + az * az);

        if (!initialized) {
            if (an < 0.5f) return;
            initFromGravity(ax / an, ay / an, az / an);
            initialized = true;
            recenter();
            return;
        }
        if (dt <= 0f) return;

        float wx = gxDeg - bx, wy = gyDeg - by, wz = gzDeg - bz;
        rateDeg = (float) Math.sqrt(wx * wx + wy * wy + wz * wz);

        // Re-learn gyro bias while the head is still
        boolean accStill = Math.abs(an - 1f) < STILL_ACC_TOL;
        if (rateDeg < STILL_RATE_DEG && accStill) {
            if (stillCount < STILL_SAMPLES) stillCount++;
        } else {
            stillCount = 0;
        }
        if (stillCount >= STILL_SAMPLES) {
            bx += BIAS_ALPHA * (gxDeg - bx);
            by += BIAS_ALPHA * (gyDeg - by);
            bz += BIAS_ALPHA * (gzDeg - bz);
        }

        // rad/s
        wx *= DEG; wy *= DEG; wz *= DEG;

        // Accelerometer correction (only when acceleration is close to pure gravity)
        if (an > 0.85f && an < 1.15f) {
            float nx = ax / an, ny = ay / an, nz = az / an;
            // Estimated "up" in glasses frame = conj(q) * (0,1,0)
            float vx = 2f * (qx * qy + qw * qz);
            float vy = qw * qw - qx * qx + qy * qy - qz * qz;
            float vz = 2f * (qy * qz - qw * qx);
            // error = measured x estimated
            float ex = ny * vz - nz * vy;
            float ey = nz * vx - nx * vz;
            float ez = nx * vy - ny * vx;
            ix += KI * ex * dt;
            iy += KI * ey * dt;
            iz += KI * ez * dt;
            wx += KP * ex + ix;
            wy += KP * ey + iy;
            wz += KP * ez + iz;
        }

        // q = q + 0.5 * q (x) (0, w) * dt
        float hw = 0.5f * dt;
        float nw = qw + hw * (-qx * wx - qy * wy - qz * wz);
        float nx2 = qx + hw * (qw * wx + qy * wz - qz * wy);
        float ny2 = qy + hw * (qw * wy - qx * wz + qz * wx);
        float nz2 = qz + hw * (qw * wz + qx * wy - qy * wx);
        float norm = (float) Math.sqrt(nw * nw + nx2 * nx2 + ny2 * ny2 + nz2 * nz2);
        qw = nw / norm; qx = nx2 / norm; qy = ny2 / norm; qz = nz2 / norm;

        computeAngles(true);
    }

    /** Sets q so that the measured gravity direction maps to world up, with zero yaw. */
    private void initFromGravity(float nx, float ny, float nz) {
        // Shortest rotation taking body vector n to world up (0,1,0)
        float d = ny; // n . up
        float cx = -nz, cy = 0f, cz = nx; // n x up
        float w = 1f + d;
        if (w < 1e-6f) { // upside down
            qw = 0; qx = 1; qy = 0; qz = 0;
            return;
        }
        float norm = (float) Math.sqrt(w * w + cx * cx + cy * cy + cz * cz);
        qw = w / norm; qx = cx / norm; qy = cy / norm; qz = cz / norm;
    }

    private float[] rotate(float vx, float vy, float vz) {
        // v' = q v q*
        float tx = 2f * (qy * vz - qz * vy);
        float ty = 2f * (qz * vx - qx * vz);
        float tz = 2f * (qx * vy - qy * vx);
        return new float[]{
                vx + qw * tx + (qy * tz - qz * ty),
                vy + qw * ty + (qz * tx - qx * tz),
                vz + qw * tz + (qx * ty - qy * tx)};
    }

    private void computeAngles(boolean publish) {
        float[] f = rotate(0, 0, -1); // forward
        float[] r = rotate(1, 0, 0);  // right
        float[] u = rotate(0, 1, 0);  // up
        rawYaw = (float) Math.toDegrees(Math.atan2(-f[0], -f[2]));       // left = +
        rawPitch = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, f[1])))); // up = +
        rawRoll = (float) Math.toDegrees(Math.atan2(r[1], u[1]));        // tilt left = +
        if (publish) {
            float y = rawYaw - yawRef;
            while (y > 180f) y -= 360f;
            while (y < -180f) y += 360f;
            yaw = y;
            pitch = rawPitch - pitchRef;
            roll = rawRoll;
        }
    }
}
