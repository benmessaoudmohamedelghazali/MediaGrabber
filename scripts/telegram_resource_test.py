"""Static Telegram wiring checks; not an Android intent/lifecycle test."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / 'app/src/main/res'
JAVA = ROOT / 'app/src/main/java/com/mediahub/grabber'
A = '{http://schemas.android.com/apk/res/android}'


class TelegramResourcesTest(unittest.TestCase):
    def test_labels_present_in_all_three_locales(self):
        keys = {'telegram_popup_title', 'telegram_popup_msg', 'telegram_join',
                'telegram_never_ask', 'pref_telegram', 'pref_telegram_sub'}
        for folder in ('values', 'values-fr', 'values-ar'):
            strings = {x.attrib['name']: x.text for x in
                       ET.parse(RES / folder / 'strings.xml').getroot()}
            self.assertTrue(keys.issubset(strings))
            self.assertTrue(all(strings[key] for key in keys))

    def test_icon_row_and_same_https_invite_are_wired(self):
        icon = ET.parse(RES / 'drawable/ic_telegram.xml').getroot()
        self.assertEqual(icon.tag, 'vector')
        self.assertTrue(icon.findall('path'))
        layout = ET.parse(RES / 'layout/activity_settings.xml').getroot()
        self.assertTrue(any(x.attrib.get(A + 'id') == '@+id/rowTelegram'
                            for x in layout.iter()))
        sources = [(JAVA / name).read_text() for name in
                   ('MainActivity.kt', 'SettingsActivity.kt')]
        community = (JAVA / 'CommunityLinks.kt').read_text()
        self.assertIn('https://t.me/MediaGrabberN1', community)
        for source in sources:
            self.assertIn('CommunityLinks.openTelegram(this)', source)
            self.assertNotIn('https://t.me/', source)
        self.assertIn('b.rowTelegram.setOnClickListener', sources[1])

    def test_popup_is_optional_and_remembers_explicit_decisions(self):
        main = (JAVA / 'MainActivity.kt').read_text()
        prefs = (JAVA / 'Prefs.kt').read_text()
        self.assertIn('telegramEligible = savedInstanceState == null', main)
        self.assertIn('notificationPromptPending', main)
        self.assertIn('Lifecycle.State.RESUMED', main)
        popup = main.split('private fun showTelegramGroupPopup()', 1)[1]
        self.assertIn('.setPositiveButton(R.string.telegram_join)', popup)
        self.assertIn('.setNegativeButton(R.string.telegram_never_ask)', popup)
        self.assertEqual(popup.count('Prefs.setTelegramPromptDismissed(this, true)'), 2)
        self.assertIn('getBoolean(K_TELEGRAM_DISMISSED, false)', prefs)
        self.assertIn('if (isFinishing || isDestroyed', popup)


if __name__ == '__main__':
    unittest.main()
