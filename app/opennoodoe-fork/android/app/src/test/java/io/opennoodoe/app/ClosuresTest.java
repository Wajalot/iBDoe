package io.opennoodoe.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class ClosuresTest {
    private static final double LAT = 37.16, LON = -3.60;

    /** A straight route from (e0, n0) to (e1, n1) metres around LAT/LON. */
    private static NavMap.Route line(double e0, double n0, double e1, double n1) {
        String gpx = String.format(java.util.Locale.US, "<trkpt lat=\"%.8f\" lon=\"%.8f\"></trkpt><trkpt lat=\"%.8f\" lon=\"%.8f\"></trkpt>",
                LAT + n0 / NavMap.M_PER_DEG_LAT, LON + e0 / NavMap.M_PER_DEG_LON, LAT + n1 / NavMap.M_PER_DEG_LAT, LON + e1 / NavMap.M_PER_DEG_LON);
        return NavMap.Route.parseAt(gpx, LAT, LON);
    }

    private static Closures.Closure at(String id, double e, double n, double bearing, boolean avoid) {
        return new Closures.Closure(id, LAT + n / NavMap.M_PER_DEG_LAT, LON + e / NavMap.M_PER_DEG_LON, bearing, "Calle de prueba", 0, 0, Closures.MANUAL, avoid);
    }

    @Test public void closuresAreKeptAndReadBack() {
        List<Closures.Closure> l = new ArrayList<>();
        l.add(new Closures.Closure("m1", 37.1594444, -3.5981087, 182.5, "Avenida de\tDílar", 0, 1_800_000_000_000L, Closures.MANUAL, true));
        l.add(new Closures.Closure("gr6579-0", 37.159444, -3.598108, -1, "Corte de tráfico en avenida Don Bosco", 1_776_000_000_000L, 1_797_000_000_000L,
                Closures.GRANADA, true, "total"));
        List<Closures.Closure> back = Closures.parse(Closures.format(l) + "a damaged line\n");
        assertEquals(2, back.size());
        Closures.Closure a = back.get(0), b = back.get(1);
        assertEquals("m1", a.id);
        assertEquals(182.5, a.bearing, 1e-9);
        assertEquals("Avenida de Dílar", a.name); // a tab in a name does not break the file
        assertEquals("", a.kind);
        assertTrue(a.oneWay());
        assertEquals(1_800_000_000_000L, a.until);
        assertFalse(b.oneWay());
        assertEquals("total", b.kind);
        assertEquals(Closures.GRANADA, b.source);
        assertEquals(37.159444, b.lat, 1e-7);
    }

    @Test public void onlyTheClosuresInForceCount() {
        Closures.Closure soon = new Closures.Closure("a", LAT, LON, -1, "", 2000, 0, Closures.MANUAL, true);
        Closures.Closure over = new Closures.Closure("b", LAT, LON, -1, "", 0, 1000, Closures.MANUAL, true);
        Closures.Closure always = new Closures.Closure("c", LAT, LON, -1, "", 0, 0, Closures.MANUAL, true);
        List<Closures.Closure> now = Closures.active(Arrays.asList(soon, over, always), 1500);
        assertEquals(1, now.size());
        assertSame(always, now.get(0));
        assertTrue(soon.activeAt(2000));
        assertFalse(over.activeAt(1000));
    }

    @Test public void bothWaysAreNoGoAreasOneWayOnlyWhenRiddenThatWay() {
        Closures.Closure both = at("both", 0, 100, -1, true), north = at("north", 0, 200, 0, true), warn = at("warn", 0, 300, -1, false);
        List<Closures.Closure> l = Arrays.asList(both, north, warn);
        double[][] g = Closures.nogos(l);
        assertEquals(1, g.length); // only the one closed both ways (and to avoid)
        assertEquals(Closures.RADIUS, g[0][2], 0);
        NavMap.Route up = line(0, 0, 0, 400), down = line(0, 400, 0, 0), across = line(-200, 200, 200, 200), aside = line(50, 0, 50, 400);
        assertEquals(Arrays.asList(north), Closures.crossedTheClosedWay(l, up, LAT, LON));
        assertTrue(Closures.crossedTheClosedWay(l, down, LAT, LON).isEmpty());   // the open way
        assertTrue(Closures.crossedTheClosedWay(l, across, LAT, LON).isEmpty()); // crossing it
        assertTrue(Closures.crossedTheClosedWay(l, aside, LAT, LON).isEmpty());  // a street 50 m away
        // what a route goes through from a point on: both ways always, one way only that way; never a warning-only one
        assertEquals(Arrays.asList(both, north), Closures.goneThrough(l, up, LAT, LON, 0, false));
        assertEquals(Arrays.asList(north), Closures.goneThrough(l, up, LAT, LON, 150, false)); // already past the first
        assertEquals(Arrays.asList(both), Closures.goneThrough(l, down, LAT, LON, 0, false));
    }

    @Test public void noGoAreasAtTheEndsAndPlacesToPassInsideAreLeftOut() {
        double[] from = {LAT, LON}, to = {LAT + 0.01, LON};
        double[][] g = {{LAT, LON + 0.0001, 20}, {LAT + 0.005, LON, 20}, {LAT + 0.01, LON, 20}};
        double[][] kept = Closures.withoutEnds(g, from, to);
        assertEquals(1, kept.length);
        assertEquals(LAT + 0.005, kept[0][0], 1e-12);
        List<double[]> pts = Arrays.asList(from, new double[]{LAT + 0.005, LON + 0.00005}, new double[]{LAT + 0.007, LON}, to);
        List<double[]> left = Closures.dropViasInside(pts, kept);
        assertEquals(3, left.size());
        assertSame(from, left.get(0));
        assertSame(to, left.get(2));
    }

    @Test public void theNearestClosureToAFinger() {
        Closures.Closure a = at("a", 0, 0, -1, true), b = at("b", 0, 40, -1, true);
        List<Closures.Closure> l = Arrays.asList(a, b);
        assertSame(b, Closures.nearest(l, LAT + 30 / NavMap.M_PER_DEG_LAT, LON, 25));
        assertNull(Closures.nearest(l, LAT + 20 / NavMap.M_PER_DEG_LAT, LON + 30 / NavMap.M_PER_DEG_LON, 25));
    }

    @Test public void directionsInWords() {
        assertEquals("hacia el norte", Closures.towards(359));
        assertEquals("hacia el sur", Closures.towards(182.5));
        assertEquals("hacia el noroeste", Closures.towards(-45));
    }
}
