"""Contrast guard for the runtime accent palettes.

The static tokens in `values/colors.xml` / `values-night/colors.xml` are already covered by
`ui_resource_test.py`, but the six runtime palettes in `Palettte.kt` bypass that check: switching a
palette repaints nav icons, toggle labels and the destination label with colors that are **not**
resource tokens. v3.9.0/v3.9.1 shipped bright accents that measured 2.33–4.48:1 on the light
background and an `accent2` as low as 1.71:1, painted as *text* (WCAG AA needs 4.5:1).

This test parses the Kotlin source and enforces AA on the pair each theme actually uses:

  night theme  -> accent / accent2      against values-night bg (#0B0B0E)
  light theme  -> accentLight / accent2Light against values bg (#F5F5F7)

Source-level only: it cannot prove on-device rendering, but it cannot drift either.
"""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / 'app/src/main/res'
PALETTE = ROOT / 'app/src/main/java/com/mediahub/grabber/Palette.kt'

FIELDS = ('accent', 'accent2', 'accentLight', 'accent2Light')
AA_TEXT = 4.5


def luminance(color):
    rgb = [int(color[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    linear = [v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4 for v in rgb]
    return sum(c * w for c, w in zip(linear, (.2126, .7152, .0722)))


def contrast(a, b):
    high, low = sorted((luminance(a), luminance(b)), reverse=True)
    return (high + .05) / (low + .05)


def bg(folder):
    values = {e.attrib['name']: e.text for e in ET.parse(RES / folder / 'colors.xml').getroot()}
    return values['bg']


def palettes():
    """Parse `key = "…"` blocks out of Palette.kt into {key: {field: '#RRGGBB'}}."""
    source = PALETTE.read_text(encoding='utf-8')
    out = {}
    for match in re.finditer(r'key = "([a-z]+)"', source):
        window = source[match.start(): match.start() + 700]
        fields = {}
        for name in FIELDS:
            found = re.search(rf'\b{name} = 0x([0-9A-Fa-f]{{8}})\.toInt\(\)', window)
            if found:
                fields[name] = '#' + found.group(1)[2:]  # drop the alpha byte
        out[match.group(1)] = fields
    return out


class PaletteContrastTest(unittest.TestCase):
    def test_every_palette_defines_both_theme_pairs(self):
        parsed = palettes()
        self.assertEqual(6, len(parsed), f'expected 6 palettes, parsed {sorted(parsed)}')
        for key, fields in parsed.items():
            self.assertEqual(set(FIELDS), set(fields),
                             f'{key} is missing {set(FIELDS) - set(fields)}')

    def test_light_pair_meets_aa_on_the_light_background(self):
        background = bg('values')
        for key, fields in palettes().items():
            for field in ('accentLight', 'accent2Light'):
                ratio = contrast(fields[field], background)
                self.assertGreaterEqual(ratio, AA_TEXT,
                                        f'{key}.{field} {fields[field]} on {background} = {ratio:.2f}:1')

    def test_dark_pair_meets_aa_on_the_dark_background(self):
        background = bg('values-night')
        for key, fields in palettes().items():
            for field in ('accent', 'accent2'):
                ratio = contrast(fields[field], background)
                self.assertGreaterEqual(ratio, AA_TEXT,
                                        f'{key}.{field} {fields[field]} on {background} = {ratio:.2f}:1')

    def test_app_colors_resolves_the_pair_by_night_mode(self):
        source = (ROOT / 'app/src/main/java/com/mediahub/grabber/AppColors.kt').read_text(encoding='utf-8')
        self.assertIn('accentFor(night)', source, 'AppColors must resolve accent by night mode')
        self.assertIn('accent2For(night)', source, 'AppColors must resolve accent2 by night mode')

    def test_listener_can_be_unregistered(self):
        source = (ROOT / 'app/src/main/java/com/mediahub/grabber/AppColors.kt').read_text(encoding='utf-8')
        self.assertIn('fun unregister(', source)
        main = (ROOT / 'app/src/main/java/com/mediahub/grabber/MainActivity.kt').read_text(encoding='utf-8')
        self.assertIn('AppColors.unregister(', main,
                      'MainActivity must unregister its palette listener in onDestroy')


if __name__ == '__main__':
    unittest.main()
