#!/usr/bin/env python3
"""
Tests for generate_basemap.py: the encoder against its reference decoder, the simplifier, and the
committed fixture the Kotlin `BasemapCodecTest` reads.

    python3 -I data_pipeline/test_generate_basemap.py        (from the repository root)
    python3 data_pipeline/test_generate_basemap.py --write-fixture <dir>

No Natural Earth download and no pyshp are needed: those are covered by running the generator.
"""

import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import generate_basemap as gb  # noqa: E402

FIXTURE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "test", "resources",
                       "basemap", "basemap_fixture.bin")


class VarintTest(unittest.TestCase):
    def test_roundtrip(self):
        for v in (0, 1, 127, 128, 300, 16383, 16384, 2 ** 22, 2 ** 40):
            self.assertEqual(v, gb.Reader(gb.varint(v)).varint())

    def test_zigzag_roundtrip(self):
        for v in (0, 1, -1, 63, -64, 64, -65, 2 ** 22, -(2 ** 22)):
            self.assertEqual(v, gb.Reader(gb.zigzag(v)).zigzag())


class MercatorTest(unittest.TestCase):
    def test_corners_and_centre(self):
        self.assertEqual((gb.GRID // 2, gb.GRID // 2), gb.mercator(0, 0))
        self.assertEqual((0, 0), gb.mercator(-180, gb.MAX_LATITUDE))
        self.assertEqual((gb.GRID, gb.GRID), gb.mercator(180, -gb.MAX_LATITUDE))

    def test_poles_are_clamped_not_infinite(self):
        self.assertEqual(gb.GRID, gb.mercator(0, -90)[1])
        self.assertEqual(0, gb.mercator(0, 90)[1])

    def test_north_is_up(self):
        self.assertLess(gb.mercator(0, 50)[1], gb.mercator(0, 10)[1])


class SimplifyTest(unittest.TestCase):
    def test_collinear_points_go(self):
        line = [(0, 0), (10, 0), (20, 0), (30, 0)]
        self.assertEqual([(0, 0), (30, 0)], gb.simplify_line(line, 1))

    def test_a_real_corner_stays(self):
        line = [(0, 0), (50, 0), (50, 50)]
        self.assertEqual(line, gb.simplify_line(line, 1))

    def test_ring_keeps_its_square(self):
        ring = [(0, 0), (50, 0), (100, 0), (100, 100), (0, 100), (0, 0)]
        out = gb.simplify_ring(ring, 1)
        self.assertEqual({(0, 0), (100, 0), (100, 100), (0, 100)}, set(out))
        self.assertNotEqual(out[0], out[-1], "a ring is stored open")

    def test_deep_chain_does_not_recurse(self):
        zig = [(i, (i % 2) * 100) for i in range(5000)]
        self.assertEqual(5000, len(gb.simplify_line(zig, 1)))


class BuildTest(unittest.TestCase):
    SQUARE_CW = [(0, 0), (0, 1), (1, 1), (1, 0), (0, 0)]      # clockwise with y up = outer ring
    HOLE_CCW = [(0.3, 0.3), (0.7, 0.3), (0.7, 0.7), (0.3, 0.7), (0.3, 0.3)]

    def test_hole_attaches_to_the_outer_ring_before_it(self):
        features = gb.build_polygons([self.SQUARE_CW, self.HOLE_CCW], 1)
        self.assertEqual(1, len(features))
        self.assertEqual([False, True], [hole for hole, _ in features[0].parts])

    def test_hole_without_outer_ring_is_dropped(self):
        self.assertEqual([], gb.build_polygons([self.HOLE_CCW], 1))

    def test_speck_smaller_than_tolerance_is_dropped(self):
        speck = [(0, 0), (0, 1e-6), (1e-6, 1e-6), (1e-6, 0), (0, 0)]
        self.assertEqual([], gb.build_polygons([speck], 4))

    def test_places_rank(self):
        self.assertEqual([0, 1, 2, 3, 4], [gb.population_rank(p) for p in (9_000_000, 2_000_000, 500_000, 150_000, 1000)])


class PlaceNamesTest(unittest.TestCase):
    WIKIDATA = {"Q1085": {"local": "Praha", "en": "Prague", "cs": "Praha", "de": "Prag"}}

    def test_the_pinned_names_come_first(self):
        rec = {"NAME": "Prague", "WIKIDATAID": "Q1085", "NAME_DE": "Praag", "NAME_PL": "Praga"}
        local, names = gb.place_names(rec, self.WIKIDATA)
        self.assertEqual("Praha", local)
        self.assertEqual({"en": "Prague", "cs": "Praha", "de": "Prag", "pl": "Praga"}, names)

    def test_without_wikidata_natural_earth_fields_and_name_are_used(self):
        rec = {"NAME": "Nowhere", "WIKIDATAID": None, "NAME_DE": "Nirgendwo", "NAME_EN": ""}
        local, names = gb.place_names(rec, self.WIKIDATA)
        self.assertEqual("Nowhere", local)
        self.assertEqual({"de": "Nirgendwo"}, names)

    def test_the_committed_tsv_has_the_examples(self):
        names = gb.load_names()
        self.assertEqual(("Praha", "Prague"), (names["Q1085"]["local"], names["Q1085"]["en"]))
        self.assertEqual("Vídeň", names["Q1741"]["cs"])
        self.assertEqual("Wien", names["Q1741"]["de"])
        self.assertEqual("Krakov", names["Q31487"]["cs"])
        self.assertEqual("Mnichov", names["Q1726"]["cs"])
        self.assertEqual("Ústí nad Labem", names["Q156974"]["cs"])

    def test_no_name_is_longer_than_the_reader_accepts(self):
        for qid, row in gb.load_names().items():
            for key, text in row.items():
                self.assertLessEqual(len(text.encode("utf-8")), gb.MAX_NAME_BYTES, (qid, key))


class RoundTripTest(unittest.TestCase):
    def test_fixture_model_survives_encode_decode(self):
        model = gb.fixture_model()
        back = gb.decode(gb.encode(model))
        self.assertEqual(set(model), set(back))
        for lod, layers in model.items():
            self.assertEqual({k for k, v in layers.items() if v}, set(back[lod]))
            for kind, items in layers.items():
                if not items:
                    continue
                if kind == gb.KIND_PLACES:
                    self.assertEqual([(p.x, p.y, p.rank, p.capital, p.population_k, p.name, p.names) for p in items],
                                     [(p.x, p.y, p.rank, p.capital, p.population_k, p.name, p.names)
                                      for p in back[lod][kind]])
                else:
                    self.assertEqual([(f.bbox, f.parts) for f in items], [(f.bbox, f.parts) for f in back[lod][kind]])

    def test_a_version_1_file_is_refused(self):
        data = bytearray(gb.encode(gb.fixture_model()))
        data[5] = 1
        with self.assertRaises(ValueError):
            gb.decode(bytes(data))

    def test_bad_magic_is_refused(self):
        with self.assertRaises(ValueError):
            gb.decode(b"\x00" * 16)

    def test_trailing_bytes_are_refused(self):
        with self.assertRaises(ValueError):
            gb.decode(gb.encode(gb.fixture_model()) + b"\x00")

    def test_committed_fixture_is_what_the_generator_writes(self):
        with open(FIXTURE, "rb") as f:
            self.assertEqual(gb.encode(gb.fixture_model()), f.read(),
                             "regenerate: python3 data_pipeline/generate_basemap.py --fixture <that path>")

    def test_committed_basemap_decodes(self):
        path = os.path.join(os.path.dirname(FIXTURE), "..", "..", "..", "main", "res", "raw", "basemap.bin")
        with open(path, "rb") as f:
            data = f.read()
        lods = gb.decode(data)
        self.assertEqual({gb.LOD_COARSE, gb.LOD_FINE}, set(lods))
        self.assertGreater(len(lods[gb.LOD_FINE][gb.KIND_LAND]), 1000)
        shown = {p.names.get("cs", p.name) for p in lods[gb.LOD_FINE][gb.KIND_PLACES]}
        self.assertTrue({"Praha", "Vídeň", "Mnichov", "Krakov", "Ústí nad Labem"} <= shown, "names in the app language")
        self.assertLessEqual(gb.deflated_size(data), 10 * 1024 * 1024)


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--write-fixture":
        gb.main(["--fixture", os.path.join(sys.argv[2], "basemap_fixture.bin")])
    else:
        unittest.main()
