#!/usr/bin/env bash
# import-krita-base.sh — создать архивную ветку и ветку с базой Krita, импортировать исходники.
#
#   Скрипт НЕ делает force-push и НЕ удаляет ветки. Он только создаёт новые ветки и коммиты.
#
#   Запуск (из корня репозитория VibeToonPcPort):
#       tools/krita/import-krita-base.sh --tag v5.2.16 --yes
#
#   Опции:
#       --tag vX.Y.Z     тег Krita (по умолчанию — последний стабильный 5.x с зеркала GitHub)
#       --repo URL       зеркало (по умолчанию https://github.com/KDE/krita.git)
#       --archive NAME   имя архивной ветки (по умолчанию archive/standalone-vibetoon-try)
#       --branch NAME    имя новой ветки (по умолчанию feat/vibetoon-krita-base)
#       --push           запушить обе ветки после успешного коммита
#       --dry-run        только показать, что будет сделано
#       --yes            подтверждение: импорт добавляет сотни МБ исходников в Git
#
#   Требования: git >= 2.30 (используется `git archive`), tar, чистый worktree.
set -euo pipefail

TAG=""
REPO_URL="https://github.com/KDE/krita.git"
ARCHIVE_BRANCH="archive/standalone-vibetoon-try"
FEATURE_BRANCH="feat/vibetoon-krita-base"
DO_PUSH=0
DRY_RUN=0
CONFIRMED=0

log()  { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[!]\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31m[x]\033[0m %s\n' "$*" >&2; exit 1; }
run()  { if [ "$DRY_RUN" = 1 ]; then printf '    (dry) %s\n' "$*"; else "$@"; fi; }

while [ $# -gt 0 ]; do
    case "$1" in
        --tag) TAG="$2"; shift 2 ;;
        --repo) REPO_URL="$2"; shift 2 ;;
        --archive) ARCHIVE_BRANCH="$2"; shift 2 ;;
        --branch) FEATURE_BRANCH="$2"; shift 2 ;;
        --push) DO_PUSH=1; shift ;;
        --dry-run) DRY_RUN=1; shift ;;
        --yes) CONFIRMED=1; shift ;;
        -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
        *) die "неизвестный аргумент: $1" ;;
    esac
done

# ---------------------------------------------------------------- проверки
[ -d .git ] || die "запускать из корня git-репозитория VibeToonPcPort"
[ -f NOTICE.md ] && [ -d vibetoon-branding ] || die "это не репозиторий VibeToon (нет NOTICE.md / vibetoon-branding/)"

[ -z "$(git status --porcelain)" ] || die "worktree не чистый: сначала закоммитьте или спрячьте изменения"

CURRENT_BRANCH="$(git rev-parse --abbrev-ref HEAD)"
TIP="$(git rev-parse HEAD)"
log "текущая ветка: $CURRENT_BRANCH @ ${TIP:0:9}"

git show-ref --verify --quiet "refs/heads/$ARCHIVE_BRANCH" && die "ветка $ARCHIVE_BRANCH уже существует"
git show-ref --verify --quiet "refs/heads/$FEATURE_BRANCH" && die "ветка $FEATURE_BRANCH уже существует"
if git ls-remote --exit-code --heads origin "$ARCHIVE_BRANCH" >/dev/null 2>&1; then
    die "ветка $ARCHIVE_BRANCH уже есть на origin"
fi
if git ls-remote --exit-code --heads origin "$FEATURE_BRANCH" >/dev/null 2>&1; then
    die "ветка $FEATURE_BRANCH уже есть на origin"
fi

if [ -z "$TAG" ]; then
    log "ищу последний стабильный тег Krita 5.x в $REPO_URL"
    TAG="$(git ls-remote --tags --refs "$REPO_URL" \
        | awk -F/ '{print $NF}' | grep -E '^v5\.[0-9]+\.[0-9]+$' | sort -V | tail -1)"
    [ -n "$TAG" ] || die "не удалось определить стабильный тег; укажите --tag явно"
fi
log "тег Krita: $TAG"

if [ "$CONFIRMED" != 1 ] && [ "$DRY_RUN" != 1 ]; then
    cat >&2 <<EOF
[!] Импорт дерева Krita (~12 700 файлов, сотни МБ) в git-историю.
    Это осознанное решение для ветки $FEATURE_BRANCH; ветка $ARCHIVE_BRANCH
    сохранит текущее состояние как есть.
    Повторите с --yes, если это то, что нужно.
EOF
    exit 1
fi

# ---------------------------------------------------------------- 1. архив
log "создаю архивную ветку $ARCHIVE_BRANCH @ ${TIP:0:9}"
run git branch "$ARCHIVE_BRANCH" "$TIP"

# ---------------------------------------------------------------- 2. новая ветка
log "создаю и переключаюсь на $FEATURE_BRANCH"
run git switch -c "$FEATURE_BRANCH"

# ---------------------------------------------------------------- 3. клон Krita
WORK="$(mktemp -d)"
SRC="$WORK/krita"
trap 'rm -rf "$WORK"' EXIT
log "клонирую $REPO_URL ($TAG, depth 1) → $SRC"
run git clone --depth 1 --branch "$TAG" "$REPO_URL" "$SRC"
if [ -n "$(find "$SRC" -mindepth 2 -name .git -print -quit)" ]; then
    die "внутри клона найден вложенный .git — останов"
fi

# ---------------------------------------------------------------- 4. сохранить исторические материалы standalone-линии
log "переношу материалы standalone-линии в standalone/"
run mkdir -p standalone
for pair in ".github|standalone/github-workflows" \
            ".gitattributes|standalone/gitattributes" \
            "tools/windows|standalone/tools-windows" \
            "docs/windows|standalone/docs-windows"; do
    src="${pair%%|*}"; dst="${pair##*|}"
    [ -e "$src" ] && run git mv "$src" "$dst"
done
[ -f .gitignore ] && run cp .gitignore standalone/gitignore

# ---------------------------------------------------------------- 5. убрать код standalone-приложения
log "удаляю из индекса дерево standalone-приложения (оно остаётся в $ARCHIVE_BRANCH)"
LEGACY=()
for path in desktop app domain angle-smoke build.gradle.kts settings.gradle.kts \
            gradle.properties gradle gradlew gradlew.bat vcpkg.json THIRD_PARTY_NOTICES.txt; do
    [ -e "$path" ] && LEGACY+=("$path")
done
[ ${#LEGACY[@]} -gt 0 ] && run git rm -r -q --ignore-unmatch "${LEGACY[@]}"

# ---------------------------------------------------------------- 6. копирование исходников Krita
log "распаковываю исходники Krita (git archive, без .git)"
run cp README.md "$WORK/README.vibetoon.md"
if [ "$DRY_RUN" = 1 ]; then
    printf '    (dry) git -C %s archive HEAD | tar -x -C .\n' "$SRC"
else
    git -C "$SRC" archive --format=tar HEAD | tar -x -C .
    # README.md сейчас — upstream-версия: сохраняем её рядом, возвращаем наш README
    mv README.md README.upstream-krita.md
    cp "$WORK/README.vibetoon.md" README.md
fi

# ---------------------------------------------------------------- 7. брендинг: иконки
log "заменяю иконки приложения на VibeToon"
BRAND_DIR="krita/pics/branding/default"
[ -d "$BRAND_DIR" ] || die "не найден $BRAND_DIR (изменилась структура Krita?)"
# файлы только что распакованы и ещё не в индексе → удаляем с диска, не через git rm
run bash -c 'rm -f "'"$BRAND_DIR"'"/[0-9]*-apps-krita.png "'"$BRAND_DIR"'"/krita.ico "'"$BRAND_DIR"'"/sc-apps-krita.svgz'
run cp vibetoon-branding/icons/krita-branding-default/*.png "$BRAND_DIR"/
run cp vibetoon-branding/icons/sc-apps-vibetoon.svgz "$BRAND_DIR"/
run cp vibetoon-branding/icons/vibetoon.ico "$BRAND_DIR"/
for f in "$BRAND_DIR/branding.qrc" "$BRAND_DIR/CMakeLists.txt" "$BRAND_DIR/icon.json"; do
    [ -f "$f" ] || continue
    run sed -i \
        -e 's/sc-apps-krita\.svgz/sc-apps-vibetoon.svgz/g' \
        -e 's/krita-branding\.svgz/vibetoon-branding.svgz/g' \
        -e 's/\([0-9]\+\)-apps-krita\.png/\1-apps-vibetoon.png/g' \
        -e 's/krita\.ico/vibetoon.ico/g' "$f"
done
# альтернативные брендинги Krita (Beta/Next/Plus) — это иконки Krita, у VibeToon их быть не должно
run rm -rf krita/pics/branding/Beta krita/pics/branding/Next krita/pics/branding/Plus
# «осиротевшая» копия krita.ico в корне branding (сборка генерирует свой) — убрать
run bash -c 'rm -f krita/pics/branding/krita.ico'
# имя генерируемой иконки Windows
run sed -i 's#\${CMAKE_CURRENT_BINARY_DIR}/krita\.ico#${CMAKE_CURRENT_BINARY_DIR}/vibetoon.ico#' krita/CMakeLists.txt
# CMake-сборка ищет иконки по именам NN-apps-krita.png — переписать ссылки в сборочных файлах
run bash -c 'grep -rl "apps-krita\.png" --include="*.txt" --include="*.cmake" --include="*.in" . \
    | xargs -r sed -i "s/\([0-9]\+\)-apps-krita\.png/\1-apps-vibetoon.png/g; s/\*-apps-krita\.png/*-apps-vibetoon.png/g"'
# qrc-alias krita-branding.svgz используется из C++: переименовать точечно во всём дереве
run bash -c 'grep -rl "krita-branding\.svgz" . --exclude-dir=.git \
    | xargs -r sed -i "s/krita-branding\.svgz/vibetoon-branding.svgz/g"'

# ---------------------------------------------------------------- 8. брендинг: тема
log "добавляю цветовую схему VibeToon Graphite Blue"
THEMES="krita/data/themes"
run cp vibetoon-branding/theme/VibeToonGraphiteBlue.colors "$THEMES"/
if ! grep -q "VibeToonGraphiteBlue.colors" "$THEMES/CMakeLists.txt" 2>/dev/null; then
    run python3 - "$THEMES/CMakeLists.txt" <<'PY'
import pathlib, sys
p = pathlib.Path(sys.argv[1])
s = p.read_text()
anchor = "KritaDarker.colors"
if anchor in s:
    s = s.replace(anchor, anchor + "\nVibeToonGraphiteBlue.colors", 1)
else:
    s += "\ninstall(FILES VibeToonGraphiteBlue.colors DESTINATION ${KDE_INSTALL_DATADIR}/color-schemes)\n"
p.write_text(s)
PY
fi

# ---------------------------------------------------------------- 9. убрать Kiki из splash
log "убираю Kiki из splash-экрана"
SPLASH="krita/data/splash"
if [ -d "$SPLASH" ]; then
    run bash -c 'rm -f "'"$SPLASH"'"/electrichearts_*kiki_* "'"$SPLASH"'"/corpo1.jpg'
    run cp vibetoon-branding/splash/vibetoon_splash_banner.svg "$SPLASH"/
    for f in "$SPLASH"/*.qrc; do
        [ -f "$f" ] || continue
        run sed -i '/electrichearts_[^<]*kiki_/d' "$f"
        run sed -i 's|banner\.svg|vibetoon_splash_banner.svg|g' "$f"
    done
    run bash -c 'rm -f "'"$SPLASH"'"/banner.svg'
fi

# ---------------------------------------------------------------- 10. безопасный ребрендинг метаданных
log "переименовываю метаданные приложения (desktop/appdata/NSIS/MSIX/CMake)"
# .desktop: меняем только человекочитаемые поля и точки входа.
# Технические идентификаторы mime-типов (application/x-krita, *.kra) НЕ трогаем:
# они зарегистрированы в коде и определяют совместимость с файлами .kra.
if [ -f krita/org.kde.krita.desktop ]; then
    run mv krita/org.kde.krita.desktop krita/org.vibetoon.vibetoon.desktop
    run sed -i -E \
        -e 's/^Name=Krita/Name=VibeToon/' \
        -e 's/^GenericName=.*/GenericName=Digital Painting and 2D Animation/' \
        -e 's/^Comment=Krita.*/Comment=Digital painting and 2D animation studio/' \
        -e 's/^Exec=krita/Exec=vibetoon/' \
        -e 's/^Icon=krita/Icon=vibetoon/' \
        -e 's/^StartupWMClass=krita/StartupWMClass=vibetoon/' \
        -e 's/^X-Krita-Version/X-VibeToon-Version/' \
        krita/org.vibetoon.vibetoon.desktop
    # локализованные названия (Name[ar]=كريتا …) — устаревшие переводы бренда Krita
    run sed -i -E '/^(Name|GenericName|Comment)\[[a-zA-Z_@-]+\]=/d' krita/org.vibetoon.vibetoon.desktop
fi

# AppStream: id, человекочитаемые name/summary, реальные авторы форка, наши ссылки.
# Скриншоты и переводы относятся к Krita — их нужно убрать, иначе метаданные врут о продукте.
if [ -f krita/org.kde.krita.appdata.xml ]; then
    run mv krita/org.kde.krita.appdata.xml krita/org.vibetoon.vibetoon.appdata.xml
    AD="krita/org.vibetoon.vibetoon.appdata.xml"
    run sed -i -E \
        -e 's#<id>org\.kde\.krita</id>#<id>org.vibetoon.vibetoon</id>#' \
        -e 's#<launchable type="desktop-id">org\.kde\.krita\.desktop</launchable>#<launchable type="desktop-id">org.vibetoon.vibetoon.desktop</launchable>#' \
        -e 's#<developer_name>Krita Foundation</developer_name>#<developer_name>Vladimir Meshcheryakov (wsplrt), Kvas</developer_name>#' \
        -e 's#<name>Krita</name>#<name>VibeToon</name>#' \
        -e 's#<summary>Krita([^<]*)</summary>#<summary>VibeToon\1</summary>#' \
        -e 's#<url type="homepage">[^<]*</url>#<url type="homepage">https://github.com/wsplrt/VibeToonPcPort</url>#' \
        -e 's#<url type="bugtracker">[^<]*</url>#<url type="bugtracker">https://github.com/wsplrt/VibeToonPcPort/issues</url>#' \
        -e '/<url type="donation">/d' \
        -e '/<update_contact>/d' \
        "$AD"
    # переводы, скриншоты и подписи Krita
    run sed -i -E '/xml:lang=/d' "$AD"
    run sed -i -E '/<screenshots>/,/<\/screenshots>/d' "$AD"
    run sed -i -E '/<screenshot[ >]/,/<\/screenshot>/d' "$AD"
    run sed -i -E '/<caption>/,/<\/caption>/d' "$AD"
    run sed -i -E '/<(image|video)[ >]/d' "$AD"
    # KDE-принадлежность и ссылки на магазины Krita к форку не относятся
    run sed -i -E '/<project_group>/,/<\/project_group>/d' "$AD"
    run sed -i -E '/<custom>/,/<\/custom>/d' "$AD"
    run sed -i -E 's#<id>org\.kde\.VibeToon\.desktop</id>#<id>org.vibetoon.vibetoon.desktop</id>#' "$AD"
    # текст описания: бренд заменить, но не в ссылках на документацию апстрима
    run sed -i -E '/krita\.org/!s/Krita/VibeToon/g; /krita\.org/!s/krita/VibeToon/g' "$AD"
fi

# Windows: установщик NSIS и MSIX.
for f in packaging/windows/installer/installer_krita.nsi \
         packaging/windows/installer/ConfigureInstallerNsis.cmake \
         packaging/windows/installer/MakeInstallerNsis.cmake.in \
         packaging/windows/msix/manifest.xml.in \
         packaging/windows/msix/ConfigureMsixFiles.cmake; do
    [ -f "$f" ] || continue
    # KRTIA_ — опечатка в апстриме, её тоже надо переименовать
    run sed -i 's/KRTIA_/VIBETOON_/g; s/Krita/VibeToon/g; s/KRITA_/VIBETOON_/g; s/krita/vibetoon/g' "$f"
    run sed -i 's/VibeToon Foundation/VibeToon/g' "$f"
done

# CMake: имя проекта (в апстриме строчными).
[ -f CMakeLists.txt ] && run sed -i -E '0,/^project\((krita|Krita) /s//project(VibeToon /' CMakeLists.txt

# ---------------------------------------------------------------- 11. проверки
log "проверяю результат"
if [ "$DRY_RUN" = 0 ]; then
    nested="$(find . -mindepth 2 -name .git -not -path './.git/*' -print -quit || true)"
    [ -z "$nested" ] || die "найден вложенный .git: $nested"
    [ -f COPYING ] || die "пропал COPYING из Krita — это нарушение GPL, останов"
    [ -f NOTICE.md ] || die "пропал NOTICE.md"
    [ -d vibetoon-branding ] || die "пропал vibetoon-branding/"
    ls "$THEMES"/VibeToonGraphiteBlue.colors >/dev/null || die "схема не скопирована"
    leftovers="$(ls "$BRAND_DIR" 2>/dev/null | grep -E '(-apps-krita\.png|^krita\.ico$|sc-apps-krita\.svgz)' || true)"
    [ -z "$leftovers" ] || die "остались иконки Krita: $leftovers"
    kiki="$(find krita/data/splash -iname '*kiki*' -print -quit 2>/dev/null || true)"
    [ -z "$kiki" ] || die "в splash остался Kiki: $kiki"
    grep -q "VibeToonGraphiteBlue.colors" "$THEMES/CMakeLists.txt" || die "схема не добавлена в CMakeLists"
    if [ -f "$AD" ]; then
        python3 - "$AD" <<'XMLCHECK' || die "appdata.xml перестал быть валидным XML"
import sys, xml.etree.ElementTree as ET
ET.parse(sys.argv[1])
XMLCHECK
    fi
    if grep -rq "krita-branding\.svgz" libs krita 2>/dev/null; then
        die "остались ссылки на krita-branding.svgz"
    fi
    if grep -rq "apps-krita\.png" --include="*.txt" --include="*.cmake" --include="*.in" . 2>/dev/null; then
        die "сборочные файлы всё ещё ищут *-apps-krita.png"
    fi
    brand_leftovers="$(find krita/pics/branding -maxdepth 2 \( -name '*-apps-krita.png' -o -name 'krita.ico' -o -name 'sc-apps-krita.svgz' \) -print 2>/dev/null || true)"
    [ -z "$brand_leftovers" ] || die "остались файлы брендинга Krita: $brand_leftovers"
    if [ -f "$AD" ]; then
        leftovers_ad="$(grep -n "Krita\|krita" "$AD" | grep -v "docs\.krita\.org" || true)"
        [ -z "$leftovers_ad" ] || die "в AppStream остались упоминания Krita: $leftovers_ad"
    fi
fi

# ---------------------------------------------------------------- 12. коммит
log "коммичу импорт"
run git add -A
if [ "$DRY_RUN" = 0 ]; then
    git -c user.name="VibeToon Agent" -c user.email="agent@vibetoon.local" commit -q -m \
"Import Krita $TAG sources as VibeToon base

- Source tree of Krita $TAG (GPL-3.0-or-later) copied without nested .git;
  COPYING, AUTHORS, LICENSES/ and aboutdata attribution kept intact.
- Standalone VibeToon app moved out of this line (preserved in
  $ARCHIVE_BRANCH, historical material under standalone/).
- VibeToon app icons in krita/pics/branding/default, Kiki splash removed.
- VibeToon Graphite Blue colour scheme added to krita/data/themes.
- Desktop/AppStream/NSIS/MSIX metadata renamed to VibeToon (org.vibetoon.vibetoon)."
fi

if [ "$DO_PUSH" = 1 ]; then
    log "пушу ветки"
    run git push origin "$ARCHIVE_BRANCH"
    run git push -u origin "$FEATURE_BRANCH"
else
    cat <<EOF

Готово (локально). Дальше:
    git push origin $ARCHIVE_BRANCH
    git switch $FEATURE_BRANCH && git push -u origin $FEATURE_BRANCH

Ручные шаги, которые скрипт НЕ делает (нужна сборка для проверки):
  * строки брендинга в C++/UI: libs/ui/KisApplication.cpp, libs/ui/KisMainWindow.cpp,
    libs/ui/dialogs/kis_about_application.cpp (+ libs/ui/forms/wdgaboutapplication.ui);
  * миграция путей данных (~/.local/share/krita → vibetoon) — делать вместе с импортом
    настроек, иначе пользователь теряет ресурсы;
  * строка атрибуции Krita в окне «О программе» (обязательна по GPL/NOTICE.md).
EOF
fi
