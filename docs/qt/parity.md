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
| Инструменты | кисть, маркер, ластик, пипетка, рука, масштаб и расширенные инструменты | Brush, marker, erase composite, eyedropper click, hand pan, zoom click/wheel; brush cursor; временный ластик удержанием E или пером-ластиком | День 1: временный ластик готов — не меняет выбранный инструмент/пресет, игнорирует E-autorepeat, возвращается при отпускании/pen и сбрасывается на FocusOut; persistent eraser — Ctrl+E. Нет selection/transform; marker — вариант круглой кисти |
| Кисть / цвет | набор brush presets и палитра | размер/spacing/pressure curves, opacity, flow, hardness, XML-пресеты, color dialog и базовые swatches | Нет `.vtbrush`/QR и редактора точек кривых; hardness — портовая круглая маска |
| Горячие клавиши | единый реестр, пользовательская настройка | ShortcutMap/InputRouter, профили JSON, text-safe одиночные команды, tool/size/zoom actions | Нет Qt UI-редактора профиля; часть глобальных/file actions остаётся ограниченной |
| Undo/Redo | общая история документа | timeline edits и штрихи с чередованием Undo/Redo; сброс при смене состава слоёв | Не полная единая история всех свойств документа |
| Проект | полноценный document workflow | собственный `.vtp` JSON: timeline, cel PNG buffers, слои/порядок/видимость/opacity/blend, active layer и onion settings | Нет PSD layer import/export, группы/маски/цветового профиля и автоматического восстановления незавершённых действий |
| PSD | PSD с редактируемыми слоями | Qt image plugin может открыть PSD как сведённый растр, с предупреждением | Имена/слои/visibility/opacity/blend PSD не импортируются; PSD export отсутствует |
| Экспорт | PNG/sequence/GIF/MOV сценарии | PNG sequence; GIF/MP4 через обнаруженный `ffmpeg` | GIF/MP4 зависит от внешнего encoder; нет ZIP/MOV workflow и сохранения PSD |
| CTest | Android/Desktop tests | `KritaCanvasPipeline` дополнен проектным round-trip и PNG sequence; `KritaStrokeEngine` — brush preset round-trip; `TemporaryEraser` проверяет keyboard autorepeat/release, tablet eraser→pen, focus reset и QLineEdit/QSpinBox guard; `ShortcutMap` проверяет E momentary / Ctrl+E persistent | Тесты зарегистрированы; локально не собраны/не прогнаны: в sandbox отсутствует `cmake`/Qt; результат Qt skeleton CI нужно подтвердить |

## Ручной Windows/GPU и file workflow checklist

1. Собрать Qt Release на Windows x64; проверить первый кадр, DXGI fallback, перо/мышь, отмену штриха и закрытие приложения.
2. Перетаскивать грани окна 10–15 секунд; проверить отсутствие мерцания/зависания и один финальный resize.
3. Переместить окно между 100%, 150% и 200% DPI мониторами; проверить docks, шрифт, brush cursor и отсутствие лишних swapchain/HWND.
4. Проверить кисть: opacity/flow/hardness, пресет XML save/load, marker/eraser/eyedropper, brush size `[ ]`, удержание E и возврат, pen↔eraser pointer, FocusOut/Alt+Tab и ввод E в QLineEdit/QSpinBox, сохранение профиля хоткеев.
5. Проверить Hand drag, Space+ЛКМ, zoom click/wheel, eyedropper на непустой и прозрачной области.
6. Сохранить `.vtp`, открыть его повторно и сверить слой/cel/timeline/onion; проверить PNG sequence. С PSD ожидать только flattened import и диагностическое предупреждение.
7. При установленном `ffmpeg` экспортировать GIF и MP4 и проверить длительность/кадры; без encoder должно появляться явное сообщение, при этом PNG sequence остаётся доступной.
8. Проверить held/duplicated/blank cels, multi-track ripple и onion keyframes-only/tint/cache после изменения пикселей.

Пункты 1–8 не были проверены физически в этой сессии. PSD editable layers/export, selection/transform,
полная Compose history, dock layout persistence и проверка реального GPU остаются явными parity gaps.
