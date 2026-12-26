#!/usr/bin/env python3
"""
Tests of upload_dem.py; rclone and the bucket are played, nothing leaves the machine.

    /tmp/dem-venv/bin/python data_pipeline/test_upload_dem.py
"""

import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import upload_dem as ud  # noqa: E402

NEAR = "v1/1s/N50/N50E014.dem"
SOUTH = "v1/1s/N34/N34W005.dem"


class FakeRclone:
    """Answers `lsjson` with [bucket] and remembers every call that would send something."""

    def __init__(self, bucket=None, failing=()):
        self.bucket = bucket or {}
        self.failing = failing
        self.sent = []
        self.listed = []

    def __call__(self, arguments, capture=False):
        command = arguments[0]
        if command in self.failing:
            raise RuntimeError(f"rclone {command} failed")
        if command == "lsjson":
            return json.dumps([{"Path": p, "Size": s} for p, s in self.bucket.items()])
        self.sent.append(command)
        with open(arguments[arguments.index("--files-from-raw") + 1], encoding="utf-8") as f:
            self.listed.append(f.read().split())
        return ""


class UploadTest(unittest.TestCase):

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.out = self.directory.name
        self.put("NOTICE.txt", 10)

    def put(self, path, size):
        full = os.path.join(self.out, path)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "wb") as f:
            f.write(bytes(size))

    def upload(self, rclone, limit=1000, exclude=(), dry_run=False):
        return ud.upload(self.out, "r2:bucket", exclude, limit=limit, dry_run=dry_run, rclone=rclone)

    def test_the_limit_stays_under_what_cloudflare_gives_away(self):
        self.assertLess(ud.LIMIT_BYTES, 10_000_000_000)

    def test_a_set_that_fits_is_copied_and_then_checked(self):
        self.put(NEAR, 990)
        rclone = FakeRclone()

        self.assertEqual(0, self.upload(rclone))

        self.assertEqual(["copy", "check"], rclone.sent)
        self.assertEqual([["NOTICE.txt", NEAR]] * 2, rclone.listed)

    def test_one_byte_over_the_limit_sends_nothing(self):
        self.put(NEAR, 991)
        rclone = FakeRclone()

        self.assertEqual(1, self.upload(rclone))

        self.assertEqual([], rclone.sent)

    def test_what_the_bucket_holds_already_counts(self):
        self.put(NEAR, 500)
        rclone = FakeRclone({"v2/other.dem": 600})

        self.assertEqual(1, self.upload(rclone))

        self.assertEqual([], rclone.sent)

    def test_a_file_that_replaces_its_older_version_counts_once(self):
        self.put(NEAR, 900)

        self.assertEqual(0, self.upload(FakeRclone({NEAR: 800})))

    def test_excluded_squares_are_neither_counted_nor_sent(self):
        self.put(NEAR, 500)
        self.put(SOUTH, 900)
        rclone = FakeRclone()

        self.assertEqual(0, self.upload(rclone, exclude=[(34, -25, 35, 44)]))

        self.assertEqual(["NOTICE.txt", NEAR], rclone.listed[0])

    def test_an_excluded_square_the_bucket_holds_still_counts(self):
        self.put(NEAR, 500)
        self.put(SOUTH, 900)

        self.assertEqual(1, self.upload(FakeRclone({SOUTH: 900}), exclude=[(34, -25, 35, 44)]))

    def test_unfinished_files_are_not_sent(self):
        self.put(NEAR, 100)
        self.put(NEAR + ".part", 100)
        rclone = FakeRclone()

        self.upload(rclone)

        self.assertEqual(["NOTICE.txt", NEAR], rclone.listed[0])

    def test_a_bucket_that_cannot_be_listed_sends_nothing(self):
        self.put(NEAR, 100)
        rclone = FakeRclone(failing=("lsjson",))

        with self.assertRaises(RuntimeError):
            self.upload(rclone)

        self.assertEqual([], rclone.sent)

    def test_a_dry_run_sends_nothing(self):
        self.put(NEAR, 100)
        rclone = FakeRclone()

        self.assertEqual(0, self.upload(rclone, dry_run=True))

        self.assertEqual([], rclone.sent)

    def test_an_empty_directory_is_an_error(self):
        self.assertEqual(1, self.upload(FakeRclone()))


if __name__ == "__main__":
    unittest.main()
