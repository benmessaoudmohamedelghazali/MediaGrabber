"""Photo feature wiring checks; not a substitute for live platform/device acceptance."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
JAVA=ROOT/'app/src/main/java/com/mediahub/grabber'
class PhotoWiringTest(unittest.TestCase):
    def test_third_tab_and_translations(self):
        for name in ('activity_pick','dialog_clipboard_sheet'):
            text=(ROOT/f'app/src/main/res/layout/{name}.xml').read_text()
            ET.fromstring(text)
            self.assertIn('@+id/tabPhoto',text)
        for folder in ('values','values-fr','values-ar'):
            values={e.attrib.get('name'):e.text for e in ET.parse(ROOT/f'app/src/main/res/{folder}/strings.xml').getroot()}
            self.assertTrue({'photos_tab','photos_empty','photos_unavailable'}.issubset(values))
    def test_image_transfer_bypasses_video_processing(self):
        service=(JAVA/'DownloadService.kt').read_text()
        self.assertIn('PhotoTransfer.download(job',service)
        self.assertIn('if (job.kind == Kind.IMAGE) return inputs',service)
        self.assertIn('newFiles(dir, before, job.kind)',service)
        self.assertIn('MediaStore.Images.Media', (JAVA/'MediaSaver.kt').read_text())
        self.assertIn('Environment.DIRECTORY_PICTURES', (JAVA/'MediaSaver.kt').read_text())
    def test_all_selection_surfaces_include_photos(self):
        for path in ('PickActivity.kt','ui/ClipboardSheetDialog.kt'):
            text=(JAVA/path).read_text()
            self.assertIn('Kind.IMAGE',text);self.assertIn('tabPhoto',text)
        self.assertIn('info.images',(JAVA/'AskActivity.kt').read_text())
        self.assertIn('base.images',(JAVA/'engine/FastMetaProbe.kt').read_text())
    def test_transfer_boundaries(self):
        text=(JAVA/'PhotoTransfer.kt').read_text()
        for marker in ('instanceFollowRedirects = false','MAX_BYTES','extension(prefix.copyOf(count))','active()','watchdog.cancel(false)','partial.delete()'):
            self.assertIn(marker,text)
        self.assertNotIn('CookieManager',text)
        self.assertNotIn('YoutubeDL',text)
