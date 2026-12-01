# Shewi's OP Tweaks

One Android app for Material You palettes and the lock-screen notification gesture.

- **Colors** can follow the wallpaper, pin the current seed, or use a custom palette from an image or manually edited colors. Open the app and grant root when prompted. See [palette controls](CustomMaterialYou/README.md).
- **Pill Killer** opens notification cards when you swipe down on the pill on OnePlus 15 build `CPH2747_17.0.0.102(EX01)`. Swiping down on an expandable card uses its native expand action. In Vector, enable the new **Shewi's OP Tweaks** for **System UI** and restart once to load the hook.

## Move from the previous APK

The new Android package is `dev.shewisoptweaks`. Install it alongside the previous `dev.androidmaterialyou` app. Open the new app and grant root so it can import the previous palette settings. Keep the old app installed until the import succeeds.

Disable the previous app's Vector entry, or the standalone **Lock Screen Notification Expand** entry if you used the old ZIP. Reapply the System UI scope to the new package, then retire the previous install.

## Build and change the icon

Run `python build.py` from this folder with JDK 17+, Android SDK Platform 35, and Android Build Tools 36.0.0. The output is `dist/ShewisOPTweaks.apk`. Keep `CustomMaterialYou/.build/editor-signing.p12` to sign future updates.

Replace [icon.png](icon.png) with a square PNG and rebuild. The launcher applies its adaptive shape to the image, and Android's round icon entry uses the same artwork.
