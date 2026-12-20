package io.opennoodoe.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Test app: the pages of the display with the bike stopped (page 1 looks the same stopped and riding).
 * test1/test2 (5/8-dic) answered: only a 265 px picture is drawn in the centre (@7), the junction X/Y do nothing, the strips are drawn
 * over the centre. test3 (8-dic), what is left for lite41:
 *  1. STRIPS: the two street strips with a ruler every 10 px over the 265 grid, at their size (265x92, 251x77) and taller (x1.5,
 *     x2): how high the top one and how low the bottom one reach, and whether taller ones are drawn at all. Then the number on the
 *     left ("blocks", @4) with 3, 12, 128 and 1234; then the new page 1 (map, roundabout and trip with thin strips) and pages 3
 *     (the whole route with a green dot) and 4 (the countdown to end the navigation).
 *  2. CITY: a simulated ride on the test route at 43 km/h with the new page 1 (as in iBDoe lite41).
 *  3. FAST: the same at 90 km/h.
 * The commands are the ones of every navigation (task, file upload and delete, 0x08), all through the policy; what is new for the
 * display is only the size of the strip pictures and the values of the left number.
 */
final class Page1Lab {
    static final int STRIPS = 1, CITY = 2, FAST = 4, ALL = STRIPS | CITY | FAST;

    /** Heights of the strips in the test: the stock ones and taller (x1.5, x2). */
    private static final int[][] STRIP_SIZES = {{92, 77}, {138, 116}, {184, 154}};
    private static final int[] LEFT_NUMBERS = {3, 12, 128, 1234};
    /** A new map picture every 2 s (or when the heading turns); a new trip card when its figures change, at most every 3 s. */
    private static final long MAP_EVERY_MS = 2000, TRIP_EVERY_MS = 3000;
    /** Stay under the display's 40,960-byte limit with some room. */
    private static final int PNG_BUDGET = 38_000;

    private final NoodoeService svc;
    private final java.io.File previews;

    // ids on the display, as in November: junction picture 7/8, current street 9/10, next street 11/12
    private int curJ, curC, curN, curBest;
    private int failures;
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
        if ((parts & STRIPS) != 0) b.append("tiras ");
        if ((parts & CITY) != 0) b.append("ciudad ");
        if ((parts & FAST) != 0) b.append("rápido ");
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
            if ((parts & STRIPS) != 0 && alive()) strips();
            if ((parts & CITY) != 0 && alive()) {
                svc.say("Parte 2: simulación en ciudad, a 43 por hora, con la página 1 nueva. Lejos del giro, el viaje; desde 500 metros, el mapa; "
                        + "desde 100 metros de una rotonda, la rotonda con su salida. A la izquierda, los kilómetros que quedan.");
                ride(12, "ciudad");
            }
            if ((parts & FAST) != 0 && alive()) {
                svc.say("Parte 3: la misma ruta a 90 por hora. Fíjate en si el mapa va con retraso.");
                ride(25, "rapido");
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
            curJ = 0; curC = 0; curN = 0; curBest = 0;
            svc.log("GUIDED TEST end");
            svc.say("Prueba terminada. Pulsa compartir sesión.");
        }
    }

    // ------------------------------------------------------------------ data and pictures

    private void load() throws java.io.IOException {
        if (route != null) return;
        try (java.io.InputStream in = svc.getResources().openRawResource(svc.getResources().getIdentifier("route_test", "raw", svc.getPackageName()))) {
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

    /** The largest map picture along the route, at every step (flat colours, as iBDoe). */
    private int largestMap() {
        int max = 0;
        for (double s = 0; s < route.total; s += 250) {
            double[] pos = route.pointAt(s);
            double heading = route.bearingAt(s);
            for (int m = Page1.MAP_FAR; m <= Page1.MAP_NEAR; m++) {
                Bitmap b = NavMap.renderMini(route, roads, s, pos, heading, Page1.MPP[m], Page1.SIZE, false, false, false);
                max = Math.max(max, pngBytes(b));
                b.recycle();
            }
        }
        return max;
    }

    /** Every picture is built (and measured) before the display is touched. */
    private boolean check() {
        long t0 = SystemClock.elapsedRealtime();
        StringBuilder sizes = new StringBuilder();
        for (int[] h : STRIP_SIZES) {
            Bitmap top = ruler(265, h[0], 0xFFC2185B, true), bottom = ruler(251, h[1], 0xFF2E7D32, false);
            sizes.append(String.format(Locale.US, " 265x%d=%d 251x%d=%d", h[0], ContentGenerator.plainPng(top).data.length, h[1], ContentGenerator.plainPng(bottom).data.length));
            if (h[0] == 92) { savePreview(top, "check_ruler_top"); savePreview(bottom, "check_ruler_bottom"); }
            top.recycle();
            bottom.recycle();
        }
        Bitmap g = grid(Page1.SIZE);
        sizes.append(" grid265=").append(ContentGenerator.plainPng(g).data.length);
        g.recycle();
        svc.log("P1LAB SELFCHECK rulers:" + sizes);
        int maps = largestMap();
        svc.log("P1LAB SELFCHECK largest map (flat colours) 265=" + maps);
        if (maps > PNG_BUDGET) {
            svc.log("P1LAB SELFCHECK FAILED: map pictures too big");
            return false;
        }
        Bitmap trip = NavMap.renderJourney("18:42", 22, 0.38, "12,4 km", 24, 0, "a la derecha");
        Bitmap rb = NavMap.renderRoundabout(2, Double.NaN);
        Bitmap rb3 = NavMap.renderRoundabout(3, -100);
        Bitmap top = NavMap.renderStrip(265, 92, "Calle de prueba con un nombre largo", "después: rotonda, 2ª salida", 0, true);
        Bitmap bottom = NavMap.renderStrip(251, 77, "Camino de Ronda", "llegada 19:27 · 6 min", 50, false);
        svc.log("P1LAB SELFCHECK new page 1: trip=" + ContentGenerator.plainPng(trip).data.length + " roundabout=" + ContentGenerator.plainPng(rb).data.length
                + " top=" + ContentGenerator.plainPng(top).data.length + " bottom=" + ContentGenerator.plainPng(bottom).data.length);
        savePreview(trip, "check_trip");
        savePreview(rb, "check_roundabout2");
        savePreview(rb3, "check_roundabout3");
        savePreview(top, "check_strip_top");
        savePreview(bottom, "check_strip_bottom");
        for (Bitmap b : new Bitmap[]{trip, rb, rb3, top, bottom}) b.recycle();
        Bitmap ov = NavMap.renderOverview(route, roads, 1200, route.pointAt(1200), false, "quedan 1,9 km  ·  19:27", true);
        Bitmap end = NavMap.renderEndCountdown(4);
        svc.log("P1LAB SELFCHECK page 3=" + ContentGenerator.navigationMap(ov, 75).data.length + " page 4=" + ContentGenerator.navigationMap(end, 80).data.length);
        savePreview(ov, "check_page3");
        savePreview(end, "check_page4");
        ov.recycle();
        end.recycle();
        for (int m = Page1.MAP_FAR; m <= Page1.MAP_NEAR; m++) { // the step before the second roundabout of the route
            double s = Math.max(0, 1555 - (m == Page1.MAP_FAR ? 450 : m == Page1.MAP_MID ? 180 : 80));
            Bitmap b = NavMap.renderMini(route, roads, s, route.pointAt(s), route.bearingAt(s), Page1.MPP[m], Page1.SIZE, false, false, false);
            savePreview(b, "check_map" + m);
            b.recycle();
        }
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

    /**
     * A strip with a ruler: lines every 10 px (thick every 50) and the numbers every 20 px from the top edge of the picture (0), on the
     * left, in the middle and on the right, white on a solid colour: where the display cuts it and where it meets the centre shows.
     */
    static Bitmap ruler(int w, int h, int color, boolean top) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(color);
        Paint p = new Paint();
        p.setColor(0xFFFFFFFF);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(0xFFFFFFFF);
        t.setTextSize(14);
        t.setFakeBoldText(true);
        for (int y = 0; y <= h; y += 10) {
            boolean thick = y % 50 == 0;
            p.setStrokeWidth(thick ? 3 : 1);
            float yy = Math.min(h - 1, y);
            if (y % 20 == 0 && y > 0 && y < h) {
                // a number: the line leaves room for it
                String n = String.valueOf(y);
                float tw = t.measureText(n), ty = yy + 5;
                float[] xs = {4 + tw / 2, w / 2f, w - 4 - tw / 2};
                t.setTextAlign(Paint.Align.CENTER);
                float from = 0;
                for (float x : xs) {
                    c.drawLine(from, yy, x - tw / 2 - 3, yy, p);
                    c.drawText(n, x, ty, t);
                    from = x + tw / 2 + 3;
                }
                c.drawLine(from, yy, w, yy, p);
            } else {
                c.drawLine(0, yy, w, yy, p);
            }
        }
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

    // ------------------------------------------------------------------ part 1: strips, the left number, the new pages

    private NoodoeService.Nav withLeft(NoodoeService.Nav n, int blocks, int distance) {
        n.blocks = blocks;
        n.distance = distance;
        return n;
    }

    private void strips() {
        svc.say("Parte 1: las tiras de las calles, con una regla cada 10 píxeles, sobre la cuadrícula del centro. Mira la pantalla y no toques nada.");
        Bitmap g = grid(Page1.SIZE);
        int id = upload("P1LAB grid 265", g, curJ, 7, 8);
        g.recycle();
        int oldJ = 0;
        if (id != 0) { oldJ = curJ; curJ = id; }
        String[] say = {"Tiras de su tamaño: 92 y 77 píxeles de alto.", "Tiras más altas: 138 y 116.", "Tiras el doble de altas: 184 y 154."};
        for (int k = 0; k < STRIP_SIZES.length && alive(); k++) {
            int[] h = STRIP_SIZES[k];
            Bitmap top = ruler(265, h[0], 0xFFC2185B, true);
            int idN = upload("P1LAB ruler top 265x" + h[0], top, curN, 11, 12);
            top.recycle();
            Bitmap bottom = ruler(251, h[1], 0xFF2E7D32, false);
            int idC = upload("P1LAB ruler bottom 251x" + h[1], bottom, curC, 9, 10);
            bottom.recycle();
            int oldN = 0, oldC = 0;
            if (idN != 0) { oldN = curN; curN = idN; }
            if (idC != 0) { oldC = curC; curC = idC; }
            svc.say(say[k]);
            show("P1LAB rulers " + h[0] + "/" + h[1], still(), 12_000, oldJ, oldN, oldC);
            oldJ = 0;
        }
        // the number on the left with one to four figures, over the stock strips
        if (!alive()) return;
        Bitmap top = ruler(265, 92, 0xFFC2185B, true), bottom = ruler(251, 77, 0xFF2E7D32, false);
        int idN = upload("P1LAB ruler top 265x92", top, curN, 11, 12), idC = upload("P1LAB ruler bottom 251x77", bottom, curC, 9, 10);
        top.recycle();
        bottom.recycle();
        int oldN = 0, oldC = 0;
        if (idN != 0) { oldN = curN; curN = idN; }
        if (idC != 0) { oldC = curC; curC = idC; }
        svc.say("Ahora el número de la izquierda, el de los kilómetros que quedan, con una, dos, tres y cuatro cifras.");
        show("P1LAB left number intro", withLeft(still(), 0, 120), 4_000, oldN, oldC);
        for (int v : LEFT_NUMBERS) {
            if (!alive()) return;
            svc.say(String.valueOf(v));
            show("P1LAB left number " + v, withLeft(still(), v, 120), 5_000);
        }
        newPages();
    }

    /** The new page 1 (small map, roundabout, trip) with thin strips, and pages 3 and 4, a few seconds each. */
    private void newPages() {
        if (!alive()) return;
        svc.say("Ahora la página 1 nueva, con las tiras finas. Primero el mapa, a 120 metros de un giro.");
        double s = 1300;
        Bitmap map = NavMap.renderMini(route, roads, s, route.pointAt(s), route.bearingAt(s), Page1.MPP[Page1.MAP_MID], Page1.SIZE, false, false, false);
        frame("map", map, NavMap.renderStrip(265, 92, "Calle Recogidas", "después: rotonda, 2ª salida", 0, true),
                NavMap.renderStrip(251, 77, "Camino de Ronda", "llegada 19:27 · 6 min", 50, false), 3, 120);
        if (!alive()) return;
        svc.say("La rotonda, desde 100 metros: segunda salida.");
        frame("roundabout", NavMap.renderRoundabout(2, Double.NaN), NavMap.renderStrip(265, 92, "Avenida de Cádiz", "después: a la derecha", 0, true),
                NavMap.renderStrip(251, 77, "Calle Recogidas", "llegada 19:27 · 5 min", 0, false), 3, 60);
        if (!alive()) return;
        svc.say("El viaje, lejos del giro.");
        frame("trip", NavMap.renderJourney("19:27", 6, 0.38, "1,9 km", 24, 0, "a la derecha"), NavMap.renderStrip(265, 92, "Calle Recogidas", "después: rotonda, 2ª salida", 0, true),
                NavMap.renderStrip(251, 77, "Camino de Ronda", "límite del mapa", 50, false), 12, 1200);
        // page 3: the whole route with the green dot; page 4: the countdown
        if (!alive()) return;
        Bitmap ov = NavMap.renderOverview(route, roads, 1200, route.pointAt(1200), false, "quedan 1,9 km  ·  19:27", false);
        ContentGenerator.GeneratedFile fo = ContentGenerator.navigationMap(ov, 75);
        ov.recycle();
        long ms = svc.guidedUpload("P1LAB page 3 overview id 1", fo, 1);
        if (ms >= 0) curBest = 1;
        int ends = 0;
        for (int k = 0; k < 5 && alive(); k++) {
            Bitmap e = NavMap.renderEndCountdown(5 - k);
            ContentGenerator.GeneratedFile fe = ContentGenerator.navigationMap(e, 80);
            e.recycle();
            if (svc.guidedUpload("P1LAB page 4 countdown " + (5 - k) + " id " + (13 + k), fe, 13 + k) >= 0) ends++;
        }
        if (!alive()) return;
        svc.say("Pasa a la página 3: el recorrido entero; el punto azul de la pantalla es donde estás.");
        final NoodoeService.Nav p3 = pagesNav(0);
        svc.waitForPage(3, () -> send("P1LAB waiting for page 3", p3));
        show("P1LAB page 3", p3, 8_000);
        if (!alive()) return;
        svc.say("Pasa a la página 4: terminar la navegación. En esta prueba no se termina nada; solo mira la cuenta atrás.");
        final NoodoeService.Nav p4 = pagesNav(13);
        svc.waitForPage(4, () -> send("P1LAB waiting for page 4", p4));
        for (int k = 0; k < 10 && alive(); k++) { // 5, 4, 3, 2, 1, twice
            long t0 = SystemClock.elapsedRealtime();
            send("P1LAB page 4 countdown", pagesNav(13 + Math.min(ends - 1, k % 5)));
            pace(t0, 1000);
        }
        if (!alive()) return;
        svc.say("Vuelve a la página 1.");
        final NoodoeService.Nav p1 = pagesNav(13);
        svc.waitForPage(1, () -> send("P1LAB waiting for page 1", p1));
    }

    /**
     * The 0x08 while looking at pages 3 and 4: page 3 = the overview with the display's blue dot where the rider is (1200 m along the
     * route), page 4 = the countdown with the dot at the top of its ring (the policy keeps the dot inside the circle: it cannot be hidden).
     */
    private NoodoeService.Nav pagesNav(int endId) {
        NoodoeService.Nav n = withLeft(still(), 2, 600);
        double[] here = route.pointAt(1200);
        float[] px = NavMap.overviewPx(NavMap.overviewFrame(route, here), here[0], here[1]);
        n.best = curBest;
        n.bestX = curBest == 0 ? 0 : Math.round(px[0]);
        n.bestY = curBest == 0 ? 0 : Math.round(px[1]);
        n.map2d = endId;
        n.x2d = endId == 0 ? 0 : NavMap.CENTER;
        n.y2d = endId == 0 ? 0 : NavMap.CENTER - 70;
        return n;
    }

    /** Uploads a centre and two strips (recycling them) and shows them with the left number and the distance on the right. */
    private void frame(String name, Bitmap centre, Bitmap top, Bitmap bottom, int blocks, int distance) {
        int idJ = upload("P1LAB new page 1 " + name + " centre", centre, curJ, 7, 8);
        int idN = upload("P1LAB new page 1 " + name + " top strip", top, curN, 11, 12);
        int idC = upload("P1LAB new page 1 " + name + " bottom strip", bottom, curC, 9, 10);
        savePreview(centre, "frame_" + name);
        centre.recycle();
        top.recycle();
        bottom.recycle();
        int oldJ = 0, oldN = 0, oldC = 0;
        if (idJ != 0) { oldJ = curJ; curJ = idJ; }
        if (idN != 0) { oldN = curN; curN = idN; }
        if (idC != 0) { oldC = curC; curC = idC; }
        NoodoeService.Nav n = withLeft(still(), blocks, distance);
        n.icon = name.equals("roundabout") ? 27 : 24;
        show("P1LAB new page 1 " + name, n, 7_000, oldJ, oldN, oldC);
    }

    // ------------------------------------------------------------------ parts 2-3: simulated ride with the new page 1 (as iBDoe lite41)

    private void ride(double speed, String name) {
        double s = 0;
        int prevMode = -1, prevIdx = -1, pics = 0, announced = 0, announcedIdx = -1, savedHere = 0;
        long lastPic = 0, picMsTotal = 0, picMsMax = 0, lastTick = SystemClock.elapsedRealtime(), skipMask = 0, picKey = -1;
        double picHeading = 0;
        String tripKey = null, lastStreet = null, topKey = null, bottomKey = null;
        int[] modeTicks = new int[5];
        boolean first = true;
        long tick = 0;
        svc.log(String.format(Locale.US, "P1LAB ride %s start speed=%.0f m/s (lite41 page 1)", name, speed));
        // the spoken introduction first (the first turn of the route is 32 m away and its voice would cut it)
        NoodoeService.Nav wait = still();
        int[] first0 = ReplayRoute.nextFull(turns, (int) route.total, 0);
        wait.distance = first0[0];
        wait.icon = first0[1];
        wait.blocks = 0; // 15-dic: a dash (the display only draws it near a turn)
        show("P1LAB " + name + " introduction", wait, 12_000);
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
            int rb = Page1.roundabout(turns, idx, s, Double.NaN);
            int mode = rb >= 0 ? Page1.ROUNDABOUT : Page1.mode(next[0], since, prevMode, idx == prevIdx);
            if (mode != prevMode) {
                svc.log(String.format(Locale.US, "P1LAB %s mode %s -> %s s=%.0f toTurn=%d turn#%d", name,
                        prevMode < 0 ? "-" : Page1.NAMES[prevMode], Page1.NAMES[mode], s, next[0], idx));
            }
            modeTicks[mode]++;
            double remaining = route.total - s;
            String arrival = NoodoeService.arrivalClock(remaining, speed);
            int minutes = NavMap.minutesLeft(remaining, speed);
            Bitmap pic = null;
            String key = null;
            long rbKey = -1;
            if (mode == Page1.ROUNDABOUT) {
                rbKey = rb;
                if (mode != prevMode || picKey != rbKey) pic = NavMap.renderRoundabout(turns[rb][3], Double.NaN);
            } else if (mode == Page1.TRIP) {
                key = arrival + "|" + minutes + "|" + Math.round(s / route.total * 40) + "|" + next[1] + "|" + next[2];
                if (mode != prevMode || (!key.equals(tripKey) && now - lastPic >= TRIP_EVERY_MS)) {
                    pic = NavMap.renderJourney(arrival, minutes, s / route.total, Page1.leftText(route.total - s), next[1], next[2], Page1.shortText(next[1], next[2]));
                }
            } else if (mode != prevMode || now - lastPic >= MAP_EVERY_MS || NavMap.angleDiff(heading, picHeading) > 25) {
                pic = NavMap.renderMini(route, roads, s, pos, heading, Page1.MPP[mode], Page1.SIZE, false, false, false);
            }
            int oldJ = 0, oldC = 0, oldN = 0;
            if (pic != null) {
                String what = String.format(Locale.US, "P1LAB %s %s s=%.0f", name, Page1.NAMES[mode], s);
                ContentGenerator.GeneratedFile file = png(pic, what);
                if (savedHere < 12 && (mode != prevMode || pics % 6 == 0)) {
                    savePreview(pic, String.format(Locale.US, "%s_%02d_%s", name, savedHere++, Page1.NAMES[mode].replace(' ', '_')));
                }
                long u0 = SystemClock.elapsedRealtime();
                int id = file == null ? 0 : upload(what, file, curJ, 7, 8);
                long ms = SystemClock.elapsedRealtime() - u0;
                pic.recycle();
                if (id != 0) {
                    oldJ = curJ; curJ = id;
                    lastPic = now; picHeading = heading; tripKey = key; picKey = rbKey; pics++;
                    picMsTotal += ms; picMsMax = Math.max(picMsMax, ms);
                }
            }
            if (roads != null) {
                String street = roads.streetAt(pos[0], pos[1], heading);
                if (street != null) lastStreet = street;
                String nextStreet = null;
                if (idx < turns.length) {
                    double st = Math.min(route.total, turns[idx][0] + 40);
                    double[] after = route.pointAt(st);
                    nextStreet = roads.streetAt(after[0], after[1], route.bearingAt(st));
                }
                String topMain = idx >= turns.length ? "Destino" : nextStreet != null ? nextStreet : Page1.capital(Page1.shortText(next[1], next[2]));
                String topSmall = idx >= turns.length ? null : idx + 1 < turns.length ? "después: " + Page1.shortText(turns[idx + 1][1], turns[idx + 1][3]) : "después: destino";
                String tk = topMain + "|" + topSmall;
                if (!tk.equals(topKey)) {
                    Bitmap b = NavMap.renderStrip(265, 92, topMain, topSmall, 0, true);
                    int id = upload("P1LAB top strip " + topMain, b, curN, 11, 12);
                    b.recycle();
                    if (id != 0) { oldN = curN; curN = id; topKey = tk; }
                }
                String bottomSmall = mode == Page1.TRIP ? null : "llegada " + arrival + " · " + minutes + " min";
                String bk = lastStreet + "|" + bottomSmall;
                if (!bk.equals(bottomKey)) {
                    Bitmap b = NavMap.renderStrip(251, 77, lastStreet, bottomSmall, 0, false);
                    int id = upload("P1LAB bottom strip " + lastStreet, b, curC, 9, 10);
                    b.recycle();
                    if (id != 0) { oldC = curC; curC = id; bottomKey = bk; }
                }
            }
            NoodoeService.Nav n = new NoodoeService.Nav();
            n.distance = next[0];
            n.icon = next[1];
            n.blocks = 0; // 15-dic: a dash, as in iBDoe (the display only draws it near a turn)
            n.nextTurn = curJ;
            n.currentRoad = curC;
            n.nextRoad = curN;
            send(String.format(Locale.US, "P1LAB %s s=%.0f rem=%d icon=%d mode=%s", name, s, next[0], next[1], Page1.NAMES[mode]), n);
            first = false;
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
            pace(t0, 1000);
        }
        svc.log(String.format(Locale.US, "P1LAB ride %s end pictures=%d avgUploadMs=%d maxUploadMs=%d ticks viaje/lejos/medio/cerca/rotonda=%d/%d/%d/%d/%d",
                name, pics, pics == 0 ? 0 : picMsTotal / pics, picMsMax, modeTicks[0], modeTicks[1], modeTicks[2], modeTicks[3], modeTicks[4]));
    }
}
