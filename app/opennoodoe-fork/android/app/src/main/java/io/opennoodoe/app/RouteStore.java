package io.opennoodoe.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * "Rutas guardadas": the GPX routes opened in the app and the rides recorded with it, as .gpx files in one folder, with a small
 * index (index.tsv) so the list does not have to read every file. Pure Java.
 */
final class RouteStore {
    static final String IMPORTED = "gpx", RECORDED = "grabado";

    static final class Entry {
        final String file, name, kind;
        final double km;
        final int named;
        final long seconds, addedMs;

        Entry(String file, String name, String kind, double km, int named, long seconds, long addedMs) {
            this.file = file; this.name = name; this.kind = kind; this.km = km; this.named = named; this.seconds = seconds; this.addedMs = addedMs;
        }

        String line() {
            return String.format(Locale.US, "%s\t%s\t%s\t%.2f\t%d\t%d\t%d", file, name.replace('\t', ' '), kind, km, named, seconds, addedMs);
        }

        static Entry parse(String line) {
            String[] f = line.split("\t", -1);
            if (f.length < 7) return null;
            try {
                return new Entry(f[0], f[1], f[2], Double.parseDouble(f[3]), Integer.parseInt(f[4]), Long.parseLong(f[5]), Long.parseLong(f[6]));
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    final File dir;

    RouteStore(File dir) { this.dir = dir; }

    File file(Entry e) { return new File(dir, e.file); }

    /** Newest first; entries whose file is gone are left out. */
    synchronized List<Entry> list() {
        List<Entry> out = new ArrayList<>();
        File idx = new File(dir, "index.tsv");
        if (!idx.isFile()) return out;
        try {
            for (String line : new String(Files.readAllBytes(idx.toPath()), StandardCharsets.UTF_8).split("\n")) {
                Entry e = Entry.parse(line);
                if (e != null && new File(dir, e.file).isFile()) out.add(e);
            }
        } catch (IOException ignored) {
            // an unreadable index: an empty list, the files stay
        }
        out.sort((a, b) -> Long.compare(b.addedMs, a.addedMs));
        return out;
    }

    private void write(List<Entry> list) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        StringBuilder b = new StringBuilder();
        for (Entry e : list) b.append(e.line()).append('\n');
        File tmp = new File(dir, "index.tsv.tmp");
        try (OutputStream o = new FileOutputStream(tmp)) { o.write(b.toString().getBytes(StandardCharsets.UTF_8)); }
        if (!tmp.renameTo(new File(dir, "index.tsv"))) throw new IOException("index not saved");
    }

    /** Adds a GPX already written in the folder (a recorded ride). */
    synchronized Entry addFile(File gpx, String name, String kind, double km, int named, long seconds, long now) throws IOException {
        Entry e = new Entry(gpx.getName(), name, kind, km, named, seconds, now);
        List<Entry> l = list();
        l.add(e);
        write(l);
        return e;
    }

    /**
     * Keeps a copy of a GPX route opened in the app (shared from WhatsApp, Telegram, a file...). If the same route (the same file, or
     * the same name and length) is already kept, it only moves to the top of the list, with the name it has there.
     */
    synchronized Entry importGpx(String xml, String name, double km, int named, long now) throws IOException {
        List<Entry> l = list();
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < l.size(); i++) {
            Entry o = l.get(i);
            if (Math.abs(o.km - km) >= 0.05) continue;
            // the same file (also after a rename: the name in the list is no longer the one inside the GPX), or the same name and length
            if ((o.kind.equals(IMPORTED) && o.name.equals(name)) || sameBytes(new File(dir, o.file), bytes)) {
                Entry moved = new Entry(o.file, o.name, o.kind, o.km, o.named, o.seconds, now);
                l.set(i, moved);
                write(l);
                return moved;
            }
        }
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File f = TrackRecorder.freeFile(dir, TrackRecorder.safeFileName(name));
        try (OutputStream o = new FileOutputStream(f)) { o.write(bytes); }
        Entry e = new Entry(f.getName(), name, IMPORTED, km, named, 0, now);
        l.add(e);
        write(l);
        return e;
    }

    private static boolean sameBytes(File f, byte[] bytes) {
        try {
            return f.length() == bytes.length && java.util.Arrays.equals(Files.readAllBytes(f.toPath()), bytes);
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * A new name for the list (the file keeps its name and its contents: the GPX can still be shared as it came). Returns the entry
     * with the new name, or null if it is not in the list.
     */
    synchronized Entry rename(Entry e, String name) throws IOException {
        String clean = name.replace('\t', ' ').replace('\n', ' ').trim();
        if (clean.isEmpty()) return null;
        List<Entry> l = list();
        for (int i = 0; i < l.size(); i++) {
            Entry o = l.get(i);
            if (o.file.equals(e.file)) {
                Entry renamed = new Entry(o.file, clean, o.kind, o.km, o.named, o.seconds, o.addedMs);
                l.set(i, renamed);
                write(l);
                return renamed;
            }
        }
        return null;
    }

    /** The entry of a file of the folder (null if it is not in the list). */
    synchronized Entry find(String file) {
        if (file == null) return null;
        for (Entry o : list()) if (o.file.equals(file)) return o;
        return null;
    }

    synchronized void delete(Entry e) throws IOException {
        List<Entry> l = list(), keep = new ArrayList<>();
        for (Entry o : l) if (!o.file.equals(e.file)) keep.add(o);
        write(keep);
        //noinspection ResultOfMethodCallIgnored
        new File(dir, e.file).delete();
    }
}
