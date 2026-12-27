package pl.skanmapy;

import android.opengl.GLES20;
import android.opengl.Matrix;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Rysuje mape punktow, trase i telefon. Metody gl* wolaj tylko z watku OpenGL. */
final class MapView3D {
    static final int FOLLOW = 0, TOP = 1, FREE = 2;
    private static final int MAX_PATH = 20000;

    private static final String VS = "uniform mat4 m; uniform float s; attribute vec3 p; attribute vec4 c; varying vec3 v;\n"
            + "void main(){ gl_Position = c.a > 0.5 ? m*vec4(p,1.0) : vec4(2.0,2.0,2.0,1.0);\n"
            + " gl_PointSize = clamp(s/max(gl_Position.w,0.01),1.5,14.0); v = c.rgb; }";
    private static final String FS = "precision mediump float; varying vec3 v; void main(){ gl_FragColor = vec4(v,1.0); }";

    private final VoxelMap map;
    private int prog, aP, aC, uM, uS;
    private int[] vbo;
    private final ByteBuffer block = ByteBuffer.allocateDirect(VoxelMap.BLOCK * VoxelMap.STRIDE).order(ByteOrder.nativeOrder());
    private final FloatBuffer path = ByteBuffer.allocateDirect(MAX_PATH * 12).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer frustum = ByteBuffer.allocateDirect(16 * 12).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private int pathN;
    private float px, py, pz;

    private final float[] pose = new float[16], view = new float[16], proj = new float[16], vp = new float[16];
    private boolean havePose;
    private float heading;

    // Zmieniane z watku interfejsu, pod blokada this.
    private int mode = FOLLOW;
    private float yaw, pitch = 35, dist = 3.5f;
    private float tx, ty, tz;

    MapView3D(VoxelMap map) { this.map = map; }

    synchronized int mode() { return mode; }

    synchronized void setMode(int m) {
        mode = m;
        yaw = 0;
        pitch = m == TOP ? 89 : 35;
        dist = m == TOP ? 6f : 3.5f;
    }

    synchronized void orbit(float dx, float dy) {
        yaw -= dx * 0.3f;
        pitch = Math.max(-20, Math.min(89, pitch + dy * 0.3f));
    }

    synchronized void zoom(float factor) { dist = Math.max(0.4f, Math.min(40, dist * factor)); }

    /** Przesuniecie dwoma palcami: widok przestaje podazac za telefonem. */
    synchronized void pan(float dx, float dy, float viewHeight) {
        if (mode != FREE) {
            yaw += heading;
            mode = FREE;
        }
        float k = dist * 1.1f / viewHeight;
        double a = Math.toRadians(yaw);
        float side = -dx * k, fwd = dy * k;
        tx += (float) (Math.cos(a) * side - Math.sin(a) * fwd);
        tz += (float) (-Math.sin(a) * side - Math.cos(a) * fwd);
    }

    synchronized void clearPath() { pathN = 0; }

    synchronized void setPose(float[] m, boolean record) {
        System.arraycopy(m, 0, pose, 0, 16);
        // Kierunek patrzenia: -Z aparatu rzutowane na podloge; pomijamy, gdy telefon patrzy pionowo.
        float fx = -m[8], fz = -m[10];
        if (Math.hypot(fx, fz) > 0.25) {
            float target = (float) Math.toDegrees(Math.atan2(-fx, -fz));
            float d = ((target - heading) % 360 + 540) % 360 - 180;
            heading += havePose ? d * 0.06f : d;
        }
        if (mode != FREE) {
            float k = havePose ? 0.12f : 1f;
            float ahead = mode == FOLLOW ? 0.8f : 0f;
            tx += (m[12] - m[8] * ahead - tx) * k;
            ty += (m[13] - m[9] * ahead - ty) * k;
            tz += (m[14] - m[10] * ahead - tz) * k;
        }
        havePose = true;
        if (record && pathN < MAX_PATH) {
            float dx = m[12] - px, dy = m[13] - py, dz = m[14] - pz;
            if (pathN == 0 || dx * dx + dy * dy + dz * dz > 0.03f * 0.03f) {
                px = m[12];
                py = m[13];
                pz = m[14];
                path.put(3 * pathN, px);
                path.put(3 * pathN + 1, py);
                path.put(3 * pathN + 2, pz);
                pathN++;
            }
        }
    }

    void glCreate() {
        prog = GlUtil.program(VS, FS);
        aP = GLES20.glGetAttribLocation(prog, "p");
        aC = GLES20.glGetAttribLocation(prog, "c");
        uM = GLES20.glGetUniformLocation(prog, "m");
        uS = GLES20.glGetUniformLocation(prog, "s");
        // Bufory powstaja po kolei, zeby nie zajmowac od razu calej pamieci.
        vbo = new int[(map.capacity + CHUNK * VoxelMap.BLOCK - 1) / (CHUNK * VoxelMap.BLOCK)];
        map.markAllDirty();
    }

    private static final int CHUNK = 16; // blokow w jednym buforze

    private void upload() {
        int from = 0;
        for (int k = 0; k < 40; k++) {
            int b = map.nextDirty(from, block);
            if (b < 0) return;
            from = b + 1;
            int c = b / CHUNK;
            if (vbo[c] == 0) {
                int[] id = new int[1];
                GLES20.glGenBuffers(1, id, 0);
                vbo[c] = id[0];
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[c]);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, CHUNK * VoxelMap.BLOCK * VoxelMap.STRIDE, null, GLES20.GL_DYNAMIC_DRAW);
            } else {
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[c]);
            }
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, (b % CHUNK) * VoxelMap.BLOCK * VoxelMap.STRIDE, block.remaining(), block);
        }
    }

    void glDraw(int w, int h, float voxel) {
        upload();
        int n = map.size();
        int drawPath;
        synchronized (this) {
            float yawAll = mode == FREE ? yaw : heading + yaw;
            double a = Math.toRadians(yawAll), e = Math.toRadians(pitch);
            float ex = tx + (float) (Math.sin(a) * Math.cos(e)) * dist;
            float ey = ty + (float) Math.sin(e) * dist;
            float ez = tz + (float) (Math.cos(a) * Math.cos(e)) * dist;
            Matrix.setLookAtM(view, 0, ex, ey, ez, tx, ty, tz, 0, 1, 0);
            drawPath = pathN;
            fillFrustum();
        }
        Matrix.perspectiveM(proj, 0, 55, (float) w / h, 0.05f, 120f);
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0);

        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthMask(true);
        GLES20.glUseProgram(prog);
        GLES20.glUniformMatrix4fv(uM, 1, false, vp, 0);
        GLES20.glUniform1f(uS, voxel * 1.3f * h * proj[5] * 0.5f);
        GLES20.glEnableVertexAttribArray(aP);
        GLES20.glEnableVertexAttribArray(aC);
        int per = CHUNK * VoxelMap.BLOCK;
        for (int c = 0; c * per < n; c++) {
            if (vbo[c] == 0) break;
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[c]);
            GLES20.glVertexAttribPointer(aP, 3, GLES20.GL_FLOAT, false, VoxelMap.STRIDE, 0);
            GLES20.glVertexAttribPointer(aC, 4, GLES20.GL_UNSIGNED_BYTE, true, VoxelMap.STRIDE, 12);
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, Math.min(per, n - c * per));
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glDisableVertexAttribArray(aC);
        GLES20.glVertexAttrib4f(aC, 0.35f, 0.72f, 1f, 1f);
        GLES20.glLineWidth(4);
        if (drawPath > 1) {
            path.position(0);
            GLES20.glVertexAttribPointer(aP, 3, GLES20.GL_FLOAT, false, 12, path);
            GLES20.glDrawArrays(GLES20.GL_LINE_STRIP, 0, drawPath);
        }
        if (havePose) {
            frustum.position(0);
            GLES20.glVertexAttrib4f(aC, 1f, 0.8f, 0.25f, 1f);
            GLES20.glVertexAttribPointer(aP, 3, GLES20.GL_FLOAT, false, 12, frustum);
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, 16);
        }
        GLES20.glDisableVertexAttribArray(aP);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
    }

    private void fillFrustum() {
        float d = 0.25f, x = 0.16f, y = 0.09f;
        float[][] c = {{-x, -y, -d}, {x, -y, -d}, {x, y, -d}, {-x, y, -d}};
        frustum.position(0);
        for (int i = 0; i < 4; i++) {
            putPoint(0, 0, 0);
            putPoint(c[i][0], c[i][1], c[i][2]);
            putPoint(c[i][0], c[i][1], c[i][2]);
            float[] o = c[(i + 1) % 4];
            putPoint(o[0], o[1], o[2]);
        }
    }

    private void putPoint(float x, float y, float z) {
        for (int r = 0; r < 3; r++) frustum.put(pose[r] * x + pose[4 + r] * y + pose[8 + r] * z + pose[12 + r]);
    }
}
