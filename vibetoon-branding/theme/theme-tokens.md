# VibeToon Graphite Blue — цветовые токены

Источник истины: `desktop/src/main/kotlin/com/vibetoon/desktop/theme/StudioTheme.kt`
(`StudioPalette`). Здесь те же значения в виде, пригодном для KDE/Qt-схемы и для ревью.

## Токены

| Токен | HEX | Где применяется |
|---|---|---|
| `window` | `#282828` | фон окна, шапка, корневой контейнер |
| `surface` | `#2B2B2B` | титлбар, поверхность стартового экрана |
| `panel` | `#313131` | панели, доки, меню-бар |
| `panelRaised` | `#383838` | поднятые панели, hover-фон, тултипы |
| `sunken` | `#1E1E1E` | «утопленные» списки: слои, таймлайн, поля ввода |
| `canvasBackdrop` | `#232323` | подложка под холст (нейтральный графит, не тонирует рисунок) |
| `border` | `#1A1A1A` | жёсткие разделители, рамки ячеек |
| `borderSoft` | `#3F3F3F` | деликатные рамки неактивных элементов |
| `divider` | `#202020` | хайрлайны между секциями |
| `accent` | `#4A6984` | стальной синий: слайдеры, выделение, фокус |
| `accentHover` | `#5A7C99` | hover акцента |
| `accentSoft` | `#3A5166` | приглушённый акцент, фоновые выделения |
| `accentCel` | `#6CB4C8` | активный cel/кадр в таймлайне, ссылки |
| `accentCelSoft` | `#3A545C` | заголовок выбранного трека, второстепенный акцент |
| `text` | `#DCDCDC` | основной текст |
| `textDim` | `#9A9A9A` | второстепенный текст, неактивные подписи |
| `textDisabled` | `#666666` | недоступные элементы |
| `textOnAccent` | `#F3F3F3` | текст на акцентном фоне |
| `checkerLight` | `#BFBFBF` | шахматка прозрачности, светлая клетка |
| `checkerDark` | `#969696` | шахматка прозрачности, тёмная клетка |
| `danger` | `#D06A6A` | ошибки, кнопка закрытия/hover |

## Соответствие KDE-схеме

`VibeToonGraphiteBlue.colors` (рядом) — это та же палитра в формате KDE/Qt color scheme:

| Секция KDE | Ключ | Токен |
|---|---|---|
| `Colors:Window` | `BackgroundNormal` / `BackgroundAlternate` | `window` / `surface` |
| `Colors:View` | `BackgroundNormal` / `BackgroundAlternate` | `sunken` / `canvasBackdrop` |
| `Colors:Button` | `BackgroundNormal` / `BackgroundAlternate` | `panel` / `surface` |
| `Colors:Tooltip` | `BackgroundAlternate` / `BackgroundNormal` | `panelRaised` / `panel` |
| `Colors:Selection` | `BackgroundNormal` / `BackgroundAlternate` | `accent` / `accentSoft` |
| `Colors:Selection` | `DecorationFocus` | `accentCel` |
| все секции | `DecorationFocus` / `DecorationHover` | `accent` / `accentHover` |
| все секции | `ForegroundNormal` / `ForegroundInactive` / `ForegroundActive` | `text` / `textDisabled` / `accentCel` |
| все секции | `ForegroundNegative` | `danger` |
| `WM` | `activeBackground` / `inactiveBackground` | `window` / `canvasBackdrop` |

Машиночитаемая версия — `theme-tokens.json` (включая карту соответствия).

## Как применить в Krita-ветке

```bash
# файл схемы кладётся рядом с остальными схемами Krita
cp vibetoon-branding/theme/VibeToonGraphiteBlue.colors krita/data/themes/

# и добавляется в установку (иначе схема не попадёт в пакет)
# krita/data/themes/CMakeLists.txt — в блок install(FILES ...):
#     VibeToonGraphiteBlue.colors

# тема по умолчанию при первом запуске: указать схему в дефолтном конфиге Krita
# (krita/data/kritarc / файл настроек приложения), ключ [General] ColorScheme=VibeToonGraphiteBlue
```

Проверка «в живом приложении» делается на Windows/линукс-сборке: открыть Settings → Configure →
Color Themes и убедиться, что `VibeToon Graphite Blue` есть в списке и выбрана по умолчанию.
