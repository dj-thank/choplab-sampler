import io
import json
from pathlib import Path
import tempfile
import unittest
import urllib.error
from unittest.mock import patch

from scripts.prepare_media_tools import FFMPEG_SHA256, REQUIRED_FILES, TOOL_VERSIONS, cache_valid, digest, download, fetch


class MediaToolsCacheTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        for name in REQUIRED_FILES:
            (self.root / name).write_bytes(name.encode('ascii'))
        self.pin = {'windows': {'filename': 'qjs.exe', 'bytes': 7, 'sha256': digest(self.root/'qjs.exe')},
                    'license': {'filename': 'QuickJS-LICENSE.txt', 'bytes': len(b'QuickJS-LICENSE.txt'), 'sha256': digest(self.root/'QuickJS-LICENSE.txt')}}
        self.addCleanup(patch.stopall)
        patch('scripts.prepare_media_tools.QUICKJS_PIN', self.pin).start()
        patch('scripts.prepare_media_tools.YTDLP_SHA256', digest(self.root / 'yt-dlp.exe')).start()
        patch('scripts.prepare_media_tools.YTDLP_LICENSE_SHA256', digest(self.root / 'yt-dlp-LICENSE.txt')).start()
        self.manifest = dict(TOOL_VERSIONS, quickjsSource=self.pin, ffmpegArchiveSha256=FFMPEG_SHA256,
                             sha256={name: digest(self.root/name) for name in REQUIRED_FILES})
        self.write()

    def write(self):
        (self.root/'runtime.json').write_text(json.dumps(self.manifest), encoding='utf-8')

    def test_exact_versions_and_hashes_pass(self):
        self.assertTrue(cache_valid(self.root))

    def test_empty_or_incomplete_hash_manifest_fails(self):
        self.manifest['sha256'] = {}
        self.write()
        self.assertFalse(cache_valid(self.root))

    def test_standard_ffmpeg_archive_must_match_the_reviewed_release(self):
        for value in (None, "0" * 64):
            with self.subTest(archive=value):
                self.manifest['ffmpegArchiveSha256'] = value
                self.write()
                self.assertFalse(cache_valid(self.root))

    def test_stale_or_ambient_version_manifest_fails(self):
        self.manifest['ffmpeg'] = 'ambient'
        self.write()
        self.assertFalse(cache_valid(self.root))

    def test_modified_binary_fails(self):
        (self.root/'qjs.exe').write_bytes(b'changed')
        self.assertFalse(cache_valid(self.root))

    def test_self_reported_new_quickjs_digest_cannot_replace_the_upstream_pin(self):
        (self.root/'qjs.exe').write_bytes(b'changed')
        self.manifest['sha256']['qjs.exe'] = digest(self.root/'qjs.exe')
        self.write()
        self.assertFalse(cache_valid(self.root))

    def test_local_manifest_cannot_replace_the_pinned_yt_dlp_digest(self):
        target = self.root / 'yt-dlp.exe'
        target.write_bytes(b'changed')
        self.manifest['sha256'][target.name] = digest(target)
        self.write()
        self.assertFalse(cache_valid(self.root))

    def test_rehashed_stale_yt_dlp_license_is_not_a_valid_cache(self):
        target = self.root / 'yt-dlp-LICENSE.txt'
        target.write_bytes(b'old license')
        self.manifest['sha256'][target.name] = digest(target)
        self.write()
        self.assertFalse(cache_valid(self.root))

    def test_missing_license_fails(self):
        (self.root/'QuickJS-LICENSE.txt').unlink()
        self.assertFalse(cache_valid(self.root))


class MediaToolsDownloadRetryTest(unittest.TestCase):
    """Upstream mirrors sometimes answer 503 or drop the connection; a bounded retry keeps CI honest."""

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.waits = []

    def opener(self, *outcomes):
        calls = []

        def open_url(url, timeout):
            calls.append((url, timeout))
            outcome = outcomes[min(len(calls), len(outcomes)) - 1]
            if isinstance(outcome, BaseException):
                raise outcome
            return io.BytesIO(outcome)
        open_url.calls = calls
        return open_url

    @staticmethod
    def http(code):
        return urllib.error.HTTPError('https://example.invalid/tool.zip', code, 'status', {}, None)

    def test_mismatched_download_never_destroys_previous_bytes_and_repair_is_cached(self):
        target = self.root / 'tool.exe'
        target.write_bytes(b'current')
        expected = digest(target)
        target.write_bytes(b'old')
        opener = self.opener(b'broken', b'current')
        with self.assertRaisesRegex(ValueError, 'checksum mismatch'):
            download('https://example.invalid/tool.exe', target, opener=opener, expected_sha256=expected)
        self.assertEqual(b'old', target.read_bytes())
        self.assertEqual([target], list(self.root.iterdir()))
        for _ in range(2):
            download('https://example.invalid/tool.exe', target, opener=opener, expected_sha256=expected)
        self.assertEqual(b'current', target.read_bytes())
        self.assertEqual(2, len(opener.calls))
        self.assertEqual([target], list(self.root.iterdir()))

    def test_transient_answers_are_retried_with_growing_waits(self):
        opener = self.opener(self.http(503), urllib.error.URLError('reset'), b'tool bytes')
        target = self.root / 'tool.zip'
        download('https://example.invalid/tool.zip', target, opener=opener, wait=2.0, sleep=self.waits.append)
        self.assertEqual(b'tool bytes', target.read_bytes())
        self.assertEqual(3, len(opener.calls))
        self.assertEqual([2.0, 4.0], self.waits)
        self.assertFalse((self.root / 'tool.zip.part').exists())

    def test_permanent_answer_fails_at_once_and_leaves_no_file(self):
        opener = self.opener(self.http(404))
        target = self.root / 'tool.zip'
        with self.assertRaises(urllib.error.HTTPError):
            download('https://example.invalid/tool.zip', target, opener=opener, sleep=self.waits.append)
        self.assertEqual(1, len(opener.calls))
        self.assertEqual([], self.waits)
        self.assertEqual([], list(self.root.iterdir()))

    def test_retries_are_bounded(self):
        opener = self.opener(self.http(503))
        with self.assertRaises(urllib.error.HTTPError):
            fetch('https://example.invalid/SHASUMS', opener=opener, attempts=3, sleep=self.waits.append)
        self.assertEqual(3, len(opener.calls))
        self.assertEqual(2, len(self.waits))

    def test_interrupted_stream_never_looks_complete(self):
        class Broken(io.RawIOBase):
            def readable(self):
                return True

            def readinto(self, buffer):
                raise ConnectionResetError('peer closed mid-file')

        target = self.root / 'tool.zip'
        opener_calls = []

        def open_url(url, timeout):
            opener_calls.append(url)
            return io.BufferedReader(Broken()) if len(opener_calls) == 1 else io.BytesIO(b'whole file')
        download('https://example.invalid/tool.zip', target, opener=open_url, sleep=self.waits.append)
        self.assertEqual(b'whole file', target.read_bytes())
        self.assertEqual(2, len(opener_calls))
        self.assertFalse((self.root / 'tool.zip.part').exists())
