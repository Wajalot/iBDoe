package io.opennoodoe.app;

import java.util.Calendar;
import java.util.Locale;

/**
 * The arrival time of a navigation, steady enough to be read on the display.
 *
 * <p>Worked out from the speed of the last minute and a half or so (an average that includes the stops), starting from the same
 * 11 m/s as the first estimate of the route; the time shown only moves when the new estimate is a whole minute away from it. With
 * the speed of the moment (10-dic) a 3 km trip went from 8 to 17 minutes and back every second, and every change was a new picture
 * on the display.
 */
final class Eta {
    /** The average speed before there is any riding (m/s), as the first "unos N minutos" of the route. */
    static final double PRIOR = 11.0;
    /** How slowly the average follows the speed (s): a stop at a light changes it a little, a long jam a lot. */
    static final double TAU = 90.0;
    /** Never slower than this (m/s): a stop does not give an endless arrival. */
    static final double FLOOR = 3.0;
    /** The arrival shown changes only when the estimate moves this much (ms). */
    static final long STEP_MS = 60_000;

    private double average = PRIOR;
    private long shown = -1;

    /** One step of riding: the speed now (m/s, 0 stopped) over dt seconds. */
    void ride(double speed, double dt) {
        if (dt <= 0 || Double.isNaN(speed)) return;
        double a = 1 - Math.exp(-dt / TAU);
        average += a * (Math.max(0, speed) - average);
    }

    double averageSpeed() {
        return average;
    }

    /** The arrival (ms since the epoch) for what is left of the route, at the time now. */
    long arrival(double remainingMetres, long nowMs) {
        long estimate = nowMs + Math.round(Math.max(0, remainingMetres) / Math.max(FLOOR, average) * 1000);
        if (shown < 0 || Math.abs(estimate - shown) >= STEP_MS) shown = estimate;
        return shown;
    }

    /** Minutes left to the arrival shown; at least 1 while there is something left. */
    int minutes(double remainingMetres, long nowMs) {
        long at = arrival(remainingMetres, nowMs);
        int m = (int) Math.ceil((at - nowMs) / 60_000.0);
        return remainingMetres > 0 ? Math.max(1, m) : Math.max(0, m);
    }

    /** The arrival shown as "HH:MM". */
    String clock(double remainingMetres, long nowMs) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(arrival(remainingMetres, nowMs));
        return String.format(Locale.US, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }
}
