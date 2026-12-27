package pl.skanmapy;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.BitSet;

/** Mapa punktow: przestrzen podzielona na kostki, kazda kostka usrednia trafienia w jeden punkt. */
final class VoxelMap {
    static final int BLOCK = 4096;
    static final int STRIDE = 16; // x,y,z float + rgba
    static final int CONFIRM = 2; // punkt pokazujemy dopiero, gdy widzialy go 2 rozne klatki

    final int capacity;
    private final int mask;
    private final int[] table;
    private final long[] keys;
    private final float[] xyz;
    private final byte[] rgb;
    private final short[] hits;
    private final int[] lastFrame;
    private final BitSet dirty = new BitSet();
    private int size;
    private int confirmed;
    private float voxel = 0.02f;

    VoxelMap(int capacity) {
        this.capacity = capacity;
        int t = Integer.highestOneBit(capacity) << 2;
        mask = t - 1;
        table = new int[t];
        keys = new long[capacity];
        xyz = new float[capacity * 3];
        rgb = new byte[capacity * 3];
        hits = new short[capacity];
        lastFrame = new int[capacity];
    }

    synchronized void clear(float voxelMeters) {
        Arrays.fill(table, 0);
        size = 0;
        confirmed = 0;
        dirty.clear();
        voxel = voxelMeters;
    }

    synchronized int size() { return size; }
    synchronized int confirmed() { return confirmed; }
    synchronized boolean full() { return size >= capacity; }

    synchronized void add(int n, float[] p, int[] color, int frame) {
        for (int i = 0; i < n; i++) {
            addOne(p[3 * i], p[3 * i + 1], p[3 * i + 2], color[i], frame);
        }
    }

    private void addOne(float x, float y, float z, int c, int frame) {
        long kx = (long) Math.floor(x / voxel) & 0x1FFFFF;
        long ky = (long) Math.floor(y / voxel) & 0x1FFFFF;
        long kz = (long) Math.floor(z / voxel) & 0x1FFFFF;
        long key = kx << 42 | ky << 21 | kz;
        long h = key * 0x9E3779B97F4A7C15L;
        int slot = (int) (h >>> 40) & mask;
        int id;
        while ((id = table[slot]) != 0 && keys[id - 1] != key) slot = (slot + 1) & mask;
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        if (id == 0) {
            if (size >= capacity) return;
            id = size++;
            table[slot] = id + 1;
            keys[id] = key;
            xyz[3 * id] = x;
            xyz[3 * id + 1] = y;
            xyz[3 * id + 2] = z;
            rgb[3 * id] = (byte) r;
            rgb[3 * id + 1] = (byte) g;
            rgb[3 * id + 2] = (byte) b;
            hits[id] = 1;
            lastFrame[id] = frame;
            dirty.set(id / BLOCK);
            return;
        }
        id--;
        if (lastFrame[id] == frame) return;
        lastFrame[id] = frame;
        int k = hits[id] + 1;
        if (k > 30) k = 30; // po 30 trafieniach srednia ruchoma
        hits[id] = (short) k;
        if (k == CONFIRM) confirmed++;
        float w = 1f / k;
        xyz[3 * id] += (x - xyz[3 * id]) * w;
        xyz[3 * id + 1] += (y - xyz[3 * id + 1]) * w;
        xyz[3 * id + 2] += (z - xyz[3 * id + 2]) * w;
        rgb[3 * id] = mix(rgb[3 * id], r, w);
        rgb[3 * id + 1] = mix(rgb[3 * id + 1], g, w);
        rgb[3 * id + 2] = mix(rgb[3 * id + 2], b, w);
        dirty.set(id / BLOCK);
    }

    private static byte mix(byte old, int now, float w) {
        int o = old & 255;
        return (byte) Math.round(o + (now - o) * w);
    }

    synchronized void markAllDirty() {
        if (size > 0) dirty.set(0, (size - 1) / BLOCK + 1);
    }

    /** Kopiuje jeden zmieniony blok do bufora. Zwraca numer bloku albo -1. */
    synchronized int nextDirty(int from, ByteBuffer out) {
        int b = dirty.nextSetBit(from);
        if (b < 0) return -1;
        dirty.clear(b);
        out.clear();
        int end = Math.min(size, (b + 1) * BLOCK);
        for (int i = b * BLOCK; i < end; i++) {
            out.putFloat(xyz[3 * i]).putFloat(xyz[3 * i + 1]).putFloat(xyz[3 * i + 2]);
            out.put(rgb[3 * i]).put(rgb[3 * i + 1]).put(rgb[3 * i + 2]);
            out.put((byte) (hits[i] >= CONFIRM ? 255 : 0));
        }
        out.flip();
        return b;
    }

    static final class Snapshot {
        int n;
        float[] xyz;
        byte[] rgb;
    }

    /** Kopia potwierdzonych punktow do zapisu. */
    synchronized Snapshot snapshot() {
        Snapshot s = new Snapshot();
        s.xyz = new float[confirmed * 3];
        s.rgb = new byte[confirmed * 3];
        for (int i = 0; i < size; i++) {
            if (hits[i] < CONFIRM) continue;
            System.arraycopy(xyz, 3 * i, s.xyz, 3 * s.n, 3);
            System.arraycopy(rgb, 3 * i, s.rgb, 3 * s.n, 3);
            s.n++;
        }
        return s;
    }
}
