import hashlib
import json
import os
import plistlib
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from scripts.install_mac_preview import installation_lock, install_package, require_idle, verify_for_host, verify_package


class MacPreviewInstallTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.source = self.root / 'DMG' / 'ChopLab NEXT.app'
        self.source.mkdir(parents=True)
        (self.source / 'audio.jar').write_bytes(b'new bytes')
        self.manifest = self.source.parent / 'manifest.json'
        self.manifest.write_text(json.dumps({'source': 'a' * 40, 'working_tree_dirty': False,
            'profile': 'preview-next', 'files': {'audio.jar': {'bytes': 9,
            'sha256': hashlib.sha256(b'new bytes').hexdigest()}}}))
        self.destination = self.root / 'Applications'
        self.target = self.destination / self.source.name
        self.sidecar = self.destination / '.choplab-manifests' / (self.target.name + '.json')
        self.profile = self.root / 'UserMusic'
        self.profile.mkdir()
        (self.profile / 'private-project').write_bytes(b'keep production')

    def old(self):
        self.target.mkdir(parents=True)
        (self.target / 'audio.jar').write_bytes(b'old bytes')
        self.sidecar.parent.mkdir(exist_ok=True)
        self.sidecar.write_text('old manifest preserved even if from a manual installation')

    def install(self, **kwargs):
        with patch('scripts.install_mac_preview.subprocess.run'):
            return install_package(self.source, self.manifest, self.destination, idle=kwargs.pop('idle', lambda _: None),
                                   copy_bundle=lambda a, b: shutil.copytree(a, b), **kwargs)

    def assert_current(self):
        self.assertEqual(b'new bytes', (self.target / 'audio.jar').read_bytes())
        self.assertEqual(self.manifest.read_bytes(), self.sidecar.read_bytes())
        self.assertEqual(b'keep production', (self.profile / 'private-project').read_bytes())

    def add_plist(self, identifier='com.choplab.sampler.preview.next', minimum='14.10'):
        info = self.source / 'Contents' / 'Info.plist'
        info.parent.mkdir(exist_ok=True)
        data = plistlib.dumps({'CFBundleIdentifier': identifier, 'LSMinimumSystemVersion': minimum,
                               'CFBundleShortVersionString': '0.18.0', 'CFBundleVersion': '35'})
        info.write_bytes(data)
        manifest = json.loads(self.manifest.read_text())
        manifest.update(minimum_system_version='14.10', version='0.18.0', build_number='35')
        manifest['files']['Contents/Info.plist'] = {'bytes': len(data), 'sha256': hashlib.sha256(data).hexdigest()}
        self.manifest.write_text(json.dumps(manifest))

    def test_wrong_label_or_build_refuses_before_replacing_an_app(self):
        self.old()
        self.add_plist()
        original = json.loads(self.manifest.read_text())
        for field, bad in [('version', '0.19.0'), ('build_number', '34'), ('build_number', None)]:
            self.manifest.write_text(json.dumps({**original, field: bad}))
            with self.subTest(field=field, bad=bad), self.assertRaisesRegex(RuntimeError, field):
                self.install(verify=verify_for_host)
            self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
            self.assertTrue(self.sidecar.read_text().startswith('old manifest'))

    def test_older_macos_refuses_before_install_and_preserves_both_old_files(self):
        self.old()
        self.add_plist()
        before = self.sidecar.read_bytes()
        with patch('scripts.install_mac_preview.subprocess.check_output', return_value='14.9.1\n'), \
                self.assertRaisesRegex(RuntimeError, 'Requires macOS 14.10'):
            self.install(verify=verify_for_host)
        self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
        self.assertEqual(before, self.sidecar.read_bytes())
        self.assertFalse((self.destination / '.choplab-install-lock').exists())

    def test_version_components_compare_numerically_and_check_all_three_copies(self):
        self.add_plist()
        with patch('platform.machine', return_value='arm64'), \
                patch('scripts.install_mac_preview.subprocess.check_output', return_value='14.10.0\n') as check:
            self.install(verify=verify_for_host)
        self.assertEqual(3, check.call_count)
        self.assert_current()

    def test_next_rejects_intel_unknown_and_failed_translation_probes_before_a_backup(self):
        self.add_plist()
        self.old()
        data = self.sidecar.read_bytes()
        for machine, translated in [('x86_64', '0'), ('i386', '1'), ('x86_64', ''),
                                    ('x86_64', 'unknown'), ('x86_64', OSError('cannot read sysctl'))]:
            with self.subTest(machine=machine, translated=translated), \
                    patch('platform.machine', return_value=machine), \
                    patch('scripts.install_mac_preview.subprocess.check_output', side_effect=['15.6', translated]), \
                    self.assertRaisesRegex(RuntimeError, 'Apple Silicon'):
                self.install(verify=verify_for_host)
            self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
            self.assertEqual(data, self.sidecar.read_bytes())
            self.assertEqual(b'keep production', (self.profile / 'private-project').read_bytes())
            self.assertFalse((self.destination / '.choplab-install-lock').exists())
            self.assertFalse((self.destination / '.choplab-backups').exists())

    def test_rosetta_python_on_apple_silicon_can_install_next(self):
        self.add_plist()
        with patch('platform.machine', return_value='x86_64'), \
                patch('scripts.install_mac_preview.subprocess.check_output', side_effect=['15.6', '1\n'] * 3) as probe:
            self.install(verify=verify_for_host)
        self.assert_current()
        self.assertEqual(6, probe.call_count)
        self.assertEqual(['/usr/sbin/sysctl', '-n', 'sysctl.proc_translated'], probe.call_args.args[0])

    def test_classic_preview_is_not_subject_to_the_next_cpu_requirement(self):
        self.add_plist(identifier='com.choplab.sampler.preview')
        original = json.loads(self.manifest.read_text())
        self.manifest.write_text(json.dumps({**original, 'profile': 'preview'}))
        classic = self.source.rename(self.source.parent / 'ChopLab Preview.app')
        with patch('platform.machine', return_value='x86_64'), \
                patch('scripts.install_mac_preview.subprocess.run'), \
                patch('scripts.install_mac_preview.subprocess.check_output', return_value='15.6') as probe:
            self.assertEqual('preview', verify_for_host(classic, self.manifest)['profile'])
        probe.assert_called_once()

    def test_wrong_signed_profile_or_system_requirement_and_malformed_host_are_rejected(self):
        with patch('scripts.install_mac_preview.subprocess.check_output', return_value='unknown'):
            for changes, error in [({'identifier': 'com.choplab.sampler.preview'}, 'identifier'),
                                   ({'minimum': '13.0'}, 'disagree'), ({}, 'Invalid macOS')]:
                self.add_plist(**changes)
                with self.subTest(changes=changes), self.assertRaisesRegex(RuntimeError, error):
                    self.install(verify=verify_for_host)
                self.assertFalse(self.target.exists())

    def test_first_install_has_exact_app_and_manifest(self):
        receipt = self.install()
        self.assert_current()
        self.assertFalse(receipt['previousApplicationPreserved'])
        self.assertFalse((self.destination / '.choplab-install-lock').exists())

    @unittest.skipUnless(os.name == 'posix', 'Installer locking on macOS')
    def test_a_killed_installer_releases_the_lock_and_its_replacement_blocks_concurrent_update(self):
        self.old()
        lock = self.destination / '.choplab-install-lock'
        # An abrupt process exit skips the context manager's cleanup.
        stopped = subprocess.run([sys.executable, '-c',
            'from scripts.install_mac_preview import installation_lock; '
            'import os, sys; from pathlib import Path; '
            'guard = installation_lock(Path(sys.argv[1])); guard.__enter__(); os._exit(23)',
            str(self.destination)], cwd=Path(__file__).resolve().parents[2], timeout=15)
        self.assertEqual(23, stopped.returncode)
        self.assertTrue(lock.is_file())
        with installation_lock(self.destination):
            with self.assertRaisesRegex(RuntimeError, 'Another installation is active'):
                self.install()
            self.assertTrue(lock.is_file())
            self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
            self.assertTrue(self.sidecar.read_text().startswith('old manifest'))
        self.assertFalse(lock.exists())
        self.install()
        self.assert_current()

    def test_legacy_directory_lock_is_never_removed_under_a_running_older_copy(self):
        self.old()
        lock = self.destination / '.choplab-install-lock'
        lock.mkdir()
        with self.assertRaisesRegex(RuntimeError, 'はじめに.txt'):
            self.install()
        self.assertTrue(lock.is_dir())
        self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
        lock.rmdir()
        self.install()
        self.assert_current()

    @unittest.skipUnless(os.name == 'posix', 'POSIX symlinks and hard links')
    def test_installer_never_deletes_a_foreign_file_link_or_substituted_lock(self):
        self.old()
        lock = self.destination / '.choplab-install-lock'
        sentinel = self.profile / 'private-project'
        lock.symlink_to(sentinel)
        with self.assertRaisesRegex(RuntimeError, 'symbolic link'):
            self.install()
        self.assertTrue(lock.is_symlink())
        lock.unlink()
        os.link(sentinel, lock)
        with self.assertRaisesRegex(RuntimeError, 'Unexpected installation lock'):
            self.install()
        self.assertTrue(lock.samefile(sentinel))
        lock.unlink()
        lock.write_bytes(b'foreign')
        with self.assertRaisesRegex(RuntimeError, 'Unexpected installation lock'):
            self.install()
        self.assertEqual(b'foreign', lock.read_bytes())
        lock.unlink()
        with installation_lock(self.destination):
            lock.unlink()
            lock.write_bytes(b'replacement')
        self.assertEqual(b'replacement', lock.read_bytes())
        self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
        self.assertEqual(b'keep production', sentinel.read_bytes())

    def test_update_preserves_old_pair_and_never_changes_user_music(self):
        self.old()
        old_manifest = self.sidecar.read_bytes()
        receipt = self.install()
        self.assert_current()
        backup = Path(receipt['backup'])
        self.assertEqual(b'old bytes', (backup / self.target.name / 'audio.jar').read_bytes())
        self.assertEqual(old_manifest, (backup / 'manifest.json').read_bytes())

    def test_running_app_is_refused_before_copy_and_when_opened_during_copy(self):
        self.old()
        for reject_after in (1, 2):
            calls = []
            def idle(_):
                calls.append(1)
                if len(calls) == reject_after:
                    raise RuntimeError('running')
            with self.assertRaisesRegex(RuntimeError, 'running'):
                self.install(idle=idle)
            self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
            self.assertTrue(self.sidecar.read_text().startswith('old manifest'))

    def test_failed_manifest_publish_restores_both_halves(self):
        self.old()
        previous = self.sidecar.read_bytes()
        def fail_manifest(source, target):
            if Path(source).name == 'manifest.json':
                raise OSError('disk full')
            os.replace(source, target)
        with self.assertRaisesRegex(OSError, 'disk full'):
            self.install(replace=fail_manifest)
        self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
        self.assertEqual(previous, self.sidecar.read_bytes())

    def test_failed_final_verification_rolls_back_first_install_and_update(self):
        for existing in (False, True):
            if existing:
                self.old()
            calls = []
            def verify(app, manifest):
                calls.append(app)
                if len(calls) == 3:
                    raise RuntimeError('bad final copy')
                return verify_package(app, manifest)
            with self.assertRaisesRegex(RuntimeError, 'bad final copy'):
                self.install(verify=verify)
            self.assertEqual(existing, self.target.exists())
            self.assertEqual(existing, self.sidecar.exists())
            if existing:
                self.assertEqual(b'old bytes', (self.target / 'audio.jar').read_bytes())
                self.assertTrue(self.sidecar.read_text().startswith('old manifest'))

    def test_modified_app_or_symlink_destination_is_refused(self):
        (self.source / 'audio.jar').write_bytes(b'tampered!')
        with self.assertRaisesRegex(RuntimeError, 'bytes differ'):
            self.install()
        self.assertFalse(self.destination.exists())
        (self.source / 'audio.jar').write_bytes(b'new bytes')
        self.destination.symlink_to(self.profile, target_is_directory=True)
        with self.assertRaisesRegex(RuntimeError, 'regular directory'):
            self.install()
        self.assertEqual(['private-project'], [p.name for p in self.profile.iterdir()])

    def test_lsof_failure_or_live_process_never_means_idle(self):
        self.old()
        for code, output, error in ((0, '123\n', ''), (2, '', 'failed'), (1, '', 'cannot inspect')):
            with patch('scripts.install_mac_preview.subprocess.run') as run, \
                    patch('scripts.install_mac_preview.time.monotonic', side_effect=[0, 0, 30, 30]), \
                    patch('scripts.install_mac_preview.time.sleep'):
                run.return_value.returncode = code
                run.return_value.stdout = output
                run.return_value.stderr = error
                with self.assertRaises(RuntimeError):
                    require_idle(self.target)

    def test_transient_reader_must_release_all_handles_before_update(self):
        self.old()
        probes = [subprocess.CompletedProcess([], 0, '123\n456\n', ''),
                  subprocess.CompletedProcess([], 0, '456\n', ''),
                  subprocess.CompletedProcess([], 1, '', '')]
        with patch('scripts.install_mac_preview.subprocess.run', side_effect=probes) as run, \
                patch('scripts.install_mac_preview.time.monotonic', side_effect=[0, 0, 1, 1.25, 2, 2.25]), \
                patch('scripts.install_mac_preview.time.sleep') as sleep:
            require_idle(self.target)
        self.assertEqual(3, run.call_count)
        self.assertEqual(2, sleep.call_count)
        self.assertEqual([30, 28.75, 27.75], [call.kwargs['timeout'] for call in run.call_args_list])

    def test_reader_that_outlives_original_budget_is_refused(self):
        self.old()
        with patch('scripts.install_mac_preview.subprocess.run',
                   return_value=subprocess.CompletedProcess([], 0, '123\n', '')) as run, \
                patch('scripts.install_mac_preview.time.monotonic', side_effect=[0, 0, 29.9, 30]), \
                patch('scripts.install_mac_preview.time.sleep') as sleep:
            with self.assertRaisesRegex(RuntimeError, 'still in use'):
                require_idle(self.target)
        self.assertEqual(1, run.call_count)
        self.assertAlmostEqual(0.1, sleep.call_args.args[0])

    def test_failed_probe_after_busy_result_is_not_retried_or_accepted(self):
        self.old()
        probes = [subprocess.CompletedProcess([], 0, '123\n', ''),
                  subprocess.CompletedProcess([], 1, '', 'cannot inspect')]
        with patch('scripts.install_mac_preview.subprocess.run', side_effect=probes) as run, \
                patch('scripts.install_mac_preview.time.monotonic', side_effect=[0, 0, 1, 1.25]), \
                patch('scripts.install_mac_preview.time.sleep') as sleep:
            with self.assertRaisesRegex(RuntimeError, 'Could not confirm'):
                require_idle(self.target)
        self.assertEqual(2, run.call_count)
        self.assertEqual(1, sleep.call_count)


if __name__ == '__main__':
    unittest.main()
