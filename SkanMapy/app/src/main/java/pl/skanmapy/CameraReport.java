package pl.skanmapy;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import java.util.Locale;
import java.util.Set;

/** Sprawdza, ktore aparaty telefon udostepnia aplikacjom i czy deklaruje ich prace naraz. */
final class CameraReport {
    static String build(Context c) {
        CameraManager cm = c.getSystemService(CameraManager.class);
        StringBuilder s = new StringBuilder();
        try {
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics ch = cm.getCameraCharacteristics(id);
                Integer face = ch.get(CameraCharacteristics.LENS_FACING);
                boolean front = face != null && face == CameraCharacteristics.LENS_FACING_FRONT;
                s.append("Aparat ").append(id).append(front ? " (prz\u00F3d)" : " (ty\u0142)").append(focal(ch)).append('\n');
                Set<String> parts = ch.getPhysicalCameraIds();
                for (String p : parts) {
                    s.append("   obiektyw ").append(p).append(focal(cm.getCameraCharacteristics(p))).append('\n');
                }
            }
            s.append("\nRazem mog\u0105 dzia\u0142a\u0107: ");
            Set<Set<String>> sets = cm.getConcurrentCameraIds();
            s.append(sets.isEmpty() ? "telefon nie deklaruje \u017Cadnych par" : sets.toString());
        } catch (CameraAccessException | RuntimeException e) {
            s.append("B\u0142\u0105d: ").append(e);
        }
        return s.toString();
    }

    private static String focal(CameraCharacteristics ch) {
        float[] f = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        return f == null || f.length == 0 ? "" : String.format(Locale.ROOT, ", %.1f mm", f[0]);
    }
}
