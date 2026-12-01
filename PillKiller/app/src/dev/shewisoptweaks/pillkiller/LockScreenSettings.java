package dev.shewisoptweaks.pillkiller;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

public final class LockScreenSettings {
    public static final String KEY = "shewi_op_tweaks_lockscreen_expand";
    private static final String FINGERPRINT =
            "OnePlus/CPH2747/OP611FL1:17/CP2A.260605.016/"
            + "B.R4T3.55357f5-2eb9868-2eda512:user/release-keys";

    public static boolean supportsDevice() {
        return FINGERPRINT.equals(Build.FINGERPRINT);
    }

    public static boolean isEnabled(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), KEY, 0) == 1;
    }

    private LockScreenSettings() {}
}
