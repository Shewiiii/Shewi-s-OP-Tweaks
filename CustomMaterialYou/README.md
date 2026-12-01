# Material You colors

The palette editor is part of Shewi's OP Tweaks. Open the app and grant it access through your root manager when prompted. Custom palettes need firmware with file-based fabricated overlay support. The editor and ColorOS icon sync are tested with Magisk on the OnePlus 15 CPH2747 running ColorOS 17.

- **Automatic** follows the wallpaper. **Pin current** holds the wallpaper seed. The app reapplies a saved custom palette after the owner profile unlocks after boot.
- **Select image** fills the accent fields. Tap a swatch to adjust hue, saturation, and brightness, or edit the hex value directly.
- **Apply custom palette** uses muted accents and Android's Tonal Spot backgrounds. Enable **Match ColorOS Settings icons** to sync the ColorOS accent on the supported OnePlus.
- Use **Automatic** before uninstalling to return to wallpaper colors and restore any ColorOS accent the app applied.

If upgrading from the old palette Magisk module, install the APK first. The app copies the old palette state to private storage on its first root operation, including boot restoration. After that, remove the old palette Magisk module.

See the [app build instructions](../README.md#build-and-change-the-icon).
