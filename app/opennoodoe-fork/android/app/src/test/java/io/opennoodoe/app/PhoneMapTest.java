package io.opennoodoe.app;

import static org.junit.Assert.*;
import org.junit.Test;

public class PhoneMapTest {
    /** Dragging moves the view so that the point under the finger stays under the finger, whatever the heading of the map. */
    @Test public void theMapFollowsTheFinger() {
        double[] headings = {0, 37, 90, 180, 271.5};
        double[][] drags = {{10, 0}, {0, 10}, {-25, 40}, {120, -7}};
        for (double h : headings) {
            for (double[] d : drags) {
                NavMap.View v = new NavMap.View(1000, -500, h, 0.95);
                double pe = 1030, pn = -470;          // a point of the map
                float[] q = v.toPx(pe, pn);
                double[] m = PhoneMap.dragToMetres(v, d[0], d[1]);
                NavMap.View moved = new NavMap.View(v.ce + m[0], v.cn + m[1], h, v.mpp);
                float[] q2 = moved.toPx(pe, pn);
                assertEquals("heading " + h + " x", q[0] + d[0], q2[0], 0.01);
                assertEquals("heading " + h + " y", q[1] + d[1], q2[1], 0.01);
            }
        }
    }

    @Test public void northUpDragToTheRightShowsMoreOfTheWest() {
        double[] m = PhoneMap.dragToMetres(new NavMap.View(0, 0, 0, 2.0), 50, 0);
        assertEquals(-100, m[0], 1e-9); // the centre goes 100 m west
        assertEquals(0, m[1], 1e-9);
    }

    @Test public void turningTheMapTurnsTheView() {
        NoodoeService.NavSnap s = new NoodoeService.NavSnap();
        s.phase = NoodoeService.NavPhase.NAVIGATING;
        s.route = NavMap.Route.parseAt("<trkpt lat=\"37.15\" lon=\"-3.58\"/><trkpt lat=\"37.16\" lon=\"-3.58\"/>", NoodoeService.ORIGIN_LAT, NoodoeService.ORIGIN_LON);
        s.pos = new double[]{0, 0};
        s.heading = 350;
        assertEquals(350, PhoneMap.view(s, 1, 0, 0, 0).heading, 1e-9);
        assertEquals(20, PhoneMap.view(s, 1, 0, 0, 30).heading, 1e-9);   // heading up + 30 degrees, wrapped
        s.phase = NoodoeService.NavPhase.READY;                          // the preview is north up
        assertEquals(0, PhoneMap.view(s, 1, 0, 0, 0).heading, 1e-9);
        assertEquals(270, PhoneMap.view(s, 1, 0, 0, -90).heading, 1e-9);
    }

    @Test public void fullScreenPictureKeepsTheSizeOfTheSquareMap() {
        PhoneMap.Frame v = PhoneMap.frameFor(1080, 2400, 2.625f, 0, 100, 0, 0);     // upright
        assertEquals(480, v.w);
        assertEquals(1067, v.h);
        assertTrue(v.free.top > 100 && v.free.top < 200);                       // below the turn card
        assertTrue(v.free.bottom > 1000 && v.free.bottom < v.h);                // down to the bottom: no bar across
        assertEquals(240, v.riderX, 0.5);
        assertTrue(v.riderY > (v.free.top + v.free.bottom) / 2 && v.riderY < v.free.bottom); // low: more road ahead
        PhoneMap.Frame h = PhoneMap.frameFor(2400, 1080, 2.625f, 100, 0, 0, 0);     // on its side
        assertEquals(1067, h.w);
        assertEquals(480, h.h);
        assertTrue(h.free.left > 350);                                          // right of the cards
        assertTrue(h.riderX > h.w / 2f);
        assertTrue(h.free.barY < h.free.bottom && h.free.northY > h.free.top);
    }
}
