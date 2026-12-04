package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns a designed GPX into a route the navigation can follow with turn-by-turn instructions: the route engine (BRouter) is asked
 * for a route through places of the GPX line every 1.5 km; where its route and the design part ways (> 60 m), more places are added
 * there and it is asked again (up to 4 passes); places that make it turn back (a U-turn the design does not have) are dropped.
 * What still cannot be followed is reported (km), never changed silently. Pure Java (BRouter in-process).
 */
final class GpxPlan {
    final GpxRoute gpx;
    LiveRouter.Result result;           // the route to follow, on the road network, with its turns
    final List<String> namedNames = new ArrayList<>();
    final List<Double> namedS = new ArrayList<>(); // where each named point is along the route (metres)
    double offMetres;                    // metres of the design the route could not follow
    int passes, vias;
    long ms;
    String error;

    private GpxPlan(GpxRoute gpx) { this.gpx = gpx; }

    interface Progress { void step(String text); }

    static final double SPACING = 1500, DENSE = 300, MAX_DEVIATION = 60;

    static GpxPlan make(LiveRouter router, GpxRoute g, double oLat, double oLon, Progress progress) {
        GpxPlan plan = new GpxPlan(g);
        long t0 = System.currentTimeMillis();
        List<Double> spots = g.viaSpots(SPACING);
        List<double[]> bad = new ArrayList<>();
        for (int pass = 1; pass <= 4; pass++) {
            plan.passes = pass;
            if (progress != null) progress.step("Siguiendo tu trazado con el mapa… (pasada " + pass + ", " + spots.size() + " puntos)");
            List<double[]> pts = new ArrayList<>();
            for (double s : spots) pts.add(g.pointAt(s));
            LiveRouter.Result r = router.routeVia(pts, null, oLat, oLon);
            if (r.error != null || r.route == null) { plan.error = r.error == null ? "sin ruta" : r.error; plan.ms = System.currentTimeMillis() - t0; return plan; }
            plan.result = r;
            plan.vias = spots.size();
            bad = badStretches(g, r.route, oLat, oLon);
            List<Double> uturns = nearestSpotsToFalseTurnBacks(g, r, spots, oLat, oLon);
            if (bad.isEmpty() && uturns.isEmpty()) break;
            if (pass == 4) break;
            spots.removeAll(uturns);
            for (double[] b : bad) {
                for (double s = Math.max(0, b[0] - 200); s <= Math.min(g.length(), b[1] + 200); s += DENSE) {
                    boolean near = false;
                    for (double x : spots) if (Math.abs(x - s) < DENSE / 2) { near = true; break; }
                    if (!near) spots.add(s);
                }
            }
            java.util.Collections.sort(spots);
        }
        plan.offMetres = 0;
        for (double[] b : bad) plan.offMetres += b[1] - b[0];
        NavMap.Route route = plan.result.route;
        for (GpxRoute.Named nm : g.named) {
            double[] l = local(nm.lat, nm.lon, oLat, oLon);
            double[] pr = route.project(l[0], l[1], 0);
            if (pr[1] <= 150) { plan.namedNames.add(nm.name); plan.namedS.add(pr[0]); }
        }
        plan.ms = System.currentTimeMillis() - t0;
        return plan;
    }

    static double[] local(double lat, double lon, double oLat, double oLon) {
        return new double[]{(lon - oLon) * NavMap.M_PER_DEG_LON, (lat - oLat) * NavMap.M_PER_DEG_LAT};
    }

    /** Stretches {from, to} (metres along the design) where the design is more than 60 m away from the route. */
    static List<double[]> badStretches(GpxRoute g, NavMap.Route route, double oLat, double oLon) {
        List<double[]> out = new ArrayList<>();
        int idx = 0;
        double runStart = -1, last = 0;
        for (double s = 0; s <= g.length(); s += 40) {
            double[] ll = g.pointAt(s);
            double[] p = local(ll[0], ll[1], oLat, oLon);
            double best = Double.MAX_VALUE;
            int bestI = idx;
            for (int i = Math.max(0, idx - 60); i < Math.min(route.e.length - 1, idx + 600); i++) {
                double d = segDist(route, i, p);
                if (d < best) { best = d; bestI = i; }
            }
            if (best > MAX_DEVIATION) { // maybe the route goes there much later or earlier: look everywhere before calling it bad
                for (int i = 0; i < route.e.length - 1; i++) {
                    double d = segDist(route, i, p);
                    if (d < best) { best = d; bestI = i; }
                }
            }
            idx = bestI;
            if (best > MAX_DEVIATION) {
                if (runStart < 0) runStart = s;
                last = s;
            } else if (runStart >= 0 && s - last > 100) {
                out.add(new double[]{runStart, last});
                runStart = -1;
            }
        }
        if (runStart >= 0) out.add(new double[]{runStart, last});
        return out;
    }

    private static double segDist(NavMap.Route r, int i, double[] p) {
        double dx = r.e[i + 1] - r.e[i], dy = r.n[i + 1] - r.n[i], len2 = dx * dx + dy * dy;
        double t = len2 <= 0 ? 0 : Math.max(0, Math.min(1, ((p[0] - r.e[i]) * dx + (p[1] - r.n[i]) * dy) / len2));
        return Math.hypot(p[0] - (r.e[i] + t * dx), p[1] - (r.n[i] + t * dy));
    }

    /** Where (metres along the design) the route turns back (U-turn icons 40/42) and the design does not. */
    static List<Double> falseTurnBacks(GpxRoute g, LiveRouter.Result r, double oLat, double oLon) {
        List<Double> out = new ArrayList<>();
        for (int[] t : r.turns) {
            if (t[1] != 40 && t[1] != 42) continue;
            double[] q = r.route.pointAt(t[0]);
            double bestD = Double.MAX_VALUE, bestS = 0;
            for (double sd = 0; sd <= g.length(); sd += 20) {
                double[] ll = g.pointAt(sd);
                double[] p = local(ll[0], ll[1], oLat, oLon);
                double d = Math.hypot(p[0] - q[0], p[1] - q[1]);
                if (d < bestD) { bestD = d; bestS = sd; }
            }
            if (!designTurnsBack(g, bestS)) out.add(bestS);
        }
        return out;
    }

    /** The places (of `spots`) nearest to each U-turn the design does not make: dropping them usually lets the route go on. */
    static List<Double> nearestSpotsToFalseTurnBacks(GpxRoute g, LiveRouter.Result r, List<Double> spots, double oLat, double oLon) {
        List<Double> out = new ArrayList<>();
        for (double su : falseTurnBacks(g, r, oLat, oLon)) {
            double best = Double.MAX_VALUE, bestS = -1;
            for (int k = 1; k < spots.size() - 1; k++) {
                double d = Math.abs(spots.get(k) - su);
                if (d < best) { best = d; bestS = spots.get(k); }
            }
            if (bestS >= 0 && best < 400) out.add(bestS);
        }
        return out;
    }

    /**
     * Whether the design itself turns back near `s`: a sharp reversal (heading changes > 150 degrees within 100 m), or an out-and-back
     * of up to 500 m (into a village street, to a viewpoint and back): the points X metres before and after are almost the same place.
     */
    static boolean designTurnsBack(GpxRoute g, double s) {
        double[] a = g.pointAt(s - 100), b = g.pointAt(s), c = g.pointAt(s + 100);
        double h1 = Math.toDegrees(Math.atan2((b[1] - a[1]) * Math.cos(Math.toRadians(b[0])), b[0] - a[0]));
        double h2 = Math.toDegrees(Math.atan2((c[1] - b[1]) * Math.cos(Math.toRadians(b[0])), c[0] - b[0]));
        double d = Math.abs(((h2 - h1) % 360 + 540) % 360 - 180);
        if (d > 150) return true;
        for (double center = s - 300; center <= s + 300; center += 50) {
            for (double x = 100; x <= 500; x += 50) {
                double[] before = g.pointAt(center - x), after = g.pointAt(center + x);
                if (GpxRoute.metres(before[0], before[1], after[0], after[1]) < Math.max(30, 0.15 * x)) return true;
            }
        }
        return false;
    }
}
