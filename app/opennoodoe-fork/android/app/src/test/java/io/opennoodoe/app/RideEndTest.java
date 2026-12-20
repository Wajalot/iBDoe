package io.opennoodoe.app;

import static org.junit.Assert.*;
import org.junit.Test;

public class RideEndTest {
    private static final long MIN = 60_000;

    @Test public void theBikeGoneFifteenMinutesEndsTheRideWhereItWasLost() {
        RideEnd r = new RideEnd();
        r.bike(true, 0);
        r.speed(15, 10 * MIN);           // riding
        r.speed(0, 11 * MIN);            // parked
        r.bike(false, 12 * MIN);         // key off
        r.bike(false, 20 * MIN);         // still gone: the moment it was lost stays
        assertEquals(12 * MIN, r.endedAt());
        assertEquals(27 * MIN, r.stopAt());
        assertFalse(r.over(27 * MIN - 1));
        assertTrue(r.over(27 * MIN));
    }

    @Test public void aRecordingWithoutTheBikeIsNeverStoppedHere() {
        RideEnd r = new RideEnd();
        r.speed(20, 0);
        r.bike(false, 0);
        r.bike(false, 120 * MIN);
        assertFalse(r.bikeSeen());
        assertEquals(-1, r.stopAt());
        assertFalse(r.over(500 * MIN));
    }

    @Test public void theBikeBackInTimeKeepsTheRecordingGoing() {
        RideEnd r = new RideEnd();
        r.bike(true, 0);
        r.bike(false, 5 * MIN);
        r.bike(true, 15 * MIN);          // a coffee stop: the key on again
        assertEquals(-1, r.stopAt());
        assertFalse(r.over(25 * MIN));
        r.bike(false, 40 * MIN);
        assertEquals(55 * MIN, r.stopAt());
    }

    @Test public void aBluetoothCutWhileRidingDoesNotEndTheRide() {
        RideEnd r = new RideEnd();
        r.bike(true, 0);
        r.bike(false, 10 * MIN);         // the link drops, the ride goes on
        for (long m = 10; m <= 40; m++) r.speed(25, m * MIN);
        assertFalse(r.over(40 * MIN));
        r.speed(1.3f, 41 * MIN);         // walking: does not count as riding
        assertEquals(40 * MIN, r.endedAt());
        assertTrue(r.over(55 * MIN));
    }
}
