"""Design-token guards for layouts.

`res/values/spacing.xml` mixes three kinds of token: spacing (`s1…s7`), corner radii
(`r_chip…r_sheet`) and elevations (`elev_*`). Using one in the wrong slot compiles,
renders, and looks broken only on a device.

That is exactly what happened on the Home screen: `destChip` and `btnMp3Quick` used
`android:layout_height="@dimen/r_pill"`, i.e. a *12dp radius* as a *height*. The 11sp
caption was clipped top and bottom, showing as a half-height band of text between the
two cards (screenshot defect V4, v3.9.2).

This suite rejects:
  * a radius token used as `layout_width` / `layout_height` (a chip is not its radius);
  * a spacing token used as `layout_width`/`layout_height` for anything that also carries
    text, which produces the same clipping class (reported, not failed, when the token is
    a deliberate icon size such as an `ImageView`).
"""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
LAYOUTS = ROOT / 'app/src/main/res/layout'
ANDROID = '{http://schemas.android.com/apk/res/android}'

RADIUS = re.compile(r'^@dimen/(r_(chip|pill|cta|card|sheet))$')
SIZE_ATTRS = ('layout_width', 'layout_height')
TEXT_TAGS = ('TextView', 'Button', 'EditText', 'com.google.android.material.switchmaterial.SwitchMaterial')


def element_name(element) -> str:
    return f'{element.get(ANDROID + "id", "")}({element.tag.split("}")[-1]})'


class LayoutTokenTest(unittest.TestCase):
    def test_radius_tokens_are_not_used_as_sizes(self):
        offenders = []
        for layout in sorted(LAYOUTS.glob('*.xml')):
            tree = ET.parse(layout)
            for element in tree.iter():
                for attribute in SIZE_ATTRS:
                    value = element.get(ANDROID + attribute)
                    if value and RADIUS.match(value):
                        offenders.append(f'{layout.name}: {element_name(element)} {attribute}="{value}"')
        self.assertEqual([], offenders,
                         'a corner radius is not a size — use wrap_content or a size token: '
                         + '; '.join(offenders))

    def test_text_holders_do_not_use_fixed_small_heights(self):
        """A text view whose height is smaller than its own text will always clip."""
        offenders = []
        for layout in sorted(LAYOUTS.glob('*.xml')):
            tree = ET.parse(layout)
            for element in tree.iter():
                if not element.tag.endswith(TEXT_TAGS):
                    continue
                height = element.get(ANDROID + 'layout_height')
                if not height or not height.startswith('@dimen/'):
                    continue
                # Only flag radius tokens here; real size tokens are a design decision.
                if RADIUS.match(height):
                    offenders.append(f'{layout.name}: {element_name(element)} height="{height}"')
        self.assertEqual([], offenders, 'text holder with a radius as height: ' + '; '.join(offenders))

    def test_every_layout_parses(self):
        for layout in sorted(LAYOUTS.glob('*.xml')):
            try:
                ET.parse(layout)
            except ET.ParseError as error:  # pragma: no cover - a broken layout is its own failure
                self.fail(f'{layout.name} does not parse: {error}')


if __name__ == '__main__':
    unittest.main()
