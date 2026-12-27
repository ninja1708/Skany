package pl.skanmapy;

import android.media.Image;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import com.google.ar.core.Camera;
import com.google.ar.core.CameraIntrinsics;
import com.google.ar.core.Frame;
import com.google.ar.core.ImageMetadata;
import com.google.ar.core.Pose;
import com.google.ar.core.Session;
import com.google.ar.core.TrackingFailureReason;
import com.google.ar.core.TrackingState;
import com.google.ar.core.exceptions.CameraNotAvailableException;
import com.google.ar.core.exceptions.NotYetAvailableException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Petla skanowania: klatka ARCore -> tempo -> glebia -> mapa -> ekran. */
final class Scanner implements GLSurfaceView.Renderer {
    final VoxelMap map = new VoxelMap(1_500_000);
    final MapView3D view = new MapView3D(map);
    private final CameraBackground background = new CameraBackground();
    final PoseKeeper keeper = new PoseKeeper();
    private final SpeedGuard guard = new SpeedGuard();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final DepthFrame df = new DepthFrame();

    private Session session; // pod blokada sessionLock
    private final Object sessionLock = new Object();
    private int width = 1, height = 1;
    private volatile int rotation;
    private boolean geometryDirty = true;

    volatile boolean recording;
    volatile float voxel = 0.02f, range = 4f;
    private volatile int generation;

    // Odczytywane przez interfejs
    volatile int speedLevel;
    volatile float degPerSec;
    volatile boolean tracking, lost;
    volatile TrackingFailureReason failure = TrackingFailureReason.NONE;
    volatile int fused, skippedFast;
    volatile Throwable error;

    private final float[] m = new float[16], fusedAt = new float[16], mapPose = new float[16], t = new float[3], q = new float[4];
    private long lastDepthNs;
    private int frameId;
    private float sceneDepth;
    private boolean haveFused;

    void setSession(Session s) {
        synchronized (sessionLock) {
            session = s;
            geometryDirty = true;
        }
    }

    void setRotation(int r) {
        synchronized (sessionLock) {
            rotation = r;
            geometryDirty = true;
        }
    }

    void clear(float newVoxel) {
        generation++;
        voxel = newVoxel;
        worker.execute(() -> {
            map.clear(newVoxel);
            keeper.clear();
        });
        view.clearPath();
        fused = skippedFast = 0;
        haveFused = false;
    }

    void shutdown() { worker.shutdown(); }

    @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0.043f, 0.059f, 0.071f, 1);
        background.glCreate();
        view.glCreate();
    }

    @Override public void onSurfaceChanged(GL10 gl, int w, int h) {
        synchronized (sessionLock) {
            width = w;
            height = h;
            geometryDirty = true;
        }
    }

    @Override public void onDrawFrame(GL10 gl) {
        GLES20.glViewport(0, 0, width, height);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        int half = height / 2;
        synchronized (sessionLock) {
            if (session != null) {
                try {
                    if (geometryDirty) {
                        session.setDisplayGeometry(rotation, width, half);
                        geometryDirty = false;
                    }
                    session.setCameraTextureName(background.texture);
                    Frame frame = session.update();
                    GLES20.glViewport(0, 0, width, half);
                    background.glDraw(frame);
                    process(frame);
                } catch (CameraNotAvailableException e) {
                    error = e;
                } catch (RuntimeException e) {
                    // Pojedyncza nieudana klatka nie moze zamknac aplikacji.
                    error = e;
                }
            }
        }
        GLES20.glViewport(0, half, width, height - half);
        view.glDraw(width, height - half, voxel);
    }

    private void process(Frame frame) {
        Camera cam = frame.getCamera();
        tracking = cam.getTrackingState() == TrackingState.TRACKING;
        failure = cam.getTrackingFailureReason();
        if (!tracking) {
            keeper.trackingLost();
            guard.reset();
            speedLevel = failure == TrackingFailureReason.EXCESSIVE_MOTION ? SpeedGuard.TOO_FAST : SpeedGuard.OK;
            return;
        }
        Pose pose = cam.getPose();
        pose.toMatrix(m, 0);
        pose.getTranslation(t, 0);
        pose.getRotationQuaternion(q, 0);
        // Skok pozycji to blad ARCore, a nie ruch reki, wiec nie ma ostrzegac o tempie.
        if (keeper.track(frame.getTimestamp(), m)) guard.reset();
        CameraIntrinsics ci = cam.getImageIntrinsics();
        float f640 = ci.getFocalLength()[0] * 640f / ci.getImageDimensions()[0];
        speedLevel = guard.update(frame.getTimestamp(), t, q, f640, exposure(frame), sceneDepth);
        degPerSec = guard.degPerSec;
        keeper.toMap(m, mapPose);
        lost = keeper.lost();
        view.setPose(mapPose, recording && !lost);
        if (!recording || map.full()) return;
        if (speedLevel == SpeedGuard.TOO_FAST) {
            skippedFast++;
            return;
        }
        if (haveFused && !lost && !movedEnough()) return;
        if (!busy.compareAndSet(false, true)) return;
        boolean started = false;
        try {
            if (copy(frame, cam, ci)) {
                System.arraycopy(m, 0, fusedAt, 0, 16);
                haveFused = true;
                final int gen = generation;
                worker.execute(() -> fuse(gen));
                started = true;
            }
        } finally {
            if (!started) busy.set(false);
        }
    }

    private void fuse(int gen) {
        try {
            sceneDepth = df.medianDepth();
            int n = df.unproject(0.2f, range, 100);
            int s = df.sample(0.2f, range, 100);
            Aligner.Fix fix = keeper.check(df.sampleXyz, df.sampleN, s, sceneDepth);
            if (fix != null && gen == generation) {
                fix.apply(df.outXyz, df.outXyz, n);
                keeper.added(df.outXyz, n);
                map.add(n, df.outXyz, df.outRgb, df.id);
                fused++;
            }
        } catch (RuntimeException e) {
            error = e;
        } finally {
            busy.set(false);
        }
    }

    /** Ten sam widok liczony wiele razy utrwalalby bledy, wiec czekamy na ruch 1,5 cm lub 1,5 stopnia. */
    private boolean movedEnough() {
        float dx = m[12] - fusedAt[12], dy = m[13] - fusedAt[13], dz = m[14] - fusedAt[14];
        float dot = m[8] * fusedAt[8] + m[9] * fusedAt[9] + m[10] * fusedAt[10];
        return dx * dx + dy * dy + dz * dz > 0.015f * 0.015f || dot < 0.99966f;
    }

    private static float exposure(Frame frame) {
        try {
            return frame.getImageMetadata().getLong(ImageMetadata.SENSOR_EXPOSURE_TIME) * 1e-9f;
        } catch (Exception e) {
            return 0;
        }
    }

    private boolean copy(Frame frame, Camera cam, CameraIntrinsics ci) {
        try (Image depth = frame.acquireRawDepthImage16Bits()) {
            // Ten sam znacznik czasu = ta sama glebia, nic nowego do dodania.
            if (depth.getTimestamp() == lastDepthNs) return false;
            try (Image conf = frame.acquireRawDepthConfidenceImage(); Image color = frame.acquireCameraImage()) {
                lastDepthNs = depth.getTimestamp();
                int w = depth.getWidth(), h = depth.getHeight();
                df.sizeDepth(w, h);
                Image.Plane dp = depth.getPlanes()[0], cp = conf.getPlanes()[0];
                ByteBuffer db = dp.getBuffer().order(ByteOrder.nativeOrder()), cb = cp.getBuffer();
                for (int j = 0; j < h; j++) {
                    int dr = j * dp.getRowStride(), cr = j * cp.getRowStride();
                    for (int i = 0; i < w; i++) {
                        df.depth[j * w + i] = db.getShort(dr + i * dp.getPixelStride());
                        df.conf[j * w + i] = cb.get(cr + i * cp.getPixelStride());
                    }
                }
                CameraIntrinsics ti = cam.getTextureIntrinsics();
                float sx = (float) w / ti.getImageDimensions()[0], sy = (float) h / ti.getImageDimensions()[1];
                df.dfx = ti.getFocalLength()[0] * sx;
                df.dfy = ti.getFocalLength()[1] * sy;
                df.dcx = ti.getPrincipalPoint()[0] * sx;
                df.dcy = ti.getPrincipalPoint()[1] * sy;

                Image.Plane[] p = color.getPlanes();
                df.cw = color.getWidth();
                df.ch = color.getHeight();
                df.y = bytes(p[0].getBuffer(), df.y);
                df.u = bytes(p[1].getBuffer(), df.u);
                df.v = bytes(p[2].getBuffer(), df.v);
                df.yRow = p[0].getRowStride();
                df.uvRow = p[1].getRowStride();
                df.uvPix = p[1].getPixelStride();
                df.cfx = ci.getFocalLength()[0];
                df.cfy = ci.getFocalLength()[1];
                df.ccx = ci.getPrincipalPoint()[0];
                df.ccy = ci.getPrincipalPoint()[1];
                System.arraycopy(m, 0, df.pose, 0, 16);
                df.id = ++frameId;
                return true;
            }
        } catch (NotYetAvailableException e) {
            return false; // normalne przez pierwsze sekundy
        }
    }

    private static byte[] bytes(ByteBuffer b, byte[] old) {
        int n = b.remaining();
        byte[] a = old.length == n ? old : new byte[n];
        b.get(a);
        return a;
    }
}
