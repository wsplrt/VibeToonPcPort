# VibeToon (VibeToonPcPort)

VibeToon — свободный (GPL-3.0-or-later, **бесплатный**) редактор для 2D-анимации и цифровой
живописи с акцентом на удобный Windows-десктоп.

Репозиторий содержит две линии работ:

| Линия | Ветка | Что это |
|---|---|---|
| Самостоятельная реализация | `arena/aa9e41ff-vibetoonpcport` (текущая) | Kotlin/Compose-оболочка студии + C++/ANGLE-рендерер, без исходников Krita |
| На базе Krita | `feat/vibetoon-krita-base` (готовится) | VibeToon как производная работа на базе исходного кода Krita (KDE) |

## Документация

- `docs/windows/sprint9-ui-fixes.md` — правки интерфейса спринта 9 (титлбар, перетаскивание, HSV-пикер).
- `docs/windows/sprint8-cels.md` — целулоидные слои, onion-skin, таймлайн.
- `docs/krita/rebranding-plan.md` — карта Krita, полный ребрендинг и что остаётся идентификатором.
- `docs/krita/windows-build.md` — сборка под Windows: `tools/krita/build-windows.ps1` и GitHub Actions.
- `vibetoon-branding/README.md` — иконки и цветовая схема VibeToon Graphite Blue.

## Брендинг

- Иконки: `vibetoon-branding/icons/` (мастер 1024 px, `vibetoon.ico` 16–256, набор под Krita).
- Тема: `vibetoon-branding/theme/VibeToonGraphiteBlue.colors` + `theme-tokens.json`.

## Лицензия и атрибуция

Проект распространяется на условиях **GNU GPL v3 (или более поздней)** — см. `LICENSE`.
VibeToon является производной работой на базе Krita (© Krita Foundation, KDE e.V. и участники
Krita) после импорта её исходников; исходные лицензии и уведомления об авторских правах Krita/KDE
сохраняются без изменений.

Авторы VibeToon: **Владимир Мещеряков (wsplrt)**, **Квас (Kvas)**.

Полные условия, дополнительные условия по GPL v3 Section 7 и политика по товарным знакам
(«Krita» и талисман Kiki не используются в UI/брендинге) — в **`NOTICE.md`**.
