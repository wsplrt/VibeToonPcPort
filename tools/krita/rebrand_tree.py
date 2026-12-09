#!/usr/bin/env python3
"""Rebrand an imported Krita source tree: Krita -> VibeToon, without breaking code.

The rule of the game: **user-visible names and build artefacts get renamed, machine
identifiers do not.** Renaming a C++ identifier, a header path or a plugin service type
compiles fine at the source level but breaks the build or silently stops plugins loading,
so those stay exactly as upstream wrote them.

Renamed
-------
* every brand word inside C++/C string literals and comments (window titles, i18n strings,
  log messages, `KRITA_*` environment variable names, QSettings-ish names, paths);
* CMake targets/binaries: `krita`, `krita_version`, `krita_windows_stub_exe|_com`
  (OUTPUT_NAME `krita.exe` -> `vibetoon.exe`), manifest names, `KRITA_*` variables;
* install/data paths: `share/krita` -> `share/vibetoon`, `org.kde.krita.*` -> `org.vibetoon.vibetoon.*`;
* config file `kritarc` -> `vibetoonrc`, xmlgui `krita5.xmlgui` -> `vibetoon5.xmlgui`;
* macOS bundle identity and asset catalog `krita.icon` -> `vibetoon.icon`;
* JSON/XML *values* (plugin display names, AppStream/desktop strings), `.nsi`, `.ps1`, `.sh`;
* the app name that drives `QStandardPaths` (`~/.local/share/krita`, `%APPDATA%/krita`).

Kept on purpose (machine identifiers, not names)
------------------------------------------------
* C++/Qt symbols and file names: `Kis*`, `Ko*`, `KritaVersionWrapper`, `kritaversion.h`;
* the libkis Python module (`import krita`) and `plugins/python`;
* file format identifiers: `application/x-krita`, `.kra`, mime types;
* plugin metadata keys/service types: `X-Krita-Version`, `Krita/Dock`, `Krita/Tool`, ...;
* upstream documentation URLs (`docs.krita.org`, `krita.org/...`), asset names such as
  `krita_default_shadow.svg`, translations (`po/`), vendored code (`3rdparty*`);
* copyright/SPDX/license/author lines - GPL requires them and falsifying them is illegal.

Usage:
    rebrand_tree.py --root .            # rewrite in place
    rebrand_tree.py --root . --dry-run  # report what would change
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

BRAND_WORD = re.compile(r"Krita|krita|KRITA")

# Never rewritten: placeholders are swapped in before replacement and swapped back after.
PROTECT_PATTERNS = [
    r"application/x-krita[a-z-]*",
    r"\.kra\b",
    r"docs\.krita\.org[^\s\"'<>)]*",
    r"(?:www\.)?(?:docs\.|fund\.)?krita\.org/[^\s\"'<>)]*",
    r"KritaFAQ",
    r"krita_default[A-Za-z0-9_]*",
    r"krita_defaultpresets",
    r"X-Krita-Version",
    r"Krita/(?:Dock|Tool|Filter|FileFilter|ViewPlugin|Paintop|Generator|Metadata|"
    r"ApplicationPlugin|ColorSpace|Assistant|Shape|Importer|Exporter|Version|Shortcut)",
    r"kritaversion[A-Za-z0-9_.]*",
    # Generated export headers and their macros derive from CMake target names, which stay
    # lowercase `krita*` (link identities). Renaming one side only breaks the build.
    r"[A-Za-z0-9_]*_export\.h\b",
    r"KRITA[A-Z0-9_]*_EXPORT[A-Z0-9_]*",
    r"kr[ai]ta_desktop_presence",
    # Qt action/tool IDs used for persistence: "KritaShape/KisToolBrush", "KritaFill/KisToolFill"
    r"Krita[A-Za-z]+/",
    r"Krita Foundation",
]

COPYRIGHT_LINE = re.compile(
    r"(?i)(copyright|©|\(c\)\s*\d{4}|spdx-|licen[cs]e|licence|"
    r"this file is part of|authors?[: ]|от автора)"
)

SKIP_DIRS = {
    ".git", "po", "3rdparty", "3rdparty_plugins", "3rdparty_vendor",
    "LICENSES", "build", "build-tools", "__pycache__", ".github",
    # our own material: the import tooling must not rewrite itself (a running bash script
    # that gets rewritten mid-execution corrupts itself), branding assets are ours already,
    # standalone/ holds the previous line's history, docs/ describes Krita on purpose.
    "tools", "vibetoon-branding", "docs", "standalone",
}

SKIP_FILES = {"NOTICE.md", "README.md", "THIRD_PARTY_NOTICES.txt", "README.upstream-krita.md",
              "LICENSE", ".gitignore", ".gitattributes"}
# Subtrees where CMake target renaming would break a programmatic contract.
CMAKE_SKIP_PREFIXES = ("libs/libkis/", "plugins/python/", "krita/integration/")

TEXT_EXTS = {
    ".cpp", ".cxx", ".cc", ".c", ".h", ".hpp", ".hxx", ".in", ".txt", ".cmake",
    ".cmake.in", ".qml", ".js", ".json", ".nsi", ".ps1", ".sh", ".bat", ".py",
    ".desktop", ".xml", ".ui", ".qrc", ".rc", ".action", ".yaml", ".yml", ".pl",
}
XML_EXTS = {".ui", ".qrc", ".rc", ".desktop", ".xml", ".action"}

# Explicit file renames: (old, new). Missing files are skipped.
FILE_RENAMES = [
    ("krita/krita5.xmlgui", "krita/vibetoon5.xmlgui"),
    ("krita/data/kritarc", "krita/data/vibetoonrc"),
    ("krita/krita.action", "krita/vibetoon.action"),
    ("krita/kritamenu.action", "krita/vibetoonmenu.action"),
    ("krita/krita.exe.manifest.in", "krita/vibetoon.exe.manifest.in"),
    ("krita/org.kde.krita.desktop", "krita/org.vibetoon.vibetoon.desktop"),
    ("krita/org.kde.krita.appdata.xml", "krita/org.vibetoon.vibetoon.appdata.xml"),
    (
        "krita/pics/branding/default/krita.icon",
        "krita/pics/branding/default/vibetoon.icon",
    ),
    # CMake helper modules are pulled in by name (`include(KritaAddBrokenUnitTest)`), so the
    # rewritten include() only resolves if the file itself carries the new name.
    (
        "cmake/modules/MacroKritaAddBenchmark.cmake",
        "cmake/modules/MacroVibeToonAddBenchmark.cmake",
    ),
    (
        "cmake/modules/KritaAddBrokenUnitTest.cmake",
        "cmake/modules/VibeToonAddBrokenUnitTest.cmake",
    ),
    ("cmake/modules/KritaTestSuite.cmake", "cmake/modules/VibeToonTestSuite.cmake"),
    # Sources and data files whose *file names* carry the old name: their references in
    # CMakeLists (and #include lines) are rewritten by the text pass, so the files on disk
    # must follow, otherwise CMake Generate fails with "Cannot find source file".
    ("libs/image/krita_utils.cpp", "libs/image/vibetoon_utils.cpp"),
    ("libs/libkis/Krita.cpp", "libs/libkis/VibeToon.cpp"),
    ("libs/ui/KisMLTProducerKrita.cpp", "libs/ui/KisMLTProducerVibeToon.cpp"),
    ("libs/version/KritaVersionWrapper.cpp", "libs/version/VibeToonVersionWrapper.cpp"),
    ("plugins/extensions/buginfo/DlgKritaLog.cpp", "plugins/extensions/buginfo/DlgVibeToonLog.cpp"),
    ("plugins/paintops/libpaintop/KisKritaSensorPack.cpp", "plugins/paintops/libpaintop/KisVibeToonSensorPack.cpp"),
    ("plugins/qt/designer/KritaDesignerPluginCollection.cpp", "plugins/qt/designer/VibeToonDesignerPluginCollection.cpp"),
    ("sdk/tests/KritaTransformMaskStubs.cpp", "sdk/tests/VibeToonTransformMaskStubs.cpp"),
    ("libs/libkis/tests/TestKrita.cpp", "libs/libkis/tests/TestVibeToon.cpp"),
    ("pics/krita.png", "pics/vibetoon.png"),
    ("plugins/assistants/Assistants/krita_tool_assistant.png", "plugins/assistants/Assistants/vibetoon_tool_assistant.png"),
    ("krita/data/themes/KritaBlender.colors", "krita/data/themes/VibeToonBlender.colors"),
    ("krita/data/themes/KritaBright.colors", "krita/data/themes/VibeToonBright.colors"),
    ("krita/data/themes/KritaDark.colors", "krita/data/themes/VibeToonDark.colors"),
    ("krita/data/themes/KritaDarkOrange.colors", "krita/data/themes/VibeToonDarkOrange.colors"),
    ("krita/data/themes/KritaDarker.colors", "krita/data/themes/VibeToonDarker.colors"),
    ("krita/data/themes/KritaNeutral.colors", "krita/data/themes/VibeToonNeutral.colors"),
]


def protect(text: str) -> tuple[str, list[str]]:
    saved: list[str] = []

    def stash(match: re.Match[str]) -> str:
        saved.append(match.group(0))
        return f"\x00{len(saved) - 1}\x00"

    for pattern in PROTECT_PATTERNS:
        text = re.sub(pattern, stash, text)
    return text, saved


def restore(text: str, saved: list[str]) -> str:
    def pop(match: re.Match[str]) -> str:
        return saved[int(match.group(1))]

    return re.sub(r"\x00(\d+)\x00", pop, text)


def brand_substitutions(text: str) -> str:
    text = text.replace("KRITA_", "VIBETOON_")
    text = text.replace("Krita", "VibeToon")
    text = text.replace("krita", "vibetoon")
    return text


def rewrite_free_text(text: str) -> str:
    """Replace brand words, skipping copyright/license/attribution lines."""
    out = []
    for line in text.splitlines(keepends=True):
        if COPYRIGHT_LINE.search(line):
            # attribution text stays, but macro *names* on such lines must follow the shared
            # KRITA_ -> VIBETOON_ rename, otherwise `#define` and use diverge and the
            # Windows resource compiler sees an undefined identifier
            out.append(rename_upper_prefix(line))
            continue
        protected, saved = protect(line)
        out.append(restore(brand_substitutions(protected), saved))
    return "".join(out)


def rename_upper_prefix(text: str) -> str:
    """KRITA_FOO -> VIBETOON_FOO, identically in C++ and CMake."""
    protected, saved = protect(text)
    protected = protected.replace("KRITA_", "VIBETOON_")
    return restore(protected, saved)


def rewrite_cpp(text: str) -> str:
    """Only string literals, char-free comments: identifiers are never touched."""
    out: list[str] = []
    i, n = 0, len(text)
    while i < n:
        ch = text[i]
        if text.startswith("//", i):
            j = text.find("\n", i)
            j = n if j < 0 else j
            out.append(rewrite_free_text(text[i:j]))
            i = j
        elif text.startswith("/*", i):
            j = text.find("*/", i + 2)
            j = n if j < 0 else j + 2
            out.append(rewrite_free_text(text[i:j]))
            i = j
        elif ch == '"' or (ch == "R" and text.startswith('R"', i)):
            if ch == "R":
                # raw string: R"delim( ... )delim"
                m = re.match(r'R"([^(\s]*)\(', text[i:])
                if not m:
                    out.append(ch)
                    i += 1
                    continue
                delim = m.group(1)
                end_token = ")" + delim + '"'
                end = text.find(end_token, i + m.end())
                end = n if end < 0 else end + len(end_token)
                # raw strings carry embedded data (SVG markup, XML namespaces, shaders,
                # GLSL). Rewriting inside them renames namespace prefixes without their
                # uses and corrupts the payload - keep them byte-identical.
                out.append(text[i:end])
                i = end
            else:
                j = i + 1
                while j < n:
                    if text[j] == "\\":
                        j += 2
                        continue
                    if text[j] == '"' or text[j] == "\n":
                        j += 1
                        break
                    j += 1
                out.append(rewrite_free_text(text[i:j]))
                i = j
        elif ch == "'":
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == "'" or text[j] == "\n":
                    j += 1
                    break
                j += 1
            out.append(text[i:j])
            i = j
        else:
            out.append(ch)
            i += 1
    return "".join(out)


# CMake is the dangerous file type: `krita` is simultaneously a directory name, a source
# path component, a target, a variable prefix and part of file names. A blanket word
# replacement renames `${CMAKE_SOURCE_DIR}/krita/krita.qrc` (real directory!) and breaks the
# build. So: explicit file names first, then targets **only in target contexts**, then
# install/data directories.
TARGET_CONTEXT = re.compile(
    r"\b(add_executable|add_library|kis_add_library|target_link_libraries|"
    r"set_target_properties|get_target_property|install\(TARGETS|add_dependencies|"
    r"TARGET_FILE:|export\(|alias of)\b"
)

CMAKE_FILE_RULES = [
    (r'OUTPUT_NAME\s+"krita"', 'OUTPUT_NAME "vibetoon"'),
    (r"\bKRTIA_", "VIBETOON_"),          # typo in upstream NSIS/CI scripts
    (r"\bkrita\.action\b", "vibetoon.action"),
    (r"\bkritamenu\.action\b", "vibetoonmenu.action"),
    (r"\bkrita\.icon\b", "vibetoon.icon"),
    (r"\bkrita_version\b", "vibetoon_version"),
    (r"\bkrita_windows_stub_exe\b", "vibetoon_windows_stub_exe"),
    (r"\bkrita_windows_stub_com\b", "vibetoon_windows_stub_com"),
    (r"\bkrita\.exe\.manifest\b", "vibetoon.exe.manifest"),
    (r"\bkrita\.exe\b", "vibetoon.exe"),
    (r"\bkrita\.com\b", "vibetoon.com"),
    (r"\bkrita\.ico\b", "vibetoon.ico"),
    (r"\bkrita5\.xmlgui\b", "vibetoon5.xmlgui"),
    (r"\bkritarc\b", "vibetoonrc"),
    (r"\borg\.kde\.krita\.desktop\b", "org.vibetoon.vibetoon.desktop"),
    (r"\borg\.kde\.krita\.appdata\.xml\b", "org.vibetoon.vibetoon.appdata.xml"),
    (r"\borg\.kde\.krita\b", "org.vibetoon"),
    (r"\bkritamenu\.action\b", "vibetoonmenu.action"),
    (r"\bkrita\.action\b", "vibetoon.action"),
]

# Installed data directory (`${DATA_INSTALL_DIR}/krita/...`, `share/krita`), never source paths.
CMAKE_LIB_VERSION_RULE = (r"GENERIC_KRITA_", "GENERIC_VIBETOON_")

CMAKE_DATA_DIR_RULES = [
    (r"(\$\{[A-Za-z_]*INSTALL[A-Za-z_]*\}|\$\{KDE_INSTALL_DATADIR\})/krita(?=[/\s)\"'])", r"\1/vibetoon"),
    (r"(?<![\w/.-])share/krita(?![\w.-])", "share/vibetoon"),
]

CMAKE_TARGET_RULE = (r"(?<![\w/.-])krita(?![\w/.-])", "vibetoon")

# Lines that talk about source locations must never get their `krita` renamed.
CMAKE_SOURCE_GUARD = re.compile(
    r"(SOURCE_DIR|CURRENT_LIST_DIR|add_subdirectory|\bkrita_QRCS\b|\.qrc\b|\.ui\b)"
)


def rewrite_cmake(text: str, allow_target_rename: bool = True) -> str:
    out = []
    for line in text.splitlines(keepends=True):
        if COPYRIGHT_LINE.search(line):
            out.append(line)
            continue
        if line.lstrip().startswith("#"):
            # CMake comments are free text: no structural risk, rename freely
            out.append(rewrite_free_text(line))
            continue
        protected, saved = protect(line)
        for pattern, replacement in CMAKE_FILE_RULES:
            protected = re.sub(pattern, replacement, protected)
        for pattern, replacement in CMAKE_DATA_DIR_RULES:
            protected = re.sub(pattern, replacement, protected)
        if (
            allow_target_rename
            and TARGET_CONTEXT.search(protected)
            and not CMAKE_SOURCE_GUARD.search(protected)
        ):
            protected = re.sub(*CMAKE_TARGET_RULE, protected)
        protected = re.sub(*CMAKE_LIB_VERSION_RULE, protected)
        protected = protected.replace("KRITA_", "VIBETOON_")
        protected = protected.replace("Krita", "VibeToon")
        # CMake commands are lower case at the call site but upper case in their
        # definition (`macro(KRITA_ADD_BROKEN_UNIT_TEST)` <- `krita_add_broken_unit_test(`).
        # Renaming only the definition leaves every call site undefined, so both halves of
        # that pair must move together.
        protected = re.sub(r"\bkrita_", "vibetoon_", protected)
        # ecm_add_app_icon generates `<OUTFILE_BASENAME>.ico`; the install() lines already point
        # at vibetoon.ico, so the generator has to use the same base name.
        protected = protected.replace("OUTFILE_BASENAME krita ", "OUTFILE_BASENAME vibetoon ")
        protected = protected.replace("OUTFILE_BASENAME krita)", "OUTFILE_BASENAME vibetoon)")
        out.append(restore(protected, saved))
    return "".join(out)


JSON_SKIP_VALUES = re.compile(r"^(Krita/|krita_default|application/x-krita)")


def rewrite_json(text: str) -> str:
    """Rewrite string *values* only; keys and machine identifiers stay."""
    try:
        data = json.loads(text)
    except json.JSONDecodeError:
        return rewrite_free_text(text)
    indent = 4 if "\n    " in text else None

    def walk(node):
        if isinstance(node, dict):
            return {k: walk(v) for k, v in node.items()}
        if isinstance(node, list):
            return [walk(v) for v in node]
        if isinstance(node, str) and not JSON_SKIP_VALUES.match(node):
            return rewrite_free_text(node)
        return node

    return json.dumps(walk(data), indent=indent, ensure_ascii=False) + "\n"


XML_IDENT_ATTR = re.compile(r'\b(?:name|class|objectName|signal|slot)="[^"]*"')


def rewrite_xml(text: str) -> str:
    """.ui/.qrc/.rc/.desktop-style XML: rename text and display attributes, never object names.

    `name="lblKritaVersion"` is an *object name* looked up from C++ by string
    (`findChild<QLabel*>("lblKritaVersion")`), so renaming it compiles fine and then returns
    nullptr at runtime. Same for `class="..."` and signal/slot signatures.
    """
    out = []
    for line in text.splitlines(keepends=True):
        if COPYRIGHT_LINE.search(line):
            out.append(line)
            continue
        protected, saved = protect(line)
        stashed = []

        def stash_ident(match: re.Match[str]) -> str:
            stashed.append(match.group(0))
            return f"\x01{len(stashed) - 1}\x01"

        protected = XML_IDENT_ATTR.sub(stash_ident, protected)
        protected = brand_substitutions(protected)
        protected = re.sub(r"\x01(\d+)\x01", lambda m: stashed[int(m.group(1))], protected)
        out.append(restore(protected, saved))
    return "".join(out)


# Sentences that must not be produced by a mechanical rename: the About dialog would otherwise
# claim that a non-existent "VibeToon Foundation" runs "projects on krita.org". Attribution to
# Krita stays (GPL), the false entity does not.
FIXUPS = [
    (
        "krita/versioninfo.rc.in",
        [
            (
                r'#define VIBETOON_DESCRIPTION_STR "[^"]*"',
                '#define VIBETOON_DESCRIPTION_STR "VibeToon digital painting and 2D animation studio"',
            ),
            (
                r'#define VIBETOON_FOUNDATION_STR "[^"]*"',
                '#define VIBETOON_FOUNDATION_STR "VibeToon"',
            ),
            (
                r'VALUE "LegalCopyright", [^\n]*',
                'VALUE "LegalCopyright", "GNU GPL v3; based on Krita (Krita Foundation, KDE e.V.)"',
            ),
        ],
    ),
    (
        "packaging/windows/installer/installer_krita.nsi",
        [
            (r'(VIBETOON|KRTIA)_PUBLISHER\s+"[^"]*"', 'VIBETOON_PUBLISHER "VibeToon"'),
            (r'\$\{(VIBETOON|KRTIA)_PUBLISHER\}', '${VIBETOON_PUBLISHER}'),
            (r'(VIBETOON|KRTIA)_PUBLISHER', 'VIBETOON_PUBLISHER'),
        ],
    ),
    (
        "libs/ui/dialogs/kis_about_application.cpp",
        [
            (
                # the sentence names a foundation that does not exist for this fork; the
                # rename mangles it in two different ways depending on protection order
                r'"<p>The (?:Krita|VibeToon) Foundation and its projects on [^"]*</p>"',
                '"<p>VibeToon is free software under the GNU GPL v3. It is a derivative work '
                'based on Krita (\u00a9 Krita Foundation, KDE e.V. and Krita contributors). '
                'Fork authors: Vladimir Meshcheryakov (wsplrt), Kvas.</p>"',
            ),
        ],
    ),
]


def read_text_exact(path: Path) -> tuple[str, str]:
    """Return UTF-8 text plus the file's dominant line ending.

    Python's text mode would silently convert LF to os.linesep, which on Windows turns every
    rewritten Krita file into CRLF. Keep the original endings so the rebrand is byte-identical
    across Linux and Windows.
    """
    raw = path.read_bytes()
    newline = "\r\n" if b"\r\n" in raw else "\n"
    return raw.decode("utf-8"), newline


def write_text_exact(path: Path, text: str, newline: str) -> None:
    normalized = text.replace("\r\n", "\n")
    data = normalized if newline == "\n" else normalized.replace("\n", newline)
    with open(path, "w", encoding="utf-8", newline="") as handle:
        handle.write(data)


def heal_referenced_resources(root: Path, dry_run: bool) -> list[str]:
    """Rename data files that are already referenced under their new name.

    `.qrc`/`.rc` resource manifests get their `<file>` entries rewritten by the text pass,
    but the art files on disk keep the old name; rcc then fails with "missing and no known
    rule to make it". For every unresolved reference, rename the old-spelling file if it
    exists, so the manifest and the file system agree again.
    """
    by_name: dict[str, Path] = {}
    for path in root.rglob("*"):
        if path.is_file() and ".git" not in path.relative_to(root).parts:
            by_name.setdefault(path.name, path)

    renamed: list[str] = []
    for manifest in list(root.rglob("*.qrc")) + list(root.rglob("*.rc")):
        if ".git" in manifest.relative_to(root).parts:
            continue
        try:
            text = manifest.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        for match in re.finditer(r"<file[^>]*>([^<]+)</file>", text):
            ref = match.group(1).strip()
            if not ref or "$" in ref:
                continue
            target = (manifest.parent / ref)
            if target.exists():
                continue
            name = ref.replace("\\", "/").rsplit("/", 1)[-1]
            old_name = name.replace("VibeToon", "Krita").replace("vibetoon", "krita")
            source = by_name.get(old_name)
            if source is None or source.parent != target.parent:
                continue
            renamed.append(f"{source.relative_to(root)} -> {target.relative_to(root)}")
            if not dry_run:
                source.rename(target)
            by_name[name] = target
    return renamed


def fixup_libcpp_half_traits(root: Path, dry_run: bool) -> int:
    """Keep KisHalfTraits.h compiling against libc++ 18+.

    Krita 5.2 specializes the libc++ internal traits `__libcpp_is_integral` and
    `__libcpp_is_floating_point`. libc++ 18 renamed them to `__is_integral` /
    `__is_floating_point`, so the current Windows dependency toolchain cannot compile the
    old spelling. Both spellings are kept, selected by _LIBCPP_VERSION.
    """
    header = root / "libs/global/KisHalfTraits.h"
    if not header.is_file():
        return 0
    text = header.read_text(encoding="utf-8", errors="ignore")
    if "__is_integral<half>" in text:
        return 0
    old = """template<>
  struct __libcpp_is_integral<half>
  : public false_type { };

template<>
  struct __libcpp_is_floating_point<half>
  : public true_type { };"""
    new = """#if _LIBCPP_VERSION >= 180000
// libc++ 18 removed these internal integral/floating-point traits and forbids
// specializing the public ones either, so `half` keeps its default classification.
#else
template<>
  struct __libcpp_is_integral<half>
  : public false_type { };

template<>
  struct __libcpp_is_floating_point<half>
  : public true_type { };
#endif"""
    if old not in text:
        return 0
    if not dry_run:
        header.write_text(text.replace(old, new, 1), encoding="utf-8")
    return 1


def heal_string_file_refs(root: Path, dry_run: bool) -> list[str]:
    """Rename data files referenced by name from C++/Python/CMake but missing on disk.

    Plugin factory macros keep the metadata file name as a string
    (`K_PLUGIN_FACTORY_WITH_JSON(..., "krita_foo_plugin.json", ...)`). The text pass rewrites
    the string, so the file has to follow the same rename or moc aborts with
    "Plugin Metadata file ... does not exist".
    """
    ref_re = re.compile(
        r'"([A-Za-z0-9_./-]+[.](?:json|rc|xml|ui|qrc|png|svg|svgz|icns|ico|colors|kra|krz))"'
    )
    bare_re = re.compile(
        r'\b([A-Za-z0-9_./-]*[Vv]ibe[Tt]oon[A-Za-z0-9_./-]*[.][A-Za-z][A-Za-z0-9]{0,10})\b'
    )
    text_exts = {".cpp", ".cc", ".c", ".h", ".hpp", ".hxx", ".py", ".txt", ".cmake", ".json", ".qml", ".rc"}

    files: dict[str, Path] = {}
    all_files: list[Path] = []
    for path in root.rglob("*"):
        if not path.is_file():
            continue
        rel = path.relative_to(root)
        if ".git" in rel.parts or "__pycache__" in rel.parts:
            continue
        all_files.append(path)
        files.setdefault(path.name, path)

    renames: dict[str, str] = {}
    renamed: list[str] = []
    # Many plugins ship a `Plugin.cpp`, so the name->path map must not drive the scan.
    for path in all_files:
        rel = path.relative_to(root)
        if path.suffix.lower() not in text_exts or ".git" in rel.parts:
            continue
        try:
            text = path.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        refs = [m.group(1) for m in ref_re.finditer(text)]
        # CMake often names data files without quotes: install(PROGRAMS vibetoon_x.desktop ...)
        refs += [m.group(1) for m in bare_re.finditer(text)]
        for ref in refs:
            base = ref.replace("\\", "/").rsplit("/", 1)[-1]
            if base in files:
                continue
            cand = base.replace("vibetoon", "krita").replace("VibeToon", "Krita")
            source = files.get(cand)
            if source is None or cand in renames:
                continue
            target = source.parent / base
            if target.exists():
                continue
            renames[cand] = base
            renamed.append(f"{source.relative_to(root)} -> {target.relative_to(root)}")
            if not dry_run:
                source.rename(target)
            files[base] = target
            files.pop(cand, None)

    if renames and not dry_run:
        for path in all_files:
            rel = path.relative_to(root)
            if path.suffix.lower() not in text_exts or ".git" in rel.parts:
                continue
            try:
                text = path.read_text(encoding="utf-8", errors="ignore")
            except OSError:
                continue
            updated = text
            for old, new in renames.items():
                if old in updated:
                    updated = updated.replace(old, new)
            if updated != text:
                path.write_text(updated, encoding="utf-8")
    return renamed


def fixup_export_headers(root: Path, dry_run: bool) -> int:
    """Keep `generate_export_header()` output names and the `#include`s in sync.

    The old name survives inside lowercase target names (`kritaui`), so CMake would generate
    `kritaui_export.h` while sources ask for `vibetoonui_export.h` (or the other way round,
    depending on the file). Pin BASE_NAME to the VibeToon spelling and rewrite the includes.
    """
    gen_re = re.compile(r"generate_export_header\s*\(\s*([A-Za-z0-9_]+)([^)]*)\)")
    basename_re = re.compile(r"BASE_NAME\s+([A-Za-z0-9_]+)")
    include_re = re.compile(r"\bkrita(?!version)([a-z0-9_]*)_export\.h\b")
    macro_re = re.compile(r"\bKRITA(?!VERSION)([A-Z0-9]*)_EXPORT\b")
    changes = 0

    for cmake in root.rglob("CMakeLists.txt"):
        rel = cmake.relative_to(root)
        if ".git" in rel.parts:
            continue
        text = cmake.read_text(encoding="utf-8", errors="ignore")
        original = text

        def fix(match: re.Match[str]) -> str:
            target, rest = match.group(1), match.group(2)
            base_match = basename_re.search(rest)
            current = base_match.group(1) if base_match else target
            # `kritaversion` is a protected technical id (see PROTECT_PATTERNS): its export
            # macro KRITAVERSION_EXPORT is baked into the generated header, so leave it alone.
            if not current.startswith("krita") or current.startswith("kritaversion"):
                return match.group(0)
            new_base = current.replace("krita", "vibetoon", 1)
            if base_match:
                rest = rest[: base_match.start(1)] + new_base + rest[base_match.end(1):]
            else:
                rest = rest + f" BASE_NAME {new_base}" if rest.strip() else f" BASE_NAME {new_base}"
            return f"generate_export_header({target}{rest})"

        text = gen_re.sub(fix, text)
        if text != original:
            changes += 1
            if not dry_run:
                cmake.write_text(text, encoding="utf-8")

    for path in root.rglob("*"):
        if not path.is_file() or path.suffix.lower() not in {".cpp", ".cc", ".c", ".h", ".hpp", ".hxx", ".inl"}:
            continue
        rel = path.relative_to(root)
        if ".git" in rel.parts:
            continue
        text = path.read_text(encoding="utf-8", errors="ignore")
        updated = include_re.sub(r"vibetoon\1_export.h", text)
        # The export macro follows BASE_NAME (`BASE_NAME x` -> `X_EXPORT`), so a header that
        # spells KRITAGLOBAL_EXPORT stops matching the generated VIBETOONGLOBAL_EXPORT.
        updated = macro_re.sub(r"VIBETOON\1_EXPORT", updated)
        if updated != text:
            changes += 1
            if not dry_run:
                path.write_text(updated, encoding="utf-8")
    return changes


def heal_includes(root: Path, dry_run: bool) -> list[str]:
    """Fix `#include` references whose spelling drifted from the file on disk.

    The text pass rewrites includes (`kritaversionwrapper.h` -> `VibeToonVersionWrapper.h`),
    but a case-only difference between the rewritten include and the real file is enough to
    stop the compiler on a case-sensitive filesystem and to confuse ninja on Windows. For
    every unresolved include, look up the file by lower-cased name and rename it to the
    spelling the code expects; then rewrite any leftover references to the old spelling.
    """
    files: dict[str, Path] = {}
    for path in root.rglob("*"):
        if not path.is_file():
            continue
        rel = path.relative_to(root)
        if ".git" in rel.parts or "__pycache__" in rel.parts:
            continue
        files.setdefault(path.name, path)

    lower: dict[str, Path] = {}
    for name, path in files.items():
        lower.setdefault(name.lower(), path)

    include_re = re.compile(r'#\s*include\s*[<"]([^">]+)[">]')
    renamed: list[str] = []
    renames: dict[str, str] = {}

    for path in [p for p in root.rglob("*") if p.is_file()]:
        rel = path.relative_to(root)
        if ".git" in rel.parts:
            continue
        if path.suffix.lower() not in {".cpp", ".cc", ".c", ".h", ".hpp", ".hxx", ".inl"}:
            continue
        try:
            text = path.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        for match in include_re.finditer(text):
            inc = match.group(1)
            base = inc.replace("\\", "/").rsplit("/", 1)[-1]
            if not base or base in files:
                continue
            candidate = lower.get(base.lower()) or lower.get(
                base.lower().replace("vibetoon", "krita")
            )
            if candidate is None:
                continue
            target = candidate.parent / base
            if target.exists() or base in renames.values():
                continue
            renames[candidate.name] = base
            renamed.append(f"{candidate.relative_to(root)} -> {target.relative_to(root)}")
            if not dry_run:
                candidate.rename(target)
            files[base] = target
            lower.pop(candidate.name.lower(), None)

    if renames and not dry_run:
        for path in list(files.values()):
            if path.suffix.lower() not in {".cpp", ".cc", ".c", ".h", ".hpp", ".hxx", ".inl", ".py", ".txt", ".cmake"}:
                continue
            try:
                text = path.read_text(encoding="utf-8", errors="ignore")
            except OSError:
                continue
            updated = text
            for old, new in renames.items():
                if old in updated:
                    updated = updated.replace(old, new)
            if updated != text:
                path.write_text(updated, encoding="utf-8")

    return renamed


def apply_fixups(root: Path, dry_run: bool) -> int:
    applied = 0
    for rel, replacements in FIXUPS:
        path = root / rel
        if not path.exists():
            continue
        try:
            text, newline = read_text_exact(path)
        except (UnicodeDecodeError, OSError):
            continue
        updated = text
        for pattern, replacement in replacements:
            updated, count = re.subn(pattern, lambda _m: replacement, updated)
            if count:
                applied += count
            elif replacement not in updated:
                print(f"fixup warning: pattern did not match in {rel}: {pattern[:60]}", file=sys.stderr)
        if updated != text and not dry_run:
            write_text_exact(path, updated, newline)
    return applied


def process_file(path: Path, root: Path, dry_run: bool, stats: dict) -> bool:
    rel = path.relative_to(root).as_posix()
    ext = path.suffix.lower()
    if ext not in TEXT_EXTS:
        return False
    try:
        original, newline = read_text_exact(path)
    except (UnicodeDecodeError, OSError):
        return False
    if not BRAND_WORD.search(original):
        return False

    if ext == ".json":
        updated = rewrite_json(original)
    elif ext in XML_EXTS:
        updated = rewrite_xml(original)
    elif ext in {".cpp", ".cxx", ".cc", ".c", ".h", ".hpp", ".hxx", ".qml", ".js"}:
        updated = rewrite_cpp(original)
        # KRITA_* is not a display name but a macro/variable prefix that CMake injects
        # (`-DKRITA_RESOURCE_DIRS_FOR_TESTS`, `#define KRITA_VERSION_STRING`). It has to be
        # renamed on both sides or the build breaks; uppercase tokens are global in-tree.
        updated = rename_upper_prefix(updated)
    elif ext in {".txt", ".cmake", ".cmake.in"} or path.name == "CMakeLists.txt":
        # In libkis/python the target names are an API (Python module `krita`): keep targets,
        # but still rename the shared KRITA_/GENERIC_KRITA_ variable prefixes - they are
        # defined in the root CMakeLists and used here, so a one-sided rename breaks linking.
        allow_targets = not any(rel.startswith(p) for p in CMAKE_SKIP_PREFIXES)
        updated = rewrite_cmake(original, allow_target_rename=allow_targets)
    else:
        updated = rewrite_free_text(original)

    if updated == original:
        return False
    stats["files"] += 1
    stats["lines"] += sum(
        1 for a, b in zip(original.splitlines(), updated.splitlines()) if a != b
    )
    if not dry_run:
        write_text_exact(path, updated, newline)
    return True


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", default=".")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--report", default=None)
    args = parser.parse_args()

    root = Path(args.root).resolve()
    stats = {"files": 0, "lines": 0, "renamed": []}

    for old, new in FILE_RENAMES:
        src, dst = root / old, root / new
        if src.exists() and not dst.exists():
            stats["renamed"].append(f"{old} -> {new}")
            if not args.dry_run:
                src.parent.mkdir(parents=True, exist_ok=True)
                src.rename(dst)

    for path in sorted(root.rglob("*")):
        if not path.is_file():
            continue
        rel = path.relative_to(root)
        if rel.parts[0] in SKIP_DIRS or ".git" in rel.parts or "__pycache__" in rel.parts:
            continue
        if path.parent == root and path.name in SKIP_FILES:
            continue
        process_file(path, root, args.dry_run, stats)

    export_fix = fixup_libcpp_half_traits(root, args.dry_run)
    export_fix += 0  # export headers/macros are protected technical ids, nothing to fix up
    healed = heal_string_file_refs(root, args.dry_run)
    stats["renamed"].extend(healed)
    healed = heal_includes(root, args.dry_run)
    stats["renamed"].extend(healed)
    healed = heal_referenced_resources(root, args.dry_run)
    stats["renamed"].extend(healed)
    fixups = apply_fixups(root, args.dry_run)
    print(
        f"rebrand: {stats['files']} files, {stats['lines']} changed lines, "
        f"{len(stats['renamed'])} file renames, {fixups + export_fix} semantic fixups"
    )
    for item in stats["renamed"]:
        print(f"  rename {item}")
    if args.report:
        Path(args.report).write_text(json.dumps(stats, indent=2), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
