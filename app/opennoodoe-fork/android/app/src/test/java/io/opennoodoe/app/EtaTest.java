package io.opennoodoe.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class EtaTest {
    private static final long T0 = 1_700_000_000_000L;

    @Test
    public void beforeRidingItIsTheFirstEstimateOfTheRoute() {
        Eta eta = new Eta();
        assertEquals(NavMap.minutesLeft(3000, Eta.PRIOR), eta.minutes(3000, T0));
    }

    @Test
    public void theSpeedOfTheMomentDoesNotMakeItDance() {
        // 10-dic: in town the speed went from 1 to 9 m/s from one second to the next and the minutes from 8 to 17 and back
        Eta eta = new Eta();
        double[] speeds = {6, 1, 9, 3, 8, 2, 7, 4, 9, 1};
        double remaining = 6000;
        long now = T0;
        for (int s = 0; s < 300; s++, now += 1000) { // five minutes of that pace first: the average has learnt it
            double v = speeds[s % speeds.length];
            eta.ride(v, 1);
            remaining -= v;
        }
        int changes = 0;
        String last = eta.clock(remaining, now);
        for (int s = 0; s < 120; s++, now += 1000) {
            double v = speeds[s % speeds.length];
            eta.ride(v, 1);
            remaining -= v;
            String clock = eta.clock(remaining, now);
            if (!clock.equals(last)) changes++;
            last = clock;
        }
        assertTrue("arrival changed " + changes + " times in two minutes", changes <= 1);
    }

    @Test
    public void whileItLearnsTheRealPaceItOnlyMovesOneWay() {
        // the first estimate is 40 km/h; in town it is less, and the arrival goes later a minute at a time, never back and forth
        Eta eta = new Eta();
        double[] speeds = {6, 1, 9, 3, 8, 2, 7, 4, 9, 1};
        double remaining = 3000;
        long now = T0, last = eta.arrival(remaining, now);
        int changes = 0;
        for (int s = 0; s < 240 && remaining > 0; s++) {
            double v = speeds[s % speeds.length];
            eta.ride(v, 1);
            remaining -= v;
            now += 1000;
            long at = eta.arrival(remaining, now);
            if (at != last) {
                changes++;
                assertTrue("the arrival went earlier", at > last);
            }
            last = at;
        }
        assertTrue("arrival changed " + changes + " times in four minutes", changes <= 6);
    }

    @Test
    public void aLongStopPutsTheArrivalLater() {
        Eta eta = new Eta();
        long before = eta.arrival(3000, T0);
        for (int s = 1; s <= 300; s++) eta.ride(0, 1);
        long after = eta.arrival(3000, T0 + 300_000);
        assertTrue(after - before > 5 * 60_000); // 300 s stopped and slower from then on
        assertEquals(Eta.FLOOR, Math.max(Eta.FLOOR, eta.averageSpeed()), 1e-9);
    }

    @Test
    public void itFollowsTheRealPaceSlowly() {
        Eta eta = new Eta();
        for (int s = 0; s < 600; s++) eta.ride(6, 1); // ten minutes at 6 m/s
        assertEquals(6, eta.averageSpeed(), 0.1);
    }

    @Test
    public void atLeastAMinuteWhileThereIsRouteLeft() {
        Eta eta = new Eta();
        assertEquals(1, eta.minutes(5, T0));
        assertEquals(0, new Eta().minutes(0, T0));
    }
}
