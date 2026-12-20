package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What the iBDoe map server offers (servidor/ and brouter/provincias/empaquetar.py): the streets by province (indice.tsv) and the
 * BRouter route maps of Spain (rutas/rutas.tsv). Plain Java, tested on the PC; the downloads themselves are in {@link MapStore}.
 * A province's streets are road tiles of 0.05 x 0.05 degrees (as {@link RoadTiles} reads them), with one tile of margin all round,
 * so the tiles along a border belong to both provinces.
 */
final class MapCatalog {
    static final double TILE = 0.05;

    static final class Province {
        final String id, name, community, file, sha256;
        final long bytes;
        final int tileCount;
        final List<String> routeMaps;
        final double s, w, n, e;
        final long[] tiles; // sorted RoadTiles.key(ti, tj)

        Province(String id, String name, String community, String file, long bytes, String sha256, int tileCount,
                 List<String> routeMaps, double s, double w, double n, double e, long[] tiles) {
            this.id = id; this.name = name; this.community = community; this.file = file; this.bytes = bytes; this.sha256 = sha256;
            this.tileCount = tileCount; this.routeMaps = routeMaps; this.s = s; this.w = w; this.n = n; this.e = e; this.tiles = tiles;
        }

        boolean hasTile(int ti, int tj) { return Arrays.binarySearch(tiles, RoadTiles.key(ti, tj)) >= 0; }

        boolean covers(double lat, double lon) { return hasTile(tileOf(lat), tileOf(lon)); }

        /** How far inside the province a point is: how many of the 5 x 5 tiles around it are the province's (25 = well inside). */
        int depth(double lat, double lon) {
            int ti = tileOf(lat), tj = tileOf(lon), d = 0;
            for (int a = -2; a <= 2; a++) for (int b = -2; b <= 2; b++) if (hasTile(ti + a, tj + b)) d++;
            return d;
        }

        @Override public String toString() { return id; }
    }

    static final class RouteMap {
        final String name, sha256, date;
        final long bytes;
        RouteMap(String name, long bytes, String sha256, String date) { this.name = name; this.bytes = bytes; this.sha256 = sha256; this.date = date; }
    }

    /** Date of the OpenStreetMap data of the streets (AAAA-MM-DD). */
    final String streetsDate;
    final List<Province> provinces;

    private MapCatalog(String streetsDate, List<Province> provinces) {
        this.streetsDate = streetsDate;
        this.provinces = Collections.unmodifiableList(provinces);
    }

    static int tileOf(double deg) { return (int) Math.floor(deg / TILE); }

    /** indice.tsv as the server gives it; throws IllegalArgumentException if it is not one (the app keeps the one it had). */
    static MapCatalog parse(String tsv) {
        String[] lines = tsv.split("\n");
        if (lines.length == 0 || !lines[0].startsWith("# ibdoe calles")) throw new IllegalArgumentException("no es un índice de mapas de iBDoe");
        String date = null;
        for (String f : lines[0].split("\t")) {
            if (f.startsWith("formato ") && !f.equals("formato 1")) throw new IllegalArgumentException("índice de un formato nuevo (" + f + "): actualiza la app");
            if (f.startsWith("calles ")) date = f.substring(7).trim();
        }
        List<Province> out = new ArrayList<>();
        for (String line : lines) {
            line = line.replace("\r", "");
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\t", -1);
            if (f.length < 10) throw new IllegalArgumentException("línea del índice incompleta: " + line);
            String file = f[3];
            if (!file.matches("calles/[a-z0-9-]+\\.zip")) throw new IllegalArgumentException("fichero raro en el índice: " + file);
            String[] box = f[8].split(",");
            List<String> maps = new ArrayList<>();
            for (String m : f[7].split(",")) if (!m.isEmpty()) maps.add(checkRouteMapName(m));
            out.add(new Province(f[0], f[1], f[2], file, Long.parseLong(f[4]), f[5].toLowerCase(Locale.ROOT), Integer.parseInt(f[6]),
                    Collections.unmodifiableList(maps), Double.parseDouble(box[0]), Double.parseDouble(box[1]),
                    Double.parseDouble(box[2]), Double.parseDouble(box[3]), tilesOf(f[9])));
        }
        if (out.isEmpty()) throw new IllegalArgumentException("índice sin provincias");
        return new MapCatalog(date, out);
    }

    /** The tiles from the runs along each row: "ti:tj0-tj1;...". */
    static long[] tilesOf(String runs) {
        TreeSet<Long> set = new TreeSet<>();
        for (String run : runs.split(";")) {
            if (run.isEmpty()) continue;
            int colon = run.indexOf(':'), dash = run.indexOf('-', colon + 2); // the first column may be negative: "-61:-81--79"
            int ti = Integer.parseInt(run.substring(0, colon));
            int a = Integer.parseInt(run.substring(colon + 1, dash)), b = Integer.parseInt(run.substring(dash + 1));
            if (b < a || b - a > 2000) throw new IllegalArgumentException("tramo de losetas raro: " + run);
            for (int tj = a; tj <= b; tj++) set.add(RoadTiles.key(ti, tj));
        }
        long[] out = new long[set.size()];
        int i = 0;
        for (long k : set) out[i++] = k;
        return out;
    }

    /** A BRouter map name as the server and brouter.de write it (W5_N35, E0_N40): it ends up in a file name and a URL. */
    static String checkRouteMapName(String name) {
        if (!name.matches("[EW]\\d{1,3}_[NS]\\d{1,2}")) throw new IllegalArgumentException("mapa de rutas raro: " + name);
        return name;
    }

    /** rutas.tsv: the route maps the server has, by name. */
    static Map<String, RouteMap> parseRouteMaps(String tsv) {
        String[] lines = tsv.split("\n");
        if (lines.length == 0 || !lines[0].startsWith("# ibdoe rutas")) throw new IllegalArgumentException("no es la lista de mapas de rutas de iBDoe");
        Map<String, RouteMap> out = new LinkedHashMap<>();
        for (String line : lines) {
            line = line.replace("\r", "");
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\t", -1);
            if (f.length < 4) throw new IllegalArgumentException("línea de rutas incompleta: " + line);
            out.put(checkRouteMapName(f[0]), new RouteMap(f[0], Long.parseLong(f[1]), f[2].toLowerCase(Locale.ROOT), f[3]));
        }
        return out;
    }

    Province byId(String id) {
        for (Province p : provinces) if (p.id.equals(id)) return p;
        return null;
    }

    /** The province of a position: of the ones whose tiles cover it (two near a border), the one it is deepest inside. */
    Province provinceAt(double lat, double lon) {
        Province best = null;
        int bestDepth = 0;
        for (Province p : provinces) {
            if (!p.covers(lat, lon)) continue;
            int d = p.depth(lat, lon);
            if (d > bestDepth) { best = p; bestDepth = d; }
        }
        return best;
    }

    /** The communities in the order of the index, each with its provinces. */
    Map<String, List<Province>> byCommunity() {
        Map<String, List<Province>> out = new LinkedHashMap<>();
        for (Province p : provinces) out.computeIfAbsent(p.community, k -> new ArrayList<>()).add(p);
        return out;
    }

    /** The tiles of `p` that none of `others` has: what goes when `p` is deleted. */
    static List<Long> tilesOnlyIn(Province p, Collection<Province> others) {
        List<Long> out = new ArrayList<>();
        for (long k : p.tiles) {
            boolean shared = false;
            for (Province o : others) if (o != p && Arrays.binarySearch(o.tiles, k) >= 0) { shared = true; break; }
            if (!shared) out.add(k);
        }
        return out;
    }

    /** The route maps a set of provinces needs, in order. */
    static Set<String> routeMapsOf(Collection<Province> ps) {
        Set<String> out = new LinkedHashSet<>();
        for (Province p : ps) out.addAll(p.routeMaps);
        return out;
    }

    /** The name a road tile has on disk. */
    static String tileFile(long key) { return "r_" + (int) (key >> 32) + "_" + (int) key + ".rds"; }

    /** A road tile file name from a zip, or null if it is not one (so a zip can never write anywhere else). */
    static long tileKeyOf(String fileName) {
        if (!fileName.matches("r_-?\\d{1,4}_-?\\d{1,4}\\.rds")) return Long.MIN_VALUE;
        String[] p = fileName.substring(2, fileName.length() - 4).split("_");
        return RoadTiles.key(Integer.parseInt(p[0]), Integer.parseInt(p[1]));
    }
}
