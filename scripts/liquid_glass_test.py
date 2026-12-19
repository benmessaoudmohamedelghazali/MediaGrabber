"""Static guard for the Liquid Glass backdrop-blur contract.

RenderEffect blurs a view *and its whole subtree*, so applying it to a surface that
hosts text, icons or an EditText smears that content. v3.9.0 shipped that mistake on
Home (fixed in v3.9.1 / PR #14) and it was still present on the Settings search
field, the Pick tabs and poster card, and the Gallery nav capsule.

These checks are source-level only: they cannot prove visual quality on a device.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'app/src/main/java/com/mediahub/grabber'

# Binding/member names that carry user-visible text or icons and must never be
# passed to applyBackdropBlur.
TEXT_BEARING = re.compile(
    r'(tab|nav|btn|row|chip|search|title|label|hint|badge|meta|summary|pill|button)',
    re.IGNORECASE,
)
CALL = re.compile(r'applyBackdropBlur\s*\(\s*b\.([A-Za-z0-9_]+)')

# Decorative layers allowed to receive the GPU blur.
ALLOWED = {'auroraBackdrop'}


class BackdropBlurTest(unittest.TestCase):
    def test_no_text_bearing_view_receives_the_blur(self):
        offenders = []
        for source in sorted(SRC.rglob('*.kt')):
            for name in CALL.findall(source.read_text(encoding='utf-8')):
                if name in ALLOWED:
                    continue
                if TEXT_BEARING.search(name):
                    offenders.append(f'{source.relative_to(ROOT)}: b.{name}')
        self.assertEqual([], offenders,
                         'applyBackdropBlur would smear text/icons on: ' + ', '.join(offenders))

    def test_blur_is_guarded_at_runtime(self):
        glass = (SRC / 'ui/LiquidGlass.kt').read_text(encoding='utf-8')
        self.assertIn('hostsTextualContent', glass,
                      'applyBackdropBlur must refuse text-bearing subtrees at runtime')
        guard = glass.split('fun applyBackdropBlur', 1)[1]
        self.assertLess(guard.index('hostsTextualContent(view)'), guard.index('setRenderEffect'),
                        'the text guard must run before the RenderEffect is attached')

    def test_home_backdrop_is_optional_webview_or_native(self):
        # The app now supports a WebView hybrid UI (WebHomeActivity) where the
        # decorative backdrop is rendered in HTML/CSS. Native MainActivity may
        # or may not keep the blur depending on the active launcher.
        home = (SRC / 'MainActivity.kt').read_text(encoding='utf-8')
        web = SRC / 'WebHomeActivity.kt'
        has_blur = 'applyBackdropBlur(b.auroraBackdrop' in home
        has_webview = web.exists()
        self.assertTrue(has_blur or has_webview,
                        'Home must have either native backdrop blur or WebView hybrid UI')

    def test_backdrop_layer_is_not_a_text_container(self):
        layout = (ROOT / 'app/src/main/res/layout/activity_main.xml').read_text(encoding='utf-8')
        block = layout.split('@+id/auroraBackdrop', 1)[0].rsplit('<', 1)[1]
        self.assertTrue(block.strip().startswith('View'),
                        'auroraBackdrop must stay a plain <View>, not a TextView/ViewGroup')


if __name__ == '__main__':
    unittest.main()
