package dev.shewisoptweaks;

import android.os.Process;
import android.util.Xml;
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
import org.xmlpull.v1.XmlPullParser;

public final class PaletteCommand {
    static final String PREVIOUS_PACKAGE = "dev.androidmaterialyou";
    static final String SETTING = "theme_customization_overlay_packages";
    static final String SOURCE = "android.theme.customization.color_source";
    static final String PALETTE = "android.theme.customization.system_palette";
    static final List<String> EDITOR_ACCENTS = List.of(
            "system_accent1_500", "system_accent2_500", "system_accent3_500");
    private static final String STYLE = "android.theme.customization.theme_style";
    private static final String MUTED_STYLE = "TONAL_SPOT";
    private static final String ACCENT = "android.theme.customization.accent_color";
    private static final String WALLPAPER = "home_wallpaper";
    private static final String PINNED_COLORS = "pinnedColors";
    private static final String MATERIAL_YOU = "material_you_overlay_enable";
    private static final List<String> PIN_FIELDS = List.of(SOURCE, PALETTE, ACCENT, STYLE, MATERIAL_YOU,
            "android.theme.customization.color_index", "android.theme.customization.color_both");
    private static final Pattern THEME_SEED = Pattern.compile("(?i)#?(?:[0-9a-f]{6}|[0-9a-f]{8})");
    private static final String PRESET = "preset";
    private static final String LEGACY = "com.android.shell:AndroidMaterialYouCustom";
    private static final String OWNER = "com.android.shell:";
    private static final String[] OVERLAYS = { "AndroidMaterialYouA", "AndroidMaterialYouB" };
    private static final Path LEGACY_STATE = Path.of("/data/adb/android-material-you/state.json");
    private static final Path PREVIOUS_DATA = Path.of("/data/user/0", PREVIOUS_PACKAGE);
    private static final Path PREVIOUS_STATE = PREVIOUS_DATA.resolve("no_backup/root-palette/state.json");
    private static final Path PREVIOUS_DRAFT = PREVIOUS_DATA.resolve("shared_prefs/palette.xml");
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
            throw new IOException("Grant Shewi's OP Tweaks root access in your root manager.");
        }
        if (args.length < 2) {
            throw new IllegalArgumentException("Select a palette mode.");
        }
        if (!command("am", "get-current-user").equals("0")) {
            throw new IOException("Switch to the phone's owner profile first.");
        }

        Path appStorage = Path.of(args[0]).normalize();
        if (!appStorage.isAbsolute()
                || !appStorage.endsWith(PaletteCommand.class.getPackageName() + "/no_backup")) {
            throw new IOException("The app's private storage is unavailable.");
        }

        Path directory = appStorage.resolve("root-palette");
        Path file = directory.resolve("state.json");
        String mode = args[1];
        if (isRestore(mode) && !Files.exists(file) && !Files.exists(PREVIOUS_STATE)
                && !Files.exists(LEGACY_STATE)) {
            return;
        }

        Files.createDirectories(directory, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        runLocked(args, mode, directory, file);
    }

    private static void runLocked(String[] args, String mode, Path directory, Path file) throws Exception {
        try (FileChannel lock = FileChannel.open(
                directory.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var ignored = lock.lock()) {
            JSONObject state = readState(file);
            if (mode.equals("import")) {
                System.out.println(readPreviousDraft());
                return;
            }
            if (isRestore(mode)) {
                if (restore(mode, state, file)) {
                    System.out.println("watch");
                }
                return;
            }

            int[] seeds = null;
            boolean syncIcons = false;
            switch (mode) {
                case "custom":
                    syncIcons = args.length == 6 && args[5].equals("sync-icons");
                    if (args.length != 5 && !syncIcons) {
                        throw new IllegalArgumentException("Choose three accent colors.");
                    }
                    seeds = new int[] {
                            PaletteColors.parse(args[2]), PaletteColors.parse(args[3]), PaletteColors.parse(args[4]),
                    };
                    break;
                case "automatic", "pin":
                    break;
                default:
                    throw new IllegalArgumentException("Unknown palette mode.");
            }
            System.out.println(apply(mode, seeds, state, syncIcons, file));
        }
    }

    private static boolean isRestore(String mode) {
        return mode.equals("boot") || mode.equals("watch");
    }

    private static boolean restore(String mode, JSONObject state, Path file) throws Exception {
        String savedMode = state.optString("mode");
        if (savedMode.equals("custom")) {
            int[] colors = readSeeds(state.getJSONArray("seeds"));
            JSONObject theme = parseTheme(readTheme());
            if (mode.equals("boot") || !theme.optString(SOURCE).equals(PRESET)
                    || !theme.optString(PALETTE).equalsIgnoreCase(state.optString("seed"))
                    || !theme.optString(STYLE).equals(MUTED_STYLE)
                    || (theme.has(MATERIAL_YOU) && theme.optInt(MATERIAL_YOU) != 1)) {
                apply("custom", colors, state, state.optBoolean("syncIcons"), file);
            }
            return true;
        }
        if (!savedMode.equals("pin")) {
            return false;
        }

        JSONObject live = parseTheme(readTheme());
        JSONObject saved = state.optJSONObject(PINNED_COLORS);
        // Older pins saved their mode alone, so migrate only a palette still marked as pinned
        if (saved == null && PRESET.equals(live.optString(SOURCE))
                && THEME_SEED.matcher(live.optString(PALETTE)).matches()) {
            saved = pinnedColors(live);
            state.put(PINNED_COLORS, saved);
            saveState(file, state);
        }
        if (saved != null && !pinnedColors(live).toString().equals(saved.toString())) {
            for (String key : PIN_FIELDS) {
                live.put(key, saved.opt(key));
            }
            writeTheme(live.toString());
        }
        return saved != null;
    }

    private static JSONObject pinnedColors(JSONObject theme) throws Exception {
        JSONObject colors = new JSONObject();
        for (String key : PIN_FIELDS) {
            colors.put(key, theme.opt(key));
        }
        return colors;
    }

    private static JSONObject readState(Path file) throws Exception {
        if (Files.exists(file)) {
            return new JSONObject(Files.readString(file));
        }
        for (Path previous : List.of(PREVIOUS_STATE, LEGACY_STATE)) {
            if (Files.isRegularFile(previous)) {
                var saved = new JSONObject(Files.readString(previous));
                saveState(file, saved);
                return saved;
            }
        }
        return new JSONObject();
    }

    private static JSONObject readPreviousDraft() throws Exception {
        var draft = new JSONObject();
        if (!Files.isRegularFile(PREVIOUS_DRAFT)) {
            return draft;
        }
        if (Files.size(PREVIOUS_DRAFT) > 65536) {
            throw new IOException("The previous palette draft is too large.");
        }

        try (var input = Files.newInputStream(PREVIOUS_DRAFT)) {
            var parser = Xml.newPullParser();
            parser.setInput(input, "UTF-8");
            for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                if (event != XmlPullParser.START_TAG || parser.getDepth() != 2) {
                    continue;
                }

                String name = parser.getAttributeValue(null, "name");
                if ("boolean".equals(parser.getName()) && "syncIcons".equals(name)) {
                    draft.put(name, "true".equals(parser.getAttributeValue(null, "value")));
                } else if ("string".equals(parser.getName())
                        && ("color0".equals(name) || "color1".equals(name) || "color2".equals(name))) {
                    draft.put(name, PaletteColors.hex(PaletteColors.parse(parser.nextText())));
                }
            }
        }
        return draft;
    }

    private static int[] readSeeds(JSONArray saved) throws Exception {
        return new int[] {
                PaletteColors.parse(saved.getString(0)),
                PaletteColors.parse(saved.getString(1)),
                PaletteColors.parse(saved.getString(2)),
        };
    }

    private static JSONObject apply(
            String mode, int[] seeds, JSONObject state, boolean syncIcons, Path file) throws Exception {
        String original = readTheme();
        JSONObject theme = parseTheme(original);
        String overlays = overlay("list", "android");
        boolean[] wasEnabled = {
                enabled(overlays, OWNER + OVERLAYS[0]), enabled(overlays, OWNER + OVERLAYS[1]),
        };
        boolean legacyEnabled = enabled(overlays, LEGACY);
        boolean ownsTheme = state.optString("mode").equals("custom") && theme.optString(SOURCE).equals(PRESET)
                && theme.optString(PALETTE).equalsIgnoreCase(state.optString("seed"));
        if (mode.equals("pin") && ownsTheme && (wasEnabled[0] || wasEnabled[1] || legacyEnabled)) {
            // Custom mode already pins the seed and restores the active accent overlay at
            // boot
            return new JSONObject().put("message", "Current custom palette pinned");
        }

        String candidate = null;
        if (mode.equals("custom")) {
            theme.put(SOURCE, PRESET);

            // Vibrant saturates Android's native surfaces even with muted accent overlays
            theme.put(STYLE, MUTED_STYLE);
            String seed = PaletteColors.argb(seeds[0]);
            theme.put(PALETTE, seed);
            theme.put(ACCENT, seed);
            if (theme.has(MATERIAL_YOU)) {
                theme.put(MATERIAL_YOU, 1);
            }
        } else if (mode.equals("pin")) {
            String seed = theme.optString(PALETTE);
            if (!THEME_SEED.matcher(seed).matches()) {
                throw new IOException("Android has no wallpaper palette to pin. Apply the wallpaper again first.");
            }
            theme.put(SOURCE, PRESET);
        } else {
            if (ownsTheme) {
                theme = parseTheme(state.getString("baseTheme"));
            }
            theme.put(SOURCE, WALLPAPER);
        }

        boolean themeChanged = !theme.toString().equals(original);
        Map<String, Integer> customColors = seeds == null ? Map.of() : PaletteColors.accents(seeds);
        ColorOsAccent.Change iconChange = ColorOsAccent.prepare(state, customColors, syncIcons);
        boolean iconsUpdated = false;
        var result = new JSONObject();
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
                    || (!mode.equals("automatic")
                            && !theme.optString(PALETTE).equalsIgnoreCase(observed.optString(PALETTE)))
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
            if (mode.equals("automatic") || mode.equals("custom")) {
                var colors = new JSONArray();
                for (String resource : EDITOR_ACCENTS) {
                    Integer color = mode.equals("custom") ? customColors.get(resource) : readColor(resource);
                    if (color == null) {
                        throw new IOException("Could not read the active accent colors.");
                    }
                    colors.put(PaletteColors.hex(color));
                }
                result.put("colors", colors);
            }
            if (mode.equals("pin")) {
                state.put(PINNED_COLORS, pinnedColors(observed));
            } else {
                state.remove(PINNED_COLORS);
            }
            state.put("mode", mode);
            state.put("syncIcons", syncIcons);
            saveState(file, state);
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
                throw new IOException(failure.getMessage() + " Rollback also failed: " + rollback.getMessage(),
                        failure);
            }
            throw failure;
        }

        return result.put("message", switch (mode) {
            case "custom" -> "Custom palette applied";
            case "pin" -> "Current palette pinned";
            default -> "Automatic wallpaper colors enabled";
        });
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

            boolean correct = readsColor("system_primary_dark", colors.get("system_primary_dark"));
            for (String resource : EDITOR_ACCENTS) {
                correct &= readsColor(resource, colors.get(resource));
            }
            if (correct) {
                return;
            }
        }
        throw new IOException("Android did not give the custom accents overlay priority.");
    }

    private static boolean readsColor(String resource, int expected) throws IOException {
        Integer actual = readColor(resource);
        return actual != null && actual == expected;
    }

    private static Integer readColor(String resource) throws IOException {
        String output = overlay("lookup", "android", "android:color/" + resource);
        var match = HEX_COLOR.matcher(output);
        if (!match.find()) {
            return null;
        }
        String hex = match.group(1);
        return Integer.parseUnsignedInt(hex.length() == 6 ? "FF" + hex : hex, 16);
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

    private static void saveState(Path file, JSONObject state) throws IOException {
        Path pending = Files.createTempFile(file.getParent(), "state-", ".json");
        try {
            Files.writeString(pending, state.toString());
            Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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

    private PaletteCommand() {
    }
}
