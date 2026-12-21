package io.opennoodoe.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.BatteryManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

import io.opennoodoe.app.protocol.ByteCodec;
import io.opennoodoe.app.protocol.CandidatePayloads;
import io.opennoodoe.app.protocol.CommandFrame;
import io.opennoodoe.app.protocol.DeviceInfo;
import io.opennoodoe.app.protocol.FileTransferPayloads;
import io.opennoodoe.app.protocol.ReplyExpectation;
import io.opennoodoe.app.protocol.RidingStatus;
import io.opennoodoe.app.protocol.SequenceFrame;
import io.opennoodoe.app.protocol.SequenceStreamDecoder;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class NoodoeService extends Service {
    public static final String PREFS = "opennoodoe";
    public static final String PREF_ADDRESS = "device_address";
    private static final String PREF_LAST_ODOMETER = "last_odometer";
    private static final String PREF_LAST_ODOMETER_AT = "last_odometer_at";
    private static final String PREF_LAST_MODEL_CODE = "last_model_code";

    public static final int LOCATION_NAVIGATION = 0x100;
    // Official cross-version IDs retained for research. MUSIC is absent from
    // the active sync list, while AUDIO is enabled only for V2 devices.

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final byte[] RAW_BOOTSTRAP = {0x05, 0, 0, 0, 0};
    private static final int NOTIFICATION_ID = 550;
    private static final String CHANNEL_ID = "opennoodoe_connection";
    private static final long FILE_TASK_TIMEOUT_MS = 20_000;

    public interface Listener {
        void onSnapshot(Snapshot snapshot);

        void onLogLine(String line);
    }

    public static final class Snapshot {
        public final String state;
        public final String address;
        public final boolean connected;
        public final boolean paired;
        public final String captureId;
        public final String transferStatus;
        public final String ridingStatus;

        private Snapshot(String state, String address, boolean connected, boolean paired,
                String captureId, String transferStatus, String ridingStatus) {
            this.state = state;
            this.address = address;
            this.connected = connected;
            this.paired = paired;
            this.captureId = captureId;
            this.transferStatus = transferStatus;
            this.ridingStatus = ridingStatus;
        }
    }

    public final class LocalBinder extends Binder {
        public NoodoeService getService() {
            return NoodoeService.this;
        }
    }

    private final LocalBinder binder = new LocalBinder();
    /** "iBDoe Pruebas" (flavor pruebas, 5-dic): a separate app for display tests. It never connects by itself, so it does not
     *  fight iBDoe for the link; the rider connects by hand. */
    static final boolean TEST_APP = "pruebas".equals(BuildConfig.FLAVOR);
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private final ExecutorService commandExecutor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
    private final AtomicInteger connectionGeneration = new AtomicInteger();
    private final AtomicBoolean transferOperationClaimed = new AtomicBoolean();
    private final AtomicBoolean transferResetRequested = new AtomicBoolean();
    private final AtomicBoolean connectionAttemptInProgress = new AtomicBoolean();
    private final AtomicBoolean initialConnectionScheduled = new AtomicBoolean();
    private final AtomicBoolean telemetryReadQueued = new AtomicBoolean();
    private final VehicleTelemetry telemetry = new VehicleTelemetry();
    private ScheduledFuture<?> telemetryFuture;
    private volatile long nextDeviceInfoRefreshAt;
    private final Object outputLock = new Object();
    private final Object ackLock = new Object();
    private final Object replyLock = new Object();
    private final Object logFileLock = new Object();
    private final Object uiLogLock = new Object();
    private final ArrayDeque<String> recentUiLog = new ArrayDeque<>();

    private BluetoothAdapter adapter;
    private SharedPreferences preferences;
    private volatile BluetoothSocket socket;
    private volatile InputStream input;
    private volatile OutputStream output;
    volatile boolean connected;
    volatile boolean framedProtocol;
    private volatile String state = "Idle";
    private volatile String deviceInfoText = "No device information";
    private volatile int sendIndex;
    private volatile int expectedReceiveIndex = 128;
    private volatile int lastReceiveIndex;
    private volatile boolean hasReceivedPacket;
    private int pendingAckIndex = -1;
    private boolean pendingAcked;
    private ScheduledFuture<?> lightOffFuture;
    private ScheduledFuture<?> oqcStopFuture;
    private volatile String captureId = "not-started";
    private volatile File captureDirectory;
    private volatile String ridingStatusText = "Not read";
    private volatile String oqcStatusText = "Not read";
    private volatile String meterProfileText = "Not read";
    private volatile String transferStatusText = "Idle";
    private volatile String operationStateText = "IDLE";
    private volatile DeviceInfo currentDeviceInfo;
    private volatile RidingStatus currentRidingStatus;
    private volatile byte[] latestOqcRaw;
    private ReplyExpectation pendingReplyExpectation;
    private byte[] pendingReplyPayload;
    private final AtomicInteger taskIds = new AtomicInteger(1);
    private volatile int navigationTaskId = -1;
    private int navigationTransferId = 1;
    private int navigationFileId = 1;
    private volatile int foregroundCreation = -1;
    /** Navigation page shown on the display (1..4), 0 when not in navigation or unknown. */
    volatile int navPage;
    /** When the display last spoke on its own (0xC1 or 0xC3): after a reconnection it is ready only then (8-dic). */
    volatile long lastDisplayEventMs;
    private volatile int backgroundCreation = -1;
    private volatile int activeTransferTask = -1;
    private volatile int activeTransferType;
    private volatile int activeTransferLocation = -1;
    private volatile long activeTransferTotal;
    private volatile byte[] activeTransferContentId = new byte[16];
    private volatile boolean transferResetHandled;
    private volatile boolean aclConnectedRecently;
    private volatile boolean userDisconnected;
    private volatile boolean navEnabled;

    private final BroadcastReceiver bluetoothReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            BluetoothDevice device = getBluetoothDevice(intent);
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action) && device != null) {
                int bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE);
                log("Bond state " + bondState + " for " + safeAddress(device));
                if (bondState == BluetoothDevice.BOND_BONDED
                        && safeAddress(device).equals(getSelectedAddress())) {
                    connectSaved();
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action) && device != null
                    && safeAddress(device).equals(getSelectedAddress())) {
                if (!connected && !connectionAttemptInProgress.get()) {
                    aclConnectedRecently = true;
                    log("Target ACL connected; waiting for the proximity disconnect cue");
                }
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action) && device != null
                    && safeAddress(device).equals(getSelectedAddress())) {
                if (connected || socket != null) {
                    aclConnectedRecently = false;
                    handleConnectionLost("Bluetooth ACL disconnected");
                } else if (aclConnectedRecently) {
                    aclConnectedRecently = false;
                    scheduleAutomaticConnection("ACL proximity cue");
                } else {
                    log("Target ACL disconnected without a preceding proximity cue");
                }
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                int adapterState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                if (adapterState == BluetoothAdapter.STATE_ON) {
                    scheduleAutomaticConnection("Bluetooth enabled");
                } else {
                    aclConnectedRecently = false;
                    handleConnectionLost("Bluetooth adapter is not available");
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        adapter = BluetoothAdapter.getDefaultAdapter();
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        preferences.edit().putBoolean("notification_bridge", false)
                .apply();
        navEnabled = false;
        createNotificationChannel();
        goForeground();
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            // Bluetooth events originate in a privileged system package on current Android.
            // The receiver still rejects every device except the explicitly selected MAC.
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(bluetoothReceiver, filter);
        }
        beginCaptureSession("service-start");
        initVoice();
        new Thread(this::recoverRecording, "track-recover").start();
        IntentFilter rideFilter = new IntentFilter(rideAction());
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(rideAlarmReceiver, rideFilter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(rideAlarmReceiver, rideFilter);
        running = this;
        MapStore maps = MapStore.get(this);
        MapStore.addListener(mapsChanged);
        maps.reconcileAsync(); // downloads that ended while the app was closed
        maps.checkAsync(false); // the lists of the map server, once a day
        log("=== iBDoe (fork of OpenNoodoe) " + BuildConfig.VERSION_NAME
                + " service started; automatic SPP reconnect is enabled ===");
    }

    private volatile boolean inForeground;
    /** Started (not only bound): it outlives the screen of the app. */
    private volatile boolean started;

    /**
     * Foreground with the Bluetooth type. Android 14+ refuses it without the Bluetooth permission (the app closed at
     * once on a new install): both apps only start the service once they have it, and are merely bound before. Without
     * it, the service still goes to the foreground with the GPS (location type), see {@link #startGps()}.
     */
    private void goForeground() {
        if (inForeground) return;
        if (!hasBluetoothConnectPermission()) {
            log("Foreground postponed: no Bluetooth permission yet");
            return;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            // only the Bluetooth type at start: "location" is added when a navigation with GPS begins (permission granted by then)
            startForeground(NOTIFICATION_ID, buildNotification("Idle"), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIFICATION_ID, buildNotification("Idle"));
        }
        inForeground = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        started = true;
        goForeground();
        if (initialConnectionScheduled.compareAndSet(false, true)) {
            scheduler.schedule(() -> scheduleAutomaticConnection("service start"),
                    750, TimeUnit.MILLISECONDS);
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        MapStore.removeListener(mapsChanged);
        if (running == this) running = null;
        connectionGeneration.incrementAndGet();
        cancelFuture(lightOffFuture);
        cancelFuture(oqcStopFuture);
        clearNavigationSessionState();
        closeSocket();
        ObdLink o = obd;
        if (o != null) o.disconnect(); // a recording is kept first
        if (tts != null) tts.shutdown();
        unregisterReceiver(bluetoothReceiver);
        unregisterReceiver(rideAlarmReceiver);
        stopRideWatch();
        commandExecutor.shutdownNow();
        scheduler.shutdownNow();
        super.onDestroy();
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
        listener.onSnapshot(snapshot());
        synchronized (uiLogLock) {
            for (String line : recentUiLog) {
                listener.onLogLine(line);
            }
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public Snapshot snapshot() {
        VehicleTelemetry.Reading live = telemetry.read(SystemClock.elapsedRealtime());
        boolean liveRiding = connected && live.riding != null;
        return new Snapshot(state, getSelectedAddress(), connected, isSelectedDevicePaired(), captureId,
                transferStatusText, liveRiding ? live.riding.toString() : "Sin datos de marcha todavía");
    }

    public String getSelectedAddress() {
        return preferences == null ? "" : preferences.getString(PREF_ADDRESS, "");
    }



    public void selectDevice(String address) {
        if (address == null || address.isEmpty()) {
            return;
        }
        preferences.edit().putString(PREF_ADDRESS, address).apply();
        log("Selected " + address);
        if (!hasBluetoothConnectPermission()) {
            updateState("Bluetooth permission required", false);
            return;
        }
        try {
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (device.getBondState() == BluetoothDevice.BOND_BONDED) {
                connectSaved();
            } else {
                updateState("Waiting for Android pairing", false);
                if (!device.createBond()) {
                    log("Android rejected createBond request");
                }
            }
        } catch (IllegalArgumentException | SecurityException error) {
            log("Pairing failed: " + error.getMessage());
        }
    }

    // ---- Which Bluetooth device is the bike (1-dic) ----

    /** Whether a bike is chosen and still paired in the Bluetooth settings of Android. */
    public boolean hasUsableDevice() {
        return !getSelectedAddress().isEmpty() && isSelectedDevicePaired();
    }

    public boolean hasChosenDevice() { return !getSelectedAddress().isEmpty(); }

    /** The name the chosen bike had when it was checked (or its Bluetooth name). */
    @SuppressLint("MissingPermission")
    public String selectedDeviceName() {
        String saved = preferences.getString("device_name", "");
        if (!saved.isEmpty()) return saved;
        try {
            String a = getSelectedAddress();
            if (!a.isEmpty() && adapter != null && hasBluetoothConnectPermission()) {
                String n = adapter.getRemoteDevice(a).getName();
                if (n != null) return n;
            }
        } catch (RuntimeException ignored) {
            // no name
        }
        return "";
    }

    /** Forgets the chosen bike (it stays paired in Android until the rider removes it there). */
    public void forgetDevice() {
        disconnect();
        preferences.edit().remove(PREF_ADDRESS).remove("device_name").apply();
        log("DEVICE forgotten");
        notifySnapshot();
    }

    /** Addresses that once answered as a Noodoe display (to put them first in the list). */
    public java.util.Set<String> verifiedDevices() {
        return new java.util.HashSet<>(preferences.getStringSet("verified_devices", new java.util.HashSet<>()));
    }

    public interface DeviceCheck { void done(boolean ok); }

    /**
     * Tries a paired device as the bike: connects and waits (up to 25 s) for the answer of a Noodoe display (its greeting and the framed
     * protocol). Only then is it kept; otherwise the previous choice comes back. The display must be on (ignition).
     */
    public void tryDevice(final String address, final String name, final DeviceCheck callback) {
        new Thread(() -> {
            final String old = getSelectedAddress();
            if (connected || socket != null) {
                disconnect();
                long t0 = SystemClock.elapsedRealtime();
                while ((connected || socket != null) && SystemClock.elapsedRealtime() - t0 < 4000) sleep(200);
            }
            preferences.edit().putString(PREF_ADDRESS, address).apply();
            log("DEVICE trying " + address + " (" + name + ")");
            userDisconnected = false;
            requestConnection("device check", true);
            long t0 = SystemClock.elapsedRealtime();
            while (!(connected && framedProtocol) && SystemClock.elapsedRealtime() - t0 < 25_000) sleep(300);
            boolean ok = connected && framedProtocol;
            if (ok) {
                java.util.Set<String> v = verifiedDevices();
                v.add(address);
                preferences.edit().putString("device_name", name == null ? "" : name).putStringSet("verified_devices", v).apply();
                log("DEVICE " + address + " answered as a Noodoe display: chosen");
            } else {
                log("DEVICE " + address + " did not answer as a Noodoe display");
                disconnect();
                SharedPreferences.Editor e = preferences.edit();
                if (old.isEmpty()) e.remove(PREF_ADDRESS); else e.putString(PREF_ADDRESS, old);
                e.apply();
            }
            notifySnapshot();
            if (callback != null) callback.done(ok);
        }, "device-check").start();
    }

    /** Keeps a device as the bike without checking it (the bike may be off now). */
    public void chooseDeviceUnchecked(String address, String name) {
        preferences.edit().putString(PREF_ADDRESS, address).putString("device_name", name == null ? "" : name).apply();
        log("DEVICE " + address + " chosen without checking");
        userDisconnected = false;
        notifySnapshot();
    }

    /** The only switch that opens the experimental navigation commands. Off at every service start. */
    public void setNavEnabled(boolean enabled) {
        navEnabled = enabled;
        log("EXPERIMENTAL navigation (0x08) " + (enabled ? "ENABLED" : "disabled"));
    }

    public void connectSaved() {
        userDisconnected = false;
        requestConnection("user", true);
    }

    private void requestConnection(String reason, boolean userInitiated) {
        String address = getSelectedAddress();
        if (address.isEmpty()) {
            updateState("Select a device first", false);
            return;
        }
        if (!hasBluetoothConnectPermission()) {
            updateState("Bluetooth permission required", false);
            return;
        }
        if (connected) {
            log("Connection request ignored; SPP is already connected (" + reason + ")");
            return;
        }
        if (!userInitiated && userDisconnected) {
            log("Automatic connection suppressed after manual disconnect");
            return;
        }
        if (!connectionAttemptInProgress.compareAndSet(false, true)) {
            log("Connection request ignored; another attempt is active (" + reason + ")");
            return;
        }
        int generation = connectionGeneration.incrementAndGet();
        clearNavigationSessionState();
        closeSocket();
        runOnCommands(() -> {
            try {
                connectWithRetries(address, generation);
            } finally {
                connectionAttemptInProgress.set(false);
            }
        });
    }

    public void disconnect() {
        userDisconnected = true;
        aclConnectedRecently = false;
        connectionGeneration.incrementAndGet();
        cancelFuture(lightOffFuture);
        runOnCommands(() -> {
            stopNavigationSessionInternal("disconnect cleanup");
            closeSocket();
            updateState("Disconnected by user", false);
        });
    }

    public void requestDeviceInfo() {
        sendCommand(0x05, CommandFrame.READ, new byte[0], "DEVICE_INFO");
    }

    public void requestRidingStatus() {
        queueTelemetryRead();
    }

    private void startTelemetryPolling() {
        cancelFuture(telemetryFuture);
        nextDeviceInfoRefreshAt = SystemClock.elapsedRealtime() + 30_000;
        BluetoothSocket pollingSocket = socket;
        telemetryFuture = scheduler.scheduleWithFixedDelay(() -> {
            if (!connected || socket != pollingSocket) return;
            // Expire old readings even while a transfer owns the command executor.
            notifySnapshot();
            queueTelemetryRead();
        }, 1, 1, TimeUnit.SECONDS);
    }

    private void queueTelemetryRead() {
        if (guidedRunning && !dryRun) return; // during a navigation run the polls only add traffic between uploads
        if (!connected || !framedProtocol || transferOperationClaimed.get()
                || activeTransferTask >= 0 || !telemetryReadQueued.compareAndSet(false, true)) return;
        int generation = connectionGeneration.get();
        BluetoothSocket pollingSocket = socket;
        try {
            runOnCommands(() -> {
                try {
                    if (!connected || generation != connectionGeneration.get()
                            || socket != pollingSocket || transferOperationClaimed.get()
                            || activeTransferTask >= 0) return;
                    sendAndAwait(0x0C, CommandFrame.READ, new byte[0], 0,
                            "RIDING_STATUS live", 1_500);
                    if (!connected || generation != connectionGeneration.get()
                            || socket != pollingSocket || transferOperationClaimed.get()) return;
                    long now = SystemClock.elapsedRealtime();
                    if (now >= nextDeviceInfoRefreshAt) {
                        nextDeviceInfoRefreshAt = now + 30_000;
                        sendAndAwait(0x05, CommandFrame.READ, new byte[0], 0,
                                "DEVICE_INFO refresh", 1_500);
                    }
                } finally {
                    telemetryReadQueued.set(false);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            telemetryReadQueued.set(false);
        }
    }





























    /* ---------- Navigation / 2D map experiment (needs the 0x08 checkbox) ---------- */
    // Display icon ids from the stock turn-symbol table (see ReplayRoute): 34 straight far, 22 left near.
    private static final int NAV_ICON_STRAIGHT = 34, NAV_ICON_LEFT = 22;

    /** Closing (DONE/RESET) the already-open navigation task is always allowed, even with the checkbox off. */
    private boolean isNavigationClose(int commandId, byte[] payload) {
        if (commandId != 0x0A || navigationTaskId < 0 || payload == null || payload.length != 27) return false;
        int op = payload[10] & 0xFF;
        return op == FileTransferPayloads.DONE || op == FileTransferPayloads.RESET;
    }

    private boolean navExperimentAllowed(String what) {
        if (navEnabled) return true;
        log("NAV TEST " + what + " not sent: enable the 0x08 checkbox first");
        setTransferStatus("Navegación: activa primero la casilla 0x08");
        return false;
    }

    /** Test 1: only the built-in arrow + distance (no files). Tells whether the navigation screen appears at all. */
    public void sendNavTestArrow() {
        runOnCommands(() -> {
            if (!navExperimentAllowed("arrow")) return;
            if (!startNavigationSessionInternal()) return;
            byte[] payload = CandidatePayloads.navigation(200, 1, NAV_ICON_LEFT,
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, false, 0, 0, false, 0, 0, 0xFF);
            boolean sent = sendCommandDirect(0x08, CommandFrame.NOTIFY, payload, 0,
                    "NAV_TEST_ARROW icon=LEFT distance=200");
            setTransferStatus(sent ? "Navegación: flecha izquierda + 200 m enviada (sesión abierta; cierra al terminar)"
                    : "Navegación: no se pudo enviar la flecha");
        });
    }

    /** Test 2: upload one 480x480 round JPEG map and reference it as the 2D map. One upload per press. */
    public void sendNavTestMap() {
        runOnCommands(() -> {
            if (!navExperimentAllowed("map")) return;
            ContentGenerator.GeneratedFile map;
            try {
                android.graphics.Bitmap source = rehearsalBitmap("map_test_480");
                if (source == null) {
                    setTransferStatus("Navegación: no se pudo leer la imagen de prueba");
                    return;
                }
                map = ContentGenerator.navigationMap(source);
                source.recycle();
            } catch (RuntimeException error) {
                setTransferStatus("Navegación: imagen de mapa no válida: " + error.getMessage());
                return;
            }
            if (!startNavigationSessionInternal()) return;
            int fileId = nextNavigationFileId();
            int transferId = nextNavigationTransferId();
            long started = System.currentTimeMillis();
            setTransferStatus("Navegación: subiendo mapa (" + map.data.length + " bytes) como fichero " + fileId);
            if (!transferOne(navigationTaskId, transferId, map, fileId, true)) {
                resetNavigationSessionInternal("map transfer failure");
                return;
            }
            long millis = System.currentTimeMillis() - started;
            log("NAV TEST map uploaded: fileId=" + fileId + " bytes=" + map.data.length + " ms=" + millis);
            byte[] payload = CandidatePayloads.navigation(500, 1, NAV_ICON_STRAIGHT,
                    0, 0, 0, 0, 0, 0, 0, fileId, io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_POINT_CENTER,
                    io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_POINT_CENTER, 0, 0,
                    false, false, 0, 0, false, 0, 0, 0xFF);
            boolean sent = sendCommandDirect(0x08, CommandFrame.NOTIFY, payload, 0,
                    "NAV_TEST_MAP fileId=" + fileId + " point=240,240");
            setTransferStatus(sent ? "Navegación: mapa enviado en " + millis + " ms; mira la pantalla"
                    : "Navegación: el mapa subió pero el comando 0x08 falló");
        });
    }

    volatile boolean navReplayRunning;

    /**
     * Test 4: simulated drive along a fixed route, no GPS. Once per second sends 0x08 with the next manoeuvre's
     * arrow and the metres left, counting down at 10 m/s (36 km/h). Needs the 0x08 checkbox. Stops at the end of
     * the route or with button 3.
     */
    public void startNavReplay() {
        if (navReplayRunning) {
            setTransferStatus("Navegación: la ruta simulada ya está en marcha");
            return;
        }
        runOnCommands(() -> {
            if (!navExperimentAllowed("replay")) return;
            if (!startNavigationSessionInternal()) return;
            navReplayRunning = true;
            Thread thread = new Thread(() -> {
                final int metersPerSecond = 10;
                int travelled = 0, sent = 0, failed = 0;
                long begun = System.currentTimeMillis();
                log("NAV REPLAY start total=" + ReplayRoute.TOTAL_METERS + " m, " + metersPerSecond + " m/s");
                while (navReplayRunning && travelled <= ReplayRoute.TOTAL_METERS) {
                    int[] next = ReplayRoute.next(travelled);
                    byte[] payload = CandidatePayloads.navigation(next[0], 1, next[1],
                            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, false, 0, 0, false, 0, 0, 0xFF);
                    final int distance = next[0], icon = next[1], at = travelled;
                    java.util.concurrent.atomic.AtomicBoolean ok = new java.util.concurrent.atomic.AtomicBoolean();
                    java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                    runOnCommands(() -> {
                        try {
                            ok.set(navReplayRunning && sendCommandDirect(0x08, CommandFrame.NOTIFY, payload, 0,
                                    "NAV_REPLAY at=" + at + " m icon=" + icon + " remaining=" + distance));
                        } finally { done.countDown(); }
                    });
                    try { done.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { break; }
                    if (ok.get()) sent++; else if (navReplayRunning) failed++;
                    if (failed >= 5) {
                        log("NAV REPLAY aborted: 5 failed sends");
                        break;
                    }
                    setTransferStatus("Ruta simulada: " + travelled + "/" + ReplayRoute.TOTAL_METERS
                            + " m, siguiente giro en " + distance + " m (icono " + icon + ")");
                    try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
                    travelled += metersPerSecond;
                }
                navReplayRunning = false;
                log("NAV REPLAY end sent=" + sent + " failed=" + failed + " ms=" + (System.currentTimeMillis() - begun));
                setTransferStatus("Ruta simulada terminada (enviados " + sent + ", fallidos " + failed
                        + "). Pulsa 3 para cerrar la navegación.");
                fireTestFinished();
            }, "nav-replay");
            thread.setDaemon(true);
            thread.start();
        });
    }

    /**
     * Test 5: shows icon values 0..15 one after another (4 s each, fixed 150 m), no files. Needs the 0x08 checkbox.
     * Each step is logged ("NAV_ICON_SWEEP icon=N") so a video of the display can be matched with the log.
     */
    public void startNavIconSweep() {
        if (navReplayRunning) {
            setTransferStatus("Navegación: ya hay una prueba en marcha");
            return;
        }
        runOnCommands(() -> {
            if (!navExperimentAllowed("icon sweep")) return;
            if (!startNavigationSessionInternal()) return;
            navReplayRunning = true;
            Thread thread = new Thread(() -> {
                int sent = 0;
                for (int icon = 0; icon <= 15 && navReplayRunning; icon++) {
                    final int value = icon;
                    byte[] payload = CandidatePayloads.navigation(150, 1, value,
                            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, false, 0, 0, false, 0, 0, 0xFF);
                    java.util.concurrent.atomic.AtomicBoolean ok = new java.util.concurrent.atomic.AtomicBoolean();
                    java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                    runOnCommands(() -> {
                        try {
                            ok.set(navReplayRunning && sendCommandDirect(0x08, CommandFrame.NOTIFY, payload, 0,
                                    "NAV_ICON_SWEEP icon=" + value));
                        } finally { done.countDown(); }
                    });
                    try { done.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { break; }
                    if (ok.get()) sent++;
                    setTransferStatus("Iconos: mostrando el " + value + " de 15");
                    try { Thread.sleep(4000); } catch (InterruptedException e) { break; }
                }
                navReplayRunning = false;
                log("NAV ICON SWEEP end sent=" + sent);
                setTransferStatus("Iconos terminados (" + sent + " enviados). Pulsa 3 para cerrar la navegación.");
                fireTestFinished();
            }, "nav-icons");
            thread.setDaemon(true);
            thread.start();
        });
    }

    /** Called (on a worker thread) when a long navigation test ends or the user closes the navigation. */
    private volatile Runnable testFinishedHook;

    public void setTestFinishedHook(Runnable hook) {
        testFinishedHook = hook;
    }

    private void fireTestFinished() {
        Runnable hook = testFinishedHook;
        if (hook != null) hook.run();
    }

    public void markEvent(String text) {
        log(text);
    }

    /**
     * Test 6: uploads the map once and then sends 0x08 in several combinations (map in different fields, other
     * icons, ...), 6 s each, logging "NAV_MAP_VARIANT n: description" so a video can be matched with the log.
     * Needs the 0x08 checkbox. Every file id points at the single uploaded map.
     */
    public void startNavMapVariants() {
        if (navReplayRunning) {
            setTransferStatus("Navegación: ya hay una prueba en marcha");
            return;
        }
        runOnCommands(() -> {
            if (!navExperimentAllowed("map variants")) return;
            ContentGenerator.GeneratedFile map;
            try {
                android.graphics.Bitmap source = rehearsalBitmap("map_test_480");
                if (source == null) {
                    setTransferStatus("Navegación: no se pudo leer la imagen de prueba");
                    return;
                }
                map = ContentGenerator.navigationMap(source);
                source.recycle();
            } catch (RuntimeException error) {
                setTransferStatus("Navegación: imagen de mapa no válida: " + error.getMessage());
                return;
            }
            if (!startNavigationSessionInternal()) return;
            int fileId = nextNavigationFileId();
            if (!transferOne(navigationTaskId, nextNavigationTransferId(), map, fileId, true)) {
                resetNavigationSessionInternal("map transfer failure");
                return;
            }
            log("NAV MAP VARIANTS: map uploaded as file " + fileId);
            navReplayRunning = true;
            final int c = io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_POINT_CENTER;
            Thread thread = new Thread(() -> {
                // {description, icon, blockCount, nextTurn, currentRoad, nextRoad, overall, bestFit, map2d, night}
                Object[][] variants = {
                    {"mapa en campo 2D, icono 0 (sin ruta)", 0, 1, 0, 0, 0, 0, 0, fileId, false},
                    {"mapa en campo 2D, icono 1 (calculando)", 1, 1, 0, 0, 0, 0, 0, fileId, false},
                    {"mapa en campo 2D, icono 3 (recto)", 3, 1, 0, 0, 0, 0, 0, fileId, false},
                    {"mapa en campo 2D, icono 3, bloques=2", 3, 2, 0, 0, 0, 0, 0, fileId, false},
                    {"mapa en campo 'mejor ajuste', icono 3", 3, 1, 0, 0, 0, 0, fileId, 0, false},
                    {"mapa en campo 'resumen', icono 3", 3, 1, 0, 0, 0, fileId, 0, 0, false},
                    {"mapa en campo 'siguiente giro', icono 3", 3, 1, fileId, 0, 0, 0, 0, 0, false},
                    {"mapa en campo 'calle actual', icono 3", 3, 1, 0, fileId, 0, 0, 0, 0, false},
                    {"mapa en campo 'calle siguiente', icono 3", 3, 1, 0, 0, fileId, 0, 0, 0, false},
                    {"mapa en 2D + mejor ajuste, icono 3", 3, 1, 0, 0, 0, 0, fileId, fileId, false},
                    {"mapa en 2D, icono 3, modo noche", 3, 1, 0, 0, 0, 0, 0, fileId, true},
                };
                int sent = 0;
                for (int n = 0; n < variants.length && navReplayRunning; n++) {
                    Object[] v = variants[n];
                    int best = (Integer) v[7], map2d = (Integer) v[8], next = (Integer) v[3];
                    byte[] payload = CandidatePayloads.navigation(300, (Integer) v[2], (Integer) v[1],
                            next, (Integer) v[4], (Integer) v[5], (Integer) v[6], best, best == 0 ? 0 : c,
                            best == 0 ? 0 : c, map2d, map2d == 0 ? 0 : c, map2d == 0 ? 0 : c,
                            next == 0 ? 0 : c, next == 0 ? 0 : c, false, (Boolean) v[9], 0, 0, false, 0, 0, 0xFF);
                    final String label = "NAV_MAP_VARIANT " + (n + 1) + ": " + v[0];
                    java.util.concurrent.atomic.AtomicBoolean ok = new java.util.concurrent.atomic.AtomicBoolean();
                    java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                    runOnCommands(() -> {
                        try {
                            ok.set(navReplayRunning && sendCommandDirect(0x08, CommandFrame.NOTIFY, payload, 0, label));
                        } finally { done.countDown(); }
                    });
                    try { done.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { break; }
                    if (ok.get()) sent++;
                    setTransferStatus("Variante " + (n + 1) + " de " + variants.length + ": " + v[0]);
                    try { Thread.sleep(6000); } catch (InterruptedException e) { break; }
                }
                navReplayRunning = false;
                log("NAV MAP VARIANTS end sent=" + sent);
                setTransferStatus("Variantes terminadas (" + sent + " enviadas). Pulsa 3 para cerrar la navegación.");
                fireTestFinished();
            }, "nav-variants");
            thread.setDaemon(true);
            thread.start();
        });
    }

    /**
     * Test 7, moving map: every 3 s uploads the next pre-rendered frame (res/raw/nav_frame_NN.jpg, 25 m apart along
     * the test route) and sends 0x08 with it in the "best fit" field (the one that showed the map on page 3 on
     * 17-nov), the position at 240,240, the heading as angle and the arrow/distance of the next manoeuvre.
     * File ids rotate over 1..4 so the display does not have to keep 25 files. Needs navEnabled.
     */
    public void startNavMovingMap() {
        if (navReplayRunning) {
            setTransferStatus("Navegación: ya hay una prueba en marcha");
            return;
        }
        runOnCommands(() -> {
            if (!navExperimentAllowed("moving map")) return;
            if (!startNavigationSessionInternal()) return;
            navReplayRunning = true;
            Thread thread = new Thread(() -> {
                int sent = 0, failed = 0;
                final int c = io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_POINT_CENTER;
                log("NAV MOVING MAP start frames=" + ReplayRoute.MAP_FRAMES.length);
                for (int n = 0; n < ReplayRoute.MAP_FRAMES.length && navReplayRunning; n++) {
                    long began = System.currentTimeMillis();
                    final int metres = ReplayRoute.MAP_FRAMES[n][0];
                    final int heading = ReplayRoute.MAP_FRAMES[n][1];
                    final int frame = n;
                    final int fileId = 1 + (n % 4);
                    java.util.concurrent.atomic.AtomicBoolean ok = new java.util.concurrent.atomic.AtomicBoolean();
                    java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                    runOnCommands(() -> {
                        try {
                            if (!navReplayRunning) return;
                            int res = getResources().getIdentifier(String.format(Locale.US, "nav_frame_%02d", frame),
                                    "raw", getPackageName());
                            android.graphics.Bitmap source = android.graphics.BitmapFactory.decodeResource(getResources(), res);
                            if (source == null) {
                                log("NAV MOVING MAP frame " + frame + " missing");
                                return;
                            }
                            ContentGenerator.GeneratedFile map = ContentGenerator.navigationMap(source);
                            source.recycle();
                            long t0 = System.currentTimeMillis();
                            if (!transferOne(navigationTaskId, nextNavigationTransferId(), map, fileId, true)) {
                                log("NAV MOVING MAP frame " + frame + " upload failed");
                                return;
                            }
                            long uploadMs = System.currentTimeMillis() - t0;
                            int[] next = ReplayRoute.next(metres);
                            byte[] payload = CandidatePayloads.navigation(next[0], 1, next[1],
                                    0, 0, 0, 0, fileId, c, c, 0, 0, 0, 0, 0,
                                    false, false, 0, 0, false, 0, heading, 0xFF);
                            ok.set(sendCommandDirect(0x08, CommandFrame.NOTIFY, payload, 0,
                                    "NAV_MOVING_MAP frame=" + frame + " at=" + metres + "m heading=" + heading
                                            + " file=" + fileId + " bytes=" + map.data.length + " uploadMs=" + uploadMs
                                            + " next=" + next[0] + "m icon=" + next[1]));
                        } catch (RuntimeException error) {
                            log("NAV MOVING MAP frame " + frame + " error: " + error);
                        } finally {
                            done.countDown();
                        }
                    });
                    try { done.await(15, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { break; }
                    if (ok.get()) sent++; else failed++;
                    if (failed >= 4) {
                        log("NAV MOVING MAP aborted: 4 failures");
                        break;
                    }
                    setTransferStatus("Mapa en movimiento: imagen " + (n + 1) + " de " + ReplayRoute.MAP_FRAMES.length
                            + " (" + metres + " m). Pon la pantalla en la página 3.");
                    long wait = 3000 - (System.currentTimeMillis() - began);
                    if (wait > 0) {
                        try { Thread.sleep(wait); } catch (InterruptedException e) { break; }
                    }
                }
                navReplayRunning = false;
                log("NAV MOVING MAP end sent=" + sent + " failed=" + failed);
                setTransferStatus("Mapa en movimiento terminado (" + sent + " bien, " + failed + " mal).");
                fireTestFinished();
            }, "nav-moving-map");
            thread.setDaemon(true);
            thread.start();
        });
    }

    /** Moving-map run with the camera: enables navigation, runs test 7, closes, disables. About 80 s. */
    public void runMovingMapTest() {
        if (!connected || !framedProtocol) {
            setTransferStatus("Mapa en movimiento: conecta primero con el Noodoe");
            return;
        }
        if (fullTestRunning || navReplayRunning) {
            setTransferStatus("Ya hay una prueba en marcha");
            return;
        }
        fullTestRunning = true;
        setNavEnabled(true);
        Thread thread = new Thread(() -> {
            try {
                log("MOVING MAP TEST start");
                startNavMovingMap();
                sleep(2_000);
                long deadline = System.currentTimeMillis() + 150_000;
                while (navReplayRunning && System.currentTimeMillis() < deadline) sleep(500);
                log("MOVING MAP TEST closing navigation");
                closeNavTest();
                sleep(4_000);
                setTransferStatus("Prueba del mapa en movimiento terminada. Ya puedes compartir la sesión.");
            } finally {
                setNavEnabled(false);
                fullTestRunning = false;
                log("MOVING MAP TEST end");
            }
        }, "moving-map-test");
        thread.setDaemon(true);
        thread.start();
    }

    volatile boolean fullTestRunning;

    /**
     * Whole experiment in one go: 1) arrow, 2) map, 3) the 11 map variants, then closes the navigation.
     * About 90 s. The user starting it is the consent for the navigation commands; the switch goes back to off at the end.
     */
    public void runFullTest() {
        if (!connected || !framedProtocol) {
            setTransferStatus("Prueba completa: conecta primero con el Noodoe");
            return;
        }
        if (fullTestRunning || navReplayRunning) {
            setTransferStatus("Prueba completa: ya hay una prueba en marcha");
            return;
        }
        fullTestRunning = true;
        setNavEnabled(true);
        Thread thread = new Thread(() -> {
            try {
                log("FULL TEST start");
                setTransferStatus("Prueba completa 1/3: flecha");
                log("FULL TEST step 1/3 arrow");
                sendNavTestArrow();
                sleep(6_000);
                setTransferStatus("Prueba completa 2/3: mapa");
                log("FULL TEST step 2/3 map");
                sendNavTestMap();
                sleep(9_000);
                setTransferStatus("Prueba completa 3/3: variantes del mapa");
                log("FULL TEST step 3/3 variants");
                startNavMapVariants();
                sleep(8_000);
                long deadline = System.currentTimeMillis() + 150_000;
                while (navReplayRunning && System.currentTimeMillis() < deadline) sleep(500);
                log("FULL TEST closing navigation");
                closeNavTest();
                sleep(4_000);
                setTransferStatus("Prueba completa terminada. Ya puedes compartir la sesión.");
            } finally {
                setNavEnabled(false);
                fullTestRunning = false;
                log("FULL TEST end");
            }
        }, "full-test");
        thread.setDaemon(true);
        thread.start();
    }

    /* ---------- Voice prompts (the display has no "change page" command: the rider changes it, the app tells when) ---------- */
    private android.speech.tts.TextToSpeech tts;
    private volatile boolean ttsReady;

    private void initVoice() {
        try {
            tts = new android.speech.tts.TextToSpeech(this, status -> {
                if (status == android.speech.tts.TextToSpeech.SUCCESS && tts != null) {
                    int result = tts.setLanguage(new Locale("es", "ES"));
                    ttsReady = result >= android.speech.tts.TextToSpeech.LANG_AVAILABLE;
                    log("VOICE ready=" + ttsReady + " language result=" + result);
                } else {
                    log("VOICE init failed status=" + status);
                }
            });
        } catch (RuntimeException error) {
            log("VOICE error " + error);
        }
    }

    /** "Avisos por voz" in the settings (on by default). Off: the voice is only written to the log. */
    public boolean isVoiceOn() { return preferences.getBoolean("voice_on", true); }

    public void setVoiceOn(boolean on) {
        preferences.edit().putBoolean("voice_on", on).apply();
        log("VOICE option = " + on);
    }

    private void sayAfter(String text) {
        log("SAY+: " + text);
        if (dryRun || !isVoiceOn()) return;
        android.speech.tts.TextToSpeech voice = tts;
        if (voice != null && ttsReady) voice.speak(text, android.speech.tts.TextToSpeech.QUEUE_ADD, null, "ak550+");
    }

    void say(String text) {
        log("SAY: " + text);
        if (dryRun) return; // rehearsals are silent
        if (!isVoiceOn()) { setTransferStatus(text); return; }
        setTransferStatus("🔊 " + text);
        android.speech.tts.TextToSpeech voice = tts;
        if (voice != null && ttsReady) {
            voice.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "ak550");
        } else {
            try {
                android.media.ToneGenerator tone = new android.media.ToneGenerator(
                        android.media.AudioManager.STREAM_MUSIC, 90);
                tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 500);
                scheduler.schedule(tone::release, 1, TimeUnit.SECONDS);
            } catch (RuntimeException ignored) {
                // no sound available; the status line still shows the text
            }
        }
    }

    /* ---------- Guided test: every open question about the navigation screens in one run (~4 min) ---------- */
    volatile boolean guidedRunning;
    /** Rehearsal without the bike: every command goes through the policy but NOTHING is written to Bluetooth. */
    volatile boolean dryRun;
    private volatile boolean dryRunSim;
    private final AtomicInteger dryRunBlocked = new AtomicInteger();
    private final AtomicInteger dryRunSent = new AtomicInteger();

    interface GuidedAction { boolean run(); }

    /** Runs one action on the command executor (where every socket write happens) and waits for it. */
    boolean onExecutor(String what, GuidedAction action, int timeoutSeconds) {
        java.util.concurrent.atomic.AtomicBoolean ok = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        try {
            commandExecutor.execute(() -> {
                try {
                    ok.set(guidedRunning && (connected || dryRun) && action.run());
                } catch (RuntimeException error) {
                    log("GUIDED " + what + " error: " + error);
                } finally {
                    done.countDown();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            return false;
        }
        try {
            if (!done.await(timeoutSeconds, TimeUnit.SECONDS)) log("GUIDED " + what + " timeout");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return ok.get();
    }

    /** Uploads one file into the open navigation task; returns milliseconds or -1. */
    long guidedUpload(String what, ContentGenerator.GeneratedFile file, int fileId) {
        long[] millis = {-1};
        onExecutor("upload " + what, () -> {
            long t0 = System.currentTimeMillis();
            boolean ok = navigationTaskId >= 0
                    && transferOne(navigationTaskId, nextNavigationTransferId(), file, fileId, true);
            millis[0] = ok ? System.currentTimeMillis() - t0 : -1;
            log("GUIDED_UPLOAD " + what + " file=" + fileId + " bytes=" + file.data.length
                    + " ok=" + ok + " ms=" + millis[0]);
            return ok;
        }, 40);
        return millis[0];
    }

    boolean guidedSend(String label, Nav nav) {
        byte[] payload = nav.build();
        return onExecutor(label, () -> sendCommandDirect(0x08, CommandFrame.NOTIFY, payload, 0,
                label + " | " + nav), 8);
    }

    /** Fields of one 0x08 update, with the defaults used in the guided test. */
    static final class Nav {
        int distance = 300, blocks = 1, icon = ReplayRoute.ICON_STRAIGHT_FAR;
        int nextTurn, currentRoad, nextRoad, summary, best, map2d, angle;
        int bestX = 240, bestY = 240, x2d = 240, y2d = 240;
        /** X/Y of the junction picture (@27/@29): the stock app leaves them at 0; only the test app tries them. */
        int jx, jy;
        boolean night, leftDriving, nearCamera;
        int speedLimit, speedUnit, cameraDistance, iconAfterTurn = 0xFF;

        Nav copy() {
            Nav n = new Nav();
            n.distance = distance; n.blocks = blocks; n.icon = icon; n.nextTurn = nextTurn;
            n.currentRoad = currentRoad; n.nextRoad = nextRoad; n.summary = summary; n.best = best;
            n.map2d = map2d; n.angle = angle; n.bestX = bestX; n.bestY = bestY; n.x2d = x2d; n.y2d = y2d;
            n.night = night; n.leftDriving = leftDriving; n.nearCamera = nearCamera; n.speedLimit = speedLimit;
            n.speedUnit = speedUnit; n.cameraDistance = cameraDistance; n.iconAfterTurn = iconAfterTurn;
            n.jx = jx; n.jy = jy;
            return n;
        }

        byte[] build() {
            return CandidatePayloads.navigation(distance, blocks, icon, nextTurn, currentRoad, nextRoad, summary,
                    best, best == 0 ? 0 : bestX, best == 0 ? 0 : bestY,
                    map2d, map2d == 0 ? 0 : x2d, map2d == 0 ? 0 : y2d, nextTurn == 0 ? 0 : jx, nextTurn == 0 ? 0 : jy,
                    leftDriving, night, speedLimit, speedUnit, nearCamera, cameraDistance, angle, iconAfterTurn);
        }

        @Override public String toString() {
            return "dist=" + distance + " blocks=" + blocks + " icon=" + icon + " junction=" + nextTurn
                    + " roads=" + currentRoad + "/" + nextRoad + " summary=" + summary + " best=" + best + "@" + bestX
                    + "," + bestY + " 2d=" + map2d + "@" + x2d + "," + y2d + " angle=" + angle
                    + (night ? " night" : "") + (leftDriving ? " leftDriving" : "")
                    + (speedLimit > 0 ? " limit=" + speedLimit + (speedUnit == 1 ? "mph" : "kmh") : "")
                    + (nearCamera ? " camera@" + cameraDistance + "m" : "")
                    + (iconAfterTurn != 0xFF ? " iconAfter=" + iconAfterTurn : "")
                    + (nextTurn != 0 && (jx != 0 || jy != 0) ? " junctionXY=" + jx + "," + jy : "");
        }
    }

    private void guidedStep(String id, String text) {
        log("GUIDED_STEP " + id + ": " + text);
        setTransferStatus("Paso " + id + ": " + text);
    }

    void hold(long millis) {
        if (dryRun) millis = Math.min(millis, 20);
        long end = SystemClock.elapsedRealtime() + millis;
        while (guidedRunning && (connected || dryRun) && SystemClock.elapsedRealtime() < end) sleep(10);
    }

    /** Asks for a page by voice and waits until the display reports it (byte 42 of 0xC1). */
    private boolean waitForPage(int page) {
        return waitForPage(page, null);
    }

    /** Rehearsal only (--ez drylink true): pretend the Bluetooth link drops once during the simulation. */
    volatile boolean dryLinkCut;

    /**
     * The link to the display dropped during the navigation: wait up to 60 s for the automatic reconnection, open the navigation again
     * (the display asks the rider "¿Desea iniciar la navegación?" again) and wait for the page. Returns false when it is not a link problem
     * or the link did not come back. The caller then rebuilds the images from the current position (the ids are unknown after a reopen).
     */
    private boolean recoverLink(int page, String why) {
        boolean fake = dryRun && dryLinkCut;
        if (!fake && (dryRun || connected)) return false; // the link is fine: a real failure of something else
        log("LINK lost during navigation (" + why + "); waiting up to 60 s for the reconnection");
        say("Conexión con la pantalla perdida. Espero a que vuelva.");
        long t0 = SystemClock.elapsedRealtime();
        if (fake) {
            clearNavigationSessionState();
            sleep(3000);
            log("DRYRUN link restored");
        } else {
            while (guidedRunning && !liveStop && SystemClock.elapsedRealtime() - t0 < 60_000 && !(connected && framedProtocol)) sleep(500);
            if (liveStop) return false;
            if (!(connected && framedProtocol)) {
                log("LINK not restored after 60 s");
                say("La conexión no vuelve. Fin de la navegación.");
                return false;
            }
            sleep(1500); // let the link settle
        }
        log("LINK restored after " + (SystemClock.elapsedRealtime() - t0) + " ms; reopening the navigation");
        say("Conexión recuperada. Reabro la navegación. Elige Sí con los botones.");
        if (!onExecutor("begin again", this::startNavigationSessionInternal, 28)) {
            say("No se pudo reabrir la navegación. Fin.");
            return false;
        }
        final Nav waiting = new Nav();
        waiting.distance = 0; waiting.icon = ReplayRoute.ICON_STRAIGHT_NEAR; waiting.blocks = 0;
        if (page > 0) {
            waitForPage(page, () -> guidedSend("SIM waiting for page (resume)", waiting));
        } else {
            guidedSend("LIVE resume keepalive", waiting); // the navigation loop goes on at once with new pictures
        }
        log("LINK resume done, page=" + navPage);
        return true;
    }

    /** `tick` (optional) runs about once a second while waiting: it keeps the navigation alive (without 0x08 updates the display left the navigation after ~10 s, 29-nov). */
    boolean waitForPage(int page, Runnable tick) {
        if (dryRun) {
            log("DRYRUN page " + page + " assumed");
            return true;
        }
        long start = SystemClock.elapsedRealtime();
        long lastPrompt = -1, lastTick = 0;
        while (guidedRunning && connected) {
            long now = SystemClock.elapsedRealtime();
            if (tick != null && now - lastTick >= 1000) { lastTick = now; tick.run(); }
            if (navPage == page) {
                log("GUIDED page " + page + " reached after " + (now - start) + " ms");
                say("Página " + page + ". Quieto.");
                return true;
            }
            if (lastPrompt < 0 || now - lastPrompt > 9_000) {
                say("Pon la página " + page + (navPage > 0 ? ". Ahora estás en la " + navPage : ""));
                lastPrompt = now;
            }
            if (now - start > (tick != null ? 90_000 : 35_000)) {
                log("GUIDED page " + page + " TIMEOUT, display reports page " + navPage);
                say("No veo la página " + page + ". Sigo igualmente.");
                return false;
            }
            sleep(200);
        }
        return false;
    }

    /** Sends one WRITE pop-up and logs the reply status (0 = OK, 3 = unsupported, 5 = invalid state, 8 = invalid data). */
    private void popup(String label, int command, byte[] payload, long showMillis) {
        if (!guidedRunning) return;
        onExecutor(label, () -> {
            byte[] reply = sendAndAwait(command, CommandFrame.WRITE, payload, 0, label, 3_000);
            log(label + (reply == null ? " -> no reply" : " -> status=" + status(reply) + " raw=" + ByteCodec.hex(reply)));
            return reply != null;
        }, 8);
        hold(showMillis);
    }

    private void runPopups(String step) {
        popup("GUIDED " + step + " APP_NOTIFICATION", 0x15, CandidatePayloads.appNotification(
                "io.opennoodoe.app", "AK550 Nav", "Prueba " + step + ": notificación de app"), 6_000);
        popup("GUIDED " + step + " CALL status=1 (sonando)", 0x13,
                CandidatePayloads.call(1, "Llamada " + step), 6_000);
        popup("GUIDED " + step + " CALL status=2 (colgada)", 0x13,
                CandidatePayloads.call(2, "Llamada " + step), 4_000);
        popup("GUIDED " + step + " CALL status=3 (perdida)", 0x13,
                CandidatePayloads.call(3, "Llamada " + step), 5_000);
        popup("GUIDED " + step + " SMS", 0x14,
                CandidatePayloads.sms("Prueba " + step, "SMS de prueba: ñ, acentos áéíóú"), 6_000);
        // 68 F = 20 C: if the display shows 20 the wire unit is Fahrenheit, if it shows 68 it is Celsius
        popup("GUIDED " + step + " WEATHER Granada 68F cond=1 forecast 64/59/55 cond 2/3/4", 0x09,
                CandidatePayloads.weather("Granada", 50, 68, 1, new int[]{64, 59, 55}, new int[]{2, 3, 4}),
                6_000);
    }

    /** All 25 route map frames, built before the guided test touches the display. */
    private volatile ContentGenerator.GeneratedFile[] frameCache;

    private ContentGenerator.GeneratedFile mapFrame(int n) {
        ContentGenerator.GeneratedFile[] cache = frameCache;
        if (cache != null && n < cache.length && cache[n] != null) return cache[n];
        int res = getResources().getIdentifier(String.format(Locale.US, "nav_frame_%02d", n), "raw",
                getPackageName());
        android.graphics.Bitmap source = res == 0 ? null
                : android.graphics.BitmapFactory.decodeResource(getResources(), res);
        if (source == null) throw new IllegalStateException("map frame " + n + " missing");
        try {
            return ContentGenerator.navigationMap(source);
        } finally {
            source.recycle();
        }
    }

    /**
     * Builds every file the guided test will upload (9 test cards + 25 map frames) and logs their sizes. Throws if any
     * cannot be built, so the guided test stops BEFORE opening the navigation task. Sends nothing to the display.
     */
    private java.util.Map<String, ContentGenerator.GeneratedFile> buildGuidedAssets() {
        java.util.Map<String, ContentGenerator.GeneratedFile> cards = new java.util.LinkedHashMap<>();
        cards.put("2dPng", ContentGenerator.labelCard(480, 480, 0xFF1565C0, "2D\nPNG", true, true));
        cards.put("best", ContentGenerator.labelCard(480, 480, 0xFF2E7D32, "MEJOR\nAJUSTE", true, false));
        cards.put("summaryJpg", ContentGenerator.labelCard(480, 480, 0xFF6A1B9A, "RESUMEN\nJPG", true, false));
        cards.put("junctionJpg", ContentGenerator.labelCard(265, 265, 0xFFC62828, "CRUCE\nJPG", false, false));
        cards.put("road", ContentGenerator.labelCard(251, 77, 0xFF37474F, "CALLE ACTUAL", false, true));
        cards.put("nextRoad", ContentGenerator.labelCard(265, 92, 0xFF5D4037, "SIGUIENTE CALLE", false, true));
        cards.put("2dJpg", ContentGenerator.labelCard(480, 480, 0xFF0277BD, "2D\nJPG", true, false));
        cards.put("summaryPng", ContentGenerator.labelCard(480, 480, 0xFF8E24AA, "RESUMEN\nPNG", true, true));
        cards.put("junctionPng", ContentGenerator.labelCard(265, 265, 0xFFD84315, "CRUCE\nPNG", false, true));
        StringBuilder sizes = new StringBuilder();
        for (java.util.Map.Entry<String, ContentGenerator.GeneratedFile> e : cards.entrySet()) {
            sizes.append(' ').append(e.getKey()).append('=').append(e.getValue().data.length);
        }
        log("SELFCHECK cards OK:" + sizes);
        ContentGenerator.GeneratedFile[] frames = new ContentGenerator.GeneratedFile[ReplayRoute.MAP_FRAMES.length];
        frameCache = null;
        int max = 0;
        for (int n = 0; n < frames.length; n++) {
            frames[n] = mapFrame(n);
            max = Math.max(max, frames[n].data.length);
        }
        frameCache = frames;
        log("SELFCHECK frames OK: " + frames.length + " frames, largest " + max + " bytes");
        // payload builders used later must not throw either
        CandidatePayloads.weather("Granada", 50, 68, 1, new int[]{64, 59, 55}, new int[]{2, 3, 4});
        log("SELFCHECK payloads OK");
        return cards;
    }

    /**
     * Full rehearsal of the guided test WITHOUT the bike: runs every step, every command goes through the policy, but
     * nothing is written to Bluetooth (sendCommandDirect returns before the socket). Pages are assumed, waits shortened,
     * no voice. Refuses while the display is connected. Ends with "DRYRUN END sent=N blocked=M".
     */
    /** Another runner to rehearse (the test app): it must set guidedRunning/fullTestRunning while it runs, like the others. */
    private volatile Runnable dryRunner;

    void dryRun(Runnable runner) {
        dryRunner = runner;
        dryRunGuidedTest();
        dryRunner = null;
    }

    public void dryRunSimNav() {
        dryRunSim = true;
        dryRunGuidedTest();
        dryRunSim = false;
    }

    public void dryRunGuidedTest() {
        if (connected) {
            setTransferStatus("Ensayo: desconecta antes la pantalla (el ensayo no se hace con la moto conectada)");
            log("DRYRUN refused: display connected");
            return;
        }
        if (fullTestRunning || navReplayRunning || guidedRunning) {
            setTransferStatus("Ya hay una prueba en marcha");
            return;
        }
        userDisconnected = true; // no automatic reconnection attempts during the rehearsal
        connectionGeneration.incrementAndGet(); // abort a connection attempt that may be retrying
        dryRunBlocked.set(0);
        dryRunSent.set(0);
        dryRun = true;
        log("DRYRUN start " + BuildConfig.VERSION_NAME + " (nothing is written to Bluetooth)");
        Runnable other = dryRunner;
        dryRunner = null;
        if (other != null) other.run();
        else if (dryRunLive) runLiveNav(null, dryPhoneOnly); else if (dryRunSim) runSimNav(); else runGuidedTest10();
        Thread watcher = new Thread(() -> {
            sleep(500);
            long deadline = SystemClock.elapsedRealtime() + 300_000;
            while ((guidedRunning || fullTestRunning) && SystemClock.elapsedRealtime() < deadline) sleep(200);
            dryRun = false;
            String result = "DRYRUN END sent=" + dryRunSent.get() + " blocked=" + dryRunBlocked.get();
            log(result);
            setTransferStatus("Ensayo terminado: " + dryRunSent.get() + " comandos aceptados, "
                    + dryRunBlocked.get() + " bloqueados. Pulsa Conectar para volver a la moto.");
        }, "guided-dryrun");
        watcher.setDaemon(true);
        watcher.start();
    }

    /** "Check the test without the bike": builds everything the guided test needs, sends nothing. */
    public void selfCheckGuidedTest() {
        Thread thread = new Thread(() -> {
            try {
                log("SELFCHECK start " + BuildConfig.VERSION_NAME);
                buildGuidedAssets();
                log("SELFCHECK PASSED");
                setTransferStatus("Comprobación OK: la prueba guiada tiene todo lo que necesita");
            } catch (RuntimeException error) {
                log("SELFCHECK FAILED: " + error);
                setTransferStatus("Comprobación FALLIDA: " + error.getMessage());
            }
        }, "guided-selfcheck");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * One automated run that answers the open questions, with the camera recording. The display has no known
     * "change page" command (the stock app never changes it, it only listens to 0xC1), so the phone asks for each
     * page by voice and waits until the display reports it.
     *  A1/A2: labelled test cards in every image field (2D, best fit, summary, junction, road names; PNG and JPEG)
     *         while the rider visits pages 1-4: which field is drawn on which page and in which format.
     *  B: blue dot moving over one fixed map (X/Y + angle per second) - how the stock app animates position.
     *  C: angle 0/90/180/270 with a fixed dot.  D: new map uploaded over the SAME file id.  E: new map, new ids.
     *  F: maps back to back as fast as possible.  G: distance formats and the stock icon table on page 1.
     */
    public void runGuidedTest() {
        if ((!connected || !framedProtocol) && !dryRun) {
            setTransferStatus("Prueba guiada: conecta primero con el Noodoe");
            return;
        }
        if (fullTestRunning || navReplayRunning || guidedRunning) {
            setTransferStatus("Ya hay una prueba en marcha");
            return;
        }
        fullTestRunning = true;
        guidedRunning = true;
        setNavEnabled(true);
        Thread thread = new Thread(() -> {
            long begun = SystemClock.elapsedRealtime();
            try {
                log("GUIDED TEST start " + BuildConfig.VERSION_NAME);
                say("Empieza la prueba guiada. Te iré diciendo qué página poner con los botones del manillar.");
                java.util.Map<String, ContentGenerator.GeneratedFile> cards = buildGuidedAssets(); // throws before touching the display
                ContentGenerator.GeneratedFile card2dPng = cards.get("2dPng");
                ContentGenerator.GeneratedFile cardBest = cards.get("best");
                ContentGenerator.GeneratedFile cardSummaryJpg = cards.get("summaryJpg");
                ContentGenerator.GeneratedFile cardJunctionJpg = cards.get("junctionJpg");
                ContentGenerator.GeneratedFile cardRoad = cards.get("road");
                ContentGenerator.GeneratedFile cardNextRoad = cards.get("nextRoad");
                ContentGenerator.GeneratedFile card2dJpg = cards.get("2dJpg");
                ContentGenerator.GeneratedFile cardSummaryPng = cards.get("summaryPng");
                ContentGenerator.GeneratedFile cardJunctionPng = cards.get("junctionPng");
                sleep(4_000);

                // R: read-only commands of the stock table that we have never asked (empty payload, like the stock app)
                guidedStep("R", "lecturas de comandos sin probar");
                for (int read : io.opennoodoe.app.protocol.ProductCommandPolicy.PROBE_READS) {
                    if (!guidedRunning) break;
                    final int command = read;
                    onExecutor("read 0x" + Integer.toHexString(read), () -> {
                        String label = String.format(Locale.US, "PROBE_READ 0x%02X", command);
                        byte[] reply = sendAndAwait(command, CommandFrame.READ, new byte[0], 0, label, 2_500);
                        log(label + (reply == null ? " -> no reply"
                                : " -> status=" + status(reply) + " bytes=" + reply.length
                                        + " raw=" + ByteCodec.hex(reply)));
                        return reply != null;
                    }, 6);
                }

                if (!onExecutor("begin", this::startNavigationSessionInternal, 15)) {
                    say("No se pudo abrir la navegación. Fin.");
                    return;
                }

                // A1: every field at once, then visit the four pages
                guidedStep("A1", "tarjetas en todos los campos (2D PNG, resumen JPG, cruce JPG)");
                guidedUpload("A1 2D PNG", card2dPng, 1);
                guidedUpload("A1 best fit", cardBest, 2);
                guidedUpload("A1 summary JPG", cardSummaryJpg, 3);
                guidedUpload("A1 junction JPG", cardJunctionJpg, 4);
                guidedUpload("A1 current road PNG", cardRoad, 5);
                guidedUpload("A1 next road PNG", cardNextRoad, 6);
                Nav a1 = new Nav();
                a1.map2d = 1; a1.best = 2; a1.summary = 3; a1.nextTurn = 4; a1.currentRoad = 5; a1.nextRoad = 6;
                a1.icon = 24; a1.distance = 150;
                guidedSend("GUIDED A1", a1);
                for (int page = 1; page <= 4 && guidedRunning; page++) {
                    waitForPage(page);
                    guidedSend("GUIDED A1 page " + page, a1);
                    hold(6_000);
                }

                // A2: same, swapping the formats of 2D, summary and junction
                guidedStep("A2", "formatos cambiados (2D JPG, resumen PNG, cruce PNG)");
                guidedUpload("A2 2D JPG", card2dJpg, 7);
                guidedUpload("A2 summary PNG", cardSummaryPng, 8);
                guidedUpload("A2 junction PNG", cardJunctionPng, 9);
                Nav a2 = a1.copy();
                a2.map2d = 7; a2.summary = 8; a2.nextTurn = 9;
                guidedSend("GUIDED A2", a2);
                for (int page : new int[]{1, 2, 4}) {
                    if (!guidedRunning) break;
                    waitForPage(page);
                    guidedSend("GUIDED A2 page " + page, a2);
                    hold(6_000);
                }

                // B: fixed map, the position moves (what the stock app does between map regenerations)
                guidedStep("B", "mapa fijo y el punto azul avanzando por la ruta");
                guidedUpload("B map frame 0", mapFrame(0), 10);
                waitForPage(3);
                for (int[] point : ReplayRoute.TRACK_ON_FRAME0) {
                    if (!guidedRunning) break;
                    Nav b = new Nav();
                    int[] next = ReplayRoute.next(point[0]);
                    b.distance = next[0]; b.icon = next[1];
                    b.best = 10; b.bestX = point[1]; b.bestY = point[2]; b.angle = point[3];
                    guidedSend("GUIDED B at=" + point[0] + "m", b);
                    hold(1_000);
                }

                // C: what the angle field does
                guidedStep("C", "ángulo 0, 90, 180 y 270 con el punto quieto");
                for (int angle : new int[]{0, 90, 180, 270}) {
                    if (!guidedRunning) break;
                    Nav c = new Nav();
                    c.best = 10; c.angle = angle;
                    guidedSend("GUIDED C angle=" + angle, c);
                    hold(3_000);
                }

                // D: new image over the same file id
                guidedStep("D", "imagen nueva con el MISMO número de fichero");
                for (int frame : new int[]{4, 8, 12}) {
                    if (!guidedRunning) break;
                    long t0 = SystemClock.elapsedRealtime();
                    long ms = guidedUpload("D frame " + frame + " over id 10", mapFrame(frame), 10);
                    Nav d = new Nav();
                    d.best = 10; d.angle = ReplayRoute.MAP_FRAMES[frame][1];
                    guidedSend("GUIDED D frame=" + frame + " sameId=10 uploadMs=" + ms, d);
                    hold(Math.max(0, 4_000 - (SystemClock.elapsedRealtime() - t0)));
                }

                // E: new image, new file id each time
                guidedStep("E", "imagen nueva con número de fichero nuevo");
                int id = 11;
                for (int frame : new int[]{16, 20, 24}) {
                    if (!guidedRunning) break;
                    long t0 = SystemClock.elapsedRealtime();
                    long ms = guidedUpload("E frame " + frame + " id " + id, mapFrame(frame), id);
                    Nav e = new Nav();
                    e.best = id; e.angle = ReplayRoute.MAP_FRAMES[frame][1];
                    guidedSend("GUIDED E frame=" + frame + " id=" + id + " uploadMs=" + ms, e);
                    id++;
                    hold(Math.max(0, 4_000 - (SystemClock.elapsedRealtime() - t0)));
                }

                // F: how fast can the map be refreshed
                guidedStep("F", "mapas seguidos lo más rápido posible");
                long fStart = SystemClock.elapsedRealtime();
                int fOk = 0;
                for (int frame = 1; frame <= 8 && guidedRunning; frame++) {
                    int fileId = 14 + (frame % 2);
                    long ms = guidedUpload("F frame " + frame, mapFrame(frame), fileId);
                    Nav f = new Nav();
                    f.best = fileId; f.angle = ReplayRoute.MAP_FRAMES[frame][1];
                    int[] next = ReplayRoute.next(ReplayRoute.MAP_FRAMES[frame][0]);
                    f.distance = next[0]; f.icon = next[1];
                    if (ms >= 0 && guidedSend("GUIDED F frame=" + frame + " id=" + fileId + " uploadMs=" + ms, f)) fOk++;
                }
                log("GUIDED F done ok=" + fOk + "/8 totalMs=" + (SystemClock.elapsedRealtime() - fStart));
                hold(2_000);

                // H: POI (0x06) and group members (0x07) over the map, page 3. Stock layouts, positions in screen pixels.
                guidedStep("H", "puntos de interés y compañeros de grupo sobre el mapa");
                waitForPage(3);
                Nav h = new Nav();
                h.best = 14 + (8 % 2); h.angle = ReplayRoute.MAP_FRAMES[8][1];
                guidedSend("GUIDED H map", h);
                String[] poiNames = {"", "KYMCO", "TIENDA", "GASOLINERA", "CASA", "OFICINA", "AMIGO",
                        "ESPECIAL1", "ESPECIAL2", "ESPECIAL3"};
                for (int type = 1; type <= 9 && guidedRunning; type++) {
                    double a = Math.toRadians(type * 40);
                    int x = 240 + (int) Math.round(120 * Math.cos(a));
                    int y = 240 + (int) Math.round(120 * Math.sin(a));
                    java.io.ByteArrayOutputStream poi = new java.io.ByteArrayOutputStream();
                    poi.write(type);
                    poi.write(x & 0xFF); poi.write(x >>> 8);
                    poi.write(y & 0xFF); poi.write(y >>> 8);
                    int place = 1000 + type; // the stock app requires a place id for types 1..3
                    for (int i = 0; i < 4; i++) poi.write((place >>> (8 * i)) & 0xFF);
                    byte[] payload = poi.toByteArray();
                    final String label = "GUIDED H POI type=" + type + " (" + poiNames[type] + ") at " + x + "," + y;
                    onExecutor(label, () -> sendCommandDirect(0x06, CommandFrame.NOTIFY, payload, 0, label), 8);
                    hold(1_500);
                }
                hold(3_000);
                for (int member = 1; member <= 3 && guidedRunning; member++) {
                    int x = 240 + (member - 2) * 70, y = 330;
                    byte[] payload = {(byte) member, 0, (byte) x, (byte) (x >>> 8), (byte) y, (byte) (y >>> 8)};
                    final String label = "GUIDED H GROUP member=" + member + " at " + x + "," + y;
                    onExecutor(label, () -> sendCommandDirect(0x07, CommandFrame.NOTIFY, payload, 0, label), 8);
                    hold(1_500);
                }
                hold(4_000);

                // G: distance formats and the stock icon table, page 1
                guidedStep("G", "distancias e iconos en la página 1");
                waitForPage(1);
                for (int distance : new int[]{30, 450, 950, 1500, 12000}) {
                    if (!guidedRunning) break;
                    Nav g = new Nav();
                    g.distance = distance; g.icon = ReplayRoute.ICON_STRAIGHT_FAR;
                    guidedSend("GUIDED G distance=" + distance, g);
                    hold(2_500);
                }
                int[] icons = {1, 2, 13, 15, 17, 19, 21, 22, 23, 24, 25, 26, 27, 28, 30, 32, 34, 35, 40, 42,
                        59, 60, 61, 62, 101, 102, 103, 104, 105, 106, 107, 108};
                for (int icon : icons) {
                    if (!guidedRunning) break;
                    Nav g = new Nav();
                    g.distance = 200; g.icon = icon;
                    guidedSend("GUIDED G icon=" + icon, g);
                    hold(2_000);
                }

                // G2: the other 0x08 fields (speed limit / camera = base for DGT radar warnings), page 1
                guidedStep("G2", "límite de velocidad, radar, modo noche y demás campos");
                Object[][] extras = {
                        {"limit 50 km/h", 50, 0, false, 0, false, false, 0xFF, 1},
                        {"limit 120 km/h", 120, 0, false, 0, false, false, 0xFF, 1},
                        {"limit 50 mph (unit 1)", 50, 1, false, 0, false, false, 0xFF, 1},
                        {"camera at 300 m, limit 50", 50, 0, true, 300, false, false, 0xFF, 1},
                        {"camera at 80 m, limit 50", 50, 0, true, 80, false, false, 0xFF, 1},
                        {"camera at 300 m, no limit", 0, 0, true, 300, false, false, 0xFF, 1},
                        {"night mode", 0, 0, false, 0, true, false, 0xFF, 1},
                        {"left driving", 0, 0, false, 0, false, true, 0xFF, 1},
                        {"icon after turn = 22 (left near)", 0, 0, false, 0, false, false, 22, 1},
                        {"icon after turn = 34 (straight far)", 0, 0, false, 0, false, false, 34, 1},
                        {"blocks = 3", 0, 0, false, 0, false, false, 0xFF, 3},
                        {"blocks = 0", 0, 0, false, 0, false, false, 0xFF, 0},
                };
                for (Object[] extra : extras) {
                    if (!guidedRunning) break;
                    Nav g2 = new Nav();
                    g2.distance = 180; g2.icon = 24;
                    g2.speedLimit = (Integer) extra[1]; g2.speedUnit = (Integer) extra[2];
                    g2.nearCamera = (Boolean) extra[3]; g2.cameraDistance = (Integer) extra[4];
                    g2.night = (Boolean) extra[5]; g2.leftDriving = (Boolean) extra[6];
                    g2.iconAfterTurn = (Integer) extra[7]; g2.blocks = (Integer) extra[8];
                    guidedSend("GUIDED G2 " + extra[0], g2);
                    hold(3_500);
                }

                // P: pop-ups while navigating (does a call/notification cover the arrow?), page 1
                guidedStep("P", "avisos durante la navegación");
                Nav base = new Nav();
                base.distance = 400; base.icon = 24;
                guidedSend("GUIDED P base arrow", base);
                hold(1_500);
                runPopups("P");

                // close the navigation and repeat the pop-ups on the normal screen
                guidedStep("Q", "cierro la navegación y repito los avisos en la pantalla normal");
                say("Cierro la navegación. Deja la pantalla como quede.");
                onExecutor("close navigation", () -> {
                    resetNavigationSessionInternal("guided step Q");
                    return true;
                }, 15);
                hold(5_000);
                runPopups("Q");

                say("Fin de la prueba.");
                hold(3_000);
            } catch (RuntimeException error) {
                log("GUIDED TEST error: " + error);
                say("Error en la prueba. Cierro.");
            } finally {
                guidedRunning = false;
                log("GUIDED TEST closing navigation after " + (SystemClock.elapsedRealtime() - begun) + " ms");
                closeNavTest();
                sleep(4_000);
                setNavEnabled(false);
                fullTestRunning = false;
                log("GUIDED TEST end");
                say("Prueba terminada. Pulsa compartir sesión.");
            }
        }, "guided-test");
        thread.setDaemon(true);
        thread.start();
    }

    boolean guidedDelete(String what, int fileId) {
        return onExecutor("delete " + what, () -> {
            byte[] payload = FileTransferPayloads.controlByFileId(navigationTaskId, FileTransferPayloads.DELETE,
                    nextNavigationTransferId(), fileId, 0, 0);
            byte[] reply = sendAndAwait(0x0B, CommandFrame.WRITE, payload, 0, "FILE DELETE id " + fileId, 6_000);
            log("GUIDED_DELETE " + what + " id=" + fileId + " -> "
                    + (reply == null ? "no reply" : "status=" + status(reply)));
            return replyStatusOk(reply);
        }, 12);
    }

    /**
     * lite10: only the open questions of 24-nov. M: refresh the map by DELETE + upload over the same id (the stock way)
     * and stream 25 frames on page 3; 2D: real map + moving dot on page 4, then POI/group over it; I: untested icons.
     */
    public void runGuidedTest10() {
        if ((!connected || !framedProtocol) && !dryRun) {
            setTransferStatus("Prueba guiada: conecta primero con el Noodoe");
            return;
        }
        if (fullTestRunning || navReplayRunning || guidedRunning) {
            setTransferStatus("Ya hay una prueba en marcha");
            return;
        }
        fullTestRunning = true;
        guidedRunning = true;
        setNavEnabled(true);
        Thread thread = new Thread(() -> {
            long begun = SystemClock.elapsedRealtime();
            try {
                log("GUIDED10 start " + BuildConfig.VERSION_NAME);
                say("Empieza la prueba. Cuando la pantalla pregunte si quieres iniciar la navegación, elige Sí con los botones.");
                buildGuidedAssets(); // frames; throws before touching the display
                sleep(3_000);
                if (!onExecutor("begin", this::startNavigationSessionInternal, 28)) {
                    say("No se pudo abrir la navegación. Fin.");
                    return;
                }

                // M: map refresh by DELETE + upload over the same id, page 3
                guidedStep("M", "refrescar el mapa borrando el fichero y subiendo encima");
                waitForPage(3);
                long ms = guidedUpload("M frame 0 id 1", mapFrame(0), 1);
                Nav m = new Nav(); m.best = 1; m.distance = 300; m.icon = 24;
                guidedSend("GUIDED M first map", m);
                hold(3_000);
                boolean deleted = guidedDelete("M id 1", 1);
                log("GUIDED M delete ok=" + deleted);
                for (int n = 1; n < ReplayRoute.MAP_FRAMES.length && guidedRunning; n++) {
                    long t0 = SystemClock.elapsedRealtime();
                    int id = 1 + (n % 2);
                    if (n > 2) guidedDelete("M frame " + n + " id " + id, id);
                    long up = guidedUpload("M frame " + n + " id " + id, mapFrame(n), id);
                    Nav f = new Nav(); f.best = id; f.angle = ReplayRoute.MAP_FRAMES[n][1];
                    int[] next = ReplayRoute.next(ReplayRoute.MAP_FRAMES[n][0]);
                    f.distance = next[0]; f.icon = next[1];
                    guidedSend("GUIDED M frame=" + n + " id=" + id + " uploadMs=" + up, f);
                    hold(Math.max(0, 3_000 - (SystemClock.elapsedRealtime() - t0)));
                }

                // 2D: real map on page 4 with the dot moving, then POI and group members over it
                guidedStep("2D", "mapa 2D real en la página 4 con el punto en movimiento");
                guidedUpload("2D frame 0 id 40", mapFrame(0), 40);
                waitForPage(4);
                for (int[] point : ReplayRoute.TRACK_ON_FRAME0) {
                    if (!guidedRunning) break;
                    Nav d = new Nav(); d.map2d = 40; d.x2d = point[1]; d.y2d = point[2];
                    int[] next = ReplayRoute.next(point[0]);
                    d.distance = next[0]; d.icon = next[1];
                    guidedSend("GUIDED 2D at=" + point[0] + "m", d);
                    hold(1_000);
                }
                Nav still = new Nav(); still.map2d = 40; still.distance = 300; still.icon = 24;
                guidedSend("GUIDED 2D hold", still);
                String[] poiNames = {"", "KYMCO", "TIENDA", "GASOLINERA", "CASA", "OFICINA", "AMIGO",
                        "ESPECIAL1", "ESPECIAL2", "ESPECIAL3"};
                for (int type = 1; type <= 9 && guidedRunning; type++) {
                    double a = Math.toRadians(type * 40);
                    int x = 240 + (int) Math.round(120 * Math.cos(a));
                    int y = 240 + (int) Math.round(120 * Math.sin(a));
                    java.io.ByteArrayOutputStream poi = new java.io.ByteArrayOutputStream();
                    poi.write(type);
                    poi.write(x & 0xFF); poi.write(x >>> 8);
                    poi.write(y & 0xFF); poi.write(y >>> 8);
                    int place = 1000 + type;
                    for (int i = 0; i < 4; i++) poi.write((place >>> (8 * i)) & 0xFF);
                    byte[] payload = poi.toByteArray();
                    final String label = "GUIDED 2D POI type=" + type + " (" + poiNames[type] + ") at " + x + "," + y;
                    onExecutor(label, () -> sendCommandDirect(0x06, CommandFrame.NOTIFY, payload, 0, label), 8);
                    hold(1_500);
                }
                for (int member = 1; member <= 3 && guidedRunning; member++) {
                    int x = 240 + (member - 2) * 70, y = 330;
                    byte[] payload = {(byte) member, 0, (byte) x, (byte) (x >>> 8), (byte) y, (byte) (y >>> 8)};
                    final String label = "GUIDED 2D GROUP member=" + member + " at " + x + "," + y;
                    onExecutor(label, () -> sendCommandDirect(0x07, CommandFrame.NOTIFY, payload, 0, label), 8);
                    hold(1_500);
                }
                hold(3_000);

                // I: icons not seen yet, page 1
                guidedStep("I", "iconos que faltan, página 1");
                waitForPage(1);
                java.util.List<Integer> icons = new java.util.ArrayList<>();
                int[] singles = {0, 14, 16, 18, 20, 29, 31, 33, 41, 43};
                for (int v : singles) icons.add(v);
                for (int v = 3; v <= 12; v++) icons.add(v);
                for (int v = 36; v <= 39; v++) icons.add(v);
                for (int v = 44; v <= 58; v++) icons.add(v);
                for (int v = 63; v <= 70; v++) icons.add(v);
                for (int v = 109; v <= 112; v++) icons.add(v);
                for (int icon : icons) {
                    if (!guidedRunning) break;
                    Nav g = new Nav(); g.distance = 200; g.icon = icon;
                    guidedSend("GUIDED I icon=" + icon, g);
                    hold(1_800);
                }
                say("Fin de la prueba.");
                hold(3_000);
            } catch (RuntimeException error) {
                log("GUIDED10 error: " + error);
                say("Error en la prueba. Cierro.");
            } finally {
                guidedRunning = false;
                log("GUIDED10 closing navigation after " + (SystemClock.elapsedRealtime() - begun) + " ms");
                closeNavTest();
                sleep(4_000);
                setNavEnabled(false);
                fullTestRunning = false;
                log("GUIDED TEST end");
                say("Prueba terminada. Pulsa compartir sesión.");
            }
        }, "guided-test10");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Step 1 of the real navigation (simulated GPS): follows the test route at a fixed speed, renders a heading-up map
     * on the phone, keeps it on the display by ping-pong between file ids 1 and 2 (upload the new image to the other id,
     * point 0x08 at it, then DELETE the old one) and moves the blue dot with X/Y in between. A new image is made when the
     * dot gets more than 130 px from the centre, the heading changes more than 30 degrees or the image is 15 s old.
     * Each second it sends 0x08: distance and icon of the next turn, the map in "best fit" (p3) and "2D" (p4).
     */
    /** Maps with roads are ~2x heavier: JPEG search starts at 50, new images every 3 s (upload ~0.6 s per 40 KB). */
    private static final boolean SIM_P1_JUNCTION = true; // page 1: PNG junction picture + street strips (JPEG draws wrong on the display, 30-nov)
    private static final int SIM_JPEG_QUALITY = 50, SIM_REGEN_SECONDS = 3, SIM_LAPS = 4;

    /** The banner at the bottom (arrow, distance, street, total distance and time) is the layout chosen on 30-nov; false brings back the old box at the top right. */
    private volatile boolean simBanner = true;

    public void runSimNav() {
        if ((!connected || !framedProtocol) && !dryRun) {
            setTransferStatus("Navegación simulada: conecta primero con el Noodoe");
            return;
        }
        if (fullTestRunning || navReplayRunning || guidedRunning) {
            setTransferStatus("Ya hay una prueba en marcha");
            return;
        }
        fullTestRunning = true;
        guidedRunning = true;
        setNavEnabled(true);
        final boolean banner = simBanner;
        Thread thread = new Thread(() -> {
            long begun = SystemClock.elapsedRealtime();
            android.os.PowerManager.WakeLock wake = acquireRunLock();
            try {
                log("SIM start " + BuildConfig.VERSION_NAME + (banner ? " layout=B bottom banner" : " layout=A top box"));
                // lite22 scenario: the route (sim2_route), the wrong street the rider takes (sim2_dev) and the recalculated route (sim2_re)
                final NavMap.Route baseFull, devPath, reRoute;
                try (java.io.InputStream in = openRehearsalRaw("sim2_route")) {
                    baseFull = NavMap.Route.parse(new String(readAll(in), StandardCharsets.UTF_8));
                }
                try (java.io.InputStream in = openRehearsalRaw("sim2_dev")) {
                    devPath = NavMap.Route.parseAt(new String(readAll(in), StandardCharsets.UTF_8), baseFull.lat0, baseFull.lon0);
                }
                try (java.io.InputStream in = openRehearsalRaw("sim2_re")) {
                    reRoute = NavMap.Route.parseAt(new String(readAll(in), StandardCharsets.UTF_8), baseFull.lat0, baseFull.lon0);
                }
                final NavMap.Route route0 = baseFull.slice(SimScenario.START, baseFull.total);
                final NavMap.Route drive0 = baseFull.slice(SimScenario.START, SimScenario.DEV_AT).concat(devPath);
                final int[][] turns0 = SimScenario.routeTurns(), turns1 = SimScenario.rerouteTurns();
                NavMap.Route route = route0, drive = drive0; // route = what is planned and drawn; drive = where the rider really goes
                int[][] turns = turns0;
                int lapTotal = (int) route.total;
                log(String.format(Locale.US, "SIM route points=%d length=%.0f m, wrong street %.0f m, new route %.0f m", route0.e.length, route0.total, devPath.total, reRoute.total));
                NavMap.Roads roads = null;
                try (java.io.InputStream in = getResources().openRawResource(R.raw.roads_granada)) {
                    roads = NavMap.Roads.parse(readAll(in), baseFull.lat0, baseFull.lon0);
                    log("SIM roads ways=" + roads.wayCount() + " points=" + roads.e.length);
                } catch (RuntimeException | java.io.IOException error) {
                    log("SIM roads not loaded: " + error);
                }
                final NavMap.Roads roadData = roads;
                say("Navegación simulada. Cuando la pantalla pregunte si quieres iniciar la navegación, elige Sí con los botones.");
                if (!onExecutor("begin", this::startNavigationSessionInternal, 28)) {
                    say("No se pudo abrir la navegación. Fin.");
                    return;
                }
                final double speed = 12; // m/s = 43 km/h
                java.io.File previews = new java.io.File(getExternalFilesDir(null), "navprev");
                previews.mkdirs();
                NavMap.View view = null;
                int curId = 0, curOv = 0, curSum = 0, sumTick = -99, sumsSaved = 0, sumCount = 0, regenTick = 0, regens = 0, failures = 0, tick = 0, previewsSaved = 0;
                NavMap.View ovView = null;
                int curJ = 0, curC = 0, curN = 0, juncKey = -1, announced = 0, announcedIdx = -1, roundPreviews = 0, juncPreviews = 0;
                int stopLeft = 0; boolean stopDone = false; double curSpeed = speed; long lastTickMs = 0;
                boolean relink = false, dryCutDone = false;
                int phase = 0, offTicks = 0, tickBase = 0, routeGen = 0; // phase 0 on the route, 1 route lost (recalculating), 2 on the new route
                double sp = 0; // progress along the planned route (projection of the position)
                String curName = null, nextName = null;
                long skipMask = 0;
                String lastStreet = null;
                double s = 0;
                for (int lap = 1; lap <= SIM_LAPS && guidedRunning; lap++) {
                say(lap == 1 ? "Vuelta 1 de " + SIM_LAPS + ", página 1." : "Vuelta " + lap + " de " + SIM_LAPS + ". Cambia a la página " + lap + ".");
                final Nav waiting = new Nav();
                waiting.distance = lapTotal; waiting.icon = ReplayRoute.ICON_STRAIGHT_NEAR; waiting.blocks = 0;
                if (curId != 0) { waiting.best = curId; waiting.map2d = curOv; waiting.summary = curSum; }
                if (!waitForPage(lap, lap > 1 && curId != 0 ? () -> guidedSend("SIM waiting for page", waiting) : null)) log("SIM lap " + lap + " page not confirmed");
                log("SIM lap " + lap + " start page=" + navPage);
                route = route0; drive = drive0; turns = turns0; lapTotal = (int) route.total;
                phase = 0; offTicks = 0; tickBase = 0; routeGen = 0; sp = 0; curName = null; nextName = null;
                stopLeft = 0; stopDone = false; curSpeed = speed;
                s = 0; tick = 0; regenTick = 0; sumTick = -99; view = null; ovView = null;
                announced = 0; announcedIdx = -1; skipMask = 0; juncKey = -1;
                long start = SystemClock.elapsedRealtime();
                lastTickMs = start;
                while (guidedRunning) {
                    if (dryRun && dryLinkCut && !dryCutDone && lap == 2 && tick == 25) { dryCutDone = true; relink = true; }
                    if (relink) {
                        relink = false;
                        if (!recoverLink(lap, "navigation sends failed")) { guidedRunning = false; break; }
                        // the display forgot the files: start the images again from the current position (s is kept)
                        curId = 0; curOv = 0; curSum = 0; curJ = 0; curC = 0; curN = 0; curName = null; nextName = null;
                        view = null; ovView = null; sumTick = -99; juncKey = -1; failures = 0;
                        lastTickMs = SystemClock.elapsedRealtime();
                        continue;
                    }
                    long tickStart = SystemClock.elapsedRealtime();
                    // distance driven: integrated, so the rider can stop (red light) and set off again
                    s += tick == tickBase ? 0 : curSpeed * (dryRun ? 1.0 : (tickStart - lastTickMs) / 1000.0);
                    lastTickMs = tickStart;
                    if (s >= drive.total || (phase == 1 && s >= SimScenario.REROUTE_AT)) {
                        if (phase == 2) break;
                        // end of the wrong street: the new route is ready (computed beforehand) and goes out at once
                        log(String.format(Locale.US, "SIM REROUTE new route sent: %d points, %.0f m, phase was %d", reRoute.e.length, reRoute.total, phase));
                        say("Ruta recalculada.");
                        route = reRoute; drive = reRoute; turns = turns1; lapTotal = (int) route.total;
                        phase = 2; s = 0; sp = 0; tickBase = tick; start = tickStart; view = null; ovView = null; stopDone = false;
                        announced = 0; announcedIdx = -1; skipMask = 0; juncKey = -1; offTicks = 0; routeGen++; regenTick = tick;
                    }
                    // red light: stopped for STOP_SECONDS on the new route, the 0x08 keeps going every second with nothing moving
                    if (stopLeft > 0) {
                        if (--stopLeft == 0) { curSpeed = speed; say("Verde. Arrancamos."); log("SIM STOP end s=" + (int) s); }
                    } else if (!stopDone && phase == 2 && s >= SimScenario.STOP_AT) {
                        stopDone = true; stopLeft = SimScenario.STOP_SECONDS; curSpeed = 0;
                        say("Semáforo en rojo. Parada de " + SimScenario.STOP_SECONDS + " segundos.");
                        log("SIM STOP start s=" + (int) s + " for " + SimScenario.STOP_SECONDS + " s");
                    }
                    double[] pos = drive.pointAt(s);
                    double heading = drive.bearingAt(s);
                    if (phase < 2) {
                        double[] pr = route.project(pos[0], pos[1], sp);
                        if (pr[1] <= SimScenario.OFF_METERS) { sp = pr[0]; offTicks = 0; } else offTicks++;
                        if (phase == 0 && offTicks >= SimScenario.OFF_TICKS) {
                            phase = 1;
                            log(String.format(Locale.US, "SIM REROUTE route lost: %.0f m from the route at progress %.0f m; recalculating", pr[1], sp));
                            say("Te has salido de la ruta. Recalculando.");
                            regenTick = tick - SIM_REGEN_SECONDS; // draw the map at the real position at once
                        }
                    } else {
                        sp = s;
                    }
                    final boolean lost = phase == 1; // route lost: keep drawing where the rider really is, say "Recalculando…", no manoeuvre
                    float[] px = view == null ? null : view.toPx(pos[0], pos[1]);
                    float[] pxOv = ovView == null ? null : ovView.toPx(pos[0], pos[1]);
                    boolean regen = view == null || (stopLeft == 0 && (false
                            || Math.hypot(px[0] - NavMap.CENTER, px[1] - NavMap.CENTER) > 130
                            || Math.hypot(pxOv[0] - NavMap.CENTER, pxOv[1] - NavMap.CENTER) > 130
                            || NavMap.angleDiff(heading, view.heading) > 30
                            || tick - regenTick >= SIM_REGEN_SECONDS));
                    int oldId = 0, oldOv = 0, oldSum = 0;
                    long upMs = 0;
                    if (regen) {
                        // p3 "best fit": detail, heading up. p4 "2D": the same view 2.3x wider (heading up). Both carry the manoeuvre box. Each has its own pair of ids.
                        NavMap.View fresh = new NavMap.View(pos[0], pos[1], heading, NavMap.MPP);
                        NavMap.View freshOv = new NavMap.View(pos[0], pos[1], heading, NavMap.MPP_OVERVIEW);
                        int[] nxt = ReplayRoute.nextFull(turns, lapTotal, (int) sp);
                        String street = roadData != null ? roadData.streetAt(pos[0], pos[1], heading) : null;
                        if (street != null || lost) lastStreet = street;
                        double left = route.total - sp;
                        String trip = NavMap.formatDistance(left) + " · " + NavMap.minutesLeft(left, speed) + " min";
                        android.graphics.Bitmap bmp = NavMap.render(route, roadData, sp, fresh, turns, 100, 450, lost ? NavMap.ICON_RECALC : nxt[1], nxt[0], nxt[2], false, banner, lastStreet, lost ? null : trip);
                        android.graphics.Bitmap bmpOv = NavMap.render(route, roadData, sp, freshOv, turns, 50, 250, lost ? NavMap.ICON_RECALC : nxt[1], nxt[0], nxt[2], true, banner, lastStreet, lost ? null : trip);
                        boolean roundPreview = NavMap.shape(nxt[1])[0] == 3 && roundPreviews < 3;
                        if (roundPreview) roundPreviews++;
                        if ((previewsSaved < 10 && regens % 3 == 0) || roundPreview || lost) {
                            for (Object[] pv : new Object[][]{{bmp, "sim"}, {bmpOv, "ov"}}) {
                                try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(previews,
                                        String.format(Locale.US, "%s_%03d%s.png", pv[1], regens, lost ? "L" : roundPreview ? "r" : "")))) {
                                    ((android.graphics.Bitmap) pv[0]).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                                } catch (java.io.IOException ignored) {
                                    // preview only
                                }
                            }
                            previewsSaved++;
                        }
                        ContentGenerator.GeneratedFile file = ContentGenerator.navigationMap(bmp, SIM_JPEG_QUALITY);
                        ContentGenerator.GeneratedFile fileOv = ContentGenerator.navigationMap(bmpOv, SIM_JPEG_QUALITY);
                        bmp.recycle();
                        bmpOv.recycle();
                        int newId = curId == 1 ? 2 : 1, newOv = curOv == 3 ? 4 : 3;
                        upMs = guidedUpload("SIM map s=" + (int) s + " id " + newId, file, newId);
                        if (upMs < 0) { // an id that was not freed (or a lost ACK): let the display settle, delete it and try once more
                            sleepSim(1500);
                            guidedDelete("SIM retry id " + newId, newId);
                            upMs = guidedUpload("SIM map retry id " + newId, file, newId);
                        }
                        long upOv = upMs < 0 ? -1 : guidedUpload("SIM overview s=" + (int) s + " id " + newOv, fileOv, newOv);
                        if (upOv < 0 && upMs >= 0) {
                            sleepSim(1500);
                            guidedDelete("SIM retry id " + newOv, newOv);
                            upOv = guidedUpload("SIM overview retry id " + newOv, fileOv, newOv);
                        }
                        if ((upMs < 0 || upOv < 0) && !dryRun && !connected) { relink = true; continue; }
                        if (upMs < 0 || upOv < 0) {
                            if (++failures >= 3) {
                                log("SIM aborted: 3 failed uploads");
                                guidedRunning = false;
                                break;
                            }
                        } else {
                            failures = 0; // consecutive failures only
                            oldId = curId; curId = newId;
                            oldOv = curOv; curOv = newOv;
                            view = fresh; ovView = freshOv;
                            px = new float[]{NavMap.CENTER, NavMap.CENTER};
                            regenTick = tick;
                            regens++;
                            upMs += upOv;
                        }
                    }
                    // page 2 "summary" card, refreshed every 5 s (ids 5/6)
                    if (curId != 0 && !lost && tick - sumTick >= 5) {
                        double remaining = route.total - sp;
                        int minutes = NavMap.minutesLeft(remaining, speed);
                        java.util.Calendar eta = java.util.Calendar.getInstance();
                        eta.add(java.util.Calendar.SECOND, (int) Math.round(remaining / Math.max(3.0, speed)));
                        String arrival = String.format(Locale.US, "%02d:%02d", eta.get(java.util.Calendar.HOUR_OF_DAY),
                                eta.get(java.util.Calendar.MINUTE));
                        int[] nn = ReplayRoute.nextFull(turns, lapTotal, (int) sp);
                        android.graphics.Bitmap sb = NavMap.renderSummary(remaining, route.total, arrival, minutes,
                                "Siguiente giro en " + NavMap.formatDistance(nn[0]), nn[1], nn[0], nn[2], lastStreet);
                        if (sumsSaved < 4 && sumCount % 6 == 0) {
                            try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(previews,
                                    String.format(Locale.US, "sum_%03d.png", sumCount)))) {
                                sb.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                                sumsSaved++;
                            } catch (java.io.IOException ignored) {
                                // preview only
                            }
                        }
                        ContentGenerator.GeneratedFile fileSum = ContentGenerator.navigationMap(sb, SIM_JPEG_QUALITY);
                        sb.recycle();
                        int newSum = curSum == 5 ? 6 : 5;
                        long upSum = guidedUpload("SIM summary s=" + (int) s + " id " + newSum, fileSum, newSum);
                        if (upSum < 0) {
                            guidedDelete("SIM retry summary id " + newSum, newSum);
                            upSum = guidedUpload("SIM summary retry id " + newSum, fileSum, newSum);
                        }
                        if (upSum >= 0) {
                            oldSum = curSum; curSum = newSum; sumTick = tick; sumCount++;
                        } else if (++failures >= 5) {
                            log("SIM aborted: summary uploads failed");
                            guidedRunning = false;
                            break;
                        }
                    }
                    int oldJ = 0, oldC = 0, oldN = 0;
                    if (lost) { // no junction picture or street strips while the route is lost: the display shows "Redirigiendo..."
                        if (curJ != 0) { oldJ = curJ; curJ = 0; juncKey = -1; }
                        if (curC != 0) { oldC = curC; curC = 0; curName = null; }
                        if (curN != 0) { oldN = curN; curN = 0; nextName = null; }
                    } else if (curId != 0 && SIM_P1_JUNCTION) {
                        // page 1: PNG picture of the junction (@7) + current street (@9) and next street (@11) as transparent PNG strips
                        int[] nj = ReplayRoute.nextFull(turns, lapTotal, (int) sp);
                        boolean show = nj[3] < turns.length && nj[0] <= 500;
                        int key = routeGen * 100 + nj[3];
                        if (show && juncKey != key) {
                            boolean rb = NavMap.shape(nj[1])[0] == 3;
                            android.graphics.Bitmap jb = rb ? NavMap.renderJunctionTransparent(nj[2], SimScenario.armsFor(nj[2])) : NavMap.renderJunctionTurn(nj[1]);
                            if (juncPreviews < 8) {
                                juncPreviews++;
                                try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(previews,
                                        String.format(Locale.US, "junc_%d_%d.png", routeGen, nj[3])))) {
                                    jb.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                                } catch (java.io.IOException ignored) {
                                    // preview only
                                }
                            }
                            ContentGenerator.GeneratedFile fj = ContentGenerator.plainPng(jb);
                            jb.recycle();
                            int newJ = curJ == 7 ? 8 : 7;
                            long upJ = guidedUpload("SIM junction s=" + (int) sp + " icon " + nj[1] + " exit " + nj[2] + " id " + newJ, fj, newJ);
                            if (upJ >= 0) { oldJ = curJ; curJ = newJ; juncKey = key; nextName = null; }
                        } else if (!show && curJ != 0) {
                            oldJ = curJ; curJ = 0; juncKey = -1;
                        }
                        if (curJ != 0 && roadData != null) {
                            double st = turns[nj[3]][0] + 40;
                            double[] after = route.pointAt(st);
                            String nn = roadData.streetAt(after[0], after[1], route.bearingAt(st));
                            if (nn != null && !nn.equals(nextName)) {
                                android.graphics.Bitmap sb2 = NavMap.renderRoadStrip(265, 92, nn, true);
                                ContentGenerator.GeneratedFile f2 = ContentGenerator.plainPng(sb2);
                                sb2.recycle();
                                int newN = curN == 11 ? 12 : 11;
                                if (guidedUpload("SIM next street id " + newN + " " + nn, f2, newN) >= 0) { oldN = curN; curN = newN; nextName = nn; }
                            }
                            if (lastStreet != null && !lastStreet.equals(curName)) {
                                android.graphics.Bitmap sb3 = NavMap.renderRoadStrip(251, 77, lastStreet, true);
                                ContentGenerator.GeneratedFile f3 = ContentGenerator.plainPng(sb3);
                                sb3.recycle();
                                int newC = curC == 9 ? 10 : 9;
                                if (guidedUpload("SIM current street id " + newC + " " + lastStreet, f3, newC) >= 0) { oldC = curC; curC = newC; curName = lastStreet; }
                            }
                        } else if (curJ == 0) {
                            if (curC != 0) { oldC = curC; curC = 0; curName = null; }
                            if (curN != 0) { oldN = curN; curN = 0; nextName = null; }
                        }
                    }
                    if (curId != 0 && px != null) {
                        int[] next = ReplayRoute.nextFull(turns, lapTotal, (int) sp);
                        Nav n = new Nav();
                        n.distance = lost ? 0 : next[0]; n.icon = lost ? 101 : next[1];
                        // roundabout exit number: the display shows "blocks" at the left of the icon (verified); own junction picture drew wrong colours (29-nov)
                        n.blocks = !lost && NavMap.shape(next[1])[0] == 3 && next[0] <= 500 ? next[2] : 0;
                        int bx = Math.round(px[0]), by = Math.round(px[1]);
                        if (Math.hypot(bx - 240, by - 240) > 205) { bx = 240; by = 240; }
                        float[] po = ovView.toPx(pos[0], pos[1]);
                        int ox = Math.round(po[0]), oy = Math.round(po[1]);
                        if (Math.hypot(ox - 240, oy - 240) > 205) { ox = 240; oy = 240; }
                        n.best = curId; n.bestX = bx; n.bestY = by;
                        n.map2d = curOv; n.x2d = ox; n.y2d = oy;
                        n.summary = curSum;
                        n.nextTurn = curJ; n.currentRoad = curC; n.nextRoad = curN;
                        boolean ok = guidedSend("SIM s=" + (int) s + " rem=" + next[0] + " icon=" + next[1], n);
                        if (!ok && !dryRun && !connected) { relink = true; continue; }
                        if (!ok && !dryRun && ++failures >= 5) {
                            log("SIM aborted: failed 0x08 sends");
                            guidedRunning = false;
                            break;
                        }
                        if (regen && upMs >= 0) {
                            log(String.format(Locale.US, "SIM_REGEN #%d s=%.0f heading=%.0f ids=%d/%d uploadsMs=%d",
                                    regens, s, heading, curId, curOv, upMs));
                        }
                        setTransferStatus(String.format(Locale.US, "Simulación: %d de %d m, siguiente giro en %d m",
                                (int) sp, (int) route.total, next[0]));
                        // spoken instruction: 500 m, 150 m and 30 m before each manoeuvre
                        if (!lost && announcedIdx != next[3]) { announcedIdx = next[3]; announced = ((skipMask >> next[3]) & 1L) != 0 ? 7 : 0; }
                        int pick = lost ? -1 : NavVoice.pick(next[0], announced);
                        if (pick >= 0) {
                            announced |= 1 << pick;
                            int idx = next[3];
                            java.util.List<int[]> follow = new java.util.ArrayList<>();
                            for (int j = idx + 1; j < turns.length && follow.size() < 2
                                    && turns[j][0] - turns[j - 1][0] < 150; j++) {
                                follow.add(new int[]{turns[j][1], turns[j][3]});
                                skipMask |= 1L << j; // announced inside this phrase: no own announcement later
                            }
                            say(NavVoice.phraseChain(next[1], next[2], NavVoice.THRESHOLDS[pick], follow.toArray(new int[0][])));
                        }
                    }
                    if (oldJ != 0) guidedDelete("SIM old junction id " + oldJ, oldJ);
                    if (oldC != 0) guidedDelete("SIM old current street id " + oldC, oldC);
                    if (oldN != 0) guidedDelete("SIM old next street id " + oldN, oldN);
                    if (oldId != 0) guidedDelete("SIM old id " + oldId, oldId);
                    if (oldOv != 0) guidedDelete("SIM old overview id " + oldOv, oldOv);
                    if (oldSum != 0) guidedDelete("SIM old summary id " + oldSum, oldSum);
                    tick++;
                    if (dryRun) sleep(30);
                    else {
                        long wait = 1000 - (SystemClock.elapsedRealtime() - tickStart);
                        if (wait > 0) sleep(wait);
                    }
                }
                if (guidedRunning && curId != 0) {
                    log("SIM lap " + lap + " end regens=" + regens);
                    if (lap == SIM_LAPS) { // icon 104 "navigation finished" only at the very end: between laps the display left the navigation for good (29-nov)
                        Nav end = new Nav(); end.distance = 0; end.icon = 104; end.blocks = 0;
                        guidedSend("SIM end (icon 104)", end);
                        say("Has llegado. Fin de la navegación simulada.");
                        hold(5_000);
                    } else {
                        say("Fin de la vuelta " + lap + ".");
                    }
                }
                } // laps
                log("SIM end regens=" + regens + " failures=" + failures + " ms=" + (SystemClock.elapsedRealtime() - begun));
            } catch (RuntimeException | java.io.IOException error) {
                log("SIM error: " + error);
                say("Error en la navegación simulada. Cierro.");
            } finally {
                if (wake != null && wake.isHeld()) wake.release();
                guidedRunning = false;
                closeNavTest();
                sleep(4_000);
                setNavEnabled(false);
                fullTestRunning = false;
                log("GUIDED TEST end");
                say("Prueba terminada. Pulsa compartir sesión.");
            }
        }, "sim-nav");
        thread.setDaemon(true);
        thread.start();
    }

    // ---- Navigation: real GPS + the route engine on the phone (1-dic) ----
    enum NavPhase { IDLE, GPS_WAIT, ROUTING, READY, NAVIGATING, ARRIVED, ERROR }

    /** What the screen of the phone draws and writes: replaced as a whole every second (nothing in it changes after it is published). */
    static final class NavSnap {
        NavPhase phase = NavPhase.IDLE;
        String message = "";
        NavMap.Route route;
        int[][] turns = new int[0][];
        NavMap.Roads roads;
        double[] pos;               // metres around the fixed origin
        double heading, sp, remaining, speed, nextMetres = -1;
        boolean lost, gpsOk, motoConnected;
        String street = "", nextText = "";
        int etaMin;
        double[] dest;              // lat, lon
        String nextNamed;           // GPX: the next named point and how far it is
        double nextNamedMetres = -1;
        String modeText = "";       // GPX: "Hacia el inicio de la ruta", "Volviendo a la ruta"
        int nextIcon, nextExit;     // the next manoeuvre as the display draws it (icon of the official table, roundabout exit)
        boolean phoneOnly;          // navigating with the phone only (no bike): the map is the only screen
        String radarText, incidentText; // the next camera / incident ahead, for the screen of the phone (null: none close)
        int radarLimit;             // the speed limit of that camera (km/h, 0 = unknown): the speed turns red above it
        double[][] marks;           // cameras and incidents on the route for the map: {e, n, kind, limit}; kinds in MARK_*
        List<String> missingMaps;   // ERROR for want of these route maps (W5_N40…): the screen offers them
        List<MapCatalog.Province> streetsAlong; // READY: provinces of the route without their streets on the phone
        int routeSeconds;           // READY: BRouter's estimate of the time of the whole route (0 = unknown)

        NavSnap copy() {
            NavSnap c = new NavSnap();
            c.phase = phase; c.message = message; c.route = route; c.turns = turns; c.roads = roads; c.pos = pos;
            c.heading = heading; c.sp = sp; c.remaining = remaining; c.speed = speed; c.nextMetres = nextMetres;
            c.lost = lost; c.gpsOk = gpsOk; c.motoConnected = motoConnected; c.street = street; c.nextText = nextText;
            c.etaMin = etaMin; c.dest = dest; c.nextNamed = nextNamed; c.nextNamedMetres = nextNamedMetres; c.modeText = modeText;
            c.nextIcon = nextIcon; c.nextExit = nextExit; c.phoneOnly = phoneOnly; c.radarText = radarText; c.incidentText = incidentText;
            c.marks = marks; c.radarLimit = radarLimit; c.missingMaps = missingMaps; c.streetsAlong = streetsAlong; c.routeSeconds = routeSeconds;
            return c;
        }
    }

    static final int MARK_CAMERA = 0, MARK_SECTION = 1, MARK_SECTION_END = 3, MARK_INCIDENT = 2;

    private volatile NavSnap navSnap = new NavSnap();
    private volatile double[] liveDest; // {lat, lon}
    private volatile boolean avoidMotorways;
    private volatile LiveRouter.Result prepared;
    private final java.util.concurrent.atomic.AtomicInteger prepGen = new java.util.concurrent.atomic.AtomicInteger();
    private volatile boolean navRunning, liveStop;
    private volatile android.location.Location gpsFix;
    private volatile long gpsFixAt;
    private android.location.LocationListener gpsListener;
    private int gpsUsers;
    private volatile boolean dryRunLive;
    /** adb --ez dryphone true: the rehearsal of the navigation with the phone only (nothing for the display, not even the 0x08). */
    volatile boolean dryPhoneOnly;
    /** Rehearsal pace (ms per pass): 30 by default; slower (adb --ei drydelay 400) to look at the screen of the phone while it runs. */
    volatile int dryTickMs = 30;
    private RoadTiles roadTiles;
    private int roadTilesGen = -1; // MapStore.generation() when roadTiles was made
    /** How to calculate again the route that failed for want of route maps (prepareRoute or loadGpx with its arguments). */
    private volatile Runnable retryPrep;

    /**
     * The maps on the phone changed (a province or a route map installed or deleted): the street tiles are read again, and a route
     * that could not be calculated for want of a route map is calculated now if they are all there.
     */
    private final Runnable mapsChanged = () -> {
        Runnable retry = retryPrep;
        NavSnap n = navSnap;
        if (retry != null && n.phase == NavPhase.ERROR && n.missingMaps != null && !navRunning) {
            for (String m : n.missingMaps) if (!MapStore.get(this).hasRouteMap(m)) return;
            retryPrep = null;
            log("MAPS the route maps that were missing are here: calculating the route again");
            retry.run();
        }
    };

    private NavMap.Roads bundledRoads, lastRoadsLogged;
    private boolean profilesReady;

    public NavSnap navSnapshot() { return navSnap; }

    public boolean isNavigating() { return navRunning; }

    public boolean isAvoidMotorways() { return preferences.getBoolean("avoid_hw", false); }

    /** Toll roads left out of the routes; motorways without a toll still used (unless isAvoidMotorways). */
    public boolean isAvoidTolls() { return preferences.getBoolean("avoid_toll", false); }

    /**
     * The phone is in Spain: the country of the mobile network it is on (no permission needed), or, with no network (no SIM, airplane
     * mode), the country of the phone's language. Only for the Spanish rule on OSM's speed limits (LiveRouter.waysOf).
     */
    boolean inSpain() {
        String country = "";
        try {
            android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager) getSystemService(TELEPHONY_SERVICE);
            if (tm != null && tm.getNetworkCountryIso() != null) country = tm.getNetworkCountryIso();
        } catch (RuntimeException ignored) {
        }
        if (country.isEmpty()) country = Locale.getDefault().getCountry();
        return "es".equalsIgnoreCase(country);
    }

    public void setAvoidMotorways(boolean avoid) {
        avoidMotorways = avoid;
        preferences.edit().putBoolean("avoid_hw", avoid).apply();
        log("ROUTE option avoid motorways = " + avoid);
        if (!navRunning && liveDest != null) prepareRoute();
    }

    public void setAvoidTolls(boolean avoid) {
        preferences.edit().putBoolean("avoid_toll", avoid).apply();
        log("ROUTE option avoid tolls = " + avoid);
        if (!navRunning && liveDest != null) prepareRoute();
    }

    public void setLiveDestination(double lat, double lon) {
        if (gpxPlan != null && !navRunning) { gpxPlan = null; log("GPX route dropped: a destination was chosen"); }
        liveDest = new double[]{lat, lon};
        preferences.edit().putString("live_dest", lat + "," + lon).apply();
        setTransferStatus(String.format(Locale.US, "Destino: %.5f, %.5f", lat, lon));
        if (!navRunning) prepareRoute();
    }

    /** "Limpiar": no destination, no GPX route, nothing prepared, nothing saved (not during a navigation). False when navigating. */
    public boolean clearDestination() {
        if (navRunning) return false;
        prepGen.incrementAndGet(); // a route being prepared or a GPX being planned is dropped when it finishes
        gpxPlan = null;
        gpxDisplayName = null;
        gpxReversed = false;
        lastGpxXml = null;
        prepared = null;
        liveDest = null;
        preferences.edit().remove("live_dest").apply();
        navSnap = new NavSnap();
        setTransferStatus("");
        log("DEST cleared (destination and GPX route)");
        return true;
    }

    public String liveDestinationText() {
        double[] d = liveDest;
        return d != null ? d[0] + "," + d[1] : preferences.getString("live_dest", "");
    }

    /** Both the route preview and the navigation need the GPS; it is switched on once and off when nobody needs it. */
    @SuppressLint("MissingPermission")
    private synchronized boolean startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return false;
        if (gpsUsers > 0) { gpsUsers++; return true; }
        try {
            // without the Bluetooth permission the app was only bound: started now, so a navigation on the phone or a
            // recording goes on with the screen of the app closed (asked from the app in front, which Android allows)
            if (!started) startService(new Intent(this, NoodoeService.class));
            if (Build.VERSION.SDK_INT >= 29) {
                int types = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
                if (hasBluetoothConnectPermission()) types |= android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
                startForeground(NOTIFICATION_ID, buildNotification("GPS en uso"), types);
            } else {
                startForeground(NOTIFICATION_ID, buildNotification("GPS en uso"));
            }
            inForeground = true;
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            gpsFix = null;
            gpsListener = location -> {
                gpsFix = location;
                gpsFixAt = SystemClock.elapsedRealtime();
                TrackRecorder t = track;
                RideEnd re = rideEnd;
                if (t != null && re != null && location.hasSpeed()) re.speed(location.getSpeed(), SystemClock.elapsedRealtime());
                if (t != null) t.fix(location.getTime(), location.getLatitude(), location.getLongitude(), location.getAccuracy(),
                        location.hasSpeed() ? location.getSpeed() : 0f, location.getAltitude(), location.hasAltitude());
            };
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gpsListener, android.os.Looper.getMainLooper());
            gpsUsers = 1;
            log("GPS updates requested");
            return true;
        } catch (RuntimeException e) {
            log("GPS start failed: " + e);
            return false;
        }
    }

    private synchronized void stopGps() {
        if (gpsUsers <= 0) return;
        if (--gpsUsers > 0) return;
        android.location.LocationListener l = gpsListener;
        gpsListener = null;
        gpsFix = null;
        if (l != null) {
            try { ((LocationManager) getSystemService(LOCATION_SERVICE)).removeUpdates(l); } catch (RuntimeException ignored) { /* already gone */ }
            log("GPS updates stopped");
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                if (hasBluetoothConnectPermission()) {
                    startForeground(NOTIFICATION_ID, buildNotification("Idle"), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                } else { // only the GPS kept it in the foreground
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    inForeground = false;
                }
            } catch (RuntimeException e) {
                log("foreground type not changed back: " + e);
            }
        }
    }

    /** A recent fix that is precise enough (<= 50 m). */
    public boolean gpsGood() {
        android.location.Location f = gpsFix;
        return f != null && SystemClock.elapsedRealtime() - gpsFixAt < 5000 && f.getAccuracy() <= 50;
    }

    public boolean gpsSearching() { return gpsUsers > 0; }

    /** Whether location is switched on in the settings of the phone (if not, nothing can give a position). */
    public boolean locationEnabledOnPhone() {
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm == null) return false;
            if (Build.VERSION.SDK_INT >= 28 && !lm.isLocationEnabled()) return false;
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The street map around a position: tiles of the province, else the bundled map of Granada city. */
    private NavMap.Roads roadsAt(double lat, double lon) {
        try {
            if (roadTiles == null || roadTilesGen != MapStore.generation()) {
                roadTilesGen = MapStore.generation();
                roadTiles = new RoadTiles(new java.io.File(getExternalFilesDir(null), "roads"), ORIGIN_LAT, ORIGIN_LON);
            }
            if (roadTiles.available()) {
                NavMap.Roads r = roadTiles.around(lat, lon);
                if (r != null) {
                    if (r != lastRoadsLogged) { lastRoadsLogged = r; log("ROADS tiles around " + String.format(Locale.US, "%.3f,%.3f", lat, lon) + ": ways=" + r.wayCount()); }
                    return r;
                }
            }
            if (bundledRoads == null) {
                try (java.io.InputStream in = getResources().openRawResource(R.raw.roads_granada)) {
                    bundledRoads = NavMap.Roads.parse(readAll(in), ORIGIN_LAT, ORIGIN_LON);
                }
            }
            return bundledRoads;
        } catch (RuntimeException | java.io.IOException e) {
            return null;
        }
    }

    private void setNav(NavPhase phase, String message) {
        NavSnap old = navSnap, s = new NavSnap();
        s.phase = phase; s.message = message;
        s.dest = liveDest;
        s.gpsOk = gpsGood(); s.motoConnected = connected && framedProtocol;
        if (phase == NavPhase.READY || phase == NavPhase.ROUTING || phase == NavPhase.GPS_WAIT) { s.route = old.route; s.turns = old.turns; s.roads = old.roads; s.pos = old.pos; }
        navSnap = s;
        setTransferStatus(message);
    }

    /** Computes the route from the current position to the destination for the preview on the phone (needs a GPS fix, not the bike). */
    public void prepareRoute() { prepareRoute(false); }

    /**
     * The route cannot be calculated for want of route maps: the screen offers them (the sheet "Esta ruta sale de tus mapas"), and
     * the route is calculated by itself when they arrive ({@link #mapsChanged}).
     */
    private void needRouteMaps(List<String> missing, Runnable retry, String what) {
        retryPrep = retry;
        NavSnap s = new NavSnap();
        s.phase = NavPhase.ERROR;
        s.dest = liveDest;
        s.gpsOk = gpsGood(); s.motoConnected = connected && framedProtocol;
        s.missingMaps = new java.util.ArrayList<>(missing);
        List<String> zones = new java.util.ArrayList<>();
        for (String m : missing) zones.add(MapStore.zone(m));
        s.message = "Para calcular " + what + " me falta " + (missing.size() == 1 ? "el mapa de rutas " + zones.get(0)
                : "los mapas de rutas " + String.join(", ", zones.subList(0, zones.size() - 1)) + " y " + zones.get(zones.size() - 1)) + ".";
        navSnap = s;
        setTransferStatus(s.message);
        log("MAPS route maps missing for " + what + ": " + missing);
    }

    /** The provinces a route goes through whose streets the phone does not have (offered when the route is ready). */
    private List<MapCatalog.Province> streetsAlong(NavMap.Route route) {
        try {
            int n = route.e.length;
            double[] lat = new double[n], lon = new double[n];
            for (int i = 0; i < n; i++) { double[] ll = latLonOf(route.e[i], route.n[i]); lat[i] = ll[0]; lon[i] = ll[1]; }
            return MapStore.get(this).provincesWithoutStreets(lat, lon);
        } catch (RuntimeException e) {
            log("MAPS streets along the route: " + e);
            return java.util.Collections.emptyList();
        }
    }

    /** keepMap: the route on the screen stays until the new one is ready (calculated again after a street was closed). */
    private void prepareRoute(boolean keepMap) {
        final double[] dest = liveDest;
        if (dest == null || navRunning) return;
        final int gen = prepGen.incrementAndGet();
        retryPrep = null;
        prepared = null;
        if (!keepMap) navSnap = new NavSnap();
        setNav(NavPhase.GPS_WAIT, "Obteniendo tu posición…");
        refreshTraffic(false); // the incidents of the DGT, while the GPS and the route take their time
        refreshRadarList(false); // once a month, the list of cameras of the DGT
        new Thread(() -> {
            boolean gps = false;
            try {
                if (!(gps = startGps())) { setNav(NavPhase.ERROR, "Falta el permiso de ubicación."); return; }
                long t0 = SystemClock.elapsedRealtime();
                while (gen == prepGen.get() && !navRunning && !gpsGood()) {
                    sleep(500);
                    if (SystemClock.elapsedRealtime() - t0 > 180_000) { setNav(NavPhase.ERROR, "No hay señal de GPS. Sal a cielo abierto y vuelve a intentarlo."); return; }
                }
                if (gen != prepGen.get() || navRunning) return;
                android.location.Location f = gpsFix;
                if (f == null) return;
                // BRouter takes a missing route map for land without roads: it fails or goes round. Its tiles of 5 x 5 degrees where
                // the route starts and ends (and between them) have to be on the phone; 0.02 degrees of margin for a point on an edge.
                List<String> miss = MapStore.get(this).missingRouteMaps(Math.min(f.getLatitude(), dest[0]) - 0.02, Math.max(f.getLatitude(), dest[0]) + 0.02,
                        Math.min(f.getLongitude(), dest[1]) - 0.02, Math.max(f.getLongitude(), dest[1]) + 0.02);
                if (!miss.isEmpty()) { needRouteMaps(miss, () -> prepareRoute(false), "la ruta"); return; }
                setNav(NavPhase.ROUTING, "Calculando la ruta…");
                refreshCityClosures(f.getLatitude(), f.getLongitude(), false); // for the next route: this one does not wait for it
                setOriginNear(f.getLatitude(), f.getLongitude());
                LiveRouter.Result r = liveRouter().route(new double[]{f.getLatitude(), f.getLongitude()}, dest, null, ORIGIN_LAT, ORIGIN_LON);
                if (gen != prepGen.get()) return;
                if (r.error != null || r.route == null) {
                    log("LIVE prepare failed: " + r.error);
                    setNav(NavPhase.ERROR, "No he podido calcular la ruta (" + (r.error == null ? "sin datos" : r.error) + ").");
                    return;
                }
                prepared = r;
                NavSnap s = new NavSnap();
                s.phase = NavPhase.READY;
                s.routeSeconds = r.seconds;
                s.message = "Ruta lista: " + NavMap.formatDistance(r.route.total) + ", unos "
                        + (r.seconds > 0 ? MainActivity.duration(r.seconds) : NavMap.minutesLeft(r.route.total, 11) + " min");
                List<Radars.OnRoute> rl = radarsOn(r.route);
                List<Incidents.OnRoute> il = incidentsOn(r.route);
                s.marks = marksOf(rl, il);
                s.message += onRouteText(rl, il);
                s.route = r.route; s.turns = r.turns; s.dest = dest; s.gpsOk = true; s.motoConnected = connected && framedProtocol;
                s.streetsAlong = streetsAlong(r.route);
                s.pos = localOf(f.getLatitude(), f.getLongitude());
                double[] ll = latLonOf(s.pos[0], s.pos[1]);
                s.roads = roadsAt(ll[0], ll[1]);
                navSnap = s;
                setTransferStatus(s.message);
                log(String.format(Locale.US, "LIVE prepared route %.0f m, %d turns, %d ms, %.1f km on toll roads, %.1f km on motorways (avoid motorways %s, tolls %s)",
                        r.route.total, r.turns.length, r.ms, r.tollMetres / 1000, r.motorwayMetres / 1000, isAvoidMotorways(), isAvoidTolls()));
                if (r.closures != null) log("LIVE prepared route " + r.closures);
            } catch (java.io.IOException e) {
                setNav(NavPhase.ERROR, "Error preparando la ruta: " + e.getMessage());
            } finally {
                if (gps) stopGps();
            }
        }, "route-prepare").start();
    }

    /** "Enviar a la moto": returns null when the navigation starts, or the reason (for the screen) when it cannot. */
    public String startNavigation() {
        if (navRunning) return "Ya hay una navegación en marcha.";
        if (liveDest == null) return "Pon primero un destino.";
        if (!(connected && framedProtocol)) return "Conecta primero la moto: la ruta se envía a su pantalla.";
        LiveRouter.Result r = prepared;
        if (r == null) return "Todavía no hay ruta calculada. Espera al GPS y a la ruta.";
        return runLiveNav(r, false) ? null : "La app está ocupada con otra tarea. Espera unos segundos y vuelve a pulsar.";
    }

    /**
     * "Navegar solo con el móvil" (to try the map, the cameras and the traffic in the car): the same navigation, with the
     * map and the voice on the phone and nothing sent to the display (it does not have to be connected).
     */
    public String startPhoneNavigation() {
        if (navRunning) return "Ya hay una navegación en marcha.";
        if (liveDest == null) return "Pon primero un destino.";
        LiveRouter.Result r = prepared;
        if (r == null) return "Todavía no hay ruta calculada. Espera al GPS y a la ruta.";
        return runLiveNav(r, true) ? null : "La app está ocupada con otra tarea. Espera unos segundos y vuelve a pulsar.";
    }

    /** Before the navigation loop starts (GPS, route): what the screen of the phone says, over the route prepared. */
    private void navWaiting(NavPhase phase, String message, boolean phoneOnly) {
        NavSnap w = navSnap.copy();
        w.phase = phase; w.message = message; w.phoneOnly = phoneOnly; w.gpsOk = gpsGood(); w.motoConnected = connected && framedProtocol;
        navSnap = w;
    }

    /** Whether the navigation running now is the one with the phone only. */
    public boolean isPhoneOnlyNav() { return navRunning && phoneOnlyNav; }

    private volatile boolean phoneOnlyNav;
    /** The link to the display dropped during a navigation and it is being looked for: questions go to the phone meanwhile. */
    private volatile boolean screenLost;

    /** "Terminar": ends the navigation (the display gets the "finished" icon first). */
    public void stopNavigation() {
        if (navRunning) liveStop = true;
    }

    /** The simulated rider of the rehearsal: follows a path at 12 m/s and, when a new route arrives, obeys it from the nearest point. */
    private static final class SimRider {
        NavMap.Route path;
        double s;
        SimRider(NavMap.Route path) { this.path = path; }
        double[] pos() { return path.pointAt(s); }
        double heading() { return path.bearingAt(s); }
        void follow(NavMap.Route route) { double[] p = pos(); s = route.project(p[0], p[1], 0)[0]; path = route; }
    }

    static double[] localOf(double lat, double lon) {
        return new double[]{(lon - ORIGIN_LON) * NavMap.M_PER_DEG_LON, (lat - ORIGIN_LAT) * NavMap.M_PER_DEG_LAT};
    }

    static double[] latLonOf(double e, double n) {
        return new double[]{ORIGIN_LAT + n / NavMap.M_PER_DEG_LAT, ORIGIN_LON + e / NavMap.M_PER_DEG_LON};
    }

    /** After arriving, this far from the destination ends the navigation (m; 10-dic). */
    static final double LEFT_DESTINATION = 300;

    /** Off the route by more than this for LIVE_OFF_TICKS seconds in a row = route lost (GPS noise is a few metres). */
    private static final double LIVE_OFF_METERS = 30;
    /** Designed routes (GPX): closer than this to the start, it starts there; off the route this far, the rider is asked. */
    private static final double GPX_START_MARGIN = 300, GPX_ASK_AFTER = 500;
    private static final int NAV_DEST = 0, NAV_GPX = 1, NAV_TO_START = 2, NAV_REJOIN = 3;
    private static final int LIVE_OFF_TICKS = 3;

    // ---- Questions to the rider (1-dic): on the phone screen and, while riding, on the display ----

    /** A question waiting for an answer on the phone (MainActivity shows it as a dialog). */
    static final class Question {
        final int id;
        final String title, text, yes, no;
        volatile Boolean answer;

        Question(int id, String title, String text, String yes, String no) { this.id = id; this.title = title; this.text = text; this.yes = yes; this.no = no; }
    }

    private volatile Question question;
    private final java.util.concurrent.atomic.AtomicInteger questionIds = new java.util.concurrent.atomic.AtomicInteger();

    public Question pendingQuestion() { return question; }

    public void answerQuestion(int id, boolean yes) {
        Question q = question;
        if (q != null && q.id == id && q.answer == null) {
            q.answer = yes;
            log("ASK phone answer " + (yes ? "YES" : "NO") + " to: " + q.title);
        }
    }

    private Question postQuestion(String title, String text, String yes, String no) {
        Question q = new Question(questionIds.incrementAndGet(), title, text, yes, no);
        question = q;
        log("ASK " + title + " | " + text);
        return q;
    }

    private void clearQuestion(Question q) {
        if (question == q) question = null;
    }

    /** Asks on the phone only (the rider has it in the hand: before starting). Null when nobody answers in time. */
    private Boolean askPhone(String voice, String title, String text, String yes, String no, long timeoutMs) {
        if (dryRun) { log("ASK (rehearsal) " + title + " -> YES"); return Boolean.TRUE; }
        if (voice != null) say(voice);
        Question q = postQuestion(title, text, yes, no);
        long t0 = SystemClock.elapsedRealtime();
        while (q.answer == null && !liveStop && SystemClock.elapsedRealtime() - t0 < timeoutMs) sleep(200);
        clearQuestion(q);
        return q.answer;
    }

    /**
     * Asks while riding: the voice explains the question and the display shows its own "¿Desea iniciar la navegación?" (the only answer
     * that reaches the phone from the handlebar buttons): Sí = yes, Ahora no / Anular = no. The phone shows it too, for when the rider has
     * stopped. Closing and opening the navigation on the display clears its pictures: the caller starts them again ({@code reopened}).
     * Null when nobody answered. Unknown until tried on the bike: which status "Ahora no" and "Anular" give.
     */
    private Boolean askRiding(String voice, String title, String text, String yes, String no) {
        if (dryRun) { log("ASK (rehearsal) " + title + " -> YES"); return Boolean.TRUE; }
        if (phoneOnlyNav || screenLost) {
            // no display (or not now): the question is only on the phone (the buttons of the display are not there to answer it)
            int cut = voice.indexOf(" Elige Sí");
            return askPhone((cut > 0 ? voice.substring(0, cut) : voice) + " Contesta en el móvil.", title, text, yes, no, 60_000);
        }
        say(voice);
        Question q = postQuestion(title, text, yes, no);
        Boolean display = null;
        if (connected && framedProtocol) {
            onExecutor("ask: close navigation", () -> { resetNavigationSessionInternal("question"); return true; }, 50);
            sleep(1200);
            lastBeginStatus = -2;
            beginTimeoutMs = 40_000;
            boolean ok = onExecutor("ask: display question", this::startNavigationSessionInternal, 50);
            beginTimeoutMs = FILE_TASK_TIMEOUT_MS;
            int answer = lastBeginAnswer();
            log("ASK display answer ok=" + ok + " beginStatus=" + lastBeginStatus + " after " + lastBeginMs + " ms (" + BeginAnswer.name(answer) + ")");
            // «Ahora no» and «Anular» = no; no answer, or the display refusing the question, = not known (the phone may have the answer)
            display = ok ? Boolean.TRUE : answer == BeginAnswer.NO ? Boolean.FALSE : null;
        } else {
            long t0 = SystemClock.elapsedRealtime();
            while (q.answer == null && !liveStop && SystemClock.elapsedRealtime() - t0 < 40_000) sleep(200);
        }
        Boolean result = display != null ? display : q.answer;
        clearQuestion(q);
        reopened = true;
        if (!Boolean.FALSE.equals(result) && navigationTaskId < 0 && connected && !liveStop) {
            // no answer on the display (or yes on the phone): the navigation must come back to the display to go on
            say("Para seguir viendo la navegación en la pantalla, elige Sí.");
            beginTimeoutMs = 40_000;
            boolean back = onExecutor("ask: reopen navigation", this::startNavigationSessionInternal, 50);
            beginTimeoutMs = FILE_TASK_TIMEOUT_MS;
            if (!back && lastBeginAnswer() == BeginAnswer.NO) {
                log("ASK the rider said no on the display when it opened again: navigation closed");
                say("Has dicho que no en la pantalla."); // and at the end of the navigation: "Navegación terminada."
                liveStop = true;
            }
        }
        log("ASK result " + result + " for: " + title);
        return result;
    }

    /** Set after a question closed and opened the navigation on the display: its pictures must be uploaded again. */
    private volatile boolean reopened;

    // ---- Speed cameras (DGT + OpenStreetMap: in the APK, and the DGT's list downloaded once a month) and traffic incidents (DGT, live) ----

    private List<Radars.Radar> radarData;
    private volatile List<Incidents.Incident> trafficData;
    private volatile long trafficAt, trafficTriedAt;
    private volatile String trafficError;
    private final java.util.concurrent.atomic.AtomicBoolean trafficBusy = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicInteger trafficVersion = new java.util.concurrent.atomic.AtomicInteger();
    /** The incidents are downloaded again after this long (the DGT renews its file every few minutes). */
    static final long TRAFFIC_EVERY_MS = 5 * 60_000;

    public boolean isRadarOn() { return preferences.getBoolean("radar_on", true); }

    public void setRadarOn(boolean on) {
        preferences.edit().putBoolean("radar_on", on).apply();
        log("RADAR option on = " + on);
        if (on) refreshRadarList(false);
    }

    public boolean isRadarSections() { return preferences.getBoolean("radar_sections", true); }

    public void setRadarSections(boolean on) { preferences.edit().putBoolean("radar_sections", on).apply(); log("RADAR option sections = " + on); }

    /** How far ahead a camera is announced: 300, 500 or 1000 m. */
    public int radarAlertMetres() { return preferences.getInt("radar_alert", 500); }

    public void setRadarAlertMetres(int metres) { preferences.edit().putInt("radar_alert", metres).apply(); log("RADAR option alert = " + metres + " m"); }

    public boolean isTrafficOn() { return preferences.getBoolean("traffic_on", true); }

    public void setTrafficOn(boolean on) {
        preferences.edit().putBoolean("traffic_on", on).apply();
        log("TRAFFIC option on = " + on);
        if (on) refreshTraffic(true);
    }

    /** When the DGT published the list in use ("" if unknown). */
    private volatile String radarPublication = "";
    private volatile String radarError;
    private volatile long radarTriedAt;
    private final java.util.concurrent.atomic.AtomicBoolean radarBusy = new java.util.concurrent.atomic.AtomicBoolean();

    /** The list the app downloaded from the DGT and merged with the limits of OpenStreetMap of the APK (16-dic). */
    private java.io.File radarFile() { return new java.io.File(new java.io.File(getFilesDir(), "radars"), "radares.tsv"); }

    private String apkRadarText() throws IOException {
        try (InputStream in = getResources().openRawResource(R.raw.radares)) { return new String(readAll(in), StandardCharsets.UTF_8); }
    }

    /**
     * All the cameras (read once): the list downloaded from the DGT if there is one and it is not older than that of the APK (an update
     * of the app may bring a newer one), else the list in the APK.
     */
    synchronized List<Radars.Radar> radars() {
        if (radarData == null) {
            String apk = "";
            try { apk = apkRadarText(); } catch (IOException | RuntimeException e) { log("RADARS list of the APK not read: " + e); }
            String text = apk, from = "APK";
            java.io.File f = radarFile();
            if (f.exists()) {
                try (InputStream in = new java.io.FileInputStream(f)) {
                    String d = new String(readAll(in), StandardCharsets.UTF_8);
                    if (Radars.fixedCount(Radars.parse(d)) >= Radars.DGT_MIN_FIXED
                            && Radars.publicationOf(d).compareTo(Radars.publicationOf(apk)) >= 0) { text = d; from = "downloaded"; }
                } catch (IOException | RuntimeException e) {
                    log("RADARS downloaded list not read: " + e);
                }
            }
            radarData = Radars.parse(text);
            radarPublication = Radars.publicationOf(text);
            log("RADARS loaded: " + radarData.size() + " from the " + from + " list, DGT of " + radarPublication);
        }
        return radarData;
    }

    /**
     * Downloads the list of cameras of the DGT in the background, at most once a month (an hour after a failure; force: from the
     * settings). A list that is the same as the one in use is not written again; a new one is merged with the limits of OpenStreetMap of
     * the list in the APK and used from the next route. Only with the cameras on; not in rehearsals.
     */
    void refreshRadarList(boolean force) {
        if (!isRadarOn() || dryRun) return;
        long now = System.currentTimeMillis();
        if (!force && Math.abs(now - preferences.getLong("radar_dgt_checked", 0)) < Radars.DGT_EVERY_MS) return;
        if (!force && now - radarTriedAt < 3600_000L) return;
        if (!radarBusy.compareAndSet(false, true)) return;
        radarTriedAt = now;
        new Thread(() -> {
            long t0 = SystemClock.elapsedRealtime();
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(Radars.DGT_URL).openConnection();
                c.setConnectTimeout(15_000);
                c.setReadTimeout(30_000);
                c.setRequestProperty("User-Agent", "iBDoe/1.0 (Android navigation app)"); // generic: nothing about the user
                c.setRequestProperty("Accept-Encoding", "gzip"); // 2 MB of XML travel as about 62 KB (checked on 16-dic)
                byte[] raw;
                try {
                    int code = c.getResponseCode();
                    if (code != 200) throw new IOException("HTTP " + code);
                    try (InputStream in = c.getInputStream()) { raw = readAll(in); }
                } finally {
                    c.disconnect();
                }
                boolean gz = raw.length > 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B;
                String xml;
                if (gz) {
                    try (InputStream in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw))) { xml = new String(readAll(in), StandardCharsets.UTF_8); }
                } else {
                    xml = new String(raw, StandardCharsets.UTF_8);
                }
                long t1 = SystemClock.elapsedRealtime();
                String pub = Radars.dgtPublication(xml);
                List<Radars.Radar> dgt = Radars.parseDgt(xml);
                int fixed = Radars.fixedCount(dgt);
                if (fixed < Radars.DGT_MIN_FIXED) throw new IOException("la lista llegó incompleta (" + fixed + " radares fijos)");
                radars(); // the list in use, to compare
                String current = radarPublication;
                String what;
                if (!pub.isEmpty() && pub.compareTo(current) <= 0) {
                    what = pub.equals(current) ? "the same as the one in use" : "older than the one in use (" + current + "): not used";
                } else {
                    List<Radars.Radar> merged = Radars.merge(Radars.parse(apkRadarText()), dgt);
                    java.io.File f = radarFile(), tmp = new java.io.File(f.getPath() + ".tmp");
                    f.getParentFile().mkdirs();
                    try (java.io.OutputStream o = new java.io.FileOutputStream(tmp)) { o.write(Radars.format(merged, pub).getBytes(StandardCharsets.UTF_8)); }
                    if (!tmp.renameTo(f)) throw new IOException("no se pudo guardar la lista");
                    int before = radarData == null ? 0 : radarData.size();
                    synchronized (this) { radarData = merged; radarPublication = pub; }
                    what = "NEW: " + before + " -> " + merged.size() + " cameras, saved";
                    remarkPreparedRoute();
                }
                preferences.edit().putLong("radar_dgt_checked", System.currentTimeMillis()).apply();
                radarError = null;
                log(String.format(Locale.US, "RADARS DGT list of %s: %d cameras (%d fixed), %s; %d KB downloaded%s, %d ms download + %d ms reading", pub,
                        dgt.size(), fixed, what, raw.length / 1024, gz ? " (gzip)" : " (NOT compressed)", t1 - t0, SystemClock.elapsedRealtime() - t1));
            } catch (IOException | RuntimeException e) {
                radarError = e instanceof java.net.UnknownHostException ? "sin conexión" : e instanceof java.net.SocketTimeoutException ? "no contesta" : e.getMessage();
                log("RADARS DGT list download failed: " + e);
            } finally {
                radarBusy.set(false);
            }
        }, "radar-list").start();
    }

    /** A route on the phone waiting to be sent: its cameras and incidents on the map again (after a download). */
    private void remarkPreparedRoute() {
        NavSnap s = navSnap;
        if (navRunning || s.phase != NavPhase.READY || s.route == null) return;
        NavSnap c2 = s.copy();
        c2.marks = marksOf(radarsOn(s.route), incidentsOn(s.route));
        if (navSnap == s) navSnap = c2;
    }

    /** For the settings: the date of the list of the DGT in use and when it was last checked. */
    public String radarListInfo() {
        radars();
        String pub = radarPublication;
        StringBuilder sb = new StringBuilder("Lista de la DGT ");
        sb.append(pub.length() >= 10 ? "publicada el " + Radars.spanishDate(pub) : "sin fecha");
        if (!isRadarOn()) return sb.toString();
        if (radarBusy.get()) return sb.append(" · comprobando si hay otra…").toString();
        long at = preferences.getLong("radar_dgt_checked", 0);
        if (at == 0) sb.append(" · aún sin comprobar desde el móvil");
        else {
            long days = (System.currentTimeMillis() - at) / 86_400_000L;
            sb.append(" · comprobada ").append(days < 1 ? "hoy" : days == 1 ? "ayer" : "hace " + days + " días");
        }
        String err = radarError;
        if (err != null) sb.append(" · último intento: ").append(err);
        return sb.toString();
    }


    /** How many fixed cameras and sections the app knows (for the settings). */
    public int[] radarCounts() {
        int fixed = 0, sections = 0;
        for (Radars.Radar r : radars()) { if (r.kind == Radars.SECTION) sections++; else fixed++; }
        return new int[]{fixed, sections};
    }

    private List<Radars.OnRoute> filterSections(List<Radars.OnRoute> list) {
        if (isRadarSections()) return list;
        List<Radars.OnRoute> out = new java.util.ArrayList<>();
        for (Radars.OnRoute o : list) if (o.radar.kind != Radars.SECTION) out.add(o);
        return out;
    }

    private List<Radars.OnRoute> radarsOn(NavMap.Route route) {
        if (!isRadarOn()) return new java.util.ArrayList<>();
        return filterSections(Radars.along(radars(), route, ORIGIN_LAT, ORIGIN_LON));
    }

    /** The incidents of the DGT and the closures of the city on a route (a closure that is avoided, only if the route goes through it anyway). */
    private List<Incidents.OnRoute> incidentsOn(NavMap.Route route) {
        List<Incidents.Incident> all = new java.util.ArrayList<>();
        List<Incidents.Incident> t = trafficData;
        if (isTrafficOn() && t != null) all.addAll(t);
        if (isCityClosuresOn() && route != null) {
            long now = System.currentTimeMillis();
            List<Closures.Closure> city = Closures.active(cityList(), now), shown = new java.util.ArrayList<>();
            java.util.Set<Closures.Closure> through = new java.util.HashSet<>(Closures.goneThrough(city, route, ORIGIN_LAT, ORIGIN_LON, 0, false));
            for (Closures.Closure c : city) if (!c.avoid || through.contains(c)) shown.add(c);
            all.addAll(GranadaClosures.incidents(shown, now));
        }
        return Incidents.along(all, route, ORIGIN_LAT, ORIGIN_LON);
    }

    /** The cameras and incidents of a route as marks for the map of the phone: {e, n, kind, limit}. */
    private static double[][] marksOf(List<Radars.OnRoute> radars, List<Incidents.OnRoute> incidents) {
        List<double[]> out = new java.util.ArrayList<>();
        for (Radars.OnRoute o : radars) {
            Radars.Radar r = o.radar;
            double[] a = localOf(r.lat, r.lon);
            out.add(new double[]{a[0], a[1], r.kind == Radars.SECTION ? MARK_SECTION : MARK_CAMERA, r.limit});
            if (r.kind == Radars.SECTION) { double[] b = localOf(r.lat2, r.lon2); out.add(new double[]{b[0], b[1], MARK_SECTION_END, r.limit}); }
        }
        for (Incidents.OnRoute o : incidents) {
            Incidents.Incident i = o.incident;
            if (GranadaClosures.cityId(i.id) != null) continue; // drawn with the closed streets
            double[] a = localOf(i.lat[0], i.lon[0]);
            out.add(new double[]{a[0], a[1], MARK_INCIDENT, 0});
        }
        return out.toArray(new double[0][]);
    }

    /** " · 3 radares, 1 incidencia de tráfico" for the message of a prepared route ("" when none). */
    private static String onRouteText(List<Radars.OnRoute> radars, List<Incidents.OnRoute> incidents) {
        List<String> parts = new java.util.ArrayList<>();
        if (!radars.isEmpty()) parts.add(radars.size() == 1 ? "1 radar" : radars.size() + " radares");
        if (!incidents.isEmpty()) parts.add(incidents.size() == 1 ? "1 incidencia de tráfico" : incidents.size() + " incidencias de tráfico");
        return parts.isEmpty() ? "" : " · " + String.join(", ", parts);
    }

    /** For the settings: how many incidents there are and how old they are, or why there are none. */
    public String trafficInfo() {
        if (!isTrafficOn()) return "Desactivado";
        List<Incidents.Incident> t = trafficData;
        String err = trafficError;
        if (t == null) return trafficBusy.get() ? "Descargando…" : err != null ? "Sin datos (" + err + ")" : "Se descarga al preparar una ruta";
        long min = (SystemClock.elapsedRealtime() - trafficAt) / 60_000;
        return t.size() + " incidencias en España, de hace " + (min < 1 ? "menos de 1 min" : min + " min") + (err != null ? " · último intento: " + err : "");
    }

    /** Downloads the incidents of the DGT in the background: at most every 5 minutes, or every minute after a failure. Not in rehearsals. */
    void refreshTraffic(boolean force) {
        if (!isTrafficOn() || dryRun) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && trafficData != null && now - trafficAt < TRAFFIC_EVERY_MS) return;
        if (!force && trafficTriedAt != 0 && now - trafficTriedAt < 60_000) return;
        if (!trafficBusy.compareAndSet(false, true)) return;
        trafficTriedAt = now;
        new Thread(() -> {
            long t0 = SystemClock.elapsedRealtime();
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(Incidents.URL).openConnection();
                c.setConnectTimeout(15_000);
                c.setReadTimeout(30_000);
                c.setRequestProperty("User-Agent", "iBDoe/1.0 (Android navigation app)"); // generic: nothing about the user
                c.setRequestProperty("Accept-Encoding", "gzip"); // 3.6 MB of XML travel as about 120 KB (checked on 3-dic)
                int code = c.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);
                byte[] raw;
                try (InputStream in = c.getInputStream()) { raw = readAll(in); }
                finally { c.disconnect(); }
                boolean gz = raw.length > 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B;
                String xml;
                if (gz) {
                    try (InputStream in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw))) { xml = new String(readAll(in), StandardCharsets.UTF_8); }
                } else {
                    xml = new String(raw, StandardCharsets.UTF_8);
                }
                long t1 = SystemClock.elapsedRealtime();
                List<Incidents.Incident> list = Incidents.parse(xml);
                trafficData = list;
                trafficAt = SystemClock.elapsedRealtime();
                trafficError = null;
                trafficVersion.incrementAndGet();
                log(String.format(Locale.US, "TRAFFIC %d incidents: %d KB downloaded%s, %d KB of XML, %d ms download + %d ms reading", list.size(), raw.length / 1024,
                        gz ? " (gzip)" : " (NOT compressed)", xml.length() / 1024, t1 - t0, trafficAt - t1));
                // a route on the phone waiting to be sent: its incidents on the map now
                NavSnap s = navSnap;
                if (!navRunning && s.phase == NavPhase.READY && s.route != null) {
                    List<Radars.OnRoute> rl = radarsOn(s.route);
                    List<Incidents.OnRoute> il = incidentsOn(s.route);
                    NavSnap c2 = s.copy();
                    c2.marks = marksOf(rl, il);
                    if (!il.isEmpty() && !s.message.contains("incidencia")) c2.message = s.message.replaceAll("\\.$", "") + " · " + (il.size() == 1 ? "1 incidencia de tráfico" : il.size() + " incidencias de tráfico") + ".";
                    if (navSnap == s) navSnap = c2;
                }
            } catch (IOException | RuntimeException e) {
                trafficError = e instanceof java.net.UnknownHostException ? "sin conexión" : e instanceof java.net.SocketTimeoutException ? "no contesta" : e.getMessage();
                log("TRAFFIC download failed: " + e);
            } finally {
                trafficBusy.set(false);
            }
        }, "traffic").start();
    }

    // ---- Closed streets: marked by hand on the map of the phone, and those of the city of Granada (4-dic) ----

    private volatile List<Closures.Closure> cityClosures; // read from its file the first time
    /** A rehearsal puts a closed street of its own on the route (never saved). */
    private volatile List<Closures.Closure> rehearsalClosures;
    private volatile String cityClosuresError;
    private volatile long cityTriedAt;
    private final java.util.concurrent.atomic.AtomicBoolean cityBusy = new java.util.concurrent.atomic.AtomicBoolean();
    /** Goes up every time the closed streets change (by hand or downloaded): a navigation checks its route again. */
    private final java.util.concurrent.atomic.AtomicInteger closuresVersion = new java.util.concurrent.atomic.AtomicInteger();
    /** The closures of Granada are downloaded again after this long (the city adds a few a week). */
    static final long CITY_EVERY_MS = 6 * 3600_000L;

    public boolean isCityClosuresOn() { return preferences.getBoolean("city_closures_on", true); }

    public void setCityClosuresOn(boolean on) {
        preferences.edit().putBoolean("city_closures_on", on).apply();
        log("CLOSURES option Granada = " + on);
        closuresChanged("Granada " + (on ? "on" : "off"), null);
        if (on) refreshCityClosures(0, 0, true);
    }

    /** The closures marked by hand (those already over too, until they are cleaned). */
    public synchronized List<Closures.Closure> manualClosures() { return Closures.parse(preferences.getString("closures", "")); }

    private synchronized void saveManual(List<Closures.Closure> list) { preferences.edit().putString("closures", Closures.format(list)).apply(); }

    /** A street closed by hand: bearing = the direction of travel that is closed (degrees), or -1 both; until = 0 until removed. */
    public Closures.Closure addClosure(double lat, double lon, double bearing, String street, long until) {
        Closures.Closure c = new Closures.Closure("m" + System.currentTimeMillis(), lat, lon, bearing, street, 0, until, Closures.MANUAL, true);
        synchronized (this) {
            List<Closures.Closure> l = manualClosures();
            l.removeIf(o -> !o.activeAt(System.currentTimeMillis())); // the old ones go now
            l.add(c);
            saveManual(l);
        }
        log(String.format(Locale.US, "CLOSURE added %s: %s, %s, %s", c.id, street == null ? "(sin nombre)" : street,
                bearing < 0 ? "both ways" : String.format(Locale.US, "closed towards %.0f°", bearing), until == 0 ? "until removed" : "until " + new java.util.Date(until)));
        closuresChanged("added by hand", null);
        return c;
    }

    public void removeClosure(String id) {
        Closures.Closure gone = null;
        synchronized (this) {
            List<Closures.Closure> l = manualClosures();
            for (Closures.Closure o : l) if (o.id.equals(id)) gone = o;
            if (gone != null) { l.remove(gone); saveManual(l); }
        }
        if (gone != null) { log("CLOSURE removed " + id); closuresChanged("removed by hand", gone); }
    }

    /** The closures of Granada last downloaded (from the file the first time). */
    List<Closures.Closure> cityList() {
        List<Closures.Closure> c = cityClosures;
        if (c == null) {
            java.io.File f = cityFile();
            try (InputStream in = new java.io.FileInputStream(f)) { c = Closures.parse(new String(readAll(in), StandardCharsets.UTF_8)); }
            catch (IOException e) { c = new java.util.ArrayList<>(); }
            cityClosures = c;
        }
        return c;
    }

    private java.io.File cityFile() { return new java.io.File(new java.io.File(getFilesDir(), "closures"), "granada.tsv"); }

    /** Every closed street in force now: by hand, and the city's if that is on. */
    public List<Closures.Closure> activeClosures() {
        List<Closures.Closure> all = new java.util.ArrayList<>(manualClosures());
        if (isCityClosuresOn()) all.addAll(cityList());
        List<Closures.Closure> r = rehearsalClosures;
        if (dryRun && r != null) all.addAll(r);
        return Closures.active(all, System.currentTimeMillis());
    }

    /** For the settings: how many closures of Granada there are and how old, or why there are none. */
    public String cityClosuresInfo() {
        if (!isCityClosuresOn()) return "Desactivado";
        if (cityBusy.get()) return "Descargando…";
        long at = preferences.getLong("city_closures_at", 0);
        String err = cityClosuresError;
        if (at == 0) return err != null ? "Sin datos (" + err + ")" : "Se descarga al preparar una ruta en Granada";
        int total = 0, warn = 0;
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Closures.Closure c : Closures.active(cityList(), System.currentTimeMillis())) {
            if (!ids.add(GranadaClosures.cityId(c.id))) continue;
            if (c.avoid) total++; else warn++;
        }
        long h = (System.currentTimeMillis() - at) / 3600_000L;
        return total + " cortes totales (se esquivan) y " + warn + " parciales o con horario (solo aviso), de hace "
                + (h < 1 ? "menos de 1 h" : h + " h") + (err != null ? " · " + err : "");
    }

    /**
     * After a change: the warnings are worked out again, and a route prepared on the phone is calculated again if it goes through a closed
     * street now, or if the closure just removed was near it (the route may have gone round it).
     */
    private void closuresChanged(String why, Closures.Closure removed) {
        closuresVersion.incrementAndGet();
        trafficVersion.incrementAndGet(); // the incidents on the route include the closures of the city
        log("CLOSURES changed: " + why);
        if (navRunning) return; // the navigation checks its own route
        NavSnap s = navSnap;
        LiveRouter.Result p = prepared;
        if (s.phase != NavPhase.READY || p == null || p.route == null) return;
        boolean through = !Closures.goneThrough(activeClosures(), p.route, ORIGIN_LAT, ORIGIN_LON, 0, false).isEmpty();
        boolean wasNear = false;
        if (removed != null) {
            double[] a = localOf(removed.lat, removed.lon);
            wasNear = p.route.project(a[0], a[1], 0)[1] < 500;
        }
        if (!through && !wasNear) return; // a change that does not touch this route
        log("CLOSURES: the prepared route is calculated again");
        if (gpxPlan != null && lastGpxXml != null) loadGpx(lastGpxXml, lastGpxFile, true, gpxReversed);
        else if (liveDest != null) prepareRoute(true);
    }

    private static String httpGet(String url) throws IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(15_000);
            c.setReadTimeout(20_000);
            c.setRequestProperty("User-Agent", "iBDoe/1.0 (Android navigation app)"); // generic: nothing about the user
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) { return new String(readAll(in), StandardCharsets.UTF_8); }
        } finally {
            c.disconnect();
        }
    }

    /**
     * Downloads the closures of Granada in the background (its list, and the page of each closure not seen before, 0,4 s apart): only
     * near Granada (lat/lon; force: from the settings, anywhere), at most every 6 h, every 10 min after a failure. Not in rehearsals.
     */
    void refreshCityClosures(double lat, double lon, boolean force) {
        if (!isCityClosuresOn() || dryRun) return;
        if (!force && !GranadaClosures.covers(lat, lon)) return;
        long now = System.currentTimeMillis();
        if (!force && now - preferences.getLong("city_closures_at", 0) < CITY_EVERY_MS) return;
        if (!force && now - cityTriedAt < 10 * 60_000) return;
        if (!cityBusy.compareAndSet(false, true)) return;
        cityTriedAt = now;
        new Thread(() -> {
            long t0 = SystemClock.elapsedRealtime();
            try {
                List<GranadaClosures.Row> rows = GranadaClosures.parseList(httpGet(GranadaClosures.LIST_URL));
                if (rows.isEmpty()) throw new IOException("la web no trae ningún corte: puede que haya cambiado");
                java.util.Map<String, List<Closures.Closure>> known = new java.util.HashMap<>();
                for (Closures.Closure c : cityList()) {
                    String id = GranadaClosures.cityId(c.id);
                    if (id != null) known.computeIfAbsent(id, k -> new java.util.ArrayList<>()).add(c);
                }
                List<Closures.Closure> out = new java.util.ArrayList<>();
                int pages = 0, failed = 0, ignored = 0;
                long nowMs = System.currentTimeMillis();
                for (GranadaClosures.Row r : rows) {
                    if (!GranadaClosures.matters(r.kind, r.title) || r.until <= nowMs) { ignored++; continue; }
                    List<Closures.Closure> old = known.get(r.id);
                    if (old != null) {
                        // seen before: its points and start stay; the list may have changed its kind, its end or its title
                        for (Closures.Closure o : old) out.add(new Closures.Closure(o.id, o.lat, o.lon, -1, r.title, o.from, r.until, Closures.GRANADA, GranadaClosures.avoids(r.kind), r.kind));
                        continue;
                    }
                    if (pages > 0) sleep(400); // gently: a small municipal server
                    try {
                        out.addAll(GranadaClosures.closures(r, GranadaClosures.parseDetail(httpGet(GranadaClosures.detailUrl(r.id)))));
                        pages++;
                    } catch (IOException e) {
                        failed++;
                    }
                }
                String before = Closures.format(cityList()), after = Closures.format(out);
                java.io.File f = cityFile();
                f.getParentFile().mkdirs();
                try (java.io.OutputStream o = new java.io.FileOutputStream(f)) { o.write(after.getBytes(StandardCharsets.UTF_8)); }
                cityClosures = out;
                preferences.edit().putLong("city_closures_at", System.currentTimeMillis()).apply();
                cityClosuresError = failed > 0 ? failed + " fichas no se pudieron leer" : null;
                log(String.format(Locale.US, "CLOSURES Granada: %d in the list, %d ignored (parking, over), %d points; %d pages read, %d failed; %d ms",
                        rows.size(), ignored, out.size(), pages, failed, SystemClock.elapsedRealtime() - t0));
                if (!before.equals(after)) closuresChanged("Granada downloaded", null);
            } catch (IOException | RuntimeException e) {
                cityClosuresError = e instanceof java.net.UnknownHostException ? "sin conexión" : e instanceof java.net.SocketTimeoutException ? "no contesta" : e.getMessage();
                log("CLOSURES Granada download failed: " + e);
            } finally {
                cityBusy.set(false);
            }
        }, "city-closures").start();
    }

    private volatile Object[] closureMarksCache; // {version, origin lat, origin lon, minute, marks}

    /** The closures for the map of the phone: {e, n, bearing (-1 both), kind}; kind 0 by hand, 1 city total, 2 city only a warning. */
    public double[][] closureMarks() {
        long minute = System.currentTimeMillis() / 60_000;
        int version = closuresVersion.get();
        Object[] m = closureMarksCache;
        if (m != null && (int) m[0] == version && (double) m[1] == ORIGIN_LAT && (double) m[2] == ORIGIN_LON && (long) m[3] == minute) return (double[][]) m[4];
        List<Closures.Closure> l = activeClosures();
        double[][] out = new double[l.size()][];
        for (int i = 0; i < out.length; i++) {
            Closures.Closure c = l.get(i);
            double[] a = localOf(c.lat, c.lon);
            out[i] = new double[]{a[0], a[1], c.bearing, c.source == Closures.MANUAL ? 0 : c.avoid ? 1 : 2};
        }
        closureMarksCache = new Object[]{version, ORIGIN_LAT, ORIGIN_LON, minute, out};
        return out;
    }

    // ---- A route designed elsewhere, from a GPX file (1-dic) ----

    private volatile GpxPlan gpxPlan;

    public String gpxName() { GpxPlan g = gpxPlan; return g == null ? null : gpxTitle(g); }

    /** The name of the GPX route loaded now as the rider gave it in "Rutas guardadas" (null: the name inside the file). */
    private volatile String gpxDisplayName;
    /** The GPX route loaded now is ridden backwards (from its end to its start); and what it was loaded from, to turn it round. */
    private volatile boolean gpxReversed;
    private volatile String lastGpxXml, lastGpxFile;

    public boolean isGpxReversed() { return gpxPlan != null && gpxReversed; }

    /** "Hacerla al revés": the GPX route loaded now, planned again the other way round (not during a navigation). */
    public void reverseGpx() {
        String xml = lastGpxXml;
        if (navRunning || xml == null || gpxPlan == null) return;
        loadGpx(xml, lastGpxFile, true, !gpxReversed);
    }

    private String gpxTitle(GpxPlan g) { String d = gpxDisplayName; return d != null ? d : g.gpx.name; }

    /** A new name for a saved route; if it is the GPX route loaded now, the navigation uses it too. Null when it was not renamed. */
    public RouteStore.Entry renameRoute(RouteStore.Entry e, String name) throws java.io.IOException {
        RouteStore.Entry r = routeStore().rename(e, name);
        if (r != null) {
            log("ROUTES renamed " + e.file + " -> " + r.name);
            if (gpxPlan != null && e.file.equals(gpxStoreFile)) gpxDisplayName = r.name + (gpxReversed ? " (al revés)" : "");
        }
        return r;
    }

    private volatile String gpxStoreFile;

    /** The file of the GPX route loaded now in the saved routes (null if none, or it could not be kept). */
    public String gpxStoreFile() { return gpxPlan == null ? null : gpxStoreFile; }

    // ---- OBD2 (15-dic): read only, connected only by hand from the OBD2 tab; nothing of it goes to the display ----
    private volatile ObdLink obd;

    public synchronized ObdLink obd() {
        if (obd == null) obd = new ObdLink(new ObdLink.Host() {
            @Override public void log(String line) { NoodoeService.this.log(line); }

            @Override public android.location.Location freshFix() {
                android.location.Location f = gpsFix;
                return f != null && SystemClock.elapsedRealtime() - gpsFixAt < 3000 && f.getAccuracy() <= 35 ? f : null;
            }

            @Override public boolean useGps() { return startGps(); }

            @Override public void releaseGps() { stopGps(); }

            @Override public java.io.File folder() { return obdFolder(); }

            @Override public void ended() { releaseObdGps(); rideCheck(); }
        });
        return obd;
    }

    public java.io.File obdFolder() {
        java.io.File root = getExternalFilesDir(null);
        return new java.io.File(root != null ? root : getFilesDir(), "obd");
    }

    /** The recordings of the bike's data, newest first. */
    public List<java.io.File> obdRecordings() {
        java.io.File[] f = obdFolder().listFiles((d, n) -> n.endsWith(".csv") && n.length() == 19);
        List<java.io.File> out = new java.util.ArrayList<>();
        if (f != null) java.util.Collections.addAll(out, f);
        out.sort((a, b) -> b.getName().compareTo(a.getName()));
        return out;
    }

    public String obdAddress() { return preferences.getString("obd_address", ""); }

    public String obdName() { return preferences.getString("obd_name", ""); }

    public void setObdAdapter(String address, String name) {
        preferences.edit().putString("obd_address", address).putString("obd_name", name == null ? "" : name).apply();
        log("OBD adapter chosen: " + name);
    }

    /** Conectar (OBD2 tab). Null when it starts, else why not. */
    public String obdConnect() {
        String a = obdAddress();
        if (a.isEmpty()) return "Elige primero el adaptador OBD2.";
        if (adapter == null || !adapter.isEnabled()) return "Enciende el Bluetooth del móvil.";
        if (!hasBluetoothConnectPermission()) return "Falta el permiso de Bluetooth.";
        log("OBD connect " + obdName() + " (" + BuildConfig.VERSION_NAME + ", read only)");
        synchronized (this) { if (!obdGps) obdGps = startGps(); } // the GPS speed next to the bike's (and for "Grabar datos")
        obd().connect(a, obdName(), false);
        return null;
    }

    private boolean obdGps;

    private synchronized void releaseObdGps() {
        if (!obdGps) return;
        obdGps = false;
        stopGps();
    }

    /** adb --ez dryobd true: the same with the pretend adapter (nothing goes to Bluetooth). */
    public void obdRehearsal() {
        log("OBD rehearsal start");
        obd().connect("", "Adaptador de ensayo", true);
    }

    // ---- "Rutas guardadas" and "Grabar recorrido" ----
    private RouteStore routes;
    private volatile TrackRecorder track;
    private volatile long trackStartedAt;

    public synchronized RouteStore routeStore() {
        if (routes == null) {
            java.io.File root = getExternalFilesDir(null);
            routes = new RouteStore(new java.io.File(root != null ? root : getFilesDir(), "routes"));
        }
        return routes;
    }

    private java.io.File trackWorkFile() { return new java.io.File(routeStore().dir, ".recording.csv"); }

    public boolean isRecording() { return track != null; }

    public TrackRecorder recording() { return track; }

    /** Starts recording the ride with the GPS of the phone. Null when it started, else why not. */
    public synchronized String startRecording() {
        if (track != null) return null;
        if (!startGps()) return "Falta el permiso de ubicación.";
        try {
            recoverRecording(); // a working file left by a recording that was cut becomes a route before a new one starts
            track = new TrackRecorder(trackWorkFile(), System.currentTimeMillis());
            trackStartedAt = SystemClock.elapsedRealtime();
            rideEnd = new RideEnd();
            log("TRACK recording started");
            rideCheck();
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification("GPS en uso"));
            return null;
        } catch (java.io.IOException e) {
            stopGps();
            log("TRACK not started: " + e);
            return "No puedo grabar: " + e.getMessage();
        }
    }

    /** Milliseconds since the recording started (0 if not recording). */
    public long recordingMs() { return track == null ? 0 : SystemClock.elapsedRealtime() - trackStartedAt; }

    /** Stops and keeps the ride as a saved route called `name`. Null if nothing was recorded (too few precise positions). */
    public synchronized RouteStore.Entry stopRecording(String name) throws java.io.IOException {
        return stopRecording(name, Long.MAX_VALUE);
    }

    /** The same, keeping the positions up to `untilMs` (wall clock) only. */
    private synchronized RouteStore.Entry stopRecording(String name, long untilMs) throws java.io.IOException {
        TrackRecorder t = track;
        if (t == null) return null;
        track = null;
        stopRideWatch();
        long seconds = (SystemClock.elapsedRealtime() - trackStartedAt) / 1000;
        stopGps();
        java.io.File gpx = t.finish(routeStore().dir, name, untilMs);
        double km = t.metres() / 1000;
        if (gpx != null && untilMs != Long.MAX_VALUE) { // cut: the distance and time of what was kept
            km = GpxRoute.parse(new String(java.nio.file.Files.readAllBytes(gpx.toPath()), StandardCharsets.UTF_8)).length() / 1000;
            seconds = Math.max(0, Math.min(seconds, (untilMs - t.startMs) / 1000));
        }
        log(String.format(Locale.US, "TRACK stopped: %d points, %.0f m, %s", t.points(), km * 1000, gpx == null ? "nothing kept" : gpx.getName()));
        if (gpx == null) return null;
        return routeStore().addFile(gpx, name, RouteStore.RECORDED, km, 0, seconds, System.currentTimeMillis());
    }

    // A ride recorded with the bike connected stops by itself, without asking, when the bike has been gone 15 minutes; see
    // RideEnd. Checked every 30 s while the phone is awake and, asleep, by an alarm that wakes it.
    private volatile RideEnd rideEnd;
    private final android.os.Handler rideHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable rideTick = this::rideCheck;
    private final Object rideLock = new Object();
    private long rideAlarmAt = -1;

    private String rideAction() { return getPackageName() + ".RIDE_CHECK"; }

    private final BroadcastReceiver rideAlarmReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            synchronized (rideLock) { rideAlarmAt = -1; }
            RideEnd r = rideEnd;
            if (r != null) log(String.format(Locale.US, "TRACK alarm: bike %s", r.stopAt() < 0 ? "there" : "gone " + (SystemClock.elapsedRealtime() - r.endedAt()) / 1000 + " s"));
            rideCheck();
        }
    };

    /** Looks whether the recording is over by itself. Any thread: the stop itself runs on the main thread. */
    void rideCheck() {
        RideEnd r = rideEnd;
        if (r == null || track == null) return;
        long now = SystemClock.elapsedRealtime();
        ObdLink o = obd;
        r.bike(connected || (o != null && o.connected()), now);
        if (r.over(now)) {
            new Thread(this::endRideByItself, "ride-end").start(); // the GPX is written there, not on the main thread
            return;
        }
        rideHandler.removeCallbacks(rideTick);
        rideHandler.postDelayed(rideTick, 30_000);
        long at = r.stopAt();
        // Asleep, Android may deliver a non-exact alarm as late as 3/4 of its delay: steps of 4 minutes keep the stop close to
        // the 15 minutes. With the bike there, a look every 15 minutes (an OBD2 adapter lost while the phone sleeps).
        armRideAlarm(at >= 0 ? Math.min(at, now + 4 * 60_000) : r.bikeSeen() ? now + RideEnd.QUIET_MS : -1);
    }

    private void armRideAlarm(long at) {
        synchronized (rideLock) {
            if (at == rideAlarmAt) return;
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = PendingIntent.getBroadcast(this, 1, new Intent(rideAction()).setPackage(getPackageName()),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (at < 0) am.cancel(pi);
            else am.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi); // not exact: a few minutes late is fine
            rideAlarmAt = at;
        }
    }

    private void stopRideWatch() {
        rideEnd = null;
        rideHandler.removeCallbacks(rideTick);
        armRideAlarm(-1);
    }

    /** The bike has been gone 15 minutes and the phone has not ridden since: the ride is kept up to where it ended, without asking. */
    private void endRideByItself() {
        RouteStore.Entry e;
        synchronized (this) { // the tick and the alarm may both get here
            RideEnd r = rideEnd;
            long now = SystemClock.elapsedRealtime();
            if (r == null || track == null || !r.over(now)) return;
            long endedWall = System.currentTimeMillis() - (now - r.endedAt());
            String name = "Recorrido " + new java.text.SimpleDateFormat("d MMM HH:mm", new Locale("es", "ES")).format(new java.util.Date(endedWall));
            log(String.format(Locale.US, "TRACK stopping by itself: the bike gone and no riding for %d min", (now - r.endedAt()) / 60_000));
            try {
                e = stopRecording(name, endedWall + 30_000); // half a minute of margin: the GPS clock and ours differ a little
            } catch (java.io.IOException | RuntimeException ex) {
                log("TRACK not kept: " + ex);
                e = null;
            }
        }
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) return;
        Intent open = new Intent(this, MainActivity.class).putExtra("tab", e != null ? "rutas" : "grabar")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        manager.notify(NOTIFICATION_ID + 1, b.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle(e != null ? "Recorrido guardado: " + e.name : "Grabación parada")
                .setContentText(e != null ? String.format(new Locale("es", "ES"), "%.1f km. La moto llevaba 15 minutos desconectada.", e.km)
                        : "La moto llevaba 15 minutos desconectada. No había posiciones GPS buenas suficientes para guardarlo.")
                .setContentIntent(pi).setAutoCancel(true).build());
    }

    public synchronized void discardRecording() {
        TrackRecorder t = track;
        if (t == null) return;
        track = null;
        stopRideWatch();
        t.discard();
        stopGps();
        log("TRACK discarded");
    }

    /** A recording cut by a crash or a restart of the phone: what reached the working file becomes a saved route. */
    private synchronized void recoverRecording() {
        if (track != null) return;
        java.io.File work = trackWorkFile();
        if (!work.isFile()) return;
        try {
            String name = "Recorrido recuperado " + new java.text.SimpleDateFormat("d MMM HH:mm", new Locale("es", "ES")).format(new java.util.Date(work.lastModified()));
            java.io.File gpx = TrackRecorder.toGpx(work, routeStore().dir, name);
            if (gpx == null) { log("TRACK leftover without points, dropped"); return; }
            GpxRoute g = GpxRoute.parse(new String(java.nio.file.Files.readAllBytes(gpx.toPath()), StandardCharsets.UTF_8));
            routeStore().addFile(gpx, name, RouteStore.RECORDED, g.length() / 1000, 0, 0, System.currentTimeMillis());
            log("TRACK recovered as " + gpx.getName());
        } catch (java.io.IOException | RuntimeException e) {
            log("TRACK leftover not recovered: " + e);
        }
    }

    public GpxPlan gpxPlan() { return gpxPlan; }

    /** The BRouter map files (5 x 5 degree tiles) a box needs, e.g. W5_N40. */
    static List<String> segmentsFor(double latMin, double latMax, double lonMin, double lonMax) {
        List<String> out = new java.util.ArrayList<>();
        for (int la = (int) Math.floor(latMin / 5) * 5; la <= latMax; la += 5) {
            for (int lo = (int) Math.floor(lonMin / 5) * 5; lo <= lonMax; lo += 5) {
                out.add((lo < 0 ? "W" + (-lo) : "E" + lo) + "_" + (la < 0 ? "S" + (-la) : "N" + la));
            }
        }
        return out;
    }

    /** Reads a GPX (shared to the app or opened from a file) and makes it the route: planned in the background, shown on the phone. */
    public void loadGpx(final String xml, final String fileName) { loadGpx(xml, fileName, true, false); }

    /** `keep`: also into "Rutas guardadas" (not the GPX of a rehearsal); `reverse`: ridden from its end to its start. */
    private void loadGpx(final String xml, final String fileName, final boolean keep, final boolean reverse) {
        if (navRunning) { setTransferStatus("Termina antes la navegación para cargar otra ruta."); return; }
        refreshTraffic(false);
        refreshRadarList(false);
        final int gen = prepGen.incrementAndGet();
        retryPrep = null;
        prepared = null;
        navSnap = new NavSnap();
        setNav(NavPhase.ROUTING, "Leyendo la ruta GPX…");
        new Thread(() -> {
            try {
                GpxRoute g;
                try {
                    g = GpxRoute.parse(xml);
                } catch (RuntimeException e) {
                    log("GPX unreadable " + fileName + ": " + e);
                    setNav(NavPhase.ERROR, "No entiendo ese GPX (" + e.getMessage() + ").");
                    return;
                }
                log(String.format(Locale.US, "GPX loaded '%s' (%s): %d points, %.1f km, track=%s, named=%d%s", g.name, fileName, g.lat.length, g.length() / 1000, g.fromTrack, g.named.size(),
                        reverse ? ", REVERSED (from its end to its start)" : ""));
                String shown = null; // the name it has in "Rutas guardadas", if the rider changed it
                if (keep) {
                    try {
                        RouteStore.Entry kept = routeStore().importGpx(xml, g.name, g.length() / 1000, g.named.size(), System.currentTimeMillis());
                        gpxStoreFile = kept.file;
                        if (!kept.name.equals(g.name)) shown = kept.name;
                    } catch (java.io.IOException e) {
                        gpxStoreFile = null;
                        log("GPX not kept in the saved routes: " + e);
                    }
                } else {
                    gpxStoreFile = null;
                }
                final String title = (shown != null ? shown : g.name) + (reverse ? " (al revés)" : "");
                if (reverse) g = g.reversed(); // the copy kept in "Rutas guardadas" stays as it came
                double latMin = 90, latMax = -90, lonMin = 180, lonMax = -180;
                for (int i = 0; i < g.lat.length; i++) { latMin = Math.min(latMin, g.lat[i]); latMax = Math.max(latMax, g.lat[i]); lonMin = Math.min(lonMin, g.lon[i]); lonMax = Math.max(lonMax, g.lon[i]); }
                List<String> missing = MapStore.get(this).missingRouteMaps(latMin, latMax, lonMin, lonMax);
                if (!missing.isEmpty()) {
                    needRouteMaps(missing, () -> loadGpx(xml, fileName, keep, reverse), "la ruta «" + title + "»");
                    return;
                }
                if (keep) refreshCityClosures(g.lat[0], g.lon[0], false); // not for the GPX of a rehearsal (dryRun is set later)
                setOriginNear(g.lat[0], g.lon[0]);
                GpxPlan plan = GpxPlan.make(liveRouter(), g, ORIGIN_LAT, ORIGIN_LON, text -> setNav(NavPhase.ROUTING, text));
                if (gen != prepGen.get()) return;
                if (plan.error != null) {
                    log("GPX plan failed: " + plan.error);
                    setNav(NavPhase.ERROR, "No he podido preparar la ruta «" + title + "» (" + plan.error + ").");
                    return;
                }
                log(String.format(Locale.US, "GPX planned: passes=%d vias=%d route=%.1f km turns=%d off=%.0f m named=%d/%d ms=%d",
                        plan.passes, plan.vias, plan.result.route.total / 1000, plan.result.turns.length, plan.offMetres, plan.namedNames.size(), g.named.size(), plan.ms));
                gpxDisplayName = reverse ? title : shown;
                gpxReversed = reverse;
                lastGpxXml = xml;
                lastGpxFile = fileName;
                gpxPlan = plan;
                prepared = plan.result;
                liveDest = new double[]{g.lat[g.lat.length - 1], g.lon[g.lon.length - 1]};
                NavSnap sn = new NavSnap();
                sn.phase = NavPhase.READY;
                List<Radars.OnRoute> rl = radarsOn(plan.result.route);
                List<Incidents.OnRoute> il = incidentsOn(plan.result.route);
                // detours the route adds (one-way streets ridden the other way...) are not in offMetres, which only counts the design left out
                double extra = plan.result.route.total - g.length();
                boolean longer = extra >= 300 && extra > 0.1 * g.length();
                if (longer) log(String.format(Locale.US, "GPX route %.0f m longer than the design (%.0f m)", extra, g.length()));
                sn.message = "Ruta «" + title + "»: " + NavMap.formatDistance(plan.result.route.total) + ", " + plan.namedNames.size() + " puntos con nombre"
                        + (plan.offMetres >= 100 ? ". " + NavMap.formatDistance(plan.offMetres) + " no coinciden exactamente con tu trazado" : "")
                        + (longer ? ". Sale " + NavMap.formatDistance(extra) + " más larga que tu trazado (calles de sentido único o que no se pueden seguir"
                                + (reverse ? " al revés)" : ")") : "") + onRouteText(rl, il) + ".";
                sn.marks = marksOf(rl, il);
                sn.route = plan.result.route; sn.turns = plan.result.turns; sn.dest = liveDest; sn.motoConnected = connected && framedProtocol;
                sn.streetsAlong = streetsAlong(plan.result.route);
                sn.routeSeconds = plan.result.seconds;
                sn.roads = roadsAt(g.lat[0], g.lon[0]);
                navSnap = sn;
                setTransferStatus(sn.message);
            } catch (java.io.IOException e) {
                setNav(NavPhase.ERROR, "Error preparando la ruta: " + e.getMessage());
            }
        }, "gpx-load").start();
    }

    /** The loop of the navigation: one pass per second. `startRoute` is the route prepared for the preview (null only in the rehearsal). */
    private boolean runLiveNav(final LiveRouter.Result startRoute, final boolean phoneOnly) {
        final boolean rehearsal = dryRun;
        final boolean display = !phoneOnly; // false: nothing at all goes to the display (no BEGIN, no pictures, no 0x08)
        if (fullTestRunning || navReplayRunning || guidedRunning) { setTransferStatus("Ya hay una prueba en marcha"); return false; }
        fullTestRunning = true;
        guidedRunning = true;
        navRunning = true;
        phoneOnlyNav = phoneOnly;
        liveStop = false;
        if (display) setNavEnabled(true);
        Thread thread = new Thread(() -> {
            long begun = SystemClock.elapsedRealtime();
            android.os.PowerManager.WakeLock wake = acquireRunLock();
            boolean gpsHeld = false, finishIcon = false;
            try {
                String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
                try { navRec = new NavRecorder(new java.io.File(new java.io.File(getExternalFilesDir(null), "navlogs"), stamp)); } catch (java.io.IOException e) { log("LIVE record not available: " + e); }
                log("LIVE start " + BuildConfig.VERSION_NAME + (rehearsal ? " (rehearsal, simulated rider)" : " (real GPS)") + (phoneOnly ? " PHONE ONLY (nothing to the display)" : "")
                        + " avoidMotorways=" + isAvoidMotorways() + " avoidTolls=" + isAvoidTolls() + " radars=" + isRadarOn() + " traffic=" + isTrafficOn() + " spain=" + inSpain());
                NavMap.Roads roadData = null;
                SimRider rider = null;
                double[] dest;
                double[] start;
                LiveRouter.Result first = startRoute;
                final GpxPlan gp = gpxPlan;
                int mode = gp == null ? NAV_DEST : NAV_GPX;
                if (rehearsal) {
                    NavMap.Route baseFull, devPath;
                    try (java.io.InputStream in = openRehearsalRaw("sim2_route")) {
                        baseFull = NavMap.Route.parseAt(new String(readAll(in), StandardCharsets.UTF_8), ORIGIN_LAT, ORIGIN_LON);
                    }
                    try (java.io.InputStream in = openRehearsalRaw("sim2_dev")) {
                        devPath = NavMap.Route.parseAt(new String(readAll(in), StandardCharsets.UTF_8), ORIGIN_LAT, ORIGIN_LON);
                    }
                    rider = new SimRider(baseFull.slice(SimScenario.START, SimScenario.DEV_AT).concat(devPath));
                    double[] end = baseFull.pointAt(baseFull.total);
                    dest = latLonOf(end[0], end[1]);
                    double[] p0 = rider.pos();
                    start = latLonOf(p0[0], p0[1]);
                    first = gp != null ? gp.result : liveRouter().route(start, dest, null, ORIGIN_LAT, ORIGIN_LON);
                } else {
                    dest = liveDest;
                    if (!startGps()) { say("No puedo usar el GPS. Revisa el permiso de ubicación."); return; }
                    gpsHeld = true;
                    long t0 = SystemClock.elapsedRealtime();
                    navWaiting(NavPhase.GPS_WAIT, "Buscando la señal de GPS…", phoneOnly);
                    if (!gpsGood()) say("Buscando la señal de GPS.");
                    while (guidedRunning && !liveStop && !gpsGood() && SystemClock.elapsedRealtime() - t0 < 120_000) sleep(500);
                    if (liveStop) return;
                    android.location.Location f = gpsFix;
                    if (f == null) { say("No hay señal de GPS. Fin."); return; }
                    start = new double[]{f.getLatitude(), f.getLongitude()};
                    double[] here = localOf(start[0], start[1]);
                    if (gp != null) {
                        // a designed route is never changed: near its start it begins; farther, the rider decides
                        double toStart = GpxRoute.metres(start[0], start[1], gp.gpx.lat[0], gp.gpx.lon[0]);
                        log(String.format(Locale.US, "GPX start is %.0f m away", toStart));
                        if (toStart > GPX_START_MARGIN) {
                            Boolean go = askPhone("Estás a " + NavMap.formatDistance(toStart) + " del inicio de la ruta. ¿Te llevo hasta el inicio?",
                                    "¿Te llevo al inicio de la ruta?",
                                    "Estás a " + NavMap.formatDistance(toStart) + " del inicio de «" + gpxTitle(gp) + "». Te llevo hasta allí y, al llegar, cargo la ruta.\n\n"
                                            + "Si no, envíala a la moto cuando estés en el inicio.",
                                    "Llévame al inicio", "No, la cargo allí", 120_000);
                            if (!Boolean.TRUE.equals(go)) {
                                say("Vale. Cuando estés en el inicio de la ruta, vuelve a enviarla a la moto.");
                                return;
                            }
                            mode = NAV_TO_START;
                            say("Calculando el camino hasta el inicio de la ruta.");
                            first = liveRouter().route(start, new double[]{gp.gpx.lat[0], gp.gpx.lon[0]}, null, ORIGIN_LAT, ORIGIN_LON);
                            dest = new double[]{gp.gpx.lat[0], gp.gpx.lon[0]};
                        }
                    } else if (first == null || first.route == null || Math.hypot(first.route.e[0] - here[0], first.route.n[0] - here[1]) > 100) {
                        // the route was made some time ago: if the start is no longer here, make it again from here
                        navWaiting(NavPhase.ROUTING, "Calculando la ruta…", phoneOnly);
                        say("Calculando la ruta.");
                        first = liveRouter().route(start, dest, null, ORIGIN_LAT, ORIGIN_LON);
                    }
                }
                if (first == null || first.error != null || first.route == null) {
                    log("LIVE route failed: " + (first == null ? "none" : first.error));
                    say("No he podido calcular la ruta. Fin.");
                    return;
                }
                log(String.format(Locale.US, "LIVE route %.0f m, %d turns, %d ms, %.1f km on toll roads, %.1f km on motorways",
                        first.route.total, first.turns.length, first.ms, first.tollMetres / 1000, first.motorwayMetres / 1000));
                if (first.roundabouts != null) log("LIVE route " + first.roundabouts);
                if (first.limits != null) log("LIVE route " + first.limits);
                NavMap.Route route = first.route;
                int[][] turns = first.turns;
                final int etaMin = NavMap.minutesLeft(route.total, 11);
                if (!rehearsal) {
                    String go = display ? ". Elige Sí en la pantalla para empezar." : ".";
                    if (mode == NAV_GPX) say("Ruta " + gpxTitle(gp) + ", " + NavMap.formatDistance(route.total) + go);
                    else if (mode == NAV_TO_START) say("Te llevo al inicio de la ruta, a " + NavMap.formatDistance(route.total) + go);
                    else say("Ruta de " + NavMap.formatDistance(route.total) + ", unos " + etaMin + " minutos" + go);
                }
                if (liveStop) return;
                if (display) navWaiting(NavPhase.ROUTING, "Elige «Sí» en la pantalla de la moto…", false);
                if (display && !beginOnDisplay("begin")) {
                    // 15-dic: «Ahora no» and «Anular» both close the navigation, and the voice says so
                    int answer = lastBeginAnswer();
                    if (!liveStop) say(answer == BeginAnswer.NO ? "Has dicho que no en la pantalla. Navegación cerrada."
                            : answer == BeginAnswer.NONE ? "No has contestado en la pantalla. Navegación cerrada."
                            : "La pantalla no ha abierto la navegación. Navegación cerrada.");
                    log("LIVE end: the navigation did not open on the display (" + BeginAnswer.name(answer) + ")");
                    return;
                }
                if (!rehearsal) sayAfter(display ? "Navegación iniciada." : "Navegación iniciada, solo en el móvil.");
                java.io.File previews = new java.io.File(getExternalFilesDir(null), "navprev");
                previews.mkdirs();
                if (rehearsal) {
                    // the trip card of page 1 with short and long texts, to look at afterwards (files/navprev/card_*.png)
                    Object[][] cards = {{"18:38", 3100.0, 7, 27, 3}, {"21:05", 128_000.0, 94, 15, 0}, {"09:12", 820.0, 2, 2, 0},
                            {"18:42", 12_400.0, 22, 40, 0}, {"18:42", 5600.0, 9, 19, 0}, {"07:55", 1450.0, 4, 28, 0}};
                    StringBuilder sizes = new StringBuilder();
                    for (int k = 0; k < cards.length; k++) {
                        Object[] cd = cards[k];
                        double rem = (Double) cd[1];
                        int ic = (Integer) cd[3], ex = (Integer) cd[4];
                        android.graphics.Bitmap card = NavMap.renderJourney((String) cd[0], (Integer) cd[2], 0.35 + 0.1 * k, Page1.leftText(rem), ic, ex, Page1.shortText(ic, ex));
                        try { sizes.append(' ').append(ContentGenerator.plainPng(card).data.length); }
                        catch (IllegalStateException tooBig) { sizes.append(" TOO-BIG"); }
                        savePng(previews, card, "card_" + k);
                        card.recycle();
                    }
                    log("LIVE rehearsal trip cards (bytes):" + sizes);
                }
                NavMap.View view = null, ovView = null;
                int curId = 0, curOv = 0, curSum = 0, sumTick = -99, sumCount = 0, regenTick = 0, regens = 0, failures = 0, tick = 0, previewsSaved = 0;
                int curJ = 0, curC = 0, curN = 0, juncKey = -1, announced = 0, announcedIdx = -1, routeGen = 0, offTicks = 0, recalcs = 0, gpsMissed = 0;
                boolean relink = false, dryCutDone = false, lost = false, arrived = false, joined = false, autoEnd = false;
                int stillTicks = 0, arrivedTick = -1;
                long lastStatusMs = 0;
                long noLostUntil = 0, lastFixLog = 0;
                double sp = 0, curSpeed = rehearsal ? 12 : 0, movedSince = 0;
                Eta eta = new Eta(); // 10-dic: the arrival steady (with the speed of the moment it danced every second)
                long lastTickMs = SystemClock.elapsedRealtime(), recalcAt = 0;
                String curName = null, nextName = null, lastStreet = null;
                long skipMask = 0;
                android.location.Location lastGoodFix = null;
                double[] pos = rehearsal ? rider.pos() : localOf(start[0], start[1]);
                double heading = rehearsal ? rider.heading() : route.bearingAt(0);
                final java.util.concurrent.atomic.AtomicReference<LiveRouter.Result> recalcResult = new java.util.concurrent.atomic.AtomicReference<>();
                final java.util.concurrent.atomic.AtomicBoolean recalcBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
                double[] destNow = dest;
                // GPX: where the rider left the route, how far he has gone off it, when he was asked; the named points in order
                double leftAt = 0, offDist = 0, askedAt = 0, offWarned = 0;
                final double[] namedS;
                final String[] namedN;
                if (gp != null) {
                    Integer[] order = new Integer[gp.namedS.size()];
                    for (int i = 0; i < order.length; i++) order[i] = i;
                    java.util.Arrays.sort(order, (x, y) -> Double.compare(gp.namedS.get(x), gp.namedS.get(y)));
                    namedS = new double[order.length];
                    namedN = new String[order.length];
                    for (int i = 0; i < order.length; i++) { namedS[i] = gp.namedS.get(order[i]); namedN[i] = gp.namedNames.get(order[i]); }
                } else {
                    namedS = new double[0];
                    namedN = new String[0];
                }
                int namedNext = 0;
                while (namedNext < namedS.length && namedS[namedNext] < 30) namedNext++; // the start itself is not announced
                // cameras and incidents on the route: worked out again when the route or the downloaded incidents change
                NavMap.Route extrasRoute = null;
                int extrasTraffic = -1;
                List<Radars.OnRoute> radarsAhead = new java.util.ArrayList<>();
                List<Incidents.OnRoute> incidentsAhead = new java.util.ArrayList<>();
                double[][] marks = null;
                List<Radars.Radar> fakeRadars = null;
                List<Incidents.Incident> fakeIncidents = null;
                final java.util.Set<String> warned = new java.util.HashSet<>();
                rehearsalClosures = null;
                int closuresSeen = closuresVersion.get();
                int phoneShots = 0;
                // the display in the navigation right now: when the link drops the navigation goes on by voice (and on the phone) while the
                // display is looked for; when it answers again the navigation is opened on it again (4-dic: it ended after 60 s instead)
                boolean screen = display, screenGiveUp = false;
                long screenLostAt = 0, lastLinkTry = 0, lastBtWarn = 0;
                int fakeBackTick = -1;
                final java.util.concurrent.atomic.AtomicReference<Boolean> reopenResult = new java.util.concurrent.atomic.AtomicReference<>();
                final java.util.concurrent.atomic.AtomicBoolean reopenBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
                // lite41 (8-dic): page 1 = the trip, the small map or the roundabout; page 3 = the whole route with a green dot; page 4 =
                // "end the navigation" (5 s on it ends it); the pictures again only when what they show changes (stopped: nothing)
                int p1Mode = -1, p1Turn = -1, p1Gen = -1, p1Saved = 0, endUp = 0, page4Tick = 0, parkTicks = 0, page4HintTick = 0;
                long p1Key = -1, p1At = 0, page4Since = 0, ovAt = 0;
                double p1Heading = 0;
                double[] p1Pos = null, ovFrame = null, parkAt = null;
                String p1TripKey = null, topKey = null, bottomKey = null, sumKey = null;
                NavMap.Route ovRoute = null;
                boolean ovLost = false, endByPage = false, sawOtherPage = false;
                while (guidedRunning && !liveStop && tick < (rehearsal ? 1800 : 21600)) {
                    if (screen && dryRun && dryLinkCut && !dryCutDone && tick == 25) { dryCutDone = true; relink = true; }
                    if (relink) {
                        relink = false;
                        if (!rehearsal && (arrived || route.total - sp < 150)) {
                            log("LINK lost near the destination: the bike was switched off; navigation ends");
                            say("Moto desconectada al llegar. Navegación terminada.");
                            guidedRunning = false;
                            break;
                        }
                        screen = false; screenLost = true; screenGiveUp = false;
                        screenLostAt = SystemClock.elapsedRealtime(); lastLinkTry = 0;
                        fakeBackTick = rehearsal ? tick + 3 : -1;
                        clearNavigationSessionState();
                        log("LINK lost during navigation (navigation sends failed); going on by voice, looking for the display");
                        say("Conexión con la pantalla perdida. Sigo por voz mientras la busco.");
                        curId = 0; curOv = 0; curSum = 0; curJ = 0; curC = 0; curN = 0; curName = null; nextName = null; p1Mode = -1; p1Key = -1; topKey = null; bottomKey = null; sumKey = null; ovRoute = null; endUp = 0; page4Since = 0; sawOtherPage = false;
                        view = null; ovView = null; sumTick = -99; juncKey = -1; failures = 0;
                        lastTickMs = SystemClock.elapsedRealtime();
                        continue;
                    }
                    if (display && !screen && !screenGiveUp) {
                        long nowMs = SystemClock.elapsedRealtime();
                        Boolean back = reopenResult.getAndSet(null);
                        if (back != null) {
                            if (back) {
                                screen = true; screenLost = false;
                                curId = 0; curOv = 0; curSum = 0; curJ = 0; curC = 0; curN = 0; curName = null; nextName = null; p1Mode = -1; p1Key = -1; topKey = null; bottomKey = null; sumKey = null; ovRoute = null; endUp = 0; page4Since = 0; sawOtherPage = false;
                                view = null; ovView = null; sumTick = -99; juncKey = -1; failures = 0;
                                log("LINK resume done " + (nowMs - screenLostAt) + " ms after the cut");
                                say("Navegación de nuevo en la pantalla.");
                            } else if (lastBeginAnswer() == BeginAnswer.NO) {
                                // 15-dic: «Ahora no» and «Anular» close the navigation
                                log("LINK the rider said no on the display (status " + lastBeginStatus + " after " + lastBeginMs + " ms): navigation closed");
                                say("Has dicho que no en la pantalla."); // and after the loop: "Navegación terminada."
                                liveStop = true;
                                break;
                            } else {
                                screenGiveUp = true;
                                log("LINK the display did not take the navigation back (status " + lastBeginStatus + "); voice only from now on");
                                say("La pantalla no ha vuelto a la navegación. Sigo solo por voz.");
                            }
                        } else if (!reopenBusy.get()) {
                            boolean linkUp = rehearsal ? fakeBackTick >= 0 && tick >= fakeBackTick : connected && framedProtocol;
                            if (linkUp) {
                                log("LINK restored " + (nowMs - screenLostAt) + " ms after the cut; reopening the navigation");
                                say("Pantalla encontrada. Elige Sí en la pantalla para volver a ver la navegación.");
                                reopenBusy.set(true);
                                final long cutAt = screenLostAt;
                                new Thread(() -> {
                                    try { reopenResult.set(reopenOnDisplay(cutAt)); }
                                    finally { reopenBusy.set(false); }
                                }, "relink").start();
                            } else if (!rehearsal && nowMs - lastLinkTry >= 5_000) {
                                // the automatic reconnection gives up after 3 quick attempts: during a navigation it is tried again every 5 s
                                lastLinkTry = nowMs;
                                if (adapter == null || !adapter.isEnabled()) {
                                    if (lastBtWarn == 0 || nowMs - lastBtWarn >= 180_000) {
                                        lastBtWarn = nowMs;
                                        log("LINK the Bluetooth of the phone is off");
                                        say("El Bluetooth del móvil está apagado. Enciéndelo para volver a ver la navegación en la pantalla.");
                                    }
                                } else if (!connected && !connectionAttemptInProgress.get()) {
                                    requestConnection("navigation: looking for the display", false);
                                }
                            }
                        }
                    }
                    if (reopened) {
                        reopened = false;
                        curId = 0; curOv = 0; curSum = 0; curJ = 0; curC = 0; curN = 0; curName = null; nextName = null; p1Mode = -1; p1Key = -1; topKey = null; bottomKey = null; sumKey = null; ovRoute = null; endUp = 0; page4Since = 0; sawOtherPage = false;
                        view = null; ovView = null; sumTick = -99; juncKey = -1; failures = 0;
                        lastTickMs = SystemClock.elapsedRealtime();
                    }
                    long tickStart = SystemClock.elapsedRealtime();
                    double[] wanted = liveDest;
                    if (!rehearsal && wanted != null && wanted != destNow) {
                        double[] a = localOf(wanted[0], wanted[1]), b = localOf(destNow[0], destNow[1]);
                        boolean moved = Math.hypot(a[0] - b[0], a[1] - b[1]) > 10;
                        destNow = wanted;
                        if (moved) {
                            mode = NAV_DEST; // a new destination leaves the designed route
                            say("Nuevo destino. Calculando la ruta.");
                            log("LIVE destination changed while navigating");
                            lost = true; recalcs++; recalcAt = 0; arrived = false; regenTick = tick - SIM_REGEN_SECONDS;
                        }
                    }
                    double dt = rehearsal ? 1.0 : (tickStart - lastTickMs) / 1000.0;
                    lastTickMs = tickStart;
                    // where we are: the simulated rider, or the latest GPS fix
                    if (rehearsal) {
                        if (tick > 0) rider.s += curSpeed * dt;
                        pos = rider.pos(); heading = rider.heading();
                        // phone only (no page 4 to end it): the rider rides away from the destination after arriving, 40 m a second
                        if (phoneOnly && arrived) pos = new double[]{pos[0] + 40 * (tick - arrivedTick), pos[1]};
                    } else {
                        android.location.Location f = gpsFix;
                        if (f != null && f.getAccuracy() > 50) {
                            if (tickStart - lastFixLog > 5000) { lastFixLog = tickStart; log(String.format(Locale.US, "GPSFIX ignored accuracy=%.0f m", f.getAccuracy())); }
                            f = null; // too imprecise: keep the last good position
                        }
                        if (f == null || tickStart - gpsFixAt > 4000) {
                            if (++gpsMissed == 6) say("Sin señal de GPS.");
                        } else {
                            if (gpsMissed >= 6) say("GPS recuperado.");
                            gpsMissed = 0;
                            pos = localOf(f.getLatitude(), f.getLongitude());
                            if (f.hasBearing() && f.getSpeed() > 2.0f) heading = f.getBearing();
                            if (tickStart - lastFixLog > 5000) {
                                lastFixLog = tickStart;
                                log(String.format(Locale.US, "GPSFIX lat=%.6f lon=%.6f acc=%.0f speed=%.1f bearing=%.0f", f.getLatitude(), f.getLongitude(), f.getAccuracy(), f.getSpeed(), f.getBearing()));
                            }
                            curSpeed = f.hasSpeed() ? (curSpeed <= 0 ? f.getSpeed() : 0.7 * curSpeed + 0.3 * f.getSpeed()) : curSpeed;
                            lastGoodFix = f;
                        }
                    }
                    {
                        double[] ll = latLonOf(pos[0], pos[1]);
                        NavMap.Roads rr = roadsAt(ll[0], ll[1]);
                        if (rr != null || roadData == null) roadData = rr;
                    }
                    // progress along the route, route lost and recalculation (real engine, in the background). Only a little ahead of the last
                    // progress (what he can have ridden since, plus a margin): a loop or an out-and-back route also passes near here later on
                    movedSince += curSpeed * dt;
                    eta.ride(curSpeed, dt);
                    long wallNow = System.currentTimeMillis();
                    double[] pr = route.projectAhead(pos[0], pos[1], sp, 300 + 2 * movedSince);
                    // once at the destination nothing is "lost" any more (10-dic: riding on after arriving it said "Te has salido de
                    // la ruta" and "Haz un cambio de sentido" twice); going away from it ends the navigation, further down
                    if (!lost && !arrived) {
                        if (pr[1] <= LIVE_OFF_METERS) { sp = pr[0]; offTicks = 0; joined = true; movedSince = 0; } else offTicks++;
                        // before reaching the route for the first time (start from a garage, a car park...) only a long way away counts as lost;
                        // right after a new route a bigger margin avoids a loop of recalculations
                        double limit = !joined ? 120 : (SystemClock.elapsedRealtime() < noLostUntil ? 80 : LIVE_OFF_METERS);
                        if (pr[1] <= limit) offTicks = 0;
                        if (offTicks >= LIVE_OFF_TICKS && (rehearsal || curSpeed > 1.5 || !joined)) {
                            lost = true;
                            recalcs++;
                            if (mode == NAV_GPX) {
                                leftAt = sp; offDist = 0; askedAt = 0; offWarned = 0;
                                say("Te has salido de la ruta. Da la vuelta cuando puedas.");
                            } else {
                                say("Te has salido de la ruta. Recalculando.");
                            }
                            log(String.format(Locale.US, "LIVE route lost: %.0f m from the route at progress %.0f m; %s", pr[1], sp, mode == NAV_GPX ? "GPX: no recalculation" : "recalculating"));
                            regenTick = tick - SIM_REGEN_SECONDS;
                            recalcAt = 0;
                        }
                    }
                    // a street closed now (by hand or downloaded) on the route still to ride: calculated again around it; never a designed route
                    int closuresNow = closuresVersion.get();
                    if (closuresNow != closuresSeen) {
                        closuresSeen = closuresNow;
                        if (!lost && !arrived && mode != NAV_GPX) {
                            List<Closures.Closure> hit = Closures.goneThrough(activeClosures(), route, ORIGIN_LAT, ORIGIN_LON, sp + 30, false);
                            if (!hit.isEmpty()) {
                                lost = true; recalcs++; recalcAt = 0; regenTick = tick - SIM_REGEN_SECONDS;
                                say("Hay una calle cortada en la ruta. Recalculando.");
                                log("LIVE closed street on the route (" + hit.get(0).id + " " + hit.get(0).name + "): recalculating");
                            }
                        }
                    }
                    if (lost && mode == NAV_GPX) {
                        // off a designed route: tell him to turn back; when he is on it again, say so; if he goes on, ask
                        offDist += curSpeed * dt;
                        double[] onRoute = route.project(pos[0], pos[1], 0); // anywhere on the route
                        if (onRoute[1] <= LIVE_OFF_METERS) {
                            boolean samePlace = onRoute[0] >= leftAt - 300 && onRoute[0] <= leftAt + 1500;
                            Boolean goOn = Boolean.TRUE;
                            if (!samePlace) {
                                goOn = askRiding("Estás en la ruta, pero en otro punto, en el kilómetro " + Math.round(onRoute[0] / 1000) + ". ¿La sigo desde aquí? Elige Sí para seguir, o Anular para cancelar la ruta.",
                                        "¿Sigo la ruta desde aquí?", "Estás en la ruta, en el km " + Math.round(onRoute[0] / 1000) + " (te saliste en el km " + Math.round(leftAt / 1000) + ").", "Seguir desde aquí", "Cancelar la ruta");
                            }
                            if (Boolean.FALSE.equals(goOn)) { say("Ruta cancelada."); liveStop = true; break; }
                            if (goOn != null) {
                                sp = onRoute[0]; lost = false; offTicks = 0; joined = true; noLostUntil = SystemClock.elapsedRealtime() + 12_000;
                                announced = 0; announcedIdx = -1; skipMask = 0; juncKey = -1; regenTick = tick - SIM_REGEN_SECONDS;
                                while (namedNext < namedS.length && namedS[namedNext] < sp - 100) namedNext++;
                                if (samePlace) say("Ya estás de nuevo en la ruta.");
                                log(String.format(Locale.US, "GPX back on the route at %.0f m (left at %.0f m, %.0f m off)", sp, leftAt, offDist));
                            }
                        } else if (offDist - askedAt >= (askedAt == 0 ? GPX_ASK_AFTER : 2 * GPX_ASK_AFTER)) {
                            askedAt = offDist;
                            Boolean back = askRiding("Llevas " + NavMap.formatDistance(offDist) + " fuera de la ruta. ¿Volvemos a ella? Elige Sí para volver, o Anular para cancelar la ruta.",
                                    "¿Volver a la ruta?", "Llevas " + NavMap.formatDistance(offDist) + " fuera de «" + gpxTitle(gp) + "».", "Volver a la ruta", "Cancelar la ruta");
                            if (Boolean.FALSE.equals(back)) { say("Ruta cancelada."); liveStop = true; break; }
                            if (Boolean.TRUE.equals(back)) {
                                // the nearest point of the route still to ride (from where he left it), never the end
                                double bestD = Double.MAX_VALUE, bestS = leftAt;
                                for (double sx = leftAt; sx <= route.total; sx += 50) {
                                    double[] q = route.pointAt(sx);
                                    double d = Math.hypot(q[0] - pos[0], q[1] - pos[1]);
                                    if (d < bestD) { bestD = d; bestS = sx; }
                                }
                                double[] target = route.pointAt(bestS);
                                double[] targetLl = latLonOf(target[0], target[1]);
                                double lead = curSpeed > 2.5 ? Math.max(25, Math.min(80, curSpeed * 3)) : 0;
                                LiveRouter.Result back2 = liveRouter().routeAhead(latLonOf(pos[0], pos[1]), heading, lead, targetLl, null, ORIGIN_LAT, ORIGIN_LON);
                                if (back2.error == null && back2.route != null) {
                                    mode = NAV_REJOIN;
                                    route = back2.route; turns = back2.turns; destNow = targetLl;
                                    sp = route.project(pos[0], pos[1], 0)[0];
                                    lost = false; offTicks = 0; joined = true; noLostUntil = SystemClock.elapsedRealtime() + 12_000;
                                    announced = 0; announcedIdx = -1; skipMask = 0; juncKey = -1; routeGen++; view = null; ovView = null; regenTick = tick;
                                    if (rehearsal) rider.follow(route);
                                    say("Te llevo de vuelta a la ruta, a " + NavMap.formatDistance(route.total) + ".");
                                    log(String.format(Locale.US, "GPX rejoin: back to %.0f m of the route, %.0f m away", bestS, route.total));
                                    if (back2.note != null) log("GPX rejoin route " + back2.note);
                                } else {
                                    say("No encuentro el camino de vuelta a la ruta.");
                                    log("GPX rejoin failed: " + back2.error);
                                }
                            } else {
                                say("Sin respuesta. Sigues fuera de la ruta.");
                            }
                        } else if (offDist - offWarned >= 300) {
                            offWarned = offDist;
                            say("Sigues fuera de la ruta.");
                        }
                    } else if (lost) {
                        LiveRouter.Result nr = recalcResult.getAndSet(null);
                        if (nr != null) {
                            if (nr.error == null && nr.route != null) {
                                log(String.format(Locale.US, "LIVE new route %.0f m, %d turns, %d ms (recalculation took %d s since lost)", nr.route.total, nr.turns.length, nr.ms,
                                        (SystemClock.elapsedRealtime() - recalcAt) / 1000));
                                if (nr.note != null) log("LIVE new route " + nr.note);
                                if (nr.closures != null) log("LIVE new route " + nr.closures);
                                if (nr.roundabouts != null) log("LIVE new route " + nr.roundabouts);
                                if (nr.limits != null) log("LIVE new route " + nr.limits);
                                route = nr.route; turns = nr.turns;
                                sp = route.project(pos[0], pos[1], 0)[0];
                                lost = false; arrived = false; stillTicks = 0; offTicks = 0; joined = true; noLostUntil = SystemClock.elapsedRealtime() + 12_000; announced = 0; announcedIdx = -1; skipMask = 0; juncKey = -1; routeGen++;
                                view = null; ovView = null; regenTick = tick;
                                if (rehearsal) rider.follow(route);
                                say("Ruta recalculada.");
                            } else {
                                log("LIVE recalculation failed: " + nr.error);
                            }
                        }
                        if (lost && !recalcBusy.get() && SystemClock.elapsedRealtime() - recalcAt >= (recalcAt == 0 ? 0 : 8_000)) {
                            recalcAt = SystemClock.elapsedRealtime();
                            recalcBusy.set(true);
                            final double[] from = latLonOf(pos[0], pos[1]);
                            final double hd = heading, lead = curSpeed > 2.5 ? Math.max(25, Math.min(80, curSpeed * 3)) : 0;
                            final double[] toNow = destNow;
                            new Thread(() -> {
                                try { recalcResult.set(liveRouter().routeAhead(from, hd, lead, toNow, null, ORIGIN_LAT, ORIGIN_LON)); }
                                catch (java.io.IOException e) { LiveRouter.Result bad = new LiveRouter.Result(); bad.error = String.valueOf(e); recalcResult.set(bad); }
                                finally { recalcBusy.set(false); }
                            }, "recalc").start();
                        }
                    }
                    if ((mode == NAV_TO_START || mode == NAV_REJOIN) && !lost && gp != null) {
                        NavMap.Route gr = gp.result.route;
                        double[] onG = gr.project(pos[0], pos[1], 0);
                        boolean there = mode == NAV_TO_START
                                ? (onG[1] <= LIVE_OFF_METERS && onG[0] < GPX_START_MARGIN) || GpxRoute.metres(latLonOf(pos[0], pos[1])[0], latLonOf(pos[0], pos[1])[1], gp.gpx.lat[0], gp.gpx.lon[0]) < 40
                                : onG[1] <= LIVE_OFF_METERS && onG[0] >= leftAt - 300;
                        if (there) {
                            Boolean load = Boolean.TRUE;
                            if (mode == NAV_REJOIN) {
                                load = askRiding("Ya estás en la ruta. ¿La cargo desde aquí? Elige Sí para seguirla, o Anular para cancelarla.",
                                        "¿Cargo la ruta desde aquí?", "Ya estás en «" + gpxTitle(gp) + "», en el km " + Math.round(onG[0] / 1000) + ".", "Cargar desde aquí", "Cancelar la ruta");
                                if (Boolean.FALSE.equals(load)) { say("Ruta cancelada."); liveStop = true; break; }
                            } else {
                                say("Ya estás en el inicio de la ruta. Cargo la ruta " + gpxTitle(gp) + ".");
                            }
                            if (load != null) {
                                log(String.format(Locale.US, "GPX %s: the designed route takes over at %.0f m", mode == NAV_TO_START ? "start reached" : "rejoined", onG[0]));
                                mode = NAV_GPX;
                                route = gr; turns = gp.result.turns; destNow = new double[]{gp.gpx.lat[gp.gpx.lat.length - 1], gp.gpx.lon[gp.gpx.lon.length - 1]};
                                sp = onG[0]; lost = false; offTicks = 0; joined = true; noLostUntil = SystemClock.elapsedRealtime() + 12_000;
                                announced = 0; announcedIdx = -1; skipMask = 0; juncKey = -1; routeGen++; view = null; ovView = null; regenTick = tick;
                                while (namedNext < namedS.length && namedS[namedNext] < sp - 100) namedNext++;
                                if (rehearsal) rider.follow(route);
                            }
                        }
                    }
                    // named points of the design: said when passing them
                    if (mode == NAV_GPX && !lost && namedNext < namedS.length && sp >= namedS[namedNext] - 60) {
                        if (sp <= namedS[namedNext] + 400) sayAfter(GpxRoute.spoken(namedN[namedNext]));
                        log("GPX named point " + namedN[namedNext] + " at " + Math.round(namedS[namedNext]) + " m");
                        namedNext++;
                    }
                    // arrival: announce it (the voice does) and stay in navigation, quiet: no recalculation and no voice from then on; more
                    // than 300 m away from the destination, the navigation ends (10-dic)
                    double toEnd = Math.hypot(pos[0] - route.e[route.e.length - 1], pos[1] - route.n[route.n.length - 1]);
                    if (!arrived) {
                        if (mode != NAV_TO_START && mode != NAV_REJOIN && !lost && route.atTheEnd(sp, pos[0], pos[1])) {
                            arrived = true; arrivedTick = tick; log("LIVE arrived at the destination");
                            page4HintTick = tick + 3; // after "Has llegado a tu destino", which empties the queue of the voice
                        }
                    } else if (toEnd > LEFT_DESTINATION) {
                        autoEnd = true;
                        log(String.format(Locale.US, "LIVE %.0f m away from the destination after arriving: navigation ends", toEnd));
                        say("Te has alejado del destino. Navegación terminada.");
                        break;
                    }
                    if (arrived) {
                        stillTicks = (rehearsal || curSpeed < 1.0) ? stillTicks + 1 : 0;
                        if (stillTicks >= (rehearsal ? 12 : 600)) { // 10 minutes stopped at the destination
                            autoEnd = true;
                            say(rehearsal ? "Fin del ensayo." : "Llevas diez minutos parado en el destino. Termino la navegación.");
                            break;
                        }
                    }
                    // page 4 = "end the navigation" (8-dic): 5 s on it, stopped, ends the navigation; another page or riding off goes on.
                    // Only once the display has shown another page in this navigation (it might open on page 4). The rehearsal "goes" to
                    // page 4 one second after arriving.
                    if (page4HintTick > 0 && tick >= page4HintTick) {
                        page4HintTick = 0;
                        if (screen && arrived && page4Since == 0) sayAfter("Para terminar la navegación, pasa a la página 4.");
                    }
                    int pageNow = rehearsal ? (arrived && tick - arrivedTick >= 4 ? 4 : 1) : navPage;
                    if (pageNow >= 1 && pageNow <= 3) sawOtherPage = true;
                    if (screen && sawOtherPage && pageNow == 4 && (rehearsal || curSpeed < 3)) {
                        if (page4Since == 0) {
                            page4Since = tickStart; page4Tick = tick;
                            log("LIVE page 4: 5 s to end the navigation");
                            say("Para terminar, quédate cinco segundos en esta página.");
                        } else if ((rehearsal ? (tick - page4Tick) * 1000L : tickStart - page4Since) >= 5000) {
                            endByPage = true;
                            log("LIVE ended from page 4");
                            break;
                        }
                    } else if (page4Since != 0) {
                        page4Since = 0;
                        log("LIVE page 4 left: the navigation goes on");
                        say("Sigues navegando.");
                    }
                    // parked with the display gone, away from the destination (8-dic: the bike switched off 1 km before it and the navigation
                    // stayed open, by voice, for 50 min): it ends after 10 minutes without moving 60 m
                    if (display && !screen && !arrived) {
                        if (parkAt == null || Math.hypot(pos[0] - parkAt[0], pos[1] - parkAt[1]) > 60) { parkAt = pos.clone(); parkTicks = 0; }
                        else if (++parkTicks >= (rehearsal ? 30 : 600)) {
                            autoEnd = true;
                            log("LIVE parked for 10 min without the display: navigation ends");
                            say("Llevas diez minutos parado y sin la pantalla. Termino la navegación.");
                            break;
                        }
                    } else {
                        parkAt = null; parkTicks = 0;
                    }
                    if (tick % 2 == 0 || lost) {
                        String street = roadData != null ? roadData.streetAt(pos[0], pos[1], heading) : null;
                        if (street != null || lost) lastStreet = street;
                    }
                    // cameras and incidents of the DGT ahead: voice, the screen of the phone and, with the display, its camera fields
                    if (!rehearsal) refreshTraffic(false);
                    if (!rehearsal && tick % 60 == 0) { double[] ll = latLonOf(pos[0], pos[1]); refreshCityClosures(ll[0], ll[1], false); }
                    if (rehearsal && fakeRadars == null && (routeGen >= 1 || tick >= 40)) {
                        // the rehearsal has its own camera, section and incident, on the route the rider is following
                        double rem = route.total - sp;
                        double[] a = latLonOf(route.pointAt(sp + rem * 0.30)[0], route.pointAt(sp + rem * 0.30)[1]);
                        double[] b = latLonOf(route.pointAt(sp + rem * 0.45)[0], route.pointAt(sp + rem * 0.45)[1]);
                        double[] c = latLonOf(route.pointAt(sp + rem * 0.65)[0], route.pointAt(sp + rem * 0.65)[1]);
                        double[] d = latLonOf(route.pointAt(sp + rem * 0.85)[0], route.pointAt(sp + rem * 0.85)[1]);
                        fakeRadars = new java.util.ArrayList<>();
                        fakeRadars.add(new Radars.Radar(Radars.FIXED, a[0], a[1], a[0], a[1], 50, "ensayo"));
                        fakeRadars.add(new Radars.Radar(Radars.SECTION, b[0], b[1], c[0], c[1], 40, "ensayo"));
                        fakeIncidents = new java.util.ArrayList<>();
                        fakeIncidents.add(new Incidents.Incident("ensayo-1", "obras con carril cortado", "GR-ensayo", "Granada", new double[]{d[0]}, new double[]{d[1]}, false));
                        extrasRoute = null;
                        log("RADARS rehearsal: a camera, a section and an incident ahead");
                    }
                    if (rehearsal && mode == NAV_DEST && rehearsalClosures == null && !lost && routeGen >= 1 && route.total - sp > 500) {
                        // and a street closed now, 250 m ahead on the route: the navigation must go round it
                        double[] q = route.pointAt(sp + 250), ll = latLonOf(q[0], q[1]);
                        List<Closures.Closure> rc = new java.util.ArrayList<>();
                        rc.add(new Closures.Closure("ensayo", ll[0], ll[1], -1, "Calle del ensayo", 0, 0, Closures.MANUAL, true));
                        rehearsalClosures = rc;
                        closuresVersion.incrementAndGet();
                        log(String.format(Locale.US, "CLOSURES rehearsal: a street closed 250 m ahead (at %.0f m of the route)", sp + 250));
                    }
                    int trafficNow = trafficVersion.get();
                    if (route != extrasRoute || trafficNow != extrasTraffic) {
                        extrasRoute = route;
                        extrasTraffic = trafficNow;
                        radarsAhead = rehearsal ? filterSections(Radars.along(fakeRadars, route, ORIGIN_LAT, ORIGIN_LON)) : radarsOn(route);
                        incidentsAhead = rehearsal ? Incidents.along(fakeIncidents, route, ORIGIN_LAT, ORIGIN_LON) : incidentsOn(route);
                        marks = marksOf(radarsAhead, incidentsAhead);
                        log("RADARS on the route: " + radarsAhead.size() + " cameras/sections, " + incidentsAhead.size() + " incidents");
                    }
                    String radarText = null, incidentText = null;
                    int camDist = -1, camLimit = 0;
                    if (!lost && isRadarOn()) {
                        int alert = radarAlertMetres();
                        for (Radars.OnRoute o : radarsAhead) {
                            Radars.Radar r = o.radar;
                            String key = System.identityHashCode(r) + ":";
                            boolean section = r.kind == Radars.SECTION;
                            if (section && sp >= o.s - 10 && sp <= o.end) {
                                if (warned.add(key + "in")) sayAfter("Empieza el tramo de velocidad media" + (r.limit > 0 ? ". Límite " + r.limit + "." : "."));
                                radarText = "Tramo de velocidad media" + (r.limit > 0 ? " · " + r.limit + " km/h" : "") + " · quedan " + NavMap.formatDistance(o.end - sp);
                                camDist = (int) Math.round(o.end - sp); camLimit = r.limit;
                                break;
                            }
                            if (section && sp > o.end) {
                                if (warned.contains(key + "in") && warned.add(key + "end")) sayAfter("Fin del tramo de velocidad media.");
                                continue;
                            }
                            if (sp > o.s + 15) continue; // passed
                            double ahead = o.s - sp;
                            if (ahead > alert) break; // in order: the rest are farther
                            int m = (int) Math.max(0, Math.round(ahead / 50.0) * 50);
                            radarText = (section ? "Tramo de velocidad media" : "Radar fijo") + " a " + NavMap.formatDistance(Math.max(0, ahead)) + (r.limit > 0 ? " · " + r.limit + " km/h" : "");
                            camDist = (int) Math.round(Math.max(0, ahead)); camLimit = r.limit;
                            if (warned.add(key + "warn") && ahead > 30) sayAfter(Radars.spoken(r, Math.max(50, m)));
                            break;
                        }
                    }
                    if (!lost && (isTrafficOn() || isCityClosuresOn())) {
                        for (Incidents.OnRoute o : incidentsAhead) {
                            double ahead = o.s - sp;
                            if (ahead < -50) continue;
                            if (ahead > 5000) break;
                            Incidents.Incident inc = o.incident;
                            incidentText = Character.toUpperCase(inc.what.charAt(0)) + inc.what.substring(1) + (inc.road.isEmpty() ? "" : " · " + inc.road)
                                    + " · " + (ahead <= 0 ? "aquí" : "a " + NavMap.formatDistance(ahead));
                            if (ahead <= 300) { if (warned.add(inc.id + ":near") && ahead > 0) { warned.add(inc.id + ":far"); sayAfter(Incidents.spoken(inc, Math.max(50, (int) (Math.round(ahead / 50.0) * 50)))); } }
                            else if (ahead <= 2000 && warned.add(inc.id + ":far")) sayAfter(Incidents.spoken(inc, (int) (Math.round(ahead / 100.0) * 100)));
                            break;
                        }
                    }
                    // page 3 (8-dic): the whole route with the north up; where he is (on the route or off it) is the display's own blue dot,
                    // moved every second with X/Y. A new picture when the route changes, the dot nears the edge, or a minute riding (the
                    // line "quedan ... · arrival"): stopped, nothing is sent again.
                    int oldId = 0, oldOv = 0, oldSum = 0, oldJ = 0, oldC = 0, oldN = 0;
                    long upMs = 0;
                    boolean regen = false;
                    // stopped, the GPS still wanders a few metres: only a real move (25 m) counts then
                    boolean stopped = !rehearsal && curSpeed < 0.8;
                    float[] px3 = ovFrame == null ? null : NavMap.overviewPx(ovFrame, pos[0], pos[1]);
                    if (screen) {
                        boolean edge = px3 != null && Math.hypot(px3[0] - NavMap.CENTER, px3[1] - NavMap.CENTER) > 195;
                        regen = curId == 0 || ovRoute != route || ovLost != lost || edge || (!stopped && tickStart - ovAt >= 60_000);
                    }
                    if (regen) {
                        double left = Math.max(0, route.total - sp);
                        android.graphics.Bitmap bmp = NavMap.renderOverview(route, roadData, sp, pos, lost,
                                "quedan " + NavMap.formatDistance(left) + "  ·  " + eta.clock(left, wallNow), false);
                        if (previewsSaved < 4 || (lost && previewsSaved < 6)) {
                            android.graphics.Bitmap pv = NavMap.renderOverview(route, roadData, sp, pos, lost, "quedan " + NavMap.formatDistance(left), true);
                            savePng(previews, pv, String.format(Locale.US, "p3_%03d%s", previewsSaved++, lost ? "L" : ""));
                            pv.recycle();
                        }
                        ContentGenerator.GeneratedFile file = ContentGenerator.navigationMap(bmp, 75);
                        bmp.recycle();
                        int newId = curId == 1 ? 2 : 1;
                        upMs = guidedUpload("LIVE page 3 sp=" + (int) sp + " id " + newId, file, newId);
                        if (upMs < 0) {
                            sleepSim(1500);
                            guidedDelete("LIVE retry id " + newId, newId);
                            upMs = guidedUpload("LIVE page 3 retry id " + newId, file, newId);
                        }
                        if (upMs < 0 && !dryRun && !connected) { relink = true; continue; }
                        if (upMs < 0) {
                            if (++failures >= 3) { log("LIVE aborted: 3 failed uploads"); guidedRunning = false; break; }
                        } else {
                            failures = 0;
                            oldId = curId; curId = newId;
                            ovRoute = route; ovLost = lost; ovFrame = NavMap.overviewFrame(route, pos); ovAt = tickStart;
                            px3 = NavMap.overviewPx(ovFrame, pos[0], pos[1]);
                            regens++;
                        }
                    }
                    // page 4: the five pictures of the countdown (ids 13..17 = 5..1 s), once, one a second after the first page 3
                    if (screen && curId != 0 && !regen && endUp < 5) {
                        android.graphics.Bitmap eb = NavMap.renderEndCountdown(5 - endUp);
                        if (rehearsal && endUp == 0) savePng(previews, eb, "p4_end5");
                        ContentGenerator.GeneratedFile fe = ContentGenerator.navigationMap(eb, 80);
                        eb.recycle();
                        if (guidedUpload("LIVE page 4 countdown " + (5 - endUp) + " id " + (13 + endUp), fe, 13 + endUp) >= 0) endUp++;
                        else if (!dryRun && !connected) { relink = true; continue; }
                    }
                    // page 2 summary card: at most every 5 s, and only when what it shows changes (stopped: once a minute, the arrival)
                    if (screen && curId != 0 && !lost && tick - sumTick >= 5) {
                        double remaining = route.total - sp;
                        int minutes = eta.minutes(remaining, wallNow);
                        String arrival = eta.clock(remaining, wallNow);
                        int[] nn = ReplayRoute.nextFull(turns, (int) route.total, (int) sp);
                        String sk = NavMap.formatDistance(remaining) + "|" + arrival + "|" + minutes + "|" + nn[1] + "|" + nn[2] + "|" + NavMap.formatDistance(nn[0]) + "|" + lastStreet;
                        if (!sk.equals(sumKey)) {
                            android.graphics.Bitmap sb = NavMap.renderSummary(remaining, route.total, arrival, minutes,
                                    "Siguiente giro en " + NavMap.formatDistance(nn[0]), nn[1], nn[0], nn[2], lastStreet);
                            ContentGenerator.GeneratedFile fileSum = ContentGenerator.navigationMap(sb, SIM_JPEG_QUALITY);
                            sb.recycle();
                            int newSum = curSum == 5 ? 6 : 5;
                            long upSum = guidedUpload("LIVE summary id " + newSum, fileSum, newSum);
                            if (upSum < 0) {
                                guidedDelete("LIVE retry summary id " + newSum, newSum);
                                upSum = guidedUpload("LIVE summary retry id " + newSum, fileSum, newSum);
                            }
                            if (upSum >= 0) { oldSum = curSum; curSum = newSum; sumTick = tick; sumCount++; sumKey = sk; }
                            else if (++failures >= 5) { log("LIVE aborted: summary uploads failed"); guidedRunning = false; break; }
                        }
                    }
                    // page 1 (8-dic): the centre (265 PNG, ids 7/8) = the trip far from the next manoeuvre, the small map from 500 m in three
                    // steps, the roundabout with its exit from 100 m before it until out of it; thin strips over it: the next street and what
                    // comes after (top, ids 11/12), the current street and the arrival or the OSM speed limit (bottom, ids 9/10)
                    if (lost) {
                        if (curJ != 0) { oldJ = curJ; curJ = 0; }
                        if (curC != 0) { oldC = curC; curC = 0; }
                        if (curN != 0) { oldN = curN; curN = 0; }
                        p1Mode = -1; p1Key = -1; topKey = null; bottomKey = null;
                    } else if (screen && curId != 0) {
                        int[] nj = ReplayRoute.nextFull(turns, (int) route.total, (int) sp);
                        int ni = nj[3];
                        double since = ni > 0 ? sp - turns[ni - 1][0] : 1e9;
                        double[] lastRing = ni > 0 ? route.ringNear(turns[ni - 1][0], LiveRouter.RING_MARGIN) : null;
                        int rb = Page1.roundabout(turns, ni, sp, lastRing == null ? Double.NaN : lastRing[1]);
                        int m = rb >= 0 ? Page1.ROUNDABOUT : Page1.mode(nj[0], since, p1Mode, ni == p1Turn && routeGen == p1Gen);
                        p1Turn = ni; p1Gen = routeGen;
                        double remaining = Math.max(0, route.total - sp);
                        String arrival = eta.clock(remaining, wallNow);
                        int minutes = eta.minutes(remaining, wallNow);
                        android.graphics.Bitmap pic = null;
                        String what = null;
                        long key = -1;
                        if (m == Page1.ROUNDABOUT) {
                            key = routeGen * 1000L + rb;
                            if (p1Mode != m || p1Key != key) {
                                int[] t = turns[rb];
                                double[] ring = route.ringNear(t[0], LiveRouter.RING_MARGIN);
                                double angle = Double.NaN; // where the exit road goes, from the route itself
                                if (ring != null && ring[0] > 15 && ring[1] + 15 < route.total) {
                                    angle = LiveRouter.angleDiff(route.bearingAt(ring[1] + 10), route.bearingAt(ring[0] - 10));
                                }
                                pic = NavMap.renderRoundabout(t[3], angle);
                                what = "roundabout exit " + t[3] + (Double.isNaN(angle) ? "" : String.format(Locale.US, " angle %.0f", angle));
                            }
                        } else if (m == Page1.TRIP) {
                            String left = Page1.leftText(remaining);
                            String tk = arrival + "|" + left + "|" + minutes + "|" + Math.round(sp / Math.max(1, route.total) * 40) + "|" + nj[1] + "|" + nj[2];
                            if (p1Mode != m || (!tk.equals(p1TripKey) && tickStart - p1At >= 3000)) {
                                pic = NavMap.renderJourney(arrival, minutes, sp / Math.max(1, route.total), left, nj[1], nj[2], Page1.shortText(nj[1], nj[2]));
                                p1TripKey = tk;
                                what = "trip " + arrival + " " + left + " " + minutes + " min";
                            }
                        } else {
                            double movedM = p1Pos == null ? Double.MAX_VALUE : Math.hypot(pos[0] - p1Pos[0], pos[1] - p1Pos[1]);
                            boolean moved = stopped ? movedM > 25 : movedM > 2 || NavMap.angleDiff(heading, p1Heading) > 4;
                            if (p1Mode != m || (moved && (tickStart - p1At >= 2000 || NavMap.angleDiff(heading, p1Heading) > 25))) {
                                pic = NavMap.renderMini(route, roadData, sp, pos, heading, Page1.MPP[m], Page1.SIZE, false, false, false);
                                what = Page1.NAMES[m];
                            }
                        }
                        if (pic != null) {
                            ContentGenerator.GeneratedFile fj = null;
                            try { fj = ContentGenerator.plainPng(pic); }
                            catch (IllegalStateException tooBig) { log("LIVE page 1 picture not sent (" + what + "): " + tooBig.getMessage()); }
                            if (rehearsal && p1Saved < 16) savePng(previews, pic, String.format(Locale.US, "p1_%02d_%s", p1Saved++, Page1.NAMES[m].replace(' ', '_')));
                            pic.recycle();
                            int newJ = curJ == 7 ? 8 : 7;
                            if (fj == null || guidedUpload("LIVE page 1 " + what + " id " + newJ, fj, newJ) >= 0) {
                                if (fj != null) { oldJ = curJ; curJ = newJ; }
                                p1Mode = m; p1Key = key; p1At = tickStart; p1Pos = pos.clone(); p1Heading = heading;
                            }
                        }
                        if (curJ != 0) {
                            // top strip: the street after the next manoeuvre (or the manoeuvre) and the one after it, small
                            String nextStreet = null;
                            if (ni < turns.length && roadData != null) {
                                double st = turns[ni][0] + 40;
                                double[] after = route.pointAt(st);
                                nextStreet = roadData.streetAt(after[0], after[1], route.bearingAt(st));
                            }
                            String topMain = ni >= turns.length ? "Destino" : nextStreet != null ? nextStreet : Page1.capital(Page1.shortText(nj[1], nj[2]));
                            String topSmall = ni >= turns.length ? null : ni + 1 < turns.length ? "después: " + Page1.shortText(turns[ni + 1][1], turns[ni + 1][3]) : "después: destino";
                            String tk = topMain + "|" + topSmall;
                            if (!tk.equals(topKey)) {
                                android.graphics.Bitmap sb2 = NavMap.renderStrip(265, 92, topMain, topSmall, 0, true);
                                if (rehearsal && p1Saved < 16) savePng(previews, sb2, String.format(Locale.US, "p1_%02d_top", p1Saved++));
                                ContentGenerator.GeneratedFile f2 = ContentGenerator.plainPng(sb2);
                                sb2.recycle();
                                int newN = curN == 11 ? 12 : 11;
                                if (guidedUpload("LIVE top strip id " + newN + " " + topMain, f2, newN) >= 0) { oldN = curN; curN = newN; topKey = tk; }
                            }
                            // bottom strip: the street he is on and the arrival (on the map and the roundabout) or the OSM speed limit
                            int limit = route.limitAt(sp);
                            String bottomSmall = m == Page1.TRIP ? (limit > 0 ? "límite del mapa" : null) : "llegada " + arrival + " · " + minutes + " min";
                            String bk = lastStreet + "|" + bottomSmall + "|" + limit;
                            if (!bk.equals(bottomKey)) {
                                android.graphics.Bitmap sb3 = NavMap.renderStrip(251, 77, lastStreet, bottomSmall, limit, false);
                                if (rehearsal && p1Saved < 16) savePng(previews, sb3, String.format(Locale.US, "p1_%02d_bottom", p1Saved++));
                                ContentGenerator.GeneratedFile f3 = ContentGenerator.plainPng(sb3);
                                sb3.recycle();
                                int newC = curC == 9 ? 10 : 9;
                                if (guidedUpload("LIVE bottom strip id " + newC + " " + lastStreet + " / " + bottomSmall + (limit > 0 ? " / " + limit : ""), f3, newC) >= 0) {
                                    oldC = curC; curC = newC; bottomKey = bk;
                                }
                            }
                        }
                    }
                    // the 0x08 of every second (also while lost, and also with the vehicle stopped: without it the display leaves the navigation after ~10 s)
                    if (curId != 0 || !screen) {
                        int[] next = ReplayRoute.nextFull(turns, (int) route.total, (int) sp);
                        if (screen) {
                        Nav n = new Nav();
                        n.distance = lost ? (mode == NAV_GPX ? (int) Math.round(pr[1]) : 0) : next[0];
                        n.icon = lost ? (mode == NAV_GPX ? 40 : 101) : next[1]; // off a designed route: "turn back" and how far the route is
                        n.blocks = 0; // a dash: for the display it is the streets to cross before the turn (15-dic); what is left is on the trip card
                        int endId = 0;
                        if (endUp > 0) {
                            long onPage4 = page4Since == 0 ? 0 : rehearsal ? (tick - page4Tick) * 1000L : tickStart - page4Since;
                            endId = 13 + (int) Math.min(endUp - 1, Math.min(4, onPage4 / 1000));
                        }
                        // page 3: the display's blue dot where he is on the whole route (kept inside its circle, as the policy wants)
                        int bx = NavMap.CENTER, by = NavMap.CENTER;
                        if (px3 != null) {
                            double dx = px3[0] - NavMap.CENTER, dy = px3[1] - NavMap.CENTER, d = Math.hypot(dx, dy), k = d > 200 ? 200 / d : 1;
                            bx = (int) Math.round(NavMap.CENTER + dx * k); by = (int) Math.round(NavMap.CENTER + dy * k);
                        }
                        n.best = curId; n.bestX = bx; n.bestY = by;
                        // page 4: the dot at the top of the countdown ring (it cannot be hidden)
                        n.map2d = endId; n.x2d = endId == 0 ? 0 : NavMap.CENTER; n.y2d = endId == 0 ? 0 : NavMap.CENTER - 70;
                        n.summary = curSum;
                        n.nextTurn = curJ; n.currentRoad = curC; n.nextRoad = curN;
                        if (camDist >= 0) { // the display draws "(limit) [camera] N m" on page 1 (seen on the bike on 24-nov, G2)
                            n.nearCamera = true; n.cameraDistance = Math.min(65535, camDist); n.speedLimit = camLimit; n.speedUnit = 0;
                        }
                        boolean ok = guidedSend("LIVE sp=" + (int) sp + " rem=" + next[0] + " icon=" + next[1], n);
                        if (!ok && !dryRun && !connected) { relink = true; continue; }
                        if (!ok && !dryRun && ++failures >= 5) { log("LIVE aborted: failed 0x08 sends"); guidedRunning = false; break; }
                        if (regen && upMs >= 0) {
                            log(String.format(Locale.US, "LIVE_REGEN #%d (page 3) sp=%.0f heading=%.0f speed=%.1f id=%d uploadMs=%d", regens, sp, heading, curSpeed, curId, upMs));
                        }
                        } else if (tick % 10 == 0) {
                            log(String.format(Locale.US, "LIVE phone sp=%.0f rem=%d icon=%d%s", sp, next[0], next[1], camDist >= 0 ? " camera@" + camDist + "m limit=" + camLimit : ""));
                        }
                        setTransferStatus(String.format(Locale.US, "Navegando: %d de %d m, siguiente giro en %d m", (int) sp, (int) route.total, next[0]));
                        if (!lost && announcedIdx != next[3]) { announcedIdx = next[3]; announced = ((skipMask >> next[3]) & 1L) != 0 ? 7 : 0; }
                        int pick = lost ? -1 : NavVoice.pick(next[0], announced);
                        if (pick >= 0) {
                            announced |= 1 << pick;
                            int idx = next[3];
                            java.util.List<int[]> follow = new java.util.ArrayList<>();
                            for (int j = idx + 1; j < turns.length && follow.size() < 2 && turns[j][0] - turns[j - 1][0] < 150; j++) {
                                follow.add(new int[]{turns[j][1], turns[j][3]});
                                skipMask |= 1L << j;
                            }
                            if (NavMap.shape(next[1])[0] == 4 && (mode == NAV_TO_START || mode == NAV_REJOIN)) {
                                // the "destination" here is the route, not the end of the trip: its arrival is announced when he gets there
                                if (NavVoice.THRESHOLDS[pick] > 30) say("En " + NavVoice.THRESHOLDS[pick] + " metros, " + (mode == NAV_TO_START ? "llegas al inicio de la ruta" : "vuelves a la ruta"));
                            } else {
                                say(NavVoice.phraseChain(next[1], next[2], NavVoice.THRESHOLDS[pick], follow.toArray(new int[0][])));
                            }
                        }
                    }
                    if (oldJ != 0) guidedDelete("LIVE old junction id " + oldJ, oldJ);
                    if (oldC != 0) guidedDelete("LIVE old current street id " + oldC, oldC);
                    if (oldN != 0) guidedDelete("LIVE old next street id " + oldN, oldN);
                    if (oldId != 0) guidedDelete("LIVE old id " + oldId, oldId);
                    if (oldOv != 0) guidedDelete("LIVE old overview id " + oldOv, oldOv);
                    if (oldSum != 0) guidedDelete("LIVE old summary id " + oldSum, oldSum);
                    {
                        NavMap.gpsOk = rehearsal || gpsGood();
                        int[] nx = ReplayRoute.nextFull(turns, (int) route.total, (int) sp);
                        NavSnap sn = new NavSnap();
                        sn.phase = arrived ? NavPhase.ARRIVED : NavPhase.NAVIGATING;
                        sn.message = lost ? (mode == NAV_GPX ? "Fuera de ruta: da la vuelta (" + NavMap.formatDistance(offDist) + " fuera)" : "Recalculando…")
                                : display && !screen ? (screenGiveUp ? "La pantalla no volvió: navegación solo por voz" : "Sin conexión con la pantalla: sigo por voz y la busco") : "";
                        sn.modeText = mode == NAV_TO_START ? "Hacia el inicio de la ruta" : mode == NAV_REJOIN ? "Volviendo a la ruta" : mode == NAV_GPX ? "Ruta: " + gpxTitle(gp) : "";
                        if (mode == NAV_GPX && namedNext < namedS.length) { sn.nextNamed = namedN[namedNext]; sn.nextNamedMetres = namedS[namedNext] - sp; }
                        sn.route = route; sn.turns = turns; sn.roads = roadData; sn.pos = pos; sn.heading = heading; sn.sp = sp;
                        sn.remaining = Math.max(0, route.total - sp); sn.speed = curSpeed; sn.lost = lost;
                        sn.gpsOk = NavMap.gpsOk; sn.motoConnected = connected || dryRun; sn.street = lastStreet;
                        sn.nextText = lost ? "" : (NavMap.shape(nx[1])[0] == 4 ? "Destino" : NavVoice.instruction(nx[1], nx[2]));
                        sn.nextMetres = lost ? -1 : nx[0];
                        sn.nextIcon = lost ? 0 : nx[1];
                        sn.nextExit = nx[2];
                        sn.etaMin = eta.minutes(sn.remaining, wallNow);
                        sn.dest = destNow;
                        sn.phoneOnly = phoneOnly;
                        sn.radarText = radarText;
                        sn.radarLimit = radarText != null ? camLimit : 0;
                        sn.incidentText = incidentText;
                        sn.marks = marks;
                        navSnap = sn;
                        if (rehearsal && radarText != null && phoneShots < 2) {
                            // the map of the phone with its marks, to look at after a rehearsal (navprev/phone_*.png; the PC tests draw nothing)
                            phoneShots++;
                            // square map (zoom 1 and 4) and the full screen of a 1080 x 2400 phone (2.625 px per dp, camera hole 100 px), upright and on its side
                            Object[][] shots = {{1.0, null, "sq"}, {4.0, null, "sq"},
                                    {1.0, PhoneMap.frameFor(1080, 2400, 2.625f, 0, 100, 0, 0), "full_v"},
                                    {1.0, PhoneMap.frameFor(2400, 1080, 2.625f, 100, 0, 0, 0), "full_h"}};
                            for (Object[] shot : shots) {
                                double z = (Double) shot[0];
                                android.graphics.Bitmap pm = PhoneMap.render(sn, z, 0, 0, 0, (PhoneMap.Frame) shot[1], closureMarks());
                                if (pm == null) continue;
                                try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(previews,
                                        String.format(Locale.US, "phone_%d_%s_z%.0f.png", phoneShots, shot[2], z)))) {
                                    pm.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                                } catch (java.io.IOException ignored) {
                                    // preview only
                                }
                                pm.recycle();
                            }
                        }
                        NavRecorder rec = navRec;
                        if (rec != null && !rehearsal) {
                            android.location.Location g = lastGoodFix;
                            if (g != null) rec.fix(System.currentTimeMillis(), g.getLatitude(), g.getLongitude(), g.getAccuracy(), g.getSpeed(), g.getBearing(), sp, sn.remaining, lost ? "lost" : arrived ? "arrived" : "route");
                        }
                        if (screen && !rehearsal && tickStart - lastStatusMs >= 10_000) { // the clock, phone GPS and battery for the display (the antenna icon on its side)
                            lastStatusMs = tickStart;
                            sendCommand(0x02, CommandFrame.WRITE, buildMobileStatus(Calendar.getInstance()), "MOBILE_STATUS");
                        }
                    }
                    tick++;
                    if (rehearsal) sleep(dryTickMs);
                    else {
                        long wait = 1000 - (SystemClock.elapsedRealtime() - tickStart);
                        if (wait > 0) sleep(wait);
                    }
                }
                finishIcon = (liveStop || autoEnd || endByPage);
                if (rehearsalClosures != null) { rehearsalClosures = null; closuresVersion.incrementAndGet(); }
                log("LIVE end arrived=" + arrived + " byUser=" + liveStop + " autoEnd=" + autoEnd + " page4=" + endByPage + " regens=" + regens + " recalculations=" + recalcs + " failures=" + failures + " ms=" + (SystemClock.elapsedRealtime() - begun));
                if (screen && finishIcon && guidedRunning && (connected || dryRun)) {
                    Nav end = new Nav(); end.distance = 0; end.icon = 104; end.blocks = 0;
                    guidedSend("LIVE end (icon 104)", end);
                    if (!autoEnd) say("Navegación terminada.");
                    sleep(rehearsal ? 50 : 3000);
                } else if (!screen && liveStop) {
                    say("Navegación terminada.");
                }
            } catch (RuntimeException | java.io.IOException error) {
                log("LIVE error: " + error);
                say("Error en la navegación. Cierro.");
            } finally {
                if (gpsHeld) stopGps();
                if (wake != null && wake.isHeld()) wake.release();
                guidedRunning = false;
                closeNavTest();
                sleep(rehearsal ? 50 : 4_000);
                setNavEnabled(false);
                fullTestRunning = false;
                navRunning = false;
                phoneOnlyNav = false;
                screenLost = false;
                liveStop = false;
                NavRecorder rec = navRec;
                navRec = null;
                if (rec != null) rec.close();
                navSnap = new NavSnap();
                log("LIVE TEST end");
            }
        }, "live-nav");
        thread.setDaemon(true);
        thread.start();
        return true;
    }

    /**
     * Rehearsal of a designed route (adb --ez drygpx true): the test route of Granada as a GPX with two named points; the simulated
     * rider leaves it, goes on until he is asked (the answers are "yes" in a rehearsal), is taken back, reloads it and arrives.
     */
    public void dryRunGpx() {
        new Thread(() -> {
            try {
                String xml;
                try (java.io.InputStream in = openRehearsalRaw("sim2_route")) { xml = new String(readAll(in), StandardCharsets.UTF_8); }
                GpxRoute plain = GpxRoute.parse(xml);
                double[] a = plain.pointAt(700), b = plain.pointAt(1150);
                String extra = String.format(Locale.US, "<wpt lat=\"%.6f\" lon=\"%.6f\"><name>Mirador del ensayo (900m)</name></wpt>"
                        + "<wpt lat=\"%.6f\" lon=\"%.6f\"><name>Fuente del ensayo</name></wpt>", a[0], a[1], b[0], b[1]);
                xml = xml.replace("<trk>", "<trk><name>Ensayo GPX</name>").replace("</gpx>", extra + "</gpx>");
                loadGpx(xml, "ensayo.gpx", false, false);
                long t0 = SystemClock.elapsedRealtime();
                while (!(gpxPlan != null && navSnap.phase == NavPhase.READY) && SystemClock.elapsedRealtime() - t0 < 30_000) sleep(200);
                log("DRYGPX plan ready=" + (gpxPlan != null) + " " + navSnap.message);
                dryRunLiveNav();
            } catch (java.io.IOException | RuntimeException e) {
                log("DRYGPX failed: " + e);
            }
        }, "dry-gpx").start();
    }

    /** adb (tests on the phone): --es gpxfile <a .gpx inside the app's own files folder> loads it as if it had been shared. */
    public void loadGpxFile(String path) { loadGpxFile(path, false); }

    /** A saved route, as it came or the other way round (`reverse`). */
    public void loadGpxFile(String path, boolean reverse) {
        try (java.io.InputStream in = new java.io.FileInputStream(path)) {
            loadGpx(new String(readAll(in), StandardCharsets.UTF_8), new java.io.File(path).getName(), true, reverse);
        } catch (java.io.IOException e) {
            log("GPX file not readable: " + e);
        }
    }

    public void dryRunLiveNav() {
        dryRunLive = true;
        dryRunGuidedTest();
        dryRunLive = false;
    }

    /** adb --ez dryphone true: the navigation with the phone only, with the simulated rider (nothing at all for the display). */
    public void dryRunPhoneNav() {
        dryPhoneOnly = true;
        dryRunLiveNav();
        dryPhoneOnly = false;
    }

    // ---- Route engine on the phone (BRouter in-process) ----
    /** Reference point of the local metres (the same one the road data and the simulated routes use). */
    static volatile double ORIGIN_LAT = 37.17, ORIGIN_LON = -3.60;

    /**
     * Moves the origin of the local metres near where the route is (far from Granada a fixed origin makes distances a few % wrong:
     * 4 % in Teruel). Only between navigations: routes and road data made before keep the old origin, so they are made again after.
     */
    synchronized void setOriginNear(double lat, double lon) {
        if (navRunning) return;
        if (GpxRoute.metres(lat, lon, ORIGIN_LAT, ORIGIN_LON) < 30_000) return;
        ORIGIN_LAT = lat;
        ORIGIN_LON = lon;
        NavMap.M_PER_DEG_LON = 111_320 * Math.cos(Math.toRadians(lat));
        roadTiles = null;      // tiles read with the old origin
        bundledRoads = null;
        log(String.format(Locale.US, "ORIGIN moved to %.4f,%.4f (%.0f m per degree of longitude)", lat, lon, NavMap.M_PER_DEG_LON));
    }

    LiveRouter liveRouter() throws java.io.IOException {
        java.io.File base = new java.io.File(getExternalFilesDir(null), "brouter");
        java.io.File profiles = new java.io.File(getFilesDir(), "brouter/profiles2");
        synchronized (this) {
            if (!profilesReady) { LiveRouter.installProfile(this, profiles); profilesReady = true; }
        }
        return new LiveRouter(profiles, new java.io.File(base, "segments4"), isAvoidMotorways(), isAvoidTolls()).withClosures(activeClosures()).inSpain(inSpain());
    }

    /** adb: --es routeprobe "lat1,lon1,lat2,lon2": computes a route with the engine on the phone and logs what it gives. */
    public void routeProbe(String spec) {
        new Thread(() -> {
            try {
                String[] p = spec.split(",");
                double[] a = {Double.parseDouble(p[0]), Double.parseDouble(p[1])}, b = {Double.parseDouble(p[2]), Double.parseDouble(p[3])};
                LiveRouter.Result r = liveRouter().route(a, b, null, ORIGIN_LAT, ORIGIN_LON);
                if (r.error != null) { log("ROUTEPROBE error=" + r.error + " ms=" + r.ms); return; }
                log(String.format(Locale.US, "ROUTEPROBE ok points=%d length=%.0f m (BRouter %d m) turns=%d ms=%d",
                        r.route.e.length, r.route.total, r.metres, r.turns.length, r.ms));
                for (int[] t : r.turns) log("ROUTEPROBE turn at " + t[0] + " m near=" + t[1] + " far=" + t[2] + " exit=" + t[3]);
            } catch (Exception e) {
                log("ROUTEPROBE failed: " + e);
            }
        }, "route-probe").start();
    }


    /** Keeps the CPU awake while navigating (with the phone in a pocket it would go to standby): up to 6 hours. */
    android.os.PowerManager.WakeLock acquireRunLock() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            android.os.PowerManager.WakeLock lock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ak550:run");
            lock.acquire(6 * 60 * 60 * 1000L);
            log("WAKELOCK held");
            return lock;
        } catch (RuntimeException error) {
            log("WAKELOCK failed: " + error);
            return null;
        }
    }

    void sleepSim(long millis) {
        sleep(dryRun ? 20 : millis);
    }

    /**
     * A test file of the rehearsals (routes and maps of the test area): only in the debug builds (src/debug/res/raw), never in the APK
     * for other riders (20-dic).
     */
    private InputStream openRehearsalRaw(String name) throws IOException {
        int id = getResources().getIdentifier(name, "raw", getPackageName());
        if (id == 0) throw new IOException("esta versión no lleva los ficheros de los ensayos (" + name + ")");
        return getResources().openRawResource(id);
    }

    private android.graphics.Bitmap rehearsalBitmap(String name) {
        int id = getResources().getIdentifier(name, "raw", getPackageName());
        return id == 0 ? null : android.graphics.BitmapFactory.decodeResource(getResources(), id);
    }

    static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        return out.toByteArray();
    }

    /** Closes the navigation DATA task (RESET then DONE) so the display returns to normal. */
    /**
     * Runs on the thread of the commands to the display. When the service is closing that thread is already gone: the work is dropped
     * (10-dic: closing the test app while it waited for the display's answer threw here and Android showed the app as crashed).
     */
    private void runOnCommands(Runnable work) {
        try {
            commandExecutor.execute(work);
        } catch (java.util.concurrent.RejectedExecutionException closing) {
            log("Commands thread already closed: dropped");
        }
    }

    public void closeNavTest() {
        navReplayRunning = false;
        guidedRunning = false;
        runOnCommands(() -> {
            resetNavigationSessionInternal("user");
            fireTestFinished();
        });
    }


































    public void beginCaptureSession() {
        beginCaptureSession("user");
    }

    public void markObservation(String observation) {
        log("OBSERVATION: " + observation);
        if (!transferOperationClaimed.get()
                && operationStateText.startsWith("VALIDATION_PENDING")) {
            setOperationState("OBSERVED", observation);
        }
    }

    public void syncClock() {
        syncClock(Calendar.getInstance());
    }

    public void syncClock(Calendar time) {
        Calendar selected = time == null ? Calendar.getInstance() : (Calendar) time.clone();
        sendCommand(0x02, CommandFrame.WRITE, buildMobileStatus(selected), "MOBILE_STATUS");
    }








    private void scheduleAutomaticConnection(String reason) {
        if (TEST_APP) {
            log("Automatic connection skipped: test app, connect by hand (" + reason + ")");
            return;
        }
        if (userDisconnected) {
            log("Automatic connection skipped after manual disconnect (" + reason + ")");
            return;
        }
        if (!isSelectedDevicePaired()) {
            log("Automatic connection skipped; selected device is not paired (" + reason + ")");
            return;
        }
        log("Automatic SPP connection requested: " + reason);
        requestConnection(reason, false);
    }



    @SuppressLint("MissingPermission")
    private void connectWithRetries(String address, int generation) {
        for (int attempt = 1; attempt <= 3 && generation == connectionGeneration.get(); attempt++) {
            BluetoothSocket candidate = null;
            try {
                if (adapter == null || !adapter.isEnabled()) {
                    updateState("Bluetooth is off", false);
                    return;
                }
                BluetoothDevice device = adapter.getRemoteDevice(address);
                if (device.getBondState() != BluetoothDevice.BOND_BONDED) {
                    updateState("Device is not paired", false);
                    return;
                }
                try {
                    adapter.cancelDiscovery();
                } catch (SecurityException noScanPermission) {
                    // only an optimisation (we never scan): without the "nearby devices" scan permission, connect anyway
                    log("Connect: cannot cancel discovery without BLUETOOTH_SCAN; connecting anyway");
                }
                updateState("SPP connecting (attempt " + attempt + ")", false);
                candidate = device.createRfcommSocketToServiceRecord(SPP_UUID);
                socket = candidate;
                candidate.connect();
                InputStream candidateInput = candidate.getInputStream();
                OutputStream candidateOutput = candidate.getOutputStream();
                DeviceInfo bootstrapInfo = performRawBootstrap(candidate, candidateInput, candidateOutput);
                if (generation != connectionGeneration.get()) {
                    closeQuietly(candidate);
                    return;
                }
                input = candidateInput;
                output = candidateOutput;
                framedProtocol = bootstrapInfo.supportsFramedProtocol();
                deviceInfoText = "Bootstrap: " + bootstrapInfo;
                connected = true;
                rideCheck();
                sendIndex = 0;
                expectedReceiveIndex = 128;
                lastReceiveIndex = 0;
                hasReceivedPacket = false;
                updateState(framedProtocol ? "Connected (framed SPP)" : "Connected (legacy protocol)", true);
                startReader(candidate, candidateInput, generation);
                if (framedProtocol) {
                    startTelemetryPolling();
                    requestDeviceInfo();
                    syncClock();
                    requestRidingStatus();
                } else {
                    log("Legacy V1.0 data stream is not implemented in this prototype");
                }
                return;
            } catch (IOException | RuntimeException error) {
                log("Connect/bootstrap attempt " + attempt + " failed: " + error.getMessage());
                closeQuietly(candidate);
                socket = null;
                input = null;
                output = null;
                connected = false;
                if (attempt < 3) {
                    sleep(1_000);
                }
            }
        }
        if (generation == connectionGeneration.get()) {
            updateState("Connection failed; tap Connect saved to retry", false);
        }
    }

    private DeviceInfo performRawBootstrap(BluetoothSocket candidate, InputStream in, OutputStream out)
            throws IOException {
        log("TX bootstrap: " + ByteCodec.hex(RAW_BOOTSTRAP));
        out.write(RAW_BOOTSTRAP);
        out.flush();
        ScheduledFuture<?> timeout = scheduler.schedule(() -> closeQuietly(candidate), 5, TimeUnit.SECONDS);
        try {
            byte[] header = readFully(in, 5);
            if ((header[0] & 0xFF) != 0x85) {
                throw new IOException("unexpected bootstrap reply 0x" + Integer.toHexString(header[0] & 0xFF));
            }
            long payloadLength = ByteCodec.u32le(header, 1);
            if (payloadLength < 13 || payloadLength > 4096) {
                throw new IOException("invalid bootstrap payload length " + payloadLength);
            }
            byte[] payload = readFully(in, (int) payloadLength);
            byte[] full = new byte[header.length + payload.length];
            System.arraycopy(header, 0, full, 0, header.length);
            System.arraycopy(payload, 0, full, header.length, payload.length);
            log("RX bootstrap: " + ByteCodec.hex(full));
            return DeviceInfo.fromRawBootstrap(Arrays.copyOfRange(payload, 1, payload.length));
        } finally {
            timeout.cancel(false);
        }
    }

    private void startReader(BluetoothSocket connectedSocket, InputStream connectedInput, int generation) {
        Thread reader = new Thread(() -> {
            SequenceStreamDecoder decoder = new SequenceStreamDecoder();
            byte[] buffer = new byte[4096];
            try {
                while (generation == connectionGeneration.get() && connectedSocket == socket) {
                    int count = connectedInput.read(buffer);
                    if (generation != connectionGeneration.get() || connectedSocket != socket) return;
                    if (count < 0) {
                        throw new IOException("SPP stream ended");
                    }
                    byte[] received = Arrays.copyOf(buffer, count);
                    logProtocol("RX SPP: " + ByteCodec.hex(received));
                    try {
                        List<SequenceFrame> frames = decoder.feed(received, received.length);
                        for (SequenceFrame frame : frames) {
                            processSequenceFrame(frame);
                        }
                    } catch (IllegalArgumentException protocolError) {
                        log("RX frame rejected: " + protocolError.getMessage());
                        decoder = new SequenceStreamDecoder();
                    }
                }
            } catch (IOException error) {
                if (generation == connectionGeneration.get() && connectedSocket == socket) {
                    handleConnectionLost("SPP read failed: " + error.getMessage());
                }
            }
        }, "Noodoe-SPP-reader");
        reader.start();
    }

    private void processSequenceFrame(SequenceFrame frame) {
        byte[] payload = frame.getPayload();
        synchronized (ackLock) {
            if (pendingAckIndex >= 0 && frame.getAckIndex() == pendingAckIndex
                    && (frame.isAck() || payload.length > 0)) {
                sendIndex = pendingAckIndex == 127 ? 0 : pendingAckIndex + 1;
                pendingAcked = true;
                ackLock.notifyAll();
            }
        }
        if (payload.length == 0) {
            return;
        }

        int receivedIndex = frame.getPacketIndex();
        if (hasReceivedPacket && receivedIndex == lastReceiveIndex) {
            log("RX duplicate packet index " + receivedIndex);
            sendPureAck();
            return;
        }
        if (receivedIndex != expectedReceiveIndex) {
            log("RX packet index resync: expected " + expectedReceiveIndex + ", got " + receivedIndex);
        }
        hasReceivedPacket = true;
        lastReceiveIndex = receivedIndex;
        expectedReceiveIndex = receivedIndex == 255 ? 128 : receivedIndex + 1;

        List<CommandFrame> commands = CommandFrame.decodeMany(payload);
        for (CommandFrame command : commands) {
            processCommand(command);
        }
        sendPureAck();
        for (CommandFrame command : commands) {
            signalCommandReply(command);
        }
    }

    private void processCommand(CommandFrame command) {
        byte[] payload = command.getPayload();
        if (command.getCommandId() != 0xC4) {
            log(String.format(Locale.US, "RX command id=0x%02X attr=0x%02X length=%d",
                    command.getCommandId(), command.getAttribute(), payload.length));
        }
        try {
            switch (command.getCommandId()) {
                case 0x08:
                    log("NAVIGATION reply status=" + status(payload));
                    break;
                case 0x0A:
                    log("FILE_NEGOTIATE reply status=" + status(payload)
                            + " (" + transferStatusName(status(payload)) + ")"
                            + " task=" + (payload.length >= 4 ? ByteCodec.u16le(payload, 2) : -1));
                    break;
                case 0x0B:
                    log("FILE_CONTROL reply status=" + status(payload)
                            + " received=" + (payload.length >= 10 ? ByteCodec.u32le(payload, 6) : -1));
                    break;
                case 0x0D:
                    if (payload.length >= 16) {
                        FileTransferPayloads.DataReply reply =
                                FileTransferPayloads.DataReply.parse(payload);
                        log("FILE_TRANSFER reply status=" + reply.status
                                + " task=" + reply.taskId
                                + " transfer=" + reply.transferId
                                + " progressWord=" + reply.chunkSize
                                + " cumulative=" + reply.cumulativeSize);
                    } else {
                        log("FILE_TRANSFER short reply status=" + status(payload)
                                + " length=" + payload.length);
                    }
                    break;
                case 0x02:
                    log("MOBILE_STATUS reply status=" + status(payload));
                    break;
                case 0x05:
                    DeviceInfo info = DeviceInfo.fromFramedReply(payload);
                    currentDeviceInfo = info;
                    if (info.status == 0 && !info.model.isEmpty() && preferences != null) {
                        preferences.edit().putString(PREF_LAST_MODEL_CODE, info.model).apply();
                    }
                    deviceInfoText = "Framed: " + info;
                    log(deviceInfoText);
                    notifySnapshot();
                    break;
                case 0x0C:
                    if (payload.length >= 11) {
                        updateRidingStatus(RidingStatus.fromReply(payload));
                        log("RIDING_STATUS reply " + ridingStatusText);
                        notifySnapshot();
                    } else {
                        log("RIDING_STATUS reply status=" + status(payload)
                                + " without data, payload=" + ByteCodec.hex(payload));
                    }
                    break;
                case 0xC1:
                    lastDisplayEventMs = SystemClock.elapsedRealtime();
                    if (payload.length >= 2) {
                        foregroundCreation = payload[0] & 0xFF;
                        backgroundCreation = payload[1] & 0xFF;
                        // Byte 42 = visible navigation page as a bit mask (1 p1, 2 p2, 4 p3, 8 p4), seen 17-nov.
                        int mask = payload.length > 42 && foregroundCreation == 4 ? payload[42] & 0xFF : 0;
                        int page = mask == 1 ? 1 : mask == 2 ? 2 : mask == 4 ? 3 : mask == 8 ? 4 : 0;
                        if (page != navPage) {
                            navPage = page;
                            log("NAV_PAGE now=" + page + " (mask=0x" + Integer.toHexString(mask)
                                    + ", foreground=" + foregroundCreation + ")");
                        }
                        log("RUNNING_CREATION foreground=" + (payload[0] & 0xFF)
                                + " background=" + (payload[1] & 0xFF)
                                + " raw=" + ByteCodec.hex(payload));
                        notifySnapshot();
                    }
                    break;
                case 0xC2:
                    // This event reports moving/stopped, not speed in km/h.
                    log("NOTIFY_RIDING " + ByteCodec.hex(payload));
                    if (payload.length >= 1) requestRidingStatus();
                    break;
                case 0xC3:
                    lastDisplayEventMs = SystemClock.elapsedRealtime();
                    if (payload.length >= 1 && telemetry.onKeyNotification(
                            payload[0] & 0xFF, SystemClock.elapsedRealtime())) {
                        boolean keyOn = (payload[0] & 0xFF) == 1;
                        log("Dashboard key notification: " + (keyOn ? "ON" : "OFF"));
                        requestRidingStatus();
                    } else {
                        log("Dashboard key notification without a valid state byte");
                    }
                    break;
                case 0xC5:
                    log("Dashboard requested phone time update; replying with current time");
                    syncClock();
                    break;
                case 0xC6:
                    log("BATTERY_DATA notify bytes=" + payload.length + " raw=" + ByteCodec.hex(payload));
                    break;
                default:
                    break;
            }
        } catch (IllegalArgumentException error) {
            log("Command payload parse failed: " + error.getMessage());
        }
    }

    private void signalCommandReply(CommandFrame command) {
        synchronized (replyLock) {
            if (pendingReplyExpectation != null && pendingReplyExpectation.matches(command)) {
                pendingReplyPayload = command.getPayload();
                replyLock.notifyAll();
            } else if (pendingReplyExpectation != null
                    && (command.getCommandId() == 0x0A || command.getCommandId() == 0x0B
                    || command.getCommandId() == 0x0D)) {
                log("Ignoring stale transfer reply while waiting for " + pendingReplyExpectation
                        + ": command=0x" + String.format(Locale.US, "%02X",
                        command.getCommandId()) + " payload=" + ByteCodec.hex(command.getPayload()));
            }
        }
    }

    private void sendCommand(int commandId, int attribute, byte[] payload, String label) {
        runOnCommands(() -> {
            sendCommandDirect(commandId, attribute, payload, 0, label);
        });
    }

    private boolean sendCommandDirect(int commandId, int attribute, byte[] payload,
            int session, String label) {
        boolean allowed = io.opennoodoe.app.protocol.ProductCommandPolicy.allows(commandId, attribute, payload)
                || ((navEnabled || isNavigationClose(commandId, payload))
                && io.opennoodoe.app.protocol.ProductCommandPolicy.allowsNavigationExperimental(
                        commandId, attribute, payload, navigationTaskId))
                || (navEnabled && guidedRunning
                && (io.opennoodoe.app.protocol.ProductCommandPolicy.allowsProbe(commandId, attribute, payload)
                || io.opennoodoe.app.protocol.ProductCommandPolicy.allowsPopup(commandId, attribute, payload)));
        if (!allowed) {
            log("Product scope blocked command: " + label);
            if (dryRun) dryRunBlocked.incrementAndGet();
            return false;
        }
        log(String.format(Locale.US, "ACTION: %s command=0x%02X attr=0x%02X length=%d",
                label, commandId, attribute, payload.length));
        if (dryRun) {
            // Rehearsal: the policy accepted it; nothing is written to the socket.
            dryRunSent.incrementAndGet();
            log("DRYRUN not sent (policy OK): " + label);
            return true;
        }
        if (!connected || !framedProtocol || output == null) {
            log(label + " skipped: framed SPP is not connected");
            return false;
        }
        CommandFrame command = new CommandFrame(commandId, attribute, payload);
        boolean acknowledged = sendSequenceWithRetry(command.encode(), session, label);
        log(label + (acknowledged ? " sequence ACK" : " failed: no sequence ACK"));
        return acknowledged;
    }

    private byte[] sendAndAwait(int commandId, int attribute, byte[] payload, int session,
            String label, long timeoutMs) {
        synchronized (replyLock) {
            pendingReplyExpectation = ReplyExpectation.fromRequest(commandId, payload);
            pendingReplyPayload = null;
        }
        if (!sendCommandDirect(commandId, attribute, payload, session, label)) {
            clearPendingReply();
            return null;
        }
        if (dryRun) {
            clearPendingReply();
            return new byte[2]; // fake status 0
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (replyLock) {
            while (pendingReplyPayload == null && connected) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    break;
                }
                try {
                    replyLock.wait(remaining);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            byte[] result = pendingReplyPayload;
            pendingReplyExpectation = null;
            pendingReplyPayload = null;
            if (result == null) {
                log(label + " failed: no command reply");
            }
            return result;
        }
    }

    private void clearPendingReply() {
        synchronized (replyLock) {
            pendingReplyExpectation = null;
            pendingReplyPayload = null;
        }
    }


    /** How long NAV BEGIN waits for the rider to answer "¿Desea iniciar la navegación?" on the display. */
    private volatile long beginTimeoutMs = FILE_TASK_TIMEOUT_MS;
    /** Status of the last NAV BEGIN reply: 0 = the rider chose Sí; another value = something else; -1 = no reply (timeout). */
    private volatile int lastBeginStatus = -2;
    /** How long the last NAV BEGIN took to get its reply (with the status, it tells «Ahora no» from no answer: {@link BeginAnswer}). */
    private volatile long lastBeginMs;

    /** What the rider answered to the last NAV BEGIN ({@link BeginAnswer}). */
    int lastBeginAnswer() {
        return BeginAnswer.of(lastBeginStatus, lastBeginMs);
    }

    /**
     * Rehearsal only (adb --es drybegin "status,ms,n"): the n-th NAV BEGIN of the rehearsal gets this status after this time instead
     * of the false OK (e.g. "10,3000,1" = «Ahora no» to the first question, "15,3600,2" = «Anular» when the display comes back).
     */
    private volatile int[] dryBeginFake;
    private volatile int dryBeginCount;

    void fakeBegin(int[] statusMsNth) {
        dryBeginFake = statusMsNth;
        dryBeginCount = 0;
    }

    /** Arrival clock "HH:MM" for what is left at this speed (3 m/s at least, as the minutes). */
    static String arrivalClock(double remainingMetres, double speedMs) {
        java.util.Calendar eta = java.util.Calendar.getInstance();
        eta.add(java.util.Calendar.SECOND, (int) Math.round(Math.max(0, remainingMetres) / Math.max(3.0, speedMs)));
        return String.format(Locale.US, "%02d:%02d", eta.get(java.util.Calendar.HOUR_OF_DAY), eta.get(java.util.Calendar.MINUTE));
    }

    /** A picture of a rehearsal or a first navigation, to look at afterwards (files/navprev/NAME.png). */
    static void savePng(java.io.File dir, android.graphics.Bitmap b, String name) {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, name + ".png"))) {
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } catch (java.io.IOException ignored) {
            // preview only
        }
    }

    /**
     * The navigation opened again on the display after a cut. 8-dic: 8 s after a cut the BEGIN came back at once with status 5
     * (INVALID_STATE) and the display sent its key ON (0xC3) and 0xC1 2-5 s later: it was not ready yet. So wait until it speaks
     * after the cut (or 8 s), a little more, and on status 5 try again (up to 4 times, 3 s apart) before going on by voice only.
     */
    boolean reopenOnDisplay(long cutAt) {
        if (!dryRun) {
            long until = SystemClock.elapsedRealtime() + 8_000;
            while (lastDisplayEventMs <= cutAt && SystemClock.elapsedRealtime() < until && guidedRunning && !liveStop && connected) sleep(200);
            log("LINK display " + (lastDisplayEventMs > cutAt ? "spoke again" : "silent for 8 s") + "; BEGIN in 1.5 s");
            sleep(1500);
        }
        for (int attempt = 1; attempt <= 4; attempt++) {
            if (beginOnDisplay("begin again")) return true;
            if (lastBeginStatus != 5 || liveStop || !guidedRunning || !(connected || dryRun)) return false;
            log("NAV BEGIN again: status 5 (the display is not ready yet), attempt " + attempt + " of 4; again in 3 s");
            sleep(dryRun ? 50 : 3_000);
        }
        return false;
    }

    /**
     * NAV BEGIN, asked again (3 times in all) when the rider does not answer on the display; when he says no there («Ahora no» or
     * «Anular»), or the display refuses it, it is not asked again.
     */
    boolean beginOnDisplay(String what) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            lastBeginStatus = -2;
            if (onExecutor(what, this::startNavigationSessionInternal, 28)) return true;
            int answer = lastBeginAnswer();
            log("NAV BEGIN " + what + " attempt " + attempt + " failed, status=" + lastBeginStatus + " after " + lastBeginMs + " ms (" + BeginAnswer.name(answer) + ")");
            if (answer != BeginAnswer.NONE || attempt == 3 || liveStop || !guidedRunning || !(connected || dryRun)) return false;
            say("No has contestado en la pantalla. Te lo pregunto otra vez: elige Sí.");
            sleep(1500);
        }
        return false;
    }

    boolean startNavigationSessionInternal() {
        if (navigationTaskId >= 0) {
            setTransferStatus("Navigation DATA task " + navigationTaskId + " is already active");
            return true;
        }
        if ((!connected || !framedProtocol) && !dryRun) {
            setTransferStatus("Navigation: framed SPP is not connected");
            return false;
        }
        int task = nextTaskId();
        setTransferStatus("Navigation: starting persistent DATA task " + task);
        int[] fake = dryRun ? dryBeginFake : null;
        if (fake != null && ++dryBeginCount == fake[2]) {
            // rehearsal: the answer asked for on the command line, after its time
            sleep(Math.min(fake[1], 12_000));
            lastBeginMs = fake[1];
            lastBeginStatus = fake[0];
            log("NAV BEGIN (rehearsal) the display answers status " + fake[0] + " after " + fake[1] + " ms");
            if (fake[0] != 0) {
                setTransferStatus("Navigation BEGIN failed, status=" + fake[0]);
                return false;
            }
        }
        long sentAt = SystemClock.elapsedRealtime();
        byte[] reply = sendAndAwait(0x0A, CommandFrame.WRITE,
                FileTransferPayloads.negotiate(task, FileTransferPayloads.TYPE_DATA,
                        LOCATION_NAVIGATION, 0, FileTransferPayloads.BEGIN, new byte[16]), 0,
                "NAV BEGIN", beginTimeoutMs);
        if (fake == null || dryBeginCount != fake[2]) lastBeginMs = SystemClock.elapsedRealtime() - sentAt;
        lastBeginStatus = reply == null ? -1 : status(reply);
        if (!replyStatusOk(reply)) {
            setTransferStatus("Navigation BEGIN failed, status="
                    + status(reply == null ? new byte[0] : reply));
            return false;
        }
        navigationTaskId = task;
        navigationTransferId = 1;
        navigationFileId = 1;
        setTransferStatus("Navigation DATA task " + task
                + " active; use Stop only after the route test");
        return true;
    }

    private void stopNavigationSessionInternal(String reason) {
        int task = navigationTaskId;
        clearNavigationSessionState();
        if (task < 0) {
            setTransferStatus("Navigation DATA task is not active");
            return;
        }
        if (!connected || !framedProtocol) {
            setTransferStatus("Navigation DATA task cleared after disconnect");
            return;
        }
        byte[] reply = sendAndAwait(0x0A, CommandFrame.WRITE,
                FileTransferPayloads.negotiate(task, FileTransferPayloads.TYPE_DATA,
                        LOCATION_NAVIGATION, 0, FileTransferPayloads.DONE, new byte[16]), 0,
                "NAV DONE " + reason, FILE_TASK_TIMEOUT_MS);
        setTransferStatus(replyStatusOk(reply)
                ? "Navigation DATA task stopped (" + reason + ")"
                : "Navigation DONE failed, status="
                        + status(reply == null ? new byte[0] : reply));
    }

    private void resetNavigationSessionInternal(String reason) {
        int task = navigationTaskId;
        if (task < 0) {
            clearNavigationSessionState();
            setTransferStatus("Navigation DATA task is not active; nothing to reset");
            return;
        }
        if ((!connected || !framedProtocol) && !dryRun) {
            clearNavigationSessionState();
            setTransferStatus("Navigation DATA task state cleared after disconnect");
            return;
        }
        // The task id must stay set while RESET/DONE are sent: the command policy only lets a close through
        // for the task that is still open (bug in mapa1/mapa2: state was cleared first, so both were blocked).
        byte[] reset;
        byte[] done;
        try {
            reset = sendAndAwait(0x0A, CommandFrame.WRITE,
                FileTransferPayloads.negotiate(task, FileTransferPayloads.TYPE_DATA,
                        LOCATION_NAVIGATION, 0, FileTransferPayloads.RESET, new byte[16]), 0,
                "NAV RESET " + reason, FILE_TASK_TIMEOUT_MS);
            done = sendAndAwait(0x0A, CommandFrame.WRITE,
                FileTransferPayloads.negotiate(task, FileTransferPayloads.TYPE_DATA,
                        LOCATION_NAVIGATION, 0, FileTransferPayloads.DONE, new byte[16]), 0,
                "NAV DONE AFTER RESET " + reason, FILE_TASK_TIMEOUT_MS);
        } finally {
            clearNavigationSessionState();
        }
        setTransferStatus("Navigation task reset/closed; RESET="
                + status(reset == null ? new byte[0] : reset) + ", DONE="
                + status(done == null ? new byte[0] : done)
                + "; SPP remains connected");
    }

    private void clearNavigationSessionState() {
        navigationTaskId = -1;
        navigationTransferId = 1;
        navigationFileId = 1;
    }

    private int nextNavigationTransferId() {
        int result = navigationTransferId;
        navigationTransferId = navigationTransferId >= 0x7FFF ? 1 : navigationTransferId + 1;
        return result;
    }

    private int nextNavigationFileId() {
        int result = navigationFileId;
        navigationFileId = navigationFileId >= 0x7FFF ? 1 : navigationFileId + 1;
        return result;
    }












    private void beginActiveTransfer(int task, int type, int location, long total,
            byte[] contentId) {
        activeTransferTask = task;
        activeTransferType = type;
        activeTransferLocation = location;
        activeTransferTotal = total;
        activeTransferContentId = Arrays.copyOf(
                contentId == null ? new byte[0] : contentId, 16);
        transferResetHandled = false;
    }

    private void clearActiveTransfer() {
        activeTransferTask = -1;
        activeTransferType = 0;
        activeTransferLocation = -1;
        activeTransferTotal = 0;
        activeTransferContentId = new byte[16];
        transferResetHandled = false;
    }

    private boolean handleRequestedTransferReset() {
        if (!transferResetRequested.get() || activeTransferTask < 0) {
            return false;
        }
        int task = activeTransferTask;
        setOperationState("RESETTING", "task=" + task + " attribute=RESET(5)");
        byte[] reset = sendAndAwait(0x0A, CommandFrame.WRITE,
                FileTransferPayloads.negotiate(task, activeTransferType,
                        activeTransferLocation, activeTransferTotal,
                        FileTransferPayloads.RESET, activeTransferContentId), 0,
                "TRANSFER RESET", FILE_TASK_TIMEOUT_MS);
        int resetStatus = status(reset == null ? new byte[0] : reset);
        log("TRANSFER_RESET_RESULT task=" + task + " status=" + resetStatus + " "
                + transferStatusName(resetStatus));

        byte[] done = sendAndAwait(0x0A, CommandFrame.WRITE,
                FileTransferPayloads.negotiate(task, activeTransferType,
                        activeTransferLocation, activeTransferTotal,
                        FileTransferPayloads.DONE, activeTransferContentId), 0,
                "TRANSFER DONE AFTER RESET", FILE_TASK_TIMEOUT_MS);
        int doneStatus = status(done == null ? new byte[0] : done);
        transferResetHandled = true;
        setOperationState(replyStatusOk(reset) && replyStatusOk(done)
                        ? "RESET_COMPLETE" : "RESET_UNCERTAIN",
                "RESET=" + resetStatus + " DONE=" + doneStatus + "; SPP preserved");
        setTransferStatus("Transfer reset/closed; RESET=" + resetStatus + " "
                + transferStatusName(resetStatus) + ", DONE=" + doneStatus + " "
                + transferStatusName(doneStatus) + "; Bluetooth remains connected");
        return true;
    }

    private void setOperationState(String phase, String detail) {
        operationStateText = phase + (detail == null || detail.isEmpty() ? "" : " | " + detail);
        log("TASK_STATE: " + operationStateText);
        notifySnapshot();
    }


    private boolean transferOne(int task, int transferId, ContentGenerator.GeneratedFile file,
            int fileId, boolean byFileId) {
        if (handleRequestedTransferReset()) {
            return false;
        }
        long crc32 = FileTransferPayloads.paddedCrc32(file.data);
        byte[] start = byFileId
                ? FileTransferPayloads.controlByFileId(task, FileTransferPayloads.UPDATE,
                        transferId, fileId, crc32, file.data.length)
                : FileTransferPayloads.controlByMd5(task, FileTransferPayloads.UPDATE,
                        transferId, file.md5, crc32,
                        file.data.length, file.name);
        byte[] startReply = sendAndAwait(0x0B, CommandFrame.WRITE, start, 0,
                "FILE " + transferId + " START", 6_000);
        if (handleRequestedTransferReset()) {
            return false;
        }
        int startStatus = status(startReply == null ? new byte[0] : startReply);
        if (startStatus != 0 && startStatus != 21) {
            setTransferStatus("File " + transferId + " rejected, status=" + startStatus);
            return false;
        }
        if (startStatus == 21) {
            log("File " + transferId + " already exists; skipping data and terminate");
            return true;
        } else {
            int offset = 0;
            while (offset < file.data.length) {
                if (handleRequestedTransferReset()) {
                    return false;
                }
                int remaining = file.data.length - offset;
                int count = Math.min(11_816, remaining);
                if (remaining > count) {
                    count -= count % 4;
                }
                byte[] data = FileTransferPayloads.data(task, transferId, file.data, offset, count);
                byte[] dataReply = sendAndAwait(0x0D, CommandFrame.WRITE, data, 1,
                        "FILE " + transferId + " " + (offset + count) + "/" + file.data.length,
                        6_000);
                if (handleRequestedTransferReset()) {
                    return false;
                }
                if (!replyStatusOk(dataReply)) {
                    setTransferStatus("File " + transferId + " data rejected, status="
                            + status(dataReply == null ? new byte[0] : dataReply));
                    return false;
                }
                long expectedCumulative = offset + count;
                if (dataReply.length >= 16) {
                    FileTransferPayloads.DataReply reply =
                            FileTransferPayloads.DataReply.parse(dataReply);
                    boolean progressWordMatches = byFileId || reply.chunkSize == count;
                    if (reply.taskId != task || reply.transferId != transferId
                            || !progressWordMatches
                            || reply.cumulativeSize < expectedCumulative) {
                        setTransferStatus("File " + transferId + " progress mismatch: task="
                                + reply.taskId + " transfer=" + reply.transferId
                                + " progressWord="
                                + reply.chunkSize + "/" + count + " cumulative="
                                + reply.cumulativeSize + "/" + expectedCumulative);
                        return false;
                    }
                    if (byFileId && reply.chunkSize != count) {
                        log("DATA task " + task + " accepted opaque progressWord=0x"
                                + Long.toHexString(reply.chunkSize)
                                + "; cumulative=" + reply.cumulativeSize
                                + " confirms " + expectedCumulative + " bytes");
                    }
                }
                offset += count;
                setOperationState("FILE_DATA", "task=" + task + " file=" + transferId
                        + " bytes=" + offset + "/" + file.data.length);
                setTransferStatus("File " + transferId + ": " + offset + "/" + file.data.length);
            }
        }
        if (handleRequestedTransferReset()) {
            return false;
        }
        setOperationState("FILE_FINISH", "task=" + task + " file=" + transferId);
        byte[] finish = byFileId
                ? FileTransferPayloads.controlByFileId(task, FileTransferPayloads.UPDATE_TERMINATE,
                        transferId, fileId, crc32, file.data.length)
                : FileTransferPayloads.controlByMd5(task, FileTransferPayloads.UPDATE_TERMINATE,
                        transferId, file.md5, crc32,
                        file.data.length, file.name);
        if (!replyStatusOk(sendAndAwait(0x0B, CommandFrame.WRITE, finish, 0,
                "FILE " + transferId + " FINISH", 6_000))) {
            setTransferStatus("File " + transferId + " finish failed");
            return false;
        }
        return true;
    }

    private void finishFailedTransferTask(int task, int type, int location, long total,
            byte[] contentId, String label) {
        byte[] cleanup = sendAndAwait(0x0A, CommandFrame.WRITE,
                FileTransferPayloads.negotiate(task, type, location, total,
                        FileTransferPayloads.DONE, contentId), 0,
                label + " FAILURE DONE", FILE_TASK_TIMEOUT_MS);
        log(label + " failure cleanup status=" + status(cleanup == null ? new byte[0] : cleanup));
    }



















    void setTransferStatus(String value) {
        transferStatusText = value;
        log("TRANSFER: " + value);
        notifySnapshot();
    }

    private void updateRidingStatus(RidingStatus riding) {
        currentRidingStatus = riding;
        ridingStatusText = riding.toString();
        long receivedAt = System.currentTimeMillis();
        telemetry.onRidingStatus(riding, SystemClock.elapsedRealtime(), receivedAt);
        if (riding.status == 0 && preferences != null) {
            preferences.edit()
                    .putLong(PREF_LAST_ODOMETER, riding.odometer)
                    .putLong(PREF_LAST_ODOMETER_AT, receivedAt)
                    .apply();
        }
    }




    private int nextTaskId() {
        synchronized (taskIds) {
            int value = taskIds.get();
            taskIds.set(value >= 127 ? 1 : value + 1);
            return value;
        }
    }

    private static boolean replyStatusOk(byte[] reply) {
        return reply != null && reply.length >= 2 && ByteCodec.u16le(reply, 0) == 0;
    }


    private static String transferStatusName(int value) {
        switch (value) {
            case 0: return "SUCCESS";
            case 1: return "NO_MEMORY";
            case 2: return "NOT_FOUND";
            case 3: return "UNSUPPORTED";
            case 5: return "INVALID_STATE";
            case 6: return "INVALID_LENGTH";
            case 8: return "INVALID_DATA";
            case 10: return "TIMEOUT";
            case 13: return "BUSY";
            case 21: return "ALREADY_EXISTS";
            case 23: return "INVALID_ID";
            case 24: return "CORRUPT";
            case 25: return "SCOOTER_MOVING";
            default: return "STATUS_" + value;
        }
    }


    private boolean sendSequenceWithRetry(byte[] payload, int session, String label) {
        int packetIndex = sendIndex;
        int control = hasReceivedPacket ? SequenceFrame.CONTROL_ACK : 0;
        int ackIndex = hasReceivedPacket ? lastReceiveIndex : 0;
        byte[] encoded = new SequenceFrame(control, packetIndex, ackIndex, session, payload).encode();

        for (int attempt = 0; attempt < 2; attempt++) {
            synchronized (ackLock) {
                pendingAckIndex = packetIndex;
                pendingAcked = false;
            }
            try {
                logProtocolFrame("TX " + label + (attempt == 0 ? "" : " retry"), encoded);
                writeFrame(encoded);
                long deadline = System.currentTimeMillis() + 3_000;
                synchronized (ackLock) {
                    while (!pendingAcked && connected) {
                        long remaining = deadline - System.currentTimeMillis();
                        if (remaining <= 0) {
                            break;
                        }
                        ackLock.wait(remaining);
                    }
                    if (pendingAcked) {
                        pendingAckIndex = -1;
                        return true;
                    }
                }
            } catch (IOException | InterruptedException error) {
                if (error instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log(label + " send error: " + error.getMessage());
                break;
            }
        }
        synchronized (ackLock) {
            pendingAckIndex = -1;
        }
        return false;
    }

    private void sendPureAck() {
        if (!connected || !hasReceivedPacket) {
            return;
        }
        try {
            byte[] ack = new SequenceFrame(SequenceFrame.CONTROL_ACK, sendIndex,
                    lastReceiveIndex, 0, new byte[0]).encode();
            logProtocol("TX ACK: " + ByteCodec.hex(ack));
            writeFrame(ack);
        } catch (IOException error) {
            log("ACK send failed: " + error.getMessage());
        }
    }

    private void writeFrame(byte[] frame) throws IOException {
        synchronized (outputLock) {
            OutputStream current = output;
            if (current == null) {
                throw new IOException("SPP output is closed");
            }
            current.write(frame);
            current.flush();
        }
    }

    private byte[] buildMobileStatus(Calendar now) {
        byte[] payload = new byte[12];
        payload[0] = (byte) (now.get(Calendar.YEAR) - 2000);
        payload[1] = (byte) (now.get(Calendar.MONTH) + 1);
        payload[2] = (byte) now.get(Calendar.DAY_OF_MONTH);
        payload[3] = (byte) now.get(Calendar.HOUR_OF_DAY);
        payload[4] = (byte) now.get(Calendar.MINUTE);
        payload[5] = (byte) now.get(Calendar.SECOND);
        payload[6] = (byte) (((now.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1);
        payload[7] = (byte) gpsState();
        payload[8] = (byte) internetState();
        payload[9] = (byte) 0xFF;
        payload[10] = (byte) batteryLevel();
        payload[11] = 1;
        return payload;
    }

    @SuppressLint("MissingPermission")
    private boolean isSelectedDevicePaired() {
        String address = getSelectedAddress();
        if (adapter == null || address.isEmpty()) return false;
        try {
            return adapter.getRemoteDevice(address).getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (IllegalArgumentException | SecurityException error) {
            return false;
        }
    }

    private int gpsState() {
        if (navRunning) return gpsGood() ? 2 : 0; // while navigating, 2 = the phone has a GPS fix
        try {
            LocationManager manager = (LocationManager) getSystemService(LOCATION_SERVICE);
            return manager != null && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ? 2 : 0;
        } catch (RuntimeException error) {
            return 0;
        }
    }

    @SuppressWarnings("deprecation")
    private int internetState() {
        ConnectivityManager manager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        NetworkInfo info = manager == null ? null : manager.getActiveNetworkInfo();
        return info != null && info.isConnected() ? 2 : 0;
    }

    private int batteryLevel() {
        BatteryManager manager = (BatteryManager) getSystemService(BATTERY_SERVICE);
        int level = manager == null ? -1 : manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        return level >= 0 && level <= 100 ? level : 0xFF;
    }

    private void handleConnectionLost(String reason) {
        if (!connected && socket == null) {
            return;
        }
        log(reason);
        clearNavigationSessionState();
        closeSocket();
        updateState("Disconnected", false);
        synchronized (ackLock) {
            ackLock.notifyAll();
        }
        synchronized (replyLock) {
            replyLock.notifyAll();
        }
    }

    private void closeSocket() {
        BluetoothSocket current = socket;
        socket = null;
        input = null;
        output = null;
        connected = false;
        rideCheck();
        framedProtocol = false;
        cancelFuture(telemetryFuture);
        telemetryFuture = null;
        telemetry.reset();
        cancelFuture(lightOffFuture);
        lightOffFuture = null;
        currentDeviceInfo = null;
        currentRidingStatus = null;
        latestOqcRaw = null;
        deviceInfoText = "Not read";
        ridingStatusText = "Not read";
        oqcStatusText = "Not read";
        meterProfileText = "Not read";
        foregroundCreation = -1;
        backgroundCreation = -1;
        closeQuietly(current);
    }

    private void updateState(String newState, boolean isConnected) {
        state = newState;
        connected = isConnected;
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification(newState));
        }
        log("STATE: " + newState);
        notifySnapshot();
    }

    private void notifySnapshot() {
        Snapshot snapshot = snapshot();
        for (Listener listener : listeners) {
            listener.onSnapshot(snapshot);
        }
    }

    private volatile NavRecorder navRec;

    /** The service while it runs: the log of classes that may work without it (the map downloads). */
    private static volatile NoodoeService running;

    static void logStatic(String message) {
        NoodoeService s = running;
        if (s != null) s.log(message); else android.util.Log.i("iBDoe", message);
    }

    void log(String message) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date()) + "  " + message;
        appendLogFile(line);
        NavRecorder rec = navRec;
        if (rec != null && (message.startsWith("LIVE") || message.startsWith("SAY") || message.startsWith("LINK") || message.startsWith("STATE") || message.startsWith("GPS "))) {
            rec.event(message);
        }
        synchronized (uiLogLock) {
            recentUiLog.addLast(line);
            while (recentUiLog.size() > 200) {
                recentUiLog.removeFirst();
            }
        }
        for (Listener listener : listeners) {
            listener.onLogLine(line);
        }
    }

    private void logProtocol(String message) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date()) + "  " + message;
        appendLogFile(line);
    }

    private void logProtocolFrame(String label, byte[] frame) {
        if (frame.length <= 512) {
            logProtocol(label + ": " + ByteCodec.hex(frame));
            return;
        }
        int previewLength = Math.min(96, frame.length);
        byte[] preview = Arrays.copyOf(frame, previewLength);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(frame);
        logProtocol(label + ": " + ByteCodec.hex(preview)
                + " ... bytes=" + frame.length + " crc32="
                + String.format(Locale.US, "%08X", crc.getValue()));
    }

    private int logLinesWritten;

    private void appendLogFile(String line) {
        synchronized (logFileLock) {
            File root = storageRoot();
            File directory = new File(root, "logs");
            File main = new File(directory, "opennoodoe.log");
            if (++logLinesWritten % 500 == 0 && main.length() > 25L * 1024 * 1024) { // keep the file from growing without end: one older copy
                File old = new File(directory, "opennoodoe.log.1");
                //noinspection ResultOfMethodCallIgnored
                old.delete();
                //noinspection ResultOfMethodCallIgnored
                main.renameTo(old);
            }
            appendLine(main, line);
            File activeCapture = captureDirectory;
            if (activeCapture != null) {
                appendLine(new File(activeCapture, "protocol.log"), line);
            }
        }
    }

    private void beginCaptureSession(String reason) {
        String id = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(new Date());
        File directory = new File(new File(storageRoot(), "captures"), id);
        synchronized (logFileLock) {
            if (!directory.exists() && !directory.mkdirs()) {
                return;
            }
            captureId = id;
            captureDirectory = directory;
            writeCaptureMetadata(directory, reason);
        }
        log("CAPTURE START: " + id + " reason=" + reason + " path=" + directory.getAbsolutePath());
        notifySnapshot();
    }

    private void writeCaptureMetadata(File directory, String reason) {
        try {
            JSONObject metadata = new JSONObject();
            metadata.put("capture_id", captureId);
            metadata.put("started_at", new SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(new Date()));
            metadata.put("reason", reason);
            metadata.put("app_version", BuildConfig.VERSION_NAME);
            metadata.put("android_release", Build.VERSION.RELEASE);
            metadata.put("android_sdk", Build.VERSION.SDK_INT);
            metadata.put("device", Build.MANUFACTURER + " " + Build.MODEL);
            metadata.put("selected_bluetooth_address", getSelectedAddress());
            metadata.put("transport", "Classic Bluetooth RFCOMM/SPP");
            metadata.put("candidate_source", "Noodoe Android static analysis; live compatibility unverified");
            try (FileOutputStream stream = new FileOutputStream(
                    new File(directory, "metadata.json"), false)) {
                stream.write(metadata.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception error) {
            appendLine(new File(directory, "protocol.log"),
                    "metadata write failed: " + error.getMessage());
        }
    }

    private File storageRoot() {
        File root = getExternalFilesDir(null);
        return root == null ? getFilesDir() : root;
    }

    private static void appendLine(File file, String line) {
        File directory = file.getParentFile();
        if (directory == null || (!directory.exists() && !directory.mkdirs())) {
            return;
        }
        try (FileOutputStream stream = new FileOutputStream(file, true)) {
            stream.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private Notification buildNotification(String text) {
        Intent activityIntent = TEST_APP ? getPackageManager().getLaunchIntentForPackage(getPackageName())
                : new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, activityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(TEST_APP ? "iBDoe Pruebas" : track != null ? "iBDoe · grabando recorrido" : "iBDoe")
                .setContentText("Idle".equals(text) ? "En espera" : text)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                "Noodoe connection", NotificationManager.IMPORTANCE_LOW);
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    private boolean hasBluetoothConnectPermission() {
        return Build.VERSION.SDK_INT < 31
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private static BluetoothDevice getBluetoothDevice(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    private static String safeAddress(BluetoothDevice device) {
        try {
            return device.getAddress();
        } catch (SecurityException error) {
            return "";
        }
    }

    private static int status(byte[] payload) {
        return payload.length >= 2 ? ByteCodec.u16le(payload, 0) : -1;
    }

    private static byte[] readFully(InputStream input, int count) throws IOException {
        byte[] result = new byte[count];
        int offset = 0;
        while (offset < count) {
            int read = input.read(result, offset, count - offset);
            if (read < 0) {
                throw new IOException("SPP stream ended during bootstrap");
            }
            offset += read;
        }
        return result;
    }

    private static void closeQuietly(BluetoothSocket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static void cancelFuture(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    static void sleep(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }
}
