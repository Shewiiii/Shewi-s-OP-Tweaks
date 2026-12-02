package dev.shewisoptweaks;

import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.view.Display;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

public final class PanelRefreshCommand {
    static final String READY = "PANEL_REFRESH_READY";
    static final String ERROR = "PANEL_REFRESH_ERROR ";
    private static final Path PANEL_RATE = Path.of("/sys/kernel/oplus_display/test_te");
    private static final int SAMPLE_INTERVAL_MS = 100;

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 0) {
                throw new IOException("Grant Shewi's OP Tweaks root access to read the panel.");
            }
            sample();
        } catch (Exception failure) {
            System.err.println(ERROR + failure.getMessage());
            System.exit(1);
        }
    }

    private static void sample() throws Exception {
        var signal = readTimingSignal();
        var manager = Class.forName("android.hardware.display.DisplayManagerGlobal");
        var displayManager = manager.getMethod("getInstance").invoke(null);
        var displayInfo = manager.getMethod("getDisplayInfo", int.class);
        var displayMode = displayInfo.getReturnType().getMethod("getMode");

        var input = new StructPollfd();
        input.fd = FileDescriptor.in;
        input.events = (short) OsConstants.POLLIN;
        var watches = new StructPollfd[]{input};
        var bytes = new byte[32];

        boolean running = false;
        String previous = null;
        String shown = null;
        var adaptiveModes = new HashSet<Integer>();
        System.out.println(READY);
        for (;;) {
            if (Os.poll(watches, running ? SAMPLE_INTERVAL_MS : -1) != 0) {
                int count = Os.read(input.fd, bytes, 0, bytes.length);
                if (count == 0) {
                    return;
                }
                for (int i = 0; i < count; i++) {
                    if (bytes[i] == '0' || bytes[i] == '1') {
                        running = bytes[i] == '1';
                    }
                }
                previous = null;
                shown = null;
                adaptiveModes.clear();
                continue;
            }

            var info = displayInfo.invoke(displayManager, Display.DEFAULT_DISPLAY);
            var mode = info == null ? null : (Display.Mode) displayMode.invoke(info);
            int nominal = mode == null ? 0 : Math.round(mode.getRefreshRate());
            int modeId = mode == null ? -1 : mode.getModeId();
            int measured = signal.variableRates().contains(nominal) ? readMeasuredRate() : 0;
            if (signal.showsAdaptiveTiming(nominal, measured)) {
                adaptiveModes.add(modeId);
            }
            String rate = signal.overlayRate(nominal, measured, adaptiveModes.contains(modeId));
            // Confirm a new reading before redrawing so the badge ignores isolated frame spikes
            if (rate.equals(previous) && !rate.equals(shown)) {
                System.out.println(rate);
                shown = rate;
            }
            previous = rate;
        }
    }

    private static PanelIdleCapabilities.TimingSignal readTimingSignal() {
        try {
            return PanelIdleCapabilities.timingSignal();
        } catch (IOException unavailable) {
            return new PanelIdleCapabilities.TimingSignal(Set.of(), Set.of());
        }
    }

    private static int readMeasuredRate() {
        try {
            return Integer.parseInt(Files.readString(PANEL_RATE).trim());
        } catch (IOException | NumberFormatException unavailable) {
            return 0;
        }
    }

    private PanelRefreshCommand() {
    }
}
