package dev.shewisoptweaks;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

final class PanelIdleCapabilities {
    private static final Path DEVICE_TREE = Path.of("/sys/firmware/devicetree/base");
    private static final Path PRIMARY_CONTROLLER = Path.of("/sys/kernel/oplus_display/panel/of_node");
    private static final String TIMINGS = "qcom,mdss-dsi-display-timings";
    private static final String FIXED_TE = "oplus,adfr-oa-use-fixed-te";
    private static final String FRAMERATE = "qcom,mdss-dsi-panel-framerate";
    private static final String SYNC_SKEW = "qcom,mdss-dsi-h-sync-skew";
    private static final Pattern PRIMARY_PANEL = Pattern.compile(
            "(?:^|\\s)msm_drm\\.dsi_display0\\s*=\\s*\"?([\\w,.@+-]+)(?=[:\"\\s]|$)");


    static TimingSignal timingSignal() throws IOException {
        return timingSignal(findPanel(DEVICE_TREE, PRIMARY_CONTROLLER, activePanelName()));
    }

    private static String activePanelName() throws IOException {
        return bootPanel(Path.of("/proc/cmdline"), Path.of("/proc/bootconfig"));
    }

    record TimingSignal(Set<Integer> fixedRates, Set<Integer> variableRates) {
        boolean showsAdaptiveTiming(int activeMode, int measuredRate) {
            return variableRates.contains(activeMode) && measuredRate > 0 && measuredRate < activeMode - 1;
        }

        int liveRate(int activeMode, int measuredRate, boolean observedAdaptiveTiming) {
            if (!fixedRates.contains(activeMode) && !variableRates.contains(activeMode)) {
                return 0;
            }
            if (fixedRates.contains(activeMode) && (!variableRates.contains(activeMode)
                    || (!observedAdaptiveTiming && !showsAdaptiveTiming(activeMode, measuredRate)))) {
                return 0;
            }
            return measuredRate;
        }

        String overlayRate(int activeMode, int measuredRate, boolean observedAdaptiveTiming) {
            int live = liveRate(activeMode, measuredRate, observedAdaptiveTiming);
            if (live > 0) {
                return Integer.toString(live);
            }
            return activeMode > 0 ? "~" + activeMode : "0";
        }
    }

    static TimingSignal timingSignal(Path panel) throws IOException {
        var fixed = new HashSet<Integer>();
        var variable = new HashSet<Integer>();
        boolean panelHasFixedOa = Files.isRegularFile(panel.resolve(FIXED_TE));
        try (var timings = Files.list(panel.resolve(TIMINGS))) {
            for (Path timing : timings.filter(Files::isDirectory).toList()) {
                int rate = cell(timing.resolve(FRAMERATE));
                if (rate <= 0) {
                    continue;
                }

                int skew = cell(timing.resolve(SYNC_SKEW));
                if (Files.isRegularFile(timing.resolve(FIXED_TE)) || (panelHasFixedOa && (skew == 2 || skew < 0))) {
                    fixed.add(rate);
                } else {
                    variable.add(rate);
                }
            }
        }
        return new TimingSignal(Set.copyOf(fixed), Set.copyOf(variable));
    }


    static String bootPanel(Path... sources) throws IOException {
        String selected = null;
        for (Path source : sources) {
            if (!Files.isReadable(source)) {
                continue;
            }

            var matcher = PRIMARY_PANEL.matcher(Files.readString(source));
            while (matcher.find()) {
                String candidate = matcher.group(1).replaceFirst("^qcom,", "");
                if (selected != null && !selected.equals(candidate)) {
                    throw new IOException("The kernel names two different primary panels.");
                }
                selected = candidate;
            }
        }
        return selected;
    }

    private static Path findPanel(Path tree, Path controller, String panelName) throws IOException {
        int phandle = panelName == null ? cell(controller.resolve("qcom,dsi-default-panel")) : -1;
        if (panelName == null && (phandle == -1 || phandle == 0)) {
            throw new IOException("There is no primary panel reference.");
        }

        List<Path> matches = new ArrayList<>();
        try (var nodes = Files.find(tree, 12, (path, attrs) -> attrs.isDirectory()
                && Files.isDirectory(path.resolve(TIMINGS)))) {
            for (Path node : nodes.toList()) {
                String name = node.getFileName().toString();
                if (panelName != null ? name.equals(panelName) || name.equals("qcom," + panelName)
                        : cell(node.resolve("phandle")) == phandle || cell(node.resolve("linux,phandle")) == phandle) {
                    matches.add(node);
                }
            }
        }
        if (matches.size() != 1) {
            throw new IOException("Could not identify a unique primary panel timing table.");
        }
        return matches.get(0);
    }

    private static int cell(Path file) throws IOException {
        int[] values = cells(file);
        return values.length == 1 ? values[0] : -1;
    }

    private static int[] cells(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return new int[0];
        }
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length % Integer.BYTES != 0) {
            throw new IOException("Malformed panel property: " + file.getFileName());
        }
        var values = new int[bytes.length / Integer.BYTES];
        ByteBuffer.wrap(bytes).asIntBuffer().get(values);
        return values;
    }

    private PanelIdleCapabilities() {
    }
}
