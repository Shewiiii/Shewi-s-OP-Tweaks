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
    private static final String CHANNEL = "framerate";
    private static final int NOTICE = 5;
    private static final long MODE_CONFIRMATION_MS = 8_000;

    private Process helper;
    private Process idleHelper;
    private boolean idleReady;
    private PowerManager power;
    private DisplayManager displays;
    private Rate pendingRate;
    private boolean modeWarningShown;
    private boolean destroyed;
    private boolean starting;
    private final Handler deadline = new Handler(Looper.getMainLooper());
    private final Runnable startTimeout = () -> fail("The root manager did not respond.");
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
        if (!brand.contains("oneplus") && !brand.contains("oppo")) {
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
        return preferences(context).getBoolean(ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(ENABLED, enabled).apply();
        var intent = new Intent(context, FramerateService.class);
        if (enabled) {
            try {
                context.startForegroundService(intent);
            } catch (RuntimeException failure) {
                preferences(context).edit().putBoolean(ENABLED, false).apply();
                throw failure;
            }
        } else {
            context.stopService(intent);
        }
    }

    static void restore(Context context) {
        if (enabled(context)) {
            try {
                setEnabled(context, true);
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
        if (!enabled(this) || rate == null) {
            if (enabled(this)) {
                fail("No supported high refresh rate is available.");
            } else {
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (!starting) {
            starting = true;
            deadline.postDelayed(startTimeout, 90_000);
            new Thread(() -> runHelper(rate), "framerate-root").start();
        }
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
                                updateAllowed();
                                new Thread(() -> runIdleHelper(rate), "framerate-idle-root").start();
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
        deadline.post(() -> fail(result));
    }

    private void runIdleHelper(Rate rate) {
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
                                idleReady = true;
                                updateIdleAllowed(Boolean.TRUE.equals(allowed));
                            }
                        });
                    } else {
                        Log.w("FramerateUnlocker", line);
                    }
                }
            }
        } catch (IOException failure) {
            Log.w("FramerateUnlocker", "Could not start the 1 Hz idle control", failure);
        } finally {
            deadline.post(() -> {
                idleReady = false;
                idleHelper = null;
            });
        }
    }

    private void updateIdleAllowed(boolean allow) {
        if (!idleReady || idleHelper == null) {
            return;
        }
        try {
            sendAllowed(idleHelper, allow);
        } catch (IOException failure) {
            Log.w("FramerateUnlocker", "Could not update the 1 Hz idle control", failure);
            closeHelper(idleHelper);
            idleReady = false;
        }
    }

    private void updateAllowed() {
        if (destroyed || helper == null) {
            return;
        }
        boolean next = power.isInteractive() && !power.isPowerSaveMode()
                && power.getCurrentThermalStatus() < PowerManager.THERMAL_STATUS_MODERATE;
        if (Boolean.valueOf(next).equals(allowed)) {
            return;
        }
        try {
            if (!next) {
                pendingRate = null;
                deadline.removeCallbacks(modeTimeout);
                updateIdleAllowed(false);
            }
            sendAllowed(helper, next);
            allowed = next;
            if (next) {
                updateIdleAllowed(true);
            }
        } catch (IOException failure) {
            fail("Could not update the refresh-rate controller.");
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

    private void fail(String error) {
        if (!destroyed && enabled(this)) {
            Log.w("FramerateUnlocker", error);
            preferences(this).edit().putBoolean(ENABLED, false).apply();
            Toast.makeText(this, error, Toast.LENGTH_LONG).show();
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
                .setContentText("System-wide adaptive refresh")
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
