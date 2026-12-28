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
        self.assertIn('if (isRunningOverHome() && !allowPendingTargetsOverHome) {', swipe_handler)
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
        self.assertIn('final boolean useTakuDeckBounds = isTakuDeck() && !showAsGrid;', recents)
        self.assertIn('taskView.getMatrix().mapRect(mTempRectF);', recents)

        # Issue #4 explicitly untouched: upstream magnetic detach logic in TaskViewDismissTouchController.
        self.assertNotIn('isTakuDeck', dismiss_tc.split('onDragStart')[1].split('translationZ')[0])

        # Execute the complete patched calculateEndTargetForFlingY, calculateEndTargetForNonFling,
        # isRunningOverHome and isScrollingToNewTask methods from AbsSwipeUpHandler.java.
        start = swipe_handler.index('    private GestureEndTarget calculateEndTargetForFlingY(')
        end = swipe_handler.index('\n    /**\n     * Sets whether a slow swipe', start)
        decision_methods = swipe_handler[start:end]
        end_target_check = self.root / 'EndTargetCheck.java'
        end_target_check.write_text("""
class EndTargetCheck {
    enum GestureEndTarget { HOME, RECENTS, NEW_TASK, LAST_TASK }
    static final GestureEndTarget HOME = GestureEndTarget.HOME;
    static final GestureEndTarget RECENTS = GestureEndTarget.RECENTS;
    static final GestureEndTarget NEW_TASK = GestureEndTarget.NEW_TASK;
    static final GestureEndTarget LAST_TASK = GestureEndTarget.LAST_TASK;

    static final class PointF {
        final float x, y;
        PointF(float x, float y) { this.x = x; this.y = y; }
    }
    static final class ActiveGestureLog {
        static final class CompoundString {
            static CompoundString newEmptyString() { return new CompoundString(); }
            CompoundString append(String fmt, Object... args) { return this; }
            CompoundString append(CompoundString other) { return this; }
        }
    }
    static final class R {
        static final class dimen { static final int quickstep_fling_threshold_speed = 1; }
    }
    static final class Resources {
        float thresholdSpeed = 1.0f;
        float getDimension(int id) { return thresholdSpeed; }
    }
    static final class Context {
        final Resources res = new Resources();
        Resources getResources() { return res; }
    }
    static final class RunningTask {
        boolean home;
        boolean isHomeTask() { return home; }
    }
    static final class GestureState {
        RunningTask runningTask = new RunningTask();
        RunningTask getRunningTask() { return runningTask; }
    }
    static final class RecentsViewStub {
        int runningTaskIndex = -1;
        int nextPage = 0;
        int destinationPage = 0;
        int getRunningTaskIndex() { return runningTaskIndex; }
        int getNextPage() { return nextPage; }
        int getDestinationPage() { return destinationPage; }
    }

    final Context mContext = new Context();
    final GestureState mGestureState = new GestureState();
    RecentsViewStub mRecentsView = new RecentsViewStub();
    boolean mTargetsReady;
    boolean mContinuingLastGesture;
    boolean mIsLikelyToStartNewTask;
    boolean mIsMotionPaused;
    boolean mCanSlowSwipeGoHome;

    boolean hasTargets() { return mTargetsReady; }
    GestureEndTarget getHomeTarget() { return HOME; }

""" + decision_methods + """

    static void expect(GestureEndTarget actual, GestureEndTarget expected, String label) {
        if (actual != expected) {
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        EndTargetCheck c = new EndTargetCheck();
        ActiveGestureLog.CompoundString reason = ActiveGestureLog.CompoundString.newEmptyString();
        float thresh = c.mContext.res.thresholdSpeed;

        // 1. Fresh vertical Home swipe with warm RecentsView BEFORE and AFTER targets arrive.
        c.mGestureState.runningTask.home = true;
        c.mRecentsView.runningTaskIndex = -1;
        c.mRecentsView.nextPage = 0;
        c.mContinuingLastGesture = false;
        c.mIsLikelyToStartNewTask = false;
        c.mIsMotionPaused = false;
        c.mCanSlowSwipeGoHome = true;

        for (boolean ready : new boolean[] { false, true }) {
            c.mTargetsReady = ready;
            String tag = ready ? "targets-ready" : "targets-pending";
            // Vela's exact case: Home running, no pause, minSwipeMet=true, no horizontal slop,
            // vx=0, vy=-0.25*thresh -> must open RECENTS, never NEW_TASK.
            expect(c.calculateEndTargetForNonFling(new PointF(0f, -0.25f * thresh), false, reason),
                    RECENTS, "vertical slow swipe up over Home (" + tag + ")");
            expect(c.calculateEndTargetForNonFling(new PointF(0f, 0f), false, reason),
                    RECENTS, "stopped upward swipe over Home (" + tag + ")");
            // Slight horizontal wobble during vertical swipe (including stopped lift jitter) still opens RECENTS.
            expect(c.calculateEndTargetForNonFling(new PointF(0.05f * thresh, -0.25f * thresh), true, reason),
                    RECENTS, "vertical swipe with minor horizontal drift (" + tag + ")");
            expect(c.calculateEndTargetForNonFling(new PointF(0.05f * thresh, 0f), true, reason),
                    RECENTS, "stopped vertical swipe with tiny horizontal lift jitter (" + tag + ")");
            // Downward cancel or short swipe below minSwipe stays on Home (LAST_TASK).
            expect(c.calculateEndTargetForNonFling(new PointF(0f, 0.25f * thresh), false, reason),
                    LAST_TASK, "downward non-fling cancel over Home (" + tag + ")");
            c.mCanSlowSwipeGoHome = false;
            expect(c.calculateEndTargetForNonFling(new PointF(0f, -0.25f * thresh), false, reason),
                    LAST_TASK, "short swipe below minSwipe over Home (" + tag + ")");
            c.mCanSlowSwipeGoHome = true;
            // Direct fast upward fling over Home goes HOME (Desktop 1); downward fling cancels.
            expect(c.calculateEndTargetForFlingY(new PointF(0f, -1.5f * thresh), -1.5f * thresh, reason),
                    HOME, "fast vertical fling up over Home (" + tag + ")");
            expect(c.calculateEndTargetForFlingY(new PointF(0f, 1.5f * thresh), 1.5f * thresh, reason),
                    LAST_TASK, "fast downward fling cancel over Home (" + tag + ")");
        }

        // 2. Preserve horizontal quick-switch over Home while targets are pending.
        c.mTargetsReady = false;
        c.mContinuingLastGesture = false;
        c.mIsMotionPaused = false;
        c.mIsLikelyToStartNewTask = true;
        expect(c.calculateEndTargetForNonFling(new PointF(0.1f * thresh, 0f), true, reason),
                NEW_TASK, "horizontal quick-switch angle over Home (pending targets)");
        c.mIsLikelyToStartNewTask = false;
        expect(c.calculateEndTargetForNonFling(new PointF(1.5f * thresh, -0.2f * thresh), true, reason),
                NEW_TASK, "horizontal flingX over Home (pending targets)");
        expect(c.calculateEndTargetForNonFling(new PointF(0.5f * thresh, -0.1f * thresh), true, reason),
                NEW_TASK, "horizontal-dominant drag over Home (pending targets)");
        expect(c.calculateEndTargetForFlingY(new PointF(2.0f * thresh, -1.2f * thresh), -1.2f * thresh, reason),
                NEW_TASK, "horizontal-dominant diagonal fling over Home (pending targets)");

        // 3. Preserve real continuation gesture over Home when targets are absent.
        c.mTargetsReady = false;
        c.mContinuingLastGesture = true;
        c.mIsLikelyToStartNewTask = false;
        expect(c.calculateEndTargetForNonFling(new PointF(0f, -0.25f * thresh), false, reason),
                NEW_TASK, "real continuation gesture over Home");

        // 4. Motion pause over Home: pause -> RECENTS, downward cancel -> LAST_TASK.
        c.mContinuingLastGesture = false;
        c.mIsMotionPaused = true;
        for (boolean ready : new boolean[] { false, true }) {
            c.mTargetsReady = ready;
            expect(c.calculateEndTargetForNonFling(new PointF(0f, 0f), false, reason),
                    RECENTS, "motion paused over Home");
            expect(c.calculateEndTargetForNonFling(new PointF(0f, 0.6f * thresh), false, reason),
                    LAST_TASK, "motion paused downward cancel over Home");
        }
        c.mIsMotionPaused = false;

        // 5. Over normal apps: unchanged upstream behavior before and after targets arrive.
        c.mGestureState.runningTask.home = false;
        c.mTargetsReady = false;
        expect(c.calculateEndTargetForNonFling(new PointF(0f, -0.25f * thresh), false, reason),
                NEW_TASK, "non-Home pending targets keeps upstream NEW_TASK");
        c.mTargetsReady = true;
        c.mRecentsView.runningTaskIndex = 0;
        c.mRecentsView.nextPage = 0;
        expect(c.calculateEndTargetForNonFling(new PointF(0f, -0.25f * thresh), false, reason),
                HOME, "non-Home slow swipe up -> HOME");
        expect(c.calculateEndTargetForNonFling(new PointF(0f, 0f), false, reason),
                LAST_TASK, "non-Home stopped swipe -> LAST_TASK");
        c.mCanSlowSwipeGoHome = false;
        expect(c.calculateEndTargetForNonFling(new PointF(0f, -0.25f * thresh), false, reason),
                LAST_TASK, "non-Home short swipe -> LAST_TASK");
        c.mRecentsView.nextPage = 1;
        expect(c.calculateEndTargetForNonFling(new PointF(0f, -0.25f * thresh), false, reason),
                NEW_TASK, "non-Home scrolled to next page -> NEW_TASK");
    }
}
""")
        subprocess.run([self.java_tool('java'), '-ea', str(end_target_check)], check=True)

        # Execute the exact patched recalculateTaskViewScreenEdgeIntersections() from
        # RecentsView.java against TakuRecentsDepth at rest, during scrolling, and in grid mode.
        edge_start = recents.index('    private void recalculateTaskViewScreenEdgeIntersections() {')
        edge_end = recents.index('\n    protected OverviewActionsView getActionsView()', edge_start)
        edge_method = recents[edge_start:edge_end]
        depth_src = self.repo / 'quickstep/src/com/android/quickstep/util/TakuRecentsDepth.java'
        edge_check = self.root / 'EdgeIntersectionCheck.java'
        edge_check.write_text("""
import com.android.quickstep.util.TakuRecentsDepth;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

class EdgeIntersectionCheck {
    static final class RectF {
        float left, top, right, bottom;
        void set(float l, float t, float r, float b) { left = l; top = t; right = r; bottom = b; }
        void offset(float dx, float dy) { left += dx; top += dy; right += dx; bottom += dy; }
    }
    static final class Matrix {
        float scaleX = 1f, scaleY = 1f, pivotX = 0f, pivotY = 0f, tx = 0f, ty = 0f;
        void mapRect(RectF r) {
            float l = pivotX + (r.left - pivotX) * scaleX + tx;
            float t = pivotY + (r.top - pivotY) * scaleY + ty;
            float ri = pivotX + (r.right - pivotX) * scaleX + tx;
            float b = pivotY + (r.bottom - pivotY) * scaleY + ty;
            r.set(Math.min(l, ri), Math.min(t, b), Math.max(l, ri), Math.max(t, b));
        }
    }
    static final class TaskView {
        int left, top, width, height;
        float offsetAdj, sizeAdj = 1f;
        final Matrix matrix = new Matrix();
        boolean intersectsEdge;
        int getLeft() { return left; }
        int getTop() { return top; }
        int getWidth() { return width; }
        int getHeight() { return height; }
        Matrix getMatrix() { return matrix; }
        float getOffsetAdjustment(boolean grid) { return offsetAdj; }
        float getSizeAdjustment(boolean fs) { return sizeAdj; }
        void onIntersectScreenEdgeChanged(boolean intersects) { intersectsEdge = intersects; }
    }
    static final class TaskViews {
        final List<TaskView> items = new ArrayList<>();
        void forEachWithIndexInParent(BiConsumer<Integer, TaskView> fn) {
            for (int i = 0; i < items.size(); i++) fn.accept(i, items.get(i));
        }
    }
    static final class RecentsPagedOrientationHandler {
        int getMeasuredSize(EdgeIntersectionCheck v) { return v.viewportWidth; }
        int getMeasuredSize(TaskView tv) { return tv.width; }
        int getPrimaryScroll(EdgeIntersectionCheck v) { return v.scrollX; }
        int getChildStart(TaskView tv) { return tv.left; }
        float getPrimaryValue(float x, float y) { return x; }
    }

    final RecentsPagedOrientationHandler orientation = new RecentsPagedOrientationHandler();
    final RectF mTempRectF = new RectF();
    final TaskViews taskViews = new TaskViews();
    int viewportWidth = 1080;
    int scrollX = 0;
    boolean gridMode = false;
    boolean fullscreenMode = false;
    boolean deckMode = true;

    RecentsPagedOrientationHandler getPagedOrientationHandler() { return orientation; }
    boolean showAsGrid() { return gridMode; }
    boolean showAsFullscreen() { return fullscreenMode; }
    boolean isTakuDeck() { return deckMode; }
    TaskViews getTaskViews() { return taskViews; }

""" + edge_method + """

    static void updateDeckTransforms(EdgeIntersectionCheck v, int[] pageScrolls, float cardW, float density) {
        for (int i = 0; i < v.taskViews.items.size(); i++) {
            TaskView tv = v.taskViews.items.get(i);
            float offset = pageScrolls[i] - v.scrollX;
            float rearDist = TakuRecentsDepth.rearDistance(offset, cardW, density);
            float scale = TakuRecentsDepth.scale(rearDist, 0f);
            float shift = TakuRecentsDepth.deckTranslationX(offset, cardW, density, 0f);
            tv.matrix.pivotX = tv.width * 0.5f;
            tv.matrix.pivotY = tv.height * 0.5f;
            tv.matrix.scaleX = scale;
            tv.matrix.scaleY = scale;
            tv.matrix.tx = shift;
        }
    }

    static void expect(boolean actual, boolean expected, String label) {
        if (actual != expected) {
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        EdgeIntersectionCheck v = new EdgeIntersectionCheck();
        int viewport = 1080;
        int cardW = 730;
        int cardH = 1500;
        float density = 2.625f;
        int stride = Math.round(TakuRecentsDepth.stride(cardW, density)); // 599
        int centerLeft = (viewport - cardW) / 2; // 175
        // 4 cards (indices 0..3), center card at index 2 (scroll = 0).
        int[] pageScrolls = new int[] { -2 * stride, -stride, 0, stride };
        for (int ps : pageScrolls) {
            TaskView tv = new TaskView();
            tv.left = centerLeft + ps;
            tv.width = cardW;
            tv.height = cardH;
            v.taskViews.items.add(tv);
        }

        // 1. Portrait deck at rest on index 2 (scrollX = 0, screen = [0, 1080]):
        //    index 0 (2nd rear): layout [-1023, -293], transformed [-48, 624] -> intersects left edge!
        //    index 1 (1st rear): layout [-424, 306], transformed [64, 764] -> strictly inside!
        //    index 2 (center): [175, 905] -> strictly inside!
        //    index 3 (right): [774, 1504] -> intersects right edge!
        v.scrollX = 0;
        updateDeckTransforms(v, pageScrolls, cardW, density);
        v.recalculateTaskViewScreenEdgeIntersections();
        expect(v.taskViews.items.get(0).intersectsEdge, true, "at rest: 2nd rear card crosses left edge");
        expect(v.taskViews.items.get(1).intersectsEdge, false, "at rest: 1st rear card is inside screen");
        expect(v.taskViews.items.get(2).intersectsEdge, false, "at rest: center card is inside screen");
        expect(v.taskViews.items.get(3).intersectsEdge, true, "at rest: right card crosses right edge");

        // 2. Scrolling right toward rear cards (scrollX = -300, screen = [-300, 780]):
        //    index 0 enters viewport completely ([-290.7, 392.9]) -> false;
        //    index 2 ([175, 905]) now crosses screenEnd=780 -> true.
        v.scrollX = -300;
        updateDeckTransforms(v, pageScrolls, cardW, density);
        v.recalculateTaskViewScreenEdgeIntersections();
        expect(v.taskViews.items.get(0).intersectsEdge, false, "scroll right -300: 2nd rear card fully inside");
        expect(v.taskViews.items.get(1).intersectsEdge, false, "scroll right -300: 1st rear card fully inside");
        expect(v.taskViews.items.get(2).intersectsEdge, true, "scroll right -300: center card crosses right edge");

        // 3. Scrolling left toward newer card (scrollX = +300, screen = [300, 1380]):
        //    index 0 (transformed [193.1, 856.7]) still crosses screenStart=300 -> true;
        //    index 1 (transformed [309.1, 992.7]) stays inside [300, 1380] -> false.
        v.scrollX = 300;
        updateDeckTransforms(v, pageScrolls, cardW, density);
        v.recalculateTaskViewScreenEdgeIntersections();
        expect(v.taskViews.items.get(0).intersectsEdge, true, "scroll left +300: 2nd rear card still crosses left edge");
        expect(v.taskViews.items.get(1).intersectsEdge, false, "scroll left +300: 1st rear card inside screen");

        // 4. Scrolled one full page to index 3 (scrollX = stride):
        //    index 1 becomes the 2nd rear card and crosses left edge -> true;
        //    index 2 becomes the 1st rear card and stays inside -> false.
        v.scrollX = stride;
        updateDeckTransforms(v, pageScrolls, cardW, density);
        v.recalculateTaskViewScreenEdgeIntersections();
        expect(v.taskViews.items.get(1).intersectsEdge, true, "scrolled to page 3: new 2nd rear card crosses left edge");
        expect(v.taskViews.items.get(2).intersectsEdge, false, "scrolled to page 3: new 1st rear card inside screen");

        // 5. Un-laid-out view guard (width == 0) clears exclusion safely.
        TaskView unlaid = new TaskView();
        unlaid.left = 0; unlaid.width = 0; unlaid.height = 0;
        unlaid.intersectsEdge = true;
        v.taskViews.items.add(unlaid);
        v.recalculateTaskViewScreenEdgeIntersections();
        expect(unlaid.intersectsEdge, false, "un-laid-out TaskView clears edge flag");
        v.taskViews.items.remove(unlaid);

        // 6. Existing grid path preserved: ignores deck matrix and uses raw layout bounds.
        v.gridMode = true;
        v.scrollX = 0;
        updateDeckTransforms(v, pageScrolls, cardW, density);
        v.recalculateTaskViewScreenEdgeIntersections();
        expect(v.taskViews.items.get(0).intersectsEdge, false, "grid path: raw layout [-1023, -293] is offscreen");
        expect(v.taskViews.items.get(1).intersectsEdge, true, "grid path: raw layout [-424, 306] crosses left edge");
    }
}
""")
        edge_classes = self.root / 'edge_classes'
        edge_classes.mkdir()
        subprocess.run([self.java_tool('javac'), '-d', str(edge_classes), str(depth_src), str(edge_check)], check=True)
        subprocess.run([self.java_tool('java'), '-ea', '-cp', str(edge_classes), 'EdgeIntersectionCheck'], check=True)


if __name__ == '__main__':
    unittest.main()
