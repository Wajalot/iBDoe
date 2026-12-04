package io.opennoodoe.app;

import static org.junit.Assert.*;
import org.junit.Test;

public class GpxRouteTest {
    private static final String GPX = "<?xml version=\"1.0\"?><gpx creator=\"MyRouteApp\"><metadata><name>Meta</name></metadata>"
            + "<rte><name>Sierra &amp; Silencio</name>"
            + "<rtept lat=\"40.2000\" lon=\"-0.9000\"><name>La Puebla de Valverde</name></rtept>"
            + "<rtept lat=\"40.2100\" lon=\"-0.9000\"><name>Puerto de San Rafael (1564m)</name></rtept>"
            + "<rtept lat=\"40.2200\" lon=\"-0.9000\"/></rte>"
            + "<wpt lon=\"-0.9001\" lat=\"40.2150\"><name>Mirador &#233;pico</name></wpt>"
            + "<trk><name>Sierra &amp; Silencio</name><trkseg>"
            + "<trkpt lat=\"40.2000\" lon=\"-0.9000\"><ele>1000</ele></trkpt>"
            + "<trkpt lat=\"40.2000\" lon=\"-0.9000\"></trkpt>"          // repeated: dropped
            + "<trkpt lon=\"-0.9000\" lat=\"40.2100\"></trkpt>"          // attributes the other way round
            + "</trkseg><trkseg><trkpt lat=\"40.2200\" lon=\"-0.9000\"/></trkseg></trk></gpx>";

    @Test public void readsTrackNamesAndPoints() {
        GpxRoute g = GpxRoute.parse(GPX);
        assertEquals("Sierra & Silencio", g.name);
        assertTrue(g.fromTrack);
        assertEquals(3, g.lat.length);
        assertEquals(2224, g.length(), 5); // 0.02 degrees of latitude
        assertEquals(3, g.named.size());
        assertEquals("Puerto de San Rafael (1564m)", g.named.get(1).name);
        assertEquals("Mirador épico", g.named.get(2).name);
        assertEquals(40.215, g.named.get(2).lat, 1e-9);
    }

    @Test public void onlyRoutePointsAreAllPlacesToPass() {
        GpxRoute g = GpxRoute.parse("<gpx><rte><rtept lat=\"40.0\" lon=\"-1.0\"/><rtept lat=\"40.1\" lon=\"-1.0\"/><rtept lat=\"40.2\" lon=\"-1.0\"/></rte></gpx>");
        assertFalse(g.fromTrack);
        assertEquals(3, g.viaSpots(1500).size());
    }

    @Test public void placesEveryOneAndAHalfKilometres() {
        GpxRoute g = GpxRoute.parse("<gpx><trk><trkseg><trkpt lat=\"40.0\" lon=\"-1.0\"/><trkpt lat=\"40.1\" lon=\"-1.0\"/></trkseg></trk></gpx>");
        java.util.List<Double> v = g.viaSpots(1500);
        assertEquals(0.0, v.get(0), 1e-9);
        assertEquals(g.length(), v.get(v.size() - 1), 1e-6);
        assertEquals(Math.round(g.length() / 1500) + 1, v.size());
    }

    @Test public void namesAreSaidWell() {
        assertEquals("Puerto de San Rafael, 1564 metros", GpxRoute.spoken("Puerto de San Rafael (1564m)"));
        assertEquals("Collado de la Gitana, 1914 metros", GpxRoute.spoken("Collado de la Gitana (1914 m)"));
        assertEquals("Ruta del Silencio", GpxRoute.spoken("Ruta del Silencio"));
    }

    @Test public void noLineIsAnError() {
        try { GpxRoute.parse("<gpx><wpt lat=\"40\" lon=\"-1\"><name>solo</name></wpt></gpx>"); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void outAndBackIsADesignedTurnBack() {
        // 1 km north, 400 m east into a dead end and back, then 1 km more north
        StringBuilder b = new StringBuilder("<gpx><trk><trkseg>");
        double la = 40.0, lo = -1.0;
        for (int i = 0; i <= 50; i++) b.append(String.format(java.util.Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"/>", la + i * 0.0002, lo));
        double top = la + 50 * 0.0002;
        for (int i = 1; i <= 20; i++) b.append(String.format(java.util.Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"/>", top, lo + i * 0.00024));
        for (int i = 19; i >= 0; i--) b.append(String.format(java.util.Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"/>", top, lo + i * 0.00024));
        for (int i = 1; i <= 50; i++) b.append(String.format(java.util.Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"/>", top + i * 0.0002, lo));
        GpxRoute g = GpxRoute.parse(b.append("</trkseg></trk></gpx>").toString());
        double tip = 1112 + 410; // the dead end
        assertTrue(GpxPlan.designTurnsBack(g, tip));
        assertFalse(GpxPlan.designTurnsBack(g, 300));
    }

    @Test public void mapFilesForABox() {
        assertEquals(java.util.Arrays.asList("W5_N40"), NoodoeService.segmentsFor(40.22, 40.84, -0.93, -0.48));
        assertEquals(java.util.Arrays.asList("W5_N35", "W5_N40"), NoodoeService.segmentsFor(39.5, 40.5, -3.7, -3.6));
        assertEquals(java.util.Arrays.asList("W5_N40", "E0_N40"), NoodoeService.segmentsFor(40.5, 40.6, -0.5, 0.3));
    }

    @Test public void aRideRecordedOneWayIsRiddenBack() {
        GpxRoute g = GpxRoute.parse("<gpx><trk><name>A a B</name><trkseg><trkpt lat=\"40.0\" lon=\"-1.0\"/><trkpt lat=\"40.1\" lon=\"-1.0\"/>"
                + "<trkpt lat=\"40.1\" lon=\"-0.9\"/></trkseg></trk><wpt lat=\"40.1\" lon=\"-1.0\"><name>Cruce</name></wpt></gpx>");
        GpxRoute r = g.reversed();
        assertEquals(g.length(), r.length(), 1e-6);
        assertEquals(40.1, r.lat[0], 1e-9);
        assertEquals(-0.9, r.lon[0], 1e-9);
        assertEquals(40.0, r.lat[r.lat.length - 1], 1e-9);
        assertEquals("A a B", r.name);
        assertEquals(1, r.named.size());
        assertTrue(r.fromTrack);
        // the corner comes after the first leg on the way back: 0.1 degrees of longitude at 40 N, about 8.5 km
        assertEquals(g.length() - g.cum[1], r.cum[1], 1);
    }
}
