package io.opennoodoe.app;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class PlacesTest {
    @Test public void encodesAndDecodesWithoutLosingAnything() {
        List<Places.Place> l = new ArrayList<>();
        l.add(new Places.Place(Places.HOME, "Casa\tcon tab", 37.1, -3.6, null));
        l.add(new Places.Place(Places.ROUTE, "Sierra de Gúdar", 0, 0, "Sierra de Gúdar.gpx"));
        List<Places.Place> back = Places.decode(Places.encode(l));
        assertEquals(2, back.size());
        assertEquals("Casa con tab", back.get(0).name);
        assertEquals(37.1, back.get(0).lat, 1e-6);
        assertEquals("Sierra de Gúdar.gpx", back.get(1).file);
        assertTrue(Places.decode("basura\nmas basura\tx\ty\tz").isEmpty());
    }

    @Test public void recentsPutTheNewOneFirstWithoutRepeating() {
        List<Places.Place> l = new ArrayList<>();
        l = Places.addRecent(l, new Places.Place(Places.DEST, "A", 37.0, -3.0, null), 3);
        l = Places.addRecent(l, new Places.Place(Places.DEST, "B", 37.1, -3.0, null), 3);
        l = Places.addRecent(l, new Places.Place(Places.DEST, "A otra vez", 37.00005, -3.0, null), 3); // 5 m: the same place
        assertEquals(2, l.size());
        assertEquals("A otra vez", l.get(0).name);
        l = Places.addRecent(l, new Places.Place(Places.DEST, "C", 37.2, -3.0, null), 3);
        l = Places.addRecent(l, new Places.Place(Places.DEST, "D", 37.3, -3.0, null), 3);
        assertEquals(3, l.size());
        assertEquals("D", l.get(0).name);
    }

    @Test public void homeAndWorkAreOneEachAndGoFirst() {
        List<Places.Place> l = new ArrayList<>();
        l = Places.putFavourite(l, new Places.Place(Places.FAV, "Taller", 37.2, -3.5, null));
        l = Places.putFavourite(l, new Places.Place(Places.WORK, "Oficina", 37.1, -3.6, null));
        l = Places.putFavourite(l, new Places.Place(Places.HOME, "Casa vieja", 37.0, -3.6, null));
        l = Places.putFavourite(l, new Places.Place(Places.HOME, "Casa nueva", 37.05, -3.6, null));
        assertEquals(3, l.size());
        assertEquals("Casa nueva", l.get(0).name);
        assertEquals(Places.WORK, l.get(1).kind);
        assertEquals("Taller", l.get(2).name);
        l = Places.remove(l, l.get(2));
        assertEquals(2, l.size());
        assertNull(Places.find(l, Places.FAV));
    }
}
