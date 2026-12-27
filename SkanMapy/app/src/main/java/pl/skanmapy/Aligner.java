package pl.skanmapy;

import java.util.Arrays;

/**
 * Dopasowuje nowa klatke do gotowej mapy (ICP punkt-plaszczyzna).
 * Poprawka to obrot wokol pionu i przesuniecie: pion ARCore zna z czujnikow i jest wiarygodny.
 */
final class Aligner {
    /** Rzadka siatka srednich polozen powierzchni. */
    static final class Grid {
        final float cell;
        private final int mask, cap;
        private final int[] table;
        private final long[] keys;
        private final float[] xyz;
        private final short[] n;
        private final float[] cov;      // xx xy xz yy yz zz wokol sredniej
        private final float[] normal;   // kierunek powierzchni w komorce
        private final short[] fresh;    // przy ilu punktach policzono kierunek
        private final boolean[] flat;   // false = naroznik lub szum, nie nadaje sie do dopasowania
        private int size;

        Grid(float cell, int cap) {
            this.cell = cell;
            this.cap = cap;
            int t = Integer.highestOneBit(cap) << 2;
            mask = t - 1;
            table = new int[t];
            keys = new long[cap];
            xyz = new float[cap * 3];
            n = new short[cap];
            cov = new float[cap * 6];
            normal = new float[cap * 3];
            fresh = new short[cap];
            flat = new boolean[cap];
        }

        void clear() {
            Arrays.fill(table, 0);
            size = 0;
        }

        private int slot(long key) {
            int s = (int) ((key * 0x9E3779B97F4A7C15L) >>> 40) & mask;
            int id;
            while ((id = table[s]) != 0 && keys[id - 1] != key) s = (s + 1) & mask;
            return s;
        }

        private static long key(long x, long y, long z) {
            return (x & 0x1FFFFF) << 42 | (y & 0x1FFFFF) << 21 | (z & 0x1FFFFF);
        }

        void add(float x, float y, float z) {
            long k = key((long) Math.floor(x / cell), (long) Math.floor(y / cell), (long) Math.floor(z / cell));
            int s = slot(k), id = table[s] - 1;
            if (id < 0) {
                if (size >= cap) return;
                id = size++;
                table[s] = id + 1;
                keys[id] = k;
                n[id] = 0;
                fresh[id] = 0;
                flat[id] = false;
                xyz[3 * id] = xyz[3 * id + 1] = xyz[3 * id + 2] = 0;
                Arrays.fill(cov, 6 * id, 6 * id + 6, 0);
            }
            if (n[id] < 400) n[id]++;
            float w = 1f / n[id], dx = x - xyz[3 * id], dy = y - xyz[3 * id + 1], dz = z - xyz[3 * id + 2];
            xyz[3 * id] += dx * w;
            xyz[3 * id + 1] += dy * w;
            xyz[3 * id + 2] += dz * w;
            int c = 6 * id;
            float u = 1 - w;
            cov[c] = u * (cov[c] + w * dx * dx);
            cov[c + 1] = u * (cov[c + 1] + w * dx * dy);
            cov[c + 2] = u * (cov[c + 2] + w * dx * dz);
            cov[c + 3] = u * (cov[c + 3] + w * dy * dy);
            cov[c + 4] = u * (cov[c + 4] + w * dy * dz);
            cov[c + 5] = u * (cov[c + 5] + w * dz * dz);
        }

        /** Kierunek powierzchni = os najmniejszego rozrzutu punktow w komorce. */
        private void refresh(int id) {
            fresh[id] = n[id];
            int c = 6 * id;
            double a = cov[c], b = cov[c + 1], d = cov[c + 2], e = cov[c + 3], f = cov[c + 4], g = cov[c + 5];
            double q = (a + e + g) / 3;
            double p = Math.sqrt((sq(a - q) + sq(e - q) + sq(g - q) + 2 * (b * b + d * d + f * f)) / 6);
            flat[id] = false;
            if (p < 1e-9) return;
            double A = (a - q) / p, B = b / p, D = d / p, E = (e - q) / p, F = f / p, G = (g - q) / p;
            double h = (A * (E * G - F * F) - B * (B * G - F * D) + D * (B * F - E * D)) / 2;
            double phi = Math.acos(Math.max(-1, Math.min(1, h))) / 3;
            double hi = q + 2 * p * Math.cos(phi), lo = q + 2 * p * Math.cos(phi + 2 * Math.PI / 3), mid = 3 * q - hi - lo;
            if (mid < sq(cell * 0.12) || lo > 0.2 * mid) return;
            double[][] m = {{a - lo, b, d}, {b, e - lo, f}, {d, f, g - lo}};
            double best = 0;
            for (int i = 0; i < 3; i++) {
                double[] u = m[i], v = m[(i + 1) % 3];
                double x = u[1] * v[2] - u[2] * v[1], y = u[2] * v[0] - u[0] * v[2], z = u[0] * v[1] - u[1] * v[0], l = x * x + y * y + z * z;
                if (l > best) {
                    best = l;
                    l = Math.sqrt(l);
                    normal[3 * id] = (float) (x / l);
                    normal[3 * id + 1] = (float) (y / l);
                    normal[3 * id + 2] = (float) (z / l);
                }
            }
            flat[id] = best > 0;
        }

        private static double sq(double v) { return v * v; }

        /** Najblizsza srednia w sasiednich komorkach albo -1. */
        int nearest(double x, double y, double z, double maxD) {
            long cx = (long) Math.floor(x / cell), cy = (long) Math.floor(y / cell), cz = (long) Math.floor(z / cell);
            double best = maxD * maxD;
            int r = -1;
            for (int a = -1; a <= 1; a++) for (int b = -1; b <= 1; b++) for (int c = -1; c <= 1; c++) {
                int id = table[slot(key(cx + a, cy + b, cz + c))] - 1;
                if (id < 0 || n[id] < 6) continue;
                if (n[id] > fresh[id] * 1.25) refresh(id);
                double dx = xyz[3 * id] - x, dy = xyz[3 * id + 1] - y, dz = xyz[3 * id + 2] - z, d = dx * dx + dy * dy + dz * dz;
                if (d < best) {
                    best = d;
                    r = id;
                }
            }
            return r;
        }
    }

    /** x' = obrot(yaw) * x + t */
    static final class Fix {
        double yaw, x, y, z;

        Fix() {}
        Fix(double yaw, double x, double y, double z) {
            this.yaw = yaw;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        /** Najpierw b, potem ta poprawka. */
        Fix after(Fix b) {
            double c = Math.cos(yaw), s = Math.sin(yaw);
            return new Fix(yaw + b.yaw, c * b.x + s * b.z + x, b.y + y, -s * b.x + c * b.z + z);
        }

        Fix inverse() {
            double c = Math.cos(yaw), s = Math.sin(yaw);
            return new Fix(-yaw, -(c * x - s * z), -y, -(s * x + c * z));
        }

        void apply(float[] in, float[] out, int n) {
            float c = (float) Math.cos(yaw), s = (float) Math.sin(yaw);
            for (int i = 0; i < 3 * n; i += 3) {
                float a = in[i], b = in[i + 2];
                out[i] = c * a + s * b + (float) x;
                out[i + 1] = in[i + 1] + (float) y;
                out[i + 2] = -s * a + c * b + (float) z;
            }
        }

        void applyPose(float[] m, float[] out) {
            float c = (float) Math.cos(yaw), s = (float) Math.sin(yaw);
            for (int k = 0; k < 16; k += 4) {
                float a = m[k], b = m[k + 1], d = m[k + 2], w = m[k + 3];
                out[k] = c * a + s * d + (float) x * w;
                out[k + 1] = b + (float) y * w;
                out[k + 2] = -s * a + c * d + (float) z * w;
                out[k + 3] = w;
            }
        }
    }

    static final class Result {
        Fix fix;
        double overlap;  // jaka czesc klatki trafia w znana mape
        double inliers;  // jaka czesc trafien lezy na powierzchni
        double rigid;    // 0 = sama plaszczyzna (np. podloga), polozenie niepewne
        double score() { return overlap * inliers; }
    }

    private final Grid coarse = new Grid(0.24f, 60_000), fine = new Grid(0.08f, 300_000);

    void clear() {
        coarse.clear();
        fine.clear();
    }

    boolean empty() { return coarse.size < 40; }

    void add(float[] p, int n) {
        for (int i = 0; i < 3 * n; i += 3) {
            coarse.add(p[i], p[i + 1], p[i + 2]);
            fine.add(p[i], p[i + 1], p[i + 2]);
        }
    }

    /** p, nrm: probka klatki w ukladzie ARCore; start: przyblizona poprawka. */
    Result align(float[] p, float[] nrm, int n, Fix start, boolean wide, double tol) {
        Fix f = start;
        if (wide) for (int i = 0; i < 12; i++) f = step(coarse, p, nrm, n, f, start, 0.40, 0.10, 0.001);
        Fix anchor = f;
        for (int i = 0; i < 8; i++) f = step(fine, p, nrm, n, f, anchor, 0.13, 0.03, wide ? 0.002 : 0.08);
        return evaluate(p, nrm, n, f, tol);
    }

    /** Ocenia, jak dobrze klatka pasuje do mapy przy danej poprawce. */
    Result evaluate(float[] p, float[] nrm, int n, Fix f, double tol) {
        Result r = new Result();
        r.fix = f;
        int any = 0, hit = 0, in = 0;
        double[][] a = new double[3][3];
        double c = Math.cos(f.yaw), s = Math.sin(f.yaw);
        for (int i = 0; i < n; i++) {
            double x = c * p[3 * i] + s * p[3 * i + 2] + f.x, y = p[3 * i + 1] + f.y, z = -s * p[3 * i] + c * p[3 * i + 2] + f.z;
            int id = fine.nearest(x, y, z, 0.13);
            if (id < 0) continue;
            any++;
            if (!facing(fine, id, nrm, i, c, s)) continue;
            hit++;
            double[] v = {fine.normal[3 * id], fine.normal[3 * id + 1], fine.normal[3 * id + 2]};
            double e = v[0] * (x - fine.xyz[3 * id]) + v[1] * (y - fine.xyz[3 * id + 1]) + v[2] * (z - fine.xyz[3 * id + 2]);
            if (Math.abs(e) > tol) continue;
            in++;
            for (int j = 0; j < 3; j++) for (int k = 0; k < 3; k++) a[j][k] += v[j] * v[k];
        }
        r.overlap = n == 0 ? 0 : (double) any / n;
        r.inliers = hit < 40 ? 0 : (double) in / hit;
        // Wyznacznik / N^3: 1/27 dla trzech rownych kierunkow, ok. 0 dla jednej plaszczyzny.
        double det = a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1]) - a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0])
                + a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0]);
        r.rigid = in == 0 ? 0 : 27 * det / Math.pow(in, 3);
        return r;
    }

    private static boolean facing(Grid g, int id, float[] nrm, int i, double c, double s) {
        if (!g.flat[id]) return false;
        double d = (c * nrm[3 * i] + s * nrm[3 * i + 2]) * g.normal[3 * id] + nrm[3 * i + 1] * g.normal[3 * id + 1]
                + (-s * nrm[3 * i] + c * nrm[3 * i + 2]) * g.normal[3 * id + 2];
        return Math.abs(d) > 0.6;
    }

    private Fix step(Grid g, float[] p, float[] nrm, int n, Fix f, Fix start, double maxD, double huber, double prior) {
        double c = Math.cos(f.yaw), s = Math.sin(f.yaw), mx = 0, mz = 0;
        for (int i = 0; i < n; i++) {
            mx += p[3 * i];
            mz += p[3 * i + 2];
        }
        mx /= Math.max(1, n);
        mz /= Math.max(1, n);
        double ox = c * mx + s * mz + f.x, oz = -s * mx + c * mz + f.z; // obrot wokol srodka klatki
        double[][] a = new double[4][5];
        double[] j = new double[4];
        int used = 0;
        for (int i = 0; i < n; i++) {
            double x = c * p[3 * i] + s * p[3 * i + 2] + f.x, y = p[3 * i + 1] + f.y, z = -s * p[3 * i] + c * p[3 * i + 2] + f.z;
            int id = g.nearest(x, y, z, maxD);
            if (id < 0) continue;
            if (!facing(g, id, nrm, i, c, s)) continue;
            used++;
            double nx = g.normal[3 * id], ny = g.normal[3 * id + 1], nz = g.normal[3 * id + 2];
            double e = nx * (x - g.xyz[3 * id]) + ny * (y - g.xyz[3 * id + 1]) + nz * (z - g.xyz[3 * id + 2]);
            double w = 1 / (1 + (e / huber) * (e / huber));
            j[0] = nx * (z - oz) - nz * (x - ox);
            j[1] = nx;
            j[2] = ny;
            j[3] = nz;
            for (int k = 0; k < 4; k++) {
                for (int l = 0; l < 4; l++) a[k][l] += w * j[k] * j[l];
                a[k][4] -= w * j[k] * e;
            }
        }
        if (used < 60) return f;
        // Hamulec: kierunki, ktorych klatka nie widzi (np. sama podloga), zostaja bez zmian.
        // Odchylenie liczymy od pozycji startowej, wiec male bledy nie narastaja.
        double c0 = Math.cos(start.yaw), s0 = Math.sin(start.yaw);
        double[] off = {f.yaw - start.yaw, ox - (c0 * mx + s0 * mz + start.x), f.y - start.y, oz - (-s0 * mx + c0 * mz + start.z)};
        for (int k = 0; k < 4; k++) {
            a[k][k] += prior * used;
            a[k][4] -= prior * used * off[k];
        }
        double[] d = solve(a);
        double yaw = clamp(d[0], 0.1), tx = clamp(d[1], 0.15), ty = clamp(d[2], 0.15), tz = clamp(d[3], 0.15);
        double cc = Math.cos(yaw), ss = Math.sin(yaw);
        Fix inc = new Fix(yaw, ox - (cc * ox + ss * oz) + tx, ty, oz - (-ss * ox + cc * oz) + tz);
        return inc.after(f);
    }

    private static double clamp(double v, double m) { return v != v ? 0 : Math.max(-m, Math.min(m, v)); }

    private static double[] solve(double[][] a) {
        int n = 4;
        for (int i = 0; i < n; i++) {
            int p = i;
            for (int r = i + 1; r < n; r++) if (Math.abs(a[r][i]) > Math.abs(a[p][i])) p = r;
            double[] t = a[i];
            a[i] = a[p];
            a[p] = t;
            if (Math.abs(a[i][i]) < 1e-12) return new double[n];
            for (int r = i + 1; r < n; r++) {
                double k = a[r][i] / a[i][i];
                for (int c = i; c <= n; c++) a[r][c] -= k * a[i][c];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            x[i] = a[i][n];
            for (int c = i + 1; c < n; c++) x[i] -= a[i][c] * x[c];
            x[i] /= a[i][i];
        }
        return x;
    }
}
