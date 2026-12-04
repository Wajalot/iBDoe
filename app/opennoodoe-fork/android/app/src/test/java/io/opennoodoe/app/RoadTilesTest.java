package io.opennoodoe.app;

import static org.junit.Assert.*;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class RoadTilesTest {
    /** One RDS2 way: class, points (lat/lon microdegrees) and name. */
    private static byte[] tile(int[][] ways, String[] names, int[] classes, int[][][] pts) {
        ByteBuffer b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'R', 'D', 'S', '2'}).putInt(ways.length);
        for (int w = 0; w < ways.length; w++) {
            int[][] p = pts[w];
            b.put((byte) classes[w]).putShort((short) p.length).putInt(p[0][0]).putInt(p[0][1]);
            for (int i = 1; i < p.length; i++) b.putShort((short) (p[i][0] - p[i - 1][0])).putShort((short) (p[i][1] - p[i - 1][1]));
            byte[] n = names[w].getBytes(StandardCharsets.UTF_8);
            b.put((byte) n.length).put(n);
        }
        byte[] out = new byte[b.position()];
        System.arraycopy(b.array(), 0, out, 0, out.length);
        return out;
    }

    @Test public void mergeKeepsEveryWayAndItsPoints() {
        byte[] a = tile(new int[1][], new String[]{"Calle A"}, new int[]{2}, new int[][][]{{{37150000, -3580000}, {37150100, -3580000}}});
        byte[] c = tile(new int[2][], new String[]{"Calle B", "Calle C"}, new int[]{1, 2},
                new int[][][]{{{37160000, -3590000}, {37160000, -3589900}, {37160000, -3589800}}, {{37170000, -3590000}, {37170100, -3590000}}});
        NavMap.Roads ra = NavMap.Roads.parse(a, NoodoeService.ORIGIN_LAT, NoodoeService.ORIGIN_LON);
        NavMap.Roads rc = NavMap.Roads.parse(c, NoodoeService.ORIGIN_LAT, NoodoeService.ORIGIN_LON);
        NavMap.Roads m = NavMap.Roads.merge(java.util.Arrays.asList(ra, rc));
        assertEquals(3, m.wayCount());
        assertEquals(7, m.e.length);
        assertEquals("Calle A", m.name[0]);
        assertEquals("Calle C", m.name[2]);
        assertEquals(2, m.start[1]);
        assertEquals(5, m.start[2]);
        assertEquals(7, m.start[3]);
        assertEquals(rc.e[1], m.e[3], 1e-3);
    }

    @Test public void tilesAroundAPositionAreFoundByTheirFileName() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("tiles").toFile();
        double lat = 37.1761, lon = -3.5881;
        int ti = (int) Math.floor(lat / RoadTiles.TILE), tj = (int) Math.floor(lon / RoadTiles.TILE);
        byte[] one = tile(new int[1][], new String[]{"Calle Prueba"}, new int[]{2}, new int[][][]{{{37176100, -3588100}, {37176300, -3588100}}});
        try (FileOutputStream out = new FileOutputStream(new File(dir, "r_" + ti + "_" + tj + ".rds"))) { out.write(one); }
        RoadTiles t = new RoadTiles(dir, NoodoeService.ORIGIN_LAT, NoodoeService.ORIGIN_LON);
        assertTrue(t.available());
        NavMap.Roads r = t.around(lat, lon);
        assertNotNull(r);
        assertEquals(1, r.wayCount());
        assertSame(r, t.around(lat + 0.001, lon)); // same tile: no reload
        assertNull(new RoadTiles(java.nio.file.Files.createTempDirectory("empty").toFile(), 0, 0).around(10, 10));
    }
}
