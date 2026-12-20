package io.opennoodoe.app;

/**
 * When a recording ("Grabar recorrido") is over although nobody pressed stop: the bike (its display or the OBD2 adapter) was
 * connected at some point of the recording, has been gone for 15 minutes, and in those 15 minutes the phone has not gone at riding
 * speed either (a Bluetooth cut while riding does not end the ride). Then the recording is kept up to the moment the ride ended.
 * A recording during which the bike never connected is never stopped here. Times are elapsedRealtime. Pure Java.
 */
final class RideEnd {
    static final long QUIET_MS = 15 * 60_000L;
    static final float RIDING_MPS = 4f; // 14.4 km/h: faster than walking

    private boolean seen;
    private long lostAt = -1, ridingAt = -1;

    /** The bike is (or is not) connected now. */
    synchronized void bike(boolean connected, long now) {
        if (connected) {
            seen = true;
            lostAt = -1;
        } else if (seen && lostAt < 0) {
            lostAt = now;
        }
    }

    /** A GPS speed (metres per second). */
    synchronized void speed(float mps, long now) {
        if (mps >= RIDING_MPS) ridingAt = now;
    }

    synchronized boolean bikeSeen() { return seen; }

    /** The moment the ride ended, as far as we know: the bike gone and the phone no longer going fast. -1 while it goes on. */
    synchronized long endedAt() {
        return lostAt < 0 ? -1 : Math.max(lostAt, ridingAt);
    }

    /** When the recording is to stop by itself; -1 while the bike is there (or was never seen). */
    synchronized long stopAt() {
        long e = endedAt();
        return e < 0 ? -1 : e + QUIET_MS;
    }

    synchronized boolean over(long now) {
        long s = stopAt();
        return s >= 0 && now >= s;
    }
}
