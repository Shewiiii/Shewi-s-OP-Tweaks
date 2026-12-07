package dev.shewisoptweaks;

import android.content.Context;
import android.os.Process;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class VolumeModule {
    static final int MIN_STEPS = 16;
    // ColorOS resets larger counts to its stock value
    static final int MAX_STEPS = 30;
    static final int DEFAULT_STEPS = 24;

    private static final String WARNING = "audio.safemedia.bypass=true";
    private static final String STEPS = "ro.config.media_vol_steps=";
    private static final String ID = "shewi_volume_mod";
    private static final Path ADB_DIR = Path.of("/data/adb");
    private static final Path ACTIVE = ADB_DIR.resolve("modules").resolve(ID);
    private static final Path PENDING = ADB_DIR.resolve("modules_update").resolve(ID);
    private static final State OFF = new State(false, 0);

    record State(boolean bypassWarning, int steps) {
        State {
            if (steps != 0 && (steps < MIN_STEPS || steps > MAX_STEPS)) {
                throw new IllegalArgumentException("Invalid media volume step count.");
            }
        }

        String properties() {
            return (bypassWarning ? WARNING + "\n" : "") + (steps == 0 ? "" : STEPS + steps + "\n");
        }
    }

    static State request(Context context, State target) throws IOException, InterruptedException {
        String command = target == null
                ? RootPalette.appProcessCommand(context, VolumeModule.class)
                : RootPalette.appProcessCommand(context, VolumeModule.class,
                        Boolean.toString(target.bypassWarning()), Integer.toString(target.steps()));
        return readProperties(RootPalette.runCommand(command));
    }

    public static void main(String[] args) {
        try {
            if (Process.myUid() != 0 || (args.length != 0 && args.length != 2)) {
                throw new IOException("Volume Mod requires root access.");
            }

            try (var lock = FileChannel.open(ADB_DIR.resolve(ID + ".lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    var ignored = lock.lock()) {
                if (args.length == 2) {
                    apply(new State(Boolean.parseBoolean(args[0]), Integer.parseInt(args[1])));
                }
                System.out.print(readState(true).properties());
            }
        } catch (Exception failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
        }
    }

    private static State readProperties(String properties) {
        boolean warning = false;
        int steps = 0;
        for (String line : properties.lines().toList()) {
            if (line.equals(WARNING)) {
                warning = true;
            } else if (line.startsWith(STEPS)) {
                steps = Math.min(Integer.parseInt(line.substring(STEPS.length())), MAX_STEPS);
            }
        }
        return new State(warning, steps);
    }

    private static State readState(boolean migrate) throws IOException {
        Path module = selectedModule();
        if (module == null || Files.exists(module.resolve("disable")) || Files.exists(module.resolve("remove"))) {
            return OFF;
        }

        Path properties = module.resolve("system.prop");
        if (!Files.isRegularFile(properties, LinkOption.NOFOLLOW_LINKS)) {
            return OFF;
        }

        String stored = Files.readString(properties);
        State state = readProperties(stored);
        if (migrate && state.steps() == MAX_STEPS && stored.lines()
                .anyMatch(line -> line.startsWith(STEPS) && !line.equals(STEPS + MAX_STEPS))) {
            writeProperties(module, state);
        }
        return state;
    }

    private static boolean present(Path module) throws IOException {
        Path metadata = module.resolve("module.prop");
        if (!Files.isDirectory(module, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(metadata, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.readAllLines(metadata).contains("id=" + ID)) {
            throw new IOException("Unexpected Volume Mod module ID.");
        }
        return true;
    }

    private static Path selectedModule() throws IOException {
        if (present(PENDING)) {
            return PENDING;
        }
        return present(ACTIVE) ? ACTIVE : null;
    }

    private static void apply(State target) throws IOException, InterruptedException {
        Path module = selectedModule();
        if (module == null) {
            if (!target.equals(OFF)) {
                install(target);
            }
        } else {
            writeProperties(module, target);

            if (!target.equals(OFF)) {
                for (Path candidate : List.of(PENDING, ACTIVE)) {
                    if (present(candidate)) {
                        Files.deleteIfExists(candidate.resolve("disable"));
                        Files.deleteIfExists(candidate.resolve("remove"));
                    }
                }
            }
        }

        if (!readState(false).equals(target)) {
            throw new IOException("Could not save the requested volume settings.");
        }
    }

    private static void writeProperties(Path module, State state) throws IOException {
        Path staging = Files.createTempFile(module, "system-prop-", ".tmp");
        try {
            Files.writeString(staging, state.properties());
            Files.move(staging, module.resolve("system.prop"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static void install(State target) throws IOException, InterruptedException {
        var manager = RefreshModuleManager.detect();
        Path archive = Files.createTempFile(ADB_DIR, ID, ".zip");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                add(zip, "module.prop", """
                        id=shewi_volume_mod
                        name=Shewi Volume Mod
                        version=v1
                        versionCode=1
                        author=Shewi
                        description=Media volume settings managed from Shewi's OP Tweaks
                        """);
                add(zip, "system.prop", target.properties());
                add(zip, "skip_mount", "");
            }
            manager.install(archive, "Volume Mod");
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    private static void add(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(UTF_8));
        zip.closeEntry();
    }
}
