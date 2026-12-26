#!/usr/bin/env python3
"""
Tests for generate_dem.py. They need numpy and no network.

    python3 data_pipeline/test_generate_dem.py                          (from the repository root)
    python3 data_pipeline/test_generate_dem.py --write-fixture <dir>

`--write-fixture` writes `void_edge.dem` and `void_edge.hgt`, which the Kotlin `CompactDemCodecTest`
reads: the decoder in the app is tested against this encoder, not against its own twin.
"""

import gzip
import os
import struct
import sys
import tempfile
import unittest

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import generate_dem as gd  # noqa: E402

VOID = -32768


def fixture_grid():
    """9 x 9 posts with voids in a corner, on edges and inside, and the extremes of the type."""
    grid = (np.arange(81, dtype=np.int32) * 37 % 2900 - 50).reshape(9, 9).astype(np.int16)
    grid[0, 0] = VOID
    grid[0, 5] = VOID
    grid[4, 0] = VOID
    grid[8, 8] = VOID
    grid[3:5, 3:6] = VOID
    grid[6, 6] = 32767
    grid[6, 7] = VOID
    grid[7, 2] = 0
    return grid


def skadi(grid):
    return gzip.compress(grid.astype(">i2").tobytes())


class CodecTest(unittest.TestCase):

    def test_round_trip_keeps_voids_and_extremes(self):
        grid = fixture_grid()
        np.testing.assert_array_equal(gd.decode(gd.encode(grid)), grid)

    def test_round_trip_of_a_random_grid_over_the_whole_range(self):
        grid = np.random.default_rng(1).integers(-32768, 32768, (50, 50)).astype(np.int16)
        np.testing.assert_array_equal(gd.decode(gd.encode(grid)), grid)

    def test_header_and_residuals_are_the_documented_layout(self):
        data = gd.encode(np.array([[10, 13], [20, 30]], np.int16))
        self.assertEqual(struct.unpack(">iii", data[:12]), (0x4344454D, 1, 2))
        # W+N-NW inside, W in row 0, N in column 0, 0 at the origin.
        self.assertEqual(struct.unpack(">4h", gzip.decompress(data[12:])), (10, 3, 10, 7))

    def test_the_same_grid_gives_the_same_bytes(self):
        self.assertEqual(gd.encode(fixture_grid()), gd.encode(fixture_grid()))

    def test_a_damaged_file_is_refused(self):
        good = gd.encode(fixture_grid())
        payload = gzip.decompress(good[12:])
        for name, bad in {
            "magic": b"XXXX" + good[4:],
            "version": good[:4] + struct.pack(">i", 2) + good[8:],
            "truncated gzip": good[:-20],
            "short payload": good[:12] + gzip.compress(payload[:-2]),
            "long payload": good[:12] + gzip.compress(payload + b"\0\0"),
            "header only": good[:8],
        }.items():
            with self.subTest(name), self.assertRaises(ValueError):
                gd.decode(bad)


class TileTest(unittest.TestCase):

    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        ramp = np.random.default_rng(2).integers(0, 9, (gd.FULL_SIDE, gd.FULL_SIDE))
        self.hills = (ramp.cumsum(1) // 8).astype(np.int16)

    def path(self, res, name):
        return gd.tile_path(self.dir.name, res, name)

    def test_a_land_tile_is_written_in_both_resolutions(self):
        raw = skadi(self.hills)
        row = gd.process_tile(self.dir.name, "N50E014", lambda name: raw)
        self.assertEqual(row.status, "ok")
        self.assertTrue(self.path("1s", "N50E014").endswith(os.path.join("v1", "1s", "N50", "N50E014.dem")))
        with open(self.path("1s", "N50E014"), "rb") as f:
            np.testing.assert_array_equal(gd.decode(f.read()), self.hills)
        with open(self.path("3s", "N50E014"), "rb") as f:
            coarse = gd.decode(f.read())
        self.assertEqual(coarse.shape, (gd.COARSE_SIDE, gd.COARSE_SIDE))
        np.testing.assert_array_equal(coarse, self.hills[::3, ::3])
        self.assertEqual(row.full_bytes, os.path.getsize(self.path("1s", "N50E014")))
        self.assertEqual(row.coarse_bytes, os.path.getsize(self.path("3s", "N50E014")))

    def test_a_tile_that_does_not_get_smaller_is_left_to_skadi(self):
        # Noise has no slope to predict: the residuals carry more than the samples did.
        noise = np.random.default_rng(3).integers(0, 200, self.hills.shape).astype(np.int16)
        row = gd.process_tile(self.dir.name, "N55E004", lambda name: skadi(noise))
        self.assertEqual(row.status, "larger")
        self.assertFalse(os.path.exists(self.path("1s", "N55E004")))
        self.assertFalse(os.path.exists(self.path("3s", "N55E004")))

    def test_a_tile_skadi_does_not_have_is_recorded(self):
        self.assertEqual(gd.process_tile(self.dir.name, "N55E004", lambda name: None).status, "absent")

    def test_an_unexpected_grid_is_an_error(self):
        with self.assertRaises(ValueError):
            gd.process_tile(self.dir.name, "N50E014", lambda name: skadi(fixture_grid()))


class RunTest(unittest.TestCase):

    def test_bbox_names_include_the_tiles_at_both_corners(self):
        self.assertEqual(gd.tile_names((-1, -1, 0, 0)), ["S01W001", "S01E000", "N00W001", "N00E000"])
        self.assertEqual(len(gd.tile_names((34, -25, 71, 44))), 2660)

    def test_a_restart_repeats_only_what_is_not_on_disk(self):
        with tempfile.TemporaryDirectory() as out:
            path = gd.tile_path(out, "1s", "N50E014")
            for res in ("1s", "3s"):
                os.makedirs(os.path.dirname(gd.tile_path(out, res, "N50E014")))
                with open(gd.tile_path(out, res, "N50E014"), "wb") as f:
                    f.write(b"12345")
            gd.append_row(out, gd.Row("N50E014", "ok", 9, 5, 5))
            gd.append_row(out, gd.Row("N50E015", "ok", 9, 5, 5))   # its files are missing
            gd.append_row(out, gd.Row("N55E004", "larger", 9, 0, 0))
            with open(gd.index_path(out), "a") as f:
                f.write("N56E0")                                   # killed while writing a line
            self.assertEqual(set(gd.finished(out)), {"N50E014", "N55E004"})
            gd.append_row(out, gd.Row("N57E004", "absent", 0, 0, 0))
            self.assertIn("N57E004", gd.finished(out))
            with open(path, "wb") as f:
                f.write(b"123")                                    # truncated
            self.assertNotIn("N50E014", gd.finished(out))


def write_fixture(directory):
    os.makedirs(directory, exist_ok=True)
    grid = fixture_grid()
    with open(os.path.join(directory, "void_edge.dem"), "wb") as f:
        f.write(gd.encode(grid))
    with open(os.path.join(directory, "void_edge.hgt"), "wb") as f:
        f.write(grid.astype(">i2").tobytes())


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--write-fixture":
        write_fixture(sys.argv[2])
    else:
        unittest.main()
