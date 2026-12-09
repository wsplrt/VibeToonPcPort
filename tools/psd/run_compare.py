"""Capture binary UTF-8 stdout without shell-specific Windows encoding conversion."""
import subprocess
import sys
from pathlib import Path
if len(sys.argv) != 4:
    raise SystemExit("usage: run_compare.py psd_dump fixture reference")
result = subprocess.run([sys.argv[1], sys.argv[2]], stdout=subprocess.PIPE, check=True)
out = Path("out/psd-sdk-layers.json")
out.parent.mkdir(parents=True, exist_ok=True)
out.write_bytes(result.stdout)
subprocess.run([sys.executable, "tools/psd/compare.py", sys.argv[3], str(out)], check=True)
