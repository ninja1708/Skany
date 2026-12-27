package pl.skanmapy;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Zapis chmury punktow do pliku PLY (Blender, CloudCompare, MeshLab). Jednostka: metry. */
final class Ply {
    static void write(OutputStream out, VoxelMap.Snapshot s) throws IOException {
        String head = "ply\nformat binary_little_endian 1.0\ncomment Skan Mapy, jednostka: metr, Y w gore\n"
                + "element vertex " + s.n + "\nproperty float x\nproperty float y\nproperty float z\n"
                + "property uchar red\nproperty uchar green\nproperty uchar blue\nend_header\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        ByteBuffer b = ByteBuffer.allocate(15 * 4096).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < s.n; i++) {
            b.putFloat(s.xyz[3 * i]).putFloat(s.xyz[3 * i + 1]).putFloat(s.xyz[3 * i + 2]);
            b.put(s.rgb, 3 * i, 3);
            if (!b.hasRemaining()) {
                out.write(b.array(), 0, b.position());
                b.clear();
            }
        }
        out.write(b.array(), 0, b.position());
    }
}
