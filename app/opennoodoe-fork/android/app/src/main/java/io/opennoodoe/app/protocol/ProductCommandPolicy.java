package io.opennoodoe.app.protocol;

/** Outbound command boundary for the local dashboard utility. */
public final class ProductCommandPolicy {
    private ProductCommandPolicy() {}

    /**
     * Commands that are always allowed (read-only information and the phone status the display expects):
     * 0x05 device info and 0x0C riding information (READ, empty), 0x02 mobile status (WRITE).
     * Nothing else leaves the phone unless the navigation switch is on (see allowsNavigationExperimental).
     */
    public static boolean allows(int command, int attribute, byte[] payload) {
        if (payload == null) return false;
        switch (command) {
            case 0x05:
            case 0x0C:
                return attribute == CommandFrame.READ && payload.length == 0;
            case 0x02:
                return attribute == CommandFrame.WRITE;
            default:
                return false;
        }
    }

    /* ---- Experimental navigation / 2D map test (command 0x08 + DATA task at location 0x0100) ---- */
    public static final int NAV_LOCATION = 0x0100;
    /** Same cap the stock app applies to every navigation image it uploads (ImageGenerator.getFile). */
    public static final int NAV_MAX_FILE_BYTES = 40960;
    public static final int NAV_MAX_DATA_CHUNK = 11816;
    public static final int NAV_PAYLOAD_BYTES = 42;
    /** The stock app discards map points outside a circle of radius 210 around (240,240). */
    public static final int NAV_POINT_CENTER = 240;
    public static final int NAV_POINT_RADIUS = 210;

    /**
     * Experimental boundary for the navigation test, enabled by the user for command 0x08 only.
     * Accepts nothing else than:
     *  0x0A WRITE: BEGIN / DONE / RESET of a DATA task at location 0x0100 (never any other location);
     *  0x0B WRITE: start/terminate of a file-by-id upload inside the active navigation task, 1..40960 bytes;
     *  0x0D WRITE: data chunk of the active navigation task;
     *  0x08 NOTIFY: exactly 42 bytes with plausible values; a map point must be inside the round screen.
     * navTask is the id of the navigation task that is currently open, or -1.
     */
    public static boolean allowsNavigationExperimental(int command, int attribute, byte[] payload,
            int navTask) {
        if (payload == null) return false;
        switch (command) {
            case 0x0A: {
                if (attribute != CommandFrame.WRITE || payload.length != 27) return false;
                int task = ByteCodec.u16le(payload, 0);
                int op = payload[10] & 0xFF;
                if (ByteCodec.u16le(payload, 2) != FileTransferPayloads.TYPE_DATA) return false;
                if (ByteCodec.u16le(payload, 4) != NAV_LOCATION) return false;
                if (ByteCodec.u32le(payload, 6) != 0) return false;
                for (int i = 11; i < 27; i++) if (payload[i] != 0) return false;
                if (op == FileTransferPayloads.BEGIN) return navTask < 0;
                if (op == FileTransferPayloads.DONE || op == FileTransferPayloads.RESET) {
                    return navTask >= 0 && task == navTask;
                }
                return false;
            }
            case 0x0B: {
                if (attribute != CommandFrame.WRITE || payload.length != 32 || navTask < 0) return false;
                if (ByteCodec.u16le(payload, 0) != navTask) return false;
                int op = ByteCodec.u16le(payload, 2);
                if (op != FileTransferPayloads.UPDATE && op != FileTransferPayloads.UPDATE_TERMINATE
                        && op != FileTransferPayloads.DELETE) {
                    return false;
                }
                int fileId = ByteCodec.u16le(payload, 6);
                if (fileId < 1 || fileId > 0x7FFF) return false;
                for (int i = 8; i < 22; i++) if (payload[i] != 0) return false;
                if (op == FileTransferPayloads.DELETE) {
                    // delete one file by id inside the navigation task (stock app does it before reusing an id): no data
                    return ByteCodec.u32le(payload, 22) == 0 && ByteCodec.u32le(payload, 26) == 0
                            && ByteCodec.u16le(payload, 30) == 0;
                }
                long size = ByteCodec.u32le(payload, 26);
                if (size < 1 || size > NAV_MAX_FILE_BYTES) return false;
                return ByteCodec.u16le(payload, 30) == 0;
            }
            case 0x0D:
                return attribute == CommandFrame.WRITE && navTask >= 0
                        && payload.length >= 7 && payload.length <= 6 + NAV_MAX_DATA_CHUNK
                        && ByteCodec.u16le(payload, 0) == navTask;
            case 0x08:
                return attribute == CommandFrame.NOTIFY && validNavigation(payload);
            default:
                return false;
        }
    }

    /** Read-only commands of the stock table probed by the guided test; none of them carries data in the stock app. */
    public static final int[] PROBE_READS = {0x04, 0x16, 0x19, 0x1E, 0x21, 0x22, 0x23};

    /* Caps for the pop-up tests (my own conservative choices, not device limits). */
    public static final int NOTIFICATION_MAX_APP_ID_BYTES = 64;
    public static final int NOTIFICATION_MAX_APP_NAME_BYTES = 64;
    public static final int NOTIFICATION_MAX_TEXT_BYTES = 160;
    public static final int CALLER_MAX_BYTES = 64;
    private static final int WEATHER_PAYLOAD_BYTES = 51;
    private static final int WEATHER_LOCATION_BYTES = 32;

    /**
     * Pop-ups of the stock table, WRITE only, strict structure (formats checked against the stock app in pruebas1):
     * 0x15 app notification (id ASCII, name, non-empty text), 0x13 call (status 1..3 + caller), 0x14 SMS
     * (caller + non-empty message), 0x09 weather (51 bytes).
     */
    public static boolean allowsPopup(int command, int attribute, byte[] payload) {
        if (payload == null || attribute != CommandFrame.WRITE) return false;
        switch (command) {
            case 0x15: return validStrings(payload, 0, new int[]{NOTIFICATION_MAX_APP_ID_BYTES,
                    NOTIFICATION_MAX_APP_NAME_BYTES, NOTIFICATION_MAX_TEXT_BYTES}, true, true);
            case 0x13:
                if (payload.length < 3) return false;
                int status = payload[0] & 0xFF;
                if (status < 1 || status > 3) return false;
                return validStrings(payload, 1, new int[]{CALLER_MAX_BYTES}, false, false);
            case 0x14: return validStrings(payload, 0,
                    new int[]{CALLER_MAX_BYTES, NOTIFICATION_MAX_TEXT_BYTES}, false, true);
            case 0x09: return validWeather(payload);
            default: return false;
        }
    }

    private static boolean validStrings(byte[] payload, int start, int[] caps, boolean firstAscii,
            boolean lastNotEmpty) {
        int offset = start;
        for (int i = 0; i < caps.length; i++) {
            if (offset + 2 > payload.length) return false;
            int length = ByteCodec.u16le(payload, offset);
            offset += 2;
            if (length > caps[i] || offset + length > payload.length) return false;
            if (i == 0 && firstAscii) {
                for (int j = 0; j < length; j++) {
                    if ((payload[offset + j] & 0x80) != 0) return false;
                }
            }
            if (i == caps.length - 1 && lastNotEmpty && length == 0) return false;
            offset += length;
        }
        return offset == payload.length;
    }

    private static boolean validWeather(byte[] payload) {
        if (payload.length != WEATHER_PAYLOAD_BYTES) return false;
        int location = payload[0] & 0xFF;
        if (location > WEATHER_LOCATION_BYTES) return false;
        for (int i = 1 + location; i <= WEATHER_LOCATION_BYTES; i++) {
            if (payload[i] != 0) return false;
        }
        int[] conditionOffsets = {37, 41, 45, 49};
        for (int i = 0; i < conditionOffsets.length; i++) {
            int condition = ByteCodec.u16le(payload, conditionOffsets[i]);
            boolean missing = i > 0 && condition == 255;
            if (!missing && condition > 8) return false;
        }
        return true;
    }

    /**
     * Experimental boundary for the guided probe (same user switch as navigation):
     *  READ with empty payload of the six commands in PROBE_READS (never 0x11/0x1F factory data);
     *  0x06 POI NOTIFY: type 1..9, X/Y u16 inside the round screen, place id u32 (stock layout, 9 bytes);
     *  0x07 group member NOTIFY: member id u16, X/Y u16 inside the round screen (stock layout, 6 bytes).
     */
    public static boolean allowsProbe(int command, int attribute, byte[] payload) {
        if (payload == null) return false;
        for (int read : PROBE_READS) {
            if (command == read) return attribute == CommandFrame.READ && payload.length == 0;
        }
        if (command == 0x06) {
            if (attribute != CommandFrame.NOTIFY || payload.length != 9) return false;
            int type = payload[0] & 0xFF;
            return type >= 1 && type <= 9 && insideScreen(ByteCodec.u16le(payload, 1), ByteCodec.u16le(payload, 3));
        }
        if (command == 0x07) {
            return attribute == CommandFrame.NOTIFY && payload.length == 6
                    && insideScreen(ByteCodec.u16le(payload, 2), ByteCodec.u16le(payload, 4));
        }
        return false;
    }

    private static boolean insideScreen(int x, int y) {
        long dx = x - NAV_POINT_CENTER, dy = y - NAV_POINT_CENTER;
        return dx * dx + dy * dy <= (long) NAV_POINT_RADIUS * NAV_POINT_RADIUS;
    }

    private static boolean validNavigation(byte[] p) {
        if (p.length != NAV_PAYLOAD_BYTES) return false;
        if (ByteCodec.u32le(p, 0) > 1_000_000L) return false;           // distance (m)
        int[] fileIdOffsets = {7, 9, 11, 13, 15, 21};                    // turn, roads, overall, best-fit, 2D map
        for (int o : fileIdOffsets) if (ByteCodec.u16le(p, o) > 0x7FFF) return false;
        if (!validPoint(p, 21, 23, 25)) return false;                    // 2D map position
        if (!validPoint(p, 15, 17, 19)) return false;                    // best-fit position
        // next-turn (junction) position: the stock app never fills it, so 0,0 is also accepted with a file
        if (!(ByteCodec.u16le(p, 27) == 0 && ByteCodec.u16le(p, 29) == 0) && !validPoint(p, 7, 27, 29)) return false;
        if ((p[31] & 0xFF) > 1 || (p[32] & 0xFF) > 1 || (p[36] & 0xFF) > 1) return false;
        if (ByteCodec.u16le(p, 33) > 300 || (p[35] & 0xFF) > 1) return false;
        return ByteCodec.u16le(p, 37) <= 10_000;                         // camera distance
    }

    /** A position is only meaningful with a file; with no file it must be 0,0; otherwise inside the round screen. */
    private static boolean validPoint(byte[] p, int idOffset, int xOffset, int yOffset) {
        int id = ByteCodec.u16le(p, idOffset);
        int x = ByteCodec.u16le(p, xOffset);
        int y = ByteCodec.u16le(p, yOffset);
        if (id == 0) return x == 0 && y == 0;
        long dx = x - NAV_POINT_CENTER, dy = y - NAV_POINT_CENTER;
        return dx * dx + dy * dy <= (long) NAV_POINT_RADIUS * NAV_POINT_RADIUS;
    }



}
