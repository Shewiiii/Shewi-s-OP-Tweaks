"""Generate Android color ramps from the only image beside this script."""

import math
import re
import sys
from collections import Counter
from dataclasses import dataclass
from io import BytesIO
from pathlib import Path
from tempfile import NamedTemporaryFile

try:
    from PIL import Image, ImageCms, ImageOps
except ImportError as error:
    raise SystemExit("Image support requires Pillow: python -m pip install Pillow") from error


IMAGE_EXTENSIONS = {
    ".apng", ".avif", ".bmp", ".gif", ".heic", ".heif", ".ico", ".jfif",
    ".jpeg", ".jpg", ".jxl", ".png", ".svg", ".tif", ".tiff", ".webp",
}
SHADES = (0, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000)
HUE_STEP = 10
HUE_COUNT = 360 // HUE_STEP
RAMP_DECLARATION = re.compile(
    r"/\*[\s\S]*?\*/|"
    r"(?m:^(?P<prefix>[ \t]*--"
    r"(?P<name>system-(?:accent[123]|neutral[12])-\d+)[ \t]*:[ \t]*)"
    r"(?P<value>[^;\r\n]+?)(?P<suffix>[ \t]*;))"
)


@dataclass(slots=True)
class HueGroup:
    area: float = 0.0
    a_total: float = 0.0
    b_total: float = 0.0

    def add(self, area: float, a: float, b: float) -> None:
        self.area += area
        self.a_total += a * area
        self.b_total += b * area

    def color(self) -> tuple[float, float]:
        hue = math.degrees(math.atan2(self.b_total, self.a_total)) % 360
        chroma = math.hypot(self.a_total, self.b_total) / self.area
        return hue, chroma


def find_image(folder: Path) -> Path:
    images = sorted(
        path
        for path in folder.iterdir()
        if path.is_file() and path.suffix.casefold() in IMAGE_EXTENSIONS
    )
    if not images:
        raise ValueError(f"Put one image in {folder.name} before running this script.")
    if len(images) > 1:
        names = ", ".join(path.name for path in images)
        raise ValueError(f"Expected one image in {folder.name}, found {len(images)}: {names}")
    return images[0]


def load_sample(path: Path) -> Image.Image:
    with Image.open(path) as original:
        sample = ImageOps.exif_transpose(original)
        sample.thumbnail((320, 320), Image.Resampling.BOX)
        profile = sample.info.get("icc_profile")
        if profile:
            try:
                sample = ImageCms.profileToProfile(
                    sample,
                    BytesIO(profile),
                    ImageCms.createProfile("sRGB"),
                    outputMode="RGBA" if "A" in sample.getbands() else "RGB",
                )
            except (OSError, ValueError, ImageCms.PyCMSError):
                # Use decoded pixels if Pillow cannot read the embedded profile
                pass
        return sample.convert("RGBA")


def srgb_to_linear(channel: int) -> float:
    encoded = channel / 255
    if encoded <= 0.04045:
        return encoded / 12.92
    return ((encoded + 0.055) / 1.055) ** 2.4


def linear_to_srgb(channel: float) -> int:
    channel = max(0.0, min(1.0, channel))
    if channel <= 0.0031308:
        return round(255 * 12.92 * channel)
    return round(255 * (1.055 * channel ** (1 / 2.4) - 0.055))


def rgb_to_oklab(red: int, green: int, blue: int) -> tuple[float, float, float]:
    # The sRGB conversion matrices are from https://bottosson.github.io/posts/oklab/
    r, g, b = map(srgb_to_linear, (red, green, blue))
    l_cone = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b) ** (1 / 3)
    m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b) ** (1 / 3)
    s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b) ** (1 / 3)
    return (
        0.2104542553 * l_cone + 0.7936177850 * m - 0.0040720468 * s,
        1.9779984951 * l_cone - 2.4285922050 * m + 0.4505937099 * s,
        0.0259040371 * l_cone + 0.7827717662 * m - 0.8086757660 * s,
    )


def oklab_to_linear(lightness: float, a: float, b: float) -> tuple[float, float, float]:
    l_cone = (lightness + 0.3963377774 * a + 0.2158037573 * b) ** 3
    m = (lightness - 0.1055613458 * a - 0.0638541728 * b) ** 3
    s = (lightness - 0.0894841775 * a - 1.2914855480 * b) ** 3
    return (
        4.0767416621 * l_cone - 3.3077115913 * m + 0.2309699292 * s,
        -1.2684380046 * l_cone + 2.6097574011 * m - 0.3413193965 * s,
        -0.0041960863 * l_cone - 0.7034186147 * m + 1.7076147010 * s,
    )


def tonal_color(shade: int, hue: float, chroma: float) -> str:
    if shade == 0:
        return "#ffffff"
    if shade == 1000:
        return "#000000"

    lightness = 1 - shade / 1000
    angle = math.radians(hue)
    a, b = math.cos(angle), math.sin(angle)
    low, high = 0.0, chroma
    rgb = oklab_to_linear(lightness, 0, 0)

    # Reduce chroma within the sRGB gamut while preserving hue and lightness
    for _ in range(16):
        candidate = (low + high) / 2
        trial = oklab_to_linear(lightness, candidate * a, candidate * b)
        if all(0 <= channel <= 1 for channel in trial):
            low, rgb = candidate, trial
        else:
            high = candidate

    return "#" + "".join(f"{linear_to_srgb(channel):02x}" for channel in rgb)


def hue_distance(hue: float, other: float) -> float:
    return abs((hue - other + 180) % 360 - 180)


def hue_groups(image: Image.Image) -> list[HueGroup]:
    groups = [HueGroup() for _ in range(HUE_COUNT)]
    visible = False

    for (red, green, blue, alpha), count in Counter(image.getdata()).items():
        if alpha == 0:
            continue
        visible = True
        lightness, a, b = rgb_to_oklab(red, green, blue)
        if not 0.12 <= lightness <= 0.98 or math.hypot(a, b) < 0.025:
            continue

        hue = math.degrees(math.atan2(b, a)) % 360
        index = round(hue / HUE_STEP) % HUE_COUNT
        groups[index].add(count * alpha / 255, a, b)

    if not visible:
        raise ValueError("The image is fully transparent.")
    return groups


def related_accent(
    groups: list[HueGroup],
    primary: float,
    primary_area: float,
    used_hues: tuple[float, ...],
    fallback: float,
) -> tuple[float, float]:
    related = []
    for group in groups:
        if group.area < primary_area * 0.08:
            continue
        hue, chroma = group.color()
        if hue_distance(hue, primary) <= 65 and all(
            hue_distance(hue, used) >= 13 for used in used_hues
        ):
            related.append((group.area, hue, chroma))

    if not related:
        return (primary + fallback) % 360, 0.085

    _, hue, chroma = max(related)
    return hue, chroma


def palette_from_image(image: Image.Image) -> dict[str, str]:
    groups = hue_groups(image)

    # Nearby bins share area so a bright detail does not win on saturation
    centers = []
    for index, group in enumerate(groups):
        neighbors = (groups[(index - 1) % HUE_COUNT], groups[(index + 1) % HUE_COUNT])
        centers.append(
            HueGroup(
                area=group.area + sum(neighbor.area for neighbor in neighbors) * 0.5,
                a_total=group.a_total
                + sum(neighbor.a_total for neighbor in neighbors) * 0.5,
                b_total=group.b_total
                + sum(neighbor.b_total for neighbor in neighbors) * 0.5,
            )
        )

    main = max(centers, key=lambda group: group.area)
    if main.area:
        hue, chroma = main.color()
        secondary, secondary_chroma = related_accent(
            groups, hue, main.area, (hue,), -24
        )
        tertiary, tertiary_chroma = related_accent(
            groups, hue, main.area, (hue, secondary), 28
        )
        families = {
            "accent1": (hue, min(0.16, chroma * 1.2)),
            "accent2": (secondary, min(0.095, secondary_chroma * 0.75)),
            "accent3": (tertiary, min(0.13, tertiary_chroma)),
            "neutral1": (hue, min(0.015, chroma * 0.2)),
            "neutral2": (hue, min(0.032, chroma * 0.35)),
        }
    else:
        families = dict.fromkeys(
            ("accent1", "accent2", "accent3", "neutral1", "neutral2"), (0.0, 0.0)
        )

    return {
        f"system-{family}-{shade}": tonal_color(shade, hue, chroma)
        for family, (hue, chroma) in families.items()
        for shade in SHADES
    }


def update_css(path: Path, colors: dict[str, str]) -> None:
    original = path.read_bytes().decode("utf-8")
    seen: set[str] = set()

    def replace(match: re.Match[str]) -> str:
        name = match["name"]
        if name not in colors:
            return match[0]
        if name in seen:
            raise ValueError(f"Duplicate palette entry: --{name}.")
        seen.add(name)
        return f"{match['prefix']}{colors[name]}{match['suffix']}"

    updated = RAMP_DECLARATION.sub(replace, original)
    missing = colors.keys() - seen
    if missing:
        raise ValueError(f"palette.css is missing --{min(missing)} and may be incomplete.")
    if updated == original:
        return

    temporary_path = None
    try:
        with NamedTemporaryFile(
            dir=path.parent, prefix=".palette-", suffix=".tmp", delete=False
        ) as temporary:
            temporary_path = Path(temporary.name)
            temporary.write(updated.encode("utf-8"))
        temporary_path.replace(path)
    finally:
        if temporary_path is not None:
            temporary_path.unlink(missing_ok=True)


def main() -> int:
    folder = Path(__file__).resolve().parent
    try:
        source = find_image(folder)
        colors = palette_from_image(load_sample(source))
        update_css(folder / "palette.css", colors)
    except (OSError, ValueError, Image.DecompressionBombError) as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1

    print(f"Updated {len(colors)} shades in palette.css from {source.name}")
    print(
        f"Accent colors: {colors['system-accent1-500']}, "
        f"{colors['system-accent2-500']}, {colors['system-accent3-500']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
