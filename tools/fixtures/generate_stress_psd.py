"""Generate test-only PSD; requires psd-tools==1.10.13 and Pillow==11.3.0.
Synthetic data is a parser test fixture, not a UI asset.
"""
import hashlib
import json
import zlib
from pathlib import Path
from PIL import Image
from psd_tools import PSDImage
from psd_tools.api.layers import Group, PixelLayer
from psd_tools.constants import BlendMode, Tag, Compression

OUT = Path('fixtures/psd/stress-60.psd')
REF = Path('fixtures/psd/stress-60.reference.json')

def utf16_units(value):
    raw = value.encode('utf-16-le')
    return ''.join(chr(int.from_bytes(raw[i:i+2], 'little')) for i in range(0, len(raw), 2))

def scalar_name(value):
    return value.encode('utf-16-le', 'surrogatepass').decode('utf-16-le')

def main():
    psd = PSDImage.new('RGB', (4800, 7000), color=0)
    outer = Group.new('Group', parent=psd)
    outer._record.tagged_blocks.set_data(Tag.UNICODE_LAYER_NAME, utf16_units('Группа 🎨'))
    inner = Group.new('Nested', parent=outer)
    inner._record.tagged_blocks.set_data(Tag.UNICODE_LAYER_NAME, utf16_units('Вложенная 📁'))
    for i in range(60):
        rgba = Image.new('RGBA', (16, 12))
        raw = bytes(v for y in range(12) for x in range(16) for v in ((i*3+x)%256, (y*17)%256, (x*9+y)%256, [0, 64, 128, 255][(x+y+i)%4]))
        rgba.frombytes(raw)
        layer = PixelLayer.frompil(rgba, psd_file=psd, layer_name=f'Layer {i:02d}', top=10+i*17, left=10+i*13)
        # frompil's PSD conversion may strip alpha: write the original RGBA alpha explicitly.
        layer._channels[0].set_data(rgba.getchannel('A').tobytes(), 16, 12, 8)
        layer._record.channel_info[0].length = len(layer._channels[0].data) + 2
        layer._record.tagged_blocks.set_data(Tag.UNICODE_LAYER_NAME, utf16_units(f'Слой {i:02d} 🎨'))
        if i == 0: layer.blend_mode = BlendMode.MULTIPLY
        (inner if i < 30 else outer).append(layer)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    # Compress blank merged image instead of storing ~96 MiB of raw zeroes.
    psd._record.image_data.compression = Compression.ZIP
    psd._record.image_data.data = zlib.compress(bytes(4800 * 7000 * 3), 9)
    psd.save(OUT)
    reread = PSDImage.open(OUT)
    all_layers = list(reread.descendants())
    pixels = [x for x in all_layers if x.kind == 'pixel']
    special = next(x for x in pixels if scalar_name(x.name) == 'Слой 00 🎨')
    im = special.topil(apply_icc=False).convert('RGBA')
    alpha = im.getchannel('A').getextrema()
    assert reread.size == (4800, 7000) and len(pixels) == 60 and alpha[0] == 0 and alpha[1] == 255
    assert any(0 < a < 255 for a in im.getchannel('A').getdata())
    assert special.blend_mode == BlendMode.MULTIPLY
    premultiplied = bytes(v for r,g,b,a in im.getdata() for v in ((r*a)//255,(g*a)//255,(b*a)//255,a))
    reference = {'generator':'psd-tools 1.10.13 / Pillow 11.3.0', 'size':list(reread.size), 'pixel_layers':len(pixels),
        'tree_nodes':len(all_layers), 'name':scalar_name(special.name), 'blend_mode':special.blend_mode.value.decode('ascii'),
        'bbox':list(special.bbox), 'alpha_extrema':list(alpha), 'partial_alpha':True,
        'rgba_premultiplied_sha256':hashlib.sha256(premultiplied).hexdigest(),
        'file_sha256':hashlib.sha256(OUT.read_bytes()).hexdigest()}
    layer_hashes = []
    for i in range(60):
        layer = next(x for x in pixels if scalar_name(x.name) == f'Слой {i:02d} 🎨')
        image = layer.topil(apply_icc=False).convert('RGBA')
        channels = image.getchannel('A').getdata()
        assert any(0 < a < 255 for a in channels)
        premul = bytes(v for r,g,b,a in image.getdata() for v in ((r*a)//255,(g*a)//255,(b*a)//255,a))
        layer_hashes.append(hashlib.sha256(premul).hexdigest())
    reference['layer_rgba_sha256'] = layer_hashes
    REF.write_text(json.dumps(reference,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(reference,ensure_ascii=True))
if __name__ == '__main__': main()
