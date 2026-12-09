# Дельта исходной мобильной ветки для решения владельца

Проверено 2026-12-03: `hochykvasik/VibeToon_app`, `arena/c8a12f61-vibetoon-app` = `3dd6f283fea7c5cfab63a7842e094fbcc8a2bc87`. Сравнение с базой порта `e867fff6bcaee70bb2a4154490edb2aa1a6537d2`: ahead 3, 39 файлов, +2503/−79 строк. [Сравнение](https://github.com/hochykvasik/VibeToon_app/compare/e867fff6bcaee70bb2a4154490edb2aa1a6537d2...3dd6f283fea7c5cfab63a7842e094fbcc8a2bc87). Дельта проанализирована по тексту API; сборка и новые тесты этой версии здесь не запускались, поведение на физических устройствах не подтверждается из названий тестов.

## Три коммита

- `8c526553b18d657bc22ced1cc97ef3fda386adfc`: калька при Play через алиасы текстур, масштабирование/поворот reference, пипетка с каплей.
- `e4c2f221f7c2465ba9888d3f51209abd64b5dfb2`: предложенная лицензия, notices, лицензии в APK и тест наличия файлов.
- `3dd6f283fea7c5cfab63a7842e094fbcc8a2bc87`: учётное имя автора в draft-лицензии, масштаб ячеек Play до 37,5% и временные окна Auto с учётом частоты экрана, дополнительные тесты.

## Файлы и влияние на S1–S3

Ниже все пути из сравнения; `+` — добавлен, `M` — изменён. Числа — строки добавлено/удалено.
- + `LICENSE` (+415/−0)
- + `THIRD_PARTY_NOTICES.txt` (+294/−0)
- + `app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt` (+294/−0)
- M `app/src/main/cpp/render/Renderer.cpp` (+8/−1)
- M `app/src/main/cpp/render/Renderer.h` (+1/−0)
- M `app/src/main/cpp/render/TexAlias.h` (+6/−0)
- + `app/src/main/java/com/vibetoon/domain/project/OnionPlayback.kt` (+68/−0)
- M `app/src/main/java/com/vibetoon/domain/project/OnionSkin.kt` (+9/−4)
- M `app/src/main/java/com/vibetoon/domain/render/PlaybackProxy.kt` (+35/−6)
- + `app/src/main/java/com/vibetoon/domain/ui/EyedropperSession.kt` (+107/−0)
- + `app/src/main/java/com/vibetoon/domain/ui/ReferenceView.kt` (+83/−0)
- M `app/src/main/java/com/vibetoon/domain/ui/ReferenceWindow.kt` (+40/−2)
- + `app/src/main/java/com/vibetoon/ui/EyedropperLoupe.kt` (+73/−0)
- M `app/src/main/java/com/vibetoon/ui/MainScreen.kt` (+8/−1)
- M `app/src/main/java/com/vibetoon/ui/MainViewModel.kt` (+193/−28)
- M `app/src/main/java/com/vibetoon/ui/ReferenceWindowOverlay.kt` (+150/−22)
- M `app/src/main/java/com/vibetoon/ui/i18n/I18nTable.kt` (+11/−0)
- M `app/src/main/java/com/vibetoon/ui/projects/TutorialsScreen.kt` (+8/−4)
- M `app/src/main/java/com/vibetoon/ui/shell/EditorShell.kt` (+2/−2)
- M `app/src/main/java/com/vibetoon/ui/timeline/OnionSkinDialog.kt` (+4/−2)
- M `app/src/main/res/values-en/strings.xml` (+11/−0)
- M `app/src/main/res/values-ja/strings.xml` (+11/−0)
- M `app/src/main/res/values-zh-rCN/strings.xml` (+11/−0)
- M `app/src/main/res/values/strings.xml` (+11/−0)
- M `app/src/test/cpp/TexAliasTest.cpp` (+4/−0)
- + `app/src/test/java/com/vibetoon/LicenseFilesTest.kt` (+65/−0)
- + `app/src/test/java/com/vibetoon/Release052DevicesTest.kt` (+106/−0)
- + `app/src/test/java/com/vibetoon/Release052Test.kt` (+334/−0)
- M `app/src/test/java/com/vibetoon/Sprint37WiringTest.kt` (+1/−1)
- M `app/src/test/java/com/vibetoon/Sprint51WiringTest.kt` (+6/−4)
- M `app/src/test/java/com/vibetoon/Sprint56WiringTest.kt` (+1/−1)
- M `app/src/test/java/com/vibetoon/Sprint57WiringTest.kt` (+1/−1)
- M `docs/CHANGELOG_RU.md` (+21/−0)
- M `docs/SPRINT_SETTINGS_RU.md` (+11/−0)
- + `docs/license/WINDOWS_PORT_LICENSE_PROPOSAL_RU.md` (+51/−0)
- M `docs/testing/TESTING_GUIDE_RU.md` (+16/−0)
- M `tools/i18n/pairs2.py` (+11/−0)
- M `tools/i18n/pairs_ja.py` (+11/−0)
- M `tools/i18n/pairs_zh.py` (+11/−0)

## Оценка по спринтам и совместимости

- **S1 / C++:** в уже перенесённых `render/Renderer.cpp`, `Renderer.h`, `TexAlias.h` изменена логика Play/onion: sentinel fallback `-2` скрывает призрак без подходящей текстуры, подавляя ложную статистику missing. Это не изменение EGL-host или контракта `initGL` / `drawFrame` в этой дельте; демонстрационный пустой canvas не проверяет новую логику. Выборочное обновление требует согласованного Kotlin `OnionPlayback.HIDE` и проверки `TexAliasTest` и runtime GL; смешивание версий опасно. Текущие три файла находятся в порте; `app/src/test/cpp/TexAliasTest.cpp` — [NOT FOUND].
- **S2 / PSD, файлы, JNI:** в сравниваемом списке нет изменений `psd/`, PSD SDK, Android/desktop JNI и Win32 I/O. Прямой дельты S2 в этих трёх коммитах не найдено; это не доказательство отсутствия других зависимостей или готовности S2. Desktop host основан на зафиксированном Renderer и в upstream-трёх коммитах не изменялся.
- **S3 / JVM domain и MVP ViewModel:** новые `OnionPlayback`, `EyedropperSession`, `ReferenceView`; изменены `OnionSkin` (в т.ч. настройка `playLight` и сериализация), `PlaybackProxy` (37,5% только для ячеек, время Auto зависит от Hz) и `ReferenceWindow`; существенно изменён Android `MainViewModel`. Эти функции/семантика и тесты могут повлиять на выбираемый MVP-срез, Play/texture aliases и интеграцию с renderer; не переносить весь Android ViewModel автоматически. `app/src/main/java/com/vibetoon/domain` и `.../ui/MainViewModel.kt` в этом репозитории — [NOT FOUND], поэтому соответствующий Desktop/JVM порт ещё нельзя считать собранным или проверенным. UI reference, eyedropper, переводы и ресурсы могут влиять на поздние S4/S5 и на объём MVP по отдельному решению.
- **Тесты:** добавлены `Release052Test`, `Release052DevicesTest`, `LicenseFilesTest`, расширены `TexAliasTest` и wiring-тесты. Часть проверяет функции или исходный wiring; название device-теста не доказывает физические Redmi/GPU. Эти тесты сравниваемой ревизии здесь не запускались и нельзя считать их покрытием Windows-рефакторинга.
- **Лицензии:** в `3dd6f283` `LICENSE` всё ещё содержит статус `PROPOSED DRAFT - NOT YET CONFIRMED` (blob `ce95e0266ef2d0a247953bdd7e1240568ad2a4ee`); в порте уже находится подтверждённый текст из открытого PR #11, blob `189f769f40696c2bb5219d97edb6e8aa6d4de682`. Не перезаписывать подтверждённый текст более старым draft при актуализации; независимая проверка прав и third-party notices для релиза не завершена. Состояние PR #11: open на дату проверки.

## Варианты владельцу (база не менялась)

A. **Заморозить `e867fff6`**: продолжать согласованный MVP на известной базе; все три новых коммита останутся за пределами порта, их особенности и исправления позже оценить отдельно. Нет доп. часов на актуализацию сейчас; риск расхождения с мобильной веткой.

B. **Актуализировать до `3dd6f283`**: ориентировочно **+2–4 ч**, только после отдельного разрешения; согласованно перенести нужные C++/JVM контракты, перепроверить лицензии и релевантные тесты. Предварительная оценка, не гарантия и не включает полноценный порт новых UI-функций и физическую приёмку.

C. **Переносить/мержить в процессе**: ориентировочно **+4–8 ч**, только после отдельного разрешения; возможны повторная интеграция, смешение алиасов и регрессии, потребуются дополнительные согласованные проверки. Это оценка, не обязательство включить всё содержимое в MVP.

Дополнительные часы не добавлены к ранее согласованному бюджету; возможные пересечения требуют решения владельца. Основание исходников `e867fff6` остаётся неизменным до его решения.

## Решение владельца

Владелец выбрал **вариант A**: база исходников порта остаётся `e867fff6bcaee70bb2a4154490edb2aa1a6537d2`. Три последующих мобильных коммита не включаются автоматически; их возможный перенос требует отдельного решения. Дополнительные часы на актуализацию не добавляются. Это решение не закрывает ручную приёмку S1 и не меняет зафиксированные лицензионные документы порта.

Риск позднего объединения с `3dd6f283` остаётся открытым, но **не принят к исполнению и не профинансирован**. Если перенос понадобится позднее, ориентир владельца — 6–12 ч; объём, оценка, пересечения и финансирование потребуют отдельного решения владельца. Прежние варианты B/C выше сохранены как история предложения, не как утверждённые работы.
