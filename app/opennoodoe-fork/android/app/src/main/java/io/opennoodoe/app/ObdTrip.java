package io.opennoodoe.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A recording of the bike's data ("Grabar datos", 15-dic): one CSV line per second with the time, the position and speed of the GPS
 * of the phone and the 13 data of the OBD2 (empty when unknown), and what the app shows of it afterwards: the summary and the series
 * for the charts. No Android classes (tests on the PC). The file is written line by line: if the app or the phone is cut, what was
 * written stays a (shorter) recording.
 */
final class ObdTrip {
    private ObdTrip() {}

    static final String HEADER;

    static {
        StringBuilder h = new StringBuilder("segundos,hora,lat,lon,precision_m,vel_gps_kmh");
        for (Obd.Data d : Obd.ALL) h.append(',').append(d.csv);
        HEADER = h.toString();
    }

    /** The file name of a recording started at `millis` (local time): 20261215-182955.csv. */
    static String fileName(long millis) {
        return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date(millis)) + ".csv";
    }

    /** When a recording started, from its file name (0 if the name is not one of ours). */
    static long startOf(File f) {
        try {
            String n = f.getName();
            return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).parse(n.substring(0, 15)).getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- writing

    static final class Recorder {
        final File file;
        final long startMillis;
        private final Writer out;
        private int rows;
        private double gpsMetres;
        private double lastLat = Double.NaN, lastLon = Double.NaN;

        Recorder(File file, long startMillis) throws IOException {
            this.file = file;
            this.startMillis = startMillis;
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("no folder " + dir);
            out = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8);
            out.write(HEADER);
            out.write('\n');
            out.flush();
        }

        /**
         * One line: `nowMillis` (wall clock), the fix (NaN lat when there is none, or it is not precise enough) and the values in the
         * order of {@link Obd#ALL} (NaN = unknown).
         */
        synchronized void row(long nowMillis, double lat, double lon, double accuracy, double gpsKmh, double[] values) throws IOException {
            StringBuilder b = new StringBuilder();
            b.append(Math.max(0, Math.round((nowMillis - startMillis) / 1000.0))).append(',');
            b.append(new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(new java.util.Date(nowMillis))).append(',');
            boolean fix = !Double.isNaN(lat) && !Double.isNaN(lon);
            b.append(fix ? String.format(Locale.US, "%.6f,%.6f,%.0f,%.1f", lat, lon, accuracy, gpsKmh) : ",,,");
            for (int i = 0; i < Obd.ALL.length; i++) {
                b.append(',');
                double v = values == null || i >= values.length ? Double.NaN : values[i];
                if (!Double.isNaN(v)) b.append(String.format(Locale.US, "%." + (Obd.ALL[i].decimals + 1) + "f", v));
            }
            b.append('\n');
            out.write(b.toString());
            out.flush();
            rows++;
            if (fix) {
                if (!Double.isNaN(lastLat)) {
                    double d = metres(lastLat, lastLon, lat, lon);
                    if (d >= 2 || gpsKmh > 3) gpsMetres += d;
                }
                lastLat = lat;
                lastLon = lon;
            }
        }

        synchronized int rows() { return rows; }

        synchronized double gpsMetres() { return gpsMetres; }

        synchronized void close() {
            try { out.close(); } catch (IOException ignored) { /* nothing more to keep */ }
        }
    }

    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double r = 6_371_000, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    // ---------------------------------------------------------------- reading and the summary

    /** The lines of a recording: seconds, lat, lon, accuracy, GPS km/h, and the 13 values (NaN where empty). */
    static final class Row {
        int seconds;
        double lat = Double.NaN, lon = Double.NaN, accuracy = Double.NaN, gpsKmh = Double.NaN;
        final double[] v = new double[Obd.ALL.length];
    }

    static List<Row> read(File f) throws IOException {
        List<Row> rows = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line = r.readLine(); // header
            if (line == null) return rows;
            String[] head = line.split(",", -1);
            int[] col = new int[Obd.ALL.length];
            for (int i = 0; i < col.length; i++) {
                col[i] = -1;
                for (int k = 0; k < head.length; k++) if (head[k].equals(Obd.ALL[i].csv)) col[i] = k;
            }
            while ((line = r.readLine()) != null) {
                String[] c = line.split(",", -1);
                if (c.length < 6) continue; // a line cut in the middle
                Row row = new Row();
                try { row.seconds = Integer.parseInt(c[0].trim()); } catch (NumberFormatException e) { continue; }
                row.lat = num(c[2]);
                row.lon = num(c[3]);
                row.accuracy = num(c[4]);
                row.gpsKmh = num(c[5]);
                for (int i = 0; i < col.length; i++) row.v[i] = col[i] >= 0 && col[i] < c.length ? num(c[col[i]]) : Double.NaN;
                rows.add(row);
            }
        }
        return rows;
    }

    private static double num(String s) {
        if (s == null || s.trim().isEmpty()) return Double.NaN;
        try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return Double.NaN; }
    }

    /** What the summary screen shows. NaN where there was no data for it. */
    static final class Summary {
        int seconds, rows;
        double gpsKm, obdKm;
        /** Only the seconds with both speeds: their distances and the difference of the bike (positive: the bike says more). */
        int bothSeconds;
        double bothGpsKm, bothObdKm, diffPct = Double.NaN;
        double meanGps = Double.NaN, meanObd = Double.NaN, maxGps = Double.NaN, maxObd = Double.NaN;
        double rpmMax = Double.NaN, rpmMean = Double.NaN;
        double coolMin = Double.NaN, coolMax = Double.NaN, coolAt80 = Double.NaN, coolAt90 = Double.NaN; // minutes
        double battMin = Double.NaN, battMax = Double.NaN;
        /** The charts: up to MAX_POINTS buckets (means), NaN where a bucket has no data. Time of each bucket in seconds. */
        double[] t, gps, obd, rpm, cool;
    }

    static final int MAX_POINTS = 300;

    static Summary summarize(List<Row> rows) {
        Summary s = new Summary();
        s.rows = rows.size();
        if (rows.isEmpty()) return s;
        s.seconds = rows.get(rows.size() - 1).seconds;
        int iSpeed = Obd.index(Obd.SPEED), iRpm = Obd.index(Obd.RPM), iCool = Obd.index(Obd.COOLANT), iBatt = Obd.index(Obd.BATTERY);
        double gpsM = 0, obdKm = 0, bothG = 0, bothO = 0, sumG = 0, sumO = 0, rpmSum = 0;
        int moving = 0, rpmN = 0, both = 0;
        Row prev = null;
        for (Row r : rows) {
            int dt = prev == null ? 1 : Math.max(0, Math.min(5, r.seconds - prev.seconds)); // a gap longer than 5 s counts as 5 s at most
            double g = r.gpsKmh, o = r.v[iSpeed];
            if (prev != null && !Double.isNaN(r.lat) && !Double.isNaN(prev.lat) && r.seconds - prev.seconds <= 5) {
                double d = metres(prev.lat, prev.lon, r.lat, r.lon);
                if (d >= 2 || (!Double.isNaN(g) && g > 3)) gpsM += d;
            }
            if (!Double.isNaN(o)) obdKm += o * dt / 3600.0;
            if (!Double.isNaN(g) && !Double.isNaN(o)) {
                both += dt;
                bothG += g * dt / 3600.0;
                bothO += o * dt / 3600.0;
                if (g >= 5) { sumG += g; sumO += o; moving++; }
            }
            if (!Double.isNaN(g)) s.maxGps = Double.isNaN(s.maxGps) ? g : Math.max(s.maxGps, g);
            if (!Double.isNaN(o)) s.maxObd = Double.isNaN(s.maxObd) ? o : Math.max(s.maxObd, o);
            double rp = r.v[iRpm];
            if (!Double.isNaN(rp)) {
                s.rpmMax = Double.isNaN(s.rpmMax) ? rp : Math.max(s.rpmMax, rp);
                if (rp > 300) { rpmSum += rp; rpmN++; }
            }
            double c = r.v[iCool];
            if (!Double.isNaN(c)) {
                boolean first = Double.isNaN(s.coolMin);
                s.coolMin = first ? c : Math.min(s.coolMin, c);
                s.coolMax = first ? c : Math.max(s.coolMax, c);
                if (Double.isNaN(s.coolAt80) && c >= 80 && s.coolMin < 80) s.coolAt80 = r.seconds / 60.0;
                if (Double.isNaN(s.coolAt90) && c >= 90 && s.coolMin < 90) s.coolAt90 = r.seconds / 60.0;
            }
            double b = r.v[iBatt];
            if (!Double.isNaN(b)) {
                s.battMin = Double.isNaN(s.battMin) ? b : Math.min(s.battMin, b);
                s.battMax = Double.isNaN(s.battMax) ? b : Math.max(s.battMax, b);
            }
            prev = r;
        }
        s.gpsKm = gpsM / 1000;
        s.obdKm = obdKm;
        s.bothSeconds = both;
        s.bothGpsKm = bothG;
        s.bothObdKm = bothO;
        if (bothG >= 0.3) s.diffPct = (bothO / bothG - 1) * 100;
        if (moving >= 10) { s.meanGps = sumG / moving; s.meanObd = sumO / moving; }
        if (rpmN > 0) s.rpmMean = rpmSum / rpmN;

        // the charts: means per bucket
        int n = Math.max(1, Math.min(MAX_POINTS, s.seconds + 1));
        double width = (s.seconds + 1) / (double) n;
        s.t = new double[n];
        s.gps = bucket(rows, n, width, -1);
        s.obd = bucket(rows, n, width, iSpeed);
        s.rpm = bucket(rows, n, width, iRpm);
        s.cool = bucket(rows, n, width, iCool);
        for (int i = 0; i < n; i++) s.t[i] = (i + 0.5) * width;
        return s;
    }

    /** Means per bucket of one column (-1 = the GPS speed). */
    private static double[] bucket(List<Row> rows, int n, double width, int col) {
        double[] sum = new double[n];
        int[] cnt = new int[n];
        for (Row r : rows) {
            double v = col < 0 ? r.gpsKmh : r.v[col];
            if (Double.isNaN(v)) continue;
            int i = Math.min(n - 1, (int) (r.seconds / width));
            sum[i] += v;
            cnt[i]++;
        }
        double[] out = new double[n];
        for (int i = 0; i < n; i++) out[i] = cnt[i] == 0 ? Double.NaN : sum[i] / cnt[i];
        return out;
    }
}
