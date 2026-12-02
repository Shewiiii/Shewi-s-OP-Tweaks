package dev.shewisoptweaks;

import android.view.Display;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class FramerateIdleCommand {
    static final String READY = "FRAMERATE_IDLE_READY";
    private static final int PASSIVE_FLOOR_HZ = 1;
    private static final Path FLOOR = Path.of("/sys/kernel/oplus_display/min_fps");
    private static final Path PANEL_RATE = Path.of("/sys/kernel/oplus_display/test_te");
    private static final Path HIGH_BRIGHTNESS = Path.of("/sys/kernel/oplus_display/hbm");

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 0) {
                throw new IOException("Root access is required for the 1 Hz idle override.");
            }
            float rate = Float.parseFloat(args[0]);
            try (var floor = new IdleFloor(rate);
                    var control = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                System.out.println(READY);
                String line;
                while ((line = control.readLine()) != null) {
                    floor.setAllowed("1".equals(line));
                }
            }
        } catch (Exception failure) {
            System.err.println("Framerate idle floor stopped: " + failure);
            System.exit(1);
        }
    }

    private static final class IdleFloor implements AutoCloseable {
        private final float targetRate;
        private final PanelIdleCapabilities panel;
        private final Object displayManager;
        private final Method displayInfo;
        private final Method displayMode;
        private final Field displayState;
        private final ScheduledExecutorService worker =
                Executors.newSingleThreadScheduledExecutor();
        private ScheduledFuture<?> check;
        private int originalFloor;
        private int appliedFloor;
        private int ownedModeId;

        IdleFloor(float rate) throws ReflectiveOperationException, IOException {
            if (!Files.isWritable(FLOOR) || !Files.isReadable(PANEL_RATE) || !Files.isReadable(HIGH_BRIGHTNESS)) {
                throw new IOException("The kernel's display floor controls are unavailable.");
            }
            targetRate = rate;
            panel = PanelIdleCapabilities.probe(Math.round(rate));
            var manager = Class.forName("android.hardware.display.DisplayManagerGlobal");
            displayManager = manager.getMethod("getInstance").invoke(null);
            displayInfo = manager.getMethod("getDisplayInfo", int.class);
            displayMode = displayInfo.getReturnType().getMethod("getMode");
            displayState = displayInfo.getReturnType().getField("state");
        }

        synchronized void setAllowed(boolean allowed) throws IOException, ReflectiveOperationException {
            if (allowed && check == null) {
                check = worker.scheduleWithFixedDelay(this::reconcile, 0, 3, TimeUnit.SECONDS);
            } else if (!allowed && check != null) {
                check.cancel(false);
                check = null;
                restore(modeOf(displayInfo.invoke(displayManager, Display.DEFAULT_DISPLAY)));
            }
        }

        private synchronized void reconcile() {
            if (check == null) {
                return;
            }
            try {
                var info = displayInfo.invoke(displayManager, Display.DEFAULT_DISPLAY);
                var mode = modeOf(info);
                if (mode == null || Math.abs(mode.getRefreshRate() - targetRate) > 0.1f
                        || displayState.getInt(info) != Display.STATE_ON || read(HIGH_BRIGHTNESS) != 0) {
                    restore(mode);
                    return;
                }

                int wantedFloor = panel.floorForBrightness(read(panel.backlight()));
                if (wantedFloor == 0) {
                    restore(mode);
                    return;
                }
                updateFloor(mode, wantedFloor);
            } catch (Exception failure) {
                try {
                    close();
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
                System.err.println("Framerate idle floor stopped: " + failure);
                System.exit(1);
            }
        }

        private void updateFloor(Display.Mode mode, int wantedFloor) throws IOException {
            int currentFloor = read(FLOOR);
            int modeId = mode.getModeId();
            if (currentFloor != appliedFloor || modeId != ownedModeId) {
                originalFloor = 0;
            }

            if (originalFloor != 0) {
                if (wantedFloor >= originalFloor) {
                    restore(mode);
                } else if (wantedFloor > currentFloor
                        || (wantedFloor < currentFloor && readPanelRate() == currentFloor)) {
                    write(wantedFloor);
                    appliedFloor = wantedFloor;
                }
                return;
            }

            boolean supportedFloor = panel.idleSteps().contains(currentFloor)
                    || (wantedFloor > PASSIVE_FLOOR_HZ && currentFloor == Math.round(targetRate));
            if (wantedFloor < currentFloor && supportedFloor && readPanelRate() == currentFloor) {
                write(wantedFloor);
                originalFloor = currentFloor;
                appliedFloor = wantedFloor;
                ownedModeId = modeId;
            }
        }

        private Display.Mode modeOf(Object info) throws ReflectiveOperationException {
            return info == null ? null : (Display.Mode) displayMode.invoke(info);
        }

        private void restore(Display.Mode mode) throws IOException {
            if (originalFloor != 0 && mode != null && ownedModeId == mode.getModeId()
                    && read(FLOOR) == appliedFloor) {
                write(originalFloor);
            }
            originalFloor = 0;
        }

        @Override
        public synchronized void close() throws IOException, ReflectiveOperationException {
            try {
                setAllowed(false);
            } finally {
                worker.shutdownNow();
            }
        }
    }

    static int readPanelRate() throws IOException {
        return read(PANEL_RATE);
    }

    private static int read(Path path) throws IOException {
        return Integer.parseInt(Files.readString(path).trim());
    }

    private static void write(int value) throws IOException {
        Files.writeString(FLOOR, value + "\n", StandardOpenOption.WRITE);
    }

    private FramerateIdleCommand() {
    }
}
