package dev.shewisoptweaks;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class SystemUiArchive {
    // Measured on SystemUI 17.99.02 from the tested CPH2747 firmware
    private static final String TESTED_INDEX =
            "b6f49fdf2d03d164510de301dd02321573d34c6c3ef7caba7900d5abf2f047e2";
    private static final String TESTED_CONTENTS =
            "4ea00d8267aeaf19f461c54af5898e12f50c095ba6fa3e5c919b197ada132812";

    static boolean matchesTestedArchive(String path) {
        try (var apk = new ZipFile(path)) {
            var entries = apk.stream()
                    .filter(entry -> !entry.isDirectory())
                    .sorted(Comparator.comparing(ZipEntry::getName))
                    .toList();

            // Reject different APKs using the central directory before reading the contents
            return TESTED_INDEX.equals(fingerprint(apk, entries, false))
                    && TESTED_CONTENTS.equals(fingerprint(apk, entries, true));
        } catch (IOException | NoSuchAlgorithmException | SecurityException failure) {
            return false;
        }
    }

    private static String fingerprint(ZipFile apk, List<? extends ZipEntry> entries, boolean contents)
            throws IOException, NoSuchAlgorithmException {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var output = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
            for (ZipEntry entry : entries) {
                byte[] name = entry.getName().getBytes(StandardCharsets.UTF_8);
                output.writeInt(name.length);
                output.write(name);
                output.writeLong(entry.getSize());
                if (contents) {
                    try (var input = apk.getInputStream(entry)) {
                        input.transferTo(output);
                    }
                } else {
                    output.writeLong(entry.getCrc());
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private SystemUiArchive() {}
}
