package com.devhoss.devguard.settings;

/**
 * A typed value for one {@link SettingId}.
 *
 * <p>Construction is the validation boundary for the value itself: a float value must be
 * finite and inside the supported scale range, so an invalid scale can never be modelled,
 * serialized, or applied. Cross-setting rules (for example "debugging on while Developer
 * Options off") belong to the validator in the environment package, not here.</p>
 */
public final class SettingValue {

    public enum Kind {
        BOOLEAN,
        FLOAT
    }

    /** Smallest animation scale the model accepts. Android developer options offer 0x. */
    public static final float MIN_SCALE = 0.0f;

    /**
     * Largest animation scale the model accepts. The developer-options UI stops at 2x, but
     * the underlying setting accepts larger finite values; 10x is a generous safety bound
     * that still rejects corrupt or hostile stored data.
     */
    public static final float MAX_SCALE = 10.0f;

    /**
     * Equality tolerance for float read-backs. Settings providers store float32 and do
     * not round-trip every value bit-exactly, so verified writes and diffs compare
     * within this tolerance instead of demanding identical bits.
     */
    public static final float MATCH_TOLERANCE = 0.001f;

    private final Kind kind;
    private final boolean booleanValue;
    private final float floatValue;

    private SettingValue(Kind kind, boolean booleanValue, float floatValue) {
        this.kind = kind;
        this.booleanValue = booleanValue;
        this.floatValue = floatValue;
    }

    public static SettingValue ofBoolean(boolean value) {
        return new SettingValue(Kind.BOOLEAN, value, 0.0f);
    }

    public static SettingValue ofFloat(float value) {
        if (!isValidScale(value)) {
            throw new IllegalArgumentException("Invalid animation scale: " + value);
        }
        return new SettingValue(Kind.FLOAT, false, value);
    }

    public static boolean isValidScale(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value)
                && value >= MIN_SCALE && value <= MAX_SCALE;
    }

    public Kind kind() {
        return kind;
    }

    public boolean asBoolean() {
        if (kind != Kind.BOOLEAN) {
            throw new IllegalStateException("Value is " + kind + ", not BOOLEAN");
        }
        return booleanValue;
    }

    public float asFloat() {
        if (kind != Kind.FLOAT) {
            throw new IllegalStateException("Value is " + kind + ", not FLOAT");
        }
        return floatValue;
    }

    /**
     * Exact for booleans. For floats the caller supplies the tolerance, because read-back
     * from Android settings is not bit-exact; model equality stays exact.
     */
    public boolean matches(SettingValue other, float floatTolerance) {
        if (other == null || kind != other.kind) {
            return false;
        }
        if (kind == Kind.BOOLEAN) {
            return booleanValue == other.booleanValue;
        }
        return Math.abs(floatValue - other.floatValue) <= floatTolerance;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof SettingValue)) {
            return false;
        }
        SettingValue that = (SettingValue) other;
        if (kind != that.kind) {
            return false;
        }
        return kind == Kind.BOOLEAN
                ? booleanValue == that.booleanValue
                : Float.floatToIntBits(floatValue) == Float.floatToIntBits(that.floatValue);
    }

    @Override
    public int hashCode() {
        int bits = kind == Kind.BOOLEAN
                ? (booleanValue ? 1 : 0)
                : Float.floatToIntBits(floatValue);
        return 31 * kind.hashCode() + bits;
    }

    @Override
    public String toString() {
        return kind == Kind.BOOLEAN
                ? Boolean.toString(booleanValue)
                : Float.toString(floatValue);
    }
}
