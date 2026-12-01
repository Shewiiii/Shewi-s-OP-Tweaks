package dev.shewisoptweaks.pillkiller;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class LockScreenHook implements IXposedHookLoadPackage {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String NOTIFICATION_PACKAGE = SYSTEM_UI + ".statusbar.notification.";
    private static final String STACK_PACKAGE = NOTIFICATION_PACKAGE + "stack.";
    private static final String CANCELLED_DISPATCH = "pill_killer.cancelled_dispatch";

    private final WeakHashMap<View, CardSwipe> touches = new WeakHashMap<>();
    private boolean loggedRuntimeFailure;
    private boolean loggedExpansion;

    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        if (!SYSTEM_UI.equals(param.packageName) || !SYSTEM_UI.equals(param.processName)
                || !LockScreenSettings.supportsDevice()) {
            return;
        }

        try {
            install(new FirmwareMethods(param.classLoader));
            XposedBridge.log("Pill Killer: lock-screen card gesture loaded");
        } catch (Throwable failure) {
            logFailure("card hook installation", failure);
        }

        try {
            new CapsuleGestureHook(param.classLoader).install();
            XposedBridge.log("Pill Killer: collapsed pill hook loaded");
        } catch (Throwable failure) {
            logFailure("pill hook installation", failure);
        }
    }

    private void install(FirmwareMethods firmware) {
        XposedBridge.hookMethod(firmware.dispatchTouch, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                View window = (View) param.thisObject;

                try {
                    trackTouch(firmware, window, (MotionEvent) param.args[0], param);
                } catch (Throwable failure) {
                    touches.remove(window);
                    logRuntimeFailure(failure);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                var cancellation = (DispatchCancellation) param.getObjectExtra(CANCELLED_DISPATCH);
                if (cancellation != null) {
                    param.args[0] = cancellation.original();
                    cancellation.cancel().recycle();
                    if (!param.hasThrowable()) {
                        param.setResult(true);
                    }
                }
            }
        });
    }

    private void trackTouch(FirmwareMethods firmware, View window, MotionEvent event,
            XC_MethodHook.MethodHookParam param)
            throws ReflectiveOperationException {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touches.remove(window);
            if (event.getPointerCount() != 1 || !LockScreenSettings.isEnabled(window.getContext())) {
                return;
            }

            // The window observes the original press before ColorOS intercepts the drag
            View stack = firmware.notificationStack(window);
            if (!firmware.isOnKeyguard(stack)) {
                return;
            }
            Object child = firmware.getChildAtRawPosition.invoke(stack, event.getRawX(), event.getRawY());
            if (firmware.rowClass.isInstance(child) && ((View) child).isShown()) {
                float slop = ViewConfiguration.get(window.getContext()).getScaledTouchSlop() * 1.5f;
                var start = new SwipeStart(
                        event.getDownTime(), event.getPointerId(0), event.getRawX(), event.getRawY(), slop);
                touches.put(window, new CardSwipe(stack, (View) child, start));
            }
            return;
        }

        CardSwipe swipe = touches.get(window);
        if (swipe == null) {
            return;
        }

        if (swipe.claimed) {
            param.setResult(true);
            swipe.cancelled |= event.getPointerCount() != 1
                    || !swipe.start.matches(event.getDownTime(), event.getPointerId(0));
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
                touches.remove(window);
                if (action == MotionEvent.ACTION_UP && !swipe.cancelled) {
                    expandCard(firmware, swipe);
                }
            }
            return;
        }

        if (action != MotionEvent.ACTION_MOVE || event.getPointerCount() != 1
                || !swipe.start.matches(event.getDownTime(), event.getPointerId(0))) {
            touches.remove(window);
            return;
        }

        float x = event.getRawX();
        float y = event.getRawY();
        if (swipe.start.isDownward(x, y) && canExpandFrom(firmware, swipe)) {
            // Cancel ColorOS's drag before it can collapse the list and expand on release
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            param.setObjectExtra(CANCELLED_DISPATCH, new DispatchCancellation(event, cancel));
            param.args[0] = cancel;
            swipe.claimed = true;
        } else if (Math.abs(x - swipe.start.x()) >= swipe.start.slop()
                || swipe.start.y() - y >= swipe.start.slop()) {
            touches.remove(window);
        }
    }

    private static boolean canExpandFrom(FirmwareMethods firmware, CardSwipe swipe)
            throws ReflectiveOperationException {
        View row = swipe.row.get();
        return row != null && row.isAttachedToWindow() && row.isShown()
                && firmware.isOnKeyguard(swipe.stack.get())
                && LockScreenSettings.isEnabled(row.getContext())
                && !(boolean) firmware.areGutsExposed.invoke(row);
    }

    private void expandCard(FirmwareMethods firmware, CardSwipe swipe)
            throws ReflectiveOperationException {
        View row = swipe.row.get();
        if (row == null || !canExpandFrom(firmware, swipe)) {
            return;
        }

        if (!(boolean) firmware.shouldShowPublic.invoke(row)
                && (boolean) firmware.isContentExpandable.invoke(row)
                && !(boolean) firmware.isShowingExpanded.invoke(row)
                && !(boolean) firmware.shouldSkipExpand.invoke(firmware.rowExtension.get(row))) {
            boolean expanded = row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_EXPAND, null);
            if (expanded && !loggedExpansion) {
                loggedExpansion = true;
                XposedBridge.log("Pill Killer: expanded a lock-screen notification card");
            }
        }

    }

    private void logRuntimeFailure(Throwable failure) {
        if (!loggedRuntimeFailure) {
            loggedRuntimeFailure = true;
            logFailure("card gesture", failure);
        }
    }

    static void logFailure(String stage, Throwable failure) {
        XposedBridge.log("Pill Killer: " + stage + " passed through ("
                + failure.getClass().getSimpleName() + ")");
    }

    static Method method(Class<?> owner, String name, Class<?>... types)
            throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private record DispatchCancellation(MotionEvent original, MotionEvent cancel) {}

    private static final class CardSwipe {
        final WeakReference<View> stack;
        final WeakReference<View> row;
        final SwipeStart start;
        boolean claimed;
        boolean cancelled;

        CardSwipe(View stack, View row, SwipeStart start) {
            this.stack = new WeakReference<>(stack);
            this.row = new WeakReference<>(row);
            this.start = start;
        }
    }

    private static final class FirmwareMethods {
        final Class<?> rowClass;
        final Class<?> stackClass;
        final Method dispatchTouch;
        final Method isOnKeyguard;
        final Method getChildAtRawPosition;
        final Method shouldShowPublic;
        final Method areGutsExposed;
        final Method isContentExpandable;
        final Method isShowingExpanded;
        final Method shouldSkipExpand;
        final Field ambientState;
        final Field rowExtension;

        FirmwareMethods(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> window = loader.loadClass(SYSTEM_UI + ".shade.NotificationShadeWindowView");
            Class<?> rowExtensionImpl = loader.loadClass(
                    "com.oplus.systemui.statusbar.notification.row.OplusExpandableNotificationRowExImpl");
            stackClass = loader.loadClass(STACK_PACKAGE + "NotificationStackScrollLayout");
            rowClass = loader.loadClass(NOTIFICATION_PACKAGE + "row.ExpandableNotificationRow");
            ambientState = field(stackClass, "mAmbientState");
            rowExtension = field(rowClass, "mRowEx");
            dispatchTouch = method(window, "dispatchTouchEvent", MotionEvent.class);
            isOnKeyguard = method(ambientState.getType(), "isOnKeyguard");
            getChildAtRawPosition = method(stackClass, "getChildAtRawPosition", float.class, float.class);
            shouldShowPublic = method(rowClass, "shouldShowPublic");
            areGutsExposed = method(rowClass, "areGutsExposed");
            isContentExpandable = method(rowClass, "isContentExpandable");
            isShowingExpanded = method(rowClass, "isShowingExpanded");
            shouldSkipExpand = method(rowExtensionImpl, "shouldSkipExpandBtnOnClick");
        }

        View notificationStack(View window) {
            int id = window.getResources().getIdentifier("notification_stack_scroller", "id", SYSTEM_UI);
            View candidate = id == 0 ? null : window.findViewById(id);
            return stackClass.isInstance(candidate) ? candidate : null;
        }

        boolean isOnKeyguard(View stack) throws ReflectiveOperationException {
            return stack != null && (boolean) isOnKeyguard.invoke(ambientState.get(stack));
        }
    }
}
