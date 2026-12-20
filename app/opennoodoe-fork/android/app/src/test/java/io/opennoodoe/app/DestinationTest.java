package io.opennoodoe.app;

import static org.junit.Assert.*;
import org.junit.Test;

public class DestinationTest {
    private static void is(String text, double lat, double lon) {
        double[] d = Destination.parse(text);
        assertNotNull(text, d);
        assertEquals(lat, d[0], 1e-6);
        assertEquals(lon, d[1], 1e-6);
    }

    @Test public void formats() {
        is("37.1761, -3.5881", 37.1761, -3.5881);
        is("37.1761,-3.5881", 37.1761, -3.5881);
        is("geo:37.1761,-3.5881?z=17", 37.1761, -3.5881);
        is("geo:0,0?q=37.1761,-3.5881(Alhambra)", 37.1761, -3.5881);
        is("https://www.google.com/maps/place/X/@37.1761,-3.5881,17z/data=!3m1", 37.1761, -3.5881);
        is("https://www.google.com/maps/place/X/@37.0,-3.0,17z/data=!4m2!3d37.1761!4d-3.5881", 37.1761, -3.5881);
        is("https://maps.google.com/?q=37.1761,-3.5881", 37.1761, -3.5881);
        is("https://www.google.com/maps/dir/?api=1&destination=37.1761%2C-3.5881", 37.1761, -3.5881);
        is("37,1761 -3,5881", 37.1761, -3.5881);
        is("37,1761; -3,5881", 37.1761, -3.5881);
        is("37,1761, -3,5881", 37.1761, -3.5881);
        is("  37,15 , -3,59  ", 37.15, -3.59);
    }

    @Test public void looseTextWithALink() {
        double[] d = Destination.parseLoose("Mira dónde quedamos: https://maps.google.com/?q=37.1761,-3.5881&entry=gps gracias");
        assertNotNull(d);
        assertEquals(37.1761, d[0], 1e-6);
        assertEquals("https://maps.app.goo.gl/abc123", Destination.shortLinkIn("Aquí: https://maps.app.goo.gl/abc123 ¡ven!"));
        assertNull(Destination.shortLinkIn("https://www.google.com/maps/@37.1,-3.5,17z"));
    }

    @Test public void rejects() {
        assertNull(Destination.parse(null));
        assertNull(Destination.parse("Calle Mayor 1"));
        assertNull(Destination.parse("https://maps.app.goo.gl/abc123"));
        assertNull(Destination.parse("95,200"));
    }

    private static final String PLACE = "https://www.google.com/maps/place/Talleres+Ejemplo-motos+y+recambios,+Pol%C3%ADgono+Industrial,+C.+Mayor,+PARCELA+12,+18420+Lanjar%C3%B3n,+Granada/data=!4m2!3m1!1s0x0:0x0!18m1!1e1?entry=gps";

    @Test public void aBusinessLinkGivesItsNameAndAddress() {
        assertNull(Destination.parse(PLACE));
        assertEquals("Talleres Ejemplo-motos y recambios, Polígono Industrial, C. Mayor, PARCELA 12, 18420 Lanjarón, Granada",
                Destination.placeTextOf(PLACE));
        assertEquals("Calle Mayor 1, Madrid", Destination.placeTextOf("https://www.google.com/maps/search/Calle+Mayor+1,+Madrid/@37.1,-3.6,15z"));
        assertNull(Destination.placeTextOf("https://www.google.com/maps/place/37.176100,-3.588100/data=!4m6"));
    }

    @Test public void addressQueriesGoFromPreciseToSimple() {
        java.util.List<String> q = Destination.addressQueries(Destination.placeTextOf(PLACE));
        assertEquals("Talleres Ejemplo-motos y recambios, Polígono Industrial, Calle Mayor, PARCELA 12, 18420 Lanjarón, Granada", q.get(0));
        assertTrue(q.toString(), q.contains("Calle Mayor, 18420 Lanjarón, Granada")); // street and town, without the name and the plot
        assertTrue(q.toString(), q.contains("Lanjarón, Granada"));
        assertEquals(q.size(), new java.util.HashSet<>(q).size());
    }

    @Test public void nominatimResults() {
        String json = "[{\"place_id\":1,\"lat\":\"36.9180000\",\"lon\":\"-3.4800000\",\"category\":\"highway\",\"name\":\"Calle Mayor\","
                + "\"display_name\":\"Calle Mayor, Lanjar\\u00f3n, Granada, Andaluc\\u00eda, 18420, Espa\\u00f1a\",\"boundingbox\":[\"37.1\",\"37.2\",\"-3.7\",\"-3.6\"]},"
                + "{\"lat\":\"37.2\",\"lon\":\"-3.5\",\"name\":\"\",\"display_name\":\"Otro sitio, Granada\"}]";
        java.util.List<PlaceSearch.Place> r = PlaceSearch.parseNominatim(json);
        assertEquals(2, r.size());
        assertEquals("Calle Mayor", r.get(0).title);
        assertEquals(36.9180000, r.get(0).lat, 1e-9);
        assertTrue(r.get(0).detail.contains("Andalucía"));
        assertTrue(r.get(0).osm);
        assertEquals("Otro sitio", r.get(1).title);
    }

    @Test public void aTownAloneIsNotAShop() {
        // 1-dic: "taller de motos Ejemplo Granada" came back as just "Granada"
        assertTrue(PlaceSearch.asksForMore("taller de motos Ejemplo Granada", "Granada", "Granada", "Granada", "Andalucía", "España"));
        assertFalse(PlaceSearch.asksForMore("Lanjarón", "Lanjarón", "Lanjarón", "Granada", "Andalucía", "España"));
        assertFalse(PlaceSearch.asksForMore("Lanjaron, Granada", "Lanjarón", "Lanjarón", "Granada", "Andalucía", "España"));
        assertFalse(PlaceSearch.asksForMore("18420 Lanjarón, Granada", "Lanjarón", null, "Granada", "Andalucía", "España"));
    }

    // ---- following a short link (17-dic: the first try in the street failed, the same link worked a minute later)

    private static final String SHORT = "https://maps.app.goo.gl/AbCdEf123?g_st=iw";
    private static final String TO_ADDRESS = "https://maps.google.com?q=C.+Gran+V%C3%ADa+de+Col%C3%B3n,+1,+Centro,+18001+Granada&ftid=0xd71fc:0x1234&entry=gps";
    private static final String TO_CONSENT = "https://consent.google.com/m?continue=https://maps.google.com/maps?q%3DC.%2BGran%2BV%25C3%25ADa%2Bde%2BCol%25C3%25B3n,%2B1,%2BCentro,%2B18001%2BGranada&gl=ES";

    /** A fake Google: a list of answers, one per request; an IOException where the network fails. */
    private static Destination.Fetcher google(Object... answers) {
        final int[] i = {0};
        return url -> {
            Object a = answers[Math.min(i[0]++, answers.length - 1)];
            if (a instanceof java.io.IOException) throw (java.io.IOException) a;
            return (Destination.Hop) a;
        };
    }

    @Test public void aShortLinkGivesTheAddressOfThePlace() {
        Destination.Resolved r = Destination.resolveLink(SHORT, google(new Destination.Hop(302, TO_ADDRESS), new Destination.Hop(302, TO_CONSENT)), 0);
        assertNull(r.coords);
        assertEquals("C. Gran Vía de Colón, 1, Centro, 18001 Granada", r.placeText);
        assertFalse(r.networkFailed);
    }

    @Test public void aNetworkFailureIsTriedAgain() {
        Destination.Resolved r = Destination.resolveLink(SHORT, google(new java.net.SocketTimeoutException(), new Destination.Hop(302, TO_ADDRESS),
                new Destination.Hop(302, TO_CONSENT)), 0);
        assertEquals("C. Gran Vía de Colón, 1, Centro, 18001 Granada", r.placeText);
        assertTrue(r.trace, r.trace.startsWith("hop 1: SocketTimeoutException; "));
    }

    @Test public void aFailureAfterTheAddressStillUsesTheAddress() {
        Destination.Resolved r = Destination.resolveLink(SHORT, google(new Destination.Hop(302, TO_ADDRESS), new java.net.UnknownHostException()), 0);
        assertEquals("C. Gran Vía de Colón, 1, Centro, 18001 Granada", r.placeText);
    }

    @Test public void withoutNetworkItSaysSoAfterThreeTries() {
        Destination.Resolved r = Destination.resolveLink(SHORT, google(new java.net.UnknownHostException()), 0);
        assertNull(r.placeText);
        assertTrue(r.networkFailed);
        assertEquals(3, r.trace.split("; ").length);
    }

    @Test public void theAddressBehindTheConsentPageIsRead() {
        Destination.Resolved r = Destination.resolveLink(SHORT, google(new Destination.Hop(302, TO_CONSENT)), 0);
        assertEquals("C. Gran Vía de Colón, 1, Centro, 18001 Granada", r.placeText);
    }

    @Test public void aLinkThatLeadsNowhereIsNotTriedAgain() {
        Destination.Resolved r = Destination.resolveLink(SHORT, google(new Destination.Hop(200, null), new Destination.Hop(302, TO_ADDRESS)), 0);
        assertNull(r.placeText);
        assertFalse(r.networkFailed);
        assertEquals("hop 1: HTTP 200", r.trace);
    }

    @Test public void coordinatesOnTheWayWin() {
        Destination.Resolved r = Destination.resolveLink(SHORT, google(new Destination.Hop(302, "https://www.google.com/maps/place/Sitio/@37.1765,-3.5979,17z")), 0);
        assertArrayEquals(new double[]{37.1765, -3.5979}, r.coords, 1e-6);
    }
}

