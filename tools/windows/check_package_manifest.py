"""Verify the package's generated SHA-256 inventory against actual files."""
import hashlib
import os
import re
import stat
import sys
from pathlib import Path, PurePosixPath

# Bounds verifier inputs; they do not cap total process memory or filesystem races.
MAX_MANIFEST_BYTES = 16 * 1024 * 1024
MAX_ENTRIES = 100_000
MAX_PATH_CHARS = 4096

def is_link_or_reparse(path):
    info = path.lstat()
    return (stat.S_ISLNK(info.st_mode) or
            bool(getattr(info, 'st_file_attributes', 0) & getattr(stat, 'FILE_ATTRIBUTE_REPARSE_POINT', 0x400)) or
            getattr(os.path, 'isjunction', lambda _: False)(path))

def reserved_windows_name(part):
    # Windows recognizes trailing spaces before an extension and superscript 1/2/3.
    stem = part.split('.', 1)[0].rstrip(' ').upper()
    return stem in {'CON', 'PRN', 'AUX', 'NUL', 'CONIN$', 'CONOUT$'} or stem in {
        f'{prefix}{n}' for prefix in ('COM', 'LPT') for n in '123456789¹²³'
    }

# Do not silently follow a package-root link; parent paths and concurrent
# replacement still need trusted filesystem controls.
root_arg = Path(sys.argv[1]).absolute()
if is_link_or_reparse(root_arg):
    raise ValueError('Package root must not be a link or reparse point')
root = root_arg.resolve(strict=True)
manifest = root / 'SHA256SUMS.txt'
expected = {}
case_names = set()

if is_link_or_reparse(manifest):
    raise ValueError('Manifest must not be a link')
if not stat.S_ISREG(manifest.lstat().st_mode):
    raise ValueError('Manifest must be a regular file')
# Bound the actual read, not just a racy lstat size check. CRLF and LF are accepted;
# byte hashes of the packaged payloads are unaffected by line ending conversion.
with manifest.open('rb') as stream:
    manifest_bytes = stream.read(MAX_MANIFEST_BYTES + 1)
if len(manifest_bytes) > MAX_MANIFEST_BYTES:
    raise ValueError('Manifest exceeds byte limit')
for line_number, line in enumerate(manifest_bytes.decode('utf-8').splitlines(), 1):
    if line_number > MAX_ENTRIES:
        raise ValueError('Manifest entry limit exceeded')
    match = re.fullmatch(r'([0-9a-f]{64})  (.+)', line)
    if not match:
        raise ValueError(f'Invalid manifest line: {line!r}')
    digest, name = match.groups()
    path = PurePosixPath(name)
    # Do not let a non-canonical name alias a different entry on Windows or POSIX.
    parts = name.split('/')
    folded = name.casefold()
    if (len(name) > MAX_PATH_CHARS or path.is_absolute() or any(part in ('', '.', '..') or any(ch in '<>:"|?*' for ch in part) or
            part.endswith((' ', '.')) or reserved_windows_name(part) or
            any(ord(ch) < 32 or ord(ch) == 127 for ch in part) for part in parts)
            or '\\' in name or folded == 'sha256sums.txt' or folded in case_names):
        raise ValueError(f'Unsafe or duplicate manifest path: {name!r}')
    expected[name] = digest
    case_names.add(folded)
if not expected:
    raise ValueError('Package inventory is empty')

# Refuse links and Windows reparse points reported by lstat. This is not a
# race-proof verifier for attacker-controlled directories or all filesystem APIs.
def walk_error(error):
    raise error

actual = set()
for directory, dirs, files in os.walk(root, followlinks=False, onerror=walk_error):
    for name in dirs + files:
        item = Path(directory) / name
        if is_link_or_reparse(item):
            raise ValueError(f'Package contains a link or reparse point: {item.relative_to(root)}')
    for name in files:
        item = Path(directory) / name
        if not stat.S_ISREG(item.lstat().st_mode):
            raise ValueError(f'Package contains a non-regular file: {item.relative_to(root)}')
        if item != manifest:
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
