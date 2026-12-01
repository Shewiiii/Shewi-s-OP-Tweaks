package dev.shewisoptweaks;

import java.util.Arrays;

public final class PaletteColorsTest {
    public static void main(String[] args) {
        int[] pixels = new int[100];
        Arrays.fill(pixels, 0, 76, 0xff115977);
        Arrays.fill(pixels, 76, pixels.length, 0xffff0b07);
        int[] colors = PaletteColors.fromPixels(pixels);
        int primary = colors[0];
        require((primary & 255) > ((primary >>> 16) & 255), "The larger blue region should win");

        var accents = PaletteColors.accents(colors);
        require(accents.get("system_accent1_0") == 0xffffffff, "Shade zero should be white");
        require(accents.get("system_accent3_1000") == 0xff000000, "Shade 1000 should be black");
        require(accents.containsKey("system_primary_dark"), "Dark primary should be recolored");
        require(
                accents.keySet().stream().noneMatch(name -> name.contains("neutral")
                        || name.contains("background") || name.startsWith("system_surface_container")
                        || name.equals("system_surface_dark") || name.equals("system_surface_light")),
                "Neutral palettes and surface roles must stay native");
        require(PaletteColors.tone(0xff808080, 10) == 0xff1b1b1b, "L* 10 should stay above black");

        int cyan = 0xff00ffff;
        var muted = PaletteColors.accents(new int[] { cyan, cyan, cyan });
        require(
                channelSpread(muted.get("system_primary_dark")) < 65,
                "A saturated cyan seed should produce a subdued dark-mode accent");
        require(
                channelSpread(muted.get("system_secondary_dark")) < 40,
                "Secondary accents should stay closer to neutral");
        require(
                channelSpread(PaletteColors.fromPixels(new int[] { cyan })[0]) < 65,
                "Image prefill should also use the muted colors");

        try {
            PaletteColors.fromPixels(new int[8]);
            throw new AssertionError("A transparent image should be rejected");
        } catch (IllegalArgumentException expected) {
            System.out.println("Palette tests passed");
        }
    }

    private static int channelSpread(int rgb) {
        int red = (rgb >>> 16) & 255;
        int green = (rgb >>> 8) & 255;
        int blue = rgb & 255;
        return Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue));
    }

    private static void require(boolean passed, String message) {
        if (!passed) {
            throw new AssertionError(message);
        }
    }

    private PaletteColorsTest() {
    }
}
