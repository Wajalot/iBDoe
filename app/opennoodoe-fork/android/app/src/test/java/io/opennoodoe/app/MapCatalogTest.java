package io.opennoodoe.app;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.Assume;
import org.junit.Test;

public class MapCatalogTest {
    // Two made-up provinces side by side with a shared column of tiles (the margin of each one), as empaquetar.py writes them;
    // the east one is taller (rows 739-743 against 740-742)
    static final String INDEX = "# ibdoe calles\tformato 1\tcalles 2026-12-20\tloseta 0.05\t© OpenStreetMap contributors, ODbL 1.0\n"
            + "# id\tnombre\tcomunidad\tfichero\tbytes\tsha256\tlosetas\trutas\ts,w,n,e\ttramos\n"
            + "oeste\tOeste\tTierra\tcalles/oeste-261220.zip\t1000\tAB12\t12\tW5_N35\t37.0,-3.2,37.2,-3.05\t740:-65--62;741:-65--62;742:-65--62;\n"
            + "este\tEste\tTierra\tcalles/este-261220.zip\t2000\tcd34\t20\tW5_N35,E0_N35\t36.95,-3.1,37.25,0.1\t739:-62--59;740:-62--59;741:-62--59;742:-62--59;743:-62--59;\n";

    @Test public void readsTheIndex() {
        MapCatalog c = MapCatalog.parse(INDEX);
        assertEquals("2026-12-20", c.streetsDate);
        assertEquals(2, c.provinces.size());
        MapCatalog.Province o = c.byId("oeste");
        assertEquals("Oeste", o.name);
        assertEquals("calles/oeste-261220.zip", o.file);
        assertEquals(1000, o.bytes);
        assertEquals("ab12", o.sha256);
        assertEquals(12, o.tiles.length);
        assertTrue(o.hasTile(740, -65));
        assertTrue(o.hasTile(742, -62));
        assertFalse(o.hasTile(743, -63));
        assertEquals(Arrays.asList("W5_N35", "E0_N35"), c.byId("este").routeMaps);
        assertEquals(1, c.byCommunity().size());
    }

    @Test public void thePlaceIsInTheProvinceItIsDeepestIn() {
        MapCatalog c = MapCatalog.parse(INDEX);
        // tile 741:-64 (lat 37.05..37.10, lon -3.20..-3.15): only the west one
        assertEquals("oeste", c.provinceAt(37.07, -3.17).id);
        // tile 741:-62 is in both; the east one, taller, has more tiles around it (15 of 25 against 9)
        assertEquals(2, countCovering(c, 37.07, -3.07));
        assertEquals("este", c.provinceAt(37.07, -3.07).id);
        assertEquals("este", c.provinceAt(37.07, -2.97).id);
        assertNull(c.provinceAt(40.0, -3.0));
    }

    private static int countCovering(MapCatalog c, double lat, double lon) {
        int n = 0;
        for (MapCatalog.Province p : c.provinces) if (p.covers(lat, lon)) n++;
        return n;
    }

    @Test public void deletingAProvinceKeepsTheTilesAnotherOneHas() {
        MapCatalog c = MapCatalog.parse(INDEX);
        MapCatalog.Province o = c.byId("oeste"), e = c.byId("este");
        List<Long> gone = MapCatalog.tilesOnlyIn(o, Arrays.asList(o, e));
        assertEquals(9, gone.size()); // the shared column -62 stays
        for (long k : gone) assertNotEquals(-62, (int) k);
        assertEquals(12, MapCatalog.tilesOnlyIn(o, Collections.singletonList(o)).size());
        assertEquals(Arrays.asList("W5_N35", "E0_N35"), new java.util.ArrayList<>(MapCatalog.routeMapsOf(Arrays.asList(o, e))));
    }

    @Test public void negativeColumnsAndRows() {
        long[] t = MapCatalog.tilesOf("-61:-81--79;5:3-4;");
        assertEquals(5, t.length);
        assertTrue(Arrays.binarySearch(t, RoadTiles.key(-61, -80)) >= 0);
        assertTrue(Arrays.binarySearch(t, RoadTiles.key(5, 4)) >= 0);
    }

    @Test public void onlyTileNamesComeOutOfAZip() {
        assertEquals(RoadTiles.key(745, -72), MapCatalog.tileKeyOf("r_745_-72.rds"));
        assertEquals("r_745_-72.rds", MapCatalog.tileFile(RoadTiles.key(745, -72)));
        for (String bad : new String[]{"../r_1_2.rds", "r_1_2.rds/x", "dir/r_1_2.rds", "r_1_2.rd5", "r_a_2.rds", "", "r_1_2.rds.tmp"}) {
            assertEquals(bad, Long.MIN_VALUE, MapCatalog.tileKeyOf(bad));
        }
    }

    @Test public void refusesWhatIsNotAnIndex() {
        for (String bad : new String[]{"<html>Not found</html>", "",
                INDEX.replace("formato 1", "formato 2"),
                INDEX.replace("calles/oeste-261220.zip", "../../etc/passwd"),
                INDEX.replace("W5_N35\t37.0,-3.2", "../W5_N35\t37.0,-3.2")}) {
            try {
                MapCatalog.parse(bad);
                fail("accepted: " + bad);
            } catch (IllegalArgumentException expected) {
                // the app keeps the index it had
            }
        }
    }

    @Test public void readsTheRouteMapList() {
        Map<String, MapCatalog.RouteMap> m = MapCatalog.parseRouteMaps("# ibdoe rutas\tversion 11\tcomprobado 2026-12-20T16:46:20Z\n"
                + "W5_N35\t62542911\tABCDEF\t2026-12-20\nE0_N40\t120713012\t0123\t2026-12-20\n");
        assertEquals(2, m.size());
        assertEquals(62542911L, m.get("W5_N35").bytes);
        assertEquals("abcdef", m.get("W5_N35").sha256);
        try {
            MapCatalog.parseRouteMaps("# ibdoe rutas\n../x\t1\t2\t3\n");
            fail();
        } catch (IllegalArgumentException expected) {
            // a name that would leave the folder
        }
    }

    /** With IBDOE_INDICE=<indice.tsv of brouter/provincias/empaquetar.py>: public places land in their province. */
    @Test public void realIndexWhenGiven() throws Exception {
        String path = System.getenv("IBDOE_INDICE");
        Assume.assumeTrue(path != null);
        MapCatalog c = MapCatalog.parse(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
        assertEquals(52, c.provinces.size());
        Object[][] places = {
                {40.4169, -3.7035, "madrid"},                 // Puerta del Sol
                {37.1761, -3.5881, "granada"},                // Alhambra
                {41.3874, 2.1686, "barcelona"},               // Plaza de Cataluña
                {28.1235, -15.4363, "las-palmas"},            // Las Palmas de Gran Canaria
                {28.4682, -16.2546, "santa-cruz-de-tenerife"},
                {39.5696, 2.6502, "illes-balears"},           // Palma
                {35.8894, -5.3213, "ceuta"},
                {35.2923, -2.9381, "melilla"},
                {42.7360, -2.7380, "burgos"},                 // Treviño, Burgos inside Álava
                {42.8467, -2.6727, "alava"},                  // Vitoria-Gasteiz
                {43.3623, -8.4115, "a-coruna"},
                {36.7213, -4.4214, "malaga"},
                {39.4699, -0.3763, "valencia"},
                {40.3456, -1.1065, "teruel"},
        };
        for (Object[] p : places) {
            MapCatalog.Province got = c.provinceAt((Double) p[0], (Double) p[1]);
            assertNotNull("nothing at " + p[2], got);
            assertEquals(p[2], got.id);
        }
        // every province brings at least one route map and its streets
        for (MapCatalog.Province p : c.provinces) {
            assertFalse(p.id, p.routeMaps.isEmpty());
            assertTrue(p.id, p.bytes > 10_000 && p.tileCount > 0);
        }
    }
}
