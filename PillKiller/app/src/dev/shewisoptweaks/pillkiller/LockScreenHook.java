package dev.shewisoptweaks.pillkiller;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;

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
    private static final String STACK_PACKAGE = NOTIFICATION_PACKAGE + "stack.";
    private static final String CANCELLED_DISPATCH = "pill_killer.cancelled_dispatch";

    private final WeakHashMap<View, CardSwipe> touches = new WeakHashMap<>();
    private boolean loggedRuntimeFailure;
    private boolean loggedExpansion;
    private boolean loggedPreview;

    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        if (!SYSTEM_UI.equals(param.packageName) || !SYSTEM_UI.equals(param.processName)
                || !SystemUiSettings.supportsDevice()) {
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
                    var swipe = touches.remove(window);
                    if (swipe != null) {
                        abortPreview(firmware, swipe, failure);
                    } else {
                        logRuntimeFailure(failure);
                    }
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
                        var window = (View) param.thisObject;
                        var swipe = touches.get(window);
                        if (swipe == null) {
                            return;
                        }
                        try {
                            startPreview(firmware, swipe, cancellation.original().getRawY());
                        } catch (Throwable failure) {
                            abortPreview(firmware, swipe, failure);
                        }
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
            CardSwipe previous = touches.remove(window);
            if (previous != null && previous.settle != null) {
                previous.settle.end();
            } else if (previous != null) {
                stopPreview(firmware, previous, false);
            }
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
        if (swipe == null || swipe.settle != null) {
            return;
        }

        if (swipe.claimed) {
            param.setResult(true);
            boolean singleTouch = event.getPointerCount() == 1
                    && swipe.start.matches(event.getDownTime(), event.getPointerId(0));
            if (!singleTouch || action == MotionEvent.ACTION_CANCEL) {
                swipe.cancelled = true;
                stopPreview(firmware, swipe, false);
            }
            if (!swipe.cancelled && action == MotionEvent.ACTION_MOVE && swipe.previewing) {
                if (canExpandCard(firmware, swipe)) {
                    if (isGroupSummary(firmware, swipe.row.get())) {
                        stopPreview(firmware, swipe, false);
                    } else {
                        updatePreview(firmware, swipe, event.getRawY());
                    }
                } else {
                    swipe.cancelled = true;
                    stopPreview(firmware, swipe, false);
                }
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                boolean commit = action == MotionEvent.ACTION_UP && !swipe.cancelled
                        && swipe.start.isBelowSlop(event.getRawY()) && canExpandCard(firmware, swipe);
                if (commit && swipe.previewing && !isGroupSummary(firmware, swipe.row.get())) {
                    settlePreview(firmware, window, swipe);
                } else {
                    stopPreview(firmware, swipe, false);
                    if (commit) {
                        expandCard(swipe.row.get());
                    }
                    touches.remove(window);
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
            // Cancel ColorOS's drag before taking over the notification height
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

    private static boolean canExpandCard(FirmwareMethods firmware, CardSwipe swipe)
            throws ReflectiveOperationException {
        View row = swipe.row.get();
        return row != null && canExpandFrom(firmware, swipe)
                && !firmware.showingPublic.getBoolean(row)
                && !(boolean) firmware.shouldShowPublic.invoke(row)
                && (boolean) firmware.isContentExpandable.invoke(row)
                && !(boolean) firmware.isShowingExpanded.invoke(row)
                && !(boolean) firmware.shouldSkipExpand.invoke(firmware.rowExtension.get(row));
    }

    private static boolean isGroupSummary(FirmwareMethods firmware, View row)
            throws ReflectiveOperationException {
        return (boolean) firmware.isSummaryWithChildren.invoke(row);
    }

    private void startPreview(FirmwareMethods firmware, CardSwipe swipe, float y)
            throws ReflectiveOperationException {
        if (!canExpandCard(firmware, swipe)) {
            return;
        }

        View row = swipe.row.get();
        // The group preview propagates drag state to every child and leaves their content hidden
        // The native expand action opens the group without touching the child drag state
        if (isGroupSummary(firmware, row)) {
            return;
        }

        swipe.collapsedHeight = (int) firmware.getActualHeight.invoke(row);
        swipe.expandedHeight = (int) firmware.getMaxContentHeight.invoke(row);
        if (swipe.collapsedHeight <= 0 || swipe.expandedHeight <= swipe.collapsedHeight
                || firmware.swipingToExpand.getBoolean(row)) {
            return;
        }

        Object layout = firmware.getShowingLayout.invoke(row);
        int visibleType = firmware.visibleType.getInt(layout);
        swipe.clipToActualHeight = firmware.clipToActualHeight.getBoolean(row);
        swipe.previewing = true;
        firmware.setUserSwipingToExpand.invoke(row, true);
        // ColorOS can recalculate the start as expanded before the first height update
        // Start from the layout the user was actually looking at
        firmware.transformationStartType.setInt(layout, visibleType);
        firmware.setClipToActualHeight.invoke(row, true);
        updatePreview(firmware, swipe, y);
    }

    private void updatePreview(FirmwareMethods firmware, CardSwipe swipe, float y)
            throws ReflectiveOperationException {
        View row = swipe.row.get();
        int height = swipe.start.previewHeight(y, swipe.collapsedHeight, swipe.expandedHeight);
        firmware.setActualHeight.invoke(row, height, true);
        if (height > swipe.collapsedHeight && !loggedPreview) {
            loggedPreview = true;
            XposedBridge.log("Pill Killer: previewing a lock-screen notification during drag");
        }
    }

    private void settlePreview(FirmwareMethods firmware, View window, CardSwipe swipe)
            throws ReflectiveOperationException {
        View row = swipe.row.get();
        int height = (int) firmware.getActualHeight.invoke(row);
        if (height >= swipe.expandedHeight) {
            commitPreview(firmware, swipe);
            touches.remove(window);
            return;
        }

        int remaining = swipe.expandedHeight - height;
        int range = swipe.expandedHeight - swipe.collapsedHeight;
        var settle = ValueAnimator.ofInt(height, swipe.expandedHeight);
        settle.setDuration(Math.max(80, Math.round(180f * remaining / range)));
        settle.setInterpolator(new DecelerateInterpolator());
        swipe.settle = settle;
        settle.addUpdateListener(animation -> {
            try {
                if (!canExpandCard(firmware, swipe) || isGroupSummary(firmware, row)) {
                    animation.cancel();
                    return;
                }
                firmware.setActualHeight.invoke(row, (int) animation.getAnimatedValue(), true);
            } catch (Throwable failure) {
                abortPreview(firmware, swipe, failure);
                animation.cancel();
            }
        });
        settle.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                swipe.cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                swipe.settle = null;
                touches.remove(window, swipe);
                try {
                    if (!swipe.cancelled && canExpandCard(firmware, swipe) && !isGroupSummary(firmware, row)) {
                        commitPreview(firmware, swipe);
                    } else {
                        stopPreview(firmware, swipe, false);
                    }
                } catch (Throwable failure) {
                    abortPreview(firmware, swipe, failure);
                }
            }
        });
        settle.start();
    }

    private void commitPreview(FirmwareMethods firmware, CardSwipe swipe)
            throws ReflectiveOperationException {
        View row = swipe.row.get();
        boolean expanded = false;
        try {
            // Commit before clearing the drag state so ColorOS keeps the visible expanded content
            expandCard(row);
            expanded = (boolean) firmware.isShowingExpanded.invoke(row);
        } finally {
            stopPreview(firmware, swipe, expanded);
        }
    }

    private static void stopPreview(FirmwareMethods firmware, CardSwipe swipe, boolean commit)
            throws ReflectiveOperationException {
        View row = swipe.row.get();
        if (row == null || !swipe.previewing) {
            return;
        }

        swipe.previewing = false;
        try {
            if (!commit || isGroupSummary(firmware, row)) {
                firmware.setActualHeight.invoke(row, swipe.collapsedHeight, true);
            }
        } finally {
            try {
                firmware.setUserSwipingToExpand.invoke(row, false);
            } finally {
                firmware.setClipToActualHeight.invoke(row, swipe.clipToActualHeight);
            }
        }
    }

    private void expandCard(View row) {
        boolean expanded = row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_EXPAND, null);
        if (expanded && !loggedExpansion) {
            loggedExpansion = true;
            XposedBridge.log("Pill Killer: expanded a lock-screen notification card");
        }
    }

    private void abortPreview(FirmwareMethods firmware, CardSwipe swipe, Throwable failure) {
        swipe.cancelled = true;
        try {
            stopPreview(firmware, swipe, false);
        } catch (Throwable cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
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
        boolean previewing;
        ValueAnimator settle;
        boolean clipToActualHeight;
        int collapsedHeight;
        int expandedHeight;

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
        final Method isSummaryWithChildren;
        final Method shouldSkipExpand;
        final Method getShowingLayout;
        final Method getActualHeight;
        final Method getMaxContentHeight;
        final Method setActualHeight;
        final Method setUserSwipingToExpand;
        final Method setClipToActualHeight;
        final Field visibleType;
        final Field transformationStartType;
        final Field swipingToExpand;
        final Field clipToActualHeight;
        final Field showingPublic;
        final Field ambientState;
        final Field rowExtension;

        FirmwareMethods(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> window = loader.loadClass(SYSTEM_UI + ".shade.NotificationShadeWindowView");
            Class<?> rowExtensionImpl = loader.loadClass(
                    "com.oplus.systemui.statusbar.notification.row.OplusExpandableNotificationRowExImpl");
            stackClass = loader.loadClass(STACK_PACKAGE + "NotificationStackScrollLayout");
            rowClass = loader.loadClass(NOTIFICATION_PACKAGE + "row.ExpandableNotificationRow");
            Class<?> expandableView = loader.loadClass(NOTIFICATION_PACKAGE + "row.ExpandableView");
            ambientState = field(stackClass, "mAmbientState");
            rowExtension = field(rowClass, "mRowEx");
            swipingToExpand = field(rowClass, "mIsUserSwipingToExpandRow");
            clipToActualHeight = field(expandableView, "mClipToActualHeight");
            showingPublic = field(rowClass, "mShowingPublic");
            dispatchTouch = method(window, "dispatchTouchEvent", MotionEvent.class);
            isOnKeyguard = method(ambientState.getType(), "isOnKeyguard");
            getChildAtRawPosition = method(stackClass, "getChildAtRawPosition", float.class, float.class);
            shouldShowPublic = method(rowClass, "shouldShowPublic");
            areGutsExposed = method(rowClass, "areGutsExposed");
            isContentExpandable = method(rowClass, "isContentExpandable");
            isShowingExpanded = method(rowClass, "isShowingExpanded");
            isSummaryWithChildren = method(rowClass, "isSummaryWithChildren");
            getShowingLayout = method(rowClass, "getShowingLayout");
            Class<?> contentView = getShowingLayout.getReturnType();
            visibleType = field(contentView, "mVisibleType");
            transformationStartType = field(contentView, "mTransformationStartVisibleType");
            getActualHeight = method(expandableView, "getActualHeight");
            getMaxContentHeight = method(rowClass, "getMaxContentHeight");
            setActualHeight = method(rowClass, "setActualHeight", int.class, boolean.class);
            setUserSwipingToExpand = method(rowClass, "setUserSwipingToExpandRow", boolean.class);
            setClipToActualHeight = method(rowClass, "setClipToActualHeight", boolean.class);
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
