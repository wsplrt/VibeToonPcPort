#!/usr/bin/env bash
# import-krita-base.sh — построить ветку VibeToon на базе исходников Krita с полным ребрендингом.
#
#   Скрипт НЕ делает force-push и НЕ удаляет ветки. Он только создаёт новые ветки и коммиты.
#   Работает в Linux, WSL и Git Bash/MSYS2 (Windows).
#
#   Запуск (из корня репозитория VibeToonPcPort):
#       tools/krita/import-krita-base.sh --tag v5.2.16 --yes
#       tools/krita/import-krita-base.sh --tag v5.2.16 --yes --push
#
#   Опции:
#       --tag vX.Y.Z     тег Krita (по умолчанию — последний стабильный 5.x с зеркала GitHub)
#       --repo URL       зеркало (по умолчанию https://github.com/KDE/krita.git)
#       --archive NAME   имя архивной ветки (по умолчанию archive/standalone-vibetoon-try)
#       --branch NAME    имя новой ветки (по умолчанию feat/vibetoon-krita-base)
#       --push           запушить обе ветки после успешного коммита
#       --dry-run        только показать шаги
#       --yes            подтверждение: импорт добавляет сотни МБ исходников в Git
#
#   Что делает (13 шагов): архивная ветка → новая ветка → клон Krita по тегу → распаковка без
#   вложенного .git → перенос материалов standalone-линии → иконки VibeToon → тема
#   VibeToon Graphite Blue → удаление Kiki из splash → ПОЛНЫЙ ребрендинг дерева
#   (tools/krita/rebrand_tree.py) → перезапись AppStream → workflow GitHub Actions →
#   проверка (tools/krita/verify_rebranded_tree.py) → коммит → (опционально) push.
#
#   Требования: git >= 2.30, python3 (распаковка Krita идёт через zip+python), чистый worktree.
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
        -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
        *) die "неизвестный аргумент: $1" ;;
    esac
done

# ---------------------------------------------------------------- 0. проверки
[ -d .git ] || die "запускать из корня git-репозитория VibeToonPcPort"
[ -f NOTICE.md ] && [ -d vibetoon-branding ] || die "это не репозиторий VibeToon (нет NOTICE.md / vibetoon-branding/)"
[ -f tools/krita/rebrand_tree.py ] || die "нет tools/krita/rebrand_tree.py — обновите ветку"

PYTHON="$(command -v python3 || command -v python || true)"
[ -n "$PYTHON" ] || die "нужен python3 (ребрендинг и проверки — на Python)"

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
[!] Импорт дерева Krita (~12 000 файлов, сотни МБ) в git-историю.
    Ветка $ARCHIVE_BRANCH сохранит текущее состояние как есть.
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
WORK="$(mktemp -d 2>/dev/null || mktemp -d -t vibetoon)"
SRC="$WORK/krita"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT

on_error() {
    local code=$?
    printf '\n' >&2
    warn "импорт прерван (код $code); ветка $FEATURE_BRANCH и рабочее дерево остались как есть."
    warn "повторить с чистого листа: разверните архив заново, либо:"
    warn "    git switch - && git branch -D $FEATURE_BRANCH $ARCHIVE_BRANCH && git restore --staged --worktree ."
    exit "$code"
}
trap on_error ERR
log "клонирую $REPO_URL ($TAG, depth 1) → $SRC"
run git clone --depth 1 --branch "$TAG" "$REPO_URL" "$SRC"
if [ "$DRY_RUN" = 0 ] && [ -n "$(find "$SRC" -mindepth 2 -name .git -print -quit)" ]; then
    die "внутри клона найден вложенный .git — останов"
fi

# ---------------------------------------------------------------- 4. standalone-материалы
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
log "удаляю код standalone-приложения (он остаётся в $ARCHIVE_BRANCH)"
LEGACY=()
for path in desktop app domain angle-smoke build.gradle.kts settings.gradle.kts \
            gradle.properties gradle gradlew gradlew.bat vcpkg.json THIRD_PARTY_NOTICES.txt; do
    [ -e "$path" ] && LEGACY+=("$path")
done
[ ${#LEGACY[@]} -gt 0 ] && run git rm -r -q --ignore-unmatch "${LEGACY[@]}"

# ---------------------------------------------------------------- 6. исходники Krita без .git
log "распаковываю исходники Krita (git archive → zip → python, без .git)"
if [ "$DRY_RUN" = 1 ]; then
    printf '    (dry) git -C %s archive --format=zip HEAD | %s - (распаковка)
' "$SRC" "$PYTHON"
else
    # tar на Windows/MSYS2 падает на симлинках: у обычного пользователя нет
    # SeCreateSymbolicLink, и весь прогон обрывается на packaging/linux/appimage/...
    # Поэтому распаковываем zip силами Python: симлинк пробуем создать, а если прав нет —
    # кладём обычный файл с путём-назначением (эти симлинки нужны только AppImage-тестам).
    "$PYTHON" - "$SRC" <<'PYEXTRACT'
import io, os, pathlib, subprocess, sys, zipfile

source = sys.argv[1]
archive = subprocess.run(
    ["git", "-C", source, "archive", "--format=zip", "HEAD"],
    check=True, stdout=subprocess.PIPE,
).stdout
links = fallbacks = 0
with zipfile.ZipFile(io.BytesIO(archive)) as bundle:
    entries = bundle.infolist()
    for info in entries:
        target = pathlib.Path(info.filename)
        if info.is_dir():
            target.mkdir(parents=True, exist_ok=True)
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        mode = (info.external_attr >> 16) & 0xFFFF
        if mode & 0o170000 == 0o120000:
            link = bundle.read(info).decode("utf-8", "surrogateescape")
            try:
                if target.is_symlink() or target.exists():
                    target.unlink()
                os.symlink(link, target)
                links += 1
            except (OSError, NotImplementedError):
                target.write_text(link, encoding="utf-8")
                fallbacks += 1
            continue
        with open(target, "wb") as handle:
            handle.write(bundle.read(info))
        if mode & 0o111:
            try:
                target.chmod(target.stat().st_mode | 0o111)
            except OSError:
                pass
print("extract: {} entries, {} symlinks, {} link fallbacks".format(len(entries), links, fallbacks))
PYEXTRACT
    mv README.md README.upstream-krita.md
    git show "HEAD:README.md" > README.md
fi

# ---------------------------------------------------------------- 7. иконки VibeToon
log "заменяю иконки приложения на VibeToon"
BRAND_DIR="krita/pics/branding/default"
if [ "$DRY_RUN" = 0 ] && [ ! -d "$BRAND_DIR" ]; then
    die "не найден $BRAND_DIR (изменилась структура Krita?)"
fi
run bash -c 'rm -f "'"$BRAND_DIR"'"/[0-9]*-apps-krita.png "'"$BRAND_DIR"'"/krita.ico "'"$BRAND_DIR"'"/sc-apps-krita.svgz'
# VibeToon artwork goes in twice: under the VibeToon names (our metadata points there) and
# under the upstream file names, because the tree-wide CMake/qrc references and the
# mimetype icon contract are written against those exact names.
run bash -c 'for src in vibetoon-branding/icons/krita-branding-default/*.png; do base=$(basename "$src"); cp "$src" "'"$BRAND_DIR"'/${base/-apps-vibetoon/-apps-krita}"; done'
run cp vibetoon-branding/icons/krita-branding-default/*.png "$BRAND_DIR"/
run cp vibetoon-branding/icons/sc-apps-vibetoon.svgz "$BRAND_DIR"/
run bash -c 'cp "'"$BRAND_DIR"'"/sc-apps-vibetoon.svgz "'"$BRAND_DIR"'"/sc-apps-krita.svgz'
run cp vibetoon-branding/icons/vibetoon.ico "$BRAND_DIR"/
run bash -c 'cp "'"$BRAND_DIR"'"/vibetoon.ico "'"$BRAND_DIR"'"/krita.ico'
run rm -rf krita/pics/branding/Beta krita/pics/branding/Next krita/pics/branding/Plus
run bash -c 'rm -f krita/pics/branding/krita.ico'

# ---------------------------------------------------------------- 8. тема
log "добавляю цветовую схему VibeToon Graphite Blue"
THEMES="krita/data/themes"
run cp vibetoon-branding/theme/VibeToonGraphiteBlue.colors "$THEMES"/
if [ "$DRY_RUN" = 0 ] && ! grep -q "VibeToonGraphiteBlue.colors" "$THEMES/CMakeLists.txt"; then
    "$PYTHON" - "$THEMES/CMakeLists.txt" <<'PY'
import pathlib, sys
p = pathlib.Path(sys.argv[1]); s = p.read_text()
anchor = "KritaDarker.colors"
s = s.replace(anchor, anchor + "\nVibeToonGraphiteBlue.colors", 1) if anchor in s else \
    s + "\ninstall(FILES VibeToonGraphiteBlue.colors DESTINATION ${KDE_INSTALL_DATADIR}/color-schemes)\n"
with open(p, "w", encoding="utf-8", newline="") as handle:  # keep LF on Windows too
    handle.write(s.replace("\r\n", "\n"))
PY
fi

# ---------------------------------------------------------------- 9. splash без Kiki
log "убираю Kiki из splash-экрана"
SPLASH="krita/data/splash"
if [ "$DRY_RUN" = 1 ] || [ -d "$SPLASH" ]; then
    run bash -c 'rm -f "'"$SPLASH"'"/electrichearts_*kiki_* "'"$SPLASH"'"/corpo1.jpg "'"$SPLASH"'"/banner.svg'
    run cp vibetoon-branding/splash/vibetoon_splash_banner.svg "$SPLASH"/
    for f in "$SPLASH"/*.qrc; do
        [ -f "$f" ] || continue
        run sed -i '/electrichearts_[^<]*kiki_/d' "$f"
        run sed -i 's|banner\.svg|vibetoon_splash_banner.svg|g' "$f"
    done
fi

# ---------------------------------------------------------------- 10. ПОЛНЫЙ ребрендинг
log "полный ребрендинг дерева Krita → VibeToon (tools/krita/rebrand_tree.py)"
if [ "$DRY_RUN" = 1 ]; then
    printf '    (dry) %s tools/krita/rebrand_tree.py --root .\n' "$PYTHON"
else
    "$PYTHON" tools/krita/rebrand_tree.py --root .
fi

# ---------------------------------------------------------------- 11. AppStream (структурно)
log "переписываю метаданные AppStream"
AD="krita/org.vibetoon.vibetoon.appdata.xml"
[ -f "$AD" ] || AD="krita/org.kde.krita.appdata.xml"
if [ "$DRY_RUN" = 1 ] || [ -f "$AD" ]; then
    run "$PYTHON" tools/krita/rewrite_appdata.py "$AD"
fi

# ---------------------------------------------------------------- 12. Windows CI + проверка
log "добавляю workflow сборки под Windows"
run mkdir -p .github/workflows
run cp tools/krita/github/krita-vibetoon-windows.yml .github/workflows/krita-vibetoon-windows.yml

log "проверяю результат (tools/krita/verify_rebranded_tree.py)"
if [ "$DRY_RUN" = 1 ]; then
    printf '    (dry) %s tools/krita/verify_rebranded_tree.py --root .\n' "$PYTHON"
else
    NESTED="$(find . -mindepth 2 -name .git -not -path './.git/*' -print -quit || true)"
    [ -z "$NESTED" ] || die "найден вложенный .git: $NESTED"
    [ -f COPYING ] || die "пропал COPYING из Krita — это нарушение GPL, останов"
    [ -f NOTICE.md ] || die "пропал NOTICE.md"
    [ -d vibetoon-branding ] || die "пропал vibetoon-branding/"
    "$PYTHON" tools/krita/verify_rebranded_tree.py --root .
fi

# ---------------------------------------------------------------- 13. коммит
log "коммичу импорт"
run git add -A
if [ "$DRY_RUN" = 0 ]; then
    git -c user.name="VibeToon Agent" -c user.email="agent@vibetoon.local" commit -q -m \
"Import Krita $TAG as VibeToon base with full rebrand

- Source tree of Krita $TAG (GPL-3.0-or-later) copied without nested .git;
  COPYING, AUTHORS, LICENSES/ and aboutdata attribution kept intact.
- Standalone VibeToon app moved out (preserved in $ARCHIVE_BRANCH, history in standalone/).
- Full rename Krita -> VibeToon: app identity (applicationName drives config/data paths),
  window titles and UI strings, executable vibetoon.exe (+ vibetoon.com stub) and CMake
  targets, KRITA_*/GENERIC_KRITA_* variables, vibetoonrc, vibetoon5.xmlgui, share/vibetoon,
  macOS bundle + vibetoon.icon, desktop/AppStream/NSIS/MSIX/VERSIONINFO metadata.
- App icons, splash banner; Kiki removed; VibeToon Graphite Blue scheme installed.
- Machine identifiers kept on purpose (Kis*/Ko* symbols, libkis python module,
  application/x-krita + .kra, plugin service types Krita/* and X-Krita-Version).
- tools/krita/verify_rebranded_tree.py passed; Windows CI workflow added."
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

Сборка под Windows (на этой же ветке, из Git Bash/PowerShell 7):
    powershell -ExecutionPolicy Bypass -File tools/krita/build-windows.ps1
После push GitHub Actions сам соберёт VibeToon-windows-x64.zip (см. .github/workflows/).
EOF
fi
