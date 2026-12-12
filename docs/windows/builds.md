# Готовые сборки в репозитории

Портативные сборки Windows x64 лежат не в git-дереве, а в **Releases** этого репозитория:
<https://github.com/wsplrt/VibeToonPcPort/releases>

Причина: архив ~80 МиБ. В git он раздувал бы историю на каждый билд, а GitHub отклоняет
файлы больше 100 МиБ. Релиз же принадлежит репозиторию, постоянный (артефакты прогонов
Actions живут 90 дней) и качается одной ссылкой.

## Как публикуется

Workflow `.github/workflows/publish-build.yml` («Publish build to repository»):

1. берёт артефакт `vibetoon-experimental-windows-x64-portable` у прогона «Sprint 1 Windows build»
   (по умолчанию — последний успешный);
2. создаёт релиз `build-<run_id>` (или дополняет существующий) и прикладывает zip.

По просьбе («загрузи последний билд в репозиторий») запуск:

```bash
gh workflow run publish-build.yml --ref arena/58f256bc-vibetoonpcport
# конкретный прогон / свой тег / заметка:
gh workflow run publish-build.yml --ref arena/58f256bc-vibetoonpcport \
  -f run_id=48812128202 -f tag=build-48812128202 -f notes="раунд 9: хоткеи в любой раскладке, группы дорожек"
```

Список: `gh release list`, скачивание: `gh release download build-<run_id>`.

## Текущий релиз

`build-48952612071` — раунд 23: разбор трёх багов из лога и перенос приёмов Krita для ввода,
истории и презентации кадра.

* Отмена/повтор: команда либо выполняется сразу, либо ждёт готовности документа и выполняется
  сама (`DeferredHistoryDispatch`); превью берётся из одного актуального указателя, поэтому
  пирог-меню, потеря фокуса и AWT-обработчики больше не держат `null` из первого состава.
* Штрих: шаг оттисков = доля диаметра, но не больше радиуса; компенсация перекрытия считается
  точно (`a = 1-(1-A)^(1/n)`), поэтому мазок не полупрозрачный и не «из точечек».
* FPS/курсор: свап-чейн с `ALLOW_TEARING`, в серии кадров `Present(0)` — пропущенный vblank
  больше не удваивает интервал (60 → 30 FPS); прицел кисти применяется рабочим потоком.
* Лог: файл — UTF-8 + BOM, консоль — в своей кодировке с ASCII-заменами типографики.

Прямая ссылка на файл:
<https://github.com/wsplrt/VibeToonPcPort/releases/download/build-48952612071/VibeToonPreview-portable-windows-x64.zip>

Предыдущий релиз — `build-48949697602` (паттерны Krita: матчер ввода, шаг оттисков и грязные
патчи, завершение штриха при потере фокуса). До него — `build-48947957377` (Блок 6: стабилизация ввода и Qt в CI). Ввод текста
учитывается по идентификаторам полей (потеря фокуса одним полем больше не гасит набор в
другом — буквенные хоткеи не срабатывают вместо текста в окне нового проекта). Qt-каркас
теперь собирается и тестируется в CI (`Qt skeleton build`), там же найден и исправлен
`C2064` в `ShortcutMap::assign`. Документ готовности — `docs/qt/readiness.md`: переключение
пока невозможно (в Qt нет документа, слоёв, холста, кистей и экспорта; лицензионный вопрос
открыт).

Прямая ссылка на файл:
<https://github.com/wsplrt/VibeToonPcPort/releases/download/build-48947957377/VibeToonPreview-portable-windows-x64.zip>

Предыдущий релиз — `build-48946187285` (Блок 5: кисти и пресеты). `.vtbrush`, сохранённый
Блокнотом (BOM + CRLF), открывается; запись пресета атомарная; имена файлов учитывают
запрет Win32 на `CON`/`NUL`/`COM1`; QR-канал приведён к инварианту
`decodeCompact(encodeCompact(p)) == p.quantizedForShare()` (диаметр — десятые доли,
разделители в имени экранируются); хвост стабилизированного мазка доходит до точки
отпускания пера, а не обрывается раньше.

Прямая ссылка на файл:
<https://github.com/wsplrt/VibeToonPcPort/releases/download/build-48946187285/VibeToonPreview-portable-windows-x64.zip>

Предыдущий релиз — `build-48944973270` (Блок 4: горячие клавиши):

| Релиз | Прогон | Содержимое |
| --- | --- | --- |
| [`build-48949697602`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48949697602) | [48949697602](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48949697602) | `VibeToonPreview-portable-windows-x64.zip` — 87 544 871 байт (паттерны Krita: `ShortcutMatcher`, `StrokeSampler`, завершение штриха при потере фокуса; Qt-тесты `ShortcutMap`/`ShortcutMatcher`/`StrokeSampler` в CI; коммиты `5731917`, `f543974`, `a68eef2`) |
| [`build-48947957377`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48947957377) | [48947957377](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48947957377) | `VibeToonPreview-portable-windows-x64.zip` — 87 542 256 байт (Блок 6: учёт ввода по идентификаторам полей, Qt-каркас в CI с C++-тестами, `docs/qt/readiness.md`, коммиты `0267496`, `095c363`, `9ff7a85`) |
| [`build-48946187285`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48946187285) | [48946187285](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48946187285) | `VibeToonPreview-portable-windows-x64.zip` — 87 537 225 байт (Блок 5: `.vtbrush` с BOM/CRLF, атомарная запись, имена устройств Win32, инвариант компактной строки QR, хвост стабилизатора, коммиты `64c5af2`, `5a1560b`) |
| [`build-48944973270`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48944973270) | [48944973270](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48944973270) | `VibeToonPreview-portable-windows-x64.zip` — 87 533 932 байт (Блок 4: отбор и возврат комбинаций, безопасная загрузка и атомарное сохранение профиля, блок «перекрытые комбинации», Qt `ShortcutMap`, коммиты `b8d219a`, `5b892f7`) |
| [`build-48943606704`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48943606704) | [48943606704](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48943606704) | `VibeToonPreview-portable-windows-x64.zip` — 87 528 992 байт (Блок 3: камера и фон не пересобирают композит, счётчик «только-вывод», проверки в D3D11 smoke, коммиты `0b3ddc9`, `8b3f2b3`) |
| [`build-48941593223`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48941593223) | [48941593223](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48941593223) | `VibeToonPreview-portable-windows-x64.zip` — 87 528 759 байт (Блок 2: снимки таймлайна без копий пикселей, единая очередь отмены, один буфер на слой, поднимаемый бюджет, коммиты `de58e52`, `161841c`) |
| [`build-48939900761`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48939900761) | [48939900761](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48939900761) | `VibeToonPreview-portable-windows-x64.zip` — 87 526 173 байт (Блок 1: отложенные Ctrl+Z/Y, UTF-8 логов и `/utf-8` нативной сборки, разбор кадра в строке «кадры/с», каркас `qt/`, коммит `7dc4516`) |
| [`build-48936742868`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48936742868) | [48936742868](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48936742868) | `VibeToonPreview-portable-windows-x64.zip` — 87 519 924 байт (очередь команд Ctrl+Z, резервный вход отмены, сторож залипшего штриха, коммит `c1c30f1`) |
| [`build-48934178390`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48934178390) | [48934178390](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48934178390) | `VibeToonPreview-portable-windows-x64.zip` — 87 514 287 байт (очередь Ctrl+Z, прямой вывод после ресайза, коммит `80844cd`) |
| [`build-48867875119`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48867875119) | [48867875119](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48867875119) | `VibeToonPreview-portable-windows-x64.zip` — 87 513 046 байт (старт проекта без лагов и без мусора на холсте, коммит `43be65e`) |
| [`build-48852622432`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48852622432) | [48852622432](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48852622432) | `VibeToonPreview-portable-windows-x64.zip` — 87 511 862 байт (сбой кадра больше не замораживает редактор, коммит `bc0b2ad`) |
| [`build-48846040616`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48846040616) | [48846040616](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48846040616) | `VibeToonPreview-portable-windows-x64.zip` — 87 505 350 байт (раунд 11: отмена, колесо, прицел, дерево таймлайна, коммит `9dcc2a9`) |
| [`build-48816322712`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48816322712) | [48816322712](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48816322712) | `VibeToonPreview-portable-windows-x64.zip` — 87 500 758 байт (фикс колеса, коммит `4826dd8`) |
| [`build-48812128202`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48812128202) | [48812128202](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48812128202) | `VibeToonPreview-portable-windows-x64.zip` — 87 501 181 байт (раунд 9, коммит `50136fc`) |
| [`build-48757265202`](https://github.com/wsplrt/VibeToonPcPort/releases/tag/build-48757265202) | [48757265202](https://github.com/wsplrt/VibeToonPcPort/actions/runs/48757265202) | `VibeToonPreview-portable-windows-x64.zip` — 87 478 868 байт (раунд 8, коммит `3b24ac9`) |

Прямая ссылка на самый старый из перечисленных:
<https://github.com/wsplrt/VibeToonPcPort/releases/download/build-48936742868/VibeToonPreview-portable-windows-x64.zip>

Диагностика (`sprint1-diagnostics`) остаётся в артефактах прогона — она нужна только при разборе
проблем и весит немного.
