"""Prepare a private macOS tool bundle, relocating Homebrew dylibs.

Source versions/licenses are recorded; this is not a public redistribution approval.
No installed binary is modified. yt-dlp is an upstream standalone, hash-pinned build.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import tempfile
import urllib.request

if __package__:
    from .mac_tool_policy import audio_file_sets, media_file_sets, matching_policy
else:
    from mac_tool_policy import audio_file_sets, media_file_sets, matching_policy

YTDLP_VERSION = '2026.12.12'
YTDLP_SHA256 = '1f5896e8d8f6a29c97ce1b9831923284cbe852d086a52b9d7286065e5bbed619'
YTDLP_URL = f'https://github.com/yt-dlp/yt-dlp/releases/download/{YTDLP_VERSION}/yt-dlp_macos'
ALLOWED_FILES = frozenset((Path(__file__).resolve().parents[1] / 'config/mac-media-tool-files.txt').read_text().splitlines())


def sha(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def run(*args):
    return subprocess.check_output([str(a) for a in args], text=True).strip()


def dependencies(path):
    return [line.strip().split(' (compatibility version', 1)[0]
            for line in run('otool', '-L', path).splitlines()[1:]]


def locate(name):
    candidates = [shutil.which(name), f'/opt/homebrew/bin/{name}', f'/usr/local/bin/{name}']
    if name == 'node':
        candidates = ['/opt/homebrew/opt/node@24/bin/node', '/usr/local/opt/node@24/bin/node'] + candidates
    for value in candidates:
        if value and Path(value).is_file():
            return Path(value).resolve()
    raise RuntimeError(f'{name} is required; install it before preparing the Mac bundle')


def prepare(out, audio_only=False):
    root = Path(__file__).resolve().parents[1]
    policies = audio_file_sets(root) if audio_only else media_file_sets(root)
    commands = [("ffmpeg", "-version"), ("ffprobe", "-version")] + ([] if audio_only else [("node", "--version")])
    if platform.system() != 'Darwin':
        raise RuntimeError('Mac tools must be prepared on macOS')
    if out.is_symlink():
        raise RuntimeError('Mac tool directory must not be a symlink')
    out.mkdir(parents=True, exist_ok=True)
    # A valid generated bundle is reusable; never mutate an installed or partial bundle.
    if any(out.iterdir()):
        manifest = out / 'manifest.json'
        if not manifest.is_symlink() and manifest.is_file():
            data = json.loads(manifest.read_text())
            files = data.get('files', {})
            if (data.get('platform') == 'macos-' + platform.machine()
                    and (audio_only or (data.get('versions', {}).get('yt-dlp') == YTDLP_VERSION
                                        and files.get('yt-dlp', {}).get('sha256') == YTDLP_SHA256))
                    and set(files) == {p.name for p in out.iterdir()} - {'manifest.json'}
                    and matching_policy(files, policies) is not None
                    and data.get('native_policy', matching_policy(files, policies)) == matching_policy(files, policies)
                    and all(not (out / name).is_symlink() and (out / name).is_file()
                            and sha(out / name) == item['sha256']
                            for name, item in files.items())):
                print('Existing Mac tool bundle verified')
                return
        raise RuntimeError('Use an empty staging directory or a complete hash-verified Mac tool bundle')
    # Interrupted downloads, relocation or signing must leave the destination retryable.
    with tempfile.TemporaryDirectory(dir=out.parent, prefix=".mac-tools-") as temporary:
        stage = Path(temporary) / "tools"
        stage.mkdir()
        _build(stage, audio_only, policies, commands)
        if out.is_symlink() or any(out.iterdir()):
            raise RuntimeError("Mac tool destination changed while staging")
        # POSIX rename replaces only an empty directory. Never remove an existing bundle.
        stage.replace(out)


def _build(out, audio_only, policies, commands):
    copied = {}
    origins = {}
    edges = {}

    def add(source, executable_directory=None):
        source = source.resolve()
        executable_directory = executable_directory or source.parent
        name = source.name
        if name in origins:
            if origins[name] != source and sha(origins[name]) != sha(source):
                raise RuntimeError(f'Different libraries share a name: {name}')
            return name
        origins[name] = source
        destination = out / name
        shutil.copy2(source, destination)
        destination.chmod(0o755)
        copied[name] = {'sha256_before_relocation': sha(source)}
        edges[name] = []
        for dep in dependencies(source):
            if dep.startswith(('/System/Library/', '/usr/lib/')):
                continue
            if dep.startswith('@loader_path/'):
                resolved = source.parent / dep.removeprefix('@loader_path/')
            elif dep.startswith('/'):
                resolved = Path(dep)
            elif dep.startswith('@rpath/'):
                paths = re.findall(r'cmd LC_RPATH\s+cmdsize \d+\s+path (.*?) \(offset', run('otool', '-l', source))
                candidates = [Path(value.replace('@loader_path', str(source.parent))
                                   .replace('@executable_path', str(executable_directory))) / dep.removeprefix('@rpath/')
                              for value in paths]
                resolved = next((value for value in candidates if value.is_file()), None)
                if resolved is None:
                    raise RuntimeError(f'Unresolved rpath dependency: {name}: {dep}')
            else:
                raise RuntimeError(f'Unresolved runtime dependency: {name}: {dep}')
            if resolved.resolve() == source:
                continue
            edges[name].append((dep, resolved.resolve().name))
            add(resolved, executable_directory)
        return name

    versions = {}
    for name, flag in commands:
        source = locate(name)
        versions[name] = run(source, flag).splitlines()[0]
        add(source)
    for name in sorted(copied):
        destination = out / name
        if name.endswith('.dylib'):
            run('install_name_tool', '-id', '@loader_path/' + name, destination)
        for old, new in edges[name]:
            run('install_name_tool', '-change', old, '@loader_path/' + new, destination)
        # Relocation invalidates the original signature. Explicit local/ad-hoc signing only.
        run('codesign', '--force', '--sign', '-', destination)
        unresolved = [dep for dep in dependencies(destination)
                      if not dep.startswith(('/System/Library/', '/usr/lib/', '@loader_path/'))]
        if unresolved:
            raise RuntimeError(f'Nonportable dependency left in {name}')
        copied[name]['sha256'] = sha(destination)
    if not audio_only:
        target = out / 'yt-dlp'
        with urllib.request.urlopen(YTDLP_URL, timeout=90) as response, target.open('wb') as stream:
            shutil.copyfileobj(response, stream)
        if sha(target) != YTDLP_SHA256:
            target.unlink()
            raise RuntimeError('yt-dlp checksum mismatch')
        target.chmod(0o755)
        versions['yt-dlp'] = run(target, '--version')
        if versions['yt-dlp'] != YTDLP_VERSION:
            raise RuntimeError('yt-dlp version mismatch')
        copied['yt-dlp'] = {'sha256': YTDLP_SHA256, 'source': YTDLP_URL}
    selected_policy = matching_policy(copied, policies)
    if selected_policy is None:
        changes = {name: {'missing': sorted(expected - set(copied)), 'unexpected': sorted(set(copied) - expected)}
                   for name, expected in policies.items()}
        raise RuntimeError(f'Native dependency set changed; review license/source obligations: {changes}')
    # Execute with no Homebrew PATH; loader references must be self-contained.
    environment = dict(os.environ, PATH='/usr/bin:/bin')
    for name, flag in commands + ([] if audio_only else [('yt-dlp', '--version')]):
        subprocess.run([str(out / name), flag], env=environment, check=True, stdout=subprocess.DEVNULL)
    (out / 'manifest.json').write_text(json.dumps({
        'platform': 'macos-' + platform.machine(), 'versions': versions,
        'native_policy': selected_policy,
        'files': copied, 'distribution': 'local-acceptance-only',
        'license_review': 'NOTICE.md; corresponding third-party source and licenses required before public release',
    }, indent=2) + '\n')
    print(json.dumps({'tools': versions, 'native_files': len(copied)}))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument("--audio-only", action="store_true", help="Only local audio codecs and their approved dependencies")
    args = parser.parse_args()
    prepare(args.out.absolute(), args.audio_only)
