"""Tests for the commit check of promote_release.py. Run: python3 -m unittest discover -s scripts -p 'test_*release*.py'"""

import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import promote_release as pr  # noqa: E402

SHA = "4d40cc8eed3e4d755a58b92aa01e2659d17a0d52"


class BuiltFromTest(unittest.TestCase):
    def test_a_pre_release_of_the_same_commit(self) -> None:
        self.assertTrue(pr.built_from("v1.0.0-rc.2 [4d40cc8]", SHA))

    def test_a_pre_release_of_another_commit(self) -> None:
        self.assertFalse(pr.built_from("v1.0.0-rc.1 [f3bd66c]", SHA))

    def test_a_longer_hash_still_has_to_match(self) -> None:
        self.assertTrue(pr.built_from("v1.0.0-rc.2 [4d40cc8eed3e]", SHA))
        self.assertFalse(pr.built_from("v1.0.0-rc.2 [4d40cc8eed3f]", SHA))

    def test_a_name_without_a_commit_is_not_trusted(self) -> None:
        self.assertFalse(pr.built_from("1.0.0", SHA))
        self.assertFalse(pr.built_from("v1.0.0 [rc]", SHA))
        self.assertFalse(pr.built_from("", SHA))
        self.assertFalse(pr.built_from(None, SHA))

    def test_the_commit_must_be_at_the_end(self) -> None:
        # A hash somewhere in a hand-written name is not the deploy's suffix.
        self.assertFalse(pr.built_from("[4d40cc8] edited by hand", SHA))

    def test_too_short_a_hash_is_not_a_commit(self) -> None:
        self.assertFalse(pr.built_from("v1.0.0 [4d40]", SHA))


class OutputTest(unittest.TestCase):
    def test_the_answer_lands_in_github_output(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "out")
            previous = os.environ.get("GITHUB_OUTPUT")
            os.environ["GITHUB_OUTPUT"] = path
            try:
                pr.write_output("promoted", "false")
            finally:
                if previous is None:
                    del os.environ["GITHUB_OUTPUT"]
                else:
                    os.environ["GITHUB_OUTPUT"] = previous
            self.assertEqual("promoted=false\n", Path(path).read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
