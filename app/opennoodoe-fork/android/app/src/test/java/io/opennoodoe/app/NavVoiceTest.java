package io.opennoodoe.app;

import static org.junit.Assert.*;

import org.junit.Test;

public final class NavVoiceTest {
    @Test public void roundaboutSaysTheExit() {
        assertEquals("En 500 metros, en la rotonda, toma la segunda salida", NavVoice.phrase(27, 2, 500));
        assertEquals("En la rotonda, toma la tercera salida", NavVoice.phrase(27, 3, 30));
    }

    @Test public void turnsAndKeeps() {
        assertEquals("En 150 metros, gira a la derecha", NavVoice.phrase(24, 0, 150));
        assertEquals("Gira a la izquierda", NavVoice.phrase(22, 0, 30));
        assertEquals("En 500 metros, gira ligeramente a la derecha", NavVoice.phrase(30, 0, 500));
        assertEquals("En 150 metros, mantente a la izquierda", NavVoice.phrase(17, 0, 150));
        assertEquals("En 150 metros, gira bruscamente a la izquierda", NavVoice.phrase(13, 0, 150));
        assertEquals("En 500 metros, haz un cambio de sentido", NavVoice.phrase(40, 0, 500));
        assertEquals("Has llegado a tu destino", NavVoice.phrase(2, 0, 30));
    }

    @Test public void announcesEachThresholdOnceAndNotWhenLate() {
        int announced = 0;
        assertEquals(-1, NavVoice.pick(900, announced));
        assertEquals(0, NavVoice.pick(480, announced));      // 500
        announced |= 1;
        assertEquals(-1, NavVoice.pick(470, announced));     // already said
        assertEquals(1, NavVoice.pick(140, announced));      // 150
        announced |= 2;
        assertEquals(2, NavVoice.pick(28, announced));       // 30
        assertEquals(-1, NavVoice.pick(10, 0));              // too late for anything
        assertEquals(-1, NavVoice.pick(60, 0));              // between thresholds
    }

    @Test public void chainsUpToTwoCloseManoeuvres() {
        assertEquals("Gira ligeramente a la derecha, y después en la rotonda, toma la tercera salida",
                NavVoice.phraseChain(31, 0, 30, new int[][]{{27, 3}}));
        assertEquals("En la rotonda, toma la segunda salida, y después gira ligeramente a la derecha, y luego en la rotonda, toma la tercera salida",
                NavVoice.phraseChain(27, 2, 30, new int[][]{{31, 0}, {27, 3}, {24, 0}}));
        assertEquals("En 150 metros, gira a la derecha", NavVoice.phraseChain(24, 0, 150, new int[][]{{2, 0}})); // destination not appended
    }
}
