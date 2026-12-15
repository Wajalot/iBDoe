package io.opennoodoe.app;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public final class ObdTest {
    @Test public void onlyReadingIsEverSent() {
        for (String ok : new String[]{"ATZ", "ATE0", "ATL0", "ATS1", "ATH0", "ATI", "AT@1", "ATRV", "ATDP", "ATDPN", "ATAT1", "ATSP0", "ATSP9",
                "0100", "010C", "01A0", "03", "07", "0A", "0902"})
            assertTrue(ok, Obd.allowed(ok));
        // 04 clears the codes and switches the light off: never. Nor tests (08), other services (10, 11, 22, 27, 2E, 31, 3E...),
        // nor adapter commands that write its memory or change the bus (ATWS, ATPP, ATBRD, ATMA, ATSH...).
        for (String bad : new String[]{"04", "0400", "08", "0800", "05", "06", "09", "0904", "0903", "02", "0200", "22F190", "2101", "2E0101",
                "3101", "3E00", "1003", "1101", "11 01", "27", "ATWS", "ATPP FF SV 00", "ATBRD 23", "ATMA", "ATSH7E0", "ATSP", "ATSPA0",
                "AT D", "010", "01000", "03 ", " 03", "0a", "", null})
            assertFalse(String.valueOf(bad), Obd.allowed(bad));
    }

    @Test public void decodesTheDataWithTheStandardFormulas() {
        assertEquals(1726.0, Obd.decode(0x0C, new int[]{0x1A, 0xF8}), 0.01);
        assertEquals(60.0, Obd.decode(0x0D, new int[]{60}), 0);
        assertEquals(50.0, Obd.decode(0x05, new int[]{90}), 0);
        assertEquals(18.0, Obd.decode(0x0F, new int[]{58}), 0);
        assertEquals(100.0, Obd.decode(0x11, new int[]{255}), 0.01);
        assertEquals(24.0, Obd.decode(0x0E, new int[]{176}), 0.01);
        assertEquals(6.2, Obd.decode(0x10, new int[]{0x02, 0x6C}), 0.001);
        assertEquals(-1.5625, Obd.decode(0x07, new int[]{126}), 1e-9);
        assertTrue(Double.isNaN(Obd.decode(0x0C, new int[]{0x1A})));
        assertTrue(Double.isNaN(Obd.decode(0x0C, null)));
        assertEquals(14.1, Obd.volts("14.1V\r\r"), 1e-9);
        assertEquals(12.6, Obd.volts("12,6 V"), 1e-9);
        assertTrue(Double.isNaN(Obd.volts("?")));
    }

    @Test public void formatsForTheScreen() {
        assertEquals("6.755", Obd.RPM.format(6755.2));
        assertEquals("14,1", Obd.BATTERY.format(14.06));
        assertEquals("+2,3", Obd.SHORT_TRIM.format(2.34));
        assertEquals("−1,6", Obd.LONG_TRIM.format(-1.56));
        assertEquals("—", Obd.COOLANT.format(Double.NaN));
        assertEquals(13, Obd.ALL.length);
        for (String k : Obd.DEFAULT_SHOWN.split(",")) assertNotNull(k, Obd.byKey(k));
    }

    @Test public void readsAnswersWithAndWithoutSpacesAndNoise() {
        assertArrayEquals(new int[]{0x1A, 0xF8}, Obd.data("41 0C 1A F8 \r\r>", 0x0C));
        assertArrayEquals(new int[]{0x1A, 0xF8}, Obd.data("SEARCHING...\r410C1AF8\r\r>", 0x0C));
        assertArrayEquals(new int[]{0x1A, 0xF8}, Obd.data("010C\r41 0C 1A F8\r", 0x0C)); // with the echo still on
        assertNull(Obd.data("NO DATA\r\r>", 0x0C));
        assertNull(Obd.data("UNABLE TO CONNECT\r\r>", 0x0C));
        assertTrue(Obd.noAnswer("NO DATA\r\r"));
        assertTrue(Obd.noAnswer("BUS INIT: ...ERROR\r"));
        assertFalse(Obd.noAnswer("41 0D 3C\r"));
        List<Integer> s = Obd.supported(0x00, new int[]{0xBE, 0x1F, 0xA8, 0x13});
        assertTrue(s.containsAll(Arrays.asList(0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x13, 0x15, 0x1C, 0x1F, 0x20)));
        assertFalse(s.contains(0x02));
        assertEquals(6, Obd.protocol("A6\r\r"));
        assertEquals(5, Obd.protocol("5"));
        assertTrue(Obd.isCan(6));
        assertFalse(Obd.isCan(5));
    }

    @Test public void faultCodesOnEveryKindOfBus() {
        assertEquals("P0261", Obd.code(0x02, 0x61));
        assertEquals("C0035", Obd.code(0x40, 0x35));
        assertEquals("B1234", Obd.code(0x92, 0x34));
        assertEquals("U0100", Obd.code(0xC1, 0x00));
        // KWP / ISO (the AK550 on 4-dic: three stored codes), padded with zeros
        assertEquals(Arrays.asList("P0261", "P0264", "P0561"), Obd.dtcs("43 02 61 02 64 05 61\r\r>", 3, false));
        assertEquals(Collections.singletonList("P0133"), Obd.dtcs("43 01 33 00 00 00 00\r", 3, null));
        assertEquals(Collections.emptyList(), Obd.dtcs("47 00 00 00 00 00 00\r", 7, false));
        // CAN: count byte; several ECUs; a long answer in numbered lines
        assertEquals(Arrays.asList("P0261", "P0264"), Obd.dtcs("43 02 02 61 02 64\r", 3, true));
        assertEquals(Arrays.asList("P0261", "P0264"), Obd.dtcs("43 02 02 61 02 64\r", 3, null));
        assertEquals(Collections.emptyList(), Obd.dtcs("43 00\r", 3, true));
        assertEquals(Arrays.asList("P0100", "P0200", "P0300", "P0400"),
                Obd.dtcs("00A\r0: 43 04 01 00 02 00\r1: 03 00 04 00 00 00 00\r", 3, true));
        assertEquals(Arrays.asList("P0171", "U0100"), Obd.dtcs("43 01 01 71\r43 01 C1 00\r", 3, true));
        // no answer is not "no codes"
        assertNull(Obd.dtcs("NO DATA\r\r>", 0x0A, null));
        assertNull(Obd.dtcs("?\r", 3, false));
        assertArrayEquals(new int[]{0, 3}, Obd.monitor("41 01 03 07 E5 00\r"));
        assertArrayEquals(new int[]{1, 2}, Obd.monitor("41 01 82 07 E5 00\r"));
        assertNull(Obd.monitor("NO DATA"));
    }

    @Test public void faultCodesSayWhatTheyAre() {
        assertEquals("Inyector del cilindro 1: circuito, nivel bajo", DtcNames.describe("P0261"));
        assertEquals("Inyector del cilindro 2: circuito, nivel bajo", DtcNames.describe("P0264"));
        assertEquals("Tensión del sistema inestable", DtcNames.describe("P0561"));
        assertEquals("Sensor de temperatura del refrigerante: entrada alta", DtcNames.describe("P0118"));
        assertEquals("Sensor de posición del cigüeñal A: rango o funcionamiento", DtcNames.describe("P0336"));
        assertTrue(DtcNames.generic("P0261"));
        assertTrue(DtcNames.generic("P2096"));
        assertTrue(DtcNames.generic("P3400"));
        assertFalse(DtcNames.generic("P1505"));
        assertFalse(DtcNames.generic("P3000"));
        assertFalse(DtcNames.generic("C1234"));
        assertTrue(DtcNames.generic("U0155"));
        assertNull(DtcNames.describe("P1505"));
        assertEquals("Motor y transmisión: código propio de la marca. Su significado está en el manual de taller de la marca.", DtcNames.text("P1505"));
        assertEquals("Encendido o fallos de encendido. iBDoe no tiene su descripción exacta.", DtcNames.text("P0399"));
        assertEquals("Chasis (frenos, ABS, suspensión…)", DtcNames.family("C0035"));
    }

    @Test public void thePretendAdapterAnswersLikeARealOne() {
        FakeElm f = new FakeElm(0);
        assertTrue(f.answer("ATZ", 0).contains("ELM327"));
        int[] mask = Obd.data(f.answer("0100", 0), 0x00);
        List<Integer> pids = Obd.supported(0, mask);
        assertTrue(pids.containsAll(Arrays.asList(0x04, 0x05, 0x0C, 0x0D, 0x11, 0x20)));
        assertTrue(Obd.supported(0x20, Obd.data(f.answer("0120", 0), 0x20)).contains(0x33));
        double rpm = Obd.decode(0x0C, Obd.data(f.answer("010C", 20_000), 0x0C));
        assertTrue(String.valueOf(rpm), rpm > 3000 && rpm < 7000);
        assertEquals(Arrays.asList("P0261", "P0264", "P0561"), Obd.dtcs(f.answer("03", 0), 3, Obd.isCan(Obd.protocol(f.answer("ATDPN", 0)))));
        assertNull(Obd.dtcs(f.answer("0A", 0), 0x0A, false));
        assertTrue(Obd.noAnswer(f.answer("0142", 0)));
    }

    @Test public void aRecordingIsWrittenReadAndSummed() throws Exception {
        File dir = Files.createTempDirectory("obdtrip").toFile();
        long start = 1_700_000_000_000L;
        File f = new File(dir, ObdTrip.fileName(start));
        assertEquals(start / 1000, ObdTrip.startOf(f) / 1000);
        ObdTrip.Recorder r = new ObdTrip.Recorder(f, start);
        double lat = 40.0;
        for (int s = 0; s <= 600; s++) { // 10 min: 36 km/h by GPS (10 m/s), the bike says 6 % more, warming 60 -> 95
            double[] v = new double[Obd.ALL.length];
            Arrays.fill(v, Double.NaN);
            v[Obd.index(Obd.SPEED)] = 36 * 1.06;
            v[Obd.index(Obd.RPM)] = 4000;
            v[Obd.index(Obd.COOLANT)] = 60 + 35.0 * s / 600;
            v[Obd.index(Obd.BATTERY)] = 14.0;
            boolean gps = s < 300 || s > 400; // a gap with no GPS
            r.row(start + s * 1000L, gps ? lat : Double.NaN, -3.7, 5, 36, v);
            lat += 10 / 111_195.0;
        }
        r.close();
        assertEquals(601, r.rows());
        List<ObdTrip.Row> rows = ObdTrip.read(f);
        assertEquals(601, rows.size());
        ObdTrip.Summary s = ObdTrip.summarize(rows);
        assertEquals(600, s.seconds);
        assertEquals(6.36, s.obdKm, 0.05);
        assertEquals(5.0, s.gpsKm, 0.1); // 500 s with GPS at 10 m/s
        assertEquals(6.0, s.diffPct, 0.2);
        assertEquals(36, s.meanGps, 0.01);
        assertEquals(4000, s.rpmMax, 0);
        assertEquals(60, s.coolMin, 0.01);
        assertEquals(95, s.coolMax, 0.01);
        assertEquals(5.7, s.coolAt80, 0.1);
        assertEquals(14.0, s.battMin, 0);
        assertEquals(ObdTrip.MAX_POINTS, s.t.length);
        assertTrue(Double.isNaN(s.gps[175])); // inside the gap
        assertFalse(Double.isNaN(s.obd[175]));
        assertTrue(ObdTrip.HEADER.startsWith("segundos,hora,lat,lon,precision_m,vel_gps_kmh,rpm,vel_moto_kmh"));
    }
}
