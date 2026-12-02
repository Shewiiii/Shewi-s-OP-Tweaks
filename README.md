<div align="center">
  <img src="docs/readme-icon.svg" alt="Shewi's OP Tweaks app icon" width="160">
  <div>
    <img src="docs/readme-title.svg" alt="Shewi's OP Tweaks" width="300">
  </div>
  <i>Art by <a href="https://www.pixiv.net/en/artworks/147625300">Alu</a></i>
</div>
<br>

A couple of hacks for ColorOS 17 I use. Tested on OnePlus 15 build `CPH2747_17.0.0.102(EX01)`.

This is a personnal project and may not have a broad compatibility. The app does not let you enable features if the needed brand (OnePlus or OPPO), virtual files, packages, classes or methods are not matched, so it should be relatively safe (try it at your own risk).

## Requirements

- Root privileges with [Magisk](https://github.com/topjohnwu/magisk)
- [Vector](https://github.com/JingMatrix/Vector) with the System UI scope

## Features

- **Custom Material You**: follow the wallpaper's color palette (native behavior), use a custom palette from an image and pin the current seed (particularly useful if you use animated wallpapers and Material You is broken), or manually edit colors.

- **Pill Killer**: get rid of that stupid pill on the lock screen, and restore the default swipe down to reveal notification content behavior.

- **Shelf Mod**: disable Google Discover on the home screen, and replace it by the Shelf if desired. Credit: [4U Tech](https://www.youtube.com/watch?v=YZWVgWuwLDg)

- **Active Apps Mod**: add a three-dot button between Edit and Settings in **splitted** Quick Settings to see active apps.

- **Framerate Unlocker**: through a Magisk module, let you use your display's max refresh rate system wide while preserving native LTPO. Attempts to fix MVT's 55 Hz cadence as well, allowing for a stutter free video playback at 30 and 60FPS.  
It does not solve the poor frame pacing on 50FPS videos, but this is not caused by the unlocker. Forcing max refresh rate would help to mitigate this issue.

  By default, ColorOS' LTPO timing table under `/sys/firmware/devicetree/base` may keep the display at around 30Hz (`max/5` it seems) instead of 1Hz even when the screen is still. Thus, if the panel supports 1Hz in that mode and the screen is bright enough, the app lets it idle at 1Hz by overwriting the virtual file `/sys/kernel/oplus_display/min_fps`, or fallback lowest supported step between 30 and 60 Hz.

## Screenshots

<p align="center">
  <img src="docs/screenshot_top.jpg" alt="Top of the app" width="300">
  <img src="docs/screenshot_bottom.jpg" alt="Bottom of the app" width="300">
</p>

## Build

Run `python build.py` from this folder with JDK 17+, Android SDK Platform 35, and Android Build Tools 36.0.0. The output is `dist/ShewisOPTweaks.apk`. Keep `.build/editor-signing.p12` to sign future updates.
