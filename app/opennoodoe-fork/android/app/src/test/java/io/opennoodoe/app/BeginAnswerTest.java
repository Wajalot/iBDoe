package io.opennoodoe.app;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class BeginAnswerTest {
    @Test
    public void theTimeTellsNotNowFromNoAnswer() {
        assertEquals(BeginAnswer.YES, BeginAnswer.of(0, 8200));
        assertEquals(BeginAnswer.NO, BeginAnswer.of(10, 3150));   // «Ahora no», 15-dic
        assertEquals(BeginAnswer.NONE, BeginAnswer.of(10, 9020)); // nobody answered, 10-dic
        assertEquals(BeginAnswer.NONE, BeginAnswer.of(10, 10_640)); // 4-dic
        assertEquals(BeginAnswer.NO, BeginAnswer.of(15, 3600));   // «Anular», 15-dic
        assertEquals(BeginAnswer.NO, BeginAnswer.of(15, 9500));   // «Anular» late is still no
        assertEquals(BeginAnswer.NONE, BeginAnswer.of(-1, 28_000)); // no reply at all
        assertEquals(BeginAnswer.OTHER, BeginAnswer.of(5, 40));   // not ready after a cut: not the rider's answer
    }
}
