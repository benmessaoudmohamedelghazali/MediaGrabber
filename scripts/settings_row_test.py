"""Guards for the Settings screen regressions reported on the shipped v3.9.2 build.

Three defects were visible in production (issue #23):
  1. every toggle row rendered with no title and no subtitle;
  2. two icons were filled plates, so tinting them produced a solid colour blob;
  3. choosing an accent swatch only wrote the preference - nothing re-themed.

These tests read the source, so they fail on the pre-fix tree and pass after it.
"""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SETTINGS = ROOT / "app/src/main/java/com/mediahub/grabber/SettingsActivity.kt"
STRINGS = ROOT / "app/src/main/res/values/strings.xml"
DRAWABLES = ROOT / "app/src/main/res/drawable"


def _strings():
    return {e.get("name") for e in ET.parse(STRINGS).getroot() if e.tag == "string"}


class ToggleRowLabels(unittest.TestCase):
    def test_every_toggle_call_sets_a_title_and_a_subtitle(self):
        src = SETTINGS.read_text()
        calls = re.findall(r"applyToggle\((.*?)\)\n", src)
        self.assertGreaterEqual(len(calls), 8, "expected the eight settings toggle rows")
        for call in calls:
            self.assertEqual(
                call.count("R.string."), 2,
                f"row must receive a title and a subtitle, got: applyToggle({call})",
            )

    def test_no_toggle_call_uses_the_old_three_argument_form(self):
        src = SETTINGS.read_text()
        for call in re.findall(r"applyToggle\((.*?)\)\n", src):
            self.assertNotEqual(len([p for p in call.split(",") if p.strip()]), 3,
                                f"legacy signature without labels: applyToggle({call})")

    def test_referenced_setting_strings_exist(self):
        src = SETTINGS.read_text()
        have = _strings()
        for name in re.findall(r"R\.string\.(set_\w+)", src):
            self.assertIn(name, have, f"missing string resource: {name}")


class ToggleIcons(unittest.TestCase):
    """Rows tint their icon (accent when on, muted when off).

    That is safe for a single-colour glyph, filled or stroked. It is *not* safe for the
    "plate plus glyph" construction - a full-bleed rounded rectangle with a hardcoded white
    glyph on top - because tinting recolours the plate and swallows the glyph, leaving a
    solid blob (exactly what ic_image and ic_subs did in v3.9.2).
    """

    def _tinted_icons(self):
        src = SETTINGS.read_text()
        names = re.findall(r"applyToggle\(\s*[\w.]+,?\s*,?\s*R\.drawable\.(\w+)", src)
        self.assertTrue(names, "could not find the icons used by the toggle rows")
        return names

    # A plate drawn as the whole icon box, with a white glyph on top. Tinting recolours the
    # plate and the white glyph survives, so a box (or circle) becomes a solid colour blob.
    # A shape that *is* the icon (shield, wifi waves, note, chain) tints fine and is not flagged.
    BOXY_PLATES = ("h16a2,2", "a10,10 0 1 0")

    def test_toggle_icons_carry_no_plate_construction(self):
        for name in self._tinted_icons():
            path = DRAWABLES / f"{name}.xml"
            self.assertTrue(path.exists(), f"missing drawable: {name}.xml")
            body = path.read_text()
            boxy = any(sig in body for sig in self.BOXY_PLATES)
            if boxy and "#FFFFFF" in body:
                self.fail(
                    f"{name}.xml is a box plate with a white glyph: tinting it paints a solid blob "
                    f"(this is the v3.9.2 defect - redraw it with strokeColor and a transparent fill)"
                )


class AccentApplication(unittest.TestCase):
    def test_choosing_a_swatch_rethemes_the_screen(self):
        src = SETTINGS.read_text()
        click = src[src.index("PalettePrefs.setSelected"):][:600]
        self.assertIn(
            "AppColors.init", click,
            "the selected palette must be applied immediately, not just persisted",
        )
        self.assertIn("buildPaletteSwatches()", click)
        self.assertIn("applyPaletteColors(AppColors.currentAccent(), AppColors.currentAccent2())", click,
            "the settings screen must update its visible accents without an activity restart")


if __name__ == "__main__":
    unittest.main()
