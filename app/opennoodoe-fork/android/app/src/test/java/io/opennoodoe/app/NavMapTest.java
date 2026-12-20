package io.opennoodoe.app;

import static org.junit.Assert.*;

import org.junit.Test;

public final class NavMapTest {
    // 100 m north, then 100 m east (approx., with the same metres-per-degree constants as the app)
    private NavMap.Route lShape() {
        double lat0 = 37.0, lon0 = -3.6;
        double dLat = 100 / NavMap.M_PER_DEG_LAT, dLon = 100 / NavMap.M_PER_DEG_LON;
        return new NavMap.Route(new double[]{lat0, lat0 + dLat, lat0 + dLat},
                new double[]{lon0, lon0, lon0 + dLon});
    }

    @Test public void lengthAndPoints() {
        NavMap.Route r = lShape();
        assertEquals(200, r.total, 0.01);
        double[] mid = r.pointAt(50);
        assertEquals(0, mid[0], 0.01);
        assertEquals(50, mid[1], 0.01);
        double[] corner = r.pointAt(150);
        assertEquals(50, corner[0], 0.01);
        assertEquals(100, corner[1], 0.01);
        assertEquals(200, r.pointAt(999)[0] + 100, 0.01); // clamped to the end (100 east)
    }

    @Test public void bearingFollowsTheRoute() {
        NavMap.Route r = lShape();
        assertEquals(0, NavMap.angleDiff(r.bearingAt(40), 0), 1);   // north
        assertEquals(0, NavMap.angleDiff(r.bearingAt(180), 90), 1); // east
    }

    @Test public void headingUpPutsTheRoadAheadAtTheTop() {
        NavMap.View v = new NavMap.View(0, 0, 90, 1.0); // looking east
        float[] ahead = v.toPx(100, 0);   // 100 m east = straight ahead
        assertEquals(NavMap.CENTER, ahead[0], 0.01);
        assertEquals(NavMap.CENTER - 100, ahead[1], 0.01);
        float[] right = v.toPx(0, -100);  // south is to the right when heading east
        assertEquals(NavMap.CENTER + 100, right[0], 0.01);
        assertEquals(NavMap.CENTER, right[1], 0.01);
    }

    @Test public void parsesGpxTrackPointsWithAnyAttributeOrder() {
        String gpx = "<trk><trkseg><trkpt lat=\"37.1\" lon=\"-3.6\"><ele>1</ele></trkpt>"
                + "<trkpt lon=\"-3.599\" lat=\"37.1005\"></trkpt></trkseg></trk><rtept lat=\"1\" lon=\"2\"></rtept>";
        NavMap.Route r = NavMap.Route.parse(gpx);
        assertEquals(2, r.e.length);
        assertTrue(r.total > 50 && r.total < 150);
    }

    @Test public void angleDifferenceWrapsAround() {
        assertEquals(20, NavMap.angleDiff(350, 10), 0.001);
        assertEquals(180, NavMap.angleDiff(0, 180), 0.001);
    }

    @Test public void distanceFormat() {
        assertEquals("0 m", NavMap.formatDistance(0));
        assertEquals("850 m", NavMap.formatDistance(847));
        assertEquals("990 m", NavMap.formatDistance(994));
        assertEquals("1,0 km", NavMap.formatDistance(1000));
        assertEquals("2,3 km", NavMap.formatDistance(2340));
        assertEquals("12 km", NavMap.formatDistance(12400));
    }

    @Test public void minutesLeftRoundsUpAndFloorsTheSpeed() {
        assertEquals(5, NavMap.minutesLeft(3000, 12));   // 250 s -> 5 min
        assertEquals(1, NavMap.minutesLeft(10, 12));
        assertEquals(17, NavMap.minutesLeft(3000, 0));   // stopped: floor of 3 m/s
    }

    @Test public void iconShapes() {
        assertArrayEquals(new int[]{0, 90}, NavMap.shape(24));
        assertArrayEquals(new int[]{0, -90}, NavMap.shape(22));
        assertArrayEquals(new int[]{0, 0}, NavMap.shape(35));
        assertEquals(3, NavMap.shape(27)[0]);   // roundabout
        assertEquals(1, NavMap.shape(41)[0]);   // U-turn left
        assertEquals(4, NavMap.shape(2)[0]);    // destination
        assertEquals(0, NavMap.shape(999)[0]);  // unknown: plain arrow
    }

    @Test public void parsesTheRoadFile() {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(8 + 3 + 8 + 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'R').put((byte) 'D').put((byte) 'S').put((byte) '1').putInt(1);
        b.put((byte) 2).putShort((short) 2).putInt(37_000_000).putInt(-3_600_000);
        b.putShort((short) 900).putShort((short) 1000); // +0.0009 deg lat, +0.001 deg lon
        NavMap.Roads r = NavMap.Roads.parse(b.array(), 37.0, -3.6);
        assertEquals(1, r.wayCount());
        assertEquals(2, r.cls[0]);
        assertEquals(2, r.e.length);
        assertEquals(0, r.e[0], 0.01);
        assertEquals(88.3, r.e[1], 0.05);
        assertEquals(100.08, r.n[1], 0.05);
    }

    @Test(expected = IllegalArgumentException.class) public void rejectsABadRoadFile() {
        NavMap.Roads.parse(new byte[]{1, 2, 3, 4, 0, 0, 0, 0}, 37, -3.6);
    }

    @Test public void parsesRoadNamesAndPlacesLabelsAlongTheRoad() {
        // one straight east-west road, 400 m long (0.00453 deg lon ~ 400 m), named, class 1
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(200).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'R').put((byte) 'D').put((byte) 'S').put((byte) '2').putInt(2);
        byte[] name = "Calle Mayor".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.put((byte) 1).putShort((short) 2).putInt(37_000_000).putInt(-3_602_000).putShort((short) 0).putShort((short) 4530);
        b.put((byte) name.length).put(name);
        b.put((byte) 2).putShort((short) 2).putInt(37_000_000).putInt(-3_602_000).putShort((short) 0).putShort((short) 100);
        b.put((byte) 0); // second way: no name
        byte[] data = java.util.Arrays.copyOf(b.array(), b.position());
        NavMap.Roads r = NavMap.Roads.parse(data, 37.0, -3.6);
        assertEquals("Calle Mayor", r.name[0]);
        assertEquals(null, r.name[1]);
        // view heading east (90 deg), centred on the road, 0.475 m/px: the road runs vertically on screen -> label rotated, upright
        NavMap.View v = new NavMap.View(0, 0, 90, 0.475);
        java.util.List<NavMap.Label> labels = NavMap.placeLabels(r, v, 10f);
        assertEquals(1, labels.size());
        assertEquals("Calle Mayor", labels.get(0).text);
        assertTrue(Math.abs(labels.get(0).angle) <= 90.0001);
    }

    @Test public void skipsNamesThatDoNotFitTheirStreet() {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(100).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'R').put((byte) 'D').put((byte) 'S').put((byte) '2').putInt(1);
        byte[] name = "Calle de un nombre larguisimo".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.put((byte) 2).putShort((short) 2).putInt(37_000_000).putInt(-3_600_000).putShort((short) 0).putShort((short) 200); // ~18 m
        b.put((byte) name.length).put(name);
        NavMap.Roads r = NavMap.Roads.parse(java.util.Arrays.copyOf(b.array(), b.position()), 37.0, -3.6);
        assertEquals(0, NavMap.placeLabels(r, new NavMap.View(0, 0, 0, 0.475), 10f).size());
    }

    @Test public void sliceKeepsTheOriginAndRestartsDistance() {
        NavMap.Route full = new NavMap.Route(new double[]{37.0, 37.001, 37.002}, new double[]{-3.6, -3.6, -3.6});
        NavMap.Route part = full.slice(50, 150);
        assertEquals(100, part.total, 0.5);
        assertEquals(full.pointAt(50)[1], part.pointAt(0)[1], 0.01);
        assertEquals(full.lat0, part.lat0, 0);
    }

    @Test public void lapTurnsAreShiftedAndInsideTheLap() {
        int[][] t = ReplayRoute.lapTurns();
        assertTrue(t.length >= 6);
        for (int[] x : t) assertTrue(x[0] > 0 && x[0] < ReplayRoute.LAP_TO - ReplayRoute.LAP_FROM);
        int[] first = ReplayRoute.nextFull(t, 1300, 0);
        assertEquals(110, first[0]); // the turn at 810 of the full route
    }

    @Test public void streetAtMatchesPositionAndHeading() {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(120).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'R').put((byte) 'D').put((byte) 'S').put((byte) '2').putInt(2);
        byte[] a = "Calle Norte".getBytes(java.nio.charset.StandardCharsets.UTF_8), c = "Calle Este".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        // north-south street through the origin, and an east-west one crossing it
        b.put((byte) 1).putShort((short) 2).putInt(36_999_000).putInt(-3_600_000).putShort((short) 2000).putShort((short) 0);
        b.put((byte) a.length).put(a);
        b.put((byte) 1).putShort((short) 2).putInt(37_000_000).putInt(-3_601_000).putShort((short) 0).putShort((short) 2000);
        b.put((byte) c.length).put(c);
        NavMap.Roads r = NavMap.Roads.parse(java.util.Arrays.copyOf(b.array(), b.position()), 37.0, -3.6);
        assertEquals("Calle Norte", r.streetAt(0, -40, 0));     // heading north, 40 m before the crossing
        assertEquals("Calle Este", r.streetAt(-40, 0, 90));      // heading east
        assertEquals("Calle Norte", r.streetAt(0, 40, 180));    // either way along the street
        assertEquals(null, r.streetAt(300, 300, 0));
    }

    @Test public void projectFindsTheNearestPointAhead() {
        NavMap.Route r = lShape();
        double[] on = r.project(0, 40, 0);
        assertEquals(40, on[0], 0.01);
        assertEquals(0, on[1], 0.01);
        double[] off = r.project(30, 60, 0); // 30 m east of the northbound leg
        assertEquals(60, off[0], 0.01);
        assertEquals(30, off[1], 0.01);
        // does not jump back behind fromS
        assertTrue(r.project(0, 10, 150)[0] >= 150);
    }

    /** A loop: 1 km north, 1 km east, back south and west, ending 40 m east of where it starts (4-dic: it started "arrived"). */
    private static NavMap.Route loop() {
        double lat0 = 37.0, lon0 = -3.6;
        double[] e = {0, 0, 1000, 1000, 40}, n = {0, 1000, 1000, 0, 0}, lat = new double[5], lon = new double[5];
        for (int i = 0; i < 5; i++) { lat[i] = lat0 + n[i] / NavMap.M_PER_DEG_LAT; lon[i] = lon0 + e[i] / NavMap.M_PER_DEG_LON; }
        return new NavMap.Route(lat, lon);
    }

    @Test public void aLoopIsFollowedFromItsStartNotFromItsEnd() {
        NavMap.Route r = loop();
        double[] here = {30, 10}; // 30 m from the first leg, 10 m from the last one
        assertTrue("the plain projection takes the end", r.project(here[0], here[1], 0)[0] > 3900);
        double[] ahead = r.projectAhead(here[0], here[1], 0, 300);
        assertEquals(10, ahead[0], 0.5);
        assertEquals(30, ahead[1], 0.5);
        assertFalse("at the start of a loop is not at its end", r.atTheEnd(0, here[0], here[1]));
        assertFalse(r.atTheEnd(10, here[0], here[1]));
        assertTrue("near its end along the route it is", r.atTheEnd(3940, here[0], here[1]));
        assertTrue(r.atTheEnd(r.total - 10, 50, 0));
        // further along, the window moves with the progress
        assertEquals(2500, r.projectAhead(1000, 500, 2400, 300)[0], 0.5);
    }

    @Test public void concatAndParseAtKeepOneOrigin() {
        NavMap.Route a = lShape();
        NavMap.Route b = a.slice(150, 200);
        NavMap.Route both = a.slice(0, 150).concat(b);
        assertEquals(200, both.total, 0.5);
        String gpx = "<gpx><trk><trkseg><trkpt lat=\"37.0009\" lon=\"-3.6\"></trkpt><trkpt lat=\"37.0018\" lon=\"-3.6\"></trkpt></trkseg></trk></gpx>";
        NavMap.Route moved = NavMap.Route.parseAt(gpx, 37.0, -3.6);
        assertEquals(0, moved.e[0], 0.01);
        assertEquals(0.0009 * NavMap.M_PER_DEG_LAT, moved.n[0], 0.5);
        assertEquals(100, moved.total, 1);
    }

    private static String read(String name) throws java.io.IOException {
        return new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("src/debug/res/raw/" + name)), java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test public void simScenarioLeavesTheRouteAndTheNewRouteStartsWhereItEnds() throws Exception {
        NavMap.Route base = NavMap.Route.parse(read("sim2_route.gpx"));
        NavMap.Route dev = NavMap.Route.parseAt(read("sim2_dev.gpx"), base.lat0, base.lon0);
        NavMap.Route re = NavMap.Route.parseAt(read("sim2_re.gpx"), base.lat0, base.lon0);
        NavMap.Route route = base.slice(SimScenario.START, base.total);
        NavMap.Route drive = base.slice(SimScenario.START, SimScenario.DEV_AT).concat(dev);
        // simulate the app's seconds at 12 m/s: the route is lost before REROUTE_AT, with at least two seconds left for "recalculating"
        double detected = -1;
        int off = 0;
        for (double d = 0; d <= drive.total; d += 12) {
            double[] q = drive.pointAt(d);
            off = route.project(q[0], q[1], 0)[1] > SimScenario.OFF_METERS ? off + 1 : 0;
            if (off >= SimScenario.OFF_TICKS) { detected = d; break; }
        }
        assertTrue("route never lost", detected > 0);
        assertTrue(detected + 24 <= SimScenario.REROUTE_AT);
        // the recalculated route starts where the rider is at that moment
        double[] at = drive.pointAt(SimScenario.REROUTE_AT);
        assertEquals(0, Math.hypot(re.e[0] - at[0], re.n[0] - at[1]), 3);
        // its turns are inside it, and the roundabout with exit 4 is in both routes
        for (int[] t : SimScenario.rerouteTurns()) assertTrue(t[0] < re.total);
        for (int[] t : SimScenario.routeTurns()) assertTrue(t[0] < route.total);
        boolean exit4 = false;
        for (int[] t : SimScenario.rerouteTurns()) exit4 |= t[3] == 4;
        assertTrue(exit4);
        assertEquals(6, SimScenario.armsFor(4));
    }

    @Test public void junctionPicturesFitTheDisplayLimit() {
        // PNGs of the page 1 junction field must stay under the 40,960 bytes the upload accepts; Android bitmaps are not available here, so only the arms rule is checked
        assertEquals(4, SimScenario.armsFor(2));
        assertEquals(7, SimScenario.armsFor(5));
    }
}
