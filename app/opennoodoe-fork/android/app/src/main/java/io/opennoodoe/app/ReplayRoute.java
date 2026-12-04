package io.opennoodoe.app;

/** Test route for the simulated navigation run (no GPS): a 3 km route in Granada, BRouter car-fast (its GPX and map frames are not in the public repository). */
final class ReplayRoute {
    private ReplayRoute() {}

    /*
     * Display icon ids, from the stock app's turn-symbol table (com.noodoe.map.model.AnnotationTurnSymbol):
     * 0 board ferry (the "ship"), 1/2 destination far/near, 3 enter bridge, 8 enter tunnel, 13/14 hard left far/near,
     * 15/16 hard right, 17/18 keep left, 19/20 keep right, 21/22 left, 23/24 right, 25 roundabout,
     * 26/27 roundabout left/right, 28/29 slight left, 30/31 slight right, 32/33 start point, 34/35 straight,
     * 40-43 U-turn, 59 enter roundabout, 60 out roundabout, 101..108 system (105 = route being calculated).
     * The stock app uses the "far" symbol when the manoeuvre is more than ~500 m away.
     */
    static final int ICON_STRAIGHT_FAR = 34, ICON_STRAIGHT_NEAR = 35;
    static final int FAR_METERS = 500;

    static final int TOTAL_METERS = 3079;
    /** {metres from the start where the manoeuvre is, near icon, far icon, roundabout exit (0 = none)}; BRouter codes in comments. */
    static final int[][] TURNS = {
        {32, 31, 30, 0},   // TSLR 33° slight right
        {61, 24, 23, 0},   // TR 78° right
        {810, 24, 23, 0},  // TR 69° right
        {1024, 31, 30, 0}, // TSLR 27° slight right
        {1061, 22, 21, 0}, // TL -85° left
        {1555, 27, 27, 2}, // RNDB2 roundabout (27 = counter-clockwise, right-hand traffic; 26 the other way), exit 2
        {1622, 31, 30, 0}, // TSLR 27° slight right
        {1646, 27, 27, 3}, // RNDB3 roundabout, exit 3
        {1913, 18, 17, 0}, // KL keep left
        {1934, 27, 27, 2}, // RNDB2 roundabout (27 = counter-clockwise, right-hand traffic; 26 the other way), exit 2
        {2850, 24, 23, 0}, // TR 69° right
    };

    /** Pre-rendered map frames res/raw/nav_frame_NN.jpg (north up, 480x480): {metres along the route, heading degrees}. */
    static final int[][] MAP_FRAMES = {{0, 283}, {25, 296}, {50, 312}, {75, 13}, {100, 13}, {125, 21}, {150, 22}, {175, 28}, {200, 29}, {225, 29}, {250, 29}, {275, 29}, {300, 34}, {325, 25}, {350, 20}, {375, 22}, {400, 27}, {425, 27}, {450, 35}, {475, 21}, {500, 21}, {525, 21}, {550, 23}, {575, 3}, {600, 21}};

    /**
     * Position of the route on frame 00 (zoom 17, centred on metre 0), every 10 m: {metres, x, y, heading}.
     * Computed on the PC with brouter/render_frames.py; all points lie inside the radius-210 circle.
     */
    static final int[][] TRACK_ON_FRAME0 = {{0, 240, 240, 283}, {10, 230, 238, 283}, {20, 220, 235, 285}, {30, 210, 231, 296}, {40, 205, 222, 329}, {50, 198, 214, 312}, {60, 189, 209, 294}, {70, 189, 200, 12}, {80, 192, 190, 13}, {90, 194, 179, 13}, {100, 196, 169, 13}, {110, 199, 159, 13}, {120, 202, 149, 20}, {130, 206, 139, 21}, {140, 210, 129, 22}, {150, 214, 120, 22}, {160, 218, 110, 28}, {170, 223, 101, 28}, {180, 228, 91, 28}, {190, 233, 82, 29}, {200, 238, 73, 29}, {210, 243, 64, 29}, {220, 248, 55, 29}, {230, 253, 45, 29}};

    /** Short test lap (29-nov): metres of the full route, ~110 s at 12 m/s, with 3 roundabouts, a slight right and a left. */
    static final int LAP_FROM = 700, LAP_TO = 2000;

    /** TURNS of the lap, shifted so the lap starts at 0. */
    static int[][] lapTurns() {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        for (int[] t : TURNS) {
            if (t[0] > LAP_FROM && t[0] < LAP_TO) out.add(new int[]{t[0] - LAP_FROM, t[1], t[2], t[3]});
        }
        return out.toArray(new int[0][]);
    }

    /** Next manoeuvre at or after {@code travelled} metres: {metres remaining, icon}; destination icon at the end. */
    static int[] next(int travelled) {
        for (int[] turn : TURNS) {
            if (turn[0] >= travelled) {
                int left = turn[0] - travelled;
                return new int[]{left, left > FAR_METERS ? turn[2] : turn[1]};
            }
        }
        int left = Math.max(0, TOTAL_METERS - travelled);
        return new int[]{left, left > FAR_METERS ? 1 : 2};
    }

    /** Like next(), with the roundabout exit and the index of the manoeuvre: {metres remaining, icon, exit, index}. */
    static int[] nextFull(int travelled) {
        return nextFull(TURNS, TOTAL_METERS, travelled);
    }

    /** Same for any list of turns and route length (the lap). */
    static int[] nextFull(int[][] turns, int total, int travelled) {
        for (int i = 0; i < turns.length; i++) {
            int[] turn = turns[i];
            if (turn[0] >= travelled) {
                int left = turn[0] - travelled;
                return new int[]{left, left > FAR_METERS ? turn[2] : turn[1], turn[3], i};
            }
        }
        int left = Math.max(0, total - travelled);
        return new int[]{left, left > FAR_METERS ? 1 : 2, 0, turns.length};
    }
}
