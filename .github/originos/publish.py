"""Publish one verified OriginOS sync from GitHub Actions."""

import argparse
from datetime import datetime
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

import sign as signing

REPO = "ezrasong/sonolyth"
REPO_ID = 1495083747
WORKFLOW = "sync-originos.yml"
BRANCH = "feature/originos-edition"
APK = signing.APK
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


def trusted_run(run_id):
    path = f"actions/runs/{run_id}"
    return trusted(api(path), api(path + "/jobs")["jobs"])


def candidate(tree, build):
    name = f"originos-arm64-{tree}-{build}"
    artifacts = api(f"actions/artifacts?name={name}")["artifacts"]
    for item in artifacts:
        if item["expired"] or item["name"] != name:
            continue
        if trusted_run(item["workflow_run"]["id"]):
            return item
    return None


def latest_trusted_artifact(tree):
    prefix = f"originos-arm64-{tree}-"
    artifacts = api("actions/artifacts?per_page=100")["artifacts"]
    matches = []
    for item in artifacts:
        if item["expired"] or not item["name"].startswith(prefix):
            continue
        build = item["name"][len(prefix):]
        if not build.isdigit():
            continue
        if trusted_run(item["workflow_run"]["id"]):
            matches.append((int(build), item))
    if not matches:
        return None
    build, item = max(matches, key=lambda pair: pair[0])
    return build, item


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


def sign_candidate(item, directory, build):
    encoded = os.environ.get("ORIGINOS_KEYSTORE_BASE64", "")
    password = signing.password_from_secret(os.environ.get("ORIGINOS_KEYSTORE_PASSWORD", ""))
    keystore = signing.decode_keystore(encoded, Path(directory) / "signing.p12")
    staging = Path(directory) / "staged.apk"
    data = gh("api", f"repos/{REPO}/actions/artifacts/{item['id']}/zip")
    extract(item, data, staging)
    return signing.sign_apk(staging, Path(directory), build, keystore, password)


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


def dry_run_candidate():
    branch = api(f"commits/{BRANCH}")
    latest = api("releases/latest")
    trees = [branch["commit"]["tree"]["sha"]]
    match = re.fullmatch(r"originos-1\.1\.0-([1-9][0-9]*)", latest["tag_name"])
    if match:
        released = api(f"commits/{latest['tag_name']}")
        trees.append(released["commit"]["tree"]["sha"])
    for tree in dict.fromkeys(trees):
        found = latest_trusted_artifact(tree)
        if found:
            return found
    return None


def dry_run():
    found = dry_run_candidate()
    if not found:
        raise RuntimeError("No trusted OriginOS staging artifact is available for a dry run.")
    build, item = found
    with tempfile.TemporaryDirectory() as tmp:
        apk, checksum = sign_candidate(item, Path(tmp), build)
        digest = hashlib.sha256(apk.read_bytes()).hexdigest()
        if checksum.read_text(encoding="ascii").strip() != f"{digest}  {APK}":
            raise ValueError("Checksum file did not match the signed APK")
        print(
            f"Dry run passed: signed and verified build {build} from trusted artifact {item['id']}. "
            f"Nothing was published. SHA-256 {digest}"
        )


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true", help="Sign a trusted artifact without publishing")
    args = parser.parse_args(argv)

    if args.dry_run:
        dry_run()
        return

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
        sign_candidate(item, directory, build)
        publish(revision, directory, f"Synced Revera with the OriginOS player. "
                f"[Changes](https://github.com/{REPO}/compare/originos-1.1.0-{build-1}...{revision[0]})")


if __name__ == "__main__":
    print(datetime.now().astimezone().isoformat())
    main()
