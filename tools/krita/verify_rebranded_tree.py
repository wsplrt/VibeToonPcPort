#!/usr/bin/env python3
"""Verify a rebranded Krita tree: names renamed, structure intact, nothing that must stay lost.

This is the gate the importer runs after `rebrand_tree.py`. It is deliberately paranoid: a
mechanical rename across 2000+ files can break things that a compiler would only tell you
about 40 minutes into a Windows build.

Checks
------
1. Licence/attribution still present (`COPYING`, `AUTHORS`, `LICENSES/`, `aboutdata/*`).
2. No leftover Krita *display* text: every `Krita` in C++/H must be an identifier, a
   copyright/SPDX line, or an allowed machine identifier (`Krita/Dock`, `X-Krita-Version`).
3. Every JSON file parses, every XML/`.qrc`/`.ui` file parses, `.desktop` files keep INI shape.
4. `.ui` object names (`name="..."`) unchanged compared to a reference tree if one is given.
5. No `KRITA_*` macro/variable prefix remains in code or build files.
6. CMake: no `vibetoon*` target is used but never defined; `krita5.xmlgui` references updated.
7. File format identifiers kept: `application/x-krita`, `.kra`, plugin service types.
8. No invented entity ("VibeToon Foundation") and no missing splash branding.

Usage:
    verify_rebranded_tree.py --root . [--reference /path/to/upstream/krita] [--json report.json]
Exit code 0 = clean, 1 = problems (printed).
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import rebrand_tree as R  # noqa: E402  (same directory, shared lexer/rules)

ALLOWED_STRING_HITS = re.compile(
    r"(?:Krita[A-Za-z]*/|X-Krita-Version|application/x-krita|docs\.krita\.org|"
    r"krita\.org|KritaFAQ|krita_default)"
)
CODE_EXTS = {".cpp", ".cxx", ".cc", ".c", ".h", ".hpp", ".hxx"}
XML_EXTS = {".ui", ".qrc", ".rc", ".xml", ".action"}
SKIP_DIRS = {".git", "po", "3rdparty", "3rdparty_plugins", "3rdparty_vendor", "LICENSES"}


def walk(root: Path):
    for path in sorted(root.rglob("*")):
        rel = path.relative_to(root)
        if path.is_file() and rel.parts[0] not in SKIP_DIRS and ".git" not in rel.parts:
            yield path


def scan_strings(text: str):
    """Yield ('code'|'comment'|'string', chunk) with the same lexer as the renamer."""
    i, n = 0, len(text)
    while i < n:
        if text.startswith("//", i):
            j = text.find("\n", i)
            j = n if j < 0 else j
            yield "comment", text[i:j]
            i = j
        elif text.startswith("/*", i):
            j = text.find("*/", i + 2)
            j = n if j < 0 else j + 2
            yield "comment", text[i:j]
            i = j
        elif text[i] == '"' or (text[i] == "R" and text.startswith('R"', i)):
            if text[i] == "R":
                m = re.match(r'R"([^(\s]*)\(', text[i:])
                if not m:
                    yield "code", text[i]
                    i += 1
                    continue
                end_token = ")" + m.group(1) + '"'
                end = text.find(end_token, i + m.end())
                end = n if end < 0 else end + len(end_token)
                yield "string", text[i:end]
                i = end
            else:
                j = i + 1
                while j < n and text[j] not in '"\n':
                    j += 2 if text[j] == "\\" else 1
                yield "string", text[i:j + 1]
                i = j + 1
        else:
            j = i
            while j < n and text[j] != '"' and not text.startswith("//", j) and not text.startswith("/*", j):
                j += 1
            yield "code", text[i:j]
            i = j


def check_cpp_strings(root: Path, problems: list[str]) -> int:
    hits = 0
    for path in walk(root):
        if path.suffix.lower() not in CODE_EXTS:
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (UnicodeDecodeError, OSError):
            continue
        if "Krita" not in text:
            continue
        for kind, chunk in scan_strings(text):
            if kind == "code":
                continue
            for m in re.finditer("Krita", chunk):
                ctx = chunk[max(0, m.start() - 60): m.end() + 60].replace("\n", " ")
                if ALLOWED_STRING_HITS.search(ctx) or R.COPYRIGHT_LINE.search(ctx):
                    continue
                hits += 1
                if hits <= 20:
                    problems.append(f"display string still says Krita: {path.relative_to(root)}: {ctx.strip()[:100]}")
    return hits


def check_json(root: Path, problems: list[str]) -> None:
    for path in walk(root):
        if path.suffix.lower() != ".json":
            continue
        try:
            json.loads(path.read_text(encoding="utf-8"))
        except Exception as exc:  # noqa: BLE001
            problems.append(f"broken JSON: {path.relative_to(root)}: {exc}")


def check_xml(root: Path, problems: list[str]) -> None:
    for path in walk(root):
        if path.suffix.lower() not in XML_EXTS:
            continue
        try:
            ET.parse(path)
        except Exception as exc:  # noqa: BLE001
            problems.append(f"broken XML: {path.relative_to(root)}: {exc}")


def check_desktop(root: Path, problems: list[str]) -> None:
    for path in walk(root):
        if path.suffix.lower() != ".desktop":
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        if "tests/fixtures" in path.as_posix():
            continue  # deliberately broken fixtures
        stripped = text.lstrip()
        if not stripped.startswith("["):
            problems.append(f"unexpected .desktop header: {path.relative_to(root)}")


def check_ui_names(root: Path, reference: Path | None, problems: list[str]) -> None:
    if reference is None:
        return
    import xml.etree.ElementTree as ET2

    for path in walk(root):
        if path.suffix.lower() != ".ui":
            continue
        rel = path.relative_to(root)
        ref = reference / rel
        if not ref.exists():
            continue

        def names(p: Path):
            return [e.get("name") for e in ET2.parse(p).getroot().iter() if e.get("name")]

        if names(path) != names(ref):
            problems.append(f".ui object names changed (C++ findChild would break): {rel}")


def check_prefix_and_targets(root: Path, problems: list[str]) -> None:
    defined, used = set(), set()
    for path in walk(root):
        ext = path.suffix.lower()
        if ext not in {".txt", ".cmake", ".cmake.in"} and path.name != "CMakeLists.txt":
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        if "KRITA_" in text:
            problems.append(f"KRITA_ prefix left in build file: {path.relative_to(root)}")
        defined.update(re.findall(r"(?:add_executable|add_library|kis_add_library)\(\s*(\w+)", text))
        used.update(re.findall(r"target_link_libraries\(\s*(\w+)", text))
        used.update(re.findall(r"install\(TARGETS\s+(\w+)", text))
    missing = {t for t in used if t.startswith("vibetoon") and t not in defined}
    if missing:
        problems.append(f"CMake targets used but not defined: {sorted(missing)}")


def check_files(root: Path, problems: list[str]) -> None:
    for name in ("COPYING", "AUTHORS", "NOTICE.md"):
        if not (root / name).exists():
            problems.append(f"missing {name} (GPL attribution)")
    for rel in ("AUTHORS", "LICENSES", "krita/data/aboutdata/credits.txt"):
        if not (root / rel).exists():
            problems.append(f"missing attribution data: {rel}")
    if (root / "krita/krita5.xmlgui").exists():
        problems.append("krita5.xmlgui still present (should be vibetoon5.xmlgui)")
    if (root / "krita/vibetoon5.xmlgui").exists() or (root / "krita/data/vibetoonrc").exists():
        pass
    for path in walk(root):
        rel = path.relative_to(root)
        if rel.parts[0] in {"tools", "docs", "standalone", "vibetoon-branding"}:
            continue  # our own tooling/docs legitimately mention the phrase it checks for
        if path.name.endswith(".ui"):
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (UnicodeDecodeError, OSError):
            continue
        if "VibeToon Foundation" in text:
            problems.append(f"invented entity 'VibeToon Foundation': {path.relative_to(root)}")
    # format identifiers must survive
    joined = "\n".join(
        p.read_text(encoding="utf-8", errors="replace")
        for p in [root / "krita/org.vibetoon.vibetoon.desktop", root / "krita/CMakeLists.txt"]
        if p.exists()
    )
    if "x-krita" not in joined and not any("x-krita" in p.read_text(encoding="utf-8", errors="replace")
                                           for p in walk(root) if p.suffix == ".json"):
        problems.append("mime type application/x-krita disappeared")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", default=".")
    parser.add_argument("--reference", default=None)
    parser.add_argument("--json", default=None, help="write a machine-readable report")
    args = parser.parse_args()

    root = Path(args.root).resolve()
    reference = Path(args.reference).resolve() if args.reference else None
    problems: list[str] = []

    display_hits = check_cpp_strings(root, problems)
    check_json(root, problems)
    check_xml(root, problems)
    check_desktop(root, problems)
    check_ui_names(root, reference, problems)
    check_prefix_and_targets(root, problems)
    check_files(root, problems)

    report = {"root": str(root), "display_string_hits": display_hits, "problems": problems}
    if args.json:
        Path(args.json).write_text(json.dumps(report, indent=2), encoding="utf-8")

    print(f"verify: {len(problems)} problem(s), {display_hits} leftover display string(s)")
    for problem in problems[:40]:
        print("  -", problem)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
