package dev.shewisoptweaks.notifications;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageButton;
import android.widget.ImageView;

import java.lang.reflect.Method;

import dev.shewisoptweaks.SystemUiSettings;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class NotificationHistoryHook implements IXposedHookLoadPackage {
    private static final String KEY = SystemUiSettings.NOTIFICATION_HISTORY_SHORTCUT_KEY;
    private static final String BUTTON_TAG = "shewi_notification_history_button";
    private static final int BUTTON_GAP_DP = 16;

    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        String systemUi = NotificationHistorySupport.SYSTEM_UI;
        if (!systemUi.equals(param.packageName) || !systemUi.equals(param.processName)
                || !SystemUiSettings.supportsBasicSystemUi(param.appInfo)) {
            return;
        }

        try {
            var api = NotificationHistorySupport.resolveHeader(param.classLoader);
            XposedBridge.hookMethod(api.init(), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!param.hasThrowable()) {
                        try {
                            addShortcut((View) param.thisObject, api);
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                            logFailure("adding shortcut", failure);
                        }
                    }
                }
            });
            syncAfter(api.refreshBackground(), true);
            syncAfter(api.updateClickAbilities(), false);
            XposedBridge.log("Notification History: split shade hook loaded");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logFailure("checking System UI compatibility", failure);
        }
    }

    private static void syncAfter(Method method, boolean refreshStyle) {
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!param.hasThrowable() && param.thisObject instanceof View header
                        && header.findViewWithTag(BUTTON_TAG) instanceof HistoryButton button) {
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        button.sync(refreshStyle);
                    } else {
                        button.post(() -> button.sync(refreshStyle));
                    }
                }
            }
        });
    }

    private static void addShortcut(View header, NotificationHistorySupport.Header api)
            throws ReflectiveOperationException {
        var context = header.getContext();
        if (!NotificationHistorySupport.hasEntryPoint(context)
                || !(api.bell().get(header) instanceof ImageView bell)
                || !(bell.getParent() instanceof ViewGroup parent)
                || bell.getId() != NotificationHistorySupport.resource(context, "settings_button", "id")
                || parent.getId() != NotificationHistorySupport.resource(context, "settings_button_container", "id")
                || !api.layoutParams().getDeclaringClass().isInstance(bell.getLayoutParams())
                || parent.findViewWithTag(BUTTON_TAG) != null) {
            return;
        }

        var bellParams = bell.getLayoutParams();
        if (bellParams.width <= 0 || bellParams.height <= 0) {
            return;
        }

        // Make a new constraint widget instead of copying the bell's LayoutParams
        var buttonParams = (ViewGroup.MarginLayoutParams) api.layoutParams()
                .newInstance(bellParams.width, bellParams.height);
        api.endToStart().setInt(buttonParams, bell.getId());
        api.topToTop().setInt(buttonParams, bell.getId());
        buttonParams.setMarginEnd(Math.round(
                BUTTON_GAP_DP * context.getResources().getDisplayMetrics().density));

        parent.addView(new HistoryButton(context, header, bell, api), buttonParams);
    }

    private static final class HistoryButton extends ImageButton {
        private final View header;
        private final ImageView bell;
        private final NotificationHistorySupport.Header api;
        private final ContentObserver observer;
        private final OnLayoutChangeListener bellLayout;
        private final ViewTreeObserver.OnPreDrawListener bellAnimation = () -> {
            syncBellAnimation();
            return true;
        };
        private ViewTreeObserver animationObserver;
        private boolean shortcutEnabled;
        private boolean hasNativeStyle;
        private boolean styleFailed;

        HistoryButton(Context context, View header, ImageView bell, NotificationHistorySupport.Header api) {
            super(context, null, 0);
            this.header = header;
            this.bell = bell;
            this.api = api;
            bellLayout = (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> sync(false);
            observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    refreshSetting();
                }
            };

            setId(View.generateViewId());
            setTag(BUTTON_TAG);
            int labelId = NotificationHistorySupport.resource(context, "notification_history_button_description",
                    "string");
            var label = labelId == 0 ? "Notification history" : context.getText(labelId);
            setContentDescription(label);
            setTooltipText(label);
            setImageResource(NotificationHistorySupport.resource(context, "notif_footer_btn_history", "drawable"));
            setOnClickListener(view -> openHistory());
            setFocusable(true);
            setVisibility(View.GONE);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getContext().getContentResolver().registerContentObserver(Settings.Global.getUriFor(KEY), false,
                    observer);
            bell.addOnLayoutChangeListener(bellLayout);
            refreshSetting();
        }

        @Override
        protected void onDetachedFromWindow() {
            getContext().getContentResolver().unregisterContentObserver(observer);
            bell.removeOnLayoutChangeListener(bellLayout);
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

        private void refreshSetting() {
            shortcutEnabled = SystemUiSettings.isEnabled(getContext(), KEY);
            sync(false);
        }

        void sync(boolean refreshStyle) {
            if (!isAttachedToWindow() || !shortcutEnabled || styleFailed || bell.getParent() != getParent()
                    || bell.getVisibility() != View.VISIBLE) {
                hide();
                return;
            }

            var bellParams = bell.getLayoutParams();
            var params = getLayoutParams();
            if (bellParams.width > 0 && bellParams.height > 0
                    && (params.width != bellParams.width || params.height != bellParams.height)) {
                params.width = bellParams.width;
                params.height = bellParams.height;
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
                logFailure("styling shortcut", failure);
            }
        }

        private void hide() {
            setVisibility(View.GONE);
            if (!hasNativeStyle) {
                return;
            }

            try {
                var manager = api.blurManager().invoke(header);
                api.releaseBlur().invoke(manager, this, true, "Notification History hidden");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                logFailure("releasing shortcut blur", failure);
            } finally {
                hasNativeStyle = false;
                setBackground(null);
            }
        }

        private void openHistory() {
            if (!shortcutEnabled || !bell.isClickable() || !isShown()) {
                return;
            }
            try {
                Object starter = api.activityStarter().get(header);
                if (starter != null) {
                    api.openActivity().invoke(starter, NotificationHistorySupport.historyIntent(), 0);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                logFailure("opening notification history", failure);
            }
        }
    }

    private static void logFailure(String stage, Throwable failure) {
        XposedBridge.log("Notification History: " + stage + " failed (" + failure + ")");
    }
}
