package io.opennoodoe.app.protocol;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Navigation / 2D map experiment (0x08 + DATA task at 0x0100). Layouts follow OpenNoodoe's docs and the
 * stock app's decompiled code (OutputCommandProcessor, ImageGenerator, AbstractGenerator.assureRange).
 * None of this is verified on the device yet.
 */
public final class ExperimentalNavigationTest {
    private static final int TASK = 7;

    private static boolean ok(int command, int attribute, byte[] payload, int navTask) {
        return ProductCommandPolicy.allowsNavigationExperimental(command, attribute, payload, navTask);
    }

    private static byte[] nav(int mapId, int x, int y) {
        return CandidatePayloads.navigation(500, 1, 3, 0, 0, 0, 0, 0, 0, 0, mapId, x, y, 0, 0,
                false, false, 0, 0, false, 0, 0, 0xFF);
    }

    private static byte[] begin(int task) {
        return FileTransferPayloads.negotiate(task, FileTransferPayloads.TYPE_DATA, 0x0100, 0,
                FileTransferPayloads.BEGIN, new byte[16]);
    }

    // ---- 0x0A: only the navigation location, only BEGIN/DONE/RESET
    @Test public void beginIsOnlyAcceptedWhenNoNavigationTaskIsOpen() {
        assertTrue(ok(0x0A, CommandFrame.WRITE, begin(TASK), -1));
        assertFalse(ok(0x0A, CommandFrame.WRITE, begin(TASK), TASK));
    }

    @Test public void doneAndResetOnlyForTheOpenTask() {
        for (int op : new int[]{FileTransferPayloads.DONE, FileTransferPayloads.RESET}) {
            byte[] close = FileTransferPayloads.negotiate(TASK, FileTransferPayloads.TYPE_DATA, 0x0100, 0, op,
                    new byte[16]);
            assertTrue(ok(0x0A, CommandFrame.WRITE, close, TASK));
            assertFalse(ok(0x0A, CommandFrame.WRITE, close, -1));
            assertFalse(ok(0x0A, CommandFrame.WRITE, close, TASK + 1));
        }
    }

    @Test public void otherLocationsTypesAndOperationsAreRejected() {
        int[] dangerous = {0x0000, 0x0200, 0x0400, 0x0600, 0x0800 /* firmware */, 0x0900, 0x0A00};
        for (int location : dangerous) {
            assertFalse("location " + location, ok(0x0A, CommandFrame.WRITE,
                    FileTransferPayloads.negotiate(TASK, FileTransferPayloads.TYPE_DATA, location, 0,
                            FileTransferPayloads.BEGIN, new byte[16]), -1));
        }
        assertFalse(ok(0x0A, CommandFrame.WRITE, FileTransferPayloads.negotiate(TASK,
                FileTransferPayloads.TYPE_FILE, 0x0100, 0, FileTransferPayloads.BEGIN, new byte[16]), -1));
        for (int op : new int[]{FileTransferPayloads.REMOVE, FileTransferPayloads.CANCEL, 0, 9}) {
            assertFalse(ok(0x0A, CommandFrame.WRITE, FileTransferPayloads.negotiate(TASK,
                    FileTransferPayloads.TYPE_DATA, 0x0100, 0, op, new byte[16]), TASK));
        }
        byte[] withSize = FileTransferPayloads.negotiate(TASK, FileTransferPayloads.TYPE_DATA, 0x0100, 5,
                FileTransferPayloads.BEGIN, new byte[16]);
        assertFalse(ok(0x0A, CommandFrame.WRITE, withSize, -1));
        byte[] content = new byte[16];
        content[3] = 1;
        assertFalse(ok(0x0A, CommandFrame.WRITE, FileTransferPayloads.negotiate(TASK,
                FileTransferPayloads.TYPE_DATA, 0x0100, 0, FileTransferPayloads.BEGIN, content), -1));
        assertFalse(ok(0x0A, CommandFrame.READ, begin(TASK), -1));
        assertFalse(ok(0x0A, CommandFrame.WRITE, new byte[26], -1));
    }

    // ---- 0x0B: file by id inside the open task, bounded size
    @Test public void fileControlByIdIsBoundedAndNeedsTheOpenTask() {
        byte[] start = FileTransferPayloads.controlByFileId(TASK, FileTransferPayloads.UPDATE, 1, 5, 0xABCDL, 30000);
        byte[] finish = FileTransferPayloads.controlByFileId(TASK, FileTransferPayloads.UPDATE_TERMINATE, 1, 5, 0xABCDL, 30000);
        assertTrue(ok(0x0B, CommandFrame.WRITE, start, TASK));
        assertTrue(ok(0x0B, CommandFrame.WRITE, finish, TASK));
        assertFalse(ok(0x0B, CommandFrame.WRITE, start, -1));
        assertFalse(ok(0x0B, CommandFrame.WRITE, start, TASK + 1));
        assertTrue(ok(0x0B, CommandFrame.WRITE, FileTransferPayloads.controlByFileId(TASK,
                FileTransferPayloads.UPDATE, 1, 5, 1, ProductCommandPolicy.NAV_MAX_FILE_BYTES), TASK));
        assertFalse(ok(0x0B, CommandFrame.WRITE, FileTransferPayloads.controlByFileId(TASK,
                FileTransferPayloads.UPDATE, 1, 5, 1, ProductCommandPolicy.NAV_MAX_FILE_BYTES + 1), TASK));
        assertFalse(ok(0x0B, CommandFrame.WRITE, FileTransferPayloads.controlByFileId(TASK,
                FileTransferPayloads.UPDATE, 1, 5, 1, 0), TASK));
        assertFalse(ok(0x0B, CommandFrame.WRITE, FileTransferPayloads.controlByFileId(TASK,
                FileTransferPayloads.DELETE, 1, 5, 1, 100), TASK));
        assertFalse(ok(0x0B, CommandFrame.WRITE, FileTransferPayloads.controlByFileId(TASK,
                FileTransferPayloads.UPDATE, 1, 0, 1, 100), TASK));          // file id 0 = unset
        assertFalse(ok(0x0B, CommandFrame.WRITE, FileTransferPayloads.controlByMd5(TASK,
                FileTransferPayloads.UPDATE, 1, new byte[16], 1, 100, "../x.jpg"), TASK)); // by path/name: no
    }

    // ---- 0x0D: data chunks of the open task
    @Test public void dataChunksNeedTheOpenTaskAndStayBounded() {
        byte[] source = new byte[40000];
        byte[] chunk = FileTransferPayloads.data(TASK, 1, source, 0, ProductCommandPolicy.NAV_MAX_DATA_CHUNK);
        assertTrue(ok(0x0D, CommandFrame.WRITE, chunk, TASK));
        assertFalse(ok(0x0D, CommandFrame.WRITE, chunk, -1));
        assertFalse(ok(0x0D, CommandFrame.WRITE, chunk, TASK + 1));
        assertFalse(ok(0x0D, CommandFrame.WRITE, FileTransferPayloads.data(TASK, 1, source, 0,
                ProductCommandPolicy.NAV_MAX_DATA_CHUNK + 1), TASK));
        assertFalse(ok(0x0D, CommandFrame.WRITE, new byte[6], TASK));
        assertFalse(ok(0x0D, CommandFrame.READ, chunk, TASK));
    }

    // ---- 0x08 NOTIFY
    @Test public void navigationPayloadIs42BytesAndMapPointMustBeOnTheRoundScreen() {
        assertEquals(42, nav(0, 0, 0).length);
        assertTrue(ok(0x08, CommandFrame.NOTIFY, nav(0, 0, 0), -1));
        assertTrue(ok(0x08, CommandFrame.NOTIFY, nav(9, 240, 240), TASK));
        assertTrue(ok(0x08, CommandFrame.NOTIFY, nav(9, 240 + 210, 240), TASK));          // on the edge
        assertFalse(ok(0x08, CommandFrame.NOTIFY, nav(9, 0, 0), TASK));                   // corner: outside the circle
        assertFalse(ok(0x08, CommandFrame.NOTIFY, nav(9, 240 + 211, 240), TASK));
        assertFalse(ok(0x08, CommandFrame.NOTIFY, nav(0, 240, 240), TASK));                // a point without a file
        assertFalse(ok(0x08, CommandFrame.NOTIFY, nav(0x8000, 240, 240), TASK));           // file id out of range
    }

    @Test public void navigationRejectsWrongAttributeLengthAndImplausibleValues() {
        assertFalse(ok(0x08, CommandFrame.WRITE, nav(0, 0, 0), TASK));
        assertFalse(ok(0x08, CommandFrame.READ, nav(0, 0, 0), TASK));
        assertFalse(ok(0x08, CommandFrame.NOTIFY, new byte[41], TASK));
        assertFalse(ok(0x08, CommandFrame.NOTIFY, new byte[43], TASK));
        assertFalse(ok(0x08, CommandFrame.NOTIFY, CandidatePayloads.navigation(2_000_000, 1, 3, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, false, false, 0, 0, false, 0, 0, 0xFF), TASK));
        assertFalse(ok(0x08, CommandFrame.NOTIFY, CandidatePayloads.navigation(500, 1, 3, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, false, false, 999, 0, false, 0, 0, 0xFF), TASK));
        assertFalse(ok(0x08, CommandFrame.NOTIFY, CandidatePayloads.navigation(500, 1, 3, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, false, false, 0, 0, true, 20_000, 0, 0xFF), TASK));
    }

    // ---- nothing else leaks through this gate
    @Test public void dangerousCommandsAreNeverAccepted() {
        int[] dangerous = {0x0F /* factory reset */, 0x10 /* firmware */, 0x11, 0x12, 0x1F, 0x05, 0x02, 0x04, 0x0E};
        for (int command : dangerous) {
            for (int attribute : new int[]{CommandFrame.READ, CommandFrame.WRITE, CommandFrame.NOTIFY}) {
                assertFalse("command 0x" + Integer.toHexString(command),
                        ok(command, attribute, new byte[27], TASK));
            }
        }
        assertFalse(ok(0x08, CommandFrame.NOTIFY, null, TASK));
    }

    // ---- the stock app's default navigation BEGIN is 16 zero bytes, which is what we send
    @Test public void beginPayloadLayout() {
        byte[] p = begin(TASK);
        assertEquals(27, p.length);
        assertEquals(TASK, ByteCodec.u16le(p, 0));
        assertEquals(FileTransferPayloads.TYPE_DATA, ByteCodec.u16le(p, 2));
        assertEquals(0x0100, ByteCodec.u16le(p, 4));
        assertEquals(FileTransferPayloads.BEGIN, p[10]);
    }
}
