package io.opennoodoe.app;

import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Plans a real GPX with BRouter on the PC (skipped unless IBDOE_GPX and IBDOE_SEGMENTS are set):
 * IBDOE_GPX=file.gpx IBDOE_SEGMENTS=brouter/segments4 gradle testDebugUnitTest --tests '*GpxPlanManualTest*' --no-daemon
 */
public class GpxPlanManualTest {
    @Test public void planARealGpx() throws Exception {
        String gpxPath = System.getenv("IBDOE_GPX"), seg = System.getenv("IBDOE_SEGMENTS");
        assumeTrue(gpxPath != null && seg != null);
        File profiles = Files.createTempDirectory("profiles").toFile();
        String raw = "src/main/res/raw/";
        Files.copy(Paths.get(raw + "bro_moto.brf"), new File(profiles, "moto.brf").toPath());
        Files.copy(Paths.get(raw + "bro_moto_nohw.brf"), new File(profiles, "moto-nohw.brf").toPath());
        Files.copy(Paths.get(raw + "bro_lookups.dat"), new File(profiles, "lookups.dat").toPath());
        GpxRoute g = GpxRoute.parse(new String(Files.readAllBytes(Paths.get(gpxPath)), "UTF-8"));
        System.out.printf("GPX '%s': %d points, %.1f km, track=%s, named=%d%n", g.name, g.lat.length, g.length() / 1000, g.fromTrack, g.named.size());
        double oLat = g.lat[0], oLon = g.lon[0];
        NavMap.M_PER_DEG_LON = 111_320 * Math.cos(Math.toRadians(oLat));
        LiveRouter router = new LiveRouter(profiles, new File(seg), false);
        GpxPlan p = GpxPlan.make(router, g, oLat, oLon, text -> System.out.println("  " + text));
        if (p.error != null) { System.out.println("ERROR " + p.error); return; }
        System.out.printf("PLAN passes=%d vias=%d route=%.1f km turns=%d off=%.0f m named-on-route=%d ms=%d%n",
                p.passes, p.vias, p.result.route.total / 1000, p.result.turns.length, p.offMetres, p.namedNames.size(), p.ms);
        int uturns = 0;
        for (int[] t : p.result.turns) if (t[1] == 40 || t[1] == 42) uturns++;
        System.out.println("U-turns left: " + uturns);
        for (int[] t : p.result.turns) {
            if (t[1] != 40 && t[1] != 42) continue;
            double[] q = p.result.route.pointAt(t[0]);
            double lat = oLat + q[1] / NavMap.M_PER_DEG_LAT, lon = oLon + q[0] / NavMap.M_PER_DEG_LON;
            // nearest point of the design and whether the design turns back there (within 100, 300, 1000 m)
            double best = 1e18, bestS = 0;
            for (double sd = 0; sd <= g.length(); sd += 20) { double[] ll = g.pointAt(sd); double d = GpxRoute.metres(ll[0], ll[1], lat, lon); if (d < best) { best = d; bestS = sd; } }
            System.out.printf("  U-turn at route %.1f km (%.5f,%.5f): design %.1f km at %.0f m; design turns back? %s%n", t[0] / 1000.0, lat, lon, bestS / 1000, best, GpxPlan.designTurnsBack(g, bestS));
        }
        for (int i = 0; i < p.namedNames.size(); i++) System.out.printf("  %6.1f km  %s%n", p.namedS.get(i) / 1000, GpxRoute.spoken(p.namedNames.get(i)));
        for (double[] b : GpxPlan.badStretches(g, p.result.route, oLat, oLon)) System.out.printf("  off the design: %.1f-%.1f km%n", b[0] / 1000, b[1] / 1000);
    }
}
