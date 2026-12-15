package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * OBD2 through an ELM327-type Bluetooth adapter, READ ONLY (design of 15-dic): the text protocol, the data the app shows and records,
 * and the fault codes. No Android classes, so all of it is tested on the PC.
 * <p>
 * {@link #allowed} is the single gate for what reaches the adapter: its set-up commands (AT...), "current data" (mode 01), the fault
 * codes stored, pending and permanent (modes 03, 07, 0A: they only READ) and the VIN (0902). Never mode 04 (it clears the codes and
 * switches the warning light off), nor tests, nor writing. ObdLink throws before sending anything else.
 */
final class Obd {
    private Obd() {}

    private static final Pattern ALLOWED = Pattern.compile(
            "^(ATZ|ATE0|ATL0|ATS1|ATH0|ATI|AT@1|ATRV|ATDP|ATDPN|ATAT1|ATSP[0-9]|01[0-9A-F]{2}|03|07|0A|0902)$");

    /** True only for the commands iBDoe may send to the adapter (upper case, no spaces). */
    static boolean allowed(String command) {
        return command != null && ALLOWED.matcher(command).matches();
    }

    // ---------------------------------------------------------------- the data (fixed list, from our tests with Car Scanner)

    /** One of the data the app reads: what it is, its unit and how it comes from the bytes of the answer. */
    static final class Data {
        final String key, name, unit, csv;
        final int pid; // -1: the voltage, measured by the adapter (ATRV), not by the engine unit
        final int decimals;

        Data(String key, String name, String unit, String csv, int pid, int decimals) {
            this.key = key; this.name = name; this.unit = unit; this.csv = csv; this.pid = pid; this.decimals = decimals;
        }

        /** The value for the screen: Spanish decimals, the sign where it means something, "—" when unknown. */
        String format(double v) {
            if (Double.isNaN(v)) return "—";
            String s = decimals == 0 ? String.format(Locale.US, "%,d", Math.round(v)).replace(',', '.')
                    : String.format(Locale.US, "%." + decimals + "f", v).replace('.', ',');
            if (signed && v > 0) s = "+" + s;
            if (signed && v < 0) s = "−" + s.substring(1);
            return s;
        }

        boolean signed;
    }

    static final Data RPM = new Data("rpm", "Revoluciones", "rpm", "rpm", 0x0C, 0),
            SPEED = new Data("vel", "Velocidad (moto)", "km/h", "vel_moto_kmh", 0x0D, 0),
            COOLANT = new Data("ref", "Refrigerante", "°C", "refrigerante_c", 0x05, 0),
            BATTERY = new Data("bat", "Batería", "V", "bateria_v", -1, 1),
            THROTTLE = new Data("mar", "Mariposa", "%", "mariposa_pct", 0x11, 0),
            LOAD = new Data("car", "Carga del motor", "%", "carga_pct", 0x04, 0),
            INTAKE = new Data("adm", "Aire de admisión", "°C", "aire_admision_c", 0x0F, 0),
            MAP = new Data("col", "Presión del colector", "kPa", "colector_kpa", 0x0B, 0),
            BARO = new Data("atm", "Presión atmosférica", "kPa", "atmosferica_kpa", 0x33, 0),
            MAF = new Data("cau", "Caudal de aire", "g/s", "caudal_aire_gs", 0x10, 1),
            ADVANCE = new Data("ava", "Avance del encendido", "°", "avance_grados", 0x0E, 0),
            SHORT_TRIM = new Data("mzc", "Mezcla corta", "%", "mezcla_corta_pct", 0x06, 1),
            LONG_TRIM = new Data("mzl", "Mezcla larga", "%", "mezcla_larga_pct", 0x07, 1);

    static {
        SHORT_TRIM.signed = true;
        LONG_TRIM.signed = true;
    }

    /** All of them, in the order of the screens and of the columns of a recording. */
    static final Data[] ALL = {RPM, SPEED, COOLANT, BATTERY, THROTTLE, LOAD, INTAKE, MAP, BARO, MAF, ADVANCE, SHORT_TRIM, LONG_TRIM};

    /** Shown on the phone mount until the rider chooses: revs, speed, coolant, battery, throttle and load. */
    static final String DEFAULT_SHOWN = "rpm,vel,ref,bat,mar,car";

    static int index(Data d) {
        for (int i = 0; i < ALL.length; i++) if (ALL[i] == d) return i;
        return -1;
    }

    static Data byKey(String key) {
        for (Data d : ALL) if (d.key.equals(key)) return d;
        return null;
    }

    /** The value of a mode-01 answer (SAE J1979 formulas), NaN when the bytes are not enough. */
    static double decode(int pid, int[] d) {
        if (d == null || d.length == 0) return Double.NaN;
        int a = d[0], b = d.length > 1 ? d[1] : -1;
        switch (pid) {
            case 0x0C: return b < 0 ? Double.NaN : (a * 256 + b) / 4.0;
            case 0x0D: return a;
            case 0x05: case 0x0F: return a - 40;
            case 0x11: case 0x04: return a * 100 / 255.0;
            case 0x0B: case 0x33: return a;
            case 0x10: return b < 0 ? Double.NaN : (a * 256 + b) / 100.0;
            case 0x0E: return a / 2.0 - 64;
            case 0x06: case 0x07: return a * 100 / 128.0 - 100;
            default: return Double.NaN;
        }
    }

    /** "14.1V" (or "14,1V", "12.6 V") from ATRV; NaN if it is not a voltage. */
    static double volts(String raw) {
        for (String l : lines(raw)) {
            java.util.regex.Matcher m = Pattern.compile("^(\\d{1,2}(?:[.,]\\d{1,2})?)\\s*V$").matcher(l.toUpperCase(Locale.ROOT));
            if (m.matches()) return Double.parseDouble(m.group(1).replace(',', '.'));
        }
        return Double.NaN;
    }

    // ---------------------------------------------------------------- answers of the adapter

    /** The lines of a reply without the prompt and "SEARCHING..."/"BUS INIT" noise. */
    static List<String> lines(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String l : raw.replace('>', '\n').replace('\r', '\n').split("\n")) {
            String t = l.trim();
            if (t.isEmpty() || t.startsWith("SEARCHING") || t.startsWith("BUS INIT")) continue;
            out.add(t);
        }
        return out;
    }

    /** The bytes of a line of hex ("41 0C 1A F8" or "410C1AF8"); null if the line is not hex (a message, an echo with letters...). */
    static int[] hexBytes(String line) {
        List<Integer> b = new ArrayList<>();
        for (String tok : line.trim().split("\\s+")) {
            if (tok.isEmpty() || tok.length() % 2 != 0 || !tok.matches("[0-9A-Fa-f]+")) return null;
            for (int i = 0; i < tok.length(); i += 2) b.add(Integer.parseInt(tok.substring(i, i + 2), 16));
        }
        if (b.isEmpty()) return null;
        int[] out = new int[b.size()];
        for (int i = 0; i < out.length; i++) out[i] = b.get(i);
        return out;
    }

    /** Data bytes of a mode-01 answer for `pid` ("41 0C 1A F8" -> {0x1A, 0xF8}), or null when the reply holds no answer for it. */
    static int[] data(String raw, int pid) {
        for (String line : lines(raw)) {
            int[] b = hexBytes(line);
            if (b == null) continue;
            for (int i = 0; i + 1 < b.length; i++) {
                if (b[i] == 0x41 && b[i + 1] == pid) {
                    int[] d = new int[b.length - i - 2];
                    System.arraycopy(b, i + 2, d, 0, d.length);
                    return d;
                }
            }
        }
        return null;
    }

    /** "NO DATA", "UNABLE TO CONNECT", "?", errors of the bus: the engine unit did not give an answer. */
    static boolean noAnswer(String raw) {
        for (String l : lines(raw)) if (hexBytes(l) != null) return false;
        return true;
    }

    /** PIDs the bike says it supports, from the answers to 0100, 0120, 0140...: a bit mask of 4 bytes each, 0x20 apart. */
    static List<Integer> supported(int base, int[] d) {
        List<Integer> out = new ArrayList<>();
        if (d == null || d.length < 4) return out;
        for (int i = 0; i < 32; i++) {
            if (((d[i / 8] >> (7 - (i % 8))) & 1) != 0) out.add(base + i + 1);
        }
        return out;
    }

    /** The protocol number of ATDPN ("A6" = automatic, found 6; "5"), or -1. */
    static int protocol(String raw) {
        for (String l : lines(raw)) {
            String t = l.trim().toUpperCase(Locale.ROOT);
            if (t.startsWith("A")) t = t.substring(1);
            if (t.matches("[0-9A-C]")) return Integer.parseInt(t, 16);
        }
        return -1;
    }

    /** Protocols 6 to 9 (and the user ones, A-C) are CAN: their fault-code answers carry a count byte. */
    static boolean isCan(int protocol) { return protocol >= 6; }

    /** Names of the OBD2 protocols for the screen and the log (ELM327 numbering). */
    static String protocolName(int p) {
        switch (p) {
            case 1: return "SAE J1850 PWM";
            case 2: return "SAE J1850 VPW";
            case 3: return "ISO 9141-2";
            case 4: return "ISO 14230-4 KWP (inicio lento)";
            case 5: return "ISO 14230-4 KWP (inicio rápido)";
            case 6: return "ISO 15765-4 CAN 11 bits 500 kbaud";
            case 7: return "ISO 15765-4 CAN 29 bits 500 kbaud";
            case 8: return "ISO 15765-4 CAN 11 bits 250 kbaud";
            case 9: return "ISO 15765-4 CAN 29 bits 250 kbaud";
            default: return p < 0 ? "desconocido" : "protocolo " + p;
        }
    }

    // ---------------------------------------------------------------- fault codes

    /** Warning light and number of stored codes, from the answer to 0101; null when there is none. {mil 0/1, count}. */
    static int[] monitor(String raw) {
        int[] d = data(raw, 0x01);
        if (d == null || d.length < 1) return null;
        return new int[]{(d[0] & 0x80) != 0 ? 1 : 0, d[0] & 0x7F};
    }

    /** "P0261" from its two bytes: the first two bits are the letter (P, C, B, U). */
    static String code(int a, int b) {
        return String.valueOf("PCBU".charAt((a >> 6) & 3)) + ((a >> 4) & 3) + Integer.toHexString(a & 0xF).toUpperCase(Locale.ROOT)
                + Integer.toHexString((b >> 4) & 0xF).toUpperCase(Locale.ROOT) + Integer.toHexString(b & 0xF).toUpperCase(Locale.ROOT);
    }

    /**
     * The codes in the answer to mode 03 (stored), 07 (pending) or 0A (permanent). On CAN the answer is "43 n c1 c1 c2 c2..." (n = how
     * many), long ones come in numbered lines ("0: 43 04 ...", "1: ..."); on the older protocols "43 c1 c1 c2 c2 c3 c3" per line,
     * padded with 00 00. `can` null: guessed from the length (after the 43, an odd number of bytes means there is a count byte).
     * Null when the reply holds no answer to that mode (NO DATA, an error); an empty list when it says there are none.
     */
    static List<String> dtcs(String raw, int mode, Boolean can) {
        int svc = 0x40 + mode;
        List<int[]> messages = new ArrayList<>();
        List<Integer> joined = null;
        for (String line : lines(raw)) {
            String t = line.trim();
            java.util.regex.Matcher frame = Pattern.compile("^([0-9A-Fa-f])\\s*:\\s*(.*)$").matcher(t);
            if (frame.matches()) { // a numbered line of a long CAN answer: they make one message together
                int[] b = hexBytes(frame.group(2));
                if (b == null) continue;
                if (joined == null) joined = new ArrayList<>();
                for (int v : b) joined.add(v);
                continue;
            }
            if (t.matches("[0-9A-Fa-f]{3}")) continue; // the length line ("00E") before the numbered ones
            int[] b = hexBytes(t);
            if (b != null) messages.add(b);
        }
        if (joined != null) {
            int[] b = new int[joined.size()];
            for (int i = 0; i < b.length; i++) b[i] = joined.get(i);
            messages.add(b);
        }
        Set<String> codes = new LinkedHashSet<>();
        boolean answered = false;
        for (int[] b : messages) {
            int i = 0;
            while (i < b.length && b[i] != svc) i++;
            if (i >= b.length) continue;
            answered = true;
            int rest = b.length - i - 1;
            boolean withCount = can != null ? can : rest % 2 == 1;
            int from = i + 1, pairs = rest / 2;
            if (withCount) {
                pairs = Math.min(b[i + 1], (rest - 1) / 2);
                from = i + 2;
            }
            for (int k = 0; k < pairs; k++) {
                int a = b[from + 2 * k], c = b[from + 2 * k + 1];
                if (a == 0 && c == 0) continue;
                codes.add(code(a, c));
            }
        }
        return answered ? new ArrayList<>(codes) : null;
    }
}
