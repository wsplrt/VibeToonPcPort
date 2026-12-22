#!/usr/bin/env python3
"""Validate parity of the copied Compose desktop icon resources and Qt resource bundle."""
import pathlib
import sys
import xml.etree.ElementTree as ET

root = pathlib.Path(sys.argv[1]).resolve()
compose = root / "compose/desktop/src/main/resources/assets/tabler"
qt = root / "qt"
manifest = qt / "resources/compose-icon-manifest.txt"
qrc = qt / "resources/icons.qrc"
entries = [line.split(" -> ", 1) for line in manifest.read_text(encoding="utf-8").splitlines()
           if line and not line.startswith("#")]
source_names = sorted(p.name for p in compose.glob("*.svg"))
manifest_names = sorted(pathlib.PurePosixPath(line[0]).name for line in entries)
assert source_names == manifest_names, f"Compose/manifest mismatch: source={source_names}, manifest={manifest_names}"
xml = ET.parse(qrc).getroot()
qrc_paths = {node.text for node in xml.iter("file")}
for name in source_names:
    src = compose / name
    dest = qt / "resources/tabler" / name
    assert dest.is_file() and dest.stat().st_size > 0, f"missing/empty Qt icon: {dest}"
    assert src.read_bytes() == dest.read_bytes(), f"icon differs from Compose source: {name}"
    assert f"tabler/{name}" in qrc_paths, f"not embedded in qrc: {name}"
    svg = ET.parse(dest).getroot()
    assert svg.tag.endswith("svg") and list(svg), f"invalid/empty SVG: {name}"
for rel, signature in (("resources/icons/vibetoon_icon.png", b"\x89PNG\r\n\x1a\n"),
                       ("resources/icons/vibetoon_icon.ico", b"\x00\x00\x01\x00")):
    data = (qt / rel).read_bytes()
    assert data.startswith(signature), f"invalid or missing application icon: {rel}"
    assert f"icons/{rel.split('/')[-1]}" in qrc_paths, f"icon is not embedded in qrc: {rel}"
for name in ("TABLER-LICENSE-MIT.txt", "CATPPUCCIN-LICENSE-MIT.txt"):
    license_file = qt / "licenses" / name
    assert license_file.is_file() and license_file.stat().st_size > 0, f"missing attribution: {license_file}"
assert (compose / "LICENSE").read_bytes() == (qt / "licenses/TABLER-LICENSE-MIT.txt").read_bytes()
assert (root / "compose/desktop/src/main/resources/assets/catppuccin/LICENSE").read_bytes() == (qt / "licenses/CATPPUCCIN-LICENSE-MIT.txt").read_bytes()
print(f"Validated {len(source_names)} Compose SVG icons, Qt qrc, app PNG/ICO, and licenses")
