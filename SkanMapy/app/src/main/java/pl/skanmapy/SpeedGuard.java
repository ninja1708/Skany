package pl.skanmapy;

/**
 * Pilnuje tempa. Liczy, o ile pikseli rozmaze sie obraz w czasie otwarcia migawki.
 * Progi dobrane z filmu testowego (ostrosc spada mocno powyzej ok. 30 stopni/s przy swietle pokojowym).
 */
final class SpeedGuard {
    static final int OK = 0, SLOW_DOWN = 1, TOO_FAST = 2;

    static final float WARN_PX = 6f, SKIP_PX = 12f; // dla obrazu o szerokosci 640 px
    static final float WARN_DEG = 60f, SKIP_DEG = 100f;
    static final float WARN_M = 0.7f, SKIP_M = 1.3f;
    private static final double HOLD_NS = 7e8;

    private final float[] lastT = new float[3], lastQ = new float[4];
    private long lastNs, warnUntil;
    float degPerSec, mPerSec, blurPx;
    private int level;

    void reset() {
        lastNs = 0;
        warnUntil = 0;
        degPerSec = mPerSec = blurPx = 0;
        level = OK;
    }

    /** fx640: ogniskowa w pikselach dla szerokosci 640, exposureS: czas migawki, depthM: odleglosc sceny. */
    int update(long ns, float[] t, float[] q, float fx640, float exposureS, float depthM) {
        if (lastNs == 0 || ns <= lastNs || ns - lastNs > 5e8) {
            if (ns != lastNs) remember(ns, t, q);
            return level;
        }
        float dt = (ns - lastNs) * 1e-9f;
        double dot = Math.abs(q[0] * lastQ[0] + q[1] * lastQ[1] + q[2] * lastQ[2] + q[3] * lastQ[3]);
        double dx = t[0] - lastT[0], dy = t[1] - lastT[1], dz = t[2] - lastT[2];
        float deg = (float) Math.toDegrees(2 * Math.acos(Math.min(1, dot))) / dt;
        float m = (float) Math.sqrt(dx * dx + dy * dy + dz * dz) / dt;
        float a = 1 - (float) Math.exp(-dt / 0.12f); // wygladzanie ok. 0,12 s
        degPerSec += (deg - degPerSec) * a;
        mPerSec += (m - mPerSec) * a;
        remember(ns, t, q);
        float exp = exposureS > 0 ? Math.min(exposureS, 0.05f) : 0.02f;
        float z = depthM > 0.2f ? depthM : 1.5f;
        blurPx = ((float) Math.toRadians(degPerSec) + mPerSec / z) * fx640 * exp;
        if (blurPx > SKIP_PX || degPerSec > SKIP_DEG || mPerSec > SKIP_M) {
            level = TOO_FAST;
            warnUntil = ns + (long) HOLD_NS;
        } else if (blurPx > WARN_PX || degPerSec > WARN_DEG || mPerSec > WARN_M) {
            level = SLOW_DOWN;
            warnUntil = ns + (long) HOLD_NS;
        } else {
            // Napis zostaje na chwile, zeby nie migal; klatki sa juz znow zapisywane.
            level = ns < warnUntil ? SLOW_DOWN : OK;
        }
        return level;
    }

    private void remember(long ns, float[] t, float[] q) {
        lastNs = ns;
        System.arraycopy(t, 0, lastT, 0, 3);
        System.arraycopy(q, 0, lastQ, 0, 4);
    }
}
