"""Fetch the original test PSD by pinned Git blob, without adding a large binary to Git."""
import hashlib
import os
from pathlib import Path
from urllib.request import Request, urlopen

blob = "fdf3b67cc8f109d666574c9b6401ab86c5a81578"
url = "https://api.github.com/repos/hochykvasik/VibeToon_app/git/blobs/" + blob
headers = {"Accept": "application/vnd.github.raw+json", "User-Agent": "VibeToon-fixture"}
if os.environ.get("GH_TOKEN"):
    headers["Authorization"] = "Bearer " + os.environ["GH_TOKEN"]
with urlopen(Request(url, headers=headers), timeout=120) as response:
    data = response.read()
actual = hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()
if actual != blob or len(data) != 22935956:
    raise SystemExit("Fixture integrity check failed")
path = Path("fixtures/psd/test.psd")
path.parent.mkdir(parents=True, exist_ok=True)
path.write_bytes(data)
print(f"Verified fixture {path}, {len(data)} bytes, git blob {blob}")
