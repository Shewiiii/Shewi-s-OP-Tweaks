package dev.shewisoptweaks;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public final class RefreshModuleManagerTest {
    public static void main(String[] args) throws IOException {
        Path archive = Path.of("module test.zip");
        var magisk = RefreshModuleManager.select("30700\n", "Kernel Version: -1\n");
        check(magisk.installCommand(archive).equals(List.of("magisk", "--install-module", archive.toString())),
                "Magisk remains active with a stale KernelSU binary");

        var kernelSu = RefreshModuleManager.select("", "Kernel Version: 33000\n");
        check(kernelSu.installCommand(archive).equals(List.of("/data/adb/ksud", "module", "install", archive.toString())),
                "KernelSU and KernelSU Next use the shared installer");

        expectUnsupported("0", "Kernel Version: 0", "both inactive");
        expectUnsupported("", "", "both missing");
        expectUnsupported("30700", "Kernel Version: 33000", "both active");
        System.out.println("Refresh module manager tests passed");
    }

    private static void expectUnsupported(String magisk, String kernelSu, String test) {
        try {
            RefreshModuleManager.select(magisk, kernelSu);
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError(test);
    }

    private static void check(boolean passed, String test) {
        if (!passed) {
            throw new AssertionError(test);
        }
    }
}
