package io.opennoodoe.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import java.util.Locale;

/**
 * The charts of a recording's summary (15-dic): speed of the GPS against the bike's, revs and coolant, as pictures for the phone.
 * One axis each; the two speeds share it (same unit). Colours checked for colour blindness on the dark card: blue #338CED and
 * orange #E76624 (they also differ in lightness); the text keeps the colours of the app.
 */
final class ObdCharts {
    private ObdCharts() {}

    static final int BLUE = 0xFF338CED, ORANGE = 0xFFE76624, CARD = 0xFF141D2E, BAND = 0xFF1A2436;

    /** Speeds: GPS (blue) and bike (orange), with "sin GPS" where only the bike has data. */
    static Bitmap speed(ObdTrip.Summary s, int w, float dp) {
        double top = Math.max(100, Math.ceil(Math.max(nz(max(s.gps)), nz(max(s.obd))) / 50) * 50);
        Chart c = new Chart(w, dp, s.seconds, 0, top);
        c.legend(new String[]{"GPS (móvil)", "Moto (OBD2)"}, new int[]{BLUE, ORANGE});
        c.grid(new double[]{0, top / 2, top}, new String[]{null, fmt(top / 2), fmt(top) + " km/h"});
        c.gaps(s.t, s.gps, s.obd, "sin GPS");
        c.line(s.t, s.obd, ORANGE, false);
        c.line(s.t, s.gps, BLUE, true);
        c.axis();
        return c.bmp;
    }

    static Bitmap rpm(ObdTrip.Summary s, int w, float dp) {
        double top = Math.max(4000, Math.ceil(nz(max(s.rpm)) / 1000) * 1000);
        Chart c = new Chart(w, dp, s.seconds, 0, top);
        c.grid(new double[]{0, top / 2, top}, new String[]{null, dots(top / 2), dots(top) + " rpm"});
        c.line(s.t, s.rpm, BLUE, false);
        c.axis();
        return c.bmp;
    }

    static Bitmap coolant(ObdTrip.Summary s, int w, float dp) {
        double lo = Math.min(50, Math.floor(nz(min(s.cool)) / 10) * 10), hi = Math.max(100, Math.ceil(nz(max(s.cool)) / 10) * 10);
        Chart c = new Chart(w, dp, s.seconds, lo, hi);
        double mid = Math.round((lo + hi) / 2);
        c.grid(new double[]{lo, mid, hi}, new String[]{null, fmt(mid), fmt(hi) + " °C"});
        c.line(s.t, s.cool, BLUE, false);
        if (!Double.isNaN(s.coolAt80)) c.mark(s.coolAt80 * 60, 80, "80 °C a los " + Math.round(s.coolAt80) + " min");
        if (!Double.isNaN(s.coolAt90)) c.mark(s.coolAt90 * 60, 90, "90 °C a los " + Math.round(s.coolAt90) + " min");
        c.axis();
        return c.bmp;
    }

    private static double nz(double v) { return Double.isNaN(v) ? 0 : v; }

    static double max(double[] a) {
        double m = Double.NaN;
        if (a != null) for (double v : a) if (!Double.isNaN(v)) m = Double.isNaN(m) ? v : Math.max(m, v);
        return m;
    }

    static double min(double[] a) {
        double m = Double.NaN;
        if (a != null) for (double v : a) if (!Double.isNaN(v)) m = Double.isNaN(m) ? v : Math.min(m, v);
        return m;
    }

    private static String fmt(double v) { return String.valueOf(Math.round(v)); }

    private static String dots(double v) { return String.format(Locale.US, "%,d", Math.round(v)).replace(',', '.'); }

    /** One chart: a plot with its grid, the minutes underneath and, if any, a legend on top. */
    private static final class Chart {
        final Bitmap bmp;
        final Canvas c;
        final float dp, left, right, plotTop, plotBottom;
        final double seconds, lo, hi;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float legendH;

        Chart(int w, float dp, double seconds, double lo, double hi) {
            this.dp = dp;
            this.seconds = Math.max(1, seconds);
            this.lo = lo;
            this.hi = hi;
            int h = Math.round(170 * dp);
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            c = new Canvas(bmp);
            c.drawColor(CARD);
            left = 0;
            right = w;
            plotTop = 30 * dp;
            plotBottom = h - 22 * dp;
        }

        void legend(String[] names, int[] colors) {
            p.setTextSize(12 * dp);
            p.setStyle(Paint.Style.FILL);
            float x = left;
            for (int i = 0; i < names.length; i++) {
                p.setColor(colors[i]);
                c.drawRoundRect(x, 6 * dp, x + 18 * dp, 8 * dp, dp, dp, p);
                p.setColor(Ui.TEXT);
                c.drawText(names[i], x + 24 * dp, 11 * dp, p);
                x += 24 * dp + p.measureText(names[i]) + 18 * dp;
            }
            legendH = 4 * dp;
        }

        float x(double sec) { return (float) (left + (right - left) * Math.max(0, Math.min(1, sec / seconds))); }

        float y(double v) {
            float top = plotTop + legendH;
            return (float) (plotBottom - (plotBottom - top) * (v - lo) / (hi - lo));
        }

        void grid(double[] at, String[] labels) {
            p.setStrokeWidth(Math.max(1, dp));
            p.setTextSize(10.5f * dp);
            for (int i = 0; i < at.length; i++) {
                float yy = y(at[i]);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Ui.LINE);
                c.drawLine(left, yy, right, yy, p);
                if (labels[i] != null) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(Ui.MUTED);
                    c.drawText(labels[i], left, yy - 4 * dp, p);
                }
            }
        }

        /** Shaded where `missing` has no data but `other` has (the GPS was off while the bike was read). */
        void gaps(double[] t, double[] missing, double[] other, String label) {
            if (t == null) return;
            int run = -1;
            for (int i = 0; i <= t.length; i++) {
                boolean gap = i < t.length && Double.isNaN(missing[i]) && !Double.isNaN(other[i]);
                if (gap && run < 0) run = i;
                if (!gap && run >= 0) {
                    if (i - run >= 3) {
                        double half = seconds / t.length / 2;
                        float x0 = x(t[run] - half), x1 = x(t[i - 1] + half);
                        p.setStyle(Paint.Style.FILL);
                        p.setColor(BAND);
                        c.drawRect(x0, plotTop + legendH, x1, plotBottom, p);
                        p.setTextSize(10.5f * dp);
                        if (x1 - x0 > p.measureText(label) + 6 * dp) {
                            p.setColor(Ui.MUTED);
                            p.setTextAlign(Paint.Align.CENTER);
                            c.drawText(label, (x0 + x1) / 2, plotTop + legendH + 14 * dp, p);
                            p.setTextAlign(Paint.Align.LEFT);
                        }
                    }
                    run = -1;
                }
            }
        }

        /** A line broken where there is no data; `ring`: drawn over a halo of the card colour, to stand out over the other line. */
        void line(double[] t, double[] v, int color, boolean ring) {
            if (t == null || v == null) return;
            Path path = new Path();
            boolean open = false;
            for (int i = 0; i < t.length; i++) {
                if (Double.isNaN(v[i])) { open = false; continue; }
                float xx = x(t[i]), yy = y(Math.max(lo, Math.min(hi, v[i])));
                if (!open) { path.moveTo(xx, yy); open = true; } else path.lineTo(xx, yy);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
            if (ring) {
                p.setColor(CARD);
                p.setStrokeWidth(5 * dp);
                c.drawPath(path, p);
            }
            p.setColor(color);
            p.setStrokeWidth(2 * dp);
            c.drawPath(path, p);
        }

        void mark(double sec, double v, String label) {
            float xx = x(sec), yy = y(v);
            p.setStyle(Paint.Style.FILL);
            p.setColor(CARD);
            c.drawCircle(xx, yy, 7 * dp, p);
            p.setColor(BLUE);
            c.drawCircle(xx, yy, 5 * dp, p);
            p.setColor(0xFFC9D4E5);
            p.setTextSize(11 * dp);
            float tw = p.measureText(label);
            float tx = xx + 9 * dp + tw > right ? xx - 9 * dp - tw : xx + 9 * dp;
            c.drawText(label, tx, yy + 14 * dp, p);
        }

        /** The time under the chart: minutes, or seconds when it is shorter than 2 min (a lone "0" looked like a value). */
        void axis() {
            boolean secs = seconds < 120;
            double span = secs ? seconds : seconds / 60.0;
            int step = secs ? (seconds <= 60 ? 15 : 30) : span <= 10 ? 2 : span <= 30 ? 5 : span <= 60 ? 10 : span <= 120 ? 20 : 30;
            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.MUTED);
            p.setTextSize(10.5f * dp);
            float base = plotBottom + 15 * dp;
            int last = (int) (Math.floor(span / step) * step);
            for (int m = 0; m <= last; m += step) {
                String s = m == last && m > 0 ? m + (secs ? " s" : " min") : String.valueOf(m);
                float xx = x(secs ? m : m * 60.0);
                float tw = p.measureText(s);
                c.drawText(s, Math.max(left, Math.min(right - tw, xx - tw / 2)), base, p);
            }
        }
    }
}
