package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.List;

/**
 * Fixed speed cameras and average-speed sections (res/raw/radares.tsv, made by brouter/radares/build_radares.py from the DGT list and
 * OpenStreetMap), and which of them a route passes. Pure Java.
 */
final class Radars {
    static final int FIXED = 0, SECTION = 1;
    /** A camera this close to the route line is on the route (the other carriageway of a dual road is usually farther). */
    static final double ON_ROUTE_METRES = 20;

    static final class Radar {
        final int kind;
        final double lat, lon, lat2, lon2; // a section ends at lat2/lon2
        final int limit;                   // km/h, 0 = unknown
        final String road;

        Radar(int kind, double lat, double lon, double lat2, double lon2, int limit, String road) {
            this.kind = kind; this.lat = lat; this.lon = lon; this.lat2 = lat2; this.lon2 = lon2; this.limit = limit; this.road = road;
        }
    }

    /** A camera on the route: where it is along the route (metres), and for a section where it ends. */
    static final class OnRoute {
        final Radar radar;
        final double s, end;

        OnRoute(Radar radar, double s, double end) { this.radar = radar; this.s = s; this.end = end; }
    }

    private Radars() {}

    static List<Radar> parse(String tsv) {
        List<Radar> out = new ArrayList<>();
        for (String line : tsv.split("\n")) {
            if (line.startsWith("#") || line.trim().isEmpty()) continue;
            String[] f = line.split("\t", -1);
            if (f.length < 7) continue;
            try {
                out.add(new Radar("T".equals(f[0]) ? SECTION : FIXED, Double.parseDouble(f[1]), Double.parseDouble(f[2]),
                        Double.parseDouble(f[3]), Double.parseDouble(f[4]), Integer.parseInt(f[5]), f[6]));
            } catch (NumberFormatException ignored) {
                // a damaged line
            }
        }
        return out;
    }

    /** The cameras on a route (local metres around originLat/originLon), in the order they come. */
    static List<OnRoute> along(List<Radar> all, NavMap.Route route, double originLat, double originLon) {
        List<OnRoute> out = new ArrayList<>();
        if (route == null || all == null) return out;
        double minE = Double.MAX_VALUE, maxE = -Double.MAX_VALUE, minN = Double.MAX_VALUE, maxN = -Double.MAX_VALUE;
        for (int i = 0; i < route.e.length; i++) {
            minE = Math.min(minE, route.e[i]); maxE = Math.max(maxE, route.e[i]);
            minN = Math.min(minN, route.n[i]); maxN = Math.max(maxN, route.n[i]);
        }
        double m = 100;
        for (Radar r : all) {
            double e = (r.lon - originLon) * NavMap.M_PER_DEG_LON, n = (r.lat - originLat) * NavMap.M_PER_DEG_LAT;
            if (e < minE - m || e > maxE + m || n < minN - m || n > maxN + m) continue;
            double[] p = route.project(e, n, 0);
            if (p[1] > ON_ROUTE_METRES) continue;
            double end = p[0];
            if (r.kind == SECTION) {
                double e2 = (r.lon2 - originLon) * NavMap.M_PER_DEG_LON, n2 = (r.lat2 - originLat) * NavMap.M_PER_DEG_LAT;
                double[] q = route.project(e2, n2, p[0]);
                if (q[1] > ON_ROUTE_METRES * 2 || q[0] <= p[0]) continue; // the section goes the other way, or the route leaves it
                end = q[0];
            }
            out.add(new OnRoute(r, p[0], end));
        }
        out.sort((a, b) -> Double.compare(a.s, b.s));
        return out;
    }

    /** What the voice says when a camera is `metres` ahead. */
    static String spoken(Radar r, int metres) {
        String d = metres >= 1000 ? "un kilómetro" : metres + " metros";
        if (r.kind == SECTION) return "Tramo de velocidad media a " + d + (r.limit > 0 ? ". Límite " + r.limit + "." : ".");
        return "Radar fijo a " + d + (r.limit > 0 ? ". Límite " + r.limit + "." : ".");
    }
}
