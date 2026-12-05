"""Verify the package's generated SHA-256 inventory against actual files."""
import hashlib
import os
import re
import sys
from pathlib import Path, PurePosixPath

root = Path(sys.argv[1]).resolve(strict=True)
manifest = root / 'SHA256SUMS.txt'
expected = {}
if manifest.is_symlink() or getattr(os.path, 'isjunction', lambda _: False)(manifest):
    raise ValueError('Manifest must not be a link')
for line in manifest.read_text(encoding='utf-8').splitlines():
    match = re.fullmatch(r'([0-9a-f]{64})  (.+)', line)
    if not match:
        raise ValueError(f'Invalid manifest line: {line!r}')
    digest, name = match.groups()
    path = PurePosixPath(name)
    # Do not let a non-canonical name alias a different entry on Windows or POSIX.
    parts = name.split('/')
    if (path.is_absolute() or any(part in ('', '.', '..') or ':' in part or
            part.endswith((' ', '.')) or any(ord(ch) < 32 or ord(ch) == 127 for ch in part) for part in parts)
            or '\\' in name or name == 'SHA256SUMS.txt' or name in expected):
        raise ValueError(f'Unsafe or duplicate manifest path: {name!r}')
    expected[name] = digest
# Refuse symbolic links and, where Python supports it, Windows junctions. This is
# not a race-proof verifier for attacker-controlled directories or all reparse tags.
actual = set()
for directory, dirs, files in os.walk(root, followlinks=False):
    for name in dirs + files:
        item = Path(directory) / name
        if item.is_symlink() or getattr(os.path, 'isjunction', lambda _: False)(item):
            raise ValueError(f'Package contains a link: {item.relative_to(root)}')
    for name in files:
        item = Path(directory) / name
        if item != manifest and item.is_file():
            actual.add(item.relative_to(root).as_posix())
if actual != set(expected):
    raise ValueError(f'Package inventory mismatch: missing={sorted(set(expected) - actual)}, extra={sorted(actual - set(expected))}')
for name, digest in expected.items():
    with (root / name).open('rb') as stream:
        h = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    if h.hexdigest() != digest:
        raise ValueError(f'SHA-256 mismatch: {name}')
print(f'Package SHA-256 inventory verified: {len(expected)} files')
