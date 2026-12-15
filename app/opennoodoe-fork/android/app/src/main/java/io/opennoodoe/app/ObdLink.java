package io.opennoodoe.app;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The OBD2 adapter (ELM327 type, classic Bluetooth), design of 15-dic: it connects only when the rider asks (OBD2 tab, Conectar),
 * reads the bike's data continuously, the fault codes when asked, and, with "Grabar datos", writes a line per second with the
 * position and the speed of the GPS. READ ONLY: every command goes through {@link Obd#allowed} (which never lets mode 04, the one
 * that clears codes, through). Nothing of this goes to the display of the bike.
 */
final class ObdLink {
    interface Host {
        void log(String line);
        /** A recent and precise fix of the phone's GPS, or null. */
        android.location.Location freshFix();
        /** Switches the GPS on for the recording (false: no permission). */
        boolean useGps();
        void releaseGps();
        File folder();
        /** The link is over (disconnected, lost for good, or it never connected). */
        void ended();
    }

    static final int OFF = 0, CONNECTING = 1, SEARCHING = 2, LIVE = 3, LOST = 4;
    private static final java.util.UUID SPP = java.util.UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    /** After this long without a new value the screen shows "—" (the slow data come round every few seconds). */
    private static final long STALE_MS = 12_000;

    private final Host host;
    private volatile int state = OFF;
    private volatile String status = "";
    private volatile String adapterName = "", protocolText = "";
    private volatile Thread thread;
    private volatile boolean stop;
    private volatile BluetoothSocket socket;
    private volatile FakeElm fake;
    private final double[] values = new double[Obd.ALL.length];
    private final long[] at = new long[Obd.ALL.length];
    private volatile long lastAnswerAt;
    private volatile boolean wantCodes;
    private volatile Codes codes;
    private volatile int sent, blocked;
    private volatile long fakeStart;

    ObdLink(Host host) {
        this.host = host;
        java.util.Arrays.fill(values, Double.NaN);
    }

    // ---------------------------------------------------------------- what the screen reads

    int state() { return state; }

    String status() { return status; }

    String adapterName() { return adapterName; }

    String protocolText() { return protocolText; }

    boolean connected() { return state == LIVE; }

    boolean busy() { return state != OFF; }

    int commandsSent() { return sent; }

    int commandsBlocked() { return blocked; }

    /** The latest values in the order of {@link Obd#ALL}; NaN when unknown or too old. */
    synchronized double[] values() {
        double[] out = values.clone();
        long now = SystemClock.elapsedRealtime();
        for (int i = 0; i < out.length; i++) if (now - at[i] > STALE_MS) out[i] = Double.NaN;
        return out;
    }

    private synchronized void put(Obd.Data d, double v) {
        int i = Obd.index(d);
        values[i] = v;
        at[i] = SystemClock.elapsedRealtime();
    }

    private synchronized void clearValues() {
        java.util.Arrays.fill(values, Double.NaN);
        java.util.Arrays.fill(at, 0);
    }

    /** The speed of the GPS for the screens: from the same fix the recording uses (km/h, NaN without a good fix). */
    double gpsKmh() {
        android.location.Location f = fix();
        return f == null || !f.hasSpeed() ? Double.NaN : f.getSpeed() * 3.6;
    }

    // ---------------------------------------------------------------- the fault codes

    /** The last reading of the fault codes. A list is null when the bike did not answer that question. */
    static final class Codes {
        long when;
        int mil = -1, count = -1; // warning light 0/1 and how many stored, -1 unknown
        List<String> stored, pending, permanent;
        String error;
    }

    /** Asks the loop to read the codes (they come between two readings of the data). */
    void readCodes() {
        if (state == LIVE) wantCodes = true;
    }

    boolean readingCodes() { return wantCodes; }

    Codes codes() { return codes; }

    // ---------------------------------------------------------------- connecting

    /** Connects to the adapter `address` (or the pretend one for a rehearsal) and starts reading. */
    synchronized void connect(String address, String name, boolean rehearsal) {
        if (thread != null) return;
        stop = false;
        codes = null;
        sent = 0;
        blocked = 0;
        clearValues();
        adapterName = name == null || name.isEmpty() ? (rehearsal ? "Adaptador de ensayo" : "OBD2") : name;
        fake = rehearsal ? new FakeElm(System.currentTimeMillis()) : null;
        fakeStart = SystemClock.elapsedRealtime();
        state = CONNECTING;
        status = "Conectando con el adaptador…";
        Thread t = new Thread(() -> run(address), "obd");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    /** Stops reading and closes the Bluetooth link (a recording is stopped and kept first). */
    void disconnect() {
        if (rec != null) stopRecording();
        stop = true;
        closeSocket();
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    private void run(String address) {
        boolean wasLive = false;
        long lostSince = 0;
        try {
            while (!stop) {
                try {
                    open(address);
                    session();
                    return; // stop asked
                } catch (IOException e) {
                    closeSocket();
                    if (stop) return;
                    wasLive |= state == LIVE || lostSince != 0;
                    host.log("OBD link error: " + e.getMessage());
                    if (!wasLive) {
                        state = OFF;
                        status = "No conecta con el adaptador. ¿Está enchufado y con el contacto puesto?";
                        return;
                    }
                    if (lostSince == 0) lostSince = SystemClock.elapsedRealtime();
                    if (SystemClock.elapsedRealtime() - lostSince > 180_000) {
                        state = OFF;
                        status = "Conexión perdida con el adaptador";
                        host.log("OBD gave up reconnecting after 3 min");
                        return;
                    }
                    state = LOST;
                    status = "Conexión perdida. Reintentando…";
                    clearValues();
                    sleep(10_000);
                }
            }
        } catch (RuntimeException e) { // a command outside the list (a bug: never sent) or anything unexpected: stop, say it
            host.log("OBD stopped: " + e);
            status = "Error del OBD2: " + e.getMessage();
        } finally {
            closeSocket();
            if (rec != null) stopRecording(); // lost for good: what was recorded is kept
            state = OFF;
            if (stop) status = "";
            synchronized (this) { thread = null; }
            host.log("OBD end: " + sent + " commands sent, " + blocked + " blocked");
            host.ended();
        }
    }

    @SuppressLint("MissingPermission")
    private void open(String address) throws IOException {
        if (fake != null) { host.log("OBD rehearsal: pretend adapter (nothing goes to Bluetooth)"); return; }
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null || !ad.isEnabled()) throw new IOException("Bluetooth apagado");
        try { ad.cancelDiscovery(); } catch (SecurityException ignored) { /* without "Dispositivos cercanos": connecting still works */ }
        BluetoothDevice dev = ad.getRemoteDevice(address);
        BluetoothSocket s = null;
        try {
            s = dev.createRfcommSocketToServiceRecord(SPP);
            s.connect();
        } catch (IOException first) {
            host.log("OBD secure connect failed (" + first.getMessage() + "), trying insecure");
            closeQuietly(s);
            s = dev.createInsecureRfcommSocketToServiceRecord(SPP);
            s.connect();
        }
        socket = s;
        host.log("OBD connected to " + adapterName);
    }

    /** The adapter set up, the bike found, then the data in a loop. Returns when asked to stop; IOException when the link breaks. */
    private void session() throws IOException {
        state = CONNECTING;
        status = "Preparando el adaptador…";
        cmd("ATZ", 4000, true);
        cmd("ATE0", 1500, true);
        cmd("ATL0", 1500, true);
        cmd("ATS1", 1500, true);
        cmd("ATH0", 1500, true);
        cmd("ATAT1", 1500, true);
        cmd("ATI", 1500, true);
        double v = Obd.volts(cmd("ATRV", 1500, true));
        if (!Double.isNaN(v)) put(Obd.BATTERY, v);

        state = SEARCHING;
        status = "Buscando la moto…";
        List<Integer> pids = null;
        while (!stop && pids == null) {
            pids = findBike();
            if (pids == null) {
                status = "La moto no contesta. ¿Contacto puesto? Sigo intentándolo…";
                sleep(5000);
            }
        }
        if (stop) return;
        int proto = Obd.protocol(cmd("ATDPN", 1500, true));
        protocolText = Obd.protocolName(proto);
        cmd("ATDP", 1500, true);
        host.log("OBD bike found: " + protocolText + ", supported PIDs " + hexList(pids));

        List<Obd.Data> fast = new ArrayList<>(), slow = new ArrayList<>();
        for (Obd.Data d : Obd.ALL) {
            if (d.pid < 0) slow.add(d);
            else if (pids.contains(d.pid)) (d == Obd.RPM || d == Obd.SPEED ? fast : slow).add(d);
        }
        host.log("OBD reading every pass " + names(fast) + ", in turns " + names(slow));
        state = LIVE;
        status = "En directo";
        lastAnswerAt = SystemClock.elapsedRealtime();
        int[] misses = new int[Obd.ALL.length];
        int turn = 0;
        long lastSummary = 0;
        while (!stop) {
            if (wantCodes) {
                readCodesNow(proto);
                wantCodes = false;
            }
            List<Obd.Data> pass = new ArrayList<>(fast);
            for (int k = 0; k < 2 && !slow.isEmpty(); k++) pass.add(slow.get(turn++ % slow.size()));
            for (Obd.Data d : pass) {
                if (stop) return;
                double value;
                if (d.pid < 0) {
                    value = Obd.volts(cmd("ATRV", 1500, false));
                } else {
                    String r = cmd(String.format(Locale.US, "01%02X", d.pid), 2500, false);
                    value = Obd.decode(d.pid, Obd.data(r, d.pid));
                }
                int i = Obd.index(d);
                if (Double.isNaN(value)) {
                    if (++misses[i] == 5 && d.pid >= 0) host.log("OBD " + d.name + ": no answer 5 times in a row");
                    continue;
                }
                misses[i] = 0;
                put(d, value);
                if (d.pid >= 0) lastAnswerAt = SystemClock.elapsedRealtime();
            }
            boolean quiet = SystemClock.elapsedRealtime() - lastAnswerAt > 8000;
            status = quiet ? "La moto no contesta. ¿Contacto quitado?" : "En directo";
            long now = SystemClock.elapsedRealtime();
            if (now - lastSummary > 30_000) {
                lastSummary = now;
                double[] x = values();
                StringBuilder b = new StringBuilder("OBD live:");
                for (int k = 0; k < Obd.ALL.length; k++) if (!Double.isNaN(x[k])) b.append(' ').append(Obd.ALL[k].key).append('=').append(Obd.ALL[k].format(x[k]));
                host.log(b.toString());
            }
            if (fake != null) sleep(60); // the pretend adapter answers at once: about the pace of a real one
        }
    }

    /** The automatic search, then each protocol in turn. The supported PIDs, or null when the bike does not answer. */
    private List<Integer> findBike() throws IOException {
        cmd("ATSP0", 1500, true);
        String r = cmd("0100", 15_000, true);
        int[] mask = Obd.data(r, 0x00);
        for (int p = 1; p <= 9 && mask == null && !stop; p++) {
            status = "Buscando la moto (protocolo " + p + " de 9)…";
            cmd("ATSP" + p, 1500, true);
            mask = Obd.data(cmd("0100", 8000, true), 0x00);
        }
        if (mask == null) return null;
        List<Integer> pids = new ArrayList<>();
        int base = 0;
        while (mask != null) {
            List<Integer> got = Obd.supported(base, mask);
            pids.addAll(got);
            if (!got.contains(base + 0x20) || base >= 0xC0) break;
            base += 0x20;
            mask = Obd.data(cmd(String.format(Locale.US, "01%02X", base), 6000, true), base);
        }
        return pids;
    }

    /** Warning light and count (0101), stored (03), pending (07) and permanent (0A): only questions, nothing is cleared. */
    private void readCodesNow(int proto) throws IOException {
        Codes c = new Codes();
        Boolean can = proto < 0 ? null : Obd.isCan(proto);
        int[] m = Obd.monitor(cmd("0101", 4000, true));
        if (m != null) { c.mil = m[0]; c.count = m[1]; }
        c.stored = Obd.dtcs(cmd("03", 5000, true), 3, can);
        c.pending = Obd.dtcs(cmd("07", 5000, true), 7, can);
        c.permanent = Obd.dtcs(cmd("0A", 5000, true), 0x0A, can);
        c.when = System.currentTimeMillis();
        codes = c;
        host.log("OBD codes: light " + (c.mil < 0 ? "?" : c.mil == 1 ? "on" : "off") + ", count " + c.count + ", stored " + c.stored
                + ", pending " + c.pending + ", permanent " + c.permanent);
    }

    // ---------------------------------------------------------------- the text link

    /** Sends one command and returns the reply up to the prompt '>'. Throws on a command outside the list (never sent). */
    private String cmd(String command, long timeoutMs, boolean logIt) throws IOException {
        if (!Obd.allowed(command)) {
            blocked++;
            host.log("OBD BLOCKED " + command);
            throw new IllegalStateException("OBD command not allowed: " + command);
        }
        sent++;
        String reply;
        FakeElm f = fake;
        if (f != null) {
            sleep(20);
            if (stop) throw new IOException("stopped");
            reply = f.answer(command, System.currentTimeMillis());
        } else {
            BluetoothSocket s = socket;
            if (s == null) throw new IOException("no socket");
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            while (in.available() > 0) in.read(); // anything left over
            out.write((command + "\r").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            StringBuilder sb = new StringBuilder();
            long end = SystemClock.elapsedRealtime() + timeoutMs;
            boolean prompt = false;
            while (SystemClock.elapsedRealtime() < end && !stop) {
                if (in.available() > 0) {
                    int c = in.read();
                    if (c < 0) throw new IOException("link closed");
                    if (c == '>') { prompt = true; break; }
                    sb.append((char) c);
                } else {
                    sleep(10);
                }
            }
            reply = sb.toString();
            if (!prompt && !stop) host.log("OBD no prompt after " + timeoutMs + " ms for " + command);
        }
        if (logIt) host.log("OBD " + command + " -> " + reply.trim().replace('\r', '|').replace('\n', '|'));
        return reply;
    }

    private void closeSocket() {
        BluetoothSocket s = socket;
        socket = null;
        closeQuietly(s);
    }

    private static void closeQuietly(BluetoothSocket s) {
        if (s == null) return;
        try { s.close(); } catch (IOException ignored) { /* closed anyway */ }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static String hexList(List<Integer> pids) {
        StringBuilder b = new StringBuilder();
        for (int p : pids) b.append(b.length() == 0 ? "" : " ").append(String.format(Locale.US, "%02X", p));
        return b.toString();
    }

    private static String names(List<Obd.Data> list) {
        StringBuilder b = new StringBuilder();
        for (Obd.Data d : list) b.append(b.length() == 0 ? "" : ", ").append(d.key);
        return "[" + b + "]";
    }

    // ---------------------------------------------------------------- "Grabar datos"

    private volatile ObdTrip.Recorder rec;
    private volatile long recStartedAt;
    private ScheduledExecutorService ticker;
    private boolean gpsHeld;

    boolean isRecording() { return rec != null; }

    long recordingMs() { return rec == null ? 0 : SystemClock.elapsedRealtime() - recStartedAt; }

    double recordingKm() { ObdTrip.Recorder r = rec; return r == null ? 0 : r.gpsMetres() / 1000; }

    int recordingRows() { ObdTrip.Recorder r = rec; return r == null ? 0 : r.rows(); }

    boolean recordingWithGps() { return gpsHeld || fake != null; }

    /** The file being written now (not listed with the finished ones), or null. */
    String recordingName() { ObdTrip.Recorder r = rec; return r == null ? null : r.file.getName(); }

    /** Starts writing a line per second. Null when it started, else why not. */
    synchronized String startRecording() {
        if (rec != null) return null;
        if (state != LIVE) return "Conecta primero el adaptador.";
        long now = System.currentTimeMillis();
        try {
            rec = new ObdTrip.Recorder(new File(host.folder(), ObdTrip.fileName(now)), now);
        } catch (IOException e) {
            host.log("OBD recording not started: " + e);
            return "No puedo grabar: " + e.getMessage();
        }
        recStartedAt = SystemClock.elapsedRealtime();
        gpsHeld = fake == null && host.useGps();
        ticker = Executors.newSingleThreadScheduledExecutor();
        ticker.scheduleAtFixedRate(this::tick, 1, 1, TimeUnit.SECONDS);
        host.log("OBD recording started: " + rec.file.getName() + (gpsHeld || fake != null ? "" : " (without GPS: no permission)"));
        return null;
    }

    /** Stops and keeps the recording; null when it had nothing (under 3 lines: removed). */
    synchronized File stopRecording() {
        ObdTrip.Recorder r = rec;
        if (r == null) return null;
        rec = null;
        if (ticker != null) { ticker.shutdownNow(); ticker = null; }
        r.close();
        if (gpsHeld) { host.releaseGps(); gpsHeld = false; }
        host.log(String.format(Locale.US, "OBD recording stopped: %s, %d lines, %.2f km by GPS", r.file.getName(), r.rows(), r.gpsMetres() / 1000));
        if (r.rows() < 3) {
            if (!r.file.delete()) host.log("OBD short recording not deleted: " + r.file);
            return null;
        }
        return r.file;
    }

    private void tick() {
        ObdTrip.Recorder r = rec;
        if (r == null) return;
        try {
            android.location.Location f = fix();
            if (f != null) r.row(System.currentTimeMillis(), f.getLatitude(), f.getLongitude(), f.getAccuracy(), f.hasSpeed() ? f.getSpeed() * 3.6 : Double.NaN, values());
            else r.row(System.currentTimeMillis(), Double.NaN, Double.NaN, Double.NaN, Double.NaN, values());
        } catch (IOException | RuntimeException e) {
            host.log("OBD recording line not written: " + e);
        }
    }

    /** The GPS fix: the phone's, or in a rehearsal a pretend one that moves at the pretend speed along a public street. */
    private android.location.Location fix() {
        if (fake == null) return host.freshFix();
        double t = (SystemClock.elapsedRealtime() - fakeStart) / 1000.0, metres = 0;
        for (int s = 0; s < (int) t; s++) metres += FakeElm.speed(s) / 3.6;
        android.location.Location l = new android.location.Location("rehearsal");
        l.setLatitude(40.4168 + metres / 111_320.0); // north from the Puerta del Sol, Madrid
        l.setLongitude(-3.7038);
        l.setAccuracy(5);
        l.setSpeed((float) (FakeElm.speed(t) / 3.6));
        return l;
    }
}
