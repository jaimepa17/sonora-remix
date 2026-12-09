#!/usr/bin/env python3
"""Draws the Windows icon and tray bitmaps for Sonora Remix.

The upstream generator needs `rsvg-convert`; this fork only ships on Windows for now, so the
few files that platform reads are drawn directly with Pillow. The violet background and the
rose centre bar tell it apart from Sonora's white icon at a glance.
"""

from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "assets"

BACKGROUND = (76, 29, 149, 255)
BAR = (250, 250, 250, 255)
CENTRE = (251, 113, 133, 255)

# The bars of the Sonora mark in its 64-unit viewBox, as (x, y0, y1).
BARS = [
    (13.3333, 27.3333, 36.6667),
    (22.6667, 20.3333, 43.6667),
    (32.0, 13.3333, 50.6667),
    (41.3333, 20.3333, 43.6667),
    (50.6667, 27.3333, 36.6667),
]
STROKE = 4.0
RADIUS = 12.0
WINDOWS_SIZES = [16, 20, 24, 32, 40, 48, 64, 80, 96, 128, 256]
TRAY_SIZES = [18, 36]


def svg(rounded: bool) -> str:
    shape = (
        f'<rect width="64" height="64" rx="{RADIUS:g}" ry="{RADIUS:g}" fill="#4c1d95"/>'
        if rounded
        else '<rect width="64" height="64" fill="#4c1d95"/>'
    )
    bars = "\n".join(
        f'  <path d="M{x:g} {y0:g}V{y1:g}" stroke="{"#fb7185" if i == 2 else "#fafafa"}"'
        f' stroke-width="{STROKE:g}" stroke-linecap="round"/>'
        for i, (x, y0, y1) in enumerate(BARS)
    )
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64"'
        ' viewBox="0 0 64 64">\n'
        f"  {shape}\n{bars}\n</svg>\n"
    )


def draw(side: int, rounded: bool) -> Image.Image:
    """Draws at four times the requested size, then scales down for clean edges."""
    scale = 16
    canvas = 64 * scale
    image = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    if rounded:
        draw.rounded_rectangle(
            (0, 0, canvas - 1, canvas - 1),
            radius=RADIUS * scale,
            fill=BACKGROUND,
        )
    else:
        draw.rectangle((0, 0, canvas, canvas), fill=BACKGROUND)

    # A bar narrower than a pixel at the target size would vanish, so thin glyphs keep a floor.
    stroke = max(STROKE, 5.5 * 64 / side) * scale
    for i, (x, y0, y1) in enumerate(BARS):
        colour = CENTRE if i == 2 else BAR
        cx = x * scale
        draw.rounded_rectangle(
            (cx - stroke / 2, y0 * scale, cx + stroke / 2, y1 * scale),
            radius=stroke / 2,
            fill=colour,
        )
    return image.resize((side, side), Image.Resampling.LANCZOS)


def tray(side: int) -> Image.Image:
    scale = 16
    canvas = 64 * scale
    image = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    stroke = max(5.5 * 64 / side, STROKE) * scale
    for x, y0, y1 in BARS:
        cx = x * scale
        draw.rounded_rectangle(
            (cx - stroke / 2, y0 * scale, cx + stroke / 2, y1 * scale),
            radius=stroke / 2,
            fill=(0, 0, 0, 255),
        )
    return image.resize((side, side), Image.Resampling.LANCZOS)


def main():
    (ASSETS / "windows").mkdir(parents=True, exist_ok=True)
    (ASSETS / "tray").mkdir(parents=True, exist_ok=True)

    (ASSETS / "icon-remix.svg").write_text(svg(False), encoding="utf-8")
    (ASSETS / "windows" / "sonora.svg").write_text(svg(True), encoding="utf-8")

    large = draw(1024, True)
    large.save(
        ASSETS / "windows" / "sonora.ico",
        sizes=[(size, size) for size in WINDOWS_SIZES],
    )
    large.save(ASSETS / "windows" / "sonora-remix.png")

    for size in TRAY_SIZES:
        tray(size).save(ASSETS / "tray" / f"template-{size}.png")

    print(
        f"remix icons: 1 ico ({len(WINDOWS_SIZES)} sizes), 1 png,"
        f" {len(TRAY_SIZES)} tray png, 2 svg"
    )


if __name__ == "__main__":
    main()
