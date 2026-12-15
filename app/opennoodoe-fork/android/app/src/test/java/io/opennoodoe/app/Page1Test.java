package io.opennoodoe.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class Page1Test {
    private static final double FAR_AWAY = 1e9;

    @Test
    public void stepsWhileApproachingTheTurn() {
        int prev = -1;
        int[] seen = new int[4];
        for (int d = 900; d >= 0; d -= 5) {
            int m = Page1.mode(d, FAR_AWAY, prev, true);
            assertTrue("never goes back while approaching", prev < 0 || m >= prev);
            seen[m]++;
            prev = m;
        }
        for (int m = 0; m < 4; m++) assertTrue("step " + Page1.NAMES[m] + " shown", seen[m] > 0);
        assertEquals(Page1.TRIP, Page1.mode(501, FAR_AWAY, -1, true));
        assertEquals(Page1.MAP_FAR, Page1.mode(500, FAR_AWAY, -1, true));
        assertEquals(Page1.MAP_MID, Page1.mode(200, FAR_AWAY, -1, true));
        assertEquals(Page1.MAP_NEAR, Page1.mode(100, FAR_AWAY, -1, true));
    }

    @Test
    public void gpsNoiseAroundALimitDoesNotFlicker() {
        int m = Page1.mode(495, FAR_AWAY, Page1.TRIP, true);
        assertEquals(Page1.MAP_FAR, m);
        m = Page1.mode(510, FAR_AWAY, m, true); // the distance grew a little: GPS noise
        assertEquals(Page1.MAP_FAR, m);
        m = Page1.mode(530, FAR_AWAY, m, true); // clearly farther (a detour): back to the trip
        assertEquals(Page1.TRIP, m);
        assertEquals(Page1.MAP_NEAR, Page1.mode(110, FAR_AWAY, Page1.MAP_NEAR, true));
        assertEquals(Page1.MAP_MID, Page1.mode(130, FAR_AWAY, Page1.MAP_NEAR, true));
    }

    @Test
    public void theMapStaysJustAfterTheTurnThenTheNextOneDecides() {
        // passed a turn; the next one is 800 m away
        assertEquals(Page1.MAP_NEAR, Page1.mode(800, 10, Page1.MAP_NEAR, false));
        assertEquals(Page1.TRIP, Page1.mode(760, 45, Page1.MAP_NEAR, true));
        // a new manoeuvre that is farther than the limit + margin is shown at once (no hysteresis across turns)
        assertEquals(Page1.TRIP, Page1.mode(510, FAR_AWAY, Page1.MAP_FAR, false));
    }

    @Test
    public void theTurnIsInThePictureFromTheStartOfEachStep() {
        double ahead = Page1.SIZE * Page1.RIDER_Y; // pixels in front of the rider
        double[] startsAt = {0, Page1.TRIP_ABOVE, Page1.MID_BELOW, Page1.NEAR_BELOW};
        for (int m = Page1.MAP_FAR; m <= Page1.MAP_NEAR; m++) {
            double px = startsAt[m] / Page1.MPP[m];
            assertTrue(Page1.NAMES[m] + ": the turn is " + px + " px ahead", px <= Page1.TURN_PX + 0.5);
            assertTrue("room for the street after the turn", ahead - px >= 40);
        }
        assertTrue("each step is closer", Page1.MPP[1] > Page1.MPP[2] && Page1.MPP[2] > Page1.MPP[3]);
    }

    @Test
    public void theTripCardSaysWhatIsLeftInRoundFigures() {
        assertEquals("0 m", Page1.leftText(0));
        assertEquals("0 m", Page1.leftText(-5));
        assertEquals("800 m", Page1.leftText(812));
        assertEquals("900 m", Page1.leftText(949));
        assertEquals("1,0 km", Page1.leftText(950)); // never "1000 m"
        assertEquals("3,1 km", Page1.leftText(3094));
        assertEquals("1,5 km", Page1.leftText(1450)); // halves go up, also where a double is just under
        assertEquals("9,9 km", Page1.leftText(9949));
        assertEquals("10 km", Page1.leftText(9950)); // never "10,0 km"
        assertEquals("324 km", Page1.leftText(324_200));
    }

    @Test
    public void theRoundaboutShowsFrom100mUntilOutOfIt() {
        int[][] turns = {{300, 24, 23, 0}, {1000, 27, 27, 2}, {1600, 22, 21, 0}};
        assertEquals(-1, Page1.roundabout(turns, 1, 850, Double.NaN));   // 150 m before: still the map
        assertEquals(1, Page1.roundabout(turns, 1, 900, Double.NaN));    // 100 m before
        assertEquals(1, Page1.roundabout(turns, 2, 1050, Double.NaN));   // going round: exit 2 = 30 + 50 m
        assertEquals(-1, Page1.roundabout(turns, 2, 1090, Double.NaN));  // out of it
        assertEquals(1, Page1.roundabout(turns, 2, 1100, 1095));        // the ring known: until 10 m past where the route leaves it
        assertEquals(-1, Page1.roundabout(turns, 2, 1110, 1095));
        assertEquals(-1, Page1.roundabout(turns, 1, 299, Double.NaN));   // a plain turn is not a roundabout
        assertEquals(-1, Page1.roundabout(turns, 3, 1700, Double.NaN));  // after the last turn
        // after the roundabout the steps start again from the distance to the next manoeuvre
        assertEquals(Page1.MAP_MID, Page1.mode(150, 60, Page1.ROUNDABOUT, false));
        assertEquals(Page1.TRIP, Page1.mode(800, 60, Page1.ROUNDABOUT, false));
    }

    @Test
    public void manoeuvresInAFewWords() {
        assertEquals("a la derecha", Page1.shortText(24, 0));
        assertEquals("ligeramente a la izquierda", Page1.shortText(28, 0));
        assertEquals("rotonda, 2ª salida", Page1.shortText(27, 2));
        assertEquals("cambio de sentido", Page1.shortText(40, 0));
        assertEquals("destino", Page1.shortText(2, 0));
        assertEquals("Mantente a la derecha", Page1.capital(Page1.shortText(19, 0)));
    }

    @Test
    public void theExitsOfTheRoundaboutDrawing() {
        assertArrayEquals(new double[]{90, 0, -90}, NavMap.roundaboutArms(2, Double.NaN), 0.01);  // not known: 90 degrees apart
        assertArrayEquals(new double[]{90, 0, -90}, NavMap.roundaboutArms(1, 90), 0.01);          // first exit to the right
        assertArrayEquals(new double[]{90, 0, -90}, NavMap.roundaboutArms(3, -90), 0.01);         // third, to the left
        double[] a = NavMap.roundaboutArms(1, 45);                                                // first exit half right
        assertEquals(45, a[0], 0.01);
        for (int i = 1; i < a.length; i++) assertTrue("in order round the ring", a[i] < a[i - 1] && a[i] > -180);
        double[] u = NavMap.roundaboutArms(4, 180);                // all the way round: drawn 20 degrees off the entry, not over it
        assertEquals(-160, u[3], 0.01);
    }
}
