package io.opennoodoe.app;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Uri;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The maps of the phone, by province (20-dic, lite48): the streets (road tiles of OpenStreetMap, one zip per province) and the
 * route maps of BRouter (.rd5, 5 x 5 degrees) come from the map server of iBDoe; the route maps also from brouter.de if that
 * server fails. The downloads are the system's (DownloadManager): they go on with the app closed, wait for the Wi-Fi if asked,
 * resume after a cut and show their bar in the notifications. Nothing is put in place before its sha256 (and, for a route map,
 * its version) are checked; the streets are written one tile at a time (temporary file + rename), the route map with a rename.
 *
 * <p>Files, in the app's folder on the phone ({@code getExternalFilesDir}):
 * <ul>
 * <li>{@code mapas/indice.tsv}, {@code mapas/rutas.tsv}: the lists of the server (see {@link MapCatalog}), kept for offline use;
 * <li>{@code mapas/puestas.tsv}: the provinces whose streets are installed (id, sha256 of the zip, date of the data, when);
 * <li>{@code mapas/rutas-puestas.tsv}: the sha256 of each installed route map (also of the ones copied by hand, hashed once);
 * <li>{@code mapas/descargas/}: the files while they download;
 * <li>{@code roads/}: the tiles ({@link RoadTiles}); {@code brouter/segments4/}: the route maps ({@link LiveRouter}).
 * </ul>
 */
final class MapStore {
    static final String DEFAULT_BASE = "https://ibdoe.ibarra.eu/v1/";
    static final String BROUTER_BASE = "https://brouter.de/brouter/segments4/";
    private static final String UA = "iBDoe/1.0 (Android navigation app)";
    private static final long CHECK_EVERY_MS = 24 * 3600_000L;
    private static final long CHECK_RETRY_MS = 3600_000L;
    /** The group of the route maps asked for one route (not a province). */
    static final String ROUTE_GROUP = "ruta";

    private static MapStore instance;
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static volatile int generation;

    static synchronized MapStore get(Context c) {
        if (instance == null) instance = new MapStore(c.getApplicationContext());
        return instance;
    }

    /** Runs after every change of the maps on the phone (installed or deleted), on a background thread. */
    static void addListener(Runnable r) { listeners.add(r); }
    static void removeListener(Runnable r) { listeners.remove(r); }
    /** Grows with every change of the maps on the phone. */
    static int generation() { return generation; }

    private final Context ctx;
    private final File dir, dlDir, roadsDir, segDir;
    private final SharedPreferences prefs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "maps"));
    private final Set<Long> installing = Collections.synchronizedSet(new HashSet<>());

    private volatile MapCatalog catalog;
    private volatile Map<String, MapCatalog.RouteMap> routeMaps = Collections.emptyMap();
    private volatile boolean checking;
    private volatile long bytesOnPhone = -1;

    private MapStore(Context c) {
        ctx = c;
        File root = c.getExternalFilesDir(null);
        if (root == null) root = c.getFilesDir();
        dir = new File(root, "mapas");
        dlDir = new File(dir, "descargas");
        roadsDir = new File(root, "roads");
        segDir = new File(new File(root, "brouter"), "segments4");
        prefs = c.getSharedPreferences("mapas", Context.MODE_PRIVATE);
        try { catalog = MapCatalog.parse(read(new File(dir, "indice.tsv"))); } catch (IOException | RuntimeException ignored) { }
        try { routeMaps = MapCatalog.parseRouteMaps(read(new File(dir, "rutas.tsv"))); } catch (IOException | RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ the lists of the server

    /** Only for rehearsals of a debug build: another server (e.g. one on the PC). Empty = the usual one. */
    void setBase(String url) {
        boolean ok = url != null && (url.startsWith("https://") || url.startsWith("http://")); // anything else ("default"): the usual one
        prefs.edit().putString("base", ok ? url : "").remove("etag_indice").remove("etag_rutas").putLong("checked", 0).apply();
    }

    String base() {
        String b = BuildConfig.DEBUG ? prefs.getString("base", "") : "";
        return b == null || b.isEmpty() ? DEFAULT_BASE : b.endsWith("/") ? b : b + "/";
    }

    MapCatalog catalog() { return catalog; }
    Map<String, MapCatalog.RouteMap> routeMaps() { return routeMaps; }
    boolean isChecking() { return checking; }

    /** Reads the lists again if a day has gone by (an hour after a failure), or now with `force`. */
    void checkAsync(boolean force) {
        long last = prefs.getLong("checked", 0), now = System.currentTimeMillis();
        boolean failed = !prefs.getString("check_error", "").isEmpty();
        if (!force && catalog != null && now - last < (failed ? CHECK_RETRY_MS : CHECK_EVERY_MS)) return;
        if (checking) return;
        checking = true;
        worker.execute(() -> {
            try {
                String b = base();
                String idx = fetch(b + "indice.tsv", "etag_indice", new File(dir, "indice.tsv"));
                MapCatalog c = MapCatalog.parse(idx);
                String rt = fetch(b + "rutas/rutas.tsv", "etag_rutas", new File(dir, "rutas.tsv"));
                Map<String, MapCatalog.RouteMap> r = MapCatalog.parseRouteMaps(rt);
                catalog = c;
                routeMaps = r;
                prefs.edit().putLong("checked", System.currentTimeMillis()).putString("check_error", "").apply();
                log(String.format(Locale.US, "MAPS lists read: %d provinces (streets of %s), %d route maps", c.provinces.size(), c.streetsDate, r.size()));
                hashUnknownRouteMaps();
            } catch (IOException | RuntimeException e) {
                prefs.edit().putLong("checked", System.currentTimeMillis()).putString("check_error", String.valueOf(e.getMessage())).apply();
                log("MAPS lists not read: " + e);
            } finally {
                checking = false;
                bytesOnPhone = -1;
                notifyChanged(false);
            }
        });
    }

    /** "Lista de mapas comprobada hoy", or why it could not be read. */
    String checkInfo() {
        String err = prefs.getString("check_error", "");
        long at = prefs.getLong("checked", 0);
        if (checking) return "Mirando la lista de mapas…";
        if (err != null && !err.isEmpty()) return "No he podido leer la lista de mapas (" + err + ")." + (catalog != null ? " Uso la última que leí." : "");
        if (at == 0) return "";
        return "Lista de mapas comprobada " + whenText(at) + ".";
    }

    /** GET with the ETag of the last time: 304 = the copy on the phone is the good one. Writes the new copy, returns the text. */
    private String fetch(String url, String etagKey, File copy) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Encoding", "gzip");
        String etag = prefs.getString(etagKey, "");
        if (copy.isFile() && etag != null && !etag.isEmpty()) c.setRequestProperty("If-None-Match", etag);
        try {
            int code = c.getResponseCode();
            if (code == 304 && copy.isFile()) return read(copy);
            if (code != 200) throw new IOException("el servidor contesta " + code);
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > 4_000_000) throw new IOException("lista demasiado grande");
            }
            in.close();
            String text = out.toString("UTF-8");
            writeAtomically(copy, text.getBytes(StandardCharsets.UTF_8));
            String newTag = c.getHeaderField("ETag");
            prefs.edit().putString(etagKey, newTag == null ? "" : newTag).apply();
            return text;
        } catch (java.net.UnknownHostException e) {
            throw new IOException("sin conexión");
        } catch (java.net.SocketTimeoutException e) {
            throw new IOException("el servidor no contesta");
        } catch (javax.net.ssl.SSLException e) {
            throw new IOException("la conexión segura con el servidor ha fallado");
        } catch (java.net.ConnectException | java.net.NoRouteToHostException e) {
            throw new IOException("no se puede llegar al servidor");
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------------ what the phone has

    /** The streets of this province are installed. */
    boolean installed(String id) { return installedRecords().containsKey(id); }

    List<String> installedIds() { return new ArrayList<>(installedRecords().keySet()); }

    boolean hasRouteMap(String name) { return new File(segDir, name + ".rd5").isFile(); }

    /** The route maps of a box that are not on the phone (BRouter needs them to route there). */
    List<String> missingRouteMaps(double latMin, double latMax, double lonMin, double lonMax) {
        List<String> out = new ArrayList<>();
        for (String n : NoodoeService.segmentsFor(latMin, latMax, lonMin, lonMax)) if (!hasRouteMap(n)) out.add(n);
        return out;
    }

    /** The province is ready: its streets and all its route maps are there. */
    boolean complete(MapCatalog.Province p) {
        if (!installed(p.id)) return false;
        for (String r : p.routeMaps) if (!hasRouteMap(r)) return false;
        return true;
    }

    /** What is left to download for a province (streets, route maps), in bytes: not installed, out of date or not queued yet. */
    long[] need(MapCatalog.Province p) {
        long streets = 0, routes = 0;
        Set<String> queued = queuedNames();
        String[] rec = installedRecords().get(p.id);
        if ((rec == null || !p.sha256.equals(rec[0])) && !queued.contains("S:" + p.id)) streets = p.bytes;
        for (String r : p.routeMaps) {
            if (queued.contains("R:" + r)) continue;
            MapCatalog.RouteMap m = routeMaps.get(r);
            if (!hasRouteMap(r)) routes += m != null ? m.bytes : 0;
            else if (m != null && routeMapOutdated(r)) routes += m.bytes;
        }
        return new long[]{streets, routes};
    }

    /** The route maps of the province that are missing on the phone (not counting the ones that are downloading). */
    List<String> missingOf(MapCatalog.Province p) {
        List<String> out = new ArrayList<>();
        for (String r : p.routeMaps) if (!hasRouteMap(r)) out.add(r);
        return out;
    }

    /** A newer copy is on the server: the streets of an installed province. */
    boolean streetsOutdated(MapCatalog.Province p) {
        String[] rec = installedRecords().get(p.id);
        return rec != null && !p.sha256.equals(rec[0]);
    }

    /** A newer copy of an installed route map is on the server (a different file, and newer than the one on the phone). */
    boolean routeMapOutdated(String name) {
        MapCatalog.RouteMap m = routeMaps.get(name);
        if (m == null || !hasRouteMap(name)) return false;
        String[] rec = routeRecords().get(name);
        if (rec == null) return false; // not hashed yet: no news until it is
        return outdated(rec[0], rec[2], m.sha256, m.date);
    }

    /** sha256 differs and the server's copy is newer than the installed one (dates AAAA-MM-DD). */
    static boolean outdated(String installedSha, String installedDate, String serverSha, String serverDate) {
        if (serverSha.equals(installedSha)) return false;
        return installedDate == null || installedDate.isEmpty() || serverDate.compareTo(installedDate) > 0;
    }

    /** The installed provinces with something newer on the server, and how much it is (bytes, the route maps counted once). */
    LinkedHashMap<MapCatalog.Province, Long> updates() {
        LinkedHashMap<MapCatalog.Province, Long> out = new LinkedHashMap<>();
        MapCatalog c = catalog;
        if (c == null) return out;
        Set<String> counted = new HashSet<>(), queued = queuedNames();
        for (String id : installedIds()) {
            MapCatalog.Province p = c.byId(id);
            if (p == null) continue;
            long b = 0;
            if (streetsOutdated(p) && !queued.contains("S:" + p.id)) b += p.bytes;
            for (String r : p.routeMaps) {
                if (routeMapOutdated(r) && !queued.contains("R:" + r) && counted.add(r)) b += routeMaps.get(r).bytes;
            }
            if (b > 0) out.put(p, b);
        }
        return out;
    }

    /** "Granada, Teruel": the installed provinces; their size on the phone in {@link #bytesOnPhone()}. */
    String installedNames() {
        MapCatalog c = catalog;
        List<String> names = new ArrayList<>();
        for (String id : installedIds()) {
            MapCatalog.Province p = c == null ? null : c.byId(id);
            names.add(p != null ? p.name : id);
        }
        Collections.sort(names);
        return String.join(", ", names);
    }

    /** The streets and the route maps on the phone, in bytes (-1 while it is counted). */
    long bytesOnPhone() {
        long b = bytesOnPhone;
        if (b < 0) {
            bytesOnPhone = 0;
            worker.execute(() -> {
                long sum = 0;
                File[] t = roadsDir.listFiles();
                if (t != null) for (File f : t) sum += f.length();
                File[] r = segDir.listFiles();
                if (r != null) for (File f : r) if (f.getName().endsWith(".rd5")) sum += f.length();
                bytesOnPhone = sum;
            });
            return -1;
        }
        return b;
    }

    /** The data of the streets and of the route maps installed ("20 de diciembre"), for the summary. */
    String[] dates() {
        String streets = null, routes = null;
        for (String[] r : installedRecords().values()) if (streets == null || r[1].compareTo(streets) > 0) streets = r[1];
        for (String[] r : routeRecords().values()) if (routes == null || r[2].compareTo(routes) > 0) routes = r[2];
        return new String[]{streets, routes};
    }

    /** The provinces a route goes through whose streets are not on the phone (nor downloading), in the order of the route. */
    List<MapCatalog.Province> provincesWithoutStreets(double[] lat, double[] lon) {
        List<MapCatalog.Province> out = new ArrayList<>();
        MapCatalog c = catalog;
        if (c == null || lat.length == 0) return out;
        Set<String> seen = new HashSet<>(), queued = queuedNames();
        int lastTi = Integer.MIN_VALUE, lastTj = Integer.MIN_VALUE;
        for (int i = 0; i < lat.length; i++) {
            int ti = MapCatalog.tileOf(lat[i]), tj = MapCatalog.tileOf(lon[i]);
            if (ti == lastTi && tj == lastTj) continue;
            lastTi = ti; lastTj = tj;
            MapCatalog.Province p = c.provinceAt(lat[i], lon[i]);
            if (p == null || !seen.add(p.id)) continue;
            if (!installed(p.id) && !queued.contains("S:" + p.id)) out.add(p);
        }
        return out;
    }

    // ------------------------------------------------------------------ downloads

    /** One file being downloaded. Saved in the preferences, one line each, to survive the app being closed. */
    static final class Job {
        long id;          // DownloadManager
        char kind;        // 'S' streets of a province, 'R' a route map
        String name;      // province id or route map name
        String sha;       // what it has to be
        long bytes;
        String group;     // province id, or ROUTE_GROUP
        boolean fallback; // from brouter.de (the map server failed)
        boolean metered;  // allowed with mobile data
        String state = ""; // "" downloading, "ok" installed, "x:<why>" failed
        String date = ""; // of the data, recorded when installed

        String line() {
            return id + "\t" + kind + "\t" + name + "\t" + sha + "\t" + bytes + "\t" + group + "\t" + (fallback ? 1 : 0) + "\t" + (metered ? 1 : 0)
                    + "\t" + state.replace('\t', ' ').replace('\n', ' ') + "\t" + date;
        }

        static Job parse(String l) {
            String[] f = l.split("\t", -1);
            if (f.length < 10) return null;
            Job j = new Job();
            try {
                j.id = Long.parseLong(f[0]); j.kind = f[1].charAt(0); j.name = f[2]; j.sha = f[3]; j.bytes = Long.parseLong(f[4]); j.group = f[5];
                j.fallback = "1".equals(f[6]); j.metered = "1".equals(f[7]); j.state = f[8]; j.date = f[9];
            } catch (RuntimeException e) {
                return null;
            }
            return j;
        }

        boolean failed() { return state.startsWith("x:"); }
        boolean done() { return "ok".equals(state); }
    }

    private synchronized List<Job> jobs() {
        List<Job> out = new ArrayList<>();
        String s = prefs.getString("jobs", "");
        if (s != null) for (String l : s.split("\n")) { Job j = l.isEmpty() ? null : Job.parse(l); if (j != null) out.add(j); }
        return out;
    }

    private synchronized void saveJobs(List<Job> js) {
        StringBuilder b = new StringBuilder();
        for (Job j : js) b.append(j.line()).append('\n');
        prefs.edit().putString("jobs", b.toString()).apply();
    }

    private synchronized void updateJob(Job changed) {
        List<Job> js = jobs();
        for (int i = 0; i < js.size(); i++) if (js.get(i).id == changed.id) js.set(i, changed);
        saveJobs(js);
    }

    /** "S:granada", "R:W5_N35": what is queued or downloading (not failed). */
    private Set<String> queuedNames() {
        Set<String> out = new HashSet<>();
        for (Job j : jobs()) if (!j.failed() && !j.done()) out.add(j.kind + ":" + j.name);
        return out;
    }

    boolean busy() {
        for (Job j : jobs()) if (!j.failed() && !j.done()) return true;
        return false;
    }

    /** Something of this group (a province, or ROUTE_GROUP) is queued or downloading. */
    boolean downloading(String group) {
        for (Job j : jobs()) if (j.group.equals(group) && !j.failed() && !j.done()) return true;
        return false;
    }

    /** "S:granada" or "R:W5_N35" is queued or downloading (for any group). */
    boolean queued(String kindAndName) { return queuedNames().contains(kindAndName); }

    /** Changes whenever a download starts, ends, fails or is cancelled (to rebuild the lists on the screen). */
    String progressKey() {
        StringBuilder b = new StringBuilder();
        for (Job j : jobs()) b.append(j.kind).append(j.name).append(j.state).append(';');
        return b.toString();
    }

    boolean hasAnyRouteMap() {
        String[] n = segDir.list((d, f) -> f.endsWith(".rd5"));
        return n != null && n.length > 0;
    }

    /** Wi-Fi only (the setting; by default on). */
    boolean wifiOnly() { return prefs.getBoolean("solo_wifi", true); }
    void setWifiOnly(boolean on) { prefs.edit().putBoolean("solo_wifi", on).apply(); }

    /** The phone is on mobile data (or on a network that counts the bytes) right now. */
    boolean onMeteredNetwork() {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        // without any network Android says "metered": then the download simply waits, there is nothing to ask
        return cm != null && cm.getActiveNetwork() != null && cm.isActiveNetworkMetered();
    }

    /**
     * Downloads what a province needs (its streets and route maps, if missing or out of date). `metered`: also with mobile data.
     * Returns null, or why it cannot (for the screen).
     */
    String download(String id, boolean metered) {
        MapCatalog c = catalog;
        MapCatalog.Province p = c == null ? null : c.byId(id);
        if (p == null) return "No tengo la lista de mapas: comprueba la conexión.";
        List<Job> add = new ArrayList<>();
        Set<String> queued = queuedNames();
        String[] rec = installedRecords().get(p.id);
        if ((rec == null || !p.sha256.equals(rec[0])) && !queued.contains("S:" + p.id)) add.add(job('S', p.id, p.sha256, p.bytes, p.id, metered, c.streetsDate));
        for (String r : p.routeMaps) {
            MapCatalog.RouteMap m = routeMaps.get(r);
            if (m == null || queued.contains("R:" + r)) continue;
            if (!hasRouteMap(r) || routeMapOutdated(r)) add.add(job('R', r, m.sha256, m.bytes, p.id, metered, m.date));
        }
        return enqueue(add);
    }

    /** Downloads only the streets of some provinces (the ones a route goes through: its route maps are there already). */
    String downloadStreets(List<String> ids, boolean metered) {
        MapCatalog c = catalog;
        if (c == null) return "No tengo la lista de mapas: comprueba la conexión.";
        List<Job> add = new ArrayList<>();
        Set<String> queued = queuedNames();
        for (String id : ids) {
            MapCatalog.Province p = c.byId(id);
            if (p != null && !installed(id) && !queued.contains("S:" + id)) add.add(job('S', p.id, p.sha256, p.bytes, p.id, metered, c.streetsDate));
        }
        return enqueue(add);
    }

    /** Downloads the route maps a route needs (the sheet "Esta ruta sale de tus mapas"). */
    String downloadRouteMaps(List<String> names, boolean metered) {
        List<Job> add = new ArrayList<>();
        Set<String> queued = queuedNames();
        for (String r : names) {
            MapCatalog.RouteMap m = routeMaps.get(r);
            if (m == null) return "El servidor no tiene el mapa de rutas " + r + ".";
            if (!queued.contains("R:" + r) && !hasRouteMap(r)) add.add(job('R', r, m.sha256, m.bytes, ROUTE_GROUP, metered, m.date));
        }
        return enqueue(add);
    }

    /** Bytes of route maps by name, as the server lists them (0 if unknown). */
    long routeMapBytes(List<String> names) {
        long b = 0;
        for (String r : names) { MapCatalog.RouteMap m = routeMaps.get(r); if (m != null) b += m.bytes; }
        return b;
    }

    private static Job job(char kind, String name, String sha, long bytes, String group, boolean metered, String date) {
        Job j = new Job();
        j.kind = kind; j.name = name; j.sha = sha; j.bytes = bytes; j.group = group; j.metered = metered; j.date = date == null ? "" : date;
        return j;
    }

    private synchronized String enqueue(List<Job> add) {
        if (add.isEmpty()) return null;
        long need = 0;
        for (Job j : add) need += j.kind == 'S' ? j.bytes * 3 : j.bytes; // a zip of streets: the zip and its tiles, with room to spare
        long free = dirFree();
        if (need > free - 200_000_000L) {
            return String.format(Locale.US, "No hay sitio en el móvil: hacen falta %s y quedan %s libres.", mb(need + 200_000_000L), mb(Math.max(0, free)));
        }
        List<Job> js = jobs();
        js.removeIf(o -> o.failed() && add.stream().anyMatch(n -> n.kind == o.kind && n.name.equals(o.name)));
        for (Job j : add) {
            try {
                j.id = start(j);
            } catch (RuntimeException e) {
                log("MAPS download not started " + j.kind + ":" + j.name + ": " + e);
                saveJobs(js);
                return "No he podido empezar la descarga (" + e.getMessage() + ").";
            }
            js.add(j);
            log(String.format(Locale.US, "MAPS download %s:%s %d bytes for %s%s", j.kind, j.name, j.bytes, j.group, j.metered ? " (mobile data allowed)" : " (Wi-Fi only)"));
        }
        saveJobs(js);
        return null;
    }

    private long dirFree() {
        File d = dir.isDirectory() ? dir : dir.getParentFile();
        return d == null ? Long.MAX_VALUE : d.getUsableSpace();
    }

    private long start(Job j) {
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        String file = j.kind == 'S' ? j.name + ".zip" : j.name + ".rd5";
        String url = j.kind == 'S' ? base() + catalogFile(j.name) : j.fallback ? BROUTER_BASE + j.name + ".rd5" : base() + "rutas/" + j.name + ".rd5";
        //noinspection ResultOfMethodCallIgnored
        dlDir.mkdirs();
        File target = new File(dlDir, file);
        //noinspection ResultOfMethodCallIgnored
        target.delete(); // DownloadManager does not overwrite: it would write "x-1.rd5"
        DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
        r.setTitle(j.kind == 'S' ? "iBDoe · calles de " + provinceName(j.name) : "iBDoe · " + routeMapLabel(j.name).toLowerCase(Locale.ROOT));
        r.setDescription(mb(j.bytes));
        r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE);
        r.setAllowedOverMetered(j.metered);
        r.setAllowedOverRoaming(j.metered);
        r.addRequestHeader("User-Agent", UA);
        r.setDestinationInExternalFilesDir(ctx, null, "mapas/descargas/" + file);
        return dm.enqueue(r);
    }

    private String catalogFile(String provinceId) {
        MapCatalog c = catalog;
        MapCatalog.Province p = c == null ? null : c.byId(provinceId);
        if (p == null) throw new IllegalStateException("provincia desconocida " + provinceId);
        return p.file;
    }

    /** Stops the downloads of a group (a province, or the route maps of a route) and forgets them. */
    void cancel(String group) {
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        synchronized (this) {
            List<Job> js = jobs(), keep = new ArrayList<>();
            for (Job j : js) {
                if (!j.group.equals(group)) { keep.add(j); continue; }
                if (!j.done()) try { dm.remove(j.id); } catch (RuntimeException ignored) { }
                log("MAPS download cancelled " + j.kind + ":" + j.name);
            }
            saveJobs(keep);
        }
        notifyChanged(false);
    }

    /** Forgets the failed downloads of a group (the "Quitar" of a failure); the group goes if the rest of it is in place. */
    void forgetFailed(String group) {
        synchronized (this) {
            List<Job> js = jobs();
            js.removeIf(j -> j.group.equals(group) && j.failed());
            saveJobs(js);
            closeGroupIfDone(group);
        }
        notifyChanged(false);
    }

    /** Called when the system says a download ended (and at start, for the ones that ended with the app closed). */
    void onComplete(long id, Runnable done) {
        worker.execute(() -> {
            try {
                for (Job j : jobs()) if (j.id == id && !j.done() && !j.failed()) finish(j);
            } finally {
                if (done != null) done.run();
            }
        });
    }

    /** Looks at every download in progress: installs the ones that ended, deals with the ones that failed. */
    void reconcileAsync() {
        worker.execute(() -> { for (Job j : jobs()) if (!j.done() && !j.failed()) finish(j); });
    }

    /** One file: if the system finished it, check it and put it in place; if it failed, try brouter.de or mark it failed. */
    private void finish(Job j) {
        if (!installing.add(j.id)) return;
        try {
            DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            int status, reason;
            String local;
            try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(j.id))) {
                if (c == null || !c.moveToFirst()) { fail(j, "la descarga se ha perdido"); return; }
                status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                local = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI));
            }
            if (status == DownloadManager.STATUS_FAILED) {
                try { dm.remove(j.id); } catch (RuntimeException ignored) { }
                if (j.kind == 'R' && !j.fallback) { // the map server failed: the same file from brouter.de
                    log("MAPS " + j.name + " failed from the map server (" + reason + "): trying brouter.de");
                    j.fallback = true;
                    long old = j.id;
                    j.id = start(j);
                    replaceJob(old, j);
                    return;
                }
                fail(j, failReason(reason));
                return;
            }
            if (status != DownloadManager.STATUS_SUCCESSFUL) return; // still going
            File f = local != null ? new File(Uri.parse(local).getPath()) : null;
            if (f == null || !f.isFile()) { fail(j, "no encuentro el fichero descargado"); return; }
            try {
                if (j.kind == 'S') installStreets(j, f); else installRouteMap(j, f);
            } catch (IOException | RuntimeException e) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                try { dm.remove(j.id); } catch (RuntimeException ignored) { }
                fail(j, e.getMessage());
                return;
            }
            try { dm.remove(j.id); } catch (RuntimeException ignored) { } // only the record: the file is in its place already
            j.state = "ok";
            updateJob(j);
            closeGroupIfDone(j.group);
            bytesOnPhone = -1;
            notifyChanged(true);
        } catch (RuntimeException e) {
            log("MAPS finishing " + j.kind + ":" + j.name + ": " + e);
        } finally {
            installing.remove(j.id);
        }
    }

    private synchronized void replaceJob(long oldId, Job j) {
        List<Job> js = jobs();
        for (int i = 0; i < js.size(); i++) if (js.get(i).id == oldId) js.set(i, j);
        saveJobs(js);
    }

    private void fail(Job j, String why) {
        log("MAPS download failed " + j.kind + ":" + j.name + ": " + why);
        j.state = "x:" + (why == null ? "error" : why);
        updateJob(j);
        notifyChanged(false);
    }

    /** When every file of a group is in place, the group leaves the list of downloads. */
    private synchronized void closeGroupIfDone(String group) {
        List<Job> js = jobs();
        for (Job j : js) if (j.group.equals(group) && !j.done()) return;
        js.removeIf(j -> j.group.equals(group));
        saveJobs(js);
    }

    private static String failReason(int reason) {
        switch (reason) {
            case DownloadManager.ERROR_INSUFFICIENT_SPACE: return "no hay sitio en el móvil";
            case DownloadManager.ERROR_CANNOT_RESUME: return "no se pudo seguir donde iba";
            case DownloadManager.ERROR_HTTP_DATA_ERROR: return "se cortó la conexión";
            case DownloadManager.ERROR_TOO_MANY_REDIRECTS: return "el servidor redirige demasiado";
            case DownloadManager.ERROR_FILE_ERROR: return "error al escribir en el móvil";
            default: return reason >= 400 && reason < 600 ? "el servidor contesta " + reason : "error " + reason;
        }
    }

    private void installStreets(Job j, File zip) throws IOException {
        String sha = sha256(zip);
        if (!sha.equals(j.sha)) throw new IOException("el fichero de calles no ha llegado bien (sha256 distinto)");
        //noinspection ResultOfMethodCallIgnored
        roadsDir.mkdirs();
        int tiles = 0, skipped = 0;
        byte[] buf = new byte[65536];
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                String name = e.getName();
                if (e.isDirectory() || MapCatalog.tileKeyOf(name) == Long.MIN_VALUE) { skipped++; continue; } // only r_<i>_<j>.rds, never a path
                File tmp = new File(roadsDir, "." + name + ".tmp");
                long size = 0;
                try (OutputStream out = new FileOutputStream(tmp)) {
                    for (int n; (n = in.read(buf)) > 0; ) {
                        out.write(buf, 0, n);
                        if ((size += n) > 50_000_000L) throw new IOException("loseta demasiado grande");
                    }
                }
                if (!tmp.renameTo(new File(roadsDir, name))) throw new IOException("no puedo poner la loseta " + name);
                tiles++;
            }
        }
        if (tiles == 0) throw new IOException("el fichero de calles está vacío");
        //noinspection ResultOfMethodCallIgnored
        zip.delete();
        Map<String, String[]> rec = installedRecords();
        rec.put(j.name, new String[]{sha, j.date, String.valueOf(System.currentTimeMillis())});
        saveInstalled(rec);
        log(String.format(Locale.US, "MAPS streets of %s installed: %d tiles (%d entries skipped)", j.name, tiles, skipped));
    }

    private void installRouteMap(Job j, File f) throws IOException {
        if (!versionOk(f)) throw new IOException("el mapa de rutas no es de la versión que entiende la app");
        String sha = sha256(f);
        String date = j.date;
        if (!sha.equals(j.sha)) {
            // from brouter.de it can be a newer copy than the one of the map server: the size and the version have to be right
            if (!j.fallback || f.length() < j.bytes / 2) throw new IOException("el mapa de rutas no ha llegado bien (sha256 distinto)");
            date = today();
        }
        //noinspection ResultOfMethodCallIgnored
        segDir.mkdirs();
        File target = new File(segDir, j.name + ".rd5");
        if (!f.renameTo(target)) throw new IOException("no puedo poner el mapa de rutas");
        Map<String, String[]> rec = routeRecords();
        rec.put(j.name, new String[]{sha, String.valueOf(target.length()), date, String.valueOf(target.lastModified())});
        saveRoutes(rec);
        log(String.format(Locale.US, "MAPS route map %s installed: %d bytes%s", j.name, target.length(), j.fallback ? " (from brouter.de)" : ""));
    }

    /** The first long of an .rd5 carries the version of the lookups in its two top bytes: 11, as bro_lookups (lookupversion:11). */
    static boolean versionOk(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            int a = in.read(), b = in.read();
            return a == 0 && b == 11;
        }
    }

    /** Deletes the streets of a province (the tiles no other installed province has) and the route maps no other one needs. */
    long delete(String id) {
        MapCatalog c = catalog;
        MapCatalog.Province p = c == null ? null : c.byId(id);
        long freed = 0;
        cancel(id);
        if (p == null) return 0;
        List<MapCatalog.Province> others = new ArrayList<>();
        for (String o : installedIds()) if (!o.equals(id) && c.byId(o) != null) others.add(c.byId(o));
        int tiles = 0;
        for (long k : MapCatalog.tilesOnlyIn(p, others)) {
            File f = new File(roadsDir, MapCatalog.tileFile(k));
            long len = f.length();
            if (f.delete()) { freed += len; tiles++; }
        }
        Set<String> stillNeeded = MapCatalog.routeMapsOf(others);
        Map<String, String[]> rr = routeRecords();
        List<String> gone = new ArrayList<>();
        for (String r : p.routeMaps) {
            if (stillNeeded.contains(r)) continue;
            File f = new File(segDir, r + ".rd5");
            long len = f.length();
            if (f.delete()) { freed += len; gone.add(r); rr.remove(r); }
        }
        saveRoutes(rr);
        Map<String, String[]> rec = installedRecords();
        rec.remove(id);
        saveInstalled(rec);
        log(String.format(Locale.US, "MAPS %s deleted: %d tiles, route maps %s, %d bytes", id, tiles, gone, freed));
        bytesOnPhone = -1;
        notifyChanged(true);
        return freed;
    }

    // ------------------------------------------------------------------ progress for the screen

    static final class FileProgress {
        String label, name;
        long done, total;
        boolean finished, waitingWifi, waitingNet, failed;
        String error;
    }

    static final class GroupProgress {
        String group, title;
        final List<FileProgress> files = new ArrayList<>();
        long done, total;
        boolean waitingWifi, waitingNet, failed;
        String error;
    }

    /** The downloads, by group, as the system has them now. Also notices the ones that ended while nobody was looking. */
    List<GroupProgress> progress() {
        List<Job> js = jobs();
        Map<String, GroupProgress> groups = new LinkedHashMap<>();
        if (js.isEmpty()) return new ArrayList<>();
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        long[] ids = new long[js.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = js.get(i).id;
        Map<Long, long[]> state = new TreeMap<>(); // id -> status, reason, so far, total
        try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(ids))) {
            while (c != null && c.moveToNext()) {
                state.put(c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)), new long[]{
                        c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)), c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                        c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                        c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))});
            }
        } catch (RuntimeException ignored) { }
        boolean ended = false;
        for (Job j : js) {
            GroupProgress g = groups.get(j.group);
            if (g == null) {
                g = new GroupProgress();
                g.group = j.group;
                g.title = ROUTE_GROUP.equals(j.group) ? "Mapas de rutas para tu ruta" : provinceName(j.group);
                groups.put(j.group, g);
            }
            FileProgress f = new FileProgress();
            f.label = j.kind == 'S' ? (ROUTE_GROUP.equals(j.group) || !j.group.equals(j.name) ? "Calles de " + provinceName(j.name) : "Calles") : routeMapLabel(j.name);
            f.name = j.name;
            f.total = j.bytes;
            long[] s = state.get(j.id);
            if (j.done()) { f.finished = true; f.done = j.bytes; }
            else if (j.failed()) { f.failed = true; f.error = j.state.substring(2); }
            else if (s != null) {
                f.done = Math.max(0, s[2]);
                if (s[3] > 0) f.total = s[3];
                if (s[0] == DownloadManager.STATUS_PAUSED) {
                    f.waitingWifi = s[1] == DownloadManager.PAUSED_QUEUED_FOR_WIFI;
                    f.waitingNet = s[1] == DownloadManager.PAUSED_WAITING_FOR_NETWORK || s[1] == DownloadManager.PAUSED_WAITING_TO_RETRY;
                }
                if (s[0] == DownloadManager.STATUS_PENDING && j.metered == false && onMeteredNetwork()) f.waitingWifi = true;
                if (s[0] == DownloadManager.STATUS_SUCCESSFUL || s[0] == DownloadManager.STATUS_FAILED) ended = true;
            } else ended = true; // gone from the system: finish() will say so
            g.files.add(f);
            g.done += f.done;
            g.total += f.total;
            g.waitingWifi |= f.waitingWifi;
            g.waitingNet |= f.waitingNet;
            if (f.failed) { g.failed = true; g.error = f.error; }
        }
        if (ended) reconcileAsync();
        return new ArrayList<>(groups.values());
    }

    // ------------------------------------------------------------------ records

    /** id -> {sha256 of the zip, date of the data, installed at}. */
    private synchronized Map<String, String[]> installedRecords() {
        Map<String, String[]> out = new TreeMap<>();
        for (String l : lines(new File(dir, "puestas.tsv"))) {
            String[] f = l.split("\t");
            if (f.length >= 3) out.put(f[0], new String[]{f[1], f[2], f.length > 3 ? f[3] : ""});
        }
        return out;
    }

    private synchronized void saveInstalled(Map<String, String[]> rec) {
        StringBuilder b = new StringBuilder("# ibdoe provincias puestas\tid\tsha256\tfecha de los datos\tpuesta (ms)\n");
        for (Map.Entry<String, String[]> e : rec.entrySet()) b.append(e.getKey()).append('\t').append(String.join("\t", e.getValue())).append('\n');
        try { writeAtomically(new File(dir, "puestas.tsv"), b.toString().getBytes(StandardCharsets.UTF_8)); } catch (IOException e) { log("MAPS puestas.tsv not saved: " + e); }
        generation++;
    }

    /** name -> {sha256, bytes, date of the data, mtime of the file}. */
    private synchronized Map<String, String[]> routeRecords() {
        Map<String, String[]> out = new TreeMap<>();
        for (String l : lines(new File(dir, "rutas-puestas.tsv"))) {
            String[] f = l.split("\t");
            if (f.length >= 5) out.put(f[0], new String[]{f[1], f[2], f[3], f[4]});
        }
        return out;
    }

    private synchronized void saveRoutes(Map<String, String[]> rec) {
        StringBuilder b = new StringBuilder("# ibdoe rutas puestas\tnombre\tsha256\tbytes\tfecha\tmtime\n");
        for (Map.Entry<String, String[]> e : rec.entrySet()) b.append(e.getKey()).append('\t').append(String.join("\t", e.getValue())).append('\n');
        try { writeAtomically(new File(dir, "rutas-puestas.tsv"), b.toString().getBytes(StandardCharsets.UTF_8)); } catch (IOException e) { log("MAPS rutas-puestas.tsv not saved: " + e); }
        generation++;
    }

    /**
     * The route maps nobody recorded (copied by hand, or from before this version), or changed since: hashed once, so the app knows
     * whether the server has a newer one. Their date is the one of the file.
     */
    private void hashUnknownRouteMaps() {
        File[] fs = segDir.listFiles((d, n) -> n.endsWith(".rd5"));
        if (fs == null) return;
        Map<String, String[]> rec = routeRecords();
        boolean changed = false;
        for (File f : fs) {
            String name = f.getName().substring(0, f.getName().length() - 4);
            String[] r = rec.get(name);
            if (r != null && r[1].equals(String.valueOf(f.length())) && r[3].equals(String.valueOf(f.lastModified()))) continue;
            try {
                rec.put(name, new String[]{sha256(f), String.valueOf(f.length()), dateOf(f.lastModified()), String.valueOf(f.lastModified())});
                changed = true;
            } catch (IOException e) {
                log("MAPS " + name + " not hashed: " + e);
            }
        }
        for (String name : new ArrayList<>(rec.keySet())) if (!hasRouteMap(name)) { rec.remove(name); changed = true; }
        if (changed) saveRoutes(rec);
    }

    // ------------------------------------------------------------------ names for the screen

    /** "del sureste": the part of Spain each route map covers, to name it on the screen. */
    static String zone(String name) {
        switch (name) {
            case "W5_N35": return "del sureste";
            case "W10_N35": return "del suroeste";
            case "W10_N40": return "del noroeste";
            case "W5_N40": return "del centro y norte";
            case "E0_N40": return "del nordeste";
            case "E0_N35": return "de Baleares";
            case "W20_N25": return "de Canarias";
            case "W15_N25": return "de Lanzarote y Fuerteventura";
            default: return name;
        }
    }

    /** What is in each zone (roughly), for the sheet of a route that leaves the maps. */
    static String zoneHint(String name) {
        switch (name) {
            case "W5_N35": return "Andalucía oriental, Murcia, Valencia, Alicante, Albacete…";
            case "W10_N35": return "Andalucía occidental, Extremadura, Ceuta…";
            case "W10_N40": return "Galicia, Asturias, León, Zamora, Salamanca…";
            case "W5_N40": return "Madrid, Castilla y León, Aragón, el norte…";
            case "E0_N40": return "Cataluña y el norte de Castellón";
            case "E0_N35": return "Mallorca, Menorca, Ibiza y Formentera";
            case "W20_N25": return "Tenerife, Gran Canaria, La Palma, La Gomera y El Hierro";
            case "W15_N25": return "Lanzarote y Fuerteventura";
            default: return "";
        }
    }

    /** "Mapa de rutas del sureste". */
    static String routeMapLabel(String name) {
        String z = zone(name);
        return z.equals(name) ? "Mapa de rutas " + name : "Mapa de rutas " + z;
    }

    String provinceName(String id) {
        MapCatalog c = catalog;
        MapCatalog.Province p = c == null ? null : c.byId(id);
        return p != null ? p.name : id;
    }

    /** "66 MB", "3,6 MB", "850 KB". */
    static String mb(long bytes) {
        if (bytes <= 0) return "0 MB";
        if (bytes < 1_000_000) return Math.max(1, Math.round(bytes / 1000.0)) + " KB";
        double m = bytes / 1_000_000.0;
        return m < 10 ? String.format(new Locale("es", "ES"), "%.1f MB", m) : String.format(new Locale("es", "ES"), "%,d MB", Math.round(m));
    }

    private static final String[] MONTHS = {"enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre",
            "noviembre", "diciembre"};

    /** "20 de diciembre" (and the year if it is not this one) from AAAA-MM-DD. */
    static String dateText(String iso) {
        if (iso == null || iso.length() < 10) return "";
        try {
            int y = Integer.parseInt(iso.substring(0, 4)), m = Integer.parseInt(iso.substring(5, 7)), d = Integer.parseInt(iso.substring(8, 10));
            int now = Calendar.getInstance().get(Calendar.YEAR);
            return d + " de " + MONTHS[m - 1] + (y != now ? " de " + y : "");
        } catch (RuntimeException e) {
            return iso;
        }
    }

    private static String whenText(long ms) {
        long ago = System.currentTimeMillis() - ms;
        if (ago < 3600_000L) return "hace un momento";
        Calendar a = Calendar.getInstance(), b = Calendar.getInstance();
        a.setTimeInMillis(ms);
        if (a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)) return "hoy";
        return "el " + dateText(dateOf(ms));
    }

    private static String dateOf(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        return String.format(Locale.US, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    private static String today() { return dateOf(System.currentTimeMillis()); }

    // ------------------------------------------------------------------ small things

    private void notifyChanged(boolean mapsChanged) {
        if (mapsChanged) generation++;
        for (Runnable r : listeners) {
            try { r.run(); } catch (RuntimeException e) { log("MAPS listener: " + e); }
        }
    }

    static String sha256(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            StringBuilder b = new StringBuilder();
            for (byte x : md.digest()) b.append(String.format(Locale.US, "%02x", x & 0xff));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static List<String> lines(File f) {
        List<String> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try {
            for (String l : read(f).split("\n")) if (!l.isEmpty() && !l.startsWith("#")) out.add(l);
        } catch (IOException ignored) { }
        return out;
    }

    private static void writeAtomically(File f, byte[] data) throws IOException {
        File d = f.getParentFile();
        //noinspection ResultOfMethodCallIgnored
        if (d != null) d.mkdirs();
        File tmp = new File(d, "." + f.getName() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) { out.write(data); }
        if (!tmp.renameTo(f)) throw new IOException("cannot write " + f.getName());
    }

    private static void log(String s) { NoodoeService.logStatic(s); }
}
