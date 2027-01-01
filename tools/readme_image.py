#!/usr/bin/env python3
"""Put the README's pictures together: ./gradlew testDebugUnitTest --tests '*ReadmeTest*', then this script. Needs Pillow."""
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
SCREENS = ROOT / "app/build/screens"
GAP, PHONE = 24, 920


def load(name):
    return Image.open(SCREENS / f"readme-{name}.png").convert("RGBA")


def fit(image, height):
    return image.resize((round(image.width * height / image.height), height), Image.LANCZOS)


def rounded(image, radius):
    big = Image.new("L", (image.width * 4, image.height * 4))
    ImageDraw.Draw(big).rounded_rectangle((0, 0, big.width - 1, big.height - 1), radius * 4, fill=255)
    image.putalpha(big.resize(image.size, Image.LANCZOS))
    return image


phones = [rounded(fit(load(n), PHONE), 36) for n in ("home", "captures", "rogue", "logs")]
width = sum(p.width for p in phones) + GAP * (len(phones) - 1)
full = load("full")
full = rounded(fit(full, 600), 36)
side = width - full.width - GAP
icon = rounded(load("icon").crop((180, 180, 900, 900)).resize((260, 260), Image.LANCZOS), 130)
widget = load("widget")
widget = rounded(fit(widget, round(side * widget.height / widget.width)), 48)

board = Image.new("RGBA", (width, PHONE + GAP + full.height))
x = 0
for p in phones:
    board.alpha_composite(p, (x, 0))
    x += p.width + GAP
top = PHONE + GAP
board.alpha_composite(full, (0, top))
left = full.width + GAP
rest = (full.height - icon.height - widget.height) // 3
board.alpha_composite(icon, (left + (side - icon.width) // 2, top + rest))
board.alpha_composite(widget, (left, top + 2 * rest + icon.height))
board.save(ROOT / "docs/images/screens.png", optimize=True)
