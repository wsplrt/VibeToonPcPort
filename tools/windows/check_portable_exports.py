"""CI structural smoke for one-frame CLI outputs; not an external player test."""
import io
import struct
import sys
import zipfile
from pathlib import Path
from PIL import Image, ImageChops

root = Path(sys.argv[1])
with Image.open(root / 'layer.png') as image:
    png = image.convert('RGBA')
    png.load()
assert png.width > 0 and png.height > 0

with zipfile.ZipFile(root / 'layer.zip') as archive:
    assert archive.namelist() == ['frame-000000.png']
    with archive.open('frame-000000.png') as stream, Image.open(stream) as image:
        zipped = image.convert('RGBA')
        assert zipped.size == png.size
        assert png.tobytes() == zipped.tobytes()

with Image.open(root / 'layer.gif') as gif:
    assert gif.n_frames == 1 and gif.size == png.size
    assert gif.info.get('duration') == 100
    gif_rgba = gif.convert('RGBA')
    for original, decoded in zip(png.getdata(), gif_rgba.getdata()):
        r, g, b, alpha = original
        if alpha < 128:
            assert decoded[3] == 0
        else:
            expected = tuple(((c * 5 + 127) // 255) * 51 for c in (r, g, b))
            assert decoded == (*expected, 255), (original, decoded, expected)

mov = (root / 'layer.mov').read_bytes()
boxes = {}
pos = 0
while pos < len(mov):
    assert pos + 8 <= len(mov)
    size, kind = struct.unpack_from('>I4s', mov, pos)
    header = 8
    if size == 1:
        assert pos + 16 <= len(mov)
        size = struct.unpack_from('>Q', mov, pos + 8)[0]
        header = 16
    elif size == 0:
        size = len(mov) - pos
    assert size >= header and pos + size <= len(mov)
    assert kind not in boxes
    boxes[kind] = mov[pos + header:pos + size]
    pos += size
assert boxes[b'ftyp'][:4] == b'qt  ' and b'moov' in boxes and b'mdat' in boxes
# This verifies the embedded PNG payload, not MOV sample tables or player support.
with Image.open(io.BytesIO(boxes[b'mdat'])) as sample:
    sample = sample.convert('RGB')
    assert sample.size == png.size
    matte = Image.alpha_composite(Image.new('RGBA', png.size, (0, 0, 0, 255)), png).convert('RGB')
    for extrema in ImageChops.difference(matte, sample).getextrema():
        assert extrema[1] <= 1, extrema
print('Independent portable PNG/ZIP/GIF and MOV PNG-payload structural checks passed; no external player verification')
