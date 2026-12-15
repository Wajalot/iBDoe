package io.opennoodoe.app;

/**
 * Page 1 of the display while riding (the stock firmware only allows page 1 on the move). Decided on 5-dic:
 * far from the next manoeuvre the trip (remaining distance, arrival, minutes: "D"); from 500 m a small heading-up map
 * ("B") that zooms in in three steps, so the turn is in the picture from the moment the map appears.
 * The picture goes in the "junction" field (@7, 265 x 265 PNG: the only size the display draws, 8-dic). lite41 (8-dic): the
 * roundabout with its exit from 100 m before it, thin street strips, and what is left of the trip as the number on the left.
 */
final class Page1 {
    private Page1() {}

    static final int TRIP = 0, MAP_FAR = 1, MAP_MID = 2, MAP_NEAR = 3, ROUNDABOUT = 4;
    static final String[] NAMES = {"viaje", "mapa lejos", "mapa medio", "mapa cerca", "rotonda"};

    /** 8-dic: the roundabout with its exit number from this many metres before it until out of it. */
    static final double ROUNDABOUT_FROM = 100;

    /** Distance to the next manoeuvre where each step starts (metres). */
    static final double TRIP_ABOVE = 500, MID_BELOW = 200, NEAR_BELOW = 100;

    /** Side of the picture for the display (the stock junction picture). */
    static final int SIZE = 265;
    /** The rider sits low in the map: this share of the height is in front of the rider. */
    static final float RIDER_Y = 0.78f;
    /** Pixels in front of the rider where the turn should still show with the street it leads into. */
    static final double TURN_PX = 160;

    /**
     * Metres per pixel of each map step: the turn at the start of the step is TURN_PX ahead of the rider
     * (500 m / 160 px, 200 m / 160 px, 100 m / 160 px). Index = mode.
     */
    static final double[] MPP = {0, TRIP_ABOVE / TURN_PX, MID_BELOW / TURN_PX, NEAR_BELOW / TURN_PX};

    /** Going back to a farther step needs the distance to pass the limit by this much (GPS noise around a limit). */
    static final double HYSTERESIS = 25;
    /** After passing a manoeuvre the map stays as it was for these metres, to see the exit taken. */
    static final double KEEP_AFTER_TURN = 40;

    /** The step for a distance to the next manoeuvre, without memory. */
    static int plain(double toTurn) {
        if (toTurn > TRIP_ABOVE) return TRIP;
        if (toTurn > MID_BELOW) return MAP_FAR;
        if (toTurn > NEAR_BELOW) return MAP_MID;
        return MAP_NEAR;
    }

    /**
     * The step to show now.
     * @param toTurn    metres to the next manoeuvre (or to the destination)
     * @param sinceTurn metres since the previous manoeuvre (a big number when there is none)
     * @param prev      the step shown last time (-1: none yet)
     * @param sameTurn  the next manoeuvre is the same one as last time (false after passing one or with a new route)
     */
    /**
     * What is left of the trip on the trip card ("QUEDAN"): under 1 km in hundreds of metres, under 10 km in tenths of a kilometre,
     * then in whole kilometres (so the card is not sent again for every few metres). 15-dic: it was the number on the left of the
     * display ("blocks", @4), but the display only draws that number near a turn (for it, the streets to cross before the turn) and
     * a dash farther away; now that field always goes with 0 (a dash), as the official app when it does not know the streets.
     */
    static String leftText(double remainingMetres) {
        double m = Math.max(0, remainingMetres);
        if (m < 950) return Math.round(m / 100.0) * 100 + " m";
        if (m < 9950) { long tenths = Math.round(m / 100.0); return tenths / 10 + "," + tenths % 10 + " km"; }
        return Math.round(m / 1000.0) + " km";
    }

    /**
     * The roundabout to draw now, as an index into turns ({metres, near icon, far icon, exit}), or -1: the next manoeuvre when it is a
     * roundabout ROUNDABOUT_FROM metres away or less, or the last one while still going round it (to where the route leaves the ring
     * when known, otherwise about 30 m plus 25 m an exit).
     * @param next index of the next manoeuvre (turns.length at the end)
     * @param s    metres along the route
     * @param ringOut where the route leaves the ring of turn `next - 1` (metres), or NaN if not known
     */
    static int roundabout(int[][] turns, int next, double s, double ringOut) {
        if (next > 0 && next - 1 < turns.length) {
            int[] last = turns[next - 1];
            double keep = Double.isNaN(ringOut) ? last[0] + 30 + 25 * Math.max(1, last[3]) : ringOut + 10;
            if (last[3] > 0 && s <= keep) return next - 1;
        }
        if (next < turns.length && turns[next][3] > 0 && turns[next][0] - s <= ROUNDABOUT_FROM) return next;
        return -1;
    }

    /** A manoeuvre in a few words for the strips and the trip card: "a la derecha", "rotonda, 2ª salida", "destino"... */
    static String shortText(int icon, int exit) {
        int[] sh = NavMap.shape(icon);
        switch (sh[0]) {
            case 1: case 2: return "cambio de sentido";
            case 3: return exit > 0 ? "rotonda, " + exit + "ª salida" : "rotonda";
            case 4: return "destino";
            default:
                int a = sh[1], abs = Math.abs(a);
                String side = a < 0 ? "izquierda" : "derecha";
                if (abs <= 10) return "recto";
                if (abs <= 25) return "mantente a la " + side;
                if (abs <= 45) return "ligeramente a la " + side;
                if (abs <= 100) return "a la " + side;
                return "bruscamente a la " + side;
        }
    }

    /** The text with its first letter in capitals. */
    static String capital(String t) {
        return t == null || t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    static int mode(double toTurn, double sinceTurn, int prev, boolean sameTurn) {
        int m = plain(toTurn);
        if (prev < 0 || prev == ROUNDABOUT) return m;
        // just past a manoeuvre: keep the map a little longer (the next one may be far away)
        if (sinceTurn < KEEP_AFTER_TURN && prev >= MAP_FAR) return Math.max(m, prev);
        if (!sameTurn || m >= prev) return m;          // closer: at once
        return Math.min(prev, plain(toTurn - HYSTERESIS)); // farther: only past the limit + HYSTERESIS
    }
}
