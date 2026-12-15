package io.opennoodoe.app;

/**
 * What the rider answered to the display's own question when the navigation opens («¿Desea iniciar la navegación? Sí / Ahora no /
 * Anular»), from the status of the NAV BEGIN reply and how long it took.
 *
 * Seen on the bike (FW 5.16): «Sí» = 0; «Anular» = 15 (3.6 s); «Ahora no» = 10 after 3.2 s (15-dic); nobody answering = 10 too, after
 * 9.0-10.6 s (4-dic, 10-dic), with the very same bytes: only the time tells «Ahora no» from no answer.
 */
final class BeginAnswer {
    static final int YES = 0, NO = 1, NONE = 2, OTHER = 3;

    /** Status 10: «Ahora no», or no answer in time. */
    static final int STATUS_NOT_NOW = 10;
    /** Status 15: «Anular». */
    static final int STATUS_CANCEL = 15;
    /** A status 10 sooner than this is the rider's «Ahora no» (seen at 3.2 s); later, nobody answered (seen at 9.0 s and more). */
    static final long NOT_NOW_WITHIN_MS = 6_000;

    private BeginAnswer() {}

    /**
     * @param status status of the reply (0 = OK), -1 = no reply at all
     * @param ms     how long the reply took
     */
    static int of(int status, long ms) {
        if (status == 0) return YES;
        if (status == STATUS_CANCEL) return NO;
        if (status == STATUS_NOT_NOW) return ms < NOT_NOW_WITHIN_MS ? NO : NONE;
        if (status == -1) return NONE;
        return OTHER;
    }

    static String name(int answer) {
        switch (answer) {
            case YES: return "yes";
            case NO: return "the rider said no";
            case NONE: return "no answer";
            default: return "refused by the display";
        }
    }
}
