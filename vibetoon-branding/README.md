# Брендинг VibeToon

Источник правды для иконок и цветов проекта. Всё в этом каталоге генерируется
скриптом `scripts/make-branding-assets.py` из `source-icon.png` — приложенной
пользователем иконки 1024×1024 (кисть на фоне розово-зелёного «смайла»).

## Иконки

| Файл | Что это |
|---|---|
| `source-icon.png` | исходник 1024×1024 RGBA, эталон |
| `vibetoon.ico` | Windows-иконка: 16, 24, 32, 48, 64, 128, 256 px |
| `icons/vibetoon_icon_{16,24,32,48,64,128,256,512,1024}.png` | PNG-набор |
| `splash/vibetoon-splash-{512,1024}.png` | сплэш для «О программе» |
| `../resources/vibetoon-icon-256.png` | иконка UI и окна приложения (грузится в рантайме) |
| `../resources/vibetoon-icon-64.png` | уменьшенная копия для компактных элементов |

Иконка попадает в: `.ico`-ресурс `VibeToon.exe` (`cmake/vibetoon.rc.in`),
иконку окна GLFW (`glfwSetWindowIcon`), диалог «О программе VibeToon».

Перегенерировать:

```bash
python3 -m pip install --user pillow
python3 scripts/make-branding-assets.py
```

## Тема Graphite Blue

- `theme-tokens.json` — машинночитаемые токены (HEX).
- `theme-tokens.md` — таблица токенов с назначением.
- `src/ui/VibeToonTheme.cpp` — те же значения, применённые к стилю Dear ImGui.

Ключевые цвета: графитовый фон холста `#14171B`, панели `#20252B`,
стальной синий акцент `#4C7FB0`, текст `#DCE2E8`, тонкие границы `#333B45`,
скругления 4–6 px.
