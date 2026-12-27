#!/usr/bin/env python3
"""Render the Play phone screenshots and the website's phone screens from the captures in raw/.

    python3 design/play-store/render.py            # everything
    python3 design/play-store/render.py --lang cs  # one language

1. Captures that need it are edited into build/store/edited/ (git-ignored). The night-sky ones need
   nothing: they are taken under a saved place, whose name the top bar shows, with the debug
   build's screenshot mode on (no compass chip). The old Sun AR capture still carries the position
   where it was taken and a compass banner: the coordinates are erased (phone-screenshot.html
   writes a public place in their stead) and the banner is cut out, until it is taken again the
   same way. The forecast captures lose the status bar.
2. Headless Chrome renders phone-screenshot.html: ?i=&lang= for the store listing (1080 x 1920,
   into metadata/android/<locale>/images/phoneScreenshots/), ?screen=1 for the bare edited screen
   (1080 x 2340), saved as site/assets/img/<name>-<lang>-<width>.webp in every width of
   SITE_WIDTHS; the website draws its own frame around it in CSS.

Needs Pillow and Google Chrome (or Chromium); the page loads its fonts from Google Fonts.
"""
import argparse
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from PIL import Image

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
EDITED = REPO / 'build' / 'store' / 'edited'
LOCALES = {'cs': 'cs-CZ', 'en': 'en-US', 'sk': 'sk', 'pl': 'pl-PL', 'de': 'de-DE'}

# Index into SHOTS of phone-screenshot.html -> listing file name and website image name.
OUTPUTS = [
    (0, '01-night-sky', 'night-sky'),
    (3, '02-time-lapse', 'time-lapse'),
    (2, '03-sun-path', 'sun-path'),
    (6, '04-forecast', 'forecast'),
    (1, '05-horizon-peaks', 'horizon-peaks'),
    (4, '06-ramping', 'ramping'),
    (5, '07-setup', 'setup'),
]

# The phones on the website have a screen 300 or 240 CSS px wide (style.css, .phone): these are those
# two at 1x and 2x, so the browser shows an image pixel for pixel, and the full size for denser phone
# displays. With 540 as the smallest, an ordinary monitor had the browser shrink it to an odd 286 px,
# and the small text in the captures came out jagged. All are multiples of 6, for whole heights at 6:13.
SITE_WIDTHS = (1080, 600, 480, 300, 240)

STATUS_BAR = 120  # rows of the status bar at the top of a forecast capture
SUN_AR = REPO / 'docs' / 'screenshots' / '09_sun_ar_trajectory.png'
SUN_AR_CUT = (258, 342)
TAIL = 70  # rows at the bottom, under the last control, stretched to keep the capture's height
SEAM = 36  # rows over which the sky below the cut fades in


def coordinates_box(im):
    """Bounds of the white text on the top bar's first line (right of the green GPS dot)."""
    xs, ys = [], []
    for y in range(105, 156):
        for x in range(360, 760):
            r, g, b = im.getpixel((x, y))
            if r > 120 and g > 120 and b > 120:
                xs.append(x)
                ys.append(y)
    if not xs:
        sys.exit('no coordinates found on the top bar: did the capture change?')
    return min(xs) - 4, min(ys) - 4, max(xs) + 4, min(max(ys) + 4, 157)


def erase(im, box):
    """Paint the box over with the bar's colour, row by row, taken just left of it."""
    x0, y0, x1, y1 = box
    for y in range(y0, y1 + 1):
        ref = [im.getpixel((x, y)) for x in range(x0 - 40, x0 - 30)]
        c = tuple(sum(p[i] for p in ref) // len(ref) for i in range(3))
        for x in range(x0, x1 + 1):
            im.putpixel((x, y), c)


def cut(im, top, bottom):
    """Take rows top..bottom out. The picture below moves up and the plain strip at the bottom is
    stretched to keep the height. Covering the banner with a copied band of sky duplicated the
    figure drawn below it; a cut only puts a small jog into the grid lines, softened by fading the
    moved sky in from a mirror of the rows above the cut."""
    h = bottom - top
    out = Image.new('RGB', im.size)
    out.paste(im.crop((0, 0, im.width, top)), (0, 0))
    out.paste(im.crop((0, bottom, im.width, im.height)), (0, top))
    strip = im.crop((0, im.height - TAIL, im.width, im.height)).resize((im.width, TAIL + h), Image.BICUBIC)
    out.paste(strip, (0, im.height - TAIL - h))
    for j in range(SEAM):
        w = (j + 1) / (SEAM + 1)
        for x in range(im.width):
            a = im.getpixel((x, top - 1 - j))
            b = out.getpixel((x, top + j))
            out.putpixel((x, top + j), tuple(round(a[i] * (1 - w) + b[i] * w) for i in range(3)))
    return out


def edit(src, dst, banner):
    im = Image.open(src).convert('RGB')
    erase(im, coordinates_box(im))
    im = cut(im, *banner)
    dst.parent.mkdir(parents=True, exist_ok=True)
    im.save(dst)


def chrome():
    for name in ('google-chrome', 'google-chrome-stable', 'chromium', 'chromium-browser'):
        path = shutil.which(name)
        if path:
            return path
    sys.exit('Google Chrome or Chromium is needed to render the page')


def render(browser, query, size, out):
    subprocess.run(
        [browser, '--headless=new', '--hide-scrollbars', '--force-device-scale-factor=1',
         '--virtual-time-budget=8000', f'--window-size={size[0]},{size[1]}', f'--screenshot={out}',
         (HERE / 'phone-screenshot.html').as_uri() + '?' + query],
        check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    im = Image.open(out)
    if im.size != size:
        sys.exit(f'{out}: rendered {im.size}, expected {size}')
    return im.convert('RGB')  # Play takes 24-bit PNG, no alpha


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--lang', choices=sorted(LOCALES), action='append')
    langs = parser.parse_args().lang or list(LOCALES)

    edit(SUN_AR, EDITED / 'sun-ar.png', SUN_AR_CUT)
    for lang in langs:
        im = Image.open(HERE / 'raw' / lang / 'forecast.png').convert('RGB')
        (EDITED / lang).mkdir(parents=True, exist_ok=True)
        im.crop((0, STATUS_BAR, im.width, im.height)).save(EDITED / lang / 'forecast.png')

    browser = chrome()
    with tempfile.TemporaryDirectory() as tmp:
        shot = Path(tmp) / 'shot.png'
        for lang in langs:
            listing = REPO / 'metadata' / 'android' / LOCALES[lang] / 'images' / 'phoneScreenshots'
            for i, store_name, site_name in OUTPUTS:
                render(browser, f'i={i}&lang={lang}', (1080, 1920), shot).save(listing / f'{store_name}.png', optimize=True)
                screen = render(browser, f'i={i}&lang={lang}&screen=1', (1080, 2340), shot)
                for width in SITE_WIDTHS:
                    img = screen if width == 1080 else screen.resize((width, width * 13 // 6), Image.LANCZOS)
                    img.save(REPO / 'site' / 'assets' / 'img' / f'{site_name}-{lang}-{width}.webp',
                             quality=82 if width == 1080 else 92, method=6)
                print(f'{lang} {store_name}')


if __name__ == '__main__':
    main()
