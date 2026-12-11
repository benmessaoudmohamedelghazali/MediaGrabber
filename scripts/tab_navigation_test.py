"""Static guard for the bottom-nav drag direction fix (issue #18, item 2).

v3.9.2 shipped an inverted bottom-glass drag: `LiquidNavBar` computed `steps = (offsetX / tabWidth)
.roundToInt()` and `target = current + steps`, so dragging **right** advanced to the **next** tab.
The sign convention must now live in one pure function, `TabNavigation.navDragStep`, so the fix is
locked by a unit test instead of being "fixed by eye" a second time.

This source-level guard enforces the convention the Kotlin unit test
(`app/src/test/java/.../TabNavigationDragTest.kt`) already proves at runtime:

  * dragging right (`dx > 0`) yields the **previous** section (`-1`), left yields `+1`;
  * a sub-threshold offset yields `0` (no multi-section jump);
  * the step is mirrored for RTL;
  * the maths is pure (no View / MotionEvent / Context leakage into the direction function).
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/com/mediahub/grabber/QueueActions.kt'


def nav_drag_step_body():
    source = SOURCE.read_text(encoding='utf-8')
    match = re.search(r'fun navDragStep\s*\(.*?\)\s*(?::\s*Int)?\s*\{(.*?)\n\s*\}', source, re.S)
    if not match:
        return None
    return match.group(1)


class TabNavigationDragTest(unittest.TestCase):
    def test_nav_drag_step_exists_and_is_pure(self):
        body = nav_drag_step_body()
        self.assertIsNotNone(body, 'TabNavigation.navDragStep(dx, tabWidth, rtl) must exist')
        for leak in ('View', 'MotionEvent', 'Context', 'rawX', 'setOnTouchListener'):
            self.assertNotIn(leak, body, f'navDragStep must stay pure — found {leak}')

    def test_dragging_right_is_inverted_to_previous(self):
        body = nav_drag_step_body()
        self.assertIsNotNone(body)
        # The inversion: dx > 0 must map to -1 (previous), not +1.
        self.assertRegex(body, r'dx\s*>\s*0[fF]?\s*\)\s*-\s*1\s*else\s*1',
                         'dx > 0 must yield -1 (previous section)')

    def test_rtl_mirrors_the_step(self):
        body = nav_drag_step_body()
        self.assertIsNotNone(body)
        self.assertRegex(body, r'rtl\s*\)\s*-\s*dir\s*else\s*dir',
                         'the step must be mirrored when rtl is true')

    def test_sub_threshold_returns_zero(self):
        body = nav_drag_step_body()
        self.assertIsNotNone(body)
        self.assertIn('threshold', body, 'a tab-width threshold must gate the step (no multi-jump)')
        self.assertRegex(body, r'abs\(dx\)\s*<\s*threshold\s*\)\s*return\s*0',
                         'below the threshold the drag must return 0')

    def test_no_round_to_int_multi_jump(self):
        source = SOURCE.read_text(encoding='utf-8')
        body = nav_drag_step_body()
        self.assertIsNotNone(body)
        self.assertNotIn('roundToInt', body,
                         'navDragStep must return one step, not a rounded multi-section jump')


def _fn_body(name):
    source = SOURCE.read_text(encoding='utf-8')
    match = re.search(r'fun %s\s*\(.*?\)\s*(?::\s*Int)?\s*\{(.*?)\n\s*\}' % name, source, re.S)
    return match.group(1) if match else None


class TabNavigationTargetTest(unittest.TestCase):
    """Guards the two target-selection blockers (issue #18, PR #21)."""

    def test_resolve_nearest_uses_minByOrNull_not_minOfOrNull(self):
        # minOfOrNull { |it - current| } returns the distance (a number), not the element — the
        # "only screen 0 behaves" bug. It MUST be minByOrNull, which returns the element.
        body = _fn_body('resolveNearestTarget')
        self.assertIsNotNone(body, 'TabNavigation.resolveNearestTarget must exist')
        self.assertIn('minByOrNull', body,
                      'resolveNearestTarget must return the nearest element via minByOrNull')
        self.assertNotIn('minOfOrNull', body,
                         'resolveNearestTarget must NOT use minOfOrNull (returns the distance, not the index)')

    def test_step_target_steps_by_position_not_raw_index(self):
        # `targets.firstOrNull { it == cur + step }` cannot step over the excluded Gallery index
        # (2), so Browse<->Downloads was unreachable. It must step by list position.
        body = _fn_body('stepTarget')
        self.assertIsNotNone(body, 'TabNavigation.stepTarget must exist')
        self.assertIn('indexOf', body, 'stepTarget must step by position in the sorted list')
        self.assertIn('coerceIn', body, 'stepTarget must clamp to the list range (ends clamp, no jump)')
        self.assertNotRegex(body, r'firstOrNull\s*\{[^}]*\+\s*step',
                            'stepTarget must not step by raw index arithmetic')

    def test_target_functions_are_pure(self):
        for name in ('resolveNearestTarget', 'stepTarget'):
            body = _fn_body(name)
            self.assertIsNotNone(body)
            for leak in ('View', 'MotionEvent', 'Context', 'rawX', 'setOnTouchListener'):
                self.assertNotIn(leak, body, f'{name} must stay pure — found {leak}')


if __name__ == '__main__':
    unittest.main()
