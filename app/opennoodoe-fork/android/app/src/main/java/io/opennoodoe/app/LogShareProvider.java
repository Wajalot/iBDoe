package io.opennoodoe.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Shares a zip of the app's own logs and capture sessions through the system share sheet
 * (for example to Telegram) without needing a PC. Only files inside cache/exports are served.
 * The production-information backups (serial number, PIN) are deliberately never included.
 */
public final class LogShareProvider extends ContentProvider {
    private static final String AUTHORITY_SUFFIX = ".logshare";
    private static final String EXPORT_DIR = "exports";
    private static final int KEEP_EXPORTS = 4;
    private static final long MAX_ENTRY_BYTES = 32L * 1024 * 1024;

    /** Builds a zip with logs/ and captures/ and returns it, or null if there is nothing to share. */
    public static File createExport(Context context) throws IOException {
        File root = context.getExternalFilesDir(null);
        if (root == null) root = context.getFilesDir();
        File dir = exportDirectory(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        pruneOld(dir);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File zip = new File(dir, "opennoodoe-logs-" + stamp + ".zip");
        int files = 0;
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            files += addTree(out, new File(root, "logs"), "logs");
            files += addTree(out, new File(root, "captures"), "captures");
        }
        if (files == 0) {
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
            return null;
        }
        return zip;
    }

    /** The last navigation (track.csv, events.txt, track.gpx) plus the last megabytes of the main log, in one zip; null when there is nothing. */
    public static File createNavExport(Context context) throws IOException {
        File root = context.getExternalFilesDir(null);
        if (root == null) root = context.getFilesDir();
        File dir = exportDirectory(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        pruneOld(dir);
        File[] sessions = new File(root, "navlogs").listFiles(File::isDirectory);
        File last = null;
        if (sessions != null) for (File f : sessions) if (last == null || f.getName().compareTo(last.getName()) > 0) last = f;
        File main = new File(new File(root, "logs"), "opennoodoe.log");
        if (last == null && !main.isFile()) return null;
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File zip = new File(dir, "ibdoe-navegacion-" + stamp + ".zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            if (last != null) addTree(out, last, "navegacion-" + last.getName());
            long keep = 8L * 1024 * 1024;
            File older = new File(new File(root, "logs"), "opennoodoe.log.1");
            long fromMain = main.isFile() ? Math.min(keep, main.length()) : 0;
            if (older.isFile() && fromMain < keep) addTail(out, older, keep - fromMain, "opennoodoe-anterior.log"); // the log rotated during the ride
            if (main.isFile()) addTail(out, main, keep, "opennoodoe-final.log");
        }
        return zip;
    }

    private static void addTail(ZipOutputStream out, File file, long bytes, String name) throws IOException {
        out.putNextEntry(new java.util.zip.ZipEntry(name));
        try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(file, "r")) {
            in.seek(Math.max(0, file.length() - bytes));
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        }
        out.closeEntry();
    }

    /** Copies the newest video of videos/ into the export folder (so it can be shared) and returns it, or null. */
    public static File exportLatestVideo(Context context) throws IOException {
        File root = context.getExternalFilesDir(null);
        if (root == null) root = context.getFilesDir();
        File[] videos = new File(root, "videos").listFiles((d, name) -> name.endsWith(".mp4"));
        if (videos == null || videos.length == 0) return null;
        Arrays.sort(videos, Comparator.comparingLong(File::lastModified));
        File latest = videos[videos.length - 1];
        File dir = exportDirectory(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File copy = new File(dir, latest.getName());
        try (FileInputStream in = new FileInputStream(latest); FileOutputStream out = new FileOutputStream(copy)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        }
        return copy;
    }

    /** A copy of a saved route (GPX) to share it ("Exportar GPX"). */
    public static File exportGpx(Context context, File gpx) throws IOException { return exportCopy(context, gpx, gpx.getName()); }

    /** A copy of a recording of the bike's data (CSV) to share it ("Exportar CSV"). */
    public static File exportCsv(Context context, File csv) throws IOException { return exportCopy(context, csv, "iBDoe-OBD2-" + csv.getName()); }

    private static File exportCopy(Context context, File source, String name) throws IOException {
        File dir = exportDirectory(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        pruneOld(dir);
        File copy = new File(dir, name);
        try (FileInputStream in = new FileInputStream(source); FileOutputStream out = new FileOutputStream(copy)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        }
        return copy;
    }

    public static Uri uriFor(Context context, File zip) {
        return new Uri.Builder().scheme("content")
                .authority(context.getPackageName() + AUTHORITY_SUFFIX)
                .appendPath(EXPORT_DIR).appendPath(zip.getName()).build();
    }

    private static File exportDirectory(Context context) {
        return new File(context.getCacheDir(), EXPORT_DIR);
    }

    private static void pruneOld(File dir) {
        File[] old = dir.listFiles((d, name) -> name.endsWith(".zip") || name.endsWith(".mp4") || name.endsWith(".gpx") || name.endsWith(".csv"));
        if (old == null || old.length < KEEP_EXPORTS) return;
        Arrays.sort(old, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i <= old.length - KEEP_EXPORTS; i++) {
            //noinspection ResultOfMethodCallIgnored
            old[i].delete();
        }
    }

    private static int addTree(ZipOutputStream out, File directory, String prefix) throws IOException {
        File[] children = directory.listFiles();
        if (children == null) return 0;
        Arrays.sort(children);
        int count = 0;
        byte[] buffer = new byte[16 * 1024];
        for (File child : children) {
            String name = prefix + "/" + child.getName();
            if (child.isDirectory()) {
                count += addTree(out, child, name);
            } else if (child.isFile() && child.length() <= MAX_ENTRY_BYTES) {
                ZipEntry entry = new ZipEntry(name);
                entry.setTime(child.lastModified());
                out.putNextEntry(entry);
                try (FileInputStream in = new FileInputStream(child)) {
                    int read;
                    while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
                }
                out.closeEntry();
                count++;
            }
        }
        return count;
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        Context context = getContext();
        if (context == null || uri == null || uri.getPathSegments().size() != 2
                || !EXPORT_DIR.equals(uri.getPathSegments().get(0))) {
            throw new FileNotFoundException("unsupported uri");
        }
        try {
            File dir = exportDirectory(context).getCanonicalFile();
            File file = new File(dir, uri.getPathSegments().get(1)).getCanonicalFile();
            if (!dir.equals(file.getParentFile())
                    || !(file.getName().endsWith(".zip") || file.getName().endsWith(".mp4") || file.getName().endsWith(".gpx")
                    || file.getName().endsWith(".csv")) || !file.isFile()) {
                throw new FileNotFoundException("not an export");
            }
            return file;
        } catch (IOException error) {
            throw new FileNotFoundException(error.getMessage());
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = resolve(uri);
        } catch (FileNotFoundException error) {
            return null;
        }
        String[] columns = projection != null ? projection
                : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            row[i] = OpenableColumns.DISPLAY_NAME.equals(columns[i]) ? (Object) file.getName()
                    : OpenableColumns.SIZE.equals(columns[i]) ? (Object) file.length() : null;
        }
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        cursor.addRow(row);
        return cursor;
    }

    @Override public String getType(Uri uri) {
        String last = uri.getLastPathSegment();
        if (last != null && last.endsWith(".gpx")) return "application/gpx+xml";
        if (last != null && last.endsWith(".csv")) return "text/csv";
        return last != null && last.endsWith(".mp4") ? "video/mp4" : "application/zip";
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { throw new UnsupportedOperationException(); }
}
