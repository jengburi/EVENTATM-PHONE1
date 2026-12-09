package com.lightview.app;

/**
 * Corrects slow sideways (yaw) drift of the motion sensor with the grey tracking camera.
 *
 * When the head is still, the left camera image is reduced to a column-brightness profile and
 * compared with the profile saved at "recenter" (the keyframe). The horizontal shift between
 * them says how far the head really turned since then; the difference to the sensor's answer is
 * drift, which is removed slowly. Pixels-per-degree (and its sign) is learned on the fly from
 * clear matches, so no camera calibration is needed. Near the keyframe direction, an error in
 * that scale barely matters, which is where the panel usually is.
 */
public class VisualYaw {

    private static final int W = 160, H = 120;          // working image size
    private static final int BAND0 = 30, BAND1 = 90;    // rows used for the profile
    private static final float STILL_DPS = 3f;           // head must be calmer than this
    private static final float LEARN_MIN_DEG = 6f, LEARN_MAX_DEG = 22f;
    private static final float CORRECT_MAX_DEG = 10f;
    private static final float MIN_SCORE = 0.75f;
    private static final float GAIN = 0.05f;             // fraction of the error removed per frame

    private final float[] profile = new float[W];
    private float[] keyProfile;
    private float keyYaw;

    private float k;            // learned pixels per degree (signed); 0 = not learned yet
    private int learnCount;

    /** Current correction to subtract from the sensor yaw (degrees). */
    public volatile float offset;
    public volatile String status = "꺼짐";
    public volatile boolean enabled;

    public void reset() {
        keyProfile = null;
        offset = 0f;
        status = enabled ? "기준 화면 기다리는 중 (고개를 가만히)" : "꺼짐";
    }

    /** Forget the learned scale too (e.g. after re-plugging). */
    public void fullReset() {
        k = 0f;
        learnCount = 0;
        reset();
    }

    /**
     * @param raw     grey stereo frame: 640-byte rows alternating left/right
     * @param yaw     sensor yaw already corrected by {@link #offset} (degrees, left = +)
     * @param rateDps current head rotation speed
     */
    public void onFrame(byte[] raw, int rawW, float yaw, float rateDps) {
        if (!enabled || raw == null || rawW != 640 || raw.length < 640 * 960) return;
        if (rateDps > STILL_DPS) return;
        makeProfile(raw);

        if (keyProfile == null) {
            keyProfile = profile.clone();
            keyYaw = yaw;
            status = "기준 화면 저장됨";
            return;
        }
        float dYaw = yaw - keyYaw;
        float ad = Math.abs(dYaw);

        // Learn pixels-per-degree from clear, well separated matches
        if (ad >= LEARN_MIN_DEG && ad <= LEARN_MAX_DEG) {
            float[] m = match(-60, 60);
            if (m != null && m[1] >= MIN_SCORE && Math.abs(m[0]) > 3f) {
                float kk = m[0] / dYaw;
                if (Math.abs(kk) > 0.5f && Math.abs(kk) < 4f) {
                    if (learnCount == 0 || Math.signum(kk) == Math.signum(k)) {
                        k = learnCount == 0 ? kk : k + 0.1f * (kk - k);
                        learnCount++;
                    }
                }
            }
        }

        // Correct drift near the keyframe direction
        if (learnCount >= 5 && ad <= CORRECT_MAX_DEG) {
            float expected = dYaw * k;
            float[] m = match(Math.round(expected) - 12, Math.round(expected) + 12);
            if (m != null && m[1] >= MIN_SCORE) {
                float seenDeg = m[0] / k;
                float error = dYaw - seenDeg;             // how much the sensor has drifted
                if (Math.abs(error) < 8f) offset += GAIN * error;
            }
        }
        status = learnCount < 5
                ? String.format(java.util.Locale.US, "배우는 중 %d/5 (고개를 좌우로 10도쯤 돌렸다 멈추기)", learnCount)
                : String.format(java.util.Locale.US, "작동 중: 밀림 보정 %.1f도 (척도 %.2f)", offset, k);
    }

    /** Column-brightness profile of the left image band, normalised. */
    private void makeProfile(byte[] raw) {
        java.util.Arrays.fill(profile, 0f);
        // left image rows are the even rows of the frame; take every 4th left row in the band
        for (int y = BAND0; y < BAND1; y++) {
            int srcRow = (y * 4) * 2;          // left row y*4 -> frame row 2*(y*4)
            int base = srcRow * 640;
            for (int x = 0; x < W; x++) {
                int i = base + x * 4;
                profile[x] += (raw[i] & 0xff) + (raw[i + 1] & 0xff) + (raw[i + 2] & 0xff) + (raw[i + 3] & 0xff);
            }
        }
        float mean = 0;
        for (float v : profile) mean += v;
        mean /= W;
        float var = 0;
        for (int x = 0; x < W; x++) {
            profile[x] -= mean;
            var += profile[x] * profile[x];
        }
        float sd = (float) Math.sqrt(var / W) + 1e-3f;
        for (int x = 0; x < W; x++) profile[x] /= sd;
    }

    /** Best shift s (current = key shifted by s) in [lo, hi], sub-pixel. Returns {shift, score}. */
    private float[] match(int lo, int hi) {
        int n = hi - lo + 1;
        if (n < 3) return null;
        float[] sc = new float[n];
        int best = -1;
        for (int i = 0; i < n; i++) {
            int s = lo + i;
            int a0 = Math.max(0, s), a1 = Math.min(W, W + s);
            int len = a1 - a0;
            if (len < W / 2) {
                sc[i] = -1;
                continue;
            }
            float sum = 0;
            for (int x = a0; x < a1; x++) sum += profile[x] * keyProfile[x - s];
            sc[i] = sum / len;
            if (best < 0 || sc[i] > sc[best]) best = i;
        }
        if (best <= 0 || best >= n - 1) return null; // peak at the edge: not trustworthy
        float y0 = sc[best - 1], y1 = sc[best], y2 = sc[best + 1];
        float denom = y0 - 2 * y1 + y2;
        float sub = denom != 0 ? 0.5f * (y0 - y2) / denom : 0f;
        return new float[]{lo + best + sub, y1};
    }
}
