"""Compare psd-tools fixture reference with the checked-in reference, then export hashes for Java.
PSD bytes can differ across platforms, so file_sha256 is deliberately excluded.
"""
import json
from pathlib import Path

expected = json.loads(Path('docs/windows/fixtures/stress-60.reference.json').read_text(encoding='utf-8'))
actual = json.loads(Path('fixtures/psd/stress-60.reference.json').read_text(encoding='utf-8'))
for key in expected:
    if key != 'file_sha256' and expected[key] != actual.get(key):
        raise SystemExit(f'Stress reference mismatch: {key}')
hashes = expected['layer_rgba_sha256']
if len(hashes) != 60:
    raise SystemExit('Expected 60 hashes')
Path('fixtures/psd/stress-60.hashes.txt').write_text('\n'.join(hashes) + '\n', encoding='ascii')
print('Independent stored reference matches generated fixture; 60 reference hashes exported')
