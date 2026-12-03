package dev.shewisoptweaks.capsulekiller;

import android.app.AndroidAppHelper;
import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

final class LockScreenCapsuleHook {
    private static final String STATE_MANAGER = "com.oplus.systemui.notification.lockscreen."
            + "statemanager.LockScreenNotificationExtStateManager";
    private static final int TOP_STACK = 0;
    private static final int CAPSULE = 1;
    private static final int DEFAULT_STATE_REASON = 304;

    private final Method transition;
    private final Method currentState;
    private final Method enterKeyguard;
    private boolean loggedFailure;
    private boolean loggedRedirect;

    LockScreenCapsuleHook(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> manager = loader.loadClass(STATE_MANAGER);
        transition = LockScreenHook.method(manager, "goToExtState", boolean.class, int.class,
                String.class, int.class, Bundle.class);
        currentState = LockScreenHook.method(manager, "getExtState");
        enterKeyguard = LockScreenHook.method(manager, "onEnterKeyguard");
    }

    void install() {
        XposedBridge.hookMethod(transition, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if ((int) param.args[1] != CAPSULE) {
                    return;
                }
                try {
                    if (!isEnabled()) {
                        return;
                    }

                    // The shared transition also handles media, Live Alerts and the default style
                    if ((int) currentState.invoke(param.thisObject) == TOP_STACK) {
                        param.setResult(null);
                    } else {
                        param.args[0] = false;
                        param.args[1] = TOP_STACK;
                    }
                    if (!loggedRedirect) {
                        loggedRedirect = true;
                        XposedBridge.log("Capsule Killer: kept notifications in the lock-screen stack");
                    }
                } catch (Throwable failure) {
                    logFailure(failure);
                }
            }
        });

        XposedBridge.hookMethod(enterKeyguard, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable()) {
                    return;
                }
                try {
                    // Enabling Capsule Killer can leave a capsule from the previous lock-screen
                    // session
                    if (isEnabled() && (int) currentState.invoke(param.thisObject) == CAPSULE) {
                        transition.invoke(param.thisObject, false, TOP_STACK,
                                "Capsule Killer enabled", DEFAULT_STATE_REASON, null);
                    }
                } catch (Throwable failure) {
                    logFailure(failure);
                }
            }
        });
    }

    private static boolean isEnabled() {
        Context context = AndroidAppHelper.currentApplication();
        return context != null && LockScreenSettings.isEnabled(context);
    }

    private void logFailure(Throwable failure) {
        if (!loggedFailure) {
            loggedFailure = true;
            LockScreenHook.logFailure("capsule transition", failure);
        }
    }
}
