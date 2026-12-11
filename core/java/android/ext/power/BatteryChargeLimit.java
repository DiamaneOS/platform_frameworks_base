package android.ext.power;

import android.annotation.Hide;
import android.content.Context;
import android.ext.settings.BoolSetting;
import android.ext.settings.IntSetting;
import android.ext.settings.Setting;
import android.os.Build;
import android.provider.Settings;

@Hide
public class BatteryChargeLimit {
    public static final int CHARGE_LEVEL = 80;
    private static final IntSetting LEVEL_SETTING = new IntSetting(Setting.Scope.GLOBAL,
            Settings.Global.BATTERY_CHARGE_LIMIT_LEVEL, CHARGE_LEVEL);

    private static final BoolSetting SETTING = new BoolSetting(Setting.Scope.GLOBAL,
            Settings.Global.BATTERY_CHARGE_LIMIT, false);

    public static BoolSetting getSetting() {
        return SETTING;
    }

    /** Returns the persisted charge limit percentage (or {@link #CHARGE_LEVEL} by default). */
    public static int getChargeLevel(Context context) {
        return LEVEL_SETTING.get(context);
    }

    /** Persists the charge limit percentage to {@link Settings.Global}. */
    public static boolean setChargeLevel(Context context, int level) {
        return LEVEL_SETTING.put(context, level);
    }

    public static boolean isChargeLimitEnabled(Context context) {
        if (!isGoogleDevice()) {
            return false;
        }
        return SETTING.get(context);
    }

    public static boolean isGoogleDevice() {
        return "Google".equals(Build.MANUFACTURER);
    }

    /** Whether the device offers the charge limit. */
    public static boolean isSupported(Context context) {
        return isGoogleDevice() || isHealthHalLimit(context);
    }

    /**
     * Whether the health HAL holds the charge limit through its LONG_LIFE charging policy, which
     * BatteryService sets from the setting. Its hold shows as Android's battery defender state.
     */
    public static boolean isHealthHalLimit(Context context) {
        return !isGoogleDevice() && context.getResources().getBoolean(
                com.android.internal.R.bool.config_healthHalChargeLimit);
    }

    private BatteryChargeLimit() {}
}
