import base64
import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import publish as p
import sign as s


class PublisherTests(unittest.TestCase):
    def test_release_requires_both_jobs_from_the_fork(self):
        repo = {"id": p.REPO_ID}
        run = dict(repository=repo, head_repository=repo, head_branch="main",
                   path=f".github/workflows/{p.WORKFLOW}", event="schedule", conclusion="success")
        jobs = [dict(name=name, conclusion="success") for name in ("verify", "publish")]
        self.assertTrue(p.trusted(run, jobs))
        self.assertFalse(p.trusted(run, jobs[:1]))
        for change in (dict(head_branch="feature"), dict(head_repository={"id": 42}),
                       dict(conclusion="failure"), dict(path="other.yml"), dict(event="pull_request")):
            self.assertFalse(p.trusted(run | change, jobs))
        jobs[-1]["conclusion"] = "skipped"
        self.assertFalse(p.trusted(run, jobs))

    @patch("publish.api")
    def test_only_a_new_descendant_gets_the_next_build(self, api):
        head = dict(sha="a", commit={"tree": {"sha": "b"}})
        release = dict(tag_name="originos-1.1.0-16")
        api.side_effect = [head, release, head]
        self.assertIsNone(p.target())
        api.side_effect = [head, release, dict(sha="c"), dict(status="diverged")]
        with self.assertRaises(ValueError):
            p.target()
        api.side_effect = [head, release, dict(sha="c"), dict(status="ahead")]
        self.assertEqual(("a", "b", 17), p.target())

    def test_rejects_wrong_hash_and_unexpected_archive_contents(self):
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "candidate.apk"
            for name in ("../app-release.apk", "app-release.apk"):
                data = io.BytesIO()
                with zipfile.ZipFile(data, "w") as archive:
                    archive.writestr(name, b"fake")
                raw = data.getvalue()
                with self.assertRaises(ValueError):
                    p.extract({"digest": "wrong"}, raw, dest)
                item = {"digest": "sha256:" + hashlib.sha256(raw).hexdigest()}
                if name.startswith(".."):
                    with self.assertRaises(ValueError):
                        p.extract(item, raw, dest)
                else:
                    p.extract(item, raw, dest)
                    self.assertEqual(b"fake", dest.read_bytes())

    @patch("publish.gh")
    @patch("publish.target", return_value=None)
    def test_stale_candidate_never_creates_release(self, target, gh):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            (directory / p.APK).write_bytes(b"fake")
            digest = hashlib.sha256(b"fake").hexdigest()
            (directory / (p.APK + ".sha256")).write_text(f"{digest}  {p.APK}")
            with self.assertRaises(ValueError):
                p.publish(("a", "b", 17), directory, "test")
            gh.assert_not_called()

    @patch("publish.publish")
    @patch("publish.sign_candidate")
    @patch("publish.dry_run_candidate", return_value=(17, {"id": 4}))
    def test_dry_run_signs_without_publishing(self, candidate, sign_candidate, publish):
        def fake_sign(item, directory, build):
            apk = Path(directory) / p.APK
            apk.write_bytes(b"fake")
            digest = hashlib.sha256(b"fake").hexdigest()
            checksum = Path(directory) / (p.APK + ".sha256")
            checksum.write_text(f"{digest}  {p.APK}\n", encoding="ascii")
            return apk, checksum

        sign_candidate.side_effect = fake_sign
        p.dry_run()
        sign_candidate.assert_called_once_with({"id": 4}, unittest.mock.ANY, 17)
        publish.assert_not_called()

    @patch("publish.dry_run_candidate", return_value=None)
    def test_dry_run_requires_a_trusted_artifact(self, candidate):
        with self.assertRaises(RuntimeError):
            p.dry_run()


class SigningTests(unittest.TestCase):
    @staticmethod
    def badging(build=17):
        code = s.BASE_VERSION_CODE + build
        return (
            f"package: name='com.spotify.music' versionCode='{code}' "
            f"versionName='1.1.0-originos.{build}'\n"
            "sdkVersion:'26'\n"
            "native-code: 'arm64-v8a'\n"
        )

    def test_accepts_only_the_expected_package_version_and_abi(self):
        s.assert_package(self.badging(), 17)
        for badging in (
            self.badging(18),
            self.badging().replace("com.spotify.music", "com.spotify.music.other"),
            self.badging().replace("arm64-v8a", "armeabi-v7a arm64-v8a"),
            "sdkVersion:'26'\n" + self.badging(),
        ):
            with self.assertRaises(RuntimeError):
                s.assert_package(badging, 17)

    def test_requires_one_expected_release_signer(self):
        good = (
            "Verifies\n"
            "Verified using v2 scheme (APK Signature Scheme v2): true\n"
            "Number of signers: 1\n"
            "Signer #1 certificate DN: CN=OriginOS\n"
            f"Signer #1 certificate SHA-256 digest: {s.EXPECTED_CERT}\n"
            "Signer #1 certificate SHA-1 digest: 0000\n"
        )
        s.assert_release_certificate(good)
        for bad in (
            good.replace(s.EXPECTED_CERT, "0" * 64),
            good.replace("Number of signers: 1", "Number of signers: 2"),
            good + f"Signer #2 certificate SHA-256 digest: {s.EXPECTED_CERT}\n",
            good.replace("Verifies\n", ""),
        ):
            with self.assertRaises(RuntimeError):
                s.assert_release_certificate(bad)

    def test_keystore_secret_decoding_ignores_wrapping_whitespace(self):
        raw = b"fake-keystore-bytes"
        encoded = base64.b64encode(raw).decode("ascii")
        wrapped = encoded[:8] + "\r\n " + encoded[8:] + "\n"
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "signing.p12"
            self.assertEqual(dest, s.decode_keystore(wrapped, dest))
            self.assertEqual(raw, dest.read_bytes())
            for bad in ("", "%%%not-base64%%%"):
                with self.assertRaises(ValueError):
                    s.decode_keystore(bad, dest)

    def test_password_secret_strips_only_wrapping_line_endings(self):
        self.assertEqual("secret", s.password_from_secret("secret\r\n"))
        for bad in ("", "\n", "line1\nline2", "bad\rpassword"):
            with self.assertRaises(ValueError):
                s.password_from_secret(bad)


if __name__ == "__main__":
    unittest.main()
