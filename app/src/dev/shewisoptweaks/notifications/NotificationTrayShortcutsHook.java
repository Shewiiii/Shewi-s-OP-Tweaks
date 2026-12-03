package dev.shewisoptweaks.notifications;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager.NameNotFoundException;
import android.database.ContentObserver;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageButton;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import dev.shewisoptweaks.SystemUiSettings;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class NotificationTrayShortcutsHook implements IXposedHookLoadPackage {
    private static final String APP_PACKAGE = "dev.shewisoptweaks";
    private static final String BUTTON_TAG = "shewi_notification_tray_shortcut";
    private static final int BUTTON_GAP_DP = 16;

    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        String systemUi = NotificationTraySupport.SYSTEM_UI;
        if (!systemUi.equals(param.packageName) || !systemUi.equals(param.processName)
                || !SystemUiSettings.supportsBasicSystemUi(param.appInfo)) {
            return;
        }

        try {
            var api = NotificationTraySupport.resolveHeader(param.classLoader);
            var history = findHistory(api.init().getDeclaringClass());
            var activeApps = findActiveApps(param.classLoader);
            if (history == null && activeApps == null) {
                return;
            }

            XposedBridge.hookMethod(api.init(), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!param.hasThrowable()) {
                        try {
                            addShortcuts((View) param.thisObject, api, history, activeApps);
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                            logFailure("adding shortcuts", failure);
                        }
                    }
                }
            });
            syncAfter(api.refreshBackground(), true);
            syncAfter(api.updateClickAbilities(), false);
            XposedBridge.log("Notification tray: shortcut hook loaded");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logFailure("checking System UI compatibility", failure);
        }
    }

    private static NotificationTraySupport.History findHistory(Class<?> header) {
        try {
            return NotificationTraySupport.resolveHistory(header);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logFailure("finding notification history", failure);
            return null;
        }
    }

    private static ActiveApps findActiveApps(ClassLoader loader) {
        try {
            return new ActiveApps(NotificationTraySupport.resolveActiveAppsDialog(loader));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logFailure("finding the Active Apps dialog", failure);
            return null;
        }
    }

    private static void syncAfter(Method method, boolean refreshStyle) {
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !(param.thisObject instanceof View header)) {
                    return;
                }
                Runnable sync = () -> {
                    if (header.findViewWithTag(BUTTON_TAG) instanceof ShortcutButton button) {
                        button.shortcuts.sync(refreshStyle);
                    }
                };
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    sync.run();
                } else {
                    header.post(sync);
                }
            }
        });
    }

    private static void addShortcuts(View header, NotificationTraySupport.Header api,
            NotificationTraySupport.History history, ActiveApps activeApps)
            throws ReflectiveOperationException {
        var context = header.getContext();
        if (!(api.bell().get(header) instanceof ImageView bell)
                || !(bell.getParent() instanceof ViewGroup parent)
                || bell.getId() != NotificationTraySupport.resource(context, "settings_button", "id")
                || parent.getId() != NotificationTraySupport.resource(context, "settings_button_container", "id")
                || !api.layoutParams().getDeclaringClass().isInstance(bell.getLayoutParams())
                || parent.findViewWithTag(BUTTON_TAG) != null) {
            return;
        }

        var bellParams = bell.getLayoutParams();
        if (bellParams.width <= 0 || bellParams.height <= 0) {
            return;
        }

        var shortcuts = new TrayShortcuts(header, bell, parent, api);
        if (history != null && NotificationTraySupport.hasHistoryEntry(context)) {
            int icon = NotificationTraySupport.resource(context, "notif_footer_btn_history", "drawable");
            shortcuts.add(SystemUiSettings.NOTIFICATION_HISTORY_SHORTCUT_KEY,
                    label(context, "notification_history_button_description", "Notification history"),
                    context.getDrawable(icon), button -> history.open(header));
        }
        if (activeApps != null) {
            try {
                var appResources = context.getPackageManager().getResourcesForApplication(APP_PACKAGE);
                int icon = appResources.getIdentifier("active_apps_more", "drawable", APP_PACKAGE);
                if (icon != 0) {
                    shortcuts.add(SystemUiSettings.ACTIVE_APPS_KEY,
                            label(context, "qs_title_foreground_service", "Active apps"),
                            appResources.getDrawable(icon, null), activeApps::open);
                }
            } catch (NameNotFoundException | RuntimeException failure) {
                logFailure("loading the Active Apps shortcut", failure);
            }
        }

        if (!shortcuts.buttons.isEmpty()) {
            parent.addOnAttachStateChangeListener(shortcuts);
            if (parent.isAttachedToWindow()) {
                shortcuts.onViewAttachedToWindow(parent);
            }
        }
    }

    private static CharSequence label(Context context, String resource, String fallback) {
        int id = NotificationTraySupport.resource(context, resource, "string");
        return id == 0 ? fallback : context.getText(id);
    }

    @FunctionalInterface
    private interface ShortcutAction {
        void open(View button) throws ReflectiveOperationException;
    }

    private static final class TrayShortcuts implements View.OnAttachStateChangeListener {
        private final View header;
        private final ImageView bell;
        private final ViewGroup parent;
        private final NotificationTraySupport.Header api;
        private final List<ShortcutButton> buttons = new ArrayList<>(2);
        private final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                refreshSettings();
            }
        };
        private final View.OnLayoutChangeListener bellLayout =
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> sync(false);

        TrayShortcuts(View header, ImageView bell, ViewGroup parent, NotificationTraySupport.Header api) {
            this.header = header;
            this.bell = bell;
            this.parent = parent;
            this.api = api;
        }

        void add(String key, CharSequence label, Drawable icon, ShortcutAction action)
                throws ReflectiveOperationException {
            var context = header.getContext();
            var bellParams = bell.getLayoutParams();

            // Allocate an independent ConstraintLayout widget for each shortcut
            var params = (ViewGroup.MarginLayoutParams) api.layoutParams()
                    .newInstance(bellParams.width, bellParams.height);
            api.endToStart().setInt(params, bell.getId());
            api.topToTop().setInt(params, bell.getId());
            params.setMarginEnd(Math.round(
                    BUTTON_GAP_DP * context.getResources().getDisplayMetrics().density));

            var button = new ShortcutButton(context, this, key, label, icon, action);
            parent.addView(button, params);
            buttons.add(button);
        }

        @Override
        public void onViewAttachedToWindow(View view) {
            var resolver = view.getContext().getContentResolver();
            for (var button : buttons) {
                resolver.registerContentObserver(Settings.Global.getUriFor(button.key), false, observer);
            }
            bell.addOnLayoutChangeListener(bellLayout);
            parent.post(this::refreshSettings);
        }

        @Override
        public void onViewDetachedFromWindow(View view) {
            view.getContext().getContentResolver().unregisterContentObserver(observer);
            bell.removeOnLayoutChangeListener(bellLayout);
        }

        private void refreshSettings() {
            if (!parent.isAttachedToWindow()) {
                return;
            }
            for (var button : buttons) {
                button.shortcutEnabled = SystemUiSettings.isEnabled(header.getContext(), button.key);
            }
            sync(false);
        }

        void sync(boolean refreshStyle) {
            // Place shortcuts from the bell outward so either one can use the nearest slot
            int anchor = bell.getId();
            for (var button : buttons) {
                try {
                    button.sync(anchor, refreshStyle);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    button.hide();
                    logFailure("positioning a shortcut", failure);
                }
                if (button.getVisibility() == View.VISIBLE) {
                    anchor = button.getId();
                }
            }
        }
    }

    private static final class ShortcutButton extends ImageButton {
        private final TrayShortcuts shortcuts;
        private final ImageView bell;
        private final String key;
        private final ViewTreeObserver.OnPreDrawListener bellAnimation = () -> {
            syncBellAnimation();
            return true;
        };
        private ViewTreeObserver animationObserver;
        private boolean shortcutEnabled;
        private boolean hasNativeStyle;
        private boolean styleFailed;

        ShortcutButton(Context context, TrayShortcuts shortcuts, String key, CharSequence label,
                Drawable icon, ShortcutAction action) {
            super(context, null, 0);
            this.shortcuts = shortcuts;
            this.bell = shortcuts.bell;
            this.key = key;

            setId(View.generateViewId());
            setTag(BUTTON_TAG);
            setContentDescription(label);
            setTooltipText(label);
            setImageDrawable(icon);
            setOnClickListener(view -> {
                if (!shortcutEnabled || !bell.isClickable() || !isShown()) {
                    return;
                }
                try {
                    action.open(view);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    logFailure("opening " + label, failure);
                }
            });
            setFocusable(true);
            setVisibility(View.GONE);
        }

        @Override
        protected void onDetachedFromWindow() {
            stopFollowingBellAnimation();
            hide();
            super.onDetachedFromWindow();
        }

        @Override
        public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            if (!visible) {
                stopFollowingBellAnimation();
            } else if (animationObserver == null) {
                syncBellAnimation();
                animationObserver = getViewTreeObserver();
                animationObserver.addOnPreDrawListener(bellAnimation);
            }
        }

        private void stopFollowingBellAnimation() {
            if (animationObserver != null) {
                if (animationObserver.isAlive()) {
                    animationObserver.removeOnPreDrawListener(bellAnimation);
                }
                animationObserver = null;
            }
        }

        private void syncBellAnimation() {
            // ColorOS can fade and move the bell independently of the tray
            float alpha = bell.getAlpha();
            float transitionAlpha = bell.getTransitionAlpha();
            float translationX = bell.getTranslationX();
            float translationY = bell.getTranslationY();

            if (getAlpha() != alpha) {
                setAlpha(alpha);
            }
            if (getTransitionAlpha() != transitionAlpha) {
                setTransitionAlpha(transitionAlpha);
            }
            if (getTranslationX() != translationX) {
                setTranslationX(translationX);
            }
            if (getTranslationY() != translationY) {
                setTranslationY(translationY);
            }
        }

        void sync(int anchor, boolean refreshStyle) throws ReflectiveOperationException {
            if (!isAttachedToWindow() || !shortcutEnabled || styleFailed || bell.getParent() != getParent()
                    || bell.getVisibility() != View.VISIBLE) {
                hide();
                return;
            }

            var endToStart = shortcuts.api.endToStart();
            var bellParams = bell.getLayoutParams();
            var params = getLayoutParams();
            boolean sizeChanged = bellParams.width > 0 && bellParams.height > 0
                    && (params.width != bellParams.width || params.height != bellParams.height);
            if (endToStart.getInt(params) != anchor || sizeChanged) {
                endToStart.setInt(params, anchor);
                if (sizeChanged) {
                    params.width = bellParams.width;
                    params.height = bellParams.height;
                }
                setLayoutParams(params);
            }

            setPaddingRelative(bell.getPaddingStart(), bell.getPaddingTop(), bell.getPaddingEnd(),
                    bell.getPaddingBottom());
            setScaleType(bell.getScaleType());
            setClickable(bell.isClickable());
            setEnabled(bell.isEnabled());
            setVisibility(View.VISIBLE);

            if (refreshStyle || !hasNativeStyle) {
                applyNativeStyle();
            }
        }

        private void applyNativeStyle() {
            var api = shortcuts.api;
            var header = shortcuts.header;
            try {
                if (api.bell().get(header) != bell) {
                    hide();
                    return;
                }

                // Reuse the stock renderer with a separate blur drawable for the shortcut
                api.bell().set(header, this);
                hasNativeStyle = true;
                try {
                    XposedBridge.invokeOriginalMethod(api.refreshBackground(), header, new Object[0]);
                } finally {
                    api.bell().set(header, bell);
                }
                if (getBackground() == null) {
                    hide();
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                styleFailed = true;
                hide();
                logFailure("styling a shortcut", failure);
            }
        }

        private void hide() {
            setVisibility(View.GONE);
            if (!hasNativeStyle) {
                return;
            }

            try {
                var api = shortcuts.api;
                var manager = api.blurManager().invoke(shortcuts.header);
                api.releaseBlur().invoke(manager, this, true, "Notification tray shortcut hidden");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                logFailure("releasing shortcut blur", failure);
            } finally {
                hasNativeStyle = false;
                setBackground(null);
            }
        }
    }

    private static final class ActiveApps {
        private final Method showDialog;
        private volatile WeakReference<Object> controller = new WeakReference<>(null);

        ActiveApps(Method showDialog) {
            this.showDialog = showDialog;
            XposedBridge.hookAllConstructors(showDialog.getDeclaringClass(), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!param.hasThrowable()) {
                        controller = new WeakReference<>(param.thisObject);
                    }
                }
            });
        }

        void open(View button) throws ReflectiveOperationException {
            var keyguard = button.getContext().getSystemService(KeyguardManager.class);
            if (keyguard == null || keyguard.isKeyguardLocked()) {
                return;
            }

            Object dialog = controller.get();
            if (dialog != null) {
                showDialog.invoke(dialog, button);
            } else {
                XposedBridge.log("Notification tray: Active Apps dialog is unavailable");
            }
        }
    }

    private static void logFailure(String stage, Throwable failure) {
        XposedBridge.log("Notification tray: " + stage + " failed (" + failure + ")");
    }
}
