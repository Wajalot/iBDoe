package io.opennoodoe.app;

import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Locale;
import org.junit.Test;

/**
 * Recalculates real routes on the PC with the engine of the app (skipped unless IBDOE_RECALC and IBDOE_SEGMENTS are set):
 * IBDOE_RECALC="destLat,destLon;lat,lon,heading,lead;..." IBDOE_SEGMENTS=brouter/segments4 gradle testDebugUnitTest --tests '*RecalcManualTest*' --no-daemon
 * (the positions come from a ride log: they stay out of the code).
 */
public class RecalcManualTest {
    @Test public void recalculateFromARide() throws Exception {
        String spec = System.getenv("IBDOE_RECALC"), seg = System.getenv("IBDOE_SEGMENTS");
        assumeTrue(spec != null && seg != null);
        File profiles = Files.createTempDirectory("profiles").toFile();
        String raw = "src/main/res/raw/";
        Files.copy(Paths.get(raw + "bro_moto.brf"), new File(profiles, "moto.brf").toPath());
        Files.copy(Paths.get(raw + "bro_moto_nohw.brf"), new File(profiles, "moto-nohw.brf").toPath());
        Files.copy(Paths.get(raw + "bro_lookups.dat"), new File(profiles, "lookups.dat").toPath());
        String[] parts = spec.split(";");
        String[] d = parts[0].split(",");
        double[] dest = {Double.parseDouble(d[0]), Double.parseDouble(d[1])};
        LiveRouter router = new LiveRouter(profiles, new File(seg), true);
        for (int i = 1; i < parts.length; i++) {
            String[] f = parts[i].split(",");
            double[] from = {Double.parseDouble(f[0]), Double.parseDouble(f[1])};
            double heading = Double.parseDouble(f[2]), lead = Double.parseDouble(f[3]);
            NavMap.M_PER_DEG_LON = 111_320 * Math.cos(Math.toRadians(from[0]));
            LiveRouter.Result r = router.routeAhead(from, heading, lead, dest, null, from[0], from[1]);
            if (r.error != null) { System.out.println("ERROR " + r.error); continue; }
            double[] a = r.route.pointAt(lead + 3), b = r.route.pointAt(lead + 25);
            double set = (Math.toDegrees(Math.atan2(b[0] - a[0], b[1] - a[1])) + 360) % 360;
            System.out.printf(Locale.US, "#%d heading %.0f lead %.0f: route %.0f m, %d ms, sets off at %.0f deg%s%n", i, heading, lead, r.route.total, r.ms, set,
                    r.note == null ? "" : " | " + r.note);
            for (int[] t : r.turns) System.out.printf(Locale.US, "    %5d m  %s%n", t[0], NavVoice.instruction(t[1], t[3]));
        }
    }
}
