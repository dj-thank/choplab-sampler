"""Select an available arm64 iPad A16 and record the actual CI toolchain."""
import datetime, json, os, platform, subprocess
from pathlib import Path

def read(*args):
    return subprocess.check_output(args, text=True, stderr=subprocess.STDOUT).strip()

if platform.system() != 'Darwin' or platform.machine() != 'arm64':
    raise SystemExit('ARM64 macOS is required; simulator execution cannot be skipped.')
runtimes = json.loads(read('xcrun', 'simctl', 'list', '--json', 'runtimes'))['runtimes']
devices = json.loads(read('xcrun', 'simctl', 'list', '--json', 'devices', 'available'))['devices']
candidates = []
for runtime in runtimes:
    if not runtime.get('isAvailable') or not runtime['identifier'].startswith('com.apple.CoreSimulator.SimRuntime.iOS-'):
        continue
    for device in devices.get(runtime['identifier'], []):
        if device.get('isAvailable') and device['name'] == 'iPad (A16)':
            candidates.append((tuple(map(int, runtime['version'].split('.'))), runtime, device))
if not candidates:
    raise SystemExit('No available iPad (A16) simulator and iOS runtime; native tests are not accepted as skipped.')
_, runtime, device = max(candidates, key=lambda item: item[0])
phase = os.environ.get("CHOPLAB_APPLE_PHASE", "build")
if phase not in ("build", "simulator"):
    raise SystemExit("Invalid Apple evidence phase")
report = {
    'scope': 'shared-framework-build-and-selected-simulator-unit-tests-only',
    'observedAtUtc': datetime.datetime.now(datetime.timezone.utc).isoformat(),
    'sourceRevision': read('git', 'rev-parse', 'HEAD'),
    'headRevision': os.environ['FOUNDATION_HEAD_REVISION'],
    'macos': read('sw_vers'), 'architecture': platform.machine(),
    'xcode': read('xcodebuild', '-version'),
    'iphoneosSdk': read('xcrun', '--sdk', 'iphoneos', '--show-sdk-version'),
    'iphonesimulatorSdk': read('xcrun', '--sdk', 'iphonesimulator', '--show-sdk-version'),
    'phase': phase,
    'simulator': {'name': device['name'], 'runtime': runtime['name'],
                  'version': runtime['version'], 'build': runtime['buildversion']},
    'physicalDeviceTested': False, 'appBuilt': False, 'appSigningPerformed': False,
}
root = Path('dist/ipad-native-foundation-evidence')
root.mkdir(parents=True, exist_ok=True)
if phase == "build":
    report.update(java=read('java', '-version'), gradle=read('./gradlew', '--version'))
else:
    report["scope"] = "isolated-simulator-app-verification"
    if report['sourceRevision'] != os.environ['FOUNDATION_SOURCE_REVISION']:
        raise SystemExit("Simulator checkout differs from the package build")
(root / 'toolchain.json').write_text(json.dumps(report, indent=2) + '\n')
with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
    output.write('device=' + device['udid'] + '\n')
print(json.dumps(report, indent=2))
