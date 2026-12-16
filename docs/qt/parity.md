# Qt / Compose parity matrix

Срез сравнения относится к состоянию репозитория после перестройки Studio UI. Qt — отдельная
оболочка в `qt/`, не portable-приложение. «Частично» означает реальную работающую основу с
незакрытой интеграцией, а не полное Compose-поведение.

| Область | Compose (`desktop/`) | Qt (`qt/`) | Статус / следующий шаг |
|---|---|---|---|
| Главное окно | Studio workspace с инструментами, холстом, свойствами и нижним таймлайном | Qt docks, тёмная тема, View menu, центр-холст | Базовая компоновка близка; нет полного parity настройки/сохранения layout |
| Холст и resize | viewport policy, resize debounce, DXGI | Canvas pipeline + swap chain; повтор последнего кадра при native move/resize, отложенный resize | Ручной GPU/DPI прогон Windows обязателен |
| DPI/закрытие | реакция на смену display scale и lifecycle | ScreenChange redraw, session filter, cleanup при close | Не проверено на физических мониторах/драйверах |
| Инструменты/кисть | Compose панели и управление параметрами | BrushSettingsPanel, кисть/ластик и стабилизатор из блоков Qt | Частично; UI-сопоставление всех команд и профилей требует аудита |
| Цвет/слои | цветовые инструменты, редактирование слоёв | LayerStack с add/remove/select/reorder/visibility/opacity/blend | Функциональный одиночный документ; нет PSD node graph/masks |
| Undo/Redo | команды редактора | Canvas undo/redo штрихов и memento слоя в Block 11 | Не эквивалентен полноценной истории документа/KUndo2 |
| Timeline | дорожки/cels, In/Out, playback, ripple, exposure hold, onion/keyframe | TimelineModel: playhead, scrub, In/Out range, loop, blank/track, F5 hold, ripple, onion refs | Модель и контролы есть; cel не хранит отдельный пиксельный документ, onion не рисуется |
| PSD / документ | рабочий document flow | PSD/формат документа не интегрирован в Qt shell | Критический функциональный разрыв |
| Экспорт | Compose экспортные сценарии | Нет полноценного export workflow | Критический функциональный разрыв |
| Хоткеи | общий реестр и текстово-безопасное поведение | ShortcutMap/InputRouter на KisShortcutMatcher; F5 hold shortcut | Частично; нужен сквозной parity-тест QAction/текста/timeline |
| CTest | Android/Desktop tests | Qt CTest группы, включая Block 11 | Добавлен отдельный TimelineModel test; локальный запуск зависит от наличия CMake/Qt/deps |

## Ручной Windows/GPU checklist

1. Запустить Qt Release build на Windows x64 с поддерживаемым D3D11 GPU; проверить первый кадр,
   DXGI fallback, рисование пера/мышью и закрытие приложения во время/после штриха.
2. Перетаскивать каждую грань/угол окна 10–15 секунд: кадр не должен исчезать/мерцать, UI не
   должен зависать; после отпускания проверить один финальный resize и актуальный размер холста.
3. Переместить окно между 100%, 150% и 200% DPI мониторами в обоих направлениях; проверить
   размеры dock, шрифта, canvas, курсора, отсутствие дублирующих swapchain/hwnd ресурсов.
4. Несколько циклов maximize/restore, dock hide/show/float, Alt-F4; проверить отсутствие
   зависших окон/таймеров и чистый выход.
5. Проверить, что frame/track/timeline controls не вводят в заблуждение: пока cel-pixels,
   onion compositing, документ PSD и export явно не заявлены как готовые.
