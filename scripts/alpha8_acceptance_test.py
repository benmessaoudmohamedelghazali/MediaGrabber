"""Static alpha 8 (vc 93) acceptance checks; supplements unit tests and device checks."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / 'app/src/main/res'
JAVA = ROOT / 'app/src/main/java/com/mediahub/grabber'
A = '{http://schemas.android.com/apk/res/android}'


def colors(folder, name):
    return {e.attrib['name']: e.text for e in ET.parse(RES / folder / name).getroot()}


def luminance(c):
    rgb = [int(c[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    lin = [v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4 for v in rgb]
    return sum(v * w for v, w in zip(lin, (.2126, .7152, .0722)))


def contrast(a, b):
    hi, lo = sorted((luminance(a), luminance(b)), reverse=True)
    return (hi + .05) / (lo + .05)


class AlphaEightAcceptanceTest(unittest.TestCase):
    def test_version_and_resource_integrity(self):
        gradle = (ROOT / 'app/build.gradle.kts').read_text()
        self.assertRegex(gradle, r'versionCode = 96\b')
        self.assertIn('versionName = "6.0.0"', gradle)
        for f in (RES / 'layout').glob('next_page_*.xml'):
            ET.parse(f)

    def test_light_palette_contrast_and_night_names_unchanged(self):
        light = colors('values', 'colors_next.xml')
        night = colors('values-night', 'colors_next.xml')
        self.assertEqual(set(light), set(night))
        for fg in ('next_text', 'next_muted', 'next_accent_text'):
            for bg in ('next_bg', 'next_surface', 'next_raised', 'next_input'):
                self.assertGreaterEqual(contrast(light[fg], light[bg]), 4.5, (fg, bg))
        for bg in ('next_bg', 'next_surface', 'next_input'):
            self.assertGreaterEqual(contrast(light['next_stroke'], light[bg]), 3.0, bg)
        self.assertNotEqual(light['next_input'], light['next_surface'])
        self.assertNotEqual(light['next_raised'], light['next_surface'])

    def test_15_icons_use_theme_muted_instead_of_hardcoded_white(self):
        names = ['next_ic_chevron_down', 'next_ic_close', 'next_ic_file', 'next_ic_grid', 'next_ic_info',
                 'next_ic_layers', 'next_ic_more', 'next_ic_open_in_new', 'next_ic_palette', 'next_ic_pause',
                 'next_ic_play', 'next_ic_playlist', 'next_ic_settings', 'next_ic_sort', 'next_ic_video']
        for name in names:
            text = (RES / 'drawable' / (name + '.xml')).read_text()
            self.assertIn('@color/muted', text, name)
            self.assertNotIn('#FFFFFF', text, name)
        self.assertIn('android:src="@drawable/next_ic_settings"', (RES / 'layout/next_page_grab.xml').read_text())

    def test_four_settings_gears_wired_to_open_settings_and_none_on_settings_page(self):
        ids = {
            'next_page_grab.xml': 'btnGrabSettings',
            'next_page_browse.xml': 'btnBrowseSettings',
            'next_page_downloads.xml': 'btnDlSettings',
            'next_page_gallery.xml': 'btnGalSettings',
        }
        for layout, vid in ids.items():
            root = ET.parse(RES / 'layout' / layout).getroot()
            found = [e for e in root.iter() if e.attrib.get(A + 'id') == '@+id/' + vid]
            self.assertEqual(len(found), 1, (layout, vid))
            self.assertEqual(found[0].attrib.get(A + 'contentDescription'), '@string/nav_settings')
        settings_root = ET.parse(RES / 'layout/next_page_settings.xml').getroot()
        sids = {e.attrib.get(A + 'id') for e in settings_root.iter()}
        for vid in ids.values():
            self.assertNotIn('@+id/' + vid, sids)
        shell = (JAVA / 'next/NextDesignActivity.kt').read_text()
        for vid in ids.values():
            self.assertIn(f'R.id.{vid}', shell)
        self.assertGreaterEqual(shell.count('openSettingsPage()'), 5)
        self.assertIn('updateBrowseSettingsGear()', shell)
        self.assertIn('NextUi.stroke(this), 1.1f)', shell)  # initial grabInputRow border

    def test_engine_pinned_and_no_network_update(self):
        ytdlp = (JAVA / 'Ytdlp.kt').read_text()
        self.assertIn('restoreBundledYtdlp(ctx)', ytdlp)
        self.assertIn('com.yausername.youtubedl_android.R.raw.ytdlp', ytdlp)
        self.assertNotIn('updateYoutubeDL', ytdlp)
        shell = (JAVA / 'next/NextDesignActivity.kt').read_text()
        self.assertNotIn('Ytdlp.updateEngine', shell)
        self.assertNotIn('Prefs.lastEngineCheckMs', shell)

    def test_inspect_ytdlp_first_on_youtube_and_download_single_f_and_extractor_args(self):
        ytdlp = (JAVA / 'Ytdlp.kt').read_text()
        self.assertIn('if (!playlist && youtubeId(url) == null) {', ytdlp)
        fetch_body = ytdlp[ytdlp.index('private suspend fun fetchFullInfo'):ytdlp.index('private fun Daig_Execute')]
        self.assertIn('ExtractionPolicy.YOUTUBE_EXTRACTOR_ARGS', fetch_body)
        yt_catch = ytdlp[ytdlp.index('// YouTube native Innertube extraction is a last-resort fallback AFTER yt-dlp'):]
        self.assertLess(yt_catch.index('if (youtubeId(url) != null'), yt_catch.index('NativeYouTubeExtractor.extract('))
        service = (JAVA / 'DownloadService.kt').read_text()
        self.assertEqual(service.count('req.addOption("-f",'), 1)
        self.assertEqual(service.count('req.addOption("--extractor-args"'), 1)
        self.assertIn('ExtractionPolicy.YOUTUBE_EXTRACTOR_ARGS', service)
        self.assertIn('val canDirect = usedAria2 && !forceBuiltin', service)
        self.assertIn('hasDirectCandidate = !job.playlist', service)
        self.assertIn('status = JobStatus.FAILED', service)
        self.assertIn('} catch (t: Throwable) {', service)
        dp = (JAVA / 'DirectProcesses.kt').read_text()
        self.assertIn('builder.environment().putAll(environment)', dp)
        self.assertIn('LD_LIBRARY_PATH', service)
        self.assertIn('SSL_CERT_FILE', service)

    def test_labels_media_info_and_synth(self):
        mi = (JAVA / 'MediaInfo.kt').read_text()
        self.assertNotIn('"  ·  merged"', mi)
        self.assertIn('if (hasAudio) "video+audio" else "video only"', mi)

    def test_push_logs_about_consent_redirect_and_bundle_url(self):
        panel = (JAVA / 'next/NextSettingsPanel.kt').read_text()
        adv = panel[panel.index('private fun renderAdvanced'):panel.index('private fun speedResultText')]
        about = panel[panel.index('private fun renderAbout'):panel.index('private fun checkUpdates')]
        self.assertNotIn('pref_push_logs', adv)
        self.assertIn('R.string.pref_push_logs', about)
        self.assertIn('LogReportConsentDialog.show(activity)', about)
        lr = (JAVA / 'engine/LogReporter.kt').read_text()
        self.assertIn('const val DEFAULT_SCRIPT_URL', lr)
        self.assertIn('https://script.google.com/macros/s/', lr)
        self.assertIn('instanceFollowRedirects = false', lr)
        self.assertIn('requestMethod = "POST"', lr)
        consent = (ROOT / 'app/src/main/java/com/mediahub/grabber/ui/LogReportConsentDialog.kt').read_text()
        self.assertLess(consent.index('setPositiveButton'), consent.index('LogReporter.submitReport'))
        self.assertIn('if (!LogReporter.isConfigured', consent)


if __name__ == '__main__':
    unittest.main()
