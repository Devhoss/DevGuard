package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pins the legacy Snapshot v1 contract while the typed environment model lands beside it.
 * The snapshot format, its capture-if-absent semantics owner (SnapshotStore), and the
 * devguard_state SharedPreferences key are unchanged by the profiles work.
 */
public class SnapshotCompatibilityTest {

    @Test
    public void versionOnePayloadDecodesUnchanged() {
        Snapshot snapshot = Snapshot.fromJson(
                "{\"version\":1,\"timestamp\":1795598442095,\"devOptions\":true,"
                        + "\"usb\":true,\"wireless\":1}");
        assertTrue(snapshot != null);
        assertTrue(snapshot.devOptions);
        assertTrue(snapshot.usb);
        assertEquals(Snapshot.WIRELESS_ON, snapshot.wireless);
        assertEquals(1795598442095L, snapshot.timestamp);
        assertEquals(1, snapshot.version);
    }

    @Test
    public void wirelessUnknownSurvivesRoundTrip() {
        Snapshot snapshot = new Snapshot(false, false, Snapshot.WIRELESS_UNKNOWN, 42L, 1);
        Snapshot parsed = Snapshot.fromJson(snapshot.toJson().toString());
        assertEquals(Snapshot.WIRELESS_UNKNOWN, parsed.wireless);
        assertEquals(42L, parsed.timestamp);
    }

    @Test
    public void newerSnapshotVersionIsRejected() {
        assertNull(Snapshot.fromJson(
                "{\"version\":2,\"timestamp\":1,\"devOptions\":true,\"usb\":true,\"wireless\":1}"));
    }

    @Test
    public void malformedSnapshotIsRejected() {
        assertNull(Snapshot.fromJson("not json"));
        assertNull(Snapshot.fromJson(null));
    }

    @Test
    public void outOfRangeWirelessCollapsesToUnknown() {
        Snapshot snapshot = Snapshot.fromJson(
                "{\"version\":1,\"timestamp\":1,\"devOptions\":true,\"usb\":true,\"wireless\":7}");
        assertEquals(Snapshot.WIRELESS_UNKNOWN, snapshot.wireless);
    }
}
