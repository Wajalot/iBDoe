package io.opennoodoe.app;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

public final class RadarsTest {
    private static final double LAT0 = 37.0, LON0 = -3.6;

    private static double latN(double metres) { return LAT0 + metres / NavMap.M_PER_DEG_LAT; }

    private static double lonE(double metres) { return LON0 + metres / NavMap.M_PER_DEG_LON; }

    /** 2 km north, then 1 km east. */
    private static NavMap.Route route() {
        return new NavMap.Route(new double[]{LAT0, latN(2000), latN(2000)}, new double[]{LON0, LON0, lonE(1000)});
    }

    private static String line(String kind, double lat, double lon, double lat2, double lon2, int limit, String road) {
        return String.format(java.util.Locale.US, "%s\t%.6f\t%.6f\t%.6f\t%.6f\t%d\t%s\tdgt", kind, lat, lon, lat2, lon2, limit, road);
    }

    @Test public void readsTheListOfTheApk() {
        String tsv = "# comment\n" + line("F", latN(500), LON0, latN(500), LON0, 80, "A-44") + "\n" + line("T", 41.6, -0.9, 41.61, -0.95, 0, "Z-40")
                + "\nbroken\tline\n\n";
        List<Radars.Radar> l = Radars.parse(tsv);
        assertEquals(2, l.size());
        assertEquals(Radars.FIXED, l.get(0).kind);
        assertEquals(80, l.get(0).limit);
        assertEquals("A-44", l.get(0).road);
        assertEquals(Radars.SECTION, l.get(1).kind);
        assertEquals(0, l.get(1).limit);
    }

    @Test public void onlyTheCamerasOnTheRouteInTheirOrder() {
        String tsv = String.join("\n",
                line("F", latN(1200), LON0 + 3 / NavMap.M_PER_DEG_LON, latN(1200), LON0, 100, "on, 3 m off the line"),
                line("F", latN(500), lonE(50), latN(500), lonE(50), 80, "50 m off: the other road"),
                line("T", latN(800), LON0, latN(1500), LON0, 60, "section the right way"),
                line("T", latN(1500), LON0, latN(800), LON0, 60, "section the other way"),
                line("F", latN(2000), lonE(600), latN(2000), lonE(600), 50, "after the corner"),
                line("F", 40.0, -1.0, 40.0, -1.0, 120, "far away"));
        List<Radars.OnRoute> on = Radars.along(Radars.parse(tsv), route(), LAT0, LON0);
        assertEquals(3, on.size());
        assertEquals("section the right way", on.get(0).radar.road);
        assertEquals(800, on.get(0).s, 2);
        assertEquals(1500, on.get(0).end, 2);
        assertEquals("on, 3 m off the line", on.get(1).radar.road);
        assertEquals(1200, on.get(1).s, 2);
        assertEquals("after the corner", on.get(2).radar.road);
        assertEquals(2600, on.get(2).s, 2);
    }

    @Test public void whatTheVoiceSays() {
        Radars.Radar fixed = new Radars.Radar(Radars.FIXED, 0, 0, 0, 0, 80, "A-44");
        Radars.Radar section = new Radars.Radar(Radars.SECTION, 0, 0, 0, 0, 0, "A-92");
        assertEquals("Radar fijo a 500 metros. Límite 80.", Radars.spoken(fixed, 500));
        assertEquals("Tramo de velocidad media a un kilómetro.", Radars.spoken(section, 1000));
    }
}
