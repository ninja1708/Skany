package pl.skanmapy;

import pl.skanmapy.Aligner.Fix;
import pl.skanmapy.Aligner.Result;

/** Trzyma poprawke miedzy ARCore a mapa: wykrywa skoki pozycji i nie wpuszcza do mapy niepewnych klatek. */
final class PoseKeeper {
    private static final double KEEP = 0.75;
    private final Aligner aligner = new Aligner();
    private Fix fix = new Fix();     // ARCore -> mapa
    private Fix beforeJump;          // druga mozliwosc po skoku: ARCore wrocil na wlasciwe miejsce
    private final float[] last = new float[16], prev = new float[16];
    private long lastNs, prevNs;
    private int conflicts;
    private boolean lost;
    int jumps, losses, rejected, corrected;
    float maxJump;

    synchronized void clear() {
        aligner.clear();
        fix = new Fix();
        beforeJump = null;
        lastNs = prevNs = 0;
        conflicts = 0;
        lost = false;
        jumps = losses = rejected = corrected = 0;
        maxJump = 0;
    }

    synchronized boolean lost() { return lost; }

    /** ARCore stracil sledzenie. */
    synchronized void trackingLost() {
        if (lastNs == 0) return;
        lastNs = prevNs = 0;
        losses++;
        if (!aligner.empty()) lost = true;
    }

    /** Wolane co klatke. Zwraca true, gdy pozycja skoczyla szybciej, niz moze ruszyc sie reka. */
    synchronized boolean track(long ns, float[] m) {
        boolean jump = false;
        if (prevNs != 0 && ns > lastNs && ns - lastNs < 2.5e8 && lastNs > prevNs) {
            double k = (double) (ns - lastNs) / (lastNs - prevNs);
            k = Math.min(k, 2);
            double px = last[12] + (last[12] - prev[12]) * k, py = last[13] + (last[13] - prev[13]) * k, pz = last[14] + (last[14] - prev[14]) * k;
            double d = Math.sqrt(sq(m[12] - px) + sq(m[13] - py) + sq(m[14] - pz));
            double turn = wrap(yawBetween(last, m) - yawBetween(prev, last) * k);
            double limit = 0.05 * Math.max(1, (ns - lastNs) / 3.3e7);
            if (d > limit || Math.abs(turn) > Math.toRadians(7)) {
                jump = true;
                jumps++;
                maxJump = Math.max(maxJump, (float) d);
                // Zachowujemy ciaglosc: nowa pozycja ARCore ma oznaczac to samo miejsce, co przewidywana.
                double c = Math.cos(-turn), s = Math.sin(-turn);
                Fix j = new Fix(-turn, px - (c * m[12] + s * m[14]), py - m[13], pz - (-s * m[12] + c * m[14]));
                if (beforeJump == null) beforeJump = fix;
                fix = fix.after(j);
                prevNs = 0;
            }
        }
        if (jump) {
            System.arraycopy(m, 0, last, 0, 16);
            lastNs = ns;
        } else if (ns > lastNs) {
            System.arraycopy(last, 0, prev, 0, 16);
            prevNs = lastNs;
            System.arraycopy(m, 0, last, 0, 16);
            lastNs = ns;
        }
        return jump;
    }

    synchronized void toMap(float[] m, float[] out) { fix.applyPose(m, out); }

    /** Sprawdza klatke wobec mapy. Zwraca poprawke do dodania punktow albo null, gdy klatke trzeba pominac. */
    Fix check(float[] p, float[] n, int count, float depthM) {
        Fix start, alt;
        boolean wasLost;
        synchronized (this) {
            start = fix;
            alt = beforeJump;
            wasLost = lost;
        }
        if (aligner.empty()) return start;
        if (count < 120) {
            rejected++;
            return null;
        }
        double tol = Math.max(0.03, 0.02 * depthM);
        Result now = aligner.evaluate(p, n, count, start, tol);
        // Gdy ARCore trzyma pozycje, nie ruszamy jej: ciagle drobne poprawki same tworzylyby dryf.
        if (!wasLost && alt == null && now.overlap > 0.25 && now.inliers > KEEP) {
            synchronized (this) {
                conflicts = 0;
            }
            return start;
        }
        Result r = aligner.align(p, n, count, start, wasLost, tol);
        if (!wasLost && now.inliers > 0.5 && r.inliers < now.inliers + 0.08) r = now;
        if (alt != null) {
            Result b = aligner.align(p, n, count, alt, wasLost, tol);
            if (b.score() > r.score() * 1.1) r = b;
        }
        synchronized (this) {
            boolean good = wasLost
                    ? r.overlap > 0.35 && r.inliers > 0.6 && r.rigid > 0.02
                    : r.overlap > 0.25 && r.inliers > 0.5;
            if (good) {
                // W trakcie liczenia mogl zajsc nowy skok, wiec nakladamy tylko zmiane.
                fix = r.fix.after(start.inverse()).after(fix);
                beforeJump = null;
                lost = false;
                conflicts = 0;
                corrected++;
                return r.fix;
            }
            if (!wasLost && r.overlap <= 0.25 && alt == null) {
                conflicts = 0;
                return start; // nowy teren, nie ma do czego dopasowac
            }
            rejected++;
            if (++conflicts > 8) lost = true;
            return null;
        }
    }

    void added(float[] p, int n) { aligner.add(p, n); }

    private static double sq(double v) { return v * v; }

    private static double wrap(double a) { return Math.atan2(Math.sin(a), Math.cos(a)); }

    /** Obrot wokol pionu miedzy dwiema pozami (najlepsze dopasowanie osi w plaszczyznie poziomej). */
    private static double yawBetween(float[] a, float[] b) {
        double s = 0, c = 0;
        for (int k = 0; k < 12; k += 4) {
            c += a[k] * b[k] + a[k + 2] * b[k + 2];
            s += a[k + 2] * b[k] - a[k] * b[k + 2];
        }
        return Math.atan2(s, c);
    }
}
