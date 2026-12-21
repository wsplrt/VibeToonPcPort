# Спринт 1 — состояние и происхождение исходников

Дата: 2026-12-03. Исходный аудит: `hochykvasik/VibeToon_app`, ветка `arena/c8a12f61-vibetoon-app`, зафиксированная ревизия `e867fff6bcaee70bb2a4154490edb2aa1a6537d2`. Эта ревизия перенесена частично: `compose/app/src/main/cpp/{render,common,jni,psd,third_party}`, `compose/app/src/test/cpp/PaintBackupPolicyTest.cpp` и Gradle wrapper. Android CMake сохранён в ветке после Windows `return()`; это не подтверждение, что в этом репозитории Android-приложение собирается: Kotlin/Gradle Android-проект не перенесён.

Оба участника письменно подтвердили VibeToon Joint License 1.0; одинаковый подтверждённый текст `LICENSE` из PR мобильного приложения добавлен локально. На момент обновления PR #11 ещё не объединён. Лицензия стороннего PSD SDK сохранена по пути `compose/app/src/main/cpp/third_party/psd_sdk/LICENSE`. Проверка всех компонентов и лицензий ещё не проведена.

S0-11: Windows EGL 1.5 и `Google Inc. (Microsoft)` подтверждены; исправленный [workflow 47089102796](https://github.com/gladok1123/VibeToonPcPort/actions/runs/47089102796) зелёный. Физический GPU и ES-контекст не проверены.

## Статус S1 (2026-12-03)

- S1-01: Windows native и Compose Desktop собирались в CI; фактическое окно требует ручной проверки.
- S1-02: JNI ping 2026 подтверждён в CI.
- S1-03: standalone HWND/D3D11/ES3 треугольник собран, но не запускался и физический GPU не проверен.
- S1-04: Renderer и PaintBackupPolicy собраны, `initGL` и readback проверены на Microsoft Basic Render Driver. `kCopyFrag` создаётся лениво и требует GL-проверки в S5.
- S1-05: **частично**: добавлен Compose/SwingPanel pbuffer-прототип анимированного треугольника, пауза и приблизительный CPU p95. Автоматический smoke прошёл в CI; видимость, реальные 100/150/200% DPI, физический GPU и замеры не подтверждены.
- S1-06: **прототип, не принят**: кадр Renderer прошёл pbuffer JNI smoke в CI, но визуальный вывод в Compose, DPI, корректное закрытие окна и отсутствие утечек на физическом Windows не подтверждены. **Основной результат Спринта 1 не выполнен.**

Предыдущий успешный [CI 47162218893](https://github.com/wsplrt/VibeToonPcPort/actions/runs/47162218893): native build, CTest 1/1, JNI ping 2026, создание Renderer, RGBA readback 64×48, resize 80×60, проверка thread affinity, закрытие, Gradle assemble. GL renderer: `Microsoft Basic Render Driver`, D3D11, программный рендеринг, не физический GPU. Визуального вывода окна, реальных уровней DPI и измерений утечек этот запуск не проверял.

Локальная проверка policy: `g++ -std=c++17 -Wall -Wextra -I compose/app/src/main/cpp compose/app/src/test/cpp/PaintBackupPolicyTest.cpp -o /tmp/vt-paint-policy-s1 && /tmp/vt-paint-policy-s1` → `PaintBackupPolicyTest OK`; это Linux, не Windows CTest.

## Эксперимент host и Compose (2026-12-03)

Добавлены `compose/app/src/main/cpp/desktop/DesktopGlHost.{h,cpp}` и JNI host в `compose/app/src/main/cpp/desktop/DesktopBridge.cpp`: единый поток-владелец EGL, D3D11 ES3 pbuffer, `Renderer::initGL`, редакторский `drawFrame`, затем чтение framebuffer 0 (`glReadPixels`), вертикальный flip и ARGB для Swing/Compose. Экспортный `captureFrame` не используется; `drawFrame` false не считается ошибкой. Resize пересоздаёт pbuffer, viewport следует размеру в физических пикселях; размер документа фиксирован 1024×768. Превью ограничено 4096×4096, CPU readback и копирование остаются дорогим прототипом и не являются оценкой производительности физического GPU. При закрытии GL удаляется на том же потоке. `RendererPreview.kt` — SwingPanel внутри Compose; z-order, DPI, закрытие и видимость окна требуют Windows GUI проверки.

Windows CI дополнен JNI pbuffer тестом с проверками размеров, непустого изображения, resize, отказа вызова с другого потока и закрытия. Этот тест прошёл в CI 47162218893. Даже при зелёном CI останутся открытыми отображение Compose и проверка физических GPU. `kCopyFrag` создаётся во время работы кисти и в эту проверку не входит; проверка физического пера относится к S5, а не S2.

Первый запуск новой проверки [47158365197](https://github.com/wsplrt/VibeToonPcPort/actions/runs/47158365197): CMake configure и native build успешны, CTest 1/1, Java smoke компилируется; JNI ping завершился ошибкой загрузки зависимых DLL (`Can't find dependent libraries`). Pbuffer и Gradle не запускались. Для следующего запуска каталог DLL добавлен в PATH запуска Java; для `:desktop:run` PATH также задаётся Gradle. При запуске вне Gradle каталог ANGLE DLL необходимо включить в PATH процесса.

## Новые проверки и ручной протокол

`needsMore` передаётся вместе с пикселями; в отсутствие следующей работы Renderer не опрашивается таймером. Resize, появление компонента и смена graphics configuration инициируют новый кадр; будущие изменения документа обязаны вызывать `invalidateFrame()`. Треугольник намеренно анимируется таймером, умеет паузу. Отображаемый p95 включает CPU render/readback и сборку изображения, но не весь путь до отображения и не является GPU benchmark. Новые тесты: JNI pbuffer проверяет разные кадры анимации и resize; Compose процесс открывает окно, проверяет счётчик кадров и resize, закрывает host; renderer процесс дополнительно проверяет отсутствие кадров в idle. Успех процесса не доказывает, что изображение видно, что реальный DPI менялся, или что утечек нет. Проверки прошли в CI 47173681584 (см. ниже).

На физическом Windows: собрать native и запустить `compose/gradlew.bat -p compose :desktop:run` (Renderer), а для треугольника — `compose/gradlew.bat -p compose :desktop:run --args="--triangle"`. Зафиксировать модель GPU и GL_RENDERER, проверить видимость, паузу/анимацию, resize и переключение DPI 100/150/200% (включая смену монитора), повторные открытия/закрытия и наблюдение ресурсов в профилировщике. Нужны отдельные фактические результаты для NVIDIA, AMD, Intel Iris Xe; в этой Linux-среде Windows GUI и GPU отсутствуют. CI с программным драйвером не заменяет ручную проверку или тест отсутствия утечек. DPI-тесты по реальным настройкам 100/150/200% не выполнялись.

Лицензирование: оба автора письменно подтвердили совместный текст; PR #11 на последнюю проверку оставался открытым. Полный аудит third-party notices и юридическая достаточность для релиза не подтверждены; не представлять это как отсутствие уже полученных согласий. Проверка физического Windows Ink остаётся задачей S5.

CI [47169320375](https://github.com/wsplrt/VibeToonPcPort/actions/runs/47169320375): native build, policy, JNI Renderer и анимированный pbuffer-треугольник, Gradle assemble — успешно на Microsoft Basic Render Driver. Compose triangle smoke создал host и прошёл проверки кадров и resize, но упал при вызове `invokeAndWait` из EDT; renderer Compose smoke не запускался. Ошибка теста исправлена; повторный CI прошёл (см. ниже). Эти проверки не подтверждают визуальную приёмку, реальный DPI или отсутствие утечек.

Повторный [CI 47173681584](https://github.com/wsplrt/VibeToonPcPort/actions/runs/47173681584) на `e44d523432a0eed563cd11a68668982f5021fd61` — **success**: native build, CTest, JNI ping, Renderer/triangle pbuffer smoke, Gradle assemble, Compose triangle animation/resize/close и Compose Renderer idle/resize/close. Драйвер Microsoft Basic Render Driver / D3D11; при Renderer viewport изменился с 624×417 до 784×537. Физический GPU, видимый результат, реальная смена DPI, ручное закрытие и профилирование утечек не проверялись; никаких заявлений о прохождении этих критериев CI не делает.

## Приёмка и 30-минутный сценарий

Ручная проверка в этом окружении **не проводилась**: физический Windows и GPU недоступны. **Основной результат Спринта 1 (Renderer в Compose, проверенный на физическом GPU) не выполнен.** S1-05 остаётся частично выполненным, S1-06 — прототипом, не принятым. Предыдущее исправление EDT уже проверено CI 47173681584; в этой итерации код теста не менялся и дополнительный запуск не требуется для документационного изменения. Smoke явно закрывает host через API; это не тест закрытия кнопкой окна.

Для приёмки владелец или исполнитель на Windows фиксирует дату, модель физического GPU, версию драйвера, `GL_RENDERER` (исключить Microsoft Basic Render Driver), сборку и журнал ошибок. Проверить у треугольника видимость, паузу/продолжение, resize и DPI 100/150/200%; у Renderer — видимый canvas и корректность viewport/FBO после resize, на тех же DPI. Для каждого режима закрыть окно стандартной кнопкой и проверить ошибки EGL/GL и завершение фонового потока. При смене DPI/монитора также проверить размеры и кадр. Для S1-06 провести не менее 30 минут с периодическими resize/сменой DPI и повторными циклами открытия/закрытия; записать RAM и выделенную/общую GPU-память в начале, после прогрева, по ходу и в конце, инструмент и условия; расследовать устойчивый рост и считать пункт непроверенным, если метрик или доказательств недостаточно. Измерения не заявлены выполненными. Требуемая матрица NVIDIA, AMD и Intel Iris Xe остаётся открытой.

Открытые риски: физические GPU и графическая приёмка; реальные DPI и закрытие окна; 30-минутный RAM/VRAM leak-test; CPU readback и перенос кадров без p95 на физическом GPU; юридическая проверка и неполный аудит сторонних лицензий. Анализ изменений мобильной ветки и варианты A/B/C без изменения базы: `docs/windows/source-delta-3dd6f283.md`.

## Решение по базе и открытый риск позднего переноса

Владелец выбрал вариант A: продолжаем на `e867fff6bcaee70bb2a4154490edb2aa1a6537d2`, три коммита до `3dd6f283fea7c5cfab63a7842e094fbcc8a2bc87` автоматически не переносим. Риск позднего мержа открыт, но работы не приняты и не финансируются; при необходимости отдельное решение владельца и оценка 6–12 ч с учётом возможных пересечений. Никакие дополнительные часы не добавлены к согласованному бюджету. Это решение не заменяет ручную приёмку и не меняет статус S1-05/S1-06.

## Переход к S2 по решению владельца

Спринт 1 **частично выполнен**. CI с Microsoft Basic Render Driver (программный D3D11) подтвердил сборку, JNI, pbuffer, Renderer, idle, resize и автоматический GUI smoke. Ручная приёмка на физическом GPU — видимость, DPI 100/150/200%, закрытие окна и 30-минутная проверка RAM/VRAM — отложена до появления Windows-машины с GPU. Владелец разрешил переход к Спринту 2 с этим риском. **Основной результат Спринта 1 (Renderer в Compose на физическом GPU) не выполнен.** S1-05 и S1-06 остаются открытыми; разрешение на S2 не является их приёмкой.


## D3D11 canvas hardening (2026-12-07)

- Minimized or not-yet-laid-out client sizes (`width <= 0` or `height <= 0`) are treated as `IgnoreMinimized`; no `ResizeBuffers` call is made. Valid viewport sizes remain limited to 8192 px per side. The portable native policy is covered by `ViewportPolicyTest` (zero, negative, minimum, maximum, and over-limit cases).
- The Win32 message hook now signals `WM_DPICHANGED` to the existing EDT callback. AWT `GraphicsConfiguration.defaultTransform` remains authoritative for physical-pixel dimensions; the DPI notification invalidates the frame and logs both scale axes. Frame-rate diagnostics also include current DPI scale, native frame CPU time, and tracked layer/mask texture count plus estimated RGBA bytes. These are lightweight estimates, not full driver VRAM accounting.
- Native render/resize failures query `ID3D11Device::GetDeviceRemovedReason`; a removed/reset device is normalized to the `D3D11_DEVICE_LOST` contract so the existing recovery path recreates the host and reloads model-backed resources. Recovery start/success/failure is logged. ResizeBuffer failure continues to detach the swap chain and the existing retry path may attach a fresh chain; the code does not create a second chain on a still-bound HWND.
- Automated coverage is policy-level and CI smoke coverage only. No physical Windows DPI transition, monitor migration, physical GPU, or VRAM leak test was performed in this environment. The manual matrix above remains required.

## Renderer latency investigation (PR #15 follow-up)

A D3D11 smoke-path review found a concrete hot-path regression in onion composition: `RendererD3D11::render` cleared the full-size onion target and replayed every active onion slot on every canvas redraw, including each partial dab redraw. Once onion resources had been allocated, even an empty overlay could trigger that full-target clear. At 4800×7000 RGBA8, one such surface is about 128 MiB (134 MB decimal), before the per-slot passes. The hybrid path now caches the blended overlay and invalidates it only when an onion image/slot or canvas dimensions change. Layer dabs still use the existing dirty-rect composite and GPU-only present route; CPU readback remains outside the normal window-present stroke path. A D3D11 smoke assertion checks that a stroke reuses the cached overlay and that a slot update rebuilds it once.

Input-path review also confirmed the existing fixed-capacity stroke sample queue and one scheduled worker drain (not one worker task per pen sample), the bounded cursor-ring presentation, throttled camera-to-Compose publication, and the AWT shortcut dispatcher plus canvas Ctrl+Z/Y fallback. Shortcut behavior remains covered for Space, Ctrl+Z/Y, tools, zoom, brush brackets, popup/text focus and modifier scopes. No keyboard routing was removed. The available history is shallow at the imported base; the only reachable renderer follow-up commit in the fetched PR branch is PR #15, so an earlier “smooth” PR could not be identified reliably from this checkout. This fix is grounded in the measured-by-code full-canvas onion work above, not a fabricated historical attribution.

## Timeline variant A follow-up

The desktop timeline now supports range selection from In/Out markers and one atomic ripple-delete across all tracks, with a single timeline Undo entry. Playback advances and wraps only inside the inclusive In..Out range; an inverted range is rejected. F5 extends (holds) the active drawing by one frame. Onion settings can restrict neighbors to keyframes (cel-start columns), while retaining before/after counts and independent tints. The dock reports measured renderer FPS beside the requested project FPS. JVM tests cover multi-track batch deletion, undo/redo, one-frame/empty-selection guards, loop boundaries and keyframe-only onion references.
