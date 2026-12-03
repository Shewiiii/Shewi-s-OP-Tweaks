package dev.shewisoptweaks;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import dev.shewisoptweaks.notifications.NotificationHistorySupport;

public final class SystemUiSettings {
    public static final String ACTIVE_APPS_KEY = "shewi_op_tweaks_split_active_apps";

    public static final String KEEP_LOCKSCREEN_NOTIFICATIONS_KEY =
            "shewi_op_tweaks_keep_lockscreen_notifications";

    public static final String NOTIFICATION_HISTORY_SHORTCUT_KEY =
            "shewi_op_tweaks_notification_history_shortcut";

    private static final String SYSTEM_UI = "com.android.systemui";

    public enum Mod {
        PILL_KILLER,
        ACTIVE_APPS,
        NOTIFICATIONS,
        NOTIFICATION_HISTORY
    }

    public static boolean supportsBasicSystemUi(ApplicationInfo app) {
        return app != null
                && SYSTEM_UI.equals(app.packageName)
                && (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && app.sourceDir != null;
    }

    public static boolean supportsMod(Context context, Mod mod) {
        try {
            var flags = PackageManager.ApplicationInfoFlags.of(0L);
            ApplicationInfo app = context.getPackageManager().getApplicationInfo(SYSTEM_UI, flags);
            if (!supportsBasicSystemUi(app)) {
                return false;
            }
            Context systemUi = context.createPackageContext(
                    SYSTEM_UI, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            if (mod == Mod.NOTIFICATION_HISTORY && !NotificationHistorySupport.hasEntryPoint(systemUi)) {
                return false;
            }
            return structuralSupport(systemUi.getClassLoader(), mod);
        } catch (PackageManager.NameNotFoundException | SecurityException failure) {
            return false;
        }
    }

    public static boolean supportsMod(ApplicationInfo app, Mod mod, ClassLoader classLoader) {
        return supportsBasicSystemUi(app) && structuralSupport(classLoader, mod);
    }

    private static boolean structuralSupport(ClassLoader loader, Mod mod) {
        if (loader == null) {
            return false;
        }
        try {
            return switch (mod) {
                case PILL_KILLER -> supportsCapsuleKiller(loader);
                case ACTIVE_APPS -> supportsActiveApps(loader);
                case NOTIFICATIONS -> lockscreenPostedBeforeLockCheck(loader).getReturnType()
                        == boolean.class && lockscreenNotificationVisibility(loader).getReturnType()
                        == boolean.class;
                case NOTIFICATION_HISTORY -> NotificationHistorySupport.hasHeader(loader);
            };
        } catch (ReflectiveOperationException | LinkageError failure) {
            return false;
        }
    }

    public static Method lockscreenPostedBeforeLockCheck(ClassLoader loader)
            throws ReflectiveOperationException {
        Class<?> debug = loader.loadClass(
                "com.oplus.systemui.notification.debug.OplusNotificationDebug");
        return method(debug, "getSkipCheckPostedBeforeLock");
    }

    public static Method lockscreenNotificationVisibility(ClassLoader loader)
            throws ReflectiveOperationException {
        Class<?> provider = loader.loadClass(
                "com.oplus.systemui.statusbar.notification.interruption."
                        + "OplusKeyguardNotificationVisibilityProviderExImpl");
        Class<?> entry = loader.loadClass(SYSTEM_UI + ".statusbar.notification.collection.NotificationEntry");
        return method(provider, "shouldHideNotification", entry);
    }

    private static boolean supportsCapsuleKiller(ClassLoader loader)
            throws ReflectiveOperationException {
        String notification = SYSTEM_UI + ".statusbar.notification.";
        Class<?> window = loader.loadClass(SYSTEM_UI + ".shade.NotificationShadeWindowView");
        Class<?> stack = loader.loadClass(notification + "stack.NotificationStackScrollLayout");
        Class<?> row = loader.loadClass(notification + "row.ExpandableNotificationRow");
        Class<?> expandableView = loader.loadClass(notification + "row.ExpandableView");

        method(window, "dispatchTouchEvent", MotionEvent.class);
        Field ambient = field(stack, "mAmbientState");
        field(ambient.getType(), "mStatusBarState");
        method(stack, "getOwnScrollY");
        method(stack, "getChildAtRawPosition", float.class, float.class);
        field(row, "mShowingPublic");
        method(row, "shouldShowPublic");
        method(row, "areGutsExposed");
        method(row, "isContentExpandable");
        method(row, "isShowingExpanded");
        method(row, "isSummaryWithChildren");

        Field expandHelper = field(stack, "mExpandHelper");
        Field expandHelperExtension = field(expandHelper.getType(), "mExt");
        Class<?> extension = loader.loadClass("com.oplus.systemui.OplusExpandHelperExImpl");
        field(extension, "expandTriggeredFlag");
        method(extension, "triggerExpand", expandableView, MotionEvent.class,
                float.class, float.class, float.class, String.class);

        Class<?> delegate = loader.loadClass(
                "com.oplus.systemui.notification.material.NotificationSpotLightDelegate");
        Field companion = field(delegate, "Companion");
        method(companion.getType(), "suppressUntilPointerUp", View.class, boolean.class);

        Class<?> stateManager = loader.loadClass(
                "com.oplus.systemui.notification.lockscreen."
                        + "statemanager.LockScreenNotificationExtStateManager");
        method(stateManager, "goToExtState", boolean.class, int.class,
                String.class, int.class, android.os.Bundle.class);
        method(stateManager, "getExtState");
        method(stateManager, "onEnterKeyguard");
        return true;
    }

    private static boolean supportsActiveApps(ClassLoader loader)
            throws ReflectiveOperationException {
        Class<?> header = loader.loadClass(
                "com.oplus.systemui.plugins.qs.quickentrance.OplusQSQuickEntranceComponent");
        method(header, "onInit");
        field(header, "leftPlaceHolder");
        method(header, "getEditBtnBackgroundProxy");
        method(header, "refreshItemViewBackground$1");
        Class<?> background = method(header, "getEditBtnBackgroundProxy").getReturnType();
        method(background, "refreshViewBackground");
        Field menu = field(header, "qsMoreButtonPopupWindowController");
        Field dialog = field(menu.getType(), "fgsDialogController");
        method(dialog.getType(), "getTitle");
        method(dialog.getType(), "showDialog", View.class);
        return true;
    }

    private static Method method(Class<?> owner, String name, Class<?>... types)
            throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    public static boolean isEnabled(Context context, String key) {
        return Settings.Global.getInt(context.getContentResolver(), key, 0) == 1;
    }

    private SystemUiSettings() {
    }
}
