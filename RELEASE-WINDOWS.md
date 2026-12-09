# VibeToon — Windows x64, переносная сборка (Krita-линия, ребренд применён)

Собрано CI из импортированного базового дерева 5.2.16 с полным ребрендом.
Ничего не собиралось вручную на твоей машине — архив готов к запуску.

## Где лежит

- Прогон сборки: <https://github.com/wsplrt/VibeToonPcPort/actions/runs/48206588946> — 16/16 шагов зелёные, 24 мин 33 с.
- Артефакт (архив): <https://github.com/wsplrt/VibeToonPcPort/actions/runs/48206588946/artifacts>
- Имя артефакта: `VibeToon-krita-base-windows-x64`
- Размер: 1 014 391 330 байт (≈ 967 МиБ)
- SHA256 артефакта (внешний zip, как его отдаёт GitHub):
  `2BD3898D98C8A1D1147AFCEDD9F1A8C02BAB585103814969EEEA604BC962F3A5`
- Срок хранения артефакта: 90 дней с 2026-12-09.

## Как забрать и запустить (PowerShell 5.1)

Вариант через браузер: открыть ссылку на артефакт, скачать `VibeToon-krita-base-windows-x64.zip`.
Внутри лежит `VibeToon-windows-x64.zip` — архив в архиве, это нормально.

```powershell
# 1) положи оба архива рядом, например в C:\VibeToon
#    и распакуй внешний, затем внутренний
Expand-Archive C:\VibeToon\VibeToon-krita-base-windows-x64.zip -DestinationPath C:\VibeToon\x -Force
Expand-Archive C:\VibeToon\x\VibeToon-windows-x64.zip -DestinationPath C:\VibeToon\app -Force

# 2) сверка контрольной суммы внешнего архива
(Get-FileHash C:\VibeToon\VibeToon-krita-base-windows-x64.zip -Algorithm SHA256).Hash

# 3) запуск
Start-Process C:\VibeToon\app\VibeToon-windows-x64\bin\vibetoon.exe
```

Если стоит GitHub CLI и он авторизован (`gh auth login`), можно без браузера:

```powershell
gh run download 48206588946 -R wsplrt/VibeToonPcPort -n VibeToon-krita-base-windows-x64 -D C:\VibeToon
Expand-Archive C:\VibeToon\VibeToon-windows-x64.zip -DestinationPath C:\VibeToon\app -Force
Start-Process C:\VibeToon\app\VibeToon-windows-x64\bin\vibetoon.exe
```

При `gh run download` внешний zip уже распакован, поэтому SHA256 из списка выше к этому пути не применяется.

## Что внутри (почему 967 МиБ)

```
VibeToon-windows-x64\
  bin\      vibetoon.exe, Qt5/KF5 и остальные runtime-DLL, qt.conf (Prefix=..)
  lib\      библиотеки приложения и внутренние плагины (.dll), в том числе каталог kritaplugins
  share\    ресурсы: кисти, бандлы ресурсов, палитры, шаблоны, иконки, локали
  plugins\  плагины Qt: платформа windows, imageformats
```

Это полный рантайм Qt 5 + KDE Frameworks 5 + ресурсы, а не урезанная сборка: 3259 целей
Ninja собраны целиком, включая все плагины импорта/экспорта.

## Что проверено автоматически

- шаг «Rebrand gate» — проверка дерева после ребренда;
- шаг упаковки падает, если `bin\vibetoon.exe` нет; он прошёл, значит файл на месте
  и у него читаются VersionInfo (FileDescription/ProductName/FileVersion).

## Честные ограничения

1. Часть идентификаторов осталась от базовой линии, потому что они компиляционно-критичны
   или являются форматом/ABI: имена C++-классов `Kis*`/`Ko*`, имена CMake-целей `krita*`,
   макросы экспорта `KRITA*_EXPORT`, `libkis`, поле метаданных `X-Krita-Version`,
   MIME-тип `application/x-krita`, расширения `.kra`/`.krz`, каталог `lib/kritaplugins`.
   В интерфейсе и текстах приложения этих слов нет — только технические имена.
2. Python-плагины не проверялись: в логе конфигурирования есть ошибки поиска модулей
   `toml`/`sipconfig`, сборка без них прошла. Если нужен Python-плагин — это отдельный шаг.
3. Артефакт GitHub нельзя переложить на Google Drive из этой среды: у загрузчика Drive
   лимит 100 МБ, а файл 967 МиБ, и у песочницы нет ни доступа к хранилищу артефактов,
   ни возможности стримить 1 ГБ в Drive.
