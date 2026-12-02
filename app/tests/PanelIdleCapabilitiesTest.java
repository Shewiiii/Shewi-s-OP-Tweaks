package dev.shewisoptweaks;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

public final class PanelIdleCapabilitiesTest {
    private static final String TIMINGS = "qcom,mdss-dsi-display-timings";
    private static final String FRAMERATE = "qcom,mdss-dsi-panel-framerate";

    public static void main(String[] args) throws IOException {
        var root = Files.createDirectory(Path.of(args[0]).resolve("panel-fixtures"));
        var panel = Files.createDirectory(root.resolve("panel"));

        Files.createFile(panel.resolve("oplus,adfr-oa-use-fixed-te"));
        timing(panel, "120-sa", 120, 0);
        timing(panel, "120-oa", 120, 2);
        timing(panel, "90-oa", 90, 2);
        timing(panel, "144-mfr", 144, 1);
        timing(panel, "165-sa", 165, 0);

        var signal = PanelIdleCapabilities.timingSignal(panel);
        check(signal.liveRate(165, 1, false) == 1 && signal.liveRate(165, 165, false) == 165, "variable TE");
        check(signal.showsAdaptiveTiming(120, 1), "low measured rate identifies adaptive timing");
        check(signal.liveRate(120, 1, false) == 1, "readable idle rate on a mixed timing");
        check(signal.liveRate(120, 120, false) == 0, "ambiguous nominal rate on a mixed timing");
        check(signal.liveRate(120, 120, true) == 120, "motion after adaptive idle in the same display mode");
        check(signal.liveRate(90, 90, true) == 0, "fixed-only timing remains unavailable");
        check(signal.liveRate(144, 144, false) == 144, "fixed-OA property only applies to OA modes");
        check(signal.liveRate(60, 60, false) == 0, "unknown timing");
        check(signal.overlayRate(120, 120, false).equals("~120"), "ambiguous reading shows the display mode");
        check(signal.overlayRate(90, 90, false).equals("~90"), "fixed-TE mode gets a marked reading");
        check(signal.overlayRate(165, 0, true).equals("~165"), "missing panel sample falls back to the display mode");
        check(signal.overlayRate(165, 33, true).equals("33"), "actual panel reading takes precedence");
        check(signal.overlayRate(0, 0, false).equals("0"), "no reading without an active mode");

        System.out.println("Panel capability tests passed");
    }

    private static Path timing(Path panel, String name, int rate, int skew) throws IOException {
        var node = Files.createDirectories(panel.resolve(TIMINGS).resolve(name));
        cells(node.resolve(FRAMERATE), rate);
        cells(node.resolve("qcom,mdss-dsi-h-sync-skew"), skew);
        return node;
    }

    private static void cells(Path path, int... values) throws IOException {
        var buffer = ByteBuffer.allocate(values.length * Integer.BYTES);
        buffer.asIntBuffer().put(values);
        Files.write(path, buffer.array());
    }

    private static void check(boolean passed, String message) {
        if (!passed) {
            throw new AssertionError(message);
        }
    }
}
