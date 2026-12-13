"""Static theme/resource checks, not a replacement for on-device visual acceptance."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / 'app/src/main/res'
A = '{http://schemas.android.com/apk/res/android}'

def colors(folder):
    return {e.attrib['name']: e.text for e in ET.parse(RES / folder / 'colors.xml').getroot()}

def luminance(color):
    rgb = [int(color[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    linear = [v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4 for v in rgb]
    return sum(c * w for c, w in zip(linear, (.2126, .7152, .0722)))

def contrast(a, b):
    high, low = sorted((luminance(a), luminance(b)), reverse=True)
    return (high + .05) / (low + .05)

class ThemeResourcesTest(unittest.TestCase):
    def test_palettes_are_complete_and_normal_text_meets_aa(self):
        light, dark = colors('values'), colors('values-night')
        self.assertEqual(set(light), set(dark))
        for palette in (light, dark):
            for foreground in ('text', 'muted', 'accent', 'accent2'):
                for background in ('bg', 'surface'):
                    self.assertGreaterEqual(contrast(palette[foreground], palette[background]), 4.5,
                                            (foreground, background, palette))
            self.assertGreaterEqual(contrast(palette['cta_text'], palette['accent_deep']), 4.5)

    def test_theme_is_daynight_and_activities_can_recreate(self):
        style = ET.parse(RES / 'values/themes.xml').find('style')
        self.assertEqual(style.attrib['parent'], 'Theme.Material3.DayNight.NoActionBar')
        manifest = ET.parse(ROOT / 'app/src/main/AndroidManifest.xml')
        for activity in manifest.findall('./application/activity'):
            if activity.attrib[A + 'name'] != '.ui.PlayerActivity':
                self.assertNotIn('uiMode', activity.attrib.get(A + 'configChanges', ''))

    def test_theme_and_transfer_controls_have_all_three_translations(self):
        expected = {e.attrib['name'] for e in ET.parse(RES / 'values/redesign.xml').getroot()}
        for folder in ('values-fr', 'values-ar'):
            self.assertEqual(expected, {e.attrib['name'] for e in ET.parse(RES / folder / 'redesign.xml').getroot()})
        layout = ET.parse(RES / 'layout/activity_settings.xml')
        ids = {e.attrib.get(A + 'id') for e in layout.iter()}
        self.assertTrue({'@+id/rowTheme', '@+id/themeValue', '@+id/rowTransferInfo'} <= ids)

    def test_adaptive_and_monochrome_icons_are_packaged(self):
        for folder in ('mipmap-anydpi-v26', 'mipmap-anydpi-v33'):
            for name in ('ic_launcher', 'ic_launcher_round'):
                icon = ET.parse(RES / folder / (name + '.xml')).getroot()
                self.assertIsNotNone(icon.find('foreground'))
                if folder.endswith('v33'):
                    self.assertEqual(icon.find('monochrome').attrib[A + 'drawable'], '@drawable/ic_launcher_mono')

    def test_nav_indicators_do_not_expand_their_wrap_content_containers(self):
        layout = ET.parse(RES / 'layout/activity_main.xml')
        main_indicator = next(e for e in layout.iter() if e.attrib.get(A + 'id') == '@+id/navIndicator')
        self.assertEqual(main_indicator.attrib[A + 'layout_height'], '0dp')

        main_activity = (ROOT / 'app/src/main/java/com/mediahub/grabber/MainActivity.kt').read_text(encoding='utf-8')
        self.assertIn('nav.height - nav.paddingTop - nav.paddingBottom', main_activity)
        self.assertNotIn('tabWidth, android.view.ViewGroup.LayoutParams.MATCH_PARENT', main_activity)

        gallery_activity = (ROOT / 'app/src/main/java/com/mediahub/grabber/GalleryActivity.kt').read_text(encoding='utf-8')
        self.assertIn('navigation.height - navigation.paddingTop - navigation.paddingBottom', gallery_activity)
        self.assertNotIn('FrameLayout.LayoutParams(0, -1)', gallery_activity)

    def test_audited_actions_have_48dp_targets_and_accessible_labels(self):
        targets = {
            'activity_player.xml': ('btnBack', 'btnSpeed', 'btnPip', 'btnExternal'),
            'activity_playlist.xml': ('back', 'qBest', 'q720', 'q480', 'qAudio', 'btnSelectAll'),
            'activity_pick.xml': ('back', 'tabVideo', 'tabAudio', 'tabPhoto', 'refineCancel'),
            'item_job.xml': ('btnPause', 'btnResume', 'btnCancel', 'play'),
            'item_playlist.xml': ('tick', 'btnDownload'),
            'activity_settings.xml': ('themeSystem', 'themeLight', 'themeDark', 'rowFolderReset'),
            'dialog_clipboard_sheet.xml': ('tabVideo', 'tabAudio', 'tabPhoto'),
        }
        for filename, names in targets.items():
            layout = ET.parse(RES / 'layout' / filename)
            for name in names:
                view = next(e for e in layout.iter() if e.attrib.get(A + 'id') == f'@+id/{name}')
                self.assertEqual('48dp', view.attrib.get(A + 'layout_height'), (filename, name))
        for filename, name in (
            ('activity_player.xml', 'btnBack'),
            ('activity_pick.xml', 'back'),
            ('activity_playlist.xml', 'back'),
            ('item_playlist.xml', 'tick'),
            ('item_playlist.xml', 'thumb'),
        ):
            layout = ET.parse(RES / 'layout' / filename)
            view = next(e for e in layout.iter() if e.attrib.get(A + 'id') == f'@+id/{name}')
            self.assertTrue(view.attrib.get(A + 'contentDescription'), (filename, name))

    def test_quality_rows_have_a_minimum_touch_target_and_selected_state(self):
        layout = ET.parse(RES / 'layout/item_quality.xml')
        card = next(e for e in layout.iter() if e.attrib.get(A + 'id') == '@+id/card')
        self.assertEqual('48dp', card.attrib.get(A + 'minHeight'))
        adapter = (ROOT / 'app/src/main/java/com/mediahub/grabber/QualityAdapter.kt').read_text(encoding='utf-8')
        self.assertIn('ViewCompat.setStateDescription', adapter)
        self.assertIn('R.string.state_selected', adapter)

    def test_all_resource_xml_parses(self):
        for file in RES.rglob('*.xml'):
            ET.parse(file)

if __name__ == '__main__':
    unittest.main()
