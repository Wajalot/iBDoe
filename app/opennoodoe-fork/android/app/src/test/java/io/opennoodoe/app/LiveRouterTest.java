package io.opennoodoe.app;

import static org.junit.Assert.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class LiveRouterTest {
    private static String gpx() throws Exception {
        try (InputStream in = LiveRouterTest.class.getResourceAsStream("/route_pc.gpx")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void turnsOfBRouterGpxMatchTheSimulationRoute() throws Exception {
        String g = gpx();
        NavMap.Route r = NavMap.Route.parseAt(g, NoodoeService.ORIGIN_LAT, NoodoeService.ORIGIN_LON);
        int[][] t = LiveRouter.turnsOf(g, r);
        // route made on the PC: TL, TR, TR, RNDB4, RNDB1, TR, TL
        assertEquals(7, t.length);
        assertEquals(27, t[3][1]);
        assertEquals(4, t[3][3]);
        assertEquals(1, t[4][3]);
        assertEquals(24, t[1][1]);
        assertEquals(22, t[6][1]);
        for (int i = 1; i < t.length; i++) assertTrue(t[i][0] >= t[i - 1][0]);
        assertTrue(t[6][0] < r.total);
    }

    @Test public void iconCodes() {
        assertArrayEquals(new int[]{27, 27, 5}, LiveRouter.iconsFor("RNDB5"));
        assertNull(LiveRouter.iconsFor("C"));
        assertNull(LiveRouter.iconsFor("RNLB2"));
        assertArrayEquals(new int[]{24, 23, 0}, LiveRouter.iconsFor("TR"));
    }

    @Test public void shiftTurnsMovesEveryManoeuvre() {
        int[][] t = LiveRouter.shiftTurns(new int[][]{{100, 24, 23, 0}, {300, 27, 27, 2}}, 40);
        assertEquals(140, t[0][0]);
        assertEquals(340, t[1][0]);
        assertEquals(2, t[1][3]);
    }

    @Test public void motorwayExitsAreAnnounced() {
        assertArrayEquals(new int[]{17, 17, 0}, LiveRouter.iconsFor("EL"));
        assertArrayEquals(new int[]{19, 19, 0}, LiveRouter.iconsFor("ER"));
        assertArrayEquals(new int[]{40, 40, 0}, LiveRouter.iconsFor("TLU"));
    }

    @Test public void theStubMovesTheTurnsByEverythingAddedInFront() {
        // route 1 km to the north starting 20 m east of where the stub ends: the join adds about 20 m more than the stub itself
        String gpxRoute = String.format(java.util.Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt><trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt>",
                37.2005, -3.6000 + 20 / NavMap.M_PER_DEG_LON, 37.2095, -3.6000 + 20 / NavMap.M_PER_DEG_LON);
        LiveRouter.Result r = new LiveRouter.Result();
        r.route = NavMap.Route.parseAt(gpxRoute, NoodoeService.ORIGIN_LAT, NoodoeService.ORIGIN_LON);
        r.turns = new int[][]{{500, 24, 23, 0}};
        String gpxStub = String.format(java.util.Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt><trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt>",
                37.2000, -3.6000, 37.2005, -3.6000);
        NavMap.Route stub = NavMap.Route.parseAt(gpxStub, NoodoeService.ORIGIN_LAT, NoodoeService.ORIGIN_LON);
        double before = r.route.total;
        LiveRouter.prependStub(r, stub);
        double added = r.route.total - before;
        assertTrue("stub plus join, got " + added, added > stub.total + 15 && added < stub.total + 25);
        assertEquals(500 + Math.round(added), r.turns[0][0]);
    }

    /** A route from local metres {east, north} around the origin. */
    private static NavMap.Route routeOf(double[][] en) {
        StringBuilder g = new StringBuilder();
        for (double[] p : en) {
            g.append(String.format(java.util.Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt>",
                    NoodoeService.ORIGIN_LAT + p[1] / NavMap.M_PER_DEG_LAT, NoodoeService.ORIGIN_LON + p[0] / NavMap.M_PER_DEG_LON));
        }
        return NavMap.Route.parseAt(g.toString(), NoodoeService.ORIGIN_LAT, NoodoeService.ORIGIN_LON);
    }

    @Test public void twoSlightTurnsFiveMetresApartAreOneTurn() {
        // 4-dic: north 200 m, then 45 degrees right and 5 m later 45 degrees more: a plain right turn, said as "slight right" twice
        double c = Math.sqrt(0.5) * 5;
        NavMap.Route r = routeOf(new double[][]{{0, 0}, {0, 200}, {c, 200 + c}, {c + 5, 200 + c}, {c + 200, 200 + c}});
        int[][] t = LiveRouter.mergeCloseTurns(new int[][]{{200, 30, 30, 0}, {205, 30, 30, 0}, {400, 22, 21, 0}}, r);
        assertEquals(2, t.length);
        assertArrayEquals(new int[]{200, 24, 23, 0}, t[0]);
        assertArrayEquals(new int[]{400, 22, 21, 0}, t[1]);
        assertEquals("gira a la derecha", NavVoice.instruction(t[0][1], t[0][3]));
    }

    @Test public void turnsFurtherApartOrOnOtherSidesStayAsTheyAre() {
        NavMap.Route r = routeOf(new double[][]{{0, 0}, {0, 300}, {300, 300}});
        int[][] apart = {{100, 24, 23, 0}, {120, 30, 30, 0}};       // 20 m: two turns (right, and then slight right)
        assertArrayEquals(apart, LiveRouter.mergeCloseTurns(apart, r));
        int[][] sides = {{300, 24, 23, 0}, {305, 22, 21, 0}};       // right and left: a jog, not one turn
        assertArrayEquals(sides, LiveRouter.mergeCloseTurns(sides, r));
        int[][] round = {{100, 27, 27, 2}, {105, 30, 30, 0}};       // a roundabout is never joined
        assertArrayEquals(round, LiveRouter.mergeCloseTurns(round, r));
    }

    @Test public void aRouteThatSetsOffBackwardsIsSeen() {
        NavMap.Route north = routeOf(new double[][]{{0, 0}, {0, 300}});
        assertTrue(LiveRouter.startsBackwards(north, 180));   // riding south, the route goes north
        assertTrue(LiveRouter.startsBackwards(north, 208));
        assertFalse(LiveRouter.startsBackwards(north, 0));
        assertFalse(LiveRouter.startsBackwards(north, 90));   // a turn, not backwards
        assertFalse(LiveRouter.startsBackwards(routeOf(new double[][]{{0, 0}, {0, 20}}), 180)); // too short to tell
    }

    @Test public void aTurnRoundThatCannotBeAvoidedIsSaid() {
        int[][] t = LiveRouter.withTurnRound(new int[][]{{150, 24, 23, 0}}, 30);
        assertArrayEquals(new int[]{30, 40, 40, 0}, t[0]);
        assertArrayEquals(new int[]{150, 24, 23, 0}, t[1]);
        assertEquals("haz un cambio de sentido", NavVoice.instruction(40, 0));
        assertEquals(10, LiveRouter.nogoRadius(30), 0.01); // the no-go area never reaches the point the route starts from
        assertEquals(6, LiveRouter.nogoRadius(25), 1.6);
        assertEquals(20, LiveRouter.nogoRadius(80), 0.01);
        assertEquals(-30, LiveRouter.angleDiff(330, 0), 0.01);
        assertEquals(29 - 208 + 360 - 360, LiveRouter.angleDiff(29, 208), 0.01);
    }
}
