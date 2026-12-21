package io.opennoodoe.app;

import android.Manifest;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.net.Uri;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * iBDoe: five tabs. Navegar (destination → route → send it to the bike → end), Rutas (favourites and saved routes), Grabar (record a
 * ride to repeat it), OBD2 (the data of the bike, read only: ObdUi) and Ajustes. Colours of the logo on a night background (see Ui).
 */
public final class MainActivity extends android.app.Activity {
    private static final int REQUEST_PERMISSIONS = 1;
    static final int TAB_NAV = 0, TAB_ROUTES = 1, TAB_REC = 2, TAB_OBD = 3, TAB_SETTINGS = 4;
    private static final String[] TAB_NAMES = {"Navegar", "Rutas", "Grabar", "OBD2", "Ajustes"};
    private static final String[] TAB_ICONS = {Ui.I_NAV, Ui.I_ROUTES, Ui.I_REC, Ui.I_GAUGE, Ui.I_SETTINGS};
    private static final Locale ES = new Locale("es", "ES");

    NoodoeService service;
    MapsUi mapsUi;
    private boolean bound;
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    SharedPreferences prefs;
    private ObdUi obdUi; // the OBD2 screens (15-dic)

    // the frame: pages in the middle, tabs at the bottom
    private FrameLayout content;
    private final View[] pages = new View[5];
    private View radarPage;
    private int tab = TAB_NAV;
    private boolean radarShown;
    private final ImageView[] navIcons = new ImageView[5];
    private final TextView[] navLabels = new TextView[5];
    private LinearLayout bottomNav;

    // Navegar
    private TextView gpsChip, motoChip;
    private LinearLayout idleBox, routeBox, navBox, favGrid, recentsBox, preparedCard, statsCard, highwayCard;
    private EditText destInput;
    private TextView preparedText, routeTitle, routeSub, routeMsg, statDist, statTime, statTurns;
    private Switch highwaySwitch, tollSwitch, mapSwitch;
    private Button saveFavButton, sendButton, reverseButton;
    private TextView navTop, turnDist, turnText, turnStreet, namedLine, remainingV, timeV, arrivalV, arrivedText;
    private ImageView turnIcon;
    private LinearLayout maneuverCard;
    private String lastTurnKey = "";
    private Button endButton;
    private FrameLayout mapFrame;
    private ImageView mapView, centerButton;
    private boolean browsing; // "Otro destino": the search is shown while a route stays prepared
    private String lastRecentGpx = "";
    private boolean chooserOffered;

    // the map: zoom, drag and turn with the fingers
    private double zoom = 1.0, panE, panN, rotation;
    private double twistLast = Double.NaN, twistSum;
    private boolean twisting;
    private long lastMapTouch;
    private boolean rendering, resumed;

    // Rutas
    private LinearLayout favList, routeList;
    // Grabar
    private LinearLayout recIdle, recActive;
    private TextView recTime, recDist, recSpeed, recAvg, recPoints, recGps;
    // Ajustes
    private LinearLayout motoRowBox, batteryRowBox, linksRowBox;
    private String lastLinksKey;
    private String lastMotoKey = "", lastBatteryKey = "";
    private Switch voiceSwitch, mapSwitch2, highwaySwitch2, tollSwitch2;
    // "Navegar solo con el móvil", cameras and traffic (3-dic)
    private Button phoneButton;
    private LinearLayout radarCard;
    private TextView radarCardText, incidentLine, radarDataText, radarListText, trafficInfoText, alertValue;
    private Switch radarSwitch, sectionSwitch, trafficSwitch;
    private Switch cityClosuresSwitch;
    private TextView cityInfoText;
    private LinearLayout manualClosuresBox;
    private String manualClosuresKey;
    // full-screen map with the data over it: portrait or landscape, everything floating
    private FrameLayout fullBox, fullCards;
    private boolean full, fullForNav, autoFullDone;
    private PhoneMap.Frame fullFrame;
    private ImageView fullButton, fsTurnIcon, fsCenter, fsRotate, fsClose, fsObd;
    private LinearLayout fsTop, fsTurnCard, fsLeft, fsInfo, fsButtons;
    private TextView fsTurnDist, fsTurnText, fsStreet, fsRadar, fsIncident, fsNamed, fsSpeed, fsSpeedUnit, fsRemain, fsTime, fsEta, fsMode;
    private ImageView fsGps;
    private int fsGpsState = -1;
    private LinearLayout fsSpeedBubble;
    private Button fsEnd;
    private String fsTurnKey = "";
    private int cutL, cutT, cutR, cutB;
    private TextView mapsValue;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((NoodoeService.LocalBinder) binder).getService();
            highwaySwitch.setChecked(service.isAvoidMotorways());
            highwaySwitch2.setChecked(service.isAvoidMotorways());
            tollSwitch.setChecked(service.isAvoidTolls());
            tollSwitch2.setChecked(service.isAvoidTolls());
            voiceSwitch.setChecked(service.isVoiceOn());
            handleSharedDestination(getIntent());
            handleRehearsal(getIntent());
            rebuildLists();
            refresh();
            if (service.hasUsableDevice()) ui.postDelayed(() -> askBatteryExemption(false), 900);
            if (!service.hasUsableDevice() && !chooserOffered && !service.isNavigating()) {
                chooserOffered = true;
                ui.postDelayed(() -> chooseDevice(true), 500);
            }
            ui.postDelayed(MainActivity.this::offerClipboard, 700);
        }

        @Override public void onServiceDisconnected(ComponentName name) { service = null; }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("ibdoe_ui", MODE_PRIVATE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.NIGHT);
        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        bottomNav = buildBottomNav();
        root.addView(bottomNav);

        obdUi = new ObdUi(this);
        mapsUi = new MapsUi(this);
        pages[TAB_NAV] = scroll(buildNavigate());
        pages[TAB_ROUTES] = scroll(buildRoutes());
        pages[TAB_REC] = scroll(buildRecord());
        pages[TAB_OBD] = scroll(obdUi.buildTab());
        pages[TAB_SETTINGS] = scroll(buildSettings());
        radarPage = scroll(buildRadars());
        for (View p : pages) content.addView(p);
        content.addView(radarPage);
        mapsUi.buildPage(); // Ajustes › Mapas (adds itself to the content)
        obdUi.buildCodes(); // sub-pages of the OBD2 tab (they add themselves to the content)
        obdUi.buildSummary();
        showTab(TAB_NAV);

        // edge to edge (Android 15+ always): the pages start below the status bar and the tabs end above the system bar
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0, 0);
            bottomNav.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6) + insets.getSystemWindowInsetBottom());
            return insets;
        });
        FrameLayout top = new FrameLayout(this);
        top.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        buildFull();
        top.addView(fullBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        top.addView(obdUi.buildFull(), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(top);
        if (Build.VERSION.SDK_INT >= 33) { // apps for Android 16+ no longer get onBackPressed
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    () -> { if (!handleBack()) moveTaskToBack(true); });
        }

        requestRequiredPermissions();
        startServiceIfAllowed();
    }

    private boolean serviceStarted;

    /**
     * Bound at once; started (in the foreground) only with the Bluetooth permission: Android 14+ closes the app if a
     * Bluetooth-type foreground service starts without it, which is what happened on a new install. Without it the app
     * still works on the phone (the service goes to the foreground on its own when it needs the GPS).
     */
    private void startServiceIfAllowed() {
        Intent intent = new Intent(this, NoodoeService.class);
        if (!serviceStarted && hasConnectPermission()) {
            serviceStarted = true;
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent); else startService(intent);
        }
        if (!bound) bound = bindService(intent, connection, BIND_AUTO_CREATE);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        startServiceIfAllowed();
    }

    private ScrollView scroll(View page) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(page);
        s.setVisibility(View.GONE);
        return s;
    }

    /** A sub-page (like the radar one): a scrolled page added to the content, hidden. */
    View subPage(LinearLayout p) {
        View v = scroll(p);
        content.addView(v);
        return v;
    }

    /** Hides every page (a sub-page is about to show). */
    void hidePages() {
        radarShown = false;
        radarPage.setVisibility(View.GONE);
        if (mapsUi != null) mapsUi.hide();
        for (View p : pages) p.setVisibility(View.GONE);
    }

    /** This tab is the one in front (not one of its sub-pages). */
    boolean tabIs(int which) { return tab == which && !radarShown && !obdUi.subShown() && !mapsUi.shown(); }

    View pageOf(int which) { return pages[which]; }

    boolean isFull() { return full; }

    /** The tab in front, or under the sub-page that is showing. */
    int currentTab() { return tab; }

    /** The navigation can be shown from the OBD2 page: there is a route, and while navigating, the phone is to show it. */
    boolean mapForObd() {
        NoodoeService s = service;
        if (s == null || s.navSnapshot().route == null) return false;
        return !s.isNavigating() || s.isPhoneOnlyNav() || prefs.getBoolean("phone_map", false);
    }

    LinearLayout page() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(16), dp(12), dp(16), dp(24));
        return p;
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        startServiceIfAllowed(); // the Bluetooth permission may have been given in the settings meanwhile
        ui.post(tick);
    }

    @Override protected void onPause() {
        resumed = false;
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (bound) unbindService(connection);
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) offerClipboard(); // Android only lets an app read the clipboard while it is in front
    }

    /** Back: closes the radar page, the search over a prepared route, or another tab; else the app goes to the background. */
    private boolean handleBack() {
        if (obdUi.fullShown()) { obdUi.closeFull(); return true; }
        if (full) { exitFull(); return true; }
        if (obdUi.subShown()) { obdUi.closeSub(); return true; }
        if (radarShown) { closeRadars(); return true; }
        if (mapsUi.shown()) { mapsUi.close(); return true; }
        if (tab == TAB_NAV && browsing) { browsing = false; refresh(); return true; }
        if (tab != TAB_NAV) { showTab(TAB_NAV); return true; }
        return false;
    }

    @Override public void onBackPressed() {
        if (!handleBack()) super.onBackPressed();
    }

    /** One window only (launchMode singleTask): what other apps share, or a map link, comes here instead of opening another copy. */
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleSharedDestination(intent);
        handleRehearsal(intent);
    }

    /**
     * adb rehearsals (nothing is written to the display): --ez drylive true [--ez drylink true] [--ei drydelay 400]
     * [--es drybegin "status,ms,n": the display answers the n-th NAV BEGIN so, e.g. "10,3000,1" = «Ahora no»], --ez drygpx true, --ez dryphone true,
     * --es routeprobe "lat,lon,lat,lon", --es gpxfile path [--ez gpxreverse true], --ez cleardest true, --es tab navegar|rutas|grabar|obd|ajustes|radares,
     * --ez dryobd true [--ei dryobdsecs 60]: the OBD2 with a pretend adapter (nothing goes to Bluetooth; screens to files/navprev/obd_*.png),
     * --ez connect true: connect to the bike chosen, as its button does.
     */
    private void handleRehearsal(Intent it) {
        if (it == null || service == null) return;
        if (!BuildConfig.DEBUG) { // the APK for everyone: any app on the phone can send these extras, so only the tab to open
            openTabFrom(it);
            return;
        }
        String fakeBegin = it.getStringExtra("drybegin"); // "status,ms,n": the answer of the display to the n-th NAV BEGIN
        if (fakeBegin != null) {
            it.removeExtra("drybegin");
            try {
                String[] f = fakeBegin.split(",");
                service.fakeBegin(new int[] {Integer.parseInt(f[0].trim()), Integer.parseInt(f[1].trim()), f.length > 2 ? Integer.parseInt(f[2].trim()) : 1});
            } catch (RuntimeException bad) {
                service.fakeBegin(null);
            }
        } else if (it.getBooleanExtra("drylive", false) || it.getBooleanExtra("drygpx", false)) {
            service.fakeBegin(null);
        }
        if (it.getBooleanExtra("drylive", false)) {
            it.removeExtra("drylive");
            service.dryLinkCut = it.getBooleanExtra("drylink", false);
            service.dryTickMs = it.getIntExtra("drydelay", 30);
            showTab(TAB_NAV);
            service.dryRunLiveNav();
        }
        if (it.getBooleanExtra("dryphone", false)) { // the navigation with the phone only (nothing for the display)
            it.removeExtra("dryphone");
            service.dryLinkCut = false;
            service.dryTickMs = it.getIntExtra("drydelay", 30);
            showTab(TAB_NAV);
            service.dryRunPhoneNav();
        }
        if (it.getBooleanExtra("drygpx", false)) {
            it.removeExtra("drygpx");
            service.dryTickMs = it.getIntExtra("drydelay", 30);
            showTab(TAB_NAV);
            service.dryRunGpx();
        }
        if (it.getBooleanExtra("cleardest", false)) { // adb: the same as the "Limpiar" button
            it.removeExtra("cleardest");
            clearDestination();
        }
        if (it.getStringExtra("gpxfile") != null) {
            String f = it.getStringExtra("gpxfile");
            it.removeExtra("gpxfile");
            browsing = false;
            service.loadGpxFile(f, it.getBooleanExtra("gpxreverse", false)); // --ez gpxreverse true: from its end to its start
        }
        if (it.getStringExtra("routeprobe") != null) {
            String spec = it.getStringExtra("routeprobe");
            it.removeExtra("routeprobe");
            service.routeProbe(spec);
        }
        if (it.getBooleanExtra("connect", false)) { // adb: the same as the bike button (the check before a delivery: «SPP connecting»)
            it.removeExtra("connect");
            if (!service.snapshot().connected && service.hasUsableDevice()) service.connectSaved();
        }
        if (it.getBooleanExtra("radarcheck", false)) { // adb: the same as "Comprobar ahora" in Radares y tráfico (a real download)
            it.removeExtra("radarcheck");
            service.refreshRadarList(true);
        }
        // adb, the maps: another server (debug builds only), check the lists, download or delete a province (a real download)
        if (it.getStringExtra("mapsbase") != null) {
            String b = it.getStringExtra("mapsbase");
            it.removeExtra("mapsbase");
            if (BuildConfig.DEBUG) { MapStore.get(this).setBase(b); MapStore.get(this).checkAsync(true); }
        }
        if (it.getBooleanExtra("mapscheck", false)) {
            it.removeExtra("mapscheck");
            MapStore.get(this).checkAsync(true);
        }
        if (it.getStringExtra("mapsdl") != null) {
            String id = it.getStringExtra("mapsdl");
            it.removeExtra("mapsdl");
            service.log("MAPS rehearsal: download " + id + " -> " + MapStore.get(this).download(id, true));
        }
        if (it.getStringExtra("mapsrd5") != null) { // route maps by name, as for a route that leaves the maps ("W15_N25,W20_N25")
            String names = it.getStringExtra("mapsrd5");
            it.removeExtra("mapsrd5");
            service.log("MAPS rehearsal: route maps " + names + " -> " + MapStore.get(this).downloadRouteMaps(java.util.Arrays.asList(names.split(",")), true));
        }
        if (it.getStringExtra("mapsdel") != null) {
            String id = it.getStringExtra("mapsdel");
            it.removeExtra("mapsdel");
            final MapStore ms = MapStore.get(this);
            new Thread(() -> service.log("MAPS rehearsal: deleted " + id + ", " + ms.delete(id) + " bytes"), "maps-delete").start();
        }
        if (it.getBooleanExtra("dryobd", false)) {
            it.removeExtra("dryobd");
            obdUi.rehearse(it.getIntExtra("dryobdsecs", 60));
        }
        openTabFrom(it);
    }

    private void openTabFrom(Intent it) {
        if (it.getStringExtra("tab") == null) return;
        String t = it.getStringExtra("tab");
        it.removeExtra("tab");
        if ("radares".equals(t)) showRadars();
        else if ("mapas".equals(t)) mapsUi.show();
        else if ("obd".equalsIgnoreCase(t)) showTab(TAB_OBD);
        else for (int i = 0; i < TAB_NAMES.length; i++) if (TAB_NAMES[i].equalsIgnoreCase(t)) showTab(i);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            boolean obdInFront = (tabIs(TAB_OBD) || obdUi.fullShown()) && service != null && service.obd().busy();
            if (resumed) ui.postDelayed(this, obdInFront ? 500 : 1000);
        }
    };

    // ================================================================ the frame

    private LinearLayout buildBottomNav() {
        LinearLayout nav = Ui.row(this);
        nav.setBackgroundColor(Ui.NAV_BG);
        nav.setPadding(0, dp(6), 0, dp(6));
        for (int i = 0; i < 5; i++) {
            final int which = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(4), 0, dp(2));
            navIcons[i] = Ui.icon(this, TAB_ICONS[i], Ui.MUTED, 24);
            item.addView(navIcons[i]);
            navLabels[i] = Ui.text(this, TAB_NAMES[i], 11.5f, Ui.MUTED, true);
            navLabels[i].setGravity(Gravity.CENTER);
            item.addView(navLabels[i]);
            item.setBackground(Ui.pressable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), 0x22FFFFFF));
            item.setOnClickListener(v -> showTab(which));
            nav.addView(item, Ui.weight(1));
        }
        return nav;
    }

    void showTab(int which) {
        tab = which;
        if (obdUi != null) obdUi.hideSubs();
        if (mapsUi != null) mapsUi.hide();
        radarShown = false;
        radarPage.setVisibility(View.GONE);
        for (int i = 0; i < pages.length; i++) pages[i].setVisibility(i == which ? View.VISIBLE : View.GONE);
        paintTabs();
        if (which == TAB_ROUTES || which == TAB_NAV) rebuildLists();
        if (which == TAB_SETTINGS) updateMapsInfo();
        refresh();
    }

    private void paintTabs() {
        boolean rec = service != null && service.isRecording();
        boolean obdRec = service != null && service.obd().isRecording();
        for (int i = 0; i < 5; i++) {
            int color = i == tab ? Ui.CYAN : (i == TAB_REC && rec) || (i == TAB_OBD && obdRec) ? Ui.MAGENTA : Ui.MUTED;
            navIcons[i].setImageDrawable(new Ui.Icon(TAB_ICONS[i], color));
            navLabels[i].setTextColor(color);
        }
    }

    private void showRadars() {
        radarShown = true;
        for (View p : pages) p.setVisibility(View.GONE);
        radarPage.setVisibility(View.VISIBLE);
    }

    private void closeRadars() { showTab(tab); }

    /** Logo + iBDoe, and the GPS and bike chips. */
    private View buildHeader() {
        LinearLayout h = Ui.row(this);
        h.setPadding(0, dp(2), 0, dp(8));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ibdoe_emblem);
        h.addView(logo, new LinearLayout.LayoutParams(dp(38), dp(38)));
        SpannableString name = new SpannableString("iBDoe");
        name.setSpan(new ForegroundColorSpan(Ui.MAGENTA), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        name.setSpan(new ForegroundColorSpan(Ui.CYAN), 1, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView t = Ui.big(this, "", 28, Ui.CYAN);
        t.setText(name);
        t.setPadding(dp(10), 0, 0, 0);
        h.addView(t, Ui.weight(1));
        gpsChip = Ui.chip(this, "GPS", null, Ui.MUTED, Ui.SURFACE);
        h.addView(gpsChip);
        motoChip = Ui.chip(this, "Moto", Ui.I_MOTO, Ui.MUTED, Ui.SURFACE);
        motoChip.setOnClickListener(v -> motoButton());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        h.addView(motoChip, lp);
        return h;
    }

    // ================================================================ Navegar

    private View buildNavigate() {
        LinearLayout p = page();
        p.addView(buildHeader());

        // ---- no route: where to?
        idleBox = new LinearLayout(this);
        idleBox.setOrientation(LinearLayout.VERTICAL);
        TextView q = Ui.big(this, "¿A dónde vamos?", 30, Ui.TEXT);
        q.setPadding(0, dp(10), 0, dp(12));
        idleBox.addView(q);
        LinearLayout search = Ui.row(this);
        destInput = new EditText(this);
        destInput.setHint("Dirección, sitio, enlace o coordenadas");
        destInput.setHintTextColor(Ui.DIM);
        destInput.setTextColor(Ui.TEXT);
        destInput.setTextSize(16);
        destInput.setSingleLine(true);
        destInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        destInput.setOnEditorActionListener((v, actionId, ev) -> { acceptDestination(destInput.getText().toString()); return true; });
        destInput.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(14)));
        destInput.setPadding(dp(14), dp(14), dp(14), dp(14));
        Ui.Icon si = new Ui.Icon(Ui.I_SEARCH, Ui.MUTED);
        si.setBounds(0, 0, dp(20), dp(20));
        destInput.setCompoundDrawables(si, null, null, null);
        destInput.setCompoundDrawablePadding(dp(10));
        search.addView(destInput, Ui.weight(1));
        Button go = Ui.button(this, "Buscar", null, Ui.PRIMARY, v -> acceptDestination(destInput.getText().toString()));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52));
        glp.leftMargin = dp(8);
        search.addView(go, glp);
        idleBox.addView(search);
        LinearLayout tools = Ui.row(this);
        tools.setPadding(0, dp(8), 0, 0);
        tools.addView(Ui.button(this, "Pegar", Ui.I_PASTE, Ui.SECONDARY, v -> pasteFromClipboard()), Ui.margins(Ui.weight(1), 0, 0, dp(4), 0));
        tools.addView(Ui.button(this, "Abrir ruta GPX", Ui.I_FILE, Ui.SECONDARY, v -> openGpxFile()), Ui.margins(Ui.weight(1.3f), dp(4), 0, 0, 0));
        idleBox.addView(tools);
        idleBox.addView(mapsUi.buildZoneCard()); // "Te falta el mapa de tu zona"

        preparedCard = Ui.card(this);
        LinearLayout pc = Ui.listRow(this, Ui.I_ROUTES, Ui.CYAN, "Hay una ruta preparada", "", "Ver", Ui.CYAN, v -> { browsing = false; refresh(); });
        preparedCard.addView(pc);
        preparedText = (TextView) ((LinearLayout) pc.getChildAt(1)).getChildAt(0);
        idleBox.addView(preparedCard, Ui.margins(Ui.matchWrap(), 0, dp(12), 0, 0));

        idleBox.addView(Ui.section(this, "Favoritos"));
        favGrid = new LinearLayout(this);
        favGrid.setOrientation(LinearLayout.VERTICAL);
        idleBox.addView(favGrid);
        idleBox.addView(Ui.section(this, "Recientes"));
        recentsBox = Ui.card(this);
        idleBox.addView(recentsBox);
        LinearLayout radar = Ui.card(this);
        radar.addView(Ui.listRow(this, Ui.I_CAMERA, Ui.MAGENTA, "Radares y tráfico", "Radares fijos y de tramo · incidencias de la DGT en directo", null, 0, v -> showRadars()));
        idleBox.addView(radar, Ui.margins(Ui.matchWrap(), 0, dp(14), 0, 0));
        p.addView(idleBox);

        // ---- a route on the phone, ready to send
        routeBox = new LinearLayout(this);
        routeBox.setOrientation(LinearLayout.VERTICAL);
        TextView back = Ui.text(this, "‹  Otro destino", 15, Ui.CYAN, true);
        back.setPadding(0, dp(4), 0, dp(8));
        back.setOnClickListener(v -> { browsing = true; rebuildLists(); refresh(); });
        routeBox.addView(back);
        routeTitle = Ui.big(this, "Ruta lista", 30, Ui.TEXT);
        routeBox.addView(routeTitle);
        routeSub = Ui.text(this, "", 16, Ui.TEXT, true);
        routeSub.setPadding(0, dp(6), 0, 0);
        routeBox.addView(routeSub);
        routeMsg = Ui.text(this, "", 14, Ui.MUTED, false);
        routeMsg.setPadding(0, dp(4), 0, dp(10));
        routeBox.addView(routeMsg);
        routeBox.addView(mapsUi.buildRouteCard()); // "Esta ruta sale de tus mapas" / the streets on the way
        statsCard = Ui.row(this);
        statsCard.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(14)));
        statsCard.setPadding(dp(4), dp(10), dp(4), dp(10));
        statDist = stat(statsCard, "Distancia");
        statTime = stat(statsCard, "Tiempo");
        statTurns = stat(statsCard, "Giros");
        routeBox.addView(statsCard, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        highwayCard = Ui.card(this);
        highwaySwitch = Ui.switchRow(this, AVOID_MOTORWAYS, false, (b, on) -> setAvoid(on));
        highwayCard.addView(highwaySwitch);
        highwayCard.addView(Ui.divider(this));
        tollSwitch = Ui.switchRow(this, AVOID_TOLLS, false, (b, on) -> setAvoidTolls(on));
        highwayCard.addView(tollSwitch);
        routeBox.addView(highwayCard, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        saveFavButton = Ui.button(this, "Guardar en favoritos", Ui.I_STAR, Ui.SECONDARY, v -> saveFavourite());
        routeBox.addView(saveFavButton, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        reverseButton = Ui.button(this, "Hacerla al revés", Ui.I_SWAP, Ui.SECONDARY, v -> { if (service != null) { zoom = 1.0; panE = 0; panN = 0; rotation = 0; service.reverseGpx(); } });
        routeBox.addView(reverseButton, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        LinearLayout actions = Ui.row(this);
        actions.addView(Ui.button(this, "Limpiar", Ui.I_CLEAR, Ui.SECONDARY, v -> clearDestination()), Ui.margins(new LinearLayout.LayoutParams(0, dp(60), 1), 0, 0, dp(5), 0));
        sendButton = Ui.button(this, "ENVIAR A LA MOTO", Ui.I_SEND, Ui.PRIMARY, v -> sendToBike());
        sendButton.setTextSize(17);
        actions.addView(sendButton, Ui.margins(new LinearLayout.LayoutParams(0, dp(60), 2), dp(5), 0, 0, 0));
        routeBox.addView(actions, Ui.margins(Ui.matchWrap(), 0, dp(14), 0, 0));
        phoneButton = Ui.button(this, "Navegar solo con el móvil (sin moto)", Ui.I_MAP, Ui.SECONDARY, v -> phoneOnly());
        routeBox.addView(phoneButton, Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)), 0, dp(10), 0, 0));
        p.addView(routeBox);

        // ---- navigating
        navBox = new LinearLayout(this);
        navBox.setOrientation(LinearLayout.VERTICAL);
        navTop = Ui.text(this, "Navegando en la moto", 14, Ui.MUTED, true);
        navTop.setPadding(0, dp(4), 0, dp(10));
        navBox.addView(navTop);
        maneuverCard = Ui.row(this);
        maneuverCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        turnIcon = new ImageView(this);
        maneuverCard.addView(turnIcon, new LinearLayout.LayoutParams(dp(76), dp(76)));
        LinearLayout mt = new LinearLayout(this);
        mt.setOrientation(LinearLayout.VERTICAL);
        mt.setPadding(dp(14), 0, 0, 0);
        turnDist = Ui.big(this, "", 44, Ui.NIGHT);
        mt.addView(turnDist);
        turnText = Ui.text(this, "", 18, Ui.NIGHT, true);
        mt.addView(turnText);
        turnStreet = Ui.text(this, "", 14, Ui.NIGHT, false);
        mt.addView(turnStreet);
        maneuverCard.addView(mt, Ui.weight(1));
        navBox.addView(maneuverCard);
        radarCard = Ui.row(this);
        radarCard.setBackground(Ui.round(Ui.SURFACE, Ui.MAGENTA, dp(2), dp(14)));
        radarCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        radarCard.setGravity(android.view.Gravity.CENTER_VERTICAL);
        radarCard.addView(Ui.icon(this, Ui.I_CAMERA, Ui.MAGENTA, 26));
        radarCardText = Ui.text(this, "", 17, Ui.TEXT, true);
        radarCardText.setPadding(dp(12), 0, 0, 0);
        radarCard.addView(radarCardText, Ui.weight(1));
        navBox.addView(radarCard, Ui.margins(Ui.matchWrap(), 0, dp(10), 0, 0));
        incidentLine = Ui.text(this, "", 15, Ui.AMBER, true);
        incidentLine.setPadding(dp(4), dp(10), 0, 0);
        navBox.addView(incidentLine);
        namedLine = Ui.text(this, "", 14, Ui.MAGENTA_SOFT, true);
        namedLine.setPadding(dp(4), dp(10), 0, 0);
        navBox.addView(namedLine);
        LinearLayout ns = Ui.row(this);
        ns.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(14)));
        ns.setPadding(dp(4), dp(10), dp(4), dp(10));
        remainingV = stat(ns, "Quedan");
        timeV = stat(ns, "Tiempo");
        arrivalV = stat(ns, "Llegada");
        navBox.addView(ns, Ui.margins(Ui.matchWrap(), 0, dp(12), 0, 0));
        arrivedText = Ui.text(this, "", 14, Ui.GREEN, true);
        arrivedText.setPadding(dp(4), dp(10), 0, 0);
        navBox.addView(arrivedText);
        LinearLayout mc = Ui.card(this);
        mapSwitch = Ui.switchRow(this, "Ver el mapa en el móvil mientras navego", prefs.getBoolean("phone_map", false), (b, on) -> setPhoneMap(on));
        mc.addView(mapSwitch);
        navBox.addView(mc, Ui.margins(Ui.matchWrap(), 0, dp(12), 0, 0));
        navBox.addView(Ui.button(this, "Mapa a pantalla completa", Ui.I_FULL, Ui.SECONDARY, v -> enterFull()),
                Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)), 0, dp(10), 0, 0));
        endButton = Ui.button(this, "TERMINAR NAVEGACIÓN", Ui.I_STOP, Ui.DANGER, v -> confirmEnd());
        endButton.setTextSize(17);
        navBox.addView(endButton, Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(60)), 0, dp(14), 0, 0));
        p.addView(navBox);

        buildMap();
        return p;
    }

    /** A column "label / value" in a stats card; returns the value. */
    private TextView stat(LinearLayout parent, String label) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(Ui.text(this, label, 12, Ui.MUTED, false));
        TextView v = Ui.big(this, "—", 24, Ui.TEXT);
        v.setPadding(0, dp(4), 0, 0);
        col.addView(v);
        parent.addView(col, Ui.weight(1));
        return v;
    }

    /** The map of the phone (the same drawing as the display) with pinch zoom, drag, two-finger turn and double tap to centre. */
    private void buildMap() {
        mapFrame = new FrameLayout(this);
        mapFrame.setBackground(Ui.round(Color.rgb(239, 235, 224), Ui.LINE, dp(1), dp(14)));
        mapFrame.setClipToOutline(true);
        mapView = new ImageView(this);
        mapView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mapFrame.addView(mapView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        centerButton = new ImageView(this);
        centerButton.setImageDrawable(new Ui.Icon(Ui.I_CENTER, Ui.CYAN));
        centerButton.setPadding(dp(10), dp(10), dp(10), dp(10));
        centerButton.setBackground(Ui.round(Ui.NIGHT, Ui.LINE, dp(1), dp(24)));
        centerButton.setContentDescription("Centrar el mapa");
        centerButton.setOnClickListener(v -> recenterMap());
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.BOTTOM | Gravity.END);
        cl.setMargins(0, 0, dp(10), dp(10));
        mapFrame.addView(centerButton, cl);
        fullButton = new ImageView(this);
        fullButton.setImageDrawable(new Ui.Icon(Ui.I_FULL, Ui.CYAN));
        fullButton.setPadding(dp(11), dp(11), dp(11), dp(11));
        fullButton.setBackground(Ui.round(Ui.NIGHT, Ui.LINE, dp(1), dp(24)));
        fullButton.setContentDescription("Mapa a pantalla completa");
        fullButton.setOnClickListener(v -> enterFull());
        FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP | Gravity.END);
        fl.setMargins(0, dp(10), dp(10), 0);
        mapFrame.addView(fullButton, fl);
        final ScaleGestureDetector pinch = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoom = Math.max(0.05, Math.min(40, zoom / d.getScaleFactor()));
                refresh();
                return true;
            }
        });
        final android.view.GestureDetector tap = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) { recenterMap(); return true; }
            @Override public void onLongPress(MotionEvent e) { if (!pinch.isInProgress()) markClosureAt(e.getX(), e.getY()); }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (pinch.isInProgress() || e2.getPointerCount() > 1) return false;
                dragMap(-distanceX, -distanceY);
                return true;
            }
        });
        mapView.setOnTouchListener((v, ev) -> {
            lastMapTouch = SystemClock.elapsedRealtime();
            int action = ev.getActionMasked();
            twist(ev);
            // the finger on the map moves the map, not the page (the page scrolls from outside the map)
            v.getParent().requestDisallowInterceptTouchEvent(action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL);
            pinch.onTouchEvent(ev);
            tap.onTouchEvent(ev);
            return true;
        });
    }

    /** The map sits in the route view (before the stats) or in the navigation view (after its switch). */
    private void placeMap(LinearLayout parent, View after) {
        if (full) return;
        int side = getResources().getDisplayMetrics().widthPixels - dp(32);
        int index = parent.indexOfChild(after) + 1;
        if (mapFrame.getParent() == parent && parent.indexOfChild(mapFrame) == index) return;
        if (mapFrame.getParent() != null) ((ViewGroup) mapFrame.getParent()).removeView(mapFrame);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(side, side);
        lp.topMargin = dp(10);
        parent.addView(mapFrame, index, lp);
    }

    // ================================================================ full-screen map (3-dic)

    /** Sizes of the cards over the full-screen map (dp): the free part of the map and where the rider goes come from them. */
    private static final int FS_MARGIN = PhoneMap.FS_MARGIN, FS_CARD_H = PhoneMap.FS_CARD_H,
            FS_BUBBLE = PhoneMap.FS_BUBBLE, FS_TOP_W_LAND = PhoneMap.FS_TOP_W_LAND;

    private void buildFull() {
        fullBox = new FrameLayout(this);
        fullBox.setBackgroundColor(Color.rgb(239, 235, 224));
        fullBox.setVisibility(View.GONE);
        fullCards = new FrameLayout(this);
        fullBox.addView(fullCards, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // top: the turn, and under it the camera, the incident and the next named point
        fsTop = new LinearLayout(this);
        fsTop.setOrientation(LinearLayout.VERTICAL);
        fsTurnCard = Ui.row(this);
        fsTurnCard.setGravity(Gravity.CENTER_VERTICAL);
        fsTurnCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        fsTurnCard.setMinimumHeight(dp(FS_CARD_H));
        fsTurnCard.setElevation(dp(4));
        fsTurnIcon = new ImageView(this);
        fsTurnCard.addView(fsTurnIcon, new LinearLayout.LayoutParams(dp(64), dp(64)));
        LinearLayout tt = new LinearLayout(this);
        tt.setOrientation(LinearLayout.VERTICAL);
        tt.setPadding(dp(12), 0, 0, 0);
        fsTurnDist = Ui.big(this, "", 36, Ui.NIGHT);
        tt.addView(fsTurnDist);
        fsTurnText = Ui.text(this, "", 16, Ui.NIGHT, true);
        fsTurnText.setMaxLines(2);
        tt.addView(fsTurnText);
        fsStreet = Ui.text(this, "", 13.5f, Ui.NIGHT, false);
        fsStreet.setSingleLine(true);
        fsStreet.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tt.addView(fsStreet);
        fsTurnCard.addView(tt, Ui.weight(1));
        fsTop.addView(fsTurnCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fsRadar = fsChip(Ui.I_CAMERA, Ui.MAGENTA, Color.WHITE);
        fsTop.addView(fsRadar, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), 0, dp(8), 0, 0));
        fsIncident = fsChip(Ui.I_WARN, Ui.AMBER, Ui.NIGHT);
        fsTop.addView(fsIncident, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), 0, dp(6), 0, 0));
        fsNamed = fsChip(Ui.I_PIN, Ui.NIGHT, Ui.MAGENTA_SOFT);
        fsTop.addView(fsNamed, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), 0, dp(6), 0, 0));
        fullCards.addView(fsTop);

        // bottom left: the speed, and the trip piled up (what is left, the time, the arrival, the GPS antenna): above each other
        // upright, side by side on its side (layoutFull)
        fsLeft = new LinearLayout(this);
        fsLeft.setOrientation(LinearLayout.VERTICAL);
        fsLeft.setGravity(Gravity.BOTTOM | Gravity.START);
        fsSpeedBubble = new LinearLayout(this);
        fsSpeedBubble.setOrientation(LinearLayout.VERTICAL);
        fsSpeedBubble.setGravity(Gravity.CENTER);
        fsSpeedBubble.setElevation(dp(4));
        fsSpeed = Ui.big(this, "—", 26, Color.WHITE);
        fsSpeed.setGravity(Gravity.CENTER);
        fsSpeedBubble.addView(fsSpeed);
        fsSpeedUnit = Ui.text(this, "km/h", 10, Ui.MUTED, true);
        fsSpeedUnit.setGravity(Gravity.CENTER);
        fsSpeedBubble.addView(fsSpeedUnit);
        fsLeft.addView(fsSpeedBubble, new LinearLayout.LayoutParams(dp(FS_BUBBLE), dp(FS_BUBBLE)));
        fsInfo = new LinearLayout(this);
        fsInfo.setOrientation(LinearLayout.VERTICAL);
        fsInfo.setBackground(Ui.round(0xF20B1220, Ui.LINE, dp(1), dp(14)));
        fsInfo.setPadding(dp(12), dp(7), dp(12), dp(8));
        fsInfo.setElevation(dp(4));
        LinearLayout first = Ui.row(this);
        first.setGravity(Gravity.CENTER_VERTICAL);
        fsRemain = Ui.big(this, "", 22, Ui.TEXT);
        fsRemain.setSingleLine(true);
        first.addView(fsRemain);
        fsGps = new ImageView(this);
        first.addView(fsGps, Ui.margins(new LinearLayout.LayoutParams(dp(20), dp(20)), dp(10), 0, 0, 0));
        fsInfo.addView(first);
        fsTime = Ui.big(this, "", 18, Ui.TEXT);
        fsTime.setSingleLine(true);
        fsInfo.addView(fsTime);
        fsEta = Ui.big(this, "", 18, Ui.TEXT);
        fsEta.setSingleLine(true);
        fsInfo.addView(fsEta);
        fsMode = Ui.text(this, "", 12, Ui.MUTED, true);
        fsMode.setSingleLine(true);
        fsMode.setEllipsize(android.text.TextUtils.TruncateAt.END);
        fsMode.setMaxWidth(dp(190));
        fsInfo.addView(fsMode);
        fsLeft.addView(fsInfo);
        fullCards.addView(fsLeft);

        // bottom right: centre, turn the phone, leave the full screen, and "Terminar" (small)
        fsButtons = new LinearLayout(this);
        fsButtons.setOrientation(LinearLayout.VERTICAL);
        fsButtons.setGravity(Gravity.END);
        fsCenter = fsRound(Ui.I_CENTER, "Centrar el mapa", v -> recenterMap());
        fsRotate = fsRound(Ui.I_ROTATE, "Girar: vertical u horizontal", v -> {
            prefs.edit().putBoolean("full_landscape", !prefs.getBoolean("full_landscape", false)).apply();
            applyOrientation();
        });
        fsClose = fsRound(Ui.I_CLOSE, "Salir de la pantalla completa", v -> exitFull());
        fsObd = fsRound(Ui.I_GAUGE, "Ver el OBD2", v -> obdUi.showFull());
        for (ImageView b : new ImageView[]{fsObd, fsCenter, fsRotate, fsClose}) {
            fsButtons.addView(b, Ui.margins(new LinearLayout.LayoutParams(dp(42), dp(42)), 0, dp(6), 0, 0));
        }
        fsEnd = Ui.button(this, "Terminar", Ui.I_STOP, Ui.DANGER, v -> confirmEnd());
        fsEnd.setTextSize(13);
        fsEnd.setMinHeight(0);
        fsEnd.setMinimumHeight(0);
        fsEnd.setMinWidth(0);
        fsEnd.setMinimumWidth(0);
        fsEnd.setPadding(dp(12), 0, dp(12), 0);
        android.graphics.drawable.Drawable stop = fsEnd.getCompoundDrawables()[0];
        if (stop != null) {
            stop.setBounds(0, 0, dp(13), dp(13));
            fsEnd.setCompoundDrawables(stop, null, null, null);
        }
        fsEnd.setCompoundDrawablePadding(dp(6));
        fsEnd.setElevation(dp(4));
        fsButtons.addView(fsEnd, Ui.margins(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)), 0, dp(10), 0, 0));
        fullCards.addView(fsButtons);

        // the hole of the camera (and the bars when they show for a moment) are kept clear
        fullBox.setOnApplyWindowInsetsListener((v, insets) -> {
            int l = 0, t = 0, r = 0, b = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets c = insets.getInsets(android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.systemBars());
                l = c.left; t = c.top; r = c.right; b = c.bottom;
            } else if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                android.view.DisplayCutout c = insets.getDisplayCutout();
                l = c.getSafeInsetLeft(); t = c.getSafeInsetTop(); r = c.getSafeInsetRight(); b = c.getSafeInsetBottom();
            }
            if (l != cutL || t != cutT || r != cutR || b != cutB) {
                cutL = l; cutT = t; cutR = r; cutB = b;
                if (full) fullBox.post(this::layoutFull);
            }
            return insets;
        });
    }

    private TextView fsChip(String icon, int bg, int fg) {
        TextView t = Ui.text(this, "", 15, fg, true);
        t.setBackground(Ui.round(bg, 0, 0, dp(12)));
        t.setPadding(dp(10), dp(7), dp(12), dp(7));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setElevation(dp(3));
        Ui.Icon d = new Ui.Icon(icon, fg);
        d.setBounds(0, 0, dp(20), dp(20));
        t.setCompoundDrawables(d, null, null, null);
        t.setCompoundDrawablePadding(dp(8));
        t.setVisibility(View.GONE);
        return t;
    }

    private ImageView fsRound(String icon, String what, View.OnClickListener click) {
        ImageView b = new ImageView(this);
        b.setImageDrawable(new Ui.Icon(icon, Ui.CYAN));
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        b.setBackground(Ui.round(0xF20B1220, Ui.LINE, dp(1), dp(21)));
        b.setElevation(dp(4));
        b.setContentDescription(what);
        b.setOnClickListener(click);
        return b;
    }

    void enterFull() {
        if (full) return;
        full = true;
        fullForNav = service != null && service.isNavigating();
        if (mapFrame.getParent() != null) ((ViewGroup) mapFrame.getParent()).removeView(mapFrame);
        mapFrame.setBackgroundColor(Color.rgb(239, 235, 224));
        mapFrame.setClipToOutline(false);
        mapFrame.setVisibility(View.VISIBLE);
        fullButton.setVisibility(View.GONE);
        fullBox.addView(mapFrame, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fullFrame = null;
        fullBox.setVisibility(View.VISIBLE);
        showSystemBars(false);
        applyOrientation();
        fullBox.post(this::layoutFull);
        refresh();
    }

    private void exitFull() {
        if (!full) return;
        full = false;
        fullForNav = false;
        fullFrame = null;
        fullBox.removeView(mapFrame);
        mapFrame.setBackground(Ui.round(Color.rgb(239, 235, 224), Ui.LINE, dp(1), dp(14)));
        mapFrame.setClipToOutline(true);
        fullButton.setVisibility(View.VISIBLE);
        fullBox.setVisibility(View.GONE);
        showSystemBars(!obdUi.fullShown());
        applyOrientation();
        refresh(); // the map goes back to its place in the page
    }

    /** Full screen: vertical or horizontal as chosen with its button (it remembers); the rest of the app, always vertical. */
    void applyOrientation() {
        boolean land = (full || obdUi.fullShown()) && prefs.getBoolean("full_landscape", false);
        setRequestedOrientation(land ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        if (full) fullBox.post(this::layoutFull);
        if (obdUi.fullShown()) fullBox.post(obdUi::layoutFull);
    }

    @SuppressWarnings("deprecation")
    void showSystemBars(boolean show) {
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            if (show) c.show(android.view.WindowInsets.Type.systemBars());
            else {
                c.hide(android.view.WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(show ? 0 : View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (full) fullBox.post(this::layoutFull);
        if (obdUi.fullShown()) fullBox.post(obdUi::layoutFull);
    }

    /** Places the cards for the shape of the screen now, and works out the picture of the map that goes under them. */
    private void layoutFull() {
        if (!full) return;
        int W = fullBox.getWidth(), H = fullBox.getHeight();
        if (W <= 0 || H <= 0) { fullBox.post(this::layoutFull); return; }
        boolean land = W > H;
        int m = dp(FS_MARGIN);
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(land ? dp(FS_TOP_W_LAND) : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        top.setMargins(m + cutL, m + cutT, land ? 0 : m + cutR, 0);
        fsTop.setLayoutParams(top);
        FrameLayout.LayoutParams left = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        left.setMargins(m + cutL, 0, 0, m + cutB);
        fsLeft.setLayoutParams(left);
        fsLeft.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL); // on its side there is little height
        LinearLayout.LayoutParams info = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        info.setMargins(land ? dp(8) : 0, land ? 0 : dp(6), 0, 0);
        fsInfo.setLayoutParams(info);
        FrameLayout.LayoutParams btn = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        btn.setMargins(0, 0, m + cutR, m + cutB);
        fsButtons.setLayoutParams(btn);

        // the picture of the map under the cards
        fullFrame = PhoneMap.frameFor(W, H, getResources().getDisplayMetrics().density, cutL, cutT, cutR, cutB);
        refresh();
    }

    private void refreshFull(NoodoeService s, NoodoeService.NavSnap n, boolean navigating, boolean moved) {
        fsCenter.setVisibility(moved || zoom != 1.0 ? View.VISIBLE : View.INVISIBLE);
        fsObd.setVisibility(prefs.getBoolean("phone_obd", false) && s.obd().busy() ? View.VISIBLE : View.GONE);
        boolean riding = navigating && running(n);
        // the antenna alone says how the GPS is: green working (or on, waiting to be used), amber looking for a position, grey off
        fsGpsIcon(!s.locationEnabledOnPhone() ? NavMap.GPS_OFF : s.gpsGood() || !s.gpsSearching() ? NavMap.GPS_OK : NavMap.GPS_SEARCHING);
        if (!navigating) {
            // a route on the phone, not yet sent: only the route and how long it is
            fsTop.setVisibility(View.GONE);
            fsSpeedBubble.setVisibility(View.GONE);
            fsEnd.setVisibility(View.GONE);
            String gpxName = s.gpxName();
            boolean r = n.route != null;
            fsLine(fsRemain, r ? NavMap.formatDistance(n.route.total) : null);
            fsLine(fsTime, r ? "≈ " + duration(n.routeSeconds > 0 ? n.routeSeconds : NavMap.minutesLeft(n.route.total, 11) * 60L) : null);
            fsLine(fsEta, r ? n.turns.length + " giros" : null);
            fsLine(fsMode, gpxName != null ? "Ruta: " + gpxName : n.message);
            return;
        }
        fsTop.setVisibility(View.VISIBLE);
        fsEnd.setVisibility(View.VISIBLE);
        fsSpeedBubble.setVisibility(View.VISIBLE);
        boolean lost = riding && n.lost;
        fsTurnCard.setBackground(Ui.round(lost ? Ui.MAGENTA : Ui.CYAN, 0, 0, dp(18)));
        int fg = lost ? Color.WHITE : Ui.NIGHT;
        fsTurnDist.setTextColor(fg);
        fsTurnText.setTextColor(fg);
        fsStreet.setTextColor(fg);
        String key = !riding ? "wait" : lost ? "lost" : n.nextIcon + "/" + n.nextExit;
        if (!key.equals(fsTurnKey)) {
            fsTurnKey = key;
            boolean icon = riding && !lost;
            fsTurnIcon.setImageBitmap(icon ? NavMap.renderTurnIcon(n.nextIcon == 0 ? 34 : n.nextIcon, n.nextExit, dp(64), Ui.NIGHT) : null);
            fsTurnIcon.setVisibility(icon ? View.VISIBLE : View.GONE);
        }
        if (!riding) {
            fsTurnDist.setText("Un momento…");
            fsTurnText.setText(n.message == null || n.message.isEmpty() ? "Preparando la navegación" : n.message);
        } else if (lost) {
            fsTurnDist.setText(n.message != null && n.message.startsWith("Fuera") ? "Fuera de ruta" : "Recalculando…");
            fsTurnText.setText(n.message == null ? "" : n.message);
        } else if (n.phase == NoodoeService.NavPhase.ARRIVED) {
            fsTurnDist.setText("Has llegado");
            fsTurnText.setText("Pulsa «Terminar» cuando quieras");
        } else {
            fsTurnDist.setText(n.nextMetres >= 0 ? NavMap.formatDistance(n.nextMetres) : "");
            fsTurnText.setText(n.nextText == null ? "" : cap(n.nextText));
        }
        String street = riding && n.street != null ? n.street : "";
        fsStreet.setText(street);
        fsStreet.setVisibility(street.isEmpty() ? View.GONE : View.VISIBLE);
        fsRadar.setVisibility(riding && n.radarText != null ? View.VISIBLE : View.GONE);
        if (riding && n.radarText != null) fsRadar.setText(n.radarText);
        fsIncident.setVisibility(riding && n.incidentText != null ? View.VISIBLE : View.GONE);
        if (riding && n.incidentText != null) fsIncident.setText(n.incidentText);
        boolean named = riding && n.nextNamed != null;
        fsNamed.setVisibility(named ? View.VISIBLE : View.GONE);
        if (named) fsNamed.setText(n.nextNamed + " · " + NavMap.formatDistance(Math.max(0, n.nextNamedMetres)));

        // the speed (GPS of the phone); red above the limit of a camera ahead
        int kmh = (int) Math.round(n.speed * 3.6);
        boolean speedOk = riding && s.gpsGood();
        boolean over = speedOk && n.radarLimit > 0 && kmh > n.radarLimit;
        fsSpeed.setText(speedOk ? String.valueOf(kmh) : "—");
        fsSpeedBubble.setBackground(Ui.round(over ? 0xFFD32F2F : 0xF20B1220, over ? Color.WHITE : Ui.LINE, dp(over ? 3 : 1), dp(FS_BUBBLE) / 2f));
        fsSpeedUnit.setTextColor(over ? Color.WHITE : Ui.MUTED);

        if (riding) {
            String arrival = new SimpleDateFormat("HH:mm", ES).format(new Date(System.currentTimeMillis() + n.etaMin * 60_000L));
            fsLine(fsRemain, NavMap.formatDistance(n.remaining));
            fsLine(fsTime, duration(n.etaMin * 60L));
            android.text.SpannableString eta = new android.text.SpannableString(arrival + "  llegada");
            eta.setSpan(new android.text.style.RelativeSizeSpan(0.62f), arrival.length(), eta.length(), 0);
            eta.setSpan(new android.text.style.ForegroundColorSpan(Ui.MUTED), arrival.length(), eta.length(), 0);
            fsEta.setText(eta);
            fsEta.setVisibility(View.VISIBLE);
        } else {
            fsLine(fsRemain, n.route != null ? NavMap.formatDistance(n.route.total) : null);
            fsLine(fsTime, null);
            fsLine(fsEta, null);
        }
        // only what changes the meaning of the numbers: going to the start of a GPX route, or back to it
        String mode = n.modeText != null && !n.modeText.isEmpty() && !n.modeText.startsWith("Ruta:") ? n.modeText : null;
        fsLine(fsMode, riding ? mode : null);
    }

    /** A line of the trip pile: hidden when there is nothing to say. */
    private static void fsLine(TextView t, String text) {
        boolean show = text != null && !text.isEmpty();
        t.setText(show ? text : "");
        t.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /** The GPS antenna of the trip pile (the same drawing as on the display pictures). */
    private void fsGpsIcon(int state) {
        if (state == fsGpsState) return;
        fsGpsState = state;
        int px = dp(20);
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888);
        NavMap.drawGpsIcon(new android.graphics.Canvas(b), px / 2f, px / 2f, px * 0.9f, state);
        fsGps.setImageBitmap(b);
        fsGps.setContentDescription(state == NavMap.GPS_OK ? "GPS correcto" : state == NavMap.GPS_SEARCHING ? "Buscando la posición GPS" : "Ubicación del móvil apagada");
    }

    // ================================================================ Rutas

    private View buildRoutes() {
        LinearLayout p = page();
        TextView t = Ui.big(this, "Rutas y favoritos", 30, Ui.TEXT);
        t.setPadding(0, dp(8), 0, 0);
        p.addView(t);
        LinearLayout fh = Ui.row(this);
        fh.addView(Ui.section(this, "Favoritos"), Ui.weight(1));
        TextView add = Ui.text(this, "+ Añadir", 14, Ui.CYAN, true);
        add.setPadding(dp(8), dp(16), dp(4), dp(6));
        add.setOnClickListener(v -> saveFavourite());
        fh.addView(add);
        p.addView(fh);
        favList = Ui.card(this);
        p.addView(favList);
        LinearLayout rh = Ui.row(this);
        rh.addView(Ui.section(this, "Rutas guardadas"), Ui.weight(1));
        TextView open = Ui.text(this, "Abrir GPX", 14, Ui.CYAN, true);
        open.setPadding(dp(8), dp(16), dp(4), dp(6));
        open.setOnClickListener(v -> openGpxFile());
        rh.addView(open);
        p.addView(rh);
        routeList = Ui.card(this);
        p.addView(routeList);
        TextView note = Ui.text(this, "Aquí quedan las rutas GPX que abres o compartes con iBDoe y los recorridos que grabas.", 12.5f, Ui.DIM, false);
        note.setPadding(dp(4), dp(10), dp(4), 0);
        p.addView(note);
        return p;
    }

    /** Favourites (both tabs), recents and saved routes: drawn again when they change, not every second. */
    private void rebuildLists() {
        List<Places.Place> favs = favourites();
        // Navegar: a grid of tiles, three per row
        favGrid.removeAllViews();
        List<View> tiles = new ArrayList<>();
        Places.Place home = Places.find(favs, Places.HOME), work = Places.find(favs, Places.WORK);
        tiles.add(favTile(Ui.I_HOME, "Casa", home, Places.HOME));
        tiles.add(favTile(Ui.I_WORK, "Trabajo", work, Places.WORK));
        int others = 0;
        for (Places.Place f : favs) if (f.kind.equals(Places.FAV) && others++ < 3) tiles.add(favTile(Ui.I_STAR, f.name, f, Places.FAV));
        tiles.add(favTile(Ui.I_PLUS, "Añadir", null, null));
        LinearLayout row = null;
        for (int i = 0; i < tiles.size(); i++) {
            if (i % 3 == 0) {
                row = Ui.row(this);
                favGrid.addView(row, Ui.margins(Ui.matchWrap(), 0, i == 0 ? 0 : dp(8), 0, 0));
            }
            row.addView(tiles.get(i), Ui.margins(new LinearLayout.LayoutParams(0, dp(86), 1), i % 3 == 0 ? 0 : dp(4), 0, i % 3 == 2 ? 0 : dp(4), 0));
        }
        if (tiles.size() % 3 != 0) for (int i = tiles.size() % 3; i < 3; i++) row.addView(new View(this), Ui.margins(new LinearLayout.LayoutParams(0, dp(86), 1), dp(4), 0, dp(4), 0));

        // Navegar: recents
        recentsBox.removeAllViews();
        List<Places.Place> recents = Places.decode(prefs.getString("recents", ""));
        if (service != null) { // a saved route that was deleted leaves the recents too
            List<Places.Place> alive = new ArrayList<>();
            for (Places.Place r : recents) if (!Places.ROUTE.equals(r.kind) || new File(service.routeStore().dir, r.file).isFile()) alive.add(r);
            if (alive.size() != recents.size()) { recents = alive; prefs.edit().putString("recents", Places.encode(alive)).apply(); }
        }
        if (recents.isEmpty()) {
            recentsBox.addView(Ui.listRow(this, Ui.I_CLOCK, Ui.CYAN, "Aún no hay destinos recientes", "Aparecerán aquí los sitios y rutas que uses", null, 0, null));
        }
        for (int i = 0; i < Math.min(5, recents.size()); i++) {
            final Places.Place r = recents.get(i);
            if (i > 0) recentsBox.addView(Ui.divider(this));
            boolean isRoute = r.kind.equals(Places.ROUTE);
            recentsBox.addView(Ui.listRow(this, isRoute ? Ui.I_ROUTES : Ui.I_PIN, Ui.CYAN, r.name.isEmpty() ? r.coords() : r.name,
                    isRoute ? "Ruta GPX guardada" : r.name.isEmpty() ? "Coordenadas" : r.coords(), null, 0, v -> useRecent(r)));
        }

        // Rutas: favourites
        favList.removeAllViews();
        favList.addView(favRow(Ui.I_HOME, "Casa", home, Places.HOME));
        favList.addView(Ui.divider(this));
        favList.addView(favRow(Ui.I_WORK, "Trabajo", work, Places.WORK));
        for (Places.Place f : favs) {
            if (!f.kind.equals(Places.FAV)) continue;
            favList.addView(Ui.divider(this));
            favList.addView(favRow(Ui.I_STAR, f.name, f, Places.FAV));
        }

        // Rutas: saved routes
        routeList.removeAllViews();
        if (service == null) return;
        List<RouteStore.Entry> saved = service.routeStore().list();
        if (saved.isEmpty()) {
            routeList.addView(Ui.listRow(this, Ui.I_ROUTES, Ui.CYAN, "Todavía no hay rutas", "Abre un GPX o graba un recorrido", null, 0, null));
        }
        for (int i = 0; i < saved.size(); i++) {
            final RouteStore.Entry e = saved.get(i);
            if (i > 0) routeList.addView(Ui.divider(this));
            boolean rec = e.kind.equals(RouteStore.RECORDED);
            String detail = rec
                    ? String.format(ES, "Grabado · %s · %s · %s", km(e.km), duration(e.seconds), new SimpleDateFormat("d MMM", ES).format(new Date(e.addedMs)))
                    : String.format(ES, "Ruta GPX · %s%s", km(e.km), e.named > 0 ? " · " + e.named + " puntos con nombre" : "");
            routeList.addView(Ui.listRow(this, rec ? Ui.I_REC : Ui.I_ROUTES, rec ? Ui.MAGENTA : Ui.CYAN, e.name, detail, null, 0, v -> routeActions(e)));
        }
    }

    private View favTile(String icon, String label, final Places.Place place, final String kind) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        boolean empty = kind != null && place == null;
        t.setBackground(Ui.pressable(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(14)), 0x22FFFFFF));
        t.addView(Ui.icon(this, icon, empty ? Ui.DIM : kind == null ? Ui.MUTED : Ui.CYAN, 26));
        TextView l = Ui.text(this, label, 13.5f, empty ? Ui.DIM : Ui.TEXT, true);
        l.setPadding(dp(6), dp(6), dp(6), 0);
        l.setSingleLine(true);
        l.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.addView(l);
        t.setOnClickListener(v -> {
            if (kind == null) saveFavourite();
            else if (place == null) explainEmptyFavourite(label);
            else goTo(place);
        });
        if (place != null) t.setOnLongClickListener(v -> { favouriteActions(place); return true; });
        return t;
    }

    private View favRow(String icon, String label, final Places.Place place, String kind) {
        String detail = place == null ? "Sin guardar" : kind.equals(Places.FAV) ? place.coords() : (place.name.isEmpty() || place.name.equals(label) ? place.coords() : place.name);
        LinearLayout r = Ui.listRow(this, icon, place == null ? Ui.MUTED : Ui.CYAN, label, detail, place == null ? "" : "Ir", Ui.CYAN,
                v -> { if (place == null) explainEmptyFavourite(label); else goTo(place); });
        if (place != null) r.setOnLongClickListener(v -> { favouriteActions(place); return true; });
        return r;
    }

    private List<Places.Place> favourites() { return Places.decode(prefs.getString("favourites", "")); }

    private void explainEmptyFavourite(String label) {
        new AlertDialog.Builder(this).setTitle(label + " aún no está guardado")
                .setMessage("Busca la dirección en Navegar y, cuando salga la ruta, pulsa «Guardar en favoritos» → " + label + ".")
                .setPositiveButton("Vale", null).show();
    }

    private void favouriteActions(final Places.Place f) {
        String title = f.kind.equals(Places.HOME) ? "Casa" : f.kind.equals(Places.WORK) ? "Trabajo" : f.name;
        new AlertDialog.Builder(this).setTitle(title)
                .setItems(new String[]{"Ir", "Borrar de favoritos"}, (d, which) -> {
                    if (which == 0) goTo(f);
                    else {
                        prefs.edit().putString("favourites", Places.encode(Places.remove(favourites(), f))).apply();
                        rebuildLists();
                    }
                }).setNegativeButton("Cancelar", null).show();
    }

    /** "Guardar en favoritos": the destination of the route on the phone, as Casa, Trabajo or another one with a name. */
    private void saveFavourite() {
        final double[] d = currentDestination();
        if (d == null || (service != null && service.gpxName() != null)) {
            new AlertDialog.Builder(this).setTitle("Añadir un favorito")
                    .setMessage("Busca primero el sitio en Navegar. Cuando salga su ruta, pulsa «Guardar en favoritos».")
                    .setPositiveButton("Vale", null).show();
            return;
        }
        final String name = destName(d);
        new AlertDialog.Builder(this).setTitle("Guardar " + (name != null ? "«" + name + "»" : "este destino") + " como…")
                .setItems(new String[]{"Casa", "Trabajo", "Otro favorito…"}, (dlg, which) -> {
                    if (which == 0) putFavourite(new Places.Place(Places.HOME, name == null ? "" : name, d[0], d[1], null), "Casa");
                    else if (which == 1) putFavourite(new Places.Place(Places.WORK, name == null ? "" : name, d[0], d[1], null), "Trabajo");
                    else askName("Nombre del favorito", name == null ? "" : name, n -> putFavourite(new Places.Place(Places.FAV, n, d[0], d[1], null), n));
                }).setNegativeButton("Cancelar", null).show();
    }

    private void putFavourite(Places.Place p, String label) {
        prefs.edit().putString("favourites", Places.encode(Places.putFavourite(favourites(), p))).apply();
        rebuildLists();
        Toast.makeText(this, "Guardado en favoritos: " + label, Toast.LENGTH_SHORT).show();
    }

    private interface NameAction { void run(String name); }

    private void askName(String title, String initial, final NameAction action) {
        final EditText in = new EditText(this);
        in.setText(initial);
        in.setSingleLine(true);
        in.setSelectAllOnFocus(true);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        box.addView(in);
        new AlertDialog.Builder(this).setTitle(title).setView(box)
                .setPositiveButton("Guardar", (d, w) -> {
                    String n = in.getText().toString().trim();
                    action.run(n.isEmpty() ? initial : n);
                })
                .setNegativeButton("Cancelar", null).show();
        in.requestFocus();
    }

    private void goTo(Places.Place p) {
        if (service != null && service.isNavigating()) { Toast.makeText(this, "Termina antes la navegación.", Toast.LENGTH_LONG).show(); return; }
        String label = p.kind.equals(Places.HOME) ? "Casa" : p.kind.equals(Places.WORK) ? "Trabajo" : p.name;
        useDestination(new double[]{p.lat, p.lon}, label);
        showTab(TAB_NAV);
    }

    private void useRecent(Places.Place r) {
        if (r.kind.equals(Places.ROUTE)) {
            if (service == null) return;
            File f = new File(service.routeStore().dir, r.file);
            if (!f.isFile()) { Toast.makeText(this, "Esa ruta ya no está guardada.", Toast.LENGTH_LONG).show(); return; }
            loadSavedRoute(f);
        } else {
            goTo(r);
        }
    }

    private void routeActions(final RouteStore.Entry e) {
        new AlertDialog.Builder(this).setTitle(e.name)
                .setItems(new String[]{"Cargar la ruta (verla y enviarla a la moto)", "Cargar al revés (de fin a inicio)", "Cambiar el nombre", "Exportar GPX (compartir)", "Borrar"}, (d, which) -> {
                    if (service == null) return;
                    File f = service.routeStore().file(e);
                    if (which == 0) loadSavedRoute(f, false);
                    else if (which == 1) loadSavedRoute(f, true);
                    else if (which == 2) renameRoute(e);
                    else if (which == 3) exportRoute(f);
                    else new AlertDialog.Builder(this).setTitle("¿Borrar «" + e.name + "»?").setMessage("Se borra el archivo GPX de iBDoe.")
                                .setPositiveButton("Borrar", (d2, w2) -> {
                                    try { service.routeStore().delete(e); } catch (java.io.IOException ex) { Toast.makeText(this, "No se pudo borrar: " + ex.getMessage(), Toast.LENGTH_LONG).show(); }
                                    rebuildLists();
                                }).setNegativeButton("Cancelar", null).show();
                }).setNegativeButton("Cerrar", null).show();
    }

    /** A name of his own for a saved route (a GPX shared from elsewhere often comes as "Track_2026_export_7731"). */
    private void renameRoute(final RouteStore.Entry e) {
        askName("Nombre de la ruta", e.name, name -> {
            if (service == null || name.equals(e.name)) return;
            try {
                RouteStore.Entry r = service.renameRoute(e, name);
                if (r == null) return;
                // the recents that open this file get the new name too
                List<Places.Place> recents = Places.decode(prefs.getString("recents", ""));
                List<Places.Place> out = new java.util.ArrayList<>();
                for (Places.Place p : recents) {
                    out.add(Places.ROUTE.equals(p.kind) && e.file.equals(p.file) ? new Places.Place(p.kind, r.name, p.lat, p.lon, p.file) : p);
                }
                prefs.edit().putString("recents", Places.encode(out)).apply();
            } catch (java.io.IOException ex) {
                Toast.makeText(this, "No se pudo cambiar el nombre: " + ex.getMessage(), Toast.LENGTH_LONG).show();
            }
            rebuildLists();
            refresh();
        });
    }

    private void loadSavedRoute(File f) { loadSavedRoute(f, false); }

    /** `reverse`: from its end to its start (a ride recorded one way, ridden back). */
    private void loadSavedRoute(File f, boolean reverse) {
        if (service == null) return;
        if (service.isNavigating()) { Toast.makeText(this, "Termina antes la navegación para cargar otra ruta.", Toast.LENGTH_LONG).show(); return; }
        zoom = 1.0; panE = 0; panN = 0; rotation = 0;
        browsing = false;
        service.loadGpxFile(f.getAbsolutePath(), reverse);
        showTab(TAB_NAV);
    }

    private void exportRoute(final File f) {
        new Thread(() -> {
            try {
                File copy = LogShareProvider.exportGpx(getApplicationContext(), f);
                runOnUiThread(() -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("application/gpx+xml");
                    send.putExtra(Intent.EXTRA_STREAM, LogShareProvider.uriFor(this, copy));
                    send.putExtra(Intent.EXTRA_SUBJECT, copy.getName());
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Exportar GPX"));
                });
            } catch (java.io.IOException e) {
                runOnUiThread(() -> Toast.makeText(this, "No se pudo exportar: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "gpx-export").start();
    }

    // ================================================================ Grabar

    private View buildRecord() {
        LinearLayout p = page();
        TextView t = Ui.big(this, "Grabar recorrido", 30, Ui.TEXT);
        t.setPadding(0, dp(8), 0, dp(4));
        p.addView(t);
        p.addView(Ui.text(this, "Sin ruta ni destino: graba por dónde vas para guardarlo y repetirlo otro día. También mientras navegas.", 14, Ui.MUTED, false));

        recIdle = new LinearLayout(this);
        recIdle.setOrientation(LinearLayout.VERTICAL);
        recIdle.addView(Ui.section(this, "Qué guardar"));
        recIdle.addView(option("Recorrido GPS", "El camino, para verlo, exportarlo y navegarlo después", true, null));
        LinearLayout obdNote = Ui.card(this);
        obdNote.addView(Ui.listRow(this, Ui.I_GAUGE, Ui.MAGENTA, "Datos de la moto", "Se graban en OBD2 → «Grabar datos», cada segundo y con la posición y la velocidad del GPS",
                null, 0, v -> showTab(TAB_OBD)));
        recIdle.addView(obdNote);
        Button start = new Button(this);
        start.setText("EMPEZAR");
        start.setTypeface(Ui.CONDENSED);
        start.setTextSize(24);
        start.setTextColor(Color.WHITE);
        start.setStateListAnimator(null);
        android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
        ring.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        ring.setColor(Ui.MAGENTA);
        ring.setStroke(dp(8), Ui.MAGENTA_DARK);
        start.setBackground(Ui.pressable(ring, 0x44FFFFFF));
        Ui.Icon dot = new Ui.Icon("*O12 12 9", Color.WHITE);
        dot.setBounds(0, 0, dp(30), dp(30));
        start.setCompoundDrawables(null, dot, null, null);
        start.setCompoundDrawablePadding(dp(6));
        start.setPadding(0, dp(34), 0, dp(30));
        start.setOnClickListener(v -> startRecording());
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(dp(176), dp(176));
        sl.gravity = Gravity.CENTER_HORIZONTAL;
        sl.topMargin = dp(26);
        recIdle.addView(start, sl);
        TextView note = Ui.text(this, "Al terminar le pones nombre y queda en Rutas guardadas. Se puede exportar a GPX. Si se te olvida parar: con la moto 15 minutos desconectada, se guarda sola.", 13, Ui.MUTED, false);
        note.setGravity(Gravity.CENTER);
        note.setPadding(dp(10), dp(16), dp(10), 0);
        recIdle.addView(note);
        p.addView(recIdle);

        recActive = new LinearLayout(this);
        recActive.setOrientation(LinearLayout.VERTICAL);
        TextView chip = Ui.chip(this, "Grabando", "*O12 12 6", Ui.MAGENTA_SOFT, Ui.MAGENTA_DARK);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cl.topMargin = dp(18);
        cl.gravity = Gravity.CENTER_HORIZONTAL;
        recActive.addView(chip, cl);
        recTime = Ui.big(this, "0:00:00", 64, Ui.TEXT);
        recTime.setGravity(Gravity.CENTER);
        recTime.setPadding(0, dp(10), 0, dp(6));
        recActive.addView(recTime);
        recGps = Ui.text(this, "", 13, Ui.MUTED, false);
        recGps.setGravity(Gravity.CENTER);
        recActive.addView(recGps);
        LinearLayout g1 = Ui.row(this), g2 = Ui.row(this);
        recDist = tile(g1, "Distancia");
        recSpeed = tile(g1, "Velocidad");
        recAvg = tile(g2, "Media en marcha");
        recPoints = tile(g2, "Puntos");
        recActive.addView(g1, Ui.margins(Ui.matchWrap(), 0, dp(14), 0, 0));
        recActive.addView(g2, Ui.margins(Ui.matchWrap(), 0, dp(8), 0, 0));
        LinearLayout ra = Ui.row(this);
        ra.addView(Ui.button(this, "Descartar", Ui.I_TRASH, Ui.SECONDARY, v -> discardRecording()), Ui.margins(new LinearLayout.LayoutParams(0, dp(60), 1), 0, 0, dp(5), 0));
        Button stop = Ui.button(this, "PARAR Y GUARDAR", Ui.I_STOP, Ui.RECORD, v -> stopRecording());
        stop.setTextSize(16);
        ra.addView(stop, Ui.margins(new LinearLayout.LayoutParams(0, dp(60), 2), dp(5), 0, 0, 0));
        recActive.addView(ra, Ui.margins(Ui.matchWrap(), 0, dp(20), 0, 0));
        TextView keep = Ui.text(this, "Sigue grabando con la pantalla apagada o en otra app. Si el móvil se reinicia, lo grabado se recupera al abrir iBDoe.", 12.5f, Ui.DIM, false);
        keep.setGravity(Gravity.CENTER);
        keep.setPadding(dp(10), dp(12), dp(10), 0);
        recActive.addView(keep);
        p.addView(recActive);
        return p;
    }

    private View option(String title, String sub, boolean on, String tag) {
        LinearLayout r = Ui.row(this);
        r.setPadding(dp(14), dp(12), dp(14), dp(12));
        r.setBackground(on ? Ui.round(Ui.CYAN_DARK, Ui.CYAN, dp(2), dp(14)) : Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(14)));
        r.addView(Ui.icon(this, on ? "O12 12 9|*O12 12 4.5" : "O12 12 9", on ? Ui.CYAN : Ui.DIM, 22));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(12), 0, dp(6), 0);
        tx.addView(Ui.text(this, title, 15, on ? Ui.TEXT : Ui.MUTED, true));
        tx.addView(Ui.text(this, sub, 12, Ui.MUTED, false));
        r.addView(tx, Ui.weight(1));
        if (tag != null) r.addView(Ui.chip(this, tag, null, Ui.MAGENTA_SOFT, Ui.MAGENTA_DARK));
        LinearLayout.LayoutParams lp = Ui.matchWrap();
        lp.bottomMargin = dp(8);
        r.setLayoutParams(lp);
        return r;
    }

    private TextView tile(LinearLayout parent, String label) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(dp(14), dp(12), dp(14), dp(12));
        t.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(14)));
        t.addView(Ui.text(this, label, 12, Ui.MUTED, false));
        TextView v = Ui.big(this, "—", 28, Ui.TEXT);
        v.setPadding(0, dp(4), 0, 0);
        t.addView(v);
        parent.addView(t, Ui.margins(Ui.weight(1), parent.getChildCount() == 0 ? 0 : dp(4), 0, parent.getChildCount() == 0 ? dp(4) : 0, 0));
        return v;
    }

    private void startRecording() {
        if (service == null) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestRequiredPermissions();
            Toast.makeText(this, "Da permiso de ubicación y vuelve a pulsar.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!service.locationEnabledOnPhone()) { Toast.makeText(this, "Enciende la ubicación del móvil.", Toast.LENGTH_LONG).show(); return; }
        String why = service.startRecording();
        if (why != null) { Toast.makeText(this, why, Toast.LENGTH_LONG).show(); return; }
        askBatteryExemption(false);
        refresh();
    }

    private void stopRecording() {
        if (service == null || !service.isRecording()) return;
        String def = "Recorrido " + new SimpleDateFormat("d MMM HH:mm", ES).format(new Date());
        askName("Nombre del recorrido", def, name -> worker.execute(() -> {
            try {
                boolean already = !service.isRecording(); // it stopped by itself while the name was being written
                RouteStore.Entry e = service.stopRecording(name);
                runOnUiThread(() -> {
                    if (already) {
                        Toast.makeText(this, "Ya se había guardado sola (la moto llevaba 15 minutos desconectada): está en Rutas.", Toast.LENGTH_LONG).show();
                        showTab(TAB_ROUTES);
                    } else if (e == null) {
                        Toast.makeText(this, "No se ha guardado: no hubo posiciones GPS buenas suficientes.", Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(this, "Guardado en Rutas: " + e.name + " (" + km(e.km) + ")", Toast.LENGTH_LONG).show();
                        showTab(TAB_ROUTES);
                    }
                    refresh();
                });
            } catch (java.io.IOException ex) {
                runOnUiThread(() -> Toast.makeText(this, "No se pudo guardar: " + ex.getMessage(), Toast.LENGTH_LONG).show());
            }
        }));
    }

    private void discardRecording() {
        new AlertDialog.Builder(this).setTitle("¿Descartar el recorrido?").setMessage("Se para la grabación y no se guarda nada.")
                .setPositiveButton("Descartar", (d, w) -> { run(NoodoeService::discardRecording); refresh(); })
                .setNegativeButton("Seguir grabando", null).show();
    }

    // ================================================================ OBD2

    // ================================================================ Ajustes

    private View buildSettings() {
        LinearLayout p = page();
        TextView t = Ui.big(this, "Ajustes", 30, Ui.TEXT);
        t.setPadding(0, dp(8), 0, 0);
        p.addView(t);

        p.addView(Ui.section(this, "Conexiones"));
        LinearLayout c1 = Ui.card(this);
        motoRowBox = new LinearLayout(this);
        motoRowBox.setOrientation(LinearLayout.VERTICAL);
        c1.addView(motoRowBox);
        c1.addView(Ui.divider(this));
        c1.addView(Ui.listRow(this, null, 0, "Cómo emparejar la moto", "Guía paso a paso (manual de la AK550)", null, 0, v -> showPairingGuide()));
        c1.addView(Ui.divider(this));
        c1.addView(Ui.listRow(this, null, 0, "Olvidar la moto elegida", null, null, 0, v -> new AlertDialog.Builder(this).setTitle("¿Olvidar la moto?")
                .setMessage("iBDoe dejará de conectarse a ella. Seguirá emparejada en los ajustes de Bluetooth de Android hasta que la quites allí.")
                .setPositiveButton("Olvidar", (d, w) -> run(NoodoeService::forgetDevice)).setNegativeButton("Cancelar", null).show()));
        c1.addView(Ui.divider(this));
        c1.addView(Ui.listRow(this, null, 0, "Desconectar la moto", null, null, 0, v -> run(NoodoeService::disconnect)));
        c1.addView(Ui.divider(this));
        c1.addView(obdUi.buildAdapterRow());
        p.addView(c1);

        p.addView(Ui.section(this, "Navegación"));
        LinearLayout c2 = Ui.card(this);
        voiceSwitch = Ui.switchRow(this, "Avisos por voz", true, (b, on) -> { if (service != null && service.isVoiceOn() != on) service.setVoiceOn(on); });
        c2.addView(voiceSwitch);
        c2.addView(Ui.divider(this));
        mapSwitch2 = Ui.switchRow(this, "Ver la navegación", prefs.getBoolean("phone_map", false), (b, on) -> setPhoneMap(on)); // in «Pantalla del móvil en marcha»
        highwaySwitch2 = Ui.switchRow(this, AVOID_MOTORWAYS, false, (b, on) -> setAvoid(on));
        c2.addView(highwaySwitch2);
        c2.addView(Ui.divider(this));
        tollSwitch2 = Ui.switchRow(this, AVOID_TOLLS, false, (b, on) -> setAvoidTolls(on));
        c2.addView(tollSwitch2);
        c2.addView(Ui.divider(this));
        c2.addView(Ui.listRow(this, Ui.I_CAMERA, Ui.MAGENTA, "Radares y tráfico", "Avisos de radares e incidencias", null, 0, v -> showRadars()));
        if (Build.VERSION.SDK_INT >= 31) { // before Android 12, a tapped map link already offers iBDoe
            c2.addView(Ui.divider(this));
            linksRowBox = new LinearLayout(this);
            linksRowBox.setOrientation(LinearLayout.VERTICAL);
            c2.addView(linksRowBox);
        }
        p.addView(c2);
        obdUi.buildSettings(p, mapSwitch2);

        p.addView(Ui.section(this, "Móvil"));
        LinearLayout c3 = Ui.card(this);
        LinearLayout maps = Ui.listRow(this, Ui.I_MAP, Ui.CYAN, "Mapas", "…", null, 0, v -> mapsUi.show());
        mapsValue = (TextView) ((LinearLayout) maps.getChildAt(1)).getChildAt(1);
        c3.addView(maps);
        c3.addView(Ui.divider(this));
        batteryRowBox = new LinearLayout(this);
        batteryRowBox.setOrientation(LinearLayout.VERTICAL);
        c3.addView(batteryRowBox);
        c3.addView(Ui.divider(this));
        c3.addView(Ui.listRow(this, Ui.I_SHARE, Ui.CYAN, "Compartir el registro", Contact.telegram() != null
                ? "La última navegación, por Telegram a @" + Contact.telegram() : "La última navegación y el final del log", null, 0, v -> shareNavLog()));
        p.addView(c3);

        p.addView(Ui.section(this, "Contacto"));
        LinearLayout c5 = Ui.card(this);
        String tg = Contact.telegram();
        c5.addView(Ui.listRow(this, Ui.I_SEND, Ui.CYAN, "Contacto", tg != null ? "Telegram @" + tg + " o correo" : "En la web de iBDoe", null, 0,
                v -> showContact()));
        c5.addView(Ui.divider(this));
        c5.addView(Ui.listRow(this, Ui.I_HEART, Ui.MAGENTA, "Donar", "Voluntario: la app es la misma para todos", null, 0, v -> showDonate()));
        p.addView(c5);

        LinearLayout c4 = Ui.card(this);
        c4.addView(Ui.listRow(this, Ui.I_FILE, Ui.CYAN, "Instrucciones de uso", "En la web de iBDoe", null, 0, v -> openWeb("instrucciones.html")));
        c4.addView(Ui.divider(this));
        c4.addView(Ui.listRow(this, Ui.I_FILE, Ui.CYAN, "Novedades de cada versión", "Tienes la " + BuildConfig.VERSION_NAME.replace("-dev", ""), null, 0,
                v -> openWeb("versiones.html")));
        c4.addView(Ui.divider(this));
        c4.addView(Ui.listRow(this, Ui.I_INFO, Ui.CYAN, "Privacidad y condiciones", "Qué hace la app con tus datos", null, 0, v -> showLegal()));
        c4.addView(Ui.divider(this));
        c4.addView(Ui.listRow(this, Ui.I_INFO, Ui.CYAN, "Acerca de y licencias", "iBDoe " + BuildConfig.VERSION_NAME, null, 0, v -> showAbout()));
        p.addView(c4, Ui.margins(Ui.matchWrap(), 0, dp(14), 0, 0));
        TextView foot = Ui.text(this, "Basada en OpenNoodoe (MIT) · Rutas: BRouter (MIT) · Mapas © colaboradores de OpenStreetMap (ODbL)", 11.5f, Ui.DIM, false);
        foot.setPadding(dp(4), dp(12), dp(4), 0);
        p.addView(foot);
        return p;
    }

    private void updateMapsInfo() {
        String t = mapsUi.summary();
        if (!t.contentEquals(mapsValue.getText())) mapsValue.setText(t);
    }

    /**
     * Whether a tapped Google Maps short link opens iBDoe (Android 12+: only if the rider allowed it in «Abrir de forma predeterminada»;
     * otherwise Android sends it to the browser). Null before Android 12 or when Android does not say.
     */
    private Boolean mapLinksOpenHere() {
        if (Build.VERSION.SDK_INT < 31) return null;
        try {
            android.content.pm.verify.domain.DomainVerificationManager m = getSystemService(android.content.pm.verify.domain.DomainVerificationManager.class);
            android.content.pm.verify.domain.DomainVerificationUserState st = m == null ? null : m.getDomainVerificationUserState(getPackageName());
            if (st == null) return null;
            Integer state = st.getHostToStateMap().get("maps.app.goo.gl");
            return st.isLinkHandlingAllowed() && state != null && state != android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE;
        } catch (RuntimeException | android.content.pm.PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private void askMapLinks() {
        boolean yes = Boolean.TRUE.equals(mapLinksOpenHere());
        String text = yes
                ? "Al tocar un enlace de Google Maps (en WhatsApp, Telegram o un correo) se abre iBDoe con ese destino.\n\nPara volver al navegador, en el ajuste de Android quita «maps.app.goo.gl» de los enlaces de iBDoe."
                : "Android abre los enlaces de Google Maps en el navegador, salvo que le digas que los abra iBDoe.\n\n"
                  + "En el ajuste que se abre: «Añadir enlaces» (o «Abrir enlaces compatibles») y marca maps.app.goo.gl y los demás de Google Maps.\n\n"
                  + "Sin hacerlo, siempre puedes mantener pulsado el mensaje y usar Compartir → iBDoe, o copiar el enlace y abrir iBDoe.";
        new AlertDialog.Builder(this).setTitle("Enlaces de Google Maps").setMessage(text)
                .setPositiveButton("Abrir el ajuste", (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:" + getPackageName())));
                    } catch (RuntimeException e) {
                        openAppDetails();
                    }
                })
                .setNegativeButton("Cerrar", null).show();
    }

    /** The web of iBDoe: instructions, privacy policy, terms of use and licences. */
    static final String WEB = "https://ibdoe.ibarra.eu/";

    void openWeb(String page) { openLink(WEB + page); }

    void openLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException none) {
            Toast.makeText(this, "No hay navegador para abrir " + url, Toast.LENGTH_LONG).show();
        }
    }

    /** Telegram and e-mail of the author. A build without them (see Contact) shows the contact part of the web. */
    private void showContact() {
        String tg = Contact.telegram(), mail = Contact.email();
        if (tg == null && mail == null) { openWeb("#contacto"); return; }
        StringBuilder text = new StringBuilder("Para dudas, ideas o fallos. Si es un fallo, manda también el registro: Ajustes → Compartir el registro.\n");
        if (tg != null) text.append("\nTelegram: @").append(tg);
        if (mail != null) text.append("\nCorreo: ").append(mail);
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Contacto").setMessage(text);
        if (tg != null) b.setPositiveButton("Telegram", (d, w) -> openLink(Contact.telegramUrl(tg)));
        if (mail != null) b.setNeutralButton("Correo", (d, w) -> writeEmail(mail));
        b.setNegativeButton("Cerrar", null).show();
    }

    private void writeEmail(String mail) {
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + mail));
        i.putExtra(Intent.EXTRA_SUBJECT, "iBDoe " + BuildConfig.VERSION_NAME);
        try {
            startActivity(i);
        } catch (android.content.ActivityNotFoundException none) {
            Toast.makeText(this, "No hay app de correo. La dirección es " + mail, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Donations, always voluntary. PayPal's donate button costs the author a fee; money sent from PayPal to the account as
     * «Amigos y familiares» arrives whole (from the balance or a bank account), so the dialog says how and copies the address.
     */
    private void showDonate() {
        String pp = Contact.paypal();
        if (pp == null) { openWeb("condiciones.html#donar"); return; }
        boolean paypalApp = installed("com.paypal.android.p2pmobile");
        String text = "iBDoe es gratis, sin anuncios ni funciones de pago, y la app es la misma para todos. Si te sirve y quieres apoyar "
                + "el proyecto, se agradece.\n\n"
                + "Para que no se quede nada por el camino, desde la app o la web de PayPal: Enviar, este correo y «Amigos y familiares»:\n\n"
                + pp + "\n\n"   // on a line of its own: Android would break the address at its dot
                + "Con tu saldo de PayPal o tu cuenta bancaria llega entero; con tarjeta, PayPal te cobra la comisión a ti.\n\n"
                + "Con el botón de donar de PayPal (también con tarjeta y sin cuenta), PayPal se queda una comisión: de 5 €, unos 50 céntimos.";
        new AlertDialog.Builder(this).setTitle("Donar").setMessage(text)
                .setPositiveButton(paypalApp ? "Copiar y abrir PayPal" : "Copiar el correo", (d, w) -> copyForPaypal(pp, paypalApp))
                .setNeutralButton("Botón de donar", (d, w) -> openLink(Contact.donateUrl(pp)))
                .setNegativeButton("Cerrar", null).show();
    }

    private void copyForPaypal(String pp, boolean openPaypal) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("PayPal", pp));
            // our own copy: offerClipboard() must not read it back when the app comes to the front again
            android.content.ClipDescription desc = cm.getPrimaryClipDescription();
            if (Build.VERSION.SDK_INT >= 26 && desc != null) prefs.edit().putLong("clip_stamp", desc.getTimestamp()).apply();
            prefs.edit().putString("clip_seen", pp).apply();
        } catch (RuntimeException e) {
            Toast.makeText(this, "No se pudo copiar. La dirección es " + pp, Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "Correo copiado: en PayPal, Enviar y pégalo.", Toast.LENGTH_LONG).show();
        if (!openPaypal) return;
        Intent open = getPackageManager().getLaunchIntentForPackage("com.paypal.android.p2pmobile");
        if (open != null) {
            try { startActivity(open); } catch (android.content.ActivityNotFoundException ignored) { }
        }
    }

    private boolean installed(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException none) {
            return false;
        }
    }

    /** The first Telegram app installed (Contact.TELEGRAM_APPS), or null. */
    private String telegramApp() {
        for (String pkg : Contact.TELEGRAM_APPS) if (installed(pkg)) return pkg;
        return null;
    }

    private void showLegal() {
        String text = "iBDoe no tiene cuentas, ni publicidad, ni analítica. Lo que sabe de ti (dónde estás, tus rutas, los datos de tu moto) "
                + "se queda en el móvil, y solo sale si tú lo compartes.\n\n"
                + "Para funcionar descarga mapas (de ibdoe.ibarra.eu y, de respaldo, de brouter.de), las listas de radares e incidencias "
                + "de la DGT y, cerca de Granada, sus cortes de tráfico; y busca las direcciones que escribes en el buscador del móvil "
                + "(Google) o en Nominatim (OpenStreetMap). El detalle, en la política de privacidad.\n\n"
                + "Es una ayuda a la navegación en pruebas, gratis y sin garantía: las señales y las normas de tráfico mandan siempre.";
        new AlertDialog.Builder(this).setTitle("Privacidad y condiciones")
                .setMessage(text)
                .setPositiveButton("Política de privacidad", (d, w) -> openWeb("privacidad.html"))
                .setNeutralButton("Condiciones de uso", (d, w) -> openWeb("condiciones.html"))
                .setNegativeButton("Cerrar", null).show();
    }

    private void showAbout() {
        String text = "iBDoe " + BuildConfig.VERSION_NAME + "\n\nNavegación para la pantalla Noodoe de las motos Kymco, con el firmware de serie de la pantalla. "
                + "Gratis y de código abierto: github.com/Wajalot/iBDoe\n\n"
                + "Kymco y Noodoe son marcas de sus dueños. iBDoe no es una app oficial ni está respaldada por ellos.\n\n"
                + "Datos:\n"
                + "· Mapas, calles, rutas y límites © colaboradores de OpenStreetMap, licencia ODbL 1.0 (openstreetmap.org/copyright).\n"
                + "· Radares e incidencias: DGT, Punto de Acceso Nacional (nap.dgt.es).\n"
                + "· Cortes de Granada: movilidadgranada.com (Ayuntamiento de Granada).\n"
                + "· Búsqueda: geocodificador de Android y Nominatim (© OpenStreetMap, ODbL).\n\n"
                + "Software (licencia MIT):\n"
                + "· iBDoe: Copyright (c) 2026 Wajalot (iBDoe)\n"
                + "· OpenNoodoe: Copyright (c) 2026 Veritas Studio / SerialSniffyHeck3r\n"
                + "· BRouter 1.7.10: Copyright (c) 2019 BRouter contributors\n\n"
                + MIT_TEXT;
        new AlertDialog.Builder(this).setTitle("Acerca de iBDoe").setMessage(text)
                .setNeutralButton("Licencias en la web", (d, w) -> openWeb("licencias.html"))
                .setPositiveButton("Cerrar", null).show();
    }

    /** The permission notice of the MIT licence, which has to go with every copy of iBDoe, OpenNoodoe and BRouter. */
    private static final String MIT_TEXT = "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated "
            + "documentation files (the \"Software\"), to deal in the Software without restriction, including without limitation the rights to use, "
            + "copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is "
            + "furnished to do so, subject to the following conditions:\n\n"
            + "The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.\n\n"
            + "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF "
            + "MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR "
            + "ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH "
            + "THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.";

    // ================================================================ Radares y tráfico (3-dic)

    private View buildRadars() {
        LinearLayout p = page();
        TextView back = Ui.text(this, "‹  Volver", 15, Ui.CYAN, true);
        back.setPadding(0, dp(8), 0, dp(8));
        back.setOnClickListener(v -> closeRadars());
        p.addView(back);
        p.addView(Ui.big(this, "Radares y tráfico", 30, Ui.TEXT));
        TextView intro = Ui.text(this, "Avisos por voz y en el mapa del móvil mientras navegas. Con la moto, además, su pantalla pinta la cámara, los metros "
                + "y el límite de velocidad en la página 1.", 14, Ui.MUTED, false);
        intro.setPadding(0, dp(8), 0, 0);
        p.addView(intro);

        p.addView(Ui.section(this, "Radares"));
        LinearLayout c1 = Ui.card(this);
        radarDataText = Ui.text(this, "", 13, Ui.TEXT, false);
        radarDataText.setPadding(dp(14), dp(12), dp(14), dp(8));
        c1.addView(radarDataText);
        c1.addView(Ui.divider(this));
        radarSwitch = Ui.switchRow(this, "Avisar de radares", true, (b, on) -> { if (service != null && service.isRadarOn() != on) service.setRadarOn(on); });
        c1.addView(radarSwitch);
        c1.addView(Ui.divider(this));
        sectionSwitch = Ui.switchRow(this, "Tramos de velocidad media", true, (b, on) -> { if (service != null && service.isRadarSections() != on) service.setRadarSections(on); });
        c1.addView(sectionSwitch);
        c1.addView(Ui.divider(this));
        LinearLayout alert = Ui.listRow(this, Ui.I_VOICE, Ui.CYAN, "Avisar con antelación", "Toca para cambiar: 300, 500 o 1.000 m", "500 m", Ui.CYAN, v -> {
            if (service == null) return;
            int m = service.radarAlertMetres();
            service.setRadarAlertMetres(m == 300 ? 500 : m == 500 ? 1000 : 300);
            refresh();
        });
        alertValue = findRight(alert);
        c1.addView(alert);
        c1.addView(Ui.divider(this));
        radarListText = Ui.text(this, "", 13, Ui.MUTED, false);
        radarListText.setPadding(dp(14), dp(10), dp(14), dp(4));
        c1.addView(radarListText);
        Button check = Ui.button(this, "Comprobar ahora", Ui.I_CLOCK, Ui.SECONDARY, v -> { if (service != null) { service.refreshRadarList(true); refresh(); } });
        c1.addView(check, Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)), dp(14), dp(6), dp(14), dp(12)));
        p.addView(c1);

        p.addView(Ui.section(this, "Tráfico"));
        LinearLayout c2 = Ui.card(this);
        TextView src2 = Ui.text(this, "Incidencias de la DGT en directo (obras, cortes, accidentes, niebla…), toda España salvo Cataluña y País Vasco. "
                + "Se descargan con los datos del móvil (unos 120 KB comprimidos) al preparar una ruta y cada 5 minutos mientras navegas. Se avisa a 2 km y a 300 m.", 13, Ui.TEXT, false);
        src2.setPadding(dp(14), dp(12), dp(14), dp(8));
        c2.addView(src2);
        c2.addView(Ui.divider(this));
        trafficSwitch = Ui.switchRow(this, "Incidencias en mi ruta", true, (b, on) -> { if (service != null && service.isTrafficOn() != on) service.setTrafficOn(on); });
        c2.addView(trafficSwitch);
        c2.addView(Ui.divider(this));
        trafficInfoText = Ui.text(this, "", 13, Ui.MUTED, false);
        trafficInfoText.setPadding(dp(14), dp(10), dp(14), dp(4));
        c2.addView(trafficInfoText);
        Button now = Ui.button(this, "Descargar ahora", Ui.I_CLOCK, Ui.SECONDARY, v -> { if (service != null) { service.refreshTraffic(true); refresh(); } });
        c2.addView(now, Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)), dp(14), dp(6), dp(14), dp(12)));
        c2.addView(Ui.divider(this));
        c2.addView(disabled(Ui.switchRow(this, "Retenciones (necesita un servicio externo)", false, null)));
        p.addView(c2);

        p.addView(Ui.section(this, "Calles cortadas"));
        LinearLayout c3 = Ui.card(this);
        TextView src3 = Ui.text(this, "Las rutas esquivan las calles que marques como cortadas y los cortes totales de la web de movilidad del Ayuntamiento "
                + "de Granada; de sus cortes parciales, con horario o procesiones solo se avisa. Para marcar una calle, deja el dedo sobre ella en el mapa "
                + "del móvil (hace falta una ruta en pantalla). Tocando una señal de prohibido en el mapa se ve o se quita.", 13, Ui.TEXT, false);
        src3.setPadding(dp(14), dp(12), dp(14), dp(8));
        c3.addView(src3);
        c3.addView(Ui.divider(this));
        cityClosuresSwitch = Ui.switchRow(this, "Cortes de la web de Granada", true, (b, on) -> { if (service != null && service.isCityClosuresOn() != on) service.setCityClosuresOn(on); });
        c3.addView(cityClosuresSwitch);
        c3.addView(Ui.divider(this));
        cityInfoText = Ui.text(this, "", 13, Ui.MUTED, false);
        cityInfoText.setPadding(dp(14), dp(10), dp(14), dp(4));
        c3.addView(cityInfoText);
        Button now3 = Ui.button(this, "Descargar ahora", Ui.I_CLOCK, Ui.SECONDARY, v -> { if (service != null) { service.refreshCityClosures(0, 0, true); refresh(); } });
        c3.addView(now3, Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)), dp(14), dp(6), dp(14), dp(12)));
        c3.addView(Ui.divider(this));
        manualClosuresBox = new LinearLayout(this);
        manualClosuresBox.setOrientation(LinearLayout.VERTICAL);
        c3.addView(manualClosuresBox);
        p.addView(c3);
        TextView fine = Ui.text(this, "Ayuda, no garantía: la lista puede tener radares que ya no están y faltarle otros. La velocidad la marcan las señales.", 12.5f, Ui.DIM, false);
        fine.setPadding(dp(4), dp(10), dp(4), 0);
        p.addView(fine);
        return p;
    }

    /** The text on the right of a list row ("500 m"). */
    private static TextView findRight(LinearLayout row) {
        for (int i = row.getChildCount() - 1; i >= 0; i--) {
            View v = row.getChildAt(i);
            if (v instanceof TextView && !(v instanceof Button)) return (TextView) v;
        }
        return new TextView(row.getContext());
    }

    private static Switch disabled(Switch s) {
        s.setEnabled(false);
        s.setTextColor(Ui.DIM);
        return s;
    }

    // ================================================================ what the screen shows

    void refresh() {
        final NoodoeService s = service;
        if (s == null) return;
        final NoodoeService.NavSnap n = s.navSnapshot();
        final boolean moto = s.snapshot().connected;
        final boolean navigating = s.isNavigating();

        // chips: the GPS (is location on, and when the app uses it, is there a position?) and the bike
        if (!s.locationEnabledOnPhone()) Ui.setChip(this, gpsChip, "GPS apagado", null, Ui.RED, Ui.SURFACE);
        else if (s.gpsGood()) Ui.setChip(this, gpsChip, "GPS", null, Ui.GREEN, Ui.GREEN_DARK);
        else if (s.gpsSearching()) Ui.setChip(this, gpsChip, "GPS…", null, Ui.AMBER, Ui.SURFACE);
        else Ui.setChip(this, gpsChip, "GPS", null, Ui.MUTED, Ui.SURFACE);
        boolean chosen = s.hasChosenDevice(), usable = s.hasUsableDevice();
        if (moto) Ui.setChip(this, motoChip, "Moto", Ui.I_MOTO, Ui.GREEN, Ui.GREEN_DARK);
        else Ui.setChip(this, motoChip, !chosen ? "Elegir moto" : !usable ? "No emparejada" : "Conectar", Ui.I_MOTO, !usable ? Ui.AMBER : Ui.MUTED, Ui.SURFACE);
        paintTabs();

        // Navegar: which of the three views
        boolean hasRoute = n.phase != NoodoeService.NavPhase.IDLE || s.gpxName() != null;
        if (navigating) browsing = false;
        boolean showNav = navigating && n.phase != NoodoeService.NavPhase.IDLE;
        boolean showRoute = !showNav && hasRoute && !browsing && !navigating;
        idleBox.setVisibility(!showNav && !showRoute ? View.VISIBLE : View.GONE);
        routeBox.setVisibility(showRoute ? View.VISIBLE : View.GONE);
        navBox.setVisibility(showNav ? View.VISIBLE : View.GONE);
        preparedCard.setVisibility(browsing && hasRoute ? View.VISIBLE : View.GONE);
        if (browsing && hasRoute) preparedText.setText(s.gpxName() != null ? "Ruta preparada: " + s.gpxName() : "Hay una ruta preparada");

        if (showRoute) refreshRoute(s, n);
        mapsUi.refreshZone(tabIs(TAB_NAV) && !showNav && !showRoute);
        mapsUi.refresh();
        if (tabIs(TAB_SETTINGS)) updateMapsInfo();
        if (showNav) refreshNav(n);
        if (n.phase == NoodoeService.NavPhase.READY && s.gpxStoreFile() != null && !s.isGpxReversed() && !s.gpxStoreFile().equals(lastRecentGpx)) {
            lastRecentGpx = s.gpxStoreFile();
            addRecent(new Places.Place(Places.ROUTE, s.gpxName(), 0, 0, lastRecentGpx));
        }

        // the map: the route ready, or while navigating if the switch is on
        boolean ready = n.phase == NoodoeService.NavPhase.READY;
        boolean phoneNav = showNav && (n.phoneOnly || s.isPhoneOnlyNav()); // navigating with the phone only: the map is the screen, always on
        // the full screen: by itself when a navigation with the phone only starts; closed when the navigation it was opened for ends
        if (navigating && s.isPhoneOnlyNav() && !autoFullDone) { autoFullDone = true; enterFull(); }
        if (!navigating) {
            autoFullDone = false;
            if (full && fullForNav) exitFull();
        } else if (full) {
            fullForNav = true;
        }
        boolean showMap = n.route != null && (full || (showRoute && (ready || n.phase == NoodoeService.NavPhase.ROUTING || n.phase == NoodoeService.NavPhase.GPS_WAIT)) || (showNav && (mapSwitch.isChecked() || phoneNav)));
        if (showRoute) placeMap(routeBox, routeMsg);
        else if (showNav) placeMap(navBox, phoneNav ? incidentLine : (View) mapSwitch.getParent());
        ((View) mapSwitch.getParent()).setVisibility(phoneNav ? View.GONE : View.VISIBLE);
        mapFrame.setVisibility(showMap ? View.VISIBLE : View.GONE);
        if (full || obdUi.fullShown() || (navigating && (mapSwitch.isChecked() || phoneNav))) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean moved = panE != 0 || panN != 0 || rotation != 0;
        if (moved && navigating && SystemClock.elapsedRealtime() - lastMapTouch > 15_000) { // riding: back to where you are, heading up
            panE = 0; panN = 0; rotation = 0; moved = false;
        }
        centerButton.setVisibility(!full && showMap && (moved || zoom != 1.0) ? View.VISIBLE : View.GONE);
        if (full) refreshFull(s, n, navigating, moved);
        final PhoneMap.Frame frame = full ? fullFrame : null;
        if (showMap && (full ? frame != null : tab == TAB_NAV && !radarShown) && !rendering) {
            rendering = true;
            final double z = zoom, pe = panE, pn = panN, rot = rotation;
            final double[][] closed = s.closureMarks();
            worker.execute(() -> {
                Bitmap b;
                try { b = PhoneMap.render(n, z, pe, pn, rot, frame, closed); } catch (RuntimeException e) { b = null; }
                final Bitmap shown = b;
                runOnUiThread(() -> {
                    if (shown != null) mapView.setImageBitmap(shown);
                    rendering = false;
                    if (zoom != z || panE != pe || panN != pn || rotation != rot) refresh(); // the fingers moved meanwhile: draw the latest
                });
            });
        }

        // Grabar
        boolean rec = s.isRecording();
        recIdle.setVisibility(rec ? View.GONE : View.VISIBLE);
        recActive.setVisibility(rec ? View.VISIBLE : View.GONE);
        if (rec) {
            TrackRecorder t = s.recording();
            long ms = s.recordingMs();
            recTime.setText(String.format(Locale.US, "%d:%02d:%02d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60));
            if (t != null) {
                recDist.setText(km(t.metres() / 1000));
                recSpeed.setText(String.format(Locale.US, "%.0f km/h", t.lastSpeed() * 3.6));
                long mv = t.movingMs();
                recAvg.setText(mv < 30_000 ? "—" : String.format(Locale.US, "%.0f km/h", t.metres() / (mv / 1000.0) * 3.6));
                recPoints.setText(String.format(ES, "%,d", t.points()));
            }
            recGps.setText(!s.locationEnabledOnPhone() ? "La ubicación del móvil está apagada" : s.gpsGood() ? "GPS correcto" : "Esperando una posición GPS precisa…");
            recGps.setTextColor(s.gpsGood() ? Ui.GREEN : Ui.AMBER);
        }

        // Ajustes: the bike and the battery
        String mk = moto + "|" + chosen + "|" + usable + "|" + (chosen ? s.selectedDeviceName() : "") + "|" + navigating;
        if (!mk.equals(lastMotoKey)) {
            lastMotoKey = mk;
            motoRowBox.removeAllViews();
            String status = moto ? "Conectada" : !chosen ? "Sin elegir" : !usable ? "No emparejada" : "Sin conectar";
            String mn = chosen ? s.selectedDeviceName() : "";
            String detail = (mn.isEmpty() ? "" : "Pantalla: " + mn + " · ") + (!usable ? "Elegir" : moto ? "Cambiar" : "Conectar");
            motoRowBox.addView(Ui.listRow(this, Ui.I_MOTO, moto ? Ui.GREEN : Ui.CYAN, "Moto", detail, status, moto ? Ui.GREEN : !usable ? Ui.AMBER : Ui.MUTED, v -> motoButton()));
        }
        if (linksRowBox != null) {
            Boolean on = mapLinksOpenHere();
            String lk = String.valueOf(on);
            if (!lk.equals(lastLinksKey)) {
                lastLinksKey = lk;
                linksRowBox.removeAllViews();
                boolean yes = Boolean.TRUE.equals(on);
                linksRowBox.addView(Ui.listRow(this, Ui.I_PIN, yes ? Ui.GREEN : Ui.CYAN, "Enlaces de Google Maps",
                        yes ? "Al tocar uno (en WhatsApp, por ejemplo) se abre iBDoe" : "Al tocar uno se abre el navegador",
                        yes ? "iBDoe" : "Navegador", yes ? Ui.GREEN : Ui.MUTED, v -> askMapLinks()));
            }
        }
        String bk = String.valueOf(batteryFree());
        if (!bk.equals(lastBatteryKey)) {
            lastBatteryKey = bk;
            batteryRowBox.removeAllViews();
            boolean free = batteryFree();
            batteryRowBox.addView(Ui.listRow(this, Ui.I_BATTERY, free ? Ui.GREEN : Ui.AMBER, "Batería", free ? "Android no cortará la navegación" : "Puede cortar la navegación con el móvil en el bolsillo",
                    free ? "Sin restricciones" : "Restringida", free ? Ui.GREEN : Ui.AMBER, v -> askBatteryExemption(true)));
        }
        sync(highwaySwitch, s.isAvoidMotorways());
        sync(highwaySwitch2, s.isAvoidMotorways());
        sync(tollSwitch, s.isAvoidTolls());
        sync(tollSwitch2, s.isAvoidTolls());
        sync(voiceSwitch, s.isVoiceOn());
        sync(radarSwitch, s.isRadarOn());
        sync(sectionSwitch, s.isRadarSections());
        sync(trafficSwitch, s.isTrafficOn());
        sync(cityClosuresSwitch, s.isCityClosuresOn());
        if (radarShown) {
            alertValue.setText(s.radarAlertMetres() + " m");
            String ti = s.trafficInfo();
            if (!ti.equals(trafficInfoText.getText().toString())) trafficInfoText.setText(ti);
            String ci = s.cityClosuresInfo();
            if (!ci.equals(cityInfoText.getText().toString())) cityInfoText.setText(ci);
            List<Closures.Closure> mine = s.manualClosures();
            String key = Closures.format(mine);
            if (!key.equals(manualClosuresKey)) {
                manualClosuresKey = key;
                manualClosuresBox.removeAllViews();
                long now = System.currentTimeMillis();
                if (mine.isEmpty()) {
                    TextView none = Ui.text(this, "No has marcado ninguna calle.", 13, Ui.MUTED, false);
                    none.setPadding(dp(14), dp(12), dp(14), dp(12));
                    manualClosuresBox.addView(none);
                }
                for (final Closures.Closure c : mine) {
                    boolean on = c.activeAt(now);
                    manualClosuresBox.addView(Ui.listRow(this, Ui.I_NOENTRY, on ? Ui.RED : Ui.DIM, c.name.isEmpty() ? "Calle sin nombre" : c.name, closureLine(c),
                            on ? "" : "Caducado", Ui.DIM, v -> closureInfo(c)));
                }
            }
            int[] rc = s.radarCounts();
            String rd = String.format(ES, "%,d radares fijos y %,d tramos de velocidad media en la app: los de la DGT (toda España salvo Cataluña y "
                    + "País Vasco) y las cámaras de OpenStreetMap de Andalucía y Aragón, con su límite de velocidad cuando se conoce. "
                    + "No hay radares móviles ni los de las policías locales. Una vez al mes, al preparar una ruta, la app mira si la DGT ha "
                    + "cambiado su lista (unos 60 KB con los datos del móvil) y, si es así, la usa desde la ruta siguiente.", rc[0], rc[1]);
            if (!rd.equals(radarDataText.getText().toString())) radarDataText.setText(rd);
            String rl = s.radarListInfo();
            if (!rl.equals(radarListText.getText().toString())) radarListText.setText(rl);
        }

        obdUi.refresh(s);
        showQuestion(s.pendingQuestion());
    }

    private static void sync(Switch sw, boolean on) { if (sw.isChecked() != on) sw.setChecked(on); }

    private void refreshRoute(NoodoeService s, NoodoeService.NavSnap n) {
        String gpx = s.gpxName();
        boolean ready = n.phase == NoodoeService.NavPhase.READY;
        boolean error = n.phase == NoodoeService.NavPhase.ERROR;
        boolean needsMaps = error && n.missingMaps != null && !n.missingMaps.isEmpty(); // the card of MapsUi says it and offers them
        routeTitle.setText(ready ? "Ruta lista" : needsMaps ? "Falta un mapa" : error ? "No se pudo preparar" : "Preparando la ruta…");
        double[] d = n.dest != null ? n.dest : currentDestination();
        String name = gpx != null ? gpx : d == null ? "" : destName(d);
        routeSub.setText(gpx != null ? "Ruta GPX: " + gpx : name != null && !name.isEmpty() ? name : d != null ? String.format(Locale.US, "%.5f, %.5f", d[0], d[1]) : "");
        routeMsg.setText(n.message == null ? "" : n.message);
        routeMsg.setVisibility(needsMaps ? View.GONE : View.VISIBLE);
        routeMsg.setTextColor(error ? Ui.RED : ready ? Ui.MUTED : Ui.AMBER);
        statsCard.setVisibility(ready && n.route != null ? View.VISIBLE : View.GONE);
        if (ready && n.route != null) {
            statDist.setText(NavMap.formatDistance(n.route.total));
            statTime.setText("≈ " + duration(n.routeSeconds > 0 ? n.routeSeconds : NavMap.minutesLeft(n.route.total, 11) * 60L));
            statTurns.setText(String.valueOf(n.turns.length));
        }
        highwayCard.setVisibility(gpx == null ? View.VISIBLE : View.GONE);
        reverseButton.setVisibility(gpx != null && ready ? View.VISIBLE : View.GONE);
        reverseButton.setText(s.isGpxReversed() ? "Hacerla en su sentido" : "Hacerla al revés (de fin a inicio)");
        saveFavButton.setVisibility(gpx == null && d != null ? View.VISIBLE : View.GONE);
        sendButton.setEnabled(ready);
        phoneButton.setEnabled(ready);
        phoneButton.setAlpha(ready ? 1f : 0.5f);
        mapsUi.refreshRoute(n);
    }

    private void refreshNav(NoodoeService.NavSnap n) {
        String mode = n.modeText != null && !n.modeText.isEmpty() ? n.modeText : null;
        boolean phone = n.phoneOnly || (service != null && service.isPhoneOnlyNav());
        navTop.setText(phone ? "Navegando solo en el móvil (sin moto)" + (mode != null ? " · " + mode : "") : mode != null ? mode : "Navegando en la moto");
        if (!running(n)) { // still starting: the GPS, the route, the "Sí" on the display
            maneuverCard.setBackground(Ui.round(Ui.CYAN, 0, 0, dp(18)));
            turnIcon.setVisibility(View.GONE);
            lastTurnKey = "";
            turnDist.setTextColor(Ui.NIGHT);
            turnText.setTextColor(Ui.NIGHT);
            turnDist.setText("Un momento…");
            turnText.setText(n.message == null || n.message.isEmpty() ? "Preparando la navegación" : n.message);
            turnStreet.setVisibility(View.GONE);
            radarCard.setVisibility(View.GONE);
            incidentLine.setVisibility(View.GONE);
            namedLine.setVisibility(View.GONE);
            remainingV.setText(n.route != null ? NavMap.formatDistance(n.route.total) : "—");
            timeV.setText("—");
            arrivalV.setText("—");
            arrivedText.setVisibility(View.GONE);
            return;
        }
        radarCard.setVisibility(n.radarText != null ? View.VISIBLE : View.GONE);
        if (n.radarText != null) radarCardText.setText(n.radarText);
        incidentLine.setVisibility(n.incidentText != null ? View.VISIBLE : View.GONE);
        if (n.incidentText != null) incidentLine.setText("⚠ " + n.incidentText);
        boolean lost = n.lost;
        maneuverCard.setBackground(Ui.round(lost ? Ui.MAGENTA : Ui.CYAN, 0, 0, dp(18)));
        int fg = lost ? Color.WHITE : Ui.NIGHT;
        turnDist.setTextColor(fg);
        turnText.setTextColor(fg);
        turnStreet.setTextColor(fg);
        String key = lost ? "lost" : n.nextIcon + "/" + n.nextExit;
        if (!key.equals(lastTurnKey)) {
            lastTurnKey = key;
            turnIcon.setImageBitmap(lost ? null : NavMap.renderTurnIcon(n.nextIcon == 0 ? 34 : n.nextIcon, n.nextExit, dp(76), Ui.NIGHT));
            turnIcon.setVisibility(lost ? View.GONE : View.VISIBLE);
        }
        if (lost) {
            turnDist.setText(n.message != null && n.message.startsWith("Fuera") ? "Fuera de ruta" : "Recalculando…");
            turnText.setText(n.message == null ? "" : n.message);
        } else {
            turnDist.setText(n.nextMetres >= 0 ? NavMap.formatDistance(n.nextMetres) : "");
            turnText.setText(n.nextText == null ? "" : cap(n.nextText));
        }
        turnStreet.setText(n.street == null ? "" : n.street);
        turnStreet.setVisibility(n.street == null || n.street.isEmpty() ? View.GONE : View.VISIBLE);
        namedLine.setText(n.nextNamed != null ? "Próximo: " + n.nextNamed + " · " + NavMap.formatDistance(Math.max(0, n.nextNamedMetres)) : "");
        namedLine.setVisibility(n.nextNamed != null ? View.VISIBLE : View.GONE);
        remainingV.setText(NavMap.formatDistance(n.remaining));
        timeV.setText(duration(n.etaMin * 60L));
        arrivalV.setText(new SimpleDateFormat("HH:mm", ES).format(new Date(System.currentTimeMillis() + n.etaMin * 60_000L)));
        boolean arrived = n.phase == NoodoeService.NavPhase.ARRIVED;
        arrivedText.setText(arrived ? "Has llegado. Sigue abierta: si te alejas, recalcula. Pulsa «Terminar» cuando quieras." : "");
        arrivedText.setVisibility(arrived ? View.VISIBLE : View.GONE);
    }

    /** The navigation loop is running (not still waiting for the GPS, the route or the display). */
    private static boolean running(NoodoeService.NavSnap n) {
        return n.phase == NoodoeService.NavPhase.NAVIGATING || n.phase == NoodoeService.NavPhase.ARRIVED;
    }

    private static String km(double km) {
        return km < 10 ? String.format(ES, "%.1f km", km) : String.format(ES, "%.0f km", km);
    }

    static String duration(long seconds) {
        long m = Math.round(seconds / 60.0);
        return m < 60 ? m + " min" : String.format(Locale.US, "%d h %02d min", m / 60, m % 60);
    }

    /** For a ride on ordinary roads: all motorways, toll or not. */
    static final String AVOID_MOTORWAYS = "Evitar autovías y autopistas";
    /** To get somewhere by the autovía without ever paying: only the toll roads. */
    static final String AVOID_TOLLS = "Evitar peajes";

    private void setAvoid(boolean on) {
        if (service != null && service.isAvoidMotorways() != on) service.setAvoidMotorways(on);
    }

    private void setAvoidTolls(boolean on) {
        if (service != null && service.isAvoidTolls() != on) service.setAvoidTolls(on);
    }

    private void setPhoneMap(boolean on) {
        prefs.edit().putBoolean("phone_map", on).apply();
        sync(mapSwitch, on);
        sync(mapSwitch2, on);
        refresh();
    }

    /**
     * Two fingers turning: the map turns with them. A pinch also moves the fingers a little around each other, so the map only starts
     * to turn once they have turned 12 degrees in that gesture; from then on it follows them exactly.
     */
    private void twist(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (ev.getPointerCount() < 2 || action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            twistLast = Double.NaN;
            twistSum = 0;
            twisting = false;
            return;
        }
        double angle = Math.toDegrees(Math.atan2(ev.getY(1) - ev.getY(0), ev.getX(1) - ev.getX(0)));
        if (!Double.isNaN(twistLast)) {
            double d = angle - twistLast;
            if (d > 180) d -= 360;
            if (d < -180) d += 360;
            twistSum += d;
            if (!twisting && Math.abs(twistSum) >= 12) {
                twisting = true;
                d = twistSum; // catch up with what the fingers already turned
            }
            if (twisting) {
                // the fingers turn clockwise on the screen -> the map turns clockwise -> the direction at the top moves to the left
                rotation = PhoneMap.normalize(rotation - d);
                refresh();
            }
        }
        twistLast = angle;
    }

    /** A finger dragged the map by (dx, dy) screen pixels: move the view so the map follows the finger. */
    private void dragMap(float dx, float dy) {
        NoodoeService s = service;
        if (s == null || mapView.getWidth() == 0) return;
        PhoneMap.Frame f = full ? fullFrame : null;
        NavMap.View v = PhoneMap.view(s.navSnapshot(), zoom, panE, panN, rotation, f);
        if (v == null) return;
        double toPicture = (double) (f != null ? f.w : NavMap.SIZE) / mapView.getWidth(); // picture pixels per screen pixel
        double[] m = PhoneMap.dragToMetres(v, dx * toPicture, dy * toPicture);
        panE += m[0];
        panN += m[1];
        refresh();
    }

    // ================================================================ closed streets (4-dic)

    /** A finger held on the map: a closed street there is shown (or removed); on a street with none, he is asked which way it is closed. */
    private void markClosureAt(float x, float y) {
        NoodoeService s = service;
        if (s == null || mapView.getWidth() == 0) return;
        NoodoeService.NavSnap n = s.navSnapshot();
        NavMap.View v = PhoneMap.view(n, zoom, panE, panN, rotation, full ? fullFrame : null);
        if (v == null) return;
        // the picture is fitted and centred in the view
        float k = Math.min((float) mapView.getWidth() / v.w, (float) mapView.getHeight() / v.h);
        double px = (x - (mapView.getWidth() - v.w * k) / 2) / k, py = (y - (mapView.getHeight() - v.h * k) / 2) / k;
        double[] m = v.toMetres(px, py);
        double reach = Math.max(15, 30 * v.mpp); // a fingertip is about 30 pixels of the picture
        double[] ll = NoodoeService.latLonOf(m[0], m[1]);
        Closures.Closure near = Closures.nearest(s.activeClosures(), ll[0], ll[1], reach);
        mapView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        if (near != null) { closureInfo(near); return; }
        double[] road = n.roads == null ? null : n.roads.nearest(m[0], m[1], reach);
        if (road == null) { Toast.makeText(this, "Deja el dedo sobre una calle para marcarla como cortada.", Toast.LENGTH_LONG).show(); return; }
        askClosure(n, road, v.heading);
    }

    private static final String[] CLOSURE_FOR = {"Hasta que la quite", "1 semana", "1 mes", "3 meses"};
    private static final long[] CLOSURE_MS = {0, 7 * 86_400_000L, 30 * 86_400_000L, 91 * 86_400_000L};

    /** "Which way is it closed?": the street with a blue and a magenta arrow, a button for each, both, and for how long. */
    private void askClosure(NoodoeService.NavSnap n, final double[] road, double viewHeading) {
        final String street = n.roads.name[(int) road[3]];
        final double[] ll = NoodoeService.latLonOf(road[0], road[1]);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(6), dp(18), dp(4));
        ImageView pic = new ImageView(this);
        pic.setAdjustViewBounds(true);
        pic.setImageBitmap(PhoneMap.closurePreview(n.route, n.roads, road[0], road[1], road[2], viewHeading, 480, 300));
        box.addView(pic, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView q = Ui.text(this, "¿En qué sentido está cortada?", 15, Ui.TEXT, true);
        q.setPadding(0, dp(10), 0, dp(6));
        box.addView(q);
        final android.widget.RadioGroup howLong = new android.widget.RadioGroup(this);
        final AlertDialog[] dialog = new AlertDialog[1];
        View.OnClickListener choose = b -> {
            int which = (int) b.getTag();
            double bearing = which == 0 ? road[2] : which == 1 ? (road[2] + 180) % 360 : -1;
            int sel = howLong.indexOfChild(howLong.findViewById(howLong.getCheckedRadioButtonId()));
            long until = sel <= 0 ? 0 : System.currentTimeMillis() + CLOSURE_MS[sel];
            if (service != null) service.addClosure(ll[0], ll[1], bearing, street, until);
            Toast.makeText(this, (street != null ? street : "Calle") + ": cortada" + (bearing < 0 ? " en los dos sentidos" : " " + Closures.towards(bearing))
                    + ". Las rutas la esquivan.", Toast.LENGTH_LONG).show();
            if (dialog[0] != null) dialog[0].dismiss();
            manualClosuresKey = null;
            refresh();
        };
        String[] labels = {"Cortada en el sentido azul", "Cortada en el sentido magenta", "Cortada en los dos sentidos"};
        int[] kinds = {Ui.PRIMARY, Ui.DANGER, Ui.SECONDARY};
        for (int i = 0; i < 3; i++) {
            Button b = Ui.button(this, labels[i], i == 2 ? Ui.I_NOENTRY : null, kinds[i], choose);
            b.setTag(i);
            box.addView(b, Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)), 0, dp(4), 0, dp(4)));
        }
        TextView t2 = Ui.text(this, "¿Hasta cuándo?", 14, Ui.MUTED, true);
        t2.setPadding(0, dp(10), 0, 0);
        box.addView(t2);
        for (int i = 0; i < CLOSURE_FOR.length; i++) {
            android.widget.RadioButton r = new android.widget.RadioButton(this);
            r.setText(CLOSURE_FOR[i]);
            r.setTextColor(Ui.TEXT);
            r.setId(View.generateViewId());
            howLong.addView(r);
            if (i == 0) howLong.check(r.getId());
        }
        box.addView(howLong);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        dialog[0] = new AlertDialog.Builder(this).setTitle(street != null ? street : "Calle sin nombre en el mapa").setView(sv)
                .setNegativeButton("Cancelar", null).show();
    }

    /** "Cortada hacia el norte · hasta el 11/12/2026" for the list and the dialog. */
    private static String closureLine(Closures.Closure c) {
        java.text.SimpleDateFormat d = new java.text.SimpleDateFormat("d/MM/yyyy", ES);
        return "Cortada " + (c.oneWay() ? Closures.towards(c.bearing) : "en los dos sentidos")
                + (c.until == 0 ? " · hasta que la quites" : " · hasta el " + d.format(new java.util.Date(c.until - 1)));
    }

    /** A closed street touched on the map or in the list: by hand, it can be removed; from the city, what the city says. */
    private void closureInfo(final Closures.Closure c) {
        if (c.source == Closures.MANUAL) {
            new AlertDialog.Builder(this).setTitle(c.name.isEmpty() ? "Calle cortada" : c.name)
                    .setMessage(closureLine(c) + ".\nLa marcaste tú: las rutas la esquivan" + (c.oneWay() ? " en ese sentido." : "."))
                    .setPositiveButton("Quitar el corte", (d, w) -> { if (service != null) service.removeClosure(c.id); manualClosuresKey = null; refresh(); })
                    .setNegativeButton("Cerrar", null).show();
            return;
        }
        java.text.SimpleDateFormat d = new java.text.SimpleDateFormat("d/MM/yyyy", ES);
        String when = (c.from > 0 ? "Del " + d.format(new java.util.Date(c.from)) + " al " : "Hasta el ") + d.format(new java.util.Date(c.until - 1)) + ".";
        String what = c.avoid ? "Corte total: las rutas lo esquivan." : "Corte " + (c.kind.equals("procesion") ? "por una procesión" : c.kind) + ": solo se avisa; la ruta puede pasar.";
        final String id = GranadaClosures.cityId(c.id);
        new AlertDialog.Builder(this).setTitle(c.name)
                .setMessage(what + "\n" + when + "\nDe la web de movilidad del Ayuntamiento de Granada.")
                .setPositiveButton("Ver en su web", (dd, w) -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GranadaClosures.detailUrl(id)))); }
                    catch (RuntimeException e) { Toast.makeText(this, "No hay navegador para abrirla.", Toast.LENGTH_LONG).show(); }
                })
                .setNegativeButton("Cerrar", null).show();
    }

    private void recenterMap() {
        zoom = 1.0;
        panE = 0;
        panN = 0;
        rotation = 0;
        refresh();
    }

    private static String cap(String t) { return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1); }

    // ================================================================ destination

    private double[] currentDestination() {
        NoodoeService s = service;
        if (s == null) return null;
        double[] d = s.navSnapshot().dest;
        return d != null ? d : Destination.parse(s.liveDestinationText());
    }

    private void acceptDestination(String text) {
        if (service == null) { Toast.makeText(this, "Esperando al servicio…", Toast.LENGTH_SHORT).show(); return; }
        if (service.isNavigating()) { Toast.makeText(this, "Termina antes la navegación.", Toast.LENGTH_LONG).show(); return; }
        final String t = text == null ? "" : text.trim();
        double[] d = Destination.parseLoose(t);
        if (d != null) { useDestination(d, null); return; }
        final String link = Destination.linkIn(t);
        if (link == null) { searchPlaces(t); return; } // a name or an address: search it
        String lower = link.toLowerCase(Locale.ROOT);
        if (!(lower.contains("google.") || lower.contains("goo.gl") || lower.contains("maps.app"))) {
            Toast.makeText(this, "Solo sé leer enlaces de Google Maps.", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "Abriendo el enlace…", Toast.LENGTH_SHORT).show();
        final Context app = getApplicationContext();
        new Thread(() -> {
            Destination.Resolved r = Destination.resolveLink(link);
            if (r.coords != null) {
                log("DEST link -> coordinates (" + r.trace + ")");
                runOnUiThread(() -> useDestination(r.coords, null));
                return;
            }
            if (r.placeText == null) {
                log("DEST link without coordinates nor address (" + r.trace + ")"); // never the link: it can be someone's home
                runOnUiThread(() -> {
                    if (r.networkFailed) {
                        new AlertDialog.Builder(this).setTitle("No he podido abrir el enlace")
                                .setMessage("Google no ha contestado (" + Destination.ATTEMPTS + " intentos). Suele ser la cobertura: prueba otra vez en un momento.")
                                .setPositiveButton("Probar otra vez", (dlg, w) -> acceptDestination(t))
                                .setNegativeButton("Cerrar", null).show();
                    } else {
                        Toast.makeText(this, "Ese enlace no trae ni coordenadas ni dirección. Prueba a buscar el sitio por su nombre.", Toast.LENGTH_LONG).show();
                    }
                });
                return;
            }
            List<PlaceSearch.Place> found = PlaceSearch.searchAddress(app, r.placeText, 5);
            log("DEST link (" + r.trace + ") address search: " + found.size() + " results" + (found.isEmpty() ? "" : (found.get(0).osm ? " (OpenStreetMap)" : " (Google)")) + describe(found));
            runOnUiThread(() -> {
                if (found.isEmpty()) {
                    Toast.makeText(this, "No encuentro esa dirección. Busca el sitio por su nombre o comparte una chincheta del mapa.", Toast.LENGTH_LONG).show();
                    return;
                }
                String name = r.placeText.split(",")[0].trim();
                PlaceSearch.Place p = found.get(0);
                useDestination(new double[]{p.lat, p.lon}, name);
                Toast.makeText(this, "Destino por su dirección" + (p.osm ? " (OpenStreetMap, precisión de calle)" : "") + ": " + p.detail, Toast.LENGTH_LONG).show();
            });
        }, "link-resolve").start();
    }

    /** Search by name or address and let the rider choose. */
    private void searchPlaces(final String query) {
        if (query.length() < 3) {
            Toast.makeText(this, "Escribe una dirección o un sitio (por ejemplo «Gran Vía de Colón 1, Granada»), o pega un enlace.", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "Buscando «" + query + "»…", Toast.LENGTH_SHORT).show();
        final Context app = getApplicationContext();
        new Thread(() -> {
            List<PlaceSearch.Place> found = PlaceSearch.search(app, query, 8);
            log("DEST search: " + found.size() + " results" + (found.isEmpty() ? "" : (found.get(0).osm ? " (OpenStreetMap)" : " (Google)")) + describe(found));
            runOnUiThread(() -> {
                if (found.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle("No encuentro «" + query + "»")
                            .setMessage("El buscador encuentra direcciones (calle, número y pueblo) y lugares conocidos, pero no siempre negocios por su nombre.\n\n"
                                    + "Para un negocio: búscalo en Google Maps y pulsa Compartir → iBDoe. La app saca su dirección del enlace.")
                            .setPositiveButton("Vale", null).show();
                    return;
                }
                String[] items = new String[found.size()];
                boolean anyOsm = false;
                for (int i = 0; i < items.length; i++) {
                    PlaceSearch.Place p = found.get(i);
                    anyOsm |= p.osm;
                    items[i] = p.title + (p.detail.isEmpty() || p.detail.equals(p.title) ? "" : "\n" + p.detail);
                }
                new AlertDialog.Builder(this).setTitle(anyOsm ? "Elige el destino (© OpenStreetMap)" : "Elige el destino")
                        .setItems(items, (dlg, which) -> {
                            PlaceSearch.Place p = found.get(which);
                            useDestination(new double[]{p.lat, p.lon}, p.title);
                        })
                        .setNegativeButton("Cancelar", null).show();
            });
        }, "place-search").start();
    }

    private static String describe(List<PlaceSearch.Place> found) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(3, found.size()); i++) {
            PlaceSearch.Place p = found.get(i);
            b.append(String.format(Locale.US, " | %s @ %.5f,%.5f (%s)", p.title, p.lat, p.lon, p.detail));
        }
        return b.toString();
    }

    private void log(String line) {
        NoodoeService s = service;
        if (s != null) s.markEvent(line);
    }

    private void useDestination(double[] d, String name) {
        zoom = 1.0;
        panE = 0;
        panN = 0;
        rotation = 0;
        browsing = false;
        prefs.edit().putString("dest_name", name == null ? "" : name).putString("dest_name_at", d[0] + "," + d[1]).apply();
        destInput.setText("");
        hideKeyboard();
        run(s -> s.setLiveDestination(d[0], d[1]));
        addRecent(new Places.Place(Places.DEST, name == null ? "" : name, d[0], d[1], null));
        showTab(TAB_NAV);
    }

    private void addRecent(Places.Place p) {
        prefs.edit().putString("recents", Places.encode(Places.addRecent(Places.decode(prefs.getString("recents", "")), p, 12))).apply();
        rebuildLists();
    }

    private void hideKeyboard() {
        android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(destInput.getWindowToken(), 0);
        destInput.clearFocus();
    }

    /** The name chosen for the destination, if it is the one at these coordinates. */
    private String destName(double[] d) {
        String at = prefs.getString("dest_name_at", "");
        String name = prefs.getString("dest_name", "");
        return !name.isEmpty() && at.equals(d[0] + "," + d[1]) ? name : null;
    }

    private boolean batteryAsked;

    /** Whether Android already lets the app run without battery restrictions (it will not put it to sleep in a pocket). */
    private boolean batteryFree() {
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    /**
     * Asks to leave iBDoe without battery restrictions: with the phone in a pocket Android (and realme even more) can stop an app in the
     * background in the middle of a route. At start it asks once per launch, only if it is still restricted; from the settings always.
     */
    void askBatteryExemption(boolean fromMenu) {
        if (batteryFree()) {
            if (fromMenu) {
                new AlertDialog.Builder(this).setTitle("Batería: ya está bien")
                        .setMessage("Android ya deja a iBDoe funcionar sin restricciones de batería.\n\nSi aun así el móvil cortara la navegación, en realme revisa también "
                                + "la ficha de la app → Uso de batería: que permita la actividad en segundo plano.")
                        .setPositiveButton("Abrir la ficha de la app", (d, w) -> openAppDetails())
                        .setNegativeButton("Cerrar", null).show();
            }
            return;
        }
        if (!fromMenu && (batteryAsked || (service != null && service.isNavigating()))) return;
        batteryAsked = true;
        new AlertDialog.Builder(this).setTitle("Que el móvil no corte la navegación")
                .setMessage("Con el móvil en el bolsillo, Android puede dormir las apps que van por detrás para ahorrar batería, y la navegación (o la grabación) se cortaría a mitad de ruta.\n\n"
                        + "Pulsa «Permitir» y, en el aviso del sistema, acepta que iBDoe funcione sin restricciones de batería.")
                .setPositiveButton("Permitir", (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                android.net.Uri.parse("package:" + getPackageName())));
                    } catch (RuntimeException e) {
                        openAppDetails();
                    }
                })
                .setNeutralButton("Ficha de la app", (d, w) -> openAppDetails())
                .setNegativeButton("Ahora no", null).show();
    }

    private void openAppDetails() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            Toast.makeText(this, "Abre Ajustes → Aplicaciones → iBDoe → Batería.", Toast.LENGTH_LONG).show();
        }
    }

    /** "Limpiar": the destination or GPX route goes away, with its map and what was saved, to start from scratch. */
    private void clearDestination() {
        if (service == null) return;
        if (!service.clearDestination()) {
            Toast.makeText(this, "Hay una navegación en marcha: termínala antes.", Toast.LENGTH_LONG).show();
            return;
        }
        destInput.setText("");
        prefs.edit().remove("dest_name").remove("dest_name_at").apply();
        zoom = 1.0; panE = 0; panN = 0; rotation = 0;
        browsing = false;
        mapView.setImageDrawable(null);
        refresh();
        Toast.makeText(this, "Destino y ruta borrados.", Toast.LENGTH_SHORT).show();
    }

    private void pasteFromClipboard() {
        String text = clipboardText();
        if (text == null) { Toast.makeText(this, "No hay nada copiado.", Toast.LENGTH_SHORT).show(); return; }
        destInput.setText(text);
        acceptDestination(text);
    }

    private String clipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm == null ? null : cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            return cs == null ? null : cs.toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** If what is copied looks like a place, ask once whether to use it. */
    private void offerClipboard() {
        if (service == null || service.isNavigating()) return;
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return;
            android.content.ClipDescription desc = cm.getPrimaryClipDescription();
            if (desc == null || !(desc.hasMimeType("text/*"))) return;
            if (Build.VERSION.SDK_INT >= 26) {
                long stamp = desc.getTimestamp();
                if (stamp == prefs.getLong("clip_stamp", -1)) return; // the same copy as last time: do not read it again
                prefs.edit().putLong("clip_stamp", stamp).apply();
            }
        } catch (RuntimeException e) {
            return;
        }
        String text = clipboardText();
        if (text == null || text.equals(prefs.getString("clip_seen", ""))) return;
        boolean looks = Destination.parseLoose(text) != null || Destination.shortLinkIn(text) != null
                || (Destination.linkIn(text) != null && Destination.linkIn(text).toLowerCase(Locale.ROOT).contains("google."));
        if (!looks) return;
        prefs.edit().putString("clip_seen", text).apply();
        final String shown = text.length() > 140 ? text.substring(0, 140) + "…" : text;
        new AlertDialog.Builder(this).setTitle("¿Usar este destino?").setMessage(shown)
                .setPositiveButton("Sí, usarlo", (d, w) -> acceptDestination(text))
                .setNegativeButton("No", null).show();
    }

    /** A place shared from another app ("Compartir" or a map link opened with iBDoe). */
    private void handleSharedDestination(Intent intent) {
        if (intent == null || destInput == null) return;
        android.net.Uri stream = null;
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            // several files (Telegram lets you share many at once): the first one that looks like a route
            java.util.ArrayList<android.net.Uri> many = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null && !many.isEmpty()) {
                stream = many.get(0);
                for (android.net.Uri u : many) {
                    String last = u.getLastPathSegment();
                    if (last != null && last.toLowerCase(Locale.ROOT).endsWith(".gpx")) { stream = u; break; }
                }
                if (many.size() > 1) Toast.makeText(this, "Me has pasado " + many.size() + " archivos: cargo una ruta (la primera GPX).", Toast.LENGTH_LONG).show();
            }
        } else {
            Object one = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (one instanceof android.net.Uri) stream = (android.net.Uri) one;
        }
        android.net.Uri data = intent.getData();
        android.net.Uri file = stream != null ? stream : (data != null && ("content".equals(data.getScheme()) || "file".equals(data.getScheme())) ? data : null);
        if (file != null) { // a file shared or opened with iBDoe: a GPX route
            intent.removeExtra(Intent.EXTRA_STREAM);
            intent.setData(null);
            loadGpxFrom(file);
            return;
        }
        String text = intent.getDataString();
        if (text == null) text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) return;
        intent.setData(null);
        intent.removeExtra(Intent.EXTRA_TEXT);
        showTab(TAB_NAV);
        acceptDestination(text);
    }

    private static final int PICK_GPX = 7;

    private void openGpxFile() {
        if (service != null && service.isNavigating()) { Toast.makeText(this, "Termina antes la navegación.", Toast.LENGTH_LONG).show(); return; }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*"); // GPX files come with many types (application/gpx+xml, octet-stream, text/xml...)
        try {
            startActivityForResult(pick, PICK_GPX);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No puedo abrir el selector de archivos.", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_GPX && resultCode == RESULT_OK && data != null && data.getData() != null) loadGpxFrom(data.getData());
    }

    /** Reads a GPX from a content (or file) address and gives it to the service, which plans it (and keeps a copy in Rutas). */
    private void loadGpxFrom(final android.net.Uri uri) {
        if (service == null) { Toast.makeText(this, "Esperando al servicio…", Toast.LENGTH_SHORT).show(); return; }
        if (service.isNavigating()) { Toast.makeText(this, "Termina antes la navegación para cargar otra ruta.", Toast.LENGTH_LONG).show(); return; }
        Toast.makeText(this, "Leyendo la ruta…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String name = uri.getLastPathSegment();
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("sin datos");
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 30 * 1024 * 1024) throw new java.io.IOException("el archivo es demasiado grande");
                }
                final String xml = new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                runOnUiThread(() -> {
                    if (!xml.contains("<gpx") && !xml.contains("<trkpt") && !xml.contains("<rtept")) {
                        Toast.makeText(this, "Ese archivo no es una ruta GPX.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    zoom = 1.0; panE = 0; panN = 0; rotation = 0;
                    browsing = false;
                    showTab(TAB_NAV);
                    run(s -> s.loadGpx(xml, name));
                });
            } catch (java.io.IOException | RuntimeException e) {
                runOnUiThread(() -> Toast.makeText(this, "No he podido leer el archivo: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "gpx-read").start();
    }

    private int shownQuestion = -1;

    /** A question of the navigation (start, back to the route...) as a dialog; answering it tells the service. */
    private void showQuestion(final NoodoeService.Question q) {
        if (q == null || q.id == shownQuestion) return;
        shownQuestion = q.id;
        new AlertDialog.Builder(this).setTitle(q.title).setMessage(q.text).setCancelable(false)
                .setPositiveButton(q.yes, (d, w) -> run(s -> s.answerQuestion(q.id, true)))
                .setNegativeButton(q.no, (d, w) -> run(s -> s.answerQuestion(q.id, false)))
                .show();
    }

    // ================================================================ the two actions

    private void sendToBike() {
        if (service == null) return;
        final String why = service.startNavigation();
        if (why == null) return;
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("No se puede enviar todavía").setMessage(why);
        if (why.startsWith("Conecta primero la moto")) {
            b.setPositiveButton("Conectar ahora", (d, w) -> run(NoodoeService::connectSaved)).setNegativeButton("Cerrar", null)
                    .setNeutralButton("Solo con el móvil", (d, w) -> phoneOnly());
        } else {
            b.setPositiveButton("Vale", null);
        }
        b.show();
    }

    /** "Navegar solo con el móvil (sin moto)": map, voice, cameras and traffic on the phone; nothing goes to the display. */
    private void phoneOnly() {
        if (service == null) return;
        final String why = service.startPhoneNavigation();
        if (why == null) return;
        new AlertDialog.Builder(this).setTitle("No se puede navegar todavía").setMessage(why).setPositiveButton("Vale", null).show();
    }

    private void confirmEnd() {
        new AlertDialog.Builder(this).setTitle("¿Terminar la navegación?")
                .setPositiveButton("Terminar", (d, w) -> run(NoodoeService::stopNavigation))
                .setNegativeButton("Seguir", null).show();
    }

    // ================================================================ small things

    private void shareNavLog() {
        Toast.makeText(this, "Preparando el registro…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File zip = LogShareProvider.createNavExport(getApplicationContext());
                runOnUiThread(() -> {
                    if (zip == null) { Toast.makeText(this, "Aún no hay registros.", Toast.LENGTH_LONG).show(); return; }
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("application/zip");
                    send.putExtra(Intent.EXTRA_STREAM, LogShareProvider.uriFor(this, zip));
                    send.putExtra(Intent.EXTRA_SUBJECT, zip.getName());
                    send.putExtra(Intent.EXTRA_TEXT, "Registro de iBDoe " + BuildConfig.VERSION_NAME);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    // By default, to the author by Telegram. Android lets no app pick the chat inside Telegram: Telegram opens
                    // its own list with the file, and the dialog says which chat to choose.
                    String tg = Contact.telegram(), app = tg == null ? null : telegramApp();
                    if (app == null) { startActivity(Intent.createChooser(send, "Compartir registro")); return; }
                    new AlertDialog.Builder(this).setTitle("Compartir el registro")
                            .setMessage("Se abre Telegram con el registro: elige el chat de @" + tg + " (si no sale en la lista, búscalo arriba) "
                                    + "y envíalo, con dos líneas de lo que pasó y a qué hora.\n\n"
                                    + "Lleva las posiciones de tu última navegación: mándalo solo si te parece bien.")
                            .setPositiveButton("Telegram", (d, w) -> {
                                Intent viaTelegram = new Intent(send).setPackage(app);
                                try {
                                    startActivity(viaTelegram);
                                } catch (android.content.ActivityNotFoundException gone) {
                                    startActivity(Intent.createChooser(send, "Compartir registro"));
                                }
                            })
                            .setNeutralButton("Otra app", (d, w) -> startActivity(Intent.createChooser(send, "Compartir registro")))
                            .setNegativeButton("Cancelar", null).show();
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this, "No se pudo preparar el registro: " + error.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "log-export").start();
    }

    /** The bike chip and row: choose one, connect to it, or change it. */
    private void motoButton() {
        if (service == null) return;
        if (!service.hasUsableDevice()) chooseDevice(false);
        else if (!service.snapshot().connected) { service.connectSaved(); Toast.makeText(this, "Conectando con la moto…", Toast.LENGTH_SHORT).show(); }
        else chooseDevice(false);
    }

    private static final java.util.regex.Pattern BIKE_NAME = java.util.regex.Pattern.compile("(?i).*(noodoe|kymco|sunray|sr1|ak ?550|moto|tft).*");

    /**
     * The list of devices paired in Android, the likely bikes first. The one picked is checked (it must answer as a Noodoe display)
     * before it is kept. Pairing itself happens in the Bluetooth settings of Android.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private void chooseDevice(boolean firstTime) {
        if (service == null) return;
        if (service.isNavigating()) { Toast.makeText(this, "Termina antes la navegación.", Toast.LENGTH_LONG).show(); return; }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) { Toast.makeText(this, "Este móvil no tiene Bluetooth.", Toast.LENGTH_LONG).show(); return; }
        if (!hasConnectPermission()) {
            requestRequiredPermissions();
            Toast.makeText(this, "Da permiso de «Dispositivos cercanos» (Bluetooth) y vuelve a pulsar.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!adapter.isEnabled()) {
            new AlertDialog.Builder(this).setTitle("Bluetooth apagado").setMessage("Enciende el Bluetooth del móvil para elegir la moto.")
                    .setPositiveButton("Abrir ajustes", (d, w) -> openBluetoothSettings()).setNegativeButton("Cancelar", null).show();
            return;
        }
        final List<BluetoothDevice> paired = new ArrayList<>(adapter.getBondedDevices());
        String intro = firstTime
                ? "Elige la pantalla de tu moto. Antes tiene que estar emparejada en Ajustes → Bluetooth del móvil (con el contacto puesto)."
                : "Elige la pantalla de tu moto entre los dispositivos emparejados.";
        if (paired.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("Elige tu moto")
                    .setMessage(intro + "\n\nNo hay ningún dispositivo emparejado todavía: primero hay que emparejar la moto con el móvil.")
                    .setPositiveButton("Ver cómo se hace", (d, w) -> showPairingGuide()).setNegativeButton("Más tarde", null).show();
            return;
        }
        final java.util.Set<String> verified = service.verifiedDevices();
        final String current = service.getSelectedAddress();
        java.util.Collections.sort(paired, (a, b) -> Integer.compare(rank(a, verified), rank(b, verified)));
        String[] items = new String[paired.size() + 1];
        for (int i = 0; i < paired.size(); i++) {
            BluetoothDevice d = paired.get(i);
            String n = d.getName() == null ? "(sin nombre)" : d.getName();
            String tag = d.getAddress().equals(current) ? "  ✓ elegida" : verified.contains(d.getAddress()) ? "  · ya contestó como Noodoe" : "";
            items[i] = n + tag;
        }
        items[paired.size()] = "＋ Emparejar una moto nueva (guía paso a paso)";
        new AlertDialog.Builder(this).setTitle(firstTime ? "Elige tu moto" : "¿Cuál es tu moto?")
                .setItems(items, (dlg, which) -> {
                    if (which == paired.size()) { showPairingGuide(); return; }
                    BluetoothDevice d = paired.get(which);
                    checkDevice(d.getAddress(), d.getName() == null ? d.getAddress() : d.getName());
                })
                .setNegativeButton("Cancelar", null).show();
        if (firstTime) Toast.makeText(this, intro, Toast.LENGTH_LONG).show();
    }

    private static int rank(BluetoothDevice d, java.util.Set<String> verified) {
        if (verified.contains(d.getAddress())) return 0;
        @android.annotation.SuppressLint("MissingPermission") String n = d.getName();
        return n != null && BIKE_NAME.matcher(n).matches() ? 1 : 2;
    }

    /** Connects to the device picked and keeps it only if it answers as a Noodoe display. */
    private void checkDevice(final String address, final String name) {
        final AlertDialog wait = new AlertDialog.Builder(this).setTitle("Comprobando «" + name + "»")
                .setMessage("Pon el contacto de la moto. Tarda unos segundos…").setCancelable(false).show();
        service.tryDevice(address, name, ok -> runOnUiThread(() -> {
            wait.dismiss();
            if (ok) {
                Toast.makeText(this, "Moto conectada: " + name, Toast.LENGTH_LONG).show();
                refresh();
                return;
            }
            new AlertDialog.Builder(this).setTitle("«" + name + "» no contesta")
                    .setMessage("No ha contestado como una pantalla Noodoe. ¿Está la moto con el contacto puesto y cerca? ¿Es este el dispositivo de la moto?\n\n"
                            + "Si sabes que es la moto y ahora está apagada, puedes guardarla igualmente.")
                    .setPositiveButton("Elegir otro", (d, w) -> chooseDevice(false))
                    .setNeutralButton("Guardar igualmente", (d, w) -> { run(s -> s.chooseDeviceUnchecked(address, name)); refresh(); })
                    .setNegativeButton("Cancelar", null).show();
        }));
    }

    /**
     * How to pair the display (owner's manual of the Kymco AK550, "Emparejamiento con el scooter", p. 19 in manualslib), written as steps
     * that say where each one happens: on the bike or on the phone. Ends with the button to the Bluetooth settings.
     */
    private void showPairingGuide() {
        String html = "<b>Con la moto en el garaje o a tu lado y el móvil en la mano:</b><br><br>"
                + "<b>1. En la moto:</b> pon el contacto (encendido).<br><br>"
                + "<b>2. En la moto:</b> pon el <b>conmutador</b> del manillar (el que cambia entre las funciones del Tablero y las de Noodoe) en la posición de <b>Noodoe</b>.<br><br>"
                + "<b>3. En la moto:</b> mantén pulsado el botón <b>O</b> (ENTER) unos <b>5 segundos</b>, hasta que la pantalla entre en «Modo emparejamiento».<br><br>"
                + "<b>4. En la moto:</b> elige <b>«Nuevo usuario»</b> con el botón <b>O</b>.<br><br>"
                + "<b>5. En el móvil:</b> en Ajustes → Bluetooth, busca dispositivos y elige la pantalla de la moto.<br><br>"
                + "<b>6. En el móvil:</b> pulsa <b>Vincular</b> (o Emparejar).<br><br>"
                + "<b>7. En el móvil y en la moto:</b> comprueba que el <b>código</b> es el mismo en los dos y confírmalo en el móvil.<br><br>"
                + "<b>8. En la moto:</b> pulsa el botón <b>O</b>.<br><br>"
                + "<b>9.</b> La pantalla dice «Emparejamiento conseguido». <b>Vuelve a iBDoe</b> y elige la moto en la lista: la app comprobará que contesta.<br><br>"
                + "<small>Si el móvil ya estuvo emparejado antes con la moto y no aparece, quítala primero en Ajustes → Bluetooth (Olvidar) y repite.<br>"
                + "Fuente: manual de usuario de la Kymco AK550 (mandos del manillar y emparejamiento con el scooter).</small>";
        TextView body = new TextView(this);
        body.setText(android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY));
        body.setTextSize(15);
        body.setTextColor(Ui.TEXT);
        body.setPadding(dp(22), dp(10), dp(22), dp(4));
        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        new AlertDialog.Builder(this).setTitle("Cómo emparejar la moto").setView(sv)
                .setPositiveButton("Abrir ajustes de Bluetooth", (d, w) -> openBluetoothSettings())
                .setNegativeButton("Cerrar", null).show();
    }

    private boolean backFromBluetoothSettings;

    private void openBluetoothSettings() {
        backFromBluetoothSettings = true;
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
        } catch (RuntimeException e) {
            Toast.makeText(this, "Abre Ajustes → Bluetooth del móvil.", Toast.LENGTH_LONG).show();
        }
    }

    /** Back from the Bluetooth settings opened from the list: if there is still no bike, offer the list again (only then: no nagging). */
    @Override protected void onRestart() {
        super.onRestart();
        if (backFromBluetoothSettings && service != null && !service.hasUsableDevice() && !service.isNavigating()) {
            backFromBluetoothSettings = false;
            ui.postDelayed(() -> chooseDevice(true), 600);
        }
    }

    void requestRequiredPermissions() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            addIfMissing(missing, Manifest.permission.BLUETOOTH_SCAN);
            addIfMissing(missing, Manifest.permission.BLUETOOTH_CONNECT);
        }
        addIfMissing(missing, Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) addIfMissing(missing, Manifest.permission.POST_NOTIFICATIONS);
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS);
    }

    private void addIfMissing(List<String> missing, String permission) {
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
    }

    boolean hasConnectPermission() {
        return Build.VERSION.SDK_INT < 31
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private interface ServiceAction { void run(NoodoeService service); }

    private void run(ServiceAction action) {
        if (service != null) action.run(service);
    }

    private int dp(int value) { return Ui.dp(this, value); }
}
