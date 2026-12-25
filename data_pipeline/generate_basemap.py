#!/usr/bin/env python3
"""
Offline data pipeline for the built-in world map of the offline-terrain picker.

Reads Natural Earth (public domain, https://www.naturalearthdata.com/) shapefiles, simplifies them and
writes `app/src/main/res/raw/basemap.bin`. The app draws it with Compose Canvas, in Web Mercator, with
no network and no tiles. Natural Earth is cut for the screen of a person choosing where to download
terrain: coastline, lakes, borders, big rivers and cities. Nothing here runs in the app's build; the
result is committed.

    python3 -m venv <venv> && <venv>/bin/pip install --require-hashes -r data_pipeline/requirements-basemap.txt
    <venv>/bin/python -I data_pipeline/generate_basemap.py <empty_download_dir> [--out PATH] [knobs]
    <venv>/bin/python -I data_pipeline/generate_basemap.py --fixture <out.bin>      (tiny file for the tests)

The script downloads the eleven zips named in SOURCES from naciscdn.org into <empty_download_dir>
(refuses a non-empty one) and checks every SHA-256 before it opens a zip; a changed file at the same URL
fails the run instead of silently changing the map. Re-pinning is a deliberate edit of SOURCES.

Why the knobs exist: the owner capped the map at 10 MB of release APK, target ~6 MB. When detail and
the cap collide the cap wins, in this order: a larger simplification tolerance and a higher city
population threshold (`--tol10`, `--min-pop10`), rivers only in the coarse level (`--no-rivers-10m`),
the fine level only inside a box (`--detail10-box W,S,E,N`, the app falls back to the coarse level
elsewhere). The defaults are what the committed file was made with.

Format of `basemap.bin` (version 2; version 1 had one name per place and is refused by the reader). Everything fixed-width is big-endian; `varint` is an unsigned
LEB128 (7 bits per byte, low group first, high bit = more), `zigzag` a varint of (v << 1) ^ (v >> 63).
The Kotlin reader is `domain/map/BasemapCodec.kt`; the two are held together by a fixture this script
wrote, checked in under `app/src/test/resources/basemap/`.

    int    magic       0x43424D50  ("CBMP")
    ushort version     1
    ubyte  coordBits   22: a coordinate is an integer 0..2^coordBits, the Web Mercator world square
                       (x from the antimeridian at -180 deg eastwards, y from +85.0511 deg southwards)
                       divided into 2^22 steps (about 9.5 m at the equator)
    ubyte  lodCount
    lodCount times, in file order:
      ubyte  lodId         0 = coarse (Natural Earth 1:50m), 1 = fine (1:10m)
      ubyte  layerCount
      uint   byteLength    of the layers that follow, so a reader can skip a level
      layerCount times:
        ubyte  kind        0 land, 1 minor islands, 2 lakes, 3 country boundaries, 4 rivers, 5 places
        uint   featureCount
        uint   byteLength  of the features that follow
        featureCount times, kinds 0-4 (a polygon for 0-2, a polyline for 3-4):
          varint minX, minY, (maxX - minX), (maxY - minY)      the feature's bounding box, to cull
          varint partCount
          partCount times:
            varint (pointCount << 1) | isHole     isHole is 0 for a polyline
            varint x0 - minX, y0 - minY            the first point, relative to the box corner
            (pointCount - 1) times: zigzag dx, zigzag dy    the next point relative to the previous
        featureCount times, kind 5 (places, most populous first):
          varint x, y
          ubyte  (rank << 1) | isCapital     rank 0 = 5 M inhabitants or more ... 4 = under 100 k
          varint population in thousands
          varint nameLength, then that many UTF-8 bytes     the local name (data, see below)
          ubyte  otherCount
          otherCount times:
            ubyte  tagLength, then that many ASCII bytes     a language tag: cs, de, en, pl, sk
            varint nameLength, then that many UTF-8 bytes    the name in that language

Place names are data, like the `.peaks` tiles' (`LandmarkNames.pick`, which the app calls with the app
language and decides which of the names to print; there is no language check anywhere in code). They
come from `data_pipeline/basemap_place_names.tsv`, Wikidata labels (CC0) pinned by
`fetch_basemap_names.py`: the local name is the place's native label (P1705) or its label in the
country's official language, the others are its labels in the app languages. A place the TSV does not
know (no Wikidata id or no label) gets Natural Earth's own `NAME_<LANG>` fields where present and
`NAME` as the local name.

A polygon feature is one outer ring (the first part, isHole 0) plus its holes; a Natural Earth
multi-polygon becomes several features, so each has a tight box. A ring is stored open (the closing
point is implied). A polyline feature is one connected line. Rings are not guaranteed any winding;
fill them even-odd.
"""

import argparse
import hashlib
import io
import math
import os
import struct
import sys
import urllib.request
import zipfile

MAGIC = 0x43424D50
VERSION = 2
COORD_BITS = 22
GRID = 1 << COORD_BITS
MAX_LATITUDE = 85.05112878

LOD_COARSE, LOD_FINE = 0, 1
KIND_LAND, KIND_MINOR_ISLANDS, KIND_LAKES, KIND_BOUNDARIES, KIND_RIVERS, KIND_PLACES = range(6)

NACIS = "https://naciscdn.org/naturalearth"

# The app languages a place name is stored in (a tag is data: a new app language is a new column in the
# TSV and an entry here, the reader needs no change).
NAME_LANGUAGES = ("en", "cs", "sk", "pl", "de")
NAMES_TSV = os.path.join(os.path.dirname(os.path.abspath(__file__)), "basemap_place_names.tsv")
MAX_NAME_BYTES = 120   # the reader refuses longer; Wikidata has a few absurd labels

# name -> (path under NACIS, SHA-256 of the zip). Natural Earth 5.1.2 data, as served on 2026-12-11.
SOURCES = {
    "ne_10m_land": ("10m/physical", "e547d749445eaa0964aba76738090ec88f5e63c4585122170f98c67a7ea922dc"),
    "ne_10m_minor_islands": ("10m/physical", "47c0b3ce26df7b4dbabdbb251023918cb2f5c83462a426288f1f253da7284db2"),
    "ne_10m_lakes": ("10m/physical", "0803a06f9c3cb4671d89b68c48b142aad9366ba40f665245e12a913fbc61722a"),
    "ne_10m_rivers_lake_centerlines": ("10m/physical", "ded71b01870855ccfe19b51f2ec14c9bb48fae23c0e9f3c11974d426433b5c38"),
    "ne_10m_admin_0_boundary_lines_land": ("10m/cultural", "16ead035f539c8b6c23650c5845d86ad3556553e7456bdf9b4730210f26aacbe"),
    "ne_10m_populated_places": ("10m/cultural", "cd149186f03d2603e0410da399b980a4357d0ac32d3a2305a49ed3dffcc41d7b"),
    "ne_50m_land": ("50m/physical", "0b8e670cf80dce9cbebe2a193bc44ba5602758c22e1fa603980553646d7ff162"),
    "ne_50m_lakes": ("50m/physical", "f28d42c286d96b57a17aac2cbeb432f8c65532c20063495711fbc64e24666df3"),
    "ne_50m_rivers_lake_centerlines": ("50m/physical", "c607d9d7e7702827a7996fff6dc17b87a338c5ed3b52d12c402e0c9669cc7b56"),
    "ne_50m_admin_0_boundary_lines_land": ("50m/cultural", "02f369ae10578c4ce33fc4a08f8cdd69ea11eb39b44d7923e88eb7199aaff8ea"),
    "ne_50m_populated_places": ("50m/cultural", "9022c3be867be79c44bd6fc6ff4dcc210e85ffee13b033bf4d1d87d83c9ee6b4"),
}

# Defaults the committed basemap.bin was generated with; see the module docstring for the order in
# which they give way to the size cap.
DEFAULT_TOL50 = 16        # grid steps (~150 m at the equator); below this the output barely grows (source resolution)
DEFAULT_TOL10 = 4         # ~38 m; 8 -> 2 grew the file by 2 %, so the size cap never needed the knobs
DEFAULT_MIN_POP50 = 0     # the 1:50m file is already a short list
DEFAULT_MIN_POP10 = 50_000
POPULATION_RANKS = (5_000_000, 1_000_000, 300_000, 100_000)  # rank 0..3, below the last = 4


# ----------------------------------------------------------------------------- projection

def mercator(lon, lat):
    """lon/lat in degrees -> integer grid position (y down), clamped to the world square."""
    lat = max(-MAX_LATITUDE, min(MAX_LATITUDE, lat))
    x = (lon + 180.0) / 360.0
    y = 0.5 - math.log(math.tan(math.pi / 4 + math.radians(lat) / 2)) / (2 * math.pi)
    return (min(GRID, max(0, round(x * GRID))), min(GRID, max(0, round(y * GRID))))


# ----------------------------------------------------------------------------- simplification

def _dedupe(points):
    out = [points[0]]
    for p in points[1:]:
        if p != out[-1]:
            out.append(p)
    return out


def _dp_open(points, tol):
    """Douglas-Peucker on an open chain (iterative: a coastline is 100 k points deep)."""
    n = len(points)
    if n <= 2:
        return list(points)
    keep = [False] * n
    keep[0] = keep[-1] = True
    tol2 = tol * tol
    stack = [(0, n - 1)]
    while stack:
        a, b = stack.pop()
        if b - a < 2:
            continue
        ax, ay = points[a]
        dx, dy = points[b][0] - ax, points[b][1] - ay
        len2 = dx * dx + dy * dy
        best, best_i = -1.0, -1
        for i in range(a + 1, b):
            px, py = points[i][0] - ax, points[i][1] - ay
            if len2 == 0:
                d2 = px * px + py * py
            else:
                cross = px * dy - py * dx
                d2 = cross * cross / len2
            if d2 > best:
                best, best_i = d2, i
        if best > tol2:
            keep[best_i] = True
            stack.append((a, best_i))
            stack.append((best_i, b))
    return [p for p, k in zip(points, keep) if k]


def simplify_line(points, tol):
    points = _dedupe(points)
    return _dp_open(points, tol) if len(points) > 2 else points


def simplify_ring(points, tol):
    """
    A closed ring: drop a repeated closing point, cut at the point farthest from the start (a ring has
    no natural ends to anchor Douglas-Peucker to), simplify both halves, join.
    """
    points = _dedupe(points)
    if len(points) > 1 and points[0] == points[-1]:
        points = points[:-1]
    if len(points) < 4:
        return points
    x0, y0 = points[0]
    far = max(range(1, len(points)), key=lambda i: (points[i][0] - x0) ** 2 + (points[i][1] - y0) ** 2)
    first = _dp_open(points[:far + 1], tol)
    second = _dp_open(points[far:] + [points[0]], tol)
    return first[:-1] + second[:-1]


def bbox_of(points):
    xs = [p[0] for p in points]
    ys = [p[1] for p in points]
    return min(xs), min(ys), max(xs), max(ys)


# ----------------------------------------------------------------------------- model

class Feature:
    """A polygon (parts = [(is_hole, points)], first is the outer ring) or a polyline (one part)."""

    def __init__(self, parts):
        self.parts = parts
        self.bbox = bbox_of([p for _, pts in parts for p in pts])


class Place:
    def __init__(self, x, y, rank, capital, population_k, name, names=None):
        self.x, self.y, self.rank, self.capital = x, y, rank, capital
        self.population_k, self.name = population_k, name
        self.names = dict(names or {})   # language tag -> name; `name` is the local one


def population_rank(population):
    for rank, floor in enumerate(POPULATION_RANKS):
        if population >= floor:
            return rank
    return len(POPULATION_RANKS)


def build_polygons(rings_lonlat, tol):
    """
    rings_lonlat: the rings of one shapefile record in file order. Shapefile rules: an outer ring is
    clockwise (negative shoelace area with y up) and its holes follow it. A hole before any outer
    ring is dropped. Rings and whole polygons that simplify to less than ~2 tolerances wide are gone.
    """
    features = []
    current = None
    for ring in rings_lonlat:
        area = sum((ring[i][0] * ring[i + 1][1] - ring[i + 1][0] * ring[i][1]) for i in range(len(ring) - 1))
        is_hole = area > 0
        pts = simplify_ring([mercator(lon, lat) for lon, lat in ring], tol)
        if len(pts) < 3:
            continue
        x0, y0, x1, y1 = bbox_of(pts)
        if max(x1 - x0, y1 - y0) < 2 * tol:
            continue
        if not is_hole:
            current = [(False, pts)]
            features.append(current)
        elif current is not None:
            current.append((True, pts))
    return [Feature(parts) for parts in features]


def build_lines(parts_lonlat, tol):
    out = []
    for part in parts_lonlat:
        pts = simplify_line([mercator(lon, lat) for lon, lat in part], tol)
        if len(pts) < 2:
            continue
        x0, y0, x1, y1 = bbox_of(pts)
        if max(x1 - x0, y1 - y0) < 2 * tol:
            continue
        out.append(Feature([(False, pts)]))
    return out


# ----------------------------------------------------------------------------- encoding

def varint(value):
    assert value >= 0
    out = bytearray()
    while value > 0x7F:
        out.append((value & 0x7F) | 0x80)
        value >>= 7
    out.append(value)
    return bytes(out)


def zigzag(value):
    return varint((value << 1) ^ (value >> 63))


def encode_feature(feature):
    min_x, min_y, max_x, max_y = feature.bbox
    out = bytearray()
    for v in (min_x, min_y, max_x - min_x, max_y - min_y, len(feature.parts)):
        out += varint(v)
    for is_hole, pts in feature.parts:
        out += varint((len(pts) << 1) | (1 if is_hole else 0))
        out += varint(pts[0][0] - min_x) + varint(pts[0][1] - min_y)
        for (ax, ay), (bx, by) in zip(pts, pts[1:]):
            out += zigzag(bx - ax) + zigzag(by - ay)
    return bytes(out)


def encode_text(text):
    raw = text.encode("utf-8")
    assert 0 < len(raw) <= MAX_NAME_BYTES, text
    return varint(len(raw)) + raw


def encode_place(place):
    assert len(place.names) <= 0xFF
    others = b"".join(bytes([len(tag)]) + tag.encode("ascii") + encode_text(text)
                      for tag, text in sorted(place.names.items()))
    return (varint(place.x) + varint(place.y) + bytes([(place.rank << 1) | (1 if place.capital else 0)])
            + varint(place.population_k) + encode_text(place.name) + bytes([len(place.names)]) + others)


def encode_layer(kind, items):
    body = b"".join(encode_place(i) if kind == KIND_PLACES else encode_feature(i) for i in items)
    return struct.pack(">BII", kind, len(items), len(body)) + body


def encode_lod(lod_id, layers):
    """layers: {kind: [Feature | Place]}; empty layers are left out."""
    body = b"".join(encode_layer(kind, items) for kind, items in sorted(layers.items()) if items)
    count = sum(1 for items in layers.values() if items)
    return struct.pack(">BBI", lod_id, count, len(body)) + body


def encode(lods):
    """lods: {lod_id: {kind: [...]}} -> the whole file."""
    return (struct.pack(">IHBB", MAGIC, VERSION, COORD_BITS, len(lods))
            + b"".join(encode_lod(i, layers) for i, layers in sorted(lods.items())))


# ----------------------------------------------------------------------------- reference decoder

class Reader:
    def __init__(self, data):
        self.data, self.pos = data, 0

    def read(self, fmt):
        values = struct.unpack_from(fmt, self.data, self.pos)
        self.pos += struct.calcsize(fmt)
        return values if len(values) > 1 else values[0]

    def varint(self):
        shift = result = 0
        while True:
            b = self.data[self.pos]
            self.pos += 1
            result |= (b & 0x7F) << shift
            if not b & 0x80:
                return result
            shift += 7

    def zigzag(self):
        v = self.varint()
        return (v >> 1) ^ -(v & 1)

    def text(self):
        n = self.varint()
        out = self.data[self.pos:self.pos + n].decode("utf-8")
        self.pos += n
        return out


def decode(data):
    """What the Kotlin reader does, kept here so the encoder can be tested without the app."""
    r = Reader(data)
    magic, version, bits, lod_count = r.read(">IHBB")
    if (magic, version, bits) != (MAGIC, VERSION, COORD_BITS):
        raise ValueError("not a basemap v2 file")
    lods = {}
    for _ in range(lod_count):
        lod_id, layer_count, _length = r.read(">BBI")
        layers = {}
        for _ in range(layer_count):
            kind, count, _length = r.read(">BII")
            items = []
            for _ in range(count):
                if kind == KIND_PLACES:
                    x, y = r.varint(), r.varint()
                    flags = r.read(">B")
                    pop = r.varint()
                    name = r.text()
                    names = {}
                    for _ in range(r.read(">B")):
                        tag_length = r.read(">B")
                        tag = r.data[r.pos:r.pos + tag_length].decode("ascii")
                        r.pos += tag_length
                        names[tag] = r.text()
                    items.append(Place(x, y, flags >> 1, bool(flags & 1), pop, name, names))
                else:
                    min_x, min_y, w, h, parts_n = (r.varint() for _ in range(5))
                    parts = []
                    for _ in range(parts_n):
                        head = r.varint()
                        n, hole = head >> 1, bool(head & 1)
                        x, y = min_x + r.varint(), min_y + r.varint()
                        pts = [(x, y)]
                        for _ in range(n - 1):
                            x += r.zigzag()
                            y += r.zigzag()
                            pts.append((x, y))
                        parts.append((hole, pts))
                    items.append(Feature(parts))
            layers[kind] = items
        lods[lod_id] = layers
    if r.pos != len(data):
        raise ValueError("trailing bytes")
    return lods


# ----------------------------------------------------------------------------- Natural Earth input

def download(directory):
    if os.path.exists(directory) and os.listdir(directory):
        sys.exit(f"{directory} is not empty: use a fresh directory for untrusted downloads")
    os.makedirs(directory, exist_ok=True)
    for name, (path, sha) in SOURCES.items():
        target = os.path.join(directory, name + ".zip")
        with urllib.request.urlopen(f"{NACIS}/{path}/{name}.zip", timeout=120) as response:
            blob = response.read()
        digest = hashlib.sha256(blob).hexdigest()
        if digest != sha:
            sys.exit(f"{name}.zip: SHA-256 {digest} is not the pinned {sha}")
        with open(target, "wb") as f:
            f.write(blob)


def open_shapes(directory, name):
    import shapefile  # pyshp, pinned in requirements-basemap.txt
    path = os.path.join(directory, name + ".zip")
    with open(path, "rb") as f:
        blob = f.read()
    if hashlib.sha256(blob).hexdigest() != SOURCES[name][1]:
        sys.exit(f"{name}.zip does not match its pinned SHA-256")
    z = zipfile.ZipFile(io.BytesIO(blob))
    member = {os.path.splitext(n)[1]: n for n in z.namelist()}
    return shapefile.Reader(shp=io.BytesIO(z.read(member[".shp"])), shx=io.BytesIO(z.read(member[".shx"])),
                            dbf=io.BytesIO(z.read(member[".dbf"])), encoding="utf-8", encodingErrors="replace")


def rings_of(shape):
    bounds = list(shape.parts) + [len(shape.points)]
    return [shape.points[a:b] for a, b in zip(bounds, bounds[1:]) if b - a >= 4]


def lines_of(shape):
    bounds = list(shape.parts) + [len(shape.points)]
    return [shape.points[a:b] for a, b in zip(bounds, bounds[1:]) if b - a >= 2]


def in_box(feature, box):
    """box = (W, S, E, N) degrees or None; a feature is in when its box touches it."""
    if box is None:
        return True
    bx0, by0 = mercator(box[0], box[3])
    bx1, by1 = mercator(box[2], box[1])
    x0, y0, x1, y1 = feature.bbox
    return not (x1 < bx0 or x0 > bx1 or y1 < by0 or y0 > by1)


def polygon_layer(directory, name, tol):
    out = []
    for shape in open_shapes(directory, name).shapes():
        out += build_polygons(rings_of(shape), tol)
    return out


def line_layer(directory, name, tol):
    out = []
    for shape in open_shapes(directory, name).shapes():
        out += build_lines(lines_of(shape), tol)
    return out


def load_names(path=NAMES_TSV):
    """
    The pinned Wikidata names: {QID: {"local": str, "en": str, ...}}. The first line is the header; a
    line starting with # is a comment; an empty cell is "Wikidata has none".
    """
    out = {}
    with open(path, encoding="utf-8") as f:
        header = None
        for line in f:
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            cells = line.split("\t")
            if header is None:
                header = cells
                assert header[0] == "qid" and header[1] == "local", header
                continue
            out[cells[0]] = {k: v for k, v in zip(header[1:], cells[1:]) if v}
    return out


def place_names(rec, wikidata):
    """(local name, {language: name}) for one Natural Earth record, the TSV first and NE's own fields after."""
    ne_name = str(rec["NAME"])
    row = wikidata.get(str(rec.get("WIKIDATAID") or ""), {})
    names = {}
    for lang in NAME_LANGUAGES:
        value = row.get(lang) or str(rec.get("NAME_" + lang.upper()) or "").strip()
        if value:
            names[lang] = value
    local = row.get("local") or ne_name
    return local, names


def place_records(directory, name, min_population):
    """(record dict, x, y) of every place the map keeps: populous enough or a capital."""
    reader = open_shapes(directory, name)
    for sr in reader.shapeRecords():
        rec = sr.record.as_dict()
        pop = int(rec.get("POP_MAX") or 0)
        capital = int(rec.get("ADM0CAP") or 0) == 1
        if pop < min_population and not capital:
            continue
        lon, lat = sr.shape.points[0]
        yield rec, pop, capital, mercator(lon, lat)


def place_layer(directory, name, min_population, wikidata):
    out = []
    for rec, pop, capital, (x, y) in place_records(directory, name, min_population):
        local, names = place_names(rec, wikidata)
        out.append(Place(x, y, population_rank(pop), capital, round(pop / 1000), local, names))
    out.sort(key=lambda p: -p.population_k)
    return out


def build(directory, args, wikidata):
    box = None
    if args.detail10_box:
        box = tuple(float(v) for v in args.detail10_box.split(","))
        assert len(box) == 4

    coarse = {
        KIND_LAND: polygon_layer(directory, "ne_50m_land", args.tol50),
        KIND_LAKES: polygon_layer(directory, "ne_50m_lakes", args.tol50),
        KIND_BOUNDARIES: line_layer(directory, "ne_50m_admin_0_boundary_lines_land", args.tol50),
        KIND_RIVERS: line_layer(directory, "ne_50m_rivers_lake_centerlines", args.tol50),
        KIND_PLACES: place_layer(directory, "ne_50m_populated_places", args.min_pop50, wikidata),
    }
    fine = {
        KIND_LAND: [f for f in polygon_layer(directory, "ne_10m_land", args.tol10) if in_box(f, box)],
        KIND_MINOR_ISLANDS: [f for f in polygon_layer(directory, "ne_10m_minor_islands", args.tol10) if in_box(f, box)],
        KIND_LAKES: [f for f in polygon_layer(directory, "ne_10m_lakes", args.tol10) if in_box(f, box)],
        KIND_BOUNDARIES: [f for f in line_layer(directory, "ne_10m_admin_0_boundary_lines_land", args.tol10) if in_box(f, box)],
        KIND_RIVERS: [] if args.no_rivers_10m else
        [f for f in line_layer(directory, "ne_10m_rivers_lake_centerlines", args.tol10) if in_box(f, box)],
        KIND_PLACES: place_layer(directory, "ne_10m_populated_places", args.min_pop10, wikidata),
    }
    return {LOD_COARSE: coarse, LOD_FINE: fine}


# ----------------------------------------------------------------------------- fixture

def fixture_model():
    """
    A few hand-made features in real coordinates: an island with a lake-shaped hole near Prague, a
    boundary and a river polyline, three places (one with non-ASCII name, one capital) and a fine level
    with one extra polygon. Not simplified, so the Kotlin test can compare coordinates exactly.
    """
    def poly(*rings):
        return Feature([(i > 0, [mercator(lon, lat) for lon, lat in ring]) for i, ring in enumerate(rings)])

    def line(*pts):
        return Feature([(False, [mercator(lon, lat) for lon, lat in pts])])

    island = poly([(14.0, 50.0), (15.0, 50.0), (15.0, 51.0), (14.0, 51.0)],
                  [(14.4, 50.4), (14.6, 50.4), (14.6, 50.6), (14.4, 50.6)])
    # crosses the antimeridian seam on purpose: the world square has no wrap, a feature ends at its edge
    east_edge = poly([(179.0, -10.0), (180.0, -10.0), (180.0, -9.0)])
    coarse = {
        KIND_LAND: [island, east_edge],
        KIND_LAKES: [poly([(14.45, 50.45), (14.55, 50.45), (14.5, 50.55)])],
        KIND_BOUNDARIES: [line((14.0, 50.0), (14.5, 50.2), (15.0, 50.0))],
        KIND_RIVERS: [line((14.1, 50.9), (14.3, 50.6), (14.42, 50.08), (14.6, 49.9))],
        KIND_PLACES: [Place(*mercator(14.4378, 50.0755), 3, True, 1_300, "Praha",
                            {"en": "Prague", "cs": "Praha", "sk": "Praha", "pl": "Praga", "de": "Prag"}),
                      Place(*mercator(-74.006, 40.7128), 0, False, 18_800, "New York", {"cs": "New York"}),
                      # a local name in another script, with names in the app languages beside it
                      Place(*mercator(139.6917, 35.6895), 0, True, 35_700, "東京", {"en": "Tokyo", "cs": "Tokio"})],
    }
    fine = {
        KIND_LAND: [island],
        KIND_MINOR_ISLANDS: [poly([(-170.0, -85.0), (-169.9, -85.0), (-169.95, -84.9)])],
        KIND_PLACES: [Place(*mercator(16.6068, 49.1951), 4, False, 382, "Brno")],
    }
    return {LOD_COARSE: coarse, LOD_FINE: fine}


# ----------------------------------------------------------------------------- main

def deflated_size(data):
    import zlib
    return len(zlib.compress(data, 6))


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("download_dir", nargs="?", help="fresh directory the Natural Earth zips are downloaded into")
    ap.add_argument("--out", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "..",
                                                  "app", "src", "main", "res", "raw", "basemap.bin"))
    ap.add_argument("--names", default=NAMES_TSV, help="the pinned Wikidata names (fetch_basemap_names.py)")
    ap.add_argument("--fixture", metavar="OUT", help="write the tiny test fixture there and exit")
    ap.add_argument("--skip-download", action="store_true", help="download_dir already holds the verified zips")
    ap.add_argument("--tol50", type=int, default=DEFAULT_TOL50)
    ap.add_argument("--tol10", type=int, default=DEFAULT_TOL10)
    ap.add_argument("--min-pop50", type=int, default=DEFAULT_MIN_POP50)
    ap.add_argument("--min-pop10", type=int, default=DEFAULT_MIN_POP10)
    ap.add_argument("--no-rivers-10m", action="store_true")
    ap.add_argument("--detail10-box", help="W,S,E,N degrees: the fine level only there")
    args = ap.parse_args(argv)

    if args.fixture:
        with open(args.fixture, "wb") as f:
            f.write(encode(fixture_model()))
        return
    if not args.download_dir:
        ap.error("download_dir is required")
    if not args.skip_download:
        download(args.download_dir)
    data = encode(build(args.download_dir, args, load_names(args.names)))
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "wb") as f:
        f.write(data)
    print(f"{args.out}: {len(data)} bytes raw, {deflated_size(data)} bytes deflated (zlib level 6)")
    for lod_id, layers in decode(data).items():
        print(f"  lod {lod_id}: " + ", ".join(f"kind {k}: {len(v)}" for k, v in sorted(layers.items())))


if __name__ == "__main__":
    main()
