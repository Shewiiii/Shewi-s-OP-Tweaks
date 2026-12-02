package dev.shewisoptweaks;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.Display;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class FramerateService extends Service {
    private static final String PREFERENCES = "framerate";
    private static final String ENABLED = "enabled";
    private static final String MINIMUM_ENABLED = "minimum_enabled";
    private static final String CHANNEL = "framerate";
    private static final int NOTICE = 5;
    private static final long MODE_CONFIRMATION_MS = 8_000;

    private Process helper;
    private Process idleHelper;
    private boolean idleStarting;
    private Boolean idleAllowed;
    private PowerManager power;
    private DisplayManager displays;
    private Rate pendingRate;
    private boolean modeWarningShown;
    private boolean destroyed;
    private boolean starting;
    private boolean helperReady;
    private final Handler deadline = new Handler(Looper.getMainLooper());
    private final Runnable startTimeout = () -> stopUnlocker("The root manager did not respond.");
    private final Runnable idleStartTimeout = () -> stopMinimum("The root manager did not respond.");
    private final Runnable modeTimeout = this::reportUnconfirmedMode;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int id) {
        }

        @Override
        public void onDisplayRemoved(int id) {
        }

        @Override
        public void onDisplayChanged(int id) {
            if (id == Display.DEFAULT_DISPLAY) {
                verifyMode();
            }
        }
    };
    private Boolean allowed;
    private final PowerManager.OnThermalStatusChangedListener thermalListener = status -> updateAllowed();
    private final BroadcastReceiver powerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateAllowed();
        }
    };

    record Rate(float refreshRate) {
        int hz() {
            return Math.round(refreshRate);
        }
    }

    static Rate supportedRate(Context context) {
        String brand = (Build.BRAND + " " + Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        if (!NativeRefreshPolicy.supportsPolicy() && !brand.contains("oneplus") && !brand.contains("oppo")) {
            return null;
        }

        Display display = context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            return null;
        }
        var active = display.getMode();
        float max = 0f;
        for (var candidate : display.getSupportedModes()) {
            if (candidate.getPhysicalWidth() == active.getPhysicalWidth()
                    && candidate.getPhysicalHeight() == active.getPhysicalHeight()) {
                max = Math.max(max, candidate.getRefreshRate());
            }
        }
        return max > 120.5f ? new Rate(max) : null;
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return !NativeRefreshPolicy.supportsPolicy() && preferences(context).getBoolean(ENABLED, false);
    }

    static boolean minimumEnabled(Context context) {
        return preferences(context).getBoolean(MINIMUM_ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        setOption(context, ENABLED, enabled);
    }

    static void setMinimumEnabled(Context context, boolean enabled) {
        setOption(context, MINIMUM_ENABLED, enabled);
    }

    private static void setOption(Context context, String key, boolean enabled) {
        var prefs = preferences(context);
        boolean previous = prefs.getBoolean(key, false);
        prefs.edit().putBoolean(key, enabled).apply();
        try {
            var intent = new Intent(context, FramerateService.class);
            if (enabled(context) || minimumEnabled(context)) {
                context.startForegroundService(intent);
            } else {
                context.stopService(intent);
            }
        } catch (RuntimeException failure) {
            prefs.edit().putBoolean(key, previous).apply();
            throw failure;
        }
    }

    static void restore(Context context) {
        if (enabled(context) || minimumEnabled(context)) {
            try {
                context.startForegroundService(new Intent(context, FramerateService.class));
            } catch (RuntimeException failure) {
                Log.w("FramerateUnlocker", "Could not start at boot", failure);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        power = getSystemService(PowerManager.class);
        displays = getSystemService(DisplayManager.class);
        displays.registerDisplayListener(displayListener, deadline);
        var filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        power.addThermalStatusListener(getMainExecutor(), thermalListener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTICE, notification());
        Rate rate = supportedRate(this);
        if (!enabled(this) && !minimumEnabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (rate == null) {
            preferences(this).edit().putBoolean(ENABLED, false).putBoolean(MINIMUM_ENABLED, false).apply();
            Toast.makeText(this, "No supported high refresh rate is available.", Toast.LENGTH_LONG).show();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (enabled(this) && !starting) {
            starting = true;
            deadline.postDelayed(startTimeout, 90_000);
            new Thread(() -> runHelper(rate), "framerate-root").start();
        }
        if (minimumEnabled(this) && !idleStarting) {
            idleStarting = true;
            deadline.postDelayed(idleStartTimeout, 90_000);
            new Thread(() -> runIdleHelper(rate), "framerate-idle-root").start();
        }
        updateAllowed();
        return START_STICKY;
    }

    private void runHelper(Rate rate) {
        String error = "Refresh-rate control stopped. Check root access and firmware support.";
        try {
            String shell = RootPalette.appProcessCommand(this, FramerateCommand.class,
                    Float.toString(rate.refreshRate()));
            // ColorOS attributes its display request to the Android system UID
            Process launched = RootPalette.startCommand("exec su 1000 -c " + RootPalette.quote(shell));
            deadline.post(() -> {
                if (destroyed) {
                    closeHelper(launched);
                } else {
                    helper = launched;
                }
            });

            try (var output = new BufferedReader(
                    new InputStreamReader(launched.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = output.readLine()) != null) {
                    if (FramerateCommand.READY.equals(line)) {
                        deadline.post(() -> {
                            if (!destroyed) {
                                deadline.removeCallbacks(startTimeout);
                                helperReady = true;
                                updateAllowed();
                            }
                        });
                    } else if (FramerateCommand.REQUEST_ACCEPTED.equals(line)) {
                        deadline.post(() -> watchRequestedMode(rate));
                    } else if (line.startsWith("Framerate Unlocker") || line.startsWith("Could not release")) {
                        error = line;
                    }
                }
            }
        } catch (IOException failure) {
            error = failure.getMessage();
        }
        String result = error;
        deadline.post(() -> finishUnlocker(result));
    }

    private void runIdleHelper(Rate rate) {
        String error = "Minimum refresh-rate control stopped. Check root access and panel support.";
        try {
            String shell = RootPalette.appProcessCommand(this, FramerateIdleCommand.class,
                    Float.toString(rate.refreshRate()));
            Process launched = RootPalette.startCommand(shell);
            deadline.post(() -> {
                if (destroyed) {
                    closeHelper(launched);
                } else {
                    idleHelper = launched;
                }
            });

            try (var output = new BufferedReader(new InputStreamReader(
                    launched.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = output.readLine()) != null) {
                    if (FramerateIdleCommand.READY.equals(line)) {
                        deadline.post(() -> {
                            if (!destroyed) {
                                deadline.removeCallbacks(idleStartTimeout);
                                idleAllowed = false;
                                updateAllowed();
                            }
                        });
                    } else {
                        Log.w("FramerateUnlocker", line);
                    }
                }
            }
        } catch (IOException failure) {
            error = failure.getMessage();
        }
        String result = error;
        deadline.post(() -> finishMinimum(result));
    }

    private void updateIdleAllowed(boolean allow) {
        if (idleHelper == null || idleAllowed == null || idleAllowed == allow) {
            return;
        }
        try {
            sendAllowed(idleHelper, allow);
            idleAllowed = allow;
        } catch (IOException failure) {
            stopMinimum("Could not update the minimum refresh-rate controller.");
        }
    }

    private void updateAllowed() {
        if (destroyed) {
            return;
        }
        boolean safe = power.isInteractive() && !power.isPowerSaveMode()
                && power.getCurrentThermalStatus() < PowerManager.THERMAL_STATUS_MODERATE;
        updateIdleAllowed(safe && minimumEnabled(this));
        boolean next = safe && enabled(this);
        if (helper == null || !helperReady || Boolean.valueOf(next).equals(allowed)) {
            return;
        }
        try {
            if (!next) {
                pendingRate = null;
                deadline.removeCallbacks(modeTimeout);
            }
            sendAllowed(helper, next);
            allowed = next;
        } catch (IOException failure) {
            stopUnlocker("Could not update the refresh-rate controller.");
        }
    }

    private void watchRequestedMode(Rate rate) {
        if (destroyed || !Boolean.TRUE.equals(allowed)) {
            return;
        }

        pendingRate = rate;
        deadline.removeCallbacks(modeTimeout);
        if (!verifyMode()) {
            deadline.postDelayed(modeTimeout, MODE_CONFIRMATION_MS);
        }
    }

    private boolean verifyMode() {
        if (pendingRate == null) {
            return false;
        }
        var display = displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null || Math.abs(display.getMode().getRefreshRate() - pendingRate.refreshRate()) > 0.1f) {
            return false;
        }

        Log.i("FramerateUnlocker", "Confirmed " + pendingRate.hz() + " Hz display mode.");
        pendingRate = null;
        modeWarningShown = false;
        deadline.removeCallbacks(modeTimeout);
        return true;
    }

    private void reportUnconfirmedMode() {
        if (verifyMode() || pendingRate == null) {
            return;
        }

        var display = displays.getDisplay(Display.DEFAULT_DISPLAY);
        String current = display == null ? "" : " The display is at "
                + Math.round(display.getMode().getRefreshRate()) + " Hz.";
        String message = "Still waiting for the " + pendingRate.hz() + " Hz display mode." + current;
        Log.w("FramerateUnlocker", message);
        if (!modeWarningShown) {
            modeWarningShown = true;
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
    }

    private static void sendAllowed(Process process, boolean allowed) throws IOException {
        var control = process.getOutputStream();
        control.write(allowed ? '1' : '0');
        control.write('\n');
        control.flush();
    }

    private void finishUnlocker(String error) {
        helper = null;
        starting = false;
        stopUnlocker(error);
    }

    private void stopUnlocker(String error) {
        deadline.removeCallbacks(startTimeout);
        deadline.removeCallbacks(modeTimeout);
        helperReady = false;
        allowed = null;
        pendingRate = null;
        if (helper != null) {
            closeHelper(helper);
        }
        reportFailure(ENABLED, error);
    }

    private void finishMinimum(String error) {
        idleHelper = null;
        idleStarting = false;
        stopMinimum(error);
    }

    private void stopMinimum(String error) {
        deadline.removeCallbacks(idleStartTimeout);
        idleAllowed = null;
        if (idleHelper != null) {
            closeHelper(idleHelper);
        }
        reportFailure(MINIMUM_ENABLED, error);
    }

    private void reportFailure(String key, String error) {
        var prefs = preferences(this);
        if (destroyed || !prefs.getBoolean(key, false)) {
            return;
        }

        Log.w("FramerateUnlocker", error);
        prefs.edit().putBoolean(key, false).apply();
        Toast.makeText(this, error, Toast.LENGTH_LONG).show();
        if (!enabled(this) && !minimumEnabled(this)) {
            stopSelf();
        }
    }

    private Notification notification() {
        var manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Framerate Unlocker", NotificationManager.IMPORTANCE_LOW));
        var open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle("Framerate Unlocker")
                .setContentText("Display refresh-rate controls")
                .setSmallIcon(android.R.drawable.ic_menu_rotate)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    private static void closeHelper(Process process) {
        try {
            process.getOutputStream().close();
        } catch (IOException failure) {
            process.destroy();
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        deadline.removeCallbacks(startTimeout);
        deadline.removeCallbacks(idleStartTimeout);
        deadline.removeCallbacks(modeTimeout);
        displays.unregisterDisplayListener(displayListener);
        unregisterReceiver(powerReceiver);
        power.removeThermalStatusListener(thermalListener);
        if (idleHelper != null) {
            closeHelper(idleHelper);
        }
        if (helper != null) {
            closeHelper(helper);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
