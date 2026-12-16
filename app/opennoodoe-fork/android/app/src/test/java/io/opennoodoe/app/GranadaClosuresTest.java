package io.opennoodoe.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import org.junit.Assume;
import org.junit.Test;

/** The web of the traffic centre of Granada, with made-up pages shaped like its own (4-dic); IBDOE_CGIM=<folder> tries saved real ones. */
public class GranadaClosuresTest {
    private static final String LIST = "<table><tr class='cab'><td>Título</td><td>Fecha fin</td><td>Tipo</td></tr>"
            + "<tr class='naranjaclaro'><td><a style='color:blue' href='../tra_corte.php?id=101&idioma=es'>Corte de tr&aacute;fico en avenida Uno</a></td>"
            + "<td>18/12/2026</td><td class='centrado'><a href='../tra_corte.php?id=101&idioma=es'><img src='x/tc02.png' alt='total'></a></td></tr>\r\n"
            + "<tr ><td><a style='color:blue' href='../tra_corte.php?id=102&idioma=es'>Corte parcial de tr&aacute;fico de calle Due&ntilde;as</a></td>"
            + "<td>7/01/2027</td><td class='centrado'><a href='../tra_corte.php?id=102&idioma=es'><img src='x/tc03.png' alt='parcial'></a></td></tr>"
            + "<tr ><td><a style='color:blue' href='../tra_corte.php?id=103&idioma=es'>Reserva de estacionamiento en placeta Tres</a></td>"
            + "<td>01/02/2027</td><td class='centrado'><a href='../tra_corte.php?id=103&idioma=es'><img src='x/tc01.png' alt='reserva'></a></td></tr></table>";

    private static final String DETAIL = "<html><body><div id=\"contenido\">\n\t<h1>Corte de tr&aacute;fico en avenida Uno</h1>\n"
            + "\t<p>Se corta el tráfico desde el martes día 27/10/26 hasta el 7/01/27.</p><p>Expediente 2026/1234L</p>\t<h3>Localización </h3>"
            + "<div id='map'></div><script>var map = L.map('map');\n\tvar marker = L.marker([37.159444353004595, -3.59810869321308]);\n"
            + "\tvar other = L.marker([40.4, -3.7]);</script></body></html>";

    @Test public void theListGivesTitleKindAndEnd() {
        List<GranadaClosures.Row> rows = GranadaClosures.parseList(LIST);
        assertEquals(3, rows.size());
        GranadaClosures.Row a = rows.get(0), b = rows.get(1), c = rows.get(2);
        assertEquals("101", a.id);
        assertEquals("Corte de tráfico en avenida Uno", a.title);
        assertEquals("total", a.kind);
        assertEquals(GranadaClosures.dayStart(19, 12, 2026), a.until); // the whole last day
        assertEquals("parcial", b.kind);
        assertEquals("Corte parcial de tráfico de calle Dueñas", b.title);
        assertEquals("reserva", c.kind);
        assertTrue(GranadaClosures.matters(a.kind) && GranadaClosures.matters(b.kind));
        assertFalse(GranadaClosures.matters(c.kind) || GranadaClosures.matters("ninguno") || GranadaClosures.matters(""));
        assertTrue(GranadaClosures.avoids("total"));
        assertFalse(GranadaClosures.avoids("parcial") || GranadaClosures.avoids("horario") || GranadaClosures.avoids("puntual") || GranadaClosures.avoids("procesion"));
    }

    @Test public void thePageGivesTheStartAndItsPointInGranada() {
        GranadaClosures.Detail d = GranadaClosures.parseDetail(DETAIL);
        assertEquals(GranadaClosures.dayStart(27, 10, 2026), d.from); // the earliest date of the text ("2026/1234" is no date)
        assertEquals(1, d.points.size()); // the point in Madrid is not one of Granada
        assertEquals(37.159444353004595, d.points.get(0)[0], 1e-12);
        List<Closures.Closure> l = GranadaClosures.closures(GranadaClosures.parseList(LIST).get(0), d);
        assertEquals(1, l.size());
        Closures.Closure c = l.get(0);
        assertEquals("gr101-0", c.id);
        assertEquals("101", GranadaClosures.cityId(c.id));
        assertTrue(c.avoid);
        assertFalse(c.oneWay());
        assertEquals("total", c.kind);
        assertTrue(c.activeAt(GranadaClosures.dayStart(1, 12, 2026)));
        assertFalse(c.activeAt(GranadaClosures.dayStart(26, 10, 2026)));
        assertFalse(c.activeAt(GranadaClosures.dayStart(19, 12, 2026)));
    }

    @Test public void aPageWithoutItsPartsGivesNothing() {
        GranadaClosures.Detail d = GranadaClosures.parseDetail("<html>Error</html>");
        assertEquals(0, d.from);
        assertTrue(d.points.isEmpty());
        assertTrue(GranadaClosures.parseList("<html>Mantenimiento</html>").isEmpty());
    }

    @Test public void theStreetOfATitleForTheVoice() {
        assertEquals("avenida Don Bosco", GranadaClosures.street("Corte de tráfico en avenida Don Bosco"));
        assertEquals("calle Ruiseñor", GranadaClosures.street("Corte de tráfico de calle Ruiseñor"));
        assertEquals("calle Doctor Martín Lagos, calle Tejeiro", GranadaClosures.street("Corte de tráfico y supresión de estacionamiento en calle Doctor Martín Lagos, calle Tejeiro"));
        assertEquals("camino de Ronda", GranadaClosures.street("Corte parcial de tráfico en Camino de Ronda"));
        assertEquals("Gran Vía de Colón", GranadaClosures.street("Corte de tráfico en Gran Vía de Colón"));
        assertEquals("calle Ancha de Capuchinos", GranadaClosures.street("Corte de tráfico en calle Ancha de Capuchinos "));
        assertEquals("", GranadaClosures.street("Procesión 7 de diciembre"));
        Incidents.Incident i = GranadaClosures.incidents(GranadaClosures.closures(GranadaClosures.parseList(LIST).get(0), GranadaClosures.parseDetail(DETAIL)),
                GranadaClosures.dayStart(1, 12, 2026)).get(0);
        assertEquals("Atención: corte total de tráfico a 300 metros, en avenida Uno.", Incidents.spoken(i, 300));
        assertEquals(GranadaClosures.REACH, i.reach, 0);
        Incidents.Incident dgt = new Incidents.Incident("x", "obras", "A-92", "", new double[]{0}, new double[]{0}, false);
        assertEquals("Atención: obras a 2 kilómetros, en la A-92.", Incidents.spoken(dgt, 2000));
    }

    /** An event names no street: the voice says its title, not a bare «corte de tráfico a 200 metros». */
    @Test public void anEventIsSaidByItsTitle() {
        long now = GranadaClosures.dayStart(16, 12, 2026);
        java.util.List<Closures.Closure> list = java.util.Arrays.asList(
                new Closures.Closure("gr1-0", 37.15, -3.6, -1, "Cabalgata Papá Noel Zaidín", 0, now + 86_400_000L, Closures.GRANADA, false, "civico"),
                new Closures.Closure("gr2-0", 37.15, -3.6, -1, "Carrera Nocturna y de Disfraces Granada - 34 Edición 2026", 0, now + 86_400_000L, Closures.GRANADA, false, "deportivo"),
                new Closures.Closure("gr3-0", 37.15, -3.6, -1, "Procesión 7 de diciembre", 0, now + 86_400_000L, Closures.GRANADA, false, "procesion"));
        java.util.List<Incidents.Incident> inc = GranadaClosures.incidents(list, now);
        assertEquals("Atención: Cabalgata Papá Noel Zaidín, corte de tráfico a 200 metros.", Incidents.spoken(inc.get(0), 200));
        assertEquals("Atención: Carrera Nocturna y de Disfraces Granada, 34 Edición 2026, corte de tráfico a 300 metros.", Incidents.spoken(inc.get(1), 300));
        assertEquals("Atención: Procesión 7 de diciembre a 300 metros.", Incidents.spoken(inc.get(2), 300));
        // a parking reservation filed as «cívico» is not a closure
        assertFalse(GranadaClosures.matters("civico", "Reserva zona de estacionamiento en calle Chueca"));
        assertTrue(GranadaClosures.matters("civico", "Cabalgata Papá Noel Zaidín"));
    }

    @Test public void entities() {
        assertEquals("Dílar, Dueñas & «Ñ» 1ª", GranadaClosures.unescape("D&iacute;lar, Due&ntilde;as &amp; &#171;&Ntilde;&#187; 1&ordf;"));
    }

    /** IBDOE_CGIM=<folder with lista.html and corte_*.html saved from the web>: what the real pages give. */
    @Test public void realPagesWhenGiven() throws Exception {
        String dir = System.getenv("IBDOE_CGIM");
        Assume.assumeTrue(dir != null);
        String list = new String(Files.readAllBytes(Paths.get(dir, "lista.html")), StandardCharsets.UTF_8);
        List<GranadaClosures.Row> rows = GranadaClosures.parseList(list);
        System.out.println("rows: " + rows.size());
        int matter = 0;
        for (GranadaClosures.Row r : rows) if (GranadaClosures.matters(r.kind)) matter++;
        System.out.println("that matter: " + matter);
        assertTrue(rows.size() > 10);
        for (String id : new String[]{"6579", "7039"}) {
            GranadaClosures.Detail d = GranadaClosures.parseDetail(new String(Files.readAllBytes(Paths.get(dir, "corte_" + id + ".html")), StandardCharsets.UTF_8));
            System.out.println(id + ": from " + new java.util.Date(d.from) + ", points " + d.points.size());
            assertEquals(1, d.points.size());
            assertTrue(d.from > 0);
        }
    }
}
