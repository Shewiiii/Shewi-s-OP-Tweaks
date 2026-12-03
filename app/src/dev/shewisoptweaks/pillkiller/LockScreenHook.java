package dev.shewisoptweaks.capsulekiller;

import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

import dev.shewisoptweaks.SystemUiSettings;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class LockScreenHook implements IXposedHookLoadPackage {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String NOTIFICATION_PACKAGE = SYSTEM_UI + ".statusbar.notification.";
    private static final int KEYGUARD = 1;
    private static final int SHADE_LOCKED = 2;
    private static final String CANCELLED_DISPATCH = "capsule_killer.cancelled_dispatch";

    private final WeakHashMap<View, CardSwipe> touches = new WeakHashMap<>();
    private boolean loggedRuntimeFailure;
    private boolean loggedPop;

    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        if (!SYSTEM_UI.equals(param.packageName) || !SYSTEM_UI.equals(param.processName)
                || !SystemUiSettings.supportsBasicSystemUi(param.appInfo)
                || !supportsDevice(param.classLoader)) {
            return;
        }

        try {
            install(new FirmwareMethods(param.classLoader));
            XposedBridge.log("Capsule Killer: lock-screen pop gesture loaded");
        } catch (Throwable failure) {
            logFailure("card hook installation", failure);
        }

        try {
            new LockScreenCapsuleHook(param.classLoader).install();
            XposedBridge.log("Capsule Killer: lock-screen capsule hook loaded");
        } catch (Throwable failure) {
            logFailure("capsule hook installation", failure);
        }
    }

    public static boolean supportsDevice(ClassLoader loader) {
        try {
            new FirmwareMethods(loader);
            new LockScreenCapsuleHook(loader);
            return true;
        } catch (ReflectiveOperationException | LinkageError failure) {
            XposedBridge.log("Capsule Killer: structural compatibility failed ("
                    + failure.getClass().getSimpleName() + ")");
            return false;
        }
    }

    private void install(FirmwareMethods firmware) {
        XposedBridge.hookMethod(firmware.dispatchTouch, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                View window = (View) param.thisObject;
                MotionEvent event = (MotionEvent) param.args[0];
                try {
                    trackTouch(firmware, window, event, param);
                } catch (Throwable failure) {
                    failTouch(firmware, window, event.getActionMasked(), failure);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                var cancellation = (DispatchCancellation) param.getObjectExtra(CANCELLED_DISPATCH);
                if (cancellation == null) {
                    return;
                }

                MotionEvent event = cancellation.original();
                param.args[0] = event;
                cancellation.cancel().recycle();
                View window = (View) param.thisObject;
                CardSwipe swipe = touches.get(window);
                if (swipe == null) {
                    return;
                }
                if (param.hasThrowable()) {
                    discardTouch(firmware, window, swipe);
                    return;
                }

                param.setResult(true);
                boolean released = event.getActionMasked() == MotionEvent.ACTION_UP;
                try {
                    float velocity = swipe.velocity();
                    if (released) {
                        // A quick flick can arrive as a press and a release without a move
                        velocity = Math.max(velocity,
                                swipe.start.releaseVelocity(event.getRawY(), event.getEventTime()));
                    }
                    tryPop(firmware, swipe, event, velocity);
                } catch (Throwable failure) {
                    failTouch(firmware, window, event.getActionMasked(), failure);
                } finally {
                    if (released) {
                        discardTouch(firmware, window, swipe);
                    }
                }
            }
        });
    }

    private void trackTouch(FirmwareMethods firmware, View window, MotionEvent event,
            XC_MethodHook.MethodHookParam param) throws ReflectiveOperationException {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            beginTouch(firmware, window, event);
            return;
        }

        CardSwipe swipe = touches.get(window);
        if (swipe == null) {
            return;
        }

        boolean terminal = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        boolean singleTouch = event.getPointerCount() == 1
                && swipe.start.matches(event.getDownTime(), event.getPointerId(0));
        if (swipe.claimed) {
            param.setResult(true);
            if (!singleTouch || action == MotionEvent.ACTION_CANCEL) {
                swipe.stopTracking();
            } else if (action == MotionEvent.ACTION_MOVE && swipe.tracker != null) {
                swipe.tracker.addMovement(event);
                tryPop(firmware, swipe, event, swipe.velocity());
            }

            if (terminal) {
                discardTouch(firmware, window, swipe);
            }
            return;
        }

        if (!singleTouch || (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP)) {
            discardTouch(firmware, window, swipe);
            return;
        }

        float x = event.getRawX();
        float y = event.getRawY();
        float slop = swipe.start.slop();
        if (event.getClassification() == MotionEvent.CLASSIFICATION_AMBIGUOUS_GESTURE) {
            slop *= swipe.ambiguousSlopMultiplier;
        }

        if (!swipe.start.isDownward(x, y, slop)) {
            if (terminal || Math.abs(x - swipe.start.x()) >= slop || swipe.start.y() - y >= slop) {
                discardTouch(firmware, window, swipe);
            } else {
                swipe.tracker.addMovement(event);
            }
            return;
        }
        if (!canExpandCard(firmware, swipe)) {
            discardTouch(firmware, window, swipe);
            return;
        }

        swipe.tracker.addMovement(event);
        swipe.anchorY = terminal ? swipe.start.y() : y;
        // Claim the pull before the lock screen converts it into a list or capsule
        // transition
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        param.setObjectExtra(CANCELLED_DISPATCH, new DispatchCancellation(event, cancel));
        param.args[0] = cancel;
        swipe.claimed = true;
    }

    private void beginTouch(FirmwareMethods firmware, View window, MotionEvent event)
            throws ReflectiveOperationException {
        CardSwipe previous = touches.get(window);
        if (previous != null) {
            discardTouch(firmware, window, previous);
        }
        if (event.getPointerCount() != 1 || !LockScreenSettings.isEnabled(window.getContext())) {
            return;
        }

        View stack = firmware.notificationStack(window);
        int state = firmware.statusBarState(stack);
        // The tray gives scrolling priority when its list is away from the top
        if (!isLockScreenList(state)
                || (state == SHADE_LOCKED && (int) firmware.getOwnScrollY.invoke(stack) != 0)) {
            return;
        }

        Object child = firmware.getChildAtRawPosition.invoke(stack, event.getRawX(), event.getRawY());
        if (firmware.rowClass.isInstance(child) && ((View) child).isShown()) {
            ViewConfiguration config = ViewConfiguration.get(window.getContext());
            var start = new SwipeStart(event.getDownTime(), event.getPointerId(0),
                    event.getRawX(), event.getRawY(), config.getScaledTouchSlop());
            var swipe = new CardSwipe(stack, (View) child, start, config.getScaledAmbiguousGestureMultiplier());
            swipe.tracker.addMovement(event);
            touches.put(window, swipe);
        }
    }

    private void tryPop(FirmwareMethods firmware, CardSwipe swipe, MotionEvent event, float velocity)
            throws ReflectiveOperationException {
        if (!canExpandCard(firmware, swipe)) {
            swipe.stopTracking();
            return;
        }

        // Let ColorOS decide when to pop and run its usual row expansion animation
        if (event.getRawY() < swipe.anchorY
                || !swipe.start.isDownward(event.getRawX(), event.getRawY(), swipe.start.slop())) {
            return;
        }

        View row = swipe.row.get();
        View stack = swipe.stack.get();
        swipe.group = (boolean) firmware.isSummaryWithChildren.invoke(row);
        if (firmware.pop(stack, row, event, swipe, velocity)) {
            swipe.popped = true;
            swipe.stopTracking();
            stack.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (!loggedPop) {
                loggedPop = true;
                XposedBridge.log("Capsule Killer: used the native tray pop on the lock screen");
            }
        }
    }

    private static boolean canExpandCard(FirmwareMethods firmware, CardSwipe swipe)
            throws ReflectiveOperationException {
        View row = swipe.row.get();
        return row != null && row.isAttachedToWindow() && row.isShown()
                && isLockScreenList(firmware.statusBarState(swipe.stack.get()))
                && LockScreenSettings.isEnabled(row.getContext())
                && !(boolean) firmware.areGutsExposed.invoke(row)
                && !firmware.showingPublic.getBoolean(row)
                && !(boolean) firmware.shouldShowPublic.invoke(row)
                && (boolean) firmware.isContentExpandable.invoke(row)
                && !(boolean) firmware.isShowingExpanded.invoke(row);
    }

    private static boolean isLockScreenList(int state) {
        // The full-screen Show less view uses SHADE_LOCKED on this firmware
        return state == KEYGUARD || state == SHADE_LOCKED;
    }

    private void discardTouch(FirmwareMethods firmware, View window, CardSwipe swipe) {
        if (!touches.remove(window, swipe)) {
            return;
        }

        swipe.stopTracking();
        View row = swipe.row.get();
        if (swipe.popped && swipe.group && row != null) {
            try {
                // The native handler can wait for an UP that this window hook consumes
                firmware.releaseSpotlight.invoke(firmware.spotlight, row, false);
            } catch (ReflectiveOperationException failure) {
                logRuntimeFailure(failure);
            }
        }
    }

    private void failTouch(FirmwareMethods firmware, View window, int action, Throwable failure) {
        CardSwipe swipe = touches.get(window);
        if (swipe != null) {
            swipe.stopTracking();
            if (!swipe.claimed || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                discardTouch(firmware, window, swipe);
            }
        }
        logRuntimeFailure(failure);
    }

    private void logRuntimeFailure(Throwable failure) {
        if (!loggedRuntimeFailure) {
            loggedRuntimeFailure = true;
            logFailure("card gesture", failure);
        }
    }

    static void logFailure(String stage, Throwable failure) {
        XposedBridge.log("Capsule Killer: " + stage + " passed through ("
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

    private record DispatchCancellation(MotionEvent original, MotionEvent cancel) {
    }

    private static final class CardSwipe {
        final WeakReference<View> stack;
        final WeakReference<View> row;
        final SwipeStart start;
        final float ambiguousSlopMultiplier;
        VelocityTracker tracker = VelocityTracker.obtain();
        float anchorY;
        boolean claimed;
        boolean group;
        boolean popped;

        CardSwipe(View stack, View row, SwipeStart start, float ambiguousSlopMultiplier) {
            this.stack = new WeakReference<>(stack);
            this.row = new WeakReference<>(row);
            this.start = start;
            this.ambiguousSlopMultiplier = ambiguousSlopMultiplier;
        }

        float velocity() {
            tracker.computeCurrentVelocity(1000);
            return tracker.getYVelocity(start.pointer());
        }

        void stopTracking() {
            if (tracker != null) {
                tracker.recycle();
                tracker = null;
            }
        }
    }

    private static final class FirmwareMethods {
        final Class<?> rowClass;
        final Class<?> stackClass;
        final Method dispatchTouch;
        final Method getOwnScrollY;
        final Method getChildAtRawPosition;
        final Method shouldShowPublic;
        final Method areGutsExposed;
        final Method isContentExpandable;
        final Method isShowingExpanded;
        final Method isSummaryWithChildren;
        final Field showingPublic;
        final Field ambientState;
        final Field statusBarState;
        final Field expandHelper;
        final Field expandHelperExtension;
        final Field expandTriggered;
        final Method triggerExpand;
        final Object spotlight;
        final Method releaseSpotlight;

        FirmwareMethods(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> window = loader.loadClass(SYSTEM_UI + ".shade.NotificationShadeWindowView");
            stackClass = loader.loadClass(NOTIFICATION_PACKAGE + "stack.NotificationStackScrollLayout");
            rowClass = loader.loadClass(NOTIFICATION_PACKAGE + "row.ExpandableNotificationRow");
            Class<?> expandableView = loader.loadClass(NOTIFICATION_PACKAGE + "row.ExpandableView");
            dispatchTouch = method(window, "dispatchTouchEvent", MotionEvent.class);
            ambientState = field(stackClass, "mAmbientState");
            statusBarState = field(ambientState.getType(), "mStatusBarState");
            getOwnScrollY = method(stackClass, "getOwnScrollY");
            getChildAtRawPosition = method(stackClass, "getChildAtRawPosition", float.class, float.class);
            showingPublic = field(rowClass, "mShowingPublic");
            shouldShowPublic = method(rowClass, "shouldShowPublic");
            areGutsExposed = method(rowClass, "areGutsExposed");
            isContentExpandable = method(rowClass, "isContentExpandable");
            isShowingExpanded = method(rowClass, "isShowingExpanded");
            isSummaryWithChildren = method(rowClass, "isSummaryWithChildren");

            expandHelper = field(stackClass, "mExpandHelper");
            expandHelperExtension = field(expandHelper.getType(), "mExt");
            Class<?> extension = loader.loadClass("com.oplus.systemui.OplusExpandHelperExImpl");
            expandTriggered = field(extension, "expandTriggeredFlag");
            triggerExpand = method(extension, "triggerExpand", expandableView, MotionEvent.class,
                    float.class, float.class, float.class, String.class);

            Class<?> delegate = loader.loadClass(
                    "com.oplus.systemui.notification.material.NotificationSpotLightDelegate");
            Field companion = field(delegate, "Companion");
            spotlight = companion.get(null);
            releaseSpotlight = method(companion.getType(), "suppressUntilPointerUp", View.class, boolean.class);
        }

        boolean pop(View stack, View row, MotionEvent event, CardSwipe swipe, float velocity)
                throws ReflectiveOperationException {
            Object extension = expandHelperExtension.get(expandHelper.get(stack));
            boolean previous = expandTriggered.getBoolean(extension);
            try {
                expandTriggered.setBoolean(extension, false);
                triggerExpand.invoke(extension, row, event, swipe.start.x(), swipe.anchorY, velocity, "blinds_drag");
                return expandTriggered.getBoolean(extension);
            } finally {
                // The stock shade owns this flag for its own touch streams
                expandTriggered.setBoolean(extension, previous);
            }
        }

        View notificationStack(View window) {
            int id = window.getResources().getIdentifier("notification_stack_scroller", "id", SYSTEM_UI);
            View candidate = id == 0 ? null : window.findViewById(id);
            return stackClass.isInstance(candidate) ? candidate : null;
        }

        int statusBarState(View stack) throws ReflectiveOperationException {
            return stack == null ? -1 : statusBarState.getInt(ambientState.get(stack));
        }
    }
}
