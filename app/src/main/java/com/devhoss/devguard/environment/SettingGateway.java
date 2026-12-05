package com.devhoss.devguard.environment;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

/**
 * The system boundary {@link EnvironmentController} applies through.
 *
 * <p>Production code uses {@link AndroidSettingGateway}, which delegates every read and
 * write to the central {@code DevSettings} gateway. JVM tests substitute a fake, which is
 * what makes ordering, skipped writes, and refused writes testable without a device.</p>
 */
public interface SettingGateway {

    boolean hasPermission();

    /** Platform support on this device (for example Wireless Debugging needs API 30+). */
    boolean isSupported(SettingId id);

    /** Whether the engine applies this setting at all in the current milestone. */
    boolean isWritable(SettingId id);

    /** @return the current device value, or null when unknown/unreadable/unsupported. */
    SettingValue read(SettingId id);

    /**
     * Writes one value. The production implementation reads the setting back inside
     * {@code DevSettings} and reports through the returned result; the controller still
     * re-reads afterwards and trusts the device, not the write result.
     */
    DevSettings.Result write(SettingId id, SettingValue value);
}
