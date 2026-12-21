# Qt / Compose parity matrix

Срез относится к состоянию Qt-оболочки в `qt/` после связки timeline/cel buffers и файлового
workflow. Qt остаётся экспериментальной самостоятельной оболочкой, не заменяет portable-релиз.
«Частично» означает реализованный и ограниченный backend, а не полное Compose-поведение.

| Область | Compose (`compose/desktop/`) | Qt (`qt/`) | Статус / gap |
|---|---|---|---|
| Главное окно | Studio workspace с инструментами, холстом, свойствами и нижним таймлайном | Qt docks, тёмная тема, status bar, меню файла/правки/вида | Базовая раскладка; нет полноценного сохранения dock layout и parity настройщика |
| Холст / resize | viewport policy, resize debounce, DXGI | Canvas pipeline, DXGI swap chain, QPainter fallback; debounced ResizeBuffers with zero-size guard, full viewport/scissor, clear-before-upload, fresh full-frame Present | Исправлен отложенный present старого backbuffer при изменении docks/окна; нужен ручной Windows/GPU/DPI smoke-test |
| Слои | документная модель/PSD node graph | LayerStack: порядок, имя, visibility, opacity, blend, тайловые cels | Нет групп, масок и полной PSD node graph модели |
| Timeline | дорожки/cels, In/Out, playback, ripple, hold, onion | TimelineModel связан с per-cel TileSurface; scrub/playback, blank/duplicate/hold/ripple, undo/redo, tinted onion и cache | Основные пиксельные cels связаны; нет полного Compose animation tooling |
| Инструменты | кисть, маркер, ластик, пипетка, рука, масштаб и расширенные инструменты | Brush, marker, erase composite, Bucket Fill (scanline, tolerance 0–255, grow/shrink, opacity, active-cel Undo/Redo), Marquee/Lasso 8-bit mask (Replace/Add/Subtract), clear/fill selection, eyedropper, hand, zoom; временный ластик E/перо | День 3: mask clips brush/eraser/fill; Delete clears pixels as one cel memento, Ctrl+D/Esc deselect, Ctrl+A selects visible canvas; marching-ants contour follows zoom/pan. M/L selection shortcuts are text-focus safe. Marker — вариант круглой кисти |
| Кисть / цвет | набор brush presets и палитра | размер/spacing/pressure curves, opacity, flow, hardness, XML-пресеты, color dialog и базовые swatches | Нет `.vtbrush`/QR и редактора точек кривых; hardness — портовая круглая маска |
| Горячие клавиши | единый реестр, пользовательская настройка | ShortcutMap/InputRouter, профили JSON, text-safe одиночные команды, tool/size/zoom actions | Нет Qt UI-редактора профиля; часть глобальных/file actions остаётся ограниченной |
| Undo/Redo | общая история документа | timeline edits и штрихи с чередованием Undo/Redo; сброс при смене состава слоёв | Не полная единая история всех свойств документа |
| Проект | полноценный document workflow | собственный `.vtp` JSON: timeline, cel PNG buffers, слои/порядок/видимость/opacity/blend, active layer и onion settings | Нет PSD layer import/export, группы/маски/цветового профиля и автоматического восстановления незавершённых действий |
| PSD | PSD с редактируемыми слоями | Qt image plugin может открыть PSD как сведённый растр, с предупреждением | Имена/слои/visibility/opacity/blend PSD не импортируются; PSD export отсутствует |
| Экспорт | PNG/sequence/GIF/MOV сценарии | PNG sequence; GIF/MP4 через обнаруженный `ffmpeg` | GIF/MP4 зависит от внешнего encoder; нет ZIP/MOV workflow и сохранения PSD |
| CTest | Android/Desktop tests | `KritaCanvasPipeline` проверяет видимость composite после штриха, active cel, кисть/ластик/временный ластик, DXGI buffer-layout/resize, маскированные brush/fill и clear Undo/Redo; `BucketFill` — контур/tolerance/grow/opacity/границы/маска; `SelectionMask` — Marquee/Lasso/Replace/Add/Subtract/select-all/invert/clear/contour; `ShortcutMap` — M/L/Delete/Ctrl+A/Ctrl+D/Alt+Backspace и text-focus guard | Добавлены тесты на Day 3; Windows Qt skeleton CI проверяет сборку, пакет и весь CTest набор |

День 3: невидимые изменения возникали из-за того, что полный native DXGI child перекрывал область QWidget, а `update()`/частичная инвалидация родителя не гарантировали повторный вызов `paintEvent` и upload. Теперь после изменений pipeline кадр композится и отправляется напрямую в swap chain (`UpdateSubresource` + `Present`), QPainter остаётся fallback. Resize-хвосты возникали потому, что `QTimer::singleShot` проверял debounce только один раз и при частом resize мог пропустить финальную перерисовку. Теперь trailing-edge `QTimer` перезапускается при каждом изменении; затем DXGI обновляет буферы и презентует полный composite. Во время resize существующий backbuffer перезаписывается актуальным кадром; `ResizeBuffers` защищён от 0×0, viewport/scissor берутся из реального размера buffer, RTV очищается перед полной загрузкой CPU composite. Маска выделения разреженная (пустая без активного selection), Grayscale8 с растеризацией лассо; clip coverage применяется к dab и flood-fill, а очистка пикселей активного cel — одна memento-команда.

## Ручной Windows/GPU и file workflow checklist

1. Собрать Qt Release на Windows x64; проверить первый кадр, DXGI fallback, мышь/перо в том числе через дочерний HWND, кисть/маркер/ластик/временный ластик и Bucket Fill; проверить отмену/повтор и закрытие приложения.
2. Перетаскивать грани окна 10–15 секунд; проверить отсутствие мерцания/зависания и один финальный resize.
3. Переместить окно между 100%, 150% и 200% DPI мониторами; проверить docks, шрифт, brush cursor и отсутствие лишних swapchain/HWND.
4. Проверить кисть: opacity/flow/hardness, пресет XML save/load, marker/eraser/eyedropper, brush size `[ ]`, удержание E и возврат, pen↔eraser pointer, FocusOut/Alt+Tab и ввод E в QLineEdit/QSpinBox, сохранение профиля хоткеев.
5. Проверить Hand drag, Space+ЛКМ, zoom click/wheel, eyedropper на непустой и прозрачной области.
6. Сохранить `.vtp`, открыть его повторно и сверить слой/cel/timeline/onion; проверить PNG sequence. С PSD ожидать только flattened import и диагностическое предупреждение.
7. При установленном `ffmpeg` экспортировать GIF и MP4 и проверить длительность/кадры; без encoder должно появляться явное сообщение, при этом PNG sequence остаётся доступной.
8. Проверить held/duplicated/blank cels, multi-track ripple и onion keyframes-only/tint/cache после изменения пикселей.

Пункты 1–8 не были проверены физически в этой сессии. PSD editable layers/export, selection/transform,
полная Compose history, dock layout persistence и проверка реального GPU остаются явными parity gaps.
