# Актуализация аудита на e867fff6

- Дата: 2026-12-03 UTC. Владелец выбрал **B — актуализация аудита**, не автоматический перенос или merge.
- Старая база: `b07a62319bf688791ad73b8270be0b7b44d4c88f`; новая **база аудита и исходная цель планирования**: `e867fff6bcaee70bb2a4154490edb2aa1a6537d2`.
- Проверенный HEAD `arena/c8a12f61-vibetoon-app`: `e867fff6bcaee70bb2a4154490edb2aa1a6537d2`. GitHub compare: один коммит, 22 файла; patches присутствуют у всех 22. Просмотрены diff и соответствующие исходники новой ревизии. На Windows изменения приложения ещё не перенесены и не собраны; исходники и пути `app/...` ниже находятся в исходном проекте, а не в текущем Windows-репозитории.
- С0-11: Windows CI собрал ANGLE и получил `OK: EGL 1.5`, `Vendor: Google Inc. (Microsoft)`. Сам первоначальный job красный из-за слишком строгой проверки vendor; физический GPU и рендеринг не проверены. Исправленный [запуск 47089102796](https://github.com/gladok1123/VibeToonPcPort/actions/runs/47089102796) впоследствии завершился успешно.

## Изменения по 22 файлам

`—` = прямого изменения в спринте не требуется; не означает, что все зависимости исследованы сборкой. S5 помечен отдельно, чтобы не выдавать проверку кисти за уже реализованную в S2.

| № | Файл | Что изменено | S1 | S2 | S3 |
|---:|---|---|---|---|---|
| 1 | `.github/workflows/android-build.yml` | Добавлен `PaintBackupPolicyTest` в 64- и 32-битные native policy-прогоны. | Windows CI должен отдельно включить policy-тест; Android workflow не заменять. | — | — |
| 2 | `app/src/main/cpp/render/Paint.cpp` | `kCopyFrag` с `texelFetch`, копирование shader/blit, проверка первых трёх копий по пяти точкам, очистка целей, отмена при ошибке и проверка актуальности texture. | Перенести вместе с зависимым заголовком; компиляция не тестирует GLSL при выполнении. | Граница JNI/GL: сценарии изменения texture и потери контекста отложены до brush host в S5, см. ниже. | Сообщение об отказе `paintBegin` передать в реализацию S5. |
| 3 | `app/src/main/cpp/render/PaintBackupPolicy.h` **(новый)** | Политика copy mode, проверок, обрезки и валидности цели. | Обязателен для сборки `Paint.cpp`; тестировать policy. | Использовать в проверке валидности при появлении кисти. | — |
| 4 | `app/src/main/cpp/render/Renderer.cpp` | `initGL` сбрасывает paint/copy state; `release` удаляет `progCopy_`. | Проверить сборку и reset/release; публичные вызовы draw/capture не менялись. | При пересоздании EGL не использовать старые GL-id. | — |
| 5 | `app/src/main/cpp/render/Renderer.h` | Добавлены private состояние и методы paint copy/validation. | Перенести парой с `.cpp`/`Paint.cpp`; публичные сигнатуры draw/capture в diff не менялись. | ABI JNI не меняется от этих private полей; бинарная совместимость старой DLL не предполагается. | — |
| 6 | `app/src/main/java/com/vibetoon/data/ProjectRepository.kt` | Вложенный ZIP/tsproj на один уровень, отдельный staging `-n`, fallback unzip при DAMAGED, удаление каталогов в `finally`, новые сообщения. Android `Context`/Log остаются платформенными. | — | — | S3-03: адаптировать импорт и очистку в Desktop repository без Android API; проверить лимиты и ошибки. |
| 7 | `app/src/main/java/com/vibetoon/domain/project/ProjectArchive.kt` | Поиск уникального проекта, `SEARCH_DEPTH=4`, проверка format marker в первых 4 КиБ, одноуровневый nested ZIP, служебные файлы и ограничение extras. | — | — | S3-03: перенести и тестировать точные правила, отказы и безопасную распаковку. |
| 8 | `app/src/main/java/com/vibetoon/domain/project/foreign/ForeignImport.kt` | Диагностика пустого файла, HTML/XML, повреждённого tsproj; распознавание ToonSquid `.tsanim`/`.dvtx`. | — | — | `foreign/*` исключён из S3 MVP: выбрать точечное извлечение диагностики или обоснованное включение зависимостей; полный foreign-import не обещан. |
| 9 | `app/src/main/java/com/vibetoon/ui/MainViewModel.kt` | При `paintBegin=false` выдаётся сообщение при актуальном stroker; AUTO playback не учитывает `!ready`. | — | Контракт отказа кисти сохранить на границе host; полноценная интеграция позже. | S3-05 остаётся MVP-срезом: предусмотреть ошибки, саму кисть и playback реализовать/тестировать в S5. |
| 10 | `app/src/main/java/com/vibetoon/ui/i18n/I18nTable.kt` | Пять связей русских сообщений с Android `R.string`. | — | — | S3 i18n: обеспечить Desktop-ключи и parity, не тащить Android `R` в общий JVM. |
| 11 | `app/src/main/res/values-en/strings.xml` | Пять новых английских текстов. | — | — | Импорт в Desktop i18n, parity. |
| 12 | `app/src/main/res/values-ja/strings.xml` | Пять новых японских текстов. | — | — | Импорт в Desktop i18n, parity. |
| 13 | `app/src/main/res/values-zh-rCN/strings.xml` | Пять новых текстов на упрощённом китайском. | — | — | Импорт в Desktop i18n, parity. |
| 14 | `app/src/main/res/values/strings.xml` | Пять новых русских строк. | — | — | Базовые Desktop-ключи для parity. |
| 15 | `app/src/test/cpp/PaintBackupPolicyTest.cpp` **(новый)** | Чистые policy-тесты target validity, clamp, copy modes и выборки. | Включить в Windows native tests; Linux x64 тест отдельно пройден ниже. | Это не тест GL, JNI или текстур на GPU. | — |
| 16 | `app/src/test/java/com/vibetoon/Release051Test.kt` **(новый)** | Unit-тесты archive/diagnostics и source-wiring assertions для brush/playback/i18n. | Source-assertions не заменяют GL тест. | Не доказывает JNI/lifecycle. | Выделить JVM-совместимые тесты архива/сообщений и адаптировать пути; Android wiring не считать Desktop E2E. |
| 17 | `docs/CHANGELOG_RU.md` | Релизные заметки 0.5.1 о кисти, импорте и Play. | Источник регрессионных сценариев, не тест. | — | Уточнение поведения проекта и UI. |
| 18 | `docs/SPRINT_SETTINGS_RU.md` | Записаны детали политики кисти, вложенного импорта, Play и переводов. | Сверить semantics при переносе. | Учесть ограничения тестирования lifecycle. | Сверить правила импорта/локализации. |
| 19 | `docs/testing/TESTING_GUIDE_RU.md` | Ручной регрессионный набор 0.5.1 для кисти, архивов, Play, lifecycle и переводов. | Не считать проверку на Android Windows-приёмкой. | Сценарий context recreation перенести в S5. | Тесты архива и сообщений адаптировать к Desktop. |
| 20 | `tools/i18n/pairs2.py` | Пять пар RU→EN. | — | — | Источник generator/parity. |
| 21 | `tools/i18n/pairs_ja.py` | Пять пар EN→JA. | — | — | Источник generator/parity. |
| 22 | `tools/i18n/pairs_zh.py` | Пять пар EN→ZH. | — | — | Источник generator/parity. |

## Независимая проверка контрактов C++ / Kotlin / JNI

- В `Renderer.h` на новой ревизии: `bool drawFrame()` и `bool captureFrame(int w, int h, bool transparent, std::vector<uint8_t>& out, int flags = 0, int toTexture = -1)`. Diff `Renderer.h/.cpp` не меняет эти объявления/реализации. `drawFrame` возвращает потребность в дальнейшей работе, не пиксели и не универсальный признак успеха. `captureFrame` — отдельный export-mode path; он не идентичен editor display и внешнее связывание FBO перед `drawFrame` не гарантирует output.
- `app/src/main/java/com/vibetoon/nativebridge/RenderNative.kt`: `captureFrame(renderer: Long, width: Int, height: Int, transparent: Boolean, flags: Int): ByteArray?`, `drawFrame(renderer: Long): Boolean`. Изменений данного файла в diff нет.
- `app/src/main/cpp/jni/RenderBridge.cpp`: JNI `captureFrame` вызывает C++ и возвращает byte array или null; `drawFrame` преобразует bool в JNI boolean. Файл не менялся. Это независимый просмотр исходников, **не** успешная компиляция или runtime-проверка Desktop JNI.
- `kCopyFrag` компилируется лениво через `copyProgram()` в ходе операции кисти, а не в `initGL`. C++-компиляция его string literal не проверяет GLSL. При старте кисти проверяются пять точек для первых трёх проверенных штрихов; это не доказательство корректности всех пикселей. Fallback shader→blit и отказ при неуспехе обоих путей нуждаются в реальных GL-тестах.
- `ProjectArchive.kt` и `ForeignImport.kt` не содержат прямых Android imports; проверка импортов не доказывает доступность всех зависимостей в JVM source set. `ProjectRepository` и `MainViewModel` содержат Android-зависимости и требуют платформенной адаптации.

## Обновления планов S1–S3

### S1 — toolchain, ANGLE и renderer

- Вход: брать исходники `e867fff6` с правами владельца; B обновляет базу аудита и план, **не** означает, что файлы уже скопированы или интегрированы.
- **S1-04:** вместе с `Renderer.cpp/.h`, `Paint.cpp`, `GlUtil.*`, `UploadQueue.*` и их зависимостями обязательно перенести `render/PaintBackupPolicy.h`; компиляция настоящего `Paint.cpp` подтверждает разрешение C++ include, но не GLSL. Проверить `initGL` и lifecycle программ; `PaintBackupPolicyTest.cpp` выполнить как native policy-тест. Не заменять настоящие shader programs заглушками.
- **S1-06:** сигнатуры C++, JNI и Kotlin `drawFrame`/`captureFrame` не изменены; критерий кадра editor остаётся прежним, а `captureFrame` нельзя применять как доказательство эквивалентности display. Если ради утверждённого HWND fallback S1-06 откладывается, основной результат S1 незакрыт.
- S0-11 smoke не заменяет проверку ES3 / D3D11 и физического GPU. Принятая S1-оценка 44–70 ч не пересчитывается; при прогнозе ≥69 ч, не позднее конца дня 2, эскалация владельцу.

### S2 — PSD, JNI и DesktopGlHost

- **S2-03:** `RenderBridge` остаётся PSD/JNI MVP-срезом; записать регрессию для будущего bridge кисти: при замене текстуры или её размеров после `paintBegin` последующие dabs/gradient/end/endAsync не должны писать в новую цель. Проверять также прекращение штриха и отсутствие повреждения; фактический сценарий выполняется в S5, когда появится brush host. Не утверждать, что он проверен PSD smoke-тестом S2.
- **S2-06:** в пределах PSD host проверить сериализацию GL-потока, корректное уничтожение и пересоздание контекста и повторную инициализацию без старых GL-id. Отдельное обязательное продолжение S5: создать `kCopyFrag` штрихом, пересоздать контекст, снова рисовать и проверить повторную инициализацию/очистку. Не требовать реализации кисти в S2 и не выдавать проверку `initGL` за проверку copy shader.
- JNI DirectByteBuffer и Windows I/O проверяются отдельно; исходный `PsdSession` не поддерживает PSB. Риск поздних функций host 20–36 ч остаётся зарегистрированным с возможным пересечением S5/S6, не добавляется повторно автоматически.

### S3 — domain, repository и MVP controller

- **S3-03:** использовать логику `ProjectArchive` новой ревизии, включая один вложенный архив, ограничение глубины/соседних файлов, отказы неоднозначных архивов, безопасную распаковку и cleanup staging/`-n`/converted при успехе, ошибке и отмене. Проверить Windows Unicode, файловые блокировки и исходные лимиты. Не обойти защиту от traversal/zip bomb; для `foreign/*` вынести нужные сообщения выборочно либо явно доказать допустимость зависимостей.
- **S3-05:** MVP-срез `MainViewModel` по-прежнему ограничен открытием/закрытием, списком/выбором слоёв, host, отменой, сохранением доступного состояния и ошибками. Контракты `paintBegin=false` и `ready`→AUTO playback задокументировать и реализовать при S5, не заявляя, что playback или кисть вошли в S3.
- I18n: новые пять строк для RU/EN/JA/ZH включить в генератор/parity; не переносить Android `R` в общий JVM. `LayerInfo` остаётся общим JVM DTO без `@Keep`; Android R8 keep rule и проверки minified Android / Desktop JNI обязательны.
- Утверждённые 44–70 ч S2 и 42–68 ч S3 не пересчитаны; не обещается, что новые проверки уместятся без фактической оценки. Fallback-часы только по разрешению владельца.

## Проверки и вывод

- Выполнено на Linux x64: `g++ -std=c++17 -Wall -Wextra -I /tmp/vt-e867/app/src/main/cpp /tmp/vt-e867/app/src/test/cpp/PaintBackupPolicyTest.cpp -o /tmp/vt-paint-backup-test && /tmp/vt-paint-backup-test` → `PaintBackupPolicyTest OK`. Это не Windows/MSVC, Android 32-bit или реальный GL-тест.
- Kotlin тесты `Release051Test`, Android minified build, Windows renderer/JNI и GPU regression не запускались. В исходном Windows-репозитории приложение ещё отсутствует; планируемые Windows source paths — **[NOT FOUND]** до реализации.
- Аудит 22 файлов актуализирован. В проверенном diff не выявлен конкретный новый непреодолимый Windows-блокер; успешная сборка и полноценная совместимость не подтверждены. Следующее задание S1 должно использовать `e867fff6` как исходную цель, с отдельной проверкой прав и фактического переноса.
