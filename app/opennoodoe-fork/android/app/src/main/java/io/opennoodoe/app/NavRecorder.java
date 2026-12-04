package io.opennoodoe.app;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Record of one navigation: track.csv (a line per second), events.txt (voice, route lost, recalculations, link cuts) and track.gpx at the end. */
final class NavRecorder {
    private final File dir;
    private BufferedWriter csv, events;
    private final List<double[]> points = new ArrayList<>(); // time ms, lat, lon
    private final SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private long lastFlush;

    NavRecorder(File dir) throws IOException {
        this.dir = dir;
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        csv = new BufferedWriter(new FileWriter(new File(dir, "track.csv")));
        csv.write("time_utc,lat,lon,accuracy_m,speed_ms,bearing_deg,progress_m,remaining_m,state\n");
        events = new BufferedWriter(new FileWriter(new File(dir, "events.txt")));
    }

    File dir() { return dir; }

    synchronized void fix(long timeMs, double lat, double lon, float accuracy, float speed, float bearing, double progress, double remaining, String state) {
        if (csv == null) return;
        try {
            csv.write(String.format(Locale.US, "%s,%.6f,%.6f,%.0f,%.1f,%.0f,%.0f,%.0f,%s\n", iso.format(new Date(timeMs)), lat, lon, accuracy, speed, bearing, progress, remaining, state));
            points.add(new double[]{timeMs, lat, lon});
            flushSometimes();
        } catch (IOException ignored) {
            // the record is a help, never a reason to stop navigating
        }
    }

    synchronized void event(String text) {
        if (events == null) return;
        try {
            events.write(clock.format(new Date()) + "  " + text + "\n");
            flushSometimes();
        } catch (IOException ignored) {
            // see above
        }
    }

    private void flushSometimes() throws IOException {
        long now = System.currentTimeMillis();
        if (now - lastFlush > 5000) {
            lastFlush = now;
            csv.flush();
            events.flush();
        }
    }

    synchronized void close() {
        if (csv == null) return;
        try {
            csv.close();
            events.close();
            try (BufferedWriter gpx = new BufferedWriter(new FileWriter(new File(dir, "track.gpx")))) {
                gpx.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"iBDoe\"><trk><name>Recorrido</name><trkseg>\n");
                for (double[] p : points) {
                    gpx.write(String.format(Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time></trkpt>\n", p[1], p[2], iso.format(new Date((long) p[0]))));
                }
                gpx.write("</trkseg></trk></gpx>\n");
            }
        } catch (IOException ignored) {
            // nothing more to do
        }
        csv = null;
        events = null;
    }
}
