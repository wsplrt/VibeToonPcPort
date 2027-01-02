#!/usr/bin/env python3
"""Собирает одиночный self-contained HTML (wasm внутри base64).

Нужен, чтобы можно было запускать игру двойным кликом с диска: fetch()
по file:// заблокирован браузерами, а inline-base64 — нет.
"""
from __future__ import annotations

import base64
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent
WEB = HERE.parent / "web"
DIST = HERE.parent / "dist"


def main() -> int:
    index = (WEB / "index.html").read_text(encoding="utf-8")
    js = (WEB / "game.js").read_text(encoding="utf-8")
    wasm = (WEB / "megamesivo.wasm").read_bytes()
    b64 = base64.b64encode(wasm).decode("ascii")

    tag = '<script src="game.js"></script>'
    if tag not in index:
        print("bundle: в index.html нет тега game.js", file=sys.stderr)
        return 1

    inline = (
        f'<script>window.__MEGAMESIVO_WASM_B64="{b64}";</script>\n'
        f"<script>\n{js}\n</script>"
    )
    out = index.replace(tag, inline)
    DIST.mkdir(parents=True, exist_ok=True)
    target = DIST / "MEGAMESIVO.html"
    target.write_text(out, encoding="utf-8")
    print(f"bundle: {target} ({target.stat().st_size / 1024:.0f} KB, wasm {len(wasm) / 1024:.0f} KB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
