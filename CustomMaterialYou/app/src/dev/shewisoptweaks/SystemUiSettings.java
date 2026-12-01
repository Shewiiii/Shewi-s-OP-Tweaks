package dev.shewisoptweaks;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;

import java.util.HashMap;
import java.util.Map;

public final class SystemUiSettings {
    public static final String ACTIVE_APPS_KEY = "shewi_op_tweaks_split_active_apps";

    private static final String SYSTEM_UI = "com.android.systemui";
    private static final int TESTED_ANDROID_API = 37;
    private static final Map<String, Boolean> MATCHING_ARCHIVES = new HashMap<>();

    private static final String FINGERPRINT =
            "OnePlus/CPH2747/OP611FL1:17/CP2A.260605.016/"
            + "B.R4T3.55357f5-2eb9868-2eda512:user/release-keys";

    static boolean isTestedFirmware() {
        return FINGERPRINT.equals(Build.FINGERPRINT);
    }

    static boolean supportsDevice(Context context) {
        if (isTestedFirmware()) {
            return true;
        }
        if (Build.VERSION.SDK_INT != TESTED_ANDROID_API) {
            return false;
        }

        try {
            var flags = PackageManager.ApplicationInfoFlags.of(0L);
            return supportsDevice(context.getPackageManager().getApplicationInfo(SYSTEM_UI, flags));
        } catch (PackageManager.NameNotFoundException | SecurityException failure) {
            return false;
        }
    }

    public static boolean supportsDevice(ApplicationInfo app) {
        if (isTestedFirmware()) {
            return true;
        }

        // The OEM hooks depend on the Android framework and System UI
        if (Build.VERSION.SDK_INT != TESTED_ANDROID_API || app == null
                || !SYSTEM_UI.equals(app.packageName) || (app.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                || app.sourceDir == null || (app.splitSourceDirs != null && app.splitSourceDirs.length > 0)) {
            return false;
        }

        synchronized (MATCHING_ARCHIVES) {
            return MATCHING_ARCHIVES.computeIfAbsent(app.sourceDir, SystemUiArchive::matchesTestedArchive);
        }
    }

    public static boolean isEnabled(Context context, String key) {
        return Settings.Global.getInt(context.getContentResolver(), key, 0) == 1;
    }

    private SystemUiSettings() {}
}
