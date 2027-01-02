# VibeToonPcPort

Порт VibeToon для Windows с Compose Desktop и экспериментальной Qt/C++ оболочкой.

- **Основное приложение:** `compose/desktop/` (Compose) + JNI/D3D11 из `compose/app/src/main/cpp/`; корень Gradle-проекта и wrapper — в `compose/`.
- **Qt-оболочка:** самостоятельная экспериментальная сборка в `qt/`; она не заменяет
  portable-релиз. Сейчас поддерживает тайловые cels/onion skin, основные кистевые инструменты,
  собственный `.vtp` project round-trip и PNG sequence; PSD доступен только как flattened raster,
  GIF/MP4 требуют внешний `ffmpeg`. Подробные ограничения и лицензирование описаны в
  [`docs/qt/readiness.md`](docs/qt/readiness.md), Compose/Qt parity — в
  [`docs/qt/parity.md`](docs/qt/parity.md), сборка — в [`qt/README.md`](qt/README.md).
- **Мини-игра `МЕГА МЕСИЛОВО`:** трёхмерная мясорубка в стиле Megabonk на собственном
  движке на Rust (`game/`): процедурные 3D-меши, текстурный атлас, ступенчатая анимация,
  8 стволов, кровь/гибсы/декали и до 3000 врагов в кадре. Ядро собирается в `wasm32` без
  единой внешней крейты, хост — WebGL2 в браузере; подробности, скриншоты и обоснование
  стека (свой движок vs Godot+Rust) — в [`game/README.md`](game/README.md).
- **Проверки Qt:** CTest (в том числе Krita-блоки 1–11) выполняется job `Qt skeleton build`
  из `.github/workflows/qt-build.yml`; набор тестов и ручная Windows/GPU-матрица приведены
  в [`docs/qt/readiness.md`](docs/qt/readiness.md).

## Лицензии и атрибуция

Проектные компоненты сохраняют VibeToon Joint License 1.0 и авторство hochykvasik/wsplrt.
Скопированные исходники Krita находятся отдельно в `qt/krita/`, сохраняют upstream-заголовки
и лицензируются GPL-3.0-or-later; они не смешиваются с проектным кодом `compose/desktop/` и
`compose/app/src/main/cpp/`. Смотрите [`docs/qt/license-and-qt.md`](docs/qt/license-and-qt.md),
[`docs/qt/krita-blocks.md`](docs/qt/krita-blocks.md) и `THIRD_PARTY_NOTICES.txt`.

Код `qt/` не изменяет Блок 11 или его контракты: `KritaLayersUndoDxgi`,
`KritaStabilizerAndCurves` и остальные CTest должны оставаться зелёными.
