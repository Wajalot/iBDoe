package io.opennoodoe.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phone-side map for the Noodoe round screen: a route in local metres, a heading-up view of it and the bitmap that is
 * uploaded to the display ("best fit" / 2D fields). The display draws the blue position dot itself at (X, Y).
 * Route and View are plain Java (unit tested on the PC); render() needs Android graphics.
 */
final class NavMap {
    private NavMap() {}

    /** Same constants as brouter/render_frames.py and ReplayRoute (Granada), so metre positions of the turns match. */
    /** Metres per degree of longitude at the latitude of the origin of the local metres (88.300 at Granada); see NoodoeService.setOrigin. */
    static volatile double M_PER_DEG_LON = 88300;
    static final double M_PER_DEG_LAT = 111200;
    static final int SIZE = 480, CENTER = 240;
    /** Metres per pixel of the rendered image (480 px ~ 456 m). */
    static final double MPP = 0.95;
    /** Close view (2D page): twice the zoom of the detail page, 105 px = 50 m. */
    static final double MPP_OVERVIEW = 0.475;

    /** Route polyline in metres east/north of its first point, with cumulative distance. */
    static final class Route {
        final double[] e, n, cum;
        final double lat0, lon0;
        final double total;

        Route(double[] lat, double[] lon) {
            int count = lat.length;
            if (count < 2) throw new IllegalArgumentException("route needs at least 2 points");
            lat0 = lat[0];
            lon0 = lon[0];
            e = new double[count];
            n = new double[count];
            cum = new double[count];
            for (int i = 0; i < count; i++) {
                e[i] = (lon[i] - lon0) * M_PER_DEG_LON;
                n[i] = (lat[i] - lat0) * M_PER_DEG_LAT;
                if (i > 0) cum[i] = cum[i - 1] + Math.hypot(e[i] - e[i - 1], n[i] - n[i - 1]);
            }
            total = cum[count - 1];
        }

        static Route parse(String gpx) {
            List<double[]> pts = new ArrayList<>();
            Matcher m = Pattern.compile("<trkpt ([^>]*)>").matcher(gpx);
            Pattern attr = Pattern.compile("(\\w+)=\"([^\"]+)\"");
            while (m.find()) {
                double lat = Double.NaN, lon = Double.NaN;
                Matcher a = attr.matcher(m.group(1));
                while (a.find()) {
                    if (a.group(1).equals("lat")) lat = Double.parseDouble(a.group(2));
                    if (a.group(1).equals("lon")) lon = Double.parseDouble(a.group(2));
                }
                if (!Double.isNaN(lat) && !Double.isNaN(lon)) pts.add(new double[]{lat, lon});
            }
            double[] lat = new double[pts.size()], lon = new double[pts.size()];
            for (int i = 0; i < lat.length; i++) { lat[i] = pts.get(i)[0]; lon[i] = pts.get(i)[1]; }
            return new Route(lat, lon);
        }

        private Route(double[] e, double[] n, double[] cum, double lat0, double lon0) {
            this.e = e; this.n = n; this.cum = cum; this.lat0 = lat0; this.lon0 = lon0;
            this.total = cum[cum.length - 1];
        }

        /** OSM speed limits along the route (from BRouter): {metres where each stretch ends, km/h or 0 if not known}, in order; or null. */
        double[][] limits;
        /** Where the route goes round a roundabout (OSM junction=roundabout|circular, from BRouter): {metres in, metres out}; or null. */
        double[][] rings;

        /** The roundabout the route enters within `margin` metres of s ({metres in, metres out}), or null. */
        double[] ringNear(double s, double margin) {
            if (rings == null) return null;
            for (double[] g : rings) if (Math.abs(g[0] - s) <= margin) return g;
            return null;
        }

        /** The OSM speed limit at s metres of the route, in km/h; 0 if not known. */
        int limitAt(double s) {
            if (limits == null) return 0;
            for (double[] l : limits) if (s <= l[0]) return (int) l[1];
            return 0;
        }

        /** The part of the route between s0 and s1 metres, same origin (so the road data still fits); its own distance starts at 0. */
        Route slice(double s0, double s1) {
            s0 = Math.max(0, s0); s1 = Math.min(total, s1);
            if (s1 - s0 < 1) throw new IllegalArgumentException("empty slice");
            List<double[]> pts = new ArrayList<>();
            pts.add(pointAt(s0));
            for (int i = 0; i < cum.length; i++) if (cum[i] > s0 + 0.5 && cum[i] < s1 - 0.5) pts.add(new double[]{e[i], n[i]});
            pts.add(pointAt(s1));
            double[] ne = new double[pts.size()], nn = new double[pts.size()], nc = new double[pts.size()];
            for (int i = 0; i < ne.length; i++) {
                ne[i] = pts.get(i)[0]; nn[i] = pts.get(i)[1];
                if (i > 0) nc[i] = nc[i - 1] + Math.hypot(ne[i] - ne[i - 1], nn[i] - nn[i - 1]);
            }
            return new Route(ne, nn, nc, lat0, lon0);
        }

        /** Parses a GPX with the origin of another route (so both fit the same road data). */
        static Route parseAt(String gpx, double lat0, double lon0) {
            Route r = parse(gpx);
            double[] e = new double[r.e.length], n = new double[r.e.length];
            for (int i = 0; i < e.length; i++) {
                e[i] = r.e[i] + (r.lon0 - lon0) * M_PER_DEG_LON;
                n[i] = r.n[i] + (r.lat0 - lat0) * M_PER_DEG_LAT;
            }
            return new Route(e, n, r.cum, lat0, lon0);
        }

        /** This route followed by b (same origin); b's first point is dropped when it coincides with our last. */
        Route concat(Route b) {
            int skip = Math.hypot(b.e[0] - e[e.length - 1], b.n[0] - n[n.length - 1]) < 0.5 ? 1 : 0;
            int count = e.length + b.e.length - skip;
            double[] ne = new double[count], nn = new double[count], nc = new double[count];
            for (int i = 0; i < count; i++) {
                ne[i] = i < e.length ? e[i] : b.e[i - e.length + skip];
                nn[i] = i < e.length ? n[i] : b.n[i - e.length + skip];
                if (i > 0) nc[i] = nc[i - 1] + Math.hypot(ne[i] - ne[i - 1], nn[i] - nn[i - 1]);
            }
            Route out = new Route(ne, nn, nc, lat0, lon0);
            double by = out.total - b.total; // b's limits and roundabouts move by everything in front of it
            if (b.limits != null) {
                out.limits = new double[b.limits.length][];
                for (int i = 0; i < b.limits.length; i++) out.limits[i] = new double[]{b.limits[i][0] + by, b.limits[i][1]};
            }
            if (b.rings != null) {
                out.rings = new double[b.rings.length][];
                for (int i = 0; i < b.rings.length; i++) out.rings[i] = new double[]{b.rings[i][0] + by, b.rings[i][1] + by};
            }
            return out;
        }

        /** Nearest point of the route to (pe, pn) among the parts at or after fromS - 5 m: {metres along the route, distance to it}. */
        double[] project(double pe, double pn, double fromS) {
            double bestS = fromS, bestD = Double.MAX_VALUE;
            for (int i = 0; i + 1 < e.length; i++) {
                if (cum[i + 1] < fromS - 5) continue;
                double dx = e[i + 1] - e[i], dy = n[i + 1] - n[i], len2 = dx * dx + dy * dy;
                double t = len2 <= 0 ? 0 : Math.max(0, Math.min(1, ((pe - e[i]) * dx + (pn - n[i]) * dy) / len2));
                double d = Math.hypot(pe - (e[i] + t * dx), pn - (n[i] + t * dy));
                if (d < bestD) { bestD = d; bestS = cum[i] + t * Math.sqrt(len2); }
            }
            return new double[]{Math.max(bestS, fromS), bestD}; // never backwards
        }

        /**
         * Like {@link #project}, but only along the next `ahead` metres from fromS: a route that passes close to itself again later (a
         * loop that ends where it starts, an out-and-back on the same road) is followed where the rider is, not where it comes back
         * (4-dic: a loop started 119 m from its end said "arrived" at once).
         */
        double[] projectAhead(double pe, double pn, double fromS, double ahead) {
            double bestS = fromS, bestD = Double.MAX_VALUE;
            for (int i = 0; i + 1 < e.length; i++) {
                if (cum[i + 1] < fromS - 5) continue;
                if (cum[i] > fromS + ahead) break;
                double dx = e[i + 1] - e[i], dy = n[i + 1] - n[i], len2 = dx * dx + dy * dy;
                double t = len2 <= 0 ? 0 : Math.max(0, Math.min(1, ((pe - e[i]) * dx + (pn - n[i]) * dy) / len2));
                double d = Math.hypot(pe - (e[i] + t * dx), pn - (n[i] + t * dy));
                if (d < bestD) { bestD = d; bestS = cum[i] + t * Math.sqrt(len2); }
            }
            return new double[]{Math.max(bestS, fromS), bestD};
        }

        /**
         * At the end of the route, `sp` metres along it and at (pe, pn): its last 25 m, or within 30 m of its last point when the end is
         * near along the route too (a loop ends next to where it starts: being there at the start is not arriving).
         */
        boolean atTheEnd(double sp, double pe, double pn) {
            double left = total - sp;
            if (left < 25 && (sp > 20 || total < 60)) return true;
            double toEnd = Math.hypot(pe - e[e.length - 1], pn - n[n.length - 1]);
            return toEnd < 30 && left < Math.max(30, Math.min(500, total / 2));
        }

        /** Index of the last vertex whose cumulative distance is <= s. */
        int indexAt(double s) {
            int lo = 0, hi = cum.length - 1;
            while (lo < hi) {
                int mid = (lo + hi + 1) >>> 1;
                if (cum[mid] <= s) lo = mid; else hi = mid - 1;
            }
            return Math.min(lo, cum.length - 2);
        }

        /** {east, north} metres at s metres along the route (clamped to the ends). */
        double[] pointAt(double s) {
            s = Math.max(0, Math.min(total, s));
            int i = indexAt(s);
            double seg = cum[i + 1] - cum[i];
            double f = seg <= 0 ? 0 : (s - cum[i]) / seg;
            return new double[]{e[i] + (e[i + 1] - e[i]) * f, n[i] + (n[i + 1] - n[i]) * f};
        }

        /** Travel direction in degrees clockwise from north, looking a little behind and ahead of s. */
        double bearingAt(double s) {
            double[] a = pointAt(Math.max(0, s - 8)), b = pointAt(Math.min(total, s + 25));
            double deg = Math.toDegrees(Math.atan2(b[0] - a[0], b[1] - a[1]));
            return (deg + 360) % 360;
        }
    }

    /** Road network (OpenStreetMap, RDS1 file) in the same local metres as the route. */
    static final class Roads {
        final String[] name;  // per way: street name or null
        final int[] cls;      // per way: 0 major, 1 secondary/tertiary, 2 residential, 3 service/pedestrian
        final int[] start;    // per way: first index in e/n; way i spans start[i] .. start[i+1]-1
        final float[] e, n;
        final float[] minE, maxE, minN, maxN;

        private Roads(int[] cls, int[] start, float[] e, float[] n, String[] name) {
            this.name = name; this.cls = cls; this.start = start; this.e = e; this.n = n;
            int w = cls.length;
            minE = new float[w]; maxE = new float[w]; minN = new float[w]; maxN = new float[w];
            for (int i = 0; i < w; i++) {
                float a = Float.MAX_VALUE, b = -Float.MAX_VALUE, c = Float.MAX_VALUE, d = -Float.MAX_VALUE;
                for (int k = start[i]; k < start[i + 1]; k++) {
                    a = Math.min(a, e[k]); b = Math.max(b, e[k]); c = Math.min(c, n[k]); d = Math.max(d, n[k]);
                }
                minE[i] = a; maxE[i] = b; minN[i] = c; maxN[i] = d;
            }
        }

        static Roads parse(byte[] data, double lat0, double lon0) {
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            if (data.length < 8 || b.get() != 'R' || b.get() != 'D' || b.get() != 'S') {
                throw new IllegalArgumentException("not an RDS road file");
            }
            int version = b.get();
            if (version != '1' && version != '2') throw new IllegalArgumentException("unknown RDS version");
            int ways = b.getInt();
            int[] cls = new int[ways], start = new int[ways + 1];
            String[] names = new String[ways];
            java.util.ArrayList<float[]> chunks = new java.util.ArrayList<>();
            int total = 0;
            for (int i = 0; i < ways; i++) {
                cls[i] = b.get() & 0xFF;
                int count = b.getShort() & 0xFFFF;
                float[] pe = new float[count], pn = new float[count];
                long la = b.getInt(), lo = b.getInt();
                for (int k = 0; k < count; k++) {
                    if (k > 0) { la += b.getShort(); lo += b.getShort(); }
                    pe[k] = (float) ((lo / 1e6 - lon0) * M_PER_DEG_LON);
                    pn[k] = (float) ((la / 1e6 - lat0) * M_PER_DEG_LAT);
                }
                if (version == '2') {
                    int len = b.get() & 0xFF;
                    if (len > 0) {
                        byte[] raw = new byte[len];
                        b.get(raw);
                        names[i] = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
                    }
                }
                chunks.add(pe); chunks.add(pn);
                start[i] = total;
                total += count;
            }
            start[ways] = total;
            float[] e = new float[total], n = new float[total];
            for (int i = 0; i < ways; i++) {
                System.arraycopy(chunks.get(2 * i), 0, e, start[i], start[i + 1] - start[i]);
                System.arraycopy(chunks.get(2 * i + 1), 0, n, start[i], start[i + 1] - start[i]);
            }
            return new Roads(cls, start, e, n, names);
        }

        int wayCount() { return cls.length; }

        /** One road set made of several (tiles read with the same origin). */
        static Roads merge(java.util.List<Roads> list) {
            int w = 0, pts = 0;
            for (Roads r : list) { w += r.cls.length; pts += r.e.length; }
            int[] cls = new int[w], start = new int[w + 1];
            float[] e = new float[pts], n = new float[pts];
            String[] names = new String[w];
            int wi = 0, pi = 0;
            for (Roads r : list) {
                System.arraycopy(r.cls, 0, cls, wi, r.cls.length);
                System.arraycopy(r.name, 0, names, wi, r.name.length);
                for (int i = 0; i < r.cls.length; i++) start[wi + i] = pi + r.start[i];
                System.arraycopy(r.e, 0, e, pi, r.e.length);
                System.arraycopy(r.n, 0, n, pi, r.n.length);
                wi += r.cls.length;
                pi += r.e.length;
            }
            start[w] = pts;
            return new Roads(cls, start, e, n, names);
        }

        /**
         * The nearest point of a street (not a path nor a service road) to (pe, pn) within maxD metres: {e, n, bearing of the street there
         * (degrees), way index}, or null.
         */
        double[] nearest(double pe, double pn, double maxD) {
            double[] best = null;
            double bestD = maxD;
            for (int i = 0; i < cls.length; i++) {
                if (cls[i] == 3) continue;
                if (maxE[i] < pe - maxD || minE[i] > pe + maxD || maxN[i] < pn - maxD || minN[i] > pn + maxD) continue;
                for (int k = start[i]; k + 1 < start[i + 1]; k++) {
                    double dx = e[k + 1] - e[k], dy = n[k + 1] - n[k];
                    double len2 = dx * dx + dy * dy;
                    if (len2 < 0.25) continue;
                    double t = Math.max(0, Math.min(1, ((pe - e[k]) * dx + (pn - n[k]) * dy) / len2));
                    double qe = e[k] + t * dx, qn = n[k] + t * dy, d = Math.hypot(pe - qe, pn - qn);
                    if (d >= bestD) continue;
                    bestD = d;
                    best = new double[]{qe, qn, (Math.toDegrees(Math.atan2(dx, dy)) + 360) % 360, i};
                }
            }
            return best;
        }

        /** Name of the nearest named street within 16 m that runs roughly along the heading (either way), or null. */
        String streetAt(double pe, double pn, double headingDeg) {
            String best = null;
            double bestD = 16;
            for (int i = 0; i < cls.length; i++) {
                if (name[i] == null || cls[i] == 3) continue;
                if (maxE[i] < pe - 16 || minE[i] > pe + 16 || maxN[i] < pn - 16 || minN[i] > pn + 16) continue;
                for (int k = start[i]; k + 1 < start[i + 1]; k++) {
                    double dx = e[k + 1] - e[k], dy = n[k + 1] - n[k];
                    double len2 = dx * dx + dy * dy;
                    if (len2 < 1) continue;
                    double t = Math.max(0, Math.min(1, ((pe - e[k]) * dx + (pn - n[k]) * dy) / len2));
                    double d = Math.hypot(pe - (e[k] + t * dx), pn - (n[k] + t * dy));
                    if (d >= bestD) continue;
                    double bearing = (Math.toDegrees(Math.atan2(dx, dy)) + 360) % 360;
                    double diff = angleDiff(bearing, headingDeg);
                    if (Math.min(diff, 180 - diff) > 35) continue;
                    bestD = d;
                    best = name[i];
                }
            }
            return best;
        }
    }

    /** Heading-up view centred on (ce, cn) metres: the travel direction points to the top of the image. */
    static final class View {
        final double ce, cn, heading, mpp;
        /** The picture: 480 x 480 with (ce, cn) in the centre for the display; any size and anchor for the full-screen map of the phone. */
        final int w, h;
        final float ax, ay;
        /** Full screen only: where the cards over the map leave room (picture pixels): labels, scale bar and north go there. */
        final Free free;

        View(double ce, double cn, double heading, double mpp) {
            this(ce, cn, heading, mpp, SIZE, SIZE, CENTER, CENTER, null);
        }

        View(double ce, double cn, double heading, double mpp, int w, int h, float ax, float ay, Free free) {
            this.ce = ce; this.cn = cn; this.heading = heading; this.mpp = mpp;
            this.w = w; this.h = h; this.ax = ax; this.ay = ay; this.free = free;
        }

        /** The point (metres east/north) under a pixel of this view: the inverse of toPx. */
        double[] toMetres(double x, double y) {
            double right = (x - ax) * mpp, forward = (ay - y) * mpp, h = Math.toRadians(heading);
            return new double[]{ce + right * Math.cos(h) + forward * Math.sin(h), cn - right * Math.sin(h) + forward * Math.cos(h)};
        }

        /** Pixel {x, y} of a point (metres east/north) in this view. */
        float[] toPx(double e, double n) {
            double de = e - ce, dn = n - cn, h = Math.toRadians(heading);
            double right = de * Math.cos(h) - dn * Math.sin(h);
            double forward = de * Math.sin(h) + dn * Math.cos(h);
            return new float[]{(float) (ax + right / mpp), (float) (ay - forward / mpp)};
        }

        /** Pixels from the anchor to the farthest corner (what has to be drawn). The display keeps its old 360. */
        double reachPx() {
            if (free == null && w == SIZE && h == SIZE) return 360;
            double r = 0;
            for (float x : new float[]{0, w}) for (float y : new float[]{0, h}) r = Math.max(r, Math.hypot(x - ax, y - ay));
            return r + 20;
        }
    }

    /** The part of a full-screen picture not covered by the cards (picture pixels), and where the scale bar and the north go. */
    static final class Free {
        final float left, top, right, bottom, barX, barY, northX, northY;

        Free(float left, float top, float right, float bottom, float barX, float barY, float northX, float northY) {
            this.left = left; this.top = top; this.right = right; this.bottom = bottom;
            this.barX = barX; this.barY = barY; this.northX = northX; this.northY = northY;
        }
    }

    static double angleDiff(double a, double b) {
        double d = Math.abs(a - b) % 360;
        return d > 180 ? 360 - d : d;
    }

    private static Path path(Route r, View v, int from, int to, double[] start, double[] end) {
        Path p = new Path();
        float[] q = v.toPx(start[0], start[1]);
        p.moveTo(q[0], q[1]);
        for (int i = from; i <= to && i < r.e.length; i++) {
            q = v.toPx(r.e[i], r.n[i]);
            p.lineTo(q[0], q[1]);
        }
        if (end != null) {
            q = v.toPx(end[0], end[1]);
            p.lineTo(q[0], q[1]);
        }
        return p;
    }

    /** Road widths in metres by class; casing is added around them. */
    private static final double[] ROAD_M = {12, 9, 6, 3.5};
    private static final int[] ROAD_FILL = {0xFFFBE3A1, 0xFFFFF6D8, 0xFFFFFFFF, 0xFFFFFFFF};

    static void drawRoads(Canvas c, Roads roads, View v) {
        drawRoads(c, roads, v, 3, true);
    }

    /** maxClass: draw only road classes up to this one (0 main roads .. 3 service/pedestrian); smooth = anti-aliased lines. */
    static void drawRoads(Canvas c, Roads roads, View v, int maxClass, boolean smooth) {
        double reach = v.reachPx() * v.mpp; // metres from the centre covered by the image (corner of the square)
        Paint p = new Paint(smooth ? Paint.ANTI_ALIAS_FLAG : 0);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path[] paths = new Path[4];
        for (int k = 0; k < 4; k++) paths[k] = new Path();
        for (int i = 0; i < roads.wayCount(); i++) {
            if (roads.maxE[i] < v.ce - reach || roads.minE[i] > v.ce + reach
                    || roads.maxN[i] < v.cn - reach || roads.minN[i] > v.cn + reach) continue;
            if (roads.cls[i] > maxClass) continue;
            if (roads.cls[i] == 3 && v.mpp > 1.5) continue; // zoomed out: no service/pedestrian ways (clutter, and bigger JPEG)
            Path path = paths[roads.cls[i]];
            for (int k = roads.start[i]; k < roads.start[i + 1]; k++) {
                float[] q = v.toPx(roads.e[k], roads.n[k]);
                if (k == roads.start[i]) path.moveTo(q[0], q[1]); else path.lineTo(q[0], q[1]);
            }
        }
        for (int pass = 0; pass < 2; pass++) {              // casing first, fills on top
            for (int k = 3; k >= 0; k--) {                   // minor roads first, major on top
                float w = (float) Math.max(1.6, ROAD_M[k] / v.mpp);
                p.setColor(pass == 0 ? 0xFFB9B2A2 : ROAD_FILL[k]);
                p.setStrokeWidth(pass == 0 ? w + 2.5f : w);
                c.drawPath(paths[k], p);
            }
        }
    }

    /** Label placed on the map: where, angle and text. */
    static final class Label {
        final String text; final float x, y, angle, width;
        Label(String text, float x, float y, float angle, float width) { this.text = text; this.x = x; this.y = y; this.angle = angle; this.width = width; }
    }

    private static final float NAME_SIZE = 19;

    /** Street names laid along their roads (text upright, with a white halo). Longest straight runs first, no overlaps, max 9. */
    static List<Label> placeLabels(Roads roads, View v, float textWidthPerChar) {
        return placeLabels(roads, v, textWidthPerChar, null);
    }

    private static double distToPolyline(float[][] line, float x, float y) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i + 1 < line.length; i++) {
            double ax = line[i][0], ay = line[i][1], dx = line[i + 1][0] - ax, dy = line[i + 1][1] - ay;
            double len2 = dx * dx + dy * dy;
            double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / len2));
            best = Math.min(best, Math.hypot(x - (ax + t * dx), y - (ay + t * dy)));
        }
        return best;
    }

    /** `route` = the route polyline in pixels: labels that would sit on it are skipped (the orange line must stay readable). */
    static List<Label> placeLabels(Roads roads, View v, float textWidthPerChar, float[][] route) {
        return placeLabels(roads, v, textWidthPerChar, route, false);
    }

    static List<Label> placeLabels(Roads roads, View v, float textWidthPerChar, float[][] route, boolean bottomBanner) {
        double reach = (v.free == null ? 340 : v.reachPx()) * v.mpp;
        List<Label> out = new ArrayList<>();
        NavMap.Free fr = v.free;
        List<float[]> cand = new ArrayList<>(); // {way, score, x, y, angle, runPx}
        for (int i = 0; i < roads.wayCount(); i++) {
            if (roads.name[i] == null || roads.cls[i] == 3) continue;
            if (roads.maxE[i] < v.ce - reach || roads.minE[i] > v.ce + reach
                    || roads.maxN[i] < v.cn - reach || roads.minN[i] > v.cn + reach) continue;
            // project, then find the longest nearly-straight run that lies inside the round window
            int a = roads.start[i], b = roads.start[i + 1];
            float[][] q = new float[b - a][];
            for (int k = a; k < b; k++) q[k - a] = v.toPx(roads.e[k], roads.n[k]);
            int from = 0;
            while (from < q.length - 1) {
                int to = from + 1;
                double ref = Math.atan2(q[to][1] - q[from][1], q[to][0] - q[from][0]);
                double len = Math.hypot(q[to][0] - q[from][0], q[to][1] - q[from][1]);
                while (to + 1 < q.length) {
                    double nx = q[to + 1][0] - q[to][0], ny = q[to + 1][1] - q[to][1];
                    double ang = Math.atan2(ny, nx);
                    double d = Math.abs(Math.toDegrees(ang - ref));
                    d = d > 180 ? 360 - d : d;
                    if (d > 18) break;
                    len += Math.hypot(nx, ny);
                    to++;
                }
                float mx = (q[from][0] + q[to][0]) / 2, my = (q[from][1] + q[to][1]) / 2;
                double chord = Math.hypot(q[to][0] - q[from][0], q[to][1] - q[from][1]);
                boolean inside = fr == null ? Math.hypot(mx - CENTER, my - CENTER) < 175
                        : mx > fr.left + 30 && mx < fr.right - 30 && my > fr.top + 20 && my < fr.bottom - 40;
                if (inside && chord > 40) {
                    float angle = (float) Math.toDegrees(Math.atan2(q[to][1] - q[from][1], q[to][0] - q[from][0]));
                    if (angle > 90) angle -= 180; else if (angle < -90) angle += 180; // keep the text upright
                    cand.add(new float[]{i, (float) chord * (4 - roads.cls[i]), mx, my, angle, (float) chord});
                }
                from = to;
            }
        }
        cand.sort((x, y) -> Float.compare(y[1], x[1]));
        java.util.HashSet<String> used = new java.util.HashSet<>();
        for (float[] cd : cand) {
            if (out.size() >= (fr == null ? 9 : 14)) break;
            String text = roads.name[(int) cd[0]];
            float width = text.length() * textWidthPerChar;
            if (width > cd[5] * 1.05f || used.contains(text)) continue;
            boolean clash = false;
            // the manoeuvre box (top right) and the scale/attribution (bottom) are kept clear
            double rad = Math.toRadians(cd[4]);
            float hx = (float) (Math.abs(Math.cos(rad)) * width / 2 + Math.abs(Math.sin(rad)) * 12);
            float hy = (float) (Math.abs(Math.sin(rad)) * width / 2 + Math.abs(Math.cos(rad)) * 12);
            if (fr != null) {
                if (cd[2] - hx < fr.left + 6 || cd[2] + hx > fr.right - 6 || cd[3] - hy < fr.top + 4 || cd[3] + hy > fr.bottom - 44) clash = true;
            } else {
                if (!bottomBanner && cd[2] + hx > 262 && cd[2] - hx < 388 && cd[3] + hy > 62 && cd[3] - hy < 190) clash = true;
                if (cd[3] + hy > (bottomBanner ? 280 : 380)) clash = true;
            }
            if (route != null && !clash) {
                double cos = Math.cos(rad), sin = Math.sin(rad);
                for (int k = -2; k <= 2; k++) {
                    if (distToPolyline(route, (float) (cd[2] + cos * width / 4 * k), (float) (cd[3] + sin * width / 4 * k)) < 20) { clash = true; break; }
                }
            }
            for (Label o : out) {
                if (Math.hypot(o.x - cd[2], o.y - cd[3]) < (o.width + width) / 2 * 0.62 + 24) { clash = true; break; }
            }
            if (clash) continue;
            used.add(text);
            out.add(new Label(text, cd[2], cd[3], cd[4], width));
        }
        return out;
    }

    private static void drawStreetNames(Canvas c, Roads roads, View v, float[][] route, boolean bottomBanner) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(NAME_SIZE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        float perChar = p.measureText("abcdefghijklmnopqrstuvwxyz") / 26f;
        for (Label l : placeLabels(roads, v, perChar, route, bottomBanner)) {
            c.save();
            c.translate(l.x, l.y);
            c.rotate(l.angle);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(5);
            p.setColor(0xF0FFFFFF);
            c.drawText(l.text, 0, 6, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF2B2B2B);
            c.drawText(l.text, 0, 6, p);
            c.restore();
        }
    }

    /** Draws the 480x480 map centred on the view: faint grid (one line per scale-bar length), past route grey, route ahead orange, turns, north, scale. */
    static Bitmap render(Route r, Roads roads, double s, View v, int[][] turns, int barMeters, double lookAhead, int icon, double metresToTurn, int exit) {
        return render(r, roads, s, v, turns, barMeters, lookAhead, icon, metresToTurn, exit, false);
    }

    static Bitmap render(Route r, Roads roads, double s, View v, int[][] turns, int barMeters, double lookAhead, int icon, double metresToTurn, int exit, boolean streetNames) {
        return render(r, roads, s, v, turns, barMeters, lookAhead, icon, metresToTurn, exit, streetNames, false, null, null);
    }

    /** bottomBanner: the manoeuvre arrow + distance + current street go in a band across the bottom (the part behind the rider) instead of the box at the top right. */
    /** Pass as `icon` while the route is lost: the planned route is drawn dim and the banner says "Recalculando…"; the map still follows the real position. */
    static final int ICON_RECALC = 999;
    /** Off a designed (GPX) route: the route stays as it is (it is not recalculated) and the banner says "Fuera de ruta". */
    static final int ICON_OFFROUTE = 998;

    static Bitmap render(Route r, Roads roads, double s, View v, int[][] turns, int barMeters, double lookAhead, int icon, double metresToTurn, int exit, boolean streetNames, boolean bottomBanner, String street, String trip) {
        Bitmap bmp = renderCore(r, roads, s, v, turns, barMeters, lookAhead, icon == ICON_RECALC, streetNames, bottomBanner);
        Canvas c = new Canvas(bmp);
        if (icon >= 0) {
            if (bottomBanner) drawBottomBanner(c, icon, metresToTurn, exit, street, trip);
            else drawManeuverBox(c, icon, metresToTurn, exit);
        }
        return bmp;
    }

    /** What the map pictures show next to the manoeuvre: false = no GPS fix (the antenna is drawn grey with a bar). Set by the navigation each second. */
    static volatile boolean gpsOk = true;

    /** GPS states for the antenna icon. */
    static final int GPS_OFF = 0, GPS_SEARCHING = 1, GPS_OK = 2;

    /** Small GPS antenna (satellite dish) icon: green when there is a fix, grey and struck out when there is not. */
    static void drawGpsIcon(Canvas c, float cx, float cy, float size, boolean ok) {
        drawGpsIcon(c, cx, cy, size, ok ? GPS_OK : GPS_OFF);
    }

    /** The antenna: green = working, amber = waiting for the first position, grey and struck out = off. */
    static void drawGpsIcon(Canvas c, float cx, float cy, float size, int state) {
        boolean ok = state != GPS_OFF;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(size * 0.11f);
        p.setColor(state == GPS_OK ? 0xFF4CD964 : state == GPS_SEARCHING ? 0xFFFFA000 : 0xFF9AA0A6);
        float r = size * 0.5f;
        // dish: an arc opening to the upper right, with the feed and the mast
        android.graphics.RectF box = new android.graphics.RectF(cx - r, cy - r * 0.55f, cx + r * 0.55f, cy + r);
        c.drawArc(box, 110, 150, false, p);
        c.drawLine(cx - r * 0.2f, cy + r * 0.2f, cx + r * 0.45f, cy - r * 0.45f, p);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(cx + r * 0.5f, cy - r * 0.5f, size * 0.09f, p);
        p.setStyle(Paint.Style.STROKE);
        c.drawLine(cx - r * 0.2f, cy + r * 0.2f, cx - r * 0.2f, cy + r, p);
        if (!ok) {
            p.setColor(0xFFE53935);
            c.drawLine(cx - r, cy + r, cx + r, cy - r, p);
        }
    }

    /** The map without any overlay (no manoeuvre box or banner): used by the pictures for the display and by the map on the phone. */
    static Bitmap renderCore(Route r, Roads roads, double s, View v, int[][] turns, int barMeters, double lookAhead, boolean lost, boolean streetNames, boolean bottomBanner) {
        Bitmap bmp = Bitmap.createBitmap(v.w, v.h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(0xFFEFEBE0);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        double h = Math.toRadians(v.heading);

        if (roads != null) {
            drawRoads(c, roads, v);
        } else {
            // grid, rotated with the map
            p.setColor(0xFFE0DACB);
            p.setStrokeWidth(2);
            double span = v.reachPx() * v.mpp;
            double gridStep = barMeters; // grid lines every barMeters metres
            long e0 = Math.round((v.ce - span) / gridStep), e1 = Math.round((v.ce + span) / gridStep);
            long n0 = Math.round((v.cn - span) / gridStep), n1 = Math.round((v.cn + span) / gridStep);
            for (long ge = e0; ge <= e1; ge++) {
                float[] a = v.toPx(ge * gridStep, (n0 - 1) * gridStep), b = v.toPx(ge * gridStep, (n1 + 1) * gridStep);
                c.drawLine(a[0], a[1], b[0], b[1], p);
            }
            for (long gn = n0; gn <= n1; gn++) {
                float[] a = v.toPx((e0 - 1) * gridStep, gn * gridStep), b = v.toPx((e1 + 1) * gridStep, gn * gridStep);
                c.drawLine(a[0], a[1], b[0], b[1], p);
            }

        }
        double[] here = r.pointAt(s);
        int i = r.indexAt(s);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path past = path(r, v, 0, i, new double[]{r.e[0], r.n[0]}, here);
        Path ahead = path(r, v, i + 1, r.e.length - 1, here, null);
        p.setColor(0xFFB8B2A6);
        p.setStrokeWidth(10);
        c.drawPath(past, p);
        if (lost) { // the old route is no longer where to go: thin and grey
            p.setColor(0xFFB8B2A6);
            p.setStrokeWidth(8);
            c.drawPath(ahead, p);
        } else {
            p.setColor(0xFF7A3E00);
            p.setStrokeWidth(17);
            c.drawPath(ahead, p);
            p.setColor(0xFFFF8C1A);
            p.setStrokeWidth(12);
            c.drawPath(ahead, p);
        }

        if (streetNames && roads != null) {
            float[][] poly = new float[r.e.length][];
            for (int k = 0; k < poly.length; k++) poly[k] = v.toPx(r.e[k], r.n[k]);
            drawStreetNames(c, roads, v, poly, bottomBanner);
        }

        // turns ahead (small white dots) and the destination
        p.setStyle(Paint.Style.FILL);
        for (int[] t : turns) {
            if (lost || t[0] <= s || t[0] > s + lookAhead) continue;
            float[] q = v.toPx(r.pointAt(t[0])[0], r.pointAt(t[0])[1]);
            p.setColor(0xFF4A2A00);
            c.drawCircle(q[0], q[1], 9, p);
            p.setColor(Color.WHITE);
            c.drawCircle(q[0], q[1], 6, p);
        }
        if (!lost && r.total - s < lookAhead) {
            float[] q = v.toPx(r.e[r.e.length - 1], r.n[r.n.length - 1]);
            p.setColor(0xFF8B0000);
            c.drawCircle(q[0], q[1], 14, p);
            p.setColor(Color.WHITE);
            c.drawCircle(q[0], q[1], 6, p);
        }

        // north marker on the ring: where north is, given the heading-up rotation (full screen: a compass in a free corner)
        Free fr = v.free;
        float nx = (float) (CENTER + 205 * Math.sin(-h)), ny = (float) (CENTER - 205 * Math.cos(-h));
        if (fr != null) {
            nx = fr.northX; ny = fr.northY;
            float tx = (float) (nx + 21 * Math.sin(-h)), ty = (float) (ny - 21 * Math.cos(-h));
            p.setColor(0xFFD32F2F);
            c.drawCircle(tx, ty, 6, p); // the red dot points to the north
        }
        p.setColor(0xFF333333);
        c.drawCircle(nx, ny, 15, p);
        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(20);
        p.setFakeBoldText(true);
        c.drawText("N", nx, ny + 7, p);

        // scale bar: 100 m
        float bar = (float) (barMeters / v.mpp);
        float bx = fr != null ? fr.barX : CENTER;
        float x0 = bx - bar / 2, y0 = fr != null ? fr.barY : bottomBanner ? 300 : 405;
        p.setColor(0xFF333333);
        p.setStrokeWidth(4);
        p.setStyle(Paint.Style.STROKE);
        c.drawLine(x0, y0, x0 + bar, y0, p);
        c.drawLine(x0, y0 - 6, x0, y0 + 6, p);
        c.drawLine(x0 + bar, y0 - 6, x0 + bar, y0 + 6, p);
        p.setStyle(Paint.Style.FILL);
        p.setTextSize(18);
        p.setFakeBoldText(false);
        c.drawText(barMeters + " m", bx, y0 - 10, p);
        if (roads != null) {
            p.setColor(0xFF6B6558);
            p.setTextSize(13);
            c.drawText("© OpenStreetMap", bx, fr != null ? y0 + 22 : bottomBanner ? 325 : 432, p);
        }
        return bmp;
    }

    /** What to draw for a display icon id: {kind, angle}. kind 0 = arrow bent by `angle` degrees (+ right), 1/2 = U-turn left/right, 3 = roundabout, 4 = pin. */
    static int[] shape(int icon) {
        switch (icon) {
            case 3: case 34: case 35: return new int[]{0, 0};
            case 30: case 31: return new int[]{0, 35};
            case 28: case 29: return new int[]{0, -35};
            case 23: case 24: return new int[]{0, 90};
            case 21: case 22: return new int[]{0, -90};
            case 15: case 16: return new int[]{0, 135};
            case 13: case 14: return new int[]{0, -135};
            case 19: case 20: return new int[]{0, 20};
            case 17: case 18: return new int[]{0, -20};
            case 7: case 12: case 37: return new int[]{0, 30};
            case 6: case 11: case 36: return new int[]{0, -30};
            case 40: case 41: return new int[]{1, 0};
            case 42: case 43: return new int[]{2, 0};
            case 25: case 26: case 27: case 55: case 56: return new int[]{3, 0};
            case 1: case 2: case 32: case 33: return new int[]{4, 0};
            default:
                if ((icon >= 44 && icon <= 54) || (icon >= 59 && icon <= 62)) return new int[]{4, 0};
                return new int[]{0, 0};
        }
    }

    /** Turn arrow of `size` px centred at (cx, cy), white, drawn for the box on the map pages. */
    private static void drawArrow(Canvas c, float cx, float cy, float size, int icon, int exit) {
        drawArrow(c, cx, cy, size, icon, exit, Color.WHITE, 0);
    }

    /** As above with a colour; outline > 0 thickens every stroke by that many px (used for a dark under-layer). */
    private static void drawArrow(Canvas c, float cx, float cy, float size, int icon, int exit, int color, float outline) {
        int[] sh = shape(icon);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(size * 0.16f + outline);
        float u = size / 2f;
        if (sh[0] == 4) { // pin
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFF8C1A);
            c.drawCircle(cx, cy - u * 0.15f, u * 0.55f, p);
            p.setColor(Color.WHITE);
            c.drawCircle(cx, cy - u * 0.15f, u * 0.2f, p);
            return;
        }
        if (sh[0] == 3) { // roundabout: big ring with the exit number inside and a small head on top
            p.setStrokeWidth(size * 0.09f);
            float rr = u * 0.8f;
            c.drawCircle(cx, cy, rr, p);
            p.setStyle(Paint.Style.FILL);
            Path h = new Path();
            float hx = cx + rr * 0.72f, hy = cy - rr * 0.72f; // head on the ring at the upper right, pointing clockwise-down
            h.moveTo(hx - u * 0.22f, hy - u * 0.16f);
            h.lineTo(hx + u * 0.3f, hy - u * 0.02f);
            h.lineTo(hx - u * 0.02f, hy + u * 0.3f);
            h.close();
            c.drawPath(h, p);
            if (exit > 0) {
                p.setTextAlign(Paint.Align.CENTER);
                p.setFakeBoldText(true);
                p.setTextSize(u * 1.0f);
                c.drawText(String.valueOf(exit), cx, cy + u * 0.36f, p);
            }
            return;
        }
        if (sh[0] == 1 || sh[0] == 2) { // U-turn
            float dir = sh[0] == 1 ? -1 : 1; // 1 = left, 2 = right
            float sx = cx - dir * u * 0.35f;  // the road comes up on the opposite side to the turn
            float ex = cx + dir * u * 0.35f;
            Path path = new Path();
            path.moveTo(sx, cy + u * 0.9f);
            path.lineTo(sx, cy - u * 0.15f);
            path.cubicTo(sx, cy - u * 0.95f, ex, cy - u * 0.95f, ex, cy - u * 0.15f);
            path.lineTo(ex, cy + u * 0.3f);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
            Path h = new Path();
            h.moveTo(ex - u * 0.3f, cy + u * 0.3f);
            h.lineTo(ex + u * 0.3f, cy + u * 0.3f);
            h.lineTo(ex, cy + u * 0.75f);
            h.close();
            c.drawPath(h, p);
            return;
        }
        // arrow: stem up from the bottom, then bent by `angle` degrees
        double a = Math.toRadians(sh[1]);
        float bx = cx, by = cy + u * 0.1f;
        float ex = (float) (bx + Math.sin(a) * u * 0.85), ey = (float) (by - Math.cos(a) * u * 0.85);
        Path path = new Path();
        path.moveTo(cx, cy + u * 0.95f);
        path.lineTo(bx, by);
        path.lineTo(ex, ey);
        c.drawPath(path, p);
        p.setStyle(outline > 0 ? Paint.Style.FILL_AND_STROKE : Paint.Style.FILL);
        float hl = u * 0.55f, hw = u * 0.42f;
        float dx = (float) Math.sin(a), dy = (float) -Math.cos(a);
        Path h = new Path();
        h.moveTo(ex + dx * hl * 0.6f, ey + dy * hl * 0.6f);
        h.lineTo(ex - dy * hw, ey + dx * hw);
        h.lineTo(ex + dy * hw, ey - dx * hw);
        h.close();
        c.drawPath(h, p);
    }

    /** Box in the upper right of the round image: turn arrow and the distance to the next manoeuvre. */
    /** Band across the bottom of the round map: arrow + distance to the manoeuvre, current street, and total distance + time left. */
    static void drawBottomBanner(Canvas c, int icon, double metres, int exit, String street, String trip) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float top = 338;
        p.setColor(0xF21B2330);
        c.drawRect(0, top, SIZE, SIZE, p);
        p.setColor(0xFFFF8C1A);
        c.drawRect(0, top, SIZE, top + 3, p);
        drawGpsIcon(c, 96, top + 22, 22, gpsOk);
        p.setColor(Color.WHITE);
        p.setFakeBoldText(true);
        if (icon == ICON_RECALC || icon == ICON_OFFROUTE) {
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(0xFFFFB866);
            p.setTextSize(34);
            c.drawText(icon == ICON_OFFROUTE ? "Fuera de ruta" : "Recalculando…", CENTER, top + 44, p);
        } else {
            drawArrow(c, 165, top + 30, 42, icon, exit);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(36);
            c.drawText(formatDistance(metres), 200, top + 44, p);
        }
        p.setTextAlign(Paint.Align.CENTER);
        if (street != null) {
            p.setColor(0xFFE8EEF8);
            c.drawText(fit(p, street, 26, 15, 250), CENTER, top + 70, p);
        }
        if (trip != null) {
            p.setColor(0xFFFFD9A8);
            c.drawText(fit(p, trip, 25, 16, 230), CENTER, top + 98, p);
        }
    }

    /** Sets the paint size so `text` fits `maxWidth` (shrinking down to minSize, then cutting with an ellipsis); returns the text to draw. */
    private static String fit(Paint p, String text, float size, float minSize, float maxWidth) {
        p.setTextSize(size);
        while (p.measureText(text) > maxWidth && size > minSize) { size -= 1; p.setTextSize(size); }
        String t = text;
        while (p.measureText(t) > maxWidth && t.length() > 4) t = t.substring(0, t.length() - 2);
        return t.equals(text) ? t : t.trim() + "…";
    }

    static void drawManeuverBox(Canvas c, int icon, double metres, int exit) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float l = 268, t = 68, r = 382, b = 186;
        p.setColor(0xE61B2330);
        c.drawRoundRect(l, t, r, b, 18, 18, p);
        drawArrow(c, (l + r) / 2, t + 42, 56, icon, exit);
        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        p.setTextSize(30);
        c.drawText(formatDistance(metres), (l + r) / 2, b - 14, p);
    }

    /** "850 m" below 1 km (rounded to 10 m), "2,3 km" from 1 km (one decimal, Spanish comma), "12 km" from 10 km. */
    static String formatDistance(double metres) {
        if (metres < 1000) return (Math.max(0, Math.round(metres / 10.0) * 10)) + " m";
        double km = metres / 1000.0;
        if (km >= 10) return Math.round(km) + " km";
        return String.format(Locale.US, "%.1f", km).replace('.', ',') + " km";
    }

    /** Minutes left at the given speed (m/s), rounded up; speed is floored at 3 m/s so a stop does not give an endless ETA. */
    static int minutesLeft(double remainingMetres, double speedMs) {
        double v = Math.max(3.0, speedMs);
        return (int) Math.ceil(remainingMetres / v / 60.0);
    }

    /** Trip summary card for the display's page 2 ("summary" field): remaining distance, arrival, minutes, progress and the manoeuvre box. */
    static Bitmap renderSummary(double remaining, double total, String arrival, int minutes, String nextText,
            int icon, double metresToTurn, int exit) {
        return renderSummary(remaining, total, arrival, minutes, nextText, icon, metresToTurn, exit, null);
    }

    static Bitmap renderSummary(double remaining, double total, String arrival, int minutes, String nextText,
            int icon, double metresToTurn, int exit, String street) {
        Bitmap bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(0xFF1B2330);
        drawGpsIcon(c, 352, 100, 28, gpsOk);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(0xFFFF8C1A);
        p.setTextSize(24);
        p.setFakeBoldText(true);
        c.drawText("QUEDAN", 78, 112, p);
        p.setColor(Color.WHITE);
        p.setTextSize(62);
        c.drawText(formatDistance(remaining), 76, 190, p);
        p.setColor(0xFF9FB0C8);
        p.setTextSize(22);
        p.setFakeBoldText(false);
        c.drawText("LLEGADA", 84, 252, p);
        c.drawText("TIEMPO", 260, 252, p);
        p.setColor(Color.WHITE);
        p.setTextSize(48);
        p.setFakeBoldText(true);
        c.drawText(arrival, 76, 302, p);
        c.drawText(minutes + " min", 252, 302, p);
        float x0 = 90, x1 = 390, y = 340;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(14);
        p.setColor(0xFF3A4658);
        c.drawLine(x0, y, x1, y, p);
        double done = total <= 0 ? 0 : Math.max(0, Math.min(1, 1 - remaining / total));
        p.setColor(0xFFFF8C1A);
        if (done > 0.01) c.drawLine(x0, y, (float) (x0 + (x1 - x0) * done), y, p);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(0xFF9FB0C8);
        p.setTextSize(23);
        p.setFakeBoldText(false);
        c.drawText(nextText, CENTER, 392, p);
        if (street != null) {
            p.setColor(0xFFE8EEF8);
            p.setFakeBoldText(true);
            c.drawText(fit(p, street, 24, 15, 250), CENTER, 62, p);
        }
        if (icon >= 0) drawManeuverBox(c, icon, metresToTurn, exit);
        return bmp;
    }

    /** Own junction picture (265x265) for the display's page 1 "cruce" field: roundabout with the chosen exit highlighted. */
    static Bitmap renderJunction(int exit) {
        Bitmap bmp = Bitmap.createBitmap(265, 265, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(0xFFE6E6E1);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(16);
        float cx = 132, cy = 152, ring = 36, arm = 58;
        p.setColor(0xFF8A909B);
        c.drawLine(cx, 262, cx, cy + ring, p);                       // entry road from the bottom
        int[] angles = {90, 0, -90, -135};                            // exits 1..4 seen from the entry (counter-clockwise ring)
        for (int k = 1; k <= 3; k++) {
            double a = Math.toRadians(angles[k - 1]);
            float sx = (float) (cx + Math.sin(a) * ring), sy = (float) (cy - Math.cos(a) * ring);
            float ex = (float) (cx + Math.sin(a) * (ring + arm)), ey = (float) (cy - Math.cos(a) * (ring + arm));
            p.setColor(k == exit ? 0xFFFF8C1A : 0xFF8A909B);
            c.drawLine(sx, sy, ex, ey, p);
            if (k == exit) {
                p.setStyle(Paint.Style.FILL);
                float hl = 26, hw = 20;
                float dx = (float) Math.sin(a), dy = (float) -Math.cos(a);
                Path h = new Path();
                h.moveTo(ex + dx * hl, ey + dy * hl);
                h.lineTo(ex - dy * hw, ey + dx * hw);
                h.lineTo(ex + dy * hw, ey - dx * hw);
                h.close();
                c.drawPath(h, p);
                p.setStyle(Paint.Style.STROKE);
            }
        }
        p.setColor(0xFF444B57);
        p.setStrokeWidth(15);
        c.drawCircle(cx, cy, ring, p);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        p.setColor(0xFF222831);
        p.setTextSize(30);
        c.drawText(exit > 0 ? exit + "ª salida" : "Rotonda", cx, 34, p);
        return bmp;
    }

    /** Colour swatches (265x265) to learn how the display's page 1 reproduces colours: 3x3 grid, each cell named. */
    static Bitmap renderSwatches(boolean png) {
        Bitmap bmp = Bitmap.createBitmap(265, 265, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(png ? 0xFFFFFFFF : 0xFFFFFFFF);
        int[] col = {0xFF000000, 0xFFFFFFFF, 0xFF808080, 0xFFFF0000, 0xFF00C000, 0xFF0000FF, 0xFFFF8C1A, 0xFFFFE000, 0xFF00C8E0};
        String[] nm = {"negro", "blanco", "gris", "rojo", "verde", "azul", "naranja", "amarillo", "cian"};
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(22);
        p.setFakeBoldText(true);
        for (int i = 0; i < 9; i++) {
            float x = (i % 3) * 88 + 1, y = (i / 3) * 88 + 1;
            p.setColor(col[i]);
            c.drawRect(x, y, x + 86, y + 86, p);
            int lum = ((col[i] >> 16 & 255) * 3 + (col[i] >> 8 & 255) * 6 + (col[i] & 255)) / 10;
            p.setColor(lum > 128 ? 0xFF000000 : 0xFFFFFFFF);
            c.drawText(nm[i], x + 43, y + 50, p);
        }
        return bmp;
    }

    /** Roundabout on a TRANSPARENT background, white strokes with a dark outline (drawn over the display's own background); exit 1.. counted anticlockwise from the entry. */
    static Bitmap renderJunctionTransparent(int exit) {
        return renderJunctionTransparent(exit, 4);
    }

    /** As above with `arms` roads in total (the entry at the bottom plus arms - 1 exits spread evenly), the chosen exit in orange. */
    static Bitmap renderJunctionTransparent(int exit, int arms) {
        arms = Math.max(3, Math.min(8, arms));
        Bitmap bmp = Bitmap.createBitmap(265, 265, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        float cx = 132, cy = 140, ring = 36, arm = 60;
        float width = arms > 4 ? 11 : 14; // thinner roads when there are many, so they do not merge
        for (int pass = 0; pass < 2; pass++) {
            float extra = pass == 0 ? 8 : 0;
            int fillPlain = 0xFFFFFFFF;
            p.setStrokeWidth(width + extra);
            p.setColor(pass == 0 ? 0xFF101820 : fillPlain);
            c.drawLine(cx, 258, cx, cy + ring, p);
            for (int k = 1; k < arms; k++) {
                double a = Math.toRadians(180 - k * 360.0 / arms);
                p.setColor(pass == 0 ? 0xFF101820 : (k == exit ? 0xFFFF8C1A : fillPlain));
                c.drawLine((float) (cx + Math.sin(a) * ring), (float) (cy - Math.cos(a) * ring),
                        (float) (cx + Math.sin(a) * (ring + arm)), (float) (cy - Math.cos(a) * (ring + arm)), p);
            }
            p.setColor(pass == 0 ? 0xFF101820 : fillPlain);
            c.drawCircle(cx, cy, ring, p);
        }
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setTextAlign(Paint.Align.CENTER);
        t.setTextSize(32);
        t.setFakeBoldText(true);
        t.setStyle(Paint.Style.STROKE);
        t.setStrokeWidth(6);
        t.setColor(0xFF101820);
        c.drawText(exit + "ª salida", cx, 40, t);
        t.setStyle(Paint.Style.FILL);
        t.setColor(0xFFFFFFFF);
        c.drawText(exit + "ª salida", cx, 40, t);
        return bmp;
    }

    /** Junction picture for an ordinary manoeuvre: the turn arrow, big, white with a dark outline, on a transparent background. */
    /** The arrow of a manoeuvre (the same drawing as on the maps of the display) for the card of the phone: transparent, in `color`. */
    static Bitmap renderTurnIcon(int icon, int exit, int sizePx, int color) {
        Bitmap b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        drawArrow(new Canvas(b), sizePx / 2f, sizePx / 2f, sizePx * 0.86f, icon, exit, color, 0);
        return b;
    }

    static Bitmap renderJunctionTurn(int icon) {
        Bitmap bmp = Bitmap.createBitmap(265, 265, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        drawArrow(c, 132, 140, 190, icon, 0, 0xFF101820, 12);
        drawArrow(c, 132, 140, 190, icon, 0, 0xFF1E88E5, 0);
        return bmp;
    }

    /** Street-name strip for the display's "current road" (251x77) / "next road" (265x92) fields. opaque = dark band, otherwise transparent with outlined text. */
    static Bitmap renderRoadStrip(int width, int height, String text, boolean opaque) {
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        if (opaque) c.drawColor(0xFF1B2330);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        String t = fit(p, text, height * 0.42f, height * 0.3f, width - 16); // long names are cut with "…" instead of shrinking to unreadable
        float y = height / 2f + p.getTextSize() * 0.35f;
        if (!opaque) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(6);
            p.setColor(0xFF101820);
            c.drawText(t, width / 2f, y, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        c.drawText(t, width / 2f, y, p);
        return bmp;
    }

    /* ---------- Page 1 while riding (5-dic): the trip (D) far from the turn, a small map (B) close to it. See Page1. ---------- */

    /**
     * Page 1, map step: a small heading-up map, size x size, with the rider low in the picture so the road ahead fills it.
     * Outside the rounded square (or the circle, round = true) the picture is transparent. smooth = false draws with flat
     * colours (no anti-aliasing) so the PNG stays small. lost = the planned route is drawn thin and grey (recalculating).
     */
    static Bitmap renderMini(Route r, Roads roads, double s, double[] pos, double heading, double mpp, int size,
            boolean round, boolean smooth, boolean lost) {
        float ax = size / 2f, ay = size * Page1.RIDER_Y;
        View v = new View(pos[0], pos[1], heading, mpp, size, size, ax, ay, null);
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Path frame = new Path();
        if (round) frame.addCircle(size / 2f, size / 2f, size / 2f - 1, Path.Direction.CW);
        else frame.addRoundRect(new android.graphics.RectF(1, 1, size - 1, size - 1), 18, 18, Path.Direction.CW);
        c.save();
        c.clipPath(frame);
        c.drawColor(0xFFEFEBE0);
        if (roads != null) drawRoads(c, roads, v, mpp > 2.5 ? 1 : 3, smooth); // zoomed out: main roads only
        Paint p = new Paint(smooth ? Paint.ANTI_ALIAS_FLAG : 0);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        double[] here = r.pointAt(s);
        int i = r.indexAt(s);
        p.setColor(0xFFB8B2A6);
        p.setStrokeWidth(7);
        c.drawPath(path(r, v, 0, i, new double[]{r.e[0], r.n[0]}, here), p);
        Path ahead = path(r, v, i + 1, r.e.length - 1, here, null);
        if (lost) {
            p.setStrokeWidth(6);
            c.drawPath(ahead, p);
        } else {
            p.setColor(0xFF7A3E00);
            p.setStrokeWidth(14);
            c.drawPath(ahead, p);
            p.setColor(0xFFFF8C1A);
            p.setStrokeWidth(10);
            c.drawPath(ahead, p);
        }
        // the destination, when it is in the picture
        float[] end = v.toPx(r.e[r.e.length - 1], r.n[r.n.length - 1]);
        if (!lost && end[0] > -20 && end[0] < size + 20 && end[1] > -20 && end[1] < size + 20) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF8B0000);
            c.drawCircle(end[0], end[1], 11, p);
            p.setColor(Color.WHITE);
            c.drawCircle(end[0], end[1], 5, p);
        }
        // the rider: a blue arrowhead pointing up (heading up), white outline
        Path rider = new Path();
        rider.moveTo(ax, ay - 15);
        rider.lineTo(ax + 11, ay + 12);
        rider.lineTo(ax, ay + 6);
        rider.lineTo(ax - 11, ay + 12);
        rider.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF1565C0);
        c.drawPath(rider, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3);
        p.setColor(Color.WHITE);
        c.drawPath(rider, p);
        c.restore();
        p.setStrokeWidth(2);
        p.setColor(0xFF8A8A8A);
        c.drawPath(frame, p);
        return bmp;
    }

    /**
     * Page 1, trip step: what is left, arrival time and minutes, and the next manoeuvre small. size x size (designed at
     * 265 and scaled), dark rounded square (or circle) with a transparent outside. The figure at the right of the display
     * is still the distance to the next manoeuvre (the display draws it).
     */
    static Bitmap renderTrip(int size, boolean round, double remaining, String arrival, int minutes, int icon, int exit) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF0B1220);
        if (round) c.drawCircle(size / 2f, size / 2f, size / 2f - 1, p);
        else c.drawRoundRect(new android.graphics.RectF(1, 1, size - 1, size - 1), 22, 22, p);
        float k = size / 265f;
        c.scale(k, k);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        p.setColor(0xFFF07A2A);
        p.setTextSize(17);
        p.setLetterSpacing(0.12f);
        c.drawText("QUEDAN", 132.5f, 44, p);
        p.setLetterSpacing(0);
        p.setColor(Color.WHITE);
        p.setTextSize(50);
        c.drawText(formatDistance(remaining), 132.5f, 98, p);
        p.setFakeBoldText(false);
        p.setColor(0xFF9FB3CC);
        p.setTextSize(15);
        c.drawText("LLEGADA", 72, 136, p);
        c.drawText("TIEMPO", 193, 136, p);
        p.setFakeBoldText(true);
        p.setColor(Color.WHITE);
        p.setTextSize(32);
        c.drawText(arrival, 72, 172, p);
        c.drawText(minutes + " min", 193, 172, p);
        p.setColor(0xFF2A3550);
        p.setStrokeWidth(2);
        c.drawLine(28, 194, 237, 194, p);
        if (icon >= 0) {
            drawArrow(c, 70, 228, 40, icon, exit, 0xFF2F8FDC, 0);
            p.setTextAlign(Paint.Align.LEFT);
            p.setFakeBoldText(false);
            p.setColor(0xFFCFE3FF);
            p.setTextSize(18);
            c.drawText("siguiente giro", 100, 235, p);
        }
        return bmp;
    }

    /* ---------- lite41 (8-dic): the four pages of the display as decided on the mock-up ---------- */

    /** Colours of the pages: night blue of the cards, muted text, the route ahead in red, done in grey. */
    static final int CARD = 0xFF0B1220, CARD_TEXT_MUTED = 0xFF9FB3CC, ROUTE_AHEAD = 0xFFE8452C, ROUTE_DONE = 0xFF9AA3AE, PAPER = 0xFFF3EFE6;

    /**
     * A street strip for page 1 (top = the top strip, @11, 265×92; else the bottom one, @9, 251×77): the street big, `small` under it
     * (or nothing), and a speed-limit sign on the right when limit > 0. The strips are drawn next to the 265 centre, not over it (seen
     * on 10-dic), so the whole strip is used. 20-dic, after a ride: the letters of the thin strips (21 and 13 px in a 48 px band)
     * were too small; now condensed bold, 36/24 px at the top and 31/23 at the bottom, each line centred in the width the round screen
     * leaves at its height.
     */
    static Bitmap renderStrip(int width, int height, String street, String small, int limit, boolean top) {
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(CARD);
        c.drawRoundRect(new android.graphics.RectF(0, 0, width, height), 14, 14, p);
        // where the strip is on the 480 round screen: right above or below the 265 centre, centred
        float screenX0 = (480 - width) / 2f, screenY0 = top ? 240 - 132.5f - height : 240 + 132.5f;
        float left = 8, right = width - 8;
        if (limit > 0) { // the round sign: white, red ring, the number
            float r = 25, cx = width - 8 - r, cy = height / 2f;
            p.setColor(Color.WHITE);
            c.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(5.5f);
            p.setColor(0xFFE53935);
            c.drawCircle(cx, cy, r - 2.75f, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF111111);
            p.setTypeface(Ui.CONDENSED);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(limit >= 100 ? 21 : 25);
            c.drawText(String.valueOf(limit), cx, cy + p.getTextSize() * 0.36f, p);
            right = cx - r - 6;
        }
        if ((street == null || street.isEmpty()) && small != null && !small.isEmpty()) { street = small; small = null; } // no street: the small line goes up
        boolean two = small != null && !small.isEmpty();
        String main = street == null || street.isEmpty() ? "—" : street;
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.CONDENSED);
        p.setColor(Color.WHITE);
        float mainSize = top ? (two ? 36 : 40) : (two ? 31 : 34);
        float mainBase = two ? (top ? 44 : 35) : height / 2f + mainSize * 0.36f;
        drawStripLine(c, p, main, mainSize, mainSize - 10, mainBase, left, right, screenX0, screenY0);
        if (two) {
            p.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL));
            p.setColor(0xFFC9D6E8);
            drawStripLine(c, p, small, top ? 24 : 23, 18, top ? 78 : 64, left, right, screenX0, screenY0);
        }
        return bmp;
    }

    /**
     * One line of a strip, centred in what the round screen (radius 240 around 240,240) leaves visible of [left, right] from the top of
     * its capitals to its baseline; shrunk down to minSize to fit, then cut with "…".
     */
    private static void drawStripLine(Canvas c, Paint p, String text, float size, float minSize, float baseline, float left, float right,
                                      float screenX0, float screenY0) {
        float capTop = baseline - size * 0.74f;
        float l = left, r = right;
        for (float y : new float[]{capTop, baseline}) {
            float dy = screenY0 + y - 240, half = (float) Math.sqrt(Math.max(0, 236f * 236f - dy * dy)); // 4 px off the edge of the glass
            l = Math.max(l, 240 - half - screenX0);
            r = Math.min(r, 240 + half - screenX0);
        }
        String t = fit(p, text, size, minSize, r - l);
        c.drawText(t, (l + r) / 2f, baseline, p);
    }

    /**
     * Page 1 far from the next manoeuvre (> 500 m): arrival, what is left of the trip, minutes, how much is done and "Luego," with the
     * next manoeuvre big ({@code next} in small letters, as it goes on from "Luego,"; without its distance: the display shows it on the
     * right). Dark rounded square, 265. 15-dic: on the bike the old card's
     * small line was hard to read and half the card was empty; what is left went here from the number on the left of the display
     * (the display only draws that number near a turn: for it, it is the streets to cross before the turn).
     */
    static Bitmap renderJourney(String arrival, int minutes, double done, String left, int icon, int exit, String next) {
        int size = 265;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF0E1A2E);
        c.drawRoundRect(new android.graphics.RectF(1, 1, size - 1, size - 1), 22, 22, p);
        float x0 = 20, x1 = 140;
        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(CARD_TEXT_MUTED);
        p.setTextSize(15);
        p.setLetterSpacing(0.08f);
        c.drawText("LLEGADA", x0 + 1, 34, p);
        c.drawText("QUEDAN", x1 + 1, 34, p);
        p.setLetterSpacing(0);
        p.setColor(Color.WHITE);
        p.setFakeBoldText(true);
        c.drawText(fit(p, arrival, 38, 28, x1 - x0 - 8), x0, 72, p);
        c.drawText(fit(p, left == null ? "" : left, 38, 26, size - 16 - x1), x1, 72, p);
        // the bar of the trip, and the minutes after it
        p.setTextSize(24);
        String mins = minutes + " min";
        float mw = p.measureText(mins);
        float bx0 = x0 + 2, bx1 = size - 20 - mw - 12, by = 95;
        p.setFakeBoldText(false);
        p.setColor(0xFF24344F);
        c.drawRoundRect(new android.graphics.RectF(bx0, by, bx1, by + 9), 4.5f, 4.5f, p);
        p.setColor(0xFF00A9FF);
        float fx = bx0 + (float) (Math.max(0, Math.min(1, done)) * (bx1 - bx0));
        if (fx > bx0 + 4) c.drawRoundRect(new android.graphics.RectF(bx0, by, fx, by + 9), 4.5f, 4.5f, p);
        p.setColor(Color.WHITE);
        p.setFakeBoldText(true);
        c.drawText(mins, size - 20 - mw, by + 10, p);
        p.setFakeBoldText(false);
        if (icon > 0) {
            // "Luego," and the next manoeuvre: its arrow and its words in up to two big lines (15-dic: "Luego" says there is
            // nothing to do until then, and makes it human)
            p.setColor(0xFF24344F);
            c.drawLine(x0, 118, size - x0, 118, p);
            p.setColor(CARD_TEXT_MUTED);
            p.setTextSize(21);
            c.drawText("Luego,", x0 + 1, 146, p);
            float ay = 196, tx = 92;
            drawArrow(c, 50, ay, 56, icon, exit, 0xFF00A9FF, 0);
            p.setColor(Color.WHITE);
            p.setFakeBoldText(true);
            String[] lines = wrapTwo(p, next == null ? "" : next, 30, 20, size - 16 - tx);
            if (lines.length == 1) {
                c.drawText(lines[0], tx, ay + p.getTextSize() * 0.36f, p);
            } else {
                float h = p.getTextSize() * 1.1f;
                c.drawText(lines[0], tx, ay - h / 2 + p.getTextSize() * 0.36f, p);
                c.drawText(lines[1], tx, ay + h / 2 + p.getTextSize() * 0.36f, p);
            }
        }
        return bmp;
    }

    /**
     * The text in one line if it fits at {@code size}, otherwise in two lines (cut at a space), making the letters smaller down to
     * {@code minSize} until both fit; the paint keeps the size used. What still does not fit is shortened with "…".
     */
    static String[] wrapTwo(Paint p, String text, float size, float minSize, float maxWidth) {
        for (float s = size; s >= minSize; s -= 1) {
            p.setTextSize(s);
            if (p.measureText(text) <= maxWidth) return new String[] {text};
            String[] best = null;
            float bestWidth = Float.MAX_VALUE;
            for (int i = text.indexOf(' '); i > 0; i = text.indexOf(' ', i + 1)) {
                String a = text.substring(0, i).trim(), b = text.substring(i + 1).trim();
                float w = Math.max(p.measureText(a), p.measureText(b));
                // the first line does not end in a little word ("mantente / a la derecha", not "mantente a / la derecha")
                int lastSpace = a.lastIndexOf(' ');
                if (a.length() - lastSpace - 1 <= 2 && a.indexOf(' ') > 0) w += maxWidth;
                if (w <= maxWidth && w < bestWidth) { best = new String[] {a, b}; bestWidth = w; }
            }
            if (best != null) return best;
        }
        int cut = text.indexOf(' ', text.length() / 2);
        if (cut < 0) return new String[] {fit(p, text, minSize, minSize, maxWidth)};
        return new String[] {fit(p, text.substring(0, cut), minSize, minSize, maxWidth), fit(p, text.substring(cut + 1), minSize, minSize, maxWidth)};
    }

    /**
     * Page 1 from 100 m before a roundabout until out of it: the roundabout on a light rounded square, entering from the bottom, the
     * way through it in blue and the exit number big. exitAngle = where the exit road goes, degrees clockwise from straight on
     * (from the route itself; NaN = not known: the exits are spread evenly). The other roads are placed evenly between (not from OSM).
     */
    static Bitmap renderRoundabout(int exit, double exitAngle) {
        int size = 265;
        exit = Math.max(1, Math.min(9, exit));
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        android.graphics.RectF box = new android.graphics.RectF(1, 1, size - 1, size - 1);
        Path frame = new Path();
        frame.addRoundRect(box, 18, 18, Path.Direction.CW);
        c.save();
        c.clipPath(frame);
        c.drawColor(PAPER);
        float cx = 132, cy = 122, ring = 44;
        double[] arms = roundaboutArms(exit, exitAngle);
        // roads: the entry from the bottom, every exit, grey
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStrokeWidth(20);
        p.setColor(0xFFC9CFD6);
        c.drawLine(cx, size, cx, cy + ring, p);
        for (double a : arms) {
            double r = Math.toRadians(a);
            c.drawLine((float) (cx + Math.sin(r) * ring), (float) (cy - Math.cos(r) * ring),
                    (float) (cx + Math.sin(r) * 400), (float) (cy - Math.cos(r) * 400), p);
        }
        c.drawCircle(cx, cy, ring, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFDDE3D3);
        c.drawCircle(cx, cy, ring - 12, p);
        // the way through: up to the ring, round it anticlockwise (traffic on the right), out of the chosen exit
        double out = arms[exit - 1];
        double sweep = 180 - out; // clockwise-from-up angle goes down from 180 (the entry) to the exit
        while (sweep < 20) sweep += 360;
        while (sweep > 380) sweep -= 360;
        Path way = new Path();
        way.moveTo(cx, size + 5);
        way.lineTo(cx, cy + ring);
        way.arcTo(new android.graphics.RectF(cx - ring, cy - ring, cx + ring, cy + ring), 90, (float) -sweep, false);
        double ro = Math.toRadians(out);
        float tipX = (float) (cx + Math.sin(ro) * (ring + 62)), tipY = (float) (cy - Math.cos(ro) * (ring + 62));
        float endX = (float) (cx + Math.sin(ro) * (ring + 44)), endY = (float) (cy - Math.cos(ro) * (ring + 44));
        way.lineTo(endX, endY);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(11);
        p.setColor(0xFF1565C0);
        c.drawPath(way, p);
        p.setStyle(Paint.Style.FILL);
        float dx = (float) Math.sin(ro), dy = (float) -Math.cos(ro);
        Path head = new Path();
        head.moveTo(tipX, tipY);
        head.lineTo(endX - dy * 15 - dx * 4, endY + dx * 15 - dy * 4);
        head.lineTo(endX + dy * 15 - dx * 4, endY - dx * 15 - dy * 4);
        head.close();
        c.drawPath(head, p);
        // the exit number, in a lower corner with no road (left first)
        boolean leftFree = true, rightFree = true;
        for (double a : arms) {
            double n = ((a % 360) + 360) % 360;
            if (n > 195 && n < 255) leftFree = false;
            if (n > 105 && n < 165) rightFree = false;
        }
        boolean left = leftFree || !rightFree;
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setTextAlign(left ? Paint.Align.LEFT : Paint.Align.RIGHT);
        float tx = left ? 10 : size - 10;
        t.setFakeBoldText(true);
        for (int pass = 0; pass < 2; pass++) {
            t.setStyle(pass == 0 ? Paint.Style.STROKE : Paint.Style.FILL);
            t.setStrokeWidth(6);
            t.setColor(pass == 0 ? PAPER : CARD);
            t.setTextSize(56);
            c.drawText(exit + "ª", tx, 190, t);
            t.setTextSize(19);
            c.drawText("salida", tx + (left ? 2 : -2), 212, t);
        }
        c.restore();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2);
        p.setColor(0xFF8A8A8A);
        c.drawPath(frame, p);
        return bmp;
    }

    /**
     * Where the exits of a roundabout are, degrees clockwise from straight on (entry at 180): exit `exit` at exitAngle, the ones before
     * it evenly between the entry and it (anticlockwise ring), and one more after it when there is room. NaN: 90, 0, -90... evenly.
     */
    static double[] roundaboutArms(int exit, double exitAngle) {
        double arc; // from the entry (180) down to the chosen exit
        if (Double.isNaN(exitAngle)) arc = exit <= 3 ? 90.0 * exit : 360.0 * exit / (exit + 1);
        else {
            double a = ((exitAngle + 180) % 360 + 360) % 360 - 180; // (-180, 180]
            arc = 180 - a;
            if (arc < 20) arc += 360;
            if (arc > 340) arc = 340;
        }
        List<Double> out = new ArrayList<>();
        for (int k = 1; k <= exit; k++) out.add(180 - arc * k / exit);
        double rest = 360 - arc;
        int more = (int) Math.round(rest / 90) - 1; // the roads after the exit (not known: about one every 90 degrees)
        for (int k = 1; k <= more; k++) out.add(180 - arc - rest * k / (more + 1));
        double[] r = new double[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    /**
     * Page 3 (8-dic): the whole route with the north up, done in grey and what is left in red, the start and the destination;
     * "quedan ... · arrival" at the bottom. Where the rider is: the display's own blue dot (X/Y, it moves with no new picture; the
     * policy keeps it inside its circle, so it cannot be hidden), or a green dot drawn here (dot = true: previews of the phone).
     * Seen only with the bike stopped.
     */
    static Bitmap renderOverview(Route r, Roads roads, double s, double[] pos, boolean lost, String bottom, boolean dot) {
        double[] f = overviewFrame(r, pos);
        double mpp = f[2];
        View v = new View(f[0], f[1], 0, mpp, SIZE, SIZE, CENTER, CENTER - OVERVIEW_UP, null);
        Bitmap bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(PAPER);
        if (roads != null && mpp < 6) drawRoads(c, roads, v, mpp > 2.5 ? 1 : 2, true);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        double[] here = r.pointAt(s);
        int i = r.indexAt(s);
        p.setStrokeWidth(8);
        p.setColor(ROUTE_DONE);
        c.drawPath(path(r, v, 0, i, new double[]{r.e[0], r.n[0]}, here), p);
        p.setColor(ROUTE_AHEAD);
        c.drawPath(path(r, v, i + 1, r.e.length - 1, here, null), p);
        p.setStyle(Paint.Style.FILL);
        float[] st = v.toPx(r.e[0], r.n[0]);
        p.setColor(CARD);
        c.drawCircle(st[0], st[1], 10, p);
        p.setColor(Color.WHITE);
        c.drawCircle(st[0], st[1], 6, p);
        float[] en = v.toPx(r.e[r.e.length - 1], r.n[r.n.length - 1]); // the destination: a pin
        Path pin = new Path();
        pin.moveTo(en[0], en[1]);
        pin.cubicTo(en[0] - 10, en[1] - 14, en[0] - 16, en[1] - 22, en[0] - 16, en[1] - 30);
        pin.arcTo(new android.graphics.RectF(en[0] - 16, en[1] - 46, en[0] + 16, en[1] - 14), 180, 180, false);
        pin.cubicTo(en[0] + 16, en[1] - 22, en[0] + 10, en[1] - 14, en[0], en[1]);
        pin.close();
        p.setColor(0xFFC2185B);
        c.drawPath(pin, p);
        p.setColor(Color.WHITE);
        c.drawCircle(en[0], en[1] - 30, 6, p);
        if (pos != null && dot) {
            float[] me = v.toPx(pos[0], pos[1]);
            p.setColor(0x2E2E7D32);
            c.drawCircle(me[0], me[1], 22, p);
            p.setColor(Color.WHITE);
            c.drawCircle(me[0], me[1], 13, p);
            p.setColor(0xFF2E7D32);
            c.drawCircle(me[0], me[1], 9, p);
        }
        // north
        Path north = new Path();
        north.moveTo(240, 24);
        north.lineTo(249, 44);
        north.lineTo(240, 40);
        north.lineTo(231, 44);
        north.close();
        p.setColor(0xFFE53935);
        c.drawPath(north, p);
        p.setColor(CARD);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        p.setTextSize(18);
        c.drawText("N", 240, 63, p);
        if (bottom != null) {
            p.setFakeBoldText(false);
            p.setTextSize(18);
            float w = Math.min(300, p.measureText(bottom) + 28);
            p.setColor(CARD);
            c.drawRoundRect(new android.graphics.RectF(240 - w / 2, 384, 240 + w / 2, 414), 12, 12, p);
            p.setColor(Color.WHITE);
            c.drawText(fit(p, bottom, 18, 13, 290), 240, 405, p);
        }
        if (roads != null && mpp < 6) {
            p.setColor(0xFF6B6558);
            p.setTextSize(12);
            c.drawText("© OpenStreetMap", 240, 432, p);
        }
        return bmp;
    }

    /** The frame of page 3: {centre east, centre north, metres per pixel} so the route and the rider fit in 150 px around the centre. */
    static double[] overviewFrame(Route r, double[] pos) {
        double minE = Double.MAX_VALUE, maxE = -Double.MAX_VALUE, minN = Double.MAX_VALUE, maxN = -Double.MAX_VALUE;
        for (int i = 0; i < r.e.length; i++) {
            minE = Math.min(minE, r.e[i]); maxE = Math.max(maxE, r.e[i]);
            minN = Math.min(minN, r.n[i]); maxN = Math.max(maxN, r.n[i]);
        }
        if (pos != null) { minE = Math.min(minE, pos[0]); maxE = Math.max(maxE, pos[0]); minN = Math.min(minN, pos[1]); maxN = Math.max(maxN, pos[1]); }
        double ce = (minE + maxE) / 2, cn = (minN + maxN) / 2;
        double far = 1;
        for (int i = 0; i < r.e.length; i++) far = Math.max(far, Math.hypot(r.e[i] - ce, r.n[i] - cn));
        if (pos != null) far = Math.max(far, Math.hypot(pos[0] - ce, pos[1] - cn));
        return new double[]{ce, cn, Math.max(0.8, far / 150)};
    }

    /** Page 3 draws its centre this many pixels above the middle (room for the line at the bottom). */
    static final int OVERVIEW_UP = 12;

    /** The pixel of a point (metres east/north) on the page-3 picture made with this frame (overviewFrame). */
    static float[] overviewPx(double[] frame, double e, double n) {
        return new float[]{(float) (CENTER + (e - frame[0]) / frame[2]), (float) (CENTER - OVERVIEW_UP - (n - frame[1]) / frame[2])};
    }

    /** Metres per pixel of page 3 for this route and position. */
    static double overviewMpp(Route r, double[] pos) {
        return overviewFrame(r, pos)[2];
    }

    /** Page 4 (8-dic): "end the navigation", a countdown ring with the seconds left (5..1). */
    static Bitmap renderEndCountdown(int secondsLeft) {
        Bitmap bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(0xFF0E1A2E);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        p.setColor(Color.WHITE);
        p.setTextSize(27);
        p.setLetterSpacing(0.04f);
        c.drawText("TERMINAR LA", 240, 102, p);
        c.drawText("NAVEGACIÓN", 240, 134, p);
        p.setLetterSpacing(0);
        float cy = 240, r = 70;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(14);
        p.setColor(0xFF24344F);
        c.drawCircle(240, cy, r, p);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(0xFFFF04E1);
        c.drawArc(new android.graphics.RectF(240 - r, cy - r, 240 + r, cy + r), -90, 360f * Math.max(0, Math.min(5, secondsLeft)) / 5f, false, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.WHITE);
        p.setTextSize(72);
        c.drawText(String.valueOf(secondsLeft), 240, cy + 22, p);
        p.setFakeBoldText(false);
        p.setTextSize(15);
        p.setColor(CARD_TEXT_MUTED);
        c.drawText("segundos", 240, cy + 46, p);
        p.setColor(0xFFDCE6F2);
        p.setTextSize(20);
        c.drawText("Quédate en esta página", 240, 352, p);
        c.drawText("y se cierra.", 240, 377, p);
        p.setColor(CARD_TEXT_MUTED);
        p.setTextSize(16);
        c.drawText("Para seguir, vuelve a la página 1.", 240, 408, p);
        return bmp;
    }

    static String describe(View v) {
        return String.format(Locale.US, "view centre=%.0f,%.0f heading=%.0f", v.ce, v.cn, v.heading);
    }
}
