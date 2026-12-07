"""Build the Shewi's OP Tweaks APK from the project root."""

import hashlib
import os
import shutil
import struct
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parent
APP = ROOT / "app"
BUILD = ROOT / ".build"
DIST = ROOT / "dist"
SDK_VERSION = "android-35"
BUILD_TOOLS = "36.0.0"
APK_NAME = "ShewisOPTweaks.apk"
KEY_NAME = "android-material-you"
KEY_PASSWORD = "android-material-you"
XPOSED_API_URL = "https://api.xposed.info/de/robv/android/xposed/api/82/api-82.jar"
XPOSED_API_SHA256 = "f48c635f1c7469fdec0e00ad2ea0b7a6b2f5b55065784a35b7ca3a84615e8e25"


def run(*args: str | Path) -> None:
    subprocess.run([str(arg) for arg in args], check=True)


def tool(sdk: Path, name: str) -> Path:
    suffix = ""
    if os.name == "nt":
        suffix = ".bat" if name in {"d8", "apksigner"} else ".exe"
    path = sdk / "build-tools" / BUILD_TOOLS / (name + suffix)
    if not path.is_file():
        raise FileNotFoundError(
            f"Install Android SDK Build Tools {BUILD_TOOLS}: {path}"
        )
    return path


def sdk_path() -> Path:
    default = Path.home() / "AppData" / "Local" / "Android" / "Sdk"
    if os.name != "nt":
        default = Path.home() / "Android" / "Sdk"
    return Path(
        os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or default
    )


def signing_key() -> Path:
    key = BUILD / "editor-signing.p12"
    if not key.exists():
        run(
            "keytool",
            "-genkeypair",
            "-noprompt",
            "-keystore",
            key,
            "-storetype",
            "PKCS12",
            "-storepass",
            KEY_PASSWORD,
            "-alias",
            KEY_NAME,
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-validity",
            "10000",
            "-dname",
            "CN=Android Material You",
        )
    return key


def xposed_api() -> Path:
    path = BUILD / "api-82.jar"
    if path.is_file():
        jar = path.read_bytes()
    else:
        with urlopen(XPOSED_API_URL, timeout=30) as response:
            jar = response.read()
    if hashlib.sha256(jar).hexdigest() != XPOSED_API_SHA256:
        raise ValueError("Unexpected checksum for the compile-only Xposed API")
    if not path.exists():
        path.write_bytes(jar)
    return path


def prepare_resources(work: Path) -> Path:
    icon_path = ROOT / "icon.png"
    icon = icon_path.read_bytes()
    if not icon.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR") or len(icon) < 33:
        raise ValueError(f"{icon_path} must be a square PNG")
    width, height = struct.unpack_from(">II", icon, 16)
    if not width or width != height:
        raise ValueError(f"{icon_path} must be a square PNG")

    resources = work / "res"
    shutil.copytree(APP / "res", resources)
    icon_dir = resources / "drawable-nodpi"
    icon_dir.mkdir(exist_ok=True)
    (icon_dir / "launcher_source.png").write_bytes(icon)
    return resources


def build_apk(sdk: Path, work: Path) -> Path:
    android = sdk / "platforms" / SDK_VERSION / "android.jar"
    if not android.is_file():
        raise FileNotFoundError(f"Install Android SDK Platform 35: {android}")

    api = xposed_api()
    resources = work / "resources.zip"
    classes = work / "classes"
    dex = work / "dex"
    classes.mkdir()
    dex.mkdir()

    run(
        tool(sdk, "aapt2"), "compile", "--dir", prepare_resources(work), "-o", resources
    )
    unsigned = work / "unsigned.apk"
    run(
        tool(sdk, "aapt2"),
        "link",
        "-I",
        android,
        "--manifest",
        APP / "AndroidManifest.xml",
        "-A",
        APP / "assets",
        "-o",
        unsigned,
        resources,
    )

    sources = sorted((APP / "src").rglob("*.java"))
    run(
        "javac",
        "--release",
        "17",
        "-encoding",
        "UTF-8",
        "-classpath",
        os.pathsep.join(map(str, (android, api))),
        "-d",
        classes,
        *sources,
    )
    tests = sorted((APP / "tests").glob("*.java"))
    if tests:
        test_classes = work / "test-classes"
        test_classes.mkdir()
        run(
            "javac",
            "--release",
            "17",
            "-classpath",
            classes,
            "-d",
            test_classes,
            *tests,
        )
        classpath = os.pathsep.join(map(str, (test_classes, classes)))
        run("java", "-classpath", classpath, "dev.shewisoptweaks.PaletteColorsTest")
        run("java", "-classpath", classpath, "dev.shewisoptweaks.SnapKeyTapsTest")
        run("java", "-classpath", classpath, "dev.shewisoptweaks.RefreshModuleManagerTest")
        run("java", "-classpath", classpath, "dev.shewisoptweaks.PanelIdleCapabilitiesTest", work)
        run(
            "java",
            "-classpath",
            classpath,
            "dev.shewisoptweaks.capsulekiller.SwipeStartTest",
        )

    class_archive = work / "classes.jar"
    with ZipFile(class_archive, "w", compression=ZIP_DEFLATED) as archive:
        for path in sorted(classes.rglob("*.class")):
            archive.write(path, path.relative_to(classes).as_posix())

    run(
        tool(sdk, "d8"),
        "--min-api",
        "35",
        "--lib",
        android,
        "--classpath",
        api,
        "--output",
        dex,
        class_archive,
    )
    with ZipFile(unsigned, "a", compression=ZIP_DEFLATED) as archive:
        for path in sorted(dex.glob("classes*.dex")):
            archive.write(path, path.name)

    aligned = work / "aligned.apk"
    run(tool(sdk, "zipalign"), "-f", "4", unsigned, aligned)
    apk = work / APK_NAME
    run(
        tool(sdk, "apksigner"),
        "sign",
        "--ks",
        signing_key(),
        "--ks-key-alias",
        KEY_NAME,
        "--ks-pass",
        f"pass:{KEY_PASSWORD}",
        "--v4-signing-enabled",
        "false",
        "--out",
        apk,
        aligned,
    )
    run(tool(sdk, "apksigner"), "verify", apk)
    return apk.replace(DIST / APK_NAME)


def main() -> None:
    for binary in ("java", "javac", "keytool"):
        if shutil.which(binary) is None:
            raise FileNotFoundError(f"Add {binary} from a JDK 17+ to PATH.")

    BUILD.mkdir(exist_ok=True)
    DIST.mkdir(exist_ok=True)
    with TemporaryDirectory(dir=BUILD) as folder:
        apk = build_apk(sdk_path(), Path(folder))
    print(f"Built {apk}")


if __name__ == "__main__":
    main()
