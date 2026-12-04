package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A route designed elsewhere (MyRouteApp, Kurviger, Calimoto...) and saved as GPX: the line to follow (the track, or the route points
 * when there is no track) and the named points along it ("Puerto de San Rafael (1564m)"). Pure Java.
 */
final class GpxRoute {
    static final class Named {
        final String name;
        final double lat, lon;

        Named(String name, double lat, double lon) { this.name = name; this.lat = lat; this.lon = lon; }
    }

    final String name;
    final double[] lat, lon, cum;   // the line and the metres along it
    final boolean fromTrack;         // false: only route points (sparse), the road between them is up to the route engine
    final List<Named> named;

    private GpxRoute(String name, double[] lat, double[] lon, boolean fromTrack, List<Named> named) {
        this.name = name; this.lat = lat; this.lon = lon; this.fromTrack = fromTrack; this.named = named;
        cum = new double[lat.length];
        for (int i = 1; i < lat.length; i++) cum[i] = cum[i - 1] + metres(lat[i - 1], lon[i - 1], lat[i], lon[i]);
    }

    double length() { return cum[cum.length - 1]; }

    /** Distance in metres between two points (equirectangular: plenty for points close together). */
    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double k = Math.cos(Math.toRadians((lat1 + lat2) / 2));
        return Math.hypot((lat2 - lat1) * 111_200, (lon2 - lon1) * 111_320 * k);
    }

    /** {lat, lon} at `s` metres along the line. */
    double[] pointAt(double s) {
        if (s <= 0) return new double[]{lat[0], lon[0]};
        if (s >= length()) return new double[]{lat[lat.length - 1], lon[lon.length - 1]};
        int lo = 0, hi = cum.length - 1;
        while (hi - lo > 1) { int mid = (lo + hi) >>> 1; if (cum[mid] <= s) lo = mid; else hi = mid; }
        double seg = cum[hi] - cum[lo], f = seg <= 0 ? 0 : (s - cum[lo]) / seg;
        return new double[]{lat[lo] + (lat[hi] - lat[lo]) * f, lon[lo] + (lon[hi] - lon[lo]) * f};
    }

    private static final Pattern ATTR = Pattern.compile("(\\w+)\\s*=\\s*[\"']([^\"']*)[\"']");

    private static double[] latLon(String attrs) {
        double la = Double.NaN, lo = Double.NaN;
        Matcher a = ATTR.matcher(attrs);
        while (a.find()) {
            if (a.group(1).equals("lat")) la = Double.parseDouble(a.group(2));
            else if (a.group(1).equals("lon")) lo = Double.parseDouble(a.group(2));
        }
        return Double.isNaN(la) || Double.isNaN(lo) ? null : new double[]{la, lo};
    }

    static String unescape(String s) {
        if (s == null) return null;
        String t = s.replace("<![CDATA[", "").replace("]]>", "");
        Matcher m = Pattern.compile("&#(x?)([0-9a-fA-F]+);").matcher(t);
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(new String(Character.toChars(Integer.parseInt(m.group(2), m.group(1).isEmpty() ? 10 : 16)))));
        m.appendTail(b);
        return b.toString().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&").trim();
    }

    /** Reads a GPX file. Throws IllegalArgumentException when there is no line to follow. */
    static GpxRoute parse(String xml) {
        List<double[]> track = new ArrayList<>();
        Matcher t = Pattern.compile("<trkpt\\b([^>]*?)(/>|>)").matcher(xml);
        while (t.find()) { double[] p = latLon(t.group(1)); if (p != null) track.add(p); }
        List<double[]> rte = new ArrayList<>();
        List<Named> named = new ArrayList<>();
        Matcher r = Pattern.compile("<(rtept|wpt)\\b([^>]*?)(?:/>|>(.*?)</\\1>)", Pattern.DOTALL).matcher(xml);
        while (r.find()) {
            double[] p = latLon(r.group(2));
            if (p == null) continue;
            if (r.group(1).equals("rtept")) rte.add(p);
            String body = r.group(3);
            if (body == null) continue;
            Matcher n = Pattern.compile("<name>(.*?)</name>", Pattern.DOTALL).matcher(body);
            if (n.find()) {
                String nm = unescape(n.group(1));
                if (nm != null && !nm.isEmpty()) {
                    boolean dup = false;
                    for (Named x : named) if (x.name.equals(nm) && metres(x.lat, x.lon, p[0], p[1]) < 50) dup = true;
                    if (!dup) named.add(new Named(nm, p[0], p[1]));
                }
            }
        }
        String title = null;
        Matcher tn = Pattern.compile("<(?:trk|rte)>\\s*<name>(.*?)</name>", Pattern.DOTALL).matcher(xml);
        if (tn.find()) title = unescape(tn.group(1));
        if (title == null) {
            Matcher mn = Pattern.compile("<metadata>.*?<name>(.*?)</name>", Pattern.DOTALL).matcher(xml);
            if (mn.find()) title = unescape(mn.group(1));
        }
        boolean fromTrack = track.size() >= 2;
        List<double[]> line = fromTrack ? track : rte;
        if (line.size() < 2) throw new IllegalArgumentException("el GPX no trae ningún trazado ni puntos de ruta");
        // drop repeated points (some apps write each point twice)
        List<double[]> clean = new ArrayList<>();
        for (double[] p : line) if (clean.isEmpty() || metres(clean.get(clean.size() - 1)[0], clean.get(clean.size() - 1)[1], p[0], p[1]) > 0.5) clean.add(p);
        double[] la = new double[clean.size()], lo = new double[clean.size()];
        for (int i = 0; i < la.length; i++) { la[i] = clean.get(i)[0]; lo[i] = clean.get(i)[1]; }
        return new GpxRoute(title == null || title.isEmpty() ? "Ruta GPX" : title, la, lo, fromTrack, named);
    }

    /**
     * The same route ridden the other way (a ride recorded from A to B, to go back from B to A): the line backwards, the same named
     * points (the plan places them along the route, so they come in the new order).
     */
    GpxRoute reversed() {
        double[] la = new double[lat.length], lo = new double[lon.length];
        for (int i = 0; i < la.length; i++) { la[i] = lat[lat.length - 1 - i]; lo[i] = lon[lon.length - 1 - i]; }
        return new GpxRoute(name, la, lo, fromTrack, named);
    }

    /** The places of the route to make the route engine follow it: start, end and one every `spacing` metres. */
    List<Double> viaSpots(double spacing) {
        List<Double> out = new ArrayList<>();
        if (!fromTrack) { // only route points: all of them, they are the shape the designer chose
            for (double c : cum) out.add(c);
            return out;
        }
        int n = Math.max(1, (int) Math.round(length() / spacing));
        for (int i = 0; i <= n; i++) out.add(length() * i / n);
        return out;
    }

    /** "Puerto de San Rafael (1564m)" said aloud: "Puerto de San Rafael, 1564 metros". */
    static String spoken(String name) {
        return name.replaceAll("\\s*\\((\\d+)\\s*m\\)", ", $1 metros").replaceAll("\\s+", " ").trim();
    }
}
