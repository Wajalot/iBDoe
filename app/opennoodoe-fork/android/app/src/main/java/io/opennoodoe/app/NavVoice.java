package io.opennoodoe.app;

/** Spoken turn-by-turn instructions (Spanish): what to say for an icon, and when (500 m, 150 m and 30 m before the manoeuvre). Pure Java. */
final class NavVoice {
    private NavVoice() {}

    static final int[] THRESHOLDS = {500, 150, 30};

    static String ordinalExit(int exit) {
        String[] o = {"", "primera", "segunda", "tercera", "cuarta", "quinta", "sexta", "séptima", "octava"};
        return exit >= 1 && exit < o.length ? o[exit] : exit + "ª";
    }

    /** Imperative instruction without the distance, e.g. "gira a la derecha". */
    static String instruction(int icon, int exit) {
        int[] sh = NavMap.shape(icon);
        switch (sh[0]) {
            case 1: case 2: return "haz un cambio de sentido";
            case 3: return exit > 0 ? "en la rotonda, toma la " + ordinalExit(exit) + " salida" : "entra en la rotonda";
            case 4: return "llegarás a tu destino";
            default:
                int a = sh[1], abs = Math.abs(a);
                String side = a < 0 ? "izquierda" : "derecha";
                if (abs <= 10) return "sigue recto";
                if (abs <= 25) return "mantente a la " + side;
                if (abs <= 45) return "gira ligeramente a la " + side;
                if (abs <= 100) return "gira a la " + side;
                return "gira bruscamente a la " + side;
        }
    }

    /** Full phrase for a threshold: "En 500 metros, gira a la derecha" / (30 m) "Gira a la derecha". */
    static String phrase(int icon, int exit, int threshold) {
        String inst = instruction(icon, exit);
        if (NavMap.shape(icon)[0] == 4) {
            return threshold <= 30 ? "Has llegado a tu destino" : "En " + threshold + " metros, " + inst;
        }
        if (threshold <= 30) return Character.toUpperCase(inst.charAt(0)) + inst.substring(1);
        return "En " + threshold + " metros, " + inst;
    }

    /** Same, adding up to two following manoeuvres: "..., y después gira a la derecha, y luego ...". Each follower is {icon, exit}. */
    static String phraseChain(int icon, int exit, int threshold, int[][] followers) {
        String base = phrase(icon, exit, threshold);
        String[] joins = {", y después ", ", y luego "};
        for (int i = 0; i < followers.length && i < joins.length; i++) {
            if (NavMap.shape(followers[i][0])[0] == 4) break;
            base += joins[i] + instruction(followers[i][0], followers[i][1]);
        }
        return base;
    }

    /** Same, adding the next manoeuvre when it comes right after: "..., y después gira a la derecha". */
    static String phraseWithNext(int icon, int exit, int threshold, int nextIcon, int nextExit) {
        String base = phrase(icon, exit, threshold);
        if (NavMap.shape(nextIcon)[0] == 4) return base;
        return base + ", y después " + instruction(nextIcon, nextExit);
    }

    /**
     * Threshold to announce now, or -1: the one the manoeuvre has just crossed (remaining <= T and still more than half of T),
     * not announced before. `announced` bit i = THRESHOLDS[i] already said for this manoeuvre.
     */
    static int pick(double remaining, int announced) {
        for (int i = THRESHOLDS.length - 1; i >= 0; i--) {
            int t = THRESHOLDS[i];
            if ((announced & (1 << i)) == 0 && remaining <= t && remaining > t * 0.5) return i;
        }
        return -1;
    }
}
