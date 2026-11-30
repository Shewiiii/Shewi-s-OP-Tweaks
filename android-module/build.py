"""Build the native palette editor and its Magisk ZIP with the Android SDK."""

import os
import shutil
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
APP = ROOT / "app"
BUILD = ROOT / ".build"
DIST = ROOT / "dist"
SDK_VERSION = "android-35"
BUILD_TOOLS = "36.0.0"
APK_NAME = "AndroidMaterialYou.apk"
APK_IN_MODULE = f"system/app/AndroidMaterialYou/{APK_NAME}"
ZIP_NAME = "AndroidMaterialYou-Magisk.zip"
KEY_NAME = "android-material-you"
KEY_PASSWORD = "android-material-you"


def run(*args: str | Path) -> None:
    subprocess.run([str(arg) for arg in args], check=True)


def tool(sdk: Path, name: str) -> Path:
    suffix = ""
    if os.name == "nt":
        suffix = ".bat" if name in {"d8", "apksigner"} else ".exe"
    path = sdk / "build-tools" / BUILD_TOOLS / (name + suffix)
    if not path.is_file():
        raise FileNotFoundError(f"Install Android SDK Build Tools {BUILD_TOOLS}: {path}")
    return path


def sdk_path() -> Path:
    default = Path.home() / "AppData" / "Local" / "Android" / "Sdk"
    if os.name != "nt":
        default = Path.home() / "Android" / "Sdk"
    return Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or default)


def signing_key() -> Path:
    key = BUILD / "editor-signing.p12"
    if not key.exists():
        run(
            "keytool", "-genkeypair", "-noprompt", "-keystore", key,
            "-storetype", "PKCS12", "-storepass", KEY_PASSWORD, "-alias", KEY_NAME,
            "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
            "-dname", "CN=Android Material You",
        )
    return key


def build_apk(sdk: Path, work: Path) -> Path:
    android = sdk / "platforms" / SDK_VERSION / "android.jar"
    if not android.is_file():
        raise FileNotFoundError(f"Install Android SDK Platform 35: {android}")

    resources = work / "resources.zip"
    classes = work / "classes"
    dex = work / "dex"
    classes.mkdir()
    dex.mkdir()

    run(tool(sdk, "aapt2"), "compile", "--dir", APP / "res", "-o", resources)
    unsigned = work / "unsigned.apk"
    run(
        tool(sdk, "aapt2"), "link", "-I", android, "--manifest",
        APP / "AndroidManifest.xml", "-o", unsigned, resources,
    )

    run(
        "javac", "--release", "17", "-encoding", "UTF-8", "-classpath", android,
        "-d", classes, *sorted((APP / "src").rglob("*.java")),
    )
    tests = sorted((ROOT / "tests").glob("*.java"))
    if tests:
        run("javac", "--release", "17", "-classpath", classes, "-d", classes, *tests)
        run("java", "-classpath", classes, "dev.androidmaterialyou.PaletteColorsTest")

    run(
        tool(sdk, "d8"), "--min-api", "35", "--lib", android, "--output", dex,
        *(path for path in sorted(classes.rglob("*.class")) if not path.stem.endswith("Test")),
    )
    with ZipFile(unsigned, "a", compression=ZIP_DEFLATED) as archive:
        for path in sorted(dex.glob("classes*.dex")):
            archive.write(path, path.name)

    aligned = work / "aligned.apk"
    run(tool(sdk, "zipalign"), "-f", "4", unsigned, aligned)
    apk = DIST / APK_NAME
    run(
        tool(sdk, "apksigner"), "sign", "--ks", signing_key(), "--ks-key-alias",
        KEY_NAME, "--ks-pass", f"pass:{KEY_PASSWORD}", "--out", apk, aligned,
    )
    run(tool(sdk, "apksigner"), "verify", apk)
    return apk


def package_module(apk: Path) -> Path:
    module = DIST / ZIP_NAME
    with ZipFile(module, "w", compression=ZIP_DEFLATED) as archive:
        for source in sorted((ROOT / "magisk").iterdir()):
            if not source.is_file():
                continue
            entry = ZipInfo(source.name)
            entry.create_system = 3
            entry.compress_type = ZIP_DEFLATED
            permissions = 0o100755 if source.suffix == ".sh" else 0o100644
            entry.external_attr = permissions << 16
            archive.writestr(entry, source.read_bytes())
        archive.write(apk, APK_IN_MODULE)
    return module


def main() -> None:
    for binary in ("java", "javac", "keytool"):
        if shutil.which(binary) is None:
            raise FileNotFoundError(f"Add {binary} from a JDK 17+ to PATH.")

    BUILD.mkdir(exist_ok=True)
    DIST.mkdir(exist_ok=True)
    with TemporaryDirectory(dir=BUILD) as folder:
        apk = build_apk(sdk_path(), Path(folder))
        module = package_module(apk)
    print(f"Built {module}")


if __name__ == "__main__":
    main()
