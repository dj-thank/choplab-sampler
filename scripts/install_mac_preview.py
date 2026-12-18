"""Install a verified local Mac Preview app and its matching manifest as one recoverable update.

Only application bundles and installer-owned sidecars/backups are touched. Production
profiles, music libraries, running processes and system security settings are never changed.
"""
import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import json
import os
import platform
import plistlib
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile
import time
import uuid


def digest(path):
    value = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            value.update(chunk)
    return value.hexdigest()


def verify_package(app, manifest_path):
    if app.is_symlink() or not app.is_dir() or manifest_path.is_symlink():
        raise RuntimeError('Select the original app and manifest from the extracted ZIP or mounted DMG')
    if not manifest_path.is_file() or manifest_path.stat().st_size > 10 * 1024 * 1024:
        raise RuntimeError('Missing or oversized package manifest')
    manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
    names = {'preview': 'ChopLab Preview.app', 'preview-next': 'ChopLab NEXT.app'}
    if names.get(manifest.get('profile')) != app.name:
        raise RuntimeError('The app and manifest profiles do not match')
    if not re.fullmatch(r'[0-9a-f]{40}', manifest.get('source', '')) or manifest.get('working_tree_dirty') is not False:
        raise RuntimeError('The package must identify a clean source revision')
    actual = {p.relative_to(app).as_posix() for p in app.rglob('*') if p.is_file() and not p.is_symlink()}
    if actual != set(manifest['files']):
        raise RuntimeError('The app file list differs from its manifest')
    for name, expected in manifest['files'].items():
        path = app / name
        if path.stat().st_size != expected['bytes'] or digest(path) != expected['sha256']:
            raise RuntimeError('The app bytes differ from its manifest')
    subprocess.run(['/usr/bin/codesign', '--verify', '--deep', '--strict', str(app)],
                   check=True, capture_output=True, timeout=60)
    return manifest


def macos_version(value):
    if not isinstance(value, str) or not re.fullmatch(r'[0-9]{1,3}(?:\.[0-9]{1,3}){1,2}', value):
        raise RuntimeError('macOS のバージョンを確認できません / Invalid macOS version')
    parts = tuple(int(component) for component in value.split('.'))
    return parts + (0,) * (3 - len(parts))


class UnsupportedMac(RuntimeError):
    """The current Mac cannot launch this build. Keep the installed version."""


def supports_apple_silicon():
    # Python launched under Rosetta reports x86_64 even on Apple Silicon.
    machine = platform.machine()
    if machine == 'arm64':
        return True
    if machine != 'x86_64':
        return False
    try:
        translated = subprocess.check_output(['/usr/sbin/sysctl', '-n', 'sysctl.proc_translated'],
                                              text=True, stderr=subprocess.DEVNULL, timeout=5)
    except (OSError, subprocess.SubprocessError):
        return False
    return translated.strip() == '1'


def verify_for_host(app, manifest_path):
    manifest = verify_package(app, manifest_path)
    info = app / 'Contents' / 'Info.plist'
    if info.is_symlink() or not info.is_file() or info.stat().st_size > 1024 * 1024:
        raise RuntimeError('Missing or invalid app Info.plist')
    with info.open('rb') as source:
        plist = plistlib.load(source)
    expected = {'preview': 'com.choplab.sampler.preview', 'preview-next': 'com.choplab.sampler.preview.next'}
    if not isinstance(plist, dict) or plist.get('CFBundleIdentifier') != expected[manifest['profile']]:
        raise RuntimeError('The signed app identifier does not match its Preview profile')
    for field, key in [('version', 'CFBundleShortVersionString'), ('build_number', 'CFBundleVersion')]:
        if field in manifest and (not isinstance(manifest[field], str) or not manifest[field]
                                  or manifest[field] != plist.get(key)):
            raise RuntimeError('The signed app and manifest disagree on ' + field)
    required = manifest.get('minimum_system_version')
    minimum = macos_version(required)
    if plist.get('LSMinimumSystemVersion') != required:
        raise RuntimeError('The signed app and manifest disagree on the minimum macOS version')
    host = subprocess.check_output(['/usr/bin/sw_vers', '-productVersion'], text=True, timeout=10).strip()
    if macos_version(host) < minimum:
        raise UnsupportedMac(f'macOS {required} 以降が必要です。現在は {host} です。 / Requires macOS {required} or later')
    if manifest['profile'] == 'preview-next' and not supports_apple_silicon():
        raise UnsupportedMac('ChopLab NEXT には Apple Silicon（M1以降）が必要です。 / Apple Silicon required.')
    return manifest


def require_idle(app):
    if not app.exists():
        return
    # A newly copied bundle can be briefly read by OS services without being launched.
    # Still require every open handle to disappear; do not ignore a reader by process name.
    deadline = time.monotonic() + 30
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise RuntimeError('The app bundle is still in use. Save your work and quit the app, then try again.')
        check = subprocess.run(['/usr/sbin/lsof', '-t', '+D', str(app)],
                               capture_output=True, text=True, timeout=remaining)
        if check.returncode not in (0, 1) or check.stderr.strip():
            raise RuntimeError('Could not confirm the app is closed. Close it and try again.')
        if not check.stdout.strip():
            return
        time.sleep(min(0.25, max(0, deadline - time.monotonic())))


def copy_app(source, target):
    subprocess.run(['/usr/bin/ditto', str(source), str(target)], check=True, capture_output=True, timeout=180)


def plain_directory(path):
    if path.is_symlink() or (path.exists() and not path.is_dir()):
        raise RuntimeError('The installation folder must be a regular directory')
    path.mkdir(parents=True, exist_ok=True)


@contextmanager
def installation_lock(destination):
    """Serialize updates, including old installers which create a directory at this path."""
    lock = destination / '.choplab-install-lock'
    busy = '別のインストールが実行中です。 / Another installation is active.'
    if lock.is_symlink():
        raise RuntimeError('The installation lock must not be a symbolic link')
    if lock.is_dir():
        # Older installers used an empty directory with no owner record. Its age
        # cannot distinguish a stalled copy from a running installer.
        raise RuntimeError(busy + ' 旧版のロックが残る場合は「はじめに.txt」を確認してください。')
    if os.name == 'nt':
        # The packaging tests also run on Windows. Delete on last handle close.
        try:
            fd = os.open(lock, os.O_RDWR | os.O_CREAT | os.O_EXCL | os.O_TEMPORARY, 0o600)
        except FileExistsError:
            raise RuntimeError(busy) from None
        try:
            yield
        finally:
            os.close(fd)
        return

    import fcntl
    fd = os.open(lock, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
    try:
        info = os.fstat(fd)
        if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size
                or info.st_uid != os.geteuid()):
            raise RuntimeError('Unexpected installation lock. No changes made.')
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise RuntimeError(busy) from None
        # Another finisher could have unlinked our inode between open and flock.
        if not os.path.samestat(info, lock.lstat()):
            raise RuntimeError('The installation lock changed. Please retry.')
        try:
            yield
        finally:
            # Remove the name only after all writes, while still holding the lock.
            # A killed process leaves an unlocked file that the next run can claim.
            try:
                if os.path.samestat(info, lock.lstat()):
                    lock.unlink()
            except FileNotFoundError:
                pass
    finally:
        os.close(fd)


def install_package(source, manifest_path, destination, *, verify=verify_package,
                    idle=require_idle, copy_bundle=copy_app, replace=os.replace):
    source = Path(source).absolute()
    manifest_path = Path(manifest_path).absolute()
    destination = Path(destination).expanduser().absolute()
    verify(source, manifest_path)
    plain_directory(destination)
    with installation_lock(destination):
        return install_locked(source, manifest_path, destination, verify, idle, copy_bundle, replace)


def install_locked(source, manifest_path, destination, verify, idle, copy_bundle, replace):
    target = destination / source.name
    if target.is_symlink() or (target.exists() and not target.is_dir()):
        raise RuntimeError('The existing application is not a regular bundle')
    if target.resolve() == source.resolve():
        raise RuntimeError('Select the app in the extracted ZIP or mounted DMG, not the installed app')
    idle(target)
    manifests = destination / '.choplab-manifests'
    backups = destination / '.choplab-backups'
    plain_directory(manifests)
    plain_directory(backups)
    installed_manifest = manifests / (source.name + '.json')
    if installed_manifest.is_symlink() or (installed_manifest.exists() and not installed_manifest.is_file()):
        raise RuntimeError('The installed manifest is not a regular file')
    stage = None
    try:
        stage = Path(tempfile.mkdtemp(prefix='.choplab-stage-', dir=destination))
        copy_bundle(source, stage / source.name)
        shutil.copy2(manifest_path, stage / 'manifest.json')
        verify(stage / source.name, stage / 'manifest.json')
        # Recheck after the potentially long copy. Never terminate a user's session.
        idle(target)
        backup = backups / (datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ-') + uuid.uuid4().hex[:8])
        backup.mkdir()
        had_app = target.exists()
        had_manifest = installed_manifest.exists()
        if had_manifest:
            shutil.copy2(installed_manifest, backup / 'manifest.json')
        moved_old = False
        installed_new = False
        try:
            if had_app:
                replace(target, backup / source.name)
                moved_old = True
            replace(stage / source.name, target)
            installed_new = True
            replace(stage / 'manifest.json', installed_manifest)
            verified = verify(target, installed_manifest)
        except BaseException:
            # Both halves go back, even if publishing or verifying the new manifest failed.
            if installed_new and target.exists():
                os.replace(target, backup / 'failed-candidate.app')
            if moved_old:
                os.replace(backup / source.name, target)
            if had_manifest:
                shutil.copy2(backup / 'manifest.json', stage / 'restore-manifest.json')
                os.replace(stage / 'restore-manifest.json', installed_manifest)
            elif installed_manifest.exists():
                installed_manifest.unlink()
            raise
        receipt = {'application': target.name, 'source': verified['source'], 'profile': verified['profile'],
                   'version': verified.get('version'), 'build_number': verified.get('build_number'),
                   'backup': str(backup), 'previousApplicationPreserved': had_app,
                   'previousManifestPreserved': had_manifest, 'files': len(verified['files'])}
        # The receipt is advisory; the exact manifest beside the installed app remains authoritative.
        try:
            (backup / 'installation.json').write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        except OSError:
            pass
        return receipt
    finally:
        if stage is not None:
            shutil.rmtree(stage, ignore_errors=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--app', type=Path, required=True)
    parser.add_argument('--manifest', type=Path, required=True)
    parser.add_argument('--destination', type=Path, default=Path.home() / 'Applications')
    args = parser.parse_args()
    try:
        receipt = install_package(args.app, args.manifest, args.destination, verify=verify_for_host)
    except (OSError, ValueError, KeyError, TypeError, RuntimeError, plistlib.InvalidFileException, subprocess.SubprocessError) as error:
        print('インストールできませんでした / Installation could not finish: ' + str(error))
        if not isinstance(error, UnsupportedMac):
            print('開いているアプリを保存して終了し、空き容量とアクセス権を確認して再試行してください。')
        print('既存の制作データは変更していません。 / Existing project data was not changed.')
        return 1
    print('インストール完了 / Installed: ' + str(args.destination / receipt['application']))
    if receipt.get('version') and receipt.get('build_number'):
        print(f"Version {receipt['version']} (build {receipt['build_number']})")
    if receipt['previousApplicationPreserved'] or receipt['previousManifestPreserved']:
        print('旧アプリと検証情報の保存先 / Previous app and manifest: ' + receipt['backup'])
    print('Applications内のアプリを開いてください。 / Open the app in Applications.')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
