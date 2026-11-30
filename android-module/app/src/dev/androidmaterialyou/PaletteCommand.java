package dev.androidmaterialyou;

import android.os.Process;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

public final class PaletteCommand {
    static final String SETTING = "theme_customization_overlay_packages";
    static final String SOURCE = "android.theme.customization.color_source";
    static final String PALETTE = "android.theme.customization.system_palette";
    private static final String STYLE = "android.theme.customization.theme_style";
    private static final String MUTED_STYLE = "TONAL_SPOT";
    private static final String ACCENT = "android.theme.customization.accent_color";
    private static final String WALLPAPER = "home_wallpaper";
    private static final String PRESET = "preset";
    private static final String LEGACY = "com.android.shell:AndroidMaterialYouCustom";
    private static final String OWNER = "com.android.shell:";
    private static final String[] OVERLAYS = {"AndroidMaterialYouA", "AndroidMaterialYouB"};
    private static final Path DIRECTORY = Path.of("/data/adb/android-material-you");
    private static final Path STATE = DIRECTORY.resolve("state.json");
    private static final Pattern HEX_COLOR = Pattern.compile("(?i)#([0-9a-f]{8}|[0-9a-f]{6})\\s*$");

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception error) {
            System.err.println(error.getMessage());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        if (Process.myUid() != 0) {
            throw new IOException("Grant Android Material You root access in Magisk.");
        }
        if (args.length == 0) {
            throw new IllegalArgumentException("Select a palette mode.");
        }

        String mode = args[0];
        boolean boot = mode.equals("boot");
        boolean restore = mode.equals("restore");
        if ((boot || restore) && !Files.exists(STATE)) {
            return;
        }

        if (!restore && !boot && !command("am", "get-current-user").equals("0")) {
            throw new IOException("Switch to the phone's owner profile first.");
        }

        Files.createDirectories(DIRECTORY);
        command("chmod", "700", DIRECTORY.toString());
        try (FileChannel lock = FileChannel.open(
            DIRECTORY.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE
        ); var ignored = lock.lock()) {
            JSONObject state = Files.exists(STATE) ? new JSONObject(Files.readString(STATE)) : new JSONObject();

            if (boot || restore) {
                if (state.optString("mode").equals("custom")) {
                    if (restore) {
                        unsetCustom(state);
                    } else {
                        apply("custom", readSeeds(state.getJSONArray("seeds")), state, state.optBoolean("syncIcons"));
                    }
                }
                return;
            }

            int[] seeds = null;
            boolean syncIcons = false;
            switch (mode) {
                case "custom":
                    syncIcons = args.length == 5 && args[4].equals("sync-icons");
                    if (args.length != 4 && !syncIcons) {
                        throw new IllegalArgumentException("Choose three accent colors.");
                    }
                    seeds = new int[] {
                        PaletteColors.parse(args[1]), PaletteColors.parse(args[2]), PaletteColors.parse(args[3]),
                    };
                    break;
                case "automatic", "pin":
                    break;
                default:
                    throw new IllegalArgumentException("Unknown palette mode.");
            }
            apply(mode, seeds, state, syncIcons);
        }
    }

    private static int[] readSeeds(JSONArray saved) throws Exception {
        return new int[] {
            PaletteColors.parse(saved.getString(0)),
            PaletteColors.parse(saved.getString(1)),
            PaletteColors.parse(saved.getString(2)),
        };
    }

    private static void apply(String mode, int[] seeds, JSONObject state, boolean syncIcons) throws Exception {
        String original = readTheme();
        JSONObject theme = parseTheme(original);
        String overlays = overlay("list", "android");
        boolean[] wasEnabled = {
            enabled(overlays, OWNER + OVERLAYS[0]), enabled(overlays, OWNER + OVERLAYS[1]),
        };
        boolean legacyEnabled = enabled(overlays, LEGACY);
        String candidate = null;

        if (mode.equals("custom")) {
            theme.put(SOURCE, PRESET);

            // Vibrant saturates Android's native surfaces even with muted accent overlays
            theme.put(STYLE, MUTED_STYLE);
            String seed = PaletteColors.argb(seeds[0]);
            theme.put(PALETTE, seed);
            theme.put(ACCENT, seed);
            if (theme.has("material_you_overlay_enable")) {
                theme.put("material_you_overlay_enable", 1);
            }
        } else if (mode.equals("pin")) {
            if (state.optString("mode").equals("custom") && theme.optString(SOURCE).equals(PRESET)
                && theme.optString(PALETTE).equalsIgnoreCase(state.optString("seed"))) {
                theme = parseTheme(state.getString("baseTheme"));
            }

            String seed = theme.optString(PALETTE);
            if (!seed.matches("(?i)#?(?:[0-9a-f]{6}|[0-9a-f]{8})")) {
                throw new IOException("Android has no wallpaper palette to pin. Apply the wallpaper again first.");
            }
            theme.put(SOURCE, PRESET);
        } else {
            if (state.optString("mode").equals("custom") && theme.optString(SOURCE).equals(PRESET)
                && theme.optString(PALETTE).equalsIgnoreCase(state.optString("seed"))) {
                theme = parseTheme(state.getString("baseTheme"));
            }
            theme.put(SOURCE, WALLPAPER);
        }

        boolean themeChanged = !theme.toString().equals(original);
        Map<String, Integer> customColors = seeds == null ? Map.of() : PaletteColors.accents(seeds);
        ColorOsAccent.Change iconChange = ColorOsAccent.prepare(state, customColors, syncIcons);
        boolean iconsUpdated = false;
        try {
            if (!customColors.isEmpty()) {
                candidate = OVERLAYS[wasEnabled[0] ? 1 : 0];
                fabricate(candidate, customColors);
            }

            if (themeChanged) {
                writeTheme(theme.toString());
                Thread.sleep(850);
            }
            if (legacyEnabled) {
                overlay("disable", LEGACY);
            }

            if (candidate != null) {
                String identifier = OWNER + candidate;
                overlay("enable", identifier);
                for (String name : OVERLAYS) {
                    if (!name.equals(candidate) && enabled(overlays, OWNER + name)) {
                        overlay("disable", OWNER + name);
                    }
                }

                verifyColors(customColors, identifier);
            } else {
                for (int i = 0; i < OVERLAYS.length; i++) {
                    if (wasEnabled[i]) {
                        overlay("disable", OWNER + OVERLAYS[i]);
                    }
                }
            }

            if (iconChange != null) {
                iconChange.apply();
                iconsUpdated = true;
                iconChange.saveTo(state);
            }

            JSONObject observed = parseTheme(readTheme());
            if (!theme.optString(SOURCE).equals(observed.optString(SOURCE))
                || (!mode.equals("automatic") && !theme.optString(PALETTE).equalsIgnoreCase(observed.optString(PALETTE)))
                || (mode.equals("custom") && !MUTED_STYLE.equals(observed.optString(STYLE)))) {
                throw new IOException("Android did not retain the selected palette.");
            }

            if (mode.equals("custom")) {
                if (!state.optString("mode").equals("custom") || !state.has("baseTheme")) {
                    state.put("baseTheme", original);
                }
                state.put("seed", theme.getString(PALETTE));
                JSONArray colors = new JSONArray();
                for (int seed : seeds) {
                    colors.put(PaletteColors.hex(seed));
                }
                state.put("seeds", colors);
            }
            state.put("mode", mode);
            state.put("syncIcons", syncIcons);
            saveState(state);
        } catch (Exception failure) {
            try {
                try {
                    if (iconsUpdated) {
                        iconChange.rollback();
                    }
                } finally {
                    if (themeChanged) {
                        writeTheme(original);
                    }
                    restoreOverlays(wasEnabled, legacyEnabled);
                }
            } catch (Exception rollback) {
                throw new IOException(failure.getMessage() + " Rollback also failed: " + rollback.getMessage(), failure);
            }
            throw failure;
        }

        System.out.println(switch (mode) {
            case "custom" -> "Custom palette applied";
            case "pin" -> "Wallpaper palette pinned";
            default -> "Automatic wallpaper colors enabled";
        });
    }

    private static void unsetCustom(JSONObject state) throws Exception {
        String previous = readTheme();
        JSONObject theme = parseTheme(previous);
        String overlays = overlay("list", "android");
        boolean[] wasEnabled = {
            enabled(overlays, OWNER + OVERLAYS[0]), enabled(overlays, OWNER + OVERLAYS[1]),
        };
        boolean legacyEnabled = enabled(overlays, LEGACY);
        boolean ownsTheme = theme.optString(SOURCE).equals(PRESET)
            && theme.optString(PALETTE).equalsIgnoreCase(state.optString("seed"));
        ColorOsAccent.Change iconChange = ColorOsAccent.prepare(state, Map.of(), false);
        boolean iconsUpdated = false;
        try {
            if (ownsTheme) {
                writeTheme(state.getString("baseTheme"));
            }
            for (int i = 0; i < OVERLAYS.length; i++) {
                if (wasEnabled[i]) {
                    overlay("disable", OWNER + OVERLAYS[i]);
                }
            }
            if (iconChange != null) {
                iconChange.apply();
                iconsUpdated = true;
            }
            Files.deleteIfExists(STATE);
        } catch (Exception error) {
            try {
                if (iconsUpdated) {
                    iconChange.rollback();
                }
            } finally {
                if (ownsTheme) {
                    writeTheme(previous);
                }
                restoreOverlays(wasEnabled, legacyEnabled);
            }
            throw error;
        }
    }

    private static void restoreOverlays(boolean[] previous, boolean legacy) throws IOException {
        String current = overlay("list", "android");
        for (int i = 0; i < OVERLAYS.length; i++) {
            restoreOverlay(current, OWNER + OVERLAYS[i], previous[i]);
        }
        restoreOverlay(current, LEGACY, legacy);
    }

    private static void restoreOverlay(String current, String name, boolean enabledBefore) throws IOException {
        if (enabledBefore || enabled(current, name)) {
            overlay(enabledBefore ? "enable" : "disable", name);
        }
    }

    private static boolean enabled(String list, String identifier) {
        return list.lines().anyMatch(line -> line.trim().equals("[x] " + identifier));
    }

    private static void verifyColors(Map<String, Integer> colors, String identifier) throws Exception {
        for (int attempt = 0; attempt < 4; attempt++) {
            if (attempt > 0) {
                Thread.sleep(500);
                overlay("enable", identifier);
            }

            boolean correct = true;
            for (String resource : List.of(
                "system_accent1_500", "system_accent2_500", "system_accent3_500", "system_primary_dark"
            )) {
                correct &= readsColor(resource, colors.get(resource));
            }
            if (correct) {
                return;
            }
        }
        throw new IOException("Android did not give the custom accents overlay priority.");
    }

    private static boolean readsColor(String resource, int expected) throws IOException {
        String output = overlay("lookup", "android", "android:color/" + resource);
        var match = HEX_COLOR.matcher(output);
        if (!match.find()) {
            return false;
        }
        String actual = match.group(1);
        return (actual.length() == 6 ? "FF" + actual : actual).equalsIgnoreCase(PaletteColors.argb(expected));
    }

    private static void fabricate(String name, Map<String, Integer> colors) throws IOException {
        StringBuilder xml = new StringBuilder("<overlay>\n");
        for (var entry : colors.entrySet()) {
            String item = "  <item target=\"color/" + entry.getKey() + "\" value=\"0x"
                + PaletteColors.argb(entry.getValue()) + "\"";
            xml.append(item).append("/>\n");
            xml.append(item).append(" config=\"night\"/>\n");
        }
        xml.append("</overlay>\n");

        // OverlayManager reads the XML as system_server on ColorOS
        Path file = Files.createTempFile(Path.of("/data/system"), "android-material-you-", ".xml");
        try {
            Files.writeString(file, xml);
            command("chown", "system:system", file.toString());
            command("chmod", "600", file.toString());
            command("cmd", "overlay", "fabricate", "--target", "android", "--name", name, "--file", file.toString());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static String overlay(String action, String... args) throws IOException {
        var commandLine = new ArrayList<>(List.of("cmd", "overlay", action, "--user", "0"));
        commandLine.addAll(List.of(args));
        return command(commandLine.toArray(String[]::new));
    }

    private static JSONObject parseTheme(String value) throws Exception {
        return value.equals("null") || value.isBlank() ? new JSONObject() : new JSONObject(value);
    }

    private static String readTheme() throws IOException {
        return command("settings", "--user", "0", "get", "secure", SETTING);
    }

    private static void writeTheme(String value) throws IOException {
        if (value.equals("null")) {
            command("settings", "--user", "0", "delete", "secure", SETTING);
        } else {
            command("settings", "--user", "0", "put", "secure", SETTING, value);
        }
    }

    private static void saveState(JSONObject state) throws IOException {
        Path pending = Files.createTempFile(DIRECTORY, "state-", ".json");
        try {
            Files.writeString(pending, state.toString());
            Files.move(pending, STATE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static String command(String... args) throws IOException {
        args[0] = "/system/bin/" + args[0];
        java.lang.Process child = new ProcessBuilder(args).redirectErrorStream(true).start();
        try {
            if (!child.waitFor(15, TimeUnit.SECONDS)) {
                throw new IOException(Path.of(args[0]).getFileName() + " did not respond.");
            }

            String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (child.exitValue() != 0 || output.startsWith("Error:")) {
                throw new IOException(output.isEmpty() ? Path.of(args[0]).getFileName() + " failed." : output);
            }
            return output;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Palette operation interrupted.", interrupted);
        } finally {
            child.destroy();
        }
    }

    private PaletteCommand() {}
}
