import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import warnings
from zipfile import ZipFile

from scripts.verify_mac_preview_archive import check_archive


class MacPreviewArchiveTest(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.archive = Path(root.name) / 'ChopLab-mac-next-preview.zip'
        self.sidecar = self.archive.with_suffix('.zip.sha256')
        self.source = 'b' * 40

    def build(self, *, duplicate=False, **override):
        values = dict(source=self.source, working_tree_dirty=False, profile='preview-next', notarized=False,
                      signing='local-ad-hoc', minimum_system_version='15.0')
        with ZipFile(self.archive, 'w') as z:
            z.writestr('manifest.json', json.dumps({**values, **override}))
            if duplicate:
                with warnings.catch_warnings():
                    warnings.filterwarnings('ignore', message='Duplicate name')
                    z.writestr('manifest.json', json.dumps(values))
        digest = hashlib.sha256(self.archive.read_bytes()).hexdigest()
        self.sidecar.write_text(f'{digest}  {self.archive.name}\n')
        return digest

    def test_checksum_compared_with_build_and_distributed_file(self):
        expected = self.build()
        self.assertEqual((expected, '15.0'), check_archive(self.archive, self.source, expected))
        alternate = self.build(minimum_system_version='14.0')
        with self.assertRaisesRegex(ValueError, 'build job'):
            check_archive(self.archive, self.source, expected)
        self.sidecar.write_text(f'{alternate}  other.zip\n')
        with self.assertRaisesRegex(ValueError, 'checksum file'):
            check_archive(self.archive, self.source, alternate)

    def test_wrong_build_hidden_by_a_matching_checksum_is_rejected(self):
        for changes in [dict(source='a' * 40), dict(working_tree_dirty=True), dict(duplicate=True),
                        dict(profile='preview'), dict(signing='developer-id'), dict(notarized=True),
                        dict(minimum_system_version='15.0.1'), dict(minimum_system_version='26.0')]:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                check_archive(self.archive, self.source, self.build(**changes))

    def test_missing_checkout_or_system_requirement_is_rejected(self):
        with self.assertRaisesRegex(ValueError, 'revision'):
            check_archive(self.archive, '', self.build(source=''))
        with self.assertRaisesRegex(RuntimeError, 'Invalid macOS version'):
            check_archive(self.archive, self.source, self.build(minimum_system_version='15.x'))
