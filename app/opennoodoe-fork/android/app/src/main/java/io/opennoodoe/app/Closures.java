package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Streets closed to traffic (4-dic): marked by hand on the map of the phone (with the direction that is closed, or both), or read
 * from a city (Granada). They become no-go areas for the route engine: a closure of both directions always; a one-way closure only
 * when a route goes through it the closed way, so the open direction is still used. Pure Java.
 */
final class Closures {
    /**
     * Radius of the no-go area (m): enough to cut both carriageways of an avenue (Don Bosco, 4-dic: the point of the city on one, the other
     * 16 m away), small enough not to cut a crossing that is not right there.
     */
    static final double RADIUS = 20;
    /** A route passing this close to a closure goes through it... */
    static final double NEAR = 22;
    /** ...the closed way if its direction is within this many degrees of the closed one. */
    static final double SAME_WAY = 60;

    static final int MANUAL = 0, GRANADA = 1;

    static final class Closure {
        final String id;          // "m<time>" by hand, "gr<id>-<n>" from Granada
        final double lat, lon;
        final double bearing;     // closed direction of travel (degrees from north), or -1: both
        final String name;        // the street, or the title the city gives
        final long from, until;   // ms since 1970; 0 = no start / until removed
        final int source;
        final boolean avoid;      // false: only a warning (a partial cut from a city, a cut with hours...)
        final String kind;        // what the city calls it (total, parcial, horario, puntual, procesion); "" by hand

        Closure(String id, double lat, double lon, double bearing, String name, long from, long until, int source, boolean avoid) {
            this(id, lat, lon, bearing, name, from, until, source, avoid, "");
        }

        Closure(String id, double lat, double lon, double bearing, String name, long from, long until, int source, boolean avoid, String kind) {
            this.id = id; this.lat = lat; this.lon = lon; this.bearing = bearing; this.name = name == null ? "" : name;
            this.from = from; this.until = until; this.source = source; this.avoid = avoid; this.kind = kind == null ? "" : kind;
        }

        boolean oneWay() { return bearing >= 0; }

        boolean activeAt(long now) { return (from == 0 || now >= from) && (until == 0 || now < until); }
    }

    private Closures() {}

    /** One line per closure: id, lat, lon, bearing, from, until, source, avoid, name, kind (tabs). */
    static String format(List<Closure> list) {
        StringBuilder b = new StringBuilder();
        for (Closure c : list) {
            b.append(String.format(Locale.US, "%s\t%.7f\t%.7f\t%.1f\t%d\t%d\t%d\t%d\t%s\t%s\n", c.id, c.lat, c.lon, c.bearing, c.from, c.until, c.source,
                    c.avoid ? 1 : 0, c.name.replace('\t', ' ').replace('\n', ' '), c.kind));
        }
        return b.toString();
    }

    static List<Closure> parse(String text) {
        List<Closure> out = new ArrayList<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length < 9) continue;
            try {
                out.add(new Closure(f[0], Double.parseDouble(f[1]), Double.parseDouble(f[2]), Double.parseDouble(f[3]), f[8],
                        Long.parseLong(f[4]), Long.parseLong(f[5]), Integer.parseInt(f[6]), "1".equals(f[7]), f.length > 9 ? f[9].trim() : ""));
            } catch (NumberFormatException ignored) {
                // a damaged line
            }
        }
        return out;
    }

    static List<Closure> active(List<Closure> list, long now) {
        List<Closure> out = new ArrayList<>();
        if (list != null) for (Closure c : list) if (c.activeAt(now)) out.add(c);
        return out;
    }

    /** {lat, lon, radius} of one closure. */
    static double[] nogo(Closure c) { return new double[]{c.lat, c.lon, RADIUS}; }

    /** The no-go areas that always apply: closures of both directions to avoid. */
    static double[][] nogos(List<Closure> list) {
        List<double[]> out = new ArrayList<>();
        for (Closure c : list) if (c.avoid && !c.oneWay()) out.add(nogo(c));
        return out.toArray(new double[0][]);
    }

    /** The one-way closures (to avoid) that `route` goes through in the closed direction. Route in local metres around oLat/oLon. */
    static List<Closure> crossedTheClosedWay(List<Closure> list, NavMap.Route route, double oLat, double oLon) {
        return goneThrough(list, route, oLat, oLon, 0, true);
    }

    /**
     * The closures to avoid that `route` goes through from `fromS` metres on: closed both ways, or one way and in that direction
     * (oneWayOnly: only these). Route in local metres around oLat/oLon.
     */
    static List<Closure> goneThrough(List<Closure> list, NavMap.Route route, double oLat, double oLon, double fromS, boolean oneWayOnly) {
        List<Closure> out = new ArrayList<>();
        if (route == null || list == null) return out;
        for (Closure c : list) {
            if (!c.avoid || (oneWayOnly && !c.oneWay())) continue;
            double pe = (c.lon - oLon) * NavMap.M_PER_DEG_LON, pn = (c.lat - oLat) * NavMap.M_PER_DEG_LAT;
            for (int i = 0; i + 1 < route.e.length; i++) {
                if (route.cum[i + 1] < fromS) continue;
                double ax = route.e[i], ay = route.n[i], dx = route.e[i + 1] - ax, dy = route.n[i + 1] - ay;
                double len2 = dx * dx + dy * dy;
                if (len2 < 0.01) continue;
                double t = Math.max(0, Math.min(1, ((pe - ax) * dx + (pn - ay) * dy) / len2));
                if (route.cum[i] + t * Math.sqrt(len2) < fromS) continue; // that bit is already behind
                if (Math.hypot(ax + t * dx - pe, ay + t * dy - pn) > NEAR) continue;
                double seg = Math.toDegrees(Math.atan2(dx, dy));
                if (!c.oneWay() || Math.abs(LiveRouter.angleDiff(seg, c.bearing)) <= SAME_WAY) { out.add(c); break; }
            }
        }
        return out;
    }

    /** No-go areas without those around the start or the end (BRouter gives up when a waypoint is inside one). */
    static double[][] withoutEnds(double[][] nogos, double[] from, double[] to) {
        if (nogos == null) return null;
        List<double[]> out = new ArrayList<>();
        for (double[] g : nogos) {
            if (metres(g[0], g[1], from[0], from[1]) < g[2] + 5 || metres(g[0], g[1], to[0], to[1]) < g[2] + 5) continue;
            out.add(g);
        }
        return out.toArray(new double[0][]);
    }

    /** The points of a route (start, places to pass, end) without the places to pass that fall inside a no-go area. */
    static List<double[]> dropViasInside(List<double[]> points, double[][] nogos) {
        if (nogos == null || nogos.length == 0 || points.size() < 3) return points;
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            double[] p = points.get(i);
            boolean inside = false;
            if (i > 0 && i < points.size() - 1) for (double[] g : nogos) if (metres(g[0], g[1], p[0], p[1]) < g[2] + 5) { inside = true; break; }
            if (!inside) out.add(p);
        }
        return out;
    }

    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double k = Math.cos(Math.toRadians((lat1 + lat2) / 2));
        return Math.hypot((lon2 - lon1) * 111_320 * k, (lat2 - lat1) * 111_320);
    }

    /** The nearest closure to a point (lat/lon) within `maxMetres`, or null. */
    static Closure nearest(List<Closure> list, double lat, double lon, double maxMetres) {
        Closure best = null;
        double bd = maxMetres;
        if (list != null) for (Closure c : list) { double d = metres(c.lat, c.lon, lat, lon); if (d <= bd) { bd = d; best = c; } }
        return best;
    }

    /** "hacia el norte", "hacia el sureste"... for the list of closures. */
    static String towards(double bearing) {
        String[] w = {"el norte", "el noreste", "el este", "el sureste", "el sur", "el suroeste", "el oeste", "el noroeste"};
        int i = (int) Math.round(((bearing % 360) + 360) % 360 / 45.0) % 8;
        return "hacia " + w[i];
    }
}
