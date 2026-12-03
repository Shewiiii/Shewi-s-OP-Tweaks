package dev.shewisoptweaks.notifications;

import android.app.AndroidAppHelper;

import java.lang.reflect.Member;

import dev.shewisoptweaks.SystemUiSettings;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class LockscreenNotificationsHook implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        if (!"com.android.systemui".equals(param.packageName)
                || !param.packageName.equals(param.processName)
                || !SystemUiSettings.supportsBasicSystemUi(param.appInfo)) {
            return;
        }

        try {
            var skipAgeCheck = SystemUiSettings.lockscreenPostedBeforeLockCheck(param.classLoader);
            var visibility = SystemUiSettings.lockscreenNotificationVisibility(param.classLoader);
            if (skipAgeCheck.getReturnType() != boolean.class
                    || visibility.getReturnType() != boolean.class) {
                return;
            }
            XposedBridge.hookMethod(skipAgeCheck, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    var app = AndroidAppHelper.currentApplication();
                    if (app != null && SystemUiSettings.isEnabled(
                            app, SystemUiSettings.KEEP_LOCKSCREEN_NOTIFICATIONS_KEY)) {
                        // Bypass only the vendor age check and leave privacy filtering in place
                        param.setResult(true);
                    }
                }
            });
            // The one-line vendor getter can be inlined into the visibility policy
            XposedBridge.class.getMethod("deoptimizeMethod", Member.class).invoke(null, visibility);
            XposedBridge.log("Notifications Mod: lock screen age check hook loaded");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            XposedBridge.log("Notifications Mod: " + failure);
        }
    }
}
