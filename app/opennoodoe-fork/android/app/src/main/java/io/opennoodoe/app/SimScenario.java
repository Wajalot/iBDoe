package io.opennoodoe.app;

/**
 * Simulated route of lite22 (30-nov): Granada, east to west, BRouter car-fast (brouter/genesc.py makes the files).
 * The rider misses the right turn at 328 m, drives on down a wrong street, the app notices (> 25 m from the route),
 * shows "Redirigiendo..." (icon 101) and sends the recalculated route, which comes back through the roundabout with 4 exits.
 * The recalculated route is computed beforehand on the PC with the same engine (no routing engine on the phone yet).
 */
final class SimScenario {
    private SimScenario() {}

    /** The first metres of sim2_route are skipped (the lap starts here, a little before the missed turn). */
    static final int START = 150;
    /** Metres of sim2_route where the rider leaves it (sim2_dev.gpx starts here). */
    static final int DEV_AT = 330;
    /** Off the route by more than this for OFF_TICKS consecutive seconds = route lost. */
    static final double OFF_METERS = 25;
    static final int OFF_TICKS = 2;
    /**
     * Metres driven (from the lap start) when the new route is ready and goes out: brouter/genesc.py makes sim2_re.gpx start exactly there.
     * The route is lost at 228 m (second check at 12 m/s), so "Redirigiendo..." (icon 101) shows for 2 s.
     */
    static final double REROUTE_AT = 252;

    /** Red light on the new route: stops at this many metres of it for STOP_SECONDS (what does the display do with no movement?). */
    static final double STOP_AT = 230;
    static final int STOP_SECONDS = 10;

    /** Turns of sim2_route {metres from its start, near icon, far icon, roundabout exit}: TR 328, RNDB4 681, RNDB1 1173, TR 1361, TL 1536. */
    private static final int[][] ROUTE = {{328, 24, 23, 0}, {681, 27, 27, 4}, {1173, 27, 27, 1}, {1361, 24, 23, 0}, {1536, 22, 21, 0}};
    /** Turns of sim2_re.gpx (from where the new route starts): RNDB4 423, RNDB1 915, TR 1103, TL 1278; total 1306 m. */
    private static final int[][] REROUTE = {{423, 27, 27, 4}, {915, 27, 27, 1}, {1103, 24, 23, 0}, {1278, 22, 21, 0}};

    /** The original route's turns after the first START metres, shifted to start at 0. */
    static int[][] routeTurns() { return shift(ROUTE, START); }

    static int[][] rerouteTurns() { return shift(REROUTE, 0); }

    private static int[][] shift(int[][] src, int by) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        for (int[] t : src) if (t[0] > by) out.add(new int[]{t[0] - by, t[1], t[2], t[3]});
        return out.toArray(new int[0][]);
    }

    /** Roads drawn on the junction picture: the entry plus the exits (OSM shows a ring with 6+ arms where BRouter counts exit 4). */
    static int armsFor(int exit) { return exit >= 4 ? exit + 2 : 4; }
}
