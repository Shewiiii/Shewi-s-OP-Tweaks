package dev.shewisoptweaks;

import android.content.Context;
import android.os.Process;
import android.util.Xml;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class NativeRefreshPolicy {
    private static final String ID = "shewi_native_refresh_test";
    private static final String PATCHER = "native-refresh-policy.awk";
    private static final Pattern RATE_ID = Pattern.compile("[0-9]+");
    private static final Pattern MODE_RATES = Pattern.compile("[0-9]+(?:-[0-9]+){3,}");
    private static final Path MAGISK_DATA = Path.of("/data/adb");
    private static final Path ACTIVE = MAGISK_DATA.resolve("modules").resolve(ID);
    private static final Path PENDING = MAGISK_DATA.resolve("modules_update").resolve(ID);
    private static final Path CONFIG = Path.of("/my_product/etc/refresh_rate_config.xml");
    private static final Path UPDATE = Path.of("/data/system/refresh_rate_config.xml");
    private static final String BOOT_SCRIPT = """
            #!/system/bin/sh
            MODDIR=${0%/*}
            TARGET=/my_product/etc/refresh_rate_config.xml
            PATCHED="$MODDIR/refresh_rate_config.xml"
            TEMP="$MODDIR/refresh_rate_config.tmp"
            STATUS="$MODDIR/status"

            if [ -e /data/system/refresh_rate_config.xml ]; then
                echo "skipped: a data refresh-policy override exists" > "$STATUS"
                exit 0
            fi
            if ! awk -f "$MODDIR/native-refresh-policy.awk" "$TARGET" > "$TEMP"; then
                echo "skipped: expected refresh-policy fields are unavailable" > "$STATUS"
                rm -f "$TEMP"
                exit 0
            fi
            if chmod 0644 "$TEMP" &&
               chcon u:object_r:system_file:s0 "$TEMP" &&
               mv -f "$TEMP" "$PATCHED" &&
               mount -o bind "$PATCHED" "$TARGET"; then
                echo "active: native high refresh policy applied" > "$STATUS"
            else
                echo "failed: could not mount the alternate refresh policy" > "$STATUS"
                rm -f "$TEMP"
            fi
            """;

    private static class Compatibility {
        private static final boolean VALIDATED = checkConfig();
    }

    static boolean supportsPolicy() {
        return Compatibility.VALIDATED;
    }

    private static boolean checkConfig() {
        try (var input = Files.newInputStream(CONFIG)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(input, null);
            if (parser.nextTag() != XmlPullParser.START_TAG || !"refresh_rate_config".equals(parser.getName())) {
                return false;
            }

            boolean found = false;
            for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                if (event != XmlPullParser.START_TAG || parser.getDepth() != 2 || !"config".equals(parser.getName())) {
                    continue;
                }
                String defaults = parser.getAttributeValue(null, "defaultRateId");
                String maximum = parser.getAttributeValue(null, "maxrefreshsettings");
                if (found || defaults == null || !MODE_RATES.matcher(defaults).matches()
                        || maximum == null || !RATE_ID.matcher(maximum).matches()) {
                    return false;
                }
                found = true;
            }
            return found;
        } catch (IOException | XmlPullParserException failure) {
            return false;
        }
    }

    static boolean read(Context context) throws IOException, InterruptedException {
        return request(context, "status");
    }

    static boolean setEnabled(Context context, boolean enabled) throws IOException, InterruptedException {
        return request(context, enabled ? "enable" : "disable");
    }

    private static boolean request(Context context, String request) throws IOException, InterruptedException {
        String output = RootPalette.runCommand(RootPalette.appProcessCommand(context, NativeRefreshPolicy.class,
                request, context.getApplicationInfo().sourceDir));
        return switch (output) {
            case "enabled" -> true;
            case "disabled" -> false;
            default -> throw new IOException("Could not read the native refresh policy state.");
        };
    }

    public static void main(String[] args) {
        try {
            if (Process.myUid() != 0 || !supportsPolicy() || args.length != 2) {
                throw new IOException("Native refresh policy requires root and a compatible ColorOS refresh-policy XML.");
            }
            if (!Files.isDirectory(MAGISK_DATA.resolve("modules"))) {
                throw new IOException("Magisk is required to manage the native refresh policy.");
            }
            try (var file = FileChannel.open(MAGISK_DATA.resolve(ID + ".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    var ignored = file.lock()) {
                switch (args[0]) {
                    case "status" -> { }
                    case "enable" -> install(Path.of(args[1]));
                    case "disable" -> scheduleRemoval();
                    default -> throw new IOException("Unknown native refresh policy action.");
                }
                System.out.println(enabled() ? "enabled" : "disabled");
            }
        } catch (Exception failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
        }
    }

    private static boolean present(Path module) throws IOException {
        var properties = module.resolve("module.prop");
        if (!Files.isRegularFile(properties, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.readAllLines(properties).contains("id=" + ID)) {
            throw new IOException("The native refresh policy has an unexpected module ID.");
        }
        return true;
    }

    private static boolean enabled() throws IOException {
        Path selected = present(PENDING) ? PENDING : ACTIVE;
        return present(selected) && !Files.exists(selected.resolve("remove"))
                && !Files.exists(selected.resolve("disable")) && !Files.exists(ACTIVE.resolve("disable"));
    }

    private static void scheduleRemoval() throws IOException {
        // Magisk replaces the active directory with a staged update before processing removal
        for (Path module : List.of(PENDING, ACTIVE)) {
            if (present(module)) {
                Files.writeString(module.resolve("remove"), "", StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            }
        }
        if (enabled()) {
            throw new IOException("Could not schedule native refresh policy removal.");
        }
    }

    private static void install(Path apk) throws IOException, InterruptedException {
        if (enabled()) {
            return;
        }
        if (Files.exists(UPDATE)) {
            throw new IOException("ColorOS already has a separate refresh-policy update.");
        }

        Path archive = Files.createTempFile(MAGISK_DATA, ID, ".zip");
        try {
            writeModule(archive, apk);
            var installer = new ProcessBuilder("magisk", "--install-module", archive.toString())
                    .redirectErrorStream(true).start();
            try {
                if (!installer.waitFor(60, TimeUnit.SECONDS)) {
                    throw new IOException("Magisk did not finish staging the native refresh policy.");
                }
                if (installer.exitValue() != 0 || !enabled()) {
                    throw new IOException("Magisk could not stage the native refresh policy.");
                }
            } finally {
                installer.destroy();
            }
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    private static void writeModule(Path archive, Path apk) throws IOException {
        try (var assets = new ZipFile(apk.toFile()); var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            ZipEntry patcher = assets.getEntry("assets/" + PATCHER);
            if (patcher == null) {
                throw new IOException("The native refresh policy patcher is missing from the APK.");
            }
            String properties = "id=" + ID + "\n" + """
                    name=Shewi Native Refresh Policy
                    version=v2
                    versionCode=2
                    author=Shewi
                    description=ColorOS native high refresh policy. Managed from Shewi's OP Tweaks
                    """;
            add(zip, "module.prop", properties.getBytes(UTF_8));
            add(zip, "post-fs-data.sh", BOOT_SCRIPT.getBytes(UTF_8));
            add(zip, "skip_mount", new byte[0]);
            try (var input = assets.getInputStream(patcher)) {
                add(zip, PATCHER, input.readAllBytes());
            }
        }
    }

    private static void add(ZipOutputStream zip, String name, byte[] contents) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(contents);
        zip.closeEntry();
    }

    private NativeRefreshPolicy() {
    }
}
