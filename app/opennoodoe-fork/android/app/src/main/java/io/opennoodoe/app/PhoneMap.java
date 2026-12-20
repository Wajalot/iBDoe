package io.opennoodoe.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;

/** The map on the phone: the same picture the display gets (heading up, streets, route, turns), with zoom and drag; before the ride, the whole route. */
final class PhoneMap {
    private PhoneMap() {}

    static final double NAV_MPP = 0.95;          // the same zoom as page 3 of the display
    static final double MIN_MPP = 0.25, MAX_MPP = 12;

    /** Whether the snapshot is a navigation (heading up, following the rider) rather than the preview of a route (north up, whole route). */
    static boolean following(NoodoeService.NavSnap s) {
        return (s.phase == NoodoeService.NavPhase.NAVIGATING || s.phase == NoodoeService.NavPhase.ARRIVED) && s.pos != null;
    }

    /**
     * The view the phone draws: centred on the rider (navigating, his heading up) or on the route (preview, north up), moved by
     * `panE/panN` metres, zoomed by `zoom` and turned by `rotation` degrees (two fingers).
     */
    static NavMap.View view(NoodoeService.NavSnap s, double zoom, double panE, double panN, double rotation) {
        return view(s, zoom, panE, panN, rotation, null);
    }

    /**
     * The full-screen map: a picture of `w` x `h` (the short side is 480, like the square map, so lines and letters keep their size)
     * with cards over it; `free` is the part they leave uncovered. Riding, the rider goes at (riderX, riderY) of the picture, low in it,
     * to see more of the road ahead.
     */
    static final class Frame {
        final int w, h;
        final float riderX, riderY;
        final NavMap.Free free;

        Frame(int w, int h, float riderX, float riderY, NavMap.Free free) {
            this.w = w; this.h = h; this.riderX = riderX; this.riderY = riderY; this.free = free;
        }
    }

    /** Sizes of the cards over the full-screen map (dp); MainActivity lays them out with the same numbers. */
    static final int FS_MARGIN = 10, FS_CARD_H = 100, FS_BUBBLE = 64, FS_TOP_W_LAND = 340;

    /**
     * The picture under a full screen of W x H pixels (density = pixels per dp; cut* = the camera hole and bars kept clear): its short
     * side is 480 like the square map (same lines and letters), the free part is what the turn card (top; top left in landscape)
     * leaves, down to the bottom edge (the trip data and the buttons are small piles in the bottom corners), and the rider goes low
     * in it to see more road ahead.
     */
    static Frame frameFor(int W, int H, float density, int cutL, int cutT, int cutR, int cutB) {
        boolean land = W > H;
        double k = (double) NavMap.SIZE / Math.min(W, H); // picture pixels per screen pixel
        int w = (int) Math.round(W * k), h = (int) Math.round(H * k);
        float m = FS_MARGIN * density;
        float freeTop = land ? (float) (cutT * k) + 6 : (float) ((m + cutT + FS_CARD_H * density) * k) + 6;
        float freeLeft = land ? (float) ((m + cutL + FS_TOP_W_LAND * density) * k) : (float) (cutL * k);
        float freeRight = (float) (w - cutR * k);
        float freeBottom = (float) ((H - m - cutB) * k);
        float cx = (freeLeft + freeRight) / 2;
        NavMap.Free free = new NavMap.Free(freeLeft, freeTop, freeRight, freeBottom, cx, freeBottom - 34, freeRight - 34, freeTop + 34);
        float riderY = freeTop + (freeBottom - freeTop) * (land ? 0.66f : 0.72f);
        return new Frame(w, h, cx, riderY, free);
    }

    /** As {@link #view(NoodoeService.NavSnap, double, double, double, double)}, in a full-screen frame (null: the square map). */
    static NavMap.View view(NoodoeService.NavSnap s, double zoom, double panE, double panN, double rotation, Frame f) {
        NavMap.Route r = s.route;
        if (r == null) return null;
        if (following(s)) {
            double mpp = Math.max(MIN_MPP, Math.min(MAX_MPP, NAV_MPP * zoom));
            if (f == null) return new NavMap.View(s.pos[0] + panE, s.pos[1] + panN, normalize(s.heading + rotation), mpp);
            return new NavMap.View(s.pos[0] + panE, s.pos[1] + panN, normalize(s.heading + rotation), mpp, f.w, f.h, f.riderX, f.riderY, f.free);
        }
        double minE = Double.MAX_VALUE, maxE = -Double.MAX_VALUE, minN = Double.MAX_VALUE, maxN = -Double.MAX_VALUE;
        for (int i = 0; i < r.e.length; i++) {
            minE = Math.min(minE, r.e[i]); maxE = Math.max(maxE, r.e[i]);
            minN = Math.min(minN, r.n[i]); maxN = Math.max(maxN, r.n[i]);
        }
        if (f == null) {
            double fit = Math.max(Math.max(maxE - minE, maxN - minN), 200) / 380.0; // the route fills the picture
            double mpp = Math.max(MIN_MPP, fit * zoom);
            return new NavMap.View((minE + maxE) / 2 + panE, (minN + maxN) / 2 + panN, normalize(rotation), mpp);
        }
        // full screen: the route fills the part the cards leave free, centred in it
        NavMap.Free fr = f.free;
        double fw = Math.max(120, fr.right - fr.left - 60), fh = Math.max(120, fr.bottom - fr.top - 80);
        double fit = Math.max(Math.max(maxE - minE, 200) / fw, Math.max(maxN - minN, 200) / fh);
        double mpp = Math.max(MIN_MPP, fit * zoom);
        return new NavMap.View((minE + maxE) / 2 + panE, (minN + maxN) / 2 + panN, normalize(rotation), mpp, f.w, f.h,
                (fr.left + fr.right) / 2, (fr.top + fr.bottom) / 2, fr);
    }

    static double normalize(double deg) { return ((deg % 360) + 360) % 360; }

    /**
     * Metres east/north that the centre of the view moves when a finger drags the picture by (dx, dy) pixels of the picture
     * (480 px wide): the map follows the finger. Undoes the heading-up rotation of {@link NavMap.View#toPx}.
     */
    static double[] dragToMetres(NavMap.View v, double dx, double dy) {
        double right = -dx * v.mpp, forward = dy * v.mpp; // the centre goes the opposite way to the finger
        double h = Math.toRadians(v.heading);
        return new double[]{right * Math.cos(h) + forward * Math.sin(h), -right * Math.sin(h) + forward * Math.cos(h)};
    }

    /** `zoom` multiplies the metres per pixel (< 1 closer, > 1 farther); `panE/panN` move the view (metres). Null when there is no route yet. */
    static Bitmap render(NoodoeService.NavSnap s, double zoom, double panE, double panN, double rotation) {
        return render(s, zoom, panE, panN, rotation, null);
    }

    static Bitmap render(NoodoeService.NavSnap s, double zoom, double panE, double panN, double rotation, Frame f) {
        return render(s, zoom, panE, panN, rotation, f, null);
    }

    /** `closed`: the closed streets, {e, n, bearing (-1 both ways), kind} (see {@link #drawClosures}). */
    static Bitmap render(NoodoeService.NavSnap s, double zoom, double panE, double panN, double rotation, Frame f, double[][] closed) {
        NavMap.View v = view(s, zoom, panE, panN, rotation, f);
        if (v == null) return null;
        NavMap.Route r = s.route;
        boolean nav = following(s);
        double sp = nav ? s.sp : 0;
        Bitmap b = NavMap.renderCore(r, s.roads, sp, v, s.turns, niceBar(v.mpp), 1e9, s.lost, true, false);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        drawClosures(c, v, closed, Math.max(0.7f, Math.min(1.0f, (float) (1.2 / Math.sqrt(v.mpp)))));
        drawMarks(c, v, s.marks);
        if (nav) {
            // where we are, with a wedge pointing where we go (up, unless the map was turned); off the centre when the map was moved
            float[] q = v.toPx(s.pos[0], s.pos[1]);
            float cx = q[0], cy = q[1];
            c.save();
            c.rotate((float) (s.heading - v.heading), cx, cy);
            Path w = new Path();
            w.moveTo(cx, cy - 30); w.lineTo(cx - 15, cy + 14); w.lineTo(cx, cy + 6); w.lineTo(cx + 15, cy + 14); w.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.WHITE);
            c.drawPath(w, p);
            Path w2 = new Path();
            w2.moveTo(cx, cy - 24); w2.lineTo(cx - 11, cy + 10); w2.lineTo(cx, cy + 3); w2.lineTo(cx + 11, cy + 10); w2.close();
            p.setColor(0xFF1565C0);
            c.drawPath(w2, p);
            c.restore();
        } else if (s.pos != null) {
            float[] q = v.toPx(s.pos[0], s.pos[1]);
            p.setColor(Color.WHITE);
            c.drawCircle(q[0], q[1], 13, p);
            p.setColor(0xFF1565C0);
            c.drawCircle(q[0], q[1], 9, p);
        }
        return b;
    }

    /** Cameras (a speed-limit sign), average-speed sections (sign at the start, "end of limit" at the end) and incidents (a warning triangle). */
    static void drawMarks(Canvas c, NavMap.View v, double[][] marks) {
        if (marks == null) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        java.util.List<float[]> drawn = new java.util.ArrayList<>();
        for (double[] m : marks) {
            float[] q = v.toPx(m[0], m[1]);
            float x = q[0], y = q[1];
            if (x < -30 || x > v.w + 30 || y < -30 || y > v.h + 30) continue;
            // a sign on top of another is not read: with a long route seen whole they pile up (20-dic). Zoomed in, all of them show.
            boolean over = false;
            for (float[] d : drawn) if (Math.abs(d[0] - x) < 30 && Math.abs(d[1] - y) < 30) { over = true; break; }
            if (over) continue;
            drawn.add(new float[]{x, y});
            int kind = (int) m[2], limit = (int) m[3];
            if (kind == NoodoeService.MARK_INCIDENT) {
                Path t = new Path();
                t.moveTo(x, y - 17); t.lineTo(x + 16, y + 11); t.lineTo(x - 16, y + 11); t.close();
                p.setStyle(Paint.Style.FILL); p.setColor(0xFFFFB547); c.drawPath(t, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); p.setColor(0xFFC62828); c.drawPath(t, p);
                p.setStyle(Paint.Style.FILL); p.setColor(Color.BLACK); p.setTextSize(17); c.drawText("!", x, y + 8, p);
            } else if (kind == NoodoeService.MARK_SECTION_END) {
                p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); c.drawCircle(x, y, 13, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(0xFF555555); c.drawCircle(x, y, 13, p);
                p.setStrokeWidth(3); c.drawLine(x - 8, y + 8, x + 8, y - 8, p);
            } else {
                p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); c.drawCircle(x, y, 16, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4.5f); p.setColor(0xFFD32F2F); c.drawCircle(x, y, 14, p);
                p.setStyle(Paint.Style.FILL); p.setColor(Color.BLACK);
                if (limit > 0) {
                    p.setTextSize(limit >= 100 ? 12 : 14);
                    c.drawText(String.valueOf(limit), x, y + 5, p);
                } else { // no known limit: a small camera
                    c.drawRoundRect(x - 7, y - 4, x + 7, y + 5, 2, 2, p);
                    p.setColor(Color.WHITE); c.drawCircle(x, y + 0.5f, 2.5f, p);
                }
                if (kind == NoodoeService.MARK_SECTION) { // a section: a small tag under the sign
                    p.setTextSize(9);
                    float half = p.measureText("TRAMO") / 2 + 4;
                    p.setColor(0xFFD32F2F); c.drawRoundRect(x - half, y + 15, x + half, y + 27, 3, 3, p);
                    p.setColor(Color.WHITE); c.drawText("TRAMO", x, y + 24.5f, p);
                }
            }
        }
    }

    static final int CLOSED_MANUAL = 0, CLOSED_CITY = 1, CLOSED_CITY_WARN = 2;

    /**
     * Closed streets: a "no entry" sign (red; orange for a city closure that is only a warning) and, closed one way, a red arrow along the
     * closed direction of travel, on its right-hand side (where that traffic goes).
     */
    static void drawClosures(Canvas c, NavMap.View v, double[][] closed, float k) {
        if (closed == null) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (double[] m : closed) {
            float[] q = v.toPx(m[0], m[1]);
            float x = q[0], y = q[1];
            if (x < -40 || x > v.w + 40 || y < -40 || y > v.h + 40) continue;
            int color = (int) m[3] == CLOSED_CITY_WARN ? 0xFFEF6C00 : 0xFFD32F2F;
            if (m[2] >= 0) arrow(c, x, y, (float) (m[2] - v.heading), 13 * k, 28 * k, color, 0xFFFFFFFF, p);
            float r = 11 * k;
            p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); c.drawCircle(x, y, r + 2.5f * k, p);
            p.setColor(color); c.drawCircle(x, y, r, p);
            p.setColor(Color.WHITE); c.drawRect(x - r * 0.62f, y - r * 0.2f, x + r * 0.62f, y + r * 0.2f, p);
        }
    }

    /** An arrow pointing `deg` (0 = up in the picture), `side` px to its right of (x, y), `len` long, with a halo. */
    static void arrow(Canvas c, float x, float y, float deg, float side, float len, int color, int halo, Paint p) {
        c.save();
        c.rotate(deg, x, y);
        float ax = x + side;
        Path a = new Path();
        a.moveTo(ax, y - len / 2 - len * 0.05f);
        a.lineTo(ax + len * 0.32f, y - len / 2 + len * 0.3f);
        a.lineTo(ax + len * 0.1f, y - len / 2 + len * 0.3f);
        a.lineTo(ax + len * 0.1f, y + len / 2);
        a.lineTo(ax - len * 0.1f, y + len / 2);
        a.lineTo(ax - len * 0.1f, y - len / 2 + len * 0.3f);
        a.lineTo(ax - len * 0.32f, y - len / 2 + len * 0.3f);
        a.close();
        p.setStyle(Paint.Style.STROKE); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeWidth(Math.max(3, len * 0.12f)); p.setColor(halo); c.drawPath(a, p);
        p.setStyle(Paint.Style.FILL); p.setColor(color); c.drawPath(a, p);
        c.restore();
    }

    /**
     * The picture of the "which way is closed?" question: the streets around the point, turned like the map he is looking at, with a
     * blue arrow along the street (bearing) and a magenta one the other way, each on its right-hand side, and the point in the middle.
     */
    static Bitmap closurePreview(NavMap.Route route, NavMap.Roads roads, double e, double n, double bearing, double viewHeading, int w, int h) {
        NavMap.View v = new NavMap.View(e, n, viewHeading, 0.35, w, h, w / 2f, h / 2f, null);
        Bitmap b = route != null ? NavMap.renderCore(route, roads, 0, v, new int[0][], 20, 1e9, false, true, false)
                : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        if (route == null) { c.drawColor(0xFFEFEBE0); if (roads != null) NavMap.drawRoads(c, roads, v); }
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float rel = (float) (bearing - viewHeading);
        arrow(c, w / 2f, h / 2f, rel, 26, 90, Ui.CYAN, 0xFF0B1220, p);
        arrow(c, w / 2f, h / 2f, rel + 180, 26, 90, Ui.MAGENTA, 0xFF0B1220, p);
        p.setStyle(Paint.Style.FILL); p.setColor(0xFF0B1220); c.drawCircle(w / 2f, h / 2f, 7, p);
        p.setColor(Color.WHITE); c.drawCircle(w / 2f, h / 2f, 4, p);
        return b;
    }

    /** A round scale-bar length of about 100 pixels. */
    static int niceBar(double mpp) {
        double target = mpp * 100;
        int[] steps = {10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000};
        int best = steps[0];
        for (int st : steps) if (Math.abs(st - target) < Math.abs(best - target)) best = st;
        return best;
    }
}
