package io.opennoodoe.app;

import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import org.junit.Test;

/**
 * A route through a roundabout mapped as junction=circular, with the real engine and map (skipped unless both are set):
 * IBDOE_ROUNDABOUT="fromLat,fromLon;toLat,toLon" IBDOE_SEGMENTS=brouter/segments4 gradle testDebugUnitTest --tests '*RoundaboutsManualTest*' --no-daemon
 * (the points come from a ride: they stay out of the code). 4-dic: with only junction=roundabout in the profile, such roundabouts came
 * as "slight right, slight left, slight right" instead of "roundabout, exit N".
 */
public class RoundaboutsManualTest {
    @Test public void aCircularJunctionIsARoundaboutWithItsExit() throws Exception {
        String spec = System.getenv("IBDOE_ROUNDABOUT"), seg = System.getenv("IBDOE_SEGMENTS");
        assumeTrue(spec != null && seg != null);
        File profiles = Files.createTempDirectory("profiles").toFile();
        String raw = "src/main/res/raw/";
        Files.copy(Paths.get(raw + "bro_moto.brf"), new File(profiles, "moto.brf").toPath());
        Files.copy(Paths.get(raw + "bro_moto_nohw.brf"), new File(profiles, "moto-nohw.brf").toPath());
        Files.copy(Paths.get(raw + "bro_lookups.dat"), new File(profiles, "lookups.dat").toPath());
        String[] p = spec.split(";"), a = p[0].split(","), b = p[1].split(",");
        double[] from = {Double.parseDouble(a[0]), Double.parseDouble(a[1])}, to = {Double.parseDouble(b[0]), Double.parseDouble(b[1])};
        for (boolean noMotorways : new boolean[]{true, false}) {
            LiveRouter.Result r = new LiveRouter(profiles, new File(seg), noMotorways).route(from, to, null, from[0], from[1]);
            assertTrue(String.valueOf(r.error), r.error == null && r.route != null);
            boolean roundabout = false;
            StringBuilder turns = new StringBuilder();
            for (int[] t : r.turns) {
                turns.append(Arrays.toString(t)).append(' ');
                if (t[1] == 27 && t[3] > 0) roundabout = true;
            }
            System.out.printf("%s: %.0f m, turns (at, near icon, far icon, exit): %s%s%n", noMotorways ? "moto-nohw" : "moto", r.route.total, turns,
                    r.roundabouts == null ? "" : " / " + r.roundabouts);
            assertTrue("a roundabout with its exit", roundabout);
        }
    }
}
