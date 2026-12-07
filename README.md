<div align="center">
  <img src="docs/readme-icon.svg" alt="Shewi's OP Tweaks app icon" width="160">
  <div>
    <img src="docs/readme-title.svg" alt="Shewi's OP Tweaks" width="300">
  </div>
  <i>Art by <a href="https://www.pixiv.net/en/artworks/147625300">Alu</a></i>
</div>
<br>

A couple of hacks for ColorOS 17 I use. Tested on OnePlus 15 build `CPH2747_17.0.0.102(EX01)` with Magisk.

This is a personnal project and may not have a broad compatibility. The app does not let you enable features if the needed brand (OnePlus or OPPO), virtual files, packages, classes or methods are not matched, so it should be relatively safe (try it at your own risk).

## Requirements

- Root privileges with [Magisk](https://github.com/topjohnwu/magisk), [KernelSU](https://github.com/tiann/KernelSU), or [KernelSU Next](https://github.com/KernelSU-Next/KernelSU-Next)
- [Vector](https://github.com/JingMatrix/Vector) with the System UI scope

## Features

- **Custom Material You**: follow the wallpaper's color palette (native behavior), use a custom palette from an image and pin the current seed (particularly useful if you use animated wallpapers and Material You is broken), or manually edit colors.

- **Capsule Killer**: get rid of that stupid capsule when swiping down on the lockscreen, and restore the expand notifications behavior.

- **Notifications mod**:
  - Keep notifications alive on the lockscreen, even if the phone has been unlocked.
  - On the split notification tray: add a notification history shortcut

- **Shelf Mod**: disable Google Discover on the home screen, and replace it by the Shelf if desired. Credit: [4U Tech](https://www.youtube.com/watch?v=YZWVgWuwLDg)

- **Active Apps Mod**: On the split notification tray, add a three-dot button to see active apps.

- **Framerate Unlocker**: use your display's max refresh rate system wide while preserving native 1Hz LTPO. The feature will attempt to:
    - Create a module through the active root manager that starts a `FramerateCommand` java worker. Its goal is to request the display’s maximum refresh rate to `oplusscreenmode` if conditions are met (the device is interactive, Battery Saver is off, and the thermal status is below critical), and release it otherwise.
      This approach has the advantage to let ColorOS dynamically adjust framerate and LTPO, while being invisible to the user.
    - Fix MVT's 55 Hz cadence as well, allowing for a stutter free video playback at 30 and 60FPS.
    - Overwrite `enableAppSwitchBoost` in ColorOS' native refresh rate policies and intercept the Luncher's "`LauncherBooster`" request, to prevent dropping to 120Hz when switching apps.

    It does not solve the poor frame pacing on 50FPS videos, but this is not caused by the unlocker. Forcing max refresh rate would help to mitigate this issue (not planned feature though).

- **Volume Mod**: Disable high volume warning and custom volume steps, from 16 (default) to 30.

- **Custom Snap Key**: Bind Snap Key's single press and double press to anything you want. Holding the key stll uses your system's shortcut. 

## Screenshots

<p align="center">
  <img src="docs/screenshot_top.jpg" alt="Top of the app" width="300">
  <img src="docs/screenshot_mid.jpg" alt="Bottom of the app" width="300">
  <img src="docs/screenshot_bottom.jpg" alt="Bottom of the app" width="300">
  <img src="docs/screenshot_active.jpg" alt="Active patches popup" width="300">
  <img src="docs/notification_tray.jpg" alt="Split notification tray" width="300">
</p>

## Build

Run `python build.py` from this folder with JDK 17+, Android SDK Platform 35, and Android Build Tools 36.0.0. The output is `dist/ShewisOPTweaks.apk`. Keep `.build/editor-signing.p12` to sign future updates.
