package io.opennoodoe.app;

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
}
