#!/usr/bin/env python3
"""Генератор брендинг-ассетов VibeToon из приложенной пользователем иконки.

Источник: vibetoon-branding/source-icon.png (1024x1024 RGBA, иконка из чата).

Создаёт:
  vibetoon-branding/vibetoon.ico                  — 16/24/32/48/64/128/256
  vibetoon-branding/icons/vibetoon_icon_N.png     — PNG 16..1024
  vibetoon-branding/splash/vibetoon-splash-N.png  — сплэш для окна «О программе»
  resources/vibetoon-icon-256.png, -64.png        — рантайм-копии для UI и окна
  vibetoon-branding/theme-tokens.json / .md       — токены темы Graphite Blue

Запуск: python3 scripts/make-branding-assets.py
Нужен Pillow:  python3 -m pip install --user pillow
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
BRAND = ROOT / "vibetoon-branding"
RES = ROOT / "resources"

ICO_SIZES = [16, 24, 32, 48, 64, 128, 256]
PNG_SIZES = [16, 24, 32, 48, 64, 128, 256, 512, 1024]

# Графитово-синяя палитра VibeToon. Один источник правды для CMake-кода и docs.
THEME = {
    "name": "VibeToon Graphite Blue",
    "colors": {
        "background_canvas": "#14171B",
        "background_window": "#1A1E23",
        "background_panel": "#20252B",
        "background_panel_alt": "#262C33",
        "background_dock": "#1E2329",
        "background_input": "#171B20",
        "border": "#333B45",
        "border_strong": "#3F4956",
        "accent": "#4C7FB0",
        "accent_hover": "#5E93C6",
        "accent_active": "#3E6A94",
        "accent_dim": "#2C4E6E",
        "text": "#DCE2E8",
        "text_dim": "#93A0AE",
        "text_disabled": "#6B7581",
        "checker_light": "#2A3037",
        "checker_dark": "#232930",
        "onion_prev": "#B45A5A",
        "onion_next": "#5AB47A",
        "success": "#5FA97A",
        "warning": "#C89B4A",
        "danger": "#B45A5A",
    },
    "metrics": {"rounding": 5, "rounding_small": 4, "frame_border": 3, "border_thickness": 1},
}


def hex_to_rgb(value: str) -> tuple[int, int, int]:
    value = value.lstrip("#")
    return tuple(int(value[i : i + 2], 16) for i in (0, 2, 4))  # type: ignore[return-value]


def load_source() -> Image.Image:
    src = BRAND / "source-icon.png"
    if not src.exists():
        sys.exit(f"нет исходной иконки: {src}")
    img = Image.open(src).convert("RGBA")
    # Приводим к квадрату, не теряя поля иконки.
    side = min(img.size)
    left = (img.width - side) // 2
    top = (img.height - side) // 2
    return img.crop((left, top, left + side, top + side))


def resize(img: Image.Image, size: int) -> Image.Image:
    return img.resize((size, size), Image.LANCZOS)


def rounded(img: Image.Image, radius_ratio: float = 0.22) -> Image.Image:
    size = img.width
    radius = int(size * radius_ratio)
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size - 1, size - 1), radius=radius, fill=255)
    out = img.copy()
    out.putalpha(Image.composite(out.getchannel("A"), Image.new("L", (size, size), 0), mask))
    return out


def make_splash(base: Image.Image, size: int) -> Image.Image:
    canvas = Image.new("RGBA", (size, size), hex_to_rgb(THEME["colors"]["background_window"]) + (255,))
    glow = base.resize((int(size * 0.8), int(size * 0.8)), Image.LANCZOS).filter(ImageFilter.GaussianBlur(size // 24))
    canvas.alpha_composite(glow, ((size - glow.width) // 2, (size - glow.height) // 2))
    icon = resize(base, int(size * 0.62))
    canvas.alpha_composite(icon, ((size - icon.width) // 2, (size - icon.height) // 2))
    draw = ImageDraw.Draw(canvas)
    draw.rounded_rectangle(
        (0, 0, size - 1, size - 1),
        radius=int(size * 0.06),
        outline=hex_to_rgb(THEME["colors"]["border_strong"]) + (255,),
        width=max(1, size // 256),
    )
    return canvas


def main() -> None:
    source = load_source()
    (BRAND / "icons").mkdir(parents=True, exist_ok=True)
    (BRAND / "splash").mkdir(parents=True, exist_ok=True)
    RES.mkdir(parents=True, exist_ok=True)

    for size in PNG_SIZES:
        resize(source, size).save(BRAND / "icons" / f"vibetoon_icon_{size}.png", "PNG", optimize=True)

    ico_frames = [rounded(resize(source, size)) for size in ICO_SIZES]
    ico_frames[-1].save(
        BRAND / "vibetoon.ico",
        format="ICO",
        sizes=[(s, s) for s in ICO_SIZES],
        append_images=ico_frames[:-1],
    )

    for size in (512, 1024):
        make_splash(source, size).save(BRAND / "splash" / f"vibetoon-splash-{size}.png", "PNG", optimize=True)

    resize(source, 256).save(RES / "vibetoon-icon-256.png", "PNG", optimize=True)
    resize(source, 64).save(RES / "vibetoon-icon-64.png", "PNG", optimize=True)

    (BRAND / "theme-tokens.json").write_text(
        json.dumps(THEME, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )

    lines = [
        "# Тема VibeToon Graphite Blue",
        "",
        "Сгенерировано из `vibetoon-branding/theme-tokens.json` (`scripts/make-branding-assets.py`).",
        "Эти же значения применяются в `src/ui/VibeToonTheme.cpp`.",
        "",
        "| Токен | HEX | Назначение |",
        "|---|---|---|",
    ]
    usage = {
        "background_canvas": "фон вокруг холста",
        "background_window": "фон главного окна",
        "background_panel": "панели, доки, таймлайн",
        "background_panel_alt": "заголовки панелей, чередование строк",
        "background_dock": "фон док-пространства",
        "background_input": "поля ввода, слайдер-треки",
        "border": "тонкие границы элементов",
        "border_strong": "границы активных элементов, рамка кадра",
        "accent": "акцент: выделение, активные кнопки",
        "accent_hover": "акцент под курсором",
        "accent_active": "акцент в нажатом состоянии",
        "accent_dim": "подложка выделения в списках",
        "text": "основной текст",
        "text_dim": "второстепенный текст",
        "text_disabled": "неактивный текст",
        "checker_light": "шахматка под прозрачностью (светлая клетка)",
        "checker_dark": "шахматка под прозрачностью (тёмная клетка)",
        "onion_prev": "калька предыдущего кадра",
        "onion_next": "калька следующего кадра",
        "success": "успех",
        "warning": "предупреждение",
        "danger": "ошибка/удаление",
    }
    for key, value in THEME["colors"].items():
        lines.append(f"| `{key}` | `{value}` | {usage.get(key, '')} |")
    lines += [
        "",
        "## Метрики",
        "",
        *(f"- `{k}` = `{v}`" for k, v in THEME["metrics"].items()),
        "",
    ]
    (BRAND / "theme-tokens.md").write_text("\n".join(lines), encoding="utf-8")

    print("готово: ico, PNG-набор, сплэш, токены темы")


if __name__ == "__main__":
    main()
