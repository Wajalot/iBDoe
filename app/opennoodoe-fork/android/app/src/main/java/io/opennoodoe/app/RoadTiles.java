package io.opennoodoe.app;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Street map data for the province, in tiles of 0.05 x 0.05 degrees (brouter/pbf2roads makes them from OpenStreetMap, (c) OpenStreetMap
 * contributors, ODbL): <dir>/r_<lat tile>_<lon tile>.rds in RDS2 format. {@link #around} gives the 3 x 3 tiles around a position as one
 * {@link NavMap.Roads}, in metres around the fixed origin; it only reloads when the position changes tile.
 */
final class RoadTiles {
    static final double TILE = 0.05;
    private final File dir;
    private final double lat0, lon0;
    private final Map<Long, NavMap.Roads> cache = new LinkedHashMap<Long, NavMap.Roads>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, NavMap.Roads> eldest) { return size() > 20; }
    };
    private long centerKey = Long.MIN_VALUE;
    private NavMap.Roads merged;

    RoadTiles(File dir, double lat0, double lon0) {
        this.dir = dir;
        this.lat0 = lat0;
        this.lon0 = lon0;
    }

    private long checkedAt = -1;
    private boolean present;

    /** Whether there are tiles at all (looked at once a minute, not on every pass). */
    synchronized boolean available() {
        long now = System.currentTimeMillis();
        if (checkedAt < 0 || now - checkedAt > 60_000) {
            String[] names = dir.list();
            present = names != null && names.length > 0;
            checkedAt = now;
        }
        return present;
    }

    static long key(int ti, int tj) { return ((long) ti << 32) | (tj & 0xFFFFFFFFL); }

    private NavMap.Roads tile(int ti, int tj) {
        long k = key(ti, tj);
        if (cache.containsKey(k)) return cache.get(k);
        NavMap.Roads r = null;
        File f = new File(dir, "r_" + ti + "_" + tj + ".rds");
        if (f.isFile()) {
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] data = new byte[(int) f.length()];
                int off = 0, n;
                while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) off += n;
                r = NavMap.Roads.parse(data, lat0, lon0);
            } catch (IOException | RuntimeException e) {
                r = null;
            }
        }
        cache.put(k, r);
        return r;
    }

    /** Roads of the tile with this position and its 8 neighbours (null if there is no data there). */
    synchronized NavMap.Roads around(double lat, double lon) {
        int ti = (int) Math.floor(lat / TILE), tj = (int) Math.floor(lon / TILE);
        long k = key(ti, tj);
        if (k == centerKey) return merged;
        List<NavMap.Roads> list = new ArrayList<>();
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                NavMap.Roads r = tile(ti + di, tj + dj);
                if (r != null && r.wayCount() > 0) list.add(r);
            }
        }
        merged = list.isEmpty() ? null : NavMap.Roads.merge(list);
        centerKey = k;
        return merged;
    }
}
