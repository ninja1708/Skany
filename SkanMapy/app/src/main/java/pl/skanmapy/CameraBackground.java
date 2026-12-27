package pl.skanmapy;

import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import com.google.ar.core.Coordinates2d;
import com.google.ar.core.Frame;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Obraz z aparatu w dolnej polowie ekranu. */
final class CameraBackground {
    private static final String VS = "attribute vec2 p; attribute vec2 t; varying vec2 v; void main(){ gl_Position=vec4(p,0.0,1.0); v=t; }";
    private static final String FS = "#extension GL_OES_EGL_image_external : require\nprecision mediump float;\n"
            + "varying vec2 v; uniform samplerExternalOES s; void main(){ gl_FragColor=texture2D(s,v); }";
    private final FloatBuffer quad = floats(new float[] {-1, -1, 1, -1, -1, 1, 1, 1});
    private final FloatBuffer tex = floats(new float[8]);
    private boolean ready;
    private int prog, aP, aT, uS;
    int texture;

    private static FloatBuffer floats(float[] f) {
        FloatBuffer b = ByteBuffer.allocateDirect(f.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(f).position(0);
        return b;
    }

    void glCreate() {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        texture = id[0];
        int t = GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
        GLES20.glBindTexture(t, texture);
        GLES20.glTexParameteri(t, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(t, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(t, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(t, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        prog = GlUtil.program(VS, FS);
        aP = GLES20.glGetAttribLocation(prog, "p");
        aT = GLES20.glGetAttribLocation(prog, "t");
        uS = GLES20.glGetUniformLocation(prog, "s");
    }

    void glDraw(Frame frame) {
        if (frame.getTimestamp() == 0) return;
        if (!ready || frame.hasDisplayGeometryChanged()) {
            quad.position(0);
            tex.position(0);
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, tex);
            ready = true;
        }
        quad.position(0);
        tex.position(0);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glUseProgram(prog);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture);
        GLES20.glUniform1i(uS, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glVertexAttribPointer(aP, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glVertexAttribPointer(aT, 2, GLES20.GL_FLOAT, false, 0, tex);
        GLES20.glEnableVertexAttribArray(aP);
        GLES20.glEnableVertexAttribArray(aT);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aP);
        GLES20.glDisableVertexAttribArray(aT);
    }
}
