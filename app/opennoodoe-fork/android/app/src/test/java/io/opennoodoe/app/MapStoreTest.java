package io.opennoodoe.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;

public class MapStoreTest {
    @Test public void aNewerDifferentFileIsAnUpdate() {
        assertFalse("same file", MapStore.outdated("aa", "2026-12-20", "aa", "2027-01-03"));
        assertTrue("other file, newer", MapStore.outdated("aa", "2026-12-20", "bb", "2027-01-03"));
        // a route map from brouter.de can be newer than the copy of the map server: not an update
        assertFalse("other file, older", MapStore.outdated("aa", "2027-01-05", "bb", "2027-01-03"));
        assertTrue("installed without a date", MapStore.outdated("aa", "", "bb", "2027-01-03"));
    }

    @Test public void aDownloadSurvivesBeingSavedAndRead() {
        MapStore.Job j = new MapStore.Job();
        j.id = 42; j.kind = 'R'; j.name = "W5_N35"; j.sha = "abc"; j.bytes = 62_500_000; j.group = "granada"; j.fallback = true;
        j.metered = false; j.state = "x:se cortó\tla conexión"; j.date = "2026-12-20";
        MapStore.Job k = MapStore.Job.parse(j.line());
        assertEquals(42, k.id);
        assertEquals('R', k.kind);
        assertEquals("W5_N35", k.name);
        assertEquals(62_500_000, k.bytes);
        assertEquals("granada", k.group);
        assertTrue(k.fallback);
        assertFalse(k.metered);
        assertTrue(k.failed());
        assertEquals("x:se cortó la conexión", k.state);
        assertEquals("2026-12-20", k.date);
        assertNull(MapStore.Job.parse("roto"));
        assertNull(MapStore.Job.parse("x\tR\ta\tb\t1\tg\t0\t0\t\t"));
    }

    @Test public void sizesAndNamesForTheScreen() {
        assertEquals("66 MB", MapStore.mb(65_900_000));
        assertEquals("3,6 MB", MapStore.mb(3_600_000));
        assertEquals("850 KB", MapStore.mb(850_000));
        assertEquals("1.110 MB", MapStore.mb(1_110_000_000L));
        assertEquals("Mapa de rutas del sureste", MapStore.routeMapLabel("W5_N35"));
        assertEquals("Mapa de rutas del centro y norte", MapStore.routeMapLabel("W5_N40"));
        assertEquals("Mapa de rutas E5_N45", MapStore.routeMapLabel("E5_N45"));
        // every route map of Spain on the server has a name and a hint
        for (String n : new String[]{"W20_N25", "W15_N25", "W10_N35", "W10_N40", "W5_N35", "W5_N40", "E0_N35", "E0_N40"}) {
            assertFalse(n, MapStore.zone(n).equals(n));
            assertFalse(n, MapStore.zoneHint(n).isEmpty());
        }
        assertTrue(MapStore.dateText("2026-12-20").startsWith("20 de diciembre"));
        assertEquals("", MapStore.dateText(null));
    }

    @Test public void onlyRouteMapsOfVersion11AreTaken() throws Exception {
        File f = File.createTempFile("rd5", ".rd5");
        try {
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(new byte[]{0, 11, 0, 0}); }
            assertTrue(MapStore.versionOk(f));
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(new byte[]{0, 10, 0, 0}); }
            assertFalse(MapStore.versionOk(f));
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    @Test public void theRouteMapsOfTheServerAreReallyVersion11WhenGiven() throws Exception {
        String dir = System.getenv("IBDOE_SEGMENTS");
        if (dir == null) return;
        File[] fs = new File(dir).listFiles((d, n) -> n.endsWith(".rd5"));
        if (fs == null) return;
        for (File f : fs) assertTrue(f.getName(), MapStore.versionOk(f));
    }
}
