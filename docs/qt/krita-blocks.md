# Прямой перенос Krita: блоки 1..N

Документ фиксирует **что именно и откуда скопировано** из официального репозитория Krita,
чем это подключено в наш Qt-каркас, какие сделаны отклонения и что запланировано дальше.
Лицензионная часть — `docs/qt/license-and-qt.md` (§7), уведомление — `THIRD_PARTY_NOTICES.txt`
(пункты 13–17).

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

## 2. Блок 2 — движок шага оттисков: `KisDistanceInformation` + `paintLine` (раунд 25)

Это первый блок, который **не просто подключает типы**, а заставляет работать самую суть
рисования в Krita: «где поставить следующий оттиск». Движок получает точки, время и давление,
сам решает, когда ставить оттиск (изотропный и анизотропный спейсинг, накопленное расстояние,
интервальный тайминг), и возвращает готовые позиции.

### Скопированные файлы (без изменений, кроме перечисленных отклонений)

Upstream: `master`, коммит `3e209ff68cdfbfda7826d52fdd0a02d711d628ce` (тот же, что в Блоке 1).

| Файл в проекте | Upstream | SPDX | Зачем |
| --- | --- | --- | --- |
| `qt/krita/libs/image/kis_distance_information.h` | `libs/image/kis_distance_information.h` | GPL-2.0-or-later | состояние шага оттисков: последний оттиск, накопленное расстояние, скорость, `registerDab`/`nextDab` |
| `qt/krita/libs/image/kis_distance_information.cpp` | `libs/image/kis_distance_information.cpp` | GPL-2.0-or-later | расчёт следующей точки: изотропный/анизотропный спейсинг, `getNextPointPosition`, `calculateTiming` |
| `qt/krita/libs/image/brushengine/kis_paint_information.h` | `libs/image/brushengine/kis_paint_information.h` | GPL-2.0-or-later | `KisPaintInformation`: позиция + давление + время + наклон + поворот + скорость + направление рисования |
| `qt/krita/libs/image/brushengine/kis_paint_information.cc` | `libs/image/brushengine/kis_paint_information.cc` | GPL-2.0-or-later | реализация, включая `mix()` — интерполяцию между двумя точками штриха |
| `qt/krita/libs/image/brushengine/kis_paintop_utils.h` | `libs/image/brushengine/kis_paintop_utils.h` | GPL-2.0-or-later | шаблон `KisPaintOpUtils::paintLine()` — родной цикл «чертить отрезок оттисками» |
| `qt/krita/libs/image/brushengine/kis_paintop.h` | `libs/image/brushengine/kis_paintop.h` | GPL-2.0-or-later | объявление `KisPaintOp`, который ждёт `paintLine()` (копия вхолостую — см. отклонения) |
| `qt/krita/libs/image/brushengine/KisPerStrokeRandomSource.h` | `libs/image/brushengine/KisPerStrokeRandomSource.h` | GPL-2.0-or-later | генератор «случайности кисти» на штрих: от него зависит `KisDistanceInformation` (jitter) |
| `qt/krita/libs/image/brushengine/KisPerStrokeRandomSource.cpp` | `libs/image/brushengine/KisPerStrokeRandomSource.cpp` | GPL-2.0-or-later | реализация на `boost::random` |
| `qt/krita/libs/global/kis_algebra_2d.h` | `libs/global/kis_algebra_2d.h` | GPL-2.0-or-later | геометрия, которой считает движок (углы, пересечения, нормализация) |
| `qt/krita/libs/global/kis_algebra_2d.cpp` | `libs/global/kis_algebra_2d.cpp` | GPL-2.0-or-later | реализация + подгонка кривых (Eigen, `boost::accumulators`) |
| `qt/krita/libs/global/KisBezierUtils.h` | `libs/global/KisBezierUtils.h` | GPL-2.0-or-later | работа с кривыми Безье (сглаживание штриха) |
| `qt/krita/libs/global/KisBezierUtils.cpp` | `libs/global/KisBezierUtils.cpp` | GPL-2.0-or-later | реализация на Eigen |
| `qt/krita/libs/global/KisBezierPatch.h` | `libs/global/KisBezierPatch.h` | GPL-2.0-or-later | заплатка Безье (нужна `KisBezierUtils.cpp`) |
| `qt/krita/libs/global/KisBezierPatch.cpp` | `libs/global/KisBezierPatch.cpp` | GPL-2.0-or-later | реализация |
| `qt/krita/libs/global/kis_dom_utils.h` | `libs/global/kis_dom_utils.h` | GPL-2.0-or-later | чтение/запись геометрии в XML (сериализация состояния штриха) |
| `qt/krita/libs/global/kis_dom_utils.cpp` | `libs/global/kis_dom_utils.cpp` | GPL-2.0-or-later | реализация (QtXml) |
| `qt/krita/libs/global/kis_debug.h` | `libs/global/kis_debug.h` | GPL-2.0-or-later | категории логирования `KIS_*_LOG` внутри скопированного кода |
| `qt/krita/libs/global/kis_debug.cpp` | `libs/global/kis_debug.cpp` | GPL-2.0-or-later | реализация категорий |
| `qt/krita/libs/global/kis_random_source.h` | `libs/global/kis_random_source.h` | GPL-2.0-or-later | базовый генератор случайных чисел кисти |
| `qt/krita/libs/global/kis_random_source.cpp` | `libs/global/kis_random_source.cpp` | GPL-2.0-or-later | реализация на `boost::random` |
| `qt/krita/libs/global/kis_shared.h` | `libs/global/kis_shared.h` | GPL-2.0-or-later | `KisShared`: счётчик ссылок, который используют типы движка |
| `qt/krita/libs/global/kis_shared.cpp` | `libs/global/kis_shared.cpp` | GPL-2.0-or-later | реализация `KisShared`/`KisWeakSharedPtr` (счётчик слабых ссылок): без неё редактор не линкуется — символы нужны `KisRandomSource` |
| `qt/krita/libs/global/kis_shared_ptr.h` | `libs/global/kis_shared_ptr.h` | GPL-2.0-or-later | `KisSharedPtr`/`KisWeakSharedPtr` |
| `qt/krita/libs/global/kis_pinned_shared_ptr.h` | `libs/global/kis_pinned_shared_ptr.h` | GPL-2.0-or-later | `KisPinnedSharedPtr` (подключает `kis_types.h`) |
| `qt/krita/libs/image/kis_restricted_shared_ptr.h` | `libs/image/kis_restricted_shared_ptr.h` | GPL-2.0-or-later | `KisRestrictedSharedPtr` (тоже из `kis_types.h`) |
| `qt/krita/libs/image/kis_types.h` | `libs/image/kis_types.h` | GPL-2.0-or-later | прямые объявления типов движка (без `pigment`) |
| `qt/krita/libs/global/kis_lod_transform_base.h` | `libs/global/kis_lod_transform_base.h` | GPL-2.0-or-later | база LOD-масштаба (используется в `kis_paint_information`) |
| `qt/krita/libs/image/kis_lod_transform.h` | `libs/image/kis_lod_transform.h` | GPL-2.0-or-later | LOD-масштаб уровня изображения |
| `qt/krita/libs/global/kis_memory_leak_tracker.h` | `libs/global/kis_memory_leak_tracker.h` | **LGPL-2.1-or-later** | трекер утечек (единственный файл блока под LGPL) |
| `qt/krita/libs/global/krita_container_utils.h` | `libs/global/krita_container_utils.h` | GPL-2.0-or-later | утилиты контейнеров (`KIS_DECLARE_...`), нужны `KisBezierPatch` |
| `qt/krita/libs/global/KisPortingUtils.h` | `libs/global/KisPortingUtils.h` | GPL-2.0-or-later | DPI/QScreen-хелперы (подключает `kis_dom_utils.h`) |

Всего 31 файл: 30 под GPL-2.0-or-later и один (`kis_memory_leak_tracker.h`) под
LGPL-2.1-or-later; плюс два файла Блока 1 под GPL-3.0-or-later (`kis_spacing_information.h`,
`kis_timing_information.h`), которые блок использует.

### Наши файлы рядом (НЕ код Krita)

| Файл | Что это |
| --- | --- |
| `qt/krita/include/config-debug.h` | замена сгенерированного `config-debug.h`: `HAVE_BACKTRACE 0` (нет `execinfo.h`/`cxxabi.h` в MSVC) |
| `qt/krita/include/config-gsl.h` | замена сгенерированного `config-gsl.h`: GSL выключен (ветка подгонки на Eigen); в Krita этот макрос определяет CMake при найденной GNU Scientific Library |
| `qt/krita/include/config-memory-leak-tracker.h` | замена сгенерированного заголовка: трекер утечек выключен |
| `qt/krita/include/klocalizedstring.h` | замена KDE `KLocalizedString`: `i18n`/`i18nc` возвращают формат Krita и подставляют аргументы через `QString::arg` (без переводов KDE) |
| `qt/src/StrokeStepper.{h,cpp}` | наш слой: `vt::KritaDabSink` (приёмник оттисков) и `vt::StrokeStepper` (обёртка над `KisPaintOpUtils::paintLine()`) |

### Как это работает

```
мышь (CanvasHostWidget)
   └─ vt::StrokeStepper::begin/stepTo(pos, timeMs, pressure)
        └─ KisPaintInformation  ← позиция, давление, время, скорость, угол
             └─ KisPaintOpUtils::paintLine(sink, prev, next, distanceInfo, false, 0)
                  └─ KisDistanceInformation::getNextPointPosition()  ← родной шаг Krita
                       └─ vt::KritaDabSink::paintAt(pi) → оттиск (позиция, давление, время)
```

`StrokeStepper` не содержит своей математики шага: он только упаковывает события Qt в
`KisPaintInformation` и передаёт их родному `paintLine()`. Оттиски складываются в
`QVector<vt::KritaDab>` и рисуются на холсте `CanvasHostWidget`; число оттисков видно в
строке состояния.

### Отклонения от upstream

1. `kis_paintop.h` скопирован, хотя в нашей сборке не используется напрямую: единственное
   включение — в `kis_paint_information.cc` (в Krita там объявлен `KisPaintOp`). Оставлен как
   есть, чтобы не править upstream-файл.
2. `KisBezierUtils.cpp` — **единственная правка кода**, помечена в файле
   `[Блок 2, наше отклонение от upstream]`: три шаблона-помощника (`my_f`, `my_fdf`, `my_df`)
   в upstream не обёрнуты в `#ifdef HAVE_GSL`, хотя используют типы `gsl_vector` из
   `<gsl/gsl_multimin.h>`, который подключается только под `HAVE_GSL`. Без GSL файл не
   собирается **и в самом Krita**. Мы закрыли эти шаблоны тем же макросом (вызываются они
   исключительно из GSL-ветки), тела функций не менялись; без GSL работает ветка на Eigen.
3. Правок в логике, именах и поведении скопированных файлов больше **нет**. Остальные отличия
   окружения вынесены в наши заглушки (`config-*.h`, `klocalizedstring.h`) — это ровно те
   файлы, которые в Krita генерирует CMake или предоставляют KDE Frameworks.

### Тест (`ctest -R KritaStrokeEngine`)

`qt/tests/krita_block2_test.cpp` (в CI: `ctest` — 5/5, четыре прежних теста плюс
`KritaStrokeEngine`):

* `KisPaintInformation`: позиция/давление/`mix`/XML round-trip;
* `KisDistanceInformation`: `getSpacingInterval`, `isStarted`, `hasLastPaintInformation`,
  регистрация оттисков через `getNextPointPosition` (35 px при шаге 10 → 3 шага);
* `StrokeStepper`: прямая 200 px при шаге 10 → 19–22 оттиска, зазор ≤ шаг + 0.5 px,
  монотонность по x, y ≈ 0;
* ломаная 200 px при шаге 8 — оттиски продолжаются между сегментами без разрыва;
* малый шаг 2 px на 100 px → 49–53 оттиска; шаг 0 не зацикливает цикл (подменяется на 0.5);
* интервальный тайминг (`KisTimingInformation`, 20 мс) при неподвижном пере.

### Подводные камни движка (найдены при сборке и тестах)

1. **`registerPaintedDab()` перезаписывает спейсинг и тайминг.** Значение, которое paintop вернул
   из `paintAt()`/`updateTimingImpl()`, движок записывает как текущее. Если приёмник вернёт
   «выключенный» `KisTimingInformation()`, аэрозольные (по времени) оттиски исчезают после
   первого же оттиска. Наш `KritaDabSink` поэтому всегда возвращает тот интервал, что задан
   в конструкторе.
2. **`getSpacingInterval()` — не шаг оттисков.** Это интервал, через который paintop
   пересчитывает спейсинг (пришёл из конструктора `KisDistanceInformation`); сам шаг лежит
   в `currentSpacing().distanceSpacing()`.
3. **Без GSL `KisBezierUtils.cpp` не собирается и в самом Krita** — см. отклонение 2 выше.
4. **`paintAt()` не константный** (блокирует угол рисования), поэтому стартовая точка штриха
   в тестах должна быть неконстантной.
5. **Линковка требует `kis_shared.cpp`:** конструктор/деструктор `KisShared` объявлены в
   заголовке, а определены в .cpp — без него MSVC даёт LNK2019 при копировании
   `KisRandomSource`.

### Внешние зависимости блока

* **boost** (`boost-utility` → `boost/operators.hpp`, `boost-optional`, `boost-random`,
  `boost-accumulators`) — те же библиотеки, что нужны самому Krita;
* **Eigen3** — подгонка кривых в `kis_algebra_2d.cpp`/`KisBezierUtils.cpp`.

Ставятся через vcpkg в workflow `Qt skeleton build` (робот сам бутстрапит/использует
`vcpkg`, ставит пакеты из временного каталога и передаёт `CMAKE_TOOLCHAIN_FILE`). Локально
достаточно любого способа дать CMake эти заголовки: `find_path` для boost и
`find_package(Eigen3 CONFIG)` (или каталог `.../eigen3`) для Eigen; при отсутствии —
понятная ошибка конфигурации.

## 3. Блок 3 — спейсинг и аэрозоль из настроек кисти (раунд 26)

Задача блока: шаг оттисков перестаёт быть константой в коде и становится результатом
настроек кисти, посчитанным **родной математикой Krita**.

### Скопированные файлы (без изменений, кроме перечисленных отклонений)

Upstream: `master`, коммит `3e209ff68cdfbfda7826d52fdd0a02d711d628ce`.

| Файл в проекте | Upstream | SPDX | Зачем |
| --- | --- | --- | --- |
| `qt/krita/libs/image/brushengine/kis_paintop_utils.cpp` | `libs/image/brushengine/kis_paintop_utils.cpp` | GPL-2.0-or-later | `effectiveSpacing()` (шаг по размеру оттиска и доле шага: изотропно/анизотропно, авто-спейсинг, поворот и отражение осей, `extraScale`) и `effectiveTiming()` (аэрозольный интервал) |

Заголовок `kis_paintop_utils.h` (в нём `calcAutoSpacing()`, `paintFan()`, `paintLine()`) уже
скопирован в Блоке 2 — здесь он используется как есть.

### Отклонения от upstream

1. **`kis_paintop_utils.cpp`: удалены `splitAndFilterDabRect()` и `splitDabsIntoRects()`**, помечено
   в файле `[Блок 3, наше отклонение от upstream]`. Эти функции режут оттиски на патчи для
   тайлового рендера и требуют `KritaUtils` (`krita_utils.cpp` → pigment/`KoColorSpaceRegistry`)
   и `KisRenderedDab` (тайлы). Это Блок 6 — вместе с ним функции вернутся как есть.
   Соответственно убраны include `"krita_utils.h"` и `<KisRenderedDab.h>`.
2. `effectiveSpacing()` и `effectiveTiming()` перенесены **без единой правки**.

### Наши файлы рядом (НЕ код Krita)

| Файл | Что это |
| --- | --- |
| `qt/src/BrushPreset.{h,cpp}` | настройки кисти в терминах Krita (`Spacing/Value`, `Spacing/Isotropic`, `PaintOpSettings/updateSpacingBetweenDabs`, авто-спейсинг, аэрозоль, связь размера с давлением) + вызовы родных `effectiveSpacing()`/`effectiveTiming()` + XML-пресет (`.vtbrush`) |
| `qt/src/BrushSettingsPanel.{h,cpp}` | панель настроек над холстом: размер, шаг в %, изотропность, авто-спейсинг, аэрозоль и его интервал, связь размера с давлением, сохранение/загрузка пресета |
| `qt/src/StrokeStepper.{h,cpp}` | обновлён: шаг и тайминг берутся из пресета, `applyPreset()` работает посреди штриха |

### Почему `KisSpacingOption` не скопирован целиком

`KisSpacingOption` — наследник `KisCurveOption` (кривые давления/скорости) — в свою очередь
наследник `KisPaintOpOption` (`libs/ui`, виджеты, `KoResourcePaths`), а `KisSpacingOptionData`
тянет `KisCurveOptionData` → `KisSensorData`/`KisDynamicSensor` и `KisPaintopSettings`
(pigment). Проверенное include-замыкание — **76–80 файлов с `KoColorSpaceRegistry`, `KoColor`
и `kis_paintop_option.h`**, то есть Блоки 6 (`pigment`) и 7 (кривые) по нашему же плану.
Поэтому в этом блоке взята **семантика** этих классов:

* поля и их смысл — из `KisSpacingOptionData` (`Spacing/Isotropic`, `SPACING_USE_UPDATES` =
  `PaintOpSettings/updateSpacingBetweenDabs`) и `KisSpacingOption` (`apply()`,
  `isotropicSpacing()`, `usingSpacingUpdates()`);
* расчёт шага — родной `KisPaintOpUtils::effectiveSpacing()`, то есть ровно та же арифметика,
  что у настоящего paintop;
* изображение давления на шаг повторяет Krita: в `KisPaintOpPluginUtils::effectiveSpacing()`
  значение кривой спейсинга уходит в `extraScale`, а шаг считается от размера оттиска —
  у нас размер оттиска меняется давлением (кривая размера появится в Блоке 7).

При переносе `KisSpacingOption`/`KisPaintOpOption` (Блоки 6–7) `vt::BrushPreset` станет тонкой
обёрткой над ними; поля уже названы так же, чтобы миграция была механической.

### Как это работает

```
BrushSettingsPanel (размер, шаг %, изотропность, авто, аэрозоль)
   └─ vt::BrushPreset  ──effectiveSpacing()/effectiveTiming()──►  KisSpacingInformation
        │                                                         KisTimingInformation
        └─ vt::StrokeStepper::applyPreset()
             ├─ KisDistanceInformation::updateSpacing()/updateTiming()
             └─ KisPaintOpUtils::paintLine()
                  └─ KritaDabSink::paintAt()      → KisSpacingInformation для оттиска
                     KritaDabSink::updateTimingImpl() → KisTimingInformation для оттиска
```

Ключевое отличие от Блока 2: `KritaDabSink` больше не возвращает «выключенный» тайминг, поэтому
`registerPaintedDab()` не затирает аэрозольный интервал (это была настоящая ошибка Блока 2 — теперь
на неё есть отдельная проверка в тесте).

### Подводные камни спейсинга (найдены при переносе)

1. **Кривая спейсинга умножает шаг, а не размер оттиска.** В
   `KisPaintOpPluginUtils::effectiveSpacing()` значение `KisSpacingOption::apply(pi)` уходит
   в `extraScale`, а размер оттиска берётся из опции размера. У нас роль опции размера играет
   давление (`pressureControlsSize`), `extraScale` пока 1.0 — когда появятся кривые (Блок 7),
   сюда встанет настоящий `KisSpacingOption`.
2. **`distanceSpacingEnabled = false` без аэрозоля оттисков не даёт вообще.** Так ведёт себя
   `KisDistanceInformation::getNextPointPosition()`: и расстояние, и время возвращают -1.
   В Krita эта галочка — часть опций аэрографа (`ignoreSpacing`), поэтому выключается только
   вместе с включённым аэрозолем; в тесте проверена именно эта комбинация.
3. **Авто-спейсинг игнорирует `Spacing/Value`.** `calcAutoSpacing()` берёт `sqrt(размер)`
   (для размера ≥ 1) с коэффициентом; доля шага из пресета при этом не применяется.
4. **Изотропность сбрасывает поворот эллипса** (`rotation = 0`, `axesFlipped = false`) и
   опирается на большую ось оттиска — это делает сам `effectiveSpacing()`.

### Тест (`ctest -R KritaBrushSpacing`)

`qt/tests/krita_block3_test.cpp`:

* родной `effectiveSpacing()`: изотропно (20 px × 10 % = 2 px, большая ось для 40×10),
  анизотропно (20×10 × 20 % → 4×2, поворот и отражение сохраняются), `extraScale`,
  выключенный distance-spacing, авто-спейсинг (`sqrt(36) = 6`, коэффициент, игнор `Spacing/Value`);
* родной `effectiveTiming()`: выключен → `LONG_TIME`, интервал из настроек, `rateExtraScale`,
  нулевой `rateExtraScale` → оттиски по времени не идут;
* `vt::BrushPreset`: размер → шаг (20 px → 2 px, 40 px → 4 px), доля шага, анизотропия,
  давление (100 px при 0 давления → 30 px и шаг 3 px), давление не влияет при выключенной связи,
  аэрозоль из настроек, авто-спейсинг, XML round-trip и отказ от чужого/битого XML;
* движок: 100 px при шаге 2 px → ~50 оттисков, при шаге 8 px → ~13; зазор не больше шага;
  смена пресета посреди штриха; живучесть `KisTimingInformation` после серии оттисков
  (регрессия Блока 2); `ignoreSpacing` аэрографа (шаг по расстоянию выключен — ~6 оттисков
  по времени вместо 50 по расстоянию); анизотропный штрих (по X реже, чем по Y).

### Что осталось за блоком

* `KisSpacingOption`/`KisSpacingOptionData`/`KisPaintOpOption`, кривые (давление, скорость,
  наклон) — Блоки 6–7;
* `KisAirbrushOptionData`/`KisRateOption` (аэрозоль как объект настроек) — там же;
* полная совместимость с `.kpp`-пресетами Krita: сейчас читается наш `.vtbrush` (имена полей
  совпадают по смыслу с Krita), сам `.kpp` приходит вместе с `KisPaintOpPreset` в Блоках 4–6.

## 4. Блок 4 — очередь штрихов: типы штриха Krita + наш `vt::StrokeQueue` (раунд 27)

### Замыкание: что измерено и что из него взято

Сначала — измерение, а не копирование. Обход `#include` по дереву `KDE/krita` (`master`,
`3e209ff68cdfbfda7826d52fdd0a02d711d628ce`) показал:

* `libs/image/kis_strokes_queue.{h,cpp}` — **92 файла** замыкания, из них **38** в
  `libs/pigment/**`, плюс `kis_paint_device.h`, `kis_node.h`, `kis_layer.h`, `psd.h`,
  `kis_update_scheduler.h`, `kis_abstract_projection_plane.h` и — главное — `kis_updater_context.h`
  (уже сам по себе 78 файлов: пул потоков обновления, `processQueue()`/`addStrokeJob()`).
* Слой самого штриха (`KisStroke`, `KisStrokeJob`, `KisStrokeJobData`, `KisStrokeStrategy`,
  `KisLodPreferences`, `KisStrokesQueueMutatedJobInterface`, `UndoResult`) — **лёгкий**: только Qt,
  `kis_assert.h`/`kis_debug.h`/`kis_types.h` и `KUndo2MagicString`.

Поэтому Блок 4 — это «типы штриха как есть + наша очередь с той же семантикой API», а
`KisStrokesQueue` и `KisUpdaterContext` целиком остаются Блоку 6 (вместе с тайлами).

### Скопированные файлы (без изменений, кроме перечисленных отклонений)

| файл Krita | SPDX | внутренних файлов в замыкании | зачем |
| --- | --- | --- | --- |
| `libs/image/kis_runnable.h` | GPL-2.0-or-later | 0 | `KisRunnable` — база джоба |
| `libs/image/kis_runnable_with_debug_name.h` | GPL-2.0-or-later | 1 | имя джоба для отладки |
| `libs/image/kis_stroke_job_strategy.h` | GPL-2.0-or-later | 0 | `KisStrokeJobData` (`Sequentiality`, `Exclusivity`, `isCancellable`), `KisStrokeJobStrategy` |
| `libs/image/kis_stroke_job_strategy.cpp` | GPL-2.0-or-later | — | реализация `KisStrokeJobData` |
| `libs/image/kis_stroke_job.h` | GPL-2.0-or-later | 3 | `KisStrokeJob` — владеет данными джоба, `run()` |
| `libs/image/kis_stroke_strategy.h` | GPL-2.0-or-later | 9 | `KisStrokeStrategy`: фабрики init/dab/finish/cancel, флаги, `addMutatedJob()` |
| `libs/image/kis_stroke_strategy.cpp` | GPL-2.0-or-later | — | флаги по умолчанию, интерфейс подзадач |
| `libs/image/kis_stroke.h` | GPL-2.0-or-later | 11 | `KisStroke`: очередь джобов, `popOneJob()`, `endStroke()`, `cancelStroke()`, `canCancel()` |
| `libs/image/kis_stroke.cpp` | GPL-2.0-or-later | — | логика отмены (4 состояния штриха) — скопирована без правок |
| `libs/image/KisLodPreferences.h` | **нет строки SPDX** (см. отклонения) | 1 | предпочтения LOD для API очереди |
| `libs/image/KisStrokesQueueMutatedJobInterface.h` | GPL-2.0-or-later | 8 | интерфейс подзадач (`addMutatedJobs`, `lodPreferences`) |
| `libs/image/KisStrokesQueueMutatedJobInterface.cpp` | GPL-2.0-or-later | — | виртуальный деструктор |
| `libs/image/kis_strokes_queue_undo_result.h` | GPL-2.0-or-later | 0 | `UndoResult{UNDO_FAIL, UNDO_OK, UNDO_WAIT}` |
| `libs/command/kundo2magicstring.h` | **LGPL-2.0-or-later** | 0 (+ `klocalizedstring.h`, `boost/operators.hpp`) | имя штриха/команды для будущей истории правок |
| `libs/command/kundo2magicstring.cpp` | LGPL-2.0-or-later | — | реализация |

Наши заголовки-заглушки, которых в Krita нет (генерируются CMake):

* `qt/krita/include/kritacommand_export.h` — пустой `KRITACOMMAND_EXPORT` (нет DLL-границ);
  нужен `kundo2magicstring.h`.
* `qt/krita/include/klocalizedstring.h` — расширен: добавлены `i18np()`/`i18ncp()` (их использует
  `kundo2magicstring.h` для текстов с числом). Переводов по-прежнему нет: форма выбирается по
  первому аргументу (1 → единственное число), каталогов `.mo` в проекте нет.

### Наши файлы рядом (НЕ код Krita)

| файл | что делает |
| --- | --- |
| `qt/src/StrokeQueue.{h,cpp}` | `vt::StrokeQueue` — повторяет **семантику** `KisStrokesQueue`: `startStroke`/`addJob`/`endStroke`/`cancelStroke`/`tryCancelCurrentStrokeAsync`/`tryUndoLastStrokeAsync`/`processQueue`/`isEmpty`/`isIdle`/`sizeMetric`/`currentStrokeName`/`needsExclusiveAccess`/`addMutatedJobs` |
| `qt/src/PaintStrokeStrategy.{h,cpp}` | `vt::PaintStrokeStrategy` — рисующий штрих: init/dab/finish/cancel-джобы, которые двигают `vt::StrokeStepper`; `PaintStrokeJobData` (наши данные джоба) и `PaintStrokeResult` (итог штриха) |
| `qt/src/CanvasHostWidget.{h,cpp}` | жест пера теперь идёт через очередь: press → `startStroke()`, move → `addJob()`, release → `endStroke()`, Esc → `cancelStroke()` |
| `qt/src/MainWindow.{h,cpp}` | Esc и пункт «Отменить текущий штрих» в меню «Правка» (страховка, когда фокус не на холсте) |
| `qt/tests/krita_block4_test.cpp` | тест `ctest -R KritaStrokesQueue` (13 групп проверок) |

### Отклонения от upstream (по файлам)

1. **`kis_stroke_strategy.cpp`** — убран `#include <KoCompositeOpRegistry.h>`: он тянет `pigment`
   (Блок 6), а символов из него в файле нет. Помечено в файле как
   `[Блок 4, наше отклонение от upstream]`.
2. **`KisLodPreferences.h`** — в upstream у файла **нет строки SPDX**. Файл входит в `libs/image`,
   который распространяется под GPL-2.0-or-later (в подавляющем большинстве файлов каталога
   заголовок именно такой). Добавлен комментарий с этой констатацией; сам код не менялся.
3. **`kis_strokes_queue.{h,cpp}` не копировались.** Причина — замыкание 92 файла (см. выше).
   Вместо них `vt::StrokeQueue` с теми же именами и смыслом методов. Отдельно оговорено ниже,
   что именно из поведения `KisStrokesQueue` воспроизведено, а что нет.
4. **`kundo2magicstring` требует `klocalizedstring.h`** (ki18n) — у нас заглушка, расширенная
   `i18np()`/`i18ncp()`; `boost/operators.hpp` берётся из vcpkg-порта `boost-utility`.
5. **Владение стратегией.** `KisStroke` владеет стратегией (`QScopedPointer<KisStrokeStrategy>` в
   `kis_stroke.h`) и удаляет её вместе с собой — ровно как в Krita, ничего не меняли. Следствие
   для нашего кода: `vt::PaintStrokeStrategy` создаётся через `new` и после ухода штриха из
   очереди уже не существует, поэтому итог штриха пишется в отдельный `vt::PaintStrokeResult`,
   которым владеет холст/тест.
6. **`endStroke()`/`cancelStroke()`/`addJob()` по неизвестным и уже закрытым штрихам** в нашей
   очереди не считают штрихи повторно и не текут данными: `KisStrokesQueue::addJob()` на
   несуществующем штрихе просто выходит, а переданные данные остаются висеть. Это осознанное
   отличие ради «нет зависших состояний» (подробнее — в `qt/src/StrokeQueue.h`).

### Что именно из `KisStrokesQueue` воспроизведено, а что нет

Воспроизведено (и проверено тестом):

* FIFO штрихов; джобы головного штриха выполняются строго по одному, `SEQUENTIAL`/`BARRIER`
  соблюдаются по построению (обработчик один);
* открытый штрих **держит** очередь: джобы следующих штрихов не выполняются, пока он не закрыт;
* закрытый штрих уходит из очереди после последнего джоба (аналог `checkStrokeState()`);
* `needsExclusiveAccess()` выставляется головным штрихом и снимается при его уходе;
* `sizeMetric()` — та же формула `max(1, джобов у головного) × число штрихов`;
* `tryCancelCurrentStrokeAsync()` отменяет только **закрытые** штрихи, непрерываемый хвост —
  стена (как в Krita);
* `tryUndoLastStrokeAsync()` → `UNDO_FAIL`/`UNDO_OK`/`UNDO_WAIT`;
* порядок этапов штриха: init → dab… → finish, отмена ставит cancel-джоб в конец, а
  незавершённая работа отбрасывается (`clearQueueOnCancel()` в `KisStroke`);
* подзадачи (`addMutatedJob()`) встают перед следующим «своим» джобом — в том числе когда
  штрих уже закрыт (`endStroke()`), но его джобы ещё не выполнены. Это нашёл тест: сначала
  `addMutatedJobs()` отбрасывал такие подзадачи, и подзадача из последнего джоба терялась.
  Теперь очередь ведёт себя как `KisStrokesQueue`; отличие от `addJob()` (который закрытый
  штрих новых джобов не принимает) описано в `qt/src/StrokeQueue.h`.

Не воспроизведено (осознанно, до Блока 6):

* пул потоков `KisUpdaterContext`, `processQueue(KisUpdaterContext&, bool)`, merge/external-джобы —
  у нас нет update-джобов и тайлов;
* LOD-штрихи и пары `buddy` (`KisStroke::LOD0`/`LODN`): все штрихи `LEGACY`;
* `KisSuspendResumePair` и «невидимые» штрихи остановки обновлений;
* `QMutex` в очереди: джобы выполняются в GUI-потоке, гонок нет;
* `tryUndoLastStrokeAsync()` в Krita ищет **только** `LOD0`-штрихи, а `LEGACY` считает стеной:
  у нас штрихи только `LEGACY`, поэтому последним кандидатом считается последний завершённый
  штрих. Настоящая отмена законченного штриха — дело стека undo (`KUndo2Command`, Блоки 5–7).

### Как очередь встроена в `qt/`

```
QMouseEvent (press) ──► StrokeQueue::startStroke(new PaintStrokeStrategy(...))
                          │  KisStroke: init-джоб
                          ▼
                        StrokeQueue::processQueue()
                          │  init → StrokeStepper::begin()  → оттиск в точке касания
QMouseEvent (move)  ──► StrokeQueue::addJob(id, PaintStrokeJobData{DabJob, pos, t})
                          │  dab → StrokeStepper::stepTo() → оттиски по спейсингу пресета
QMouseEvent (release) ► StrokeQueue::endStroke(id) → finish-джоб → штрих уходит из очереди
Esc / меню            ► StrokeQueue::cancelStroke(id) → cancel-джоб → откат оттисков штриха
```

Строка состояния холста показывает число выполненных джобов, открытых штрихов, штрихов в
очереди, метрику нагрузки и — после отмены — сколько оттисков снято.

### Тест (`ctest -R KritaStrokesQueue`)

`qt/tests/krita_block4_test.cpp` — 13 групп проверок:

1. порядок джобов внутри штриха (init → dab₁…dab₃ → finish) и корректное завершение;
2. FIFO штрихов, даже если второй закрыт раньше первого; метрика нагрузки;
3. открытый штрих без джобов держит очередь (barrier), следующий штрих не выполняется;
4. отмена до старта: ни один джоб не выполняется, очередь пуста;
5. отмена идущего штриха: выполняется cancel, работа следующего штриха не теряется;
6. пустой/неизвестный id, `addJob()`/`endStroke()` для него, поздний `addJob()`;
7. двойной `endStroke()` (счётчик не уходит в минус) и `addJob()` после закрытия (данные
   удаляются, а не текут);
8. `tryCancelCurrentStrokeAsync()`: пустая очередь, открытый штрих, закрытый штрих, повтор;
9. `tryUndoLastStrokeAsync()`: `UNDO_FAIL`/`UNDO_OK` и отказ трогать открытый штрих;
10. подзадачи `addMutatedJob()` встают перед следующим «своим» джобом;
11. `needsExclusiveAccess()` для эксклюзивного штриха;
12. интеграция с настоящим движком: `PaintStrokeStrategy` + `StrokeStepper` ставят оттиски через
    очередь, отмена снимает оттиски только этого штриха (первый штрих не тронут);
13. уничтожение очереди с открытым штрихом не оставляет зависших состояний (деструктор
    закрывает и опорожняет штрихи — иначе `Q_ASSERT` в `KisStroke`).

### Что осталось за блоком

* `KisUpdaterContext` (пул потоков, `processQueue()` с потоками), многопоточные джобы,
  merge/external-джобы — Блок 6 вместе с тайлами и `pigment`;
* LOD-штрихи, `KisStroke::LOD0/LODN`, `lodBuddy`, `KisStrokesQueue::startLod0ToNStroke()` — там же;
* настоящая история правок (`KUndo2Command`, `KUndo2MagicString` в стеке, `kis_undo_store.h`) —
  Блоки 5–7; сейчас имя штриха считается, но никуда не складывается;
* слияние штрихов по приоритетам и `KisStrokeStrategy::requestsOtherStrokesToEnd()` — там же,
  где появится второй поток.

## 5. Блок 5 — ввод и сочетания клавиш: `KisShortcutMatcher` (раунд 28)

### Замыкание: что измерено и что из него взято

Как и в Блоках 3–4, сначала измерение. Обход `#include` по дереву `KDE/krita` (`master`,
`3e209ff68cdfbfda7826d52fdd0a02d711d628ce`), только `libs/ui/input/`:

| файл-кандидат | файлов в замыкании (`.h` / `.cpp`) | из них pigment | вердикт |
| --- | --- | --- | --- |
| `kis_shortcut_matcher.h` | 4 / — | 0 | **берём** |
| `kis_shortcut_matcher.cpp` | — / **60** | 27 (через `kis_config.h`) | **берём с правками** (см. отклонения 1–2) |
| `kis_abstract_shortcut.{h,cpp}` | 1 / 3 | 0 | берём |
| `kis_single_action_shortcut.{h,cpp}` | 2 / 5 | 0 | берём |
| `kis_stroke_shortcut.{h,cpp}` | 2 / 4 | 0 | берём |
| `kis_shortcut_configuration.{h,cpp}` | 0 / 1 | 0 | берём (правка boost, отклонение 5) |
| `KisInputActionGroup.{h,cpp}` | 0 / 1 | 0 | берём |
| `kis_abstract_input_action.{h,cpp}` | 1 / 5 | 0 | берём с правками (отклонение 3) |
| `kis_touch_shortcut.{h,cpp}` | 3 / **53** | 27 (через `kis_config.h`) | берём с правкой (отклонение 4) |
| `kis_native_gesture_shortcut.{h,cpp}` | 2 / 3 | 0 | берём |
| `KisTouchpadScrollShortcut.{h,cpp}` | 2 / 3 | 0 | берём |
| `KisTouchHoldEventsPostponer.{h,cpp}` | 0 / 7 | 0 | берём (правка include, отклонение 6) |
| `kis_extended_modifiers_mapper.{h,cpp}` | 0 / **61** | 27 (`kis_config.h`, `KisApplication.h`, `qtsingleapplication.h`) | **не берём** |
| `kis_input_manager.{h,cpp}` + `_p` | — | — | **не берём** |

Почему отброшены два последних:

* `kis_extended_modifiers_mapper.*` нужен **только** `KisInputManager` (проверено: `kis_input_manager.cpp`
  строки 78, 85, 410, 421, 425, 456 и `kis_input_manager_p.cpp` 528, 534; в матчере — ни одного
  упоминания). Матчер получает модификаторы из события, поэтому опрос настоящей клавиатуры
  (вместе с `qtsingleapplication.h` и `KisApplication.h`) в блоке не нужен.
* `kis_input_manager.*` — это `KActionCollection`, `KoResourcePaths`, `KisToolProxy`, `KisCanvas2`
  и весь `kritaui`. Его роль у нас играет `vt::InputRouter` (см. ниже), а не копия класса.

Что ещё отброшено по ходу разбора:

* `<KoPointerEvent.h>` (flake-заголовок Krita) — в матчере все его вызовы
  (`KoPointerEvent::copyQtPointerEvent`) стоят под `QT_VERSION < 6`; в Qt6 используется
  `event->clone()`, который есть у `QEvent` публично;
* `QMutableEventPoint` / `<QtGui/private/qeventpoint_p.h>` — приватные заголовки Qt. В upstream
  они нужны, чтобы в `generateFakeTouchEndEvent()` пометить точки события как `Released`;
  приватные заголовки не входят в публичный контракт Qt, поэтому точки переносятся как есть
  (потребителю — `end()` действия — нужны только координаты);
* `boost/preprocessor` — в `kis_shortcut_configuration.cpp` он перебирает кнопки `ExtraButton4..24`;
  тот же список раскрыт явно, новая внешняя зависимость не появилась (boost в проекте уже есть
  из Блока 2, но расширять его ради одного списка незачем).

Итог: **22 файла** (11 пар `.h`+`.cpp`), все — GPL-2.0-or-later.

### Скопированные файлы (без изменений, кроме перечисленных отклонений)

| файл Krita | SPDX | зачем |
| --- | --- | --- |
| `libs/ui/input/kis_shortcut_matcher.h` | GPL-2.0-or-later | `KisShortcutMatcher`: состояния Idle → Ready → Running, клавиши/кнопки/жесты, `lostFocusEvent`, `handlePolledKeys`, `sanityCheckModifiersCorrectness` |
| `libs/ui/input/kis_shortcut_matcher.cpp` | GPL-2.0-or-later | реализация (~1600 строк): одиночные действия, долгие жесты, колесо, тач, native gesture, тачпад |
| `libs/ui/input/kis_abstract_shortcut.{h,cpp}` | GPL-2.0-or-later | база привязки: действие + индекс, `compareKeys()`, `isAvailable(mask)` |
| `libs/ui/input/kis_single_action_shortcut.{h,cpp}` | GPL-2.0-or-later | «атомарное» действие: клавиша/колесо + модификаторы, `match()`, `conflictsWith(QKeySequence)`, приоритет |
| `libs/ui/input/kis_stroke_shortcut.{h,cpp}` | GPL-2.0-or-later | долгий жест: клавиши + кнопка, `matchReady()`/`matchBegin()`, `fakeEndEvent()` для потери фокуса |
| `libs/ui/input/kis_shortcut_configuration.{h,cpp}` | GPL-2.0-or-later | модель привязки профиля ввода: тип, режим, клавиши, кнопки, колесо, жесты, `serialize()`/`unserialize()`, тексты для UI |
| `libs/ui/input/KisInputActionGroup.{h,cpp}` | GPL-2.0-or-later | группы действий (`ViewTransform`/`Modifying`/`ToolInvocation`) и маска доступных групп |
| `libs/ui/input/kis_abstract_input_action.{h,cpp}` | GPL-2.0-or-later | базовое действие матчера: `activate/begin/inputEvent/end`, приоритет, группа, `eventPos()`/`eventPosF()` |
| `libs/ui/input/kis_touch_shortcut.{h,cpp}` | GPL-2.0-or-later | тач-жесты (tap/drag/hold) — часть замыкания `.cpp` матчера |
| `libs/ui/input/kis_native_gesture_shortcut.{h,cpp}` | GPL-2.0-or-later | жесты трекпада (`PinchGesture`, `SmartZoomGesture`) |
| `libs/ui/input/KisTouchpadScrollShortcut.{h,cpp}` | GPL-2.0-or-later | двумерная прокрутка трекпада |
| `libs/ui/input/KisTouchHoldEventsPostponer.{h,cpp}` | GPL-2.0-or-later | задержка событий тача до срабатывания «удержания» |

Наш заголовок-заглушка (в Krita генерируется CMake):

* `qt/krita/include/kritaui_export.h` — пустой `KRITAUI_EXPORT`. Нужен всем файлам блока
  (`kis_abstract_shortcut.h`, `kis_shortcut_configuration.h`, `kis_abstract_input_action.h`,
  `kis_shortcut_matcher.h`, `KisTouchHoldEventsPostponer.h`).

### Наши файлы рядом (НЕ код Krita)

| файл | что делает |
| --- | --- |
| `qt/src/CommandAction.{h,cpp}` | `vt::CommandAction` — наследник `KisAbstractInputAction`, который вместо логики зовёт колбэки оболочки. Одно действие на команду реестра, индексы — привязки этой команды. Тип срабатывания задаёт мост: клавиатурная привязка помечает действие как одиночное, жест (`KisStrokeShortcut`) — как долгое. Внутри это ровно документированное поведение `KisAbstractInputAction`: `begin(nullptr)` + `end()` — одиночное действие, `begin(event)`…`inputEvent`…`end` — долгий жест. Признак хранится явно (а не выводится из `event == nullptr`), иначе нулевое событие из теста/диагностики превращало бы начало штриха в одиночную команду |
| `qt/src/InputRouter.{h,cpp}` | `vt::InputRouter` — мост «наш реестр ↔ матчер Krita» (роль `KisInputManager`, но без UI-зависимостей): строит `KisSingleActionShortcut` из `ShortcutMap`, регистрирует `KisStrokeShortcut` для жестов, нормализует события Qt, чинит рассинхрон модификаторов, завершает жест при потере фокуса |
| `qt/src/MainWindow.{h,cpp}` | исполняет решения матчера: `onAction` → `runAction()` (включая `CANCEL_TOOL` = Esc → отмена штриха через очередь Блока 4), жесты `PAINT`/`canvas.pan` → холст; фильтр событий холста отдаёт мышь/клавиши матчеру **до** обработчиков виджета; `changeEvent(ActivationChange)` завершает жест при Alt+Tab |
| `qt/src/CanvasHostWidget.{h,cpp}` | штрих больше не начинается в `mousePressEvent`: матчер решает, что это жест, и зовёт `beginStrokeAt()`/`extendStrokeTo()`/`finishStrokeAt()`; старые обработчики мыши удалены (событие до виджета просто не доходит) |
| `qt/tests/krita_block5_test.cpp` | тест `ctest -R KritaShortcutMatcher` — 11 групп проверок (см. ниже) |

Удалено в этом блоке:

* `qt/src/ShortcutMatcher.{h,cpp}` — наша прежняя (Блок 2) реализация тех же идей; её заменил
  настоящий матчер Krita;
* `qt/tests/shortcut_matcher_test.cpp` и цель `vibetoon-qt-input-tests` — её сценарии
  (модификаторы, автоповтор, потеря фокуса, текстовое поле) перенесены в
  `krita_block5_test.cpp` и проверяются уже на коде Krita. Число тестов не изменилось: 7.

### Отклонения от upstream (по файлам)

1. **`kis_shortcut_matcher.cpp` — убраны include.** `"kis_config.h"` и
   `"kis_extended_modifiers_mapper.h"` в этом файле не используются ни разу (проверено grep), а
   первый тянет pigment; `<KoPointerEvent.h>` нужен только под `QT_VERSION < 6`; блок
   `<QtGui/private/qeventpoint_p.h>` + `<QWindow>` убран вместе с `QMutableEventPoint` (пункт 2).
2. **`generateFakeTouchEndEvent()` (там же).** В Qt6-ветке upstream удаляет отпущенные точки и
   помечает остальные как `Released` через `QMutableEventPoint`. Мы отдаём `QTouchEvent::TouchEnd`
   с последними известными точками без правки их состояния: приватные заголовки Qt в сборку не
   входят. Для `end()` действия разницы нет — используются только координаты.
3. **`kis_abstract_input_action.cpp` — Qt6-позиции и никакого `KisCanvas2`.**
   `eventPos()`/`eventPosF()` upstream всё ещё на Qt5-API (`QMouseEvent::pos()`,
   `QTabletEvent::pos()/posF()`, `QTouchEvent::touchPoints().at(0).pos()`), что в Qt6 не
   компилируется. Переписано на `position()`, `QEventPoint::position()`, `points()`. Ветка
   `NativeGesture` больше не ходит в `canvas()->canvasWidget()->mapFromGlobal()` (это обход бага
   Qt на macOS и требует `KisCanvas2`, то есть весь `kritaui`) — берётся `position()` события;
   поэтому убраны `<input/kis_input_manager.h>` и `<kis_canvas2.h>`.
4. **`kis_touch_shortcut.cpp` — без `kis_config.h`.** `isAvailable()` больше не спрашивает
   `KisConfig(true).disableTouchOnCanvas()` (настройки и её хранилища в порте ещё нет):
   сенсорный ввод разрешён, как в настройках Krita по умолчанию.
5. **`kis_shortcut_configuration.cpp` — без KDE Frameworks и boost.** `<KLocalizedString>` заменён
   на наш `klocalizedstring.h` (sig-compatible shim, см. Блок 4), а
   `BOOST_PP_REPEAT_FROM_TO(4, 25, EXTRA_BUTTON, _)` раскрыт явными вызовами
   `EXTRA_BUTTON(4)…EXTRA_BUTTON(24)` — ни boost-preprocessor, ни его заголовки не нужны.
6. **`KisTouchHoldEventsPostponer.cpp` — без `<KoPointerEvent.h>`.** Единственный вызов
   `KoPointerEvent::copyQtPointerEvent()` лежит под `QT_VERSION < 6`, в Qt6 работает
   `event->clone()`.
7. **Явные стандартные заголовки** (`<algorithm>`, `<iterator>`, `<optional>`, `<functional>`,
   `<memory>`, `<cmath>`, `<limits>`, `<numeric>`) добавлены в `kis_shortcut_matcher.cpp`,
   `kis_single_action_shortcut.cpp`, `kis_touch_shortcut.cpp`, `KisTouchHoldEventsPostponer.cpp`:
   upstream полагается на транзитивные include из PCH Krita, а MSVC на отдельном файле этого не
   прощает. По той же причине добавлены явные Qt-заголовки: `<QScopedPointer>`,
   `<QtAlgorithms>` (там `qDeleteAll()`) и `kis_debug.h` (`dbgInputMatcher`) в
   `kis_shortcut_matcher.cpp`, `<QtAlgorithms>` в
   `KisTouchHoldEventsPostponer.cpp`, `<QKeySequence>` в `kis_single_action_shortcut.h` (заголовок
   объявляет `conflictsWith(const QKeySequence&)`), `<QString>` в `kis_abstract_input_action.h`
   (`QHash<QString, int>` в возвращаемых типах).
8. **Потеря фокуса (`vt::InputRouter::lostFocus`).** Кроме `lostFocusEvent()` вызывается
   `reinitialize()`: Krita ограничивается завершением жеста и полагается на опрос модификаторов,
   а у нас рисование — жест «ЛКМ при пустом наборе клавиш», поэтому отпущенный без фокуса `Space`
   навсегда заблокировал бы кисть.
9. **Автоповтор.** `autoRepeatedKeyPressed()` вызывается (состояние клавиш обновляется корректно —
   без двойного попадания клавиши в набор), но с временно подавленными клавиатурными действиями:
   удержание `B` не перебирает инструменты, удержание `Ctrl+Z` не отменяет всё подряд. В Krita
   автоповтор действие повторяет; поведение Блока 2 сохранено осознанно.
10. **Текстовое поле.** В Krita `suppressAllKeyboardActions(true)` глушит все клавиши; у нас
    привязки пересобираются по правилам реестра, поэтому исключения профиля (`worksInText`:
    отмена, повтор, сохранение) продолжают работать, а буквенные команды холста — нет.
11. **Рассинхрон модификаторов.** Krita опрашивает настоящую клавиатуру
    (`KisExtendedModifiersMapper::queryExtendedModifiers()`); мы сверяем состояние с модификаторами
    из самого события и при расхождении зовём `handlePolledKeys()` — те же
    `sanityCheckModifiersCorrectness()` + `fixShortcutMatcherModifiersState()`, но без UI-зависимостей.
12. **Рисование — тоже долгий жест, но без `KisToolInvocationAction`.** В Krita кисть вызывается
    действием инструмента из `KisToolProxy` (это `kritaui`, Блоки 6–8). У нас ту же роль играет
    `KisStrokeShortcut` без модификаторов + `vt::CommandAction`, который зовёт
    `CanvasHostWidget::beginStrokeAt()`; очередь штрихов при этом та же, что в Блоке 4.
13. **`KisAbstractInputAction::inputManager()` всегда `nullptr`.** Копия `kis_input_manager.h` не
    входит в блок, поэтому `setInputManager()` никто не вызывает. Ни один скопированный файл этим
    указателем больше не пользуется (см. отклонение 3).
14. **`ShortcutMap::vkToQtKey` — добавлен код 107** (`VK_ADD`, цифровой `+`). Матчер Krita работает
    с `Qt::Key`, а не с кодами AWT, поэтому без перевода привязка «Приблизить» на цифровом плюсе
    молча выпадала бы (в Блоке 2 она работала: там сравнивались сами VK-коды).

### Как матчер встроен в `qt/`

Поток одного события (фильтр стоит на холсте, поэтому событие приходит **до** обработчиков виджета):

```
QKeyEvent/QMouseEvent на холсте
        │  MainWindow::eventFilter()
        ▼
vt::InputRouter  ── клавиши/кнопки/движение ──►  KisShortcutMatcher (Krita)
        │                                               │
        │  одиночное действие: begin(nullptr)+end()     │  жест: activate → begin →
        │                                               │        inputEvent* → end
        ▼                                               ▼
vt::CommandAction (наследник KisAbstractInputAction) — колбэки
        ▼
MainWindow::runAction(id)               MainWindow::gestureStarted/Updated/Finished
        ▼                                               ▼
CommandBus (undo/redo/…)                 CanvasHostWidget → vt::StrokeQueue (Блок 4)
```

* Состояния жеста — ровно как в Krita: **Idle → Ready → Running**. `Ready` — модификаторы нажаты,
  кнопка нет (для панорамы курсор становится «открытой рукой»); `Running` — кнопка нажата, события
  движения идут в `inputEvent()`, отпускание — в `end()`.
* Пока курсор не зашёл на холст, долгие жесты не взводятся (`actionsSuppressed()` в матчере —
  это `!cursorEntered`), поэтому фильтр зовёт `enterEvent()`/`leaveEvent()` на `QEvent::Enter`/`Leave`.
* Приоритет решает конфликт «Space + ЛКМ» и «ЛКМ»: у панорамы `KisStrokeShortcut::priority()` выше
  (один модификатор = `0xFFFF`), поэтому при зажатом Space кнопка начинает панораму, а не штрих.
* Esc — это команда профиля `CANCEL_TOOL` (контекст «холст»): она приходит от матчера и через
  `runAction()` отменяет открытый штрих в очереди Блока 4. `CanvasHostWidget::keyPressEvent` держит
  Esc только как страховку на случай подавленных действий.
* Контексты реестра (`Global`/`Canvas`/`Timeline`), попап и текстовое поле **не** дублируются в
  мосте: `rebuild()` спрашивает у `ShortcutMap::actionFor()`, кому сейчас принадлежит каждая
  комбинация, и отдаёт матчеру только то, что реестр действительно отдал этому действию.
* Пересборка привязок (`clearShortcuts()` + заново) происходит только при смене состояния
  интерфейса (профиль, текстовое поле, попап, контекст) — не на каждое событие.

### Тест (`ctest -R KritaShortcutMatcher`)

`qt/tests/krita_block5_test.cpp`, GUI не нужен (матчер работает с `Qt::Key`/`Qt::MouseButton`;
в тесте события `nullptr`, а тип действия знает `CommandAction`, поэтому штрих не превращается
в одиночную команду). 11 групп:

1. `KisSingleActionShortcut` (upstream-тип): точный набор модификаторов, `conflictsWith(QKeySequence)`,
   формула приоритета;
2. привязки строятся из реестра: `Ctrl+Z` → `UNDO`, `B` → `TOOL_BRUSH`, `Z` → `TOOL_ZOOM`,
   `Esc` → `CANCEL_TOOL`;
3. модификаторы входят в комбинацию: `Ctrl+Shift+Z` → `REDO`, `Ctrl+B` не «кисть»;
4. автоповтор поглощается и **не** повторяет действие;
5. рассинхрон модификаторов (потерянное отпускание `Ctrl`) чинится по следующему событию;
6. долгие жесты Idle → Ready → Running: `Space` даёт Ready, `ЛКМ` начинает панораму, отпускание
   завершает; `Space` остаётся зажатым — жест снова готов (`keepReadyShortcut`);
7. `ЛКМ` без модификаторов — штрих (`PAINT`);
8. потеря фокуса принудительно завершает идущий жест и очищает клавиши;
9. текстовое поле: буквенные команды холста молчат, `worksInText`-исключения (`Ctrl+S`, `Ctrl+Z`)
   работают;
10. попап: остаются только глобальные действия; подавление действий (`suppressAllActions`) глушит всё;
11. `KisShortcutConfiguration`: `serialize()` → `unserialize()` → `operator==`, `keysToText`,
    `buttonsToText`, `wheelToText`.

### Что осталось за блоком

* `KisInputManager` и `KisInputProfile` (профиль ввода Krita как источник привязок) — не нужны, пока
  профиль один и он наш (`~/.vibetoon/shortcuts.json`);
* привязки к колёсику (`WheelUp/Down/Left/Right`) — появятся вместе с масштабом холста (Блок 8);
  матчер их уже умеет, в профиле пока нет ни одной;
* тач-жесты и native gesture: типы скопированы и собираются, но события `QTouchEvent` /
  `QNativeGestureEvent` холст пока не отдаёт в матчер (в Krita это делает `KisInputManager`);
* `KoPointerEvent`, `KisExtendedModifiersMapper`, «Shift+Alt+Meta hell» — не нужны без `kritaui`;
* `KisToolInvocationAction`/`KisToolProxy` (действие «текущий инструмент» из Krita) — Блоки 6–8,
  когда появится `KisCanvas2`.

## 6. Блок 6 — тайлы и цвет/пигмент: `KisTiledDataManager` + `KoColorSpace` (раунд 29)

### Замыкание: что измерено и что из него взято

Замер по снимку `KDE/krita@3e209ff68cdfbfda7826d52fdd0a02d711d628ce` (`/tmp/closure.py`, тот же
скрипт, что в Блоках 4–5): тайлы-ядро (`kis_tiled_data_manager.h` + `kis_tile*` + `tiles3/*`) —
**31** файл, вместе со свопом (`tiles3/swap/*`) — **80**, со всеми cpp-корнями `libs/image` — **108**;
ядро pigment (`KoColorSpace` + `KoCompositeOp` + реестр + `KoColorSpaceMaths`) — **36**;
`KoColorSpace.h` отдельно — **7**; `KoColor` — **33**; `KoRgbU8ColorSpace` — **69** (вместе с
`KoColor`, реестром пространств и конверсиями).

Решения по замыканию:

* **Взято**: тайлы + своп целиком (80 файлов) — это и есть «родной движок холста»; из pigment —
  ядро `KoColorSpace`/`KoCompositeOp`/реестр операций/базовые модели/`KoColorConversions` и
  RGBA8-пространство `KoRgbU8ColorSpace`; из `libs/global` — `KoID`, `KoGenericRegistry`,
  `KisLazyStorage`, `KisMpl`, `KisRegion`, `KisStaticInitializer`, `KisCppQuirks`,
  `kis_lockless_stack.h` (нужны тайлам и pigment).
* **Отсечено** (Блок 7): `KoColor` (33 файла: цвет как объект с профилем), реестр цветовых
  пространств и системы конверсий (`KoColorSpaceRegistry`, `KoColorConversionSystem`,
  `KoColorConversionCache`, `KoFallBackColorTransformation`,
  `KoCopyColorConversionTransformation`, `KoColorProofingConversionTransformation`), icc-движок
  lcms2 (`KoColorSpaceEngine`), фабрики цветовых трансформаций, `KoLut`-конвейеры по глубинам,
  оптимизированные композитные операции (`KoOptimizedCompositeOpFactory`, SIMD) и дайзеринг
  (`KisDitherOp`). Заголовки этих классов лежат в `qt/krita/libs/pigment/` (их подключает
  `KoColorSpace.h`), но их `.cpp` не собираются, а все функции `KoColorSpace.cpp`, которые на
  них опирались, заглушены.
* `KisHalfTraits.h`/`half.h` не нужны: в traits и `KoColorSpaceMaths.h` они под `#ifdef
  HAVE_OPENEXR`, а `HAVE_OPENEXR` в нашем `KoConfig.h` не определён — значит, half-пикселей нет.
* PCH Krita (`pch/kis_image_pch.h`, `pch/kis_global_pch.h`, `pch/kis_qt_only_pch.h`) содержат
  только Qt-заголовки и `kis_types.h`/`kis_debug.h`/`kis_global.h`, поэтому не копируются:
  в CMake они не нужны, а `kis_types.h` уже есть с Блока 4.

### Скопированные файлы (без изменений, кроме перечисленных отклонений)

Всего **146** файлов; все сохраняют путь upstream относительно `qt/krita/`.

`libs/image/` — тайлы и своп (64 файла):

```
  3rdparty/lock_free_map/atomic.h       3rdparty/lock_free_map/concurrent_map.h  3rdparty/lock_free_map/leapfrog.h
  3rdparty/lock_free_map/map_traits.h   3rdparty/lock_free_map/qsbr.h         3rdparty/lock_free_map/simple_job_coordinator.h
  KisWraparoundAxis.h                   kis_base_accessor.h                   kis_datamanager.h
  kis_image_config.h                    kis_iterator_complete_listener.h      kis_iterator_ng.h
  kis_paint_device_writer.h             kis_random_accessor_ng.h              tiles3/KisTiledExtentManager.cpp
  tiles3/KisTiledExtentManager.h        tiles3/kis_base_iterator.h            tiles3/kis_hline_iterator.cpp
  tiles3/kis_hline_iterator.h           tiles3/kis_memento.h                  tiles3/kis_memento_item.h
  tiles3/kis_memento_manager.cc         tiles3/kis_memento_manager.h          tiles3/kis_random_accessor.cc
  tiles3/kis_random_accessor.h          tiles3/kis_tile.cc                    tiles3/kis_tile.h
  tiles3/kis_tile_data.cc               tiles3/kis_tile_data.h                tiles3/kis_tile_data_interface.h
  tiles3/kis_tile_data_pooler.cc        tiles3/kis_tile_data_pooler.h         tiles3/kis_tile_data_store.cc
  tiles3/kis_tile_data_store.h          tiles3/kis_tile_data_store_iterators.h  tiles3/kis_tile_data_wrapper.h
  tiles3/kis_tile_hash_table.h          tiles3/kis_tile_hash_table2.h         tiles3/kis_tile_hash_table_p.h
  tiles3/kis_tiled_data_manager.cc      tiles3/kis_tiled_data_manager.h       tiles3/kis_tiled_data_manager_p.h
  tiles3/kis_vline_iterator.cpp         tiles3/kis_vline_iterator.h           tiles3/swap/kis_abstract_compression.cpp
  tiles3/swap/kis_abstract_compression.h  tiles3/swap/kis_abstract_tile_compressor.cpp  tiles3/swap/kis_abstract_tile_compressor.h
  tiles3/swap/kis_chunk_allocator.cpp   tiles3/swap/kis_chunk_allocator.h     tiles3/swap/kis_legacy_tile_compressor.cpp
  tiles3/swap/kis_legacy_tile_compressor.h  tiles3/swap/kis_lzf_compression.cpp   tiles3/swap/kis_lzf_compression.h
  tiles3/swap/kis_memory_window.cpp     tiles3/swap/kis_memory_window.h       tiles3/swap/kis_swapped_data_store.cpp
  tiles3/swap/kis_swapped_data_store.h  tiles3/swap/kis_tile_compressor_2.cpp  tiles3/swap/kis_tile_compressor_2.h
  tiles3/swap/kis_tile_compressor_factory.h  tiles3/swap/kis_tile_data_swapper.cpp  tiles3/swap/kis_tile_data_swapper.h
  tiles3/swap/kis_tile_data_swapper_p.h
```

`libs/pigment/` — цвет и композитные операции (71 файл):

```
  DebugPigment.h                        KisDitherOp.h                         KoAlphaMaskApplicatorBase.h
  KoAlphaMaskApplicatorFactory.h        KoBgrColorSpaceTraits.h               KoChannelInfo.h
  KoCmykColorSpaceMaths.h               KoCmykColorSpaceTraits.h              KoColorConversionAlphaTransformation.h
  KoColorConversionCache.h              KoColorConversionSystem.h             KoColorConversionTransformation.cpp
  KoColorConversionTransformation.h     KoColorConversionTransformationAbstractFactory.h  KoColorConversionTransformationFactory.h
  KoColorConversions.cpp                KoColorConversions.h                  KoColorModelStandardIds.cpp
  KoColorModelStandardIds.h             KoColorModelStandardIdsUtils.h        KoColorProfile.h
  KoColorProfileConstants.h             KoColorProofingConversionTransformation.h  KoColorSpace.cpp
  KoColorSpace.h                        KoColorSpaceAbstract.h                KoColorSpaceConstants.h
  KoColorSpaceEngine.h                  KoColorSpaceFactory.h                 KoColorSpaceMaths.h
  KoColorSpacePreserveLightnessUtils.h  KoColorSpaceRegistry.h                KoColorSpaceTraits.h
  KoColorSpace_p.h                      KoColorTransformation.h               KoColorTransformationFactory.h
  KoColorTransformationFactoryRegistry.h  KoColorimetryUtils.h                  KoCompositeOp.cpp
  KoCompositeOp.h                       KoCompositeOpRegistry.cpp             KoCompositeOpRegistry.h
  KoConvolutionOp.h                     KoConvolutionOpImpl.h                 KoCopyColorConversionTransformation.h
  KoDummyColorProfile.h                 KoFallBackColorTransformation.h       KoGrayColorSpaceTraits.h
  KoIntegerMaths.h                      KoInvertColorTransformation.h         KoLabColorSpaceMaths.h
  KoLabColorSpaceTraits.h               KoLabDarkenColorTransformation.h      KoLut.h
  KoMixColorsOp.h                       KoMixColorsOpImpl.h                   KoRgbColorSpaceTraits.h
  KoXyzColorSpaceTraits.h               KoYcbcrColorSpaceTraits.h             colorprofiles/KoDummyColorProfile.h
  colorspaces/KoRgbU8ColorSpace.cpp     colorspaces/KoRgbU8ColorSpace.h       colorspaces/KoSimpleColorSpace.h
  colorspaces/KoSimpleColorSpaceEngine.h  colorspaces/KoSimpleColorSpaceFactory.h  compositeops/KoCompositeOpAlphaBase.h
  compositeops/KoCompositeOpBase.h      compositeops/KoCompositeOpFunctions.h  compositeops/KoCompositeOpOver.h
  compositeops/KoCompositeOps.h         lut.h
```

`libs/global/` — поддержка тайлов и pigment (9 файлов):

```
  KisCppQuirks.h                        KisLazyStorage.h                      KisMpl.h
  KisRegion.h                           KisStaticInitializer.h                KoGenericRegistry.h
  KoID.cpp                              KoID.h                                kis_lockless_stack.h
```

Заголовки-заглушки, сгенерированные нами (НЕ код Krita):

```
  config-hash-table-implementation.h    kritapigment_export.h
```

Лицензии: `libs/image/tiles3/**` (включая `swap/`) и `libs/image/3rdparty/lock_free_map/**` —
**GPL-2.0-or-later**; `libs/pigment/**` и `libs/global/**` — **LGPL-2.1-or-later**; SPDX-заголовки
в файлах сохранены.

### Отклонения от upstream (по файлам)

* `qt/krita/libs/pigment/KoColorSpace.cpp` — **16 функций заглушены** (помечены в файле
  `[Блок 6, наше отклонение от upstream]`): `gamutXYY()`, `estimatedTRCXYY()`,
  `toLabA16()`/`fromLabA16()`, `toRgbA16()`/`fromRgbA16()`, четыре `*A16Converter()`,
  `createColorConverter()`, `convertPixelsTo()`, `createProofingTransform()`, `proofPixelsTo()`,
  `createColorTransformation()`, `convertToQImage()`. Все они — про конверсии/icc/proofing,
  их замыкание 200+ файлов и lcms2 (Блок 7). Убраны include реестра/кеша конверсий и движка,
  вычеркнут вызов `KoColorSpaceRegistry::instance()->colorConversionCache()` в деструкторе и
  инициализация `d->iccEngine`.
* `qt/krita/libs/pigment/colorspaces/KoRgbU8ColorSpace.cpp` — убраны
  `addStandardCompositeOps<KoBgrU8Traits>()` и `addStandardDitherOps<KoBgrU8Traits>()`
  (20+ операций + SIMD + дайзеринг). Пространство регистрирует только OVER — это делает наш
  `vt::TileSurface` шаблоном Krita `KoCompositeOpOver`.
* `qt/krita/libs/image/kis_iterator_ng.h` — убран include `kis_sequential_iterator.h`
  (тот тянет `kis_paint_device.h` и весь `libs/image`).
* `qt/krita/libs/image/tiles3/kis_base_iterator.h` — убран include `kis_types.h`
  (он приходит из `kis_tile_data.h`; правка ради единого набора include в порте).
* `qt/krita/libs/image/kis_image_config.h` — переписан как **наш адаптер** лимитов памяти/свопа
  (пул 512 МБ, жёсткий лимит 512 МБ, мягкий 256 МБ, максимум свопа 2000 МБ, slab 64 МБ,
  окно 256 МБ, каталог свопа — `QDir::tempPath()`). Настоящий `kis_image_config.cpp` —
  KConfig-хранилище настроек Krita, в порте настроек ещё нет.

### Как это подключено

* `qt/krita/glue/kocolorspaceregistry_stub.cpp` (наш файл) — заглушка реестра цветовых
  пространств: виртуальные методы шаблонов pigment (`createDarkenAdjustment()`,
  `fromRgbA16()`) в vtable RGBA8 требуют `KoColorSpaceRegistry::instance()/lab16()/rgb16()`,
  а сам реестр — Блок 7. Заглушка не работает «молча»: любой вызов печатает сообщение и
  падает (`qFatal`). Эти пути в Блоке 6 не вызываются.
* `qt/src/TileSurface.{h,cpp}` (наш файл) — тайловый слой холста: `KisTiledDataManager`
  (pixelSize 4, прозрачный default-пиксель), `KoRgbU8ColorSpace` + `KoCompositeOpOver`
  в том же объекте пространства. `stampDab()` режет оттиск на патчи размером с тайл 64×64,
  строит маску круга и композитит каждый патч операцией OVER (`readBytes` → `composite` →
  `writeBytes`).
* `qt/src/CanvasHostWidget.*` — после каждого шага очереди штрихов (init/dab/finish) новые
  оттиски переносятся в тайловый слой (`paintNewDabsIntoTiles()`), при отмене штриха слой
  перерисовывается с нуля (`rebuildTilesFromDabs()`), потому что настоящих memento-транзакций
  `KisPainter` у нас пока нет.
* В Krita эту работу делают `KisPaintDevice` + `KisPainter` (n пикселей, memento, update).
  Их замыкание — весь `libs/image` (слои, маски, ноды), поэтому в Блоке 6 мост наш,
  а тайлы/цвет/композит — Krita. См. §7.

### Тест (`ctest -R KritaTilesAndPigment`)

`qt/tests/krita_block6_test.cpp`:

1. **Цветовое пространство RGBA8**: `pixelSize()==4`, 4 канала (3 цветовых), `alphaPos()==3`,
   `colorModelId()=="RGBA"`, `colorDepthId()=="U8"`, не HDR; `fromQColor`/`toQColor` (порядок
   BGRA в памяти), `opacityU8()`/`setOpacity()`.
2. **Композитная операция pigment**: `compositeOp("normal")` есть, неизвестной нет; OVER на
   прозрачном приёмнике с маской 50% даёт половинную альфу, без маски — цвет источника,
   с непрозрачностью 0.5 поверх непрозрачного — смешение с сохранением альфы.
3. **Тайлы**: `KisTileData::WIDTH/HEIGHT == 64`; запись/чтение `writeBytes`/`readBytes` в двух
   разных тайлах; extent покрывает оба; `KisTiledDataManager`-копия правится независимо
   (copy-on-write); `clear()` освобождает тайлы.
4. **Наш слой**: маленький оттиск — один патч; оттиск на стыке четырёх тайлов — ≥4 патча,
   закрашены пиксели по обе стороны стыка, вне оттиска пусто; extent и `summary()`;
   два оттиска по 50% плотнее одного.

### Что осталось за блоком

* `KoColor` и реестр цветовых пространств, конверсии (`convertPixelsTo`, `*A16`, icc/proofing,
  `convertToQImage`), `KoColorSpaceEngine` (lcms2), фабрики трансформаций, dither-операции,
  оптимизированные SIMD-операции — **Блок 7**.
* `KisPaintDevice`/`KisPainter`/`KisUpdateInfo`, memento-транзакции и `KisUpdaterContext`
  (многопоточная обработка штрихов, `KisStrokesQueue` целиком) — Блок 7–8, после реестра
  цветовых пространств: без него `KisPaintDevice` не создать.
* `splitAndFilterDabRect()`/`splitDabsIntoRects()` из `kis_paintop_utils.cpp` остаются
  объявленными, но не определёнными: им нужен `KritaUtils::splitRectIntoPatches`
  (`libs/global/krita_utils.cpp`, замыкание — половина `libs/global`). Нарезку оттиска на патчи
  Блок 6 делает в `vt::TileSurface` тем же алгоритмом.
* Показ пикселей тайлов на экране (`paintEvent` рисует оттиски, а не тайлы) — Блок 8 вместе
  с DXGI-выводом: нужен `QImage` из тайлов, то есть `convertToQImage()` (Блок 7).

## 7. Блок 7 — `KoColor`, реестр цветовых пространств и конверсии (раунд 30)

### Замыкание: что измерено и что из него взято

Замер по снимку `KDE/krita@3e209ff668cdfbfda7826d52fdd0a02d711d628ce` (`/tmp/closure.py`):
`KoColor.h` — **35** файлов, `KoColor.cpp` — **43**, `KoColorSpaceRegistry.cpp` — **72**,
`KoColorConversionSystem.cpp` — **29**, `KoColorConversionCache.cpp` — **14**. Объединённое
замыкание нужного набора (KoColor + реестр + система/кеш конверсий + `KoRgbU16/Lab/Alpha`
пространства + «простой» движок) — **124** файла, из них **44** новых для порта (остальные
уже лежали с Блоков 1–6). Итог: скопировано **52** файла Krita + 3 наших.

Решения по замыканию:

* **Взято**: весь путь цвета Krita — `KoColor` (значение цвета), `KoColorSpaceRegistry`
  (реестр пространств и профилей с ленивым созданием и кешем по «id + профиль»),
  `KoColorConversionSystem` + `KoColorConversionCache` + все преобразования
  (`KoColorConversionTransformation`, `KoCopy…`, `KoMultiple…`, `KoColorConversionAlphaTransformation`,
  `KoColorConversionTransformationFactory`), движок `KoColorSpaceEngine` и «простой» движок
  `KoSimpleColorSpaceEngine` (конверсия через `QColor` — штатный путь Krita **без** lcms2),
  пространства `KoRgbU16ColorSpace`, `KoLabColorSpace`, `KoAlphaColorSpace` и фабрики
  трансформаций (`KoColorTransformationFactoryRegistry`, `KoColorTransformationFactory`).
* **Отсечено** (Блок 8): icc-движок (`KoColorSpaceEngine` для lcms2, `KoColorProfileStorage`
  с загрузкой профилей с диска, `KoIccColorSpaceEngine`), плагины цветовых пространств
  (`KoPluginLoader`, KDE Frameworks), SIMD-композитные операции
  (`KoOptimizedCompositeOpFactory`, xsimd, генерируемый `KoMultiArchBuildSupport.h`),
  дайзеринг (`KisDitherOp*`, `dithering/*`), гистограммы (`KoBasicHistogramProducers`,
  `KoHistogramProducer` — нужны только UI-плагину), `KoColorDisplayRendererInterface`,
  `KoGamutMappingUtils`, `KoOptimizedPixelDataScalerU8ToU16*`, доказательство цвета
  (`createProofingTransform`/`proofPixelsTo` остаются ветками Krita, но без icc-движка
  возвращают `nullptr` — как в Krita без движка).

### Скопированные файлы (без изменений, кроме перечисленных отклонений)

Всего **52** файла Krita; пути сохранены. Лицензия всех — **LGPL-2.1-or-later** (SPDX в файлах),
кроме `KoAlphaDarkenParamsWrapper.*` и `KoColorSpaceBlendingPolicy.*` из `compositeops/`
(**GPL-2.0-or-later** — таков их SPDX в upstream).

```
  libs/global/KisQStringListFwd.h     libs/global/KisReadWriteLockPolicy.h  libs/global/KisRotatingCache.h
  libs/global/KisUpgradeToWriteLocker.h  libs/pigment/KisDitherMaths.h       libs/pigment/KisDitherOpImpl.h
  libs/pigment/KoBasicHistogramProducers.h  libs/pigment/KoColor.cpp            libs/pigment/KoColor.h
  libs/pigment/KoColorConversionAlphaTransformation.cpp  libs/pigment/KoColorConversionCache.cpp  libs/pigment/KoColorConversionSystem.cpp
  libs/pigment/KoColorConversionSystem_p.h  libs/pigment/KoColorConversionTransformationFactory.cpp  libs/pigment/KoColorProfileQuery.h
  libs/pigment/KoColorSpaceEngine.cpp  libs/pigment/KoColorSpaceFactory.cpp  libs/pigment/KoColorSpaceRegistry.cpp
  libs/pigment/KoColorTransformationFactory.cpp  libs/pigment/KoColorTransformationFactoryRegistry.cpp  libs/pigment/KoCopyColorConversionTransformation.cpp
  libs/pigment/KoFallBackColorTransformation.cpp  libs/pigment/KoHistogramProducer.h  libs/pigment/KoMultipleColorConversionTransformation.cpp
  libs/pigment/KoMultipleColorConversionTransformation.h  libs/pigment/colorspaces/KoAlphaColorSpace.cpp  libs/pigment/colorspaces/KoAlphaColorSpace.h
  libs/pigment/colorspaces/KoLabColorSpace.cpp  libs/pigment/colorspaces/KoLabColorSpace.h  libs/pigment/colorspaces/KoRgbU16ColorSpace.cpp
  libs/pigment/colorspaces/KoRgbU16ColorSpace.h  libs/pigment/colorspaces/KoSimpleColorSpaceEngine.cpp  libs/pigment/compositeops/KoAlphaDarkenParamsWrapper.cpp
  libs/pigment/compositeops/KoAlphaDarkenParamsWrapper.h  libs/pigment/compositeops/KoColorSpaceBlendingPolicy.cpp  libs/pigment/compositeops/KoColorSpaceBlendingPolicy.h
  libs/pigment/compositeops/KoCompositeOpAlphaDarken.h  libs/pigment/compositeops/KoCompositeOpBehind.h  libs/pigment/compositeops/KoCompositeOpClampPolicy.h
  libs/pigment/compositeops/KoCompositeOpCopy2.h  libs/pigment/compositeops/KoCompositeOpCopyChannel.h  libs/pigment/compositeops/KoCompositeOpDestinationAtop.h
  libs/pigment/compositeops/KoCompositeOpDestinationIn.h  libs/pigment/compositeops/KoCompositeOpDissolve.h  libs/pigment/compositeops/KoCompositeOpErase.h
  libs/pigment/compositeops/KoCompositeOpGeneric.h  libs/pigment/compositeops/KoCompositeOpGenericFunctorBase.h  libs/pigment/compositeops/KoCompositeOpGreater.h
  libs/pigment/compositeops/KoCompositeOpMarker.h  libs/pigment/compositeops/KoOptimizedCompositeOpFactory.h  libs/pigment/dithering/KisLabDitherOpFactory.h
  libs/pigment/dithering/KisRgbDitherOpFactory.h
```

Наши файлы рядом (НЕ код Krita; SPDX `GPL-2.0-or-later`, потому что опираются на GPL-часть Krita):

```
  glue/KoColorProfileStorageLite.h    glue/koalphamaskapplicatorfactory_stub.cpp  glue/vt_standard_composite_ops.h
```

### Отклонения от upstream (по файлам)

* `qt/krita/libs/pigment/KoColorSpaceRegistry.cpp` — убраны `KoPluginLoader` (KDE Frameworks)
  и загрузка плагинов цветовых пространств/расширений; вместо `KoColorProfileStorage.h` —
  наше лёгкое хранилище. Регистрируются встроенные пространства Krita: ALPHA8/16/32, LABA16,
  RGBA8, RGBA16.
* `qt/krita/glue/KoColorProfileStorageLite.h` (наш; **удалён в Блоке 9** — заменён настоящим
  `KoColorProfileStorage` Krita, см. §10) — хранилище профилей с тем же именем класса
  и API, что у `KoColorProfileStorage`: список профилей и алиасов, `profilesFor(factory)`,
  `profilesFor(query)` (логика подбора повторяет upstream), `profileByUniqueId` с ленивым
  кешем. Без замка (реестр и так зовёт его под своим `QReadWriteLock`) и без импорта профилей.
* `qt/krita/libs/pigment/colorspaces/KoRgbU8ColorSpace.cpp`, `KoRgbU16ColorSpace.cpp`,
  `KoLabColorSpace.cpp`, `KoAlphaColorSpace.cpp` — вместо `compositeops/KoCompositeOps.h`
  (20+ операций + SIMD-фабрика) и `dithering/*` подключается наш
  `glue/vt_standard_composite_ops.h`: **OVER + ERASE** для RGBA8/RGBA16/LABA16 и те же
  шаблоны Alpha Darken (hard/creamy + clamp) для ALPHA-пространств. Остальные режимы
  наложения — Блок 8 вместе с SIMD-фабрикой.
* `qt/krita/glue/vt_standard_composite_ops.h` (наш) — `vtAddBasicCompositeOps<Traits>()`,
  `vtCreateAlphaDarkenCompositeOp<Traits>()`, `vtCreateAlphaDarkenClampCompositeOp<Traits>()`:
  те же шаблоны pigment Krita, что и в `KoCompositeOps.h`, но без выбора SIMD-реализации.
* `qt/krita/glue/koalphamaskapplicatorfactory_stub.cpp` (наш) — фабрика alpha-mask-применителей
  возвращает `nullptr` (SIMD-реализация требует xsimd и `KoMultiArchBuildSupport.h`; маски
  альфы — Блок 8). Здесь же раньше жили заглушки реестра и `KoFallBackColorTransformation` —
  они удалены: теперь это настоящий код Krita.
* `qt/krita/libs/pigment/KoColorSpace.cpp` — возвращён **upstream-файл без заглушек Блока 6**:
  `toLabA16`/`fromLabA16`, `toRgbA16`/`fromRgbA16`, `*A16Converter`, `createColorConverter`,
  `convertPixelsTo`, `createColorTransformation`, `convertToQImage`, `gamutXYY`,
  `estimatedTRCXYY`, `proofPixelsTo` — снова код Krita. Доказательство цвета
  (`createProofingTransform`) без icc-движка возвращает `nullptr`, как в Krita без движка.
  `gamutXYY()`/`estimatedTRCXYY()` требуют пространства `XYZA/F32` — его зарегистрирует
  Блок 8 вместе с icc.
* `qt/krita/libs/pigment/KoColorSpaceMaths.h` — сохранено отклонение Блока 6: `xor/and/or`
  не определяются на MSVC (`/permissive-` считает их ключевыми словами), вызывающих в порте нет.
* `qt/krita/libs/pigment/colorspaces/KoLabColorSpace.cpp` — **наше отклонение** в
  `toQColor()`/`fromQColor()`: в upstream снимке `CHANNEL_L/A/B/ALPHA` — индексы каналов (0–3),
  но используются как байтовые смещения, поэтому у LABA16 читался/писался только младший байт
  L, а альфа попадала в байт 3 вместо канала 3 (реальные Lab-конверсии в Krita идут через lcms,
  и эта ветка не задействована). В порте каналы читаются и пишутся как `quint16` по индексу
  канала — без этого «простой» движок конверсий (`KoSimpleColorSpace::convertPixelsTo`, идёт
  через `toQColor`/`fromQColor`) превращал Lab в чёрный. Пометка в файле:
  `VibeToon deviation от upstream 3e209ff6`.

### Как подключено

* `qt/src/TileSurface.*` — пространство слоя теперь берётся **из реестра Krita**
  (`KoColorSpaceRegistry::instance()->rgb8()`), владеет им реестр; OVER берётся у самого
  пространства. Новый перегруженный `stampDab(..., const KoColor&, ...)` принимает цвет из
  любого пространства Krita и конвертирует его в пространство слоя
  (`KoColor::convertTo` → `KoColorConversionCache` → «простой» движок), поэтому кисть
  сможет рисовать цветом Lab или RGB16 без отдельного кода.
* `qt/src/CanvasHostWidget.cpp` — цвет оттиска — `KoColor` (значение цвета pigment), а не
  `QColor`: конверсия и композит идут через код Krita.
* Заглушки Блока 6 удалены: `KoColorSpaceRegistry` (наш `qFatal`-стаб), `KoFallBackColorTransformation`
  и 16 заглушек `KoColorSpace.cpp` заменены рабочим кодом Krita.

### Тест (`ctest -R KritaColorsAndRegistry`)

`qt/tests/krita_block7_test.cpp`:

1. **Реестр**: `rgb8()/rgb16()/lab16()/alpha8()` не пусты, размеры пикселей 4/8/8/1 байта,
   `colorSpace("RGBA","U8")` возвращает тот же указатель (ленивое создание + кеш),
   варианты с профилем и без, `colorSpace("NOPE","U8")`/`("RGBA","F64")` — `nullptr`,
   `listKeys()` содержит RGBA/RGBA16/LABA/ALPHA, `profilesFor("RGBA")` не пуст,
   `profileByName()` находит профиль и не находит выдуманный.
2. **`KoColor`**: из `QColor` и из пикселя, `toQColor()` без искажений, `setOpacity`/`opacityU8`,
   представление белого/чёрного в LABA16 (round-trip через 16-битные каналы), `operator==`,
   устойчивость XML-API (`toXML()`/`fromXML()` не падают; разбор `RGBA8`-пикселя из XML
   находит пространство по имени профиля). Значения каналов через XML не проверяются:
   у `KoSimpleColorSpace`, на котором построены наши пространства, `colorToXML`/`colorFromXML`
   — заглушки upstream.
3. **Конверсии**: RGBA8 → RGBA16 → RGBA8 (все каналы ±2, альфа сохраняется),
   RGBA8 → LABA16 → RGBA8 (серый ±6), прозрачный пиксель остаётся прозрачным,
   конверсия «в себя» — копия байтов, массив из трёх пикселей, `createColorConverter()` +
   `transform()`, `KoColorConversionCache::cachedConverter()` переиспользует преобразование
   (тот же указатель), `KoColor::convertTo` туда и обратно сохраняет цвет.
4. **Границы**: `KoColor()` по умолчанию получает пространство реестра (в upstream это
   непрозрачный чёрный `RGBA16` — так и проверяем, без ожидания «прозрачного RGBA8»);
   у RGBA8/RGBA16/LABA16 из реестра есть OVER и ERASE; клиппинг белого.
5. **Холст**: `vt::TileSurface` использует пространство из реестра; оттиск цветом `KoColor`
   из LABA16 конвертируется в RGBA8 слоя (красный остаётся красным); оттиск цветом слоя
   идёт без конверсии.

### Итог прогонов

`Qt skeleton build` на коммите «16-битные каналы в Lab toQColor/fromQColor…» — зелёный,
ctest 9/9; повторный прогон на следующем коммите (эта правка формулировок) подтверждает
стабильность. `Sprint 1 Windows build` запускается только при изменениях вне `qt/`+`docs/`
(фильтр `paths` в `.github/workflows/sprint1-native.yml`); его последний прогон на ветке —
успешный.

### Что осталось за блоком (Блок 8)

* icc-движок (lcms2): `KoColorSpaceEngine` для icc, `KoIccColorSpaceEngine`, `KoColorProfileStorage`
  с загрузкой профилей из файлов, доказательство цвета (`createProofingTransform`),
  `gamutXYY()`/`estimatedTRCXYY()` (нужно пространство `XYZA/F32`).
* SIMD-композитные операции (`KoOptimizedCompositeOpFactory`, xsimd, `KoMultiArchBuildSupport.h`)
  и дайзеринг — остальные режимы наложения (MULTIPLY, SCREEN, ALPHA_DARKEN для RGBA, …).
* Плагины цветовых пространств и остальные пространства Krita (CMYK, GRAY, XYZ, YCbCr,
  F16/F32-варианты), `XYZA`/`rgbF32` для `convertToQImage` в HDR-профиле.

## 8. Блок 8 — ICC на lcms2, XYZA/F32 и полный композит (раунд 31)

Задача блока: подключить ICC/lcms2, `gamutXYY()`/`estimatedTRCXYY()` (им нужно `XYZA/F32`),
расширенный композит (полный набор режимов Krita) и снять ограничения Блоков 6–7.

### Главный результат замера замыкания

Каталог `plugins/color/lcms2engine` в снимке `KDE/krita@3e209ff6` содержит **только
`CMakeLists.txt` и `tests/`** — исходников самого движка (`KoIccColorSpaceEngine`,
`LcmsColorSpace`, `KoIccColorProfile`, 15 пространств `colorspaces/*`) и
`colorprofiles/` в снимке нет, хотя `CMakeLists.txt` плагина их перечисляет. Поэтому
скопировать icc-движок из этого снимка нельзя: он **написан заново** на API pigment
(`KoColorSpaceEngine`, `KoColorConversionTransformation`, `KoColorProfile`), но по той же
архитектуре, что в Krita.

Из самого Krita в блоке взято ровно одно: `compositeops/KoCompositeOps.h` — как
**наш** файл `qt/krita/glue/vt_composite_ops_all.h` (отличается от upstream, см. ниже),
плюс уже скопированные в Блоке 7 `compositeops/*.h` (17 заголовков generic-операций).

### Наши файлы (SPDX-заголовки проставлены)

| Файл | SPDX | Что делает |
| --- | --- | --- |
| `qt/krita/glue/vt_icc.h`, `vt_icc.cpp` | GPL-2.0-or-later | icc-движок `KoColorSpaceEngine` (id `icc`) на lcms2 + `vt::iccConvertPixelsTo`/`vt::iccSupports`/`vt::iccConversionCount` |
| `qt/krita/glue/vt_xyz_f32_colorspace.h`, `.cpp` | GPL-2.0-or-later | `XYZA/F32` (D65) на `KoSimpleColorSpace<KoXyzF32Traits>`, матрицы sRGB↔XYZ |
| `qt/krita/glue/vt_composite_ops_all.h` | **LGPL-2.1-or-later** | копия `compositeops/KoCompositeOps.h` без SIMD-фабрики: полный набор режимов наложения (`addStandardCompositeOps`) |
| `qt/tests/krita_block8_test.cpp` | GPL-2.0-or-later | тест `KritaIccAndGamut` |

Правки скопированных файлов Krita (помечены в файлах):
`KoColorSpaceRegistry.cpp` (регистрация icc-движка и `XYZA/F32`),
`KoRgbU8ColorSpace.cpp`/`KoRgbU16ColorSpace.cpp`/`KoLabColorSpace.cpp`
(`addStandardCompositeOps` вместо нашего минимума OVER+ERASE),
`qt/src/TileSurface.cpp` (конверсия цвета кисти через ICC-слой).

### Зависимость: lcms2

* CI: vcpkg-пакет `lcms` (`x64-windows`) ставится в том же шаге, что boost/eigen
  (`.github/workflows/qt-build.yml`), вывод — в лог check-run.
* `qt/CMakeLists.txt`: `find_path(lcms2.h)` + `find_library(lcms2)`, интерфейсная цель
  `vt-lcms` (`VT_HAVE_LCMS2=1`, инклуды и линковка). Если библиотеки нет — сборка
  **не падает**: `vt::iccAvailable()` возвращает `false`, ICC-слой выключен, работает
  «простой» движок Krita (в CI lcms стоит, и тест это проверяет).
* Лицензия lcms2 — MIT (см. `THIRD_PARTY_NOTICES.txt` п.20 и `docs/qt/license-and-qt.md` §7).

### Отклонения от upstream (по файлам)

* `qt/krita/glue/vt_composite_ops_all.h` — копия `KoCompositeOps.h`, из которой убраны
  `#include "KoOptimizedCompositeOpFactory.h"` и все специализации
  `_Private::OptimizedOpsSelector` (они звали SIMD-фабрику, а она требует генерируемый
  `KoMultiArchBuildSupport.h` и xsimd). Работают generic-шаблоны — как в Krita на платформах
  без SIMD; набор режимов и математика те же.
* `qt/krita/glue/vt_icc.cpp` — движок написан заново (исходников плагина в снимке нет).
  Важная деталь: LABA16 в Krita хранится в **устаревшей** 8-битной кодировке Lab
  (L в шкале 0..255·257, a/b со смещением `0x8000`), а lcms ждёт ICC-Lab
  (L* 0..100 ↔ 0..65535). Поэтому для холста ICC-слой берёт только RGBA-пары
  (`vt::iccSupports`), а Lab по-прежнему конвертирует `KoColor::convertTo`;
  `vt::iccConvertPixelsTo` умеет LabA16 лишь в ICC-кодировке (это проверяет тест).
  Профили: настоящий ICC берётся из `KoColorProfile::rawData()`, иначе подставляются
  стандартные профили модели (`cmsCreate_sRGBProfile` для RGBA-пространств порта —
  они «unmanaged», `cmsCreateLab4Profile` для LABA16, `cmsCreateXYZProfile` для XYZA).
  Своего хранилища профилей движок не ведёт: `addProfile()`/`getProfile()` возвращают
  `nullptr`, поэтому реестр профилей работает как в Блоке 7. Soft-proofing
  (`createColorProofingTransformation`) не реализован — остаётся на следующий блок.
* `qt/krita/glue/vt_xyz_f32_colorspace.cpp` — `XYZA/F32` собран на `KoSimpleColorSpace`
  (в Krita это `XyzF32ColorSpace` из lcms2engine с icc-профилем). Матрицы sRGB↔XYZ D65 —
  стандартные (IEC 61966-2-1), точность float. Регистрируется в реестре рядом со
  встроенными пространствами.
* Заглушка `glue/koalphamaskapplicatorfactory_stub.cpp` осталась: SIMD-применители масок
  по-прежнему не переносятся (нужны xsimd + `KoMultiArchBuildSupport.h`).

### Как подключено к цвету и холсту

* `KoColorSpaceRegistry::init()` регистрирует движок `icc` (если lcms есть) и фабрику
  `VtXyzF32ColorSpaceFactory` → `registry->colorSpace("XYZA","F32")` работает,
  а значит работают `KoColorSpace::gamutXYY()` и `estimatedTRCXYY()` — это код Krita.
* Композит: RGBA8/RGBA16/LABA16/ALPHA регистрируют **полный** generic-набор Krita
  (MULTIPLY, SCREEN, DARKEN, LIGHTEN, DIFFERENCE, ADD, SUBTRACT, BURN, DODGE, OVERLAY,
  Alpha Darken, OVER, ERASE, COPY, …) — вместо прежнего минимума OVER+ERASE.
* `vt::TileSurface::stampDab(..., const KoColor&, ...)`: цвет кисти из другого пространства
  конвертируется ICC-слоем (`vt::iccConvertPixelsTo`), а если пара пространств им не
  поддержана (например `ALPHA8`) — откат на `KoColor::convertTo` (система конверсий Krita).
  Лабораторный красный на холсте остаётся красным и непрозрачным.

### Тест (`ctest -R KritaIccAndGamut`)

`qt/tests/krita_block8_test.cpp`:
1. ICC: `vt::iccAvailable()` (lcms2 собран), движок `icc` в `KoColorSpaceEngineRegistry`,
   `supportsColorSpace` для RGBA/U8 и LABA/U16 (и отказ для ALPHA/U8);
2. lcms-конверсии: RGBA8 → LABA16 для sRGB-красного (L*≈54, a*>60, b*>40, альфа 255,
   Lab читается в ICC-кодировке), обратно LABA16 → RGBA8 (красный ±12), серый остаётся
   серым и не окрашивается, счётчик `vt::iccConversionCount()` растёт — конверсия
   действительно идёт через lcms;
3. границы: неподдержанная пара / `nullptr` / 0 пикселей → `false`;
4. `XYZA/F32`: зарегистрировано (16 байт, 4 канала), белый RGB → XYZ (Y≈1.0, X≈0.9505,
   Z≈1.089), `gamutXYY()` на RGBA8 даёт 125 точек в [0,1] с белой точкой D65,
   `estimatedTRCXYY()` — 33 точки;
5. композит: наличие MULTIPLY/SCREEN/DARKEN/DIFF/ADD/BURN/DODGE у RGBA8/RGBA16/LABA16,
   математика (128 на белом = 128 для MULTIPLY, 128+128 → 193 для SCREEN, |200−50| = 150
   для DIFF, min(200,80) = 80 для DARKEN), OVER не сломан, MULTIPLY на RGBA16;
6. холст: оттиск `vt::TileSurface` цветом LABA16 — Lab конвертирует сам Krita
   (ICC-слой — только RGBA), пиксель красный и непрозрачный.

### Что осталось за блоком (Блок 9)

* SIMD-композит (`KoOptimizedCompositeOpFactory`, xsimd, `KoMultiArchBuildSupport.h`),
  дайзеринг (`dithering/*`) и SIMD-применители масок альфы вместо заглушки.
* ICC-профили из файлов и `KoColorProfileStorage` с импортом (`KoIccColorProfile`,
  `colorprofiles/*`), soft-proofing (`createProofingTransform`, `proofPixelsTo`),
  `KoColorSpaceRegistry::profileFor()` с генерацией профилей.
* Остальные пространства Krita (CMYK, GRAY, YCbCr, F16/F32-варианты), плагины пространств,
  `KoColorDisplayRendererInterface` для показа цвета в UI.

## 9. Сквозная проверка холста: тайлы на экран, отмена, зум/панорама (раунд 32)

Этот раунд — не новый перенос кода, а **проверка сквозного пути** Блоков 1–8 и замыкание
найденных разрывов. На входе было: ввод → очередь штрихов → оттиски → тайлы, и всё это
работало, но **на экран тайлы не выводились**, а отмена не гарантировала, что с экрана
исчезнут именно пиксели отменённого штриха.

### Найденные разрывы (и что исправлено)

| Разрыв | Было | Стало |
| --- | --- | --- |
| тайлы → экран | `CanvasHostWidget::paintEvent` рисовал **список оттисков** эллипсами фиксированного цвета `QColor(0x6E,0x9A,0xD0,160)`; `TileSurface` на экран не попадал вообще | `TileSurface::toImage()` читает пиксели из `KisTiledDataManager` (`readBytes`), `paintEvent` выводит этот кадр через зум/панораму |
| цвет кисти | `paintNewDabsIntoTiles()` создавал `KoColor(QColor(20,20,24,255))` константой в коде | `vt::CanvasPipeline::setPaintColor()` хранит `KoColor` пространства слоя; цвет выбирается в панели над холстом (`QColorDialog`) |
| режим наложения | всегда `COMPOSITE_OVER` (поле `overOp` внутри `TileSurface`) | `TileSurface::setCompositeOp()` + `CanvasPipeline::setBlendMode()`; в панели — список id Krita (`normal` = OVER, `behind`, `multiply`, `screen`, `overlay`, `darken`, `lighten`, `erase`, `add`), отфильтрованный по реально зарегистрированным у пространства. Неизвестный id отвергается: Krita на него молча подставляет OVER |
| масштаб и панорама | `InputRouter::wheel()` — заглушка, жест `canvas.pan` только писал текст в статус; трансформации координат не было | `vt::CanvasView`: зум колесом вокруг курсора (`zoomAt`), панорама `Space+ЛКМ` реально сдвигает вид (`panBy`), `screenToCanvas`/`canvasToScreen`, `visibleCanvasRect()`, `reset()` |
| обновление кадра | после каждого события — полный `update()` | конвейер копит прямоугольник «грязи», холст перерисовывает только его (`updateFromPipeline()`), после отмены — по перерисованному слою |
| отмена/undo | `UNDO` уходил в `CommandBus` и откладывался; Esc делал полный `clearAll()` + перерисовку | Esc — канцел-джоб очереди; `undoLastStroke()` снимает последний завершённый штрих по диапазону оттисков и перерисовывает слой; `UNDO` сначала пробует холст, и только потом шину команд |

### Новые файлы (наши, не Krita)

| Файл | SPDX | Назначение |
| --- | --- | --- |
| `qt/src/CanvasPipeline.h/.cpp` | `GPL-3.0-or-later` (как `vibetoon-qt.exe`) | сквозной путь без GUI: очередь штрихов → оттиски → тайлы → кадр, цвет, режим наложения, отмена и undo |
| `qt/src/CanvasView.h/.cpp` | `GPL-3.0-or-later` | зум/панорама и перевод координат холст↔экран |
| `qt/tests/canvas_pipeline_test.cpp` | `GPL-3.0-or-later` | ctest `KritaCanvasPipeline` |

Скопированных файлов Krita в этом раунде **нет** — только наши классы поверх уже
перенесённого кода. Поэтому `THIRD_PARTY_NOTICES.txt` не меняется, а в
`docs/qt/license-and-qt.md` §7 добавлена одна строка о раунде 32.

### Что делает конвейер

* `beginStroke/extendStrokeTo/finishStroke` — те же джобы `init/dab/finish`, что и раньше,
  но стратегией владеет конвейер, а не виджет;
* `paintNewDabsIntoTiles()` ставит в тайлы только новые оттиски (`stampDab` с `KoColor`);
* `renderImage(rect)` = `TileSurface::toImage(rect)`: `QImage::Format_ARGB32` без пересчёта
  каналов, потому что RGBA8 Krita лежит в памяти как **B, G, R, A** (структура
  `KoBgrU8Traits`), а это ровно раскладка ARGB32 на little-endian (Windows x64);
* `takeDirtyRect()` — объединение `TileSurface::dabRect()` всех новых оттисков;
* `cancelStroke()` — канцел-джоб снимает оттиски штриха, затем `rebuildTilesFromDabs()`;
* `undoLastStroke()` — снимает диапазон оттисков последнего завершённого штриха и
  перерисовывает слой. В Krita для этого есть `KUndo2Command` + memento тайлов; у нас
  memento играет список оттисков (полная перерисовка слоя, дешевле по коду, дороже по
  времени на длинных сессиях).

### Тест (`ctest -R KritaCanvasPipeline`)

10 групп проверок: пустой конвейер (0 оттисков, режим `normal` = OVER, список режимов);
штрих через очередь (init/dab/finish, очередь пуста, оттиски = дошедшие до тайлов);
пиксели в тайлах и в кадре (цвет и альфа, прозрачность вне штриха, размер кадра);
«грязь» (накрывает штрих, `takeDirtyRect()` очищает); смена цвета через `KoColor`
(новый штрих красный, старый не изменился); `multiply` на серой подложке (белый её не
меняет, красный оставляет R = 128, G = 0) и отказ неизвестного id; отмена текущего штриха (пиксели исчезли из слоя и из кадра,
счётчики не поехали); undo двух штрихов по одному; `CanvasView` (зум держит точку под
курсором, панорама, взаимная обратимость координат, сброс вида); серия из пяти штрихов
без зависших состояний и с полной очисткой через undo.

### Что осталось за раундом

* Полного стека undo/redo нет: redo не реализован, отмена работает на уровне штриха и
  только для штрихов текущей сессии; memento тайлов Krita не перенесён.
* Нет поворота/зеркал холста (`KisCoordinatesConverter` Krita), ограничение зума 5 %–3200 %.
* Кадр собирается на CPU (`QImage`) и уходит в `QPainter`; DXGI-вывод (Блок 11) и
  композит нескольких слоёв (`KisLayerComposition`) по-прежнему впереди.

## 10. Блок 9 — ICC-профили из файлов, дайзеринг, GRAYA/U8 (раунд 33)

План §11 (до этого блока — §10) обещал SIMD-композит, дайзеринг, ICC-профили из файлов и
остальные пространства. Что из этого есть в снимке `KDE/krita@3e209ff6`:

| Тема | Что есть в снимке | Что сделано в порте |
| --- | --- | --- |
| ICC-профили из файлов | `KoColorProfile`/`KoColorProfileStorage` в `libs/pigment`, `colorprofiles/KoDummyColorProfile`; сам `KoIccColorProfile` — только в `plugins/color/lcms2engine`, а там один `CMakeLists.txt` | скопирован **настоящий** `KoColorProfileStorage.{h,cpp}` (вместо заглушки Блока 7); чтение `.icc/.icm` написано на lcms2 — `vt::IccFileProfile : KoDummyColorProfile` + `vt::loadIccProfileFile()` + регистрация в реестре |
| Дайзеринг | `KisDitherMaths.h`, `KisDitherOp.h`, `KisDitherOpImpl.h`, `dithering/KisRgbDitherOpFactory.h` — всё уже было в репозитории с Блоков 6–8 | `vt::ensureDitherOps()`/`vt::ditherRowRgba16ToRgba8()` + `TileSurface::setDitheringEnabled()`: 16-битный цвет оттиска переводится в 8 бит операцией Krita (Bayer/blue noise) |
| Дополнительные пространства | `colorspaces/` содержит только Alpha, Lab, RgbU8/U16, Simple; GRAY/CMYK/YCbCr есть лишь как **трейты** (`KoGrayColorSpaceTraits.h`, `KoCmykColorSpaceTraits.h`, `KoYcbcrColorSpaceTraits.h`) и математика (`KoCmykColorSpaceMaths.h`) | собран **GRAYA/U8** на `KoSimpleColorSpace<KoGrayU8Traits>` + общие операции наложения Krita; конверсии идут через «простой» движок (toQColor/fromQColor) |
| SIMD-композит | `KoOptimizedCompositeOpFactory.h`/`KoAlphaMaskApplicatorFactory.h` — только заголовки; нужны xsimd и генерируемый CMake Krita `KoMultiArchBuildSupport.h`; `.cpp` фабрик в снимке нет | **не переносится**: порт остаётся на скалярном пути композита Krita (`KoCompositeOp::composite`), это зафиксировано в «что осталось» |

### Скопированные файлы Krita (Блок 9)

| Файл | SPDX | Изменения |
| --- | --- | --- |
| `qt/krita/libs/pigment/KoColorProfileStorage.h` | `GPL-2.0-or-later` (2017 Dmitry Kazakov) | как есть |
| `qt/krita/libs/pigment/KoColorProfileStorage.cpp` | `GPL-2.0-or-later` | как есть |

Наше отклонение Блока 7 (`qt/krita/glue/KoColorProfileStorageLite.h`) **удалено**: реестр
теперь держит профили в настоящем хранилище Krita, и оно же владеет ими (удаляет в
деструкторе), как в upstream. В `KoColorSpaceRegistry.cpp` снят комментарий об отклонении
и добавлена регистрация фабрики GRAYA/U8.

### Наши файлы (SPDX `GPL-2.0-or-later`)

| Файл | Назначение |
| --- | --- |
| `qt/krita/glue/vt_icc_profile.{h,cpp}` | чтение ICC из памяти и файла через lcms2, `IccFileProfile : KoDummyColorProfile` (`valid()`, `rawData()`, `uniqueId()` = MD5, `version()` из заголовка, описание из `cmsInfoDescription`), регистрация в реестре (`vt::registerIccProfileFile`), счётчик загрузок |
| `qt/krita/glue/vt_dither.{h,cpp}` | `ensureDitherOps()` (только RGBA8/RGBA16: dither-операции Krita типизированы `KoBgrU8Traits`/`KoBgrU16Traits`), `hasDitherOp()`, `ditherRowRgba16ToRgba8()`, `ditherMaskValue()` |
| `qt/krita/glue/vt_gray_u8_colorspace.{h,cpp}` | GRAYA/U8: каналы Gray+Alpha, `fromQColor`/`toQColor` по Rec.709, общие операции наложения Krita, фабрика для реестра |
| `qt/tests/krita_block9_test.cpp` | ctest `KritaIccDitherAndGray` |

### Как это связано с `KoColor`, `TileSurface` и `CanvasPipeline`

* **`KoColor`**: профиль из файла после `vt::registerIccProfileFile()` доступен как обычный
  `const KoColorProfile*` (`profileByName`, `profilesFor`), а `KoColor(color, space)`
  конвертирует через систему конверсий Krita (ICC-движок Блока 8 или «простой» движок).
  Важное ограничение снимка: `rgb8(profile)` возвращает **неуправляемое** пространство —
  фабрика `KoRgbU8ColorSpace` профиль не учитывает (managed-пространства Krita приходят из
  плагина `plugins/color/lcms2engine`); профиль остаётся в реестре, а его ICC-данные
  применяет наш ICC-движок через `rawData()`. Тест это фиксирует и печатает INFO. GRAYA/U8 — ещё одно пространство для `KoColor`: конверсии
  `RGBA8→GRAYA8`, `LABA16→GRAYA8` и обратно идут штатной системой конверсий.
* **`TileSurface`**: `setDitheringEnabled(true)` включает дайзеринг для оттисков, чей
  `KoColor` пришёл из 16-битного пространства: цвет переводится в RGBA16 и построчно
  раскладывается в RGBA8 dither-операцией Krita (Bayer по умолчанию, blue noise по выбору).
  Оттиск серым `KoColor` из GRAYA/U8 конвертируется в RGBA8-слой системой конверсий.
* **`CanvasPipeline`/`CanvasHostWidget`**: `setDitheringEnabled()`/`ditheringEnabled()`
  прокинуты до панели над холстом (чекбокс «Дайзеринг») и в строку состояния.

### Тест (`ctest -R KritaIccDitherAndGray`)

5 групп: (1) настоящее хранилище профилей — «default» на месте; (2) ICC из памяти и из файла:
имя, описание, версия, `rawData()`, `uniqueId()` (MD5, 16 байт), счётчик загрузок;
(3) регистрация в реестре + `profileByName` + `rgb8(profile)` и QColor↔KoColor на профиле;
(4) границы: пустые данные, короткий файл (40 байт), мусор (512 байт), отсутствующий файл,
пустой путь — nullptr и текст ошибки; (5) дайзеринг: маска 0..65535 и период 64, операции на
RGBA16/RGBA8, отказ для LABA16, нулевая ширина и nullptr, применение в слое (16-битный
32768 → 2+ значения, разница ≤ 1, среднее 127.5, без дайзеринга — однородный 128, для
8-битного источника изменений нет); (6) GRAYA/U8: id/каналы/глубина, Rec.709 для красного
(54) и зелёного (182), альфа, конверсии RGBA8/LABA16 → GRAYA8, оттиск серым на холсте,
композит OVER, `clone()`.

### Что осталось за блоком

* **SIMD-композит**: `KoOptimizedCompositeOpFactory`/`KoAlphaMaskApplicatorFactory` нельзя
  собрать без xsimd и генерируемого Krita `KoMultiArchBuildSupport.h` — порт остаётся на
  скалярном композите Krita. Это единственный пункт плана §11, который переносится не кодом.
* **ICC-профили как классы пространств** (`KoIccColorProfile`, `LcmsColorSpace`): без
  плагина `plugins/color/lcms2engine` их нет; сейчас файловый профиль — `KoColorProfile` с
  `rawData()`, который читает наш ICC-движок.
* **Soft-proofing** (`createProofingTransform`, `proofPixelsTo`) и профили CMYK/GRAY/YCbCr
  в качестве полноценных пространств Krita.
* **Остальные дайзеринг-фабрики** (`KisCmykDitherOpFactory.h` и др.) в снимке лежат без
  `.cpp` и определяют тот же шаблон `addStandardDitherOps()`, поэтому в один TU их
  включать нельзя — для холстов RGBA их и не нужно.

## 11. План следующих блоков

Порядок выбран так, чтобы каждый блок был **собираемым и проверяемым** без библиотек
Krita (`kritaimage`, `pigment`, `kritaui`): сначала берём подсистемы, у которых зависимости —
только Qt и уже скопированный слой.

### Блок 6 — сделан (тайлы и цвет/пигмент)

См. §6: тайлы 64×64 и композит OVER работают на коде Krita, ctest `KritaTilesAndPigment`.

### Блок 7 — сделан (цвет: `KoColor`, реестр, конверсии)

См. §7: значения цвета и конверсии между пространствами — на коде Krita, ctest
`KritaColorsAndRegistry`. Заглушки Блоков 6 (реестр, конверсии, `KoFallBackColorTransformation`)
удалены и заменены настоящей логикой Krita.

### Блок 8 — сделан (ICC на lcms2, XYZA/F32, полный композит)

См. §8: у реестра появился icc-движок на lcms2, `gamutXYY()`/`estimatedTRCXYY()` работают
на `XYZA/F32`, композит — полный generic-набор Krita; ctest `KritaIccAndGamut`.

### Блок 9 — сделан (ICC-профили из файлов, дайзеринг, GRAYA/U8)

См. §10: настоящее `KoColorProfileStorage` Krita, загрузка `.icc/.icm` на lcms2, дайзеринг
Krita для 16→8 бит и пространство GRAYA/U8; ctest `KritaIccDitherAndGray`. SIMD-композит
не перенесён: в снимке нет xsimd/`KoMultiArchBuildSupport.h` и `.cpp` фабрик — остались
soft-proofing, профили CMYK/YCbCr и SIMD-применители масок.

### Блок 10 — сделан (стабилизатор штриха и кривые давления/скорости)

См. §12: скопированы `KisStabilizerDelayedPaintHelper` и `KisStabilizedEventsSampler`
(отложенная очередь на 20 мс и «размазывание» событий по времени), целиком перенесён
`KisCubicCurve` (сплайн на `Eigen::SparseLU`), а математика `KisCurveOption`/`KisDynamicSensor*`
и `KisSpeedSmoother` реализована адаптерами в `qt/krita/glue`. Наш слой —
`vt::StrokeStabilizer` (сэмплер + помощник + окно усреднения) и кривые в
`vt::BrushPreset::BrushSpacingSettings` → `dabSize()`/`spacing()`; ctest
`KritaStabilizerAndCurves`. Не перенесены: `KisSmoothingOptions` (режимы Simple/Weighted/
PixelPerfect), `KisCurveWidget` (редактор точек) и `boost::circular_buffer`.

### Блок 11 — Qt-холст и DXGI-вывод (реализация в раунде 60)

Тайловый вывод `TileSurface` расширен стеком `LayerStack`; `CanvasPipeline` пишет в активный
слой, кадр сводится снизу вверх, а stroke undo/redo работает на memento
`KisTiledDataManager`. `CanvasHostWidget` передаёт готовый кадр на отдельный DXGI flip-model
child HWND (Windows); при недоступности DXGI использует QPainter. Тест `KritaLayersUndoDxgi`
проверяет слойную композицию, макрокоманды и восстановление тайлов undo/redo. Границы и
состав реализации — §14.

## 12. Блок 10 — стабилизатор штриха и кривые давления/скорости (раунд 41)

План §11 обещал «стабилизатор и кривые». В снимке `KDE/krita@3e209ff6` это три независимые
вещи, и они разошлись по разным местам:

| Тема | Что есть в снимке | Что сделано в порте |
| --- | --- | --- |
| Отложенная отрисовка | `libs/ui/tool/KisStabilizerDelayedPaintHelper.{h,cpp}` (2016 Alvin Wong) — `QObject` + `QTimer` 20 мс + `QQueue<TimedPaintInfo>` | скопирован **как есть** (единственная правка — ничего не правилось, файл компилируется без KDE) |
| «Размазывание» событий | `libs/ui/tool/kis_stabilized_events_sampler.{h,cpp}` (2016 Dmitry Kazakov) — растягивает пришедшие события пера на число тиков и интерполирует `KisPaintInformation::mix` | скопирован **как есть**; `boost::iterator_facade` — заголовочный, `boost-utility` уже стоит в CI |
| Кривая «вход → выход» | `libs/image/kis_cubic_curve.{h,cpp}` + `kis_cubic_curve_spline.h` (2005–2024) — кубический сплайн `Eigen::SparseLU`, `floatTransfer(256)`, `interpolateLinear`, строка пресета | скопирован **как есть**; сверху наш тонкий адаптер `qt/krita/glue/vt_cubic_curve.h` |
| Математика опции | `plugins/paintops/libpaintop/KisCurveOption.{h,cpp}` + `KisCurveOptionData*` + `sensors/KisDynamicSensor*` | перенесена **только математика** в `qt/krita/glue/vt_curve_option.{h,cpp}` и `vt_dynamic_sensors.{h,cpp}` |
| Скорость пера | `libs/ui/tool/kis_speed_smoother.{h,cpp}` + `libs/global/KisFilteredRollingMean.{h,cpp}` | переписано без `boost::circular_buffer` и `KisConfig` — `qt/krita/glue/vt_speed_smoother.{h,cpp}` |
| Режимы сглаживания | `libs/ui/tool/kis_smoothing_options.{h,cpp}` (`Simple`/`Weighted`/`PixelPerfect`/`Stabilizer`) | **не перенесены**: реализован только режим STABILIZER — ровно то, что дают два скопированных класса |
| Редактор кривых | `libs/ui/widgets/kis_curve_widget.{h,cpp}` (~400 строк UI + `KisCurveOptionWidget`) | **не перенесён** (см. отклонения): кривые в интерфейсе задаются заготовками в родном формате строки Krita |

Почему `KisCurveOption` не скопирован целиком: его конструктор принимает `KisCurveOptionData`,
а тот тянет `KisPropertiesConfiguration` (XML-свойства paintop'а), `kis_paintop_option.h`
(UI) и `KisKritaSensorPack` с фабриками `KoID`. Перенос всей цепочки — это весь paintop'ный
слой Krita. Поэтому перенесена **только арифметика** (`ValueComponents::sizeLikeValue()`,
`rotationLikeValue()`, агрегация по `curveMode`, формулы сенсоров), а данные задаются
строками и полями — см. отклонения.

### Скопированные файлы Krita (Блок 10)

| Файл | SPDX | Изменения |
| --- | --- | --- |
| `qt/krita/libs/ui/tool/KisStabilizerDelayedPaintHelper.h` | `GPL-2.0-or-later` (2016 Alvin Wong) | как есть |
| `qt/krita/libs/ui/tool/KisStabilizerDelayedPaintHelper.cpp` | `GPL-2.0-or-later` | как есть |
| `qt/krita/libs/ui/tool/kis_stabilized_events_sampler.h` | `GPL-2.0-or-later` (2016 Dmitry Kazakov) | как есть |
| `qt/krita/libs/ui/tool/kis_stabilized_events_sampler.cpp` | `GPL-2.0-or-later` | как есть |
| `qt/krita/libs/image/kis_cubic_curve.h` | `GPL-2.0-or-later` (2005 C. Boemann, 2009 Dmitry Kazakov, 2010 Cyrille Berger) | как есть |
| `qt/krita/libs/image/kis_cubic_curve.cpp` | `GPL-2.0-or-later` | как есть |
| `qt/krita/libs/image/kis_cubic_curve_spline.h` | `GPL-2.0-or-later` (2024 Deif Lou и др.) | как есть |

Каталоги повторяют дерево Krita, поэтому следующий блок можно сравнивать с upstream без
догадок. `KisStabilizerDelayedPaintHelper` — `QObject` с `Q_OBJECT`: moc собирает
`CMAKE_AUTOMOC ON` (он включён в `qt/CMakeLists.txt` с Блока 1), отдельный moc-файл не нужен.

### Наши файлы (SPDX `GPL-2.0-or-later`)

| Файл | Назначение |
| --- | --- |
| `qt/krita/glue/vt_cubic_curve.h` | адаптер кривой: `vt::CubicCurve` = `KisCubicCurve`, `defaultCurveString()`, `curveFromString()` (пустая строка — штатный «кривой нет», а не ассерт), `curveToString()`, `curveValue()` |
| `qt/krita/glue/vt_curve_math.h` | `scalingToAdditive` / `additiveToScaling` (`KisDynamicSensor`) и `wrapValue` (`KisAlgebra2D`) с защитой от вырожденного окна |
| `qt/krita/glue/vt_curve_option.{h,cpp}` | `vt::CurveOption` — порт `KisCurveOption`: `ValueComponents`, `sizeLikeValue()`, `rotationLikeValue()`, `curveMode` 0…4, список активных сенсоров в порядке upstream, длины fade/distance/time; копируется как значение (в `KisCurveOption` копирования нет) |
| `qt/krita/glue/vt_dynamic_sensors.{h,cpp}` | 16 сенсоров Krita (`pressure`, `pressurein`, `speed`, `fade`, `distance`, `time`, `drawingangle`, `rotation`, `xtilt`, `ytilt`, `ascension`, `declination`, `perspective`, `tangentialpressure`, `fuzzy`, `fuzzystroke`) с формулами `value()` и преобразованиями кривой `parameter()` |
| `qt/krita/glue/vt_speed_smoother.{h,cpp}` | `vt::SpeedSmoother` (порт `KisSpeedSmoother`: 3 сэмпла, минимальная дистанция 5 px, сглаженный интервал) и `vt::FilteredRollingMean` (замена `KisFilteredRollingMean`) без `boost::circular_buffer` |
| `qt/src/StrokeStabilizer.{h,cpp}` | наш стабилизатор: сэмплер + помощник + окно усреднения (`stabilizerDeque`), `start`/`addEvent`/`tick`/`pumpDelayed`/`flush`/`cancel`, колбэки `paintLine`/`updateOutline` |
| `qt/tests/krita_block10_test.cpp` | ctest `KritaStabilizerAndCurves` |

### Отклонения от upstream (по файлам)

1. **`KisCurveOptionData`/`KisKritaSensorPack`/`KisSensorData` не перенесены.** Причина —
   `KisPropertiesConfiguration`, XML-префиксы опций paintop'а и `KoID`. Следствия:
   * порядок сенсоров не задаётся фабрикой `generateSensors()`, а приходит списком
     (`vt::CurveOption::setActiveSensors()`); **порядок обхода сохранён** (pressure,
     pressurein, tangentialpressure, drawingangle, xtilt, ytilt, ascension, declination,
     rotation, fuzzy, fuzzystroke, speed, fade, distance, time, perspective) — он влияет на
     float-арифметику суммы/произведения;
   * длины сенсоров fade/distance/time — поля с дефолтами Krita (1000 оттисков, 30 px, 30 мс);
   * `vt::CurveOption` **копируется** (в upstream `KisCurveOption` живёт в paintop'е и не
     копируется): `vt::BrushPreset` — значение, он копируется при смене пресета. Сенсоры при
     копировании пересобираются, указатели не делятся.
2. **`KisConfig` не перенесён.** Все параметры — поля с сеттерами. Значения по умолчанию:
   * `sampleTime = 20` мс (в Krita `KisConfig::stabilizerSampleSize()` — 50 мс на Windows и
     15 мс на остальных платформах; 20 мс при 60 кадрах в секунду — «один тик на кадр»);
   * `smoothingWindow = 10` (в Krita длина окна — `qRound(smoothnessDistanceMax)` = 50
     «сэмплов»; 50 точек окна дают заметное отставание линии от пера, а отдельных режимов
     сглаживания у нас нет);
   * отложенная отрисовка включена (как `stabilizerDelayedPaint()` в Krita), но сам
     стабилизатор по умолчанию **выключен**: включение не должно менять поведение Блоков 2–9.
3. **Таймер помощника не запускается сам по себе в конвейере.** В Krita
   `KisStabilizerDelayedPaintHelper` крутит свой `QTimer` 20 мс и выдаёт линии из таймера;
   `KisToolFreehandHelper` дополнительно зовёт `paintSome()` из обработчика ввода
   («tricky source for a relatively stable 7 ms timer»). У нас ровно так же:
   * GUI (`CanvasHostWidget`) крутит свой `QTimer` 20 мс и зовёт `CanvasPipeline::stabilizerTick()`,
     который делает оба шага — `StrokeStabilizer::tick()` (опрос сэмплера) и
     `pumpDelayed()` (`paintSome()` помощника);
   * в ctest цикл событий не нужен: те же два шага вызываются вручную, поэтому путь
     «ввод → пиксели» остаётся синхронным и проверяемым.
   `tick()` намеренно **не** вызывает `paintSome()` сам: в upstream так сделано, иначе
   отложенная очередь опустошалась бы на каждом событии пера и задержки бы не было.
4. **`KisSmoothingOptions` не перенесён**: нет режимов `Simple`/`Weighted`/`PixelPerfect`,
   нет `delayDistance`/`useScalableDistance`/`tailAggressiveness`/`smoothPressure`
   (`stabilizerPollAndPaint` в upstream отбрасывает точки ближе `delayDistance / zoom` —
   у нас этот фильтр не реализован, точки проводятся все).
5. **`KisCurveWidget` не перенесён** (это UI: `QWidget`, `QSpinBox`, компрессор сигналов,
   IO-контролы). Поэтому в панели кисти кривые выбираются из заготовок, записанных в родном
   формате `KisCubicCurve` (`0,0;0.5,0.3;1,1;`); любую другую строку из файла пресета панель
   показывает отдельным пунктом списка. Точки кривой не редактируются мышью.
6. **`boost::circular_buffer` заменён** на `QVarLengthArray` с ручным вытеснением: в CI
   ставится `boost-utility`/`-optional`/`-random`/`-accumulators`; `boost-circular-buffer`
   пришёл бы как транзитивная зависимость `boost-accumulators`, но зависеть от транзитивного
   порта — плохая идея. Формулы `KisSpeedSmoother` и `KisFilteredRollingMean` сохранены
   (включая «отбрасывать по половине хвоста `1 - effectivePortion`»).
7. **Давление и скорость — две опции, а не одна.** В Krita оба сенсора живут в одной опции
   `Size` и агрегируются по `curveMode` (по умолчанию — произведение). У нас в пресете две
   отдельные кривые (`pressureSizeCurve`, `speedSizeCurve`), поэтому произведение считается
   в `BrushPreset::pressureScale()`. Порог нормировки скорости — `speedNormValue` (30 px/мс,
   как `maxAllowedSpeedValue` в `KisPaintingInformationBuilder`).
8. **`KisStabilizerDelayedPaintHelper` не правился вообще** — это редкость в этом порте,
   и тест проверяет именно upstream-поведение («в голове очереди всегда остаётся точка»).

### Интеграция: `CanvasHostWidget` → `StrokeStabilizer` → `StrokeQueue`

* `CanvasHostWidget::beginStrokeAt/extendStrokeTo/finishStrokeAt(pos, pressure)` — перегрузки
  с давлением пера; `MainWindow::eventPressure()` берёт его из `QTabletEvent::pressure()`
  (мышь и тач дают 1.0). Давление уходит в `CanvasPipeline::*InputStroke(pos, pressure, timeMs)`.
* Если стабилизатор выключен (по умолчанию), `CanvasPipeline` идёт прежним путём:
  `beginStroke`/`extendStrokeTo`/`finishStroke` — поведение Блоков 2–9 без изменений.
* Если включён: точка уходит в `vt::StrokeStabilizer`, а его колбэк `paintLine(from, to)`
  превращается в **один dab-джоб** очереди штрихов (`PaintStrokeStrategy::createDabData()`),
  то есть оттиски ставят те же KisDistanceInformation/paintLine, что и раньше, только по
  сглаженной траектории. Хвост штриха дорисовывается `flush()` **до** finish-джоба, а
  отдельный «сырой» оттиск в последней точке не ставится (`finishStroke(pos, addFinalDab=false)`).
* `cancelStroke()` снимает и «хвост»: сначала `StrokeStabilizer::cancel()`, затем
  cancel-джоб очереди и `rebuildTilesFromDabs()` — отложенные точки после Esc не дорисуются.
* Выключение стабилизатора посреди штриха не рвёт линию: «хвост» дорисовывается, штрих
  остаётся открытым, остаток жеста идёт прямым путём.
* Кривые: `BrushPreset::BrushSpacingSettings::{pressureSizeCurve, pressureSizeStrength,
  pressureSizeMin/Max, speedSizeCurve, speedSizeStrength, speedNormValue}` → опции
  (`CurveOption`, пересобираются в `setSettings()`) → `pressureScale()` → `dabSize()` и
  `spacing()`. Прямая `0,0;1,1;` даёт прежнюю линейную формулу Блока 3, поэтому старые
  пресеты и тест `KritaBrushSpacing` остаются в силе. XML-пресета получил атрибуты
  `pressureSizeCurve`, `pressureSizeStrength`, `pressureSizeMin/Max`, `speedSizeCurve`,
  `speedSizeStrength`, `speedNormValue` (пустая/мусорная строка → identity → линейное влияние).
* GUI: чекбоксы «Стабилизатор»/«Задержка», спинбокс «окно» 1…64, строка состояния печатает
  «стабилизатор: окно N, отложенных линий M»; в панели кисти — комбо кривых давления и
  скорости, сила влияния и порог скорости.

### Тест (`ctest -R KritaStabilizerAndCurves`)

10 групп:

1. **`KisCubicCurve`**: identity по умолчанию, `value()` с зажимом вне диапазона,
   `floatTransfer(256/1024)`, сплайн между узлами (0.25 → 0.1125, а не 0.15), строка пресета
   `toString`/round-trip, флаг `is_corner`, сортировка точек, copy-on-write, `isConstant`,
   `interpolateLinear` (включая сохранение знака), мусорная строка;
2. **адаптер кривой** (`vt_cubic_curve.h`): строка по умолчанию, пустая строка → identity,
   round-trip строки, зажим значений, точка с флагом «угол»;
3. **`vt::CurveOption`**: `scalingToAdditive`/`additiveToScaling`/`wrapValue`, все пять
   режимов агрегации (multiply/add/max/min/difference), границы strength (`qBound`),
   выключенная опция, additive-сенсор поворота, `rotationLikeValue`, `isRandom`, своя кривая
   сенсора, симметрия порядка сенсоров;
4. **сенсоры**: давление, pressure-in, скорость, поворот, наклоны, tilt direction/elevation,
   perspective, tangential pressure, distance/fade/time (длина, период, нулевая длина),
   drawing angle, fuzzy (диапазон −1…1, «за штрих»), преобразование кривой для additive;
5. **`vt::SpeedSmoother`**: первая точка, повтор точки, установившаяся скорость 1 и 2 px/мс,
   движение влево, `clear()`, `FilteredRollingMean` (выброс отброшен);
6. **`KisStabilizerDelayedPaintHelper`**: очередь, «≥1 точка в голове», порядок линий,
   `end()` дорисовывает, `cancel()` очищает;
7. **`KisStabilizedEventsSampler`**: интерполяция по времени (монотонность), повторный
   `range()` пуст, `addFinishingEvent`, `clear()`;
8. **`vt::StrokeStabilizer`**: мгновенный и отложенный режимы (тик не рисует сам, `pumpDelayed`
   рисует), непрерывность линий, уменьшение дрожания ≥20 %, отмена, выключенный стабилизатор,
   границы (одна точка, нулевая длина, NaN-давление), окно/интервал выборки;
9. **кисть**: прямая кривая = формула Блока 3, нелинейная кривая, порог, strength 0,
   выключенный/включённый сенсор скорости («быстрее — тоньше»), XML round-trip,
   NaN/отрицательное/сверх-давление, `min > max`, нулевой порог скорости;
10. **конвейер**: стабилизатор выключен — прежнее поведение; включён — оттиски по сглаженной
    траектории, пиксели на холсте, undo; отмена посреди штриха со стабилизатором;
    выключение посреди штриха; NaN-давление и штрих из одной точки.

### Что осталось за блоком

* **Режимы сглаживания** `Simple`/`Weighted`/`PixelPerfect` и параметры
  `delayDistance`/`useScalableDistance`/`tailAggressiveness`/`smoothPressure`;
* **редактор кривых** (`KisCurveWidget`) — сейчас кривые задаются строкой из заготовок;
* **`KisSpeedSmoother` в боевом пути**: `vt::SpeedSmoother` покрыт тестом, но
  `KisPaintInformation` в конвейере пока получает скорость от `vt::StrokeSpeed`
  (`KisStrokeSpeedMeasurer`, Блок 1) — объединять их не стали, чтобы не менять поведение
  строки состояния Блоков 1–9;
* **полный набор опций paintop'а** (`KisCurveOptionData`, XML-пресеты Krita `.kpp`):
  кривые читаются из нашего XML пресета, а не из формата Krita.

## 14. Блок 11 — слои, memento undo/redo и DXGI-холст

Блок 11 добавляет недостающий слой вывода и историю штрихов, не заменяя отсутствующую
модель документа/PSD:

* `qt/src/LayerStack.{h,cpp}` — наш линейный стек тайловых слоёв поверх `TileSurface`:
  active layer, имя, видимость, opacity 0..1, blend mode Krita, `toImage()` и `compositeOnto()`;
  тайлы и операции композита по-прежнему принадлежат Krita/pigment.
* `qt/src/UndoStack.{h,cpp}` — наш command stack с выполненным `push`, undo/redo, ветвлением
  после undo и макрокомандами. `CanvasPipeline` начинает memento до штриха, коммитит при
  finish, rollback/rollforward вызываются при undo/redo; отмена незаконченного штриха также
  откатывает memento. Данные оттисков сохраняются для диагностических счётчиков.
* `qt/src/DxgiSwapChain.{h,cpp}` — Windows flip-discard swap chain (BGRA8, 2 буфера,
  hardware с WARP fallback) на отдельном native child HWND. `CanvasHostWidget` строит CPU
  кадр в `QImage` и отправляет его на DXGI child; если устройство/resize/present недоступны,
  тот же кадр выводится штатным `QPainter` на QWidget. Qt backing store не используется
  как DXGI back buffer.
* `qt/tests/krita_block11_test.cpp`, ctest `KritaLayersUndoDxgi`: свойства слоёв и сведение,
  push без повторного redo, порядок макрокоманд, undo/redo реального штриха и восстановление
  пустого extent после rollback; DXGI API компилируется во всех сборках, реальный swap chain
  запускается только на Windows.

Наш код Блока 11 — `GPL-2.0-or-later`, находится в `qt/src/` и `qt/tests/`; новые сторонние
исходники не копировались. DXGI/D3D11 — системные компоненты Windows, уже перечисленные в
`THIRD_PARTY_NOTICES.txt` п.1. Ограничения: документ/PSD, групповые слои/маски, reorder UI и
полный редакторский стек команд остаются за рамками; стек истории пока регистрирует
штриховые транзакции.

## 13. Границы лицензии

* Скопированные файлы Krita живут **только** в `qt/krita/` и собираются только в отдельный
  исполняемый файл `vibetoon-qt.exe` (Qt-порт). Kotlin/Compose-приложение (`compose/desktop/`) и
  нативный рендерер (`compose/app/src/main/cpp/`) этих файлов не включают и остаются под
  VibeToon Joint License 1.0.
* `vibetoon-qt.exe` распространяется под **GPL-3.0-or-later**; исходники — этот репозиторий,
  поэтому требование GPL о предоставлении исходников выполнено.
* При добавлении каждого следующего блока обновляются: этот документ (таблица файлов и
  отклонений), `THIRD_PARTY_NOTICES.txt` (актуальный последний пункт, сейчас №26) и `docs/qt/license-and-qt.md` (§7).
