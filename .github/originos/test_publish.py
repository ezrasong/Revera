import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import publish as p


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


if __name__ == "__main__":
    unittest.main()
