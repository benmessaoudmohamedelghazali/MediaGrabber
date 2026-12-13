"""Static wiring checks only; not touch/consent/device acceptance."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
JAVA=ROOT/'app/src/main/java/com/mediahub/grabber'
class NavigationActionsResourcesTest(unittest.TestCase):
    def test_new_controls_are_translated(self):
        keys={'retry_download','retry_failed_all','multi_select','multi_all','multi_done','multi_count',
              'bulk_pause','bulk_resume','bulk_retry','bulk_cancel','bulk_history','bulk_confirm','bulk_none',
              'multi_hint','nav_hint','settings_search','settings_intro','settings_subtitle','settings_no_results',
              'settings_appearance','settings_downloads','settings_engine','settings_help'}
        for folder in ('values','values-fr','values-ar'):
            labels={e.attrib.get('name'):e.text for e in ET.parse(ROOT/f'app/src/main/res/{folder}/strings.xml').getroot()}
            self.assertTrue(keys.issubset(labels));self.assertTrue(all(labels[k] for k in keys))
    def test_retry_is_service_owned_and_checkpointed(self):
        service=(JAVA/'DownloadService.kt').read_text()
        publisher=(JAVA/'DownloadOutputPublisher.kt').read_text()
        self.assertIn('ACTION_RETRY ->',service); self.assertIn('JobQueue.retry(',service)
        self.assertLess(service.index('if (job.savePending)'),service.index('Ytdlp.initMedia(this)'))
        self.assertIn('pendingOutputs = produced.map',service)
        self.assertIn('PublicationRecovery.published(previous, path)',publisher)
        self.assertIn('val allSaved = !missing',publisher)
    def test_service_start_failures_keep_jobs_queued_and_offer_retry(self):
        service=(JAVA/'DownloadService.kt').read_text()
        enqueuer=(JAVA/'Selection.kt').read_text()
        feedback=(JAVA/'ServiceStartResult.kt').read_text()
        self.assertIn('catch (e: RuntimeException)',service)
        self.assertIn('ServiceStartResult.Failed(detail)',service)
        self.assertLess(
            enqueuer.index('JobQueue.add(job)'),
            enqueuer.index('return EnqueueResult(job, startResult())')
        )
        self.assertIn('setAction(R.string.action_retry)',feedback)
        self.assertIn('ACTION_RETRY ->',service)
    def test_swipes_do_not_take_over_website_or_system_edges(self):
        swipe=(JAVA/'ui/TabSwipe.kt').read_text()
        for guard in ('WebView','EditText','HorizontalScrollView','SeekBar','ACTION_POINTER_DOWN','ACTION_CANCEL','24*density','endStep == step'):
            self.assertIn(guard,swipe)
    def test_selection_and_sharing_do_not_broaden_device_access(self):
        for name in ('GalleryActivity.kt','MainActivity.kt'):
            source=(JAVA/name).read_text()
            self.assertIn('OnBackPressedCallback',source);self.assertIn('SelectionBar',source)
        actions=(JAVA/'MediaActions.kt').read_text()
        for required in ('ACTION_SEND_MULTIPLE','ClipData.Item','FLAG_GRANT_READ_URI_PERMISSION','MediaCatalog.items.value.filter'):
            self.assertIn(required,actions)
        manifest=(ROOT/'app/src/main/AndroidManifest.xml').read_text()
        self.assertNotIn('READ_MEDIA_',manifest);self.assertNotIn('MANAGE_EXTERNAL_STORAGE',manifest)
    def test_search_and_category_controls_are_wired(self):
        source=(JAVA/'SettingsActivity.kt').read_text()
        self.assertIn('settingsSearch.doAfterTextChanged',source);self.assertIn('settingsNoResults.visibility',source)
        self.assertIn('baseVisibility',source);self.assertIn('smoothScrollTo',source)
