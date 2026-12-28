#!/usr/bin/env python3
"""Exercise the real pinned upstream patch, not a hand-written substitute."""
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('recents', ROOT / 'image/apply-recents-patches.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class RecentsPatchTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(); self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.repo = self.root / module.REPOSITORY
        shutil.copytree(ROOT / 'tests/fixtures/recents', self.repo)
        original = subprocess.check_output
        def revision(command, **kwargs):
            if command[-2:] == ['rev-parse', 'HEAD']:
                return module.UPSTREAM + '\n'
            return original(command, **kwargs)
        mock = patch.object(module.subprocess, 'check_output', side_effect=revision)
        mock.start(); self.addCleanup(mock.stop)

    def java_tool(self, name):
        jdk = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
        candidate = jdk / 'bin' / name
        return str(candidate) if candidate.is_file() else name

    def test_verify_only_never_applies(self):
        before = (self.repo / 'quickstep/AndroidManifest.xml').read_bytes()
        with self.assertRaisesRegex(ValueError, 'not applied'):
            module.apply(self.root, self.root / 'result', verify_only=True)
        self.assertEqual(before, (self.repo / 'quickstep/AndroidManifest.xml').read_bytes())
        module.apply(self.root, self.root / 'result')
        module.apply(self.root, self.root / 'result', verify_only=True)

    def test_apply_and_repeat(self):
        first = module.apply(self.root, self.root / 'result')
        second = module.apply(self.root, self.root / 'result')
        self.assertEqual(first, second)
        self.assertFalse(first['apkBuiltVerified'])
        self.assertFalse(first['deviceVerified'])
        subprocess.run(['git', '-C', str(self.repo), 'apply', '--reverse', '--check',
                        str(module.ROOT / 'taku-recents.patch')], check=True)

    def test_unknown_edits_preserved(self):
        file = self.repo / 'quickstep/AndroidManifest.xml'
        file.write_text(file.read_text() + '\n<!-- local edit -->\n')
        before = file.read_bytes()
        with self.assertRaisesRegex(ValueError, 'Unexpected source bytes'):
            module.apply(self.root, self.root / 'result')
        self.assertEqual(before, file.read_bytes())
        self.assertFalse((self.repo / 'quickstep/src/com/android/quickstep/TakuRecentsProvider.java').exists())

    def test_coexists_with_taku_navigation_patch(self):
        nav_spec = importlib.util.spec_from_file_location('nav', ROOT / 'image/apply-launcher-patches.py')
        nav = importlib.util.module_from_spec(nav_spec)
        nav_spec.loader.exec_module(nav)
        manifest, _ = nav.load_contract(ROOT / 'image/launcher/manifest.json')
        for entry in manifest['files']:
            if entry['beforeSha256']:
                path = self.repo / entry['path']; path.parent.mkdir(parents=True, exist_ok=True)
                folder = 'home-policy' if path.name == 'OverviewComponentObserver.java' else 'launcher-entry'
                shutil.copyfile(ROOT / 'tests/fixtures' / folder / path.name, path)
        nav.apply(self.root, self.root / 'result')
        module.apply(self.root, self.root / 'result')
        self.assertTrue(nav.inspect_sources(self.root, manifest)[1])

    def test_symlink_target_preserved(self):
        file = self.repo / 'quickstep/AndroidManifest.xml'
        outside = self.root / 'outside.xml'
        outside.write_bytes(file.read_bytes())
        file.unlink(); file.symlink_to(outside)
        before = outside.read_bytes()
        with self.assertRaisesRegex(ValueError, 'Unexpected symlink'):
            module.apply(self.root, self.root / 'result')
        self.assertEqual(before, outside.read_bytes())

    def test_foreign_revision_rejected(self):
        with patch.object(module.subprocess, 'check_output', return_value='foreign-revision\n'):
            with self.assertRaisesRegex(ValueError, 'not pinned'):
                module.apply(self.root, self.root / 'result')

    def test_partial_patch_rejected(self):
        manifest = json.loads((module.ROOT / 'manifest.json').read_text())
        module.apply(self.root, self.root / 'result')
        entry = next(f for f in manifest['files'] if f['beforeSha256'])
        shutil.copyfile(ROOT / 'tests/fixtures/recents' / entry['path'], self.repo / entry['path'])
        with self.assertRaisesRegex(ValueError, 'Partially applied'):
            module.apply(self.root, self.root / 'result')

    def test_deck_geometry_has_no_scroll_multiplier_and_continuous_reflow(self):
        module.apply(self.root, self.root / 'result')
        depth_src = self.repo / 'quickstep/src/com/android/quickstep/util/TakuRecentsDepth.java'
        harness = self.root / 'DepthCheck.java'
        harness.write_text("""
import com.android.quickstep.util.TakuRecentsDepth;

class DepthCheck {
    static void approx(float actual, float expected, float eps, String label) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        float w = 730f;
        float d = 2.625f; // Pixel 9 density
        float stride = TakuRecentsDepth.stride(w, d);
        float peek = TakuRecentsDepth.peek(w, d);
        approx(stride, Math.round(w * 0.82f), 1f, "logical stride stays near 82% card width");
        approx(peek, 48f * d, 0.01f, "left peek stays 48dp");

        // Resting positions match the overlapping deck visual design.
        approx(0f + TakuRecentsDepth.deckTranslationX(0f, w, d, 0f), 0f, 0.01f, "center card");
        approx(stride + TakuRecentsDepth.deckTranslationX(stride, w, d, 0f), stride, 0.01f, "right card");
        approx(-stride + TakuRecentsDepth.deckTranslationX(-stride, w, d, 0f), -peek, 0.01f, "first rear card");
        approx(-2f * stride + TakuRecentsDepth.deckTranslationX(-2f * stride, w, d, 0f), -2f * peek, 0.01f, "second rear card");

        // Visual-to-finger speed ratio must never exceed 1.0 anywhere and must be 1.0 on center/right.
        float step = 1f;
        for (float offset = -3f * stride; offset <= 2f * stride; offset += 25f) {
            float v0 = offset + TakuRecentsDepth.deckTranslationX(offset, w, d, 0f);
            float v1 = (offset + step) + TakuRecentsDepth.deckTranslationX(offset + step, w, d, 0f);
            float slope = (v1 - v0) / step;
            if (slope < 0f || slope > 1.001f) {
                throw new AssertionError("slope out of [0, 1] at offset=" + offset + ": " + slope);
            }
            if (offset >= 0f) {
                approx(slope, 1f, 0.001f, "exact 1:1 tracking for offset=" + offset);
            }
        }

        // Dismiss reflow continuity: effectiveOffset = -stride + dismissX (0 -> +stride) lands at
        // the exact post-relayout center geometry with zero final-frame jump.
        float endEffective = -stride + stride;
        float endVisual = -stride + stride + TakuRecentsDepth.deckTranslationX(endEffective, w, d, 0f);
        approx(endVisual, 0f, 0.001f, "reflow visual X at end matches center");
        approx(TakuRecentsDepth.scale(TakuRecentsDepth.rearDistance(endEffective, w, d), 0f), 1f, 0.001f, "reflow end scale");
        approx(TakuRecentsDepth.tint(TakuRecentsDepth.rearDistance(endEffective, w, d), 0f), 0f, 0.001f, "reflow end tint");

        // Fullscreen launch clears compression, scale and tint.
        approx(TakuRecentsDepth.deckTranslationX(-stride, w, d, 1f), 0f, 0.001f, "fullscreen compression");
        approx(TakuRecentsDepth.scale(1f, 1f), 1f, 0.001f, "fullscreen scale");
        approx(TakuRecentsDepth.tint(1f, 1f), 0f, 0.001f, "fullscreen tint");

        // Degenerate narrow / zero widths never divide by zero or invert stride.
        approx(TakuRecentsDepth.pageSpacing(0f, d), 0f, 0.001f, "zero width spacing");
        approx(TakuRecentsDepth.deckTranslationX(-50f, 0f, d, 0f), 0f, 0.001f, "zero width shift");
        approx(TakuRecentsDepth.stride(100f, d), 100f, 0.01f, "narrow width clamps to width");
    }
}
""")
        classes = self.root / 'classes'
        classes.mkdir()
        subprocess.run([self.java_tool('javac'), '-d', str(classes), str(depth_src), str(harness)], check=True)
        subprocess.run([self.java_tool('java'), '-ea', '-cp', str(classes), 'DepthCheck'], check=True)

    def test_homebar_swipe_and_dismiss_reflow_contracts(self):
        module.apply(self.root, self.root / 'result')
        base = self.repo / 'quickstep/src/com/android/quickstep'
        consumer = (base / 'inputconsumers/OtherActivityInputConsumer.java').read_text()
        swipe_handler = (base / 'AbsSwipeUpHandler.java').read_text()
        anim_mgr = (base / 'TaskAnimationManager.java').read_text()
        dismiss_utils = (base / 'views/RecentsDismissUtils.kt').read_text()
        task_view = (base / 'views/TaskView.kt').read_text()
        simulator = (base / 'util/TaskViewSimulator.java').read_text()
        chip = (base / 'views/IconAppChipView.kt').read_text()
        recents = (base / 'views/RecentsView.java').read_text()
        recents_activity = (base / 'RecentsActivity.java').read_text()
        recents_utils = (base / 'views/RecentsViewUtils.kt').read_text()
        dismiss_tc = (self.repo / 'quickstep/src/com/android/launcher3/uioverrides/touchcontrollers/TaskViewDismissTouchController.kt').read_text()

        # Issue #2: deferred velocity preservation, Home touch-slop pause threshold, immediate
        # RecentsView attachment over Home, non-fling upward over Home -> RECENTS, preserving
        # the active Home page when dismissing Recents, and setWillFinishToHome(true) before
        # finishing 3P Home transition.
        self.assertIn('ViewConfiguration.get(base).getScaledTouchSlop()', consumer)
        self.assertIn('mMotionPauseDetector.setDisallowPause(true);\n                    mMotionPauseDetector.addPosition(ev);', consumer)
        self.assertIn('else if (isRunningOverHome()', swipe_handler)
        self.assertIn('boolean isDownwardFlingOverHome = isRunningOverHome()', swipe_handler)
        self.assertIn('&& runningTaskIndex >= 0\n                    && !destinationPage.equals(runningTaskIndex);', swipe_handler)
        self.assertIn('if (isRunningOverHome() && velocity.y > thresholdSpeed * 0.5f) {', swipe_handler)
        self.assertIn('return velocity.y <= 0 && mCanSlowSwipeGoHome ? RECENTS : LAST_TASK;', swipe_handler)
        self.assertIn('EXTRA_RETURN_FROM_WORKSPACE', recents_activity)
        self.assertIn('Intent homeIntent = new Intent(baseHomeIntent);', recents_activity)
        self.assertIn('if (mController != null) {\n                                mController.setWillFinishToHome(true);', anim_mgr)

        # Issue #3: continuous deck visuals during dismiss reflow, parallel reflow without
        # vertical-velocity injection, no horizontal neighbor slam, and post-relayout refresh.
        self.assertIn('if (takuDeckActive) updateTakuDeckVisuals() else applyTranslationX()', task_view)
        self.assertIn('float effectiveOffset = recentsViewScroll.value + taskPrimaryTranslation.value;', simulator)
        self.assertIn('appTitle?.visibility = if (titleAlpha > 0f) VISIBLE else INVISIBLE', chip)
        self.assertIn('passDriverVelocity = !recentsView.isTakuDeck', dismiss_utils)
        self.assertIn('reflowSpringSet.addStartListener { taskViewSpringAnimation.start() }', dismiss_utils)
        self.assertIn('!reflowSplitFromDesktopTile && !recentsView.isTakuDeck && dismissedTaskView != null', dismiss_utils)
        self.assertIn('dispatchScrollChanged()\n                updateCurveProperties()', dismiss_utils)
        self.assertIn('recentsView.mTaskViewsDismissPrimaryTranslations.getOrDefault(taskView, 0)', recents_utils)
        self.assertIn('deckShift = Math.round(com.android.quickstep.util.TakuRecentsDepth', recents)

        # Issue #4 explicitly untouched: upstream magnetic detach logic in TaskViewDismissTouchController.
        self.assertNotIn('isTakuDeck', dismiss_tc.split('onDragStart')[1].split('translationZ')[0])

        # Execute the exact extracted non-fling decision branch from AbsSwipeUpHandler.java.
        start = swipe_handler.index('if (isRunningOverHome()) {')
        branch = swipe_handler[start:swipe_handler.index('\n    }', start)]
        end_target_check = self.root / 'EndTargetCheck.java'
        end_target_check.write_text("""
class EndTargetCheck {
    enum Target { HOME, RECENTS, LAST_TASK }
    static final Target HOME = Target.HOME, RECENTS = Target.RECENTS, LAST_TASK = Target.LAST_TASK;
    record Vec(float y) {}
    boolean overHome;
    boolean isRunningOverHome() { return overHome; }
    Target getHomeTarget() { return HOME; }
    Target decide(Vec velocity, boolean mCanSlowSwipeGoHome) {
        """ + branch + """
    }
    public static void main(String[] args) {
        EndTargetCheck c = new EndTargetCheck();
        // Over 3P Home: slow upward/stopped swipe past threshold opens RECENTS; downward cancels.
        c.overHome = true;
        assert c.decide(new Vec(-0.1f), true) == RECENTS;
        assert c.decide(new Vec(0.0f), true) == RECENTS;
        assert c.decide(new Vec(0.1f), true) == LAST_TASK;
        assert c.decide(new Vec(-0.1f), false) == LAST_TASK;
        // Over normal apps: unchanged upstream behavior.
        c.overHome = false;
        assert c.decide(new Vec(-0.1f), true) == HOME;
        assert c.decide(new Vec(0.0f), true) == LAST_TASK;
        assert c.decide(new Vec(-0.1f), false) == LAST_TASK;
    }
}
""")
        subprocess.run([self.java_tool('java'), '-ea', str(end_target_check)], check=True)


if __name__ == '__main__':
    unittest.main()
