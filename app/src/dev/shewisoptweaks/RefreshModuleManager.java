package dev.shewisoptweaks;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

enum RefreshModuleManager {
    MAGISK("Magisk"),
    KERNEL_SU("KernelSU / KernelSU Next");

    private static final String KSUD = "/data/adb/ksud";
    private final String label;

    RefreshModuleManager(String label) {
        this.label = label;
    }

    String label() {
        return label;
    }

    static RefreshModuleManager detect() throws IOException, InterruptedException {
        return select(probe("magisk", "-V"), probe(KSUD, "debug", "version"));
    }

    static RefreshModuleManager select(String magiskVersion, String kernelSuVersion) throws IOException {
        boolean magisk = magiskVersion.lines().anyMatch(line -> line.matches("[1-9][0-9]*"));
        boolean kernelSu = kernelSuVersion.lines().anyMatch(line -> line.matches("Kernel Version: [1-9][0-9]*"));

        if (magisk && kernelSu) {
            throw new IOException("Magisk and KernelSU are both active. Use one root manager for the module.");
        }
        if (magisk) {
            return MAGISK;
        }
        if (kernelSu) {
            return KERNEL_SU;
        }
        throw new IOException("This tweak requires active Magisk, KernelSU or KernelSU Next.");
    }

    List<String> installCommand(Path archive) {
        return switch (this) {
            case MAGISK -> List.of("magisk", "--install-module", archive.toString());
            case KERNEL_SU -> List.of(KSUD, "module", "install", archive.toString());
        };
    }

    void install(Path archive, String module) throws IOException, InterruptedException {
        var installer = new ProcessBuilder(installCommand(archive))
                .redirectOutput(new File("/dev/null"))
                .redirectError(new File("/dev/null")).start();
        try {
            if (!installer.waitFor(50, TimeUnit.SECONDS) || installer.exitValue() != 0) {
                throw new IOException(label() + " could not stage " + module + ".");
            }
        } finally {
            installer.destroy();
        }
    }

    private static String probe(String... command) throws IOException, InterruptedException {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectError(new File("/dev/null")).start();
        } catch (IOException unavailable) {
            return "";
        }

        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                throw new IOException("The root manager version check timed out.");
            }
            return process.exitValue() == 0 ? new String(process.getInputStream().readAllBytes(), UTF_8) : "";
        } finally {
            process.destroy();
        }
    }
}
