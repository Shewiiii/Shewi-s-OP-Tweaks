package dev.shewisoptweaks;

import android.app.AndroidAppHelper;
import android.os.Bundle;
import android.provider.Settings;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class LauncherRefreshHook implements IXposedHookLoadPackage {
    private static final String LAUNCHER = "com.android.launcher";
    private static final String DISPLAY_MANAGER = "com.oplus.screenmode.OplusDisplayModeManager";
    private static final String ACTIVE_REFRESH = "shewi_op_tweaks_recents_vote";
    private static final String TAG = "ShewiRecentsRefresh";
    private static final int APP_REQUEST_PRIORITY = 10;
    private static final int LAUNCHER_REQUEST_PRIORITY = 85;
    private static final int REQUEST_START = 1;

    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        if (!LAUNCHER.equals(param.packageName) || !LAUNCHER.equals(param.processName)) {
            return;
        }

        try {
            var manager = Class.forName(DISPLAY_MANAGER, false, param.classLoader);
            var request = manager.getDeclaredMethod(
                    "requestRefreshRate", int.class, int.class, float.class, Bundle.class);
            var voteInfo = manager.getDeclaredMethod("getVoteInfo", int.class);
            if (request.getReturnType() != boolean.class || voteInfo.getReturnType() != Bundle.class) {
                XposedBridge.log(TAG + ": Launcher refresh method has an unexpected return type");
                return;
            }

            voteInfo.setAccessible(true);
            XposedBridge.hookMethod(request, new XC_MethodHook() {
                private boolean verified;
                private boolean failed;

                @Override
                protected void beforeHookedMethod(MethodHookParam hook) {
                    if ((int) hook.args[0] != LAUNCHER_REQUEST_PRIORITY || (int) hook.args[1] != REQUEST_START
                            || (float) hook.args[2] != 120f || !(hook.args[3] instanceof Bundle details)
                            || details.getInt("adaptExtremely") != 1) {
                        return;
                    }

                    var app = AndroidAppHelper.currentApplication();
                    if (app == null) {
                        return;
                    }

                    try {
                        var resolver = app.getContentResolver();
                        String marker = Settings.Secure.getString(resolver, ACTIVE_REFRESH);
                        int boot = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1);
                        if (boot < 0 || marker == null || !marker.startsWith(boot + ":")) {
                            return;
                        }

                        var vote = (Bundle) voteInfo.invoke(hook.thisObject, APP_REQUEST_PRIORITY);
                        float rate = vote == null ? 0f : vote.getFloat("targetRate");
                        if (Float.isFinite(rate) && rate > 120f && marker.equals(boot + ":" + Math.round(rate))) {
                            // Drop the cap so thermal and media votes still outrank the worker
                            hook.setResult(true);
                            if (!verified) {
                                verified = true;
                                report(app, MagiskRefreshModule.PatchState.OK);
                                XposedBridge.log(TAG + ": Launcher refresh cap suppressed");
                            }
                        }
                    } catch (ReflectiveOperationException | RuntimeException failure) {
                        if (!verified && !failed) {
                            failed = true;
                            report(app, MagiskRefreshModule.PatchState.FAIL);
                            XposedBridge.log(TAG + ": Could not check the active refresh request: " + failure);
                        }
                    }
                }
            });
            XposedBridge.log(TAG + ": Launcher refresh hook installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            XposedBridge.log(TAG + ": Launcher refresh hook unavailable: " + failure);
        }
    }

    private static void report(android.content.Context context, MagiskRefreshModule.PatchState state) {
        try {
            var resolver = context.getContentResolver();
            int boot = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1);
            Settings.Secure.putString(resolver, MagiskRefreshModule.RECENTS_VERIFIED,
                    boot + ":" + android.os.Process.myPid() + ":" + state);
        } catch (RuntimeException failure) {
            XposedBridge.log(TAG + ": Could not save the Recents patch status: " + failure);
        }
    }
}

