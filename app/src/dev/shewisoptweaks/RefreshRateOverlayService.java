package dev.shewisoptweaks;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class RefreshRateOverlayService extends Service {
    private static final String ENABLED = "showActualRefreshRate";
    private static final String CHANNEL = "panel_refresh_rate";
    private static final String LABEL = "Display actual refresh rate";
    private static final String WAITING = "– Hz";
    private static final int NOTICE = 6;
    private static final long UNLOCK_CHECK_MS = 500;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> fail("The root manager did not respond.");
    private final Runnable unlockCheck = this::updateVisibility;
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateVisibility();
        }
    };

    private WindowManager windows;
    private TextView badge;
    private Process sampler;
    private boolean ready;
    private boolean destroyed;
    private Boolean sampling;

    static boolean supportedPhone() {
        String brand = (Build.BRAND + " " + Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        return brand.contains("oneplus") || brand.contains("oppo");
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("framerate", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return preferences(context).getBoolean(ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        if (enabled && !Settings.canDrawOverlays(context)) {
            return;
        }

        var preferences = preferences(context);
        preferences.edit().putBoolean(ENABLED, enabled).apply();
        var intent = new Intent(context, RefreshRateOverlayService.class);
        if (!enabled) {
            context.stopService(intent);
            return;
        }
        try {
            context.startForegroundService(intent);
        } catch (RuntimeException failure) {
            preferences.edit().putBoolean(ENABLED, false).apply();
            throw failure;
        }
    }

    static void restore(Context context) {
        if (enabled(context)) {
            try {
                setEnabled(context, Settings.canDrawOverlays(context));
            } catch (RuntimeException failure) {
                Log.w("RefreshRateOverlay", "Could not restore the refresh-rate overlay", failure);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        var filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTICE, notification());
        if (!enabled(this) || !Settings.canDrawOverlays(this) || !supportedPhone()) {
            fail("Display refresh rate requires overlay access on a compatible phone.");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (badge == null) {
            try {
                attachBadge();
            } catch (RuntimeException failure) {
                fail("Could not display the refresh-rate overlay.");
                return START_NOT_STICKY;
            }
            main.postDelayed(timeout, 90_000);
            new Thread(this::readRates, "panel-refresh-root").start();
        }
        updateVisibility();
        return START_STICKY;
    }

    private void attachBadge() {
        var display = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        var visual = createDisplayContext(display).createWindowContext(type, null);
        windows = visual.getSystemService(WindowManager.class);

        var label = new TextView(visual);
        label.setText(WAITING);
        label.setTextSize(12);
        label.setTextColor(Color.WHITE);
        label.setTypeface(Typeface.MONOSPACE);
        label.setGravity(Gravity.CENTER);
        label.setMinWidth(dp(visual, 56));
        label.setPadding(dp(visual, 6), dp(visual, 3), dp(visual, 6), dp(visual, 3));
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        label.setVisibility(View.GONE);
        var background = new GradientDrawable();
        background.setColor(0xe8000000);
        background.setCornerRadius(dp(visual, 8));
        label.setBackground(background);

        var params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = dp(visual, 8);
        params.y = dp(visual, 4);
        params.alpha = 0.75f;
        params.setTitle(LABEL);
        windows.addView(label, params);
        badge = label;
    }

    private static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    private void readRates() {
        String error = "Could not read the panel refresh rate. Check root access and device support.";
        try {
            Process launched = RootPalette.startCommand(RootPalette.appProcessCommand(this, PanelRefreshCommand.class));
            main.post(() -> {
                if (destroyed) {
                    closeSampler(launched);
                } else {
                    sampler = launched;
                }
            });
            try (var output = new BufferedReader(new InputStreamReader(
                    launched.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = output.readLine()) != null) {
                    if (PanelRefreshCommand.READY.equals(line)) {
                        main.post(() -> {
                            if (!destroyed) {
                                ready = true;
                                main.removeCallbacks(timeout);
                                updateVisibility();
                            }
                        });
                    } else if (line.matches("~?[0-9]{1,4}")) {
                        String value = "0".equals(line) ? WAITING : line + " Hz";
                        main.post(() -> {
                            if (!destroyed && Boolean.TRUE.equals(sampling)) {
                                badge.setText(value);
                            }
                        });
                    } else if (line.startsWith(PanelRefreshCommand.ERROR)) {
                        error = line.substring(PanelRefreshCommand.ERROR.length());
                    }
                }
            }
        } catch (IOException failure) {
            error = failure.getMessage();
        }
        String message = error;
        main.post(() -> fail(message));
    }

    private void updateVisibility() {
        main.removeCallbacks(unlockCheck);
        if (destroyed || badge == null) {
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            fail("Overlay access was removed.");
            return;
        }

        boolean interactive = getSystemService(PowerManager.class).isInteractive();
        boolean show = interactive && !getSystemService(KeyguardManager.class).isKeyguardLocked();
        if (interactive && !show) {
            // ColorOS can omit the unlock broadcast for this receiver
            main.postDelayed(unlockCheck, UNLOCK_CHECK_MS);
        }
        badge.setVisibility(show ? View.VISIBLE : View.GONE);
        if (ready && !Boolean.valueOf(show).equals(sampling)) {
            try {
                var control = sampler.getOutputStream();
                control.write(show ? '1' : '0');
                control.flush();
                sampling = show;
                if (!show) {
                    badge.setText(WAITING);
                }
            } catch (IOException failure) {
                fail("Could not communicate with the panel refresh-rate sampler.");
            }
        }
    }

    private void fail(String error) {
        if (!destroyed && enabled(this)) {
            Log.w("RefreshRateOverlay", error);
            preferences(this).edit().putBoolean(ENABLED, false).apply();
            Toast.makeText(this, error, Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }

    private Notification notification() {
        var manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, LABEL, NotificationManager.IMPORTANCE_LOW));
        var open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle(LABEL)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    private static void closeSampler(Process sampler) {
        try {
            sampler.getOutputStream().close();
        } catch (IOException failure) {
            sampler.destroy();
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        main.removeCallbacks(timeout);
        main.removeCallbacks(unlockCheck);
        unregisterReceiver(screen);
        if (sampler != null) {
            closeSampler(sampler);
        }
        if (badge != null) {
            windows.removeViewImmediate(badge);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
