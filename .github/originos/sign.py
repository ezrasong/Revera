"""Sign and verify an ARM64 OriginOS update with the existing release key."""

from __future__ import annotations

import base64
import hashlib
import os
from pathlib import Path
import re
import subprocess

APK = "Spotify-OriginOS-arm64.apk"
EXPECTED_CERT = "0f1c4196881ae30258c86d1e89c188afea8eba1dde50668cb767aea0e574f021"
KEY_ALIAS = "revera-personal"
BUILD_TOOLS = "37.0.0"
BASE_VERSION_CODE = 100105
PASSWORD_ENV = "ORIGINOS_SIGN_PASS"

_CERT_RE = re.compile(r"^.*certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$", re.MULTILINE)


def _invoke(tool: Path, *args: object) -> list[str]:
    tool_str = str(tool)
    if os.name == "nt" and tool.suffix.lower() in {".bat", ".cmd"}:
        return [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/s", "/c", tool_str, *(str(arg) for arg in args)]
    return [tool_str, *(str(arg) for arg in args)]


def _run(args: list[str], env: dict[str, str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        args,
        env=env,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=180,
    )


def _require_ok(result: subprocess.CompletedProcess[str], action: str) -> str:
    if result.returncode != 0:
        detail = "\n".join(part.strip() for part in (result.stdout, result.stderr) if part and part.strip())
        raise RuntimeError(f"{action} failed (exit {result.returncode})" + (f":\n{detail}" if detail else ""))
    return (result.stdout or "") + (("\n" + result.stderr) if result.stderr else "")


def android_tools(env: dict[str, str] | None = None) -> tuple[Path, Path]:
    env = os.environ if env is None else env
    sdk = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT")
    if not sdk:
        raise RuntimeError("ANDROID_HOME is not set")
    tools = Path(sdk) / "build-tools" / BUILD_TOOLS
    aapt2 = tools / ("aapt2.exe" if os.name == "nt" else "aapt2")
    apksigner = tools / ("apksigner.bat" if os.name == "nt" else "apksigner")
    for tool in (aapt2, apksigner):
        if not tool.is_file():
            raise RuntimeError(f"Missing Android build tool: {tool}")
    return aapt2, apksigner


def assert_package(badging: str, build: int) -> None:
    lines = badging.splitlines()
    version_code = BASE_VERSION_CODE + build
    prefix = (
        f"package: name='com.spotify.music' versionCode='{version_code}' "
        f"versionName='1.1.0-originos.{build}'"
    )
    native_codes = {line.strip() for line in lines}
    if not lines or not lines[0].startswith(prefix) or "native-code: 'arm64-v8a'" not in native_codes:
        raise RuntimeError("Wrong package, version or architecture.")


def assert_originos_package(tools: tuple[Path, Path], apk: Path, build: int, env: dict[str, str]) -> None:
    aapt2, _ = tools
    result = _run(_invoke(aapt2, "dump", "badging", apk), env)
    assert_package(_require_ok(result, "Reading APK metadata"), build)


def assert_release_certificate(verify_output: str) -> None:
    lines = {line.strip() for line in verify_output.splitlines()}
    digests = [match.group(1).lower() for match in _CERT_RE.finditer(verify_output)]
    if "Verifies" not in lines or "Number of signers: 1" not in lines or digests != [EXPECTED_CERT]:
        raise RuntimeError("Signed APK did not verify with the existing release certificate.")


def decode_keystore(secret_base64: str, destination: Path) -> Path:
    encoded = "".join(secret_base64.split())
    if not encoded:
        raise ValueError("Signing keystore secret is empty")
    try:
        raw = base64.b64decode(encoded, validate=True)
    except ValueError as error:
        raise ValueError("Signing keystore secret is not valid base64") from error
    if not 0 < len(raw) <= 1024 * 1024:
        raise ValueError("Unexpected signing keystore size")
    destination.write_bytes(raw)
    if os.name != "nt":
        destination.chmod(0o600)
    return destination


def password_from_secret(value: str) -> str:
    password = value.rstrip("\r\n")
    if not password or "\r" in password or "\n" in password:
        raise ValueError("Invalid signing password secret")
    return password


def sign_apk(
    candidate: Path,
    output_directory: Path,
    build: int,
    keystore: Path,
    password: str,
    env: dict[str, str] | None = None,
) -> tuple[Path, Path]:
    env = dict(os.environ if env is None else env)
    tools = android_tools(env)
    aapt2, apksigner = tools

    assert_originos_package(tools, candidate, build, env)
    staging_verify = _run(_invoke(apksigner, "verify", candidate), env)
    _require_ok(staging_verify, "Staging APK signature verification")

    output_directory.mkdir(parents=True, exist_ok=True)
    apk = output_directory / APK
    apk.unlink(missing_ok=True)
    signing_env = env.copy()
    signing_env[PASSWORD_ENV] = password
    try:
        result = _run(
            _invoke(
                apksigner,
                "sign",
                "--ks", keystore,
                "--ks-key-alias", KEY_ALIAS,
                "--ks-pass", f"env:{PASSWORD_ENV}",
                "--key-pass", f"env:{PASSWORD_ENV}",
                "--v4-signing-enabled", "false",
                "--out", apk,
                candidate,
            ),
            signing_env,
        )
        _require_ok(result, "Signing the update")
    finally:
        signing_env.pop(PASSWORD_ENV, None)

    assert_originos_package(tools, apk, build, env)
    verify = _run(_invoke(apksigner, "verify", "--verbose", "--print-certs", apk), env)
    assert_release_certificate(_require_ok(verify, "Signed APK verification"))

    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    checksum = output_directory / (APK + ".sha256")
    checksum.write_text(f"{digest}  {APK}\n", encoding="ascii")
    return apk, checksum
