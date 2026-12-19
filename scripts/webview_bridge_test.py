"""Regression checks for the privileged WebView bridge and pre-release packaging."""

from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
HTML = ROOT / "app/src/main/assets/app_ui.html"
BRIDGE = ROOT / "app/src/main/java/com/mediahub/grabber/WebHomeActivity.kt"
POLICY = ROOT / "app/src/main/java/com/mediahub/grabber/WebBridgeFilePolicy.kt"
GRADLE = ROOT / "app/build.gradle.kts"
FILE_PROVIDER = ROOT / "app/src/main/res/xml/file_paths.xml"
RELEASE = ROOT / ".github/workflows/release.yml"
MANIFEST = ROOT / "app/src/main/AndroidManifest.xml"
V6_HOME = ROOT / "app/src/main/java/com/mediahub/grabber/V6HomeActivity.kt"


class WebViewBridgeSecurityTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.html = HTML.read_text(encoding="utf-8")
        cls.bridge = BRIDGE.read_text(encoding="utf-8")
        cls.policy = POLICY.read_text(encoding="utf-8")

    def test_download_metadata_is_escaped_and_event_handlers_are_static(self):
        self.assertIn("function escapeHtml(value)", self.html)
        start = self.html.index("function renderDownloads(){")
        end = self.html.index("\nfunction dlTab(", start)
        renderer = self.html[start:end]
        for field in ("title", "format", "source", "quality", "id", "path", "size"):
            self.assertIn(f"escapeHtml(j.{field})", renderer)
        self.assertNotRegex(renderer, r"onclick\s*=")
        self.assertIn("data-job-action=", renderer)
        self.assertIn("addEventListener('click'", self.html)

    def test_bridge_file_operations_require_registered_files(self):
        for method in ("deleteFile", "openFile", "shareFile"):
            start = self.bridge.index(f"fun {method}(path: String)")
            end = self.bridge.index("\n        }", start)
            self.assertIn("managedFile(path)", self.bridge[start:end])
        self.assertIn("WebBridgeFilePolicy.isExactMatch", self.bridge)
        self.assertIn("WebBridgeFilePolicy.isChildOf", self.bridge)
        self.assertIn("candidatePath.startsWith(rootPath + File.separator)", self.policy)
        self.assertNotIn("startsWith(downloadDir.canonicalPath)", self.bridge)

    def test_file_provider_does_not_export_entire_external_storage_tree(self):
        provider = FILE_PROVIDER.read_text(encoding="utf-8")
        self.assertNotIn('name="external_storage"', provider)
        self.assertIn('path="MediaGrabber/"', provider)

    def test_web_download_route_uses_real_extraction_picker(self):
        start = self.bridge.index("fun startDownload(url: String)")
        end = self.bridge.index("\n        }", start)
        handler = self.bridge[start:end]
        self.assertIn("FastMetaProbe.quickInfoWithPlatform", handler)
        self.assertIn("PickActivity::class.java", handler)
        self.assertIn("PlaylistActivity::class.java", handler)
        self.assertNotIn("Enqueuer.enqueue", handler)
        self.assertNotIn("formatId = \"b\"", handler)
        self.assertNotIn("1080p · MP4", self.html)
        self.assertNotIn("~2.4 GB", self.html)

    def test_v6_home_is_the_native_launcher(self):
        manifest = ET.parse(MANIFEST).getroot()
        android = "{http://schemas.android.com/apk/res/android}"
        launchers = []
        for activity in manifest.findall("./application/activity"):
            is_main = any(
                action.get(android + "name") == "android.intent.action.MAIN"
                for action in activity.findall("./intent-filter/action")
            )
            if is_main:
                launchers.append(activity.get(android + "name"))
        self.assertEqual(launchers, [".V6HomeActivity"])
        home = V6_HOME.read_text(encoding="utf-8")
        self.assertIn("FastMetaProbe.quickInfoWithPlatform(candidate)", home)
        self.assertIn("PickActivity::class.java", home)
        self.assertIn("PlaylistActivity::class.java", home)
        self.assertIn("JobQueue.jobs.collect", home)

    def test_debug_build_is_separate_and_version_is_monotonic(self):
        gradle = GRADLE.read_text(encoding="utf-8")
        self.assertIn('applicationIdSuffix = ".debug"', gradle)
        self.assertIn('versionNameSuffix = "-debug"', gradle)
        self.assertRegex(gradle, r"versionCode = 86\b")
        self.assertIn('versionName = "6.0.0-alpha.1"', gradle)
        self.assertIn("BuildConfig.DEBUG.toString()", self.bridge)
        release = RELEASE.read_text(encoding="utf-8")
        self.assertIn("does not match Gradle version", release)
        self.assertIn("must exceed the previously published test-build code 84", release)

    def test_gradle_checksum_verification_file_is_active(self):
        active = ROOT / "gradle/verification-metadata.xml"
        disabled = ROOT / "gradle/verification-metadata.xml.disabled"
        self.assertTrue(active.is_file())
        self.assertFalse(disabled.exists())
        metadata = active.read_text(encoding="utf-8")
        self.assertIn("<verify-metadata>true</verify-metadata>", metadata)
        self.assertGreaterEqual(len(re.findall(r"<component ", metadata)), 300)


if __name__ == "__main__":
    unittest.main()
