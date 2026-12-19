# Qt / Compose parity matrix

Срез относится к состоянию Qt-оболочки в `qt/` после связки timeline/cel buffers и файлового
workflow. Qt остаётся экспериментальной самостоятельной оболочкой, не заменяет portable-релиз.
«Частично» означает реализованный и ограниченный backend, а не полное Compose-поведение.

| Область | Compose (`desktop/`) | Qt (`qt/`) | Статус / gap |
|---|---|---|---|
| Главное окно | Studio workspace с инструментами, холстом, свойствами и нижним таймлайном | Qt docks, тёмная тема, status bar, меню файла/правки/вида | Базовая раскладка; нет полноценного сохранения dock layout и parity настройщика |
| Холст / resize | viewport policy, resize debounce, DXGI | Canvas pipeline, DXGI swap chain, QPainter fallback, deferred resize | Нужна ручная проверка Windows/GPU/DPI |
| Слои | документная модель/PSD node graph | LayerStack: порядок, имя, visibility, opacity, blend, тайловые cels | Нет групп, масок и полной PSD node graph модели |
| Timeline | дорожки/cels, In/Out, playback, ripple, hold, onion | TimelineModel связан с per-cel TileSurface; scrub/playback, blank/duplicate/hold/ripple, undo/redo, tinted onion и cache | Основные пиксельные cels связаны; нет полного Compose animation tooling |
| Инструменты | кисть, маркер, ластик, пипетка, рука, масштаб и расширенные инструменты | Brush/marker/eraser preset selection, rectangular marquee + pixel move, erase composite, eyedropper click, hand pan, zoom click/wheel; brush cursor; временный ластик удержанием E или пером-ластиком | День 1: временный ластик готов в Qt — не меняет выбранный инструмент/пресет, E-autorepeat игнорируется, отпускание/возврат pen и FocusOut снимают override; persistent eraser — Ctrl+E. Нет lasso/selection feather, scale/rotate/free transform; marker использует круглую кисть |
| Кисть / цвет | brush presets, `.vtbrush`, pressure size/alpha, taper, стабилизация, палитра и QR | `.vtbrush` import/export, Qt XML, имя/инструмент, size/spacing/opacity/flow/hardness, pressure-size/alpha, stabilizer, Soft/Strong quadratic interpolation, entry/exit taper; undoable preset/color changes | Tilt response, QR и editor кривых отсутствуют; taper применяется при завершении транзакции и перепроигрывает штрих; hardness — портовая круглая маска |
| Горячие клавиши | единый реестр, пользовательская настройка | ShortcutMap/InputRouter, профили JSON, text-safe одиночные команды, tool/size/zoom actions | Нет Qt UI-редактора профиля; часть глобальных/file actions остаётся ограниченной |
| Undo/Redo | общая история документа | interleaved callbacks для штрихов, timeline, layer name/order/visibility/opacity/blend, brush preset/цвета; add/remove layer snapshot actions | Add/remove undoable через `.vtp` snapshots; перед структурным изменением очищаются только stroke/timeline actions (native memento ownership), direct layer/brush/color actions сохраняются; file operations и часть настроек не транзакционны |
| Проект | полноценный document workflow | собственный `.vtp` JSON: timeline, cel PNG buffers, слои/порядок/видимость/opacity/blend, active layer, onion, brush preset и цвет | Нет PSD layer import/export, группы/маски/полного colorspace metadata и автоматического восстановления незавершённых действий |
| PSD | PSD с редактируемыми слоями | Qt image plugin может открыть PSD как сведённый растр, с предупреждением | Имена/слои/visibility/opacity/blend PSD не импортируются; PSD export отсутствует |
| Экспорт | PNG/sequence/GIF/MOV сценарии | PNG sequence и ZIP из PNG-кадров; GIF через ffmpeg palettegen/paletteuse; MP4/MOV через H.264, yuv420p и even-dimension padding; GUI задаёт FPS | Видео/GIF требуют внешний ffmpeg; PSD export и настройка кодека отсутствуют |
| CTest | Android/Desktop tests | `KritaCanvasPipeline` покрывает проектный round-trip (включая brush/color), PNG sequence/ZIP и taper/interpolation; `KritaStrokeEngine` — preset/vtbrush round-trip; `TemporaryEraser` — keyboard autorepeat/release, tablet eraser→pen, focus reset, text-widget guard и неизменность базовых настроек; `ShortcutMap` проверяет E momentary / Ctrl+E persistent | Тесты зарегистрированы; локальный прогон в sandbox недоступен (нет `cmake` и Qt SDK), результат Qt skeleton CI необходимо подтвердить; Gradle-тесты также заблокированы отсутствующим Java |

## Ручной Windows/GPU и file workflow checklist

1. Собрать Qt Release на Windows x64; проверить первый кадр, DXGI fallback, перо/мышь, отмену штриха и закрытие приложения.
2. Перетаскивать грани окна 10–15 секунд; проверить отсутствие мерцания/зависания и один финальный resize.
3. Переместить окно между 100%, 150% и 200% DPI мониторами; проверить docks, шрифт, brush cursor и отсутствие лишних swapchain/HWND.
4. Проверить кисть: opacity/flow/hardness, pressure, стабилизатор, Off/Soft/Strong, entry/exit taper, `.vtbrush` обмен с Compose, marker/eraser/eyedropper, brush size `[ ]`, удержание E с возвратом, pen↔eraser pointer, FocusOut/Alt+Tab и ввод E в QLineEdit/QSpinBox, сохранение профиля хоткеев.
5. Проверить rectangular marquee, перемещение выбранных пикселей с undo/redo, Hand drag, Space+ЛКМ, zoom click/wheel и eyedropper на непустой/прозрачной области.
6. Сохранить `.vtp`, открыть его повторно и сверить слой/cel/timeline/onion; проверить PNG sequence и открыть ZIP в обычном архиваторе. С PSD ожидать только flattened import и диагностическое предупреждение.
7. При установленном `ffmpeg` экспортировать GIF, MP4 и MOV, проверить длительность/кадры; без encoder должно появляться явное сообщение, при этом PNG и ZIP остаются доступными.
8. Проверить held/duplicated/blank cels, multi-track ripple и onion keyframes-only/tint/cache после изменения пикселей.

Пункты 1–8 не были проверены физически в этой сессии. PSD editable layers/export, advanced selection transforms,
полная Compose history, dock layout persistence и проверка реального GPU остаются явными parity gaps.
