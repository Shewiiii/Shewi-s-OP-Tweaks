package dev.shewisoptweaks;

import android.content.res.Configuration;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONObject;

final class ColorOsAccent {
    private static final long MODE_MASK = 0xffffffffL;
    private static final long CUSTOM_MODE = 0x20000L;
    private static final Path COLOR_DIRECTORY = Path.of("/data/oplus/uxres/uxcolor");
    private static final Path LIGHT = COLOR_DIRECTORY.resolve("ux_custom_color.xml");
    private static final Path DARK = COLOR_DIRECTORY.resolve("ux_custom_color_night.xml");
    private static final String STATE_KEY = "colorOsAccent";
    private static final Pattern ENTRY = Pattern.compile(
            "(<color name=\"(?:coui|NXcolor)SingleFirst([A-Za-z]+)\">#)([0-9a-fA-F]{2})[0-9a-fA-F]{6}(</color>)");

    private static final String BASE_CONFIGURATION = "android.content.res.OplusBaseConfiguration";

    static boolean hasOplusConfiguration() {
        for (Class<?> type = Configuration.class.getSuperclass(); type != null; type = type.getSuperclass()) {
            if (BASE_CONFIGURATION.equals(type.getName())) {
                return true;
            }
        }
        return false;
    }

    static Change prepare(JSONObject state, Map<String, Integer> colors, boolean sync) throws Exception {
        JSONObject saved = state.optJSONObject(STATE_KEY);
        if (!sync && saved == null) {
            return null;
        }
        Device device;
        Snapshot current;
        try {
            device = Device.connect();
            current = Snapshot.read(device);
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError error) {
            throw new IOException("ColorOS icon matching is unavailable. This firmware needs compatible accent files "
                    + "and configuration support.", error);
        }
        boolean ownsFiles = saved != null && current.equals(Snapshot.fromJson(saved.getJSONObject("applied")));
        if (!sync) {
            if (!ownsFiles) {
                state.remove(STATE_KEY);
                return null;
            }
            return new Change(device, current, Snapshot.fromJson(saved.getJSONObject("original")), null);
        }

        Snapshot original = ownsFiles ? Snapshot.fromJson(saved.getJSONObject("original")) : current;
        Snapshot desired = new Snapshot(
                CUSTOM_MODE,
                recolor(current.light(), colors.get("system_primary_light")),
                recolor(current.dark(), colors.get("system_primary_dark")));
        JSONObject next = new JSONObject()
                .put("original", original.toJson())
                .put("applied", desired.toJson());
        return new Change(device, current, desired, next);
    }

    record Change(Device device, Snapshot before, Snapshot after, JSONObject next) {
        void apply() throws Exception {
            if (!before.equals(after)) {
                if (!Snapshot.read(device).equals(before)) {
                    throw new IOException("ColorOS updated its accent while the palette was being applied.");
                }
                try {
                    after.write(device);
                } catch (Exception failure) {
                    try {
                        before.write(device);
                    } catch (Exception rollback) {
                        failure.addSuppressed(rollback);
                    }
                    throw failure;
                }
            }
        }

        void rollback() throws Exception {
            if (!before.equals(after)) {
                before.write(device);
            }
        }

        void saveTo(JSONObject state) throws Exception {
            if (next == null) {
                state.remove(STATE_KEY);
            } else {
                state.put(STATE_KEY, next);
            }
        }
    }

    private record Snapshot(long mode, String light, String dark) {
        static Snapshot read(Device device) throws IOException, ReflectiveOperationException {
            return new Snapshot(
                    device.current() & MODE_MASK, Files.readString(verified(LIGHT)), Files.readString(verified(DARK)));
        }

        static Snapshot fromJson(JSONObject json) throws Exception {
            return new Snapshot(json.getLong("mode"), json.getString("light"), json.getString("dark"));
        }

        JSONObject toJson() throws Exception {
            return new JSONObject().put("mode", mode).put("light", light).put("dark", dark);
        }

        void write(Device device) throws Exception {
            writeFile(LIGHT, light);
            writeFile(DARK, dark);
            device.refresh(mode);
            if (!equals(read(device))) {
                throw new IOException("ColorOS did not retain the requested accent.");
            }
        }
    }

    private static Path verified(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())
                || Files.size(path) > 4096) {
            throw new IOException("ColorOS accent files are unavailable or have an unexpected format.");
        }
        return path;
    }

    private static void writeFile(Path file, String data) throws IOException {
        Files.writeString(verified(file), data,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
    }

    private static String recolor(String xml, int color) throws IOException {
        if (!xml.contains("<resources>") || !xml.contains("</resources>")) {
            throw new IOException("Unexpected ColorOS accent file.");
        }
        String regular = PaletteColors.hex(color).substring(1);
        String pressed = PaletteColors.hex(scale(color)).substring(1);
        var matches = ENTRY.matcher(xml);
        var result = new StringBuilder();
        int count = 0;
        while (matches.find()) {
            String type = matches.group(2).toLowerCase(Locale.ROOT);
            String tint = type.endsWith("pressed") ? pressed : regular;
            matches.appendReplacement(result, matches.group(1) + matches.group(3) + tint + matches.group(4));
            count++;
        }
        if (count != 12) {
            throw new IOException("Unexpected ColorOS accent entries.");
        }
        return matches.appendTail(result).toString();
    }

    private static int scale(int color) {
        int red = Math.round(((color >>> 16) & 255) * 0.84f);
        int green = Math.round(((color >>> 8) & 255) * 0.84f);
        int blue = Math.round((color & 255) * 0.84f);
        return (red << 16) | (green << 8) | blue;
    }

    private record Device(Object service, Method getConfiguration, Method updateConfiguration, Method unset,
            Field extra, Field color) {
        static Device connect() throws ReflectiveOperationException {
            Class<?> manager = Class.forName("android.app.IActivityManager");
            Object service = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            Method read = manager.getMethod("getConfiguration");
            Method update = manager.getMethod("updateConfiguration", Configuration.class);
            Method unset = Configuration.class.getMethod("unset");
            Field extra = Class.forName(BASE_CONFIGURATION).getField("mOplusExtraConfiguration");
            Object liveExtra = extra.get(read.invoke(service));
            Field color = liveExtra.getClass().getField("mMaterialColor");
            if (color.getType() != long.class) {
                throw new NoSuchFieldException("mMaterialColor must be a long");
            }

            // Check that a configuration delta can be built before touching the files
            var device = new Device(service, read, update, unset, extra, color);
            device.delta(color.getLong(liveExtra));
            return device;
        }

        long current() throws ReflectiveOperationException {
            return color.getLong(extra.get(getConfiguration.invoke(service)));
        }

        void refresh(long mode) throws Exception {
            // ColorOS reloads its tint files when the configuration generation increases
            long generation = (current() >>> 32) + 1;
            long requested = (generation << 32) | mode;
            updateConfiguration.invoke(service, delta(requested));
            if (current() != requested) {
                throw new IOException("ColorOS did not refresh its icon colors.");
            }
        }

        private Configuration delta(long requested) throws ReflectiveOperationException {
            var configuration = new Configuration();
            unset.invoke(configuration);
            color.setLong(extra.get(configuration), requested);
            return configuration;
        }
    }

    private ColorOsAccent() {
    }
}
