<div align="center">
	<img src="icon.png" alt="Shewi's OP Tweaks app icon" width="160" style="border-radius: 24px;">
	<div style="font-size: 2em; font-weight: bold;">Shewi's OP Tweaks</div>
	<i>Art by <a href="https://www.pixiv.net/en/artworks/147625300">Alu</a></i>
</div>
<br>

A couple of hacks for ColorOS 17 I use. Tested on OnePlus 15 build `CPH2747_17.0.0.102(EX01)`. This is a personnal project not thought for a broad compatibility, so try at your own risk !

## Requirements

- Root privileges, tested with [Magisk v31.1](https://github.com/topjohnwu/magisk)
- [Vector](https://github.com/JingMatrix/Vector) with the System UI scope

## Features

- **Custom Material You**: follow the wallpaper's color palette (default behavior), pin the current palette seed (particularly useful if you use animated wallpapers and Material You is broken), use a custom palette from an image, or manually edit colors.

- **Pill Killer**: for normal notifications (ie. not media players), get rid of that stupid pill on the lock screen, and restore the default swipe down to reveal notification content behavior. Still a bit bugged but functional.

- **Shelf Mod**: Disable Google Discover on the home screen, and replace it by the Shelf if desired. Credit: [4U Tech](https://www.youtube.com/watch?v=YZWVgWuwLDg)

- **Active Apps Mod**: add a three-dot button between Edit and Settings in **splitted** Quick Settings to see active apps.

## Build and change the icon

Run `python build.py` from this folder with JDK 17+, Android SDK Platform 35, and Android Build Tools 36.0.0. The output is `dist/ShewisOPTweaks.apk`. Keep `CustomMaterialYou/.build/editor-signing.p12` to sign future updates.
