"""Independent, pinned psd-tools metadata reference; never imports psd_sdk."""
import argparse
import hashlib
import importlib.metadata
import json
from pathlib import Path
from psd_tools import PSDImage
from psd_tools.constants import Tag, ChannelID

BLOB = "fdf3b67cc8f109d666574c9b6401ab86c5a81578"
BASE = "e867fff6bcaee70bb2a4154490edb2aa1a6537d2"

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("psd")
    parser.add_argument("output")
    args = parser.parse_args()
    data = Path(args.psd).read_bytes()
    sha = hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()
    if sha != BLOB:
        raise ValueError("unexpected test.psd Git blob")
    psd = PSDImage.open(args.psd)
    records = psd._record.layer_and_mask_information.layer_info.layer_records
    # PSD physical layer records include section-divider records omitted by the high-level tree.
    raw_index = {id(r): i for i, r in enumerate(records)}
    def group(items):
        result = []
        for layer in items:
            result.append({"record_index": raw_index[id(layer._record)], "name": layer.name.rstrip("\0"),
                "visible": layer.visible, "opacity": layer.opacity,
                "blend_mode": layer.blend_mode.value.decode("latin1") if layer.blend_mode is not None else None, "bbox": list(layer.bbox),
                "layers": group(layer) if layer.is_group() else []})
        return result
    physical = []
    for index, r in enumerate(records):
        unicode_name = r.tagged_blocks.get_data(Tag.UNICODE_LAYER_NAME)
        name = (unicode_name if unicode_name is not None else r.name).rstrip("\0")
        physical.append({"index": index, "name": name, "name_unicode": unicode_name is not None,
            "bbox": [r.left, r.top, r.right, r.bottom], "visible": r.flags.visible,
            "opacity": r.opacity, "blend_mode": r.blend_mode.value.decode("latin1"),
            "has_alpha": any(ch.id == ChannelID.TRANSPARENCY_MASK for ch in r.channel_info)})
    output = {"source": "app/src/main/assets/test/test.psd", "base_commit": BASE,
        "psd_size_bytes": len(data), "git_blob": sha, "canvas": list(psd.size),
        "layer_count": len(records), "reference_origin": "psd-tools " + importlib.metadata.version("psd-tools") + " (independent parser; not manual/Photoshop validated)",
        "record_order": "physical PSD layer-info order, includes group boundary records",
        "layers": group(psd), "records": physical}
    Path(args.output).write_text(json.dumps(output, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"psd-tools: {len(physical)} physical records; {len(list(psd.descendants()))} tree nodes")
if __name__ == "__main__": main()
