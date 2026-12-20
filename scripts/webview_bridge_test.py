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
MAIN_ACTIVITY = ROOT / "app/src/main/java/com/mediahub/grabber/MainActivity.kt"
GALLERY_ACTIVITY = ROOT / "app/src/main/java/com/mediahub/grabber/GalleryActivity.kt"
SETTINGS_ACTIVITY = ROOT / "app/src/main/java/com/mediahub/grabber/SettingsActivity.kt"


class WebViewBridgeSecurityTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.html = HTML.read_text(encoding="utf-8")
        cls.bridge = BRIDGE.read_text(encoding="utf-8")
        cls.policy = POLICY.read_text(encoding="utf-8")
        cls.main = MAIN_ACTIVITY.read_text(encoding="utf-8")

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

    def test_main_xml_shell_is_the_only_launcher(self):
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
        self.assertEqual(launchers, [".MainActivity"])
        self.assertNotIn('android:name=".V6HomeActivity"', ET.tostring(manifest, encoding="unicode"))
        main = MAIN_ACTIVITY.read_text(encoding="utf-8")
        self.assertIn("ActivityMainBinding.inflate(layoutInflater)", main)
        self.assertIn("FastMetaProbe.quickInfoWithPlatform(url)", main)
        self.assertIn("PickActivity::class.java", main)
        self.assertIn("PlaylistActivity::class.java", main)

    def test_link_entry_points_share_the_domain_intake_contract(self):
        intake = (ROOT / "app/src/main/java/com/mediahub/grabber/domain/intake/LinkIntake.kt").read_text(encoding="utf-8")
        playlist = (ROOT / "app/src/main/java/com/mediahub/grabber/Playlist.kt").read_text(encoding="utf-8")
        ask = (ROOT / "app/src/main/java/com/mediahub/grabber/AskActivity.kt").read_text(encoding="utf-8")
        clip_watch = (ROOT / "app/src/main/java/com/mediahub/grabber/ClipWatch.kt").read_text(encoding="utf-8")
        clipboard = (ROOT / "app/src/main/java/com/mediahub/grabber/ui/ClipboardSheetDialog.kt").read_text(encoding="utf-8")

        self.assertIn("fun parse(rawUrl: String?): MediaLinkRequest?", intake)
        self.assertIn("fun extract(text: String?): MediaLinkRequest?", intake)
        self.assertIn("LinkIntake.parse(url)?.isPlaylist == true", playlist)
        self.assertIn("LinkIntake.parse(intent?.getStringExtra(EXTRA_URL))", ask)
        self.assertIn("LinkIntake.extract(text)", clip_watch)
        self.assertIn("LinkIntake.parse(arguments?.getString(\"url\"))", clipboard)
        self.assertIn("LinkIntake.parse(intent.dataString)", self.main)
        self.assertIn("LinkIntake.extract(intent.getStringExtra(Intent.EXTRA_TEXT))", self.main)
        self.assertIn("request.playlistMode", self.bridge)

    def test_web_report_shows_redacted_preview_before_confirmed_upload(self):
        start = self.bridge.index("fun reportBug()")
        end = self.bridge.index("fun checkUpdate()", start)
        report = self.bridge[start:end]
        self.assertIn("LogReportConsentDialog.show", report)
        self.assertNotIn("LogReporter.submitReport", report)
        consent = (ROOT / "app/src/main/java/com/mediahub/grabber/ui/LogReportConsentDialog.kt").read_text(encoding="utf-8")
        self.assertIn("report.preview", consent)
        self.assertIn("push_logs_confirm", consent)
        self.assertIn("setPositiveButton(R.string.action_send)", consent)
        self.assertIn("setNegativeButton(R.string.action_cancel", consent)
        self.assertLess(consent.index("setPositiveButton"), consent.index("LogReporter.submitReport"))
        reporter = (ROOT / "app/src/main/java/com/mediahub/grabber/engine/LogReporter.kt").read_text(encoding="utf-8")
        self.assertIn("fun prepareReport", reporter)
        self.assertIn("fun submitReport", reporter)
        self.assertNotIn("fun pushLog", reporter)

    def test_media_request_handoff_is_explicit_and_restorable(self):
        paths = [
            ROOT / "app/src/main/java/com/mediahub/grabber/MainActivity.kt",
            ROOT / "app/src/main/java/com/mediahub/grabber/AskActivity.kt",
            ROOT / "app/src/main/java/com/mediahub/grabber/WebHomeActivity.kt",
            ROOT / "app/src/main/java/com/mediahub/grabber/PickActivity.kt",
            ROOT / "app/src/main/java/com/mediahub/grabber/PlaylistActivity.kt",
            ROOT / "app/src/main/java/com/mediahub/grabber/ui/ClipboardSheetDialog.kt",
        ]
        for path in paths:
            source = path.read_text(encoding="utf-8")
            self.assertIn("MediaRequestTransfer", source, path.name)
            self.assertNotRegex(source, r"\bSelection\.", path.name)

        self.assertFalse((ROOT / "app/src/main/java/com/mediahub/grabber/Selection.kt").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/mediahub/grabber/Enqueuer.kt").is_file())
        request = (ROOT / "app/src/main/java/com/mediahub/grabber/MediaRequest.kt").read_text(encoding="utf-8")
        picker = (ROOT / "app/src/main/java/com/mediahub/grabber/PickActivity.kt").read_text(encoding="utf-8")
        playlist = (ROOT / "app/src/main/java/com/mediahub/grabber/PlaylistActivity.kt").read_text(encoding="utf-8")
        selection = (ROOT / "app/src/main/java/com/mediahub/grabber/Playlist.kt").read_text(encoding="utf-8")
        self.assertIn("data class MediaRequest", request)
        self.assertIn("java.io.Serializable", request)
        self.assertIn("MediaRequestTransfer.save(outState, mediaRequest)", picker)
        self.assertIn("STATE_SELECTED_FORMAT_ID", picker)
        self.assertIn("MediaRequestTransfer.save(outState, mediaRequest)", playlist)
        self.assertIn("restoreSelected(selectedKeys)", playlist)
        self.assertIn("fun restoreSelected(keys: Collection<String>)", selection)

    def test_download_surfaces_use_the_repository_contract(self):
        consumers = [
            "Enqueuer.kt", "DownloadService.kt", "GalleryActivity.kt", "MainActivity.kt",
            "MediaActions.kt", "Prefs.kt", "WebHomeActivity.kt",
        ]
        base = ROOT / "app/src/main/java/com/mediahub/grabber"
        for name in consumers:
            source = (base / name).read_text(encoding="utf-8")
            self.assertIn("DownloadRepositories.queue", source, name)
            self.assertNotIn("JobQueue.", source, name)

        coordinator = (base / "engine/coordinator/DownloadCoordinator.kt").read_text(encoding="utf-8")
        self.assertIn("DownloadRepositories.queue", coordinator)
        repository = (base / "data/downloads/DownloadQueueRepository.kt").read_text(encoding="utf-8")
        implementation = (base / "JobQueue.kt").read_text(encoding="utf-8")
        self.assertIn("interface DownloadQueueRepository", repository)
        self.assertIn("object JobQueue : DownloadQueueRepository", implementation)

    def test_gallery_and_settings_follow_the_shared_palette_and_nav_tokens(self):
        gallery = GALLERY_ACTIVITY.read_text(encoding="utf-8")
        settings = SETTINGS_ACTIVITY.read_text(encoding="utf-8")
        self.assertIn("R.dimen.nav_bar_height", gallery)
        self.assertIn("R.dimen.s4", gallery)
        self.assertIn("accentListener = AppColors.register", settings)
        self.assertIn("applyPaletteColors(accent, accent2)", settings)

    def test_debug_build_is_separate_and_version_is_monotonic(self):
        gradle = GRADLE.read_text(encoding="utf-8")
        self.assertIn('applicationIdSuffix = ".debug"', gradle)
        self.assertIn('versionNameSuffix = "-debug"', gradle)
        self.assertRegex(gradle, r"versionCode = 89\b")
        self.assertIn('versionName = "6.0.0-alpha.4"', gradle)
        self.assertIn("BuildConfig.DEBUG.toString()", self.bridge)
        release = RELEASE.read_text(encoding="utf-8")
        self.assertIn("does not match Gradle version", release)
        self.assertIn("must exceed the previously published test-build code 84", release)
        debug_release = (ROOT / ".github/workflows/debug-prerelease.yml").read_text(encoding="utf-8")
        self.assertIn("must exceed previously published test code 88 (6.0.0-alpha.3)", debug_release)
        self.assertIn("workflow_dispatch:", debug_release)
        self.assertIn("confirm_publish=true", debug_release)

    def test_build_identity_is_visible_and_debug_label_is_distinct(self):
        gradle = GRADLE.read_text(encoding="utf-8")
        self.assertIn('buildConfigField("String", "BUILD_COMMIT"', gradle)
        diag = (ROOT / "app/src/main/java/com/mediahub/grabber/Diag.kt").read_text(encoding="utf-8")
        self.assertIn("BuildConfig.BUILD_COMMIT", diag)
        settings = SETTINGS_ACTIVITY.read_text(encoding="utf-8")
        self.assertIn("BuildInfo.display()", settings)
        for qualifier in ("values", "values-fr", "values-ar"):
            overlay = (ROOT / f"app/src/debug/res/{qualifier}/strings.xml").read_text(encoding="utf-8")
            self.assertIn("DEBUG", overlay)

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
