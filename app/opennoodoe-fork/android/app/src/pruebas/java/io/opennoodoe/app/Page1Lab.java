package io.opennoodoe.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Test app (5-dic): the new page 1 on the display, with the bike stopped (page 1 looks the same stopped and riding).
 *  1. SIZES: grids of 265 (the stock size), 300, 326, 400 and 480 px in the junction field (@7): drawn whole, cut, moved
 *     or not at all? Then 326 with both street strips (which one is on top?). Then the junction X/Y (@27/@29, the stock
 *     app leaves them at 0): does the display draw a dot over the picture, as it does on pages 3 and 4?
 *  2. CITY: a simulated ride on the test route at 43 km/h with the new page 1: the trip (D) far from a turn, the small
 *     map (B) from 500 m in three steps (Page1).
 *  3. FAST: the same at 90 km/h: how late the map is.
 *  4. BIG: the same at 54 km/h with a 326 px picture and no strips (useful only if 326 was drawn whole in part 1).
 * The commands are the ones of every navigation (task, file upload and delete, 0x08), all through the policy; what is
 * new for the display is only the size of the pictures in @7 and the junction X/Y.
 */
final class Page1Lab {
    static final int SIZES = 1, CITY = 2, FAST = 4, BIG = 8, ALL = SIZES | CITY | FAST | BIG;

    private static final int[] GRID_SIZES = {265, 300, 326, 400, 480};
    private static final int BIG_SIZE = 326;
    /** A new map picture every 2 s (or when the heading turns); a new trip card when its figures change, at most every 3 s. */
    private static final long MAP_EVERY_MS = 2000, TRIP_EVERY_MS = 3000;
    /** Stay under the display's 40,960-byte limit with some room. */
    private static final int PNG_BUDGET = 38_000;

    private final NoodoeService svc;
    private final java.io.File previews;

    // ids on the display, as in November: junction picture 7/8, current street 9/10, next street 11/12
    private int curJ, curC, curN;
    private int failures;
    private boolean smooth = true;
    private int previewCount;

    private NavMap.Route route;
    private NavMap.Roads roads;
    private int[][] turns;

    Page1Lab(NoodoeService svc) {
        this.svc = svc;
        this.previews = new java.io.File(svc.getExternalFilesDir(null), "navprev");
    }

    static String describe(int parts) {
        StringBuilder b = new StringBuilder();
        if ((parts & SIZES) != 0) b.append("tamaños ");
        if ((parts & CITY) != 0) b.append("ciudad ");
        if ((parts & FAST) != 0) b.append("rápido ");
        if ((parts & BIG) != 0) b.append("grande ");
        return b.toString().trim();
    }

    /** Starts the chosen parts in one navigation (in a thread). The bike must be connected, or a rehearsal running. */
    void start(int parts) {
        if ((!svc.connected || !svc.framedProtocol) && !svc.dryRun) {
            svc.setTransferStatus("Conecta primero con la moto");
            return;
        }
        if (svc.fullTestRunning || svc.guidedRunning || svc.navReplayRunning) {
            svc.setTransferStatus("Ya hay una prueba en marcha");
            return;
        }
        svc.fullTestRunning = true;
        svc.guidedRunning = true;
        svc.setNavEnabled(true);
        Thread thread = new Thread(() -> run(parts), "page1-lab");
        thread.setDaemon(true);
        thread.start();
    }

    /** Builds every picture of the test and logs the sizes; sends nothing. Returns false if something cannot be built. */
    boolean selfCheck() {
        try {
            load();
            return check();
        } catch (RuntimeException | java.io.IOException error) {
            svc.log("P1LAB SELFCHECK FAILED: " + error);
            return false;
        }
    }

    private boolean alive() {
        return svc.guidedRunning && (svc.connected || svc.dryRun);
    }

    private void run(int parts) {
        long begun = SystemClock.elapsedRealtime();
        android.os.PowerManager.WakeLock wake = svc.acquireRunLock();
        try {
            svc.log("P1LAB start " + BuildConfig.VERSION_NAME + " parts=" + describe(parts));
            load();
            if (!check()) {
                svc.say("No se pudieron preparar las imágenes. No toco la pantalla.");
                return;
            }
            svc.say("Prueba de la página 1. Cuando la pantalla pregunte si quieres iniciar la navegación, elige Sí.");
            if (!svc.beginOnDisplay("P1LAB begin")) {
                svc.say("No se pudo abrir la navegación. Fin.");
                return;
            }
            NoodoeService.Nav idle = new NoodoeService.Nav();
            idle.distance = (int) route.total;
            idle.icon = ReplayRoute.ICON_STRAIGHT_FAR;
            idle.blocks = 0;
            svc.waitForPage(1, () -> svc.guidedSend("P1LAB waiting for page 1", idle));
            if ((parts & SIZES) != 0 && alive()) sizes();
            if ((parts & CITY) != 0 && alive()) {
                svc.say("Parte 2: simulación en ciudad, a 43 por hora. Lejos del giro verás el viaje; desde 500 metros, el mapa, que se acerca en tres pasos.");
                ride(12, Page1.SIZE, true, "ciudad");
            }
            if ((parts & FAST) != 0 && alive()) {
                svc.say("Parte 3: la misma ruta a 90 por hora. Fíjate en si el mapa va con retraso.");
                ride(25, Page1.SIZE, true, "rapido");
            }
            if ((parts & BIG) != 0 && alive()) {
                svc.say("Parte 4: imagen grande, de 326, sin las tiras de las calles, a 54 por hora.");
                ride(15, BIG_SIZE, false, "grande");
            }
            if (alive()) {
                NoodoeService.Nav end = new NoodoeService.Nav();
                end.distance = 0;
                end.icon = 104;
                end.blocks = 0;
                svc.guidedSend("P1LAB end (icon 104)", end);
                svc.say("Fin de la prueba de la página 1.");
                svc.hold(5_000);
            } else if (!svc.dryRun && !svc.connected) {
                svc.log("P1LAB stopped: link to the display lost");
                svc.say("Se ha perdido la conexión con la pantalla. Fin de la prueba.");
            }
            svc.log("P1LAB end ms=" + (SystemClock.elapsedRealtime() - begun));
        } catch (RuntimeException | java.io.IOException error) {
            svc.log("P1LAB error: " + error);
            svc.say("Error en la prueba. Cierro.");
        } finally {
            if (wake != null && wake.isHeld()) wake.release();
            svc.guidedRunning = false;
            svc.closeNavTest();
            NoodoeService.sleep(svc.dryRun ? 200 : 4_000);
            svc.setNavEnabled(false);
            svc.fullTestRunning = false;
            curJ = 0; curC = 0; curN = 0;
            svc.log("GUIDED TEST end");
            svc.say("Prueba terminada. Pulsa compartir sesión.");
        }
    }

    // ------------------------------------------------------------------ data and pictures

    private void load() throws java.io.IOException {
        if (route != null) return;
        try (java.io.InputStream in = svc.getResources().openRawResource(R.raw.route_test)) {
            route = NavMap.Route.parse(new String(NoodoeService.readAll(in), StandardCharsets.UTF_8));
        }
        try (java.io.InputStream in = svc.getResources().openRawResource(R.raw.roads_granada)) {
            roads = NavMap.Roads.parse(NoodoeService.readAll(in), route.lat0, route.lon0);
        }
        turns = ReplayRoute.TURNS;
        svc.log(String.format(Locale.US, "P1LAB route %.0f m, %d turns, roads %d ways", route.total, turns.length, roads.wayCount()));
    }

    private static int pngBytes(Bitmap b) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, out);
        return out.size();
    }

    /** The largest map picture along the route, at every step, for one size and smoothing. */
    private int largestMap(int size, boolean smoothing) {
        int max = 0;
        for (double s = 0; s < route.total; s += 250) {
            double[] pos = route.pointAt(s);
            double heading = route.bearingAt(s);
            for (int m = Page1.MAP_FAR; m <= Page1.MAP_NEAR; m++) {
                Bitmap b = NavMap.renderMini(route, roads, s, pos, heading, Page1.MPP[m], size, false, smoothing, false);
                max = Math.max(max, pngBytes(b));
                b.recycle();
            }
        }
        return max;
    }

    /** Every picture is built (and measured) before the display is touched. Smooth maps only if they fit. */
    private boolean check() {
        long t0 = SystemClock.elapsedRealtime();
        StringBuilder sizes = new StringBuilder();
        for (int size : GRID_SIZES) {
            Bitmap g = grid(size);
            sizes.append(' ').append(size).append('=').append(ContentGenerator.plainPng(g).data.length);
            g.recycle();
        }
        svc.log("P1LAB SELFCHECK grids:" + sizes);
        int smoothSmall = largestMap(Page1.SIZE, true), smoothBig = largestMap(BIG_SIZE, true);
        smooth = smoothSmall <= PNG_BUDGET && smoothBig <= PNG_BUDGET;
        int flatSmall = smooth ? 0 : largestMap(Page1.SIZE, false), flatBig = smooth ? 0 : largestMap(BIG_SIZE, false);
        svc.log("P1LAB SELFCHECK maps: smooth 265=" + smoothSmall + " 326=" + smoothBig
                + (smooth ? " -> smooth maps" : " -> flat maps: 265=" + flatSmall + " 326=" + flatBig));
        if (!smooth && (flatSmall > PNG_BUDGET || flatBig > PNG_BUDGET)) {
            svc.log("P1LAB SELFCHECK FAILED: map pictures too big even without smoothing");
            return false;
        }
        Bitmap trip = NavMap.renderTrip(Page1.SIZE, false, 2370, "18:42", 22, 24, 0);
        Bitmap tripBig = NavMap.renderTrip(BIG_SIZE, false, 12400, "18:42", 22, 27, 2);
        svc.log("P1LAB SELFCHECK trip cards 265=" + ContentGenerator.plainPng(trip).data.length
                + " 326=" + ContentGenerator.plainPng(tripBig).data.length);
        savePreview(trip, "check_trip_265");
        savePreview(tripBig, "check_trip_326");
        trip.recycle();
        tripBig.recycle();
        for (int m = Page1.MAP_FAR; m <= Page1.MAP_NEAR; m++) { // the step before the second roundabout of the route
            double s = Math.max(0, 1555 - (m == Page1.MAP_FAR ? 450 : m == Page1.MAP_MID ? 180 : 80));
            Bitmap b = NavMap.renderMini(route, roads, s, route.pointAt(s), route.bearingAt(s), Page1.MPP[m], Page1.SIZE, false, smooth, false);
            savePreview(b, "check_map" + m);
            b.recycle();
        }
        ContentGenerator.plainPng(strip(265, 92, 0xFFC2185B, "TIRA DE ARRIBA"));
        ContentGenerator.plainPng(strip(251, 77, 0xFF2E7D32, "TIRA DE ABAJO"));
        ContentGenerator.plainPng(NavMap.renderRoadStrip(265, 92, "Calle de prueba con un nombre largo", true));
        svc.log("P1LAB SELFCHECK PASSED in " + (SystemClock.elapsedRealtime() - t0) + " ms");
        return true;
    }

    /**
     * A grid to see where the display puts a picture of this size: lines every 20 px with the numbers every 40, the
     * centre cross in blue, a green square where the stock 265 picture would be, a red border and a coloured square in
     * each corner (top left red, top right blue, bottom left green, bottom right black): cut, moved or scaled shows.
     */
    static Bitmap grid(int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFFE3E8EF);
        Paint p = new Paint();
        p.setColor(0xFFB0BCCB);
        p.setStrokeWidth(1);
        for (int x = 0; x <= size; x += 20) {
            c.drawLine(x, 0, x, size, p);
            c.drawLine(0, x, size, x, p);
        }
        p.setColor(0xFF1565C0);
        p.setStrokeWidth(3);
        c.drawLine(size / 2f, 0, size / 2f, size, p);
        c.drawLine(0, size / 2f, size, size / 2f, p);
        p.setStyle(Paint.Style.STROKE);
        if (size > 265) {
            float o = (size - 265) / 2f;
            p.setColor(0xFF2E7D32);
            p.setStrokeWidth(3);
            c.drawRect(o, o, o + 265, o + 265, p);
        }
        p.setColor(0xFFD32F2F);
        p.setStrokeWidth(6);
        c.drawRect(3, 3, size - 3, size - 3, p);
        p.setStyle(Paint.Style.FILL);
        int[] corner = {0xFFD32F2F, 0xFF1565C0, 0xFF2E7D32, 0xFF000000};
        float q = 22;
        c.drawRect(0, 0, q, q, paint(p, corner[0]));
        c.drawRect(size - q, 0, size, q, paint(p, corner[1]));
        c.drawRect(0, size - q, q, size, paint(p, corner[2]));
        c.drawRect(size - q, size - q, size, size, paint(p, corner[3]));
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(0xFF263238);
        t.setTextSize(13);
        t.setFakeBoldText(true);
        for (int x = 40; x < size - 30; x += 40) {
            c.drawText(String.valueOf(x), x + 2, 38, t);
            c.drawText(String.valueOf(x), 28, x - 3, t);
        }
        t.setTextAlign(Paint.Align.CENTER);
        t.setTextSize(46);
        t.setColor(0xFFD32F2F);
        c.drawText(String.valueOf(size), size / 2f + size / 5f, size / 2f - 14, t);
        t.setTextSize(22);
        c.drawText("px", size / 2f + size / 5f, size / 2f + 30, t);
        return b;
    }

    private static Paint paint(Paint p, int color) {
        p.setColor(color);
        return p;
    }

    /** A plain coloured strip with a label, to tell the two street strips from the picture under them. */
    static Bitmap strip(int w, int h, int color, String text) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(color);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(0xFFFFFFFF);
        t.setFakeBoldText(true);
        t.setTextAlign(Paint.Align.CENTER);
        t.setTextSize(h * 0.36f);
        c.drawText(text, w / 2f, h / 2f + h * 0.13f, t);
        return b;
    }

    private void savePreview(Bitmap b, String name) {
        previews.mkdirs();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(previews, "p1lab_" + name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (java.io.IOException ignored) {
            // preview only
        }
    }

    // ------------------------------------------------------------------ sending

    /** The PNG of a picture, or null if it does not fit the display's limit (it is never sent then). */
    private ContentGenerator.GeneratedFile png(Bitmap picture, String what) {
        try {
            return ContentGenerator.plainPng(picture);
        } catch (IllegalStateException tooBig) {
            svc.log("P1LAB picture not sent (" + what + "): " + tooBig.getMessage());
            return null;
        }
    }

    private int upload(String what, Bitmap picture, int cur, int a, int b) {
        ContentGenerator.GeneratedFile file = png(picture, what);
        return file == null ? 0 : upload(what, file, cur, a, b);
    }

    /** Uploads into the other id of a pair (ping-pong); one retry after a DELETE. Returns the new id, or 0. */
    private int upload(String what, ContentGenerator.GeneratedFile file, int cur, int a, int b) {
        int id = cur == a ? b : a;
        long ms = svc.guidedUpload(what + " id " + id, file, id);
        if (ms < 0 && alive()) {
            svc.sleepSim(1500);
            svc.guidedDelete("P1LAB retry id " + id, id);
            ms = svc.guidedUpload(what + " retry id " + id, file, id);
        }
        if (ms < 0) {
            if (++failures >= 3) {
                svc.log("P1LAB aborted: 3 failed uploads in a row");
                svc.guidedRunning = false;
            }
            return 0;
        }
        failures = 0;
        return id;
    }

    private void send(String label, NoodoeService.Nav n) {
        boolean ok = svc.guidedSend(label, n);
        if (!ok && !svc.dryRun) {
            if (!svc.connected) svc.guidedRunning = false;
            else if (++failures >= 5) {
                svc.log("P1LAB aborted: failed 0x08 sends");
                svc.guidedRunning = false;
            }
        }
    }

    private void delete(int... ids) {
        for (int id : ids) if (id != 0 && alive()) svc.guidedDelete("P1LAB old id " + id, id);
    }

    /** Sends the same 0x08 every second (every 0.5 s with a moving dot) for a while; the old ids go after the first one. */
    private void show(String label, NoodoeService.Nav n, long millis, int... old) {
        long end = SystemClock.elapsedRealtime() + (svc.dryRun ? 40 : millis);
        boolean first = true;
        while (alive() && SystemClock.elapsedRealtime() < end) {
            long t0 = SystemClock.elapsedRealtime();
            send(label, n);
            if (first) { delete(old); first = false; }
            pace(t0, 1000);
        }
    }

    private void pace(long tickStart, long period) {
        if (svc.dryRun) { NoodoeService.sleep(5); return; }
        long wait = period - (SystemClock.elapsedRealtime() - tickStart);
        if (wait > 0) NoodoeService.sleep(wait);
    }

    private NoodoeService.Nav still() {
        NoodoeService.Nav n = new NoodoeService.Nav();
        n.distance = 120;
        n.icon = 24; // right, close (the display draws it when there is no picture)
        n.blocks = 0;
        n.nextTurn = curJ;
        n.currentRoad = curC;
        n.nextRoad = curN;
        return n;
    }

    // ------------------------------------------------------------------ part 1: sizes, strips, junction X/Y

    private void sizes() {
        svc.say("Parte 1: tamaños de la imagen del centro. Mira la pantalla y no toques nada.");
        show("P1LAB intro", still(), 4_000);
        for (int size : GRID_SIZES) {
            if (!alive()) return;
            Bitmap g = grid(size);
            int id = upload("P1LAB grid " + size, g, curJ, 7, 8);
            g.recycle();
            if (id == 0) continue;
            int old = curJ;
            curJ = id;
            svc.say("Imagen de " + size + " píxeles.");
            show("P1LAB grid " + size, still(), 8_000, old);
        }
        // the two street strips over the 326 grid: which one is drawn on top of the other?
        if (!alive()) return;
        Bitmap g = grid(BIG_SIZE);
        int id = upload("P1LAB grid " + BIG_SIZE + " with strips", g, curJ, 7, 8);
        g.recycle();
        Bitmap top = strip(265, 92, 0xFFC2185B, "TIRA DE ARRIBA");
        int idN = upload("P1LAB strip top", top, curN, 11, 12);
        top.recycle();
        Bitmap bottom = strip(251, 77, 0xFF2E7D32, "TIRA DE ABAJO");
        int idC = upload("P1LAB strip bottom", bottom, curC, 9, 10);
        bottom.recycle();
        int oldJ = 0;
        if (id != 0) { oldJ = curJ; curJ = id; }
        if (idN != 0) curN = idN;
        if (idC != 0) curC = idC;
        svc.say("Imagen de 326 con las dos tiras. Mira cuál queda encima.");
        show("P1LAB grid 326 + strips", still(), 10_000, oldJ);
        // junction X/Y: a dot over the picture? first in display pixels, then in picture pixels
        if (!alive()) return;
        Bitmap g265 = grid(Page1.SIZE);
        id = upload("P1LAB grid 265 for the dot", g265, curJ, 7, 8);
        g265.recycle();
        int oldN = curN, oldC = curC;
        curN = 0;
        curC = 0;
        if (id != 0) { oldJ = curJ; curJ = id; } else oldJ = 0;
        svc.say("Ahora un punto sobre la imagen del centro, si la pantalla lo dibuja. Primero en coordenadas de la pantalla.");
        dot(240, 240, 60, oldJ, oldN, oldC);
        svc.say("Ahora en coordenadas de la imagen.");
        dot(132, 132, 55);
        show("P1LAB after the dot", still(), 2_000);
    }

    /** Moves the junction X/Y around a circle twice, a step every 0.5 s (~10 s). */
    private void dot(int cx, int cy, int r, int... old) {
        boolean first = true;
        for (int k = 0; k < 20 && alive(); k++) {
            long t0 = SystemClock.elapsedRealtime();
            double a = Math.toRadians(k * 36);
            NoodoeService.Nav n = still();
            n.jx = (int) Math.round(cx + r * Math.cos(a));
            n.jy = (int) Math.round(cy + r * Math.sin(a));
            send("P1LAB junction XY around " + cx + "," + cy, n);
            if (first) { delete(old); first = false; }
            pace(t0, 500);
        }
    }

    // ------------------------------------------------------------------ parts 2-4: simulated ride with the new page 1

    private void ride(double speed, int size, boolean strips, String name) {
        int oldStripC = 0, oldStripN = 0;
        if (!strips) { // no strips in this pass: take them off the display
            oldStripC = curC; oldStripN = curN;
            curC = 0; curN = 0;
        }
        double s = 0;
        int prevMode = -1, prevIdx = -1, pics = 0, announced = 0, announcedIdx = -1, savedHere = 0;
        long lastPic = 0, picMsTotal = 0, picMsMax = 0, lastTick = SystemClock.elapsedRealtime(), skipMask = 0;
        double picHeading = 0;
        String tripKey = null, lastStreet = null, curName = null, nextName = null;
        int[] modeTicks = new int[4];
        boolean first = true;
        long tick = 0;
        svc.log(String.format(Locale.US, "P1LAB ride %s start speed=%.0f m/s size=%d strips=%b smooth=%b", name, speed, size, strips, smooth));
        // the spoken introduction first (the first turn of the route is 32 m away and its voice would cut it)
        NoodoeService.Nav wait = still();
        int[] first0 = ReplayRoute.nextFull(turns, (int) route.total, 0);
        wait.distance = first0[0];
        wait.icon = first0[1];
        show("P1LAB " + name + " introduction", wait, 9_000);
        while (alive()) {
            long t0 = SystemClock.elapsedRealtime();
            long now = svc.dryRun ? tick * 1000L : t0; // a rehearsal runs faster than real time: one pass = one second
            tick++;
            if (!first) s += speed * (svc.dryRun ? 1.0 : (t0 - lastTick) / 1000.0);
            lastTick = t0;
            if (s >= route.total) break;
            double[] pos = route.pointAt(s);
            double heading = route.bearingAt(s);
            int[] next = ReplayRoute.nextFull(turns, (int) route.total, (int) s);
            int idx = next[3];
            double since = idx > 0 ? s - turns[idx - 1][0] : 1e9;
            int mode = Page1.mode(next[0], since, prevMode, idx == prevIdx);
            if (mode != prevMode) {
                svc.log(String.format(Locale.US, "P1LAB %s mode %s -> %s s=%.0f toTurn=%d turn#%d", name,
                        prevMode < 0 ? "-" : Page1.NAMES[prevMode], Page1.NAMES[mode], s, next[0], idx));
            }
            modeTicks[mode]++;
            double remaining = route.total - s;
            Bitmap pic = null;
            String key = null;
            if (mode == Page1.TRIP) {
                java.util.Calendar eta = java.util.Calendar.getInstance();
                eta.add(java.util.Calendar.SECOND, (int) Math.round(remaining / speed));
                String arrival = String.format(Locale.US, "%02d:%02d", eta.get(java.util.Calendar.HOUR_OF_DAY), eta.get(java.util.Calendar.MINUTE));
                int minutes = NavMap.minutesLeft(remaining, speed);
                key = NavMap.formatDistance(remaining) + "|" + arrival + "|" + minutes + "|" + next[1] + "|" + next[2];
                if (mode != prevMode || (!key.equals(tripKey) && now - lastPic >= TRIP_EVERY_MS)) {
                    pic = NavMap.renderTrip(size, false, remaining, arrival, minutes, next[1], next[2]);
                }
            } else if (mode != prevMode || now - lastPic >= MAP_EVERY_MS || NavMap.angleDiff(heading, picHeading) > 25) {
                pic = NavMap.renderMini(route, roads, s, pos, heading, Page1.MPP[mode], size, false, smooth, false);
            }
            int oldJ = 0, oldC = 0, oldN = 0;
            if (pic != null) {
                String what = String.format(Locale.US, "P1LAB %s %s s=%.0f", name, Page1.NAMES[mode], s);
                ContentGenerator.GeneratedFile file = png(pic, what);
                if (file == null && mode != Page1.TRIP && smooth) { // a crowded spot: the same map with flat colours
                    pic.recycle();
                    pic = NavMap.renderMini(route, roads, s, pos, heading, Page1.MPP[mode], size, false, false, false);
                    file = png(pic, what + " flat");
                }
                if (savedHere < 12 && (mode != prevMode || pics % 6 == 0)) {
                    savePreview(pic, String.format(Locale.US, "%s_%02d_%s", name, savedHere++, Page1.NAMES[mode].replace(' ', '_')));
                }
                long u0 = SystemClock.elapsedRealtime();
                int id = file == null ? 0 : upload(what, file, curJ, 7, 8);
                long ms = SystemClock.elapsedRealtime() - u0;
                pic.recycle();
                if (id != 0) {
                    oldJ = curJ; curJ = id;
                    lastPic = now; picHeading = heading; tripKey = key; pics++;
                    picMsTotal += ms; picMsMax = Math.max(picMsMax, ms);
                }
            }
            if (strips && roads != null) {
                String street = roads.streetAt(pos[0], pos[1], heading);
                if (street != null) lastStreet = street;
                if (lastStreet != null && !lastStreet.equals(curName)) {
                    Bitmap b = NavMap.renderRoadStrip(251, 77, lastStreet, true);
                    int id = upload("P1LAB current street " + lastStreet, b, curC, 9, 10);
                    b.recycle();
                    if (id != 0) { oldC = curC; curC = id; curName = lastStreet; }
                }
                if (idx < turns.length) {
                    double st = Math.min(route.total, turns[idx][0] + 40);
                    double[] after = route.pointAt(st);
                    String nn = roads.streetAt(after[0], after[1], route.bearingAt(st));
                    if (nn != null && !nn.equals(nextName)) {
                        Bitmap b = NavMap.renderRoadStrip(265, 92, nn, true);
                        int id = upload("P1LAB next street " + nn, b, curN, 11, 12);
                        b.recycle();
                        if (id != 0) { oldN = curN; curN = id; nextName = nn; }
                    }
                }
            }
            NoodoeService.Nav n = new NoodoeService.Nav();
            n.distance = next[0];
            n.icon = next[1];
            n.blocks = NavMap.shape(next[1])[0] == 3 && next[0] <= 500 ? next[2] : 0; // roundabout exit at the left
            n.nextTurn = curJ;
            n.currentRoad = curC;
            n.nextRoad = curN;
            send(String.format(Locale.US, "P1LAB %s s=%.0f rem=%d icon=%d mode=%s", name, s, next[0], next[1], Page1.NAMES[mode]), n);
            if (first) { delete(oldStripC, oldStripN); first = false; }
            // spoken instruction: 500, 150 and 30 m before each manoeuvre (as in the navigation)
            if (announcedIdx != idx) { announcedIdx = idx; announced = ((skipMask >> idx) & 1L) != 0 ? 7 : 0; }
            int pick = idx < turns.length ? NavVoice.pick(next[0], announced) : -1;
            if (pick >= 0) {
                announced |= 1 << pick;
                java.util.List<int[]> follow = new java.util.ArrayList<>();
                for (int j = idx + 1; j < turns.length && follow.size() < 2 && turns[j][0] - turns[j - 1][0] < 150; j++) {
                    follow.add(new int[]{turns[j][1], turns[j][3]});
                    skipMask |= 1L << j;
                }
                svc.say(NavVoice.phraseChain(next[1], next[2], NavVoice.THRESHOLDS[pick], follow.toArray(new int[0][])));
            }
            delete(oldJ, oldC, oldN);
            svc.setTransferStatus(String.format(Locale.US, "Página 1 (%s): %.0f de %.0f m, giro a %d m, %s",
                    name, s, route.total, next[0], Page1.NAMES[mode]));
            prevMode = mode;
            prevIdx = idx;
            first = false;
            pace(t0, 1000);
        }
        svc.log(String.format(Locale.US, "P1LAB ride %s end pictures=%d avgUploadMs=%d maxUploadMs=%d ticks viaje/lejos/medio/cerca=%d/%d/%d/%d",
                name, pics, pics == 0 ? 0 : picMsTotal / pics, picMsMax, modeTicks[0], modeTicks[1], modeTicks[2], modeTicks[3]));
    }
}
