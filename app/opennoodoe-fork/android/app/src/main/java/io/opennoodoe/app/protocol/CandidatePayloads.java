package io.opennoodoe.app.protocol;

import java.io.ByteArrayOutputStream;

/** Payload of the navigation notification (command 0x08, 42 bytes). Layout read from the stock app and checked on the bike. */
public final class CandidatePayloads {
    private CandidatePayloads() {
    }

    public static byte[] navigation(long distance, int blockCount, int icon,
            int nextTurnFileId, int currentRoadFileId, int nextRoadFileId,
            int overallFileId, int bestFitFileId, int bestFitX, int bestFitY,
            int map2dFileId, int map2dX, int map2dY, int nextTurnX, int nextTurnY,
            boolean leftDriving, boolean nightMode, int speedLimit, int speedLimitUnit,
            boolean nearCamera, int cameraDistance, int angle, int iconAfterTurn) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        writeU32(output, distance);
        writeU16(output, blockCount);
        output.write(icon & 0xFF);
        writeU16(output, nextTurnFileId);
        writeU16(output, currentRoadFileId);
        writeU16(output, nextRoadFileId);
        writeU16(output, overallFileId);
        writeU16(output, bestFitFileId);
        writeU16(output, bestFitX);
        writeU16(output, bestFitY);
        writeU16(output, map2dFileId);
        writeU16(output, map2dX);
        writeU16(output, map2dY);
        writeU16(output, nextTurnX);
        writeU16(output, nextTurnY);
        output.write(leftDriving ? 1 : 0);
        output.write(nightMode ? 1 : 0);
        writeU16(output, speedLimit);
        output.write(speedLimitUnit & 0xFF);
        output.write(nearCamera ? 1 : 0);
        writeU16(output, cameraDistance);
        writeU16(output, angle);
        output.write(iconAfterTurn & 0xFF);
        return output.toByteArray();
    }

    /* ---- Pop-ups (formats checked against the stock app in pruebas1; restored from the mapa3 backup) ---- */

    public static String truncateUtf8(String value, int maxBytes) {
        if (value == null) return "";
        byte[] encoded = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (encoded.length <= maxBytes) return value;
        int end = maxBytes;
        while (end > 0 && (encoded[end] & 0xC0) == 0x80) end--;
        return new String(encoded, 0, end, java.nio.charset.StandardCharsets.UTF_8);
    }

    public static byte[] appNotification(String appId, String appName, String notification) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        writeString16(output, appId, java.nio.charset.StandardCharsets.US_ASCII);
        writeString16(output, appName, java.nio.charset.StandardCharsets.UTF_8);
        writeString16(output, notification, java.nio.charset.StandardCharsets.UTF_8);
        return output.toByteArray();
    }

    /** status 1 = incoming, 2 = incoming stopped, 3 = missed (stock enum). */
    public static byte[] call(int status, String caller) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(status & 0xFF);
        writeString16(output, caller, java.nio.charset.StandardCharsets.UTF_8);
        return output.toByteArray();
    }

    public static byte[] sms(String caller, String message) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        writeString16(output, caller, java.nio.charset.StandardCharsets.UTF_8);
        writeString16(output, message, java.nio.charset.StandardCharsets.UTF_8);
        return output.toByteArray();
    }

    /** 51 bytes: location (len + 32 padded), AQI, temperature (wire unit assumed Fahrenheit), condition 0..8, 3 forecasts. */
    public static byte[] weather(String location, int aqi, int currentTemp, int condition,
            int[] forecastTemps, int[] forecastConditions) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] name = location.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (name.length > 32) throw new IllegalArgumentException("location exceeds 32 bytes");
        output.write(name.length);
        output.write(name, 0, name.length);
        for (int i = name.length; i < 32; i++) output.write(0);
        writeU16(output, aqi);
        writeU16(output, currentTemp);
        writeU16(output, condition);
        for (int i = 0; i < 3; i++) {
            writeU16(output, forecastTemps[i]);
            writeU16(output, forecastConditions[i]);
        }
        return output.toByteArray();
    }

    private static void writeString16(ByteArrayOutputStream output, String value, java.nio.charset.Charset charset) {
        byte[] encoded = value == null ? new byte[0] : value.getBytes(charset);
        writeU16(output, encoded.length);
        output.write(encoded, 0, encoded.length);
    }

    private static void writeU16(ByteArrayOutputStream output, int value) {
        output.write(value & 0xFF);
        output.write((value >>> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream output, long value) {
        output.write((int) value & 0xFF);
        output.write((int) (value >>> 8) & 0xFF);
        output.write((int) (value >>> 16) & 0xFF);
        output.write((int) (value >>> 24) & 0xFF);
    }
}
