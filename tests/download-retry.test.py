#!/usr/bin/env python3
"""Transient downloads recover; permanent errors and bad JAR inputs fail closed."""
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import urllib.error

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
from download_retry import download, source


def http_error(code, headers=None):
    return urllib.error.HTTPError('https://example.invalid/input', code, 'test', headers or {}, None)


class MavenMirrorTest(unittest.TestCase):
    CENTRAL = 'https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar'

    def test_mirror_replaces_only_the_maven_central_prefix(self):
        with patch.dict('os.environ', {'TAKU_MAVEN_MIRROR': 'https://mirror.example/maven2/'}):
            self.assertEqual(source(self.CENTRAL), 'https://mirror.example/maven2/org/json/json/20240303/json-20240303.jar')
            other = 'https://android.googlesource.com/platform/build/+/x/key?format=TEXT'
            self.assertEqual(source(other), other)

    def test_a_plain_http_mirror_is_refused(self):
        with patch.dict('os.environ', {'TAKU_MAVEN_MIRROR': 'http://mirror.example/maven2'}):
            with self.assertRaises(ValueError):
                source(self.CENTRAL)


class DownloadRetryTest(unittest.TestCase):
    def test_transient_http_errors_recover(self):
        for code in (429, 503):
            with self.subTest(code=code), patch('urllib.request.urlopen', side_effect=[
                http_error(code), io.BytesIO(b'pinned bytes')
            ]) as request, patch('download_retry.time.sleep') as sleep:
                self.assertEqual(download('https://example.invalid/input'), b'pinned bytes')
                self.assertEqual(request.call_count, 2)
                sleep.assert_called_once_with(1)

    def test_timeout_recovers(self):
        with patch('urllib.request.urlopen', side_effect=[TimeoutError(), io.BytesIO(b'ok')]), \
                patch('download_retry.time.sleep'):
            self.assertEqual(download('https://example.invalid/input'), b'ok')

    def test_permanent_http_error_not_retried(self):
        with patch('urllib.request.urlopen', side_effect=http_error(404)) as request, \
                patch('download_retry.time.sleep') as sleep:
            with self.assertRaises(urllib.error.HTTPError):
                download('https://example.invalid/input')
            self.assertEqual(request.call_count, 1)
            sleep.assert_not_called()

    def test_rate_limit_is_bounded_and_failure_propagates(self):
        with patch('urllib.request.urlopen', side_effect=http_error(429, {'Retry-After': '3600'})) as request, \
                patch('download_retry.time.sleep') as sleep:
            with self.assertRaises(urllib.error.HTTPError):
                download('https://example.invalid/input')
            self.assertEqual(request.call_count, 4)
            self.assertEqual([c.args[0] for c in sleep.call_args_list], [30, 30, 30])

    def test_bad_jar_bytes_after_retry_are_not_written(self):
        script = (ROOT / 'system/assistant/test-proactive-events-host.sh').read_text()
        fetch = script.split("<<'PY'\n", 1)[1].split('\nPY', 1)[0]
        with tempfile.TemporaryDirectory() as folder, \
                patch.object(sys, 'argv', ['-', str(Path(folder) / 'dependency.jar')]), \
                patch('urllib.request.urlopen', side_effect=[http_error(429), io.BytesIO(b'bad')]), \
                patch('download_retry.time.sleep'):
            with self.assertRaises(AssertionError):
                exec(compile(fetch, 'proactive-jar-download', 'exec'), {})
            self.assertEqual(list(Path(folder).iterdir()), [])


class PinnedJarConcurrencyTest(unittest.TestCase):
    """Side-by-side checks all find a cold cache and fetch the jar at once."""

    def test_concurrent_cold_cache_writers_all_succeed(self):
        import hashlib
        import os
        import threading
        import pinned_json_jar

        data = b'pinned jar bytes'
        digest = hashlib.sha256(data).hexdigest()
        writers = 4
        barrier = threading.Barrier(writers)
        real_replace = os.replace

        def replace_after_all_wrote(src, dst):
            barrier.wait(timeout=10)  # every writer has its file written before any rename
            real_replace(src, dst)

        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'cache' / 'json.jar'
            errors, results = [], []

            def run():
                try:
                    results.append(pinned_json_jar.ensure(path, 'https://example.invalid/json.jar', digest))
                except BaseException as error:  # noqa: BLE001 - reported below
                    errors.append(error)

            with patch('pinned_json_jar.download', return_value=data), \
                    patch('pinned_json_jar.os.replace', side_effect=replace_after_all_wrote):
                threads = [threading.Thread(target=run) for _ in range(writers)]
                for thread in threads:
                    thread.start()
                for thread in threads:
                    thread.join(timeout=20)
            self.assertEqual(errors, [])
            self.assertEqual(results, [path] * writers)
            self.assertEqual(path.read_bytes(), data)
            self.assertEqual(sorted(p.name for p in path.parent.iterdir()), ['json.jar'])

    def test_a_mismatched_download_leaves_no_file(self):
        import pinned_json_jar

        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'json.jar'
            with patch('pinned_json_jar.download', return_value=b'other bytes'), self.assertRaises(SystemExit):
                pinned_json_jar.ensure(path, 'https://example.invalid/json.jar', '0' * 64)
            self.assertEqual(list(Path(tmp).iterdir()), [])


if __name__ == '__main__':
    unittest.main()
