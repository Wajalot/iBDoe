package io.opennoodoe.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Routes with and without toll roads and motorways, with the real engine and map (skipped unless both are set):
 * IBDOE_TOLLS="fromLat,fromLon;toLat,toLon[|fromLat,fromLon;toLat,toLon...]" IBDOE_SEGMENTS=brouter/segments4
 * gradle testNormalDebugUnitTest --tests '*TollsManualTest*' --no-daemon (the points stay out of the code).
 * "Evitar peajes" must leave out every toll road and still use the motorways without a toll.
 */
public class TollsManualTest {
    @Test public void avoidingTollsKeepsTheFreeMotorways() throws Exception {
        String spec = System.getenv("IBDOE_TOLLS"), seg = System.getenv("IBDOE_SEGMENTS");
        assumeTrue(spec != null && seg != null);
        File profiles = Files.createTempDirectory("profiles").toFile();
        String raw = "src/main/res/raw/";
        Files.copy(Paths.get(raw + "bro_moto.brf"), new File(profiles, "moto.brf").toPath());
        Files.copy(Paths.get(raw + "bro_lookups.dat"), new File(profiles, "lookups.dat").toPath());
        for (String pair : spec.split("\\|")) {
            String[] p = pair.split(";"), a = p[0].split(","), b = p[1].split(",");
            double[] from = {Double.parseDouble(a[0]), Double.parseDouble(a[1])}, to = {Double.parseDouble(b[0]), Double.parseDouble(b[1])};
            LiveRouter.Result plain = route(profiles, seg, from, to, false, false, "as it is");
            LiveRouter.Result noToll = route(profiles, seg, from, to, false, true, "no tolls");
            LiveRouter.Result noMotorway = route(profiles, seg, from, to, true, false, "no motorways");
            route(profiles, seg, from, to, true, true, "neither");
            assertEquals("no toll road when tolls are avoided", 0, noToll.tollMetres, 1);
            if (plain.tollMetres > 0) assertTrue("the free motorways are still used", noToll.motorwayMetres > 0 || plain.motorwayMetres == plain.tollMetres);
            assertTrue("fewer motorways when they are avoided", noMotorway.motorwayMetres <= plain.motorwayMetres);
        }
    }

    private static LiveRouter.Result route(File profiles, String seg, double[] from, double[] to, boolean noMotorways, boolean noTolls, String what) {
        LiveRouter.Result r = new LiveRouter(profiles, new File(seg), noMotorways, noTolls).route(from, to, null, from[0], from[1]);
        assertTrue(String.valueOf(r.error), r.error == null && r.route != null);
        System.out.printf("%-12s %6.1f km, %3d min, %5.1f km toll, %5.1f km motorway%n", what, r.metres / 1000.0, r.seconds / 60,
                r.tollMetres / 1000, r.motorwayMetres / 1000);
        return r;
    }
}
