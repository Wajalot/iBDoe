package io.opennoodoe.app;

import static org.junit.Assert.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class TrackRecorderTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void recordsGoodFixesSkipsJitterAndWritesAGpx() throws Exception {
        File dir = tmp.newFolder("routes");
        TrackRecorder r = new TrackRecorder(new File(dir, ".recording.csv"), 0);
        long t = 1_700_000_000_000L;
        assertTrue(r.fix(t, 37.0, -3.6, 5, 0, 700, true));
        assertFalse(r.fix(t + 1000, 37.00001, -3.6, 5, 0, 700, true));   // 1 m: jitter
        assertFalse(r.fix(t + 2000, 37.001, -3.6, 80, 10, 700, true));   // imprecise
        assertTrue(r.fix(t + 3000, 37.001, -3.6, 8, 10, 701, true));     // 111 m
        assertTrue(r.fix(t + 4000, 37.002, -3.6, 8, 12, 0, false));
        assertEquals(3, r.points());
        assertEquals(222, r.metres(), 2);
        File gpx = r.finish(dir, "Vuelta a Sierra Nevada / prueba");
        assertNotNull(gpx);
        assertEquals("Vuelta a Sierra Nevada prueba.gpx", gpx.getName());
        assertFalse(new File(dir, ".recording.csv").exists());
        String xml = new String(Files.readAllBytes(gpx.toPath()), StandardCharsets.UTF_8);
        GpxRoute g = GpxRoute.parse(xml);
        assertEquals("Vuelta a Sierra Nevada / prueba", g.name);
        assertEquals(3, g.lat.length);
        assertEquals(222, g.length(), 2);
        assertTrue(xml.contains("<ele>701.0</ele>"));
    }

    @Test public void aRecordingCutByACrashIsRecoveredAndAnEmptyOneIsDropped() throws Exception {
        File dir = tmp.newFolder("routes");
        File work = new File(dir, ".recording.csv");
        Files.write(work.toPath(), "#start 0\n1700000000000,37.0,-3.6,,0\n1700000005000,37.001,-3.6,,12\n17000000100".getBytes(StandardCharsets.UTF_8));
        File gpx = TrackRecorder.toGpx(work, dir, "Recuperado");
        assertNotNull(gpx);
        assertEquals(2, GpxRoute.parse(new String(Files.readAllBytes(gpx.toPath()), StandardCharsets.UTF_8)).lat.length);
        Files.write(work.toPath(), "#start 0\n".getBytes(StandardCharsets.UTF_8));
        assertNull(TrackRecorder.toGpx(work, dir, "Vacío"));
        assertFalse(work.exists());
        assertFalse(new File(dir, "Vacío.gpx").exists());
    }

    @Test public void aRideThatEndedByItselfKeepsOnlyTheRideNotTheWalkAway() throws Exception {
        File dir = tmp.newFolder("routes");
        TrackRecorder r = new TrackRecorder(new File(dir, ".recording.csv"), 0);
        long t = 1_700_000_000_000L;
        r.fix(t, 37.0, -3.6, 5, 15, 700, true);
        r.fix(t + 10_000, 37.001, -3.6, 5, 15, 700, true);
        r.fix(t + 20_000, 37.002, -3.6, 5, 0, 700, true);       // parked here
        r.fix(t + 300_000, 37.003, -3.6, 5, 1.2f, 700, true);   // five minutes later, walking home
        File gpx = r.finish(dir, "Recorrido", t + 20_000 + 30_000);
        GpxRoute g = GpxRoute.parse(new String(Files.readAllBytes(gpx.toPath()), StandardCharsets.UTF_8));
        assertEquals(3, g.lat.length);
        assertEquals(222, g.length(), 2);
    }

    @Test public void fileNamesAreSafeAndNeverOverwrite() throws Exception {
        File dir = tmp.newFolder("r");
        assertEquals("Recorrido", TrackRecorder.safeFileName("  ../  "));
        assertEquals("a b c", TrackRecorder.safeFileName("a:b*c"));
        assertTrue(new File(dir, "Ruta.gpx").createNewFile());
        assertEquals("Ruta (2).gpx", TrackRecorder.freeFile(dir, "Ruta").getName());
    }
}
