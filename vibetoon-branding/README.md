# vibetoon-branding

Единый источник брендинга VibeToon: иконки, цветовая схема, токены. Каталог нейтрален к коду и
переносится в Krita-линию целиком.

## Состав

```
icons/
├── vibetoon_icon_1024.png          # мастер-иконка 1024×1024 (источник всех размеров)
├── vibetoon.ico                    # многоразмерный Windows ICO: 16/24/32/48/64/128/256
├── vibetoon_icon_256.png           # текущая иконка desktop-оболочки (как есть)
├── desktop-app-icon.png / .ico     # пара, используемая desktop-приложением сейчас
└── krita-branding-default/         # файлы с именами, которых ждёт Krita
    ├── 16-apps-vibetoon.png … 1024-apps-vibetoon.png
```

`krita-branding-default/` копируется поверх `krita/pics/branding/default/` — имена уже совпадают
с шаблоном `NN-apps-krita.png`, поэтому достаточно заменить суффикс/файлы.

```
theme/
├── VibeToonGraphiteBlue.colors     # KDE/Qt color scheme (готова к krita/data/themes/)
├── theme-tokens.json               # машиночитаемые токены + карта соответствия KDE
└── theme-tokens.md                 # таблица «токен → HEX → где применяется»
tools/
└── make_brand_icons.py             # пересборка набора из мастера (Pillow, LANCZOS)
```

## Пересборка иконок

```bash
python3 -m venv /tmp/brandvenv && /tmp/brandvenv/bin/pip install pillow
/tmp/brandvenv/bin/python vibetoon-branding/tools/make_brand_icons.py \
    --master vibetoon-branding/icons/vibetoon_icon_1024.png
```

## Лицензия и товарные знаки

Иконки и палитра — часть VibeToon (GPL-3.0-or-later, см. `NOTICE.md`). Талисман Kiki и логотип
Krita в этих файлах не используются: это самостоятельные активы VibeToon.
