package io.opennoodoe.app;

import static org.junit.Assert.*;
import java.io.File;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class RouteStoreTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void keepsImportedRoutesOnceAndListsNewestFirst() throws Exception {
        RouteStore s = new RouteStore(new File(tmp.getRoot(), "routes"));
        assertTrue(s.list().isEmpty());
        RouteStore.Entry a = s.importGpx("<gpx>a</gpx>", "Sierra de Gúdar", 324.2, 40, 1000);
        RouteStore.Entry b = s.importGpx("<gpx>b</gpx>", "Alpujarra", 150, 0, 2000);
        RouteStore.Entry again = s.importGpx("<gpx>a</gpx>", "Sierra de Gúdar", 324.21, 40, 3000); // the same one shared again
        assertEquals(a.file, again.file);
        List<RouteStore.Entry> l = s.list();
        assertEquals(2, l.size());
        assertEquals("Sierra de Gúdar", l.get(0).name);
        assertEquals(40, l.get(0).named);
        assertEquals(b.file, l.get(1).file);
        s.delete(l.get(1));
        assertEquals(1, s.list().size());
        assertFalse(new File(s.dir, b.file).exists());
    }

    @Test public void aRecordedRideIsListedWithItsData() throws Exception {
        RouteStore s = new RouteStore(new File(tmp.getRoot(), "routes"));
        assertTrue(s.dir.mkdirs());
        File gpx = new File(s.dir, "Recorrido 3 dic.gpx");
        assertTrue(gpx.createNewFile());
        s.addFile(gpx, "Recorrido 3 dic", RouteStore.RECORDED, 12.34, 0, 2040, 5000);
        RouteStore.Entry e = s.list().get(0);
        assertEquals(RouteStore.RECORDED, e.kind);
        assertEquals(12.34, e.km, 0.001);
        assertEquals(2040, e.seconds);
        assertTrue(gpx.delete());
        assertTrue(s.list().isEmpty()); // the file is gone: not listed
    }

    @Test public void aRenamedRouteKeepsItsNameWhenSharedAgain() throws Exception {
        RouteStore s = new RouteStore(new File(tmp.getRoot(), "routes"));
        RouteStore.Entry a = s.importGpx("<gpx>track 1</gpx>", "Track_2026_export_7731", 88.5, 3, 1000);
        RouteStore.Entry r = s.rename(a, "  Vuelta por la Alpujarra\t ");
        assertEquals("Vuelta por la Alpujarra", r.name);
        assertEquals(a.file, r.file); // the file keeps its name and contents
        RouteStore.Entry again = s.importGpx("<gpx>track 1</gpx>", "Track_2026_export_7731", 88.5, 3, 2000);
        assertEquals(a.file, again.file);
        assertEquals("Vuelta por la Alpujarra", again.name);
        assertEquals(1, s.list().size());
        assertEquals("Vuelta por la Alpujarra", s.find(a.file).name);
        assertNull(s.rename(a, "   "));
        RouteStore.Entry other = s.importGpx("<gpx>track 2</gpx>", "Track_2026_export_7731", 88.5, 3, 3000); // another file, same inner name and length
        assertNotEquals(a.file, other.file);
    }
}
