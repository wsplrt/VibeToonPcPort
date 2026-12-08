#!/usr/bin/env python3
"""Rebuild the VibeToon brand icon set from the 1024 px master.

The outputs are the exact file names Krita's branding directory expects, so the
Krita-based line can copy them over `krita/pics/branding/default/` unchanged.

Usage:
    pip install pillow
    python3 vibetoon-branding/tools/make_brand_icons.py \
        --master vibetoon-branding/icons/vibetoon_icon_1024.png
"""
from __future__ import annotations

import argparse
from pathlib import Path

from PIL import Image

KRITA_SIZES = (16, 22, 24, 32, 48, 64, 128, 256, 512, 1024)
ICO_SIZES = ((16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--master", default="vibetoon-branding/icons/vibetoon_icon_1024.png")
    parser.add_argument("--out", default="vibetoon-branding/icons")
    args = parser.parse_args()

    master_path = Path(args.master)
    out = Path(args.out)
    krita_dir = out / "krita-branding-default"
    krita_dir.mkdir(parents=True, exist_ok=True)

    master = Image.open(master_path).convert("RGBA")
    if master.size != (1024, 1024):
        master = master.resize((1024, 1024), Image.LANCZOS)

    for size in KRITA_SIZES:
        # Resample once from a larger source and use LANCZOS for every smaller size so the
        # glyph edges stay crisp; 1024 copies the master bit-for-bit.
        image = master if size == 1024 else master.resize((size, size), Image.LANCZOS)
        image.save(krita_dir / f"{size}-apps-vibetoon.png", "PNG", optimize=True)

    master.save(out / "vibetoon.ico", "ICO", sizes=ICO_SIZES)
    print(f"wrote {len(KRITA_SIZES)} PNGs into {krita_dir} and {out / 'vibetoon.ico'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
