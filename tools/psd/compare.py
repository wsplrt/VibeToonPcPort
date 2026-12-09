"""Compare physical PSD records by index; missing SDK fields remain unverified."""
import argparse
import json
import sys
import unicodedata
from pathlib import Path

def main():
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="backslashreplace")
    p = argparse.ArgumentParser(); p.add_argument("reference"); p.add_argument("got"); p.add_argument("--output")
    args = p.parse_args()
    ref = json.loads(Path(args.reference).read_text(encoding="utf-8"))
    got = json.loads(Path(args.got).read_text(encoding="utf-8"))
    expected = {row["index"]: row for row in ref["records"]}
    observed = {row["index"]: row for row in got["layers"]}
    if len(expected) != len(ref["records"]) or len(observed) != len(got["layers"]): raise ValueError("duplicate index")
    if len(expected) != ref["layer_count"] or len(observed) != got["layer_count"]: raise ValueError("layer_count mismatch")
    diffs = []
    for idx in sorted(expected.keys() | observed.keys()):
        if idx not in expected or idx not in observed:
            diffs.append((idx, "record", expected.get(idx), observed.get(idx))); continue
        for field in ("name", "bbox", "visible", "opacity", "blend_mode", "has_alpha"):
            a, b = expected[idx][field], observed[idx][field]
            if field == "name": a, b = unicodedata.normalize("NFC", a), unicodedata.normalize("NFC", b)
            if a != b: diffs.append((idx, field, a, b))
    lines = ["| Индекс | Поле | psd-tools | psd_sdk |", "|---:|---|---|---|"]
    def cell(v): return str(v).replace("|", "\\|").replace("\n", "\\n")
    for idx, field, a, b in diffs: lines.append(f"| {idx} | {field} | {cell(a)} | {cell(b)} |")
    if not diffs: lines.append("| — | Нет расхождений проверенных полей | — | — |")
    text = "\n".join(lines) + "\n"
    if args.output: Path(args.output).write_text(text, encoding="utf-8")
    else: print(text)
    print(f"ref={len(expected)} sdk={len(observed)} differing_fields={len(diffs)} differing_records={len(set(x[0] for x in diffs))}")
    if ref["canvas"] != got["canvas"]: raise SystemExit("canvas mismatch")
    if diffs: raise SystemExit(1)
if __name__ == "__main__": main()
