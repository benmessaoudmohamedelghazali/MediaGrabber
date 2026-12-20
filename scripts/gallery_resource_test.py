"""Static wiring checks, not Android device/consent/lifecycle acceptance."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET
ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'app/src/main/java/com/mediahub/grabber'
class GalleryResourcesTest(unittest.TestCase):
    def test_new_labels_exist_in_en_fr_ar(self):
        keys = {'gallery_title','gallery_subtitle','gallery_search','gallery_summary','gallery_empty',
                'history_remove','media_delete','delete_confirmation','delete_denied','delete_failed',
                'delete_wait','motion_title','exact_loading','artwork_skipped'}
        for folder in ('values','values-fr','values-ar'):
            entries = {e.attrib['name']: e.text for e in ET.parse(ROOT / f'app/src/main/res/{folder}/strings.xml').getroot()}
            self.assertTrue(keys.issubset(entries))
            self.assertTrue(all(entries[k] for k in keys))
    def test_gallery_does_not_require_broad_media_permissions(self):
        manifest=(ROOT/'app/src/main/AndroidManifest.xml').read_text()
        self.assertIn('.GalleryActivity',manifest)
        self.assertNotIn('READ_MEDIA_',manifest)
        self.assertNotIn('READ_EXTERNAL_STORAGE',manifest)
        self.assertIn('MediaCatalog.items', (JAVA/'GalleryActivity.kt').read_text())
    def test_all_three_selection_surfaces_automatically_inspect(self):
        picker=(JAVA/'PickActivity.kt').read_text().split('private fun startRefine()',1)[1].split('private fun refine()',1)[0]
        self.assertIn('refine()',picker)
        self.assertNotIn('setOnClickListener',picker)
        popup=(JAVA/'ui/ClipboardSheetDialog.kt').read_text()
        self.assertIn('if (!isCollectionAction() && !refined && !FastMetaProbe.isDirectStream(url))',popup)
        self.assertIn('isCollectionAction()',popup)
        self.assertIn('Ytdlp.inspect', (JAVA/'AskActivity.kt').read_text())
    def test_postprocessing_and_permissions_have_safe_boundaries(self):
        service=(JAVA/'DownloadService.kt').read_text()
        self.assertIn('--no-embed-thumbnail',service)
        self.assertNotIn('req.addOption("--embed-thumbnail")',service)
        self.assertLess(service.index('MediaCatalog.record('),service.index('runCatching { f.delete() }'))
        actions=(JAVA/'MediaActions.kt').read_text()
        self.assertIn('RecoverableSecurityException',actions)
        self.assertIn('createDeleteRequest',actions)
        self.assertIn('RESULT_OK',actions)
        self.assertIn('Result.Failed',actions)
        self.assertIn('ask',actions)
    def test_android_6_idea_is_not_implemented(self):
        gradle=(ROOT/'app/build.gradle.kts').read_text()
        self.assertIn('minSdk = 29',gradle)
        self.assertIn('"arm64-v8a"',gradle)
        self.assertIn('applicationId = "com.mediahub.grabber"',gradle)
        self.assertIn('isMinifyEnabled = true',gradle)
