package dev.shewisoptweaks;

import android.app.ActivityManager;
import android.app.Application;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.SearchManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.LauncherApps;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.KeyEvent;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.Consumer;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class SnapKeyHook implements IXposedHookLoadPackage {
    private static final String TAG = "ShewiSnapKey";
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String CIRCLE_TO_SEARCH = "dev.shewisoptweaks.action.SNAP_KEY_CIRCLE_TO_SEARCH";
    private static final String STRATEGY = "com.android.server.policy.StrategyActionButtonKeyLaunchApp";
    private static final String TORCH_HELPER = "com.android.server.power.OplusScreenOffTorchHelper";

    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        if (SYSTEM_UI.equals(param.packageName) && SYSTEM_UI.equals(param.processName)) {
            installCircleToSearchReceiver();
            return;
        }
        if (!"android".equals(param.packageName) || Process.myUid() != Process.SYSTEM_UID) {
            return;
        }

        try {
            Class<?> strategy = Class.forName(STRATEGY, false, param.classLoader);
            Class<?> codes = Class.forName("android.view.OplusKeyEvent", false, param.classLoader);
            Method down = strategy.getDeclaredMethod("interceptActionKeyDown", KeyEvent.class);
            Method dispatch = strategy.getDeclaredMethod("injectActionButtonPressKeyEvent", KeyEvent.class);
            int tap = codes.getField("ACTION_BUTTON_SINGLE_TAP").getInt(null);
            int hold = codes.getField("ACTION_BUTTON_LONG_PRESS").getInt(null);
            if (down.getReturnType() != void.class || Modifier.isStatic(down.getModifiers())
                    || dispatch.getReturnType() != void.class || !Modifier.isStatic(dispatch.getModifiers())
                    || tap <= 0 || hold <= 0 || tap == hold) {
                return;
            }

            var context = XposedHelpers.findField(strategy, "mContext");
            if (!Context.class.isAssignableFrom(context.getType())) {
                return;
            }
            var controller = new Controller(param.classLoader, tap, hold);
            var dispatchHook = XposedBridge.hookMethod(dispatch, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam hook) {
                    if (controller.intercept((KeyEvent) hook.args[0])) {
                        hook.setResult(null);
                    }
                }
            });
            try {
                XposedBridge.hookMethod(down, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam hook) throws IllegalAccessException {
                        controller.press((Context) context.get(hook.thisObject), (KeyEvent) hook.args[0]);
                    }
                });
            } catch (RuntimeException | LinkageError failure) {
                dispatchHook.unhook();
                throw failure;
            }
            XposedBridge.log(TAG + ": Snap Key hook installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            XposedBridge.log(TAG + ": Snap Key hook unavailable: " + failure);
        }
    }

    private static void installCircleToSearchReceiver() {
        try {
            Method onCreate = Instrumentation.class.getMethod("callApplicationOnCreate", Application.class);
            XposedBridge.hookMethod(onCreate, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam hook) {
                    var app = (Application) hook.args[0];
                    if (hook.hasThrowable() || !SYSTEM_UI.equals(app.getPackageName())) {
                        return;
                    }

                    try {
                        app.registerReceiver(new BroadcastReceiver() {
                            @Override
                            public void onReceive(Context context, Intent intent) {
                                if (CIRCLE_TO_SEARCH.equals(intent.getAction())) {
                                    startCircleToSearch(context);
                                }
                            }
                        }, new IntentFilter(CIRCLE_TO_SEARCH), "android.permission.STATUS_BAR_SERVICE", null,
                                Context.RECEIVER_NOT_EXPORTED);
                        XposedBridge.log(TAG + ": Circle to Search receiver registered");
                    } catch (RuntimeException failure) {
                        XposedBridge.log(TAG + ": Could not register Circle to Search: " + failure);
                    }
                }
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            XposedBridge.log(TAG + ": Circle to Search receiver unavailable: " + failure);
        }
    }

    private static boolean canOpenOnScreen(Context context) {
        return context.getSystemService(PowerManager.class).isInteractive()
                && !context.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private static void startCircleToSearch(Context context) {
        if (!canOpenOnScreen(context)) {
            return;
        }

        // Contextual Search checks the remote caller permission, so invoke it from System UI
        try {
            Class<?> type = Class.forName("android.app.contextualsearch.ContextualSearchManager");
            Object manager = context.getSystemService(type);
            if (manager != null) {
                int entryPoint = type.getField("ENTRYPOINT_SYSTEM_ACTION").getInt(null);
                type.getMethod("startContextualSearch", int.class).invoke(manager, entryPoint);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logActionFailure("CIRCLE_TO_SEARCH", failure);
        }
    }

    private static void logActionFailure(String action, Throwable failure) {
        Throwable cause = failure instanceof InvocationTargetException invocation ? invocation.getCause() : failure;
        XposedBridge.log(TAG + ": Could not run Snap Key action " + action + ": " + cause);
    }

    private record Binding(Context context, UserHandle user, SnapKeySettings.Config config) {
        boolean matches(Binding other) {
            return other != null && user.equals(other.user) && config.equals(other.config);
        }
    }

    private static final class Controller {
        private final ClassLoader loader;
        private final int tap;
        private final int hold;
        private final Handler handler = Handler.createAsync(Looper.getMainLooper());
        private final SnapKeyTaps taps = new SnapKeyTaps();
        private final Method currentUser = XposedHelpers.findMethodExact(ActivityManager.class, "getCurrentUser");
        private final Method userOf = XposedHelpers.findMethodExact(UserHandle.class, "of", int.class);
        private final Method contextForUser =
                XposedHelpers.findMethodExact(Context.class, "createContextAsUser", UserHandle.class, int.class);

        private Binding activePress;
        private Binding previous;
        private Runnable pendingSingle;
        private PowerManager.WakeLock tapWakeLock;
        private Object screenshotHelper;

        Controller(ClassLoader loader, int tap, int hold) {
            this.loader = loader;
            this.tap = tap;
            this.hold = hold;
        }

        private synchronized void press(Context context, KeyEvent event) {
            activePress = null;
            try {
                Binding next = readBinding(context);
                if (next != null && next.config().enabled()) {
                    activePress = next;
                }
                Binding binding = activePress;
                long time = event.getEventTime();
                handler.post(() -> {
                    if (binding == null || !binding.matches(previous)) {
                        resetTaps();
                    }
                    previous = binding;
                    if (binding != null && taps.press(time)) {
                        cancelSingle();
                    }
                });
            } catch (ReflectiveOperationException | RuntimeException failure) {
                handler.post(this::resetTaps);
                XposedBridge.log(TAG + ": Could not read the Snap Key setting: " + failure);
            }
        }

        private synchronized boolean intercept(KeyEvent event) {
            if (event.getKeyCode() == hold) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    handler.post(this::resetTaps);
                }
                return false;
            }
            if (event.getKeyCode() != tap || activePress == null) {
                return false;
            }

            if (event.getAction() == KeyEvent.ACTION_UP) {
                Binding binding = activePress;
                activePress = null;
                long time = event.getEventTime();
                boolean canceled = event.isCanceled();
                handler.post(() -> {
                    if (canceled) {
                        resetTaps();
                    } else {
                        release(binding, time);
                    }
                });
            }
            // Consume both halves of a short press before the stock shortcut or pill sees it
            return true;
        }

        private Binding readBinding(Context context) throws ReflectiveOperationException {
            if (context == null) {
                return null;
            }
            var user = (UserHandle) userOf.invoke(null, currentUser.invoke(null));
            var userContext = (Context) contextForUser.invoke(context, user, 0);
            return new Binding(userContext, user, SnapKeySettings.read(userContext));
        }

        private void release(Binding binding, long time) {
            var config = binding.config();
            switch (taps.release(time, config.doublePress().type() != SnapKeySettings.Type.NONE)) {
                case SINGLE -> runAction(binding, config.single());
                case DOUBLE -> runAction(binding, config.doublePress());
                case WAIT -> {
                    cancelSingle();
                    pendingSingle = () -> {
                        try {
                            if (taps.finishSingle()) {
                                runAction(binding, config.single());
                            }
                        } finally {
                            cancelSingle();
                        }
                    };
                    if (config.single().type() != SnapKeySettings.Type.NONE) {
                        var power = binding.context().getSystemService(PowerManager.class);
                        if (!power.isInteractive()) {
                            try {
                                var lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG + ":Tap");
                                lock.setReferenceCounted(false);
                                lock.acquire(SnapKeyTaps.DOUBLE_PRESS_MS + 100L);
                                tapWakeLock = lock;
                            } catch (RuntimeException failure) {
                                XposedBridge.log(TAG + ": Could not keep the double-press window awake: " + failure);
                            }
                        }
                    }
                    handler.postAtTime(pendingSingle, time + SnapKeyTaps.DOUBLE_PRESS_MS);
                }
            }
        }

        private void cancelSingle() {
            if (pendingSingle != null) {
                handler.removeCallbacks(pendingSingle);
                pendingSingle = null;
            }
            if (tapWakeLock != null && tapWakeLock.isHeld()) {
                tapWakeLock.release();
            }
            tapWakeLock = null;
        }

        private void resetTaps() {
            cancelSingle();
            taps.reset();
        }

        private void runAction(Binding binding, SnapKeySettings.Action action) {
            if (action.type() == SnapKeySettings.Type.NONE) {
                return;
            }
            Context context = binding.context();
            try {
                var foreground = (UserHandle) userOf.invoke(null, currentUser.invoke(null));
                if (!binding.user().equals(foreground) || !binding.config().equals(SnapKeySettings.read(context))) {
                    return;
                }
                switch (action.type()) {
                    case FLASHLIGHT -> toggleFlashlight(context);
                    case PLAY_PAUSE -> mediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                    case NEXT_TRACK -> mediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT);
                    case PREVIOUS_TRACK -> mediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                    case APP -> {
                        if (canOpenOnScreen(context)) {
                            context.getSystemService(LauncherApps.class)
                                    .startMainActivity(action.component(), binding.user(), null, null);
                        }
                    }
                    case CIRCLE_TO_SEARCH -> {
                        if (canOpenOnScreen(context)) {
                            context.sendBroadcast(new Intent(CIRCLE_TO_SEARCH).setPackage(SYSTEM_UI));
                        }
                    }
                    case DIGITAL_ASSISTANT -> {
                        if (canOpenOnScreen(context)) {
                            startDigitalAssistant(context);
                        }
                    }
                    case SCREENSHOT -> {
                        if (context.getSystemService(PowerManager.class).isInteractive()) {
                            takeScreenshot(context);
                        }
                    }
                    case NONE -> { }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                logActionFailure(action.type().name(), failure);
            }
        }

        private void takeScreenshot(Context context) throws ReflectiveOperationException {
            Class<?> helperType = Class.forName("com.android.internal.util.ScreenshotHelper");
            Class<?> sourceType = Class.forName("android.view.WindowManager$ScreenshotSource");
            int source = sourceType.getField("SCREENSHOT_KEY_OTHER").getInt(null);
            Method takeScreenshot = helperType.getMethod("takeScreenshot", int.class, Handler.class, Consumer.class);
            if (screenshotHelper == null) {
                screenshotHelper = helperType.getConstructor(Context.class).newInstance(context);
            }
            takeScreenshot.invoke(screenshotHelper, source, handler, null);
        }

        private static void startDigitalAssistant(Context context) throws ReflectiveOperationException {
            SearchManager manager = context.getSystemService(SearchManager.class);
            if (manager != null) {
                Class<?> assist = Class.forName("com.android.internal.app.AssistUtils");
                String invocationKey = (String) assist.getField("INVOCATION_TYPE_KEY").get(null);
                int invocationType = assist.getField("INVOCATION_TYPE_ASSIST_BUTTON").getInt(null);
                var arguments = new Bundle();
                arguments.putInt(invocationKey, invocationType);
                SearchManager.class.getMethod("launchAssist", Bundle.class).invoke(manager, arguments);
            }
        }

        private void toggleFlashlight(Context context) throws ReflectiveOperationException {
            Class<?> type = Class.forName(TORCH_HELPER, false, loader);
            Method getInstance = type.getDeclaredMethod("getInstance", Context.class);
            Method flashlight = type.getDeclaredMethod("getFlashlightState", boolean.class);
            Object helper = getInstance.invoke(null, context);
            boolean on = Settings.Secure.getInt(context.getContentResolver(), "flashlight_enabled", 0) != 0;
            // ColorOS chooses the opposite action from the current torch state
            if (helper != null && flashlight.invoke(helper, on) instanceof Runnable toggle) {
                toggle.run();
            }
        }

        private static void mediaKey(Context context, int keyCode) {
            long time = SystemClock.uptimeMillis();
            var audio = context.getSystemService(AudioManager.class);
            audio.dispatchMediaKeyEvent(new KeyEvent(time, time, KeyEvent.ACTION_DOWN, keyCode, 0));
            audio.dispatchMediaKeyEvent(new KeyEvent(time, time, KeyEvent.ACTION_UP, keyCode, 0));
        }
    }
}
