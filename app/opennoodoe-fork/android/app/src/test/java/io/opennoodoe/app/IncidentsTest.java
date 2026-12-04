package io.opennoodoe.app;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

public final class IncidentsTest {
    private static final double LAT0 = 37.0, LON0 = -3.6;

    private static double latN(double metres) { return LAT0 + metres / NavMap.M_PER_DEG_LAT; }

    private static double lonE(double metres) { return LON0 + metres / NavMap.M_PER_DEG_LON; }

    /** A record as the DGT writes it (DATEX II 3.7), cut down to what the app reads. */
    private static String record(String type, String id, String status, String cause, String detailTag, String detail, String manage,
                                 String road, String town, double[]... points) {
        StringBuilder b = new StringBuilder();
        b.append("<sit:situationRecord xsi:type=\"sit:").append(type).append("\" id=\"").append(id).append("\" version=\"2\">\n");
        b.append("<sit:validity><com:validityStatus>").append(status).append("</com:validityStatus></sit:validity>\n");
        b.append("<sit:cause><sit:causeType>").append(cause).append("</sit:causeType>\n");
        if (detail != null) b.append("<sit:detailedCauseType>\n  <sit:").append(detailTag).append(">").append(detail).append("</sit:").append(detailTag).append(">\n</sit:detailedCauseType>");
        b.append("</sit:cause>\n<sit:locationReference xsi:type=\"loc:SingleRoadLinearLocation\">");
        b.append("<loc:roadInformation><loc:roadName>").append(road).append("</loc:roadName></loc:roadInformation>");
        for (double[] p : points) {
            b.append("<loc:pointCoordinates>\n  <loc:latitude>").append(p[0]).append("</loc:latitude>\n  <loc:longitude>").append(p[1])
                    .append("</loc:longitude>\n</loc:pointCoordinates><lse:municipality>").append(town).append("</lse:municipality>");
        }
        b.append("</sit:locationReference>");
        if (manage != null) b.append("<sit:roadOrCarriagewayOrLaneManagementType>").append(manage).append("</sit:roadOrCarriagewayOrLaneManagementType>");
        b.append("</sit:situationRecord>\n");
        return b.toString();
    }

    private static String sample() {
        return "<?xml version=\"1.0\"?><d2:payload>"
                + record("RoadOrCarriagewayOrLaneManagement", "1", "active", "roadMaintenance", "roadMaintenanceType", "roadworks", "laneClosures", "A-44", "Otura",
                new double[]{latN(1500), LON0 + 10 / NavMap.M_PER_DEG_LON}, new double[]{latN(1700), LON0})
                + record("GenericSituationRecord", "2", "active", "vehicleObstruction", "vehicleObstructionType", "vehicleStuck", null, "A-44", "Alhendín",
                new double[]{latN(600), LON0})
                + record("GenericSituationRecord", "3", "suspended", "accident", "accidentType", "accident", null, "A-44", "Padul",
                new double[]{latN(900), LON0})
                + record("PoorEnvironmentConditions", "4", "active", "poorEnvironment", "poorEnvironmentType", "fog", null, "N-323", "Lejos",
                new double[]{latN(1000), lonE(400)})
                + record("RoadOrCarriagewayOrLaneManagement", "5", "active", "environmentalObstruction", "environmentalObstructionType", "rockfalls", "roadClosed", "", "",
                new double[]{latN(1900), LON0})
                + "</d2:payload>";
    }

    @Test public void readsTheActiveRecordsWithTheirMeaning() {
        List<Incidents.Incident> l = Incidents.parse(sample());
        assertEquals(4, l.size()); // the suspended accident is left out
        assertEquals("obras con carril cortado", l.get(0).what);
        assertEquals("A-44", l.get(0).road);
        assertEquals("Otura", l.get(0).town);
        assertEquals(2, l.get(0).lat.length);
        assertEquals("vehículo detenido", l.get(1).what);
        assertEquals("niebla", l.get(2).what);
        assertEquals("desprendimientos, carretera cortada", l.get(3).what);
        assertTrue(l.get(3).closed);
        assertFalse(l.get(0).closed);
    }

    @Test public void onlyThoseOnTheRouteInTheirOrder() {
        NavMap.Route r = new NavMap.Route(new double[]{LAT0, latN(2000)}, new double[]{LON0, LON0});
        List<Incidents.OnRoute> on = Incidents.along(Incidents.parse(sample()), r, LAT0, LON0);
        assertEquals(3, on.size()); // the fog is 400 m away from the road
        assertEquals("2", on.get(0).incident.id);
        assertEquals(600, on.get(0).s, 2);
        assertEquals("1", on.get(1).incident.id);
        assertEquals(1500, on.get(1).s, 2); // a stretch: where the route meets it first
        assertEquals("5", on.get(2).incident.id);
    }

    @Test public void whatTheVoiceSays() {
        Incidents.Incident i = new Incidents.Incident("1", "obras con carril cortado", "A-92", "Loja", new double[]{0}, new double[]{0}, false);
        assertEquals("Atención: obras con carril cortado a 2 kilómetros, en la A-92.", Incidents.spoken(i, 2000));
        assertEquals("Atención: obras con carril cortado a 300 metros, en la A-92.", Incidents.spoken(i, 300));
        Incidents.Incident j = new Incidents.Incident("2", "niebla", "", "", new double[]{0}, new double[]{0}, false);
        assertEquals("Atención: niebla a un kilómetro.", Incidents.spoken(j, 1000));
    }

    /** With IBDOE_DATEX=<a downloaded datex2_v37.xml>: how the real file reads (prints, checks nothing beyond reading it). */
    @Test public void realFileWhenGiven() throws Exception {
        String path = System.getenv("IBDOE_DATEX");
        if (path == null) return;
        long t0 = System.currentTimeMillis();
        List<Incidents.Incident> l = Incidents.parse(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)), java.nio.charset.StandardCharsets.UTF_8));
        java.util.Map<String, Integer> what = new java.util.TreeMap<>();
        for (Incidents.Incident i : l) what.merge(i.what, 1, Integer::sum);
        System.out.println("DATEX " + l.size() + " incidents in " + (System.currentTimeMillis() - t0) + " ms: " + what);
        assertFalse(l.isEmpty());
    }
}
