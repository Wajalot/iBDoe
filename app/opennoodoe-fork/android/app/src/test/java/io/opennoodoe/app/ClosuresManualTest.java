package io.opennoodoe.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.junit.Test;

/**
 * Closed streets with the real engine and map (skipped unless IBDOE_SEGMENTS is set):
 * IBDOE_SEGMENTS=brouter/segments4 gradle testDebugUnitTest --tests '*ClosuresManualTest*' --no-daemon
 * The two closures of the city of Granada of 4-dic: avenida Don Bosco (total) and avenida de Dílar at its crossing with Don Bosco
 * (closed towards the south, "hacia PTS").
 */
public class ClosuresManualTest {
    static final double[] DON_BOSCO = {37.159444353004595, -3.59810869321308};
    static final double[] DILAR = {37.159579672105295, -3.5997912299625257};

    private static LiveRouter router() throws Exception {
        String seg = System.getenv("IBDOE_SEGMENTS");
        assumeTrue(seg != null);
        File profiles = Files.createTempDirectory("profiles").toFile();
        String raw = "src/main/res/raw/";
        Files.copy(Paths.get(raw + "bro_moto.brf"), new File(profiles, "moto.brf").toPath());
        Files.copy(Paths.get(raw + "bro_moto_nohw.brf"), new File(profiles, "moto-nohw.brf").toPath());
        Files.copy(Paths.get(raw + "bro_lookups.dat"), new File(profiles, "lookups.dat").toPath());
        return new LiveRouter(profiles, new File(seg), true);
    }

    private static double nearestMetres(NavMap.Route r, double[] ll, double oLat, double oLon) {
        double pe = (ll[1] - oLon) * NavMap.M_PER_DEG_LON, pn = (ll[0] - oLat) * NavMap.M_PER_DEG_LAT;
        return r.project(pe, pn, 0)[1];
    }

    private static LiveRouter.Result show(String what, LiveRouter router, double[] from, double[] to, double[] closure) {
        LiveRouter.Result r = router.route(from, to, null, from[0], from[1]);
        if (r.error != null) { System.out.println(what + ": ERROR " + r.error); return r; }
        System.out.printf(Locale.US, "%s: %.0f m, %d ms, passes %.0f m from the closure%s%n", what, r.route.total, r.ms, nearestMetres(r.route, closure, from[0], from[1]),
                r.closures == null ? "" : " | " + r.closures);
        return r;
    }

    @Test public void aCityClosureIsAvoidedAndAOneWayOneOnlyThatWay() throws Exception {
        LiveRouter router = router();
        double keep = NavMap.M_PER_DEG_LON;
        NavMap.M_PER_DEG_LON = 111_320 * Math.cos(Math.toRadians(37.16));
        try {
            check(router);
        } finally {
            NavMap.M_PER_DEG_LON = keep; // other tests use the one of Granada
        }
    }

    private void check(LiveRouter router) {
        // Don Bosco is an avenue with two carriageways, each one way: eastwards the southern one (where the point of the city is), westwards the
        // northern one, 16 m away
        double[] west = {37.16073, -3.60455}, east = {37.15901, -3.59547}, eastN = {37.15914, -3.59545}, westN = {37.16090, -3.60439};
        Closures.Closure bosco = new Closures.Closure("gr6579-0", DON_BOSCO[0], DON_BOSCO[1], -1, "Corte de tráfico en avenida Don Bosco", 0, 0, Closures.GRANADA, true, "total");
        LiveRouter.Result open = null;
        for (double[][] way : new double[][][]{{west, east}, {eastN, westN}}) {
            router.withClosures(null);
            LiveRouter.Result o = show("Don Bosco open", router, way[0], way[1], DON_BOSCO);
            assertTrue("without the closure the route goes along Don Bosco", nearestMetres(o.route, DON_BOSCO, way[0][0], way[0][1]) < Closures.NEAR);
            router.withClosures(Collections.singletonList(bosco));
            LiveRouter.Result closed = show("Don Bosco closed", router, way[0], way[1], DON_BOSCO);
            assertNull(closed.error);
            assertTrue("with the closure the route goes around it", nearestMetres(closed.route, DON_BOSCO, way[0][0], way[0][1]) > Closures.RADIUS);
            if (open == null) open = o;
        }
        // a closure the city only warns about is not avoided
        router.withClosures(Collections.singletonList(new Closures.Closure("gr1-0", DON_BOSCO[0], DON_BOSCO[1], -1, "x", 0, 0, Closures.GRANADA, false, "parcial")));
        assertEquals(open.route.total, show("Don Bosco partial", router, west, east, DON_BOSCO).route.total, 1);

        // Dílar, closed towards the south only: north to south avoids it, south to north goes through
        double[] north = {37.16250, -3.59900}, south = {37.15600, -3.60040};
        router.withClosures(null);
        LiveRouter.Result down = show("Dílar southwards open", router, north, south, DILAR);
        assertTrue(nearestMetres(down.route, DILAR, north[0], north[1]) < Closures.NEAR);
        List<Closures.Closure> dilar = new ArrayList<>();
        dilar.add(new Closures.Closure("m1", DILAR[0], DILAR[1], 180, "Avenida de Dílar", 0, 0, Closures.MANUAL, true));
        router.withClosures(dilar);
        LiveRouter.Result downClosed = show("Dílar southwards closed", router, north, south, DILAR);
        assertNull(downClosed.error);
        assertTrue("southwards it goes around", nearestMetres(downClosed.route, DILAR, north[0], north[1]) > Closures.RADIUS);
        LiveRouter.Result up = show("Dílar northwards (open way)", router, south, north, DILAR);
        assertTrue("northwards it still goes along Dílar", nearestMetres(up.route, DILAR, south[0], south[1]) < Closures.NEAR);

        // the destination behind a closure: a route through it is better than none
        router.withClosures(Collections.singletonList(bosco));
        LiveRouter.Result there = show("to Don Bosco itself", router, west, new double[]{37.15942, -3.59770}, DON_BOSCO);
        assertNull(there.error);
    }
}
