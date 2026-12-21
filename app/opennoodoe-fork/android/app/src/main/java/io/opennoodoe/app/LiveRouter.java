package io.opennoodoe.app;

import btools.router.FormatGpx;
import btools.router.OsmNodeNamed;
import btools.router.OsmTrack;
import btools.router.RoutingContext;
import btools.router.RoutingEngine;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Route engine on the phone: BRouter 1.7.10 (MIT) in-process, with our motorbike profiles (car-fast tuned) and the same map segments (.rd5)
 * that the PC simulator used. Segments are NOT in the APK: they live in <external files>/brouter/segments4/ (pushed with adb).
 */
final class LiveRouter {
    /** What a route gives the navigation: the line, its turns {metres, near icon, far icon, exit} and the BRouter length. */
    static final class Result {
        NavMap.Route route;
        int[][] turns;
        int metres;
        /** BRouter's estimate of how long it takes, in seconds (0 = unknown): its profile knows road types and speed limits. */
        int seconds;
        long ms;
        String error;
        /** What routeAhead had to do about a route that started backwards (for the log), or null. */
        String note;
        /** What was done about closed streets (for the log), or null if there are none. */
        String closures;
        /** Roundabouts BRouter had folded into another turn and were given back (for the log), or null. */
        String roundabouts;
        /** Speed limits of OSM left out as doubtful (for the log), or null. */
        String limits;
        /** Metres of the route on toll roads (toll=yes) and on motorways (highway=motorway|motorway_link). */
        double tollMetres, motorwayMetres;
    }

    private final File profileDir, segmentDir;
    private final boolean avoidMotorways, avoidTolls;
    /** Closed streets in force (only those to avoid matter here). */
    private List<Closures.Closure> closures = new ArrayList<>();
    /** Spanish rule for the speed limits of OSM (see waysOf). */
    private boolean spain;

    /** In Spain: a 50 of OSM on a road with one lane each way is not shown (see waysOf). */
    LiveRouter inSpain(boolean on) {
        spain = on;
        return this;
    }

    /** The closed streets the routes must avoid (the active ones; the others are ignored here). */
    LiveRouter withClosures(List<Closures.Closure> active) {
        closures = new ArrayList<>();
        if (active != null) for (Closures.Closure c : active) if (c.avoid) closures.add(c);
        return this;
    }

    LiveRouter(File profileDir, File segmentDir, boolean avoidMotorways) {
        this(profileDir, segmentDir, avoidMotorways, false);
    }

    /**
     * avoidMotorways: motorways (autovías and autopistas, toll or not) cost ten times more, for a ride on ordinary roads; avoidTolls:
     * toll roads are left out, motorways without a toll are fine (to get to work by the autovía but never pay).
     */
    LiveRouter(File profileDir, File segmentDir, boolean avoidMotorways, boolean avoidTolls) {
        this.profileDir = profileDir;
        this.segmentDir = segmentDir;
        this.avoidMotorways = avoidMotorways;
        this.avoidTolls = avoidTolls;
    }

    /**
     * The options of the profile for BRouter (its %avoid_motorways% and %avoid_toll%, as the server's "profile:" parameters), or null
     * with none. Numbers: BRouter reads them as such ("true" is refused). Its profile cache tells the sets of options apart.
     */
    static java.util.Map<String, String> profileOptions(boolean avoidMotorways, boolean avoidTolls) {
        if (!avoidMotorways && !avoidTolls) return null;
        java.util.Map<String, String> m = new java.util.HashMap<>();
        if (avoidMotorways) m.put("avoid_motorways", "1");
        if (avoidTolls) m.put("avoid_toll", "1");
        return m;
    }

    /** Copies the bundled profile and its lookup table next to each other (BRouter reads them from files). */
    static void installProfile(android.content.Context ctx, File profileDir) throws IOException {
        profileDir.mkdirs();
        copyRaw(ctx, R.raw.bro_moto, new File(profileDir, "moto.brf"));
        copyRaw(ctx, R.raw.bro_lookups, new File(profileDir, "lookups.dat"));
        //noinspection ResultOfMethodCallIgnored
        new File(profileDir, "moto-nohw.brf").delete(); // the profile without motorways of before 0.49: now an option of this one
    }

    private static void copyRaw(android.content.Context ctx, int id, File to) throws IOException {
        try (InputStream in = ctx.getResources().openRawResource(id); OutputStream out = new java.io.FileOutputStream(to)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static OsmNodeNamed wp(String name, double lat, double lon) {
        OsmNodeNamed w = new OsmNodeNamed();
        w.name = name;
        w.ilon = (int) Math.round((lon + 180) * 1000000);
        w.ilat = (int) Math.round((lat + 90) * 1000000);
        return w;
    }

    /**
     * Route from `from` to `to` ({lat, lon}); `via` (optional) are intermediate points; `nogos` {lat, lon, radius m} are areas to avoid.
     * The route is expressed in metres around (originLat, originLon) so it fits the road data of the map pictures.
     */
    Result route(double[] from, double[] to, double[][] nogos, double originLat, double originLon) {
        List<double[]> pts = new ArrayList<>();
        pts.add(from);
        pts.add(to);
        return routeVia(pts, nogos, originLat, originLon);
    }

    /**
     * Route through all `points` ({lat, lon}) in order: start, the places to pass, end. Closed streets: those closed both ways are no-go
     * areas from the start; one closed one way only when the route goes through it that way (then again, up to 3 times). Closures at the
     * start or the end are left out (BRouter gives up when a waypoint is inside a no-go area), and so are places to pass inside one.
     */
    Result routeVia(List<double[]> points, double[][] nogos, double originLat, double originLon) {
        if (closures.isEmpty()) return routeOnce(points, nogos, originLat, originLon);
        double[] from = points.get(0), to = points.get(points.size() - 1);
        List<double[]> ng = new ArrayList<>();
        if (nogos != null) java.util.Collections.addAll(ng, nogos);
        int base = ng.size();
        java.util.Collections.addAll(ng, Closures.nogos(closures));
        double[][] all = Closures.withoutEnds(ng.toArray(new double[0][]), from, to);
        int both = all.length - Math.min(base, all.length);
        Result r = routeOnce(Closures.dropViasInside(points, all), all, originLat, originLon);
        if ((r.error != null || r.route == null) && both > 0) {
            // the closures leave no way there (the destination behind one, for instance): better a route through them than none
            Result plain = routeOnce(points, nogos, originLat, originLon);
            plain.ms += r.ms;
            plain.closures = "closed streets could not be avoided: " + r.error;
            return plain;
        }
        List<Closures.Closure> added = new ArrayList<>();
        long ms = r.ms;
        for (int pass = 0; pass < 3 && r.error == null && r.route != null; pass++) {
            List<Closures.Closure> crossed = Closures.crossedTheClosedWay(closures, r.route, originLat, originLon);
            crossed.removeAll(added);
            if (crossed.isEmpty()) break;
            added.addAll(crossed);
            for (Closures.Closure c : crossed) ng.add(Closures.nogo(c));
            all = Closures.withoutEnds(ng.toArray(new double[0][]), from, to);
            Result again = routeOnce(Closures.dropViasInside(points, all), all, originLat, originLon);
            ms += again.ms;
            if (again.error != null || again.route == null) {
                r.closures = "one-way closure could not be avoided: " + again.error;
                r.ms = ms;
                return r;
            }
            r = again;
        }
        r.ms = ms;
        r.closures = String.format(java.util.Locale.US, "closures: %d closed both ways in the area, %d one-way avoided", both, added.size());
        return r;
    }

    private Result routeOnce(List<double[]> points, double[][] nogos, double originLat, double originLon) {
        Result r = new Result();
        long t0 = System.currentTimeMillis();
        try {
            RoutingContext rc = new RoutingContext();
            rc.localFunction = new File(profileDir, "moto.brf").getAbsolutePath();
            rc.keyValues = profileOptions(avoidMotorways, avoidTolls);
            rc.turnInstructionMode = 3; // voice hints with roundabout exit numbers (no street names)
            rc.memoryclass = 64;
            if (nogos != null && nogos.length > 0) {
                rc.nogopoints = new ArrayList<>();
                for (double[] g : nogos) {
                    OsmNodeNamed n = wp("nogo", g[0], g[1]);
                    n.isNogo = true;
                    n.radius = g[2];
                    n.nogoWeight = Double.NaN; // NaN = closed; a new OsmNodeNamed has 0 = "costs nothing", no effect at all (4-dic)
                    rc.nogopoints.add(n);
                }
            }
            List<OsmNodeNamed> wps = new ArrayList<>();
            for (int i = 0; i < points.size(); i++) {
                double[] p = points.get(i);
                wps.add(wp(i == 0 ? "from" : i == points.size() - 1 ? "to" : "via" + i, p[0], p[1]));
            }
            RoutingEngine engine = new RoutingEngine(null, null, segmentDir, wps, rc);
            engine.quite = true;
            engine.doRun(0);
            if (engine.getErrorMessage() != null) { r.error = engine.getErrorMessage(); return r; }
            OsmTrack track = engine.getFoundTrack();
            if (track == null) { r.error = "BRouter: no track"; return r; }
            String gpx = new FormatGpx(rc).format(track);
            r.metres = track.distance;
            r.seconds = track.getTotalSeconds();
            r.route = NavMap.Route.parseAt(gpx, originLat, originLon);
            int[][] turns = turnsOf(gpx, r.route);
            Ways ways = waysOf(track.aggregateMessages(), r.route, spain);
            r.route.limits = ways.limits;
            r.tollMetres = ways.tollMetres;
            r.motorwayMetres = ways.motorwayMetres;
            if (ways.doubtfulFifty > 0) r.limits = String.format(java.util.Locale.US,
                    "speed limits: OSM's 50 left out on %.0f m with one lane each way (30 in Spanish towns unless a sign says otherwise)", ways.doubtfulFifty);
            r.route.rings = ways.rings.isEmpty() ? null : ways.rings.toArray(new double[0][]);
            List<double[]> missing = roundaboutsMissing(turns, ways.rings, r.route.total);
            if (!missing.isEmpty()) {
                // BRouter folds a small roundabout into a slight turn just after it (8-dic: "slight right" for a first exit whose road
                // joins another 10 m on; its 40 m catching range). Its voice hints again with a short range only to learn the exits.
                rc.turnInstructionCatchingRange = 10;
                track.processVoiceHints(rc);
                int[][] fine = turnsOf(new FormatGpx(rc).format(track), r.route);
                int before = turns.length;
                turns = withRoundabouts(turns, missing, fine);
                r.roundabouts = String.format(java.util.Locale.US, "roundabouts folded by BRouter: %d found, %d given back (turns %d -> %d)",
                        missing.size(), countRoundabouts(turns) - countRoundabouts(turnsOf(gpx, r.route)), before, turns.length);
            }
            r.turns = mergeCloseTurns(turns, r.route);
        } catch (Throwable t) { // OutOfMemoryError included: the caller just keeps the old route
            r.error = String.valueOf(t);
        } finally {
            r.ms = System.currentTimeMillis() - t0;
        }
        return r;
    }

    /**
     * Route for a vehicle that is already moving: BRouter does not know the direction of travel and may start the route backwards.
     * So the route starts `leadMetres` ahead of the vehicle (in its heading) and a short straight stub joins the current position to it.
     * leadMetres < 10 (stopped, no heading): plain route.
     */
    Result routeAhead(double[] from, double headingDeg, double leadMetres, double[] to, double[][] nogos, double originLat, double originLon) {
        if (leadMetres < 10) return route(from, to, nogos, originLat, originLon);
        double rad = Math.toRadians(headingDeg);
        double[] ahead = {from[0] + Math.cos(rad) * leadMetres / NavMap.M_PER_DEG_LAT, from[1] + Math.sin(rad) * leadMetres / NavMap.M_PER_DEG_LON};
        Result r = route(ahead, to, nogos, originLat, originLon);
        if (r.error != null || r.route == null) return route(from, to, nogos, originLat, originLon);
        boolean uTurn = false;
        if (startsBackwards(r.route, headingDeg)) {
            // BRouter does not know the direction of travel: from the point ahead it may go straight back past the vehicle (4-dic: "in
            // 150 m turn right" for a street already behind). Again with a small no-go area between the vehicle and the point ahead.
            double[] mid = {(from[0] + ahead[0]) / 2, (from[1] + ahead[1]) / 2};
            double[][] ng = new double[(nogos == null ? 0 : nogos.length) + 1][];
            for (int i = 0; i < ng.length - 1; i++) ng[i] = nogos[i];
            ng[ng.length - 1] = new double[]{mid[0], mid[1], nogoRadius(leadMetres)};
            Result fwd = route(ahead, to, ng, originLat, originLon);
            if (fwd.error == null && fwd.route != null && !startsBackwards(fwd.route, headingDeg) && fwd.route.total <= r.route.total * 1.3 + 500) {
                fwd.note = String.format(java.util.Locale.US, "started backwards: forward instead (%.0f m, backwards %.0f m)", fwd.route.total, r.route.total);
                fwd.ms += r.ms;
                r = fwd;
            } else {
                // going on is much longer (or impossible): keep it, but say so, never a hidden turn round
                uTurn = true;
                r.ms += fwd.ms;
                r.note = fwd.error != null || fwd.route == null ? "started backwards: turn round (no route forward: " + fwd.error + ")"
                        : String.format(java.util.Locale.US, "started backwards: turn round (forward %.0f m, backwards %.0f m)", fwd.route.total, r.route.total);
            }
        }
        String stubGpx = String.format(java.util.Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt><trkpt lat=\"%.7f\" lon=\"%.7f\"></trkpt>",
                from[0], from[1], ahead[0], ahead[1]);
        double before = r.route.total;
        prependStub(r, NavMap.Route.parseAt(stubGpx, originLat, originLon));
        if (uTurn) r.turns = withTurnRound(r.turns, (int) Math.round(r.route.total - before));
        return r;
    }

    /** The no-go area between the vehicle and the point the route starts from: as big as fits without touching that point. */
    static double nogoRadius(double leadMetres) {
        return Math.max(6, Math.min(20, leadMetres / 2 - 5));
    }

    /** The route sets off more than 120 degrees away from where the vehicle is going (looked at from 3 to 25 m, past the snap to the road). */
    static boolean startsBackwards(NavMap.Route route, double headingDeg) {
        if (route == null || route.total < 30) return false;
        double[] a = route.pointAt(3), b = route.pointAt(25);
        double bearing = Math.toDegrees(Math.atan2(b[0] - a[0], b[1] - a[1]));
        return Math.abs(angleDiff(bearing, headingDeg)) > 120;
    }

    /** b - a in degrees, in (-180, 180]: positive = to the right (clockwise). */
    static double angleDiff(double a, double b) {
        double d = ((a - b) % 360 + 360) % 360;
        return d > 180 ? d - 360 : d;
    }

    /** A "turn round" (icon 40) at `at` metres in front of the other turns. */
    static int[][] withTurnRound(int[][] turns, int at) {
        int[][] out = new int[turns.length + 1][];
        out[0] = new int[]{at, 40, 40, 0};
        System.arraycopy(turns, 0, out, 1, turns.length);
        return out;
    }

    /** Turns this close and on the same side are one turn (BRouter can split one 90 degree turn into two slight ones 5 m apart). */
    static final double MERGE_METRES = 12;

    /**
     * Joins turns that come within {@link #MERGE_METRES} of each other on the same side into one, at the first, with the angle the
     * route really turns (measured 20 m before the first and 20 m after the last). 4-dic: "slight right, and then slight right" 5 m
     * apart was a plain right turn off a road that goes on straight.
     */
    static int[][] mergeCloseTurns(int[][] turns, NavMap.Route route) {
        if (turns == null || turns.length < 2 || route == null) return turns;
        List<int[]> out = new ArrayList<>();
        int i = 0;
        while (i < turns.length) {
            int[] t = turns[i];
            int j = i;
            while (j + 1 < turns.length && turns[j + 1][0] - turns[j][0] <= MERGE_METRES && side(turns[j + 1]) != 0 && side(turns[j + 1]) == side(t)) j++;
            if (j == i) { out.add(t); i++; continue; }
            double[] a = route.pointAt(t[0] - 20), b = route.pointAt(t[0]), c = route.pointAt(turns[j][0]), d = route.pointAt(turns[j][0] + 20);
            double in = Math.toDegrees(Math.atan2(b[0] - a[0], b[1] - a[1])), outB = Math.toDegrees(Math.atan2(d[0] - c[0], d[1] - c[1]));
            double turn = angleDiff(outB, in);
            int abs = (int) Math.abs(Math.round(turn));
            if (abs < 25 || (turn > 0 ? 1 : -1) != side(t)) {
                for (int k = i; k <= j; k++) out.add(turns[k]); // not what they say together: leave them as they are
            } else {
                boolean right = turn > 0;
                int near, far;
                if (abs < 55) { near = far = right ? 30 : 28; }
                else if (abs < 125) { near = right ? 24 : 22; far = right ? 23 : 21; }
                else { near = far = right ? 15 : 13; }
                out.add(new int[]{t[0], near, far, 0});
            }
            i = j + 1;
        }
        return out.toArray(new int[0][]);
    }

    /** -1 left, 1 right, 0 anything else (keep, straight, roundabout, turn round, arrival): only real turns are joined. */
    private static int side(int[] t) {
        if (t[3] != 0) return 0;
        int[] sh = NavMap.shape(t[1]);
        if (sh[0] != 0 || Math.abs(sh[1]) < 35) return 0;
        return sh[1] > 0 ? 1 : -1;
    }

    /** Puts `stub` in front of the route; the turns move by everything added (the stub and the join to the first point of the route). */
    static void prependStub(Result r, NavMap.Route stub) {
        double before = r.route.total;
        r.route = stub.concat(r.route);
        r.turns = shiftTurns(r.turns, (int) Math.round(r.route.total - before));
    }

    static int[][] shiftTurns(int[][] turns, int by) {
        int[][] out = new int[turns.length][];
        for (int i = 0; i < turns.length; i++) out[i] = new int[]{turns[i][0] + by, turns[i][1], turns[i][2], turns[i][3]};
        return out;
    }

    /** What the ways of a route say: where it goes round a roundabout ({metres in, metres out}) and its OSM speed limits. */
    static final class Ways {
        final List<double[]> rings = new ArrayList<>();
        double[][] limits;
        /** Metres where a 50 of OSM was left out as doubtful. */
        double doubtfulFifty;
        /** Metres on toll roads and on motorways (the profile names both tags, so BRouter keeps them in the messages). */
        double tollMetres, motorwayMetres;
    }

    private static final Pattern MAXSPEED = Pattern.compile("(?:^| )maxspeed=(\\d+)(?: |$)");
    private static final Pattern LANES = Pattern.compile("(?:^| )lanes=(\\d+(?:\\.\\d+)?)(?: |$)");
    private static final Pattern ONE_WAY = Pattern.compile("(?:^| )oneway=(?:yes|1|true|-1|reversible)(?: |$)");

    /**
     * The way tags say it has one lane each way (lanes=2 both ways, or lanes=1 one way). Only with the lanes tagged: the profiles name
     * `lanes` so that BRouter keeps it in the messages (it drops the tags a profile does not use).
     */
    static boolean oneLaneEachWay(String tags) {
        Matcher l = LANES.matcher(tags);
        if (!l.find()) return false;
        double lanes = Double.parseDouble(l.group(1));
        return ONE_WAY.matcher(tags).find() ? lanes < 2 : lanes <= 2;
    }

    /**
     * Reads BRouter's messages of a track (one row per stretch of the same way: lon and lat in millionths where it ends, ..., the way
     * tags in column 9) against the route made from the same track: the stretches on a junction=roundabout|circular way and the
     * maxspeed of each stretch.
     */
    static Ways waysOf(List<String> messages, NavMap.Route route) {
        return waysOf(messages, route, false);
    }

    /**
     * spain: since May 2021 a town road with one lane each way is 30 (two or more lanes each way, 50) unless a sign says otherwise, and
     * OSM still has many 50s from before (10-dic: a long avenue with one lane each way, a 50 in OSM, 30 in fact). Such a 50 is left
     * out: no sign is better than a wrong one. Never a 30 made up; other countries keep 50 as their usual town limit.
     */
    static Ways waysOf(List<String> messages, NavMap.Route route, boolean spain) {
        Ways w = new Ways();
        if (messages == null || route == null) return w;
        List<double[]> limits = new ArrayList<>();
        int from = 0;
        double prevEnd = 0, ringIn = -1;
        boolean anyLimit = false;
        for (String row : messages) {
            String[] c = row.split("\t", -1);
            if (c.length < 10) continue;
            double lon, lat;
            try { lon = Long.parseLong(c[0].trim()) / 1e6; lat = Long.parseLong(c[1].trim()) / 1e6; }
            catch (NumberFormatException header) { continue; }
            double e = (lon - route.lon0) * NavMap.M_PER_DEG_LON, n = (lat - route.lat0) * NavMap.M_PER_DEG_LAT;
            int best = from;
            double bd = Double.MAX_VALUE;
            for (int i = from; i < route.e.length; i++) {
                double d = Math.hypot(route.e[i] - e, route.n[i] - n);
                if (d < bd) { bd = d; best = i; }
                if (d < 1.0) break; // the stretch ends on a point of the track: that one
            }
            from = best;
            double end = route.cum[best];
            String tags = " " + c[9] + " ";
            boolean ring = tags.contains(" junction=roundabout ") || tags.contains(" junction=circular ");
            if (ring && ringIn < 0) ringIn = prevEnd;
            if (!ring && ringIn >= 0) { w.rings.add(new double[]{ringIn, prevEnd}); ringIn = -1; }
            Matcher m = MAXSPEED.matcher(c[9]);
            int kmh = m.find() ? Integer.parseInt(m.group(1)) : 0;
            if (spain && kmh == 50 && oneLaneEachWay(c[9])) {
                kmh = 0;
                w.doubtfulFifty += end - prevEnd;
            }
            if (kmh > 0) anyLimit = true;
            if (tags.contains(" toll=yes ")) w.tollMetres += end - prevEnd;
            if (tags.contains(" highway=motorway ") || tags.contains(" highway=motorway_link ")) w.motorwayMetres += end - prevEnd;
            limits.add(new double[]{end, kmh});
            prevEnd = end;
        }
        if (ringIn >= 0) w.rings.add(new double[]{ringIn, prevEnd});
        if (anyLimit) w.limits = limits.toArray(new double[0][]);
        return w;
    }

    /** How close to a ring a roundabout turn has to be to be that ring's (metres). */
    static final double RING_MARGIN = 25;

    /** The roundabouts the route goes round with no roundabout turn of BRouter near them (not at the very start or end of the route). */
    static List<double[]> roundaboutsMissing(int[][] turns, List<double[]> rings, double total) {
        List<double[]> out = new ArrayList<>();
        for (double[] ring : rings) {
            if (ring[0] < 5 || ring[1] > total - 5) continue;
            boolean has = false;
            for (int[] t : turns) if (t[3] > 0 && t[0] >= ring[0] - RING_MARGIN && t[0] <= ring[1] + RING_MARGIN) { has = true; break; }
            if (!has) out.add(ring);
        }
        return out;
    }

    /**
     * Gives back the roundabouts BRouter folded: for each ring, the exit comes from `fine` (the hints worked out again with a short catching
     * range); the first plain turn from 10 m before the ring to 40 m after it (the one the roundabout was folded into) gives way to "roundabout,
     * exit N" where the ring starts. A ring whose exit is not known is left as it was: better a slight turn than a made-up exit.
     */
    static int[][] withRoundabouts(int[][] turns, List<double[]> missing, int[][] fine) {
        List<int[]> out = new ArrayList<>(java.util.Arrays.asList(turns));
        for (double[] ring : missing) {
            int exit = 0;
            for (int[] t : fine) if (t[3] > 0 && t[0] >= ring[0] - RING_MARGIN && t[0] <= ring[1] + RING_MARGIN) { exit = t[3]; break; }
            if (exit == 0) continue;
            for (int i = 0; i < out.size(); i++) {
                int[] t = out.get(i);
                if (t[3] == 0 && t[0] >= ring[0] - 10 && t[0] <= ring[1] + 40 && NavMap.shape(t[1])[0] != 4 && t[1] != 40 && t[1] != 42) { out.remove(i); break; }
            }
            int at = (int) Math.round(ring[0]);
            int k = 0;
            while (k < out.size() && out.get(k)[0] <= at) k++;
            out.add(k, new int[]{at, 27, 27, exit});
        }
        return out.toArray(new int[0][]);
    }

    private static int countRoundabouts(int[][] turns) {
        int n = 0;
        for (int[] t : turns) if (t[3] > 0) n++;
        return n;
    }

    /** Turn list of a BRouter GPX (timode=3): each <rtept> with a <turn> is matched to the nearest later route point. */
    static int[][] turnsOf(String gpx, NavMap.Route route) {
        List<int[]> out = new ArrayList<>();
        Matcher m = Pattern.compile("<rtept ([^>]*)>(.*?)</rtept>", Pattern.DOTALL).matcher(gpx);
        Pattern attr = Pattern.compile("(\\w+)=\"([^\"]+)\"");
        Pattern turn = Pattern.compile("<turn>(\\w+)");
        int from = 0;
        while (m.find()) {
            Matcher t = turn.matcher(m.group(2));
            if (!t.find()) continue;
            double lat = Double.NaN, lon = Double.NaN;
            Matcher a = attr.matcher(m.group(1));
            while (a.find()) {
                if (a.group(1).equals("lat")) lat = Double.parseDouble(a.group(2));
                if (a.group(1).equals("lon")) lon = Double.parseDouble(a.group(2));
            }
            if (Double.isNaN(lat)) continue;
            double e = (lon - route.lon0) * NavMap.M_PER_DEG_LON, n = (lat - route.lat0) * NavMap.M_PER_DEG_LAT;
            int best = from;
            double bd = Double.MAX_VALUE;
            for (int i = from; i < route.e.length; i++) {
                double d = Math.hypot(route.e[i] - e, route.n[i] - n);
                if (d < bd) { bd = d; best = i; }
            }
            from = best;
            int[] icons = iconsFor(t.group(1));
            if (icons == null) continue;
            out.add(new int[]{(int) Math.round(route.cum[best]), icons[0], icons[1], icons[2]});
        }
        return out.toArray(new int[0][]);
    }

    /** BRouter turn code -> {near icon, far icon, roundabout exit} with the codes the display draws (verified 24-nov), or null to skip. */
    static int[] iconsFor(String code) {
        if (code.startsWith("RNDB")) {
            int exit = 0;
            try { exit = Integer.parseInt(code.substring(4)); } catch (NumberFormatException ignored) { exit = 1; }
            return new int[]{27, 27, Math.max(1, exit)}; // circulation on the right: 27 = anticlockwise
        }
        if (code.startsWith("RNLB")) return null; // left-hand traffic roundabouts: not in Spain
        switch (code) {
            case "TL": return new int[]{22, 21, 0};
            case "TR": return new int[]{24, 23, 0};
            case "TSHL": return new int[]{13, 13, 0};
            case "TSHR": return new int[]{15, 15, 0};
            case "TSLL": return new int[]{28, 28, 0};
            case "TSLR": return new int[]{30, 30, 0};
            case "KL": case "EL": return new int[]{17, 17, 0}; // EL/ER = motorway exit left/right
            case "KR": case "ER": return new int[]{19, 19, 0};
            case "TU": case "TLU": return new int[]{40, 40, 0};
            case "TRU": return new int[]{42, 42, 0};
            default: return null; // C (straight), OFFR, BL...: nothing to announce
        }
    }
}
