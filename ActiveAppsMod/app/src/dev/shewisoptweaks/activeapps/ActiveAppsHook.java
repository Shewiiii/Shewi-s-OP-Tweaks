package dev.shewisoptweaks.activeapps;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager.NameNotFoundException;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.lang.reflect.Method;

import dev.shewisoptweaks.SystemUiSettings;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class ActiveAppsHook implements IXposedHookLoadPackage {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String APP_PACKAGE = "dev.shewisoptweaks";
    private static final int TOUCH_TARGET_DP = 48;
    private static final String HEADER =
            "com.oplus.systemui.plugins.qs.quickentrance.OplusQSQuickEntranceComponent";
    private static final String BUTTON_TAG = "shewi_op_tweaks_active_apps_button";
    private static final String KEY = SystemUiSettings.ACTIVE_APPS_KEY;

    @Override
    public void handleLoadPackage(LoadPackageParam param) {
        if (!SYSTEM_UI.equals(param.packageName) || !SYSTEM_UI.equals(param.processName)
                || !SystemUiSettings.supportsBasicSystemUi(param.appInfo)
                || !supportsDevice(param.classLoader)) {
            return;
        }

        try {
            install(param.classLoader);
            XposedBridge.log("Active Apps Mod: split Quick Settings hook loaded");
        } catch (Throwable failure) {
            logFailure("hook installation", failure);
        }
    }

    public static boolean supportsDevice(ClassLoader loader) {
        try {
            resolveInstall(loader);
            return true;
        } catch (ReflectiveOperationException | LinkageError failure) {
            XposedBridge.log("Active Apps Mod: structural compatibility failed ("
                    + failure.getClass().getSimpleName() + ")");
            return false;
        }
    }

    private static void resolveInstall(ClassLoader loader) throws ReflectiveOperationException {
        var header = loader.loadClass(HEADER);
        var init = header.getDeclaredMethod("onInit");
        var placeholder = header.getDeclaredField("leftPlaceHolder");
        var editBackground = header.getDeclaredMethod("getEditBtnBackgroundProxy");
        var refreshBackground = header.getDeclaredMethod("refreshItemViewBackground$1");
        Class<?> backgroundClass = editBackground.getReturnType();
        var refreshProxy = backgroundClass.getDeclaredMethod("refreshViewBackground");
        var menu = header.getDeclaredField("qsMoreButtonPopupWindowController");
        var dialog = menu.getType().getDeclaredField("fgsDialogController");
        var title = dialog.getType().getDeclaredMethod("getTitle");
        var showDialog = dialog.getType().getDeclaredMethod("showDialog", View.class);
        placeholder.setAccessible(true);
        editBackground.setAccessible(true);
        menu.setAccessible(true);
        dialog.setAccessible(true);
    }

    private static void install(ClassLoader loader) throws ReflectiveOperationException {
        resolveInstall(loader);
        var header = loader.loadClass(HEADER);
        var init = header.getDeclaredMethod("onInit");
        var placeholder = header.getDeclaredField("leftPlaceHolder");
        var editBackground = header.getDeclaredMethod("getEditBtnBackgroundProxy");
        var refreshBackground = header.getDeclaredMethod("refreshItemViewBackground$1");
        Class<?> backgroundClass = editBackground.getReturnType();
        var refreshProxy = backgroundClass.getDeclaredMethod("refreshViewBackground");
        var menu = header.getDeclaredField("qsMoreButtonPopupWindowController");
        var dialog = menu.getType().getDeclaredField("fgsDialogController");
        var title = dialog.getType().getDeclaredMethod("getTitle");
        var showDialog = dialog.getType().getDeclaredMethod("showDialog", View.class);
        placeholder.setAccessible(true);
        editBackground.setAccessible(true);
        menu.setAccessible(true);
        dialog.setAccessible(true);

        XposedBridge.hookMethod(init, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable()) {
                    return;
                }

                try {
                    View slot = (View) placeholder.get(param.thisObject);
                    Object controller = dialog.get(menu.get(param.thisObject));
                    Object stockBackground = editBackground.invoke(param.thisObject);
                    addButton(slot, (CharSequence) title.invoke(controller), stockBackground, refreshProxy, view -> {
                        var keyguard = view.getContext().getSystemService(KeyguardManager.class);
                        if (keyguard == null || keyguard.isKeyguardLocked()
                                || !SystemUiSettings.isEnabled(view.getContext(), KEY)) {
                            return;
                        }

                        try {
                            showDialog.invoke(controller, view);
                        } catch (ReflectiveOperationException failure) {
                            logFailure("opening the dialog", failure);
                        }
                    });
                } catch (Throwable failure) {
                    logFailure("binding the header button", failure);
                }
            }
        });
        XposedBridge.hookMethod(refreshBackground, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    View slot = (View) placeholder.get(param.thisObject);
                    if (slot != null && slot.getParent() instanceof ViewGroup parent
                            && parent.findViewWithTag(BUTTON_TAG) instanceof ShortcutButton button) {
                        button.refreshBackground();
                    }
                } catch (ReflectiveOperationException failure) {
                    logFailure("refreshing the button background", failure);
                }
            }
        });
    }

    private static void addButton(View slot, CharSequence label, Object stockBackground,
            Method refreshProxy, View.OnClickListener click)
            throws ReflectiveOperationException, NameNotFoundException {
        if (!(slot.getParent() instanceof ViewGroup parent) || parent.findViewWithTag(BUTTON_TAG) != null) {
            return;
        }

        Context context = slot.getContext();
        var resources = context.getResources();
        int editId = resources.getIdentifier("qs_edit_button", "id", SYSTEM_UI);
        View edit = parent.findViewById(editId);
        if (!(edit instanceof ImageView)) {
            return;
        }

        var appResources = context.getPackageManager().getResourcesForApplication(APP_PACKAGE);
        int icon = appResources.getIdentifier("active_apps_more", "drawable", APP_PACKAGE);
        var stockParams = (ViewGroup.MarginLayoutParams) edit.getLayoutParams();
        int target = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, TOUCH_TARGET_DP, resources.getDisplayMetrics()));

        // The stock copy constructor shares a constraint widget, so give the button its own
        Class<?> paramsClass = stockParams.getClass();
        var constructor = paramsClass.getDeclaredConstructor(int.class, int.class);
        var buttonParams = (ViewGroup.MarginLayoutParams) constructor.newInstance(target, target);
        paramsClass.getField("startToStart").setInt(buttonParams, 0);
        paramsClass.getField("endToEnd").setInt(buttonParams, 0);
        paramsClass.getField("topToTop").setInt(buttonParams, editId);
        paramsClass.getField("bottomToBottom").setInt(buttonParams, editId);

        var face = new ImageView(context);
        face.setScaleType(ImageView.ScaleType.CENTER);
        face.setImageDrawable(appResources.getDrawable(icon, null));
        face.setDuplicateParentStateEnabled(true);
        face.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        // Use the stock color and corner radius with a separate drawable for this view
        Class<?> backgroundClass = stockBackground.getClass();
        var weight = backgroundClass.getDeclaredField("weight");
        var radiusProvider = backgroundClass.getDeclaredField("radiusProvider");
        weight.setAccessible(true);
        radiusProvider.setAccessible(true);
        var proxyConstructor = backgroundClass.getDeclaredConstructor(
                View.class, Float.class, radiusProvider.getType());
        Object backgroundProxy = proxyConstructor.newInstance(face, weight.get(stockBackground),
                radiusProvider.get(stockBackground));

        var button = new ShortcutButton(context, backgroundProxy, refreshProxy);
        button.setId(View.generateViewId());
        button.setTag(BUTTON_TAG);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setOnClickListener(click);
        button.setVisibility(View.GONE);
        button.addView(face, new FrameLayout.LayoutParams(stockParams.width, stockParams.height, Gravity.CENTER));

        button.refreshBackground();
        observeSetting(button);
        parent.addView(button, buttonParams);
    }

    private static void observeSetting(View button) {
        var resolver = button.getContext().getContentResolver();
        Runnable refresh = () -> button.setVisibility(
                SystemUiSettings.isEnabled(button.getContext(), KEY) ? View.VISIBLE : View.GONE);
        var observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                refresh.run();
            }
        };
        button.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                resolver.registerContentObserver(Settings.Global.getUriFor(KEY), false, observer);
                refresh.run();
            }

            @Override
            public void onViewDetachedFromWindow(View view) {
                resolver.unregisterContentObserver(observer);
            }
        });
    }

    private static final class ShortcutButton extends FrameLayout {
        private final Object backgroundProxy;
        private final Method refreshProxy;

        ShortcutButton(Context context, Object backgroundProxy, Method refreshProxy) {
            super(context);
            this.backgroundProxy = backgroundProxy;
            this.refreshProxy = refreshProxy;
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return Button.class.getName();
        }

        void refreshBackground() throws ReflectiveOperationException {
            refreshProxy.invoke(backgroundProxy);
        }
    }

    private static void logFailure(String stage, Throwable failure) {
        XposedBridge.log("Active Apps Mod: " + stage + " failed (" + failure.getClass().getSimpleName() + ")");
    }
}
