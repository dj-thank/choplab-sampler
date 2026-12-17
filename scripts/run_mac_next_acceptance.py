"""Verify the packaged NEXT editor's files, production roundtrip and normal native close/reopen.

Uses synthetic audio and a temporary profile. The silent endpoint is for lifecycle
verification. --microphone separately opts into a two-second native microphone
capture; its temporary audio is deleted on exit. Neither mode certifies listening or latency.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
from scripts.prepare_desktop_runtime import verify_mac_runtime


def run(*command, environment=None, timeout=90):
    try:
        return subprocess.run([str(value) for value in command], env=environment, check=True,
                              timeout=timeout, capture_output=True, text=True)
    except subprocess.CalledProcessError as failure:
        print((failure.stdout + failure.stderr)[-8000:], file=sys.stderr)
        raise


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def snapshot(profile):
    records = [json.loads(path.read_text()) for path in (profile / 'autosave').glob('autosave.*.json')]
    if not records:
        raise RuntimeError('Normal close must preserve a recoverable autosave')
    return max(records, key=lambda item: item['generation'])


def verify_document(profile, expected):
    saved = snapshot(profile)
    if saved['project'] != expected['project'] or saved['revision'] != expected['revision']:
        raise RuntimeError('Native close/reopen changed the restored production')
    for asset in saved['project']['assets']:
        path = profile / 'assets' / (asset['hash'] + '.' + asset['extension'])
        if not path.is_file() or digest(path) != asset['hash']:
            raise RuntimeError('Restored production lost or changed its audio bytes')


def verify_package(app, manifest_path=None):
    manifest = json.loads((manifest_path if manifest_path is not None else app.parent / 'manifest.json').read_text())
    if manifest['profile'] != 'preview-next':
        raise RuntimeError('Select the isolated NEXT package')
    actual = {path.relative_to(app).as_posix() for path in app.rglob('*') if path.is_file() and not path.is_symlink()}
    if actual != set(manifest['files']):
        raise RuntimeError('App files differ from the package manifest')
    for name, expected in manifest['files'].items():
        path = app / name
        if path.stat().st_size != expected['bytes'] or digest(path) != expected['sha256']:
            raise RuntimeError('Packaged file differs from its manifest: ' + name)
    runtime = verify_mac_runtime(app / 'Contents/app')
    print(f"Verified installed Mac ONNX Runtime {runtime['sha256']} ({runtime['entryCount']} unchanged entries)")
    run('codesign', '--verify', '--deep', '--strict', app)
    return manifest


def verify(app, java_home, manifest_path=None, microphone=False):
    manifest = verify_package(app, manifest_path)
    libs = app / 'Contents/app'
    java = app / 'Contents/runtime/Contents' / 'Home/bin/java'
    # Do not inherit launch injection or an existing user's data-directory override.
    environment = dict(os.environ)
    for key in ('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'LOCALAPPDATA',
                'CHOPLAB_MEDIA_TOOLS', 'CHOPLAB_SEPARATOR_MODELS', 'PYTHONPATH', 'PYTHONHOME'):
        environment.pop(key, None)
    environment['PATH'] = '/usr/bin:/bin'
    # These raw packaged-Java fixtures intentionally bypass the product launcher.
    environment['ORT_DISABLE_TELEMETRY'] = '1'
    with tempfile.TemporaryDirectory(prefix='choplab-next-acceptance-') as temporary:
        directory = Path(temporary)
        result = run(java, '-cp', libs / '*', 'com.choplab.desktop.next.NextSelfTest',
                     '--self-test', directory, environment=environment)
        receipt = json.loads(result.stdout.strip().splitlines()[-1])
        if receipt['status'] != 'LOCAL_PASS':
            raise RuntimeError('Packaged production self-test did not pass')
        whole_result = run(java, '-Xmx512m', '-cp', libs / '*',
                           'com.choplab.desktop.next.NextWholeCreationSelfTest', '--self-test', directory / 'whole-creation',
                           environment=environment, timeout=180)
        whole_receipt = json.loads(whole_result.stdout.strip().splitlines()[-1])
        if (whole_receipt['status'] != 'LOCAL_PASS' or whole_receipt['scope'] != 'packaged-headless-whole-creation'
                or whole_receipt['pcmAfterCloseBytes'] != 0):
            raise RuntimeError('Packaged whole creation sequence did not pass or retained PCM')
        print(whole_result.stdout.strip())
        codec_result = run(java, '-Dchoplab.mediaTools=' + str(libs / 'tools'), '-cp', libs / '*',
                           'com.choplab.desktop.next.NextCodecSelfTest', directory / 'codecs', libs / 'tools/ffmpeg',
                           environment=environment, timeout=120)
        codec_receipt = json.loads(codec_result.stdout.strip().splitlines()[-1])
        if codec_receipt['status'] != 'LOCAL_PASS':
            raise RuntimeError('Packaged original codec self-test did not pass')
        print(codec_result.stdout.strip())
        tagged = run(java, '-Dchoplab.mediaTools=' + str(libs / 'tools'), '-cp', libs / '*',
                     'com.choplab.desktop.next.NextTaggedLibrarySelfTest', directory / 'tagged-library',
                     libs / 'tools/ffmpeg', environment=environment)
        formats = [line.split()[1] for line in tagged.stdout.splitlines() if line.startswith('TAGGED_LIBRARY_PASS ')]
        if sorted(formats) != ['flac', 'mp3']:
            raise RuntimeError('Packaged FLAC and MP3 tag roundtrip did not pass')
        print(tagged.stdout.strip())
        microphone_result = run(java, '-cp', libs / '*', 'com.choplab.desktop.next.NextMicrophoneSelfTest',
                                directory / 'microphone', environment=environment)
        microphone_receipt = json.loads(microphone_result.stdout.strip().splitlines()[-1])
        if microphone_receipt['status'] != 'LOCAL_PASS':
            raise RuntimeError('Packaged microphone source production self-test did not pass')
        print(microphone_result.stdout.strip())
        if microphone:
            device_result = run(java, '-cp', libs / '*', 'com.choplab.desktop.next.NextMicrophoneDeviceSelfTest',
                                '--record-microphone', directory / 'native-microphone', environment=environment, timeout=30)
            if json.loads(device_result.stdout.strip().splitlines()[-1])['status'] != 'DEVICE_CAPTURE_PASS':
                raise RuntimeError('Native microphone source and recovery probe did not pass')
            print(device_result.stdout.strip())
        library_result = run(java, '-Dchoplab.mediaTools=' + str(libs / 'tools'), '-cp', libs / '*',
                             'com.choplab.desktop.next.NextLibrarySelfTest', directory / 'library', environment=environment)
        library_receipt = json.loads(library_result.stdout.strip().splitlines()[-1])
        if library_receipt['status'] != 'LOCAL_PASS':
            raise RuntimeError('Packaged library source production self-test did not pass')
        print(library_result.stdout.strip())
        file_result = run(java, '-cp', libs / '*', 'com.choplab.desktop.next.NextDesktopFileSelfTest',
                          directory / 'desktop-files', environment=environment)
        if json.loads(file_result.stdout.strip().splitlines()[-1])['status'] != 'LOCAL_PASS':
            raise RuntimeError('Packaged desktop file workflow did not pass')
        print(file_result.stdout.strip())
        for locale in ('ja', 'en'):
            menu_result = run(java, '-cp', libs / '*', 'com.choplab.desktop.next.NextDesktopMenuSelfTest',
                              locale, environment=environment, timeout=45)
            if json.loads(menu_result.stdout.strip().splitlines()[-1])['status'] != 'LOCAL_PASS':
                raise RuntimeError('Packaged native desktop menus did not pass')
            print(menu_result.stdout.strip())
        browser_result = run(java, '-cp', libs / '*',
                             'com.choplab.desktop.next.MusicBrowserNativeSelfTest', directory / 'music-browser',
                             environment=environment, timeout=60)
        browser_receipt = json.loads(browser_result.stdout.strip().splitlines()[-1])
        if browser_receipt['status'] != 'LOCAL_PASS' or browser_receipt['initialRequests'] != 0:
            raise RuntimeError('Packaged music browsers did not compose and close without an automatic request')
        print(browser_result.stdout.strip())
        online_result = run(java, '-Dchoplab.mediaTools=' + str(libs / 'tools'), '-cp', libs / '*',
                            'com.choplab.desktop.next.NextOnlineSelfTest', directory / 'online', environment=environment)
        if json.loads(online_result.stdout.strip().splitlines()[-1])['status'] != 'LOCAL_PASS':
            raise RuntimeError('Packaged online selection production self-test did not pass')
        print(online_result.stdout.strip())
        separation_result = run(java, '-Xmx1536m', '-Dchoplab.separatorModels=' + str(libs / 'models'),
                                '-Dchoplab.mediaTools=' + str(libs / 'tools'), '-cp', libs / '*',
                                'com.choplab.desktop.next.NextSeparationProductionSelfTest', directory / 'separation',
                                environment=environment, timeout=180)
        if json.loads(separation_result.stdout.strip().splitlines()[-1])['status'] != 'LOCAL_PASS':
            raise RuntimeError('Packaged real-model separation production self-test did not pass')
        print(separation_result.stdout.strip())
        run(libs / 'tools/yt-dlp', '--version', environment=environment)
        run(libs / 'tools/node', '--version', environment=environment)
        source = next((directory / 'codecs/production').glob('next-self-test-*')) / 'profile'
        expected = snapshot(source)
        profile = directory / 'profile'
        target = profile / 'Library/Application Support/ChopLab Preview/next-v10'
        shutil.copytree(source, target)
        run(java_home / 'bin/javac', '-cp', libs / '*', '-d', directory,
            ROOT / 'scripts/acceptance/NextSeparationDialogCheck.java')
        dialog_directory = directory / 'separation-dialog'
        dialog_directory.mkdir()
        dialog_result = run(java, '-cp', str(directory) + os.pathsep + str(libs / '*'),
                            'NextSeparationDialogCheck', dialog_directory, dialog_directory / 'dialog.png',
                            environment=environment, timeout=45)
        if 'NATIVE_SEPARATION_DIALOG_PASS' not in dialog_result.stdout:
            raise RuntimeError('Native separation chooser did not complete')
        print(dialog_result.stdout.strip())
        run(java_home / 'bin/javac', '-d', directory, ROOT / 'scripts/acceptance/MacPreviewLifecycle.java')
        agent_manifest = directory / 'agent.mf'
        agent_manifest.write_text('Premain-Class: MacPreviewLifecycle\n\n')
        agent = directory / 'lifecycle.jar'
        run(java_home / 'bin/jar', '--create', '--file', agent, '--manifest', agent_manifest,
            '-C', directory, 'MacPreviewLifecycle.class')
        for iteration in range(2):
            marker = directory / f'window-{iteration}.txt'
            # JAVA_TOOL_OPTIONS supports quoted option values, including temp roots containing spaces.
            cleanup = uuid.uuid4().hex
            options = [f'-Duser.home={profile}', f'-Djava.io.tmpdir={directory}', '-Dchoplab.silentSmoke=true',
                       f'-Dchoplab.cleanupToken={cleanup}', '-Dchoplab.expectNextMenus=true', f'-javaagent:{agent}={marker}']
            launch_environment = dict(environment, JAVA_TOOL_OPTIONS=' '.join('"' + option + '"' for option in options))
            result = run(app / 'Contents/MacOS/ChopLab NEXT', environment=launch_environment)
            if not marker.is_file() or 'NATIVE_WINDOW_RESPONSIVE' not in result.stdout:
                raise RuntimeError('Packaged window did not respond and request normal close')
            if 'NATIVE_NEXT_MENUS_AND_FILE_DROP_READY' not in result.stdout:
                raise RuntimeError('Packaged editor did not connect native menus and file drop')
            if 'Exception in thread' in result.stdout + result.stderr:
                raise RuntimeError('Uncaught exception during native lifecycle')
            if not (directory / f'next-cleanup-{cleanup}.ok').is_file():
                raise RuntimeError('Packaged editor exited before completing session cleanup')
            verify_document(target, expected)
        print(json.dumps({'status': 'LOCAL_PASS', 'scope': 'packaged-next-native-lifecycle',
                          'source': manifest['source'], 'packageFiles': len(manifest['files']),
                          'packageBytes': sum(item['bytes'] for item in manifest['files'].values()),
                          'exportFrames': receipt['exportFrames'], 'normalCloseReopenCycles': 2,
                          'wholeCreation': whole_receipt, 'originalCodecFormats': codec_receipt['formats'],
                          'taggedLibraryFormats': formats, 'restoredProjectAndAudioMatch': True, 'nativeAudio': False,
                          'nativeMicrophoneProbed': microphone, 'humanAcceptance': False}))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--app', type=Path, required=True)
    parser.add_argument('--manifest', type=Path, help='Exact package manifest, including the saved manifest for an installed app')
    parser.add_argument('--java-home', type=Path, required=True, help='Build JDK for the lifecycle test agent only')
    parser.add_argument('--microphone', action='store_true', help='Explicitly record two seconds from the native microphone into a temporary profile')
    args = parser.parse_args()
    verify(args.app.resolve(), args.java_home.resolve(), args.manifest.resolve() if args.manifest is not None else None, args.microphone)
