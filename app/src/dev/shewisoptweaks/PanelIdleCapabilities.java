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

record PanelIdleCapabilities(Set<Integer> idleSteps, Path backlight, int minimumBacklight,
        int minimumDimBacklight, int[] brightnessSteps) {
    private static final Path DEVICE_TREE = Path.of("/sys/firmware/devicetree/base");
    private static final Path PRIMARY_CONTROLLER = Path.of("/sys/kernel/oplus_display/panel/of_node");
    private static final Path BACKLIGHTS = Path.of("/sys/class/backlight");
    private static final String TIMINGS = "qcom,mdss-dsi-display-timings";
    private static final String FIXED_TE = "oplus,adfr-oa-use-fixed-te";
    private static final String FRAMERATE = "qcom,mdss-dsi-panel-framerate";
    private static final String SYNC_SKEW = "qcom,mdss-dsi-h-sync-skew";
    private static final String ADFR_BACKLIGHT_TABLE = "oplus,adfr-sa-min-fps-bl-table";
    private static final Pattern PRIMARY_PANEL = Pattern.compile(
            "(?:^|\\s)msm_drm\\.dsi_display0\\s*=\\s*\"?([\\w,.@+-]+)(?=[:\"\\s]|$)");

    static PanelIdleCapabilities probe(int rate) throws IOException {
        return probe(DEVICE_TREE, PRIMARY_CONTROLLER, BACKLIGHTS, activePanelName(), rate);
    }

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

    static PanelIdleCapabilities probe(Path tree, Path controller, Path backlights, String panelName, int rate)
            throws IOException {
        Path panel = findPanel(tree, controller, panelName);
        Set<Integer> steps = null;
        try (var timings = Files.list(panel.resolve(TIMINGS))) {
            for (Path timing : timings.filter(Files::isDirectory).toList()) {
                if (cell(timing.resolve(FRAMERATE)) != rate) {
                    continue;
                }

                Set<Integer> candidate = idleSteps(timing, rate);
                if (steps == null) {
                    steps = candidate;
                } else {
                    steps.retainAll(candidate);
                }
            }
        }
        if (steps == null || !steps.contains(1) || steps.size() < 2) {
            throw new IOException("The panel does not advertise an adaptive 1 Hz command at " + rate + " Hz.");
        }

        Path backlight = findBacklight(backlights);
        int max = Integer.parseInt(Files.readString(backlight.resolve("max_brightness")).trim());
        if (max <= 0) {
            throw new IOException("The panel backlight has no usable brightness scale.");
        }

        // Preserve the conservative cutoff used for the tested panel on other backlight scales
        int minimum = (int) Math.ceil(max * (1160.0 / 4094));
        int[] brightnessSteps = cells(panel.resolve(ADFR_BACKLIGHT_TABLE));
        if (brightnessSteps.length > 0) {
            int oneHzThreshold = Integer.MAX_VALUE;
            for (int i = 0; i + 1 < brightnessSteps.length; i += 2) {
                if (brightnessSteps[i + 1] == 1 && brightnessSteps[i] >= 0) {
                    oneHzThreshold = Math.min(oneHzThreshold, brightnessSteps[i]);
                }
            }
            if (brightnessSteps.length % 2 != 0 || oneHzThreshold > max) {
                throw new IOException("The panel brightness table does not enable a 1 Hz floor.");
            }
            minimum = Math.max(minimum, oneHzThreshold);
        }
        // Use the lowest backlight level verified with an adaptive dim floor on the tested panel
        int minimumDim = (int) Math.ceil(max * (106.0 / 4094));
        return new PanelIdleCapabilities(Set.copyOf(steps), backlight.resolve("brightness"), minimum,
                minimumDim, brightnessSteps);
    }

    int floorForBrightness(int brightness) {
        if (brightness >= minimumBacklight) {
            return 1;
        }
        if (brightness < minimumDimBacklight) {
            return 0;
        }

        int panelFloor = 0;
        int threshold = -1;
        for (int i = 0; i < brightnessSteps.length; i += 2) {
            int boundary = brightnessSteps[i];
            if (boundary >= 0 && boundary <= brightness && boundary > threshold) {
                threshold = boundary;
                panelFloor = brightnessSteps[i + 1];
            }
        }
        if (brightnessSteps.length != 0 && panelFloor <= 0) {
            return 0;
        }

        int minimum = Math.max(30, panelFloor);
        return idleSteps.stream().mapToInt(Integer::intValue)
                .filter(step -> step >= minimum && step <= 60).min().orElse(0);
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

    private static Set<Integer> idleSteps(Path timing, int rate) throws IOException {
        var result = new HashSet<Integer>();
        if (cell(timing.resolve(SYNC_SKEW)) != 0) {
            return result;
        }

        int[] mapping = cells(timing.resolve("oplus,adfr-min-fps-mapping-table"));
        for (int i = 0; i < mapping.length; i++) {
            if (mapping[i] > 0 && mapping[i] < rate) {
                Path command = timing.resolve("qcom,mdss-dsi-adfr-min-fps-" + i + "-command");
                if (Files.isRegularFile(command) && Files.size(command) > 0) {
                    result.add(mapping[i]);
                }
            }
        }
        return result;
    }

    private static Path findBacklight(Path root) throws IOException {
        Path primary = root.resolve("panel0-backlight");
        if (Files.isReadable(primary.resolve("brightness"))) {
            return primary;
        }
        try (var devices = Files.list(root)) {
            var candidates = devices.filter(path -> Files.isReadable(path.resolve("brightness"))).toList();
            if (candidates.size() == 1) {
                return candidates.get(0);
            }
        }
        throw new IOException("Could not identify the primary panel backlight.");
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
}
