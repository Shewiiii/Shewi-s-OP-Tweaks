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
        var tree = Files.createDirectory(root.resolve("dt"));
        var panel = Files.createDirectories(tree.resolve("qcom,active-panel"));
        var controller = root.resolve("unused-controller");

        var backlights = Files.createDirectory(root.resolve("backlights"));
        var backlight = Files.createDirectory(backlights.resolve("panel0-backlight"));
        Files.writeString(backlight.resolve("brightness"), "1802\n");
        Files.writeString(backlight.resolve("max_brightness"), "4094\n");

        Files.createFile(panel.resolve("oplus,adfr-oa-use-fixed-te"));
        timing(panel, "120-sa", 120, 0);
        timing(panel, "120-oa", 120, 2);
        timing(panel, "90-oa", 90, 2);
        timing(panel, "144-mfr", 144, 1);
        var high = timing(panel, "165-sa", 165, 0);

        // These are the idle steps read from the AD296 panel on the OnePlus 15
        cells(high.resolve("oplus,adfr-min-fps-mapping-table"), 165, 55, 33, 15, 11, 5, 1);
        for (int i = 1; i < 7; i++) {
            Files.write(high.resolve("qcom,mdss-dsi-adfr-min-fps-" + i + "-command"), new byte[]{1});
        }

        // The OnePlus 16 firmware report establishes 185 Hz but gives no idle-floor commands
        timing(panel, "185-sa", 185, 0);
        expectUnsupported(tree, controller, backlights, "active-panel", 185);

        var caps = PanelIdleCapabilities.probe(tree, controller, backlights, "active-panel", 165);
        check(caps.floorForBrightness(1802) == 1, "bright AD296 idle");
        check(caps.floorForBrightness(503) == 33, "dim AD296 idle");

        var signal = PanelIdleCapabilities.timingSignal(panel);
        check(signal.liveRate(165, 1, false) == 1 && signal.liveRate(165, 165, false) == 165, "variable TE");
        check(signal.showsAdaptiveTiming(120, 1), "low measured rate identifies adaptive timing");
        check(signal.liveRate(120, 1, false) == 1, "readable idle rate on a mixed timing");
        check(signal.liveRate(120, 120, false) == 0, "ambiguous nominal rate on a mixed timing");
        check(signal.liveRate(120, 120, true) == 120, "motion after adaptive idle in the same display mode");
        check(signal.liveRate(90, 90, true) == 0, "fixed-only timing remains unavailable");
        check(signal.liveRate(144, 144, false) == 144, "fixed-OA property only applies to OA modes");
        check(signal.liveRate(60, 60, false) == 0, "unknown timing");

        // OPPO's public MT6993 LCM source describes rates using a different property layout
        var lcm = Files.createDirectory(tree.resolve("mediatek-panel"));
        cells(lcm.resolve("lcm-params-dsi-vrefresh"), 120);
        expectUnsupported(tree, controller, backlights, "mediatek-panel", 120);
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

    private static void expectUnsupported(Path tree, Path controller, Path backlights, String name, int rate)
            throws IOException {
        try {
            PanelIdleCapabilities.probe(tree, controller, backlights, name, rate);
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("A panel without the required timing commands was accepted");
    }

    private static void check(boolean passed, String message) {
        if (!passed) {
            throw new AssertionError(message);
        }
    }
}
