package io.opennoodoe.app;

import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The OBD2 screens (design approved on 15-dic): the tab (adapter, Conectar, the data live, the fault codes, «Grabar datos»
 * and the recordings), the fault codes, the summary of a recording, the page for the phone mount and its settings. All of it only
 * reads: nothing here clears codes or changes anything in the bike, and nothing goes to the display of the bike.
 */
final class ObdUi {
    private static final Locale ES = new Locale("es", "ES");
    /** The tiles of the tab, in the order of the design; the last one shows the short and the long mixture together. */
    private static final Obd.Data[] TILES = {Obd.COOLANT, Obd.BATTERY, Obd.INTAKE, Obd.MAP, Obd.BARO, Obd.MAF, Obd.LOAD, Obd.THROTTLE,
            Obd.ADVANCE, Obd.SHORT_TRIM};
    /** The rev counter goes to 10.000 rpm. No red zone: we do not know the one of the AK550 for sure. */
    private static final int RPM_SCALE = 10_000;

    private final MainActivity a;

    ObdUi(MainActivity a) { this.a = a; }

    private int dp(float v) { return Ui.dp(a, v); }

    private ObdLink link() { return a.service == null ? null : a.service.obd(); }

    private void toast(String s) { Toast.makeText(a, s, Toast.LENGTH_LONG).show(); }

    // ================================================================ the tab

    private TextView chip, liveLine, statusLine, recTitle, recSub, gpsV, bikeV, diffV, protoLine, fullHint, recCount;
    private LinearLayout idleBox, liveBox, recBanner, adapterBox, recordingsBox;
    private Button connectButton, cancelButton, recordButton, stopButton, codesButton, fullButton;
    private ImageView gauge;
    private final Gauge tabGauge = new Gauge();
    private final TextView[] tiles = new TextView[TILES.length];
    private String adapterKey = "", listKey; // null: the list not drawn yet
    private final Map<String, String> lines = new HashMap<>(); // the line of each recording in the list, worked out once

    View buildTab() {
        LinearLayout p = a.page();
        LinearLayout h = Ui.row(a);
        h.setPadding(0, dp(8), 0, dp(10));
        TextView title = Ui.big(a, "OBD2", 30, Ui.TEXT);
        title.setSingleLine(true);
        h.addView(title);
        h.addView(new View(a), gap());
        chip = Ui.chip(a, "Sin conectar", Ui.I_PLUG, Ui.MUTED, Ui.SURFACE);
        chip.setSingleLine(true);
        chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.setMaxWidth(dp(240));
        h.addView(chip, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), dp(10), 0, 0, 0));
        p.addView(h);

        // ---- not connected
        idleBox = vbox();
        idleBox.addView(Ui.text(a, "Los datos de la moto por el adaptador OBD2. Solo se conecta cuando tú lo pides.", 14, Ui.MUTED, false));
        LinearLayout ac = Ui.card(a);
        adapterBox = vbox();
        ac.addView(adapterBox);
        idleBox.addView(ac, Ui.margins(Ui.matchWrap(), 0, dp(14), 0, 0));
        connectButton = Ui.button(a, "CONECTAR", Ui.I_PLUG, Ui.PRIMARY, v -> connect());
        connectButton.setTextSize(18);
        idleBox.addView(connectButton, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)), 0, dp(14), 0, 0));
        statusLine = Ui.text(a, "", 13, Ui.MUTED, false);
        statusLine.setGravity(Gravity.CENTER);
        statusLine.setPadding(dp(8), dp(8), dp(8), 0);
        idleBox.addView(statusLine);
        cancelButton = Ui.button(a, "Cancelar", Ui.I_CLOSE, Ui.SECONDARY, v -> disconnect());
        cancelButton.setVisibility(View.GONE);
        idleBox.addView(cancelButton, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)), 0, dp(8), 0, 0));
        LinearLayout info = Ui.card(a);
        info.addView(infoRow(Ui.I_SHIELD, Ui.GREEN, "Solo lee. iBDoe nunca borra códigos ni cambia nada en la moto."));
        info.addView(Ui.divider(a));
        info.addView(infoRow(Ui.I_REC, Ui.MAGENTA, "Conectar enseña los datos en directo sin guardarlos. Para guardarlos, «Grabar datos»."));
        info.addView(Ui.divider(a));
        info.addView(infoRow(Ui.I_MOTO, Ui.CYAN, "Nada del OBD2 va a la pantalla de la moto."));
        idleBox.addView(info, Ui.margins(Ui.matchWrap(), 0, dp(16), 0, 0));
        p.addView(idleBox);

        // ---- connected
        liveBox = vbox();
        LinearLayout top = Ui.row(a);
        liveLine = Ui.text(a, "En directo. No se guarda nada.", 14, Ui.MUTED, false);
        top.addView(liveLine, Ui.weight(1));
        Button off = Ui.button(a, "Desconectar", null, Ui.SECONDARY, v -> askDisconnect());
        off.setTextSize(13);
        off.setMinHeight(0);
        off.setMinimumHeight(0);
        off.setPadding(dp(14), 0, dp(14), 0);
        top.addView(off, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)), dp(8), 0, 0, 0));
        liveBox.addView(top);
        recBanner = Ui.row(a);
        recBanner.setGravity(Gravity.CENTER_VERTICAL);
        recBanner.setPadding(dp(12), dp(10), dp(12), dp(10));
        recBanner.setBackground(Ui.round(Ui.MAGENTA_DARK, Ui.MAGENTA, dp(1), dp(14)));
        recBanner.addView(Ui.icon(a, "*O12 12 6", Ui.MAGENTA, 18));
        LinearLayout rt = vbox();
        rt.setPadding(dp(10), 0, 0, 0);
        recTitle = Ui.big(a, "Grabando", 20, Ui.MAGENTA_SOFT);
        rt.addView(recTitle);
        recSub = Ui.text(a, "", 12.5f, Ui.TEXT, false);
        rt.addView(recSub);
        recBanner.addView(rt, Ui.weight(1));
        recBanner.setVisibility(View.GONE);
        liveBox.addView(recBanner, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        gauge = new ImageView(a);
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(dp(230), dp(200));
        gl.gravity = Gravity.CENTER_HORIZONTAL;
        gl.topMargin = dp(6);
        liveBox.addView(gauge, gl);

        LinearLayout sc = Ui.card(a);
        sc.setPadding(dp(14), dp(10), dp(14), dp(12));
        sc.addView(Ui.text(a, "Velocidad", 12.5f, Ui.MUTED, false));
        LinearLayout sr = Ui.row(a);
        gpsV = speedColumn(sr, "GPS", ObdCharts.BLUE);
        bikeV = speedColumn(sr, "OBD2", ObdCharts.ORANGE);
        sc.addView(sr);
        diffV = Ui.text(a, "", 13, Ui.TEXT, false);
        diffV.setPadding(0, dp(6), 0, 0);
        sc.addView(diffV);
        liveBox.addView(sc, Ui.margins(Ui.matchWrap(), 0, dp(4), 0, 0));

        LinearLayout row = null;
        for (int i = 0; i < TILES.length; i++) {
            if (i % 2 == 0) {
                row = Ui.row(a);
                liveBox.addView(row, Ui.margins(Ui.matchWrap(), 0, dp(8), 0, 0));
            }
            tiles[i] = tile(row, TILES[i] == Obd.SHORT_TRIM ? "Mezcla corta / larga" : label(TILES[i]));
        }

        codesButton = Ui.button(a, "Códigos de avería", Ui.I_WARN, Ui.ALERT, v -> openCodes(true));
        liveBox.addView(codesButton, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)), 0, dp(14), 0, 0));
        recordButton = Ui.button(a, "GRABAR DATOS", Ui.I_REC, Ui.RECORD, v -> startRecording());
        recordButton.setTextSize(17);
        liveBox.addView(recordButton, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)), 0, dp(10), 0, 0));
        stopButton = Ui.button(a, "PARAR Y GUARDAR", Ui.I_STOP, Ui.LIGHT, v -> stopRecording());
        stopButton.setTextSize(17);
        stopButton.setVisibility(View.GONE);
        liveBox.addView(stopButton, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)), 0, dp(10), 0, 0));
        fullButton = Ui.button(a, "Pantalla completa (para el soporte)", Ui.I_FULL, Ui.SECONDARY, v -> showFull());
        liveBox.addView(fullButton, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)), 0, dp(10), 0, 0));
        fullHint = Ui.text(a, "Para verlo a pantalla completa en el soporte: Ajustes → «Ver el OBD2».", 12.5f, Ui.DIM, false);
        fullHint.setPadding(dp(4), dp(8), dp(4), 0);
        liveBox.addView(fullHint);
        protoLine = Ui.text(a, "", 12, Ui.DIM, false);
        protoLine.setPadding(dp(4), dp(10), dp(4), 0);
        liveBox.addView(protoLine);
        liveBox.setVisibility(View.GONE);
        p.addView(liveBox);

        // ---- the recordings, in both
        recCount = Ui.text(a, "", 13, Ui.MUTED, true);
        p.addView(headed("Grabaciones de datos", recCount));
        LinearLayout lc = Ui.card(a);
        recordingsBox = vbox();
        lc.addView(recordingsBox);
        p.addView(lc);
        return p;
    }

    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private View infoRow(String icon, int color, String text) {
        LinearLayout r = Ui.row(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12), dp(10), dp(12), dp(10));
        r.addView(Ui.icon(a, icon, color, 20));
        TextView t = Ui.text(a, text, 13, Ui.TEXT, false);
        t.setPadding(dp(12), 0, 0, 0);
        r.addView(t, Ui.weight(1));
        return r;
    }

    private TextView speedColumn(LinearLayout parent, String tag, int color) {
        LinearLayout c = vbox();
        TextView v = Ui.big(a, "—", 34, Ui.TEXT);
        c.addView(v);
        TextView t = Ui.text(a, "● " + tag, 12, color, true);
        c.addView(t);
        parent.addView(c, Ui.weight(1));
        return v;
    }

    private TextView tile(LinearLayout parent, String label) {
        LinearLayout t = vbox();
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        t.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(14)));
        TextView l = Ui.text(a, label, 12, Ui.MUTED, false);
        l.setSingleLine(true);
        l.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.addView(l);
        TextView v = Ui.big(a, "—", 26, Ui.TEXT);
        v.setSingleLine(true);
        v.setPadding(0, dp(2), 0, 0);
        t.addView(v);
        boolean first = parent.getChildCount() == 0;
        parent.addView(t, Ui.margins(Ui.weight(1), first ? 0 : dp(4), 0, first ? dp(4) : 0, 0));
        return v;
    }

    /** Room that stretches sideways only (a bare View with WRAP_CONTENT takes all the height it is offered). */
    private static LinearLayout.LayoutParams gap() { return new LinearLayout.LayoutParams(0, 0, 1); }

    /** The name on a tile ("Avance del encendido" does not fit). */
    private static String label(Obd.Data d) { return d == Obd.ADVANCE ? "Avance" : d.name; }

    /** A heading with a number on its right, both on the same line. */
    private LinearLayout headed(String title, TextView count) {
        LinearLayout h = Ui.row(a);
        h.setGravity(Gravity.BOTTOM);
        h.addView(Ui.section(a, title), Ui.weight(1));
        count.setPadding(0, 0, dp(4), dp(8));
        h.addView(count);
        return h;
    }

    /** "91 °C" with the unit smaller and muted. */
    private static CharSequence valueUnit(String value, String unit) {
        SpannableStringBuilder b = new SpannableStringBuilder(value);
        if (unit != null && !unit.isEmpty() && !"—".equals(value)) {
            int s = b.length();
            b.append(unit.equals("°") ? unit : " " + unit);
            b.setSpan(new RelativeSizeSpan(0.55f), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.setSpan(new ForegroundColorSpan(Ui.MUTED), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return b;
    }

    private static String tileText(Obd.Data d, double[] v) {
        if (d == Obd.SHORT_TRIM) {
            String s = Obd.SHORT_TRIM.format(v[Obd.index(Obd.SHORT_TRIM)]), l = Obd.LONG_TRIM.format(v[Obd.index(Obd.LONG_TRIM)]);
            return "—".equals(s) && "—".equals(l) ? "—" : s + " / " + l;
        }
        return d.format(v[Obd.index(d)]);
    }

    // ---- the speeds compared, over this connection: only where both are above 15 km/h (stopped or slow, the ratio means nothing)
    private double sumGps, sumBike;
    private int nBoth;

    private String diffText() {
        if (nBoth < 20 || sumGps <= 0) return "";
        long pct = Math.round((sumBike / sumGps - 1) * 100);
        return pct == 0 ? "La moto marca lo mismo que el GPS" : "La moto marca un " + Math.abs(pct) + " % " + (pct > 0 ? "más" : "menos");
    }

    /** "+6 %": how much more the bike says than the GPS, for the page of the phone mount. */
    private String diffShort() {
        if (nBoth < 20 || sumGps <= 0) return "";
        return signedPct((sumBike / sumGps - 1) * 100);
    }

    /** Called with the rest of the screen (every second; every half second while an OBD2 view is in front). */
    void refresh(NoodoeService s) {
        ObdLink o = s.obd();
        int st = o.state();
        boolean live = st == ObdLink.LIVE, rec = o.isRecording();
        boolean showLive = live || st == ObdLink.LOST || rec;
        double[] v = o.values();
        double gps = o.gpsKmh(), bike = v[Obd.index(Obd.SPEED)];
        if (st == ObdLink.OFF) { sumGps = 0; sumBike = 0; nBoth = 0; }
        else if (live && gps >= 15 && bike >= 15) { sumGps += gps; sumBike += bike; nBoth++; }

        if (live) Ui.setChip(a, chip, "Conectado · " + o.adapterName(), Ui.I_PLUG, Ui.GREEN, Ui.GREEN_DARK);
        else if (st == ObdLink.LOST) Ui.setChip(a, chip, "Conexión perdida", Ui.I_PLUG, Ui.AMBER, Ui.SURFACE);
        else if (st != ObdLink.OFF) Ui.setChip(a, chip, "Conectando…", Ui.I_PLUG, Ui.AMBER, Ui.SURFACE);
        else Ui.setChip(a, chip, "Sin conectar", Ui.I_PLUG, Ui.MUTED, Ui.SURFACE);

        if (a.tabIs(MainActivity.TAB_OBD) || fullShown) {
            idleBox.setVisibility(showLive ? View.GONE : View.VISIBLE);
            liveBox.setVisibility(showLive ? View.VISIBLE : View.GONE);
            if (!showLive) refreshIdle(s, o, st);
            else refreshLive(s, o, st, v, gps, bike);
            refreshRecordings(s, o);
        }
        if (codesShown) refreshCodes(o);
        if (fullShown) refreshFull(s, o, v, gps, bike);
        if (settingsBuilt) refreshSettings(s, o);
    }

    private void refreshIdle(NoodoeService s, ObdLink o, int st) {
        String name = s.obdName(), address = s.obdAddress();
        boolean chosen = !address.isEmpty();
        String key = address + "|" + name;
        if (!key.equals(adapterKey)) {
            adapterKey = key;
            adapterBox.removeAllViews();
            adapterBox.addView(Ui.listRow(a, Ui.I_PLUG, Ui.MAGENTA, chosen ? (name.isEmpty() ? address : name) : "Adaptador sin elegir",
                    chosen ? "Emparejado en Android · Bluetooth clásico" : "Elige el adaptador emparejado en Android",
                    chosen ? "Cambiar" : "Elegir", Ui.CYAN, v -> chooseAdapter()));
        }
        boolean busy = st != ObdLink.OFF;
        connectButton.setEnabled(!busy);
        connectButton.setText(busy ? "CONECTANDO…" : "CONECTAR");
        cancelButton.setVisibility(busy ? View.VISIBLE : View.GONE);
        String status = o.status();
        if (busy || !status.isEmpty()) {
            statusLine.setText(status);
            statusLine.setTextColor(Ui.AMBER);
        } else {
            statusLine.setText("Con el contacto puesto y el adaptador enchufado");
            statusLine.setTextColor(Ui.MUTED);
        }
    }

    private void refreshLive(NoodoeService s, ObdLink o, int st, double[] v, double gps, double bike) {
        boolean rec = o.isRecording(), live = st == ObdLink.LIVE;
        String status = o.status();
        boolean fine = live && "En directo".equals(status);
        liveLine.setText(fine ? (rec ? "En directo." : "En directo. No se guarda nada.") : status);
        liveLine.setTextColor(fine ? Ui.MUTED : Ui.AMBER);
        recBanner.setVisibility(rec ? View.VISIBLE : View.GONE);
        if (rec) {
            recTitle.setText("Grabando · " + clock(o.recordingMs()));
            recSub.setText(km(o.recordingKm()) + (o.recordingWithGps() ? " · cada segundo, con la posición y la velocidad del GPS"
                    : " · cada segundo, sin GPS (falta el permiso de ubicación)"));
        }
        double rpm = v[Obd.index(Obd.RPM)];
        gauge.setImageBitmap(tabGauge.draw(dp(230), dp(200), rpm));
        gauge.invalidate();
        gpsV.setText(valueUnit(Double.isNaN(gps) ? "—" : String.valueOf(Math.round(gps)), "km/h"));
        bikeV.setText(valueUnit(Obd.SPEED.format(bike), "km/h"));
        diffV.setText(diffText());
        diffV.setVisibility(diffV.length() == 0 ? View.GONE : View.VISIBLE);
        for (int i = 0; i < TILES.length; i++) tiles[i].setText(valueUnit(tileText(TILES[i], v), TILES[i].unit));
        ObdLink.Codes c = o.codes();
        int n = c == null || c.stored == null ? -1 : c.stored.size() + (c.pending == null ? 0 : c.pending.size()) + (c.permanent == null ? 0 : c.permanent.size());
        codesButton.setText(o.readingCodes() ? "Leyendo los códigos…" : n < 0 ? "Códigos de avería" : n == 0 ? "Códigos de avería: ninguno" : "Códigos de avería (" + n + ")");
        codesButton.setEnabled(live || c != null);
        recordButton.setVisibility(rec ? View.GONE : View.VISIBLE);
        recordButton.setEnabled(live);
        stopButton.setVisibility(rec ? View.VISIBLE : View.GONE);
        boolean phoneObd = a.prefs.getBoolean("phone_obd", false);
        fullButton.setVisibility(phoneObd ? View.VISIBLE : View.GONE);
        fullHint.setVisibility(phoneObd ? View.GONE : View.VISIBLE);
        String proto = o.protocolText();
        protoLine.setText(proto.isEmpty() ? "" : "Protocolo: " + proto + " · " + String.format(ES, "%,d", o.commandsSent()) + " órdenes, todas de solo lectura");
    }

    private void refreshRecordings(NoodoeService s, ObdLink o) {
        List<File> all = s.obdRecordings();
        String current = o.recordingName();
        final List<File> files = new ArrayList<>();
        StringBuilder key = new StringBuilder();
        for (File f : all) {
            if (f.getName().equals(current)) continue;
            files.add(f);
            key.append(f.getName()).append(f.length()).append(lines.containsKey(f.getName()) ? "+" : "-").append(',');
        }
        if (key.toString().equals(listKey)) return;
        listKey = key.toString();
        recCount.setText(files.isEmpty() ? "" : String.valueOf(files.size()));
        recordingsBox.removeAllViews();
        if (files.isEmpty()) {
            TextView none = Ui.text(a, "Ninguna todavía. Con el adaptador conectado, «Grabar datos» guarda un dato por segundo de todo lo que da la moto, "
                    + "con la posición y la velocidad del GPS.", 13, Ui.MUTED, false);
            none.setPadding(dp(14), dp(12), dp(14), dp(12));
            recordingsBox.addView(none);
            return;
        }
        final List<File> missing = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            final File f = files.get(i);
            if (i > 0) recordingsBox.addView(Ui.divider(a));
            String line = lines.get(f.getName());
            if (line == null) { missing.add(f); line = "…"; }
            recordingsBox.addView(Ui.listRow(a, Ui.I_GAUGE, Ui.CYAN, when(ObdTrip.startOf(f)), line, null, 0, v -> openSummary(f)));
        }
        if (!missing.isEmpty()) a.worker.execute(() -> {
            for (File f : missing) {
                String line;
                try { line = listLine(ObdTrip.summarize(ObdTrip.read(f))); } catch (Exception e) { line = "No se puede leer"; }
                final String l = line;
                a.runOnUiThread(() -> { lines.put(f.getName(), l); listKey = null; });
            }
        });
    }

    private static String listLine(ObdTrip.Summary sm) {
        StringBuilder b = new StringBuilder(duration(sm.seconds));
        double km = sm.obdKm > 0 ? sm.obdKm : sm.gpsKm;
        if (km > 0) b.append(" · ").append(km(km));
        if (!Double.isNaN(sm.coolMin)) b.append(" · refrigerante ").append(Math.round(sm.coolMin)).append(" → ").append(Math.round(sm.coolMax)).append(" °C");
        return b.toString();
    }

    // ---- actions of the tab

    @android.annotation.SuppressLint("MissingPermission")
    void chooseAdapter() {
        NoodoeService s = a.service;
        if (s == null) return;
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null) { toast("Este móvil no tiene Bluetooth."); return; }
        if (!a.hasConnectPermission()) {
            a.requestRequiredPermissions();
            toast("Da permiso de «Dispositivos cercanos» (Bluetooth) y vuelve a pulsar.");
            return;
        }
        if (!ad.isEnabled()) { toast("Enciende el Bluetooth del móvil."); return; }
        String moto = s.getSelectedAddress(), current = s.obdAddress();
        final List<BluetoothDevice> paired = new ArrayList<>();
        for (BluetoothDevice d : ad.getBondedDevices()) if (!d.getAddress().equals(moto)) paired.add(d); // the display of the bike is not an adapter
        java.util.Collections.sort(paired, (x, y) -> Integer.compare(rank(x), rank(y)));
        String[] items = new String[paired.size() + 1];
        for (int i = 0; i < paired.size(); i++) {
            BluetoothDevice d = paired.get(i);
            items[i] = (d.getName() == null ? d.getAddress() : d.getName()) + (d.getAddress().equals(current) ? "  ✓ elegido" : "");
        }
        items[paired.size()] = "＋ Emparejar un adaptador nuevo (ajustes de Bluetooth)";
        new AlertDialog.Builder(a).setTitle("Elige el adaptador OBD2")
                .setItems(items, (dlg, which) -> {
                    if (which == paired.size()) {
                        new AlertDialog.Builder(a).setTitle("Emparejar el adaptador")
                                .setMessage("1. Enchufa el adaptador en la toma OBD2 de la moto y pon el contacto.\n\n2. En Ajustes → Bluetooth del móvil, busca "
                                        + "dispositivos y elige el adaptador (suele llamarse OBDII, OBD2 o ELM327). Si pide un código, suele ser 1234 o 0000.\n\n"
                                        + "3. Vuelve a iBDoe y elígelo en esta lista.\n\nSolo valen los adaptadores de Bluetooth clásico (los que se emparejan en "
                                        + "los ajustes de Android).")
                                .setPositiveButton("Abrir ajustes de Bluetooth", (d2, w2) -> {
                                    try { a.startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)); }
                                    catch (RuntimeException e) { toast("Abre Ajustes → Bluetooth del móvil."); }
                                })
                                .setNegativeButton("Cerrar", null).show();
                        return;
                    }
                    BluetoothDevice d = paired.get(which);
                    s.setObdAdapter(d.getAddress(), d.getName() == null ? d.getAddress() : d.getName());
                    adapterKey = "";
                    a.refresh();
                })
                .setNegativeButton("Cancelar", null).show();
    }

    @android.annotation.SuppressLint("MissingPermission")
    private static int rank(BluetoothDevice d) {
        String n = d.getName();
        return n != null && n.toUpperCase(Locale.ROOT).matches(".*(OBD|ELM|327|V-?LINK|VGATE|KONNWEI|ICAR|SCAN).*") ? 0 : 1;
    }

    private void connect() {
        NoodoeService s = a.service;
        if (s == null) return;
        if (s.obdAddress().isEmpty()) { chooseAdapter(); return; }
        if (!a.hasConnectPermission()) {
            a.requestRequiredPermissions();
            toast("Da permiso de «Dispositivos cercanos» (Bluetooth) y vuelve a pulsar.");
            return;
        }
        String why = s.obdConnect();
        if (why != null) toast(why);
        a.refresh();
    }

    private void disconnect() {
        ObdLink o = link();
        if (o != null) o.disconnect();
        a.refresh();
    }

    private void askDisconnect() {
        ObdLink o = link();
        if (o == null) return;
        if (!o.isRecording()) { disconnect(); return; }
        new AlertDialog.Builder(a).setTitle("¿Desconectar el adaptador?").setMessage("Se para la grabación y se guarda lo grabado.")
                .setPositiveButton("Desconectar", (d, w) -> {
                    File f = o.stopRecording();
                    o.disconnect();
                    if (f != null) toast("Grabación guardada.");
                    a.refresh();
                })
                .setNegativeButton("Seguir", null).show();
    }

    private void startRecording() {
        NoodoeService s = a.service;
        ObdLink o = link();
        if (s == null || o == null) return;
        if (a.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            a.requestRequiredPermissions();
            toast("Sin permiso de ubicación se graba sin la posición ni la velocidad del GPS.");
        } else if (!s.locationEnabledOnPhone()) {
            toast("La ubicación del móvil está apagada: se graba sin la posición ni la velocidad del GPS hasta que la enciendas.");
        }
        String why = o.startRecording();
        if (why != null) { toast(why); return; }
        a.askBatteryExemption(false);
        a.refresh();
    }

    private void stopRecording() {
        ObdLink o = link();
        if (o == null) return;
        File f = o.stopRecording();
        if (f == null) toast("No se ha guardado: menos de 3 segundos de datos.");
        else openSummary(f);
        a.refresh();
    }

    // ================================================================ the fault codes

    private View codesPage;
    private LinearLayout codesBox;
    private TextView milText, readText;
    private ImageView milIcon;
    private boolean codesShown;
    private String codesKey = "";

    View buildCodes() {
        LinearLayout p = a.page();
        p.addView(backLink());
        LinearLayout h = Ui.row(a);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(Ui.big(a, "Códigos de avería", 30, Ui.TEXT), Ui.weight(1));
        ImageView again = Ui.icon(a, Ui.I_RELOAD, Ui.CYAN, 24);
        again.setPadding(dp(10), dp(10), dp(10), dp(10));
        again.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(22)));
        again.setContentDescription("Volver a leer");
        again.setOnClickListener(v -> readCodes());
        h.addView(again, new LinearLayout.LayoutParams(dp(44), dp(44)));
        p.addView(h);
        LinearLayout mc = Ui.card(a);
        LinearLayout mr = Ui.row(a);
        mr.setGravity(Gravity.CENTER_VERTICAL);
        mr.setPadding(dp(12), dp(12), dp(12), dp(12));
        milIcon = Ui.icon(a, Ui.I_WARN, Ui.MUTED, 24);
        mr.addView(milIcon);
        LinearLayout mt = vbox();
        mt.setPadding(dp(12), 0, 0, 0);
        milText = Ui.text(a, "", 15, Ui.TEXT, true);
        mt.addView(milText);
        readText = Ui.text(a, "", 12.5f, Ui.MUTED, false);
        mt.addView(readText);
        mr.addView(mt, Ui.weight(1));
        mc.addView(mr);
        p.addView(mc, Ui.margins(Ui.matchWrap(), 0, dp(12), 0, 0));
        codesBox = vbox();
        p.addView(codesBox);
        TextView foot = Ui.text(a, "iBDoe nunca borra códigos ni apaga el testigo: solo los lee. Las descripciones son las genéricas del estándar OBD2, "
                + "en español; los códigos propios de la marca vienen en su manual de taller.", 12.5f, Ui.DIM, false);
        foot.setPadding(dp(4), dp(14), dp(4), 0);
        p.addView(foot);
        codesPage = a.subPage(p);
        return codesPage;
    }

    private TextView backLink() {
        TextView back = Ui.text(a, "‹  Volver", 15, Ui.CYAN, true);
        back.setPadding(0, dp(8), 0, dp(8));
        back.setOnClickListener(v -> closeSub());
        return back;
    }

    private void openCodes(boolean read) {
        ObdLink o = link();
        if (o == null) return;
        if (read && o.connected() && o.codes() == null) o.readCodes();
        codesKey = "";
        showSub(codesPage);
        refreshCodes(o);
    }

    private void readCodes() {
        ObdLink o = link();
        if (o == null) return;
        if (!o.connected()) { toast("Conecta el adaptador para leer los códigos."); return; }
        o.readCodes();
        codesKey = "";
        refreshCodes(o);
    }

    private void refreshCodes(ObdLink o) {
        ObdLink.Codes c = o.codes();
        boolean reading = o.readingCodes();
        String key = reading + "|" + (c == null ? "-" : c.when) + "|" + o.connected();
        if (key.equals(codesKey)) return;
        codesKey = key;
        if (c == null) {
            milIcon.setImageDrawable(new Ui.Icon(Ui.I_WARN, Ui.MUTED));
            milText.setText(reading ? "Leyendo los códigos…" : "Testigo de avería: sin leer");
            readText.setText(reading ? "Un momento: se preguntan entre dos lecturas de los datos." : o.connected() ? "Pulsa el botón de arriba a la derecha para leerlos." : "Conecta el adaptador para leerlos.");
        } else {
            boolean on = c.mil == 1;
            milIcon.setImageDrawable(c.mil == 0 ? new Ui.Icon(Ui.I_SHIELD, Ui.GREEN) : new Ui.Icon(Ui.I_WARN, on ? Ui.RED : Ui.MUTED));
            milText.setText("Testigo de avería: " + (c.mil < 0 ? "la moto no lo dice" : on ? "encendido" : "apagado"));
            readText.setText(reading ? "Leyendo otra vez…" : "Leídos " + when(c.when).toLowerCase(ES).replace(" · ", " a las "));
        }
        codesBox.removeAllViews();
        if (c == null) return;
        codeSection("Guardados", c.stored);
        codeSection("Pendientes", c.pending);
        codeSection("Permanentes", c.permanent);
    }

    private void codeSection(String title, List<String> codes) {
        TextView n = Ui.text(a, codes == null ? "" : String.valueOf(codes.size()), 13, codes == null || codes.isEmpty() ? Ui.MUTED : Ui.RED_SOFT, true);
        codesBox.addView(headed(title, n));
        LinearLayout card = Ui.card(a);
        if (codes == null || codes.isEmpty()) {
            TextView t = Ui.text(a, codes == null ? "La moto no contesta a esta consulta" : "Ninguno", 13.5f, Ui.MUTED, false);
            t.setPadding(dp(14), dp(12), dp(14), dp(12));
            card.addView(t);
        } else {
            for (int i = 0; i < codes.size(); i++) {
                String code = codes.get(i);
                if (i > 0) card.addView(Ui.divider(a));
                LinearLayout r = vbox();
                r.setPadding(dp(14), dp(10), dp(14), dp(12));
                LinearLayout top = Ui.row(a);
                top.setGravity(Gravity.CENTER_VERTICAL);
                top.addView(Ui.big(a, code, 22, Ui.TEXT));
                boolean generic = DtcNames.generic(code);
                top.addView(Ui.chip(a, generic ? "Genérico" : "Del fabricante", null, generic ? Ui.CYAN : Ui.MAGENTA_SOFT, generic ? Ui.CYAN_DARK : Ui.MAGENTA_DARK),
                        Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), dp(10), 0, 0, 0));
                r.addView(top);
                TextView d = Ui.text(a, DtcNames.text(code), 13.5f, DtcNames.describe(code) != null ? Ui.TEXT : Ui.MUTED, false);
                d.setPadding(0, dp(4), 0, 0);
                r.addView(d);
                card.addView(r);
            }
        }
        codesBox.addView(card);
    }

    // ================================================================ the summary of a recording

    private View summaryPage;
    private LinearLayout summaryBox;
    private TextView summarySub;
    private File summaryFile;
    private boolean summaryShown;
    /** For the rehearsal: run when the summary on screen is complete. */
    private Runnable summaryReady;

    View buildSummary() {
        LinearLayout p = a.page();
        p.addView(backLink());
        p.addView(Ui.big(a, "Grabación de datos", 30, Ui.TEXT));
        summarySub = Ui.text(a, "", 14, Ui.MUTED, false);
        summarySub.setPadding(0, dp(4), 0, 0);
        p.addView(summarySub);
        summaryBox = vbox();
        p.addView(summaryBox);
        summaryPage = a.subPage(p);
        return summaryPage;
    }

    void openSummary(final File f) {
        summaryFile = f;
        showSub(summaryPage);
        summarySub.setText(when(ObdTrip.startOf(f)));
        summaryBox.removeAllViews();
        TextView wait = Ui.text(a, "Calculando…", 14, Ui.MUTED, false);
        wait.setPadding(0, dp(16), 0, 0);
        summaryBox.addView(wait);
        final int w = a.getResources().getDisplayMetrics().widthPixels - dp(32);
        final float density = a.getResources().getDisplayMetrics().density;
        a.worker.execute(() -> {
            ObdTrip.Summary sm = null;
            Bitmap[] charts = null;
            String error = null;
            try {
                sm = ObdTrip.summarize(ObdTrip.read(f));
                charts = new Bitmap[]{ObdCharts.speed(sm, w, density), ObdCharts.rpm(sm, w, density), ObdCharts.coolant(sm, w, density)};
            } catch (Exception e) {
                error = e.toString();
            }
            final ObdTrip.Summary fsm = sm;
            final Bitmap[] fch = charts;
            final String ferr = error;
            a.runOnUiThread(() -> {
                if (summaryFile != f) return;
                if (fsm == null) {
                    summaryBox.removeAllViews();
                    summaryBox.addView(Ui.text(a, "No se puede leer esta grabación: " + ferr, 14, Ui.RED, false));
                } else {
                    fillSummary(f, fsm, fch);
                }
                Runnable r = summaryReady;
                summaryReady = null;
                if (r != null) a.ui.postDelayed(r, 800);
            });
        });
    }

    private void fillSummary(final File f, ObdTrip.Summary sm, Bitmap[] charts) {
        long start = ObdTrip.startOf(f);
        String end = new SimpleDateFormat("HH:mm", ES).format(new Date(start + sm.seconds * 1000L));
        summarySub.setText(dayLong(start) + " · " + new SimpleDateFormat("HH:mm", ES).format(new Date(start)) + " – " + end);
        summaryBox.removeAllViews();

        boolean bikeKm = sm.obdKm > 0;
        String[][] t = {
                {"Duración", sm.seconds < 60 ? String.valueOf(sm.seconds) : String.valueOf(Math.round(sm.seconds / 60.0)), sm.seconds < 60 ? "s" : "min"},
                {bikeKm ? "Distancia (moto)" : "Distancia (GPS)", dec1(bikeKm ? sm.obdKm : sm.gpsKm), "km"},
                {Double.isNaN(sm.maxObd) ? "Vel. máx. (GPS)" : "Vel. máx. (moto)", whole(Double.isNaN(sm.maxObd) ? sm.maxGps : sm.maxObd), "km/h"},
                {"Vueltas máximas", Obd.RPM.format(sm.rpmMax), "rpm"},
                {"Vueltas de media", Obd.RPM.format(sm.rpmMean), "rpm"},
                {"Refrigerante", Double.isNaN(sm.coolMin) ? "—" : Math.round(sm.coolMin) + " → " + Math.round(sm.coolMax), "°C"}};
        LinearLayout row = null;
        for (int i = 0; i < t.length; i++) {
            if (i % 2 == 0) {
                row = Ui.row(a);
                summaryBox.addView(row, Ui.margins(Ui.matchWrap(), 0, dp(i == 0 ? 14 : 8), 0, 0));
            }
            tile(row, t[i][0]).setText(valueUnit(t[i][1], t[i][2]));
        }
        List<String> more = new ArrayList<>();
        if (!Double.isNaN(sm.coolAt80)) more.add("refrigerante a 80 °C a los " + Math.round(sm.coolAt80) + " min");
        if (!Double.isNaN(sm.coolAt90)) more.add("a 90 °C a los " + Math.round(sm.coolAt90) + " min");
        if (!Double.isNaN(sm.battMin)) more.add("batería " + Obd.BATTERY.format(sm.battMin) + (Math.abs(sm.battMax - sm.battMin) >= 0.05 ? "–" + Obd.BATTERY.format(sm.battMax) : "") + " V");
        if (!more.isEmpty()) {
            String m = String.join(" · ", more);
            TextView mt = Ui.text(a, Character.toUpperCase(m.charAt(0)) + m.substring(1) + ".", 13, Ui.MUTED, false);
            mt.setPadding(dp(4), dp(10), dp(4), 0);
            summaryBox.addView(mt);
        }

        summaryBox.addView(Ui.section(a, "GPS y moto"));
        LinearLayout cmp = Ui.card(a);
        cmp.setPadding(dp(14), dp(12), dp(14), dp(12));
        String lead;
        if (Double.isNaN(sm.diffPct)) {
            lead = "No hay bastantes datos con las dos velocidades a la vez para compararlas (hace falta más de 300 m con el GPS y la moto).";
        } else {
            long pct = Math.round(sm.diffPct);
            boolean secs = sm.seconds < 120;
            lead = "Donde hay los dos datos (" + (secs ? sm.bothSeconds + " de los " + sm.seconds + " s" : Math.round(sm.bothSeconds / 60.0) + " de los "
                    + Math.round(sm.seconds / 60.0) + " min") + "), la moto marca "
                    + (pct == 0 ? "lo mismo que el GPS." : "un " + Math.abs(pct) + " % " + (pct > 0 ? "más" : "menos") + " que el GPS.");
        }
        cmp.addView(Ui.text(a, lead, 14, Ui.TEXT, false));
        if (!Double.isNaN(sm.diffPct)) {
            cmp.addView(tableRow(new String[]{"", "GPS", "Moto", "Diferencia"}, true));
            cmp.addView(tableRow(new String[]{"Distancia", dec1(sm.bothGpsKm) + " km", dec1(sm.bothObdKm) + " km", signedPct(sm.diffPct)}, false));
            if (!Double.isNaN(sm.meanGps)) cmp.addView(tableRow(new String[]{"Media en marcha", whole(sm.meanGps) + " km/h", whole(sm.meanObd) + " km/h",
                    signedPct((sm.meanObd / sm.meanGps - 1) * 100)}, false));
        }
        summaryBox.addView(cmp);

        summaryBox.addView(Ui.section(a, "Gráficas"));
        String[] names = {"Velocidad", "Vueltas", "Refrigerante"};
        for (int i = 0; i < names.length && charts != null; i++) {
            summaryBox.addView(Ui.text(a, names[i], 14, Ui.TEXT, true), Ui.margins(Ui.matchWrap(), dp(2), i == 0 ? 0 : dp(10), 0, dp(4)));
            ImageView iv = new ImageView(a);
            iv.setImageBitmap(charts[i]);
            iv.setAdjustViewBounds(true);
            iv.setBackground(Ui.round(ObdCharts.CARD, Ui.LINE, dp(1), dp(12)));
            iv.setClipToOutline(true);
            summaryBox.addView(iv, Ui.matchWrap());
        }

        summaryBox.addView(Ui.button(a, "Exportar CSV", Ui.I_SHARE, Ui.SECONDARY, v -> exportCsv(f)),
                Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)), 0, dp(18), 0, 0));
        summaryBox.addView(Ui.button(a, "Borrar grabación", Ui.I_TRASH, Ui.DANGER, v -> askDelete(f)),
                Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)), 0, dp(8), 0, 0));
        TextView note = Ui.text(a, "El CSV lleva un dato por segundo: la hora, la posición y la velocidad del GPS y todo lo que dio la moto.", 12.5f, Ui.DIM, false);
        note.setPadding(dp(4), dp(10), dp(4), 0);
        summaryBox.addView(note);
    }

    private View tableRow(String[] cells, boolean head) {
        LinearLayout r = Ui.row(a);
        r.setPadding(0, dp(head ? 12 : 6), 0, 0);
        float[] w = {30, 22, 22, 26};
        for (int i = 0; i < cells.length; i++) {
            TextView t = Ui.text(a, cells[i], head ? 12 : 13.5f, head ? Ui.MUTED : i == 0 ? Ui.MUTED : Ui.TEXT, !head && i > 0);
            t.setGravity(i == 0 ? Gravity.START : Gravity.END);
            if (i > 0) t.setSingleLine(true);
            if (head && i == 1) t.setTextColor(ObdCharts.BLUE);
            if (head && i == 2) t.setTextColor(ObdCharts.ORANGE);
            r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w[i]));
        }
        return r;
    }

    private void exportCsv(final File f) {
        new Thread(() -> {
            try {
                File copy = LogShareProvider.exportCsv(a.getApplicationContext(), f);
                a.runOnUiThread(() -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/csv");
                    send.putExtra(Intent.EXTRA_STREAM, LogShareProvider.uriFor(a, copy));
                    send.putExtra(Intent.EXTRA_SUBJECT, copy.getName());
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    a.startActivity(Intent.createChooser(send, "Exportar CSV"));
                });
            } catch (java.io.IOException e) {
                a.runOnUiThread(() -> toast("No se pudo exportar: " + e.getMessage()));
            }
        }, "csv-export").start();
    }

    private void askDelete(final File f) {
        new AlertDialog.Builder(a).setTitle("¿Borrar la grabación?").setMessage(when(ObdTrip.startOf(f)) + ". No se puede deshacer.")
                .setPositiveButton("Borrar", (d, w) -> {
                    if (!f.delete()) toast("No se pudo borrar.");
                    lines.remove(f.getName());
                    listKey = null;
                    closeSub();
                })
                .setNegativeButton("Cancelar", null).show();
    }

    // ================================================================ sub-pages

    boolean subShown() { return codesShown || summaryShown; }

    private void showSub(View page) {
        a.hidePages();
        codesShown = page == codesPage;
        summaryShown = page == summaryPage;
        codesPage.setVisibility(codesShown ? View.VISIBLE : View.GONE);
        summaryPage.setVisibility(summaryShown ? View.VISIBLE : View.GONE);
    }

    void hideSubs() {
        codesShown = false;
        summaryShown = false;
        summaryFile = null;
        if (codesPage != null) codesPage.setVisibility(View.GONE);
        if (summaryPage != null) summaryPage.setVisibility(View.GONE);
    }

    void closeSub() { a.showTab(MainActivity.TAB_OBD); }

    // ================================================================ the page for the phone mount

    private FrameLayout full;
    private LinearLayout fullBody, fullLeft, fullGrid;
    private TextView fRec, fRpm, fGps, fBike, fDiff, fFoot, fCount, fState;
    private ProgressBar fRpmBar;
    private ImageView fMap, fRotate;
    private boolean fullShown;
    private String gridKey = "";
    private final Map<Obd.Data, TextView> fullTiles = new HashMap<>();
    private int padL, padT, padR, padB;

    boolean fullShown() { return fullShown; }

    View buildFull() {
        full = new FrameLayout(a);
        full.setBackgroundColor(Ui.NIGHT);
        full.setVisibility(View.GONE);
        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        LinearLayout col = vbox();
        sv.addView(col);
        full.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout h = Ui.row(a);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(Ui.big(a, "OBD2", 26, Ui.TEXT));
        fRec = Ui.chip(a, "Grabando", "*O12 12 6", Ui.MAGENTA_SOFT, Ui.MAGENTA_DARK);
        h.addView(fRec, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), dp(10), 0, 0, 0));
        h.addView(new View(a), gap());
        fMap = round(Ui.I_MAP, "Ver la navegación", v -> toMap());
        h.addView(fMap, Ui.margins(new LinearLayout.LayoutParams(dp(44), dp(44)), dp(6), 0, 0, 0));
        fRotate = round(Ui.I_ROTATE, "Girar: vertical u horizontal", v -> {
            a.prefs.edit().putBoolean("full_landscape", !a.prefs.getBoolean("full_landscape", false)).apply();
            a.applyOrientation();
        });
        h.addView(fRotate, Ui.margins(new LinearLayout.LayoutParams(dp(44), dp(44)), dp(6), 0, 0, 0));
        h.addView(round(Ui.I_CLOSE, "Cerrar", v -> closeFull()), Ui.margins(new LinearLayout.LayoutParams(dp(44), dp(44)), dp(6), 0, 0, 0));
        col.addView(h);
        fState = Ui.text(a, "", 14, Ui.AMBER, true);
        fState.setPadding(0, dp(6), 0, 0);
        col.addView(fState);

        fullBody = new LinearLayout(a);
        fullLeft = vbox();
        LinearLayout hero = vbox();
        hero.setPadding(dp(16), dp(12), dp(16), dp(14));
        hero.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(18)));
        hero.addView(Ui.text(a, "Revoluciones", 14, Ui.MUTED, false));
        fRpm = Ui.big(a, "—", 76, Ui.TEXT);
        fRpm.setSingleLine(true);
        hero.addView(fRpm);
        fRpmBar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        fRpmBar.setMax(RPM_SCALE);
        fRpmBar.setProgressTintList(ColorStateList.valueOf(Ui.CYAN));
        fRpmBar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.LINE));
        hero.addView(fRpmBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));
        fullLeft.addView(hero, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        LinearLayout sp = Ui.row(a);
        sp.setPadding(dp(16), dp(12), dp(16), dp(14));
        sp.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(18)));
        sp.setGravity(Gravity.BOTTOM);
        LinearLayout g = vbox();
        g.addView(Ui.text(a, "Velocidad · GPS", 14, Ui.MUTED, false));
        fGps = Ui.big(a, "—", 60, Ui.TEXT);
        fGps.setSingleLine(true);
        g.addView(fGps);
        sp.addView(g, Ui.weight(1));
        LinearLayout b = vbox();
        b.setGravity(Gravity.END);
        TextView bt = Ui.text(a, "Moto", 14, Ui.MUTED, false);
        bt.setGravity(Gravity.END);
        b.addView(bt);
        fBike = Ui.big(a, "—", 34, Ui.TEXT);
        fBike.setGravity(Gravity.END);
        b.addView(fBike);
        fDiff = Ui.text(a, "", 13, Ui.MUTED, true);
        fDiff.setGravity(Gravity.END);
        b.addView(fDiff);
        sp.addView(b);
        fullLeft.addView(sp, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        fullGrid = vbox();
        fullBody.addView(fullLeft);
        fullBody.addView(fullGrid);
        col.addView(fullBody, Ui.matchWrap());

        LinearLayout foot = Ui.row(a);
        foot.setPadding(dp(4), dp(14), dp(4), 0);
        fFoot = Ui.text(a, "‹ ›  Desliza para la navegación", 13, Ui.MUTED, false);
        foot.addView(fFoot, Ui.weight(1));
        fCount = Ui.text(a, "", 13, Ui.DIM, false);
        foot.addView(fCount);
        col.addView(foot);

        // a swipe to either side goes to the navigation (the buttons still work: they take their own taps)
        final GestureDetector swipe = new GestureDetector(a, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null) return false;
                float dx = e2.getX() - e1.getX(), dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > dp(70) && Math.abs(dx) > Math.abs(dy) * 1.5f && a.mapForObd()) { toMap(); return true; }
                return false;
            }
        });
        sv.setOnTouchListener((v, ev) -> { swipe.onTouchEvent(ev); return false; }); // the scroll still works
        full.setOnTouchListener((v, ev) -> { swipe.onTouchEvent(ev); return true; }); // nothing goes through to the app below

        full.setOnApplyWindowInsetsListener((v, insets) -> {
            int l = 0, t = 0, r = 0, bo = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets c = insets.getInsets(android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.systemBars());
                l = c.left; t = c.top; r = c.right; bo = c.bottom;
            } else if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                android.view.DisplayCutout c = insets.getDisplayCutout();
                l = c.getSafeInsetLeft(); t = c.getSafeInsetTop(); r = c.getSafeInsetRight(); bo = c.getSafeInsetBottom();
            }
            padL = l; padT = t; padR = r; padB = bo;
            layoutFull();
            return insets;
        });
        return full;
    }

    private ImageView round(String icon, String what, View.OnClickListener click) {
        ImageView b = new ImageView(a);
        b.setImageDrawable(new Ui.Icon(icon, Ui.CYAN));
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        b.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(22)));
        b.setContentDescription(what);
        b.setOnClickListener(click);
        return b;
    }

    /** Upright: everything in a column. On its side: the revs and the speeds on the left, the other data on the right. */
    void layoutFull() {
        if (full == null) return;
        View col = ((ViewGroup) full.getChildAt(0)).getChildAt(0);
        int m = dp(14);
        col.setPadding(m + padL, m + padT, m + padR, m + padB);
        boolean land = a.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        fullBody.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        fullLeft.setLayoutParams(land ? Ui.margins(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1), 0, 0, dp(6), 0) : Ui.matchWrap());
        fullGrid.setLayoutParams(land ? Ui.margins(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f), dp(6), 0, 0, 0) : Ui.matchWrap());
        gridKey = ""; // the size of the letters depends on the shape
    }

    void showFull() {
        ObdLink o = link();
        if (o == null || !o.busy()) { toast("Conecta primero el adaptador."); return; }
        if (fullShown) return;
        fullShown = true;
        full.setVisibility(View.VISIBLE);
        full.bringToFront();
        full.requestApplyInsets(); // the hole of the camera and the bars, for the padding
        a.showSystemBars(false);
        a.applyOrientation();
        layoutFull();
        a.refresh();
    }

    /** Closes the page: back to the map (if it was open under it) or to the app. */
    void closeFull() {
        if (!fullShown) return;
        fullShown = false;
        full.setVisibility(View.GONE);
        if (!a.isFull()) {
            a.showSystemBars(true);
            a.applyOrientation();
        }
        a.refresh();
    }

    private void toMap() {
        if (!a.mapForObd()) return;
        if (!a.isFull()) a.enterFull();
        closeFull();
    }

    private Set<String> shown() {
        Set<String> out = new LinkedHashSet<>();
        for (String k : a.prefs.getString("obd_show", Obd.DEFAULT_SHOWN).split(",")) if (Obd.byKey(k.trim()) != null) out.add(k.trim());
        return out;
    }

    private void refreshFull(NoodoeService s, ObdLink o, double[] v, double gps, double bike) {
        Set<String> on = shown();
        boolean rec = o.isRecording();
        fRec.setVisibility(rec ? View.VISIBLE : View.GONE);
        if (rec) fRec.setText("Grabando " + clock(o.recordingMs()));
        String status = o.status();
        boolean fine = o.connected() && "En directo".equals(status);
        fState.setText(fine ? "" : status.isEmpty() ? "Sin conexión con el adaptador" : status);
        fState.setVisibility(fine ? View.GONE : View.VISIBLE);
        boolean map = a.mapForObd();
        fMap.setVisibility(map ? View.VISIBLE : View.GONE);
        fFoot.setVisibility(map ? View.VISIBLE : View.INVISIBLE);
        fCount.setText(on.size() + " de " + Obd.ALL.length + " datos");

        boolean showRpm = on.contains(Obd.RPM.key), showSpeed = on.contains(Obd.SPEED.key);
        ((View) fRpm.getParent()).setVisibility(showRpm ? View.VISIBLE : View.GONE);
        ((View) fGps.getParent().getParent()).setVisibility(showSpeed ? View.VISIBLE : View.GONE);
        double rpm = v[Obd.index(Obd.RPM)];
        fRpm.setText(valueUnit(Obd.RPM.format(rpm), "rpm"));
        fRpmBar.setProgress(Double.isNaN(rpm) ? 0 : (int) Math.min(RPM_SCALE, rpm));
        fGps.setText(valueUnit(Double.isNaN(gps) ? "—" : String.valueOf(Math.round(gps)), "km/h"));
        fBike.setText(Obd.SPEED.format(bike));
        fDiff.setText(diffShort());

        // the other data chosen, two per row; the letters smaller when there are many
        List<Obd.Data> rest = new ArrayList<>();
        for (Obd.Data d : Obd.ALL) if (d != Obd.RPM && d != Obd.SPEED && on.contains(d.key)) rest.add(d);
        boolean land = a.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        String key = rest.toString() + land;
        if (!key.equals(gridKey)) {
            gridKey = key;
            fullGrid.removeAllViews();
            fullTiles.clear();
            float size = rest.size() <= 4 ? 40 : rest.size() <= 8 ? 32 : 26;
            if (land) size = Math.min(size, 32);
            LinearLayout row = null;
            for (int i = 0; i < rest.size(); i++) {
                if (i % 2 == 0) {
                    row = Ui.row(a);
                    fullGrid.addView(row, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
                }
                TextView t = tile(row, label(rest.get(i)));
                t.setTextSize(size);
                fullTiles.put(rest.get(i), t);
            }
            if (rest.size() % 2 == 1) row.addView(new View(a), Ui.margins(gap(), dp(4), 0, 0, 0));
        }
        for (Map.Entry<Obd.Data, TextView> e : fullTiles.entrySet()) e.getValue().setText(valueUnit(e.getKey().format(v[Obd.index(e.getKey())]), e.getKey().unit));
    }

    // ================================================================ Ajustes: what the phone shows while riding

    private boolean settingsBuilt;
    private Switch obdSwitch;
    private TextView screensHint, countText, gridHint;
    private final CheckBox[] checks = new CheckBox[Obd.ALL.length];
    private LinearLayout checksCard, adapterSettingsBox;
    private String settingsAdapterKey = "";

    /** The row of the adapter in «Conexiones». */
    View buildAdapterRow() {
        adapterSettingsBox = vbox();
        return adapterSettingsBox;
    }

    /** «Pantalla del móvil en marcha» (with the switch of the map, which already existed) and «Datos del OBD2 a la vista». */
    void buildSettings(LinearLayout p, Switch navSwitch) {
        p.addView(Ui.section(a, "Pantalla del móvil en marcha"));
        LinearLayout c = Ui.card(a);
        c.addView(withDetail(navSwitch, "El mapa y los giros"));
        c.addView(Ui.divider(a));
        obdSwitch = Ui.switchRow(a, "Ver el OBD2", a.prefs.getBoolean("phone_obd", false), (b, on) -> {
            a.prefs.edit().putBoolean("phone_obd", on).apply();
            a.refresh();
        });
        c.addView(withDetail(obdSwitch, "Los datos de la moto, con el adaptador conectado"));
        screensHint = Ui.text(a, "", 12.5f, Ui.MUTED, false);
        screensHint.setPadding(dp(14), dp(4), dp(14), dp(12));
        c.addView(screensHint);
        p.addView(c);

        countText = Ui.text(a, "", 13, Ui.MUTED, true);
        p.addView(headed("Datos del OBD2 a la vista", countText));
        checksCard = Ui.card(a);
        checksCard.setPadding(dp(8), dp(6), dp(8), dp(6));
        Set<String> on = shown();
        LinearLayout row = null;
        for (int i = 0; i < Obd.ALL.length; i++) {
            if (i % 2 == 0) {
                row = Ui.row(a);
                checksCard.addView(row);
            }
            final Obd.Data d = Obd.ALL[i];
            CheckBox cb = new CheckBox(a);
            cb.setText(d == Obd.ADVANCE ? "Avance" : d.name);
            cb.setTextSize(14);
            cb.setTextColor(Ui.TEXT);
            cb.setSaveEnabled(false);
            cb.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{Ui.CYAN, Ui.MUTED}));
            cb.setChecked(on.contains(d.key));
            cb.setOnCheckedChangeListener((b, value) -> setShown(d, value));
            checks[i] = cb;
            row.addView(cb, Ui.weight(1));
        }
        row.addView(new View(a), gap());
        p.addView(checksCard);
        gridHint = Ui.text(a, "", 12.5f, Ui.DIM, false);
        gridHint.setPadding(dp(4), dp(8), dp(4), 0);
        p.addView(gridHint);
        settingsBuilt = true;
    }

    private View withDetail(Switch s, String detail) {
        LinearLayout l = vbox();
        s.setPadding(dp(14), dp(12), dp(14), dp(0));
        l.addView(s);
        TextView d = Ui.text(a, detail, 12.5f, Ui.MUTED, false);
        d.setPadding(dp(14), 0, dp(70), dp(12));
        l.addView(d);
        return l;
    }

    private void setShown(Obd.Data d, boolean on) {
        Set<String> s = shown();
        if (on) s.add(d.key); else s.remove(d.key);
        StringBuilder b = new StringBuilder();
        for (Obd.Data x : Obd.ALL) if (s.contains(x.key)) b.append(b.length() == 0 ? "" : ",").append(x.key);
        a.prefs.edit().putString("obd_show", b.toString()).apply();
        gridKey = "";
        a.refresh();
    }

    private void refreshSettings(NoodoeService s, ObdLink o) {
        boolean nav = a.prefs.getBoolean("phone_map", false), obd = a.prefs.getBoolean("phone_obd", false);
        if (obdSwitch.isChecked() != obd) obdSwitch.setChecked(obd);
        set(screensHint, nav && obd ? "Con los dos: en el mapa a pantalla completa, el botón del cuentarrevoluciones abre el OBD2; en el OBD2, "
                + "desliza el dedo a un lado (o su botón del mapa) para volver a la navegación."
                : nav ? "En el móvil, solo la navegación." : obd ? "En el móvil, solo el OBD2 (pestaña OBD2 → «Pantalla completa»)."
                : "El móvil no enseña nada en marcha; la navegación sigue en la pantalla de la moto.");
        int n = shown().size();
        set(countText, obd ? n + " de " + Obd.ALL.length : "apagado");
        checksCard.setAlpha(obd ? 1f : 0.4f);
        for (CheckBox cb : checks) cb.setEnabled(obd);
        set(gridHint, obd ? "Se graban siempre los " + Obd.ALL.length + "; aquí eliges solo los que se ven en el móvil." : "Enciende «Ver el OBD2» para elegirlos.");

        String name = s.obdName();
        String key = name + "|" + o.state();
        if (!key.equals(settingsAdapterKey)) {
            settingsAdapterKey = key;
            adapterSettingsBox.removeAllViews();
            boolean live = o.connected();
            adapterSettingsBox.addView(Ui.listRow(a, Ui.I_PLUG, Ui.MAGENTA, "Adaptador OBD2", name.isEmpty() ? "Bluetooth clásico, emparejado en Android" : name,
                    name.isEmpty() ? "Sin elegir" : live ? "Conectado" : o.busy() ? "Conectando" : "Sin conectar",
                    live ? Ui.GREEN : name.isEmpty() ? Ui.MUTED : Ui.MUTED, v -> chooseAdapter()));
        }
    }

    // ================================================================ adb rehearsal: --ez dryobd true [--ei dryobdsecs 60]

    /**
     * Connects the pretend adapter (nothing goes to Bluetooth), reads the codes, records, opens the page for the phone mount, stops,
     * opens the summary and disconnects; the screens go to files/navprev/obd_*.png and the log ends with "DRYRUN END sent=N blocked=M".
     * The recording of the rehearsal is deleted at the end (it is not a ride).
     */
    void rehearse(final int seconds) {
        final NoodoeService s = a.service;
        if (s == null) return;
        final ObdLink o = s.obd();
        if (o.busy()) { s.log("OBD rehearsal refused: the adapter is in use"); return; }
        a.showTab(MainActivity.TAB_OBD);
        final long t0 = SystemClock.elapsedRealtime();
        a.ui.postDelayed(() -> { snapshot(a.pageOf(MainActivity.TAB_OBD), "obd_tab_idle"); s.obdRehearsal(); }, 800);
        a.ui.postDelayed(new Runnable() {
            int phase;
            long since = SystemClock.elapsedRealtime();
            File recorded;
            String problem;

            void next() { phase++; since = SystemClock.elapsedRealtime(); }

            long in() { return SystemClock.elapsedRealtime() - since; }

            @Override public void run() {
                switch (phase) {
                    case 0: // connected and reading
                        if (o.connected()) {
                            snapshot(a.pageOf(MainActivity.TAB_OBD), "obd_tab_live");
                            openCodes(true);
                            next();
                        } else if (in() > 40_000) { problem = "not live after 40 s: " + o.status(); phase = 9; }
                        break;
                    case 1: // the fault codes
                        if (o.codes() != null && !o.readingCodes() && in() > 1500) {
                            snapshot(codesPage, "obd_codes");
                            ObdLink.Codes c = o.codes();
                            s.log("OBD rehearsal codes: light " + c.mil + ", stored " + c.stored + ", pending " + c.pending + ", permanent " + c.permanent);
                            if (c.stored == null || !c.stored.contains("P0261")) problem = "codes not as expected: " + c.stored;
                            closeSub();
                            String why = o.startRecording();
                            if (why != null) { problem = "recording not started: " + why; phase = 9; break; }
                            next();
                        } else if (in() > 20_000) { problem = "no codes after 20 s"; phase = 9; }
                        break;
                    case 2: // recording, the tab
                        if (in() > 8000) { snapshot(a.pageOf(MainActivity.TAB_OBD), "obd_tab_rec"); showFull(); next(); }
                        break;
                    case 3: // the page for the phone mount
                        if (in() > 4000) { snapshot(full, "obd_full"); closeFull(); next(); }
                        break;
                    case 4: // stop, then the summary
                        if (in() > Math.max(5, seconds - 12) * 1000L) {
                            int rows = o.recordingRows();
                            recorded = o.stopRecording();
                            s.log("OBD rehearsal recording: " + rows + " lines, " + (recorded == null ? "not kept" : recorded.getName()));
                            if (recorded == null) { problem = "recording not kept"; phase = 9; break; }
                            final File f = recorded;
                            summaryReady = () -> {
                                snapshot(summaryPage, "obd_summary");
                                phase = 6;
                                since = SystemClock.elapsedRealtime();
                            };
                            openSummary(f);
                            next();
                        }
                        break;
                    case 5: // waiting for the summary
                        if (in() > 20_000) { problem = "no summary after 20 s"; phase = 9; }
                        break;
                    case 6:
                        try {
                            ObdTrip.Summary sm = ObdTrip.summarize(ObdTrip.read(recorded));
                            s.log(String.format(Locale.US, "OBD rehearsal summary: %d s, %d lines, gps %.2f km, bike %.2f km, diff %.1f %%, rpm max %.0f, coolant %.0f..%.0f",
                                    sm.seconds, sm.rows, sm.gpsKm, sm.obdKm, sm.diffPct, sm.rpmMax, sm.coolMin, sm.coolMax));
                        } catch (Exception e) {
                            problem = "summary: " + e;
                        }
                        closeSub();
                        if (!recorded.delete()) s.log("OBD rehearsal recording not deleted: " + recorded);
                        lines.remove(recorded.getName());
                        listKey = null;
                        o.disconnect();
                        a.showTab(MainActivity.TAB_SETTINGS);
                        next();
                        break;
                    case 7: // disconnected
                        if (!o.busy() && in() > 1200) {
                            snapshot(a.pageOf(MainActivity.TAB_SETTINGS), "obd_settings");
                            a.showTab(MainActivity.TAB_OBD);
                            s.log("DRYRUN END sent=" + o.commandsSent() + " blocked=" + o.commandsBlocked() + (problem == null ? "" : " PROBLEM " + problem)
                                    + " (OBD rehearsal, " + (SystemClock.elapsedRealtime() - t0) / 1000 + " s)");
                            return;
                        } else if (in() > 10_000) { problem = "not disconnected after 10 s"; phase = 9; }
                        break;
                    default: // something went wrong: stop and say it
                        closeFull();
                        hideSubs();
                        o.disconnect();
                        if (recorded != null && recorded.delete()) s.log("OBD rehearsal recording deleted");
                        s.log("DRYRUN END sent=" + o.commandsSent() + " blocked=" + o.commandsBlocked() + " PROBLEM " + problem);
                        return;
                }
                a.ui.postDelayed(this, 300);
            }
        }, 1500);
    }

    private void snapshot(View v, String name) {
        NoodoeService s = a.service;
        View target = v instanceof ScrollView && ((ScrollView) v).getChildCount() > 0 ? ((ScrollView) v).getChildAt(0) : v;
        if (target == null || target.getWidth() == 0 || target.getHeight() == 0) {
            if (s != null) s.log("OBD rehearsal: " + name + " not laid out (screen off?)");
            return;
        }
        Bitmap b = Bitmap.createBitmap(target.getWidth(), target.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Ui.NIGHT);
        target.draw(c);
        File dir = new File(a.getExternalFilesDir(null), "navprev");
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        NoodoeService.savePng(dir, b, name);
        if (s != null) s.log("OBD rehearsal picture " + name + ".png " + b.getWidth() + "x" + b.getHeight());
    }

    // ================================================================ small things

    /** Only when it changes (these run every second: no layout for nothing). */
    private static void set(TextView t, CharSequence s) {
        if (!s.toString().contentEquals(t.getText())) t.setText(s);
    }

    /** "Hoy · 18:29", "Ayer · 10:05", "12 dic · 10:05". */
    static String when(long millis) {
        Calendar c = Calendar.getInstance(), now = Calendar.getInstance();
        c.setTimeInMillis(millis);
        String hm = new SimpleDateFormat("HH:mm", ES).format(new Date(millis));
        int days = dayNumber(now) - dayNumber(c);
        String day = days == 0 ? "Hoy" : days == 1 ? "Ayer" : new SimpleDateFormat("d MMM", ES).format(new Date(millis)).replace(".", "");
        return day + " · " + hm;
    }

    /** "Hoy, 15 dic". */
    private static String dayLong(long millis) {
        Calendar c = Calendar.getInstance(), now = Calendar.getInstance();
        c.setTimeInMillis(millis);
        int days = dayNumber(now) - dayNumber(c);
        String d = new SimpleDateFormat("d MMM", ES).format(new Date(millis)).replace(".", "");
        return days == 0 ? "Hoy, " + d : days == 1 ? "Ayer, " + d : d;
    }

    private static int dayNumber(Calendar c) { return c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR); }

    private static String clock(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private static String duration(int seconds) {
        if (seconds < 60) return seconds + " s";
        long m = Math.round(seconds / 60.0);
        return m < 60 ? m + " min" : String.format(Locale.US, "%d h %02d min", m / 60, m % 60);
    }

    private static String km(double km) { return dec1(km) + " km"; }

    private static String dec1(double v) {
        if (Double.isNaN(v)) return "—";
        return v < 100 ? String.format(Locale.US, "%.1f", v).replace('.', ',') : String.format(Locale.US, "%,.0f", v).replace(',', '.');
    }

    private static String whole(double v) { return Double.isNaN(v) ? "—" : String.valueOf(Math.round(v)); }

    private static String signedPct(double p) {
        if (Double.isNaN(p) || Double.isInfinite(p)) return "—";
        long r = Math.round(p);
        return (r > 0 ? "+" : r < 0 ? "−" : "") + Math.abs(r) + " %";
    }

    /** The rev counter of the tab: a 240° arc that fills with the revs, the number in the middle. One picture, drawn again each time. */
    private static final class Gauge {
        private Bitmap bmp;
        private Canvas canvas;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long last = Long.MIN_VALUE;

        Bitmap draw(int w, int h, double rpm) {
            long r = Double.isNaN(rpm) ? -1 : Math.round(rpm / 10) * 10;
            if (bmp != null && r == last) return bmp;
            last = r;
            if (bmp == null || bmp.getWidth() != w || bmp.getHeight() != h) {
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                canvas = new Canvas(bmp);
            }
            bmp.eraseColor(Color.TRANSPARENT);
            float size = w, cx = w / 2f, cy = size * 0.5f, rad = size * 0.4f;
            RectF o = new RectF(cx - rad, cy - rad, cx + rad, cy + rad);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(size * 0.07f);
            p.setColor(Ui.LINE);
            canvas.drawArc(o, 150, 240, false, p);
            if (r > 0) {
                p.setColor(Ui.CYAN);
                canvas.drawArc(o, 150, 240f * (float) Math.min(1, r / (double) RPM_SCALE), false, p);
            }
            // the thousands, small, inside the arc
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Ui.CONDENSED);
            p.setTextSize(size * 0.05f);
            p.setColor(Ui.DIM);
            float inner = rad - size * 0.09f;
            for (int k = 0; k <= 10; k += 2) {
                double ang = Math.toRadians(150 + 240 * k / 10.0);
                canvas.drawText(String.valueOf(k), cx + (float) (Math.cos(ang) * inner), cy + (float) (Math.sin(ang) * inner) + size * 0.018f, p);
            }
            p.setColor(r < 0 ? Ui.MUTED : Ui.TEXT);
            p.setTextSize(size * 0.19f);
            canvas.drawText(r < 0 ? "—" : Obd.RPM.format(r), cx, cy + size * 0.06f, p);
            p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            p.setTextSize(size * 0.058f);
            p.setColor(Ui.MUTED);
            canvas.drawText("RPM", cx, cy + size * 0.17f, p);
            return bmp;
        }
    }
}
