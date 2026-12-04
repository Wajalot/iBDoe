package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Traffic incidents of the DGT live (DATEX II 3.7, https://nap.dgt.es/datex2/v3/dgt/SituationPublication/datex2_v37.xml, all of Spain
 * except Catalonia and the Basque Country): roadworks, closures, accidents, stopped vehicles, fog... and which of them are on a route.
 * Pure Java (read with regular expressions: the file is small, about 140 KB).
 */
final class Incidents {
    static final String URL = "https://nap.dgt.es/datex2/v3/dgt/SituationPublication/datex2_v37.xml";
    /** An incident this close to the route line is on the route. */
    static final double ON_ROUTE_METRES = 60;

    static final class Incident {
        final String id, what, road, town;
        final double[] lat, lon; // one point, or the two ends of a stretch
        final boolean closed;    // the road or the carriageway is closed
        final double reach;      // on a route if this close to it (m): the roads of the DGT 60, the streets of a city less

        Incident(String id, String what, String road, String town, double[] lat, double[] lon, boolean closed) {
            this(id, what, road, town, lat, lon, closed, ON_ROUTE_METRES);
        }

        Incident(String id, String what, String road, String town, double[] lat, double[] lon, boolean closed, double reach) {
            this.id = id; this.what = what; this.road = road; this.town = town; this.lat = lat; this.lon = lon; this.closed = closed; this.reach = reach;
        }
    }

    static final class OnRoute {
        final Incident incident;
        final double s;

        OnRoute(Incident incident, double s) { this.incident = incident; this.s = s; }
    }

    private Incidents() {}

    private static final Pattern RECORD = Pattern.compile("<sit:situationRecord xsi:type=\"sit:(\\w+)\" id=\"([^\"]+)\"(.*?)</sit:situationRecord>", Pattern.DOTALL);
    private static final Pattern POINT = Pattern.compile("<loc:latitude>([-0-9.]+)</loc:latitude>\\s*<loc:longitude>([-0-9.]+)</loc:longitude>");

    private static String tag(String body, String name) {
        Matcher m = Pattern.compile("<" + name + ">([^<]*)</" + name + ">").matcher(body);
        return m.find() ? m.group(1).trim() : null;
    }

    static List<Incident> parse(String xml) {
        List<Incident> out = new ArrayList<>();
        Matcher m = RECORD.matcher(xml);
        while (m.find()) {
            String body = m.group(3);
            String status = tag(body, "com:validityStatus");
            if (status != null && !status.equals("active")) continue;
            List<double[]> pts = new ArrayList<>();
            Matcher p = POINT.matcher(body);
            while (p.find()) {
                try { pts.add(new double[]{Double.parseDouble(p.group(1)), Double.parseDouble(p.group(2))}); } catch (NumberFormatException ignored) { /* skip */ }
            }
            if (pts.isEmpty()) continue;
            double[] la = new double[pts.size()], lo = new double[pts.size()];
            for (int i = 0; i < la.length; i++) { la[i] = pts.get(i)[0]; lo[i] = pts.get(i)[1]; }
            String cause = tag(body, "sit:causeType");
            String detail = null;
            Matcher d = Pattern.compile("<sit:detailedCauseType>\\s*<sit:\\w+>(\\w+)<").matcher(body);
            if (d.find()) detail = d.group(1);
            String manage = tag(body, "sit:roadOrCarriagewayOrLaneManagementType");
            String road = tag(body, "loc:roadName");
            String town = tag(body, "lse:municipality");
            boolean closed = "roadClosed".equals(manage) || "carriagewayClosures".equals(manage);
            out.add(new Incident(m.group(2), describe(cause, detail, manage), road == null ? "" : road, town == null ? "" : town, la, lo, closed));
        }
        return out;
    }

    /** In Spanish, as the voice says it: "obras con carril cortado", "accidente", "niebla"... */
    static String describe(String cause, String detail, String manage) {
        String base;
        String k = detail != null ? detail : cause != null ? cause : "";
        switch (k) {
            case "roadworks": base = "obras"; break;
            case "vehicleStuck": base = "vehículo detenido"; break;
            case "vehicleOnFire": base = "vehículo ardiendo"; break;
            case "objectOnTheRoad": base = "obstáculo en la calzada"; break;
            case "accident": base = "accidente"; break;
            case "fog": base = "niebla"; break;
            case "frost": case "ice": case "blackIce": base = "hielo"; break;
            case "snowfall": case "snow": base = "nieve"; break;
            case "flooding": base = "inundación"; break;
            case "rockfalls": base = "desprendimientos"; break;
            case "slowTraffic": base = "tráfico lento"; break;
            case "queuingTraffic": case "stationaryTraffic": base = "retención"; break;
            case "damagedRoadSurface": base = "firme en mal estado"; break;
            default:
                base = "roadMaintenance".equals(cause) ? "obras" : "accident".equals(cause) ? "accidente" : "poorEnvironment".equals(cause) ? "mal tiempo" : "incidencia";
        }
        if (manage == null) return base;
        switch (manage) {
            case "roadClosed": return base + ", carretera cortada";
            case "carriagewayClosures": return base + ", calzada cortada";
            case "laneClosures": return base + " con carril cortado";
            case "singleAlternateLineTraffic": return base + " con paso alternativo";
            case "narrowLanes": return base + " con carriles estrechos";
            case "lanesDeviated": return base + " con desvío de carril";
            default: return base;
        }
    }

    /** The incidents on a route (local metres around originLat/originLon), in the order they come. */
    static List<OnRoute> along(List<Incident> all, NavMap.Route route, double originLat, double originLon) {
        List<OnRoute> out = new ArrayList<>();
        if (route == null || all == null) return out;
        double minE = Double.MAX_VALUE, maxE = -Double.MAX_VALUE, minN = Double.MAX_VALUE, maxN = -Double.MAX_VALUE;
        for (int i = 0; i < route.e.length; i++) {
            minE = Math.min(minE, route.e[i]); maxE = Math.max(maxE, route.e[i]);
            minN = Math.min(minN, route.n[i]); maxN = Math.max(maxN, route.n[i]);
        }
        double m = 200;
        for (Incident inc : all) {
            double best = Double.MAX_VALUE;
            for (int i = 0; i < inc.lat.length; i++) {
                double e = (inc.lon[i] - originLon) * NavMap.M_PER_DEG_LON, n = (inc.lat[i] - originLat) * NavMap.M_PER_DEG_LAT;
                if (e < minE - m || e > maxE + m || n < minN - m || n > maxN + m) continue;
                double[] p = route.project(e, n, 0);
                if (p[1] <= inc.reach) best = Math.min(best, p[0]); // a stretch: where the route meets it first
            }
            if (best < Double.MAX_VALUE) out.add(new OnRoute(inc, best));
        }
        out.sort((a, b) -> Double.compare(a.s, b.s));
        return out;
    }

    /** "Atención: obras con carril cortado a 2 kilómetros, en la A-92." */
    static String spoken(Incident i, int metres) {
        String d = metres >= 1500 ? String.format(Locale.US, "%d kilómetros", Math.round(metres / 1000f)) : metres >= 950 ? "un kilómetro" : metres + " metros";
        // a road of the DGT is "la A-92"; a street already says what it is ("en avenida Don Bosco", "en Gran Vía de Colón")
        String where = i.road.isEmpty() ? "" : i.road.matches("\\p{L}{1,5}-.*") ? ", en la " + i.road : ", en " + i.road;
        return "Atención: " + i.what + " a " + d + where + ".";
    }
}
