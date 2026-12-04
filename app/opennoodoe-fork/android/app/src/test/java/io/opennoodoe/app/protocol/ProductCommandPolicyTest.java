package io.opennoodoe.app.protocol;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ProductCommandPolicyTest {
    private boolean allows(int id, int attr, byte[] data) {
        return ProductCommandPolicy.allows(id, attr, data);
    }

    @Test public void deviceAndRidingInfoAreReadOnly() {
        for (int id : new int[]{0x05, 0x0C}) {
            assertTrue(allows(id, CommandFrame.READ, new byte[0]));
            assertFalse(allows(id, CommandFrame.WRITE, new byte[0]));
            assertFalse(allows(id, CommandFrame.READ, new byte[3]));
        }
    }

    @Test public void mobileStatusIsWriteOnly() {
        assertTrue(allows(0x02, CommandFrame.WRITE, new byte[10]));
        assertFalse(allows(0x02, CommandFrame.READ, new byte[0]));
    }

    @Test public void everythingElseIsBlockedWithoutTheNavigationSwitch() {
        int[] others = {0x04, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x12, 0x13, 0x14,
                0x15, 0x16, 0x1F};
        for (int id : others) {
            for (int attr : new int[]{CommandFrame.READ, CommandFrame.WRITE, CommandFrame.NOTIFY}) {
                assertFalse("0x" + Integer.toHexString(id), allows(id, attr, new byte[0]));
                assertFalse("0x" + Integer.toHexString(id), allows(id, attr, new byte[27]));
            }
        }
        assertFalse(allows(0x05, CommandFrame.READ, null));
    }

    @Test public void probeNeverOpensDangerousCommands() {
        int[] never = {0x0F, 0x10, 0x11, 0x12, 0x1B, 0x1F, 0x0A, 0x0B, 0x0D, 0x0E};
        for (int id : never) {
            for (int attr : new int[]{CommandFrame.READ, CommandFrame.WRITE, CommandFrame.NOTIFY}) {
                for (byte[] data : new byte[][]{new byte[0], new byte[1], new byte[6], new byte[9], new byte[51]}) {
                    assertFalse("0x" + Integer.toHexString(id), ProductCommandPolicy.allowsProbe(id, attr, data));
                    assertFalse("0x" + Integer.toHexString(id), ProductCommandPolicy.allowsPopup(id, attr, data));
                }
            }
        }
    }

    @Test public void probeReadsAreEmptyReadsOnly() {
        for (int id : ProductCommandPolicy.PROBE_READS) {
            assertTrue(ProductCommandPolicy.allowsProbe(id, CommandFrame.READ, new byte[0]));
            assertFalse(ProductCommandPolicy.allowsProbe(id, CommandFrame.WRITE, new byte[0]));
            assertFalse(ProductCommandPolicy.allowsProbe(id, CommandFrame.READ, new byte[1]));
        }
    }

    @Test public void poiAndGroupNeedStockLayoutInsideTheScreen() {
        byte[] poi = {3, (byte) 240, 0, (byte) 240, 0, 1, 0, 0, 0};
        assertTrue(ProductCommandPolicy.allowsProbe(0x06, CommandFrame.NOTIFY, poi));
        assertFalse(ProductCommandPolicy.allowsProbe(0x06, CommandFrame.WRITE, poi));
        byte[] badType = poi.clone(); badType[0] = 10;
        assertFalse(ProductCommandPolicy.allowsProbe(0x06, CommandFrame.NOTIFY, badType));
        byte[] outside = {3, 0, 0, 0, 0, 0, 0, 0, 0};
        assertFalse(ProductCommandPolicy.allowsProbe(0x06, CommandFrame.NOTIFY, outside));
        byte[] member = {1, 0, (byte) 240, 0, (byte) 74, 1};
        assertTrue(ProductCommandPolicy.allowsProbe(0x07, CommandFrame.NOTIFY, member));
        assertFalse(ProductCommandPolicy.allowsProbe(0x07, CommandFrame.NOTIFY, new byte[6]));
    }

    @Test public void popupsUseStrictStructures() {
        assertTrue(ProductCommandPolicy.allowsPopup(0x15, CommandFrame.WRITE,
                CandidatePayloads.appNotification("a.b", "App", "hola")));
        assertFalse(ProductCommandPolicy.allowsPopup(0x15, CommandFrame.WRITE,
                CandidatePayloads.appNotification("a.b", "App", "")));
        assertTrue(ProductCommandPolicy.allowsPopup(0x13, CommandFrame.WRITE, CandidatePayloads.call(1, "X")));
        assertFalse(ProductCommandPolicy.allowsPopup(0x13, CommandFrame.WRITE, CandidatePayloads.call(4, "X")));
        assertTrue(ProductCommandPolicy.allowsPopup(0x14, CommandFrame.WRITE, CandidatePayloads.sms("A", "b")));
        assertTrue(ProductCommandPolicy.allowsPopup(0x09, CommandFrame.WRITE,
                CandidatePayloads.weather("Granada", 50, 68, 1, new int[]{64, 59, 55}, new int[]{2, 3, 4})));
        assertFalse(ProductCommandPolicy.allowsPopup(0x09, CommandFrame.WRITE,
                CandidatePayloads.weather("Granada", 50, 68, 9, new int[]{64, 59, 55}, new int[]{2, 3, 4})));
        assertFalse(ProductCommandPolicy.allowsPopup(0x15, CommandFrame.NOTIFY,
                CandidatePayloads.appNotification("a.b", "App", "hola")));
    }

    @Test public void nextTurnPositionMayBeZeroLikeTheStockApp() {
        byte[] nav = CandidatePayloads.navigation(100, 1, 24, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                false, false, 0, 0, false, 0, 0, 0xFF);
        assertTrue(ProductCommandPolicy.allowsNavigationExperimental(0x08, CommandFrame.NOTIFY, nav, 1));
    }

    @Test public void deleteByIdOnlyInsideTheOpenNavigationTask() {
        byte[] del = FileTransferPayloads.controlByFileId(1, FileTransferPayloads.DELETE, 5, 3, 0, 0);
        assertTrue(ProductCommandPolicy.allowsNavigationExperimental(0x0B, CommandFrame.WRITE, del, 1));
        assertFalse(ProductCommandPolicy.allowsNavigationExperimental(0x0B, CommandFrame.WRITE, del, -1));
        assertFalse(ProductCommandPolicy.allowsNavigationExperimental(0x0B, CommandFrame.WRITE, del, 2));
        byte[] withSize = FileTransferPayloads.controlByFileId(1, FileTransferPayloads.DELETE, 5, 3, 0, 100);
        assertFalse(ProductCommandPolicy.allowsNavigationExperimental(0x0B, CommandFrame.WRITE, withSize, 1));
        byte[] remove = FileTransferPayloads.controlByFileId(1, 4, 5, 3, 0, 0);
        assertFalse(ProductCommandPolicy.allowsNavigationExperimental(0x0B, CommandFrame.WRITE, remove, 1));
    }
}
