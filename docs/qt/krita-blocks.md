# Прямой перенос Krita: блоки 1..N

Документ фиксирует **что именно и откуда скопировано** из официального репозитория Krita,
чем это подключено в наш Qt-каркас, какие сделаны отклонения и что запланировано дальше.
Лицензионная часть — `docs/qt/license-and-qt.md` (§7), уведомление — `THIRD_PARTY_NOTICES.txt`
(пункт 13).

## 0. Правила блока

Терминология: ниже «Блок N» — это **Krita-блок** (порция скопированного кода Krita), а не
«блок порта 1–6» из `docs/qt/readiness.md`.
Один «блок» = одна итерация работы:

1. **Копируем как есть.** Файлы Krita кладутся в `qt/krita/` с сохранением пути внутри дерева
   Krita (`libs/...`), SPDX-заголовки и copyright не правятся.
2. **Подключаем и заставляем работать.** Блок не считается сделанным, пока его код не собран
   и не покрыт тестом (`ctest` в workflow `Qt skeleton build`) — «лежит, но не используется»
   запрещено.
3. **Считаем отклонения.** Любая правка скопированного файла помечается в самом файле
   комментарием `[Блок N, наше отклонение от upstream]` и попадает в список ниже.
4. **Фиксируем лицензию.** Перечень файлов + версия upstream + наши заглушки идут в
   `THIRD_PARTY_NOTICES.txt`, правила — в `docs/qt/license-and-qt.md`.
5. **Останавливаемся.** После блока — отчёт и ожидание команды «дальше». Никакого
   переписывания скопированного кода на наш формат внутри того же блока.

Upstream для всех блоков: зеркало <https://github.com/KDE/krita> (официальный хостинг —
<https://invent.kde.org/graphics/krita>). Копии в Блоке 1 сняты с `master`
(`3e209ff68cdfbfda7826d52fdd0a02d711d628ce`, 2026-12-12).

## 1. Блок 1 — базовый слой Krita: спейсинг, тайминг, скорость штриха (раунд 24)

### Скопированные файлы (без изменений, кроме перечисленных отклонений)

| Файл в проекте | Upstream | SPDX | Зачем |
| --- | --- | --- | --- |
| `qt/krita/libs/global/kis_global.h` | `libs/global/kis_global.h` | GPL-2.0-or-later | базовые типы и хелперы Krita (`kisDistance`, `pow2`, `kisBoundFast`, …) — их использует измеритель скорости |
| `qt/krita/libs/global/kis_assert.h` | `libs/global/kis_assert.h` | GPL-2.0-or-later | `KIS_ASSERT*`/`KIS_SAFE_ASSERT_RECOVER*`: на них завязаны проверки внутри Krita-кода |
| `qt/krita/libs/global/kis_pointer_utils.h` | `libs/global/kis_pointer_utils.h` | GPL-2.0-or-later | `kis_global.h` подключает его в конце (`kis_dynamic_cast_2`, `kis_shared_ptr`): без файла слой не собирается |
| `qt/krita/libs/image/kis_spacing_information.h` | `libs/image/kis_spacing_information.h` | GPL-3.0-or-later | спейсинг оттисков в родном типе Krita (изотропный/анизотропный, поворот, отражение) |
| `qt/krita/libs/image/kis_timing_information.h` | `libs/image/kis_timing_information.h` | GPL-3.0-or-later | интервальный (airbrush) спейсинг и константа `LONG_TIME` |
| `qt/krita/libs/image/brushengine/KisStrokeSpeedMeasurer.h` | `libs/image/brushengine/KisStrokeSpeedMeasurer.h` | GPL-2.0-or-later | измерение скорости штриха (px/мс, окно сглаживания) |
| `qt/krita/libs/image/brushengine/KisStrokeSpeedMeasurer.cpp` | `libs/image/brushengine/KisStrokeSpeedMeasurer.cpp` | GPL-2.0-or-later | реализация измерителя |

### Наши файлы рядом (НЕ код Krita)

| Файл | Что это |
| --- | --- |
| `qt/krita/include/kritaglobal_export.h` | в Krita генерируется CMake; у нас пустой макрос экспорта |
| `qt/krita/include/kritaimage_export.h` | то же для `kritaimage` |
| `qt/krita/include/KoConfig.h` | минимальная замена сгенерированного `KoConfig.h.cmake` (`ENV64BIT`/`ENV32BIT`) |
| `qt/krita/glue/kis_assert_stub.cpp` | замена `libs/global/kis_assert.cpp`: там `QMessageBox` + `KLocalizedString` + `KisUsageLogger`, в Блоке 1 их нет |
| `qt/src/StrokeSpeed.{h,cpp}` | обёртка над `KisStrokeSpeedMeasurer`: часы (`QElapsedTimer`), признак «событие было», `begin/reset` |

### Отклонения от upstream (по файлам)

1. `kis_global.h` — добавлены `#include <QRectF>` и `#include <QSize>`: в Krita их даёт PCH
   `kritaglobal`, у нас PCH нет.
2. `kis_spacing_information.h` — добавлены `#include <QPointF>` и `#include <QVector2D>`
   (по той же причине — PCH `kritaimage`).
3. `kis_timing_information.h` — добавлен `#include <QtGlobal>` (тип `qreal`).
4. `KisStrokeSpeedMeasurer.h` — добавлен `#include <QVector>` (объявление `addSamples`).

Иных изменений нет: логика, порядок проверок, имена и семантика — как в Krita.

### Что теперь работает на коде Krita

* **Шаг оттисков.** `vt::dabSpacingForRadius()` (qt/src/StrokeSampler.cpp) больше не считает
  «свою» величину: он строит `KisSpacingInformation` и берёт шаг из него
  (`isIsotropic()`/`distanceSpacing()`/`scalarApprox()`). Наши правила (доля диаметра
  0.02..0.5, минимум 0.5 px, «шаг ≤ радиуса») остались как оболочка — но носитель значения
  теперь родной тип Krita, поэтому Блоки 2–3 смогут включить анизотропию и поворот без
  переделки интерфейса.
* **Скорость штриха.** `vt::StrokeSpeed` считает `current/average/max` **родным**
  `KisStrokeSpeedMeasurer` (окно 40 мс — как в Krita для кистей). Холст Qt
  (`CanvasHostWidget`) меряет скорость на каждом событии мыши и показывает её внизу:
  «Скорость штриха (Krita): 1.20 px/мс, средняя 0.90, максимум 3.40». Это реальный
  пользовательский результат блока, а не тестовая заглушка.
* **Тайминг.** `KisTimingInformation` подключён и проверен тестом; используется в Блоке 2
  (аэрограф/интервальный шаг), где появится `KisDistanceInformation`.

### Тесты

`qt/tests/krita_block1_test.cpp` → ctest `KritaLayer` (собирается вместе с остальными
Qt-тестами в workflow `Qt skeleton build`):

* `KisSpacingInformation`: изотропный/анизотропный шаг, `scalarApprox` = длина вектора,
  поворот, отражение координат, выключенный спейсинг;
* `KisTimingInformation`: `LONG_TIME` конечна и «больше любого штриха», интервал 250 мс;
* `KisStrokeSpeedMeasurer`: серия 0/10/20/40 мс → 1.0 / 1.5 / 2.0 px/мс, окно 40 мс,
  фиксация максимума, `addSamples`, `reset`, обратный ход времени;
* наша обёртка `StrokeSpeed` и неизменность чисел `dabSpacingForRadius`
  (0.01→0.5, 1→0.5, 5→1.0, 20→4.0, 60→12, 240→48) + инвариант «шаг ≤ радиуса».

## 2. План следующих блоков

Порядок выбран так, чтобы каждый блок был **собираемым и проверяемым** без библиотек
Krita (`kritaimage`, `pigment`, `kritaui`): сначала берём подсистемы, у которых зависимости —
только Qt и уже скопированный слой.

### Блок 2 — движок шага оттисков (`KisDistanceInformation`)

* `libs/image/kis_distance_information.{h,cpp}` — собственно «где ставить следующий оттиск»
  (`registerDab`, `nextDab`, `lastDab`, `distanceSinceLastDab`, `setSpacing`);
* `libs/image/brushengine/kis_paint_information.{h,cc}` — `KisPaintInformation`, который этот
  движок принимает;
* поддержка: `libs/global/kis_algebra_2d.{h,cpp}`, `libs/global/kis_dom_utils.{h,cpp}`,
  `libs/global/kis_debug.h`, `libs/image/kis_lod_transform.h`, `libs/global/kis_random_source.{h,cpp}`,
  `libs/image/brushengine/KisPerStrokeRandomSource.{h,cpp}`.
* Известные препятствия: `boost::optional`/`boost::operators` в `kis_distance_information.h`
  (нужен boost или наша замена — решение принимать отдельно, чтобы не менять upstream-код),
  `KisLodPreferences` из `kis_lod_transform_base.h`.
* Результат: нативный шаг Krita заменяет наши `dabsAlongSegment`/`dabSpacing` в Qt-слое,
  `KisTimingInformation` включает аэрограф.

### Блок 3 — пресет кисти и спейсинг из настроек (`KisSpacingOption`)

* `plugins/paintops/libpaintop/KisSpacingOptionData.{h,cpp}`, `KisSpacingOption.{h,cpp}`,
  `libs/image/brushengine/kis_paintop_utils.{h,cpp}`.
* Препятствия: `KoResource`, `KisPaintOpOption`, `KisPropertiesConfiguration` (XML-настройки).
  Возможно, сначала придётся копировать `libs/global/kis_properties_configuration`-подобный
  слой — это уточняется на входе в блок.

### Блок 4 — очередь штрихов (`KisStrokesQueue`)

* `libs/image/kis_strokes_queue.{h,cpp}`, `kis_strokes_queue_undo_result.h`,
  `libs/image/kis_stroke.{h,cpp}`, `kis_stroke_strategy.*`.
* Это нативный ответ на наши очереди из раундов 15–23 (`HistoryCommandQueue`,
  `DeferredActionQueue`): приоритеты, отмена, слияние штрихов.

### Блок 5 — ввод и горячие клавиши (`KisShortcutMatcher`)

* `libs/ui/input/kis_shortcut_matcher.{h,cpp}`, `libs/ui/input/kis_input_manager.cpp`.
* Сейчас `qt/src/ShortcutMatcher` — наша реализация тех же идей. Блок заменяет её родным
  кодом; препятствие — `KActionCollection`/`KoResourcePaths` из `kritaui`.

### Блок 6 — тайлы и пиксели (`kis_tile`, `kis_tiled_data_manager`)

* `libs/image/tiles3/kis_tile.{h,cc}`, `kis_tiled_data_manager.*`, `libs/pigment/**` (цвет).
* Самый тяжёлый блок (тянет `pigment`/`lcms2`), но именно он даёт «родной движок» холста:
  тайлы 64×64, копирование при отмене, ленивое выделение.

### Блок 7 — стабилизатор и кривые

* `libs/ui/tool/KisStabilizerDelayedPaintHelper.{h,cpp}`, кривые давления/скорости
  (`KisCurveOption`-семейство) — после Блока 2, где появляется скорость и `KisPaintInformation`.

### Блок 8 — Qt-холст и DXGI-вывод

* Возврат к нашей задаче: `CanvasHostWidget` получает swap chain (как `DesktopRenderHost`)
  и выводит тайлы Krita через `presentFrame`. Здесь же — `docs/qt/readiness.md`.

## 3. Границы лицензии

* Скопированные файлы Krita живут **только** в `qt/krita/` и собираются только в отдельный
  исполняемый файл `vibetoon-qt.exe` (Qt-порт). Kotlin/Compose-приложение (`desktop/`) и
  нативный рендерер (`app/src/main/cpp/`) этих файлов не включают и остаются под
  VibeToon Joint License 1.0.
* `vibetoon-qt.exe` распространяется под **GPL-3.0-or-later**; исходники — этот репозиторий,
  поэтому требование GPL о предоставлении исходников выполнено.
* При добавлении каждого следующего блока обновляются: этот документ (таблица файлов и
  отклонений), `THIRD_PARTY_NOTICES.txt` (пункт 13) и `docs/qt/license-and-qt.md` (§7).
