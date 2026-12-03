package dev.shewisoptweaks.capsulekiller;

import android.content.Context;

import dev.shewisoptweaks.SystemUiSettings;

public final class LockScreenSettings {
    public static final String KEY = "shewi_op_tweaks_lockscreen_expand";

    public static boolean isEnabled(Context context) {
        return SystemUiSettings.isEnabled(context, KEY);
    }

    private LockScreenSettings() {
    }
}
