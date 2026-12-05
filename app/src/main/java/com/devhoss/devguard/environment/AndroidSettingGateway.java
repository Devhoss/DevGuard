package com.devhoss.devguard.environment;

import android.content.Context;
import android.os.Build;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

/**
 * Production {@link SettingGateway}. Every system access goes through {@link DevSettings};
 * this class only translates between {@link SettingId} and the legacy boolean gateway.
 *
 * <p>Animation scales are <b>read</b> exactly (so previews and Save-current show the
 * device's real values, including non-preset ones like 0.75) but never <b>written</b> in
 * this milestone — that integration belongs to the later animation milestone. The
 * controller therefore reports requested animation values as explicit
 * unsupported-deferred outcomes instead of pretending success.</p>
 */
public final class AndroidSettingGateway implements SettingGateway {

    private final Context context;

    public AndroidSettingGateway(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public boolean hasPermission() {
        return DevSettings.hasPermission(context);
    }

    @Override
    public boolean isSupported(SettingId id) {
        return SettingRegistry.isSupportedAt(id, Build.VERSION.SDK_INT);
    }

    @Override
    public boolean isWritable(SettingId id) {
        return EnvironmentController.isEngineSupported(id);
    }

    @Override
    public SettingValue read(SettingId id) {
        if (id.type() == SettingValue.Kind.FLOAT) {
            Float raw = DevSettings.readFloatSetting(context, id.androidKey());
            if (raw == null) {
                return null;
            }
            try {
                return SettingValue.ofFloat(raw);
            } catch (IllegalArgumentException e) {
                // Stored float is non-finite or out of range: unknown, never clamped.
                return null;
            }
        }
        Boolean value = DevSettings.readBooleanSetting(context, id.androidKey());
        return value == null ? null : SettingValue.ofBoolean(value);
    }

    @Override
    public DevSettings.Result write(SettingId id, SettingValue value) {
        switch (id) {
            case DEVELOPER_OPTIONS:
                return DevSettings.setDevOptionsEnabled(context, value.asBoolean());
            case USB_DEBUGGING:
                return DevSettings.setUsbEnabled(context, value.asBoolean());
            case WIRELESS_DEBUGGING:
                return DevSettings.setWirelessEnabled(context, value.asBoolean());
            default:
                // Animation integration is deferred; the controller never calls this.
                return DevSettings.Result.UNSUPPORTED;
        }
    }
}
