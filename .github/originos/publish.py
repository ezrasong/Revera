"""Publish one verified sync from the owner's Windows account. No checkout is executed."""

from datetime import datetime
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

REPO = "ezrasong/sonolyth"
REPO_ID = 1495083747
WORKFLOW = "sync-originos.yml"
BRANCH = "feature/originos-edition"
APK = "Spotify-OriginOS-arm64.apk"
HERE = Path(__file__).resolve().parent


def gh(*args):
    return subprocess.check_output(["gh", *args], cwd=HERE, timeout=300)


def api(path):
    return json.loads(gh("api", f"repos/{REPO}/{path}"))


def target():
    head = api(f"commits/{BRANCH}")
    latest = api("releases/latest")
    tag = latest["tag_name"]
    match = re.fullmatch(r"originos-1\.1\.0-([1-9][0-9]*)", tag)
    if not match:
        raise ValueError("Unexpected release series")
    previous = api(f"commits/{tag}")
    if head["sha"] == previous["sha"]:
        return None
    if api(f"compare/{tag}...{head['sha']}")["status"] != "ahead":
        raise ValueError("The release branch does not descend from the last release")
    return head["sha"], head["commit"]["tree"]["sha"], int(match[1]) + 1


def trusted(run, jobs):
    return (
        run["repository"]["id"] == run["head_repository"]["id"] == REPO_ID
        and run["path"] == f".github/workflows/{WORKFLOW}"
        and run["head_branch"] == "main"
        and run["event"] in ("schedule", "workflow_dispatch")
        and run["conclusion"] == "success"
        and {"verify", "publish"} <= {j["name"] for j in jobs if j["conclusion"] == "success"}
    )


def candidate(tree, build):
    name = f"originos-arm64-{tree}-{build}"
    artifacts = api(f"actions/artifacts?name={name}")["artifacts"]
    for item in artifacts:
        if item["expired"] or item["name"] != name:
            continue
        path = f"actions/runs/{item['workflow_run']['id']}"
        if trusted(api(path), api(path + "/jobs")["jobs"]):
            return item
    return None


def extract(item, data, dest):
    if item["digest"] != "sha256:" + hashlib.sha256(data).hexdigest():
        raise ValueError("Artifact digest mismatch")
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        if archive.namelist() != ["app-release.apk"]:
            raise ValueError("Expected exactly one staging APK")
        info = archive.infolist()[0]
        if not 0 < info.file_size <= 300 * 1024 * 1024:
            raise ValueError("Unexpected APK size")
        with archive.open(info) as source, dest.open("xb") as output:
            shutil.copyfileobj(source, output)


def publish(revision, directory, notes):
    sha, _, build = revision
    tag = f"originos-1.1.0-{build}"
    apk = directory / APK
    checksum = directory / (APK + ".sha256")
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    if checksum.read_text(encoding="ascii").strip() != f"{digest}  {APK}":
        raise ValueError("APK changed after signing")
    if target() != revision:
        raise ValueError("Branch or release changed during signing")
    body = (
        f"{notes}\n\nDownload **{APK}** to update the existing Sonolyth installation. "
        "This independently signed OriginOS build uses com.spotify.music and cannot coexist "
        "with the official Spotify app. It is unaffiliated with Spotify.\n\n"
        "Based on [Revera](https://github.com/caruno-git/Revera) and "
        "[Myspoti](https://github.com/kota-zo/myspoti). "
        f"[GPL-3.0 source](https://github.com/{REPO}/tree/{sha})"
    )
    result = gh("release", "create", tag, str(apk), str(checksum), "--repo", REPO,
                "--target", sha, "--title", f"Sonolyth 1.1.0 - OriginOS {build}",
                "--notes", body, "--latest")
    print(result.decode().strip())
    release = api(f"releases/tags/{tag}")
    assets = {a["name"]: a["digest"] for a in release["assets"]}
    if (api(f"commits/{tag}")["sha"] != sha or release["draft"] or release["prerelease"]
            or assets.get(APK) != "sha256:" + digest or checksum.name not in assets):
        raise ValueError("Published release verification failed")


def main():
    revision = target()
    if not revision:
        print("Already released")
        return
    _, tree, build = revision
    item = candidate(tree, build)
    if not item:
        print("Waiting for a successful sync of this tree")
        return
    with tempfile.TemporaryDirectory() as tmp:
        directory = Path(tmp)
        staging = directory / "staged.apk"
        data = gh("api", f"repos/{REPO}/actions/artifacts/{item['id']}/zip")
        extract(item, data, staging)
        subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-File",
                        str(HERE / "sign.ps1"), "-Candidate", str(staging),
                        "-OutputDirectory", tmp, "-Build", str(build)], check=True, timeout=180)
        publish(revision, directory, f"Synced Revera with the OriginOS player. "
                f"[Changes](https://github.com/{REPO}/compare/originos-1.1.0-{build-1}...{revision[0]})")


if __name__ == "__main__":
    print(datetime.now().astimezone().isoformat())
    main()
