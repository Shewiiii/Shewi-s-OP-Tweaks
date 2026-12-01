package dev.shewisoptweaks.pillkiller;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

final class CapsuleGestureHook {
    private static final String CAPSULE = "com.oplus.systemui.notification.lockscreen.capsule.";
    private static final String HANDLER = CAPSULE + "NotificationCapsuleContainerTouchHandler";
    private static final String REVEAL = "pill_killer.reveal";

    private final WeakHashMap<Object, SwipeStart> touches = new WeakHashMap<>();
    private final Method interceptTouch;
    private final Method onTouch;
    private final Method handleUp;
    private final Method hitTest;
    private final Method getStateController;
    private final Method isCapsule;
    private final Method revealCards;
    private final Field capsuleContainer;
    private final Field capsuleController;
    private final Field stateController;
    private boolean loggedFailure;
    private boolean loggedReveal;

    CapsuleGestureHook(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> handler = loader.loadClass(HANDLER);
        Class<?> function = loader.loadClass("kotlin.jvm.functions.Function1");
        Class<?> verticalRelease = loader.loadClass(HANDLER + "$$ExternalSyntheticLambda0");
        Class<?> state = loader.loadClass("com.oplus.systemui.notification.lockscreen.ILockScreenExtStateController");
        capsuleContainer = LockScreenHook.field(handler, "capsuleContainer");
        capsuleController = LockScreenHook.field(handler, "capsuleContainerController");
        stateController = LockScreenHook.field(handler, "stateController");
        interceptTouch = LockScreenHook.method(handler, "onInterceptTouchEvent", MotionEvent.class);
        onTouch = LockScreenHook.method(handler, "onTouchEvent", MotionEvent.class);
        handleUp = LockScreenHook.method(handler, "handleUpEvent", MotionEvent.class, boolean.class,
                function, verticalRelease, function, function);
        hitTest = LockScreenHook.method(capsuleContainer.getType(), "getChildAtPosition", float.class, float.class);
        getStateController = LockScreenHook.method(stateController.getType(), "get");
        isCapsule = LockScreenHook.method(state, "isCapsuleState");
        revealCards = LockScreenHook.method(capsuleController.getType(), "onTopStackMax", float.class);
    }

    void install() {
        var track = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object handler = param.thisObject;
                MotionEvent event = (MotionEvent) param.args[0];
                try {
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            rememberTouch(handler, event);
                            break;
                        case MotionEvent.ACTION_CANCEL:
                        case MotionEvent.ACTION_POINTER_DOWN:
                        case MotionEvent.ACTION_POINTER_UP:
                            touches.remove(handler);
                            break;
                        default:
                            break;
                    }
                } catch (Throwable failure) {
                    touches.remove(handler);
                    logFailure(failure);
                }
            }
        };
        var release = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object handler = param.thisObject;
                SwipeStart start = touches.remove(handler);
                MotionEvent event = (MotionEvent) param.args[0];
                if (start == null || event.getActionMasked() != MotionEvent.ACTION_UP
                        || event.getPointerCount() != 1
                        || !start.matches(event.getDownTime(), event.getPointerId(0))
                        || !start.isDownward(event.getRawX(), event.getRawY())) {
                    return;
                }

                try {
                    if (!isActive(handler, (View) capsuleContainer.get(handler))) {
                        return;
                    }

                    param.setObjectExtra(REVEAL, capsuleController.get(handler));
                    // The stock intercept release already uses null callbacks to run cleanup alone
                    for (int i = 2; i < param.args.length; i++) {
                        param.args[i] = null;
                    }
                } catch (Throwable failure) {
                    logFailure(failure);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object controller = param.getObjectExtra(REVEAL);
                if (controller == null || param.hasThrowable()) {
                    return;
                }

                try {
                    revealCards.invoke(controller, 0f);
                    if (!loggedReveal) {
                        loggedReveal = true;
                        XposedBridge.log("Pill Killer: opened cards from the collapsed pill");
                    }
                } catch (Throwable failure) {
                    logFailure(failure);
                }
            }
        };

        var installed = new ArrayList<XC_MethodHook.Unhook>();
        try {
            installed.add(XposedBridge.hookMethod(interceptTouch, track));
            installed.add(XposedBridge.hookMethod(onTouch, track));
            installed.add(XposedBridge.hookMethod(handleUp, release));
        } catch (Throwable failure) {
            installed.forEach(XC_MethodHook.Unhook::unhook);
            throw failure;
        }
    }

    private void rememberTouch(Object handler, MotionEvent event) throws ReflectiveOperationException {
        touches.remove(handler);
        if (event.getPointerCount() != 1) {
            return;
        }

        View container = (View) capsuleContainer.get(handler);
        if (!isActive(handler, container)) {
            return;
        }

        Object target = hitTest.invoke(container, event.getX(), event.getY());
        if (target instanceof View && ((View) target).isShown()) {
            float slop = ViewConfiguration.get(container.getContext()).getScaledTouchSlop() * 2f;
            touches.put(handler, new SwipeStart(
                    event.getDownTime(), event.getPointerId(0), event.getRawX(), event.getRawY(), slop));
        }
    }

    private boolean isActive(Object handler, View container) throws ReflectiveOperationException {
        return container.isAttachedToWindow() && container.isShown()
                && LockScreenSettings.isEnabled(container.getContext())
                && (boolean) isCapsule.invoke(getStateController.invoke(stateController.get(handler)));
    }

    private void logFailure(Throwable failure) {
        if (!loggedFailure) {
            loggedFailure = true;
            LockScreenHook.logFailure("pill gesture", failure);
        }
    }
}
