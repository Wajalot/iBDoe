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
        final String source;               // "dgt", "dgt+osm" (DGT camera with the limit of OpenStreetMap) or "osm"

        Radar(int kind, double lat, double lon, double lat2, double lon2, int limit, String road) {
            this(kind, lat, lon, lat2, lon2, limit, road, "");
        }

        Radar(int kind, double lat, double lon, double lat2, double lon2, int limit, String road, String source) {
            this.kind = kind; this.lat = lat; this.lon = lon; this.lat2 = lat2; this.lon2 = lon2; this.limit = limit; this.road = road;
            this.source = source == null ? "" : source;
        }

        boolean fromDgt() { return source.startsWith("dgt"); }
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
                        Double.parseDouble(f[3]), Double.parseDouble(f[4]), Integer.parseInt(f[5]), f[6], f.length > 7 ? f[7].trim() : ""));
            } catch (NumberFormatException ignored) {
                // a damaged line
            }
        }
        return out;
    }

    // ---- The list of the DGT, downloaded by the app once a month (16-dic) ----

    /** The fixed cameras and the average-speed sections of the DGT (DATEX II 1.0, about 2 MB, some 60 KB with gzip). */
    static final String DGT_URL = "https://nap.dgt.es/datex2/dgt/PredefinedLocationsPublication/radares/content.xml";
    /** Checked again after this long (the DGT changes it seldom: the list of 18-dic-2025 was the same a year later). */
    static final long DGT_EVERY_MS = 30L * 24 * 3600_000L;
    /** A downloaded list with fewer fixed cameras than this is taken as broken and not used (the list of 2025 has 690). */
    static final int DGT_MIN_FIXED = 400;
    /** A camera of the DGT takes the limit of an OpenStreetMap camera this close (as brouter/radares/build_radares.py does). */
    static final double OSM_MATCH_METRES = 150;

    private static final java.util.regex.Pattern PUBLICATION = java.util.regex.Pattern.compile("publicationTime>\\s*([^<\\s]+)\\s*<");
    private static final java.util.regex.Pattern LOCATION = java.util.regex.Pattern.compile("<(?:\\w+:)?predefinedLocation\\s+id=\"([^\"]*)\"");
    private static final java.util.regex.Pattern POINT = java.util.regex.Pattern.compile(
            "<(?:\\w+:)?latitude>\\s*([-\\d.]+)\\s*</(?:\\w+:)?latitude>\\s*<(?:\\w+:)?longitude>\\s*([-\\d.]+)\\s*<");
    private static final java.util.regex.Pattern ROAD = java.util.regex.Pattern.compile("<(?:\\w+:)?roadNumber>\\s*([^<]*?)\\s*<");
    private static final java.util.regex.Pattern LINK = java.util.regex.Pattern.compile(
            "<(?:\\w+:)?value>\\s*([^<]*?)\\s*</(?:\\w+:)?value>\\s*</(?:\\w+:)?descriptor>\\s*<(?:\\w+:)?tpegDescriptorType>linkName<");

    private static final java.util.regex.Pattern TO = java.util.regex.Pattern.compile("<(?:\\w+:)?to[\\s>]");
    private static final java.util.regex.Pattern FROM = java.util.regex.Pattern.compile("<(?:\\w+:)?from[\\s>]");

    /** When the DGT published its list ("2025-12-18T09:56:52.406+01:00"), or "" if the text says nothing. */
    static String dgtPublication(String xml) {
        java.util.regex.Matcher m = PUBLICATION.matcher(xml);
        return m.find() ? m.group(1) : "";
    }

    /** The publication written in a list of the app ("# dgt 2025-12-18T…"), or "". */
    static String publicationOf(String tsv) {
        for (String line : tsv.split("\n", 6)) if (line.startsWith("# dgt ")) return line.substring(6).trim();
        return "";
    }

    /** The cameras of the DGT list: fixed ones (a point) and sections (from → to), with their road; no limit (the DGT gives none). */
    static List<Radar> parseDgt(String xml) {
        List<Radar> out = new ArrayList<>();
        java.util.regex.Matcher m = LOCATION.matcher(xml);
        List<int[]> spans = new ArrayList<>();
        while (m.find()) spans.add(new int[]{m.start(), 0});
        for (int i = 0; i < spans.size(); i++) spans.get(i)[1] = i + 1 < spans.size() ? spans.get(i + 1)[0] : xml.length();
        for (int[] sp : spans) {
            String b = xml.substring(sp[0], sp[1]);
            java.util.regex.Matcher r = ROAD.matcher(b), l = LINK.matcher(b);
            String road = r.find() ? r.group(1) : l.find() ? l.group(1) : "";
            int to = indexOf(TO, b), from = indexOf(FROM, b);
            try {
                if (to >= 0 && from >= 0) { // a section: the file has "to" first; kept as from -> to
                    double[] a = firstPoint(b, from), z = firstPoint(b, to);
                    if (a != null && z != null) out.add(new Radar(SECTION, a[0], a[1], z[0], z[1], 0, road, "dgt"));
                } else {
                    double[] p = firstPoint(b, 0);
                    if (p != null) out.add(new Radar(FIXED, p[0], p[1], 0, 0, 0, road, "dgt"));
                }
            } catch (NumberFormatException ignored) {
                // a damaged location
            }
        }
        return out;
    }

    private static int indexOf(java.util.regex.Pattern tag, String b) {
        java.util.regex.Matcher m = tag.matcher(b);
        return m.find() ? m.start() : -1;
    }

    private static double[] firstPoint(String b, int from) {
        java.util.regex.Matcher p = POINT.matcher(b);
        return p.find(from) ? new double[]{Double.parseDouble(p.group(1)), Double.parseDouble(p.group(2))} : null;
    }

    private static double metres(double lat1, double lon1, double lat2, double lon2) {
        double k = 111_320;
        return Math.hypot((lat1 - lat2) * k, (lon1 - lon2) * k * Math.cos(Math.toRadians(lat1)));
    }

    /**
     * The list of the app with a new list of the DGT: its cameras replace the DGT's of the app; each fixed one keeps the limit it had
     * (same place), or takes that of an OpenStreetMap camera of the app within 150 m (which then is not listed apart). The cameras only
     * of OpenStreetMap stay. With the same DGT list, the result is the list of the app.
     */
    static List<Radar> merge(List<Radar> app, List<Radar> dgt) {
        // where a limit of OpenStreetMap can come from: its cameras the DGT has not (with or without limit, as the build script
        // takes them) and the DGT cameras that already carry one
        List<Radar> candidates = new ArrayList<>();
        for (Radar r : app) if (r.kind == FIXED && (!r.fromDgt() || r.limit > 0)) candidates.add(r);
        java.util.Set<Radar> taken = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        List<Radar> out = new ArrayList<>();
        for (Radar d : dgt) {
            if (d.kind == SECTION) { out.add(d); continue; }
            Radar same = null, best = null;
            for (Radar r : app) if (r.kind == FIXED && r.fromDgt() && metres(d.lat, d.lon, r.lat, r.lon) < 1) { same = r; break; }
            if (same == null) {
                double bd = Double.MAX_VALUE;
                for (Radar r : candidates) {
                    double m = metres(d.lat, d.lon, r.lat, r.lon);
                    if (m < bd) { bd = m; best = r; }
                }
                if (bd > OSM_MATCH_METRES) best = null;
                if (best != null && !best.fromDgt()) taken.add(best);
            }
            int limit = same != null ? same.limit : best != null ? best.limit : 0;
            out.add(new Radar(FIXED, d.lat, d.lon, 0, 0, limit, d.road, limit > 0 ? "dgt+osm" : "dgt"));
        }
        for (Radar r : app) if (r.kind == FIXED && !r.fromDgt() && !taken.contains(r)) out.add(r);
        return out;
    }

    /** The list as the app keeps it (as build_radares.py writes it), with the publication of the DGT list in its head. */
    static String format(List<Radar> list, String publication) {
        StringBuilder sb = new StringBuilder("# iBDoe radares: DGT (nap.dgt.es) + (c) OpenStreetMap contributors, ODbL\n");
        if (publication != null && !publication.isEmpty()) sb.append("# dgt ").append(publication).append('\n');
        for (Radar r : list) {
            sb.append(r.kind == SECTION ? "T" : "F").append('\t').append(f6(r.lat)).append('\t').append(f6(r.lon)).append('\t')
                    .append(f6(r.lat2)).append('\t').append(f6(r.lon2)).append('\t').append(r.limit).append('\t').append(r.road)
                    .append('\t').append(r.source).append('\n');
        }
        return sb.toString();
    }

    /** Six decimals rounded as Python's "%.6f" does (the exact value of the double, half to even), like the list in the APK. */
    private static String f6(double v) {
        return new java.math.BigDecimal(v).setScale(6, java.math.RoundingMode.HALF_EVEN).toPlainString();
    }

    /** "2025-12-18T09:56:52.406+01:00" → "18 de diciembre de 2025" (as it came, if it is not a date). */
    static String spanishDate(String iso) {
        String[] m = {"enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre"};
        try {
            int y = Integer.parseInt(iso.substring(0, 4)), mo = Integer.parseInt(iso.substring(5, 7)), d = Integer.parseInt(iso.substring(8, 10));
            return d + " de " + m[mo - 1] + " de " + y;
        } catch (RuntimeException e) {
            return iso;
        }
    }

    static int fixedCount(List<Radar> list) {
        int n = 0;
        for (Radar r : list) if (r.kind == FIXED && r.fromDgt()) n++;
        return n;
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
