package io.opennoodoe.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * iBDoe Pruebas (5-dic): display tests with the bike stopped, recorded with the camera. Separate from iBDoe (another
 * package), so the real app is not touched. Only one of the two may be connected to the display: this one never
 * connects by itself, and it asks to stop iBDoe first.
 * Rehearsal by adb (nothing goes to Bluetooth): --ez dryrun true [--ei parts 7] (1 strips, 2 city, 4 fast); --ez selfcheck true builds the pictures.
 */
public final class PruebasActivity extends Activity implements NoodoeService.Listener {
    private static final String IBDOE_PACKAGE = "io.opennoodoe.app.dev";
    private static final int REQUEST_PERMISSIONS = 7;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private NoodoeService service;
    private boolean bound, started;
    private TextView linkText, statusText, deviceText;
    private CheckBox videoCheck;
    private SurfaceView preview;
    private VideoRecorder recorder;
    private Intent pendingRehearsal;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((NoodoeService.LocalBinder) binder).getService();
            service.addListener(PruebasActivity.this);
            service.setTestFinishedHook(() -> ui.postDelayed(PruebasActivity.this::stopVideo, 3000));
            refresh(service.snapshot());
            if (pendingRehearsal != null) {
                handleRehearsal(pendingRehearsal);
                pendingRehearsal = null;
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) { service = null; }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.NIGHT);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(16), dp(16), dp(32));
        scroll.addView(page);

        page.addView(Ui.big(this, "iBDoe Pruebas", 28, Ui.TEXT));
        page.addView(Ui.text(this, "Pruebas de la pantalla con la moto parada · " + BuildConfig.VERSION_NAME, 13, Ui.MUTED, false));

        page.addView(Ui.section(this, "Antes de empezar"));
        LinearLayout before = Ui.card(this);
        before.setPadding(dp(14), dp(12), dp(14), dp(14));
        before.addView(Ui.text(this, "Solo una app puede estar conectada a la pantalla. Para iBDoe antes: en su ficha de Android, «Forzar detención». "
                + "Esta app no se conecta sola: pulsa Conectar.", 14, Ui.TEXT, false));
        before.addView(spaced(Ui.button(this, "Abrir la ficha de iBDoe (Forzar detención)", null, Ui.SECONDARY, v -> openIbdoeSettings())));
        page.addView(before);

        page.addView(Ui.section(this, "Moto"));
        LinearLayout moto = Ui.card(this);
        moto.setPadding(dp(14), dp(12), dp(14), dp(14));
        linkText = Ui.text(this, "Sin conectar", 16, Ui.TEXT, true);
        deviceText = Ui.text(this, "", 13, Ui.MUTED, false);
        moto.addView(linkText);
        moto.addView(deviceText);
        LinearLayout r1 = Ui.row(this);
        r1.addView(Ui.button(this, "Elegir", null, Ui.SECONDARY, v -> chooseDevice()), Ui.margins(Ui.weight(1), 0, dp(8), dp(6), 0));
        r1.addView(Ui.button(this, "Conectar", null, Ui.PRIMARY, v -> run(NoodoeService::connectSaved)), Ui.margins(Ui.weight(1), dp(6), dp(8), dp(6), 0));
        r1.addView(Ui.button(this, "Soltar", null, Ui.SECONDARY, v -> run(NoodoeService::disconnect)), Ui.margins(Ui.weight(1), dp(6), dp(8), 0, 0));
        moto.addView(r1);
        page.addView(moto);

        page.addView(Ui.section(this, "Cámara"));
        preview = new SurfaceView(this);
        preview.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) { }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }
            @Override public void surfaceDestroyed(SurfaceHolder holder) { }
        });
        // the camera draws 1280 x 720 (as the video), upright in a portrait screen: a box of 9:16 so the round display stays round
        // (8-dic: at full width and 220 dp high it was stretched into an oval)
        preview.getHolder().setFixedSize(1280, 720);
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(dp(180), dp(320));
        box.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        page.addView(preview, box);
        videoCheck = new CheckBox(this);
        videoCheck.setText("Grabar vídeo durante la prueba (apunta el móvil a la pantalla)");
        videoCheck.setTextColor(Ui.TEXT);
        videoCheck.setChecked(true);
        page.addView(videoCheck);

        page.addView(Ui.section(this, "Página 1 nueva"));
        LinearLayout tests = Ui.card(this);
        tests.setPadding(dp(14), dp(12), dp(14), dp(14));
        tests.addView(Ui.text(this, "Con la moto parada, contacto puesto y conectada. La voz guía cada paso; elige «Sí» cuando la pantalla pregunte "
                + "si quieres iniciar la navegación.", 14, Ui.TEXT, false));
        tests.addView(spaced(Ui.button(this, "▶ PRUEBA COMPLETA (unos 12 min)", null, Ui.PRIMARY, v -> startTest(Page1Lab.ALL))));
        tests.addView(Ui.text(this, "Por partes:", 13, Ui.MUTED, false));
        tests.addView(spaced(Ui.button(this, "1 · Tiras con regla, número de la izquierda y páginas 3 y 4 (4 min)", null, Ui.SECONDARY, v -> startTest(Page1Lab.STRIPS))));
        tests.addView(spaced(Ui.button(this, "2 · Ciudad, 43 km/h (5 min)", null, Ui.SECONDARY, v -> startTest(Page1Lab.CITY))));
        tests.addView(spaced(Ui.button(this, "3 · Rápido, 90 km/h (2,5 min)", null, Ui.SECONDARY, v -> startTest(Page1Lab.FAST))));
        tests.addView(spaced(Ui.button(this, "■ Parar la prueba", null, Ui.DANGER, v -> { run(NoodoeService::closeNavTest); ui.postDelayed(this::stopVideo, 3000); })));
        page.addView(tests);

        page.addView(Ui.section(this, "Al terminar"));
        LinearLayout end = Ui.card(this);
        end.setPadding(dp(14), dp(12), dp(14), dp(14));
        end.addView(spaced(Ui.button(this, "Compartir sesión (registros y vídeo)", null, Ui.PRIMARY, v -> shareSession())));
        end.addView(spaced(Ui.button(this, "Soltar la moto y cerrar esta app", null, Ui.SECONDARY, v -> quit())));
        end.addView(Ui.text(this, "Después abre iBDoe y conéctala como siempre.", 13, Ui.MUTED, false));
        page.addView(end);

        statusText = Ui.text(this, "", 13, Ui.MUTED, false);
        statusText.setPadding(0, dp(16), 0, 0);
        page.addView(statusText);

        setContentView(scroll);
        requestPermissionsIfNeeded();
        pendingRehearsal = getIntent();
        startServiceIfAllowed();
    }

    /** Bound at once (rehearsals work without permissions); started in the foreground only with the Bluetooth permission. */
    private void startServiceIfAllowed() {
        Intent intent = new Intent(this, NoodoeService.class);
        if (hasConnectPermission() && !started) {
            started = true;
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent); else startService(intent);
        }
        if (!bound) bound = bindService(intent, connection, BIND_AUTO_CREATE);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        startServiceIfAllowed();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (service != null) handleRehearsal(intent); else pendingRehearsal = intent;
    }

    @Override protected void onDestroy() {
        if (service != null) service.removeListener(this);
        if (bound) unbindService(connection);
        stopVideo();
        super.onDestroy();
    }

    private View spaced(View v) {
        v.setLayoutParams(Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        return v;
    }

    /**
     * adb rehearsals: --ez dryrun true [--ei parts N] (nothing to Bluetooth) or --ez selfcheck true (pictures only); --ez connect true
     * is the button Conectar (before a delivery, at home: it must reach "SPP connecting" and fail with no bike there).
     */
    private void handleRehearsal(Intent intent) {
        if (intent == null || service == null) return;
        if (intent.getBooleanExtra("connect", false)) {
            intent.removeExtra("connect");
            run(NoodoeService::connectSaved);
            return;
        }
        if (intent.getBooleanExtra("dryrun", false)) {
            intent.removeExtra("dryrun");
            int parts = intent.getIntExtra("parts", Page1Lab.ALL);
            NoodoeService s = service;
            s.dryRun(() -> new Page1Lab(s).start(parts));
        } else if (intent.getBooleanExtra("selfcheck", false)) {
            intent.removeExtra("selfcheck");
            NoodoeService s = service;
            new Thread(() -> {
                boolean ok = new Page1Lab(s).selfCheck();
                s.setTransferStatus(ok ? "Comprobación correcta: todas las imágenes caben" : "Comprobación FALLIDA: mira el registro");
            }, "p1lab-selfcheck").start();
        }
    }

    private void startTest(int parts) {
        if (service == null) return;
        NoodoeService.Snapshot snap = service.snapshot();
        if (!snap.connected) {
            Toast.makeText(this, "Conecta primero con la moto", Toast.LENGTH_LONG).show();
            return;
        }
        if (videoCheck.isChecked()) {
            if (!startVideo()) return;
            ui.postDelayed(() -> run(s -> new Page1Lab(s).start(parts)), 2500);
        } else {
            run(s -> new Page1Lab(s).start(parts));
        }
    }

    private boolean startVideo() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_PERMISSIONS);
            Toast.makeText(this, "Da permiso de cámara y vuelve a pulsar", Toast.LENGTH_LONG).show();
            return false;
        }
        if (recorder == null) recorder = new VideoRecorder(this, message -> ui.post(() -> run(s -> s.markEvent(message))));
        if (recorder.isActive()) return true;
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(new java.util.Date());
        java.io.File root = getExternalFilesDir(null);
        if (root == null) root = getFilesDir();
        recorder.start(new java.io.File(new java.io.File(root, "videos"), "video-" + stamp + ".mp4"), preview.getHolder().getSurface());
        return true;
    }

    private void stopVideo() {
        if (recorder != null) recorder.stop();
    }

    private void shareSession() {
        Toast.makeText(this, "Preparando la sesión…", Toast.LENGTH_SHORT).show();
        stopVideo();
        new Thread(() -> {
            try {
                java.io.File zip = LogShareProvider.createExport(getApplicationContext());
                java.io.File video = LogShareProvider.exportLatestVideo(getApplicationContext());
                runOnUiThread(() -> {
                    ArrayList<Uri> uris = new ArrayList<>();
                    if (zip != null) uris.add(LogShareProvider.uriFor(this, zip));
                    if (video != null) uris.add(LogShareProvider.uriFor(this, video));
                    if (uris.isEmpty()) {
                        Toast.makeText(this, "Aún no hay registros ni vídeo", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE);
                    send.setType("*/*");
                    send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Compartir sesión"));
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this, "No se pudo preparar la sesión: " + error.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "session-export").start();
    }

    private void openIbdoeSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + IBDOE_PACKAGE)));
        } catch (RuntimeException error) {
            Toast.makeText(this, "No encuentro iBDoe en este móvil", Toast.LENGTH_LONG).show();
        }
    }

    /** Lets the link go, stops the service and closes, so iBDoe can connect again. */
    private void quit() {
        stopVideo();
        run(s -> { s.closeNavTest(); s.disconnect(); });
        ui.postDelayed(() -> {
            if (service != null) service.removeListener(this);
            if (bound) { unbindService(connection); bound = false; }
            stopService(new Intent(this, NoodoeService.class));
            finishAndRemoveTask();
        }, 800);
    }

    @android.annotation.SuppressLint("MissingPermission")
    private void chooseDevice() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !hasConnectPermission()) {
            requestPermissionsIfNeeded();
            return;
        }
        List<String> names = new ArrayList<>();
        List<String> addresses = new ArrayList<>();
        for (BluetoothDevice d : adapter.getBondedDevices()) {
            String n = d.getName();
            names.add(n == null || n.isEmpty() ? "(sin nombre)" : n);
            addresses.add(d.getAddress());
        }
        if (names.isEmpty()) {
            Toast.makeText(this, "No hay nada emparejado: empareja la moto en los ajustes de Bluetooth", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("¿Cuál es la moto?")
                .setItems(names.toArray(new String[0]), (d, which) -> run(s -> s.selectDevice(addresses.get(which))))
                .show();
    }

    private boolean hasConnectPermission() {
        return Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestPermissionsIfNeeded() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        // the connection cancels any Bluetooth discovery first, and Android 12+ asks for this one for that (8-dic: without it
        // the test app never connected)
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.BLUETOOTH_SCAN);
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.CAMERA);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS);
    }

    // ---------------------------------------------------------------- service events

    @Override public void onSnapshot(NoodoeService.Snapshot snapshot) {
        ui.post(() -> refresh(snapshot));
    }

    @Override public void onLogLine(String line) { }

    private void refresh(NoodoeService.Snapshot snap) {
        if (service == null || snap == null) return;
        linkText.setText(snap.connected ? "Moto conectada" : "Sin conectar · " + snap.state);
        linkText.setTextColor(snap.connected ? Ui.GREEN : Ui.AMBER);
        String name = service.selectedDeviceName();
        deviceText.setText(snap.address == null || snap.address.isEmpty() ? "Ninguna moto elegida: pulsa Elegir"
                : (name.isEmpty() ? "Moto elegida" : name));
        statusText.setText(snap.transferStatus == null ? "" : snap.transferStatus);
    }

    private interface ServiceAction { void run(NoodoeService service); }

    private void run(ServiceAction action) {
        if (service != null) action.run(service);
    }

    private int dp(int v) { return Ui.dp(this, v); }
}
