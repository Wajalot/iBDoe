package io.opennoodoe.app;

import java.util.Locale;
import java.util.TreeSet;

/**
 * A pretend ELM327 with a pretend bike behind it, for the rehearsals by adb (--ez dryobd true) and the tests: it answers the same
 * text as the real adapter. The bike runs a loop of 60 s (pulls away to 70 km/h, cruises, brakes, stops) and warms up from 45 to
 * 92 °C in 90 s; it says it has the codes P0261, P0264 and P0561 stored, none pending, and does not answer the permanent ones,
 * like the AK550 on 4-dic as far as we know. Nothing here touches Bluetooth.
 */
final class FakeElm {
    private final long start;
    private final TreeSet<Integer> pids = new TreeSet<>();
    private boolean searched;
    int commands;

    FakeElm(long startMillis) {
        start = startMillis;
        for (int p : new int[]{0x01, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x20, 0x33}) pids.add(p);
    }

    /** The reply to one command, without the final prompt '>' (as the real one, it may carry "SEARCHING..." the first time). */
    String answer(String cmd, long nowMillis) {
        commands++;
        double t = (nowMillis - start) / 1000.0;
        switch (cmd) {
            case "ATZ": return "\r\rELM327 v1.5\r\r";
            case "ATI": return "ELM327 v1.5\r\r";
            case "AT@1": return "OBDII to RS232 Interpreter\r\r";
            case "ATRV": return String.format(Locale.US, "%.1fV\r\r", 13.9 + 0.2 * Math.sin(t / 7));
            case "ATDP": return "AUTO, ISO 14230-4 (KWP FAST)\r\r";
            case "ATDPN": return "A5\r\r";
            case "03": return "43 02 61 02 64 05 61\r\r";
            case "07": return "47 00 00 00 00 00 00\r\r";
            case "0A": case "0902": return "NO DATA\r\r";
            default: break;
        }
        if (cmd.startsWith("AT")) return "OK\r\r";
        if (cmd.length() != 4 || !cmd.startsWith("01")) return "?\r\r";
        int pid = Integer.parseInt(cmd.substring(2), 16);
        String pre = searched ? "" : "SEARCHING...\r";
        searched = true;
        if (pid % 0x20 == 0) { // the masks of supported PIDs
            long mask = 0;
            for (int p : pids) if (p > pid && p <= pid + 0x20) mask |= 1L << (31 - (p - pid - 1));
            if (mask == 0) return pre + "NO DATA\r\r";
            return pre + String.format(Locale.US, "41 %02X %02X %02X %02X %02X\r\r", pid, (mask >> 24) & 0xFF, (mask >> 16) & 0xFF, (mask >> 8) & 0xFF, mask & 0xFF);
        }
        if (!pids.contains(pid)) return pre + "NO DATA\r\r";
        int[] b = bytes(pid, t);
        StringBuilder s = new StringBuilder(pre).append(String.format(Locale.US, "41 %02X", pid));
        for (int v : b) s.append(String.format(Locale.US, " %02X", v & 0xFF));
        return s.append("\r\r").toString();
    }

    /** km/h of the pretend ride at `t` seconds: a loop of 60 s. */
    static double speed(double t) {
        double p = t % 60;
        if (p < 4) return 0;
        if (p < 16) return (p - 4) / 12 * 70;
        if (p < 40) return 70 + 4 * Math.sin(p);
        if (p < 52) return 70 * (52 - p) / 12;
        return 0;
    }

    private static int[] bytes(int pid, double t) {
        double v = speed(t), rpm = v < 1 ? 1150 + 30 * Math.sin(t * 3) : 1900 + v * 62, cool = Math.min(92, 45 + t * 47 / 90.0);
        double throttle = v < 1 ? 0 : (t % 60 < 16 ? 45 : 18);
        switch (pid) {
            case 0x01: return new int[]{0x03, 0x07, 0xE5, 0x00}; // warning light off, 3 stored codes
            case 0x04: return new int[]{(int) Math.round((12 + throttle * 0.8) * 255 / 100)};
            case 0x05: return new int[]{(int) Math.round(cool + 40)};
            case 0x06: return new int[]{(int) Math.round((100 + 2.3 * Math.sin(t)) * 128 / 100)};
            case 0x07: return new int[]{(int) Math.round((100 - 1.6) * 128 / 100)};
            case 0x0B: return new int[]{(int) Math.round(35 + throttle)};
            case 0x0C: { int r = (int) Math.round(rpm * 4); return new int[]{r >> 8, r & 0xFF}; }
            case 0x0D: return new int[]{(int) Math.round(v * 1.06)}; // the bike says ~6 % more, as on 15-dic
            case 0x0E: return new int[]{(int) Math.round((24 + 6 * Math.sin(t / 3) + 64) * 2)};
            case 0x0F: return new int[]{18 + 40};
            case 0x10: { int m = (int) Math.round((1 + throttle * 0.2) * 100); return new int[]{m >> 8, m & 0xFF}; }
            case 0x11: return new int[]{(int) Math.round(throttle * 255 / 100)};
            case 0x33: return new int[]{94};
            default: return new int[]{0};
        }
    }
}
