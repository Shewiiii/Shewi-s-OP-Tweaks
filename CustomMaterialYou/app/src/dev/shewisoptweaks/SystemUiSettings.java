package dev.shewisoptweaks;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

public final class SystemUiSettings {
    public static final String ACTIVE_APPS_KEY = "shewi_op_tweaks_split_active_apps";

    private static final String FINGERPRINT =
            "OnePlus/CPH2747/OP611FL1:17/CP2A.260605.016/"
            + "B.R4T3.55357f5-2eb9868-2eda512:user/release-keys";

    public static boolean supportsDevice() {
        return FINGERPRINT.equals(Build.FINGERPRINT);
    }

    public static boolean isEnabled(Context context, String key) {
        return Settings.Global.getInt(context.getContentResolver(), key, 0) == 1;
    }

    private SystemUiSettings() {}
}
