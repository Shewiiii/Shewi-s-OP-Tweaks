package dev.shewisoptweaks.notifications;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class NotificationTraySupport {
    static final String SYSTEM_UI = "com.android.systemui";
    private static final String HEADER = "com.oplus.systemui.separate.OplusQSSimpleHeader";
    private static final String ACTIVE_APPS_DIALOG =
            "com.oplus.systemui.plugins.qs.quickentrance.dialog.OplusQSFgsDialogController";

    public static boolean hasTrayResources(Context systemUi) {
        return resource(systemUi, "settings_button", "id") != 0
                && resource(systemUi, "settings_button_container", "id") != 0;
    }

    public static boolean hasHistoryEntry(Context systemUi) {
        return resource(systemUi, "notif_footer_btn_history", "drawable") != 0
                && historyIntent().resolveActivity(systemUi.getPackageManager()) != null;
    }

    public static boolean supportsHistory(ClassLoader loader) throws ReflectiveOperationException {
        var header = resolveHeader(loader);
        resolveHistory(header.init().getDeclaringClass());
        return true;
    }

    public static boolean supportsActiveApps(ClassLoader loader) throws ReflectiveOperationException {
        resolveHeader(loader);
        resolveActiveAppsDialog(loader);
        return true;
    }

    private static Intent historyIntent() {
        return new Intent("android.settings.NOTIFICATION_HISTORY")
                .setPackage("com.android.settings")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static int resource(Context context, String name, String type) {
        return context.getResources().getIdentifier(name, type, SYSTEM_UI);
    }

    static Header resolveHeader(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> header = loader.loadClass(HEADER);
        Class<?> params = loader.loadClass("androidx.constraintlayout.widget.ConstraintLayout$LayoutParams");

        Field bell = header.getDeclaredField("settingsButton");
        if (!ViewGroup.class.isAssignableFrom(header)
                || !ViewGroup.MarginLayoutParams.class.isAssignableFrom(params)
                || !bell.getType().isAssignableFrom(ImageButton.class)) {
            throw new NoSuchFieldException("Unexpected notification header or button type");
        }
        bell.setAccessible(true);

        Method blurManager = header.getDeclaredMethod("getViewBlurManager");
        blurManager.setAccessible(true);
        return new Header(
                header.getDeclaredMethod("onInit"),
                header.getDeclaredMethod("refreshSettingsButtonBackground"),
                header.getDeclaredMethod("updateClickAbilities"),
                bell, blurManager,
                blurManager.getReturnType().getMethod("releaseBlurProxyForView", View.class, boolean.class,
                        String.class),
                params.getConstructor(int.class, int.class),
                params.getField("endToStart"),
                params.getField("topToTop"));
    }

    static History resolveHistory(Class<?> header) throws ReflectiveOperationException {
        Field activityStarter = header.getDeclaredField("activityStarter");
        activityStarter.setAccessible(true);
        var openActivity = activityStarter.getType().getMethod("postStartActivityDismissingKeyguard",
                Intent.class, int.class);
        return new History(activityStarter, openActivity);
    }

    static Method resolveActiveAppsDialog(ClassLoader loader) throws ReflectiveOperationException {
        var showDialog = loader.loadClass(ACTIVE_APPS_DIALOG).getDeclaredMethod("showDialog", View.class);
        showDialog.setAccessible(true);
        return showDialog;
    }

    record Header(Method init, Method refreshBackground, Method updateClickAbilities, Field bell,
            Method blurManager, Method releaseBlur, Constructor<?> layoutParams, Field endToStart,
            Field topToTop) {
    }

    record History(Field activityStarter, Method openActivity) {
        void open(View header) throws ReflectiveOperationException {
            Object starter = activityStarter.get(header);
            if (starter != null) {
                openActivity.invoke(starter, historyIntent(), 0);
            }
        }
    }

    private NotificationTraySupport() {
    }
}
