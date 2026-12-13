"""Static updater safety and lifecycle checks; device installer behavior is manual."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'app/src/main/java/com/mediahub/grabber/engine'


class AppUpdaterLifecycleTest(unittest.TestCase):
    def test_download_work_does_not_capture_or_post_to_an_activity(self):
        updater = (JAVA / 'AppUpdater.kt').read_text(encoding='utf-8')
        model = (JAVA / 'AppUpdateViewModel.kt').read_text(encoding='utf-8')
        self.assertNotIn('Thread {', updater)
        self.assertNotIn('runOnUiThread', updater)
        self.assertIn('suspend fun downloadApk(', updater)
        self.assertIn('runInterruptible(Dispatchers.IO)', updater)
        self.assertIn('sealed class CheckResult', updater)
        self.assertIn('CheckResult.Failed', updater)
        self.assertIn('MutableStateFlow<AppUpdateState>', model)
        self.assertIn('override fun onCleared()', model)
        self.assertNotIn('android.app.Activity', model)

    def test_existing_update_identity_and_transport_checks_remain(self):
        updater = (JAVA / 'AppUpdater.kt').read_text(encoding='utf-8')
        self.assertIn('apkUri.scheme.equals("https", true)', updater)
        self.assertIn('conn.url.protocol.equals("https", true)', updater)
        self.assertIn('MAX_APK_BYTES', updater)
        self.assertIn('verifyApk(appContext, apkFile)', updater)
        self.assertIn('UpdatePolicy.accepts(context.packageName', updater)
        self.assertIn('activity.packageName}.fileprovider', updater)

