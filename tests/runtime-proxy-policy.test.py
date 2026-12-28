#!/usr/bin/env python3
"""Exercise proxy ownership migration with isolated files and a stub package manager."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = (ROOT / 'image/runtime/start').read_text()
BLOCK = SOURCE[SOURCE.index('        proxy=/data/local/agentos/network-proxy'):SOURCE.index('        # Retry the same product bindings')]
DEFAULT = 'http://127.0.0.1:7890'
ADOPTED = 'private/.network-proxy-adopted'
LISTENER = 'private/.notification-listener-initialized'
LAUNCHER = (ROOT / 'adapters/codex-runtime/codex').read_text()
ROUTE = LAUNCHER[LAUNCHER.index('taku_proxy='):LAUNCHER.index('mkdir -p "$CODEX_HOME"')]

class ProxyPolicyTest(unittest.TestCase):
    def check_policy(self, installed, current, marked, expected, expected_marker, prepare=lambda root: None):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            proxy, marker = root / 'network-proxy', root / 'network-proxy.auto'
            if current is not None:
                proxy.write_text(current + '\n')
            if marked:
                marker.touch()
            prepare(root)
            script = 'set -eu\npm() { printf "%s\\n" "$PACKAGES"; }; log() { :; };\n' + BLOCK.replace('/data/local/agentos', tmp)
            result = subprocess.run(['sh', '-c', script], env={**os.environ, 'PACKAGES': 'package:com.follow.clash' if installed else ''}, capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(proxy.read_text().strip() if proxy.exists() else None, expected)
            self.assertEqual(marker.exists(), expected_marker)
            self.assertEqual((root / ADOPTED).exists(), installed)

    @staticmethod
    def adopted(root):
        (root / 'private').mkdir()
        (root / ADOPTED).touch()

    @staticmethod
    def listener_initialized(seconds_after_proxy):
        """A phone that ran an image from 2026-12-24 or later, that long after the proxy was written."""
        def prepare(root):
            (root / 'private').mkdir()
            (root / LISTENER).touch()
            written = (root / 'network-proxy').stat().st_mtime
            os.utime(root / LISTENER, (written + seconds_after_proxy,) * 2)
        return prepare

    def test_new_automatic_setting(self):
        self.check_policy(True, None, False, DEFAULT, True)
    def test_absent_system_app_does_not_create_setting(self):
        self.check_policy(False, None, False, None, False)
    def test_automatic_setting_is_removed_with_system_app(self):
        self.check_policy(False, DEFAULT, True, None, False)
    def test_automatic_setting_is_kept_with_system_app(self):
        self.check_policy(True, DEFAULT, True, DEFAULT, True)
    def test_upgrade_marks_the_setting_an_older_image_wrote(self):
        self.check_policy(True, DEFAULT, False, DEFAULT, True)
        self.check_policy(True, DEFAULT, False, DEFAULT, True, self.listener_initialized(60))
    def test_upgrade_keeps_a_setting_written_since_images_mark_their_own(self):
        self.check_policy(True, DEFAULT, False, DEFAULT, False, self.listener_initialized(-60))
    def test_upgrade_keeps_any_other_setting(self):
        self.check_policy(True, 'http://127.0.0.1:8888', False, 'http://127.0.0.1:8888', False)
        self.check_policy(True, 'http://localhost:7890', False, 'http://localhost:7890', False)
    def test_after_the_upgrade_an_unmarked_setting_is_the_owners(self):
        self.check_policy(True, DEFAULT, False, DEFAULT, False, self.adopted)
    def test_unmarked_setting_survives_without_system_app(self):
        self.check_policy(False, DEFAULT, False, DEFAULT, False)
    def test_manual_override_releases_automatic_ownership(self):
        for installed in (False, True):
            with self.subTest(installed=installed):
                self.check_policy(installed, 'http://127.0.0.1:8888', True, 'http://127.0.0.1:8888', False)

class CodexRouteTest(unittest.TestCase):
    def route(self, setting, resolved=None):
        with tempfile.TemporaryDirectory() as tmp:
            if setting is not None:
                (Path(tmp) / 'network-proxy').write_text(setting + '\n')
            script = ROUTE.replace('/data/local/agentos', tmp) + 'printf "%s|%s" "${HTTPS_PROXY-}" "${NO_PROXY-}"'
            env = {'PATH': os.environ['PATH'], **({} if resolved is None else {'TAKU_NETWORK_PROXY': resolved})}
            result = subprocess.run(['sh', '-c', script], env=env, capture_output=True, text=True)
            self.assertEqual((result.returncode, result.stderr), (0, ''))
            return result.stdout

    def test_the_route_the_broker_resolved_wins_over_the_file(self):
        self.assertEqual(self.route(DEFAULT, ''), '|')
        self.assertEqual(self.route(None, DEFAULT), DEFAULT + '|127.0.0.1,localhost')
    def test_a_shell_run_reads_the_setting(self):
        self.assertEqual(self.route(DEFAULT), DEFAULT + '|127.0.0.1,localhost')
        self.assertEqual(self.route(None), '|')

if __name__ == '__main__':
    unittest.main()
