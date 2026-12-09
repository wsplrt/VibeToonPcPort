"""Generate an independent tiny flat PSD for experimental compositing integration tests.

Test-only synthetic pixels, not a UI asset. Requires psd-tools==1.10.13 and Pillow==11.3.0.
Physical record order and reference pixels are checked independently of the native reader.
"""
from pathlib import Path
from PIL import Image
from psd_tools import PSDImage
from psd_tools.api.layers import PixelLayer

psd = PSDImage.new('RGB', (4, 4), color=0)
red = PixelLayer.frompil(Image.new('RGBA', (4, 4), (255, 0, 0, 255)), psd_file=psd, layer_name='bottom')
blue_image = Image.new('RGBA', (4, 4))
blue_image.putdata([(0, 0, 255, 128) if x == 0 else (0, 0, 0, 0) for y in range(4) for x in range(4)])
blue = PixelLayer.frompil(blue_image, psd_file=psd, layer_name='top')
# frompil can drop alpha: write it explicitly, matching the independent fixture policy.
blue._channels[0].set_data(blue_image.getchannel('A').tobytes(), 4, 4, 8)
blue._record.channel_info[0].length = len(blue._channels[0].data) + 2
psd.append(red)
psd.append(blue)
path = Path('fixtures/psd/flat-composite.psd')
path.parent.mkdir(parents=True, exist_ok=True)
psd.save(path)
reread = PSDImage.open(path)
assert [l.name for l in reread] == ['bottom', 'top']
assert reread[1].topil().getpixel((0, 0))[3] == 128
assert [r.name for r in reread._record.layer_and_mask_information.layer_info.layer_records] == ['bottom', 'top']
assert Image.alpha_composite(Image.new('RGBA', (1, 1), (255, 0, 0, 255)), Image.new('RGBA', (1, 1), (0, 0, 255, 128))).getpixel((0, 0)) == (127, 0, 128, 255)
print('Flat fixture: two distinct overlapping layers, bottom-to-top record order, reference pixel (127, 0, 128, 255)')
