package pl.skanmapy;

/** Kopia jednej klatki: glebia, pewnosc, kolor i pozycja telefonu. Przelicza ja na punkty 3D. */
final class DepthFrame {
    int w, h;               // rozmiar mapy glebi
    short[] depth = new short[0];   // mm
    byte[] conf = new byte[0];
    float dfx, dfy, dcx, dcy;

    int cw, ch;             // rozmiar obrazu kolorowego
    byte[] y = new byte[0], u = new byte[0], v = new byte[0];
    int yRow, uvRow, uvPix;
    float cfx, cfy, ccx, ccy;

    final float[] pose = new float[16]; // aparat -> swiat, kolumnami, os -Z do przodu
    int id;

    float[] outXyz = new float[0];
    int[] outRgb = new int[0];

    void sizeDepth(int w, int h) {
        this.w = w;
        this.h = h;
        if (depth.length != w * h) {
            depth = new short[w * h];
            conf = new byte[w * h];
            outXyz = new float[w * h * 3];
            outRgb = new int[w * h];
        }
    }

    int unproject(float minM, float maxM, int minConf) {
        int n = 0;
        for (int j = 1; j < h - 1; j++) {
            for (int i = 1; i < w - 1; i++) {
                int k = j * w + i;
                int mm = depth[k] & 0xFFFF;
                if (mm == 0 || (conf[k] & 255) < minConf) continue;
                float d = mm * 0.001f;
                if (d < minM || d > maxM) continue;
                // Krawedzie: skok glebi miedzy sasiadami daje "latajace" punkty.
                int tol = mm / 16;
                if (jump(mm, k - 1, tol) || jump(mm, k + 1, tol) || jump(mm, k - w, tol) || jump(mm, k + w, tol)) continue;
                float x = (i + 0.5f - dcx) * d / dfx;
                float yy = (dcy - j - 0.5f) * d / dfy;
                int cu = Math.round(cfx * x / d + ccx);
                int cv = Math.round(ccy - cfy * yy / d);
                if (cu < 0 || cv < 0 || cu >= cw || cv >= ch) continue;
                outXyz[3 * n] = pose[0] * x + pose[4] * yy - pose[8] * d + pose[12];
                outXyz[3 * n + 1] = pose[1] * x + pose[5] * yy - pose[9] * d + pose[13];
                outXyz[3 * n + 2] = pose[2] * x + pose[6] * yy - pose[10] * d + pose[14];
                outRgb[n++] = color(cu, cv);
            }
        }
        return n;
    }

    float[] sampleXyz = new float[0], sampleN = new float[0];

    /** Rzadka probka punktow z kierunkiem powierzchni, do dopasowania klatki do mapy. */
    int sample(float minM, float maxM, int minConf) {
        final int st = 3, r = 2;
        int cap = (w / st + 1) * (h / st + 1) * 3;
        if (sampleXyz.length != cap) {
            sampleXyz = new float[cap];
            sampleN = new float[cap];
        }
        int n = 0;
        for (int j = r; j < h - r; j += st) {
            for (int i = r; i < w - r; i += st) {
                int k = j * w + i, mm = depth[k] & 0xFFFF;
                if (mm < minM * 1000 || mm > maxM * 1000 || (conf[k] & 255) < minConf) continue;
                int l = depth[k - r] & 0xFFFF, q = depth[k + r] & 0xFFFF, a = depth[k - r * w] & 0xFFFF, b = depth[k + r * w] & 0xFFFF;
                int tol = mm / 10;
                if (l == 0 || q == 0 || a == 0 || b == 0 || Math.abs(l - q) > tol || Math.abs(a - b) > tol) continue;
                float d = mm * 0.001f, x = (i + 0.5f - dcx) / dfx, y = (dcy - j - 0.5f) / dfy;
                float dl = l * 0.001f, dq = q * 0.001f, da = a * 0.001f, db = b * 0.001f, ex = r / dfx, ey = r / dfy;
                float ux = (x + ex) * dq - (x - ex) * dl, uy = y * (dq - dl), uz = -(dq - dl);
                float vx = x * (da - db), vy = (y + ey) * da - (y - ey) * db, vz = -(da - db);
                float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
                float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (len < 1e-9f) continue;
                nx /= len;
                ny /= len;
                nz /= len;
                for (int c = 0; c < 3; c++) {
                    sampleXyz[3 * n + c] = pose[c] * x * d + pose[4 + c] * y * d - pose[8 + c] * d + pose[12 + c];
                    sampleN[3 * n + c] = pose[c] * nx + pose[4 + c] * ny + pose[8 + c] * nz;
                }
                n++;
            }
        }
        return n;
    }

    private boolean jump(int mm, int k, int tol) {
        int o = depth[k] & 0xFFFF;
        return o != 0 && Math.abs(o - mm) > tol;
    }

    private int color(int cu, int cv) {
        int yy = y[cv * yRow + cu] & 255;
        int o = (cv >> 1) * uvRow + (cu >> 1) * uvPix;
        int uu = (u[o] & 255) - 128, vv = (v[o] & 255) - 128;
        int r = clamp(yy + 1.402f * vv);
        int g = clamp(yy - 0.344f * uu - 0.714f * vv);
        int b = clamp(yy + 1.772f * uu);
        return r << 16 | g << 8 | b;
    }

    private static int clamp(float x) {
        return x < 0 ? 0 : x > 255 ? 255 : (int) x;
    }

    /** Typowa odleglosc do sceny w metrach (mediana z rzadkiej probki). */
    float medianDepth() {
        int[] s = new int[400];
        int n = 0, step = Math.max(1, w * h / 399);
        for (int k = 0; k < w * h && n < 400; k += step) {
            int mm = depth[k] & 0xFFFF;
            if (mm > 0 && conf[k] != 0) s[n++] = mm;
        }
        if (n < 20) return 0;
        java.util.Arrays.sort(s, 0, n);
        return s[n / 2] * 0.001f;
    }
}
