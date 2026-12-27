package pl.skanmapy;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.google.ar.core.ArCoreApk;
import com.google.ar.core.Config;
import com.google.ar.core.Session;
import com.google.ar.core.TrackingFailureReason;
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final String TAG = "SkanMapy";
    private static final float[] VOXELS = {0.01f, 0.02f, 0.04f};
    private static final float[] RANGES = {2f, 4f, 7f};

    private GLSurfaceView surface;
    private Scanner scanner;
    private Session session;
    private boolean installRequested, torch, saving, autoFocus;
    private int savedPoints;

    private FrameLayout root;
    private TextView stats, hint, warning;
    private GraphView graph;
    private Button startButton, viewButton;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int lastPoints, lastLevel;
    private long lastGraph, recordedMs, recordStart;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        installCrashLog();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        scanner = new Scanner();
        buildUi();
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::confirmExit);
        }
        showLastCrash();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { confirmExit(); }

    // ---------- interfejs ----------

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void buildUi() {
        root = new FrameLayout(this);
        surface = new GLSurfaceView(this);
        surface.setPreserveEGLContextOnPause(true);
        surface.setEGLContextClientVersion(2);
        surface.setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        surface.setRenderer(scanner);
        surface.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        surface.setOnTouchListener(this::onMapTouch);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));

        FrameLayout overlay = new FrameLayout(this);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        overlay.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return in;
        });

        stats = label(15);
        stats.setShadowLayer(4, 0, 0, Color.BLACK);
        overlay.addView(stats, at(-2, -2, Gravity.TOP | Gravity.START, 12, 8));
        graph = new GraphView(this);
        overlay.addView(graph, at(dp(150), dp(64), Gravity.TOP | Gravity.END, 12, 8));

        warning = label(30);
        warning.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        warning.setGravity(Gravity.CENTER);
        warning.setPadding(dp(24), dp(12), dp(24), dp(12));
        warning.setVisibility(View.GONE);
        overlay.addView(warning, at(-2, -2, Gravity.CENTER, 0, 0));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        hint = label(15);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(12), dp(8), dp(12), dp(8));
        hint.setBackground(round(0xB30B0F12, 8));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.bottomMargin = dp(10);
        bottom.addView(hint, hp);
        startButton = button("Start", v -> toggleRecording());
        startButton.setTextSize(18);
        bottom.addView(startButton, new LinearLayout.LayoutParams(-1, dp(56)));
        LinearLayout row = new LinearLayout(this);
        viewButton = button("Widok: za mn\u0105", v -> nextView());
        addToRow(row, viewButton, 1.4f);
        addToRow(row, button("Zapisz", v -> save()), 1f);
        addToRow(row, button("Wi\u0119cej", v -> more()), 1f);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(48));
        rp.topMargin = dp(8);
        bottom.addView(row, rp);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bp.setMargins(dp(12), 0, dp(12), dp(12));
        overlay.addView(bottom, bp);
        setContentView(root);
        styleStart();
    }

    private void addToRow(LinearLayout row, Button b, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, weight);
        p.leftMargin = row.getChildCount() == 0 ? 0 : dp(8);
        row.addView(b, p);
    }

    private FrameLayout.LayoutParams at(int w, int h, int gravity, int mx, int my) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, gravity);
        p.setMargins(dp(mx), dp(my), dp(mx), dp(my));
        return p;
    }

    private TextView label(int sp) {
        TextView t = new TextView(this);
        t.setTextColor(0xFFE8ECEE);
        t.setTextSize(sp);
        return t;
    }

    private GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(0xFFE8ECEE);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setBackground(round(0xE6233038, 8));
        b.setOnClickListener(l);
        return b;
    }

    private void styleStart() {
        boolean r = scanner.recording;
        startButton.setText(r ? "Pauza" : scanner.map.size() > 0 ? "Skanuj dalej" : "Start skanu");
        startButton.setTextColor(r ? 0xFFE8ECEE : 0xFF0B0F12);
        startButton.setBackground(round(r ? 0xE6B23A3A : 0xFF59B7FF, 8));
    }

    private float touchX, touchY, touchD;
    private int touchN;

    private boolean onMapTouch(View v, MotionEvent e) {
        int n = Math.min(2, e.getPointerCount());
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN && e.getY() > v.getHeight() / 2f) return false; // obracamy tylko mape u gory
        float x = e.getX(0), y = e.getY(0), d = 0;
        if (n == 2) {
            d = (float) Math.hypot(e.getX(1) - x, e.getY(1) - y);
            x = (x + e.getX(1)) / 2;
            y = (y + e.getY(1)) / 2;
        }
        if (a == MotionEvent.ACTION_MOVE && n == touchN) {
            float k = 1 / getResources().getDisplayMetrics().density;
            if (n == 1) {
                scanner.view.orbit((x - touchX) * k, (y - touchY) * k);
            } else {
                if (d > 10 && touchD > 10) scanner.view.zoom(touchD / d);
                if (Math.hypot(x - touchX, y - touchY) > 1) {
                    scanner.view.pan(x - touchX, y - touchY, v.getHeight() / 2f);
                    updateViewName();
                }
            }
        }
        touchN = a == MotionEvent.ACTION_POINTER_UP || a == MotionEvent.ACTION_UP ? 0 : n;
        touchX = x;
        touchY = y;
        touchD = d;
        return true;
    }

    private void nextView() {
        scanner.view.setMode(scanner.view.mode() == MapView3D.FOLLOW ? MapView3D.TOP : MapView3D.FOLLOW);
        updateViewName();
    }

    private void updateViewName() {
        int m = scanner.view.mode();
        viewButton.setText(m == MapView3D.FOLLOW ? "Widok: za mn\u0105" : m == MapView3D.TOP ? "Widok: z g\u00F3ry" : "Widok: wolny");
    }

    private void toggleRecording() {
        if (scanner.recording) {
            recordedMs += SystemClock.elapsedRealtime() - recordStart;
            scanner.recording = false;
        } else {
            recordStart = SystemClock.elapsedRealtime();
            lastGraph = 0;
            scanner.recording = true;
        }
        styleStart();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            ui.postDelayed(this, 150);
        }
    };

    private void refresh() {
        int points = scanner.map.confirmed();
        long now = SystemClock.elapsedRealtime();
        long ms = recordedMs + (scanner.recording ? now - recordStart : 0);
        stats.setText(String.format(new Locale("pl"), "%,d punkt\u00F3w\n%d:%02d  \u00B7  %.0f\u00B0/s", points,
                ms / 60000, ms / 1000 % 60, scanner.tracking ? scanner.degPerSec : 0f));
        if (scanner.recording && now - lastGraph >= 500) {
            if (lastGraph > 0) graph.push((int) ((points - lastPoints) * 1000L / (now - lastGraph)));
            lastGraph = now;
            lastPoints = points;
        }
        int level = scanner.speedLevel;
        if (scanner.recording && level != SpeedGuard.OK) {
            boolean fast = level == SpeedGuard.TOO_FAST;
            warning.setText(fast ? "ZA SZYBKO\nnie zapisuj\u0119" : "ZWOLNIJ");
            warning.setTextColor(fast ? Color.WHITE : 0xFF0B0F12);
            warning.setBackground(round(fast ? 0xE6C62828 : 0xE6FFC53D, 12));
            warning.setVisibility(View.VISIBLE);
            if (level > lastLevel) root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            lastLevel = level;
        } else {
            warning.setVisibility(View.GONE);
            lastLevel = SpeedGuard.OK;
        }
        String h = hintText(points, ms);
        hint.setText(h);
        hint.setVisibility(h.isEmpty() ? View.GONE : View.VISIBLE);
        Throwable t = scanner.error;
        if (t != null) {
            scanner.error = null;
            Log.e(TAG, "klatka", t);
            remember(t);
        }
    }

    private String hintText(int points, long ms) {
        if (session == null) return "Uruchamiam aparat\u2026";
        if (!scanner.tracking) {
            TrackingFailureReason f = scanner.failure;
            if (f == TrackingFailureReason.INSUFFICIENT_LIGHT) return "Za ciemno. Zapal \u015Bwiat\u0142o albo lamp\u0119 w menu Wi\u0119cej.";
            if (f == TrackingFailureReason.EXCESSIVE_MOTION) return "Zgubi\u0142em pozycj\u0119. Zwolnij i wr\u00F3\u0107 do zeskanowanego miejsca.";
            if (f == TrackingFailureReason.INSUFFICIENT_FEATURES) return "Za ma\u0142o szczeg\u00F3\u0142\u00F3w. Skieruj telefon na meble, nie na pust\u0105 \u015Bcian\u0119.";
            if (f == TrackingFailureReason.CAMERA_UNAVAILABLE) return "Aparat zaj\u0119ty przez inn\u0105 aplikacj\u0119.";
            return "Poruszaj powoli telefonem na boki, szukam pozycji.";
        }
        if (scanner.map.full()) return "Mapa jest pe\u0142na. Zapisz j\u0105 i zacznij now\u0105.";
        if (scanner.recording && scanner.lost) return "Zgubi\u0142em miejsce. Wr\u00F3\u0107 powoli do zeskanowanych mebli, dopasuj\u0119 si\u0119 sam.";
        if (!scanner.recording) return points == 0 ? "Gotowe. Naci\u015Bnij Start i id\u017A powoli bokiem." : "Pauza. Zapisz skan albo skanuj dalej.";
        if (points < 500 && ms > 2500) return "Przesuwaj telefon w bok, nie obracaj si\u0119 w miejscu.";
        return "";
    }

    private void more() {
        String[] items = {
            "Dok\u0142adno\u015B\u0107: " + Math.round(scanner.voxel * 100) + " cm",
            "Zasi\u0119g: " + Math.round(scanner.range) + " m",
            torch ? "Wy\u0142\u0105cz lamp\u0119" : "W\u0142\u0105cz lamp\u0119",
            autoFocus ? "Ostro\u015B\u0107: automatyczna" : "Ostro\u015B\u0107: sta\u0142a (stabilniej)",
            "Nowy skan (usu\u0144 obecny)",
            "Test aparat\u00F3w",
            "Raport do wys\u0142ania"};
        new AlertDialog.Builder(this).setItems(items, (d, i) -> {
            if (i == 0) chooseVoxel();
            else if (i == 1) chooseRange();
            else if (i == 2) toggleTorch();
            else if (i == 3) toggleFocus();
            else if (i == 4) confirmClear(scanner.voxel);
            else if (i == 5) textDialog("Test aparat\u00F3w", CameraReport.build(this));
            else textDialog("Raport", report());
        }).show();
    }

    private void chooseVoxel() {
        new AlertDialog.Builder(this).setTitle("Odst\u0119p mi\u0119dzy punktami")
                .setItems(new String[] {"1 cm: ma\u0142y fragment, dok\u0142adnie", "2 cm: pok\u00F3j", "4 cm: mieszkanie, du\u017Cy teren"}, (d, i) -> {
                    if (scanner.map.size() == 0) scanner.clear(VOXELS[i]);
                    else confirmClear(VOXELS[i]);
                }).show();
    }

    private void chooseRange() {
        new AlertDialog.Builder(this).setTitle("Zasi\u0119g skanu")
                .setItems(new String[] {"2 m: najmniej szumu", "4 m: pok\u00F3j", "7 m: du\u017Ce wn\u0119trze, wi\u0119cej szumu"},
                        (d, i) -> scanner.range = RANGES[i]).show();
    }

    private void confirmClear(float voxel) {
        new AlertDialog.Builder(this).setMessage("Usun\u0105\u0107 obecny skan i zacz\u0105\u0107 od nowa?")
                .setPositiveButton("Usu\u0144", (d, w) -> {
                    if (scanner.recording) toggleRecording();
                    scanner.clear(voxel);
                    recordedMs = 0;
                    lastPoints = savedPoints = 0;
                    graph.reset();
                    styleStart();
                }).setNegativeButton("Anuluj", null).show();
    }

    private void confirmExit() {
        if (scanner.map.confirmed() <= savedPoints) {
            finish();
            return;
        }
        new AlertDialog.Builder(this).setMessage("Skan nie jest zapisany. Zamkn\u0105\u0107 aplikacj\u0119?")
                .setPositiveButton("Zamknij", (d, w) -> finish()).setNegativeButton("Wr\u00F3\u0107", null).show();
    }

    private void textDialog(String title, String text) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null)
                .setNeutralButton("Kopiuj", (d, w) ->
                        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(title, text))).show();
    }

    // ---------- zapis ----------

    private void save() {
        if (saving) return;
        if (scanner.map.confirmed() == 0) {
            Toast.makeText(this, "Nie ma jeszcze czego zapisa\u0107", Toast.LENGTH_SHORT).show();
            return;
        }
        saving = true;
        if (scanner.recording) toggleRecording();
        Toast.makeText(this, "Zapisuj\u0119\u2026", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String name = "skan_" + new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(new Date()) + ".ply";
            Uri uri = null;
            try {
                VoxelMap.Snapshot s = scanner.map.snapshot();
                uri = writePly(name, s);
                final Uri saved = uri;
                ui.post(() -> {
                    saving = false;
                    savedPoints = s.n;
                    showSaved(name, s.n, saved);
                });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                remember(e);
                ui.post(() -> {
                    saving = false;
                    if (!isFinishing()) textDialog("Nie uda\u0142o si\u0119 zapisa\u0107", String.valueOf(e));
                });
            }
        }, "zapis").start();
    }

    private Uri writePly(String name, VoxelMap.Snapshot s) throws IOException {
        ContentResolver cr = getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SkanMapy");
        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new IOException("Brak dost\u0119pu do folderu Pobrane");
        try (OutputStream raw = cr.openOutputStream(uri)) {
            if (raw == null) throw new IOException("Nie mo\u017Cna otworzy\u0107 pliku");
            BufferedOutputStream out = new BufferedOutputStream(raw, 1 << 16);
            Ply.write(out, s);
            out.flush();
        } catch (IOException | RuntimeException e) {
            cr.delete(uri, null, null);
            throw e;
        }
        cv.clear();
        cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, cv, null, null);
        return uri;
    }

    private void showSaved(String name, int n, Uri uri) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this).setTitle("Zapisano")
                .setMessage(String.format(new Locale("pl"), "Pobrane/SkanMapy/%s\n%,d punkt\u00F3w", name, n))
                .setPositiveButton("OK", null)
                .setNeutralButton("Udost\u0119pnij", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_SEND).setType("application/octet-stream")
                            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Udost\u0119pnij skan"));
                }).show();
    }

    // ---------- ARCore ----------

    @Override protected void onResume() {
        super.onResume();
        if (session == null && !openSession()) {
            ui.removeCallbacks(tick);
            ui.post(tick);
            return;
        }
        try {
            session.resume();
        } catch (Exception e) {
            closeSession();
            remember(e);
            textDialog("Aparat niedost\u0119pny", "Zamknij inne aplikacje u\u017Cywaj\u0105ce aparatu i spr\u00F3buj ponownie.\n\n" + e);
            return;
        }
        scanner.setRotation(getDisplay().getRotation());
        scanner.setSession(session);
        surface.onResume();
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    private boolean openSession() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!askedForCamera) {
                askedForCamera = true;
                requestPermissions(new String[] {Manifest.permission.CAMERA}, 1);
            }
            return false;
        }
        String message;
        try {
            if (ArCoreApk.getInstance().requestInstall(this, !installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                installRequested = true; // wrocimy przez onResume po instalacji
                return false;
            }
            Session s = new Session(this);
            if (!s.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY)) {
                s.close();
                message = "Ten telefon nie udost\u0119pnia mapy g\u0142\u0119bi.";
            } else {
                Config c = s.getConfig();
                c.setDepthMode(Config.DepthMode.RAW_DEPTH_ONLY);
                c.setFocusMode(autoFocus ? Config.FocusMode.AUTO : Config.FocusMode.FIXED);
                c.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE);
                c.setPlaneFindingMode(Config.PlaneFindingMode.DISABLED);
                c.setLightEstimationMode(Config.LightEstimationMode.DISABLED);
                s.configure(c);
                session = s;
                return true;
            }
        } catch (UnavailableUserDeclinedInstallationException e) {
            message = "Bez \u201EUs\u0142ug Google Play dla AR\u201D skaner nie zadzia\u0142a. Zainstaluj je i otw\u00F3rz aplikacj\u0119 ponownie.";
        } catch (Exception e) {
            remember(e);
            message = "ARCore nie wystartowa\u0142: " + e;
        }
        textDialog("Nie mo\u017Cna skanowa\u0107", message);
        return false;
    }

    private boolean askedForCamera;

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        super.onRequestPermissionsResult(code, p, r);
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return; // onResume ruszy dalej
        new AlertDialog.Builder(this).setMessage("Skaner potrzebuje dost\u0119pu do aparatu.").setCancelable(false)
                .setPositiveButton("Ustawienia", (d, w) -> {
                    askedForCamera = false;
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
                }).setNegativeButton("Zamknij", (d, w) -> finish()).show();
    }

    private void toggleTorch() {
        if (session == null) return;
        try {
            Config c = session.getConfig();
            c.setFlashMode(torch ? Config.FlashMode.OFF : Config.FlashMode.TORCH);
            session.configure(c);
            torch = !torch;
        } catch (RuntimeException e) {
            remember(e);
            Toast.makeText(this, "Telefon nie pozwala w\u0142\u0105czy\u0107 lampy podczas skanu", Toast.LENGTH_LONG).show();
        }
    }

    private void toggleFocus() {
        if (session == null) return;
        try {
            Config c = session.getConfig();
            c.setFocusMode(autoFocus ? Config.FocusMode.FIXED : Config.FocusMode.AUTO);
            session.configure(c);
            autoFocus = !autoFocus;
        } catch (RuntimeException e) {
            remember(e);
        }
    }

    private void closeSession() {
        scanner.setSession(null);
        if (session != null) session.close();
        session = null;
    }

    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(tick);
        if (scanner.recording) toggleRecording();
        if (session != null) {
            surface.onPause(); // najpierw rysowanie, potem sesja
            scanner.setSession(null);
            session.pause();
        }
    }

    @Override protected void onDestroy() {
        closeSession();
        scanner.shutdown();
        super.onDestroy();
    }

    // ---------- raport bledow (pomaga poprawiac aplikacje na odleglosc) ----------

    private SharedPreferences prefs() { return getSharedPreferences("raport", MODE_PRIVATE); }

    private void installCrashLog() {
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        SharedPreferences p = prefs();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            p.edit().putString("crash", Log.getStackTraceString(e)).commit();
            if (old != null) old.uncaughtException(t, e);
        });
    }

    private void showLastCrash() {
        String c = prefs().getString("crash", null);
        if (c == null) return;
        prefs().edit().remove("crash").putString("last", c).apply();
        textDialog("Ostatnio aplikacja si\u0119 wy\u0142\u0105czy\u0142a", c.substring(0, Math.min(1500, c.length())));
    }

    private void remember(Throwable t) { prefs().edit().putString("last", Log.getStackTraceString(t)).apply(); }

    private String report() {
        String last = prefs().getString("last", "brak");
        return "Telefon: " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE
                + "\nWersja 1.1\nPunkty: " + scanner.map.confirmed() + " / " + scanner.map.size()
                + "\nKlatki dodane: " + scanner.fused + ", pomini\u0119te (za szybko): " + scanner.skippedFast
                + "\nSkoki pozycji: " + scanner.keeper.jumps + ", najwi\u0119kszy " + Math.round(scanner.keeper.maxJump * 100) + " cm"
                + "\nUtraty \u015Bledzenia: " + scanner.keeper.losses + ", klatki dopasowane: " + scanner.keeper.corrected
                + ", odrzucone: " + scanner.keeper.rejected
                + "\nDok\u0142adno\u015B\u0107 " + scanner.voxel + " m, zasi\u0119g " + scanner.range + " m"
                + "\n\n" + CameraReport.build(this)
                + "\n\nOstatni b\u0142\u0105d: " + last.substring(0, Math.min(1500, last.length()));
    }
}
