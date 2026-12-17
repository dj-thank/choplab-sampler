"""Prepare pinned public Windows import tools, with upstream checksums and notices."""
from pathlib import Path
import hashlib, http.client, json, shutil, tempfile, time, urllib.error, urllib.request, zipfile, argparse
try:
    from scripts import windows_audio_runtime
except ModuleNotFoundError:
    import windows_audio_runtime

# Upstream mirrors answer these while overloaded or rate limiting; anything else is a real failure.
TRANSIENT_HTTP = {408, 425, 429, 500, 502, 503, 504}
TRANSIENT_NETWORK = (urllib.error.URLError, http.client.HTTPException, ConnectionError, TimeoutError)


def retrying(action, attempts=4, wait=5.0, sleep=time.sleep):
    """Runs action(), retrying only transient HTTP and network failures with growing waits."""
    for attempt in range(1, attempts + 1):
        try:
            return action()
        except urllib.error.HTTPError as error:
            if error.code not in TRANSIENT_HTTP or attempt == attempts:
                raise
        except TRANSIENT_NETWORK:
            if attempt == attempts:
                raise
        sleep(wait * attempt)


def fetch(url, timeout=30, opener=urllib.request.urlopen, **retry):
    def read():
        with opener(url, timeout=timeout) as response:
            return response.read()
    return retrying(read, **retry)


def download(url, target, opener=urllib.request.urlopen, *, expected_sha256=None, **retry):
    """Validate pinned downloads before atomically replacing a stale generated file."""
    if target.is_symlink():
        raise ValueError("Refusing a symlink in the generated tool directory")
    if target.is_file() and (expected_sha256 is None or digest(target) == expected_sha256):
        return

    def attempt():
        partial = None
        try:
            with opener(url, timeout=60) as response, tempfile.NamedTemporaryFile(
                    dir=target.parent, prefix=target.name + ".", suffix=".part", delete=False) as output:
                partial = Path(output.name)
                shutil.copyfileobj(response, output)
            if expected_sha256 is not None and digest(partial) != expected_sha256:
                raise ValueError(f"{target.name} checksum mismatch")
            partial.replace(target)
        finally:
            if partial is not None:
                partial.unlink(missing_ok=True)
    retrying(attempt, **retry)


def digest(path):
    h=hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024*1024),b""):h.update(block)
    return h.hexdigest()

QUICKJS_PIN = json.loads((Path(__file__).resolve().parents[1] / "config/windows-quickjs.json").read_text(encoding="utf-8"))
YTDLP_SHA256 = "4ecf269cf8d492df9a1e5c8b52658a2b531bb18cb7739045229707fa3d8c76b6"
YTDLP_LICENSE_SHA256 = "7e12e5df4bae12cb21581ba157ced20e1986a0508dd10d0e8a4ab9a4cf94e85c"
FFMPEG_URL = "https://github.com/GyanD/codexffmpeg/releases/download/8.1.2/ffmpeg-8.1.2-essentials_build.zip"
FFMPEG_SHA256 = "db580001caa24ac104c8cb856cd113a87b0a443f7bdf47d8c12b1d740584a2ec"
TOOL_VERSIONS = {"ytDlp": "2026.12.12", "ffmpeg": "8.1.2", "quickjs": QUICKJS_PIN["version"]}
REQUIRED_FILES = {"yt-dlp.exe", "ffmpeg.exe", "ffprobe.exe", "qjs.exe", "yt-dlp-LICENSE.txt", "FFmpeg-LICENSE.txt", "QuickJS-LICENSE.txt"}


def quickjs_valid(out):
    return all((out / pin["filename"]).is_file()
               and not (out / pin["filename"]).is_symlink()
               and (out / pin["filename"]).stat().st_size == pin["bytes"]
               and digest(out / pin["filename"]) == pin["sha256"]
               for pin in (QUICKJS_PIN["windows"], QUICKJS_PIN["license"]))


def cache_valid(out, audio_profile=None):
    try:
        prior = json.loads((out / "runtime.json").read_text(encoding="utf-8"))
        hashes = prior.get("sha256", {})
        audio_files = windows_audio_runtime.pinned_files(audio_profile) if audio_profile else {}
        audio_hash = windows_audio_runtime.inputs_hash(audio_profile) if audio_profile else None
        return (all(prior.get(key) == value for key, value in TOOL_VERSIONS.items())
                and hashes.get("yt-dlp.exe") == YTDLP_SHA256
                and hashes.get("yt-dlp-LICENSE.txt") == YTDLP_LICENSE_SHA256
                and prior.get("quickjsSource") == QUICKJS_PIN
                and prior.get("ffmpegAudioInputsSha256") == audio_hash
                and prior.get("ffmpegArchiveSha256") == (None if audio_profile else FFMPEG_SHA256)
                and all((out / name).is_file() and not (out / name).is_symlink()
                        and (out / name).stat().st_size == pin["bytes"]
                        and digest(out / name) == pin["sha256"] for name, pin in audio_files.items())
                and quickjs_valid(out)
                and not any((out/name).exists() for name in ("node.exe", "Node-LICENSE.txt", "node-package.zip"))
                and set(hashes) == REQUIRED_FILES | set(audio_files)
                and all(not (out/name).is_symlink() and (out/name).is_file()
                        and digest(out/name) == value for name, value in hashes.items()))
    except (OSError, ValueError, TypeError, AttributeError):
        return False


def main():
    parser=argparse.ArgumentParser(); parser.add_argument("--out",type=Path,required=True)
    parser.add_argument("--ffmpeg-audio-runtime", type=Path, help="Exact pinned candidate directory; Windows execution is a separate gate")
    args=parser.parse_args()
    out=args.out.resolve();out.mkdir(parents=True,exist_ok=True)
    manifest=out/"runtime.json"
    audio_profile = windows_audio_runtime.load_profile() if args.ffmpeg_audio_runtime else None
    audio_files = windows_audio_runtime.validate_directory(args.ffmpeg_audio_runtime, audio_profile) if audio_profile else {}
    if cache_valid(out, audio_profile):return
    if manifest.exists():
        prior = json.loads(manifest.read_text())
        if bool(prior.get("ffmpegAudioInputsSha256")) != bool(audio_profile):
            raise ValueError("Use a separate generated tool directory when switching FFmpeg variants")
    version = TOOL_VERSIONS["ytDlp"]
    release = f"https://github.com/yt-dlp/yt-dlp/releases/download/{version}/"
    download(release + "yt-dlp.exe", out / "yt-dlp.exe", expected_sha256=YTDLP_SHA256)
    # Never copy ambient PATH tools: notices and hashes describe these exact upstream versions.
    if audio_profile:
        for name in audio_files:
            target = out / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(args.ffmpeg_audio_runtime / name, target)
    else:
        archive = out / "ffmpeg-package.zip"
        download(FFMPEG_URL, archive, expected_sha256=FFMPEG_SHA256)
        with zipfile.ZipFile(archive) as z:
            for leaf in ["ffmpeg.exe","ffprobe.exe","LICENSE"]:
                candidates=[n for n in z.namelist() if n.endswith("/"+leaf)]
                if len(candidates)!=1:raise ValueError("Ambiguous FFmpeg archive member")
                target=out/("FFmpeg-LICENSE.txt" if leaf=="LICENSE" else leaf)
                with z.open(candidates[0]) as source,target.open("wb") as dest:shutil.copyfileobj(source,dest)
        archive.unlink()
    for pin in (QUICKJS_PIN["windows"], QUICKJS_PIN["license"]):
        download(pin["url"], out / pin["filename"], expected_sha256=pin["sha256"])
    if not quickjs_valid(out):raise ValueError("QuickJS upstream binary/license identity mismatch")
    download(f"https://raw.githubusercontent.com/yt-dlp/yt-dlp/{version}/LICENSE", out / "yt-dlp-LICENSE.txt",
             expected_sha256=YTDLP_LICENSE_SHA256)
    # This directory is generated by this tool; remove only the previous known
    # Node payload after the replacement and its notice have been verified.
    for name in ("node.exe", "Node-LICENSE.txt", "node-package.zip"):
        (out / name).unlink(missing_ok=True)
    receipt = {**TOOL_VERSIONS, "quickjsSource": QUICKJS_PIN,
        "ffmpegArchiveSha256": None if audio_profile else FFMPEG_SHA256,
        "ffmpegAudioInputsSha256": windows_audio_runtime.inputs_hash(audio_profile) if audio_profile else None,
        "sources":[release,audio_profile["ffmpeg"]["url"] if audio_profile else FFMPEG_URL,QUICKJS_PIN["upstreamRelease"]],
        "sha256":{name:digest(out/name) for name in sorted(REQUIRED_FILES | set(audio_files))}}
    with tempfile.TemporaryDirectory(dir=out) as temporary:
        pending = Path(temporary) / "runtime.json"
        pending.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        pending.replace(manifest)
    if not cache_valid(out, audio_profile):
        raise ValueError("Windows import tools failed post-install verification")
    print("Windows import tools prepared and hashed")
if __name__=="__main__":main()
