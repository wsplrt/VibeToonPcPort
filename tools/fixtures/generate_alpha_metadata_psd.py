"""Generate a tiny independent PSD with absent, opaque and partial alpha channels.

Test fixture only, never a UI asset. Reference metadata comes from psd-tools,
not the native reader. Requires psd-tools==1.10.13 and Pillow==11.3.0.
"""
import json
from pathlib import Path
from PIL import Image
from psd_tools import PSDImage
from psd_tools.api.layers import PixelLayer
from psd_tools.constants import ChannelID, Tag

output = Path('fixtures/psd/alpha-metadata.psd')
reference = Path('out/alpha-metadata-reference.json')
psd = PSDImage.new('RGB', (4, 4), color=0)
for name, alpha in [('no-alpha', None), ('opaque-alpha', 255), ('partial-alpha', 64)]:
    image = Image.new('RGBA', (4, 4), (200, 100, 50, 255 if alpha is None else alpha))
    layer = PixelLayer.frompil(image, psd_file=psd, layer_name=name)
    ids = [entry.id for entry in layer._record.channel_info]
    assert ids.count(ChannelID.TRANSPARENCY_MASK) == 1
    idx = ids.index(ChannelID.TRANSPARENCY_MASK)
    if alpha is None:
        del layer._record.channel_info[idx]
        del layer._channels[idx]
    else:
        layer._channels[idx].set_data(image.getchannel('A').tobytes(), 4, 4, 8)
        layer._record.channel_info[idx].length = len(layer._channels[idx].data) + 2
    psd.append(layer)
output.parent.mkdir(parents=True, exist_ok=True)
reference.parent.mkdir(parents=True, exist_ok=True)
psd.save(output)
reread = PSDImage.open(output)
records = reread._record.layer_and_mask_information.layer_info.layer_records
rows = []
for index, record in enumerate(records):
    name = record.tagged_blocks.get_data(Tag.UNICODE_LAYER_NAME) or record.name
    rows.append({'index': index, 'name': name.rstrip('\0'),
                 'bbox': [record.left, record.top, record.right, record.bottom],
                 'visible': record.flags.visible, 'opacity': record.opacity,
                 'blend_mode': record.blend_mode.value.decode('latin1'),
                 'has_alpha': any(c.id == ChannelID.TRANSPARENCY_MASK for c in record.channel_info)})
by_name = {row['name']: row['has_alpha'] for row in rows}
assert by_name == {'no-alpha': False, 'opaque-alpha': True, 'partial-alpha': True}, by_name
reference.write_text(json.dumps({'canvas': list(reread.size), 'layer_count': len(rows), 'records': rows}, indent=2) + '\n', encoding='utf-8')
print('Generated PSD transparency-channel metadata fixtures:', by_name)
