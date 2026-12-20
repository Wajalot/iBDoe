package io.opennoodoe.app;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * "Grabar recorrido": the GPS positions of a ride, written as they come to a working file (so a crash loses nothing) and turned into
 * a GPX route when it stops. Imprecise fixes and the jitter of standing still are left out. Pure Java.
 */
final class TrackRecorder {
    static final float MAX_ACCURACY = 35;  // metres: worse fixes are not recorded
    static final double MIN_STEP = 4;      // metres: closer points are jitter (unless some time passed)
    static final long KEEP_EVERY_MS = 15_000;

    private final File work;
    private BufferedWriter out;
    final long startMs;
    private int points;
    private double metres, maxSpeed, lastLat, lastLon;
    private long lastT, lastFlush, movingMs;
    private float lastSpeed;

    /** Starts a new recording in `work` (any old working file there is overwritten: recover it before). */
    TrackRecorder(File work, long startMs) throws IOException {
        this.work = work;
        this.startMs = startMs;
        File dir = work.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        out = new BufferedWriter(new FileWriter(work));
        out.write("#start " + startMs + "\n");
    }

    /** A position from the GPS. True if it was recorded. */
    synchronized boolean fix(long timeMs, double lat, double lon, float accuracy, float speed, double altitude, boolean hasAltitude) {
        if (out == null || accuracy > MAX_ACCURACY) return false;
        lastSpeed = speed;
        if (points > 0) {
            double d = Places.metres(lastLat, lastLon, lat, lon);
            if (d < MIN_STEP && timeMs - lastT < KEEP_EVERY_MS) return false;
            metres += d;
            if (speed > 1.5f) movingMs += Math.min(timeMs - lastT, 10_000);
        }
        maxSpeed = Math.max(maxSpeed, speed);
        lastLat = lat;
        lastLon = lon;
        lastT = timeMs;
        points++;
        try {
            out.write(String.format(Locale.US, "%d,%.7f,%.7f,%s,%.1f\n", timeMs, lat, lon, hasAltitude ? String.format(Locale.US, "%.1f", altitude) : "", speed));
            if (timeMs - lastFlush > 5000) { out.flush(); lastFlush = timeMs; }
        } catch (IOException ignored) {
            // keep counting; the GPX is made from what reached the file
        }
        return true;
    }

    synchronized int points() { return points; }
    synchronized double metres() { return metres; }
    synchronized double maxSpeed() { return maxSpeed; }
    synchronized float lastSpeed() { return lastSpeed; }
    synchronized long movingMs() { return movingMs; }

    /** Stops and writes the GPX `name`.gpx into `dir` (another name if it exists). Null if nothing was recorded. */
    synchronized File finish(File dir, String name) throws IOException {
        return finish(dir, name, Long.MAX_VALUE);
    }

    /** The same, keeping only the positions up to `untilMs` (GPS time): the ride ended there and the rest was the walk away. */
    synchronized File finish(File dir, String name, long untilMs) throws IOException {
        if (out != null) { out.close(); out = null; }
        return toGpx(work, dir, name, untilMs);
    }

    /** Stops without keeping anything. */
    synchronized void discard() {
        try { if (out != null) out.close(); } catch (IOException ignored) { /* nothing to keep */ }
        out = null;
        //noinspection ResultOfMethodCallIgnored
        work.delete();
    }

    /** Turns a working file (also one left by a recording that was cut) into a GPX. Null, and the file deleted, if it has no points. */
    static File toGpx(File work, File dir, String name) throws IOException {
        return toGpx(work, dir, name, Long.MAX_VALUE);
    }

    /** The same with the positions up to `untilMs` only. */
    static File toGpx(File work, File dir, String name, long untilMs) throws IOException {
        if (!work.isFile()) return null;
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        File gpx = freeFile(dir, safeFileName(name));
        int n = 0;
        try (BufferedReader in = new BufferedReader(new FileReader(work)); BufferedWriter w = new BufferedWriter(new FileWriter(gpx))) {
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"iBDoe (grabado)\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n");
            w.write("<trk><name>" + xml(name) + "</name><trkseg>\n");
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("#")) continue;
                String[] f = line.split(",", -1);
                if (f.length < 3) continue;
                try {
                    long t = Long.parseLong(f[0]);
                    if (t > untilMs) continue;
                    double la = Double.parseDouble(f[1]), lo = Double.parseDouble(f[2]);
                    w.write(String.format(Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\">", la, lo));
                    if (f.length > 3 && !f[3].isEmpty()) w.write("<ele>" + f[3] + "</ele>");
                    w.write("<time>" + iso.format(new Date(t)) + "</time></trkpt>\n");
                    n++;
                } catch (NumberFormatException ignored) {
                    // a line cut by a crash
                }
            }
            w.write("</trkseg></trk>\n</gpx>\n");
        }
        //noinspection ResultOfMethodCallIgnored
        work.delete();
        if (n < 2) {
            //noinspection ResultOfMethodCallIgnored
            gpx.delete();
            return null;
        }
        return gpx;
    }

    /** A name that is fine as a file name on Android (letters, numbers, spaces and a few signs). */
    static String safeFileName(String name) {
        String s = name == null ? "" : name.trim().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (s.startsWith(".")) s = s.replaceFirst("^\\.+", "").trim();
        if (s.length() > 60) s = s.substring(0, 60).trim();
        return s.isEmpty() ? "Recorrido" : s;
    }

    /** dir/base.gpx, or dir/base (2).gpx... if it exists. */
    static File freeFile(File dir, String base) {
        File f = new File(dir, base + ".gpx");
        for (int i = 2; f.exists(); i++) f = new File(dir, base + " (" + i + ").gpx");
        return f;
    }

    static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
