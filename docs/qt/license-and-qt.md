# Совместимость Qt с VibeToon Joint License 1.0 (проверка перед внедрением)

Дата проверки: 2026-12-12. Проверялись `LICENSE` (VibeToon Joint License, Version 1.0),
`THIRD_PARTY_NOTICES.txt` и план перевода на Qt (Блок 1).

## 1. Что говорит лицензия проекта

* **§1.3–1.4.** Проект состоит из Covered Material (код участников) и Third-Party Material
  (библиотеки, шрифты, SDK) — у последнего **своя** лицензия.
* **§6.1–6.2.** Third-Party Material сохраняет свою лицензию и обязательные уведомления;
  если лицензия проекта конфликтует с лицензией Third-Party для этого материала,
  **приоритет у Third-Party лицензии**. Значит добавление LGPL-библиотеки не «заражает»
  код проекта и не запрещено лицензией проекта.
* **§4.1–4.2.** Третьи лица получают права на использование/изменение/распространение
  Covered Material только для некоммерческих целей; коммерческое использование требует
  письменного разрешения обоих участников.
* **§5.** При распространении обязательны указание обоих авторов и сохранение уведомлений
  третьих сторон (`THIRD_PARTY_NOTICES.txt`).
* Лицензия **не запрещает** обратную разработку и замену библиотек — это важно для LGPLv3.

## 2. Что требует Qt (LGPLv3)

Qt 6 под LGPLv3 допускает использование в закрытых и открытых проектах при условиях:

1. **Динамическая компоновка** — приложение линкуется с `Qt6Core/Gui/Widgets.dll`,
   а не встраивает Qt статически.
2. **Возможность замены библиотеки** — DLL поставляются без изменений, рядом с `.exe`;
   пользователь может заменить их своей сборкой Qt. Нельзя запрещать такую замену
   лицензионным соглашением приложения.
3. **Уведомления** — текст LGPLv3, копирайт Qt и упоминание, что используется
   неизменённая Qt; в интерфейсе — раздел «О программе» со ссылкой на Qt.
4. **Никаких GPL-only модулей** — часть модулей Qt (например, Qt Charts, Qt Data
   Visualization, Qt Virtual Keyboard в некоторых конфигурациях) распространяется
   только под GPLv3; их подключать нельзя.
5. **Патчи Qt** — если править исходники Qt, изменённые файлы нужно публиковать;
   проще не править.

## 3. Вывод: совместимо, при ограничениях

| Вопрос | Ответ |
| --- | --- |
| Можно ли использовать Qt в этом проекте? | Да, **только LGPLv3-модули** (Core, Gui, Widgets; при необходимости — Network, Svg, OpenGL) в **динамической** сборке |
| Можно ли статически собрать Qt «в один .exe»? | **Нет** — это GPLv3-сценарий, он несовместим с §4.1 (некоммерческое распространение) и с планами коммерческого использования |
| Нужно ли публиковать код проекта? | Нет: LGPL требует открыть только изменения самого Qt |
| Что положить в релиз | `Qt6Core.dll`, `Qt6Gui.dll`, `Qt6Widgets.dll`, `platforms/qwindows.dll`, стили/плагины, `LICENSE.LGPLv3`, `QT-NOTICE.txt` со ссылкой на исходники Qt |
| Что добавить в `THIRD_PARTY_NOTICES.txt` | Пункт про Qt: версия, модули, LGPLv3, ссылка на исходники, примечание о динамической компоновке |
| Влияет ли это на коммерческие права участников? | Нет: коммерческое использование по-прежнему требует разрешения обоих участников (§4.2), LGPL к этому не добавляет ограничений |

## 4. Практические правила для порта (обязательны к исполнению в Блоках 1–6)

1. В `qt/CMakeLists.txt` — только `find_package(Qt6 ... COMPONENTS Core Gui Widgets)`;
   добавление модуля — отдельным решением с проверкой его лицензии.
2. Конфигурация — **shared** (`-DQT_BUILD_SHARED_LIBS=ON`, у официальных сборок так и есть);
   статическая сборка Qt в релиз не попадает.
3. Релизный zip кладёт DLL рядом с exe (как сейчас лежат JVM/нативные библиотеки);
   `windeployqt` вызывается с `--no-translations` только если переводы не нужны, но плагины
   платформы обязательны.
4. В «О программе» — строка «Использует Qt 6 (LGPLv3), https://www.qt.io/» и указание обоих
   авторов VibeToon (§5.1(b)).
5. При любом сомнении — вопрос участникам до коммита: лицензия проекта требует
   согласия обоих на изменения правил распространения.

## 5. Что это значит для Блока 1

Каркас `qt/` в этом блоке **не входит** в текущую сборку и релиз: он собирается отдельно
(`cmake -S qt -B build-qt`), поэтому существующий portable-билд и CI не меняются.
Решение о включении Qt-сборки в релиз принимается в Блоке 6 после проверки лицензионных
артефактов (DLL + LGPL-текст + уведомление в интерфейсе).

## 6. Krita (GPL-2.0-or-later): почему код не копируется

Отдельная проверка перед переносом паттернов из официального кода Krita
(`libs/ui`, `libs/image`, `libs/canvas`).

* Krita — **GPLv2 или новее** (в исходниках `libs/**` заголовки `GPL-2.0-or-later`; сборки
  обычно GPLv3+). GPL требует распространять производный материал под GPL.
* Наш проект: Joint License 1.0 (коммерческое использование третьими лицами — только с
  письменного разрешения) + Qt под LGPLv3. **GPL-совместимости нет ни с тем, ни с другим.**
  Поэтому копирование фрагментов Krita в репозиторий запрещено — оно сделало бы всю
  производную работу GPL-ной и сломало бы обе схемы.
* Разрешённый путь, который и применён: изучать код и **самостоятельно реализовывать**
  архитектурные приёмы и формулы (модель состояний матчера ввода, подавление автоповтора,
  закрытие действия при потере фокуса, шаг оттисков с авто-режимом, разбиение области
  обновления на патчи). Реализация написана на наших типах; совпадение поведения описано
  в `docs/qt/krita-patterns.md`.
* Уведомление об изучении кода и отсутствии скопированных фрагментов — `THIRD_PARTY_NOTICES.txt`,
  пункт 12. Если когда-нибудь понадобится именно копирование, это отдельное решение по
  лицензии (например, изменение лицензии проекта), и принимать его должен не код, а авторы.

## 7. Krita: прямое копирование исходников с Блока 1 (раунд 24)

**Что изменилось.** До раунда 24 действовало правило §6: код Krita не копируется, переносятся
только приёмы и формулы. В раунде 24 авторы проекта приняли другое решение — **прямое
копирование исходников Krita разрешено** при условии, что каждый скопированный файл и его
источник зафиксированы в этом документе и в `THIRD_PARTY_NOTICES.txt`. Раздел §6 остаётся
как история решения; для новых файлов действует этот раздел.

**Границы.** Скопированный код Krita живёт **только** в `qt/krita/` и собирается только в
отдельный исполняемый файл `vibetoon-qt.exe`:

| Компонент | Лицензия | Файлы Krita |
| --- | --- | --- |
| `compose/desktop/` (Kotlin/Compose) | VibeToon Joint License 1.0 | нет |
| `compose/app/src/main/cpp/` (нативный D3D11-рендерер) | VibeToon Joint License 1.0 | нет |
| `qt/` (`vibetoon-qt.exe`) | **GPL-3.0-or-later** (из-за кода Krita) + Qt LGPLv3 | `qt/krita/**` |

GPL-3.0-or-later для `vibetoon-qt.exe` — требование самой GPL: производный материал
распространяется под той же лицензией. Исходники этого бинарника — весь каталог `qt/` в этом
репозитории, поэтому обязанность GPL о предоставлении исходного кода выполнена. Kotlin-версия
и нативный рендерер GPL-код не содержат и лицензию не меняют.

**Правила учёта для каждого блока** (см. `docs/qt/krita-blocks.md`):

1. Файлы кладутся с сохранением пути внутри дерева Krita (`qt/krita/libs/...`), SPDX-заголовок
   и copyright остаются нетронутыми.
2. Каждое отклонение от upstream помечается в файле комментарием
   `[Блок N, наше отклонение от upstream]` и дублируется в таблице блока.
3. Перечень файлов, версия upstream (коммит) и наши заглушки вносятся в
   `THIRD_PARTY_NOTICES.txt` (пункт 13).
4. Файлы, которые в Krita генерирует CMake (`kritaglobal_export.h`, `kritaimage_export.h`,
   `KoConfig.h`), и замена `kis_assert.cpp` — **наши** файлы: они помечены в шапке и в
   уведомлении как таковые, чтобы не приписывать их Krita.

**Блок 1 (раунд 24), состав:** `libs/global/kis_global.h`, `libs/global/kis_assert.h`,
`libs/global/kis_pointer_utils.h`,
`libs/image/kis_spacing_information.h`, `libs/image/kis_timing_information.h`,
`libs/image/brushengine/KisStrokeSpeedMeasurer.{h,cpp}` — лицензии GPL-2.0-or-later
(`kis_global.h`, `kis_assert.h`, `KisStrokeSpeedMeasurer.*`) и GPL-3.0-or-later
(`kis_spacing_information.h`, `kis_timing_information.h`). Upstream: KDE/krita `master`,
коммит `3e209ff68cdfbfda7826d52fdd0a02d711d628ce`.

**Блок 2 (раунд 25), состав:** 31 файл — `libs/image/kis_distance_information.{h,cpp}`,
`libs/image/brushengine/kis_paint_information.{h,cc}`, `kis_paintop.h`, `kis_paintop_utils.h`,
`KisPerStrokeRandomSource.{h,cpp}`, `libs/global/kis_algebra_2d.{h,cpp}`,
`KisBezierUtils.{h,cpp}`, `KisBezierPatch.{h,cpp}`, `kis_dom_utils.{h,cpp}`, `kis_debug.{h,cpp}`,
`kis_random_source.{h,cpp}`, `kis_shared.{h,cpp}`, `kis_shared_ptr.h`, `kis_pinned_shared_ptr.h`,
`kis_lod_transform_base.h`, `kis_memory_leak_tracker.h`, `krita_container_utils.h`,
`KisPortingUtils.h`, `libs/image/kis_lod_transform.h`, `kis_restricted_shared_ptr.h`,
`kis_types.h`. Лицензии: **GPL-2.0-or-later** — все перечисленные, кроме
`kis_memory_leak_tracker.h` (**LGPL-2.1-or-later**) и уже учтённых в Блоке 1
`kis_spacing_information.h`/`kis_timing_information.h` (**GPL-3.0-or-later**). Upstream — тот же
`master`, коммит `3e209ff68cdfbfda7826d52fdd0a02d711d628ce`. Одно отклонение от upstream:
в `KisBezierUtils.cpp` три GSL-помощника обёрнуты в `#ifdef HAVE_GSL` (в upstream они не
обёрнуты и без GSL файл не собирается; тела функций не менялись). Наши файлы рядом:
`qt/krita/include/{config-debug.h,config-gsl.h,config-memory-leak-tracker.h,klocalizedstring.h}`,
`qt/src/StrokeStepper.{h,cpp}`.

**Внешние зависимости блока в лицензионном учёте.** boost (Boost Software License 1.0 —
`boost-utility`, `boost-optional`, `boost-random`, `boost-accumulators`) и Eigen3
(Mozilla Public License 2.0) не копируются в репозиторий, а ставятся сборочным окружением;
их уведомления внесены в `THIRD_PARTY_NOTICES.txt` (пункт 14) как зависимости сборки.

**Блок 3 (раунд 26), состав:** один файл Krita —
`libs/image/brushengine/kis_paintop_utils.cpp` (**GPL-2.0-or-later**): `effectiveSpacing()`
(шаг оттисков из размера кисти и доли шага) и `effectiveTiming()` (аэрозольный интервал).
Upstream тот же — `master`, коммит `3e209ff68cdfbfda7826d52fdd0a02d711d628ce`. Отклонение:
удалены `splitAndFilterDabRect()`/`splitDabsIntoRects()` (нужны тайлы и pigment — Блок 6),
помечено в файле. Наши файлы рядом: `qt/src/BrushPreset.{h,cpp}` (настройки кисти и вызовы
этих функций), `qt/src/BrushSettingsPanel.{h,cpp}` (панель настроек), обновлённый
`qt/src/StrokeStepper.{h,cpp}`. `KisSpacingOption`/`KisSpacingOptionData` **не копировались**:
их цепочка требует `pigment` и `kritaui` (Блоки 6–7), взята их семантика — подробности в
`docs/qt/krita-blocks.md` §3.

**Блок 4 (раунд 27), состав:** пятнадцать файлов Krita:

* `libs/image/kis_runnable.h`, `kis_runnable_with_debug_name.h`, `kis_stroke_job.h`,
  `kis_stroke_job_strategy.{h,cpp}`, `kis_stroke_strategy.{h,cpp}`, `kis_stroke.{h,cpp}`,
  `KisStrokesQueueMutatedJobInterface.{h,cpp}`, `kis_strokes_queue_undo_result.h` —
  **GPL-2.0-or-later**: это типы штриха Krita (очередь джобов штриха, стратегия, данные джоба,
  флаги `Sequentiality`/`Exclusivity`, `KisStroke::cancelStroke()`);
* `libs/image/KisLodPreferences.h` — в upstream **без строки SPDX**; мы зафиксировали
  GPL-2.0-or-later комментарием (код не менялся), см. `docs/qt/krita-blocks.md` §4;
* `libs/command/kundo2magicstring.{h,cpp}` — **LGPL-2.0-or-later** (имя штриха для будущей
  истории правок).

Upstream тот же — `master`, коммит `3e209ff68cdfbfda7826d52fdd0a02d711d628ce`. Отклонения:
удалён неиспользуемый `#include <KoCompositeOpRegistry.h>` в `kis_stroke_strategy.cpp` (тянул
pigment — Блок 6); в `KisLodPreferences.h` добавлена строка SPDX. **`kis_strokes_queue.{h,cpp}`
не копировались**: их замыкание — 92 файла с pigment, paint device и `KisUpdaterContext`
(78 файлов), это Блок 6. Вместо них наш `qt/src/StrokeQueue.{h,cpp}` повторяет семантику
публичного API `KisStrokesQueue`. Наши файлы рядом: `qt/src/StrokeQueue.{h,cpp}`,
`qt/src/PaintStrokeStrategy.{h,cpp}`, обновлённые `qt/src/CanvasHostWidget.*` и
`qt/src/MainWindow.*`, тест `qt/tests/krita_block4_test.cpp`. Заглушка Krita, которой нет в
дереве: `qt/krita/include/kritacommand_export.h`; `qt/krita/include/klocalizedstring.h` расширен
функциями `i18np()`/`i18ncp()`, которых требует `kundo2magicstring.h`.

**Блок 5 (раунд 28), состав:** двадцать два файла Krita из `libs/ui/input/` —
`kis_shortcut_matcher.{h,cpp}`, `kis_abstract_shortcut.{h,cpp}`,
`kis_single_action_shortcut.{h,cpp}`, `kis_stroke_shortcut.{h,cpp}`,
`kis_shortcut_configuration.{h,cpp}`, `KisInputActionGroup.{h,cpp}`,
`kis_abstract_input_action.{h,cpp}`, `kis_touch_shortcut.{h,cpp}`,
`kis_native_gesture_shortcut.{h,cpp}`, `KisTouchpadScrollShortcut.{h,cpp}`,
`KisTouchHoldEventsPostponer.{h,cpp}` — все **GPL-2.0-or-later** (матчер ввода: состояния
Idle → Ready → Running, модификаторы, автоповтор, потеря фокуса, тач/native-жесты, модель
привязки `KisShortcutConfiguration`). Upstream тот же — `master`, коммит
`3e209ff68cdfbfda7826d52fdd0a02d711d628ce`. Отклонения (все помечены в файлах):
убраны неиспользуемые include `kis_config.h`/`kis_extended_modifiers_mapper.h`/`KoPointerEvent.h`
и блок приватных заголовков Qt (`QMutableEventPoint` — состояние точек `TouchEnd` больше не
переписывается); `kis_abstract_input_action.cpp` переведён с Qt5-API позиций на Qt6
(`position()`, `QEventPoint::position()`, `points()`) без `KisCanvas2`/`KisInputManager`;
`kis_touch_shortcut.cpp` не спрашивает `KisConfig::disableTouchOnCanvas()`;
`kis_shortcut_configuration.cpp` использует наш `klocalizedstring.h` и явный список кнопок
вместо `boost/preprocessor`; добавлены явные стандартные заголовки (без PCH Krita).
**`kis_input_manager.{h,cpp}` и `kis_extended_modifiers_mapper.{h,cpp}` не копировались** — их
замыкание 60+ файлов (`kritaui`, `KisApplication`, `kis_config.h` → pigment); роль первого у нас
играет `qt/src/InputRouter.{h,cpp}`. Наши файлы рядом: `qt/src/CommandAction.{h,cpp}`,
`qt/src/InputRouter.{h,cpp}`, обновлённые `qt/src/MainWindow.*` и `qt/src/CanvasHostWidget.*`,
тест `qt/tests/krita_block5_test.cpp`. Наша заглушка: `qt/krita/include/kritaui_export.h`
(пустой `KRITAUI_EXPORT`). Удалены наши прежние `qt/src/ShortcutMatcher.{h,cpp}` и
`qt/tests/shortcut_matcher_test.cpp` — их заменил настоящий матчер Krita. Подробности —
`docs/qt/krita-blocks.md` §5.

**Блок 6 (раунд 29), состав:** сто сорок шесть файлов Krita.

* `libs/image/tiles3/**` — 64 файла (тайлы 64×64, менеджер данных, extent, memento-менеджер,
  хранилище тайлов и пулер, хеш-таблица, итераторы, `swap/**` со chunk allocator, memory
  window, LZF- и «легаси»-компрессорами, swapped data store и swapper, а также
  `3rdparty/lock_free_map/**`) — **GPL-2.0-or-later**;
* `libs/pigment/**` — 71 файл (`KoColorSpace`, `KoCompositeOp` + реестр, `KoColorModelStandardIds`,
  `KoColorConversions`, стратегии каналов `Ko*ColorSpaceTraits`, `colorspaces/KoRgbU8ColorSpace`
  на `KoSimpleColorSpace`, `compositeops/KoCompositeOp{Base,AlphaBase,Over,Generic,...}`,
  `colorprofiles/KoDummyColorProfile`, `KoLut`/`lut.h`, заголовки конверсий — они лежат для
  Блока 7 и не собираются) — **LGPL-2.1-or-later**;
* `libs/global/` — 9 файлов (`KoID.{h,cpp}`, `KoGenericRegistry.h`, `KisLazyStorage.h`,
  `KisMpl.h`, `KisRegion.h`, `KisStaticInitializer.h`, `KisCppQuirks.h`,
  `kis_lockless_stack.h`) — **LGPL-2.1-or-later**.

Upstream тот же: `master`, коммит `3e209ff68cdfbfda7826d52fdd0a02d711d628ce`. Заглушки,
созданные нами (не код Krita): `qt/krita/include/kritapigment_export.h` (пустой
`KRITAPIGMENT_EXPORT`), `qt/krita/include/config-hash-table-implementation.h` (выбор
`QHash`-реализации, как в сгенерированном CMake-конфиге Krita) и
`qt/krita/include/config-memory-leak-tracker.h` (трекер выключен). Наши файлы рядом:
`qt/src/TileSurface.{h,cpp}` (тайловый слой холста), обновлённые `qt/src/CanvasHostWidget.*`
(оттиски штриха переносятся в тайлы), тест `qt/tests/krita_block6_test.cpp`.
`qt/krita/libs/image/kis_image_config.h` переписан как наш адаптер лимитов памяти/свопа
(в upstream это заголовок KConfig-хранилища, его `.cpp` не копировался). Отклонения по файлам
(16 заглушек в `KoColorSpace.cpp`, снятый стандартный набор операций в `KoRgbU8ColorSpace.cpp`,
два include-патча в итераторах) перечислены в `docs/qt/krita-blocks.md` §6. Лицензионное
следствие не изменилось: `vibetoon-qt.exe` остаётся GPL-3.0-or-later, исходники — в этом
репозитории. GPL-часть расширилась до `libs/image/tiles3/**`, LGPL-часть — до `libs/pigment/**`
и `libs/global/**`.

**Блок 7 (раунд 30), состав:** пятьдесят два файла Krita (все — `libs/pigment` и `libs/global`).

* `KoColor.{h,cpp}` — значение цвета «пространство + профиль + пиксель» с конверсией,
  каналами, прозрачностью и XML-сериализацией (LGPL-2.1-or-later);
* реестр пространств и профилей: `KoColorSpaceRegistry.{h,cpp}`, `KoColorProfileQuery.h`,
  `KoColorSpaceFactory.cpp` (LGPL-2.1-or-later);
* система конверсий: `KoColorConversionSystem.{h,cpp}`, `KoColorConversionSystem_p.h`,
  `KoColorConversionCache.{h,cpp}`, `KoColorConversionTransformation.cpp`,
  `KoColorConversionTransformationFactory.cpp`, `KoColorConversionAlphaTransformation.cpp`,
  `KoCopyColorConversionTransformation.cpp`, `KoMultipleColorConversionTransformation.{h,cpp}`,
  `KoFallBackColorTransformation.cpp`, `KoColorTransformationFactory.cpp`,
  `KoColorTransformationFactoryRegistry.cpp` (LGPL-2.1-or-later);
* движок и «простой» движок: `KoColorSpaceEngine.cpp`, `colorspaces/KoSimpleColorSpaceEngine.cpp`
  (LGPL-2.1-or-later);
* пространства: `colorspaces/KoRgbU16ColorSpace.{h,cpp}`, `colorspaces/KoLabColorSpace.{h,cpp}`,
  `colorspaces/KoAlphaColorSpace.{h,cpp}` (LGPL-2.1-or-later);
* `compositeops/KoAlphaDarkenParamsWrapper.{h,cpp}`, `compositeops/KoColorSpaceBlendingPolicy.{h,cpp}`
  — **GPL-2.0-or-later** (таков SPDX в upstream), плюс заголовки операций
  (`KoCompositeOp{AlphaDarken,Behind,ClampPolicy,Copy2,CopyChannel,DestinationAtop,DestinationIn,Dissolve,Erase,Generic,GenericFunctorBase,Greater,Marker}.h`,
  `KoOptimizedCompositeOpFactory.h`) и `dithering/*.h` — они нужны как заголовки скопированных
  пространств (SIMD-реализации фабрики не собираются);
* `libs/global`: `KisQStringListFwd.h`, `KisReadWriteLockPolicy.h`, `KisRotatingCache.h`,
  `KisUpgradeToWriteLocker.h` (LGPL-2.1-or-later).

Upstream тот же: `master`, коммит `3e209ff68cdfbfda7826d52fdd0a02d711d628ce`. Наши файлы:
`qt/krita/glue/KoColorProfileStorageLite.h` (лёгкое хранилище профилей с тем же именем класса;
логика подбора по `KoColorProfileQuery` повторяет GPL-файл Krita `KoColorProfileStorage.cpp`),
`qt/krita/glue/vt_standard_composite_ops.h` (OVER/ERASE и Alpha Darken без SIMD-фабрики),
`qt/krita/glue/koalphamaskapplicatorfactory_stub.cpp` (заглушка SIMD-фабрики масок). Все три
несут SPDX `GPL-2.0-or-later`. Отклонения по файлам перечислены в `docs/qt/krita-blocks.md` §7.

**Блок 9 (раунд 33)** добавляет один файл Krita: `libs/pigment/KoColorProfileStorage.{h,cpp}`
(GPL-2.0-or-later, 2017 Dmitry Kazakov) — настоящее хранилище цветовых профилей вместо нашей
заглушки `KoColorProfileStorageLite.h` из Блока 7 (заглушка удалена). Остальное — наш код под
`GPL-3.0-or-later`: `qt/krita/glue/vt_icc_profile.{h,cpp}` (чтение `.icc/.icm` на lcms2),
`qt/krita/glue/vt_dither.{h,cpp}` (связка dither-операций Krita), 
`qt/krita/glue/vt_gray_u8_colorspace.{h,cpp}` (GRAYA/U8 на шаблонах pigment) и
`qt/tests/krita_block9_test.cpp`. Подробности — `docs/qt/krita-blocks.md` §10,
пункты 20–22 в `THIRD_PARTY_NOTICES.txt`. Ничего из `plugins/color/lcms2engine`
(там в снимке только CMakeLists.txt) не копировалось.

**Блок 10 (раунд 41)** добавляет **семь** файлов Krita, все — `GPL-2.0-or-later` (таков SPDX
в upstream):

* `libs/ui/tool/KisStabilizerDelayedPaintHelper.{h,cpp}` (2016 Alvin Wong) — отложенная
  отрисовка: `QObject` + `QTimer` 20 мс + `QQueue<TimedPaintInfo>`. Скопировано **без
  изменений**, включая `Q_OBJECT` (moc собирает `CMAKE_AUTOMOC ON`);
* `libs/ui/tool/kis_stabilized_events_sampler.{h,cpp}` (2016 Dmitry Kazakov) — «размазывание»
  событий пера по времени. Скопировано без изменений; `boost/iterator/iterator_facade.hpp` —
  заголовочный, `boost-utility` в CI уже стоит (Блок 2);
* `libs/image/kis_cubic_curve.{h,cpp}` (2005 C. Boemann, 2009 Dmitry Kazakov, 2010 Cyrille
  Berger) и `libs/image/kis_cubic_curve_spline.h` (2024 Deif Lou и др.) — кривая «вход →
  выход»: кубический сплайн на `Eigen::SparseLU`, `floatTransfer()`/`uint16Transfer()`,
  `interpolateLinear()`, строка пресета `toString()`. Скопировано без изменений.

Каталоги повторяют дерево Krita (`libs/ui/tool/`, `libs/image/`), поэтому следующий блок
можно сравнивать с upstream без догадок. Наш код рядом, SPDX `GPL-3.0-or-later`:
`qt/krita/glue/vt_cubic_curve.h` (адаптер кривой: `vt::CubicCurve` = `KisCubicCurve`, штатная
обработка пустой строки), `qt/krita/glue/vt_curve_math.h`, `qt/krita/glue/vt_curve_option.{h,cpp}`
(математика `KisCurveOption`), `qt/krita/glue/vt_dynamic_sensors.{h,cpp}` (формулы сенсоров
`KisDynamicSensor*`), `qt/krita/glue/vt_speed_smoother.{h,cpp}` (порт `KisSpeedSmoother` без
`boost::circular_buffer` и `KisConfig`) и наш `qt/src/StrokeStabilizer.{h,cpp}`; тест —
`qt/tests/krita_block10_test.cpp`. Не копировались: `plugins/paintops/libpaintop/KisCurveOption*`
и `sensors/**` (тянут `KisPropertiesConfiguration`, `KoID`, UI paintop'а — перенесена только
математика), `libs/ui/widgets/kis_curve_widget.{h,cpp}` (редактор кривых, UI),
`libs/ui/tool/kis_smoothing_options.{h,cpp}` (режимы Simple/Weighted/PixelPerfect),
`libs/global/KisFilteredRollingMean.{h,cpp}` и `libs/ui/tool/kis_speed_smoother.*` (переписаны
без `boost::circular_buffer`). Подробности и отклонения — `docs/qt/krita-blocks.md` §12,
пункты 23–25 в `THIRD_PARTY_NOTICES.txt`. Лицензионное следствие не изменилось:
`vibetoon-qt.exe` — GPL-3.0-or-later, GPL-часть расширилась до `libs/ui/tool/**`.

**Раунд 32** (сквозная проверка холста) новых файлов Krita не добавляет: `qt/src/CanvasPipeline.*`,
`qt/src/CanvasView.*` и `qt/tests/canvas_pipeline_test.cpp` — наш код под `GPL-3.0-or-later`
(он входит только в `vibetoon-qt.exe`), поэтому `THIRD_PARTY_NOTICES.txt` не меняется.
Скопированные файлы Krita, использованные этим кодом, перечислены в §7 и в
`docs/qt/krita-blocks.md` §9 (таблица «Найденные разрывы»).
Не копировались (Блок 8): icc-движок lcms2, `KoColorProfileStorage`, `KoPluginLoader`
и плагины пространств, SIMD-операции (xsimd/`KoMultiArchBuildSupport.h`), дайзеринг,
гистограммы. Лицензионное следствие не изменилось: `vibetoon-qt.exe` — GPL-3.0-or-later,
исходники в этом репозитории.

### Блок 8 (раунд 31), состав

В снимке `KDE/krita@3e209ff6` каталог `plugins/color/lcms2engine` содержит только
`CMakeLists.txt` — исходников icc-движка в нём нет, поэтому из Krita в блоке скопирован
**один** файл: `libs/pigment/compositeops/KoCompositeOps.h` (LGPL-2.1-or-later), который лёг
нашим адаптированным файлом `qt/krita/glue/vt_composite_ops_all.h` (SPDX
`LGPL-2.1-or-later`, из файла убраны SIMD-фабрика и её специализации; полный текст — в
`docs/qt/krita-blocks.md` §8).

Наши файлы Блока 8 (SPDX `GPL-3.0-or-later`): `qt/krita/glue/vt_icc.{h,cpp}` (icc-движок на
lcms2), `qt/krita/glue/vt_xyz_f32_colorspace.{h,cpp}` (XYZA/F32), `qt/tests/krita_block8_test.cpp`.
Правки скопированных файлов Krita (`KoColorSpaceRegistry.cpp`, `KoRgbU8/RgbU16/LabColorSpace.cpp`)
помечены `[Блок 8, наше отклонение от upstream]`.

Новая внешняя зависимость — **lcms2 (Little CMS 2), MIT**: ставится через vcpkg (`lcms`)
только для Qt-сборки, линкуется в `vibetoon-qt.exe`; в Kotlin-версию и нативный рендерер
не попадает (см. `THIRD_PARTY_NOTICES.txt` п.20). Лицензионное следствие не изменилось:
`vibetoon-qt.exe` — GPL-3.0-or-later, исходники в этом репозитории; MIT-код lcms2 совместим
с GPL.


**Блок 11 (2026)** — проектный код Qt (SPDX `GPL-3.0-or-later`): `qt/src/LayerStack.{h,cpp}`, `UndoStack.{h,cpp}`, `DxgiSwapChain.{h,cpp}` и `qt/tests/krita_block11_test.cpp`. Новые файлы Krita и внешние зависимости не добавлены. DXGI/D3D11 — системные компоненты Windows, перечисленные в `THIRD_PARTY_NOTICES.txt` п.1; вывод идёт через дочерний HWND, а при сбое swap chain сохраняется QPainter fallback. Подробности — `docs/qt/krita-blocks.md` §14.


**Проектные файлы Qt и файловый workflow (2026)** — код интеграции и UI в `qt/src/`,
`qt/tests/` и `qt/krita/glue/` распространяется под `GPL-3.0-or-later` (SPDX-заголовки
указывают `hochykvasik` и Margo). Это включает обновлённые brush/tool controls,
`TimelineModel` JSON persistence, `ProjectIO.{h,cpp}` (собственный `.vtp` JSON/PNG-пакет,
PNG sequence и запуск установленного ffmpeg), `SelectionMask.{h,cpp}` (Grayscale8 Marquee/Lasso,
комбинация/инверсия/контур), а также изменения `MainWindow`, `CanvasHostWidget`,
`CanvasPipeline`, `DxgiSwapChain`, `LayerStack` и `TileSurface`. Эти файлы написаны для проекта и не содержат копий PSD-кода
или стороннего encoder; ffmpeg остаётся отдельной системной/пользовательской зависимостью.
Скопированные исходники Krita в `qt/krita/libs/` сохраняют свои upstream copyright headers
и лицензии, перечисленные в `THIRD_PARTY_NOTICES.txt`; никакие upstream-заголовки не заменены.

**Что это даёт проекту.** Шаг оттисков и скорость штриха в Qt-порте считает родной код Krita
(`KisSpacingInformation`, `KisStrokeSpeedMeasurer`), а не наша формула рядом с ним. Жест пера
идёт через очередь штрихов с типами Krita: штрих можно корректно завершить и отменить
(cancel-джоб снимает оттиски именно этого штриха). Ввод и сочетания клавиш разбирает родной
матчер Krita: он же решает, что нажатие — это команда, а что — долгий жест (штрих, панорама).
Порядок следующих блоков (9 — SIMD/дайзеринг, ICC-профили из файлов и остальные
пространства, 10 — стабилизатор и кривые, 11 — DXGI-холст) — `docs/qt/krita-blocks.md`.
