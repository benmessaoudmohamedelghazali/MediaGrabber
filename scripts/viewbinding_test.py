"""View-binding guards.

`<include layout="@layout/item_toggle" android:id="@+id/rowAsk"/>` does not produce a `View` in the
generated binding: it produces an `ItemToggleBinding`. Treating it as a `View` (`b.rowAsk.setOnClickListener`,
passing it to a `View` parameter) fails compilation with "Type mismatch: inferred type is ItemToggleBinding
but View was expected". That kept the v3.9.2 android-build job red.

This suite maps each `activity_*.xml` to its activity and rejects:
  * `b.<includeId>.setOnClickListener` / `.setOnLongClickListener` on an included layout;
  * `b.<includeId>` passed bare to `attachPressSpring(...)`, which only takes `View`s.
Child accessors (`b.rowAsk.root`, `b.rowAsk.rowTitle`) stay legal.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
LAYOUTS = ROOT / 'app/src/main/res/layout'
JAVA = ROOT / 'app/src/main/java/com/mediahub/grabber'

INCLUDE = re.compile(r'<include\b[^>]*?layout="@layout/([^"]+)"[^>]*?>', re.S)
INCLUDE_ID = re.compile(r'android:id="@\+id/([^"]+)"')


def included_ids(layout: Path):
    """Map id -> included layout name for every <include> that declares an id."""
    text = layout.read_text(encoding='utf-8')
    found = {}
    for tag in INCLUDE.finditer(text):
        id_match = INCLUDE_ID.search(tag.group(0))
        if id_match:
            found[id_match.group(1)] = tag.group(1)
    return found


def kotlin_for(layout: Path) -> Path:
    stem = layout.stem  # activity_settings -> SettingsActivity
    parts = stem.split('_')
    if parts[0] == 'activity':
        parts = parts[1:] + ['activity']
    return JAVA / (''.join(part.capitalize() for part in parts) + '.kt')


class ViewBindingTest(unittest.TestCase):
    def test_includes_are_not_used_as_views(self):
        problems = []
        for layout in sorted(LAYOUTS.glob('activity_*.xml')):
            ids = included_ids(layout)
            if not ids:
                continue
            kotlin = kotlin_for(layout)
            if not kotlin.exists():
                continue
            source = kotlin.read_text(encoding='utf-8')
            for include_id, include_layout in ids.items():
                for member in ('setOnClickListener', 'setOnLongClickListener', 'setOnTouchListener'):
                    pattern = rf'\bb\.{re.escape(include_id)}\.{member}\b'
                    for match in re.finditer(pattern, source):
                        line = source[:match.start()].count('\n') + 1
                        problems.append(f'{kotlin.name}:{line} b.{include_id}.{member} — '
                                        f'{include_id} is <include layout="{include_layout}">, use .root')
                for match in re.finditer(rf'attachPressSpring\(([^)]*)\)', source, re.S):
                    for argument in match.group(1).split(','):
                        if argument.strip() == f'b.{include_id}':
                            line = source[:match.start()].count('\n') + 1
                            problems.append(f'{kotlin.name}:{line} attachPressSpring(b.{include_id}) — '
                                            f'{include_id} is <include layout="{include_layout}">, use .root')
        self.assertEqual([], problems, 'included layouts used as views: ' + '; '.join(problems))


if __name__ == '__main__':
    unittest.main()
