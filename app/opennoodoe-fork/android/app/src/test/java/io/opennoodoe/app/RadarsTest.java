package io.opennoodoe.app;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

public final class RadarsTest {
    private static final double LAT0 = 37.0, LON0 = -3.6;

    private static double latN(double metres) { return LAT0 + metres / NavMap.M_PER_DEG_LAT; }

    private static double lonE(double metres) { return LON0 + metres / NavMap.M_PER_DEG_LON; }

    /** 2 km north, then 1 km east. */
    private static NavMap.Route route() {
        return new NavMap.Route(new double[]{LAT0, latN(2000), latN(2000)}, new double[]{LON0, LON0, lonE(1000)});
    }

    private static String line(String kind, double lat, double lon, double lat2, double lon2, int limit, String road) {
        return String.format(java.util.Locale.US, "%s\t%.6f\t%.6f\t%.6f\t%.6f\t%d\t%s\tdgt", kind, lat, lon, lat2, lon2, limit, road);
    }

    @Test public void readsTheListOfTheApk() {
        String tsv = "# comment\n" + line("F", latN(500), LON0, latN(500), LON0, 80, "A-44") + "\n" + line("T", 41.6, -0.9, 41.61, -0.95, 0, "Z-40")
                + "\nbroken\tline\n\n";
        List<Radars.Radar> l = Radars.parse(tsv);
        assertEquals(2, l.size());
        assertEquals(Radars.FIXED, l.get(0).kind);
        assertEquals(80, l.get(0).limit);
        assertEquals("A-44", l.get(0).road);
        assertEquals(Radars.SECTION, l.get(1).kind);
        assertEquals(0, l.get(1).limit);
    }

    @Test public void onlyTheCamerasOnTheRouteInTheirOrder() {
        String tsv = String.join("\n",
                line("F", latN(1200), LON0 + 3 / NavMap.M_PER_DEG_LON, latN(1200), LON0, 100, "on, 3 m off the line"),
                line("F", latN(500), lonE(50), latN(500), lonE(50), 80, "50 m off: the other road"),
                line("T", latN(800), LON0, latN(1500), LON0, 60, "section the right way"),
                line("T", latN(1500), LON0, latN(800), LON0, 60, "section the other way"),
                line("F", latN(2000), lonE(600), latN(2000), lonE(600), 50, "after the corner"),
                line("F", 40.0, -1.0, 40.0, -1.0, 120, "far away"));
        List<Radars.OnRoute> on = Radars.along(Radars.parse(tsv), route(), LAT0, LON0);
        assertEquals(3, on.size());
        assertEquals("section the right way", on.get(0).radar.road);
        assertEquals(800, on.get(0).s, 2);
        assertEquals(1500, on.get(0).end, 2);
        assertEquals("on, 3 m off the line", on.get(1).radar.road);
        assertEquals(1200, on.get(1).s, 2);
        assertEquals("after the corner", on.get(2).radar.road);
        assertEquals(2600, on.get(2).s, 2);
    }

    // ---- The list of the DGT downloaded by the app ----

    private static String coords(double lat, double lon) {
        return String.format(java.util.Locale.US, "<_0:pointCoordinates>\n <_0:latitude>%s</_0:latitude>\n <_0:longitude>%s</_0:longitude>\n"
                + "</_0:pointCoordinates>\n", lat, lon);
    }

    private static String named(String road) {
        return "<_0:name><_0:descriptor><_0:value>" + road + "</_0:value></_0:descriptor><_0:tpegDescriptorType>linkName</_0:tpegDescriptorType>"
                + "</_0:name>\n<_0:name><_0:descriptor><_0:value>SOMEWHERE</_0:value></_0:descriptor><_0:tpegDescriptorType>townName"
                + "</_0:tpegDescriptorType></_0:name>\n";
    }

    /** A fixed camera as the DGT writes it (DATEX II 1.0). */
    private static String point(String id, double lat, double lon, String road) {
        return "<_0:predefinedLocation id=\"GUID_CABINACINEMOMETRO_" + id + "\">\n<_0:predefinedLocationName><_0:value lang=\"es\">CABINA_" + id
                + "</_0:value></_0:predefinedLocationName>\n<_0:predefinedLocation xsi:type=\"_0:Point\">\n<_0:tpegpointLocation>\n"
                + "<_0:point xsi:type=\"_0:TPEGNonJunctionPoint\">\n" + coords(lat, lon) + named(road) + "</_0:point>\n</_0:tpegpointLocation>\n"
                + "<_0:referencePoint><_0:roadName><_0:value lang=\"es\">" + road + "</_0:value></_0:roadName><_0:roadNumber>" + road
                + "</_0:roadNumber><_0:directionRelative>positive</_0:directionRelative></_0:referencePoint>\n</_0:predefinedLocation>\n"
                + "</_0:predefinedLocation>\n";
    }

    /** An average-speed section as the DGT writes it: its end ("to") comes first. */
    private static String section(String id, double lat, double lon, double lat2, double lon2, String road) {
        return "<_0:predefinedLocation id=\"GUID_CVM_" + id + "\">\n<_0:predefinedLocation xsi:type=\"_0:Linear\">\n<_0:tpeglinearLocation>\n"
                + "<_0:to xsi:type=\"_0:TPEGNonJunctionPoint\">\n" + coords(lat2, lon2) + named(road) + "</_0:to>\n"
                + "<_0:from xsi:type=\"_0:TPEGNonJunctionPoint\">\n" + coords(lat, lon) + named(road) + "</_0:from>\n</_0:tpeglinearLocation>\n"
                + "<_0:referencePointLinear><_0:roadNumber>" + road + "</_0:roadNumber></_0:referencePointLinear>\n"
                + "</_0:predefinedLocation>\n</_0:predefinedLocation>\n";
    }

    private static String dgtList(String sections, String points) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><d2LogicalModel xmlns=\"http://datex2.eu/schema/1_0/1_0\">\n"
                + "<payloadPublication xmlns:_0=\"http://datex2.eu/schema/1_0/1_0\">\n<_0:publicationTime>2026-11-02T10:00:00.000+01:00"
                + "</_0:publicationTime>\n<_0:predefinedLocationSet id=\"GUID_Inventario_CinemometrosVelocidadMedia\">\n"
                + "<_0:predefinedLocationSetName><_0:value lang=\"es\">CinemometrosVelocidadMedia</_0:value></_0:predefinedLocationSetName>\n"
                + sections + "</_0:predefinedLocationSet>\n<_0:predefinedLocationSet id=\"GUID_Inventario_CabinasCinemometro\">\n" + points
                + "</_0:predefinedLocationSet>\n</payloadPublication>\n</d2LogicalModel>\n";
    }

    @Test public void readsTheListOfTheDgt() {
        String xml = dgtList(section("1", 41.6088, -0.915697, 41.6192, -0.9496, "Z-40"),
                point("2", 41.30326, -1.94488, "A-2") + point("3", 37.1, -3.6, "GR-30"));
        assertEquals("2026-11-02T10:00:00.000+01:00", Radars.dgtPublication(xml));
        List<Radars.Radar> l = Radars.parseDgt(xml);
        assertEquals(3, l.size());
        Radars.Radar s = l.get(0);
        assertEquals(Radars.SECTION, s.kind);
        assertEquals(41.6088, s.lat, 1e-9);     // from ...
        assertEquals(-0.915697, s.lon, 1e-9);
        assertEquals(41.6192, s.lat2, 1e-9);    // ... to
        assertEquals(-0.9496, s.lon2, 1e-9);
        assertEquals("Z-40", s.road);
        assertEquals(Radars.FIXED, l.get(1).kind);
        assertEquals(41.30326, l.get(1).lat, 1e-9);
        assertEquals("A-2", l.get(1).road);
        assertEquals("GR-30", l.get(2).road);
        for (Radars.Radar r : l) {
            assertEquals(0, r.limit);           // the DGT gives no limits
            assertEquals("dgt", r.source);
        }
        assertEquals(2, Radars.fixedCount(l));
        assertTrue(Radars.parseDgt("<html>Service unavailable</html>").isEmpty());
    }

    @Test public void aNewListOfTheDgtKeepsTheLimitsOfOpenStreetMap() {
        double latA = 37.20, latB = 37.30, latC = 37.40, latD = 37.50, lon = -3.60;
        double off50 = 50 / 111_320.0;
        List<Radars.Radar> app = java.util.Arrays.asList(
                new Radars.Radar(Radars.SECTION, 41.0, -1.0, 41.1, -1.1, 0, "A-23", "dgt"),        // gone from the new list
                new Radars.Radar(Radars.FIXED, latA, lon, 0, 0, 80, "A-44", "dgt+osm"),             // still there: keeps its 80
                new Radars.Radar(Radars.FIXED, latB, lon, 0, 0, 0, "A-92", "dgt"),                  // gone
                new Radars.Radar(Radars.FIXED, latC + off50, lon, 0, 0, 100, "", "osm"),            // the new camera C takes it
                new Radars.Radar(Radars.FIXED, 40.0, -1.0, 0, 0, 60, "", "osm"));                   // far from all: stays
        String xml = dgtList(section("9", 38.0, -3.0, 38.1, -3.1, "A-4"),
                point("1", latA, lon, "A-44") + point("2", latC, lon, "A-7") + point("3", latD, lon, "N-323"));
        List<Radars.Radar> out = Radars.merge(app, Radars.parseDgt(xml));
        assertEquals(5, out.size());
        assertEquals("A-4", out.get(0).road);
        assertEquals(Radars.SECTION, out.get(0).kind);
        assertEquals(80, out.get(1).limit);
        assertEquals("dgt+osm", out.get(1).source);
        assertEquals(latC, out.get(2).lat, 1e-9);   // at the DGT's place, with the limit of the OSM camera 50 m away
        assertEquals(100, out.get(2).limit);
        assertEquals("dgt+osm", out.get(2).source);
        assertEquals("A-7", out.get(2).road);
        assertEquals(0, out.get(3).limit);          // nothing of OSM near: no limit
        assertEquals("dgt", out.get(3).source);
        assertEquals(60, out.get(4).limit);
        assertEquals("osm", out.get(4).source);
    }

    @Test public void theListIsWrittenAsItIsRead() {
        List<Radars.Radar> l = java.util.Arrays.asList(
                new Radars.Radar(Radars.SECTION, 41.6088, -0.915697, 41.6192, -0.9496, 0, "Z-40", "dgt"),
                new Radars.Radar(Radars.FIXED, 37.467796, -5.961421, 0, 0, 60, "", "osm"));
        String tsv = Radars.format(l, "2026-11-02T10:00:00.000+01:00");
        assertEquals("2026-11-02T10:00:00.000+01:00", Radars.publicationOf(tsv));
        assertEquals(tsv, Radars.format(Radars.parse(tsv), Radars.publicationOf(tsv)));
        assertEquals("", Radars.publicationOf("# iBDoe radares\nF\t1\t2\t0\t0\t0\t\tosm\n"));
        assertEquals("18 de diciembre de 2025", Radars.spanishDate("2025-12-18T09:56:52.406+01:00"));
        assertEquals("2 de noviembre de 2026", Radars.spanishDate("2026-11-02"));
        assertEquals("pronto", Radars.spanishDate("pronto"));
    }

    /** The list in the APK: what the DGT published and how many cameras it has. */
    @Test public void theListOfTheApkSaysWhenTheDgtPublishedIt() throws Exception {
        String tsv = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("src/main/res/raw/radares.tsv")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("2025-12-18T09:56:52.406+01:00", Radars.publicationOf(tsv));
        List<Radars.Radar> l = Radars.parse(tsv);
        assertTrue(Radars.fixedCount(l) >= Radars.DGT_MIN_FIXED);
        for (Radars.Radar r : l) assertTrue(r.source, r.source.equals("dgt") || r.source.equals("dgt+osm") || r.source.equals("osm"));
    }

    /**
     * With the DGT list the APK was made from, the app's merge gives the list of the APK again (to check by hand:
     * IBDOE_RADARES_XML=brouter/radares/dgt/radares-AAAA-MM-DD.xml, a download of Radars.DGT_URL).
     */
    @Test public void theRealListOfTheDgtGivesTheListOfTheApkWhenGiven() throws Exception {
        String path = System.getenv("IBDOE_RADARES_XML");
        org.junit.Assume.assumeTrue(path != null);
        String xml = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)), java.nio.charset.StandardCharsets.UTF_8);
        String tsv = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("src/main/res/raw/radares.tsv")),
                java.nio.charset.StandardCharsets.UTF_8);
        List<Radars.Radar> dgt = Radars.parseDgt(xml);
        long t0 = System.nanoTime();
        List<Radars.Radar> merged = Radars.merge(Radars.parse(tsv), dgt);
        System.out.println("DGT " + Radars.dgtPublication(xml) + ": " + dgt.size() + " cameras, " + Radars.fixedCount(dgt) + " fixed; merged "
                + merged.size() + " in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
        if (Radars.dgtPublication(xml).equals(Radars.publicationOf(tsv))) {
            assertEquals(tsv, Radars.format(merged, Radars.publicationOf(tsv)));
        }
    }

    @Test public void whatTheVoiceSays() {
        Radars.Radar fixed = new Radars.Radar(Radars.FIXED, 0, 0, 0, 0, 80, "A-44");
        Radars.Radar section = new Radars.Radar(Radars.SECTION, 0, 0, 0, 0, 0, "A-92");
        assertEquals("Radar fijo a 500 metros. Límite 80.", Radars.spoken(fixed, 500));
        assertEquals("Tramo de velocidad media a un kilómetro.", Radars.spoken(section, 1000));
    }
}
