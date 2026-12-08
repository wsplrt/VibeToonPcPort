#!/usr/bin/env python3
"""Rewrite Krita's AppStream metadata for VibeToon.

Done structurally (ElementTree), not with regexes: sed-range deletions happily ate the
closing </component> tag during development, which silently produced invalid XML.

What it does:
  * id / launchable / provides → org.vibetoon.vibetoon(.desktop);
  * name, summary, description, developer_name → VibeToon + real fork authors;
  * homepage & bugtracker → this repository, donation link dropped;
  * removes everything that describes Krita and not VibeToon: screenshots (they show
    Krita's UI), translated duplicates (xml:lang), project_group KDE, custom store links,
    update_contact (no VibeToon maintainer address exists yet — left for the maintainers);
  * keeps docs.krita.org faq/help links: upstream documentation still describes the code.

Usage: rewrite_appdata.py <path-to-appdata.xml>
"""
from __future__ import annotations

import sys
import xml.etree.ElementTree as ET

REPO = "https://github.com/wsplrt/VibeToonPcPort"
AUTHORS = "Vladimir Meshcheryakov (wsplrt), Kvas"


def drop(parent: ET.Element, child: ET.Element) -> None:
    parent.remove(child)


def rewrite(path: str) -> None:
    tree = ET.parse(path)
    root = tree.getroot()

    for tag in ("screenshots", "project_group", "custom", "update_contact", "bundle", "releases"):
        for el in root.findall(tag):
            drop(root, el)

    # ElementTree хранит xml:lang как "{http://www.w3.org/XML/1998/namespace}lang"
    def is_translation(el: ET.Element) -> bool:
        return any(k == "lang" or k.endswith("}lang") for k in el.attrib)

    for el in root.iter():
        if is_translation(el):
            el.set("_drop", "1")
    for parent in list(root.iter()):
        for child in list(parent):
            if child.get("_drop") == "1":
                drop(parent, child)

    def set_text(tag: str, value: str) -> None:
        el = root.find(tag)
        if el is not None:
            el.text = value

    set_text("id", "org.vibetoon.vibetoon")
    set_text("name", "VibeToon")
    set_text("summary", "Digital Painting and 2D Animation")
    set_text("developer_name", AUTHORS)

    # AppStream 1.0 (master) uses <developer id><name>, 5.2.x uses <developer_name>
    developer = root.find("developer")
    if developer is not None:
        developer.set("id", "org.vibetoon")
        dev_name = developer.find("name")
        if dev_name is not None:
            dev_name.text = AUTHORS

    for el in root.findall("launchable"):
        el.text = "org.vibetoon.vibetoon.desktop"

    provides = root.find("provides")
    if provides is not None:
        for el in provides.findall("id"):
            el.text = "org.vibetoon.vibetoon.desktop"
        for el in provides.findall("binary"):
            el.text = "VibeToon"

    for el in list(root.findall("url")):
        kind = el.get("type")
        if kind == "homepage":
            el.text = REPO
        elif kind == "bugtracker":
            el.text = f"{REPO}/issues"
        elif kind == "donation":
            drop(root, el)

    # текст: бренд Krita → VibeToon, но не внутри <url> (docs.krita.org — документация апстрима)
    for el in root.iter():
        if el.tag == "url":
            continue
        if el.text and "Krita" in el.text:
            el.text = el.text.replace("Krita", "VibeToon")
        if el.tail and "Krita" in el.tail:
            el.tail = el.tail.replace("Krita", "VibeToon")

    ET.indent(tree, space="  ")
    tree.write(path, encoding="utf-8", xml_declaration=True)


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    rewrite(sys.argv[1])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
