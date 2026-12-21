# Эталонные паттерны рендера, окон и ввода (и где они живут в коде)

Файл фиксирует, какие именно проверенные движковые практики взяты за основу, чтобы
дальнейшие правки не откатывались к самописным костылям. Для каждого пункта указан
источник-референс и место в репозитории.

## 1. Окно, swap chain, перетаскивание и ресайз

| Паттерн | Референс | Где в коде |
| --- | --- | --- |
| Модальный цикл перемещения/ресайза окна Windows блокирует обычный поток сообщений — кадр надо пере-презентовать, а тяжёлый `ResizeBuffers` отложить | GLFW `src/win32_window.c` (обработка `WM_SIZE`, `WM_ENTERSIZEMOVE`), Dear ImGui #3672 | `compose/app/src/main/cpp/desktop/WinPointer.cpp`: `messageHook` (WH_GETMESSAGE для рамки) и `subclass` (WM_ENTERSIZEMOVE=1 / WM_EXITSIZEMOVE=2 / WM_SIZE=3) → `RendererPreview.onNativeWindowSession` |
| Жест длится — не пересобирать кадр целиком, а лишь повторно вывести уже готовый кадр (DXGI растянет его сам) | DXGI flip-model practice | `RendererPreview.presentCachedForInteraction` → `VibeToonRendererD3D11::presentStretchedFrame` (копия `frame_` в back buffer + перерисовка кольца, без `ResizeBuffers`) |
| Ресайз буферов только на «устоявшемся» размере, защита от нулевых и мусорных размеров | DirectXTK `DeviceResources`, GLFW | `ResizeSmoothing` (дебаунс 120 мс + потолок ожидания), `DesktopRenderHost::resize` (нулевой размер — не ошибка) |
| Ошибки `DXGI_ERROR_DEVICE_REMOVED` / `DEVICE_RESET` — не фатальны: пересоздать устройство и вернуть документ | DirectXTK `DeviceResources::HandleDeviceLost` | `D3D11_DEVICE_LOST:`-префиксы в `VibeToonRendererD3D11.cpp`, `SelectionUploadGuard.isPreviewContextLoss`, `RendererPreview.recoverAfterLoss` |
| После отцепления поверхности кадр в CPU невалиден: буферы сбрасываются, следующий кадр — полный | DirectXTK `DeviceResources` | `DesktopRenderHost::detachPresentSurface` (`frameValid_ = false`, очистка `frameBuffers_`) |

## 2. Состояния и батчинг отрисовки

| Паттерн | Референс | Где в коде |
| --- | --- | --- |
| Готовые состояния смешивания (`Opaque`, `AlphaBlend`, `NonPremultiplied`) вместо ручной сборки на каждый вызов | DirectXTK `CommonStates` | `opaqueBlend_`, `alphaBlend_`, `ringInvertBlend_` создаются один раз в `createStates`; шейдеры только переключают готовый state |
| Пакетная отрисовка штампов кисти одним вызовом (инстансинг) | DirectXTK `SpriteBatch` (батчинг спрайтов) | `kDabBatchVs` + `InstIn` и `DabBatchCB`: одна полоса на пачку сэмплов, поправка перекрытия `1/k` в `dabAlpha` |
| Кэш render target'ов, dirty-rect и переиспользование буферов вместо полного кадра | движковый render pass / bounded regions | `DirtyTracker` (`frameDirty`/`frameFull`), `groupBounds_`, `compositeClip_`, `Accumulator` пинг-понг `canvasA_/canvasB_`, `playFrameCache` |
| Калька в отдельной текстуре-оверлее под композитом | ImGui draw list / layered pass | `ensureOnionCanvas`, финальный проход `kPresentPs` (`canvas over onion`) |

## 3. Ввод и горячие клавиши

| Паттерн | Референс | Где в коде |
| --- | --- | --- |
| Реестр именованных действий + комбинации, контексты, переназначение, сериализация профиля | Godot `InputMap`/`Shortcut`, Dear ImGui #2637, imgui-facet `docs/input.md` | `ShortcutSystem.kt`: `ActionId`, `KeyChord`, `ShortcutContext`, `ShortcutRegistry` (профиль `~/.vibetoon/shortcuts.json`), UI в `StudioShortcuts.kt` |
| Маршрутизация по областям: глобальные / холст / таймлайн, приоритет контекста, блокировка в текстовых полях и попапах | imgui-facet (scopes), ImGui | `ShortcutRegistry.resolve(inTextField, popupOpen, timelineActive)`; три входа в `Main.kt` (KeyEventDispatcher, KeyEventPostProcessor, AWTEventListener) с дедупом по метке события |
| Одна команда — несколько входов, команда не теряется при занятом обработчике | Godot action queue | `HistoryCommandQueue`: нажатия Ctrl+Z/Y копятся, пока занята история или завершается штрих; плюс резервный `KeyListener` на холсте (`RendererPreview`), который срабатывает, только если AWT-диспетчер событие не увидел |

## 4. Что проверяется тестами

* `ShortcutSystemTest` — маршрутизация Ctrl+Z в любом окружении, переназначение, конфликты,
  профиль, разбор «сырого» токена `ctrl+90` (так комбинация печатается в лог).
* `HistoryCommandQueueTest` — порядок и предел очереди отложенных нажатий.
* `ResizeSmoothingTest`, `StudioWindowResizeTest` — политика ресайза окна.
* `EditableSessionModelTest`, `ToolSessionHistoryTest` — отмена штриха на уровне модели.
* Smoke-прогоны (`--renderer-smoke`, `--psd-smoke`) — реальная отрисовка, отмена/повтор через
  `moveStrokeHistory`, ресайз окна (`state.size = 1024x720`) и восстановление после сбоя.

## 5. Диагностика, добавленная в Блоке 1 перевода на Qt

| Что | Референс | Где в коде |
| --- | --- | --- |
| Статистика кадра в строке «кадры/с»: сколько слоёв собрано, сколько отсечено, полная пересборка или по области, калька, группы, readback/present | Tracy/GPU-зоны (тот же принцип: цифры рядом с кадром) | `RendererD3D11::Stats`, `DesktopRenderHost::frameStats()`, JNI `NativeSmoke.renderStats`, строка `[render] N кадр/с (...)` в `RendererPreview.noteFrameForFpsLog`; читается рабочим потоком не чаще раза в секунду |
| Отложенные `Ctrl+Z`/`Ctrl+Y` до готовности превью вместо строки «превью ещё не создано» | Godot action queue | `DeferredActionQueue` (лимит 8), `Main.dispatchHistoryAction`, `LaunchedEffect(preview)` в `Main.kt` |
| Явный UTF-8 для stderr и файла лога, `/utf-8` для MSVC-сборки нативной части | — | `VtLog.install`/`VtLog.encodeRecord`, `compose/app/src/main/cpp/CMakeLists.txt` |
| Каркас Qt-окна с политикой жеста и дебаунсом ресайза (отдельный проект, вне текущей сборки) | GLFW `win32_window.c` (`WM_ENTERSIZEMOVE`/`WM_EXITSIZEMOVE`), Dear ImGui #3672 | `qt/src/WindowSessionFilter`, `qt/src/CanvasHostWidget`; лицензия — `docs/qt/license-and-qt.md` |

## 6. Модель документа, слои и история (Блок 2 перевода на Qt)

| Что | Референс | Где в коде |
| --- | --- | --- |
| История одной линейкой: штрихи и кадры отменяются в порядке действий, новая правка обнуляет повтор в обеих историях | Photoshop/Krita undo stack, Godot `UndoRedo` | `EditableSessionModel`: `historyClock`/`undoStamps`/`timelineUndoStamps`, `nextUndoTarget()`/`pickNewer`, `pushEdit`→`clearTimelineRedo`, `pushTimelineUndo`→`clearRedoStack` |
| Снимок таймлайна без копий пикселей (структура по ссылке), лимит по числу снимков, по структуре и по «пикселям, которые держит история» | dirty-region / structural undo в движковых редакторах | `TimelineSnapshotInternal.structureBytes()`, `timelineHeldPixels()`, `trimTimelineHistory()`; `MAX_TIMELINE_HELD_PIXEL_BYTES` = 1 ГиБ |
| Один буфер на слой вместо двух: base и cel первого кадра — один массив | copy-on-write рабочих буферов | `putInitialLayerPixels` (владеет массивом, делит его с первым кадром), `DetachedLayer.bytes` (дедуп по идентичности) |
| Бюджет пикселей: авто (четверть RAM, 256 МиБ…4 ГиБ) и явное поднятие `-Dvibetoon.pixelBudgetMiB=...`; отказ виден в логе | Unity/Photoshop «не хватает памяти под слой» | `adaptivePixelBudget()`, `refusePixelLayer`, `pixelLoadSummary()`, лог `[psd] пиксели слоёв: ...` и `[history] модель: ...` |

## 7. Холст и камера (Блок 3 перевода на Qt)

| Что | Референс | Где в коде |
| --- | --- | --- |
| Композит холста не зависит от камеры: панорамирование, зум колесом, поворот и смена фона перерисовывают только финальный проход | Photoshop/Krita (навигация не пересобирает слои), кэш «composite pass» в движках | `DirtyTracker::markPresent()` + `presentOnlyDirty()`, `RendererD3D11::setCamera`/`setBackground`, ветка `presentOnly` в `RendererD3D11::render`, флаг `compositeReady_` |
| Кадр «только вывод» виден в статистике: сколько раз слои не пересобирались | Tracy-зоны/счётчики проходов | `Stats::presentOnlyFrames`, `Stats::lastPresentOnly`, строка `[render] N кадр/с (… только-вывод=… readback=… present=…)` |
| Проверка: камера не пересобирает стек, композит не портится, правка слоя снова требует полной пересборки | — | `D3D11RendererSmoke` (блок «Камера и фон не пересобирают композит холста») |
| Хост холста в Qt-порте: дочерняя нативная поверхность под DXGI-цепочку вывода, жест окна без пересборки | GLFW `win32_window.c`, Dear ImGui #3672 | `qt/src/CanvasHostWidget`, `qt/src/WindowSessionFilter` (Блок 1) — подключаются к тому же `RendererD3D11` в следующих блоках |
