"""Independent pixel check of experimental flat export for the generated fixture."""
import sys
from PIL import Image

with Image.open(sys.argv[1]) as image:
    image = image.convert('RGBA')
    assert image.size == (4, 4), image.size
    assert image.getpixel((0, 0)) == (127, 0, 128, 255), image.getpixel((0, 0))
    assert image.getpixel((1, 0)) == (255, 0, 0, 255), image.getpixel((1, 0))
print('Flat PNG pixels match independent fixture reference; not a full PSD compatibility test')
