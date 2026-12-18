"""CI preflight for the *same* preview distribution on both Mac runners."""
import argparse
import json
from pathlib import Path
import re
from zipfile import ZipFile

if __package__:
    from .install_mac_preview import digest, macos_version
else:
    from install_mac_preview import digest, macos_version


def check_archive(archive, source, expected_sha256):
    if not re.fullmatch(r'[a-f0-9]{40}', source):
        raise ValueError('Missing Mac package revision')
    actual = digest(archive)
    if actual != expected_sha256:
        raise ValueError('Mac distribution ZIP differs from the build job')
    if archive.with_suffix('.zip.sha256').read_text(encoding='ascii').splitlines() != [f'{actual}  {archive.name}']:
        raise ValueError('Mac distribution checksum file does not describe this ZIP')
    with ZipFile(archive) as distribution:
        if distribution.namelist().count('manifest.json') != 1:
            raise ValueError('Expected exactly one Mac package manifest')
        manifest = json.loads(distribution.read('manifest.json'))
    if manifest['source'] != source or manifest['working_tree_dirty'] is not False:
        raise ValueError('Expected a clean Mac build of this checkout')
    if (manifest['profile'] != 'preview-next' or manifest['signing'] != 'local-ad-hoc'
            or manifest['notarized'] is not False):
        raise ValueError('Expected a locally signed NEXT preview')
    minimum = manifest['minimum_system_version']
    if macos_version(minimum) > (15, 0, 0):
        raise ValueError(f'Mac tools raised the minimum macOS version to {minimum}')
    return actual, minimum


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    parser.add_argument('source')
    parser.add_argument('expected_sha256')
    args = parser.parse_args()
    sha256, minimum = check_archive(args.archive, args.source, args.expected_sha256)
    print(f'Verified Mac distribution source={args.source} sha256={sha256} minimum={minimum}')
