package com.devhoss.devguard.environment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class EnvironmentControllerTest {

    /** In-memory gateway recording write order and simulating refusals that do not stick. */
    private static final class FakeGateway implements SettingGateway {
        final Map<SettingId, SettingValue> values = new EnumMap<>(SettingId.class);
        final List<SettingId> writes = new ArrayList<>();
        final Set<SettingId> rejected = EnumSet.noneOf(SettingId.class);
        boolean permitted = true;
        boolean writesStick = true;
        boolean wirelessSupported = true;
        final Map<SettingId, Integer> readCounts = new EnumMap<>(SettingId.class);
        SettingId mutateSetting;
        int mutateOnReadNumber = -1;
        SettingValue mutateValue;

        FakeGateway with(SettingId id, boolean value) {
            values.put(id, SettingValue.ofBoolean(value));
            return this;
        }

        @Override
        public boolean hasPermission() {
            return permitted;
        }

        @Override
        public boolean isSupported(SettingId id) {
            return id != SettingId.WIRELESS_DEBUGGING || wirelessSupported;
        }

        @Override
        public boolean isWritable(SettingId id) {
            return EnvironmentController.isEngineSupported(id);
        }

        @Override
        public SettingValue read(SettingId id) {
            int count = readCounts.merge(id, 1, Integer::sum);
            if (id == mutateSetting && count == mutateOnReadNumber) {
                values.put(id, mutateValue);
                return mutateValue;
            }
            return values.get(id);
        }

        @Override
        public DevSettings.Result write(SettingId id, SettingValue value) {
            writes.add(id);
            if (rejected.contains(id)) {
                return DevSettings.Result.REJECTED;
            }
            if (writesStick) {
                values.put(id, value);
            }
            return DevSettings.Result.OK;
        }
    }

    private static EnvironmentConfig config(Object... pairs) {
        EnvironmentConfig.Builder builder = EnvironmentConfig.builder();
        for (int i = 0; i < pairs.length; i += 2) {
            SettingId id = (SettingId) pairs[i];
            Object value = pairs[i + 1];
            builder.put(id, value instanceof Boolean
                    ? SettingValue.ofBoolean((Boolean) value)
                    : SettingValue.ofFloat((Float) value));
        }
        return builder.build();
    }

    @Test
    public void enablingDevOptionsComesBeforeDebugging() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false)
                .with(SettingId.USB_DEBUGGING, false)
                .with(SettingId.WIRELESS_DEBUGGING, false);
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.USB_DEBUGGING, true,
                SettingId.WIRELESS_DEBUGGING, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(
                List.of(
                        SettingId.DEVELOPER_OPTIONS,
                        SettingId.USB_DEBUGGING,
                        SettingId.WIRELESS_DEBUGGING),
                gateway.writes);
    }

    @Test
    public void disablingDebuggingComesBeforeDevOptionsOff() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, true)
                .with(SettingId.WIRELESS_DEBUGGING, true);
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, false,
                SettingId.USB_DEBUGGING, false,
                SettingId.WIRELESS_DEBUGGING, false);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(
                List.of(
                        SettingId.WIRELESS_DEBUGGING,
                        SettingId.USB_DEBUGGING,
                        SettingId.DEVELOPER_OPTIONS),
                gateway.writes);
    }

    @Test
    public void alreadyMatchingSettingIsNotWritten() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, false);
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(List.of(SettingId.USB_DEBUGGING), gateway.writes);
        assertEquals(OperationResult.SettingStatus.ALREADY_MATCHES,
                result.forId(SettingId.DEVELOPER_OPTIONS).status);
    }

    @Test
    public void absentSettingsAreLeftAlone() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, false)
                .with(SettingId.WIRELESS_DEBUGGING, true);
        EnvironmentConfig config = config(SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(List.of(SettingId.USB_DEBUGGING), gateway.writes);
        assertEquals(OperationResult.SettingStatus.NOT_REQUESTED,
                result.forId(SettingId.WIRELESS_DEBUGGING).status);
        assertTrue(gateway.values.get(SettingId.WIRELESS_DEBUGGING).asBoolean());
    }

    @Test
    public void refusedWriteIsPartialAndNamed() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false)
                .with(SettingId.USB_DEBUGGING, false);
        gateway.rejected.add(SettingId.USB_DEBUGGING);
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.PARTIAL, result.status);
        assertEquals(OperationResult.SettingStatus.APPLIED,
                result.forId(SettingId.DEVELOPER_OPTIONS).status);
        assertEquals(OperationResult.SettingStatus.FAILED,
                result.forId(SettingId.USB_DEBUGGING).status);
        assertEquals(OperationResult.Reason.REJECTED,
                result.forId(SettingId.USB_DEBUGGING).reason);
    }

    @Test
    public void allWritesRefusedIsFailure() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false);
        gateway.rejected.add(SettingId.DEVELOPER_OPTIONS);
        EnvironmentConfig config = config(SettingId.DEVELOPER_OPTIONS, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.FAILURE, result.status);
    }

    @Test
    public void writeThatDoesNotStickIsNotConfirmed() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false);
        gateway.writesStick = false;
        EnvironmentConfig config = config(SettingId.DEVELOPER_OPTIONS, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.Reason.NOT_CONFIRMED,
                result.forId(SettingId.DEVELOPER_OPTIONS).reason);
    }

    @Test
    public void missingPermissionWritesNothing() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false);
        gateway.permitted = false;
        EnvironmentConfig config = config(SettingId.DEVELOPER_OPTIONS, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.Reason.MISSING_PERMISSION,
                result.forId(SettingId.DEVELOPER_OPTIONS).reason);
        assertTrue(gateway.writes.isEmpty());
    }

    @Test
    public void wirelessOnUnsupportedPlatformIsReportedNotWritten() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.WIRELESS_DEBUGGING, false);
        gateway.wirelessSupported = false;
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WIRELESS_DEBUGGING, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 29);

        assertEquals(OperationResult.Status.PARTIAL, result.status);
        assertEquals(OperationResult.SettingStatus.UNSUPPORTED,
                result.forId(SettingId.WIRELESS_DEBUGGING).status);
        assertEquals(OperationResult.Reason.UNSUPPORTED_PLATFORM,
                result.forId(SettingId.WIRELESS_DEBUGGING).reason);
        assertFalse(gateway.writes.contains(SettingId.WIRELESS_DEBUGGING));
    }

    @Test
    public void appliesAnimationScalesWithVerifiedReadBack() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        gateway.values.put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        gateway.values.put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f));
        EnvironmentConfig config = config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f,
                SettingId.TRANSITION_ANIMATION_SCALE, 0.0f,
                SettingId.ANIMATOR_DURATION_SCALE, 0.75f);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(
                List.of(
                        SettingId.WINDOW_ANIMATION_SCALE,
                        SettingId.TRANSITION_ANIMATION_SCALE,
                        SettingId.ANIMATOR_DURATION_SCALE),
                gateway.writes);
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertEquals(0.0f,
                gateway.values.get(SettingId.TRANSITION_ANIMATION_SCALE).asFloat(), 0.0f);
        assertEquals(0.75f,
                gateway.values.get(SettingId.ANIMATOR_DURATION_SCALE).asFloat(), 0.0f);
    }

    @Test
    public void appliesAnimationScalesWhileDeveloperOptionsOff() {
        // Animation scales are independent of the master switch: applying one must not
        // require (or cause) Developer Options to be enabled.
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        EnvironmentConfig config = config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(OperationResult.SettingStatus.APPLIED,
                result.forId(SettingId.WINDOW_ANIMATION_SCALE).status);
        assertEquals(List.of(SettingId.WINDOW_ANIMATION_SCALE), gateway.writes);
        assertFalse(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
    }

    @Test
    public void animationWritesHappenBeforeDeveloperOptionsIsDisabled() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, true);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        gateway.values.put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f));
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, false,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f,
                SettingId.ANIMATOR_DURATION_SCALE, 0.75f);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(
                List.of(
                        SettingId.WINDOW_ANIMATION_SCALE,
                        SettingId.ANIMATOR_DURATION_SCALE,
                        SettingId.DEVELOPER_OPTIONS),
                gateway.writes);
    }

    @Test
    public void animationWithinToleranceIsAlreadyMatchingWithNoWrites() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true);
        // 0.5005 differs from the requested 0.5 by less than MATCH_TOLERANCE (0.001):
        // providers do not round-trip float32 bit-exactly, so this is a no-op match.
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5005f));
        EnvironmentConfig config = config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(OperationResult.SettingStatus.ALREADY_MATCHES,
                result.forId(SettingId.WINDOW_ANIMATION_SCALE).status);
        assertTrue(gateway.writes.isEmpty());
    }

    @Test
    public void refusedAnimationWriteIsPartialAndNamed() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        gateway.rejected.add(SettingId.WINDOW_ANIMATION_SCALE);
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.PARTIAL, result.status);
        assertEquals(OperationResult.SettingStatus.ALREADY_MATCHES,
                result.forId(SettingId.DEVELOPER_OPTIONS).status);
        assertEquals(OperationResult.SettingStatus.FAILED,
                result.forId(SettingId.WINDOW_ANIMATION_SCALE).status);
        assertEquals(OperationResult.Reason.REJECTED,
                result.forId(SettingId.WINDOW_ANIMATION_SCALE).reason);
    }

    @Test
    public void animationWriteWithoutPermissionAttemptsNoWrites() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        gateway.permitted = false;
        EnvironmentConfig config = config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.Reason.MISSING_PERMISSION,
                result.forId(SettingId.WINDOW_ANIMATION_SCALE).reason);
        assertTrue(gateway.writes.isEmpty());
    }

    @Test
    public void guardedApplySkipsWriteWhenPreconditionNoLongerMatches() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, false);
        // External change lands between the initial capture read and the guard re-read.
        gateway.mutateSetting = SettingId.USB_DEBUGGING;
        gateway.mutateOnReadNumber = 2;
        gateway.mutateValue = SettingValue.ofBoolean(true);
        List<String> events = new ArrayList<>();
        EnvironmentController.WriteJournalListener journal =
                new EnvironmentController.WriteJournalListener() {
                    @Override
                    public void onIntent(SettingId id, SettingValue expected, SettingValue intended) {
                        events.add("intent:" + id);
                    }

                    @Override
                    public void onGuardSkipped(SettingId id, SettingValue observedLive) {
                        events.add("guardSkipped:" + id);
                    }
                };
        EnvironmentConfig config = config(SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.applyGuarded(
                gateway, config, 35,
                Map.of(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false)), journal);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.SettingStatus.FAILED,
                result.forId(SettingId.USB_DEBUGGING).status);
        assertEquals(OperationResult.Reason.PRECONDITION_MISMATCH,
                result.forId(SettingId.USB_DEBUGGING).reason);
        assertTrue(gateway.writes.isEmpty());
        assertEquals(
                List.of("intent:USB_DEBUGGING", "guardSkipped:USB_DEBUGGING"), events);
    }

    @Test
    public void guardedApplyWritesWhenPreconditionMatches() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, false);
        List<String> events = new ArrayList<>();
        boolean[] intentSawNoWrites = {false};
        EnvironmentController.WriteJournalListener journal =
                new EnvironmentController.WriteJournalListener() {
                    @Override
                    public void onIntent(SettingId id, SettingValue expected, SettingValue intended) {
                        events.add("intent:" + id);
                        intentSawNoWrites[0] = gateway.writes.isEmpty();
                    }

                    @Override
                    public void onWriteConfirmed(SettingId id, SettingValue intended, SettingValue after) {
                        events.add("confirmed:" + id);
                    }
                };
        EnvironmentConfig config = config(SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.applyGuarded(
                gateway, config, 35,
                Map.of(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false)), journal);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(List.of(SettingId.USB_DEBUGGING), gateway.writes);
        assertTrue(intentSawNoWrites[0]);
        assertEquals(
                List.of("intent:USB_DEBUGGING", "confirmed:USB_DEBUGGING"), events);
    }

    @Test
    public void guardedApplyJournalsSkippedMatch() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, true);
        List<String> events = new ArrayList<>();
        EnvironmentController.WriteJournalListener journal =
                new EnvironmentController.WriteJournalListener() {
                    @Override
                    public void onSkippedMatch(SettingId id, SettingValue intended) {
                        events.add("skippedMatch:" + id);
                    }
                };
        EnvironmentConfig config = config(SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.applyGuarded(
                gateway, config, 35,
                Map.of(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true)), journal);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(OperationResult.SettingStatus.ALREADY_MATCHES,
                result.forId(SettingId.USB_DEBUGGING).status);
        assertTrue(gateway.writes.isEmpty());
        assertEquals(List.of("skippedMatch:USB_DEBUGGING"), events);
    }

    @Test
    public void guardedApplyJournalsPrecheckPermissionFailure() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, false);
        gateway.permitted = false;
        List<String> events = new ArrayList<>();
        EnvironmentController.WriteJournalListener journal =
                new EnvironmentController.WriteJournalListener() {
                    @Override
                    public void onPrecheckFailed(SettingId id, SettingValue intended, SettingValue observed) {
                        events.add("precheckFailed:" + id);
                    }
                };
        EnvironmentConfig config = config(SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.applyGuarded(
                gateway, config, 35,
                Map.of(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false)), journal);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.Reason.MISSING_PERMISSION,
                result.forId(SettingId.USB_DEBUGGING).reason);
        assertTrue(gateway.writes.isEmpty());
        assertEquals(List.of("precheckFailed:USB_DEBUGGING"), events);
    }

    @Test
    public void debuggingOnWithDevOptionsOffFailsWithoutWriting() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false)
                .with(SettingId.USB_DEBUGGING, false);
        EnvironmentConfig config = config(SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.Reason.NEEDS_DEVELOPER_OPTIONS,
                result.forId(SettingId.USB_DEBUGGING).reason);
        assertTrue(gateway.writes.isEmpty());
    }

    @Test
    public void debuggingOnSkippedWhenDevOptionsWriteFails() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false)
                .with(SettingId.USB_DEBUGGING, false);
        gateway.rejected.add(SettingId.DEVELOPER_OPTIONS);
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.Reason.NEEDS_DEVELOPER_OPTIONS,
                result.forId(SettingId.USB_DEBUGGING).reason);
        assertEquals(List.of(SettingId.DEVELOPER_OPTIONS), gateway.writes);
    }

    @Test
    public void contradictoryConfigWritesNothing() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, false);
        EnvironmentConfig config = config(
                SettingId.DEVELOPER_OPTIONS, false,
                SettingId.USB_DEBUGGING, true);

        OperationResult result = EnvironmentController.apply(gateway, config, 35);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.SettingStatus.SKIPPED_INVALID,
                result.forId(SettingId.USB_DEBUGGING).status);
        assertTrue(gateway.writes.isEmpty());
    }

    @Test
    public void emptyConfigIsSuccessfulNoOp() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false);
        OperationResult result = EnvironmentController.apply(
                gateway, EnvironmentConfig.builder().build(), 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertTrue(gateway.writes.isEmpty());
    }

    @Test
    public void readCurrentClassifiesUnknownExplicitly() {
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, false);
        gateway.wirelessSupported = false;

        EnvironmentConfig current = EnvironmentController.readCurrent(gateway);

        assertTrue(current.isRecovery());
        assertTrue(current.value(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertTrue(current.isUnknown(SettingId.WIRELESS_DEBUGGING));
        // Fake holds no animation values, so they classify unknown rather than invented.
        assertTrue(current.isUnknown(SettingId.WINDOW_ANIMATION_SCALE));
    }
}
