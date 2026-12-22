cmake_minimum_required(VERSION 3.22)
project(vibetoon_qt LANGUAGES CXX)

# ВАЖНО (лицензия, см. docs/qt/license-and-qt.md):
# Qt используется ТОЛЬКО в динамической компоновке и только модулями под LGPLv3
# (Core, Gui, Widgets, Xml, Svg). Статическая сборка Qt или модули под GPLv3 в этом
# приложении недопустимы. Готовый билд кладёт рядом Qt6*.dll и плагины Qt,
# чтобы пользователь мог заменить библиотеку (требование LGPLv3 §4).

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)
set(CMAKE_AUTORCC ON)

find_package(Qt6 6.5 REQUIRED COMPONENTS Core Gui Widgets Xml Svg)

# --- Блок 1 прямого переноса Krita (см. docs/qt/krita-blocks.md) -------------------------
# Здесь лежат файлы Krita, скопированные из официального репозитория KDE/krita как есть
# (GPL-2.0-or-later / GPL-3.0-or-later, см. THIRD_PARTY_NOTICES.txt), и наши заголовки-
# заглушки, которые в Krita генерирует CMake (kritaglobal_export.h, kritaimage_export.h,
# KoConfig.h), плюс замена libs/global/kis_assert.cpp без Gui и локализации KDE.
# Структура каталогов повторяет дерево Krita: следующий блок можно сравнивать с upstream.
# MSVC не определяет M_PI в <cmath> без _USE_MATH_DEFINES: M_PI нужен скопированному
# libs/pigment/KoColorConversions.cpp (переводы HSY/HSV). Определение безвредно для остальных
# платформ и компиляторов.
if(MSVC)
    add_compile_definitions(_USE_MATH_DEFINES)
endif()

set(KRITA_BLOCK1_SOURCES
    krita/libs/image/brushengine/KisStrokeSpeedMeasurer.cpp
    krita/glue/kis_assert_stub.cpp
)
set(KRITA_BLOCK1_INCLUDE_DIRS
    krita/include
    krita/libs/global
    krita/libs/image
    krita/libs/image/brushengine
    # `krita/glue` — наши адаптеры Krita (`vt_cubic_curve.h`, `vt_curve_option.h`, …).
    # Раньше каталог добавлял только Блок 7, но его заголовки нужны уже `BrushPreset`
    # (кривые давления/скорости Блока 10), а `BrushPreset` собирают тесты Блоков 3 и 4 —
    # поэтому каталог в базовом наборе.
    krita/glue
)

# --- Блок 2: движок шага оттисков Krita (KisDistanceInformation + KisPaintInformation) ----
# Нужны внешние математические библиотеки, которые использует сам код Krita:
#   * boost (optional/operators/random/accumulators) — kis_algebra_2d, random sources;
#   * Eigen3 — подгонка кривых в kis_algebra_2d/KisBezierUtils.
# Оба ставятся через vcpkg в CI (см. .github/workflows/qt-build.yml); GSL выключен через
# config-gsl.h — это штатный режим сборки Krita без GSL.
find_path(BOOST_INCLUDE_DIR boost/optional.hpp)
if(NOT BOOST_INCLUDE_DIR)
    message(FATAL_ERROR "Не найден boost (boost/optional.hpp). Установите boost (vcpkg: boost-utility, "
                        "boost-optional, boost-random, boost-accumulators; или системный менеджер).")
endif()

# Eigen3 ищем штатным find_package: vcpkg ставит его конфиг и цель Eigen3::Eigen (заголовки
# лежат в include/eigen3, поэтому простой find_path(Eigen/Dense) их не находит). Если конфига
# нет (системный eigen3 в Linux), падаем на поиск каталога с учётом типичного суффикса.
# lcms2 (Little CMS) — ICC-слой Блока 8. vcpkg stores Release and Debug archives separately;
# selecting a single find_library() result can accidentally link debug/lib/lcms2.lib in Release.
# Prefer the exact triplet paths and expose a per-configuration imported target. For non-vcpkg
# installations, fall back to the platform's normal library search.
set(_VT_LCMS2_VCPKG_PREFIX "")
if(VCPKG_INSTALLED_DIR AND VCPKG_TARGET_TRIPLET)
    set(_VT_LCMS2_VCPKG_PREFIX "${VCPKG_INSTALLED_DIR}/${VCPKG_TARGET_TRIPLET}")
    find_path(VT_LCMS2_INCLUDE_DIR NAMES lcms2.h
        PATHS "${_VT_LCMS2_VCPKG_PREFIX}/include" NO_DEFAULT_PATH)
    find_library(VT_LCMS2_LIBRARY_RELEASE NAMES lcms2 lcms
        PATHS "${_VT_LCMS2_VCPKG_PREFIX}/lib" NO_DEFAULT_PATH)
    find_library(VT_LCMS2_LIBRARY_DEBUG NAMES lcms2 lcms
        PATHS "${_VT_LCMS2_VCPKG_PREFIX}/debug/lib" NO_DEFAULT_PATH)
else()
    find_path(VT_LCMS2_INCLUDE_DIR NAMES lcms2.h)
    find_library(VT_LCMS2_LIBRARY_RELEASE NAMES lcms2 lcms)
endif()

if(_VT_LCMS2_VCPKG_PREFIX AND VT_LCMS2_INCLUDE_DIR)
    if(NOT VT_LCMS2_LIBRARY_RELEASE OR NOT VT_LCMS2_LIBRARY_DEBUG)
        message(FATAL_ERROR "vcpkg lcms2 must provide both lib/ and debug/lib/ libraries for multi-config builds")
    endif()
    file(TO_CMAKE_PATH "${VT_LCMS2_LIBRARY_RELEASE}" _VT_LCMS2_RELEASE_NORMALIZED)
    file(TO_CMAKE_PATH "${VT_LCMS2_LIBRARY_DEBUG}" _VT_LCMS2_DEBUG_NORMALIZED)
    if(_VT_LCMS2_RELEASE_NORMALIZED MATCHES "/debug/lib/")
        message(FATAL_ERROR "Release configuration selected the Debug lcms2 archive: ${VT_LCMS2_LIBRARY_RELEASE}")
    endif()
    if(NOT _VT_LCMS2_DEBUG_NORMALIZED MATCHES "/debug/lib/")
        message(FATAL_ERROR "Debug configuration did not select the vcpkg debug/lib lcms2 archive: ${VT_LCMS2_LIBRARY_DEBUG}")
    endif()
elseif(NOT VT_LCMS2_LIBRARY_DEBUG)
    set(VT_LCMS2_LIBRARY_DEBUG "${VT_LCMS2_LIBRARY_RELEASE}")
endif()

add_library(vt-lcms INTERFACE)
if(VT_LCMS2_INCLUDE_DIR AND VT_LCMS2_LIBRARY_RELEASE)
    target_include_directories(vt-lcms INTERFACE ${VT_LCMS2_INCLUDE_DIR})
    target_compile_definitions(vt-lcms INTERFACE VT_HAVE_LCMS2=1)
    # CONFIG is evaluated by the generator at build time, including Visual Studio's
    # multi-config generator: only Debug sees debug/lib; every other configuration uses lib.
    target_link_libraries(vt-lcms INTERFACE
        "$<$<CONFIG:Debug>:${VT_LCMS2_LIBRARY_DEBUG}>"
        "$<$<NOT:$<CONFIG:Debug>>:${VT_LCMS2_LIBRARY_RELEASE}>"
    )
    message(STATUS "VibeToon: lcms2 Release=${VT_LCMS2_LIBRARY_RELEASE}; Debug=${VT_LCMS2_LIBRARY_DEBUG} — ICC-слой включён")
else()
    message(WARNING "VibeToon: lcms2 не найден — ICC-слой Блока 8 выключен (vt::iccAvailable() == false)")
endif()

find_package(Eigen3 CONFIG QUIET)
if(TARGET Eigen3::Eigen)
    set(VT_EIGEN_TARGET Eigen3::Eigen)
else()
    find_path(EIGEN3_INCLUDE_DIR Eigen/Dense PATH_SUFFIXES eigen3)
    if(NOT EIGEN3_INCLUDE_DIR)
        message(FATAL_ERROR "Не найден Eigen3 (Eigen/Dense). Установите eigen3 (vcpkg или системный менеджер).")
    endif()
    add_library(vt-eigen INTERFACE)
    target_include_directories(vt-eigen INTERFACE ${EIGEN3_INCLUDE_DIR})
    set(VT_EIGEN_TARGET vt-eigen)
endif()

set(KRITA_BLOCK2_SOURCES
    krita/libs/global/kis_algebra_2d.cpp
    krita/libs/global/KisBezierUtils.cpp
    krita/libs/global/KisBezierPatch.cpp
    krita/libs/global/kis_dom_utils.cpp
    krita/libs/global/kis_debug.cpp
    krita/libs/global/kis_random_source.cpp
    krita/libs/global/kis_shared.cpp
    krita/libs/image/kis_distance_information.cpp
    krita/libs/image/brushengine/kis_paint_information.cc
    krita/libs/image/brushengine/KisPerStrokeRandomSource.cpp
)
set(KRITA_BLOCK2_INCLUDE_DIRS ${KRITA_BLOCK1_INCLUDE_DIRS} ${BOOST_INCLUDE_DIR})

# --- Блок 3: спейсинг и аэрозоль из настроек кисти ---------------------------------------
# Из Krita взят kis_paintop_utils.cpp: effectiveSpacing() считает KisSpacingInformation по
# размеру оттиска и доле шага (изотропно/анизотропно, авто-спейсинг, поворот эллипса),
# effectiveTiming() — KisTimingInformation для аэрозоля. Своей арифметики шага у нас нет.
# Наш слой (не Krita): BrushPreset — настройки кисти + вызовы этих функций, XML-пресет;
# BrushSettingsPanel — виджет настроек. Настоящие KisSpacingOption/KisSpacingOptionData
# требуют pigment и kritaui (Блоки 6–7) — здесь взята их семантика, см. docs/qt/krita-blocks.md.
set(KRITA_BLOCK3_SOURCES
    krita/libs/image/brushengine/kis_paintop_utils.cpp
)
set(KRITA_BLOCK3_INCLUDE_DIRS ${KRITA_BLOCK2_INCLUDE_DIRS})

# --- Блок 4: очередь штрихов --------------------------------------------------------------
# Из Krita взяты типы штриха как есть: kis_stroke.{h,cpp}, kis_stroke_job.h,
# kis_stroke_job_strategy.{h,cpp}, kis_stroke_strategy.{h,cpp}, KisLodPreferences.h,
# KisStrokesQueueMutatedJobInterface.{h,cpp}, kis_strokes_queue_undo_result.h,
# kis_runnable*.h и libs/command/kundo2magicstring.{h,cpp} (LGPL-2.0-or-later).
# Сама KisStrokesQueue НЕ переносится: её замыкание — 92 файла с pigment/paint device/
# KisUpdaterContext (Блок 6). Наш аналог её API — src/StrokeQueue.{h,cpp}, см.
# docs/qt/krita-blocks.md §4.
set(KRITA_BLOCK4_SOURCES
    krita/libs/image/kis_stroke_job_strategy.cpp
    krita/libs/image/kis_stroke_strategy.cpp
    krita/libs/image/kis_stroke.cpp
    krita/libs/image/KisStrokesQueueMutatedJobInterface.cpp
    krita/libs/command/kundo2magicstring.cpp
)
# krita/libs/command — ради kundo2magicstring.h: его подключает kis_stroke_strategy.h по имени.
set(KRITA_BLOCK4_INCLUDE_DIRS ${KRITA_BLOCK3_INCLUDE_DIRS} krita/libs/command)

# --- Блок 5: матчер ввода (KisShortcutMatcher) --------------------------------------------
# Взято из libs/ui/input как есть: kis_shortcut_matcher.{h,cpp}, kis_abstract_shortcut.*,
# kis_single_action_shortcut.*, kis_stroke_shortcut.*, kis_touch_shortcut.*,
# kis_native_gesture_shortcut.*, KisTouchpadScrollShortcut.*, KisTouchHoldEventsPostponer.*,
# kis_shortcut_configuration.*, KisInputActionGroup.* и kis_abstract_input_action.*.
# Не взяты (см. docs/qt/krita-blocks.md §5): kis_input_manager.* (60+ файлов UI),
# kis_extended_modifiers_mapper.* (нужен только KisInputManager) и kis_config.h (pigment).
# Каталоги: libs/ui — ради `#include <input/kis_touch_shortcut.h>`, libs/ui/input — остальное.
set(KRITA_BLOCK5_SOURCES
    krita/libs/ui/input/KisInputActionGroup.cpp
    krita/libs/ui/input/kis_abstract_input_action.cpp
    krita/libs/ui/input/kis_abstract_shortcut.cpp
    krita/libs/ui/input/kis_single_action_shortcut.cpp
    krita/libs/ui/input/kis_stroke_shortcut.cpp
    krita/libs/ui/input/kis_shortcut_configuration.cpp
    krita/libs/ui/input/kis_touch_shortcut.cpp
    krita/libs/ui/input/kis_native_gesture_shortcut.cpp
    krita/libs/ui/input/KisTouchpadScrollShortcut.cpp
    krita/libs/ui/input/KisTouchHoldEventsPostponer.cpp
    krita/libs/ui/input/kis_shortcut_matcher.cpp
)
set(KRITA_BLOCK5_INCLUDE_DIRS ${KRITA_BLOCK4_INCLUDE_DIRS} krita/libs/ui krita/libs/ui/input)

# --- Блок 6: тайлы (KisTiledDataManager) и цвет/пигмент (KoColorSpace) ---------------------
# Из Krita взяты как есть:
#   * libs/image/tiles3 — тайлы 64×64: kis_tile, kis_tile_data, менеджер данных, extent,
#     memento-менеджер, хранилище тайлов и пулер (KisTileDataStore/KisTileDataPooler);
#   * libs/image/tiles3/swap — своп тайлов на диск: chunk allocator, memory window,
#     swapped data store, компрессоры (LZF и «легаси»), swapper;
#   * libs/pigment — KoColorSpace, KoCompositeOp(+Registry), базовые цветовые модели
#     (KoColorModelStandardIds), KoColorConversions и RGBA8-пространство
#     (colorspaces/KoRgbU8ColorSpace на стратегии KoSimpleColorSpace<KoBgrU8Traits>);
#   * libs/global/KoID.cpp — идентификаторы моделей/глубин/операций.
# Не взято (Блок 7, см. docs/qt/krita-blocks.md §6): KoColor, реестр цветовых пространств,
# конверсии (convertPixelsTo/*A16/createColorConverter/proofing), icc-движок lcms2,
# фабрики трансформаций, оптимизированные композитные операции (KoOptimizedCompositeOpFactory,
# SIMD) и дайзеринг. В KoColorSpace.cpp эти функции заглушены — см. комментарии там.
set(KRITA_BLOCK6_SOURCES
    krita/libs/global/KoID.cpp
    krita/libs/global/KisRegion.cpp
    krita/libs/image/tiles3/KisTiledExtentManager.cpp
    krita/libs/image/tiles3/kis_tile.cc
    krita/libs/image/tiles3/kis_tile_data.cc
    krita/libs/image/tiles3/kis_tile_data_store.cc
    krita/libs/image/tiles3/kis_tile_data_pooler.cc
    krita/libs/image/tiles3/kis_memento_manager.cc
    krita/libs/image/tiles3/kis_tiled_data_manager.cc
    krita/libs/image/tiles3/swap/kis_abstract_compression.cpp
    krita/libs/image/tiles3/swap/kis_abstract_tile_compressor.cpp
    krita/libs/image/tiles3/swap/kis_chunk_allocator.cpp
    krita/libs/image/tiles3/swap/kis_legacy_tile_compressor.cpp
    krita/libs/image/tiles3/swap/kis_lzf_compression.cpp
    krita/libs/image/tiles3/swap/kis_memory_window.cpp
    krita/libs/image/tiles3/swap/kis_swapped_data_store.cpp
    krita/libs/image/tiles3/swap/kis_tile_compressor_2.cpp
    krita/libs/image/tiles3/swap/kis_tile_data_swapper.cpp
    krita/libs/pigment/KoColorSpace.cpp
    krita/libs/pigment/KoCompositeOp.cpp
    krita/libs/pigment/KoCompositeOpRegistry.cpp
    krita/libs/pigment/KoColorConversions.cpp
    krita/libs/pigment/KoColorModelStandardIds.cpp
    krita/libs/pigment/colorspaces/KoRgbU8ColorSpace.cpp
    krita/libs/pigment/DebugPigment.cpp
    krita/libs/pigment/KoColorProfile.cpp
    krita/libs/pigment/KoColorimetryUtils.cpp
    krita/libs/pigment/KoColorSpaceMaths.cpp
    krita/libs/pigment/KoColorTransformation.cpp
    krita/libs/pigment/KoAlphaMaskApplicatorBase.cpp
    krita/libs/pigment/colorprofiles/KoDummyColorProfile.cpp
    krita/glue/koalphamaskapplicatorfactory_stub.cpp
)
set(KRITA_BLOCK6_INCLUDE_DIRS
    ${KRITA_BLOCK5_INCLUDE_DIRS}
    krita/libs/pigment
    krita/libs/pigment/colorspaces
    krita/libs/pigment/compositeops
    krita/libs/pigment/colorprofiles
    krita/libs/image/tiles3
    krita/libs/image/tiles3/swap
)

# --- Блок 7: KoColor, реестр цветовых пространств и конверсии ------------------------------
# Из Krita взяты как есть:
#   * KoColor — значение цвета «пространство + профиль + пиксель»: преобразование
#     (convertTo), XML-сериализация, доступ к каналам;
#   * KoColorSpaceRegistry — реестр пространств и профилей Krita (ленивое создание
#     пространств, кеш по id+профилю, rgb8/rgb16/lab16/alpha8, цветовые преобразования);
#   * KoColorConversionSystem + KoColorConversionCache + преобразования
#     (KoColorConversionTransformation, KoCopyColorConversionTransformation,
#     KoMultipleColorConversionTransformation, KoColorConversionAlphaTransformation,
#     KoConversionTransformationFactory) и движок KoColorSpaceEngine с «простым» движком
#     (KoSimpleColorSpaceEngine) — конверсия через QColor, как в Krita без lcms2;
#   * цветовые пространства RGBA16 (KoRgbU16ColorSpace), LABA16 (KoLabColorSpace),
#     ALPHA8/16/32 (KoAlphaColorSpace).
# Не взято (Блок 8): icc-движок (lcms2), KoColorSpaceEngine для icc, KoColorProfileStorage
# (заменён нашим лёгким хранилищем), загрузка плагинов пространств (KoPluginLoader),
# SIMD-композитные операции (KoOptimizedCompositeOpFactory) и дайзеринг.
set(KRITA_BLOCK7_SOURCES
    krita/libs/pigment/KoColor.cpp
    krita/libs/pigment/KoColorSpaceRegistry.cpp
    krita/libs/pigment/KoColorConversionSystem.cpp
    krita/libs/pigment/KoColorConversionCache.cpp
    krita/libs/pigment/KoColorConversionTransformation.cpp
    krita/libs/pigment/KoColorConversionTransformationFactory.cpp
    krita/libs/pigment/KoColorConversionAlphaTransformation.cpp
    krita/libs/pigment/KoCopyColorConversionTransformation.cpp
    krita/libs/pigment/KoMultipleColorConversionTransformation.cpp
    krita/libs/pigment/KoColorSpaceEngine.cpp
    krita/libs/pigment/KoColorSpaceFactory.cpp
    krita/libs/pigment/KoColorTransformationFactory.cpp
    krita/libs/pigment/KoColorTransformationFactoryRegistry.cpp
    krita/libs/pigment/KoFallBackColorTransformation.cpp
    krita/libs/pigment/colorspaces/KoSimpleColorSpaceEngine.cpp
    krita/libs/pigment/colorspaces/KoRgbU16ColorSpace.cpp
    krita/libs/pigment/colorspaces/KoLabColorSpace.cpp
    krita/libs/pigment/colorspaces/KoAlphaColorSpace.cpp
    krita/libs/pigment/compositeops/KoAlphaDarkenParamsWrapper.cpp
    krita/libs/pigment/compositeops/KoColorSpaceBlendingPolicy.cpp
)
set(KRITA_BLOCK7_INCLUDE_DIRS
    ${KRITA_BLOCK6_INCLUDE_DIRS}
    krita/glue
)

# Блок 8: ICC на lcms2 и пространство XYZA/F32. Оба файла — наши (qt/krita/glue):
# в снимке KDE/krita@3e209ff6 исходников плагина plugins/color/lcms2engine нет,
# поэтому icc-движок и F32-пространство написаны заново на API pigment Krita.
# Расширенные композитные операции (полный набор режимов Krita без SIMD) —
# header-only: krita/glue/vt_composite_ops_all.h.
set(KRITA_BLOCK8_SOURCES
    krita/glue/vt_icc.cpp
    krita/glue/vt_xyz_f32_colorspace.cpp
)

# --- Блок 9: ICC-профили из файлов, дайзеринг, GRAYA/U8 --------------------------------
# Из Krita скопировано настоящее хранилище профилей `libs/pigment/KoColorProfileStorage`
# (GPL-2.0-or-later): оно пришло на смену нашей заглушке KoColorProfileStorageLite.h из
# Блока 7. Дайзеринг использует уже скопированные `KisDitherMaths.h`/`KisDitherOpImpl.h`/
# `dithering/KisRgbDitherOpFactory.h` (GPL-2.0-or-later) — новых файлов Krita не нужно,
# вся связка наша. GRAYA/U8 собран на шаблонах pigment (`KoSimpleColorSpace` +
# `KoGrayU8Traits`), потому что пространств GRAY/CMYK/YCbCr в снимке 3e209ff6 нет.
set(KRITA_BLOCK9_SOURCES
    krita/libs/pigment/KoColorProfileStorage.cpp
    krita/glue/vt_icc_profile.cpp
    krita/glue/vt_dither.cpp
    krita/glue/vt_gray_u8_colorspace.cpp
)
set(KRITA_BLOCK8_INCLUDE_DIRS
    ${KRITA_BLOCK7_INCLUDE_DIRS}
)
# Блок 9 ничего не добавлял к набору каталогов Блока 8 — переменная заводится, чтобы имя
# существовало (CMake молча разворачивает неопределённую `${...}` в пустую строку, и это
# уже один раз стоило нам падения сборки в Блоке 10).
set(KRITA_BLOCK9_INCLUDE_DIRS ${KRITA_BLOCK8_INCLUDE_DIRS})

# --- Блок 10: стабилизатор штриха и кривые давления/скорости ----------------------------
# Скопировано из Krita как есть (GPL-2.0-or-later):
#   * libs/image/kis_cubic_curve.{h,cpp} + kis_cubic_curve_spline.h — кривая Krita
#     (Eigen::SparseLU для кубического сплайна; Eigen у нас уже есть с Блока 2);
#   * libs/ui/tool/KisStabilizerDelayedPaintHelper.{h,cpp} — отложенная отрисовка (QTimer
#     + QQueue, 20 мс);
#   * libs/ui/tool/kis_stabilized_events_sampler.{h,cpp} — «размазывание» событий пера по
#     времени с интерполяцией (KisPaintInformation::mix).
# Наши адаптеры (qt/krita/glue, тоже GPL-2.0-or-later):
#   * vt_cubic_curve.h          — адаптер кривой Krita: `vt::CubicCurve` = `KisCubicCurve`
#                                 (скопирован выше целиком) + `curveFromString()`/
#                                 `curveToString()` с штатной обработкой пустой строки;
#   * vt_curve_math.h           — `scalingToAdditive`/`additiveToScaling`/`wrapValue`
#                                 (KisDynamicSensor + KisAlgebra2D);
#   * vt_curve_option.{h,cpp}   — математика KisCurveOption (ValueComponents, curveMode,
#                                 sizeLikeValue/rotationLikeValue, строковые id сенсоров);
#   * vt_dynamic_sensors.{h,cpp} — сенсоры KisDynamicSensor* (давление, скорость, наклон,
#                                 fuzzy, fade/distance/time) без KoID и XML;
#   * vt_speed_smoother.{h,cpp}  — KisSpeedSmoother без boost::circular_buffer и KisConfig.
set(KRITA_BLOCK10_INCLUDE_DIRS
    ${KRITA_BLOCK9_INCLUDE_DIRS}
    krita/libs/ui/tool
    krita/glue
)
# `BrushPreset` (кривые давления/скорости) собирают тесты Блоков 2, 3 и 4 — они появились
# раньше Блока 10 и не тянут стабилизатор. Им нужна только сама математика кривых, без
# помощника отложенной отрисовки, сэмплера и сенсоров. Один и тот же список — чтобы
# `vt_curve_option.cpp`/`kis_cubic_curve.cpp` не попали в таргет дважды.
set(KRITA_CURVE_SOURCES
    krita/libs/image/kis_cubic_curve.cpp
    krita/glue/vt_curve_option.cpp
    # `vt_curve_option.cpp` создаёт сенсоры (`createSensor()`, 16 классов), поэтому без этого
    # файла таргеты с BrushPreset падали в линковке на `Sensor::parameter` и всех ctor'ах.
    krita/glue/vt_dynamic_sensors.cpp
)
set(KRITA_BLOCK10_SOURCES
    ${KRITA_CURVE_SOURCES}
    krita/libs/ui/tool/KisStabilizerDelayedPaintHelper.cpp
    krita/libs/ui/tool/kis_stabilized_events_sampler.cpp
    krita/glue/vt_speed_smoother.cpp
)


add_executable(vibetoon-qt WIN32
    resources/icons.qrc
    src/main.cpp
    src/MainWindow.cpp
    src/MainWindow.h
    src/StudioShell.cpp
    src/StudioShell.h
    src/TemporaryEraser.cpp
    src/TemporaryEraser.h
    src/CanvasHostWidget.cpp
    src/CanvasHostWidget.h
    src/WindowSessionFilter.cpp
    src/WindowSessionFilter.h
    src/NativeWindowMessageGuard.h
    src/CommandBus.cpp
    src/CommandBus.h
    src/ShortcutMap.cpp
    src/ShortcutMap.h
    src/InputRouter.cpp
    src/InputRouter.h
    src/CommandAction.cpp
    src/CommandAction.h
    src/StrokeSampler.cpp
    src/StrokeSampler.h
    src/StrokeSpeed.cpp
    src/StrokeSpeed.h
    src/StrokeStepper.cpp
    src/StrokeStepper.h
    src/BrushPreset.cpp
    src/BrushPreset.h
    src/BrushSettingsPanel.cpp
    src/BrushSettingsPanel.h
    src/StrokeQueue.cpp
    src/StrokeQueue.h
    src/PaintStrokeStrategy.cpp
    src/PaintStrokeStrategy.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK3_SOURCES}
    ${KRITA_BLOCK4_SOURCES}
    ${KRITA_BLOCK5_SOURCES}
    ${KRITA_BLOCK6_SOURCES}
    ${KRITA_BLOCK7_SOURCES}
    ${KRITA_BLOCK8_SOURCES}
    ${KRITA_BLOCK9_SOURCES}
    ${KRITA_BLOCK10_SOURCES}
    src/StrokeStabilizer.cpp
    src/StrokeStabilizer.h
    src/TileSurface.cpp
    src/CanvasView.cpp
    src/CanvasView.h
    src/CanvasPipeline.cpp
    src/CanvasPipeline.h
    src/SelectionMask.cpp
    src/SelectionMask.h
    src/BucketFill.cpp
    src/BucketFill.h
    src/LayerStack.cpp
    src/LayerStack.h
    src/TimelineModel.cpp
    src/TimelineModel.h
    src/ProjectIO.cpp
    src/ProjectIO.h
    src/UndoStack.cpp
    src/UndoStack.h
    src/DxgiSwapChain.cpp
    src/DxgiSwapChain.h
)

if(WIN32)
    configure_file(resources/vibetoon.rc.in ${CMAKE_CURRENT_BINARY_DIR}/vibetoon.rc @ONLY)
    target_sources(vibetoon-qt PRIVATE ${CMAKE_CURRENT_BINARY_DIR}/vibetoon.rc)
endif()

target_include_directories(vibetoon-qt PRIVATE src ${KRITA_BLOCK8_INCLUDE_DIRS} ${KRITA_BLOCK10_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml Qt6::Svg ${VT_EIGEN_TARGET} vt-lcms)

# Тесты каркаса: реестр горячих клавиш проверяется без GPU и без GUI, только QtCore.
# Так C++-часть не остаётся «написанной, но никогда не собранной».
enable_testing()
add_executable(vibetoon-qt-dxgi-guard-tests tests/dxgi_initialization_test.cpp)
target_include_directories(vibetoon-qt-dxgi-guard-tests PRIVATE src)
target_link_libraries(vibetoon-qt-dxgi-guard-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets)
add_test(NAME DxgiInitializationGuard COMMAND vibetoon-qt-dxgi-guard-tests)
find_package(Python3 COMPONENTS Interpreter QUIET)
if(Python3_Interpreter_FOUND)
    add_test(NAME ComposeResourceManifest COMMAND ${Python3_EXECUTABLE} ${CMAKE_CURRENT_SOURCE_DIR}/tests/compose_resources_test.py ${CMAKE_CURRENT_SOURCE_DIR}/..)
endif()
add_executable(vibetoon-qt-compose-icon-tests tests/compose_icon_test.cpp resources/icons.qrc)
target_link_libraries(vibetoon-qt-compose-icon-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Svg)
add_test(NAME ComposeQIconResources COMMAND vibetoon-qt-compose-icon-tests)
set_tests_properties(ComposeQIconResources PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
# Отдельный исполняемый файл на каждую группу: падение одного не скрывает остальные.
add_executable(vibetoon-qt-tests
    tests/shortcut_map_test.cpp
    src/ShortcutMap.cpp
    src/ShortcutMap.h
)
add_executable(vibetoon-qt-stroke-tests
    tests/stroke_sampler_test.cpp
    src/StrokeSampler.cpp
    src/StrokeSampler.h
)
add_executable(vibetoon-qt-temporary-eraser-tests
    tests/temporary_eraser_test.cpp
    src/TemporaryEraser.cpp
    src/TemporaryEraser.h
)
target_include_directories(vibetoon-qt-temporary-eraser-tests PRIVATE src)
target_link_libraries(vibetoon-qt-temporary-eraser-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets)
add_test(NAME TemporaryEraser COMMAND vibetoon-qt-temporary-eraser-tests)
set_tests_properties(TemporaryEraser PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
# Тест Блока 1: родной слой Krita (спейсинг/тайминг/измеритель скорости) + наша обёртка.
# Отдельный исполняемый файл: падение одного теста не скрывает остальные.
add_executable(vibetoon-qt-krita-tests
    tests/krita_block1_test.cpp
    src/StrokeSampler.cpp
    src/StrokeSampler.h
    src/StrokeSpeed.cpp
    src/StrokeSpeed.h
    ${KRITA_BLOCK1_SOURCES}
)
# Тест Блока 2: движок шага оттисков Krita (KisDistanceInformation) и родной paintLine().
add_executable(vibetoon-qt-krita2-tests
    tests/krita_block2_test.cpp
    src/StrokeStepper.cpp
    src/StrokeStepper.h
    src/BrushPreset.cpp
    src/BrushPreset.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK3_SOURCES}
    ${KRITA_CURVE_SOURCES}
)
target_include_directories(vibetoon-qt-krita2-tests PRIVATE src ${KRITA_BLOCK2_INCLUDE_DIRS})
# Widgets нужен из-за KisPortingUtils.h (там QWidget/QScreen для DPI): его подключает
# kis_dom_utils.h, а тот — XML-сериализация Krita.
target_link_libraries(vibetoon-qt-krita2-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET})
target_include_directories(vibetoon-qt-krita-tests PRIVATE ${KRITA_BLOCK1_INCLUDE_DIRS})
# QVector2D (нужен kis_spacing_information.h) живёт в QtGui, а не в QtCore.
target_link_libraries(vibetoon-qt-krita-tests PRIVATE Qt6::Gui)
foreach(test_target vibetoon-qt-tests vibetoon-qt-stroke-tests vibetoon-qt-krita-tests vibetoon-qt-temporary-eraser-tests)
    target_include_directories(${test_target} PRIVATE src)
    target_link_libraries(${test_target} PRIVATE Qt6::Core)
    # Скопированный из Krita kis_global.h работает с шаблонами, а windows.h (через Qt)
    # приносит макросы min/max — от них защищаемся так же, как основной target.
    if(WIN32)
        target_compile_definitions(${test_target} PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    endif()
    if(MSVC)
        target_compile_options(${test_target} PRIVATE /W4 /permissive- /utf-8)
    else()
        target_compile_options(${test_target} PRIVATE -Wall -Wextra)
    endif()
endforeach()
add_test(NAME ShortcutMap COMMAND vibetoon-qt-tests)
add_test(NAME StrokeSampler COMMAND vibetoon-qt-stroke-tests)
# Тест Блока 3: спейсинг/аэрозоль из настроек кисти (родные effectiveSpacing/effectiveTiming).
add_executable(vibetoon-qt-krita3-tests
    tests/krita_block3_test.cpp
    src/StrokeStepper.cpp
    src/StrokeStepper.h
    src/BrushPreset.cpp
    src/BrushPreset.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK3_SOURCES}
    ${KRITA_CURVE_SOURCES}
)
target_include_directories(vibetoon-qt-krita3-tests PRIVATE src ${KRITA_BLOCK3_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita3-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET})
add_test(NAME KritaBrushSpacing COMMAND vibetoon-qt-krita3-tests)

# Тест Блока 4: очередь штрихов. Половина проверок — на типах Krita (KisStroke/KisStrokeJob/
# KisStrokeStrategy) с журналирующей стратегией, вторая — на реальном движке оттисков
# (PaintStrokeStrategy + StrokeStepper): завершение и отмена штриха без зависших состояний.
add_executable(vibetoon-qt-krita4-tests
    tests/krita_block4_test.cpp
    src/StrokeQueue.cpp
    src/StrokeQueue.h
    src/PaintStrokeStrategy.cpp
    src/PaintStrokeStrategy.h
    src/StrokeStepper.cpp
    src/StrokeStepper.h
    src/BrushPreset.cpp
    src/BrushPreset.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK3_SOURCES}
    ${KRITA_BLOCK4_SOURCES}
    ${KRITA_CURVE_SOURCES}
)
target_include_directories(vibetoon-qt-krita4-tests PRIVATE src ${KRITA_BLOCK4_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita4-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET})
add_test(NAME KritaStrokesQueue COMMAND vibetoon-qt-krita4-tests)

# Тест Блока 5: матчер ввода Krita (`KisShortcutMatcher`) и наш мост `vt::InputRouter`.
# Половина проверок — на upstream-типах (KisSingleActionShortcut, KisShortcutConfiguration),
# вторая — на поведении оболочки: команды реестра, автоповтор, рассинхрон модификаторов,
# жесты Idle/Ready/Running, потеря фокуса, текстовое поле и попап.
add_executable(vibetoon-qt-krita5-tests
    tests/krita_block5_test.cpp
    src/InputRouter.cpp
    src/InputRouter.h
    src/CommandAction.cpp
    src/CommandAction.h
    src/ShortcutMap.cpp
    src/ShortcutMap.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK3_SOURCES}
    ${KRITA_BLOCK4_SOURCES}
    ${KRITA_BLOCK5_SOURCES}
)
target_include_directories(vibetoon-qt-krita5-tests PRIVATE src ${KRITA_BLOCK5_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita5-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET})
add_test(NAME KritaShortcutMatcher COMMAND vibetoon-qt-krita5-tests)

# Тест Блока 6: тайлы Krita и цвет/пигмент. Проверяется код Krita как есть —
# `KisTiledDataManager` (запись/чтение байтов, границы тайла 64×64, extent, copy-on-write,
# очистка), `KoColorSpace` RGBA8 (размер пикселя, каналы, идентификаторы модели/глубины,
# QColor↔пиксель, альфа) и композитная операция `KoCompositeOpOver` (маска, непрозрачность,
# порядок «источник поверх приёмника»). Плюс наш слой `vt::TileSurface`: оттиск кисти,
# нарезка оттиска на патчи по тайлам (в том числе через стык четырёх тайлов).
add_executable(vibetoon-qt-krita6-tests
    tests/krita_block6_test.cpp
    src/TileSurface.cpp
    src/TileSurface.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK6_SOURCES}
    ${KRITA_BLOCK7_SOURCES}
    ${KRITA_BLOCK8_SOURCES}
    ${KRITA_BLOCK9_SOURCES}
)
target_include_directories(vibetoon-qt-krita6-tests PRIVATE src ${KRITA_BLOCK8_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita6-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET} vt-lcms)
add_test(NAME KritaTilesAndPigment COMMAND vibetoon-qt-krita6-tests)

# Тест Блока 7: KoColor, реестр цветовых пространств и конверсии.
# Проверяется код Krita как есть: реестр (rgb8/rgb16/lab16/alpha8, ленивое создание,
# кеш по id+профилю, профили), KoColor (создание из QColor/пикселя, каналы, прозрачность,
# convertTo между пространствами, XML round-trip) и конверсии (convertPixelsTo RGBA8↔RGBA16
# и RGBA8↔LABA16 через «простой» движок Krita, копирование без конверсии, кеш конверсий).
add_executable(vibetoon-qt-krita7-tests
    tests/krita_block7_test.cpp
    src/TileSurface.cpp
    src/TileSurface.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK6_SOURCES}
    ${KRITA_BLOCK7_SOURCES}
    ${KRITA_BLOCK8_SOURCES}
    ${KRITA_BLOCK9_SOURCES}
)
target_include_directories(vibetoon-qt-krita7-tests PRIVATE src ${KRITA_BLOCK8_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita7-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET} vt-lcms)
add_test(NAME KritaColorsAndRegistry COMMAND vibetoon-qt-krita7-tests)

# Тест Блока 8: ICC (lcms2), XYZA/F32 + gamutXYY/estimatedTRCXYY, расширенный композит.
# Проверяется: lcms-конверсии RGBA8↔LABA16 (значения каналов и счётчик вызовов lcms),
# граничные случаи (неподдержанная пара, нулевые пиксели), регистрация XYZA/F32 и
# gamut-полигон RGBA8 (белая точка D65), режимы наложения MULTIPLY/SCREEN/DIFFERENCE/
# DARKEN на RGBA8 и RGBA16, оттиск TileSurface цветом Lab (через lcms).
add_executable(vibetoon-qt-krita8-tests
    tests/krita_block8_test.cpp
    src/TileSurface.cpp
    src/TileSurface.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK6_SOURCES}
    ${KRITA_BLOCK7_SOURCES}
    ${KRITA_BLOCK8_SOURCES}
    ${KRITA_BLOCK9_SOURCES}
)
target_include_directories(vibetoon-qt-krita8-tests PRIVATE src ${KRITA_BLOCK8_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita8-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET} vt-lcms)
add_test(NAME KritaIccAndGamut COMMAND vibetoon-qt-krita8-tests)

# Сквозной тест холста (раунд 32): ввод штриха → очередь штрихов Krita (Блок 4) → оттиски
# движка шага (Блоки 2–3) → тайловый слой `KisTiledDataManager` (Блок 6) → кадр для экрана
# (`TileSurface::toImage`, формат ARGB32 = байты RGBA8 Krita) → отмена текущего штриха и
# undo последнего завершённого. Плюс наш `vt::CanvasView`: зум под курсором и панорама.
# Сквозной тест использует offscreen QWidget host для проверки тех же input adapters, что зовёт окно.
add_executable(vibetoon-qt-canvas-tests
    tests/canvas_pipeline_test.cpp
    src/CanvasHostWidget.cpp src/CanvasHostWidget.h
    src/DxgiSwapChain.cpp src/DxgiSwapChain.h
    src/TemporaryEraser.cpp src/TemporaryEraser.h
    src/StrokeSpeed.cpp src/StrokeSpeed.h
    src/BucketFill.cpp src/BucketFill.h
    src/SelectionMask.cpp src/SelectionMask.h
    src/CanvasPipeline.cpp src/TimelineModel.cpp src/ProjectIO.cpp
    src/CanvasPipeline.h src/ProjectIO.h
    src/LayerStack.cpp
    src/LayerStack.h
    src/UndoStack.cpp
    src/UndoStack.h
    src/StrokeStabilizer.cpp
    src/StrokeStabilizer.h
    src/CanvasView.cpp
    src/CanvasView.h
    src/TileSurface.cpp
    src/TileSurface.h
    src/StrokeQueue.cpp
    src/StrokeQueue.h
    src/PaintStrokeStrategy.cpp
    src/PaintStrokeStrategy.h
    src/StrokeStepper.cpp
    src/StrokeStepper.h
    src/BrushPreset.cpp
    src/BrushPreset.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK3_SOURCES}
    ${KRITA_BLOCK4_SOURCES}
    ${KRITA_BLOCK6_SOURCES}
    ${KRITA_BLOCK7_SOURCES}
    ${KRITA_BLOCK8_SOURCES}
    ${KRITA_BLOCK9_SOURCES}
    ${KRITA_BLOCK10_SOURCES}
)
target_include_directories(vibetoon-qt-canvas-tests PRIVATE src ${KRITA_BLOCK10_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-canvas-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET} vt-lcms)
if(WIN32)
    target_compile_definitions(vibetoon-qt-canvas-tests PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _WIN32_WINNT=0x0A00)
    target_link_libraries(vibetoon-qt-canvas-tests PRIVATE d3d11 dxgi user32)
endif()
add_test(NAME KritaCanvasPipeline COMMAND vibetoon-qt-canvas-tests)
set_tests_properties(KritaCanvasPipeline PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")

# Isolated scanline flood-fill test; cel transaction Undo/Redo is covered by KritaCanvasPipeline.
add_executable(vibetoon-qt-bucket-fill-tests tests/bucket_fill_test.cpp src/BucketFill.cpp src/BucketFill.h)
target_include_directories(vibetoon-qt-bucket-fill-tests PRIVATE src)
target_link_libraries(vibetoon-qt-bucket-fill-tests PRIVATE Qt6::Core Qt6::Gui)
add_test(NAME BucketFill COMMAND vibetoon-qt-bucket-fill-tests)

add_executable(vibetoon-qt-selection-tests
    tests/selection_mask_test.cpp
    src/SelectionMask.cpp src/SelectionMask.h
    src/ShortcutMap.cpp src/ShortcutMap.h
    src/TemporaryEraser.cpp src/TemporaryEraser.h
)
target_include_directories(vibetoon-qt-selection-tests PRIVATE src)
target_link_libraries(vibetoon-qt-selection-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets)
add_test(NAME SelectionMask COMMAND vibetoon-qt-selection-tests)
set_tests_properties(SelectionMask PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")

# Тест Блока 9: ICC-профили из файлов, дайзеринг Krita и GRAYA/U8.
# Проверяется: настоящее хранилище профилей Krita вместо заглушки Блока 7; чтение ICC
# из памяти и из файла (lcms2), регистрация в реестре и `rgb8(profile)`; граничные
# случаи (пустые данные, мусор, короткий файл, отсутствующий файл); маска и операции
# дайзеринга Krita (`addStandardDitherOps`), применение в `TileSurface::stampDab`
# для 16-битного цвета (2+ значения в строке, ±1, среднее сохраняется) и неизменность
# 8-битного источника; GRAYA/U8 (регистрация, каналы, Rec.709, конверсии RGBA8/LABA16,
# альфа, оттиск серым KoColor, композит OVER, clone).
add_executable(vibetoon-qt-krita9-tests
    tests/krita_block9_test.cpp
    src/TileSurface.cpp
    src/TileSurface.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK6_SOURCES}
    ${KRITA_BLOCK7_SOURCES}
    ${KRITA_BLOCK8_SOURCES}
    ${KRITA_BLOCK9_SOURCES}
)
target_include_directories(vibetoon-qt-krita9-tests PRIVATE src ${KRITA_BLOCK8_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita9-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET} vt-lcms)
add_test(NAME KritaIccDitherAndGray COMMAND vibetoon-qt-krita9-tests)

# Тест Блока 10: стабилизатор штриха и кривые давления/скорости.
# Проверяется: скопированный `KisCubicCurve` (значения, identity, transfer-таблицы,
# строка пресета, corner-точки, сравнение и копирование), адаптеры кривых
# (`vt::CurveOption`: sizeLike/rotationLike, все режимы агрегации, границы), сенсоры
# (`vt::dynamic_sensors`: давление, скорость, наклон, fuzzy, fade/distance/time,
# преобразования кривой), `vt::SpeedSmoother`, скопированный
# `KisStabilizerDelayedPaintHelper` (очередь, ≥1 точка, дорисовка) и
# `KisStabilizedEventsSampler` (интерполяция по времени), а также наш
# `vt::StrokeStabilizer` (сглаживание дрожания, порядок точек, «хвост», отмена) и
# влияние кривых на размер оттиска/шаг в `vt::BrushPreset` и `vt::CanvasPipeline`.
add_executable(vibetoon-qt-krita10-tests
    tests/krita_block10_test.cpp
    src/StrokeStabilizer.cpp
    src/StrokeStabilizer.h
    src/BrushPreset.cpp
    src/BrushPreset.h
    src/StrokeStepper.cpp
    src/StrokeStepper.h
    src/CanvasPipeline.cpp src/TimelineModel.cpp
    src/CanvasPipeline.h
    src/SelectionMask.cpp src/SelectionMask.h
    src/BucketFill.cpp src/BucketFill.h
    src/LayerStack.cpp
    src/LayerStack.h
    src/UndoStack.cpp
    src/UndoStack.h
    src/StrokeQueue.cpp
    src/StrokeQueue.h
    src/PaintStrokeStrategy.cpp
    src/PaintStrokeStrategy.h
    src/TileSurface.cpp
    src/TileSurface.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK3_SOURCES}
    ${KRITA_BLOCK4_SOURCES}
    ${KRITA_BLOCK6_SOURCES}
    ${KRITA_BLOCK7_SOURCES}
    ${KRITA_BLOCK8_SOURCES}
    ${KRITA_BLOCK9_SOURCES}
    ${KRITA_BLOCK10_SOURCES}
)
target_include_directories(vibetoon-qt-krita10-tests PRIVATE src ${KRITA_BLOCK10_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita10-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET} vt-lcms)
# Скопированные из Krita файлы Блока 10 (`kis_cubic_curve.cpp`, сэмплер, помощник) и наш
# `StrokeStabilizer` держат в заголовках шаблоны (`kis_global.h`, `kis_assert.h`) и Qt-макросы,
# которые на MSVC ломаются от макросов min/max из windows.h — как и у остальных тестов.
if(WIN32)
    target_compile_definitions(vibetoon-qt-krita10-tests PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
endif()
if(MSVC)
    target_compile_options(vibetoon-qt-krita10-tests PRIVATE /W4 /permissive- /utf-8)
else()
    target_compile_options(vibetoon-qt-krita10-tests PRIVATE -Wall -Wextra)
endif()

add_test(NAME KritaStabilizerAndCurves COMMAND vibetoon-qt-krita10-tests)


# Тест Блока 11: стек слоёв, транзакции memento Krita и undo/redo штриха.
add_executable(vibetoon-qt-krita11-tests
    tests/krita_block11_test.cpp
    src/CanvasPipeline.cpp src/TimelineModel.cpp src/CanvasPipeline.h
    src/BucketFill.cpp src/BucketFill.h
    src/SelectionMask.cpp src/SelectionMask.h
    src/LayerStack.cpp src/LayerStack.h
    src/UndoStack.cpp src/UndoStack.h
    src/DxgiSwapChain.cpp src/DxgiSwapChain.h
    src/StrokeStabilizer.cpp src/StrokeStabilizer.h
    src/CanvasView.cpp src/CanvasView.h
    src/TileSurface.cpp src/TileSurface.h
    src/StrokeQueue.cpp src/StrokeQueue.h
    src/PaintStrokeStrategy.cpp src/PaintStrokeStrategy.h
    src/StrokeStepper.cpp src/StrokeStepper.h
    src/BrushPreset.cpp src/BrushPreset.h
    ${KRITA_BLOCK1_SOURCES}
    ${KRITA_BLOCK2_SOURCES}
    ${KRITA_BLOCK3_SOURCES}
    ${KRITA_BLOCK4_SOURCES}
    ${KRITA_BLOCK6_SOURCES}
    ${KRITA_BLOCK7_SOURCES}
    ${KRITA_BLOCK8_SOURCES}
    ${KRITA_BLOCK9_SOURCES}
    ${KRITA_BLOCK10_SOURCES}
)
target_include_directories(vibetoon-qt-krita11-tests PRIVATE src ${KRITA_BLOCK10_INCLUDE_DIRS})
target_link_libraries(vibetoon-qt-krita11-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Xml ${VT_EIGEN_TARGET} vt-lcms)
if(WIN32)
    target_compile_definitions(vibetoon-qt-krita11-tests PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _WIN32_WINNT=0x0A00)
    target_link_libraries(vibetoon-qt-krita11-tests PRIVATE d3d11 dxgi user32)
endif()
if(MSVC)
    target_compile_options(vibetoon-qt-krita11-tests PRIVATE /W4 /permissive- /utf-8)
else()
    target_compile_options(vibetoon-qt-krita11-tests PRIVATE -Wall -Wextra)
endif()
add_test(NAME KritaLayersUndoDxgi COMMAND vibetoon-qt-krita11-tests)

add_executable(vibetoon-qt-timeline-tests tests/timeline_model_test.cpp src/TimelineModel.cpp src/TimelineModel.h)
target_include_directories(vibetoon-qt-timeline-tests PRIVATE src)
target_link_libraries(vibetoon-qt-timeline-tests PRIVATE Qt6::Core)
add_test(NAME TimelineModel COMMAND vibetoon-qt-timeline-tests)

add_executable(vibetoon-qt-studio-color-tests tests/studio_color_math_test.cpp src/StudioColorMath.h)
target_include_directories(vibetoon-qt-studio-color-tests PRIVATE src)
target_link_libraries(vibetoon-qt-studio-color-tests PRIVATE Qt6::Core)
add_test(NAME StudioColorMath COMMAND vibetoon-qt-studio-color-tests)

# Shell persistence is isolated from the DXGI canvas: test QMainWindow dock geometry/state and
# keep the resource-backed UI helper independently linkable.
add_executable(vibetoon-qt-studio-shell-tests
    tests/studio_shell_test.cpp
    src/StudioShell.cpp
    src/StudioShell.h
)
target_include_directories(vibetoon-qt-studio-shell-tests PRIVATE src)
target_link_libraries(vibetoon-qt-studio-shell-tests PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets)
add_test(NAME StudioShellPersistence COMMAND vibetoon-qt-studio-shell-tests)
if(UNIX AND NOT APPLE)
    set_tests_properties(StudioShellPersistence PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
endif()


add_test(NAME KritaLayer COMMAND vibetoon-qt-krita-tests)
add_test(NAME KritaStrokeEngine COMMAND vibetoon-qt-krita2-tests)
# Спейсинг прогоняется через тип Krita, поэтому тесту нужны её заголовки.
target_include_directories(vibetoon-qt-stroke-tests PRIVATE ${KRITA_BLOCK1_INCLUDE_DIRS})
# QVector2D из kis_spacing_information.h — тип QtGui; спейсинг без него не собрать.
target_link_libraries(vibetoon-qt-stroke-tests PRIVATE Qt6::Gui)

if(MSVC)
    target_compile_options(vibetoon-qt PRIVATE /W4 /permissive- /utf-8)
else()
    target_compile_options(vibetoon-qt PRIVATE -Wall -Wextra)
endif()

# Только Windows: рендер-путь — Direct3D 11 / DXGI поверх дочернего HWND.
if(WIN32)
    target_link_libraries(vibetoon-qt PRIVATE d3d11 dxgi user32)
    target_compile_definitions(vibetoon-qt PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _WIN32_WINNT=0x0A00)
endif()

# Установка рядом с Qt-зависимостями (windowsdeployqt делает это в CI/релизе).
include(GNUInstallDirs)
install(TARGETS vibetoon-qt RUNTIME DESTINATION ${CMAKE_INSTALL_BINDIR})
