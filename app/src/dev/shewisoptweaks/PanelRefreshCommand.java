package dev.shewisoptweaks;

import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.view.Display;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.HashSet;

public final class PanelRefreshCommand {
    static final String READY = "PANEL_REFRESH_READY";
    static final String ERROR = "PANEL_REFRESH_ERROR ";
    private static final int SAMPLE_INTERVAL_MS = 250;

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
        FramerateIdleCommand.readPanelRate();
        var signal = PanelIdleCapabilities.timingSignal();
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
        int previous = -1;
        int shown = -1;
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
                previous = -1;
                shown = -1;
                adaptiveModes.clear();
                continue;
            }

            var info = displayInfo.invoke(displayManager, Display.DEFAULT_DISPLAY);
            var mode = info == null ? null : (Display.Mode) displayMode.invoke(info);
            int nominal = mode == null ? 0 : Math.round(mode.getRefreshRate());
            int modeId = mode == null ? -1 : mode.getModeId();
            int measured = Math.max(0, FramerateIdleCommand.readPanelRate());
            if (signal.showsAdaptiveTiming(nominal, measured)) {
                adaptiveModes.add(modeId);
            }
            int rate = signal.liveRate(nominal, measured, adaptiveModes.contains(modeId));
            // Confirm a new reading before redrawing so the badge ignores isolated frame spikes
            if (rate == previous && rate != shown) {
                System.out.println(rate);
                shown = rate;
            }
            previous = rate;
        }
    }

    private PanelRefreshCommand() {
    }
}
