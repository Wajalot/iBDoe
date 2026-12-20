import com.google.protobuf.ByteString;
import org.openstreetmap.osmosis.osmbinary.BinaryParser;
import org.openstreetmap.osmosis.osmbinary.Osmformat;
import org.openstreetmap.osmosis.osmbinary.file.BlockInputStream;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * OSM PBF (Geofabrik) -> road tiles for the app (RDS2 format, one file per 0.05 x 0.05 degree tile).
 * Usage: java -Xmx18g -cp brouter-1.7.10-all.jar:. Pbf2Roads input.pbf outDir latMin latMax lonMin lonMax
 * (BRouter's jar carries the PBF reader. All of Spain: 2.9 million ways, 53 s, fits in 18 GB.)
 * Data (c) OpenStreetMap contributors, ODbL.
 * Per way: u8 class (0 major, 1 secondary/tertiary, 2 residential, 3 service/pedestrian), u16 points, i32 lat*1e6, i32 lon*1e6 of the first,
 * (i16 dlat, i16 dlon) for the others, u8 name length + UTF-8 name. A way crossing tiles is cut at the tile borders.
 */
public class Pbf2Roads {
    static final double TILE = 0.05;
    static final Map<String, Integer> CLS = new HashMap<>();
    static {
        for (String s : new String[]{"motorway", "trunk", "primary", "motorway_link", "trunk_link", "primary_link"}) CLS.put(s, 0);
        for (String s : new String[]{"secondary", "tertiary", "secondary_link", "tertiary_link"}) CLS.put(s, 1);
        for (String s : new String[]{"residential", "unclassified", "living_street"}) CLS.put(s, 2);
        for (String s : new String[]{"service", "pedestrian"}) CLS.put(s, 3);
    }

    static final class Way { int cls; String name; long[] refs; }

    static List<Way> ways = new ArrayList<>();
    static long[] ids;
    static int[] lat, lon;

    static class Pass1 extends BinaryParser {
        protected void parse(Osmformat.HeaderBlock h) {}
        protected void parseRelations(List<Osmformat.Relation> r) {}
        protected void parseDense(Osmformat.DenseNodes d) {}
        protected void parseNodes(List<Osmformat.Node> n) {}
        protected void parseWays(List<Osmformat.Way> list) {
            for (Osmformat.Way w : list) {
                String hw = null, name = null;
                for (int i = 0; i < w.getKeysCount(); i++) {
                    String k = getStringById(w.getKeys(i));
                    if (k.equals("highway")) hw = getStringById(w.getVals(i));
                    else if (k.equals("name")) name = getStringById(w.getVals(i));
                }
                Integer c = hw == null ? null : CLS.get(hw);
                if (c == null || w.getRefsCount() < 2) continue;
                Way x = new Way();
                x.cls = c; x.name = name;
                x.refs = new long[w.getRefsCount()];
                long acc = 0;
                for (int i = 0; i < x.refs.length; i++) { acc += w.getRefs(i); x.refs[i] = acc; }
                ways.add(x);
            }
        }
        public void complete() {}
    }

    static class Pass2 extends BinaryParser {
        protected void parse(Osmformat.HeaderBlock h) {}
        protected void parseRelations(List<Osmformat.Relation> r) {}
        protected void parseWays(List<Osmformat.Way> w) {}
        private void put(long id, double la, double lo) {
            int i = Arrays.binarySearch(ids, id);
            if (i >= 0) { lat[i] = (int) Math.round(la * 1e6); lon[i] = (int) Math.round(lo * 1e6); }
        }
        protected void parseDense(Osmformat.DenseNodes d) {
            long id = 0, la = 0, lo = 0;
            for (int i = 0; i < d.getIdCount(); i++) {
                id += d.getId(i); la += d.getLat(i); lo += d.getLon(i);
                put(id, parseLat(la), parseLon(lo));
            }
        }
        protected void parseNodes(List<Osmformat.Node> list) {
            for (Osmformat.Node n : list) put(n.getId(), parseLat(n.getLat()), parseLon(n.getLon()));
        }
        public void complete() {}
    }

    public static void main(String[] a) throws Exception {
        String in = a[0];
        File out = new File(a[1]);
        double latMin = Double.parseDouble(a[2]), latMax = Double.parseDouble(a[3]), lonMin = Double.parseDouble(a[4]), lonMax = Double.parseDouble(a[5]);
        out.mkdirs();
        try (InputStream s = new BufferedInputStream(new FileInputStream(in), 1 << 20)) { new BlockInputStream(s, new Pass1()).process(); }
        System.out.println("ways " + ways.size());
        long total = 0;
        for (Way w : ways) total += w.refs.length;
        long[] all = new long[(int) total];
        int k = 0;
        for (Way w : ways) for (long r : w.refs) all[k++] = r;
        Arrays.sort(all);
        int u = 0;
        for (int i = 0; i < all.length; i++) if (i == 0 || all[i] != all[i - 1]) all[u++] = all[i];
        ids = Arrays.copyOf(all, u);
        all = null;
        lat = new int[u]; lon = new int[u];
        Arrays.fill(lat, Integer.MIN_VALUE);
        System.out.println("nodes needed " + u);
        try (InputStream s = new BufferedInputStream(new FileInputStream(in), 1 << 20)) { new BlockInputStream(s, new Pass2()).process(); }
        Map<Long, ByteArrayOutputStream> tiles = new HashMap<>();
        Map<Long, Integer> counts = new HashMap<>();
        int kept = 0;
        for (Way w : ways) {
            int n = w.refs.length;
            int[] pl = new int[n], po = new int[n];
            boolean ok = true;
            for (int i = 0; i < n; i++) {
                int idx = Arrays.binarySearch(ids, w.refs[i]);
                if (idx < 0 || lat[idx] == Integer.MIN_VALUE) { ok = false; break; }
                pl[i] = lat[idx]; po[i] = lon[idx];
            }
            if (!ok) continue;
            byte[] name = nameBytes(w.name);
            int segStart = 0;
            long segTile = tileOf(pl[0], po[0]);
            for (int i = 1; i <= n; i++) {
                long t = i < n ? tileOf(pl[i], po[i]) : -1;
                // a jump that does not fit the 16-bit deltas (> 0.03 degrees between two nodes) breaks the line there
                boolean big = i < n && (Math.abs(pl[i] - pl[i - 1]) > 30000 || Math.abs(po[i] - po[i - 1]) > 30000);
                if (i < n && t == segTile && !big) continue;
                // segment = points segStart .. i-1, plus point i when the line goes on into the next tile (so it connects across the border)
                int end = (i < n && !big) ? i : i - 1;
                if (end - segStart >= 1 && inBox(segTile, latMin, latMax, lonMin, lonMax)) {
                    ByteArrayOutputStream o = tiles.computeIfAbsent(segTile, x -> new ByteArrayOutputStream());
                    ByteBuffer b = ByteBuffer.allocate(3 + 8 + 4 * (end - segStart) + 1 + name.length).order(ByteOrder.LITTLE_ENDIAN);
                    b.put((byte) w.cls).putShort((short) (end - segStart + 1)).putInt(pl[segStart]).putInt(po[segStart]);
                    for (int j = segStart + 1; j <= end; j++) b.putShort((short) (pl[j] - pl[j - 1])).putShort((short) (po[j] - po[j - 1]));
                    b.put((byte) name.length).put(name);
                    o.write(b.array(), 0, b.position());
                    counts.merge(segTile, 1, Integer::sum);
                    kept++;
                }
                if (i == n) break;
                segStart = big ? i : i - 1;
                segTile = t; // the next segment belongs to the tile of point i
            }
        }
        long bytes = 0;
        for (Map.Entry<Long, ByteArrayOutputStream> e : tiles.entrySet()) {
            long key = e.getKey();
            int ti = (int) (key >> 32), tj = (int) key;
            File f = new File(out, "r_" + ti + "_" + tj + ".rds");
            try (OutputStream os = new FileOutputStream(f)) {
                ByteBuffer h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                h.put(new byte[]{'R', 'D', 'S', '2'}).putInt(counts.get(key));
                os.write(h.array());
                e.getValue().writeTo(os);
            }
            bytes += f.length();
        }
        System.out.println("tiles " + tiles.size() + " segments " + kept + " bytes " + bytes);
    }

    /** The name in UTF-8, at most 60 bytes, cut between characters (never in the middle of one). */
    static byte[] nameBytes(String name) {
        if (name == null) return new byte[0];
        StringBuilder sb = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < name.length(); ) {
            int cp = name.codePointAt(i);
            int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + len > 60) break;
            sb.appendCodePoint(cp);
            bytes += len;
            i += Character.charCount(cp);
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static long tileOf(int la, int lo) {
        long ti = (long) Math.floor(la / 1e6 / TILE), tj = (long) Math.floor(lo / 1e6 / TILE);
        return (ti << 32) | (tj & 0xFFFFFFFFL);
    }

    static boolean inBox(long key, double latMin, double latMax, double lonMin, double lonMax) {
        int ti = (int) (key >> 32), tj = (int) key;
        double la = (ti + 0.5) * TILE, lo = (tj + 0.5) * TILE;
        return la >= latMin && la <= latMax && lo >= lonMin && lo <= lonMax;
    }
}
