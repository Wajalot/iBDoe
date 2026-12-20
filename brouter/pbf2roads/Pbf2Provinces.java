import org.openstreetmap.osmosis.osmbinary.BinaryParser;
import org.openstreetmap.osmosis.osmbinary.Osmformat;
import org.openstreetmap.osmosis.osmbinary.file.BlockInputStream;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * The provinces of Spain from an OSM PBF (Geofabrik) -> which road tiles (0.05 x 0.05 degrees, as Pbf2Roads) each one needs.
 * Usage: java -Xmx6g -cp brouter-1.7.10-all.jar:. Pbf2Provinces provincias.tsv spain.osm.pbf canary-islands.osm.pbf
 * (Geofabrik's Spain has no Canary Islands: they come in their own extract, under Africa.)
 * A tile belongs to a province when its centre is inside the boundary or the boundary passes through it, and then one tile more
 * all round (the roads that leave the province for a few kilometres, and the province next door seen from its border).
 * Output, one line per province: id, name, community, ISO 3166-2, OSM relation, s,w,n,e, tiles, runs (ti:tj0-tj1;...).
 * Data (c) OpenStreetMap contributors, ODbL.
 */
public class Pbf2Provinces {
    static final double TILE = 0.05;

    /** id, name, community, ISO 3166-2 of the province, of its community (for the ones with a single province). */
    static final String[][] PROVINCES = {
        {"almeria", "Almería", "Andalucía", "ES-AL", ""}, {"cadiz", "Cádiz", "Andalucía", "ES-CA", ""},
        {"cordoba", "Córdoba", "Andalucía", "ES-CO", ""}, {"granada", "Granada", "Andalucía", "ES-GR", ""},
        {"huelva", "Huelva", "Andalucía", "ES-H", ""}, {"jaen", "Jaén", "Andalucía", "ES-J", ""},
        {"malaga", "Málaga", "Andalucía", "ES-MA", ""}, {"sevilla", "Sevilla", "Andalucía", "ES-SE", ""},
        {"huesca", "Huesca", "Aragón", "ES-HU", ""}, {"teruel", "Teruel", "Aragón", "ES-TE", ""},
        {"zaragoza", "Zaragoza", "Aragón", "ES-Z", ""},
        {"asturias", "Asturias", "Asturias", "ES-O", "ES-AS"},
        {"illes-balears", "Illes Balears", "Illes Balears", "ES-PM", "ES-IB"},
        {"las-palmas", "Las Palmas", "Canarias", "ES-GC", ""}, {"santa-cruz-de-tenerife", "Santa Cruz de Tenerife", "Canarias", "ES-TF", ""},
        {"cantabria", "Cantabria", "Cantabria", "ES-S", "ES-CB"},
        {"albacete", "Albacete", "Castilla-La Mancha", "ES-AB", ""}, {"ciudad-real", "Ciudad Real", "Castilla-La Mancha", "ES-CR", ""},
        {"cuenca", "Cuenca", "Castilla-La Mancha", "ES-CU", ""}, {"guadalajara", "Guadalajara", "Castilla-La Mancha", "ES-GU", ""},
        {"toledo", "Toledo", "Castilla-La Mancha", "ES-TO", ""},
        {"avila", "Ávila", "Castilla y León", "ES-AV", ""}, {"burgos", "Burgos", "Castilla y León", "ES-BU", ""},
        {"leon", "León", "Castilla y León", "ES-LE", ""}, {"palencia", "Palencia", "Castilla y León", "ES-P", ""},
        {"salamanca", "Salamanca", "Castilla y León", "ES-SA", ""}, {"segovia", "Segovia", "Castilla y León", "ES-SG", ""},
        {"soria", "Soria", "Castilla y León", "ES-SO", ""}, {"valladolid", "Valladolid", "Castilla y León", "ES-VA", ""},
        {"zamora", "Zamora", "Castilla y León", "ES-ZA", ""},
        {"barcelona", "Barcelona", "Cataluña", "ES-B", ""}, {"girona", "Girona", "Cataluña", "ES-GI", ""},
        {"lleida", "Lleida", "Cataluña", "ES-L", ""}, {"tarragona", "Tarragona", "Cataluña", "ES-T", ""},
        {"alicante", "Alicante", "Comunitat Valenciana", "ES-A", ""}, {"castellon", "Castellón", "Comunitat Valenciana", "ES-CS", ""},
        {"valencia", "Valencia", "Comunitat Valenciana", "ES-V", ""},
        {"badajoz", "Badajoz", "Extremadura", "ES-BA", ""}, {"caceres", "Cáceres", "Extremadura", "ES-CC", ""},
        {"a-coruna", "A Coruña", "Galicia", "ES-C", ""}, {"lugo", "Lugo", "Galicia", "ES-LU", ""},
        {"ourense", "Ourense", "Galicia", "ES-OR", ""}, {"pontevedra", "Pontevedra", "Galicia", "ES-PO", ""},
        {"madrid", "Madrid", "Comunidad de Madrid", "ES-M", "ES-MD"},
        {"murcia", "Murcia", "Región de Murcia", "ES-MU", "ES-MC"},
        {"navarra", "Navarra", "Navarra", "ES-NA", "ES-NC"},
        {"alava", "Álava", "País Vasco", "ES-VI", ""}, {"bizkaia", "Bizkaia", "País Vasco", "ES-BI", ""},
        {"gipuzkoa", "Gipuzkoa", "País Vasco", "ES-SS", ""},
        {"la-rioja", "La Rioja", "La Rioja", "ES-LO", "ES-RI"},
        {"ceuta", "Ceuta", "Ceuta", "ES-CE", ""}, {"melilla", "Melilla", "Melilla", "ES-ML", ""},
    };

    static final class Rel { long id; int level; String iso, name; long[] ways; }

    static final Map<String, Rel> byIso = new HashMap<>();
    static final Map<Long, long[]> wayNodes = new HashMap<>();
    static final Map<Long, double[]> nodes = new HashMap<>();
    static Set<Long> wantedWays = new HashSet<>(), wantedNodes = new HashSet<>();

    static abstract class Pass extends BinaryParser {
        protected void parse(Osmformat.HeaderBlock h) {}
        protected void parseRelations(List<Osmformat.Relation> r) {}
        protected void parseWays(List<Osmformat.Way> w) {}
        protected void parseDense(Osmformat.DenseNodes d) {}
        protected void parseNodes(List<Osmformat.Node> n) {}
        public void complete() {}
    }

    /** Pass 1: the administrative boundaries of Spain (levels 4 and 6) with their ISO code. */
    static class Relations extends Pass {
        protected void parseRelations(List<Osmformat.Relation> list) {
            for (Osmformat.Relation r : list) {
                String boundary = null, level = null, iso = null, name = null;
                for (int i = 0; i < r.getKeysCount(); i++) {
                    String k = getStringById(r.getKeys(i)), v = getStringById(r.getVals(i));
                    switch (k) {
                        case "boundary": boundary = v; break;
                        case "admin_level": level = v; break;
                        case "ISO3166-2": iso = v; break;
                        case "name": name = v; break;
                    }
                }
                if (!"administrative".equals(boundary) || iso == null || !iso.startsWith("ES-")) continue;
                if (!"4".equals(level) && !"6".equals(level)) continue;
                List<Long> ways = new ArrayList<>();
                long m = 0;
                for (int i = 0; i < r.getMemidsCount(); i++) {
                    m += r.getMemids(i);
                    if (r.getTypes(i) != Osmformat.Relation.MemberType.WAY) continue;
                    String role = getStringById(r.getRolesSid(i));
                    if (role.isEmpty() || role.equals("outer") || role.equals("inner")) ways.add(m);
                }
                Rel x = new Rel();
                x.id = r.getId(); x.level = Integer.parseInt(level); x.iso = iso; x.name = name;
                x.ways = ways.stream().mapToLong(Long::longValue).toArray();
                Rel old = byIso.get(iso);
                if (old == null || x.level > old.level) byIso.put(iso, x);
            }
        }
    }

    /** Pass 2: the nodes of the boundary ways. */
    static class Ways extends Pass {
        protected void parseWays(List<Osmformat.Way> list) {
            for (Osmformat.Way w : list) {
                if (!wantedWays.contains(w.getId())) continue;
                long[] refs = new long[w.getRefsCount()];
                long acc = 0;
                for (int i = 0; i < refs.length; i++) { acc += w.getRefs(i); refs[i] = acc; }
                wayNodes.put(w.getId(), refs);
            }
        }
    }

    /** Pass 3: where those nodes are. */
    static class Nodes extends Pass {
        protected void parseDense(Osmformat.DenseNodes d) {
            long id = 0, la = 0, lo = 0;
            for (int i = 0; i < d.getIdCount(); i++) {
                id += d.getId(i); la += d.getLat(i); lo += d.getLon(i);
                if (wantedNodes.contains(id)) nodes.put(id, new double[]{parseLat(la), parseLon(lo)});
            }
        }
        protected void parseNodes(List<Osmformat.Node> list) {
            for (Osmformat.Node n : list) if (wantedNodes.contains(n.getId())) nodes.put(n.getId(), new double[]{parseLat(n.getLat()), parseLon(n.getLon())});
        }
    }

    static String[] inputs;

    static void pass(Pass p) throws IOException {
        for (String in : inputs) {
            try (InputStream s = new BufferedInputStream(new FileInputStream(in), 1 << 20)) { new BlockInputStream(s, p).process(); }
        }
    }

    public static void main(String[] a) throws Exception {
        inputs = Arrays.copyOfRange(a, 1, a.length);
        pass(new Relations());
        Map<String, Rel> chosen = new LinkedHashMap<>();
        for (String[] p : PROVINCES) {
            Rel r = byIso.get(p[3]);
            if (r == null && !p[4].isEmpty()) r = byIso.get(p[4]);
            if (r == null) { System.err.println("NOT FOUND " + p[0] + " " + p[3]); System.exit(1); }
            chosen.put(p[0], r);
            for (long w : r.ways) wantedWays.add(w);
        }
        System.out.println("provinces " + chosen.size() + ", boundary ways " + wantedWays.size());
        pass(new Ways());
        for (long[] refs : wayNodes.values()) for (long n : refs) wantedNodes.add(n);
        pass(new Nodes());
        System.out.println("boundary nodes " + nodes.size() + " of " + wantedNodes.size());

        try (PrintWriter out = new PrintWriter(new OutputStreamWriter(new FileOutputStream(a[0]), StandardCharsets.UTF_8))) {
            out.println("# id\tname\tcommunity\tiso\trelation\ts,w,n,e\ttiles\truns (ti:tj0-tj1;...)  Data (c) OpenStreetMap contributors, ODbL");
            for (String[] p : PROVINCES) {
                Rel r = chosen.get(p[0]);
                // the boundary as loose segments: the even-odd rule does not need the rings put together (inner rings = holes)
                List<double[]> segs = new ArrayList<>();
                int missingWays = 0, missingNodes = 0;
                double s = 90, w = 180, n = -90, e = -180;
                for (long wid : r.ways) {
                    long[] refs = wayNodes.get(wid);
                    if (refs == null) { missingWays++; continue; }
                    double[] prev = null;
                    for (long ref : refs) {
                        double[] c = nodes.get(ref);
                        if (c == null) { missingNodes++; prev = null; continue; }
                        s = Math.min(s, c[0]); n = Math.max(n, c[0]); w = Math.min(w, c[1]); e = Math.max(e, c[1]);
                        if (prev != null) segs.add(new double[]{prev[0], prev[1], c[0], c[1]});
                        prev = c;
                    }
                }
                if (missingWays > 0 || missingNodes > 0) System.out.println("  " + p[0] + ": missing " + missingWays + " ways, " + missingNodes + " nodes");
                Set<Long> tiles = new HashSet<>();
                int ti0 = (int) Math.floor(s / TILE), ti1 = (int) Math.floor(n / TILE);
                int tj0 = (int) Math.floor(w / TILE), tj1 = (int) Math.floor(e / TILE);
                // centres inside: one scan line per row of tiles
                for (int ti = ti0; ti <= ti1; ti++) {
                    double y = (ti + 0.5) * TILE;
                    List<Double> xs = new ArrayList<>();
                    for (double[] g : segs) {
                        if ((g[0] > y) == (g[2] > y)) continue;
                        xs.add(g[1] + (y - g[0]) * (g[3] - g[1]) / (g[2] - g[0]));
                    }
                    Collections.sort(xs);
                    for (int k = 0; k + 1 < xs.size(); k += 2) {
                        int from = (int) Math.ceil(xs.get(k) / TILE - 0.5), to = (int) Math.floor(xs.get(k + 1) / TILE - 0.5);
                        for (int tj = from; tj <= to; tj++) tiles.add(key(ti, tj));
                    }
                }
                // the boundary itself (narrow bits with no centre inside)
                for (double[] g : segs) {
                    double len = Math.max(Math.abs(g[2] - g[0]), Math.abs(g[3] - g[1]));
                    int steps = Math.max(1, (int) Math.ceil(len / (TILE / 4)));
                    for (int k = 0; k <= steps; k++) {
                        double la = g[0] + (g[2] - g[0]) * k / steps, lo = g[1] + (g[3] - g[1]) * k / steps;
                        tiles.add(key((int) Math.floor(la / TILE), (int) Math.floor(lo / TILE)));
                    }
                }
                // one tile more all round
                Set<Long> grown = new HashSet<>();
                for (long t : tiles) {
                    int ti = (int) (t >> 32), tj = (int) t;
                    for (int di = -1; di <= 1; di++) for (int dj = -1; dj <= 1; dj++) grown.add(key(ti + di, tj + dj));
                }
                out.println(p[0] + "\t" + p[1] + "\t" + p[2] + "\t" + r.iso + "\t" + r.id + "\t"
                        + String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", s, w, n, e) + "\t" + grown.size() + "\t" + runs(grown));
                System.out.println(String.format(Locale.ROOT, "  %-24s %-6s level %d relation %-9d %5d segments %5d tiles", p[0], r.iso, r.level, r.id, segs.size(), grown.size()));
            }
        }
    }

    static long key(int ti, int tj) { return ((long) ti << 32) | (tj & 0xFFFFFFFFL); }

    /** The tiles as runs along each row: "ti:tj0-tj1;..." in order. */
    static String runs(Set<Long> tiles) {
        TreeMap<Integer, TreeSet<Integer>> rows = new TreeMap<>();
        for (long t : tiles) rows.computeIfAbsent((int) (t >> 32), x -> new TreeSet<>()).add((int) t);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, TreeSet<Integer>> row : rows.entrySet()) {
            Integer start = null, prev = null;
            for (int tj : row.getValue()) {
                if (start == null) { start = tj; prev = tj; continue; }
                if (tj == prev + 1) { prev = tj; continue; }
                sb.append(row.getKey()).append(':').append(start).append('-').append(prev).append(';');
                start = tj; prev = tj;
            }
            sb.append(row.getKey()).append(':').append(start).append('-').append(prev).append(';');
        }
        return sb.toString();
    }
}
